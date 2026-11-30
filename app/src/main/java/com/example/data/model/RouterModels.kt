package com.example.data.model

data class CardBatchGroup(
    val batchKey: String,
    val title: String,
    val profile: String,
    val price: String,
    val timestamp: Long,
    val formattedDate: String,
    val totalValue: Double,
    val cards: List<HotspotCard>,
    val allBatchCards: List<HotspotCard> = cards,
    val readyCards: List<HotspotCard> = cards,
    val totalGeneratedCount: Int = cards.size,
    val readyCount: Int = cards.size,
    val activeCount: Int = 0,
    val usedOfflineCount: Int = 0,
    val expiredCount: Int = 0,
    val isPrintedBefore: Boolean = false,
    val batchNumber: Int = 0,
    val sourceSystemLabel: String = ""
)

data class PrintableBatchOption(
    val batchKey: String,
    val title: String,
    val profileName: String,
    val price: String,
    val timestamp: Long,
    val formattedDate: String,
    val readyCards: List<HotspotCard>,
    val allCardsInBatch: List<HotspotCard>,
    val isPrintedBefore: Boolean = false,
    val isNewlyAdded: Boolean = false
)

data class RouterConnectionConfig(
    val id: Long = 0,
    val name: String = "راوتر الشبكة",
    val ipAddress: String = "",
    val port: Int = 80,
    val username: String = "admin",
    val password: String = "",
    val useHttps: Boolean = false,
    val isDemoMode: Boolean = false,
    val autoDetectProtocol: Boolean = true,
    val preferredPath: String? = null,
    val directApiOnly: Boolean = false,
    val preferWebPortal: Boolean = false
)

data class PlatformBridgeOrigin(
    val serverName: String,
    val baseUrl: String,
    val lastVisitedUrl: String,
    val username: String = "",
    val password: String = "",
    val isAplusWifi: Boolean = false,
    val isMikroTikWebFig: Boolean = false,
    val bridgeMethod: String = "SESSION_EXTRACTED",
    val cachedArchivePath: String? = null,
    val lastSavedTime: Long = 0L
)

sealed class PlatformBridgeUiState {
    data object Idle : PlatformBridgeUiState()
    data class Bridging(val step: String) : PlatformBridgeUiState()
    data class NeedsRouterDetails(
        val reason: String,
        val prefillHost: String = "",
        val prefillPort: Int = 8728,
        val prefillUsername: String = "admin",
        val prefillPassword: String = "",
        val prefillUseHttps: Boolean = false
    ) : PlatformBridgeUiState()
}

sealed class ConnectionState {
    data object Disconnected : ConnectionState()
    data class Verifying(val step: String, val progress: Float) : ConnectionState()
    data class Connected(
        val routerName: String,
        val ipAddress: String,
        val isDemo: Boolean,
        val isSyncing: Boolean = false,
        val isFromCache: Boolean = false,
        val isOffline: Boolean = false,
        val lastSyncTime: Long = System.currentTimeMillis(),
        val offlineReason: String = "",
        val platformBridgeOrigin: PlatformBridgeOrigin? = null
    ) : ConnectionState()
    data class WebPortal(
        val serverName: String,
        val url: String,
        val username: String,
        val password: String,
        val isAplusWifi: Boolean = false,
        val isMikroTikWebFig: Boolean = false,
        val subtitle: String = "",
        val targetPathUrl: String? = null,
        val isOfflinePreview: Boolean = false,
        val cachedArchivePath: String? = null,
        val lastSavedTime: Long = 0L
    ) : ConnectionState()
    data class Error(val message: String) : ConnectionState()
}

data class RouterResource(
    val uptime: String = "0s",
    val version: String = "",
    val boardName: String = "",
    val cpuLoad: Int = 0,
    val freeMemoryBytes: Long = 0L,
    val totalMemoryBytes: Long = 0L,
    val architecture: String = "",
    val rxSpeedKbps: Double = 0.0,
    val txSpeedKbps: Double = 0.0,
    val voltage: String = "",
    val temperature: String = "",
    val cpuFrequency: String = "",
    val hddFreeBytes: Long = 0L
)

