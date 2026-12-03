package com.example.data.cloud

import android.content.Context
import android.util.Log
import com.example.data.local.AppDatabase
import com.example.data.local.WorkspaceQuotaCardEntity
import com.example.data.model.HotspotCard
import com.example.data.network.NetworkUtils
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

class WorkspaceCoordinator(
    private val workspaceRepo: FirestoreWorkspaceRepository,
    private val licenseManager: LicenseManager,
    private val cloudSyncCoordinator: CloudSyncCoordinator?,
    private val database: AppDatabase,
    private val appContext: Context? = null
) {
    private val _workspaceInvites = MutableStateFlow<List<CloudWorkspaceInvite>>(emptyList())
    val workspaceInvites: StateFlow<List<CloudWorkspaceInvite>> = _workspaceInvites.asStateFlow()

    private val _workspaceMembers = MutableStateFlow<List<CloudWorkspaceMember>>(emptyList())
    val workspaceMembers: StateFlow<List<CloudWorkspaceMember>> = _workspaceMembers.asStateFlow()

    private val _workspaceSettlements = MutableStateFlow<List<CloudSettlementRequest>>(emptyList())
    val workspaceSettlements: StateFlow<List<CloudSettlementRequest>> = _workspaceSettlements.asStateFlow()

    private val _ownQuotaCards = MutableStateFlow<List<WorkspaceQuotaCardEntity>>(emptyList())
    val ownQuotaCards: StateFlow<List<WorkspaceQuotaCardEntity>> = _ownQuotaCards.asStateFlow()

    private val _workspaceActivities = MutableStateFlow<List<CloudWorkspaceActivity>>(emptyList())
    val workspaceActivities: StateFlow<List<CloudWorkspaceActivity>> = _workspaceActivities.asStateFlow()

    private var activeScope: CoroutineScope? = null
    private var activeSessionUid: String? = null
    private var activeSessionEmail: String = ""
    private var activeSessionDisplayName: String = ""
    private var currentSubUserMode: Boolean? = null

    fun bind(uid: String, email: String, displayName: String) {
        if (uid.isBlank() || uid == GUEST_TRIAL_USER_ID) {
            unbind()
            return
        }
        if (activeSessionUid == uid && activeScope != null) return
        unbind()

        activeSessionUid = uid
        activeSessionEmail = email
        activeSessionDisplayName = displayName

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        activeScope = scope

        scope.launch {
            licenseManager.workspaceScope.collect { ws ->
                if (activeSessionUid != uid) return@collect
                if (ws.isSubUser) {
                    if (currentSubUserMode != true) {
                        currentSubUserMode = true
                        cloudSyncCoordinator?.startWorkspaceSubUserMode(ws)
                        attachSubUserStreams(scope, ws)
                    }
                } else {
                    if (currentSubUserMode != false) {
                        currentSubUserMode = false
                        cloudSyncCoordinator?.start(uid, email, displayName)
                        attachOwnerStreams(scope, uid)
                    }
                }
            }
        }
    }

    fun unbind() {
        activeScope?.cancel()
        activeScope = null
        activeSessionUid = null
        activeSessionEmail = ""
        activeSessionDisplayName = ""
        currentSubUserMode = null
        _workspaceInvites.value = emptyList()
        _workspaceMembers.value = emptyList()
        _workspaceSettlements.value = emptyList()
        _ownQuotaCards.value = emptyList()
        _workspaceActivities.value = emptyList()
    }

    private fun attachOwnerStreams(scope: CoroutineScope, ownerUid: String) {
        scope.launch {
            workspaceRepo.observeOwnerInvites(ownerUid)
                .catch { logStreamError(it, "owner_invites") }
                .collect { _workspaceInvites.value = it }
        }
        scope.launch {
            workspaceRepo.observeWorkspaceMembers(ownerUid)
                .catch { logStreamError(it, "owner_members") }
                .collect { members ->
                    _workspaceMembers.value = members
                    cloudSyncCoordinator?.publishAllSharedRoutersForTeam(ownerUid, members)
                }
        }
        scope.launch {
            workspaceRepo.observeSettlementRequestsByOwner(ownerUid)
                .catch { logStreamError(it, "owner_settlements") }
                .collect { _workspaceSettlements.value = it }
        }
        scope.launch {
            workspaceRepo.observeMemberActivities(ownerUid)
                .catch { logStreamError(it, "owner_activity") }
                .collect { _workspaceActivities.value = it }
        }
    }

    private fun attachSubUserStreams(scope: CoroutineScope, ws: WorkspaceSessionScope) {
        val dao = database.appDao()
        scope.launch {
            // Hydrate cached offline quota immediately before cloud stream arrives
            dao.getWorkspaceQuotaCardsFlow(ws.memberUid).collect { cachedList ->
                if (licenseManager.workspaceScope.value.isSubUser) {
                    _ownQuotaCards.value = cachedList
                }
            }
        }
        scope.launch {
            // Hydrate cached settlements offline
            val cachedSettlements = dao.getWorkspaceSettlementsByMemberFlow(ws.memberUid).first()
            if (_workspaceSettlements.value.isEmpty() && cachedSettlements.isNotEmpty()) {
                _workspaceSettlements.value = cachedSettlements.map { c ->
                    CloudSettlementRequest(
                        id = c.requestId,
                        ownerUid = c.ownerUid,
                        memberUid = c.memberUid,
                        memberEmail = c.memberEmail,
                        memberName = c.memberName,
                        amount = c.amount,
                        note = c.note,
                        status = c.status,
                        ownerNote = c.ownerNote
                    )
                }
            }
        }
        scope.launch {
            workspaceRepo.observeOwnQuotaCards(ws.ownerUid, ws.memberUid)
                .catch { err ->
                    handleSubUserStreamError(err)
                }
                .collect { cloudQuotas ->
                    workspaceRepo.cacheQuotaCards(dao, ws.memberUid, cloudQuotas)
                    syncPendingOfflineQuotaSales(ws)
                }
        }
        scope.launch {
            workspaceRepo.observeOwnSettlements(ws.ownerUid, ws.memberUid)
                .catch { err ->
                    handleSubUserStreamError(err)
                }
                .collect { settlements ->
                    _workspaceSettlements.value = settlements
                    workspaceRepo.cacheSettlements(dao, settlements)
                }
        }
    }

    private fun handleSubUserStreamError(error: Throwable) {
        val fsErr = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (fsErr == null && error is CancellationException) throw error
        Log.w(TAG, "Sub-user stream error", fsErr ?: error)
        if (fsErr?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
            licenseManager.notifyWorkspacePermissionDenied()
        }
    }

    private fun logStreamError(error: Throwable, label: String) {
        val fsErr = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (fsErr == null && error is CancellationException) throw error
        Log.w(TAG, "Stream [$label] error", fsErr ?: error)
    }

    suspend fun saveOrInviteMember(
        workspaceName: String,
        memberEmail: String,
        memberDisplayName: String,
        inviteCode: String,
        roleTemplate: WorkspaceRoleTemplate,
        permissions: Set<WorkspacePermission>,
        allowedRouterKeys: List<String>,
        creditLimit: Double,
        creditLimitEnforced: Boolean,
        discountPercent: Double
    ): Result<CloudWorkspaceInvite> {
        val ownerUid = activeSessionUid ?: return Result.failure(IllegalStateException("يجب تسجيل الدخول أولاً"))
        if (licenseManager.workspaceScope.value.isSubUser) {
            return Result.failure(IllegalStateException("هذه الصلاحية خاصة بصاحب الحساب الرئيسي فقط"))
        }
        val (parentStatus, parentExpMs) = resolveCurrentOwnerLicenseMeta()
        val res = workspaceRepo.createOrUpdateMemberInvite(
            ownerUid = ownerUid,
            ownerEmail = activeSessionEmail,
            ownerDisplayName = activeSessionDisplayName,
            workspaceName = workspaceName,
            memberEmailRaw = memberEmail,
            memberDisplayName = memberDisplayName,
            inviteCodeInput = inviteCode,
            roleTemplate = roleTemplate,
            permissions = permissions,
            allowedRouterKeys = allowedRouterKeys,
            creditLimit = creditLimit,
            creditLimitEnforced = creditLimitEnforced,
            discountPercent = discountPercent,
            parentLicenseStatus = parentStatus,
            parentExpiresAtMs = parentExpMs
        )
        if (res.isSuccess) {
            cloudSyncCoordinator?.publishAllSharedRoutersForTeam(ownerUid, _workspaceMembers.value)
        }
        return res
    }

    suspend fun toggleMemberStatus(
        inviteId: String,
        memberUid: String,
        enable: Boolean
    ): Result<Unit> {
        val ownerUid = activeSessionUid ?: return Result.failure(IllegalStateException("يجب تسجيل الدخول أولاً"))
        val status = if (enable) WorkspaceMemberStatus.ACTIVE else WorkspaceMemberStatus.SUSPENDED
        return workspaceRepo.setMemberStatus(ownerUid, inviteId, memberUid, status)
    }

    suspend fun assignCardsQuotaToMember(
        member: CloudWorkspaceMember,
        routerKey: String,
        routerIp: String,
        cardsWithPrice: List<Pair<HotspotCard, Double>>
    ): Result<Int> {
        val ownerUid = activeSessionUid ?: return Result.failure(IllegalStateException("يجب تسجيل الدخول أولاً"))
        return workspaceRepo.assignQuotaCardsToMember(ownerUid, member, routerKey, routerIp, cardsWithPrice)
    }

    suspend fun processSettlementRequest(
        request: CloudSettlementRequest,
        approve: Boolean,
        ownerNote: String
    ): Result<Unit> {
        val ownerUid = activeSessionUid ?: return Result.failure(IllegalStateException("يجب تسجيل الدخول أولاً"))
        return workspaceRepo.processSettlementRequest(ownerUid, request, approve, ownerNote)
    }

    suspend fun submitMySettlementRequest(amount: Double, note: String): Result<CloudSettlementRequest> {
        val ws = licenseManager.workspaceScope.value
        if (!ws.isSubUser) {
            return Result.failure(IllegalStateException("طلبات التوريد متاحة لحسابات الفريق والموزعين"))
        }
        return workspaceRepo.submitSettlementRequest(ws, amount, note)
    }

    /**
     * Atomically marks a card sold in local quota cache (prevents double-sell offline),
     * updates cached member totals, and syncs to Firestore when online.
     */
    suspend fun recordSubUserCardSale(
        card: HotspotCard,
        salePrice: Double,
        isOfflineQueued: Boolean
    ): Result<Unit> {
        val ws = licenseManager.workspaceScope.value
        if (!ws.isSubUser) return Result.success(Unit)
        val dao = database.appDao()
        val nowMs = System.currentTimeMillis()
        val matchingQuota = dao.getWorkspaceQuotaCardByName(ws.memberUid, card.name.trim())

        if (matchingQuota != null) {
            if (matchingQuota.sold) {
                return Result.failure(IllegalStateException("تم بيع هذا الكرت مسبقاً من حصتك"))
            }
            dao.markWorkspaceQuotaCardSold(matchingQuota.quotaId, nowMs, pendingCloudSync = true)
        }

        // Update local member cashbox counters optimistically
        val cached = dao.getWorkspaceMemberCache(ws.memberUid)
        if (cached != null) {
            dao.insertOrUpdateWorkspaceMemberCache(
                cached.copy(
                    totalSoldAmount = cached.totalSoldAmount + salePrice.coerceAtLeast(0.0),
                    soldCardsCount = cached.soldCardsCount + 1,
                    updatedAtMs = nowMs
                )
            )
        }
        licenseManager.applyOptimisticSubUserSale(salePrice)

        val isOnline = appContext == null || NetworkUtils.isNetworkOnline(appContext)
        if (!isOnline) {
            return Result.success(Unit)
        }

        val syncRes = workspaceRepo.syncSubUserCardSale(
            scope = ws,
            quotaId = matchingQuota?.quotaId,
            cardName = card.name,
            profileName = card.profile,
            salePrice = salePrice,
            soldAtMs = nowMs,
            offlineQueued = isOfflineQueued
        )
        if (syncRes.isSuccess && matchingQuota != null) {
            dao.markWorkspaceQuotaCardCloudSynced(matchingQuota.quotaId)
        }
        return syncRes
    }

    suspend fun syncPendingOfflineQuotaSales(ws: WorkspaceSessionScope = licenseManager.workspaceScope.value) {
        if (!ws.isSubUser || ws.memberUid.isBlank()) return
        if (appContext != null && !NetworkUtils.isNetworkOnline(appContext)) return
        val dao = database.appDao()
        val pending = dao.getPendingSyncQuotaCards().filter { it.memberUid == ws.memberUid }
        for (q in pending) {
            val res = workspaceRepo.syncSubUserCardSale(
                scope = ws,
                quotaId = q.quotaId,
                cardName = q.cardName,
                profileName = q.profileName,
                salePrice = q.priceAmount,
                soldAtMs = q.soldAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
                offlineQueued = true
            )
            if (res.isSuccess) {
                dao.markWorkspaceQuotaCardCloudSynced(q.quotaId)
            }
        }
    }

    suspend fun logSubUserAction(actionType: String, targetName: String, description: String, amount: Double = 0.0) {
        val ws = licenseManager.workspaceScope.value
        if (!ws.isSubUser) return
        workspaceRepo.logWorkspaceActivity(ws, actionType, targetName, description, amount)
    }

    private fun resolveCurrentOwnerLicenseMeta(): Pair<LicenseStatus, Long> {
        return when (val st = licenseManager.licenseUiState.value) {
            is LicenseUiState.AdminBypass -> LicenseStatus.ACTIVE to (System.currentTimeMillis() + 3650L * MILLIS_PER_DAY)
            is LicenseUiState.SubscriptionActive -> LicenseStatus.ACTIVE to st.expiresAtMs
            is LicenseUiState.TrialActive -> LicenseStatus.TRIAL to st.trialEndsAtMs
            is LicenseUiState.Locked -> st.record?.parsedLicenseStatus()
                ?.let { it to (st.expiredAtMs ?: 0L) }
                ?: (LicenseStatus.EXPIRED to (st.expiredAtMs ?: 0L))
            else -> LicenseStatus.ACTIVE to 0L
        }
    }

    private companion object {
        const val TAG = "WorkspaceCoordinator"
    }
}
