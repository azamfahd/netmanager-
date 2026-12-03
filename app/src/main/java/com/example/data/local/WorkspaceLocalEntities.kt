package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "workspace_member_cache")
data class WorkspaceMemberCacheEntity(
    @PrimaryKey
    val memberUid: String,
    val ownerUid: String,
    val ownerEmail: String,
    val workspaceName: String,
    val memberEmail: String,
    val memberDisplayName: String,
    val inviteId: String,
    val roleTemplate: String,
    val permissionsCsv: String,
    val allowedRouterKeysCsv: String,
    val creditLimit: Double,
    val creditLimitEnforced: Boolean,
    val discountPercent: Double,
    val totalAssignedAmount: Double,
    val totalSoldAmount: Double,
    val totalSettledAmount: Double,
    val assignedCardsCount: Int,
    val soldCardsCount: Int,
    val memberStatus: String,
    val parentLicenseStatus: String,
    val parentExpiresAtMs: Long,
    val lastVerifiedServerMs: Long,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "workspace_quota_cards",
    indices = [
        Index(value = ["memberUid"]),
        Index(value = ["routerIp"]),
        Index(value = ["sold"])
    ]
)
data class WorkspaceQuotaCardEntity(
    @PrimaryKey
    val quotaId: String,
    val ownerUid: String,
    val memberUid: String,
    val routerKey: String,
    val routerIp: String,
    val cardName: String,
    val cardPassword: String,
    val profileName: String,
    val batchId: String,
    val priceAmount: Double,
    val discountPercent: Double,
    val sold: Boolean = false,
    val soldAt: Long = 0L,
    val assignedAt: Long = 0L,
    val pendingCloudSync: Boolean = false
)

@Entity(
    tableName = "workspace_settlements_cache",
    indices = [
        Index(value = ["ownerUid"]),
        Index(value = ["memberUid"]),
        Index(value = ["status"])
    ]
)
data class WorkspaceSettlementCacheEntity(
    @PrimaryKey
    val requestId: String,
    val ownerUid: String,
    val memberUid: String,
    val memberEmail: String,
    val memberName: String,
    val amount: Double,
    val note: String,
    val status: String,
    val ownerNote: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val processedAtMs: Long = 0L
)