data class RouterBoardInfo(
    val model: String = "",
    val serialNumber: String = "",
    val currentFirmware: String = "",
    val upgradeFirmware: String = "",
    val routerboard: Boolean = false
)

data class HotspotServerInfo(
    val id: String,
    val name: String = "hotspot1",
    val interfaceName: String = "bridge-hotspot",
    val profile: String = "hsprof1",
    val addressPool: String = "hs-pool",
    val addressesPerMac: Int = 1,
    val disabled: Boolean = false
)

data class SystemLogEntry(
    val id: String,
    val time: String,
    val topics: String,
    val message: String
)

data class IpPoolInfo(
    val id: String,
    val name: String,
    val ranges: String
)

data class InterfaceStats(
    val id: String,
    val name: String,
    val type: String,
    val macAddress: String = "",
    val rxBytes: Long = 0L,
    val txBytes: Long = 0L,
    val rxPackets: Long = 0L,
    val txPackets: Long = 0L,
    val rxSpeedKbps: Double = 0.0,
    val txSpeedKbps: Double = 0.0,
    val isRunning: Boolean = true,
    val disabled: Boolean = false,
    val comment: String = ""
)

data class HotspotActiveUser(
    val id: String,
    val user: String,
    val address: String,
    val macAddress: String,
    val uptime: String,
    val bytesIn: Long,
    val bytesOut: Long,
    val loginBy: String = "http-chap",
    val sessionTimeLeft: String = "",
    val comment: String = "",
    val hostName: String = "",
    val serverName: String = "",
    val nodeName: String = "",
    val deviceModel: String = ""
)

data class HotspotCard(
    val id: String,
    val name: String,
    val password: String,
    val profile: String = "default",
    val uptime: String = "0s",
    val bytesIn: Long = 0L,
    val bytesOut: Long = 0L,
    val limitUptime: String = "",
    val limitBytesTotal: Long = 0L,
    val comment: String = "",
    val disabled: Boolean = false,
    val price: String = "",
    val posAgent: String = "",
    val cardType: String = "hotspot", // "hotspot" or "usermanager"
    val createdAtHint: Long = 0L
) {
    val isUserManagerCard: Boolean
        get() = cardType.contains("usermanager", ignoreCase = true) || id.startsWith("um", ignoreCase = true) || id.startsWith("tum", ignoreCase = true)

    val isHotspotCard: Boolean
        get() = !isUserManagerCard

    val systemLabelAr: String
        get() = if (isUserManagerCard) "يوزرمانجر" else "هوتسبوت"

    val isExpiredQuota: Boolean
        get() {
            if (limitBytesTotal > 0L && (bytesIn + bytesOut) >= limitBytesTotal) return true
            val c = comment.lowercase()
            if (c.contains("traffic limit") || c.contains("quota") || c.contains("رصيد") || c.contains("البيانات") || c.contains("حجم") || c.contains("استنفاد")) return true
            return false
        }

    val isExpiredValidity: Boolean
        get() {
            if (limitUptime.isNotBlank() && uptime.isNotBlank()) {
                val upSec = parseCardUptimeSeconds(uptime)
                val limSec = parseCardUptimeSeconds(limitUptime)
                if (limSec > 0L && upSec >= limSec) return true
                if (uptime.trim() == limitUptime.trim() && uptime.trim() != "0s") return true
            }
            val c = comment.lowercase()
            if (c.contains("uptime limit") || c.contains("time limit") || c.contains("صلاحية") || c.contains("انتهى الوقت") || c.contains("انتهاء الوقت")) return true
            return false
        }

    val isExpired: Boolean
        get() {
            if (isExpiredQuota || isExpiredValidity) return true
            if (comment.contains("expired", ignoreCase = true) || comment.contains("منتهي", ignoreCase = true)) return true
            return false
        }

    val isManuallyDisabled: Boolean
        get() = disabled && !isExpired

    val expiryReason: String
        get() = when {
            isExpiredQuota -> "انتهى الرصيد (استنفاد حجم البيانات المحدد)"
            isExpiredValidity -> "انتهت الصلاحية (انقضاء وقت الكرت: ${limitUptime.ifBlank { uptime }})"
            comment.contains("expired", ignoreCase = true) || comment.contains("منتهي", ignoreCase = true) -> "كرت منتهي الصلاحية"
            disabled -> "معطل يدوياً من الإدارة"
            else -> "صالح ونشط"
        }

    val isActive: Boolean
        get() = !disabled && (bytesIn > 0 || bytesOut > 0 || (uptime.isNotBlank() && uptime != "0s")) && !isExpired

    val isUnused: Boolean
        get() = !disabled && (uptime.isBlank() || uptime == "0s") && bytesIn == 0L && bytesOut == 0L
}

