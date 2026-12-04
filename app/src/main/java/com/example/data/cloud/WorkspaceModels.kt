package com.example.data.cloud

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import java.util.Locale

enum class WorkspacePermission(
    val key: String,
    val titleAr: String,
    val descriptionAr: String
) {
    VIEW_DASHBOARD("VIEW_DASHBOARD", "عرض الرئيسية والإحصائيات", "الاطلاع على ملخص الشبكة وحالة المتصلين"),
    VIEW_CARDS("VIEW_CARDS", "عرض الكروت", "استعراض الكروت المتاحة والمستهلكة"),
    SELL_CARDS("SELL_CARDS", "بيع وتفعيل الكروت", "تفعيل الكروت وتسجيل بيعها من الصندوق"),
    PRINT_CARDS("PRINT_CARDS", "طباعة ومشاركة الكروت", "طباعة الدفعات وتصدير الكروت"),
    GENERATE_BATCH("GENERATE_BATCH", "توليد دفعات جديدة", "إنشاء دفعات كروت جديدة على الراوتر"),
    MANAGE_CARDS("MANAGE_CARDS", "تعديل وحذف الكروت", "تعديل بيانات الكروت أو تعطيلها أو حذفها"),
    VIEW_ACTIVE_USERS("VIEW_ACTIVE_USERS", "عرض المتصلين", "متابعة الجلسات النشطة والاستهلاك"),
    KICK_USERS("KICK_USERS", "فصل المتصلين", "طرد أو قطع اتصال مستخدم نشط"),
    MANAGE_PROFILES("MANAGE_PROFILES", "إدارة الباقات", "إنشاء وتعديل وحذف الباقات"),
    VIEW_NODES("VIEW_NODES", "عرض الأبراج والعقد", "مراقبة الأبراج ونقاط التوزيع"),
    USE_TOOLS("USE_TOOLS", "أدوات الشبكة", "استخدام أدوات الفحص والتشخيص"),
    VIEW_FINANCE("VIEW_FINANCE", "عرض المالية والأرباح", "الوصول إلى تقارير الأرباح والإيرادات العامة"),
    MANAGE_POS("MANAGE_POS", "إدارة الموزعين", "إدارة وكلاء البيع وتسديد الدفعات"),
    EDIT_ROUTER("EDIT_ROUTER", "إعدادات وحفظ الراوتر", "تعديل بيانات الاتصال بالراوتر أو المنصة"),
    MANAGE_TEAM("MANAGE_TEAM", "إدارة الفريق والصناديق", "دعوة أعضاء وتعديل الصلاحيات واعتماد التوريدات");

    companion object {
        fun fromKey(raw: String?): WorkspacePermission? {
            return entries.firstOrNull { it.key == raw?.trim()?.uppercase(Locale.US) }
        }
    }
}

enum class WorkspaceRoleTemplate(
    val key: String,
    val titleAr: String,
    val subtitleAr: String,
    val defaultPermissions: Set<WorkspacePermission>
) {
    DISTRIBUTOR(
        key = "DISTRIBUTOR",
        titleAr = "موزع / نقطة بيع",
        subtitleAr = "بيع الكروت من الحصة المسندة + صندوقه الخاص",
        defaultPermissions = setOf(
            WorkspacePermission.VIEW_CARDS,
            WorkspacePermission.SELL_CARDS,
            WorkspacePermission.PRINT_CARDS
        )
    ),
    TECHNICIAN(
        key = "TECHNICIAN",
        titleAr = "فني صيانة وأبراج",
        subtitleAr = "متابعة المتصلين والأبراج وفصل المستخدمين وأدوات الشبكة",
        defaultPermissions = setOf(
            WorkspacePermission.VIEW_DASHBOARD,
            WorkspacePermission.VIEW_ACTIVE_USERS,
            WorkspacePermission.KICK_USERS,
            WorkspacePermission.VIEW_NODES,
            WorkspacePermission.USE_TOOLS
        )
    ),
    ACCOUNTANT(
        key = "ACCOUNTANT",
        titleAr = "محاسب / مدير مالي",
        subtitleAr = "مراجعة المالية والمبيعات والموزعين والكروت بدون تعديل الراوتر",
        defaultPermissions = setOf(
            WorkspacePermission.VIEW_DASHBOARD,
            WorkspacePermission.VIEW_CARDS,
            WorkspacePermission.VIEW_FINANCE,
            WorkspacePermission.MANAGE_POS
        )
    ),
    SUPERVISOR(
        key = "SUPERVISOR",
        titleAr = "مشرف عام",
        subtitleAr = "إدارة كاملة للشبكة والكروت والباقات والموزعين دون إدارة الفريق",
        defaultPermissions = WorkspacePermission.entries.toSet() - setOf(
            WorkspacePermission.MANAGE_TEAM,
            WorkspacePermission.EDIT_ROUTER
        )
    ),
    CUSTOM(
        key = "CUSTOM",
        titleAr = "صلاحيات مخصصة",
        subtitleAr = "تحديد يدوي للصلاحيات والراوترات",
        defaultPermissions = setOf(
            WorkspacePermission.VIEW_DASHBOARD,
            WorkspacePermission.VIEW_CARDS
        )
    );

    companion object {
        fun fromKey(raw: String?): WorkspaceRoleTemplate {
            return entries.firstOrNull { it.key == raw?.trim()?.uppercase(Locale.US) } ?: CUSTOM
        }
    }
}

