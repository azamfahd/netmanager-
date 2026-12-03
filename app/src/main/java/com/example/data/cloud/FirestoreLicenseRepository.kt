package com.example.data.cloud

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.example.R
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import java.util.Date

class FirestoreLicenseRepository(
    private val context: Context,
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        context = context.applicationContext,
        db = FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private val prefs = context.applicationContext.getSharedPreferences(
        "netmanager_license_cache",
        Context.MODE_PRIVATE
    )

    private fun requireUserId(): String {
        return auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("User must be signed in with Google before accessing subscription records.")
    }

    private fun subscriptionDoc(uid: String): DocumentReference {
        return db.collection("subscriptions").document(uid)
    }

    fun observeMySubscription(uid: String): Flow<CloudSubscriptionRecord?> = flow {
        val currentUid = requireUserId()
        check(currentUid == uid) { "Signed-in user changed; refusing stale subscription listener." }
        val docRef = subscriptionDoc(uid)
        val path = docRef.path
        emitAll(
            docRef.snapshots()
                .map { snapshot ->
                    if (!snapshot.exists()) {
                        null
                    } else {
                        snapshot.toObject(
                            CloudSubscriptionRecord::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                    }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    fun observeAllSubscriptionsForAdmin(): Flow<List<CloudSubscriptionRecord>> = flow {
        val currentUser = auth.currentUser
            ?: throw IllegalStateException("Admin must be signed in.")
        check(isOwnerAdmin(currentUser.uid, currentUser.email)) { "Only the verified owner account can list subscriptions." }
        val colRef = db.collection("subscriptions")
        emitAll(
            colRef.snapshots()
                .map { snapshot ->
                    snapshot.documents.mapNotNull { doc ->
                        doc.toObject(
                            CloudSubscriptionRecord::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                    }.sortedWith(
                        compareByDescending<CloudSubscriptionRecord> {
                            it.parsedRequestStatus() == ActivationRequestStatus.PENDING
                        }.thenByDescending {
                            it.requestedAt?.toDate()?.time ?: it.updatedAt?.toDate()?.time ?: 0L
                        }
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, colRef.path)
                    }
                    throw error
                }
        )
    }

    /**
     * Ensures a 3-day TRIAL document exists on first Google sign-in, or writes a lightweight
     * server timestamp heartbeat (`updatedAt`) when already present to establish trusted server time.
     */
    suspend fun ensureTrialInitializedOrRefreshHeartbeat(
        uid: String,
        email: String,
        displayName: String
    ): Result<CloudSubscriptionRecord> {
        val docRef = subscriptionDoc(uid)
        val path = docRef.path
        return try {
            val currentUid = requireUserId()
            check(currentUid == uid) { "Auth UID mismatch during license check." }

            val isOwner = isOwnerAdmin(uid, email)
            val cleanEmail = if (isOwner && email.trim().isBlank()) OWNER_ADMIN_EMAIL else email.trim().take(200)
            val cleanName = displayName.trim().ifBlank {
                if (isOwner) "عزام فهد (المالك)" else cleanEmail.substringBefore("@").ifBlank { "مستخدم" }
            }.take(120)

            val snap = docRef.get().awaitFirestore()
            if (!snap.exists()) {
                val initialStatus = if (isOwner) LicenseStatus.ACTIVE.name else LicenseStatus.TRIAL.name
                val initialReqStatus = if (isOwner) ActivationRequestStatus.APPROVED.name else ActivationRequestStatus.NONE.name
                val createPayload = mapOf(
                    "userId" to uid,
                    "email" to cleanEmail,
                    "displayName" to cleanName,
                    "licenseStatus" to initialStatus,
                    "trialStartedAt" to FieldValue.serverTimestamp(),
                    "trialDays" to DEFAULT_TRIAL_DAYS.toLong(),
                    "approvedPlanDays" to if (isOwner) 3650L else 0L,
                    "approvedPlanLabel" to if (isOwner) "مالك النظام" else "",
                    "requestStatus" to initialReqStatus,
                    "requestedPlanKey" to "",
                    "requestedDays" to 0L,
                    "requestedPlanLabel" to "",
                    "contactPhone" to "",
                    "requestNote" to "",
                    "adminNote" to if (isOwner) "حساب المالك المستثنى" else "",
                    "approvedByEmail" to if (isOwner) OWNER_ADMIN_EMAIL else "",
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.set(createPayload).awaitFirestore()
            } else {
                val updateFields = mutableMapOf<String, Any>(
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (cleanEmail.isNotBlank()) {
                    updateFields["email"] = cleanEmail
                }
                if (cleanName.isNotBlank()) {
                    updateFields["displayName"] = cleanName
                }
                if (isOwner) {
                    updateFields["email"] = OWNER_ADMIN_EMAIL
                    updateFields["licenseStatus"] = LicenseStatus.ACTIVE.name
                    updateFields["requestStatus"] = ActivationRequestStatus.APPROVED.name
                    updateFields["approvedPlanLabel"] = "مالك النظام"
                }
                docRef.update(updateFields).awaitFirestore()
            }

            val refreshed = docRef.get().awaitFirestore()
            val record = refreshed.toObject(
                CloudSubscriptionRecord::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            ) ?: throw IllegalStateException("Subscription document missing after initialization.")

            saveLocalLicenseCache(record)
            Result.success(record)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun submitActivationRequest(
        uid: String,
        email: String,
        displayName: String,
        planOption: SubscriptionPlanOption,
        contactPhone: String,
        requestNote: String
    ): Result<Unit> {
        val docRef = subscriptionDoc(uid)
        val path = docRef.path
        return try {
            val currentUid = requireUserId()
            check(currentUid == uid) { "Auth UID mismatch submitting activation request." }

            val cleanEmail = email.trim().take(200)
            val cleanName = displayName.trim().ifBlank { cleanEmail.substringBefore("@").ifBlank { "مستخدم" } }.take(120)
            val cleanPhone = contactPhone.trim().take(40)
            val cleanNote = requestNote.trim().take(500)

            val snap = docRef.get().awaitFirestore()
            if (!snap.exists()) {
                val createPayload = mapOf(
                    "userId" to uid,
                    "email" to cleanEmail,
                    "displayName" to cleanName,
                    "licenseStatus" to LicenseStatus.TRIAL.name,
                    "trialStartedAt" to FieldValue.serverTimestamp(),
                    "trialDays" to DEFAULT_TRIAL_DAYS.toLong(),
                    "approvedPlanDays" to 0L,
                    "approvedPlanLabel" to "",
                    "requestStatus" to ActivationRequestStatus.NONE.name,
                    "requestedPlanKey" to "",
                    "requestedDays" to 0L,
                    "requestedPlanLabel" to "",
                    "contactPhone" to "",
                    "requestNote" to "",
                    "adminNote" to "",
                    "approvedByEmail" to "",
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.set(createPayload).awaitFirestore()
            }

            val updatePayload = mapOf(
                "email" to cleanEmail,
                "displayName" to cleanName,
                "requestStatus" to ActivationRequestStatus.PENDING.name,
                "requestedPlanKey" to planOption.key,
                "requestedDays" to planOption.days.toLong(),
                "requestedPlanLabel" to planOption.fullLabelAr.take(80),
                "contactPhone" to cleanPhone,
                "requestNote" to cleanNote,
                "requestedAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.update(updatePayload).awaitFirestore()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun adminApproveOrExtendSubscription(
        targetUid: String,
        durationDays: Int,
        planLabel: String,
        adminNote: String,
        extendExistingIfActive: Boolean
    ): Result<Unit> {
        val docRef = subscriptionDoc(targetUid)
        val path = docRef.path
        return try {
            val adminEmail = auth.currentUser?.email?.trim().takeIf { !it.isNullOrBlank() } ?: OWNER_ADMIN_EMAIL
            check(isOwnerAdmin(auth.currentUser?.uid, adminEmail)) { "Only the verified owner admin can approve subscriptions." }
            val boundedDays = durationDays.coerceIn(1, 3650)
            val cleanLabel = planLabel.trim().ifBlank { "$boundedDays يوم" }.take(80)
            val cleanAdminNote = adminNote.trim().take(500)

            docRef.update(mapOf("updatedAt" to FieldValue.serverTimestamp())).awaitFirestore()
            val snap = docRef.get().awaitFirestore()
            val currentRecord = snap.toObject(
                CloudSubscriptionRecord::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            ) ?: return Result.failure(IllegalStateException("لم يتم العثور على سجل المستخدم"))

            val serverRefMs = currentRecord.updatedAt?.toDate()?.time ?: System.currentTimeMillis()
            val currentExpiryMs = currentRecord.subscriptionExpiresAt?.toDate()?.time ?: 0L
            val isCurrentlyActive = currentRecord.parsedLicenseStatus() == LicenseStatus.ACTIVE &&
                currentExpiryMs > serverRefMs
            val baseStartMs = if (extendExistingIfActive && isCurrentlyActive) {
                currentExpiryMs
            } else {
                serverRefMs
            }
            val newExpiryMs = baseStartMs + boundedDays.toLong() * MILLIS_PER_DAY
            val totalApprovedDays = if (extendExistingIfActive && isCurrentlyActive) {
                (currentRecord.approvedPlanDays + boundedDays).coerceIn(1L, 3650L)
            } else {
                boundedDays.toLong()
            }

            val updatePayload = mapOf(
                "licenseStatus" to LicenseStatus.ACTIVE.name,
                "subscriptionStartedAt" to FieldValue.serverTimestamp(),
                "subscriptionExpiresAt" to Timestamp(Date(newExpiryMs)),
                "approvedPlanDays" to totalApprovedDays,
                "approvedPlanLabel" to cleanLabel,
                "requestStatus" to ActivationRequestStatus.APPROVED.name,
                "adminNote" to cleanAdminNote,
                "approvedByEmail" to adminEmail.take(200),
                "approvedAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.update(updatePayload).awaitFirestore()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun adminRejectRequest(
        targetUid: String,
        adminNote: String
    ): Result<Unit> {
        val docRef = subscriptionDoc(targetUid)
        val path = docRef.path
        return try {
            val adminEmail = auth.currentUser?.email?.trim().takeIf { !it.isNullOrBlank() } ?: OWNER_ADMIN_EMAIL
            check(isOwnerAdmin(auth.currentUser?.uid, adminEmail)) { "Only the verified owner admin can reject requests." }
            val updatePayload = mapOf(
                "requestStatus" to ActivationRequestStatus.REJECTED.name,
                "adminNote" to adminNote.trim().ifBlank { "لم يتم قبول الطلب حالياً، يرجى التواصل مع الإدارة." }.take(500),
                "approvedByEmail" to adminEmail.take(200),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.update(updatePayload).awaitFirestore()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun adminSetSuspended(
        targetUid: String,
        suspended: Boolean,
        adminNote: String
    ): Result<Unit> {
        val docRef = subscriptionDoc(targetUid)
        val path = docRef.path
        return try {
            val adminEmail = auth.currentUser?.email?.trim().takeIf { !it.isNullOrBlank() } ?: OWNER_ADMIN_EMAIL
            check(isOwnerAdmin(auth.currentUser?.uid, adminEmail)) { "Only the verified owner admin can suspend or restore accounts." }
            docRef.update(mapOf("updatedAt" to FieldValue.serverTimestamp())).awaitFirestore()
            val snap = docRef.get().awaitFirestore()
            val record = snap.toObject(
                CloudSubscriptionRecord::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            ) ?: return Result.failure(IllegalStateException("لم يتم العثور على سجل المستخدم"))

            val serverRefMs = record.updatedAt?.toDate()?.time ?: System.currentTimeMillis()
            val nextStatus = if (suspended) {
                LicenseStatus.SUSPENDED.name
            } else {
                val subExp = record.subscriptionExpiresAt?.toDate()?.time
                val trialStart = record.trialStartedAt?.toDate()?.time ?: 0L
                val trialExp = trialStart + record.trialDays.coerceAtLeast(0L) * MILLIS_PER_DAY
                when {
                    subExp != null && subExp > serverRefMs -> LicenseStatus.ACTIVE.name
                    trialStart > 0L && trialExp > serverRefMs -> LicenseStatus.TRIAL.name
                    else -> LicenseStatus.EXPIRED.name
                }
            }

            val updatePayload = mapOf(
                "licenseStatus" to nextStatus,
                "adminNote" to adminNote.trim().take(500),
                "approvedByEmail" to adminEmail.take(200),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.update(updatePayload).awaitFirestore()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun adminGrantFreshTrial(
        targetUid: String,
        trialDays: Int = DEFAULT_TRIAL_DAYS,
        adminNote: String = "منح فترة تجريبية جديدة من الإدارة"
    ): Result<Unit> {
        val docRef = subscriptionDoc(targetUid)
        val path = docRef.path
        return try {
            val adminEmail = auth.currentUser?.email?.trim().takeIf { !it.isNullOrBlank() } ?: OWNER_ADMIN_EMAIL
            check(isOwnerAdmin(auth.currentUser?.uid, adminEmail)) { "Only the verified owner admin can grant trials." }
            val bounded = trialDays.coerceIn(1, 365)
            val updatePayload = mapOf(
                "licenseStatus" to LicenseStatus.TRIAL.name,
                "trialStartedAt" to FieldValue.serverTimestamp(),
                "trialDays" to bounded.toLong(),
                "adminNote" to adminNote.trim().take(500),
                "approvedByEmail" to adminEmail.take(200),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.update(updatePayload).awaitFirestore()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    fun saveLocalLicenseCache(record: CloudSubscriptionRecord) {
        try {
            val uid = record.userId.ifBlank { record.id }.takeIf { it.isNotBlank() } ?: return
            val serverNowMs = record.updatedAt?.toDate()?.time ?: System.currentTimeMillis()
            val prevVerifiedServerMs = prefs.getLong("srv_now_$uid", 0L)
            val monotonicServerMs = maxOf(prevVerifiedServerMs, serverNowMs)

            val json = JSONObject().apply {
                put("userId", uid)
                put("email", record.email)
                put("displayName", record.displayName)
                put("licenseStatus", record.licenseStatus)
                put("trialStartedAtMs", record.trialStartedAt?.toDate()?.time ?: 0L)
                put("trialDays", record.trialDays)
                put("subscriptionStartedAtMs", record.subscriptionStartedAt?.toDate()?.time ?: 0L)
                put("subscriptionExpiresAtMs", record.subscriptionExpiresAt?.toDate()?.time ?: 0L)
                put("approvedPlanDays", record.approvedPlanDays)
                put("approvedPlanLabel", record.approvedPlanLabel)
                put("requestStatus", record.requestStatus)
                put("requestedPlanKey", record.requestedPlanKey)
                put("requestedDays", record.requestedDays)
                put("requestedPlanLabel", record.requestedPlanLabel)
                put("contactPhone", record.contactPhone)
                put("requestNote", record.requestNote)
                put("adminNote", record.adminNote)
                put("approvedByEmail", record.approvedByEmail)
                put("requestedAtMs", record.requestedAt?.toDate()?.time ?: 0L)
                put("approvedAtMs", record.approvedAt?.toDate()?.time ?: 0L)
                put("updatedAtMs", serverNowMs)
            }
            prefs.edit()
                .putString("record_$uid", json.toString())
                .putLong("srv_now_$uid", monotonicServerMs)
                .putLong("elapsed_at_srv_$uid", SystemClock.elapsedRealtime())
                .apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist license cache: ${e.message}")
        }
    }

    fun loadLocalLicenseCache(uid: String): Pair<CloudSubscriptionRecord, Long>? {
        return try {
            val raw = prefs.getString("record_$uid", null) ?: return null
            val json = JSONObject(raw)
            val srvNow = prefs.getLong("srv_now_$uid", 0L)
            val elapsedAtSrv = prefs.getLong("elapsed_at_srv_$uid", -1L)
            val currentElapsed = SystemClock.elapsedRealtime()
            val estimatedServerNow = if (srvNow > 0L && elapsedAtSrv >= 0L && currentElapsed >= elapsedAtSrv) {
                maxOf(srvNow, srvNow + (currentElapsed - elapsedAtSrv))
            } else {
                maxOf(srvNow, System.currentTimeMillis())
            }

            fun tsOrNull(key: String): Timestamp? {
                val ms = json.optLong(key, 0L)
                return if (ms > 0L) Timestamp(Date(ms)) else null
            }

            val record = CloudSubscriptionRecord(
                id = uid,
                userId = json.optString("userId", uid),
                email = json.optString("email", ""),
                displayName = json.optString("displayName", ""),
                licenseStatus = json.optString("licenseStatus", LicenseStatus.EXPIRED.name),
                trialStartedAt = tsOrNull("trialStartedAtMs"),
                trialDays = json.optLong("trialDays", DEFAULT_TRIAL_DAYS.toLong()),
                subscriptionStartedAt = tsOrNull("subscriptionStartedAtMs"),
                subscriptionExpiresAt = tsOrNull("subscriptionExpiresAtMs"),
                approvedPlanDays = json.optLong("approvedPlanDays", 0L),
                approvedPlanLabel = json.optString("approvedPlanLabel", ""),
                requestStatus = json.optString("requestStatus", ActivationRequestStatus.NONE.name),
                requestedPlanKey = json.optString("requestedPlanKey", ""),
                requestedDays = json.optLong("requestedDays", 0L),
                requestedPlanLabel = json.optString("requestedPlanLabel", ""),
                contactPhone = json.optString("contactPhone", ""),
                requestNote = json.optString("requestNote", ""),
                adminNote = json.optString("adminNote", ""),
                approvedByEmail = json.optString("approvedByEmail", ""),
                requestedAt = tsOrNull("requestedAtMs"),
                approvedAt = tsOrNull("approvedAtMs"),
                updatedAt = tsOrNull("updatedAtMs")
            )
            record to estimatedServerNow
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load license cache: ${e.message}")
            null
        }
    }

    fun isGuestTrialModeActive(): Boolean {
        return prefs.getBoolean("guest_trial_mode_active", false)
    }

    fun setGuestTrialModeActive(active: Boolean) {
        prefs.edit().putBoolean("guest_trial_mode_active", active).apply()
    }

    private fun computeMonotonicGuestNowMs(startedMs: Long): Long {
        val prevMax = prefs.getLong("guest_trial_max_seen_ms", startedMs).coerceAtLeast(startedMs)
        val elapsedAtMax = prefs.getLong("guest_trial_elapsed_at_max_ms", -1L)
        val curElapsed = SystemClock.elapsedRealtime()
        val elapsedProjected = if (elapsedAtMax >= 0L && curElapsed >= elapsedAtMax) {
            prevMax + (curElapsed - elapsedAtMax)
        } else {
            prevMax
        }
        return maxOf(prevMax, elapsedProjected, System.currentTimeMillis())
    }

    fun peekGuestTrialSummary(): GuestTrialSummary? {
        val startedMs = prefs.getLong("guest_trial_started_ms", 0L)
        if (startedMs <= 0L) return null
        val endsAtMs = startedMs + DEFAULT_TRIAL_DAYS.toLong() * MILLIS_PER_DAY
        val nowMs = computeMonotonicGuestNowMs(startedMs)
        val markedExpired = prefs.getBoolean("guest_trial_expired", false)
        val remainingMs = if (markedExpired) 0L else (endsAtMs - nowMs).coerceAtLeast(0L)
        return GuestTrialSummary(
            startedAtMs = startedMs,
            endsAtMs = endsAtMs,
            remainingMs = remainingMs,
            isExpired = markedExpired || remainingMs <= 0L
        )
    }

    fun clearGuestTrialExpiredMark() {
        prefs.edit()
            .putBoolean("guest_trial_expired", false)
            .remove("guest_trial_started_ms")
            .remove("guest_trial_max_seen_ms")
            .remove("guest_trial_elapsed_at_max_ms")
            .apply()
    }

    fun startOrLoadGuestTrial(): Pair<CloudSubscriptionRecord, Long> {
        val existingStart = prefs.getLong("guest_trial_started_ms", 0L)
        val nowSys = System.currentTimeMillis()
        val startedMs = if (existingStart > 0L) existingStart else nowSys
        val curElapsed = SystemClock.elapsedRealtime()
        val nowMs = if (existingStart > 0L) {
            computeMonotonicGuestNowMs(startedMs)
        } else {
            nowSys
        }
        val endsAtMs = startedMs + DEFAULT_TRIAL_DAYS.toLong() * MILLIS_PER_DAY
        val expired = prefs.getBoolean("guest_trial_expired", false) || nowMs >= endsAtMs

        prefs.edit()
            .putLong("guest_trial_started_ms", startedMs)
            .putLong("guest_trial_max_seen_ms", nowMs)
            .putLong("guest_trial_elapsed_at_max_ms", curElapsed)
            .putBoolean("guest_trial_expired", expired)
            .apply()

        val record = CloudSubscriptionRecord(
            id = GUEST_TRIAL_USER_ID,
            userId = GUEST_TRIAL_USER_ID,
            email = "",
            displayName = "مستخدم تجريبي",
            licenseStatus = if (expired) LicenseStatus.EXPIRED.name else LicenseStatus.TRIAL.name,
            trialStartedAt = Timestamp(Date(startedMs)),
            trialDays = DEFAULT_TRIAL_DAYS.toLong(),
            updatedAt = Timestamp(Date(nowMs))
        )
        return record to nowMs
    }

    private companion object {
        const val TAG = "FirestoreLicenseRepo"
    }
}
