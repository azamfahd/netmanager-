package com.example.data.cloud

import android.util.Log
import com.example.data.local.AppDatabase
import com.example.data.local.BatchHistoryEntity
import com.example.data.local.MonthlyProfitRecordEntity
import com.example.data.local.PackagePricingEntity
import com.example.data.local.PosAgentEntity
import com.example.data.local.PosCardAssignmentEntity
import com.example.data.local.PosPaymentEntity
import com.example.data.local.SavedRouterEntity
import com.example.data.model.MonthlySalesSummary
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

class CloudSyncCoordinator(
    private val cloudRepo: FirestoreCloudSyncRepository,
    private val database: AppDatabase
) {
    private val _syncUiState = MutableStateFlow<CloudSyncUiState>(CloudSyncUiState.SignedOut)
    val syncUiState: StateFlow<CloudSyncUiState> = _syncUiState.asStateFlow()

    private var activeScope: CoroutineScope? = null
    private var activeUserId: String? = null
    private var activeEmail: String = ""
    private var activeDisplayName: String = ""

    @Volatile
    private var latestSummary = CloudSyncSummary()

    fun start(userId: String, email: String, displayName: String) {
        if (userId.isBlank()) return
        if (activeUserId == userId && activeScope != null) return
        stop()

        activeUserId = userId
        activeEmail = email
        activeDisplayName = displayName.ifBlank { email.substringBefore("@").ifBlank { "مشرف الشبكة" } }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        activeScope = scope
        _syncUiState.value = CloudSyncUiState.Syncing

        scope.launch {
            cloudRepo.upsertUserProfile(activeEmail, activeDisplayName)
            pushAllLocalToCloudInternal()
        }

        attachListeners(scope, userId)
    }

    fun stop() {
        activeScope?.cancel()
        activeScope = null
        activeUserId = null
        _syncUiState.value = CloudSyncUiState.SignedOut
    }

    fun syncNow() {
        val uid = activeUserId ?: return
        val scope = activeScope ?: return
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
                    mergeSavedRouters(cloudRouters)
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
                            dao.insertPackagePricing(
                                PackagePricingEntity(
                                    profileName = cp.profileName,
                                    costPrice = cp.costPrice,
                                    salePrice = cp.salePrice,
                                    updatedAt = cp.localUpdatedAt.coerceAtLeast(System.currentTimeMillis())
                                )
                            )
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
                    val toSave = cloudMonths.mapNotNull { (entity, _) ->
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
                            prev.totalBytesConsumed == entity.totalBytesConsumed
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
                    cloudBatches.forEach { cb ->
                        if (!existing.containsKey(cb.batchId)) {
                            dao.insertBatch(
                                BatchHistoryEntity(
                                    batchId = cb.batchId,
                                    name = cb.name,
                                    profileName = cb.profileName,
                                    cardCount = cb.cardCount.toInt(),
                                    price = cb.price,
                                    createdAt = cb.localCreatedAt,
                                    cardsJson = ""
                                )
                            )
                        }
                    }
                    latestSummary = latestSummary.copy(batchHistoryCount = cloudBatches.size)
                    markSynced(uid)
                }
        }
    }

    private suspend fun mergeSavedRouters(cloudRouters: List<CloudSavedRouter>) {
        val dao = database.appDao()
        cloudRouters.forEach { cr ->
            if (cr.ipAddress.isBlank()) return@forEach
            val existing = dao.getSavedRouterByIp(cr.ipAddress)
            if (existing == null || cr.lastConnectedTime > existing.lastConnectedTime) {
                dao.insertSavedRouter(
                    SavedRouterEntity(
                        id = existing?.id ?: 0L,
                        name = cr.name.ifBlank { cr.ipAddress },
                        ipAddress = cr.ipAddress,
                        port = cr.port.toInt().coerceIn(1, 65535),
                        username = cr.username,
                        password = cr.password?.takeIf { it.isNotBlank() } ?: (existing?.password ?: ""),
                        useHttps = cr.useHttps,
                        lastConnectedTime = cr.lastConnectedTime
                    )
                )
            }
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
                dao.insertPosAgent(
                    PosAgentEntity(
                        id = if (ca.localId > 0L && !byId.containsKey(ca.localId)) ca.localId else 0L,
                        name = ca.name,
                        phone = ca.phone,
                        location = ca.location,
                        discountPercent = ca.discountPercent,
                        createdAt = ca.localCreatedAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        notes = ca.notes
                    )
                )
            } else if (match.phone != ca.phone || match.location != ca.location || abs(match.discountPercent - ca.discountPercent) > 0.01) {
                dao.insertPosAgent(
                    match.copy(
                        name = ca.name,
                        phone = ca.phone,
                        location = ca.location,
                        discountPercent = ca.discountPercent,
                        notes = ca.notes
                    )
                )
            }
        }
    }

    private suspend fun mergePosPayments(cloudPayments: List<CloudPosPayment>) {
        val dao = database.appDao()
        val localAgents = dao.getAllPosAgentsSync()
        val agentsById = localAgents.associateBy { it.id }
        val agentsByName = localAgents.associateBy { it.name.trim().lowercase() }
        val existingPayments = dao.getAllPosPayments().first()
        val existingKeys = existingPayments.map { "${it.agentName.trim().lowercase()}|${it.amount}|${it.paymentDate}" }.toSet()

        cloudPayments.forEach { cp ->
            val key = "${cp.agentName.trim().lowercase()}|${cp.amount}|${cp.paymentDate}"
            if (existingKeys.contains(key)) return@forEach
            val targetAgent = agentsById[cp.agentLocalId] ?: agentsByName[cp.agentName.trim().lowercase()] ?: return@forEach
            dao.insertPosPayment(
                PosPaymentEntity(
                    id = 0L,
                    agentId = targetAgent.id,
                    agentName = targetAgent.name,
                    amount = cp.amount,
                    paymentDate = cp.paymentDate,
                    paymentNote = cp.paymentNote
                )
            )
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
                if (!existing.isSold && ca.sold) {
                    val ts = ca.soldAt.takeIf { it > 0L } ?: System.currentTimeMillis()
                    soldByTimestamp.getOrPut(ts) { mutableListOf() }.add(ca.cardName)
                }
                continue
            }
            val targetAgent = agentsById[ca.agentLocalId] ?: agentsByName[ca.agentName.trim().lowercase()] ?: continue
            toInsert.add(
                PosCardAssignmentEntity(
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
            )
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

    private suspend fun pushAllLocalToCloudInternal(): Result<CloudSyncSummary> {
        val uid = activeUserId ?: return Result.failure(IllegalStateException("Signed out"))
        if (Firebase.auth.currentUser?.uid != uid) {
            return Result.failure(IllegalStateException("Auth session mismatch"))
        }
        val dao = database.appDao()
        return try {
            val routers = dao.getAllSavedRouters().first()
            routers.forEach { cloudRepo.syncSavedRouter(it) }

            val agents = dao.getAllPosAgentsSync()
            agents.forEach { cloudRepo.syncPosAgent(it) }

            val payments = dao.getAllPosPayments().first()
            payments.forEach { cloudRepo.syncPosPayment(it) }

            val assignments = dao.getAllCardAssignments().first()
            if (assignments.isNotEmpty()) {
                cloudRepo.syncPosCardAssignments(assignments)
            }

            val pricings = dao.getAllPackagePricingsSync()
            pricings.forEach { cloudRepo.syncPackagePricing(it) }

            val monthlyRecords = dao.getAllMonthlyProfitRecordsSync()
            if (monthlyRecords.isNotEmpty()) {
                cloudRepo.syncMonthlyProfitEntities(monthlyRecords)
            }

            val batches = dao.getAllBatches().first()
            batches.forEach { cloudRepo.syncBatchHistory(it) }

            val summary = CloudSyncSummary(
                savedRoutersCount = routers.size,
                posAgentsCount = agents.size,
                posPaymentsCount = payments.size,
                posAssignmentsCount = assignments.size,
                packagePricingsCount = pricings.size,
                monthlyProfitsCount = monthlyRecords.size,
                batchHistoryCount = batches.size,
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
        val scope = activeScope ?: return
        scope.launch { cloudRepo.syncSavedRouter(router) }
    }

    fun deleteSavedRouter(router: SavedRouterEntity) {
        val scope = activeScope ?: return
        scope.launch { cloudRepo.deleteSavedRouter(router) }
    }

    fun pushPosAgent(agent: PosAgentEntity) {
        val scope = activeScope ?: return
        scope.launch { cloudRepo.syncPosAgent(agent) }
    }

    fun deletePosAgent(agentId: Long) {
        val scope = activeScope ?: return
        scope.launch { cloudRepo.deletePosAgent(agentId) }
    }

    fun pushPosPayment(payment: PosPaymentEntity) {
        val scope = activeScope ?: return
        scope.launch { cloudRepo.syncPosPayment(payment) }
    }

    fun deletePosPayment(paymentId: Long) {
        val scope = activeScope ?: return
        scope.launch { cloudRepo.deletePosPayment(paymentId) }
    }

    fun pushPosAssignments(assignments: List<PosCardAssignmentEntity>) {
        val scope = activeScope ?: return
        if (assignments.isEmpty()) return
        scope.launch { cloudRepo.syncPosCardAssignments(assignments) }
    }

    fun pushPackagePricing(pricing: PackagePricingEntity) {
        val scope = activeScope ?: return
        scope.launch { cloudRepo.syncPackagePricing(pricing) }
    }

    fun pushMonthlySummaries(summaries: List<MonthlySalesSummary>) {
        val scope = activeScope ?: return
        if (summaries.isEmpty()) return
        scope.launch { cloudRepo.syncMonthlyProfits(summaries) }
    }

    fun pushBatchHistory(batch: BatchHistoryEntity) {
        val scope = activeScope ?: return
        scope.launch { cloudRepo.syncBatchHistory(batch) }
    }

    fun deleteBatchHistory(batchId: String) {
        val scope = activeScope ?: return
        scope.launch { cloudRepo.deleteBatchHistory(batchId) }
    }

    private companion object {
        const val TAG = "CloudSyncCoordinator"
    }
}