enum class WorkspaceMemberStatus {
    INVITED,
    ACTIVE,
    SUSPENDED,
    REVOKED;

    companion object {
        fun fromRaw(raw: String?): WorkspaceMemberStatus {
            return entries.firstOrNull { it.name == raw?.trim()?.uppercase(Locale.US) } ?: SUSPENDED
        }
    }
}

enum class SettlementStatus {
    PENDING,
    APPROVED,
    REJECTED;

    companion object {
        fun fromRaw(raw: String?): SettlementStatus {
            return entries.firstOrNull { it.name == raw?.trim()?.uppercase(Locale.US) } ?: PENDING
        }
    }
}

data class WorkspaceSessionScope(
    val isSubUser: Boolean = false,
    val ownerUid: String = "",
    val ownerEmail: String = "",
    val workspaceName: String = "",
    val memberUid: String = "",
    val memberEmail: String = "",
    val memberDisplayName: String = "",
    val roleTemplate: WorkspaceRoleTemplate = WorkspaceRoleTemplate.SUPERVISOR,
    val permissions: Set<WorkspacePermission> = WorkspacePermission.entries.toSet(),
    val allowedRouterKeys: Set<String> = setOf("*"),
    val creditLimit: Double = 0.0,
    val creditLimitEnforced: Boolean = false,
    val discountPercent: Double = 0.0,
    val totalAssignedAmount: Double = 0.0,
    val totalSoldAmount: Double = 0.0,
    val totalSettledAmount: Double = 0.0,
    val assignedCardsCount: Int = 0,
    val soldCardsCount: Int = 0,
    val memberStatus: WorkspaceMemberStatus = WorkspaceMemberStatus.ACTIVE,
    val parentLicenseStatus: LicenseStatus = LicenseStatus.ACTIVE,
    val parentExpiresAtMs: Long = 0L,
    val inviteId: String = ""
) {
    val netCustodyDue: Double
        get() = (totalSoldAmount * (1.0 - (discountPercent.coerceIn(0.0, 100.0) / 100.0)) - totalSettledAmount)
            .coerceAtLeast(0.0)

    val remainingCreditAllowance: Double
        get() = if (!creditLimitEnforced || creditLimit <= 0.0) Double.MAX_VALUE else (creditLimit - netCustodyDue).coerceAtLeast(0.0)

    val isOverCreditLimit: Boolean
        get() = creditLimitEnforced && creditLimit > 0.0 && netCustodyDue >= creditLimit

    fun hasPermission(permission: WorkspacePermission): Boolean {
        return !isSubUser || permissions.contains(permission)
    }

    fun isRouterAllowed(routerIpOrKey: String): Boolean {
        if (!isSubUser) return true
        if (allowedRouterKeys.isEmpty() || allowedRouterKeys.contains("*")) return true
        val norm = routerIpOrKey.trim().lowercase(Locale.US)
        if (norm.isBlank()) return false
        return allowedRouterKeys.any { it.trim().lowercase(Locale.US) == norm }
    }

    fun canChargeAmount(salePrice: Double): Boolean {
        if (!isSubUser || !creditLimitEnforced || creditLimit <= 0.0) return true
        val dueIncrement = salePrice * (1.0 - (discountPercent.coerceIn(0.0, 100.0) / 100.0))
        return (netCustodyDue + dueIncrement) <= (creditLimit + 0.01)
    }
}