private fun parseCardUptimeSeconds(uptime: String): Long {
    if (uptime.isBlank()) return 0L
    var total = 0L
    val clean = uptime.lowercase().replace(" ", "")
    val w = Regex("""(\d+)w""").find(clean)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    val d = Regex("""(\d+)d""").find(clean)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    val h = Regex("""(\d+)h""").find(clean)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    val m = Regex("""(\d+)m""").find(clean)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    val s = Regex("""(\d+)s""").find(clean)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    total += w * 604800L + d * 86400L + h * 3600L + m * 60L + s
    return total
}

data class HotspotProfile(
    val id: String,
    val name: String,
    val rateLimit: String = "",
    val sharedUsers: Int = 1,
    val sessionTimeout: String = "",
    val keepaliveTimeout: String = "",
    val price: String = "",
    val uploadLimit: String = "",
    val downloadLimit: String = "",
    val validity: String = "",
    val dataLimit: String = "",
    val source: String = "hotspot", // "hotspot", "usermanager_v7", or "usermanager_v6"
    val comment: String = "",
    val priceNumber: Double = 0.0,
    val costPrice: Double = 0.0
) {
    val isHotspot: Boolean
        get() = source.equals("hotspot", ignoreCase = true)

    val isUserManager: Boolean
        get() = source.contains("usermanager", ignoreCase = true)

    val systemTitleAr: String
        get() = if (isUserManager) "يوزرمانجر" else "هوتسبوت ميكروتك"
}

data class LocalNetworkInfo(
    val isConnectedToWifi: Boolean = false,
    val wifiSsid: String? = null,
    val deviceIp: String? = null,
    val gatewayIp: String? = null
)

enum class CodeCharType {
    NUMBERS_ONLY,
    LETTERS_AND_NUMBERS,
    LETTERS_ONLY
}

data class BatchGenerationConfig(
    val count: Int = 20,
    val profile: String = "1 Hour - 1000MB",
    val prefix: String = "",
    val codeLength: Int = 6,
    val characterSet: CodeCharType = CodeCharType.NUMBERS_ONLY,
    val isSingleCode: Boolean = true,
    val timeLimit: String = "1d",
    val dataLimitMB: Long = 1024L,
    val price: String = "500 ر.ي",
    val batchComment: String = "دفعة اليوم",
    val posAgentId: Long = 0L,
    val posAgentName: String = "",
    val discountPercent: Double = 0.0,
    val targetSystem: String = "usermanager", // "usermanager" or "hotspot"
    val profileSource: String = "usermanager_v7", // "usermanager_v7", "usermanager_v6", "hotspot"
    val startDisabled: Boolean = false,
    val includeSerialInComment: Boolean = false,
    val serialStartNumber: Long = 1L
)

