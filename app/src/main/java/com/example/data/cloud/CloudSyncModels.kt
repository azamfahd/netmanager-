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
    val localCreatedAt: Long = 0L,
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
    val lastSyncedAtMs: Long = System.currentTimeMillis()
) {
    val totalRecordsCount: Int
        get() = savedRoutersCount + routerInventoriesCount + posAgentsCount + posPaymentsCount +
            posAssignmentsCount + packagePricingsCount + monthlyProfitsCount + batchHistoryCount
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
