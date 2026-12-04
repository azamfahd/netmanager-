package com.example.data.cloud

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class CloudUserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val email: String = "",
    val displayName: String = "",
    val lastSyncAt: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudSavedRouter(
    @DocumentId val id: String = "",
    val userId: String = "",
    val localId: Long = 0L,
    val name: String = "",
    val ipAddress: String = "",
    val port: Long = 80L,
    val username: String = "",
    val password: String? = null,
    val useHttps: Boolean = false,
    val lastConnectedTime: Long = 0L,
    val connectionKind: String = "AUTO_MIKROTIK",
    val platformBaseUrl: String = "",
    val platformEndpointsJson: String = "",
    val platformMode: Boolean = false,
    val inventorySyncedAt: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudRouterInventory(
    @DocumentId val id: String = "",
    val userId: String = "",
    val routerKey: String = "",
    val routerIp: String = "",
    val routerName: String = "",
    val connectionKind: String = "AUTO_MIKROTIK",
    val platformBaseUrl: String = "",
    val platformEndpointsJson: String = "",
    val cardsCount: Long = 0L,
    val profilesCount: Long = 0L,
    val nodesCount: Long = 0L,
    val chunkCount: Long = 1L,
    val cardsJson: String = "[]",
    val profilesJson: String = "[]",
    val nodesJson: String = "[]",
    val serversJson: String = "[]",
    val resourceJson: String = "{}",
    val snapshotTimestamp: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudInventoryChunk(
    @DocumentId val id: String = "",
    val userId: String = "",
    val routerKey: String = "",
    val chunkIndex: Long = 0L,
    val chunkCount: Long = 1L,
    val cardsJson: String = "[]",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudPosAgent(
    @DocumentId val id: String = "",
    val userId: String = "",
    val localId: Long = 0L,
    val name: String = "",
    val phone: String = "",
    val location: String = "",
    val discountPercent: Double = 15.0,
    val notes: String = "",
    val localCreatedAt: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudPosPayment(
    @DocumentId val id: String = "",
    val userId: String = "",
    val localId: Long = 0L,
    val agentLocalId: Long = 0L,
    val agentName: String = "",
    val amount: Double = 0.0,
    val paymentDate: Long = 0L,
    val paymentNote: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudPosCardAssignment(
    @DocumentId val id: String = "",
    val userId: String = "",
    val localId: Long = 0L,
    val agentLocalId: Long = 0L,
    val agentName: String = "",
    val cardName: String = "",
    val batchId: String = "",
    val profileName: String = "",
    val priceAmount: Double = 0.0,
    val discountPercent: Double = 15.0,
    val assignedAt: Long = 0L,
    val sold: Boolean = false,
    val soldAt: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudPackagePricing(
    @DocumentId val id: String = "",
    val userId: String = "",
    val profileName: String = "",
    val costPrice: Double = 0.0,
    val salePrice: Double = 0.0,
    val localUpdatedAt: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudBatchHistory(
    @DocumentId val id: String = "",
    val userId: String = "",
    val batchId: String = "",
    val name: String = "",
    val profileName: String = "",
    val cardCount: Long = 0L,
    val price: String = "",
    val cardsJson: String = "",
    val routerIp: String = "",
    val localCreatedAt: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudSessionArchive(
    @DocumentId val id: String = "",
    val userId: String = "",
    val sessionId: String = "",
    val username: String = "",
    val ipAddress: String = "",
    val macAddress: String = "",
    val online: Boolean = true,
    val loginTime: String = "",
    val logoutTime: String = "",
    val duration: String = "",
    val bytesIn: Long = 0L,
    val bytesOut: Long = 0L,
    val totalBytes: Long = 0L,
    val terminateReason: String = "",
    val profile: String = "",
    val price: String = "",
    val nodeName: String = "",
    val deviceModel: String = "",
    val deviceBrand: String = "",
    val deviceCategory: String = "",
    val packageLimitBytes: Long = 0L,
    val quotaExhausted: Boolean = false,
    val localTimestamp: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudUserLoginHistory(
    @DocumentId val id: String = "",
    val userId: String = "",
    val historyKey: String = "",
    val username: String = "",
    val loginTime: String = "",
    val logoutTime: String = "",
    val duration: String = "",
    val bytesIn: Long = 0L,
    val bytesOut: Long = 0L,
    val totalBytes: Long = 0L,
    val ipAddress: String = "",
    val macAddress: String = "",
    val deviceModel: String = "",
    val deviceBrand: String = "",
    val deviceCategory: String = "",
    val nodeName: String = "",
    val profile: String = "",
    val price: String = "",
    val terminateReason: String = "",
    val packageLimitBytes: Long = 0L,
    val localTimestamp: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudRouterErrorLog(
    @DocumentId val id: String = "",
    val userId: String = "",
    val errorKey: String = "",
    val localTimestamp: Long = 0L,
    val operation: String = "",
    val errorMessage: String = "",
    val details: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudSystemEventLog(
    @DocumentId val id: String = "",
    val userId: String = "",
    val eventKey: String = "",
    val localTimestamp: Long = 0L,
    val actionType: String = "",
    val targetType: String = "",
    val targetName: String = "",
    val description: String = "",
    val operatorUsername: String = "",
    val routerIp: String = "",
    val status: String = "SUCCESS",
    val details: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudRouterTask(
    @DocumentId val id: String = "",
    val userId: String = "",
    val taskKey: String = "",
    val taskType: String = "",
    val cardId: String = "",
    val cardName: String = "",
    val payloadJson: String = "",
    val localCreatedAt: Long = 0L,
    val retryCount: Long = 0L,
    val maxRetries: Long = 8L,
    val nextAttemptTimestamp: Long = 0L,
    val status: String = "PENDING",
    val lastError: String = "",
    val routerIp: String = "",
    val targetMode: String = "API",
    val actorUid: String = "",
    val actorName: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

data class CloudSyncSummary(
    val savedRoutersCount: Int = 0,
    val routerInventoriesCount: Int = 0,
    val posAgentsCount: Int = 0,
    val posPaymentsCount: Int = 0,
    val posAssignmentsCount: Int = 0,
    val packagePricingsCount: Int = 0,
    val monthlyProfitsCount: Int = 0,
    val batchHistoryCount: Int = 0,
    val sessionArchiveCount: Int = 0,
    val loginHistoryCount: Int = 0,
    val systemEventsCount: Int = 0,
    val routerErrorsCount: Int = 0,
    val routerTasksCount: Int = 0,
    val lastSyncedAtMs: Long = System.currentTimeMillis()
) {
    val totalRecordsCount: Int
        get() = savedRoutersCount + routerInventoriesCount + posAgentsCount + posPaymentsCount +
            posAssignmentsCount + packagePricingsCount + monthlyProfitsCount + batchHistoryCount +
            sessionArchiveCount + loginHistoryCount + systemEventsCount + routerErrorsCount + routerTasksCount
}

sealed interface CloudSyncUiState {
    data object SignedOut : CloudSyncUiState
    data object Syncing : CloudSyncUiState
    data class Synced(
        val userEmail: String,
        val userName: String,
        val summary: CloudSyncSummary
    ) : CloudSyncUiState
    data class Error(val message: String) : CloudSyncUiState
}