data class BatchCardGenerationResult(
    val totalRequested: Int,
    val successfulCards: List<HotspotCard>,
    val failedCards: List<HotspotCard> = emptyList(),
    val failureReasons: List<String> = emptyList()
) {
    val isCompleteSuccess: Boolean get() = failedCards.isEmpty() && successfulCards.size == totalRequested
    val isPartialSuccess: Boolean get() = successfulCards.isNotEmpty() && failedCards.isNotEmpty()
    val isTotalFailure: Boolean get() = successfulCards.isEmpty()
}

data class IpBinding(
    val id: String,
    val macAddress: String,
    val address: String,
    val type: String = "bypassed", // bypassed, regular, blocked
    val comment: String = "",
    val disabled: Boolean = false
)

data class DiscoveredRouter(
    val ip: String = "",
    val port: Int = 8728,
    val isReachable: Boolean = false,
    val useHttps: Boolean = false,
    val networkSsid: String = "",
    val statusMessage: String = "",
    val openPorts: List<Int> = emptyList(),
    val serviceType: String = "",
    val isCloudWebPortal: Boolean = false,
    val detectedServerKind: String = ""
)

data class NodeConnectedClient(
    val id: String,
    val cardName: String,
    val ipAddress: String,
    val macAddress: String,
    val signalDbm: String = "",
    val ccqRate: String = "",
    val rxRateMbps: Double = 0.0,
    val txRateMbps: Double = 0.0,
    val uptime: String = "",
    val bytesUsed: Long = 0L,
    val deviceInfo: DeviceIdentification = DeviceIdentification()
)

enum class NodeStatus(val labelAr: String) {
    ACTIVE("متصل (نشط)"),
    OFFLINE("مغلق / لا يوجد رد"),
    NO_INTERNET("مقطوع الإنترنت"),
    DISABLED("معطل / غير مؤرشف");

    val titleAr: String get() = labelAr
}

enum class NetworkNodeType(val labelAr: String) {
    MAIN_TOWER("برج رئيسي"),
    DISTRIBUTION("نقطة توزيع"),
    HOME_NODE("نقطة منزلية");

    val titleAr: String get() = labelAr
}

