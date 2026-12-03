package com.example.data.cloud

import android.os.SystemClock
import android.util.Log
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
import kotlinx.coroutines.launch

class LicenseManager(
    private val repo: FirestoreLicenseRepository
) {
    private val _licenseUiState = MutableStateFlow<LicenseUiState>(LicenseUiState.Checking)
    val licenseUiState: StateFlow<LicenseUiState> = _licenseUiState.asStateFlow()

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

    @Volatile
    private var latestRecord: CloudSubscriptionRecord? = null

    @Volatile
    private var serverAnchorMs: Long = 0L

    @Volatile
    private var elapsedAtAnchorMs: Long = 0L

    @Volatile
    private var stagedActivationDraft: PendingActivationDraft? = null

    fun stageActivationDraft(draft: PendingActivationDraft?) {
        stagedActivationDraft = draft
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
            val effectiveEmail = if (activeEmail.isBlank()) OWNER_ADMIN_EMAIL else activeEmail
            activeEmail = effectiveEmail
            _licenseUiState.value = LicenseUiState.AdminBypass(
                uid = uid,
                email = effectiveEmail,
                displayName = activeDisplayName.ifBlank { "مالك النظام" }
            )
            attachAdminListener(scope)
            return
        }

        // Load monotonic local cache immediately so brief offline startups remain smooth while still tamper-resistant
        val cached = repo.loadLocalLicenseCache(uid)
        if (cached != null) {
            val (cachedRecord, estimatedNow) = cached
            latestRecord = cachedRecord
            anchorServerTime(estimatedNow)
            _licenseUiState.value = evaluateLicenseState(cachedRecord, estimatedNow)
        } else {
            _licenseUiState.value = LicenseUiState.Checking
        }

        scope.launch {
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
            } else if (cached == null && activeUid == uid) {
                val msg = initResult.exceptionOrNull()?.localizedMessage
                    ?: "تعذر التحقق من الترخيص السحابي. تأكد من اتصال الإنترنت."
                _licenseUiState.value = LicenseUiState.Error(msg)
            }
        }

        scope.launch {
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

        // Periodic monotonic tick to auto-lock the moment trial/subscription time expires
        scope.launch {
            while (true) {
                delay(30_000L)
                val rec = latestRecord ?: continue
                if (activeUid != uid) break
                val nowMs = currentMonotonicServerNowMs()
                _licenseUiState.value = evaluateLicenseState(rec, nowMs)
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
        activeScope?.cancel()
        activeScope = null
        activeUid = null
        activeEmail = ""
        activeDisplayName = ""
        latestRecord = null
        serverAnchorMs = 0L
        elapsedAtAnchorMs = 0L
        _isOwnerAdmin.value = false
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
        _licenseUiState.value = evaluateLicenseState(record, currentMonotonicServerNowMs())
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
