package com.example.data.cloud

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import java.util.Locale

const val OWNER_ADMIN_EMAIL = "azamfahd25@gmail.com"
const val OWNER_ADMIN_UID = "ThZn6i0AOgeOhulCdFArlFiXhko2"
const val DEFAULT_TRIAL_DAYS = 3
const val MILLIS_PER_DAY = 86_400_000L
const val GUEST_TRIAL_USER_ID = "__guest_local_trial__"

fun isOwnerAdmin(uid: String?, email: String?): Boolean {
    if (uid?.trim() == OWNER_ADMIN_UID) return true
    return isOwnerAdminEmail(email)
}

fun isOwnerAdminEmail(email: String?): Boolean {
    return email?.trim()?.equals(OWNER_ADMIN_EMAIL, ignoreCase = true) == true
}

data class GuestTrialSummary(
    val startedAtMs: Long,
    val endsAtMs: Long,
    val remainingMs: Long,
    val isExpired: Boolean
)

data class PendingActivationDraft(
    val plan: SubscriptionPlanOption,
    val contactPhone: String,
    val requestNote: String
)

enum class LicenseStatus {
    TRIAL,
    ACTIVE,
    EXPIRED,
    SUSPENDED;

    companion object {
        fun fromRaw(raw: String?): LicenseStatus {
            return entries.firstOrNull { it.name == raw?.trim()?.uppercase(Locale.US) } ?: EXPIRED
        }
    }
}

enum class ActivationRequestStatus {
    NONE,
    PENDING,
    APPROVED,
    REJECTED;

    companion object {
        fun fromRaw(raw: String?): ActivationRequestStatus {
            return entries.firstOrNull { it.name == raw?.trim()?.uppercase(Locale.US) } ?: NONE
        }
    }
}

enum class SubscriptionPlanOption(
    val key: String,
    val days: Int,
    val titleAr: String,
    val subtitleAr: String
) {
    MONTH_1(
        key = "MONTH_1",
        days = 30,
        titleAr = "شهر واحد",
        subtitleAr = "30 يوماً من الوصول الكامل"
    ),
    MONTHS_3(
        key = "MONTHS_3",
        days = 90,
        titleAr = "3 أشهر",
        subtitleAr = "90 يوماً • مناسب للشبكات المتوسطة"
    ),
    MONTHS_6(
        key = "MONTHS_6",
        days = 180,
        titleAr = "6 أشهر",
        subtitleAr = "180 يوماً • استقرار نصف سنوي"
    ),
    YEAR_1(
        key = "YEAR_1",
        days = 365,
        titleAr = "سنة كاملة",
        subtitleAr = "365 يوماً • الخيار الأوفر والأفضل"
    );

    val fullLabelAr: String
        get() = "$titleAr ($days يوم)"

    companion object {
        fun fromKey(key: String?): SubscriptionPlanOption? {
            return entries.firstOrNull { it.key == key?.trim() }
        }
    }
}

@Keep
@IgnoreExtraProperties
data class CloudSubscriptionRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val email: String = "",
    val displayName: String = "",
    val licenseStatus: String = LicenseStatus.TRIAL.name,
    @ServerTimestamp val trialStartedAt: Timestamp? = null,
    val trialDays: Long = DEFAULT_TRIAL_DAYS.toLong(),
    val subscriptionStartedAt: Timestamp? = null,
    val subscriptionExpiresAt: Timestamp? = null,
    val approvedPlanDays: Long = 0L,
    val approvedPlanLabel: String = "",
    val requestStatus: String = ActivationRequestStatus.NONE.name,
    val requestedPlanKey: String = "",
    val requestedDays: Long = 0L,
    val requestedPlanLabel: String = "",
    val contactPhone: String = "",
    val requestNote: String = "",
    val adminNote: String = "",
    val approvedByEmail: String = "",
    val requestedAt: Timestamp? = null,
    val approvedAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun parsedLicenseStatus(): LicenseStatus = LicenseStatus.fromRaw(licenseStatus)
    fun parsedRequestStatus(): ActivationRequestStatus = ActivationRequestStatus.fromRaw(requestStatus)
}

enum class ExpirationReason {
    TRIAL_ENDED,
    SUBSCRIPTION_ENDED,
    ACCOUNT_SUSPENDED,
    PARENT_SUBSCRIPTION_ENDED,
    MEMBER_SUSPENDED
}

sealed interface LicenseUiState {
    data object Checking : LicenseUiState

    data class AdminBypass(
        val uid: String,
        val email: String,
        val displayName: String
    ) : LicenseUiState

    data class TrialActive(
        val record: CloudSubscriptionRecord,
        val trialEndsAtMs: Long,
        val remainingMs: Long,
        val serverNowMs: Long,
        val isGuestTrial: Boolean = false
    ) : LicenseUiState

    data class SubscriptionActive(
        val record: CloudSubscriptionRecord,
        val expiresAtMs: Long,
        val remainingMs: Long,
        val serverNowMs: Long
    ) : LicenseUiState

    data class WorkspaceMemberActive(
        val scope: WorkspaceSessionScope,
        val remainingMs: Long,
        val serverNowMs: Long
    ) : LicenseUiState

    data class Locked(
        val record: CloudSubscriptionRecord?,
        val reason: ExpirationReason,
        val expiredAtMs: Long?,
        val isGuestMode: Boolean = false,
        val blockedWorkspaceName: String? = null
    ) : LicenseUiState

    data class Error(
        val message: String
    ) : LicenseUiState
}

enum class AdminSubscriptionFilter(val titleAr: String) {
    PENDING("طلبات الانتظار"),
    ACTIVE("النشطون"),
    TRIAL("الفترة التجريبية"),
    EXPIRED_OR_SUSPENDED("المنتهية / الموقوفة"),
    ALL("الكل")
}