data class NetworkNode(
    val id: String,
    val name: String,
    val ipAddress: String,
    val macAddress: String = "",
    val interfaceName: String = "",
    val model: String = "",
    val role: String = "", // أكسس بوينت, برج رئيسي, موجه فرعي, سيرفر Starlink, نقطة منزلية
    val nodeType: NetworkNodeType = NetworkNodeType.DISTRIBUTION,
    val status: NodeStatus = NodeStatus.OFFLINE,
    val parentTowerId: String? = null,
    val parentTowerName: String? = null,
    val isOnline: Boolean = (status == NodeStatus.ACTIVE || status == NodeStatus.NO_INTERNET),
    val pingMs: Long = 0L,
    val connectedUsers: Int = 0,
    val uptime: String = "",
    val rxSpeedKbps: Double = 0.0,
    val txSpeedKbps: Double = 0.0,
    val totalBytesConsumed: Long = 0L,
    val signalDbm: String = "",
    val location: String = "",
    val cpuLoadPercent: Int = 0,
    val memoryUsagePercent: Int = 0,
    val temperature: String = "",
    val voltage: String = "",
    val frequency: String = "",
    val channelWidth: String = "",
    val ssid: String = "",
    val firmwareVersion: String = "",
    val vlanId: Int? = null,
    val parentInterface: String? = null,
    val lastSeenTime: Long = 0L,
    val lastCheckTime: Long = 0L,
    val connectedClients: List<NodeConnectedClient> = emptyList()
) {
    val effectiveStatus: NodeStatus
        get() = when {
            status == NodeStatus.DISABLED -> NodeStatus.DISABLED
            status == NodeStatus.NO_INTERNET -> NodeStatus.NO_INTERNET
            !isOnline || status == NodeStatus.OFFLINE -> NodeStatus.OFFLINE
            else -> NodeStatus.ACTIVE
        }

    val statusColorRgb: Long
        get() = when (effectiveStatus) {
            NodeStatus.ACTIVE -> 0xFF2E7D32 // أخضر: للنقاط المفعلة والنشطة
            NodeStatus.OFFLINE -> 0xFFC62828 // أحمر: للنقاط المغلقة (لا يوجد رد)
            NodeStatus.NO_INTERNET -> 0xFFEF6C00 // برتقالي/أصفر: لمشاكل الإنترنت
            NodeStatus.DISABLED -> 0xFF757575 // رمادي: غير مؤرشفة أو معطلة
        }

    val statusTitleAr: String
        get() = when (effectiveStatus) {
            NodeStatus.ACTIVE -> "متصل (نشط)"
            NodeStatus.OFFLINE -> "مغلق / لا يوجد رد"
            NodeStatus.NO_INTERNET -> "مقطوع الإنترنت"
            NodeStatus.DISABLED -> "معطل / غير مؤرشف"
        }

    val hasIssue: Boolean
        get() {
            if (effectiveStatus == NodeStatus.OFFLINE || effectiveStatus == NodeStatus.NO_INTERNET) return true
            if (!isOnline) return true
            if (cpuLoadPercent > 70) return true
            if (pingMs > 80) return true
            val tempVal = temperature.removeSuffix("°C").toIntOrNull() ?: 0
            if (tempVal > 50) return true
            return false
        }

    val issueDescription: String
        get() {
            if (effectiveStatus == NodeStatus.OFFLINE) return "النقطة مغلقة تماماً (لا يوجد رد نهائياً من الـ IP)"
            if (effectiveStatus == NodeStatus.NO_INTERNET) return "يوجد اتصال مع الراوتر ولكن مقطوع الإنترنت (Gateway unreachable)"
            if (effectiveStatus == NodeStatus.DISABLED) return "النقطة معطلة يدوياً أو غير مؤرشفة"
            if (!isOnline) return "النقطة طافية/غير متصلة بالشبكة"
            if (cpuLoadPercent > 70) return "ضغط عالي على المعالج ($cpuLoadPercent%)"
            if (pingMs > 80) return "بطء استجابة وارتفاع Ping (${pingMs}ms)"
            val tempVal = temperature.removeSuffix("°C").toIntOrNull() ?: 0
            if (tempVal > 50) return "ارتفاع حرارة الجهاز ($temperature)"
            return "النقطة مستقرة وتعمل بانتظام"
        }
}

enum class NodeSortOption(val title: String) {
    FAULTY_FIRST("الأعطال والمشاكل أولاً ⚠️"),
    MOST_USERS("الأكثر مستخدمين 🔥"),
    HIGHEST_CONSUMPTION("الأعلى استهلاكاً 📊"),
    HIGHEST_CPU("الأعلى ضغطاً (CPU) ⚡"),
    LOWEST_PING("الأسرع استجابة (Ping) 📶"),
    ONLINE_FIRST("المتصلة أولاً 🟢"),
    NAME_ASC("الأبجدي (أ - ي) 🔤")
}

enum class DeviceCategory(val title: String) {
    ANDROID_PHONE("هاتف أندرويد"),
    IPHONE_IPAD("آيفون / آيباد"),
    LAPTOP_PC("كمبيوتر / لابتوب"),
    ROUTER_AP("أكسس بوينت / راوتر"),
    SMART_DEVICE("شاشة ذكية / جهاز ذكي")
}

data class DeviceIdentification(
    val brand: String = "غير معروف",
    val modelName: String = "جهاز شبكة",
    val osName: String = "",
    val category: DeviceCategory = DeviceCategory.ANDROID_PHONE,
    val macVendor: String = ""
)

data class HourlyUsageItem(
    val hourLabel: String,
    val bytesUsed: Long,
    val downloadBytes: Long,
    val uploadBytes: Long,
    val note: String = "",
    val timeAndDateText: String = ""
)

