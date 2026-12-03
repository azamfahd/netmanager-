package com.example.data.cloud

import android.os.SystemClock
import android.util.Log
import com.example.data.local.AppDatabase
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

class LicenseManager(
    private val repo: FirestoreLicenseRepository,
    private val workspaceRepo: FirestoreWorkspaceRepository? = null,
    private val database: AppDatabase? = null
) {
    private val _licenseUiState = MutableStateFlow<LicenseUiState>(LicenseUiState.Checking)
    val licenseUiState: StateFlow<LicenseUiState> = _licenseUiState.asStateFlow()

    private val _workspaceScope = MutableStateFlow(WorkspaceSessionScope())
    val workspaceScope: StateFlow<WorkspaceSessionScope> = _workspaceScope.asStateFlow()

    private val _adminSubscriptions = MutableStateFlow<List<CloudSubscriptionRecord>>(emptyList())
    val adminSubscriptions: StateFlow<List<CloudSubscriptionRecord>> = _adminSubscriptions.asStateFlow()

    private val _pendingAdminCount = MutableStateFlow(0)
    val pendingAdminCount: StateFlow<Int> = _pendingAdminCount.asStateFlow()

    private val _isOwnerAdmin = MutableStateFlow(false)
    val isOwnerAdmin: StateFlow<Boolean> = _isOwnerAdmin.asStateFlow()

    private val _isGuestTrialMode = MutableStateFlow(repo.isGuestTrialModeActive())
    val isGuestTrialMode: StateFlow<Boolean> = _isGuestTrialMode.asStateFlow()

    private var activeScope: CoroutineScope? = null
    private var activeUid: String? = null
    private var activeEmail: String = ""
    private var activeDisplayName: String = ""
    private var modeJob: Job? = null

    @Volatile
    private var latestRecord: CloudSubscriptionRecord? = null

    @Volatile
    private var latestMemberScope: WorkspaceSessionScope? = null

    @Volatile
    private var serverAnchorMs: Long = 0L

    @Volatile
    private var elapsedAtAnchorMs: Long = 0L

    @Volatile
    private var stagedActivationDraft: PendingActivationDraft? = null

    @Volatile
    private var stagedInviteCode: String = ""

    fun stageActivationDraft(draft: PendingActivationDraft?) {
        stagedActivationDraft = draft
    }

    fun stageInviteCode(code: String) {
        stagedInviteCode = code.trim().uppercase()
    }

    fun start(
        uid: String,
        email: String,
        displayName: String,
        onActivationAutoSubmitted: ((String) -> Unit)? = null
    ) {
        if (uid.isBlank() || uid == GUEST_TRIAL_USER_ID) return
        if (activeUid == uid && activeScope != null) return
        stop()
        repo.setGuestTrialModeActive(false)
        _isGuestTrialMode.value = false

        activeUid = uid
        activeEmail = email.trim()
        activeDisplayName = displayName.trim()

        val ownerAdmin = isOwnerAdmin(uid, activeEmail)
        _isOwnerAdmin.value = ownerAdmin

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        activeScope = scope

        if (ownerAdmin) {
            stagedActivationDraft = null
            stagedInviteCode = ""
            val effectiveEmail = if (activeEmail.isBlank()) OWNER_ADMIN_EMAIL else activeEmail
            activeEmail = effectiveEmail
            _workspaceScope.value = WorkspaceSessionScope()
            _licenseUiState.value = LicenseUiState.AdminBypass(
                uid = uid,
                email = effectiveEmail,
                displayName = activeDisplayName.ifBlank { "مالك النظام" }
            )
            attachAdminListener(scope)
            return
        }

        scope.launch {
            val cachedMember = database?.appDao()?.let { dao ->
                workspaceRepo?.loadLocalMemberCache(dao, uid)
            }
            val cachedPersonal = repo.loadLocalLicenseCache(uid)

            if (cachedMember != null) {
                val nowEst = System.currentTimeMillis()
                anchorServerTime(nowEst)
                latestMemberScope = cachedMember
                _workspaceScope.value = cachedMember
                _licenseUiState.value = evaluateWorkspaceState(cachedMember, currentMonotonicServerNowMs())
            } else if (cachedPersonal != null) {
                val (cachedRecord, estimatedNow) = cachedPersonal
                latestRecord = cachedRecord
                anchorServerTime(estimatedNow)
                _workspaceScope.value = WorkspaceSessionScope()
                _licenseUiState.value = evaluateLicenseState(cachedRecord, estimatedNow)
            } else {
                _licenseUiState.value = LicenseUiState.Checking
            }

            // 1) Check if this account is invited or bound to a workspace sub-user seat
            val lookupRes = if (workspaceRepo != null) {
                workspaceRepo.findBindingOrInvitesForUser(uid, activeEmail, stagedInviteCode)
            } else {
                Result.success(FirestoreWorkspaceRepository.WorkspaceLookupResult.NoMembership)
            }

            if (activeUid != uid) return@launch

            val lookup = lookupRes.getOrNull()
            when (lookup) {
                is FirestoreWorkspaceRepository.WorkspaceLookupResult.InvalidInviteCode -> {
                    stagedInviteCode = ""
                    onActivationAutoSubmitted?.invoke(lookup.message)
                }

                is FirestoreWorkspaceRepository.WorkspaceLookupResult.FoundInvite -> {
                    stagedInviteCode = ""
                    stagedActivationDraft = null
                    val claimRes = workspaceRepo?.claimInviteAndBind(
                        uid = uid,
                        email = activeEmail,
                        displayName = activeDisplayName,
                        invite = lookup.invite
                    )
                    if (claimRes != null && claimRes.isSuccess) {
                        val member = claimRes.getOrThrow()
                        startWorkspaceMemberMode(scope, uid, member, lookup.invite)
                        onActivationAutoSubmitted?.invoke(
                            "تم ربط حسابك بمساحة عمل ${member.workspaceName} (${WorkspaceRoleTemplate.fromKey(member.roleTemplate).titleAr})"
                        )
                        return@launch
                    } else {
                        val err = claimRes?.exceptionOrNull()
                        val msg = err?.localizedMessage.orEmpty()
                        if (msg.contains("PERMISSION_DENIED", ignoreCase = true)) {
                            _licenseUiState.value = LicenseUiState.Locked(
                                record = null,
                                reason = ExpirationReason.PARENT_SUBSCRIPTION_ENDED,
                                expiredAtMs = lookup.invite.parentExpiresAtMs.takeIf { it > 0L },
                                blockedWorkspaceName = lookup.invite.workspaceName
                            )
                            return@launch
                        }
                    }
                }

                is FirestoreWorkspaceRepository.WorkspaceLookupResult.FoundBinding -> {
                    stagedInviteCode = ""
                    stagedActivationDraft = null
                    val binding = lookup.binding
                    val snapRes = workspaceRepo?.fetchMemberAndInviteSnapshot(
                        ownerUid = binding.ownerUid,
                        memberUid = uid,
                        inviteId = binding.inviteId
                    )
                    if (snapRes != null && snapRes.isSuccess) {
                        val (member, invite) = snapRes.getOrThrow()
                        if (member != null && WorkspaceMemberStatus.fromRaw(member.status) != WorkspaceMemberStatus.REVOKED) {
                            startWorkspaceMemberMode(scope, uid, member, invite)
                            return@launch
                        }
                    } else if (cachedMember != null) {
                        val fsErr = snapRes?.exceptionOrNull()?.let { err ->
                            generateSequence(err) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
                        }
                        if (fsErr?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                            val lockedScope = cachedMember.copy(parentLicenseStatus = LicenseStatus.EXPIRED)
                            latestMemberScope = lockedScope
                            _workspaceScope.value = lockedScope
                            database?.appDao()?.let { dao ->
                                workspaceRepo?.saveLocalMemberCache(dao, lockedScope, currentMonotonicServerNowMs())
                            }
                            _licenseUiState.value = LicenseUiState.Locked(
                                record = null,
                                reason = ExpirationReason.PARENT_SUBSCRIPTION_ENDED,
                                expiredAtMs = cachedMember.parentExpiresAtMs.takeIf { it > 0L },
                                blockedWorkspaceName = cachedMember.workspaceName
                            )
                            return@launch
                        }
                        startWorkspaceMemberModeFromCache(scope, uid, cachedMember)
                        return@launch
                    }
                }

                else -> {
                    if (cachedMember != null && lookupRes.isFailure) {
                        // Offline fallback to cached sub-user workspace mode
                        startWorkspaceMemberModeFromCache(scope, uid, cachedMember)
                        return@launch
                    }
                }
            }

            // 2) Normal Personal / Workspace-Owner Subscription Mode
            startPersonalLicenseMode(scope, uid, cachedPersonal != null, onActivationAutoSubmitted)
        }
    }

    private fun startPersonalLicenseMode(
        scope: CoroutineScope,
        uid: String,
        hasCachedPersonal: Boolean,
        onActivationAutoSubmitted: ((String) -> Unit)?
    ) {
        _workspaceScope.value = WorkspaceSessionScope()
        latestMemberScope = null
        modeJob?.cancel()
        modeJob = scope.launch {
            launch {
                val initResult = repo.ensureTrialInitializedOrRefreshHeartbeat(
                    uid = uid,
                    email = activeEmail,
                    displayName = activeDisplayName
                )
                if (initResult.isSuccess) {
                    var rec = initResult.getOrNull()
                    val draftToSubmit = stagedActivationDraft
                    if (draftToSubmit != null && activeUid == uid) {
                        val submitRes = repo.submitActivationRequest(
                            uid = uid,
                            email = activeEmail,
                            displayName = activeDisplayName,
                            planOption = draftToSubmit.plan,
                            contactPhone = draftToSubmit.contactPhone,
                            requestNote = draftToSubmit.requestNote
                        )
                        if (submitRes.isSuccess) {
                            stagedActivationDraft = null
                            val updatedInit = repo.ensureTrialInitializedOrRefreshHeartbeat(
                                uid = uid,
                                email = activeEmail,
                                displayName = activeDisplayName
                            )
                            if (updatedInit.isSuccess) {
                                rec = updatedInit.getOrNull() ?: rec
                            }
                            onActivationAutoSubmitted?.invoke(
                                "تم إرسال طلب التفعيل (${draftToSubmit.plan.fullLabelAr}) للمدير بنجاح"
                            )
                        }
                    }
                    if (rec != null && activeUid == uid) {
                        applyServerRecord(rec)
                    }
                } else if (!hasCachedPersonal && activeUid == uid) {
                    val msg = initResult.exceptionOrNull()?.localizedMessage
                        ?: "تعذر التحقق من الترخيص السحابي. تأكد من اتصال الإنترنت."
                    _licenseUiState.value = LicenseUiState.Error(msg)
                }
            }

            launch {
                repo.observeMySubscription(uid)
                    .catch { error ->
                        val firestoreError = generateSequence(error) { it.cause }
                            .filterIsInstance<FirebaseFirestoreException>()
                            .firstOrNull()
                        if (firestoreError == null && error is CancellationException) throw error
                        Log.w(TAG, "Subscription stream error", firestoreError ?: error)
                        if (latestRecord == null && activeUid == uid) {
                            _licenseUiState.value = LicenseUiState.Error(
                                (firestoreError ?: error).localizedMessage
                                    ?: "تعذر الاتصال بخدمة التراخيص السحابية"
                            )
                        }
                    }
                    .collect { cloudRecord ->
                        if (cloudRecord != null && activeUid == uid) {
                            applyServerRecord(cloudRecord)
                        }
                    }
            }

            launch {
                while (true) {
                    delay(30_000L)
                    val rec = latestRecord ?: continue
                    if (activeUid != uid) break
                    val nowMs = currentMonotonicServerNowMs()
                    _licenseUiState.value = evaluateLicenseState(rec, nowMs)
                }
            }
        }
    }

    private suspend fun startWorkspaceMemberMode(
        scope: CoroutineScope,
        uid: String,
        initialMember: CloudWorkspaceMember,
        initialInvite: CloudWorkspaceInvite?
    ) {
        val initialScope = buildWorkspaceScope(initialMember, initialInvite)
        applyWorkspaceScope(initialScope, initialMember.updatedAt?.toDate()?.time ?: System.currentTimeMillis())

        modeJob?.cancel()
        modeJob = scope.launch {
            launch {
                workspaceRepo?.observeOwnMembership(initialMember.ownerUid, uid)
                    ?.catch { error ->
                        val fsErr = generateSequence(error) { it.cause }
                            .filterIsInstance<FirebaseFirestoreException>()
                            .firstOrNull()
                        if (fsErr == null && error is CancellationException) throw error
                        Log.w(TAG, "Workspace membership stream error", fsErr ?: error)
                        if (fsErr?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                            lockForParentDenied()
                        }
                    }
                    ?.collect { cloudMember ->
                        if (activeUid != uid) return@collect
                        if (cloudMember == null) {
                            val suspended = (latestMemberScope ?: initialScope).copy(memberStatus = WorkspaceMemberStatus.REVOKED)
                            applyWorkspaceScope(suspended, currentMonotonicServerNowMs())
                        } else {
                            val merged = buildWorkspaceScope(cloudMember, initialInvite)
                            val srvMs = cloudMember.updatedAt?.toDate()?.time ?: System.currentTimeMillis()
                            applyWorkspaceScope(merged, srvMs)
                        }
                    }
            }

            if (initialMember.inviteId.isNotBlank()) {
                launch {
                    workspaceRepo?.observeOwnInvite(initialMember.inviteId, uid)
                        ?.catch { error ->
                            val fsErr = generateSequence(error) { it.cause }
                                .filterIsInstance<FirebaseFirestoreException>()
                                .firstOrNull()
                            if (fsErr == null && error is CancellationException) throw error
                        }
                        ?.collect { invite ->
                            if (activeUid != uid || invite == null) return@collect
                            val current = latestMemberScope ?: return@collect
                            val updated = current.copy(
                                parentLicenseStatus = LicenseStatus.fromRaw(invite.parentLicenseStatus),
                                parentExpiresAtMs = maxOf(current.parentExpiresAtMs, invite.parentExpiresAtMs),
                                ownerEmail = invite.ownerEmail.ifBlank { current.ownerEmail }
                            )
                            val srvMs = invite.updatedAt?.toDate()?.time ?: System.currentTimeMillis()
                            applyWorkspaceScope(updated, srvMs)
                        }
                }
            }

            launch {
                while (true) {
                    delay(30_000L)
                    if (activeUid != uid) break
                    val ws = latestMemberScope ?: continue
                    val nowMs = currentMonotonicServerNowMs()
                    _licenseUiState.value = evaluateWorkspaceState(ws, nowMs)
                }
            }
        }
    }

    private fun startWorkspaceMemberModeFromCache(
        scope: CoroutineScope,
        uid: String,
        cachedScope: WorkspaceSessionScope
    ) {
        latestMemberScope = cachedScope
        _workspaceScope.value = cachedScope
        anchorServerTime(System.currentTimeMillis())
        _licenseUiState.value = evaluateWorkspaceState(cachedScope, currentMonotonicServerNowMs())
        modeJob?.cancel()
        modeJob = scope.launch {
            while (true) {
                delay(30_000L)
                if (activeUid != uid) break
                val ws = latestMemberScope ?: continue
                _licenseUiState.value = evaluateWorkspaceState(ws, currentMonotonicServerNowMs())
            }
        }
    }

    private suspend fun lockForParentDenied() {
        val current = latestMemberScope ?: return
        val lockedScope = current.copy(parentLicenseStatus = LicenseStatus.EXPIRED)
        latestMemberScope = lockedScope
        _workspaceScope.value = lockedScope
        database?.appDao()?.let { dao ->
            workspaceRepo?.saveLocalMemberCache(dao, lockedScope, currentMonotonicServerNowMs())
        }
        _licenseUiState.value = LicenseUiState.Locked(
            record = null,
            reason = ExpirationReason.PARENT_SUBSCRIPTION_ENDED,
            expiredAtMs = current.parentExpiresAtMs.takeIf { it > 0L },
            blockedWorkspaceName = current.workspaceName
        )
    }

    fun notifyWorkspacePermissionDenied() {
        val scope = activeScope ?: return
        if (latestMemberScope == null) return
        scope.launch {
            val uid = activeUid ?: return@launch
            val cur = latestMemberScope ?: return@launch
            val check = workspaceRepo?.fetchMemberAndInviteSnapshot(cur.ownerUid, uid, cur.inviteId)
            val err = check?.exceptionOrNull()?.let { ex ->
                generateSequence(ex) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
            }
            if (err?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                lockForParentDenied()
            }
        }
    }

    private suspend fun applyWorkspaceScope(scope: WorkspaceSessionScope, serverNowCandidateMs: Long) {
        latestMemberScope = scope
        _workspaceScope.value = scope
        anchorServerTime(serverNowCandidateMs)
        val nowMs = currentMonotonicServerNowMs()
        database?.appDao()?.let { dao ->
            workspaceRepo?.saveLocalMemberCache(dao, scope, nowMs)
        }
        _licenseUiState.value = evaluateWorkspaceState(scope, nowMs)
    }

    fun applyOptimisticSubUserSale(salePrice: Double) {
        val current = latestMemberScope ?: return
        if (!current.isSubUser) return
        val updated = current.copy(
            totalSoldAmount = current.totalSoldAmount + salePrice.coerceAtLeast(0.0),
            soldCardsCount = current.soldCardsCount + 1
        )
        latestMemberScope = updated
        _workspaceScope.value = updated
        _licenseUiState.value = evaluateWorkspaceState(updated, currentMonotonicServerNowMs())
    }

    private fun buildWorkspaceScope(
        member: CloudWorkspaceMember,
        invite: CloudWorkspaceInvite?
    ): WorkspaceSessionScope {
        val perms = member.permissions.mapNotNull { WorkspacePermission.fromKey(it) }.toSet()
        val routers = member.allowedRouterKeys.map { it.trim() }.filter { it.isNotBlank() }.toSet().ifEmpty { setOf("*") }
        return WorkspaceSessionScope(
            isSubUser = true,
            ownerUid = member.ownerUid,
            ownerEmail = invite?.ownerEmail.orEmpty(),
            workspaceName = member.workspaceName,
            memberUid = member.memberUid,
            memberEmail = member.memberEmail,
            memberDisplayName = member.memberDisplayName,
            roleTemplate = WorkspaceRoleTemplate.fromKey(member.roleTemplate),
            permissions = perms,
            allowedRouterKeys = routers,
            creditLimit = member.creditLimit,
            creditLimitEnforced = member.creditLimitEnforced,
            discountPercent = member.discountPercent,
            totalAssignedAmount = member.totalAssignedAmount,
            totalSoldAmount = member.totalSoldAmount,
            totalSettledAmount = member.totalSettledAmount,
            assignedCardsCount = member.assignedCardsCount.toInt(),
            soldCardsCount = member.soldCardsCount.toInt(),
            memberStatus = WorkspaceMemberStatus.fromRaw(member.status),
            parentLicenseStatus = LicenseStatus.fromRaw(
                member.parentLicenseStatus.ifBlank { invite?.parentLicenseStatus ?: LicenseStatus.ACTIVE.name }
            ),
            parentExpiresAtMs = maxOf(member.parentExpiresAtMs, invite?.parentExpiresAtMs ?: 0L),
            inviteId = member.inviteId
        )
    }

    fun evaluateWorkspaceState(scope: WorkspaceSessionScope, serverNowMs: Long): LicenseUiState {
        if (scope.memberStatus == WorkspaceMemberStatus.SUSPENDED ||
            scope.memberStatus == WorkspaceMemberStatus.REVOKED
        ) {
            return LicenseUiState.Locked(
                record = null,
                reason = ExpirationReason.MEMBER_SUSPENDED,
                expiredAtMs = null,
                blockedWorkspaceName = scope.workspaceName
            )
        }
        val parentExpiredByClock = scope.parentExpiresAtMs > 0L && serverNowMs >= scope.parentExpiresAtMs
        if (scope.parentLicenseStatus == LicenseStatus.EXPIRED ||
            scope.parentLicenseStatus == LicenseStatus.SUSPENDED ||
            parentExpiredByClock
        ) {
            return LicenseUiState.Locked(
                record = null,
                reason = ExpirationReason.PARENT_SUBSCRIPTION_ENDED,
                expiredAtMs = scope.parentExpiresAtMs.takeIf { it > 0L },
                blockedWorkspaceName = scope.workspaceName
            )
        }
        val remainingMs = if (scope.parentExpiresAtMs > 0L) {
            (scope.parentExpiresAtMs - serverNowMs).coerceAtLeast(0L)
        } else {
            30L * MILLIS_PER_DAY
        }
        return LicenseUiState.WorkspaceMemberActive(
            scope = scope,
            remainingMs = remainingMs,
            serverNowMs = serverNowMs
        )
    }

    suspend fun redeemInviteCodeNow(code: String): Result<String> {
        val uid = activeUid ?: return Result.failure(IllegalStateException("يجب تسجيل الدخول أولاً"))
        val wRepo = workspaceRepo ?: return Result.failure(IllegalStateException("خدمة المساحات غير متوفرة"))
        val cleanCode = code.trim().uppercase()
        if (cleanCode.isBlank()) {
            return Result.failure(IllegalArgumentException("يرجى إدخال كود الدعوة"))
        }
        val lookupRes = wRepo.findBindingOrInvitesForUser(uid, activeEmail, cleanCode)
        val lookup = lookupRes.getOrElse { return Result.failure(it) }
        return when (lookup) {
            is FirestoreWorkspaceRepository.WorkspaceLookupResult.InvalidInviteCode -> {
                Result.failure(IllegalArgumentException(lookup.message))
            }
            is FirestoreWorkspaceRepository.WorkspaceLookupResult.FoundInvite -> {
                val claimRes = wRepo.claimInviteAndBind(uid, activeEmail, activeDisplayName, lookup.invite)
                claimRes.fold(
                    onSuccess = { member ->
                        val scope = activeScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO).also { activeScope = it }
                        startWorkspaceMemberMode(scope, uid, member, lookup.invite)
                        Result.success("تم تفعيل حسابك في مساحة عمل ${member.workspaceName} بنجاح")
                    },
                    onFailure = { err -> Result.failure(err) }
                )
            }
            is FirestoreWorkspaceRepository.WorkspaceLookupResult.FoundBinding -> {
                val snap = wRepo.fetchMemberAndInviteSnapshot(lookup.binding.ownerUid, uid, lookup.binding.inviteId)
                val pair = snap.getOrElse { return Result.failure(it) }
                val member = pair.first
                    ?: return Result.failure(IllegalStateException("لم يتم العثور على سجل الصلاحيات"))
                val scope = activeScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO).also { activeScope = it }
                startWorkspaceMemberMode(scope, uid, member, pair.second)
                Result.success("تم تحديث بيانات مساحة العمل (${member.workspaceName})")
            }
            is FirestoreWorkspaceRepository.WorkspaceLookupResult.NoMembership -> {
                Result.failure(IllegalStateException("لا توجد دعوة مسجلة لهذا البريد ($activeEmail)"))
            }
        }
    }

    private fun attachAdminListener(scope: CoroutineScope) {
        scope.launch {
            repo.observeAllSubscriptionsForAdmin()
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    Log.w(TAG, "Admin subscription stream error", firestoreError ?: error)
                }
                .collect { list ->
                    _adminSubscriptions.value = list
                    _pendingAdminCount.value = list.count {
                        it.parsedRequestStatus() == ActivationRequestStatus.PENDING
                    }
                }
        }
    }

    fun startGuestTrial() {
        if (activeUid == GUEST_TRIAL_USER_ID && activeScope != null) {
            val (rec, nowMs) = repo.startOrLoadGuestTrial()
            latestRecord = rec
            anchorServerTime(nowMs)
            _licenseUiState.value = evaluateLicenseState(rec, nowMs)
            return
        }
        stop()
        repo.setGuestTrialModeActive(true)
        _isGuestTrialMode.value = true
        activeUid = GUEST_TRIAL_USER_ID
        activeEmail = ""
        activeDisplayName = "مستخدم تجريبي"
        _workspaceScope.value = WorkspaceSessionScope()

        val (rec, nowMs) = repo.startOrLoadGuestTrial()
        latestRecord = rec
        anchorServerTime(nowMs)
        _licenseUiState.value = evaluateLicenseState(rec, nowMs)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        activeScope = scope
        scope.launch {
            while (true) {
                delay(30_000L)
                if (activeUid != GUEST_TRIAL_USER_ID) break
                val (updatedRec, updatedNow) = repo.startOrLoadGuestTrial()
                latestRecord = updatedRec
                anchorServerTime(updatedNow)
                _licenseUiState.value = evaluateLicenseState(updatedRec, updatedNow)
            }
        }
    }

    fun exitGuestTrialMode() {
        stop()
        repo.setGuestTrialModeActive(false)
        _isGuestTrialMode.value = false
    }

    fun getGuestTrialSummary(): GuestTrialSummary? = repo.peekGuestTrialSummary()

    fun stop() {
        modeJob?.cancel()
        modeJob = null
        activeScope?.cancel()
        activeScope = null
        activeUid = null
        activeEmail = ""
        activeDisplayName = ""
        latestRecord = null
        latestMemberScope = null
        serverAnchorMs = 0L
        elapsedAtAnchorMs = 0L
        _isOwnerAdmin.value = false
        _workspaceScope.value = WorkspaceSessionScope()
        _adminSubscriptions.value = emptyList()
        _pendingAdminCount.value = 0
        _licenseUiState.value = LicenseUiState.Checking
    }

    suspend fun refreshNow(): Result<Unit> {
        val uid = activeUid ?: return Result.failure(IllegalStateException("Signed out"))
        if (uid == GUEST_TRIAL_USER_ID) {
            val (rec, nowMs) = repo.startOrLoadGuestTrial()
            latestRecord = rec
            anchorServerTime(nowMs)
            _licenseUiState.value = evaluateLicenseState(rec, nowMs)
            return Result.success(Unit)
        }
        if (isOwnerAdmin(uid, activeEmail)) {
            val effectiveEmail = if (activeEmail.isBlank()) OWNER_ADMIN_EMAIL else activeEmail
            _licenseUiState.value = LicenseUiState.AdminBypass(uid, effectiveEmail, activeDisplayName)
            return Result.success(Unit)
        }
        val memberScope = latestMemberScope
        if (memberScope != null && workspaceRepo != null) {
            val snapRes = workspaceRepo.fetchMemberAndInviteSnapshot(
                ownerUid = memberScope.ownerUid,
                memberUid = uid,
                inviteId = memberScope.inviteId
            )
            return snapRes.fold(
                onSuccess = { (member, invite) ->
                    if (member != null) {
                        val updated = buildWorkspaceScope(member, invite)
                        applyWorkspaceScope(updated, member.updatedAt?.toDate()?.time ?: System.currentTimeMillis())
                    }
                    Result.success(Unit)
                },
                onFailure = { err ->
                    val fsErr = generateSequence(err) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsErr?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                        lockForParentDenied()
                    }
                    Result.failure(err)
                }
            )
        }
        val res = repo.ensureTrialInitializedOrRefreshHeartbeat(uid, activeEmail, activeDisplayName)
        return res.fold(
            onSuccess = { rec ->
                applyServerRecord(rec)
                Result.success(Unit)
            },
            onFailure = { err ->
                Result.failure(err)
            }
        )
    }

    suspend fun submitActivationRequest(
        planOption: SubscriptionPlanOption,
        contactPhone: String,
        note: String
    ): Result<Unit> {
        val uid = activeUid ?: return Result.failure(IllegalStateException("يجب تسجيل الدخول أولاً"))
        val res = repo.submitActivationRequest(
            uid = uid,
            email = activeEmail,
            displayName = activeDisplayName,
            planOption = planOption,
            contactPhone = contactPhone,
            requestNote = note
        )
        if (res.isSuccess) {
            repo.ensureTrialInitializedOrRefreshHeartbeat(uid, activeEmail, activeDisplayName)
                .getOrNull()
                ?.let { applyServerRecord(it) }
        }
        return res
    }

    suspend fun adminApproveOrExtend(
        targetUid: String,
        durationDays: Int,
        planLabel: String,
        adminNote: String,
        extendExistingIfActive: Boolean
    ): Result<Unit> {
        return repo.adminApproveOrExtendSubscription(
            targetUid = targetUid,
            durationDays = durationDays,
            planLabel = planLabel,
            adminNote = adminNote,
            extendExistingIfActive = extendExistingIfActive
        )
    }

    suspend fun adminReject(targetUid: String, adminNote: String): Result<Unit> {
        return repo.adminRejectRequest(targetUid, adminNote)
    }

    suspend fun adminSetSuspended(targetUid: String, suspended: Boolean, adminNote: String): Result<Unit> {
        return repo.adminSetSuspended(targetUid, suspended, adminNote)
    }

    suspend fun adminGrantTrial(targetUid: String, days: Int, adminNote: String): Result<Unit> {
        return repo.adminGrantFreshTrial(targetUid, days, adminNote)
    }

    private fun anchorServerTime(serverTimeMs: Long) {
        if (serverTimeMs <= 0L) return
        val currentElapsed = SystemClock.elapsedRealtime()
        serverAnchorMs = maxOf(serverAnchorMs, serverTimeMs)
        elapsedAtAnchorMs = currentElapsed
    }

    fun currentMonotonicServerNowMs(): Long {
        val currentElapsed = SystemClock.elapsedRealtime()
        return if (serverAnchorMs > 0L && currentElapsed >= elapsedAtAnchorMs) {
            maxOf(serverAnchorMs, serverAnchorMs + (currentElapsed - elapsedAtAnchorMs))
        } else {
            maxOf(serverAnchorMs, System.currentTimeMillis())
        }
    }

    private fun applyServerRecord(record: CloudSubscriptionRecord) {
        if (record.approvedByEmail.isNotBlank()) {
            repo.clearGuestTrialExpiredMark()
        }
        latestRecord = record
        val serverNowCandidate = record.updatedAt?.toDate()?.time
            ?: record.trialStartedAt?.toDate()?.time
            ?: System.currentTimeMillis()
        anchorServerTime(serverNowCandidate)
        repo.saveLocalLicenseCache(record)
        val evaluated = evaluateLicenseState(record, currentMonotonicServerNowMs())
        _licenseUiState.value = evaluated

        // Mirror owner license status/expiry onto workspace invites & members cleanly
        val ownerUid = record.userId.ifBlank { record.id }
        val effectiveExpMs = when (evaluated) {
            is LicenseUiState.SubscriptionActive -> evaluated.expiresAtMs
            is LicenseUiState.TrialActive -> evaluated.trialEndsAtMs
            is LicenseUiState.Locked -> evaluated.expiredAtMs ?: 0L
            else -> 0L
        }
        if (ownerUid.isNotBlank() && workspaceRepo != null) {
            activeScope?.launch {
                workspaceRepo.syncOwnerLicenseToTeam(
                    ownerUid = ownerUid,
                    licenseStatus = record.parsedLicenseStatus(),
                    expiresAtMs = effectiveExpMs
                )
            }
        }
    }

    fun evaluateLicenseState(
        record: CloudSubscriptionRecord,
        serverNowMs: Long
    ): LicenseUiState {
        val isGuest = record.userId == GUEST_TRIAL_USER_ID
        return when (record.parsedLicenseStatus()) {
            LicenseStatus.SUSPENDED -> {
                LicenseUiState.Locked(
                    record = record,
                    reason = ExpirationReason.ACCOUNT_SUSPENDED,
                    expiredAtMs = null,
                    isGuestMode = isGuest
                )
            }

            LicenseStatus.ACTIVE -> {
                val expiresAtMs = record.subscriptionExpiresAt?.toDate()?.time
                if (expiresAtMs == null || expiresAtMs <= serverNowMs) {
                    LicenseUiState.Locked(
                        record = record,
                        reason = ExpirationReason.SUBSCRIPTION_ENDED,
                        expiredAtMs = expiresAtMs,
                        isGuestMode = isGuest
                    )
                } else {
                    LicenseUiState.SubscriptionActive(
                        record = record,
                        expiresAtMs = expiresAtMs,
                        remainingMs = (expiresAtMs - serverNowMs).coerceAtLeast(0L),
                        serverNowMs = serverNowMs
                    )
                }
            }

            LicenseStatus.TRIAL -> {
                val startedMs = record.trialStartedAt?.toDate()?.time
                    ?: record.createdAt?.toDate()?.time
                    ?: serverNowMs
                val trialDays = record.trialDays.coerceAtLeast(0L)
                val baseEndsAtMs = startedMs + trialDays * MILLIS_PER_DAY
                val guestSummary = if (!isGuest && record.approvedByEmail.isBlank()) {
                    repo.peekGuestTrialSummary()
                } else {
                    null
                }
                val effectiveEndsAtMs = if (guestSummary != null) {
                    minOf(baseEndsAtMs, guestSummary.endsAtMs)
                } else {
                    baseEndsAtMs
                }
                val deviceGuestExpired = !isGuest && record.approvedByEmail.isBlank() && guestSummary?.isExpired == true
                if (deviceGuestExpired || effectiveEndsAtMs <= serverNowMs) {
                    LicenseUiState.Locked(
                        record = record,
                        reason = ExpirationReason.TRIAL_ENDED,
                        expiredAtMs = effectiveEndsAtMs,
                        isGuestMode = isGuest
                    )
                } else {
                    LicenseUiState.TrialActive(
                        record = record,
                        trialEndsAtMs = effectiveEndsAtMs,
                        remainingMs = (effectiveEndsAtMs - serverNowMs).coerceAtLeast(0L),
                        serverNowMs = serverNowMs,
                        isGuestTrial = isGuest
                    )
                }
            }

            LicenseStatus.EXPIRED -> {
                val subExp = record.subscriptionExpiresAt?.toDate()?.time
                val trialEnd = record.trialStartedAt?.toDate()?.time?.let { it + record.trialDays * MILLIS_PER_DAY }
                LicenseUiState.Locked(
                    record = record,
                    reason = if (subExp != null) ExpirationReason.SUBSCRIPTION_ENDED else ExpirationReason.TRIAL_ENDED,
                    expiredAtMs = subExp ?: trialEnd,
                    isGuestMode = isGuest
                )
            }
        }
    }

    private companion object {
        const val TAG = "LicenseManager"
    }
}