@Keep
@IgnoreExtraProperties
data class CloudWorkspaceInvite(
    @DocumentId val id: String = "",
    val ownerUid: String = "",
    val ownerEmail: String = "",
    val ownerDisplayName: String = "",
    val workspaceName: String = "",
    val memberEmail: String = "",
    val memberDisplayName: String = "",
    val memberUid: String = "",
    val inviteCode: String = "",
    val roleTemplate: String = WorkspaceRoleTemplate.DISTRIBUTOR.key,
    val permissions: List<String> = emptyList(),
    val allowedRouterKeys: List<String> = listOf("*"),
    val creditLimit: Double = 0.0,
    val creditLimitEnforced: Boolean = false,
    val discountPercent: Double = 0.0,
    val status: String = WorkspaceMemberStatus.INVITED.name,
    val parentLicenseStatus: String = LicenseStatus.ACTIVE.name,
    val parentExpiresAtMs: Long = 0L,
    val claimedAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudWorkspaceMember(
    @DocumentId val id: String = "",
    val ownerUid: String = "",
    val memberUid: String = "",
    val inviteId: String = "",
    val memberEmail: String = "",
    val memberDisplayName: String = "",
    val workspaceName: String = "",
    val roleTemplate: String = WorkspaceRoleTemplate.DISTRIBUTOR.key,
    val permissions: List<String> = emptyList(),
    val allowedRouterKeys: List<String> = listOf("*"),
    val creditLimit: Double = 0.0,
    val creditLimitEnforced: Boolean = false,
    val discountPercent: Double = 0.0,
    val totalAssignedAmount: Double = 0.0,
    val totalSoldAmount: Double = 0.0,
    val totalSettledAmount: Double = 0.0,
    val assignedCardsCount: Long = 0L,
    val soldCardsCount: Long = 0L,
    val status: String = WorkspaceMemberStatus.ACTIVE.name,
    val parentLicenseStatus: String = LicenseStatus.ACTIVE.name,
    val parentExpiresAtMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudMemberBinding(
    @DocumentId val id: String = "",
    val memberUid: String = "",
    val ownerUid: String = "",
    val inviteId: String = "",
    val workspaceName: String = "",
    val roleTemplate: String = WorkspaceRoleTemplate.DISTRIBUTOR.key,
    val status: String = WorkspaceMemberStatus.ACTIVE.name,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudSettlementRequest(
    @DocumentId val id: String = "",
    val ownerUid: String = "",
    val memberUid: String = "",
    val memberEmail: String = "",
    val memberName: String = "",
    val amount: Double = 0.0,
    val note: String = "",
    val status: String = SettlementStatus.PENDING.name,
    val ownerNote: String = "",
    val processedAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudAssignedQuotaCard(
    @DocumentId val id: String = "",
    val ownerUid: String = "",
    val memberUid: String = "",
    val memberEmail: String = "",
    val memberName: String = "",
    val routerKey: String = "",
    val routerIp: String = "",
    val cardName: String = "",
    val cardPassword: String = "",
    val profileName: String = "",
    val batchId: String = "",
    val priceAmount: Double = 0.0,
    val discountPercent: Double = 0.0,
    val sold: Boolean = false,
    val soldAt: Long = 0L,
    val assignedAt: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudSharedRouter(
    @DocumentId val id: String = "",
    val ownerUid: String = "",
    val routerKey: String = "",
    val name: String = "",
    val ipAddress: String = "",
    val port: Long = 80L,
    val username: String = "",
    val password: String = "",
    val useHttps: Boolean = false,
    val connectionKind: String = "AUTO_MIKROTIK",
    val platformBaseUrl: String = "",
    val platformEndpointsJson: String = "",
    val platformMode: Boolean = false,
    val allowedMemberUids: List<String> = emptyList(),
    val lastSyncedAt: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudSharedInventory(
    @DocumentId val id: String = "",
    val ownerUid: String = "",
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
    val allowedMemberUids: List<String> = emptyList(),
    val snapshotTimestamp: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudWorkspaceActivity(
    @DocumentId val id: String = "",
    val ownerUid: String = "",
    val actorUid: String = "",
    val actorEmail: String = "",
    val actorName: String = "",
    val actorRole: String = "",
    val actionType: String = "",
    val targetName: String = "",
    val description: String = "",
    val amount: Double = 0.0,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)