data class UserSessionRecord(
    val id: String,
    val username: String,
    val ipAddress: String,
    val macAddress: String,
    val isOnline: Boolean = false,
    val loginTime: String = "",
    val logoutTime: String = "",
    val duration: String = "0s",
    val bytesIn: Long = 0L,
    val bytesOut: Long = 0L,
    val totalBytes: Long = 0L,
    val terminateReason: String = "",
    val profile: String = "",
    val price: String = "",
    val deviceInfo: DeviceIdentification = DeviceIdentification(),
    val comment: String = "",
    val nodeName: String = "",
    val packageLimitBytes: Long = 0L,
    val isQuotaExhausted: Boolean = false,
    val hourlyUsageList: List<HourlyUsageItem> = emptyList()
)

data class UserActivityEvent(
    val id: String,
    val username: String,
    val eventType: String, // تسجيل دخول, تسجيل خروج, استهلاك باقة, طرد مستخدم
    val timestamp: String,
    val details: String,
    val ipAddress: String,
    val macAddress: String,
    val deviceInfo: DeviceIdentification = DeviceIdentification()
)

data class AdminUser(
    val id: String,
    val username: String,
    val fullName: String,
    val role: String, // "مدير عام (Full Admin)", "مشرف كروت", "مدير أسعار وإعدادات", "مراقب"
    val permissions: List<String>,
    val lastActiveTime: String,
    val ipAddress: String,
    val isActive: Boolean = true,
    val password: String = "1234"
)

data class AuditLogEntry(
    val id: String,
    val adminUsername: String,
    val actionType: String, // "إضافة كروت", "تعديل أسعار", "تغيير إعدادات", "تسجيل دخول", "طرد مستخدم"
    val description: String,
    val timestamp: String,
    val ipAddress: String,
    val severity: String = "INFO" // INFO, WARNING, CRITICAL
)

data class PackageTemplate(
    val id: String,
    val title: String,
    val subtitle: String,
    val defaultRateLimit: String,
    val defaultSessionTimeout: String,
    val defaultPrice: String,
    val defaultCostPrice: Double = 0.0,
    val defaultDataQuota: String = "",
    val sharedUsers: Int = 1,
    val badge: String = ""
)

