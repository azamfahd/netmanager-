package com.example.data.cloud

import android.content.Context
import android.util.Log
import com.example.data.local.AppDatabase
import com.example.data.local.BatchHistoryEntity
import com.example.data.local.CachedPortalMeta
import com.example.data.local.LocalCardEntity
import com.example.data.local.LocalSecretCipher
import com.example.data.local.MonthlyProfitRecordEntity
import com.example.data.local.NetworkNodeEntity
import com.example.data.local.PackagePricingEntity
import com.example.data.local.PosAgentEntity
import com.example.data.local.PosCardAssignmentEntity
import com.example.data.local.PosPaymentEntity
import com.example.data.local.RouterCacheManager
import com.example.data.local.RouterErrorLogEntity
import com.example.data.local.RouterSnapshot
import com.example.data.local.RouterTaskEntity
import com.example.data.local.SavedRouterEntity
import com.example.data.local.SessionArchiveEntity
import com.example.data.local.SystemEventLogEntity
import com.example.data.local.UserLoginHistoryEntity
import com.example.data.local.WebPortalCacheManager
import com.example.data.model.HotspotCard
import com.example.data.model.MonthlySalesSummary
import com.example.data.model.RouterBoardInfo
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

class CloudSyncCoordinator(
    private val cloudRepo: FirestoreCloudSyncRepository,
    private val database: AppDatabase,
    private val appContext: Context? = null,
    private val workspaceRepo: FirestoreWorkspaceRepository? = null,
    private val onWorkspacePermissionDenied: (() -> Unit)? = null
) {
    private val _syncUiState = MutableStateFlow<CloudSyncUiState>(CloudSyncUiState.SignedOut)
    val syncUiState: StateFlow<CloudSyncUiState> = _syncUiState.asStateFlow()

    private val _inventorySyncRevision = MutableStateFlow(0)
    val inventorySyncRevision: StateFlow<Int> = _inventorySyncRevision.asStateFlow()

    private var activeScope: CoroutineScope? = null
    private var activeUserId: String? = null
    private var activeEmail: String = ""
    private var activeDisplayName: String = ""
    private var activeWorkspaceOwnerUid: String? = null
    private var cachedWorkspaceMembers: List<CloudWorkspaceMember> = emptyList()

    @Volatile
    private var latestSummary = CloudSyncSummary()

    private val syncedRouterHashes = ConcurrentHashMap<String, String>()
    private val syncedAgentHashes = ConcurrentHashMap<Long, String>()
    private val syncedPaymentHashes = ConcurrentHashMap<Long, String>()
    private val syncedPricingHashes = ConcurrentHashMap<String, String>()
    private val syncedAssignmentHashes = ConcurrentHashMap<String, String>()
    private val syncedBatchHashes = ConcurrentHashMap<String, String>()
    private val syncedMonthHashes = ConcurrentHashMap<String, String>()
    private val syncedSessionHashes = ConcurrentHashMap<String, String>()
    private val syncedLoginHistoryKeys = ConcurrentHashMap<String, String>()
    private val syncedErrorLogKeys = ConcurrentHashMap<String, Boolean>()
    private val syncedSystemEventKeys = ConcurrentHashMap<String, Boolean>()
    private val syncedTaskHashes = ConcurrentHashMap<String, String>()

    private fun SavedRouterEntity.cloudHash(): String {
        val plainPassHash = LocalSecretCipher.decryptLocal(password).hashCode()
        return "$name|$ipAddress|$port|$username|$plainPassHash|$useHttps|$lastConnectedTime|$connectionKind|$platformBaseUrl|${platformEndpointsJson.hashCode()}|$isPlatformMode|$inventorySyncedAt"
    }

    private fun PosAgentEntity.cloudHash(): String =
        "$id|$name|$phone|$location|$discountPercent|$notes|$createdAt"

    private fun PosPaymentEntity.cloudHash(): String =
        "$id|$agentId|$agentName|$amount|$paymentDate|$paymentNote"

    private fun PackagePricingEntity.cloudHash(): String =
        "$profileName|$costPrice|$salePrice|$updatedAt"

    private fun PosCardAssignmentEntity.cloudHash(): String =
        "$agentId|$cardName|$priceAmount|$discountPercent|$isSold|$soldAt"

    private fun BatchHistoryEntity.cloudHash(): String =
        "$batchId|$name|$profileName|$cardCount|$price|$routerIp|${cardsJson.hashCode()}|$createdAt"

    private fun MonthlyProfitRecordEntity.cloudHash(): String =
        "$monthKey|$monthNameAr|$totalRevenue|$totalCost|$netProfit|$soldCardsCount|$totalCardsCount|$topSellingProfile|$totalBytesConsumed|${packageBreakdownJson.hashCode()}"

    private fun SessionArchiveEntity.cloudHash(): String =
        "$sessionId|$isOnline|$logoutTime|$duration|$totalBytes|$terminateReason|$isQuotaExhausted|$timestamp"

    private fun UserLoginHistoryEntity.cloudHash(): String =
        "${timestamp}|$username|$logoutTime|$duration|$totalBytes|$terminateReason"

    private fun RouterTaskEntity.cloudHash(): String =
        "$createdAt|$taskType|$cardName|$status|$retryCount|${lastError.orEmpty()}"

    fun setWorkspaceMembersSnapshot(members: List<CloudWorkspaceMember>) {
        cachedWorkspaceMembers = members
    }

    fun startWorkspaceSubUserMode(scopeConfig: WorkspaceSessionScope) {
        if (!scopeConfig.isSubUser || scopeConfig.memberUid.isBlank() || scopeConfig.ownerUid.isBlank()) return
        if (activeUserId == scopeConfig.memberUid && activeWorkspaceOwnerUid == scopeConfig.ownerUid && activeScope != null) return
        stop()

        activeUserId = scopeConfig.memberUid
        activeWorkspaceOwnerUid = scopeConfig.ownerUid
        activeEmail = scopeConfig.memberEmail
        activeDisplayName = scopeConfig.memberDisplayName.ifBlank { scopeConfig.memberEmail.substringBefore("@") }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        activeScope = scope
        _syncUiState.value = CloudSyncUiState.Syncing

        val wRepo = workspaceRepo ?: return
        scope.launch {
            wRepo.observeAllowedSharedRouters(scopeConfig.ownerUid, scopeConfig.memberUid)
                .catch { handleStreamError(it) }
                .collect { sharedRouters ->
                    val mapped = sharedRouters.map { sr ->
                        CloudSavedRouter(
                            id = sr.id,
                            userId = scopeConfig.ownerUid,
                            name = sr.name,
                            ipAddress = sr.ipAddress,
                            port = sr.port,
                            username = sr.username,
                            password = sr.password,
                            useHttps = sr.useHttps,
                            lastConnectedTime = sr.lastSyncedAt,
                            connectionKind = sr.connectionKind,
                            platformBaseUrl = sr.platformBaseUrl,
                            platformEndpointsJson = sr.platformEndpointsJson,
                            platformMode = sr.platformMode,
                            inventorySyncedAt = sr.lastSyncedAt
                        )
                    }
                    mergeSavedRouters(mapped, decryptScopeUid = scopeConfig.ownerUid)
                    latestSummary = latestSummary.copy(savedRoutersCount = mapped.size)
                    markSynced(scopeConfig.memberUid)
                }
        }
        scope.launch {
            wRepo.observeAllowedSharedInventories(scopeConfig.ownerUid, scopeConfig.memberUid)
                .catch { handleStreamError(it) }
                .collect { sharedInvs ->
                    val extraCardsByDocId = mutableMapOf<String, List<HotspotCard>>()
                    sharedInvs.forEach { si ->
                        if (si.chunkCount > 1L && si.id.isNotBlank()) {
                            val chunks = wRepo.fetchSharedInventoryChunks(scopeConfig.ownerUid, si.id)
                            if (chunks.isNotEmpty()) {
                                extraCardsByDocId[si.id] = chunks.flatMap { chunk ->
                                    RouterCacheManager.parseCardsJson(chunk.cardsJson)
                                }
                            }
                        }
                    }
                    val mapped = sharedInvs.map { si ->
                        CloudRouterInventory(
                            id = si.id,
                            userId = scopeConfig.ownerUid,
                            routerKey = si.routerKey,
                            routerIp = si.routerIp,
                            routerName = si.routerName,
                            connectionKind = si.connectionKind,
                            platformBaseUrl = si.platformBaseUrl,
                            platformEndpointsJson = si.platformEndpointsJson,
                            cardsCount = si.cardsCount,
                            profilesCount = si.profilesCount,
                            nodesCount = si.nodesCount,
                            chunkCount = si.chunkCount,
                            cardsJson = si.cardsJson,
                            profilesJson = si.profilesJson,
                            nodesJson = si.nodesJson,
                            serversJson = si.serversJson,
                            resourceJson = si.resourceJson,
                            snapshotTimestamp = si.snapshotTimestamp
                        )
                    }
                    mergeRouterInventories(mapped, extraCardsByDocId)
                    latestSummary = latestSummary.copy(routerInventoriesCount = mapped.size)
                    markSynced(scopeConfig.memberUid)
                }
        }
    }

    fun start(userId: String, email: String, displayName: String) {
        if (userId.isBlank()) return
        if (activeUserId == userId && activeWorkspaceOwnerUid == null && activeScope != null) return
        stop()

        activeUserId = userId
        activeWorkspaceOwnerUid = null
        activeEmail = email
        activeDisplayName = displayName.ifBlank { email.substringBefore("@").ifBlank { "مشرف الشبكة" } }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        activeScope = scope
        _syncUiState.value = CloudSyncUiState.Syncing

        attachListeners(scope, userId)

        scope.launch {
            cloudRepo.upsertUserProfile(activeEmail, activeDisplayName)
            delay(900L)
            pushAllLocalToCloudInternal()
        }
    }

    fun stop() {
        activeScope?.cancel()
        activeScope = null
        activeUserId = null
        activeWorkspaceOwnerUid = null
        syncedRouterHashes.clear()
        syncedAgentHashes.clear()
        syncedPaymentHashes.clear()
        syncedPricingHashes.clear()
        syncedAssignmentHashes.clear()
        syncedBatchHashes.clear()
        syncedMonthHashes.clear()
        syncedSessionHashes.clear()
        syncedLoginHistoryKeys.clear()
        syncedErrorLogKeys.clear()
        syncedSystemEventKeys.clear()
        syncedTaskHashes.clear()
        cloudRepo.clearKnownDocCache()
        _syncUiState.value = CloudSyncUiState.SignedOut
    }

    fun syncNow() {
        val uid = activeUserId ?: return
        val scope = activeScope ?: return
        if (activeWorkspaceOwnerUid != null) {
            markSynced(uid)
            return
        }
        scope.launch {
            _syncUiState.value = CloudSyncUiState.Syncing
            cloudRepo.upsertUserProfile(activeEmail, activeDisplayName)
            val result = pushAllLocalToCloudInternal()
            if (result.isFailure) {
                val msg = result.exceptionOrNull()?.localizedMessage ?: "فشلت مزامنة السحابة"
                _syncUiState.value = CloudSyncUiState.Error(msg)
            } else {
                markSynced(uid)
            }
        }
    }

    private fun markSynced(uid: String) {
        if (activeUserId != uid) return
        latestSummary = latestSummary.copy(lastSyncedAtMs = System.currentTimeMillis())
        _syncUiState.value = CloudSyncUiState.Synced(
            userEmail = activeEmail,
            userName = activeDisplayName,
            summary = latestSummary
        )
    }

    private fun handleStreamError(error: Throwable) {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val rootError = firestoreError ?: error
        Log.w(TAG, "Cloud stream error", rootError)
        if (firestoreError?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED && activeWorkspaceOwnerUid != null) {
            onWorkspacePermissionDenied?.invoke()
        }
        _syncUiState.value = CloudSyncUiState.Error(
            rootError.localizedMessage ?: "تعذر الاتصال بقاعدة البيانات السحابية"
        )
    }

    private fun attachListeners(scope: CoroutineScope, uid: String) {
        val dao = database.appDao()

        scope.launch {
            cloudRepo.observeSavedRouters(uid)
                .catch { handleStreamError(it) }
                .collect { cloudRouters ->
                    mergeSavedRouters(cloudRouters, decryptScopeUid = uid)
                    latestSummary = latestSummary.copy(savedRoutersCount = cloudRouters.size)
                    markSynced(uid)
                }
        }

        scope.launch {
            cloudRepo.observePosAgents(uid)
                .catch { handleStreamError(it) }
                .collect { cloudAgents ->
                    mergePosAgents(cloudAgents)
                    latestSummary = latestSummary.copy(posAgentsCount = cloudAgents.size)
                    markSynced(uid)
                }
        }

        scope.launch {
            cloudRepo.observePosPayments(uid)
                .catch { handleStreamError(it) }
                .collect { cloudPayments ->
                    mergePosPayments(cloudPayments)
                    latestSummary = latestSummary.copy(posPaymentsCount = cloudPayments.size)
                    markSynced(uid)
                }
        }

        scope.launch {
            cloudRepo.observePosCardAssignments(uid)
                .catch { handleStreamError(it) }
                .collect { cloudAssignments ->
                    mergePosAssignments(cloudAssignments)
                    latestSummary = latestSummary.copy(posAssignmentsCount = cloudAssignments.size)
                    markSynced(uid)
                }
        }

        scope.launch {
            cloudRepo.observePackagePricings(uid)
                .catch { handleStreamError(it) }
                .collect { cloudPricings ->
                    cloudPricings.forEach { cp ->
                        val local = dao.getPricingForProfile(cp.profileName)
                        if (local == null || cp.localUpdatedAt > local.updatedAt) {
                            val entity = PackagePricingEntity(
                                profileName = cp.profileName,
                                costPrice = cp.costPrice,
                                salePrice = cp.salePrice,
                                updatedAt = cp.localUpdatedAt.coerceAtLeast(System.currentTimeMillis())
                            )
                            dao.insertPackagePricing(entity)
                            syncedPricingHashes[cp.profileName] = entity.cloudHash()
                        } else {
                            syncedPricingHashes[cp.profileName] = local.cloudHash()
                        }
                    }
                    latestSummary = latestSummary.copy(packagePricingsCount = cloudPricings.size)
                    markSynced(uid)
                }
        }

        scope.launch {
            cloudRepo.observeMonthlyProfits(uid)
                .catch { handleStreamError(it) }
                .collect { cloudMonths ->
                    val existingByKey = dao.getAllMonthlyProfitRecordsSync().associateBy { it.monthKey }
                    val toSave = cloudMonths.mapNotNull { (rawEntity, breakdown) ->
                        val breakdownJson = RouterCacheManager.serializePackageBreakdownJson(breakdown)
                        val entity = rawEntity.copy(packageBreakdownJson = breakdownJson)
                        syncedMonthHashes[entity.monthKey] = entity.cloudHash()

                        val prev = existingByKey[entity.monthKey]
                        val incomingHasData = entity.totalRevenue > 0.0 ||
                            entity.soldCardsCount > 0 ||
                            entity.totalCardsCount > 0 ||
                            entity.totalBytesConsumed > 0L
                        val prevHasData = prev != null && (prev.totalRevenue > 0.0 ||
                            prev.soldCardsCount > 0 ||
                            prev.totalCardsCount > 0 ||
                            prev.totalBytesConsumed > 0L)
                        if (!incomingHasData && prevHasData) {
                            null
                        } else if (prev != null &&
                            prev.monthNameAr == entity.monthNameAr &&
                            abs(prev.totalRevenue - entity.totalRevenue) < 0.001 &&
                            abs(prev.totalCost - entity.totalCost) < 0.001 &&
                            abs(prev.netProfit - entity.netProfit) < 0.001 &&
                            prev.soldCardsCount == entity.soldCardsCount &&
                            prev.totalCardsCount == entity.totalCardsCount &&
                            prev.totalBytesConsumed == entity.totalBytesConsumed &&
                            (prev.packageBreakdownJson == entity.packageBreakdownJson || entity.packageBreakdownJson.isBlank())
                        ) {
                            null
                        } else if (prev != null && prev.lastUpdatedTimestamp > entity.lastUpdatedTimestamp && prevHasData) {
                            null
                        } else {
                            entity
                        }
                    }
                    if (toSave.isNotEmpty()) {
                        dao.insertOrUpdateMonthlyProfitRecords(toSave)
                    }
                    latestSummary = latestSummary.copy(monthlyProfitsCount = cloudMonths.size)
                    markSynced(uid)
                }
        }

        scope.launch {
            cloudRepo.observeBatchHistory(uid)
                .catch { handleStreamError(it) }
                .collect { cloudBatches ->
                    val existing = dao.getAllBatches().first().associateBy { it.batchId }
                    val localCards = dao.getAllLocalCardsSync()
                    cloudBatches.forEach { cb ->
                        val cloudCardsJson = RouterCacheManager.decompressTextIfGzip(cb.cardsJson)
                        val localMatch = existing[cb.batchId]
                        if (localMatch == null) {
                            val matchedNames = if (cloudCardsJson.isBlank()) {
                                localCards
                                    .filter { it.comment.equals(cb.batchId, ignoreCase = true) || it.comment.equals(cb.name, ignoreCase = true) }
                                    .map { it.name }
                            } else emptyList()
                            val resolvedCardsJson = cloudCardsJson.ifBlank {
                                if (matchedNames.isNotEmpty()) {
                                    JSONArray().apply { matchedNames.forEach { put(it) } }.toString()
                                } else ""
                            }
                            val resolvedRouterIp = cb.routerIp.ifBlank {
                                localCards.firstOrNull {
                                    it.comment.equals(cb.batchId, ignoreCase = true) || it.comment.equals(cb.name, ignoreCase = true)
                                }?.routerIp.orEmpty()
                            }
                            val inserted = BatchHistoryEntity(
                                batchId = cb.batchId,
                                name = cb.name,
                                profileName = cb.profileName,
                                cardCount = cb.cardCount.toInt(),
                                price = cb.price,
                                createdAt = cb.localCreatedAt,
                                cardsJson = resolvedCardsJson,
                                routerIp = resolvedRouterIp
                            )
                            dao.insertBatch(inserted)
                            syncedBatchHashes[cb.batchId] = inserted.cloudHash()
                        } else {
                            val needsBackfill = (localMatch.cardsJson.isBlank() && cloudCardsJson.isNotBlank()) ||
                                (localMatch.routerIp.isBlank() && cb.routerIp.isNotBlank())
                            if (needsBackfill) {
                                val updated = localMatch.copy(
                                    cardsJson = localMatch.cardsJson.ifBlank { cloudCardsJson },
                                    routerIp = localMatch.routerIp.ifBlank { cb.routerIp }
                                )
                                dao.insertBatch(updated)
                                syncedBatchHashes[cb.batchId] = updated.cloudHash()
                            } else {
                                syncedBatchHashes[cb.batchId] = localMatch.cloudHash()
                            }
                        }
                    }
                    latestSummary = latestSummary.copy(batchHistoryCount = cloudBatches.size)
                    markSynced(uid)
                }
        }

        scope.launch {
            cloudRepo.observeRouterInventories(uid)
                .catch { handleStreamError(it) }
                .collect { cloudInventories ->
                    val extraCardsByDocId = mutableMapOf<String, List<HotspotCard>>()
                    cloudInventories.forEach { inv ->
                        val docId = inv.id.ifBlank { inv.routerKey }
                        if (inv.chunkCount > 1L && docId.isNotBlank()) {
                            val chunks = cloudRepo.fetchInventoryChunks(uid, docId)
                            if (chunks.isNotEmpty()) {
                                extraCardsByDocId[docId] = chunks.flatMap { chunk ->
                                    RouterCacheManager.parseCardsJson(chunk.cardsJson)
                                }
                            }
                        }
                    }
                    mergeRouterInventories(cloudInventories, extraCardsByDocId)
                    latestSummary = latestSummary.copy(routerInventoriesCount = cloudInventories.size)
                    markSynced(uid)
                }
        }

        scope.launch {
            cloudRepo.observeSessionArchive(uid)
                .catch { handleStreamError(it) }
                .collect { cloudSessions ->
                    mergeSessionArchive(cloudSessions)
                    latestSummary = latestSummary.copy(sessionArchiveCount = cloudSessions.size)
                    markSynced(uid)
                }
        }

        scope.launch {
            cloudRepo.observeUserLoginHistory(uid)
                .catch { handleStreamError(it) }
                .collect { cloudHistory ->
                    mergeUserLoginHistory(cloudHistory)
                    latestSummary = latestSummary.copy(loginHistoryCount = cloudHistory.size)
                    markSynced(uid)
                }
        }

        scope.launch {
            cloudRepo.observeRouterErrorLogs(uid)
                .catch { handleStreamError(it) }
                .collect { cloudErrors ->
                    mergeRouterErrorLogs(cloudErrors)
                    latestSummary = latestSummary.copy(routerErrorsCount = cloudErrors.size)
                    markSynced(uid)
                }
        }

        scope.launch {
            cloudRepo.observeSystemEventLogs(uid)
                .catch { handleStreamError(it) }
                .collect { cloudEvents ->
                    mergeSystemEventLogs(cloudEvents)
                    latestSummary = latestSummary.copy(systemEventsCount = cloudEvents.size)
                    markSynced(uid)
                }
        }

        scope.launch {
            cloudRepo.observeRouterTasks(uid)
                .catch { handleStreamError(it) }
                .collect { cloudTasks ->
                    mergeRouterTasks(cloudTasks)
                    latestSummary = latestSummary.copy(routerTasksCount = cloudTasks.size)
                    markSynced(uid)
                }
        }
    }

    private suspend fun mergeSavedRouters(cloudRouters: List<CloudSavedRouter>, decryptScopeUid: String) {
        val dao = database.appDao()
        cloudRouters.forEach { cr ->
            if (cr.ipAddress.isBlank()) return@forEach
            val isPlatform = cr.platformMode || cr.connectionKind == "WEB_PORTAL" || cr.connectionKind == "SESSION_EXTRACTED"
            val existing = dao.getSavedRouterByIpAndMode(cr.ipAddress, isPlatform)
            val plainCloudPass = LocalSecretCipher.decryptFromCloud(cr.password, decryptScopeUid)
            val resolvedEncryptedLocalPass = if (plainCloudPass.isNotBlank()) {
                LocalSecretCipher.encryptLocal(plainCloudPass)
            } else {
                existing?.password.orEmpty()
            }
            if (existing == null || cr.lastConnectedTime > existing.lastConnectedTime || cr.inventorySyncedAt > existing.inventorySyncedAt ||
                (plainCloudPass.isNotBlank() && LocalSecretCipher.decryptLocal(existing.password).isBlank())
            ) {
                val mergedEntity = SavedRouterEntity(
                    id = existing?.id ?: 0L,
                    name = cr.name.ifBlank { cr.ipAddress },
                    ipAddress = cr.ipAddress,
                    port = cr.port.toInt().coerceIn(1, 65535),
                    username = cr.username,
                    password = resolvedEncryptedLocalPass,
                    useHttps = cr.useHttps,
                    lastConnectedTime = maxOf(cr.lastConnectedTime, existing?.lastConnectedTime ?: 0L),
                    connectionKind = if (isPlatform) cr.connectionKind.ifBlank { "WEB_PORTAL" } else "AUTO_MIKROTIK",
                    platformBaseUrl = if (isPlatform) cr.platformBaseUrl.ifBlank { existing?.platformBaseUrl ?: "" } else "",
                    platformEndpointsJson = if (isPlatform) cr.platformEndpointsJson.ifBlank { existing?.platformEndpointsJson ?: "" } else "",
                    isPlatformMode = isPlatform,
                    inventorySyncedAt = maxOf(cr.inventorySyncedAt, existing?.inventorySyncedAt ?: 0L)
                )
                dao.insertSavedRouter(mergedEntity)
                syncedRouterHashes["${cr.ipAddress}|$isPlatform"] = mergedEntity.cloudHash()
            } else {
                syncedRouterHashes["${cr.ipAddress}|$isPlatform"] = existing.cloudHash()
            }
        }
    }

    private suspend fun mergeRouterInventories(
        cloudInventories: List<CloudRouterInventory>,
        extraCardsByDocId: Map<String, List<HotspotCard>> = emptyMap()
    ) {
        val ctx = appContext ?: return
        val dao = database.appDao()
        var changed = false
        cloudInventories.forEach { inv ->
            if (inv.routerIp.isBlank()) return@forEach
            val isPlatform = inv.routerKey.startsWith("inv_p_") ||
                inv.connectionKind == "WEB_PORTAL" ||
                inv.connectionKind == "SESSION_EXTRACTED"
            val localSnap = RouterCacheManager.loadSnapshot(ctx, inv.routerIp, isPlatform)
            val localTs = localSnap?.timestamp ?: 0L
            if (localSnap == null || inv.snapshotTimestamp > localTs + 1500L) {
                val docKey = inv.id.ifBlank { inv.routerKey }
                val primaryCards = RouterCacheManager.parseCardsJson(inv.cardsJson)
                val overflowCards = extraCardsByDocId[docKey].orEmpty()
                val cards = if (overflowCards.isEmpty()) primaryCards else (primaryCards + overflowCards)
                val profiles = RouterCacheManager.parseProfilesJson(inv.profilesJson)
                val nodes = RouterCacheManager.parseNodesJson(inv.nodesJson)
                val servers = RouterCacheManager.parseServersJson(inv.serversJson)
                val resource = RouterCacheManager.parseResourceJson(inv.resourceJson)

                RouterCacheManager.saveSnapshot(
                    context = ctx,
                    ipAddress = inv.routerIp,
                    routerName = inv.routerName.ifBlank { inv.routerIp },
                    resource = resource,
                    routerBoard = RouterBoardInfo(),
                    cards = cards,
                    profiles = profiles,
                    activeUsers = localSnap?.activeUsers ?: emptyList(),
                    servers = servers,
                    nodes = nodes,
                    logs = localSnap?.logs ?: emptyList(),
                    ipBindings = localSnap?.ipBindings ?: emptyList(),
                    isDemo = false,
                    timestampOverride = inv.snapshotTimestamp.coerceAtLeast(1L),
                    isPlatformMode = isPlatform
                )

                if (nodes.isNotEmpty()) {
                    val nodeEntities = nodes.map { NetworkNodeEntity.fromNetworkNode(it, inv.routerIp) }
                    dao.insertOrUpdateNetworkNodes(nodeEntities)
                }
                if (cards.isNotEmpty()) {
                    val existingLocalMap = dao.getLocalCardsByRouterSync(inv.routerIp).associateBy { it.name }
                    val entities = cards.mapNotNull { c ->
                        val cleanName = c.name.trim()
                        if (cleanName.isBlank()) return@mapNotNull null
                        val prev = existingLocalMap[cleanName]
                        val merged = c.copy(
                            name = cleanName,
                            password = c.password.ifBlank { prev?.password ?: "" },
                            profile = c.profile.ifBlank { prev?.profile ?: "default" },
                            comment = c.comment.ifBlank { prev?.comment ?: "" },
                            limitUptime = c.limitUptime.ifBlank { prev?.limitUptime ?: "" },
                            limitBytesTotal = maxOf(c.limitBytesTotal, prev?.limitBytesTotal ?: 0L),
                            bytesIn = maxOf(c.bytesIn, prev?.bytesIn ?: 0L),
                            bytesOut = maxOf(c.bytesOut, prev?.bytesOut ?: 0L),
                            uptime = c.uptime.ifBlank { prev?.uptime ?: "0s" },
                            price = c.price.ifBlank { prev?.price ?: "" },
                            cardType = c.cardType.ifBlank { prev?.cardType ?: "hotspot" }
                        )
                        LocalCardEntity.fromHotspotCard(
                            card = merged,
                            existingCreatedTs = prev?.createdTimestamp,
                            source = "cloud_sync",
                            routerIp = inv.routerIp
                        ).copy(lastSyncTimestamp = inv.snapshotTimestamp.coerceAtLeast(System.currentTimeMillis()))
                    }
                    entities.chunked(500).forEach { chunk ->
                        dao.insertOrUpdateLocalCards(chunk)
                    }

                    // Backfill batch history cardsJson if restored from cloud without card names
                    val batches = dao.getAllBatches().first()
                    batches.filter { it.cardsJson.isBlank() }.forEach { batch ->
                        val matching = cards.filter {
                            it.comment.equals(batch.batchId, ignoreCase = true) ||
                                it.comment.equals(batch.name, ignoreCase = true)
                        }.map { it.name }
                        if (matching.isNotEmpty()) {
                            val arr = JSONArray().apply { matching.forEach { put(it) } }
                            dao.insertBatch(batch.copy(cardsJson = arr.toString(), routerIp = inv.routerIp))
                        }
                    }
                }
                if (inv.platformBaseUrl.isNotBlank()) {
                    val existingMeta = WebPortalCacheManager.loadMeta(ctx, inv.routerIp)
                    if (existingMeta == null) {
                        WebPortalCacheManager.saveMeta(
                            ctx,
                            CachedPortalMeta(
                                host = inv.routerIp,
                                serverName = inv.routerName.ifBlank { inv.routerIp },
                                baseUrl = inv.platformBaseUrl,
                                lastVisitedUrl = inv.platformBaseUrl,
                                isAplusWifi = inv.platformBaseUrl.contains("apluswifi.com", ignoreCase = true),
                                isMikroTikWebFig = false,
                                lastSavedTime = inv.snapshotTimestamp
                            )
                        )
                    }
                }
                dao.updateSavedRouterInventorySyncedAtByMode(inv.routerIp, isPlatform, inv.snapshotTimestamp)
                changed = true
            }
        }
        if (changed) {
            _inventorySyncRevision.value += 1
        }
    }

    private suspend fun mergePosAgents(cloudAgents: List<CloudPosAgent>) {
        val dao = database.appDao()
        val localAgents = dao.getAllPosAgentsSync()
        val byId = localAgents.associateBy { it.id }
        val byName = localAgents.associateBy { it.name.trim().lowercase() }
        cloudAgents.forEach { ca ->
            val match = (if (ca.localId > 0L) byId[ca.localId] else null)
                ?: byName[ca.name.trim().lowercase()]
            if (match == null) {
                val entity = PosAgentEntity(
                    id = if (ca.localId > 0L && !byId.containsKey(ca.localId)) ca.localId else 0L,
                    name = ca.name,
                    phone = ca.phone,
                    location = ca.location,
                    discountPercent = ca.discountPercent,
                    createdAt = ca.localCreatedAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
                    notes = ca.notes
                )
                val insertedId = dao.insertPosAgent(entity)
                syncedAgentHashes[insertedId] = entity.copy(id = insertedId).cloudHash()
            } else if (match.phone != ca.phone || match.location != ca.location || abs(match.discountPercent - ca.discountPercent) > 0.01) {
                val updated = match.copy(
                    name = ca.name,
                    phone = ca.phone,
                    location = ca.location,
                    discountPercent = ca.discountPercent,
                    notes = ca.notes
                )
                dao.insertPosAgent(updated)
                syncedAgentHashes[updated.id] = updated.cloudHash()
            } else {
                syncedAgentHashes[match.id] = match.cloudHash()
            }
        }
    }

    private suspend fun mergePosPayments(cloudPayments: List<CloudPosPayment>) {
        val dao = database.appDao()
        val localAgents = dao.getAllPosAgentsSync()
        val agentsById = localAgents.associateBy { it.id }
        val agentsByName = localAgents.associateBy { it.name.trim().lowercase() }
        val existingPayments = dao.getAllPosPayments().first()
        val existingByKey = existingPayments.associateBy { "${it.agentName.trim().lowercase()}|${it.amount}|${it.paymentDate}" }

        cloudPayments.forEach { cp ->
            val key = "${cp.agentName.trim().lowercase()}|${cp.amount}|${cp.paymentDate}"
            val existingMatch = existingByKey[key]
            if (existingMatch != null) {
                syncedPaymentHashes[existingMatch.id] = existingMatch.cloudHash()
                return@forEach
            }
            val targetAgent = agentsById[cp.agentLocalId] ?: agentsByName[cp.agentName.trim().lowercase()] ?: return@forEach
            val entity = PosPaymentEntity(
                id = 0L,
                agentId = targetAgent.id,
                agentName = targetAgent.name,
                amount = cp.amount,
                paymentDate = cp.paymentDate,
                paymentNote = cp.paymentNote
            )
            val insertedId = dao.insertPosPayment(entity)
            syncedPaymentHashes[insertedId] = entity.copy(id = insertedId).cloudHash()
        }
    }

    private suspend fun mergePosAssignments(cloudAssignments: List<CloudPosCardAssignment>) {
        val dao = database.appDao()
        val localAgents = dao.getAllPosAgentsSync()
        val agentsById = localAgents.associateBy { it.id }
        val agentsByName = localAgents.associateBy { it.name.trim().lowercase() }
        val existingByCard = dao.getAllCardAssignments().first().associateBy { it.cardName }
        val toInsert = mutableListOf<PosCardAssignmentEntity>()
        val soldByTimestamp = mutableMapOf<Long, MutableList<String>>()

        for (ca in cloudAssignments) {
            val existing = existingByCard[ca.cardName]
            if (existing != null) {
                val mergedExisting = if (!existing.isSold && ca.sold) {
                    val ts = ca.soldAt.takeIf { it > 0L } ?: System.currentTimeMillis()
                    soldByTimestamp.getOrPut(ts) { mutableListOf() }.add(ca.cardName)
                    existing.copy(isSold = true, soldAt = ts)
                } else existing
                syncedAssignmentHashes["${mergedExisting.agentId}|${mergedExisting.cardName}"] = mergedExisting.cloudHash()
                continue
            }
            val targetAgent = agentsById[ca.agentLocalId] ?: agentsByName[ca.agentName.trim().lowercase()] ?: continue
            val entity = PosCardAssignmentEntity(
                id = 0L,
                agentId = targetAgent.id,
                agentName = targetAgent.name,
                cardName = ca.cardName,
                batchId = ca.batchId,
                profileName = ca.profileName,
                priceAmount = ca.priceAmount,
                discountPercent = ca.discountPercent,
                assignedAt = ca.assignedAt,
                isSold = ca.sold,
                soldAt = ca.soldAt
            )
            toInsert.add(entity)
            syncedAssignmentHashes["${entity.agentId}|${entity.cardName}"] = entity.cloudHash()
        }
        soldByTimestamp.forEach { (soldAt, cardNames) ->
            cardNames.chunked(500).forEach { chunk ->
                dao.markCardsAsSoldBatch(chunk, soldAt)
            }
        }
        if (toInsert.isNotEmpty()) {
            toInsert.chunked(500).forEach { chunk ->
                dao.insertCardAssignments(chunk)
            }
        }
    }

    private suspend fun mergeSessionArchive(cloudSessions: List<CloudSessionArchive>) {
        val dao = database.appDao()
        val existingById = dao.getRecentArchivedSessionsSync(250).associateBy { it.sessionId }
        val toSave = mutableListOf<SessionArchiveEntity>()
        cloudSessions.forEach { cs ->
            if (cs.sessionId.isBlank()) return@forEach
            val prev = existingById[cs.sessionId]
            val incoming = SessionArchiveEntity(
                sessionId = cs.sessionId,
                username = cs.username,
                ipAddress = cs.ipAddress,
                macAddress = cs.macAddress,
                isOnline = cs.online,
                loginTime = cs.loginTime,
                logoutTime = cs.logoutTime,
                duration = cs.duration,
                bytesIn = cs.bytesIn,
                bytesOut = cs.bytesOut,
                totalBytes = cs.totalBytes,
                terminateReason = cs.terminateReason,
                profile = cs.profile,
                price = cs.price,
                nodeName = cs.nodeName,
                deviceModel = cs.deviceModel,
                deviceBrand = cs.deviceBrand,
                deviceCategory = cs.deviceCategory,
                packageLimitBytes = cs.packageLimitBytes,
                isQuotaExhausted = cs.quotaExhausted,
                timestamp = cs.localTimestamp
            )
            syncedSessionHashes[incoming.sessionId] = incoming.cloudHash()
            if (prev == null || cs.localTimestamp > prev.timestamp || (!cs.online && prev.isOnline)) {
                toSave.add(incoming)
            }
        }
        if (toSave.isNotEmpty()) {
            toSave.chunked(200).forEach { dao.insertOrUpdateSessions(it) }
        }
    }

    private suspend fun mergeUserLoginHistory(cloudEntries: List<CloudUserLoginHistory>) {
        val dao = database.appDao()
        val existing = dao.getRecentLoginHistorySync(200)
        val existingByKey = existing.associateBy { "${it.timestamp}|${it.username.lowercase()}" }
        val toSave = mutableListOf<UserLoginHistoryEntity>()
        cloudEntries.forEach { ch ->
            if (ch.username.isBlank()) return@forEach
            val key = "${ch.localTimestamp}|${ch.username.lowercase()}"
            val prev = existingByKey[key]
            val entity = UserLoginHistoryEntity(
                id = prev?.id ?: 0L,
                username = ch.username,
                loginTime = ch.loginTime,
                logoutTime = ch.logoutTime,
                duration = ch.duration,
                bytesIn = ch.bytesIn,
                bytesOut = ch.bytesOut,
                totalBytes = ch.totalBytes,
                ipAddress = ch.ipAddress,
                macAddress = ch.macAddress,
                deviceModel = ch.deviceModel,
                deviceBrand = ch.deviceBrand,
                deviceCategory = ch.deviceCategory,
                nodeName = ch.nodeName,
                profile = ch.profile,
                price = ch.price,
                terminateReason = ch.terminateReason,
                packageLimitBytes = ch.packageLimitBytes,
                timestamp = ch.localTimestamp
            )
            syncedLoginHistoryKeys[key] = entity.cloudHash()
            if (prev == null || (prev.logoutTime == "متصل الآن" && ch.logoutTime != "متصل الآن")) {
                toSave.add(entity)
            }
        }
        if (toSave.isNotEmpty()) {
            toSave.chunked(150).forEach { dao.insertOrUpdateLoginHistories(it) }
        }
    }

    private suspend fun mergeRouterErrorLogs(cloudLogs: List<CloudRouterErrorLog>) {
        val dao = database.appDao()
        val existingKeys = dao.getRecentErrorLogsSync(100)
            .map { "${it.timestamp}|${it.operation}" }
            .toSet()
        val toSave = mutableListOf<RouterErrorLogEntity>()
        cloudLogs.forEach { cl ->
            val key = "${cl.localTimestamp}|${cl.operation}"
            syncedErrorLogKeys[key] = true
            if (!existingKeys.contains(key)) {
                toSave.add(
                    RouterErrorLogEntity(
                        timestamp = cl.localTimestamp,
                        operation = cl.operation,
                        errorMessage = cl.errorMessage,
                        details = cl.details
                    )
                )
            }
        }
        if (toSave.isNotEmpty()) {
            dao.insertOrUpdateErrorLogs(toSave)
        }
    }

    private suspend fun mergeSystemEventLogs(cloudEvents: List<CloudSystemEventLog>) {
        val dao = database.appDao()
        val existingKeys = dao.getRecentSystemEventLogsSync(200)
            .map { "${it.timestamp}|${it.actionType}|${it.targetName}" }
            .toSet()
        val toSave = mutableListOf<SystemEventLogEntity>()
        cloudEvents.forEach { ce ->
            val key = "${ce.localTimestamp}|${ce.actionType}|${ce.targetName}"
            syncedSystemEventKeys[key] = true
            if (!existingKeys.contains(key)) {
                toSave.add(
                    SystemEventLogEntity(
                        timestamp = ce.localTimestamp,
                        actionType = ce.actionType,
                        targetType = ce.targetType,
                        targetName = ce.targetName,
                        description = ce.description,
                        operatorUsername = ce.operatorUsername,
                        routerIp = ce.routerIp,
                        status = ce.status,
                        details = ce.details
                    )
                )
            }
        }
        if (toSave.isNotEmpty()) {
            dao.insertOrUpdateSystemEventLogs(toSave)
        }
    }

    private suspend fun mergeRouterTasks(cloudTasks: List<CloudRouterTask>) {
        val dao = database.appDao()
        val existingByKey = dao.getRecentRouterTasksSync(150)
            .associateBy { "${it.createdAt}|${it.taskType}|${it.cardName}" }
        val toSave = mutableListOf<RouterTaskEntity>()
        cloudTasks.forEach { ct ->
            val key = "${ct.localCreatedAt}|${ct.taskType}|${ct.cardName}"
            val prev = existingByKey[key]
            val incoming = RouterTaskEntity(
                id = prev?.id ?: 0L,
                taskType = ct.taskType,
                cardId = ct.cardId,
                cardName = ct.cardName,
                payloadJson = ct.payloadJson,
                createdAt = ct.localCreatedAt,
                retryCount = ct.retryCount.toInt(),
                maxRetries = ct.maxRetries.toInt().coerceAtLeast(1),
                nextAttemptTimestamp = ct.nextAttemptTimestamp,
                status = ct.status,
                lastError = ct.lastError.ifBlank { null },
                routerIp = ct.routerIp,
                targetMode = ct.targetMode,
                actorUid = ct.actorUid,
                actorName = ct.actorName
            )
            syncedTaskHashes[key] = incoming.cloudHash()
            val shouldApply = prev == null ||
                (ct.status == RouterTaskEntity.STATUS_COMPLETED && prev.status != RouterTaskEntity.STATUS_COMPLETED) ||
                (ct.retryCount.toInt() > prev.retryCount)
            if (shouldApply) {
                toSave.add(incoming)
            }
        }
        if (toSave.isNotEmpty()) {
            dao.insertOrUpdateTasks(toSave)
        }
    }

    private suspend fun pushAllLocalToCloudInternal(): Result<CloudSyncSummary> {
        val uid = activeUserId ?: return Result.failure(IllegalStateException("Signed out"))
        if (Firebase.auth.currentUser?.uid != uid) {
            return Result.failure(IllegalStateException("Auth session mismatch"))
        }
        val dao = database.appDao()
        return try {
            val routers = dao.getAllSavedRouters().first()
            routers.forEach { router ->
                val isPlatform = router.isPlatformMode || router.connectionKind == "WEB_PORTAL" || router.connectionKind == "SESSION_EXTRACTED"
                val key = "${router.ipAddress}|$isPlatform"
                val hash = router.cloudHash()
                if (syncedRouterHashes[key] != hash) {
                    if (cloudRepo.syncSavedRouter(router).isSuccess) {
                        syncedRouterHashes[key] = hash
                    }
                }
            }

            val agents = dao.getAllPosAgentsSync()
            agents.forEach { agent ->
                val hash = agent.cloudHash()
                if (syncedAgentHashes[agent.id] != hash) {
                    if (cloudRepo.syncPosAgent(agent).isSuccess) {
                        syncedAgentHashes[agent.id] = hash
                    }
                }
            }

            val payments = dao.getAllPosPayments().first()
            payments.forEach { payment ->
                val hash = payment.cloudHash()
                if (syncedPaymentHashes[payment.id] != hash) {
                    if (cloudRepo.syncPosPayment(payment).isSuccess) {
                        syncedPaymentHashes[payment.id] = hash
                    }
                }
            }

            val assignments = dao.getAllCardAssignments().first()
            val changedAssignments = assignments.filter { a ->
                syncedAssignmentHashes["${a.agentId}|${a.cardName}"] != a.cloudHash()
            }
            if (changedAssignments.isNotEmpty()) {
                if (cloudRepo.syncPosCardAssignments(changedAssignments).isSuccess) {
                    changedAssignments.forEach { a ->
                        syncedAssignmentHashes["${a.agentId}|${a.cardName}"] = a.cloudHash()
                    }
                }
            }

            val pricings = dao.getAllPackagePricingsSync()
            pricings.forEach { pricing ->
                val hash = pricing.cloudHash()
                if (syncedPricingHashes[pricing.profileName] != hash) {
                    if (cloudRepo.syncPackagePricing(pricing).isSuccess) {
                        syncedPricingHashes[pricing.profileName] = hash
                    }
                }
            }

            val monthlyRecords = dao.getAllMonthlyProfitRecordsSync()
            val changedMonths = monthlyRecords.filter { syncedMonthHashes[it.monthKey] != it.cloudHash() }
            if (changedMonths.isNotEmpty()) {
                if (cloudRepo.syncMonthlyProfitEntities(changedMonths).isSuccess) {
                    changedMonths.forEach { syncedMonthHashes[it.monthKey] = it.cloudHash() }
                }
            }

            val batches = dao.getAllBatches().first()
            batches.forEach { batch ->
                val hash = batch.cloudHash()
                if (syncedBatchHashes[batch.batchId] != hash) {
                    if (cloudRepo.syncBatchHistory(batch).isSuccess) {
                        syncedBatchHashes[batch.batchId] = hash
                    }
                }
            }

            val snapshots = appContext?.let { RouterCacheManager.getAllCachedSnapshots(it) }.orEmpty()
            val routerByIp = routers.groupBy { it.ipAddress }
            var invPushed = 0
            snapshots.forEach { snap ->
                if (!snap.isDemo && snap.ipAddress.isNotBlank()) {
                    val savedMeta = routerByIp[snap.ipAddress]?.firstOrNull { it.isPlatformMode == snap.isPlatformMode }
                        ?: routerByIp[snap.ipAddress]?.firstOrNull()
                    val isPlatform = snap.isPlatformMode || (savedMeta?.let {
                        it.isPlatformMode || it.connectionKind == "WEB_PORTAL" || it.connectionKind == "SESSION_EXTRACTED"
                    } ?: false)
                    if (savedMeta == null || snap.timestamp > savedMeta.inventorySyncedAt) {
                        val res = cloudRepo.syncRouterInventory(
                            snapshot = snap,
                            connectionKind = savedMeta?.connectionKind ?: if (isPlatform) "WEB_PORTAL" else "AUTO_MIKROTIK",
                            platformBaseUrl = if (isPlatform) savedMeta?.platformBaseUrl.orEmpty() else "",
                            platformEndpointsJson = if (isPlatform) savedMeta?.platformEndpointsJson.orEmpty() else "",
                            isPlatformMode = isPlatform
                        )
                        if (res.isSuccess) {
                            dao.updateSavedRouterInventorySyncedAtByMode(snap.ipAddress, isPlatform, snap.timestamp)
                        }
                    }
                    invPushed++
                }
            }

            val sessions = dao.getRecentArchivedSessionsSync(200)
            val changedSessions = sessions.filter { syncedSessionHashes[it.sessionId] != it.cloudHash() }
            if (changedSessions.isNotEmpty() && cloudRepo.syncSessionArchives(changedSessions).isSuccess) {
                changedSessions.forEach { syncedSessionHashes[it.sessionId] = it.cloudHash() }
            }

            val loginHistories = dao.getRecentLoginHistorySync(150)
            val changedLogins = loginHistories.filter {
                val key = "${it.timestamp}|${it.username.lowercase()}"
                syncedLoginHistoryKeys[key] != it.cloudHash()
            }
            if (changedLogins.isNotEmpty() && cloudRepo.syncUserLoginHistories(changedLogins).isSuccess) {
                changedLogins.forEach {
                    syncedLoginHistoryKeys["${it.timestamp}|${it.username.lowercase()}"] = it.cloudHash()
                }
            }

            val errorLogs = dao.getRecentErrorLogsSync(50)
            val changedErrors = errorLogs.filter { syncedErrorLogKeys["${it.timestamp}|${it.operation}"] != true }
            if (changedErrors.isNotEmpty() && cloudRepo.syncRouterErrorLogs(changedErrors).isSuccess) {
                changedErrors.forEach { syncedErrorLogKeys["${it.timestamp}|${it.operation}"] = true }
            }

            val eventLogs = dao.getRecentSystemEventLogsSync(100)
            val changedEvents = eventLogs.filter {
                syncedSystemEventKeys["${it.timestamp}|${it.actionType}|${it.targetName}"] != true
            }
            if (changedEvents.isNotEmpty() && cloudRepo.syncSystemEventLogs(changedEvents).isSuccess) {
                changedEvents.forEach {
                    syncedSystemEventKeys["${it.timestamp}|${it.actionType}|${it.targetName}"] = true
                }
            }

            val tasks = dao.getRecentRouterTasksSync(100)
            val changedTasks = tasks.filter {
                syncedTaskHashes["${it.createdAt}|${it.taskType}|${it.cardName}"] != it.cloudHash()
            }
            if (changedTasks.isNotEmpty() && cloudRepo.syncRouterTasks(changedTasks).isSuccess) {
                changedTasks.forEach {
                    syncedTaskHashes["${it.createdAt}|${it.taskType}|${it.cardName}"] = it.cloudHash()
                }
            }

            val summary = CloudSyncSummary(
                savedRoutersCount = routers.size,
                routerInventoriesCount = maxOf(invPushed, latestSummary.routerInventoriesCount),
                posAgentsCount = agents.size,
                posPaymentsCount = payments.size,
                posAssignmentsCount = assignments.size,
                packagePricingsCount = pricings.size,
                monthlyProfitsCount = monthlyRecords.size,
                batchHistoryCount = batches.size,
                sessionArchiveCount = maxOf(sessions.size, latestSummary.sessionArchiveCount),
                loginHistoryCount = maxOf(loginHistories.size, latestSummary.loginHistoryCount),
                systemEventsCount = maxOf(eventLogs.size, latestSummary.systemEventsCount),
                routerErrorsCount = maxOf(errorLogs.size, latestSummary.routerErrorsCount),
                routerTasksCount = maxOf(tasks.size, latestSummary.routerTasksCount),
                lastSyncedAtMs = System.currentTimeMillis()
            )
            latestSummary = summary
            Result.success(summary)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun pushSavedRouter(router: SavedRouterEntity) {
        val uid = activeUserId ?: return
        if (activeWorkspaceOwnerUid != null) return
        val scope = activeScope ?: return
        scope.launch {
            val isPlatform = router.isPlatformMode || router.connectionKind == "WEB_PORTAL" || router.connectionKind == "SESSION_EXTRACTED"
            if (cloudRepo.syncSavedRouter(router).isSuccess) {
                syncedRouterHashes["${router.ipAddress}|$isPlatform"] = router.cloudHash()
            }
            if (workspaceRepo != null && cachedWorkspaceMembers.isNotEmpty()) {
                val snap = appContext?.let { RouterCacheManager.loadSnapshot(it, router.ipAddress, isPlatform) }
                workspaceRepo.publishSharedRouterAndInventory(uid, router, snap, cachedWorkspaceMembers)
            }
        }
    }

    fun deleteSavedRouter(router: SavedRouterEntity) {
        if (activeWorkspaceOwnerUid != null) return
        val scope = activeScope ?: return
        scope.launch {
            val isPlatform = router.isPlatformMode || router.connectionKind == "WEB_PORTAL" || router.connectionKind == "SESSION_EXTRACTED"
            cloudRepo.deleteSavedRouter(router)
            cloudRepo.deleteRouterInventory(router.ipAddress, isPlatform)
            syncedRouterHashes.remove("${router.ipAddress}|$isPlatform")
        }
    }

    fun pushRouterInventory(
        snapshot: RouterSnapshot,
        connectionKind: String = "AUTO_MIKROTIK",
        platformBaseUrl: String = "",
        platformEndpointsJson: String = "",
        isPlatformMode: Boolean = (connectionKind == "WEB_PORTAL" || connectionKind == "SESSION_EXTRACTED")
    ) {
        val uid = activeUserId ?: return
        if (activeWorkspaceOwnerUid != null) return
        val scope = activeScope ?: return
        if (snapshot.isDemo || snapshot.ipAddress.isBlank()) return
        scope.launch {
            val res = cloudRepo.syncRouterInventory(
                snapshot = snapshot,
                connectionKind = connectionKind,
                platformBaseUrl = platformBaseUrl,
                platformEndpointsJson = platformEndpointsJson,
                isPlatformMode = isPlatformMode
            )
            if (res.isSuccess) {
                database.appDao().updateSavedRouterInventorySyncedAtByMode(snapshot.ipAddress, isPlatformMode, snapshot.timestamp)
            }
            if (workspaceRepo != null && cachedWorkspaceMembers.isNotEmpty()) {
                val savedRouter = database.appDao().getSavedRouterByIpAndMode(snapshot.ipAddress, isPlatformMode)
                    ?: database.appDao().getSavedRouterByIp(snapshot.ipAddress)
                if (savedRouter != null) {
                    workspaceRepo.publishSharedRouterAndInventory(uid, savedRouter, snapshot, cachedWorkspaceMembers)
                }
            }
        }
    }

    fun publishAllSharedRoutersForTeam(ownerUid: String, members: List<CloudWorkspaceMember>) {
        cachedWorkspaceMembers = members
        if (activeWorkspaceOwnerUid != null || members.isEmpty()) return
        val scope = activeScope ?: return
        val repo = workspaceRepo ?: return
        scope.launch {
            val dao = database.appDao()
            val routers = dao.getAllSavedRouters().first()
            routers.forEach { router ->
                val isPlatform = router.isPlatformMode || router.connectionKind == "WEB_PORTAL" || router.connectionKind == "SESSION_EXTRACTED"
                val snap = appContext?.let { RouterCacheManager.loadSnapshot(it, router.ipAddress, isPlatform) }
                repo.publishSharedRouterAndInventory(ownerUid, router, snap, members)
            }
        }
    }

    fun pushPosAgent(agent: PosAgentEntity) {
        val scope = activeScope ?: return
        scope.launch {
            if (cloudRepo.syncPosAgent(agent).isSuccess) {
                syncedAgentHashes[agent.id] = agent.cloudHash()
            }
        }
    }

    fun deletePosAgent(agentId: Long) {
        val scope = activeScope ?: return
        scope.launch {
            cloudRepo.deletePosAgent(agentId)
            syncedAgentHashes.remove(agentId)
        }
    }

    fun pushPosPayment(payment: PosPaymentEntity) {
        val scope = activeScope ?: return
        scope.launch {
            if (cloudRepo.syncPosPayment(payment).isSuccess) {
                syncedPaymentHashes[payment.id] = payment.cloudHash()
            }
        }
    }

    fun deletePosPayment(paymentId: Long) {
        val scope = activeScope ?: return
        scope.launch {
            cloudRepo.deletePosPayment(paymentId)
            syncedPaymentHashes.remove(paymentId)
        }
    }

    fun pushPosAssignments(assignments: List<PosCardAssignmentEntity>) {
        val scope = activeScope ?: return
        if (assignments.isEmpty()) return
        scope.launch {
            if (cloudRepo.syncPosCardAssignments(assignments).isSuccess) {
                assignments.forEach { a ->
                    syncedAssignmentHashes["${a.agentId}|${a.cardName}"] = a.cloudHash()
                }
            }
        }
    }

    fun pushPackagePricing(pricing: PackagePricingEntity) {
        val scope = activeScope ?: return
        scope.launch {
            if (cloudRepo.syncPackagePricing(pricing).isSuccess) {
                syncedPricingHashes[pricing.profileName] = pricing.cloudHash()
            }
        }
    }

    fun pushMonthlySummaries(summaries: List<MonthlySalesSummary>) {
        val scope = activeScope ?: return
        if (summaries.isEmpty()) return
        scope.launch { cloudRepo.syncMonthlyProfits(summaries) }
    }

    fun pushBatchHistory(batch: BatchHistoryEntity) {
        val scope = activeScope ?: return
        scope.launch {
            if (cloudRepo.syncBatchHistory(batch).isSuccess) {
                syncedBatchHashes[batch.batchId] = batch.cloudHash()
            }
        }
    }

    fun deleteBatchHistory(batchId: String) {
        val scope = activeScope ?: return
        scope.launch {
            cloudRepo.deleteBatchHistory(batchId)
            syncedBatchHashes.remove(batchId)
        }
    }

    fun pushSystemEventLog(log: SystemEventLogEntity) {
        if (activeWorkspaceOwnerUid != null) return
        val scope = activeScope ?: return
        scope.launch {
            val key = "${log.timestamp}|${log.actionType}|${log.targetName}"
            if (syncedSystemEventKeys[key] != true && cloudRepo.syncSystemEventLogs(listOf(log)).isSuccess) {
                syncedSystemEventKeys[key] = true
            }
        }
    }

    fun pushRouterErrorLog(log: RouterErrorLogEntity) {
        if (activeWorkspaceOwnerUid != null) return
        val scope = activeScope ?: return
        scope.launch {
            val key = "${log.timestamp}|${log.operation}"
            if (syncedErrorLogKeys[key] != true && cloudRepo.syncRouterErrorLogs(listOf(log)).isSuccess) {
                syncedErrorLogKeys[key] = true
            }
        }
    }

    fun pushRouterTask(task: RouterTaskEntity) {
        if (activeWorkspaceOwnerUid != null) return
        val scope = activeScope ?: return
        scope.launch {
            val key = "${task.createdAt}|${task.taskType}|${task.cardName}"
            if (syncedTaskHashes[key] != task.cloudHash() && cloudRepo.syncRouterTasks(listOf(task)).isSuccess) {
                syncedTaskHashes[key] = task.cloudHash()
            }
        }
    }

    private companion object {
        const val TAG = "CloudSyncCoordinator"
    }
}