val PREDEFINED_PACKAGE_TEMPLATES = listOf(
    PackageTemplate(
        id = "tpl_1h_express",
        title = "ساعة تيربو (1 Hour Express)",
        subtitle = "سرعة فائقة لتصفح سريع",
        defaultRateLimit = "2M/4M",
        defaultSessionTimeout = "1h",
        defaultPrice = "100 ر.ي",
        defaultCostPrice = 40.0,
        defaultDataQuota = "500MB",
        sharedUsers = 1,
        badge = "سريعة"
    ),
    PackageTemplate(
        id = "tpl_3h_standard",
        title = "3 ساعات قياسية (3 Hours Standard)",
        subtitle = "مناسبة للدراسة وتصفح الوسائط",
        defaultRateLimit = "2M/3M",
        defaultSessionTimeout = "3h",
        defaultPrice = "200 ر.ي",
        defaultCostPrice = 80.0,
        defaultDataQuota = "1024MB",
        sharedUsers = 1,
        badge = "اقتصادية"
    ),
    PackageTemplate(
        id = "tpl_1d_unlimited",
        title = "باقة يومية غير محدودة (1 Day Unlimited)",
        subtitle = "يوم كامل 24 ساعة بدون انقطاع",
        defaultRateLimit = "3M/6M",
        defaultSessionTimeout = "1d",
        defaultPrice = "500 ر.ي",
        defaultCostPrice = 200.0,
        defaultDataQuota = "3072MB",
        sharedUsers = 1,
        badge = "الأكثر طلباً"
    ),
    PackageTemplate(
        id = "tpl_3d_family",
        title = "3 أيام عائلية (3 Days Family)",
        subtitle = "مشاركة لجهازين مع سرعة مستقرة",
        defaultRateLimit = "4M/8M",
        defaultSessionTimeout = "3d",
        defaultPrice = "1200 ر.ي",
        defaultCostPrice = 500.0,
        defaultDataQuota = "8192MB",
        sharedUsers = 2,
        badge = "عائلية"
    ),
    PackageTemplate(
        id = "tpl_7d_gold",
        title = "باقة أسبوعية ذهبية (1 Week Gold)",
        subtitle = "صلاحية 7 أيام كاملة بسرعة مضاعفة",
        defaultRateLimit = "5M/10M",
        defaultSessionTimeout = "7d",
        defaultPrice = "2500 ر.ي",
        defaultCostPrice = 1000.0,
        defaultDataQuota = "16384MB",
        sharedUsers = 2,
        badge = "توفير"
    ),
    PackageTemplate(
        id = "tpl_30d_monthly",
        title = "باقة شهرية فائقة (1 Month Super)",
        subtitle = "اشتراك شهري 30 يوماً للمكاتب والمنازل",
        defaultRateLimit = "8M/16M",
        defaultSessionTimeout = "30d",
        defaultPrice = "6000 ر.ي",
        defaultCostPrice = 2500.0,
        defaultDataQuota = "65536MB",
        sharedUsers = 3,
        badge = "VIP"
    ),
    PackageTemplate(
        id = "tpl_gaming",
        title = "باقة ألعاب بينج منخفض (Gaming Pro)",
        subtitle = "أولوية قصوى لحزم الألعاب والأونلاين",
        defaultRateLimit = "10M/20M",
        defaultSessionTimeout = "1d",
        defaultPrice = "700 ر.ي",
        defaultCostPrice = 300.0,
        defaultDataQuota = "5120MB",
        sharedUsers = 1,
        badge = "Gaming"
    ),
    PackageTemplate(
        id = "tpl_night_owl",
        title = "باقة ليلية مخفضة (Night Owl)",
        subtitle = "صلاحية 12 ساعة من الليل للصباح",
        defaultRateLimit = "4M/8M",
        defaultSessionTimeout = "12h",
        defaultPrice = "300 ر.ي",
        defaultCostPrice = 120.0,
        defaultDataQuota = "4096MB",
        sharedUsers = 1,
        badge = "ليلي"
    )
)

data class BandwidthPoint(
    val timestamp: Long,
    val rxKbps: Double,
    val txKbps: Double
)

data class PeakHourStat(
    val hour: Int,
    val userCount: Int,
    val isPeak: Boolean,
    val percentage: Float
)

data class PackageConsumptionStat(
    val profileName: String,
    val activeUsersCount: Int,
    val totalCardsCount: Int,
    val totalBytes: Long,
    val formattedTraffic: String,
    val percentage: Float,
    val revenueAmount: Double
)

enum class TimeFilterRange(val title: String) {
    ALL("الكل"),
    TODAY("اليوم"),
    WEEK("هذا الأسبوع"),
    MONTH("هذا الشهر")
}

data class DetailedPackageProfitStat(
    val profileName: String,
    val costPrice: Double = 0.0,
    val salePrice: Double = 0.0,
    val profitPerCard: Double = 0.0, // salePrice - costPrice
    val profitMarginPercent: Double = 0.0, // (profitPerCard / salePrice * 100)
    val totalCardsGenerated: Int = 0,
    val soldCardsCount: Int = 0,
    val activeCardsCount: Int = 0,
    val unusedCardsCount: Int = 0,
    val expiredCardsCount: Int = 0,
    val totalRevenue: Double = 0.0, // soldCardsCount * salePrice
    val totalCost: Double = 0.0, // soldCardsCount * costPrice
    val netProfit: Double = 0.0, // totalRevenue - totalCost
    val profitSharePercent: Float = 0f, // percentage of total network profit
    val salesSharePercent: Float = 0f // percentage of total cards sold
)

data class RevenueAnalyticsSummary(
    val totalEstimatedRevenue: Double = 0.0,
    val activeRevenue: Double = 0.0,
    val availableInventoryValue: Double = 0.0,
    val totalCardsCount: Int = 0,
    val activeCardsCount: Int = 0,
    val unusedCardsCount: Int = 0,
    val expiredCardsCount: Int = 0,
    val topSellingPackage: String = "غير محدد",
    val topSellingPackageCount: Int = 0,
    val averageCardPrice: Double = 0.0,
    val totalCost: Double = 0.0,
    val totalNetProfit: Double = 0.0,
    val averageProfitMarginPercent: Double = 0.0,
    val topProfitablePackage: String = "غير محدد",
    val topProfitablePackageProfit: Double = 0.0,
    val selectedTimeFilter: TimeFilterRange = TimeFilterRange.ALL
)

data class MonthlyPackageSales(
    val packageName: String,
    val cardsSold: Int = 0,
    val totalRevenue: Double = 0.0,
    val netProfit: Double = 0.0,
    val sharePercentage: Float = 0f
)

data class DailySalesPoint(
    val dayNumber: Int,
    val dayLabel: String,
    val cardsSold: Int = 0,
    val revenue: Double = 0.0,
    val profit: Double = 0.0
)

data class MonthlySalesSummary(
    val monthKey: String, // e.g. "2026-10"
    val monthName: String, // e.g. "أكتوبر 2026"
    val totalCardsGenerated: Int = 0,
    val totalCardsSold: Int = 0,
    val totalCardsUnsold: Int = 0,
    val totalRevenue: Double = 0.0,
    val totalCost: Double = 0.0,
    val netProfit: Double = 0.0,
    val potentialUnsoldValue: Double = 0.0,
    val salesPercentage: Float = 0f, // (sold / total) * 100
    val targetDeficit: Double = 0.0, // target gap or unrealized sales
    val isCurrentMonth: Boolean = false,
    val growthRatePercent: Double = 0.0,
    val packageBreakdown: List<MonthlyPackageSales> = emptyList(),
    val dailyBreakdown: List<DailySalesPoint> = emptyList(),
    val totalBytesConsumed: Long = 0L
)

data class NetworkConsumptionReport(
    val totalDownloadBytes: Long = 0L,
    val totalUploadBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val totalSessionsCount: Int = 0,
    val activeSessionsCount: Int = 0,
    val offlineSessionsCount: Int = 0,
    val expiredCardsCount: Int = 0,
    val quotaExhaustedCount: Int = 0,
    val timeExpiredCount: Int = 0,
    val averageBytesPerUser: Long = 0L,
    val topPackagesByConsumption: List<PackageConsumptionSummary> = emptyList(),
    val topDevicesByConsumption: List<DeviceConsumptionSummary> = emptyList(),
    val expiredCardsList: List<ExpiredCardSummary> = emptyList(),
    val selectedTimeFilter: TimeFilterRange = TimeFilterRange.ALL
)

data class PackageConsumptionSummary(
    val profileName: String,
    val totalBytes: Long,
    val sessionsCount: Int,
    val percentageOfTotal: Float
)

data class DeviceConsumptionSummary(
    val deviceBrand: String,
    val deviceModel: String,
    val macAddress: String,
    val username: String,
    val totalBytes: Long
)

data class ExpiredCardSummary(
    val cardId: String,
    val cardName: String,
    val profile: String,
    val price: String,
    val uptime: String,
    val limitUptime: String,
    val totalBytes: Long,
    val limitBytes: Long,
    val expiredReason: String,
    val isQuotaExhausted: Boolean,
    val isTimeExpired: Boolean,
    val lastSeenDate: String = "سجل الأرشيف"
)
