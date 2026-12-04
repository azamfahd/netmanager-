package com.example.ui.viewmodel

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.cloud.CloudSettlementRequest
import com.example.data.cloud.CloudSyncCoordinator
import com.example.data.cloud.CloudSyncUiState
import com.example.data.cloud.CloudWorkspaceActivity
import com.example.data.cloud.CloudWorkspaceInvite
import com.example.data.cloud.CloudWorkspaceMember
import com.example.data.cloud.FirestoreCloudSyncRepository
import com.example.data.cloud.FirestoreWorkspaceRepository
import com.example.data.cloud.LicenseManager
import com.example.data.cloud.WorkspaceCoordinator
import com.example.data.cloud.WorkspacePermission
import com.example.data.cloud.WorkspaceRoleTemplate
import com.example.data.cloud.WorkspaceSessionScope
import com.example.data.local.AppDatabase
import com.example.data.local.BatchHistoryEntity
import com.example.data.local.LocalSecretCipher
import com.example.data.local.WorkspaceQuotaCardEntity
import com.example.data.local.PosAgentEntity
import com.example.data.local.PosAgentSummary
import com.example.data.local.PosCardAssignmentEntity
import com.example.data.local.PosPaymentEntity
import com.example.data.local.SavedRouterEntity
import com.example.data.local.SystemEventLogEntity
import com.example.data.local.toUserSessionRecord
import com.example.data.local.RouterTaskQueueManager
import com.example.data.local.RouterTaskEntity
import com.example.data.model.BatchCardGenerationResult
import com.example.data.model.BatchGenerationConfig
import com.example.data.model.ConnectionState
import com.example.data.model.HotspotActiveUser
import com.example.data.model.HotspotCard
import com.example.data.model.HotspotProfile
import com.example.data.model.CardBatchGroup
import com.example.data.model.IpBinding
import com.example.data.model.LocalNetworkInfo
import com.example.data.model.PlatformBridgeOrigin
import com.example.data.model.PlatformBridgeUiState
import com.example.data.model.RouterConnectionConfig
import com.example.data.model.RouterResource
import com.example.BuildConfig
import com.example.data.model.GitHubReleaseInfo
import com.example.data.model.UpdateCheckState
import com.example.data.model.UpdateDownloadState
import com.example.data.model.DetailedPackageProfitStat
import com.example.data.model.MonthlyPackageSales
import com.example.data.model.DailySalesPoint
import com.example.data.util.AppUpdateManager
import com.example.data.util.FinanceAnalyticsEngine
import com.example.data.util.StockActivationResult
import com.example.data.util.VoucherSerialEngine
import com.example.data.network.BridgeAttemptOutcome
import com.example.data.network.MikrotikRepository
import com.example.data.network.NetworkUtils
import com.example.data.network.PlatformBridgeEngine
import com.example.data.network.PlatformEndpointMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray

enum class CardFilter {
    ALL,
    BATCHES,
    ACTIVE,
    UNUSED,
    EXPIRED,
    EXPIRED_QUOTA,
    EXPIRED_VALIDITY
}

enum class CardSystemFilter {
    ALL,
    HOTSPOT,
    USER_MANAGER
}

enum class ProfileSystemFilter {
    ALL,
    HOTSPOT,
    USER_MANAGER
}

class MainViewModel(
    private val repository: MikrotikRepository,
    private val database: AppDatabase,
    private val appContext: Context? = null
) : ViewModel() {

    private val workspaceRepo: FirestoreWorkspaceRepository? = appContext?.let { ctx ->
        FirestoreWorkspaceRepository(ctx)
    }

    private val licenseManager: LicenseManager? = appContext?.let { ctx ->
        LicenseManager(
            repo = com.example.data.cloud.FirestoreLicenseRepository(ctx),
            workspaceRepo = workspaceRepo,
            database = database
        )
    }

    private val cloudSyncCoordinator: CloudSyncCoordinator? = appContext?.let { ctx ->
        CloudSyncCoordinator(
            cloudRepo = FirestoreCloudSyncRepository(ctx),
            database = database,
            appContext = ctx,
            workspaceRepo = workspaceRepo,
            onWorkspacePermissionDenied = { licenseManager?.notifyWorkspacePermissionDenied() }
        )
    }

    private val workspaceCoordinator: WorkspaceCoordinator? = if (appContext != null && workspaceRepo != null && licenseManager != null) {
        WorkspaceCoordinator(
            workspaceRepo = workspaceRepo,
            licenseManager = licenseManager,
            cloudSyncCoordinator = cloudSyncCoordinator,
            database = database,
            appContext = appContext
        )
    } else null

    val cloudSyncUiState: StateFlow<CloudSyncUiState> =
        cloudSyncCoordinator?.syncUiState ?: MutableStateFlow(CloudSyncUiState.SignedOut)

    val licenseUiState: StateFlow<com.example.data.cloud.LicenseUiState> =
        licenseManager?.licenseUiState ?: MutableStateFlow(com.example.data.cloud.LicenseUiState.Checking)

    val workspaceScope: StateFlow<WorkspaceSessionScope> =
        licenseManager?.workspaceScope ?: MutableStateFlow(WorkspaceSessionScope())

    val workspaceInvites: StateFlow<List<CloudWorkspaceInvite>> =
        workspaceCoordinator?.workspaceInvites ?: MutableStateFlow(emptyList())

    val workspaceMembers: StateFlow<List<CloudWorkspaceMember>> =
        workspaceCoordinator?.workspaceMembers ?: MutableStateFlow(emptyList())

    val workspaceSettlements: StateFlow<List<CloudSettlementRequest>> =
        workspaceCoordinator?.workspaceSettlements ?: MutableStateFlow(emptyList())

    val ownQuotaCards: StateFlow<List<WorkspaceQuotaCardEntity>> =
        workspaceCoordinator?.ownQuotaCards ?: MutableStateFlow(emptyList())

    val workspaceActivities: StateFlow<List<CloudWorkspaceActivity>> =
        workspaceCoordinator?.workspaceActivities ?: MutableStateFlow(emptyList())

    val isOwnerAdmin: StateFlow<Boolean> =
        licenseManager?.isOwnerAdmin ?: MutableStateFlow(false)

    val adminSubscriptions: StateFlow<List<com.example.data.cloud.CloudSubscriptionRecord>> =
        licenseManager?.adminSubscriptions ?: MutableStateFlow(emptyList())

    val pendingAdminCount: StateFlow<Int> =
        licenseManager?.pendingAdminCount ?: MutableStateFlow(0)

    val isGuestTrialMode: StateFlow<Boolean> =
        licenseManager?.isGuestTrialMode ?: MutableStateFlow(false)

    fun startGuestTrial() {
        licenseManager?.startGuestTrial()
    }

    fun exitGuestTrialMode() {
        licenseManager?.exitGuestTrialMode()
    }

    fun getGuestTrialSummary(): com.example.data.cloud.GuestTrialSummary? {
        return licenseManager?.getGuestTrialSummary()
    }

    fun stagePendingActivationDraft(draft: com.example.data.cloud.PendingActivationDraft?) {
        licenseManager?.stageActivationDraft(draft)
    }

    fun stageWorkspaceInviteCode(code: String) {
        licenseManager?.stageInviteCode(code)
    }

    suspend fun redeemWorkspaceInviteCode(code: String): Result<String> {
        return licenseManager?.redeemInviteCodeNow(code)
            ?: Result.failure(IllegalStateException("خدمة المساحات غير متوفرة"))
    }

    fun bindCloudUser(uid: String, email: String, displayName: String) {
        licenseManager?.start(
            uid = uid,
            email = email,
            displayName = displayName,
            onActivationAutoSubmitted = { msg ->
                viewModelScope.launch {
                    _toastEvent.emit(msg)
                }
            }
        )
        workspaceCoordinator?.bind(uid, email, displayName)
    }

    fun unbindCloudUser() {
        licenseManager?.stop()
        workspaceCoordinator?.unbind()
        cloudSyncCoordinator?.stop()
    }

    fun syncCloudNow() {
        cloudSyncCoordinator?.syncNow()
        viewModelScope.launch {
            workspaceCoordinator?.syncPendingOfflineQuotaSales()
        }
    }

    suspend fun saveWorkspaceMemberInvite(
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
        val coord = workspaceCoordinator
            ?: return Result.failure(IllegalStateException("خدمة الفريق غير متاحة"))
        return coord.saveOrInviteMember(
            workspaceName = workspaceName,
            memberEmail = memberEmail,
            memberDisplayName = memberDisplayName,
            inviteCode = inviteCode,
            roleTemplate = roleTemplate,
            permissions = permissions,
            allowedRouterKeys = allowedRouterKeys,
            creditLimit = creditLimit,
            creditLimitEnforced = creditLimitEnforced,
            discountPercent = discountPercent
        )
    }

    suspend fun toggleWorkspaceMemberStatus(
        inviteId: String,
        memberUid: String,
        enable: Boolean
    ): Result<Unit> {
        val coord = workspaceCoordinator
            ?: return Result.failure(IllegalStateException("خدمة الفريق غير متاحة"))
        return coord.toggleMemberStatus(inviteId, memberUid, enable)
    }

    suspend fun assignQuotaCardsToWorkspaceMember(
        member: CloudWorkspaceMember,
        selectedCards: List<HotspotCard>
    ): Result<Int> {
        val coord = workspaceCoordinator
            ?: return Result.failure(IllegalStateException("خدمة الفريق غير متاحة"))
        val routerIp = activeRouterIpKey().ifBlank { _currentConfig.value.ipAddress }
        val pricingsByName = packagePricings.value.associateBy { it.profileName.trim().lowercase() }
        val withPrices = selectedCards.map { card ->
            val explicit = parseBatchPriceValue(card.price)
            val fallback = pricingsByName[card.profile.trim().lowercase()]?.salePrice ?: 0.0
            card to (if (explicit > 0.0) explicit else fallback)
        }
        return coord.assignCardsQuotaToMember(
            member = member,
            routerKey = routerIp,
            routerIp = routerIp,
            cardsWithPrice = withPrices
        )
    }

    suspend fun processWorkspaceSettlementRequest(
        request: CloudSettlementRequest,
        approve: Boolean,
        ownerNote: String
    ): Result<Unit> {
        val coord = workspaceCoordinator
            ?: return Result.failure(IllegalStateException("خدمة الفريق غير متاحة"))
        return coord.processSettlementRequest(request, approve, ownerNote)
    }

    suspend fun submitMyCashboxSettlementRequest(
        amount: Double,
        note: String
    ): Result<CloudSettlementRequest> {
        val coord = workspaceCoordinator
            ?: return Result.failure(IllegalStateException("خدمة الصندوق غير متاحة"))
        return coord.submitMySettlementRequest(amount, note)
    }

    fun sellQuotaCardFromCashbox(quota: WorkspaceQuotaCardEntity) {
        val matchingCard = cards.value.firstOrNull { it.name.equals(quota.cardName, ignoreCase = true) }
            ?: HotspotCard(
                id = quota.quotaId,
                name = quota.cardName,
                password = quota.cardPassword,
                profile = quota.profileName,
                price = quota.priceAmount.toInt().toString(),
                comment = quota.batchId,
                disabled = false
            )
        verifyAndActivateCard(matchingCard)
    }

    private fun checkPermissionOrToast(permission: WorkspacePermission, denyMessage: String): Boolean {
        if (!workspaceScope.value.hasPermission(permission)) {
            _toastEvent.tryEmit("🔒 $denyMessage")
            return false
        }
        return true
    }

    suspend fun refreshLicenseStatus(): Result<Unit> {
        return licenseManager?.refreshNow()
            ?: Result.failure(IllegalStateException("خدمة التراخيص غير متوفرة"))
    }

    suspend fun submitActivationRequest(
        planOption: com.example.data.cloud.SubscriptionPlanOption,
        contactPhone: String,
        note: String
    ): Result<Unit> {
        return licenseManager?.submitActivationRequest(planOption, contactPhone, note)
            ?: Result.failure(IllegalStateException("خدمة التراخيص غير متوفرة"))
    }

    suspend fun adminApproveOrExtendSubscription(
        targetUid: String,
        durationDays: Int,
        planLabel: String,
        adminNote: String,
        extendExistingIfActive: Boolean
    ): Result<Unit> {
        return licenseManager?.adminApproveOrExtend(
            targetUid = targetUid,
            durationDays = durationDays,
            planLabel = planLabel,
            adminNote = adminNote,
            extendExistingIfActive = extendExistingIfActive
        ) ?: Result.failure(IllegalStateException("خدمة التراخيص غير متوفرة"))
    }

    suspend fun adminRejectSubscriptionRequest(targetUid: String, adminNote: String): Result<Unit> {
        return licenseManager?.adminReject(targetUid, adminNote)
            ?: Result.failure(IllegalStateException("خدمة التراخيص غير متوفرة"))
    }

    suspend fun adminSetUserSuspended(targetUid: String, suspended: Boolean, adminNote: String): Result<Unit> {
        return licenseManager?.adminSetSuspended(targetUid, suspended, adminNote)
            ?: Result.failure(IllegalStateException("خدمة التراخيص غير متوفرة"))
    }

    suspend fun adminGrantFreshTrial(targetUid: String, days: Int, adminNote: String): Result<Unit> {
        return licenseManager?.adminGrantTrial(targetUid, days, adminNote)
            ?: Result.failure(IllegalStateException("خدمة التراخيص غير متوفرة"))
    }



    data class ConflictData(
        val recordType: String,
        val recordName: String,
        val localValue: String,
        val remoteValue: String,
        val onResolve: (Boolean) -> Unit
    )

    private val _conflictPromptState = MutableStateFlow<ConflictData?>(null)
    val conflictPromptState: StateFlow<ConflictData?> = _conflictPromptState.asStateFlow()

    fun promptOwnerForConflict(recordType: String, recordName: String, localVal: String, remoteVal: String, onResolve: (Boolean) -> Unit) {
        _conflictPromptState.value = ConflictData(recordType, recordName, localVal, remoteVal, onResolve)
    }

    fun dismissConflictPrompt(keepLocal: Boolean) {
        val current = _conflictPromptState.value
        current?.onResolve?.invoke(keepLocal)
        _conflictPromptState.value = null
    }

    private val _updateCheckState = MutableStateFlow<UpdateCheckState>(UpdateCheckState.Idle)
    val updateCheckState: StateFlow<UpdateCheckState> = _updateCheckState.asStateFlow()

    val updateDownloadState: StateFlow<UpdateDownloadState> = AppUpdateManager.downloadState

    fun cancelDownloadUpdate() {
        if (appContext != null) {
            val stopIntent = Intent(appContext, com.example.data.util.AppUpdateService::class.java)
            appContext.stopService(stopIntent)
        }
        AppUpdateManager.updateState(UpdateDownloadState.Idle)
        _toastEvent.tryEmit("⏸️ تم إيقاف التحميل.")
    }

    private val _showUpdateBanner = MutableStateFlow(false)
    val showUpdateBanner: StateFlow<Boolean> = _showUpdateBanner.asStateFlow()

    private val _autoUpdateMinorReleases = MutableStateFlow(true)
    val autoUpdateMinorReleases: StateFlow<Boolean> = _autoUpdateMinorReleases.asStateFlow()

    fun setAutoUpdateMinorReleases(enabled: Boolean) {
        _autoUpdateMinorReleases.value = enabled
    }

    val currentAppVersion: String = BuildConfig.VERSION_NAME

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _currentConfig = MutableStateFlow(RouterConnectionConfig())
    val currentConfig: StateFlow<RouterConnectionConfig> = _currentConfig.asStateFlow()

    private val _localNetworkInfo = MutableStateFlow(LocalNetworkInfo())
    val localNetworkInfo: StateFlow<LocalNetworkInfo> = _localNetworkInfo.asStateFlow()

    private val _discoveredRouter = MutableStateFlow<com.example.data.model.DiscoveredRouter?>(null)
    val discoveredRouter: StateFlow<com.example.data.model.DiscoveredRouter?> = _discoveredRouter.asStateFlow()

    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    val savedRouters: StateFlow<List<SavedRouterEntity>> = database.appDao().getAllSavedRouters()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val batchHistory: StateFlow<List<BatchHistoryEntity>> = combine(
        _connectionState,
        _currentConfig,
        database.appDao().getAllBatches()
    ) { conn, cfg, batches ->
        val activeIp = when (conn) {
            is ConnectionState.Connected -> conn.ipAddress.ifBlank { cfg.ipAddress }.trim()
            else -> ""
        }
        if (activeIp.isNotBlank()) {
            batches.filter { it.routerIp.isBlank() || it.routerIp == activeIp }
        } else {
            batches
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Local Task Queue for Offline Operations & Exponential Backoff (API + Platform)
    val taskQueueManager = RouterTaskQueueManager(database.appDao(), appContext) { task ->
        cloudSyncCoordinator?.pushRouterTask(task)
    }
    val pendingTasksCount: StateFlow<Int> = database.appDao().getPendingTaskCountFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val isProcessingQueue: StateFlow<Boolean> = taskQueueManager.isProcessing

    fun processTaskQueueNow() {
        viewModelScope.launch {
            _toastEvent.emit("جاري معالجة طابور العمليات المؤجلة مع الراوتر...")
            val result = taskQueueManager.forceRetryAllPending(repository)
            _toastEvent.emit(result.message)
        }
    }

    val resourceState: StateFlow<RouterResource> = repository.resourceState
    val routerBoardInfo: StateFlow<com.example.data.model.RouterBoardInfo> = repository.routerBoardInfo
    val hotspotServers: StateFlow<List<com.example.data.model.HotspotServerInfo>> = repository.hotspotServers
    val systemLogs: StateFlow<List<com.example.data.model.SystemLogEntry>> = repository.systemLogs
    val ipPools: StateFlow<List<com.example.data.model.IpPoolInfo>> = repository.ipPools
    val interfaceStats: StateFlow<List<com.example.data.model.InterfaceStats>> = repository.interfaceStats
    val activeUsers: StateFlow<List<HotspotActiveUser>> = repository.activeUsers
    val cards: StateFlow<List<HotspotCard>> = repository.cards
    val profiles: StateFlow<List<HotspotProfile>> = repository.profiles
    val networkNodes: StateFlow<List<com.example.data.model.NetworkNode>> = repository.networkNodes
    val ipBindings: StateFlow<List<IpBinding>> = repository.ipBindings

    private val _isHeartbeatScanning = MutableStateFlow(false)
    val isHeartbeatScanning: StateFlow<Boolean> = _isHeartbeatScanning.asStateFlow()

    private val _lastHeartbeatScanTime = MutableStateFlow<Long>(System.currentTimeMillis())
    val lastHeartbeatScanTime: StateFlow<Long> = _lastHeartbeatScanTime.asStateFlow()

    private val _isClusteringEnabled = MutableStateFlow(true)
    val isClusteringEnabled: StateFlow<Boolean> = _isClusteringEnabled.asStateFlow()

    fun toggleClustering() {
        _isClusteringEnabled.value = !_isClusteringEnabled.value
    }

    fun runHeartbeatCheck(context: Context? = null, silent: Boolean = false) {
        val currentConn = _connectionState.value
        if (currentConn !is ConnectionState.Connected || currentConn.isSyncing) {
            return
        }
        viewModelScope.launch {
            _isHeartbeatScanning.value = true
            try {
                val updatedNodes = repository.pollAllNodesHeartbeat(context ?: appContext)
                _lastHeartbeatScanTime.value = System.currentTimeMillis()

                val routerIp = currentConn.ipAddress.ifBlank { _currentConfig.value.ipAddress }.trim()
                val entities = updatedNodes.map { n ->
                    com.example.data.local.NetworkNodeEntity.fromNetworkNode(n, routerIp)
                }
                if (entities.isNotEmpty()) {
                    database.appDao().insertOrUpdateNetworkNodes(entities)
                    if (routerIp.isNotBlank()) {
                        database.appDao().deleteStaleNodesForRouter(routerIp, entities.map { it.id })
                    }
                } else if (routerIp.isNotBlank()) {
                    database.appDao().deleteAllNodesForRouter(routerIp)
                }

                val activeCount = updatedNodes.count { it.effectiveStatus == com.example.data.model.NodeStatus.ACTIVE }
                val noInternetCount = updatedNodes.count { it.effectiveStatus == com.example.data.model.NodeStatus.NO_INTERNET }
                val offlineCount = updatedNodes.count { it.effectiveStatus == com.example.data.model.NodeStatus.OFFLINE }
                if (!silent) {
                    _toastEvent.emit("تم فحص نبضات القلب: $activeCount نشط 🟢 • $noInternetCount بدون نت 🟠 • $offlineCount مغلق 🔴")
                }
            } catch (e: Exception) {
                if (!silent) {
                    _toastEvent.emit("خطأ أثناء فحص نبضات القلب: ${e.message}")
                }
            } finally {
                _isHeartbeatScanning.value = false
            }
        }
    }

    val userSessions: StateFlow<List<com.example.data.model.UserSessionRecord>> = repository.userSessions
    val activityEvents: StateFlow<List<com.example.data.model.UserActivityEvent>> = repository.activityEvents
    val adminUsers: StateFlow<List<com.example.data.model.AdminUser>> = repository.adminUsers
    val auditLogs: StateFlow<List<com.example.data.model.AuditLogEntry>> = repository.auditLogs
    val bandwidthHistory: StateFlow<List<com.example.data.model.BandwidthPoint>> = repository.bandwidthHistory

    val packagePricings: StateFlow<List<com.example.data.local.PackagePricingEntity>> = database.appDao().getAllPackagePricings()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _selectedTimeFilter = MutableStateFlow(com.example.data.model.TimeFilterRange.ALL)
    val selectedTimeFilter: StateFlow<com.example.data.model.TimeFilterRange> = _selectedTimeFilter.asStateFlow()

    val allLoginHistory: StateFlow<List<com.example.data.local.UserLoginHistoryEntity>> = database.appDao().getAllLoginHistory()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentErrorLogs: StateFlow<List<com.example.data.local.RouterErrorLogEntity>> = database.appDao().getAllErrorLogs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val systemEventLogs: StateFlow<List<com.example.data.local.SystemEventLogEntity>> = database.appDao().getAllSystemEventLogs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    @Volatile
    private var lastSnapshotSaveTimeMs: Long = 0L
    @Volatile
    private var lastSnapshotSignature: String = ""
    @Volatile
    private var lastDiskInventorySignature: String = ""
    @Volatile
    private var lastCloudSyncCheckTimeMs: Long = 0L
    @Volatile
    private var lastCloudSyncedInventorySignature: String = ""
    @Volatile
    private var lastAutoHeartbeatRunMs: Long = 0L
    @Volatile
    private var pendingPostMutationFullSync: Boolean = false
    private val lastArchivedSessionSignatures = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val lastActiveLoginStatsCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun recordSystemEvent(
        actionType: String,
        targetType: String,
        targetName: String,
        description: String,
        status: String = "SUCCESS",
        details: String = ""
    ) {
        viewModelScope.launch {
            val currentConn = _connectionState.value
            val routerIp = when (currentConn) {
                is ConnectionState.Connected -> currentConn.ipAddress
                is ConnectionState.WebPortal -> runCatching { android.net.Uri.parse(currentConn.url).host }.getOrNull().orEmpty()
                else -> ""
            }.ifBlank { _currentConfig.value.ipAddress }
            val ws = workspaceScope.value
            val actor = if (ws.isSubUser) {
                "${ws.memberDisplayName.ifBlank { ws.memberEmail }} (${ws.roleTemplate.titleAr})"
            } else {
                _currentConfig.value.username.ifBlank { "admin" }
            }
            val timestamp = System.currentTimeMillis()
            val log = com.example.data.local.SystemEventLogEntity(
                actionType = actionType,
                targetType = targetType,
                targetName = targetName,
                description = description,
                operatorUsername = actor,
                routerIp = routerIp,
                status = status,
                details = details,
                timestamp = timestamp
            )
            database.appDao().insertSystemEventLog(log)
            cloudSyncCoordinator?.pushSystemEventLog(log)
            if (ws.isSubUser && actionType != "بيع كرت" && actionType != "بيع أوفلاين من الحصة") {
                workspaceCoordinator?.logSubUserAction(actionType, targetName, description)
            }
        }
    }

    fun deleteSystemEventLog(id: Long) {
        viewModelScope.launch {
            database.appDao().deleteSystemEventLogById(id)
            _toastEvent.emit("تم حذف القيد من السجل")
        }
    }

    fun getLoginHistoryForUser(username: String): kotlinx.coroutines.flow.Flow<List<com.example.data.local.UserLoginHistoryEntity>> {
        return database.appDao().getLoginHistoryForUser(username)
    }

    fun getArchivedSessionsForUser(username: String): kotlinx.coroutines.flow.Flow<List<com.example.data.local.SessionArchiveEntity>> {
        return database.appDao().getArchivedSessionsForUser(username)
    }

    fun savePackagePricing(profileName: String, salePrice: Double, costPrice: Double) {
        updatePackageCostAndPrice(
            profileName = profileName,
            costPrice = costPrice,
            salePrice = salePrice
        )
    }

    fun getSubscriberProfileFlow(username: String): kotlinx.coroutines.flow.Flow<com.example.data.model.SubscriberFullProfile> {
        return kotlinx.coroutines.flow.combine(
            cards,
            profiles,
            posAssignments,
            getLoginHistoryForUser(username),
            getArchivedSessionsForUser(username)
        ) { cardList, profileList, assignmentList, loginHist, archivedList ->
            buildSubscriberFullProfile(
                username = username,
                cardList = cardList,
                profileList = profileList,
                assignmentList = assignmentList,
                loginHist = loginHist,
                archivedList = archivedList
            )
        }
    }

    private val _inspectedApps = MutableStateFlow<List<com.example.data.model.AppUsageItem>>(emptyList())
    val inspectedApps: StateFlow<List<com.example.data.model.AppUsageItem>> = _inspectedApps.asStateFlow()

    private val _isInspecting = MutableStateFlow(false)
    val isInspecting: StateFlow<Boolean> = _isInspecting.asStateFlow()

    fun inspectSubscriberTraffic(ipAddress: String) {
        viewModelScope.launch {
            _isInspecting.value = true
            _inspectedApps.value = emptyList()
            try {
                val results = repository.inspectSubscriberApps(ipAddress)
                _inspectedApps.value = results
                if (results.isEmpty()) {
                    _toastEvent.emit("ℹ️ لا تتوفر سجلات DNS كافية من الراوتر لتصنيف تطبيقات ($ipAddress) حالياً")
                } else {
                    _toastEvent.emit("⚡ تم رصد ${results.size} منصة من سجلات الراوتر الفعلية للمشترك ($ipAddress)")
                }
            } catch (e: Exception) {
                _toastEvent.emit("تعذر فحص التطبيقات: ${e.localizedMessage}")
            } finally {
                _isInspecting.value = false
            }
        }
    }

    fun getUsageBreakdown(username: String, type: String): kotlinx.coroutines.flow.Flow<List<com.example.data.model.AppUsageItem>> {
        return getSubscriberProfileFlow(username).map { profile ->
            val metricLower = type.lowercase()
            val total = when (metricLower) {
                "download" -> profile.lifetimeBytesOut
                "upload" -> profile.lifetimeBytesIn
                "time" -> profile.lifetimeUptimeSeconds
                else -> profile.lifetimeTotalBytes
            }

            if (total <= 0L) {
                return@map emptyList()
            }

            val palette = listOf(
                0xFF1565C0L,
                0xFF2E7D32L,
                0xFF6A1B9AL,
                0xFFE65100L,
                0xFF00838FL,
                0xFF455A64L
            )

            // Real breakdown from recorded router sessions/devices/packages (no hash-based app guesses)
            val grouped = linkedMapOf<String, MutableList<com.example.data.model.UserSessionRecord>>()
            profile.sessionHistory.forEach { sess ->
                val value = when (metricLower) {
                    "download" -> sess.bytesOut
                    "upload" -> sess.bytesIn
                    "time" -> NetworkUtils.parseUptimeToSeconds(sess.duration)
                    else -> sess.totalBytes
                }
                if (value > 0L) {
                    val label = listOf(
                        sess.nodeName.takeIf { it.isNotBlank() && !it.contains("غير محدد") },
                        sess.deviceInfo.modelName.takeIf { it.isNotBlank() && !it.contains("جهاز مستخدم") },
                        sess.profile.takeIf { it.isNotBlank() }
                    ).firstOrNull() ?: "جلسة راوتر مسجلة"
                    grouped.getOrPut(label) { mutableListOf() }.add(sess)
                }
            }

            if (grouped.isEmpty()) {
                val metricLabel = when (metricLower) {
                    "download" -> "إجمالي التحميل المسجل من الراوتر"
                    "upload" -> "إجمالي الرفع المسجل من الراوتر"
                    "time" -> "إجمالي وقت الاتصال المسجل"
                    else -> "إجمالي الاستهلاك المسجل من الراوتر"
                }
                return@map listOf(
                    com.example.data.model.AppUsageItem(
                        appName = metricLabel,
                        category = "إحصائية فعلية من الراوتر (لا تتوفر سجلات جلسات منفصلة أو تصنيف DNS)",
                        bytesUsed = total,
                        percentage = 100f,
                        color = palette[0]
                    )
                )
            }

            val summedByGroup = grouped.entries.map { (label, sessions) ->
                val groupValue = sessions.sumOf { sess ->
                    when (metricLower) {
                        "download" -> sess.bytesOut
                        "upload" -> sess.bytesIn
                        "time" -> NetworkUtils.parseUptimeToSeconds(sess.duration)
                        else -> sess.totalBytes
                    }
                }
                val countSuffix = if (sessions.size == 1) "جلسة واحدة" else "${sessions.size} جلسات"
                Triple(label, "حسب السجلات الفعلية ($countSuffix)", groupValue)
            }.sortedByDescending { it.third }

            val sumTotal = summedByGroup.sumOf { it.third }.coerceAtLeast(1L)
            summedByGroup.mapIndexed { idx, (label, category, groupValue) ->
                val pct = (groupValue.toFloat() / sumTotal.toFloat() * 100f).coerceIn(0f, 100f)
                com.example.data.model.AppUsageItem(
                    appName = label,
                    category = category,
                    bytesUsed = groupValue,
                    percentage = pct,
                    color = palette[idx % palette.size]
                )
            }
        }
    }

    private fun buildSubscriberFullProfile(
        username: String,
        cardList: List<HotspotCard>,
        profileList: List<HotspotProfile>,
        assignmentList: List<PosCardAssignmentEntity>,
        loginHist: List<com.example.data.local.UserLoginHistoryEntity>,
        archivedList: List<com.example.data.local.SessionArchiveEntity>
    ): com.example.data.model.SubscriberFullProfile {
        val currentCard = cardList.firstOrNull { it.name == username }
        val currentProfile = profileList.firstOrNull { it.name == currentCard?.profile }
            ?: profileList.firstOrNull { it.name == "default" }
        val assignedAgentName = assignmentList.firstOrNull { it.cardName == username }?.agentName
            ?: currentCard?.posAgent.orEmpty()

        val activeNow = activeUsers.value.firstOrNull { it.user == username }
        val isOnline = activeNow != null || loginHist.any { it.logoutTime == "متصل الآن" } || archivedList.any { it.isOnline }

        // Cumulative Lifetime Usage (إجمالي الاستهلاك لكل الأوقات)
        val cardBytesIn = currentCard?.bytesIn ?: 0L
        val cardBytesOut = currentCard?.bytesOut ?: 0L
        val histBytesIn = loginHist.sumOf { it.bytesIn }
        val histBytesOut = loginHist.sumOf { it.bytesOut }
        val archBytesIn = archivedList.sumOf { it.bytesIn }
        val archBytesOut = archivedList.sumOf { it.bytesOut }

        val lifetimeIn = maxOf(cardBytesIn, histBytesIn, archBytesIn)
        val lifetimeOut = maxOf(cardBytesOut, histBytesOut, archBytesOut)
        val lifetimeTotal = maxOf(cardBytesIn + cardBytesOut, histBytesIn + histBytesOut, archBytesIn + archBytesOut)

        val cardUptimeSec = NetworkUtils.parseUptimeToSeconds(currentCard?.uptime ?: "")
        val histUptimeSec = loginHist.sumOf { NetworkUtils.parseUptimeToSeconds(it.duration) }
        val archUptimeSec = archivedList.sumOf { NetworkUtils.parseUptimeToSeconds(it.duration) }
        val lifetimeUptimeSeconds = maxOf(cardUptimeSec, histUptimeSec, archUptimeSec)
        val lifetimeUptimeFormatted = NetworkUtils.formatSecondsToHumanReadable(lifetimeUptimeSeconds)

        // Total sessions count (real recorded history; avoid forcing 1 for unused cards)
        val recordedSessionsCount = maxOf(loginHist.size, archivedList.size)
        val totalSessionsCount = if (recordedSessionsCount > 0) {
            recordedSessionsCount
        } else if (isOnline || (currentCard != null && (currentCard.bytesIn > 0L || currentCard.bytesOut > 0L || cardUptimeSec > 0L))) {
            1
        } else {
            0
        }

        // First seen & Last seen
        val allTimestamps = (loginHist.map { it.timestamp } + archivedList.map { it.timestamp }).filter { it > 0L }
        val firstSeenDate = if (allTimestamps.isNotEmpty()) {
            NetworkUtils.formatArabicFullDateTime(allTimestamps.minOrNull() ?: System.currentTimeMillis())
        } else {
            "مسجل في الراوتر"
        }

        val lastSeenDate = if (isOnline) {
            "متصل الآن (جلسة نشطة حالياً)"
        } else if (allTimestamps.isNotEmpty()) {
            NetworkUtils.formatArabicFullDateTime(allTimestamps.maxOrNull() ?: System.currentTimeMillis())
        } else {
            "غير متصل"
        }

        // Active session comparison
        val activeSessionBytesIn = activeNow?.bytesIn ?: 0L
        val activeSessionBytesOut = activeNow?.bytesOut ?: 0L
        val activeSessionTotalBytes = activeSessionBytesIn + activeSessionBytesOut
        val activeSessionDuration = activeNow?.uptime ?: if (isOnline) "نشط" else "غير متصل"

        // Quota & Limits (Improved: Fallback to profile limit if card limit is 0)
        val cardLimit = currentCard?.limitBytesTotal ?: 0L
        val profileLimit = currentProfile?.dataLimit?.let { NetworkUtils.parseSizeToBytes(it) } ?: 0L
        val quotaLimitBytes = if (cardLimit > 0L) cardLimit else profileLimit

        val quotaRemainingBytes = if (quotaLimitBytes > 0L) {
            (quotaLimitBytes - lifetimeTotal).coerceAtLeast(0L)
        } else 0L

        val quotaUsagePercent = if (quotaLimitBytes > 0L) {
            (lifetimeTotal.toFloat() / quotaLimitBytes.toFloat()).coerceIn(0f, 1f)
        } else 0f

        val isQuotaExhausted = (quotaLimitBytes > 0L && lifetimeTotal >= quotaLimitBytes) ||
                currentCard?.isExpired == true ||
                archivedList.any { it.isQuotaExhausted }

        val timeLimitFormatted = currentCard?.limitUptime?.takeIf { it.isNotBlank() } 
            ?: currentProfile?.validity?.takeIf { it.isNotBlank() } 
            ?: ""
        val timeRemainingFormatted = if (timeLimitFormatted.isNotBlank()) {
            val limitSec = NetworkUtils.parseUptimeToSeconds(timeLimitFormatted)
            val remSec = (limitSec - cardUptimeSec).coerceAtLeast(0L)
            NetworkUtils.formatSecondsToHumanReadable(remSec)
        } else {
            "غير محدد / مفتوح"
        }

        val isTimeExhausted = currentCard?.limitUptime?.isNotBlank() == true &&
                cardUptimeSec >= NetworkUtils.parseUptimeToSeconds(currentCard.limitUptime)

        // All Activated Packages (الحالية والسابقة)
        val allPackageNames = mutableSetOf<String>()
        val currentProfName = currentCard?.profile?.ifBlank { "default" } ?: "default"
        allPackageNames.add(currentProfName)
        loginHist.map { it.profile }.filter { it.isNotBlank() }.forEach { allPackageNames.add(it) }
        archivedList.map { it.profile }.filter { it.isNotBlank() }.forEach { allPackageNames.add(it) }
        assignmentList.filter { it.cardName == username }.map { it.profileName }.filter { it.isNotBlank() }.forEach { allPackageNames.add(it) }

        val activatedPackages = allPackageNames.map { profName ->
            val matchingProf = profileList.firstOrNull { it.name == profName }
            val isCurrent = profName == currentProfName
            val sessionsOnPackage = loginHist.count { it.profile == profName } + archivedList.count { it.profile == profName }
            val bytesOnPackage = loginHist.filter { it.profile == profName }.sumOf { it.totalBytes } +
                    archivedList.filter { it.profile == profName }.sumOf { it.totalBytes }
            val finalBytes = if (isCurrent && bytesOnPackage == 0L) lifetimeTotal else bytesOnPackage

            com.example.data.model.ActivatedPackageInfo(
                profileName = profName,
                price = matchingProf?.price ?: currentCard?.price.orEmpty().ifBlank { "" },
                rateLimit = matchingProf?.rateLimit.orEmpty().ifBlank { "غير محدد من الراوتر" },
                quotaLimit = matchingProf?.dataLimit.orEmpty().ifBlank { if (quotaLimitBytes > 0L) NetworkUtils.formatBytes(quotaLimitBytes) else "مفتوح" },
                validity = matchingProf?.validity.orEmpty().ifBlank { timeLimitFormatted.ifBlank { "غير محدد" } },
                sharedUsers = matchingProf?.sharedUsers ?: 1,
                source = matchingProf?.source ?: "الراوتر",
                activationDate = if (isCurrent) "الباقة الحالية النشطة" else "باقة سابقة مسجلة",
                isCurrent = isCurrent,
                totalBytesUsedOnPackage = finalBytes,
                sessionsCountOnPackage = maxOf(sessionsOnPackage, if (isCurrent) 1 else 0)
            )
        }.sortedByDescending { it.isCurrent }

        // Used Devices, MACs, IPs, Nodes
        val usedDevices = (loginHist.map {
            com.example.data.model.DeviceIdentification(
                brand = it.deviceBrand.ifBlank { "غير محدد" },
                modelName = it.deviceModel.ifBlank { "جهاز مستخدم" },
                category = try { com.example.data.model.DeviceCategory.valueOf(it.deviceCategory) } catch (_: Exception) { com.example.data.model.DeviceCategory.SMART_DEVICE }
            )
        } + archivedList.map {
            com.example.data.model.DeviceIdentification(
                brand = it.deviceBrand.ifBlank { "غير محدد" },
                modelName = it.deviceModel.ifBlank { "جهاز مستخدم" },
                category = try { com.example.data.model.DeviceCategory.valueOf(it.deviceCategory) } catch (_: Exception) { com.example.data.model.DeviceCategory.SMART_DEVICE }
            )
        }).distinctBy { "${it.brand}_${it.modelName}" }

        val usedMacAddresses = (loginHist.map { it.macAddress } + archivedList.map { it.macAddress })
            .filter { it.isNotBlank() }
            .distinct()

        val usedIpAddresses = (loginHist.map { it.ipAddress } + archivedList.map { it.ipAddress })
            .filter { it.isNotBlank() }
            .distinct()

        val usedNodes = (loginHist.map { it.nodeName } + archivedList.map { it.nodeName })
            .filter { it.isNotBlank() }
            .distinct()

        // Complete Session History
        val sessionHistory = (archivedList.map { it.toUserSessionRecord() } +
                loginHist.map { it.toUserSessionRecord() })
            .distinctBy { "${it.loginTime}_${it.logoutTime}_${it.macAddress}" }
            .sortedByDescending { it.isOnline }

        return com.example.data.model.SubscriberFullProfile(
            username = username,
            isOnline = isOnline,
            currentCard = currentCard,
            currentProfile = currentProfile,
            assignedAgentName = assignedAgentName,
            lifetimeBytesIn = lifetimeIn,
            lifetimeBytesOut = lifetimeOut,
            lifetimeTotalBytes = lifetimeTotal,
            lifetimeUptimeSeconds = lifetimeUptimeSeconds,
            lifetimeUptimeFormatted = lifetimeUptimeFormatted,
            totalSessionsCount = totalSessionsCount,
            firstSeenDate = firstSeenDate,
            lastSeenDate = lastSeenDate,
            activeSessionBytesIn = activeSessionBytesIn,
            activeSessionBytesOut = activeSessionBytesOut,
            activeSessionTotalBytes = activeSessionTotalBytes,
            activeSessionDuration = activeSessionDuration,
            quotaLimitBytes = quotaLimitBytes,
            quotaRemainingBytes = quotaRemainingBytes,
            quotaUsagePercent = quotaUsagePercent,
            isQuotaExhausted = isQuotaExhausted,
            timeLimitFormatted = timeLimitFormatted,
            timeRemainingFormatted = timeRemainingFormatted,
            isTimeExhausted = isTimeExhausted,
            activatedPackages = activatedPackages,
            usedDevices = usedDevices,
            usedMacAddresses = usedMacAddresses,
            usedIpAddresses = usedIpAddresses,
            usedNodes = usedNodes,
            sessionHistory = sessionHistory
        )
    }


    fun logApplicationError(operation: String, errorMessage: String, details: String = "") {
        viewModelScope.launch {
            try {
                val timestamp = System.currentTimeMillis()
                val log = com.example.data.local.RouterErrorLogEntity(
                    operation = operation,
                    errorMessage = errorMessage,
                    details = details,
                    timestamp = timestamp
                )
                database.appDao().insertErrorLog(log)
                cloudSyncCoordinator?.pushRouterErrorLog(log)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("MainViewModel", "logApplicationError failed: ${e.message}")
            }
        }
    }

    fun setTimeFilter(filter: com.example.data.model.TimeFilterRange) {
        _selectedTimeFilter.value = filter
    }

    fun updatePackageCostAndPrice(profileName: String, costPrice: Double, salePrice: Double) {
        if (!checkPermissionOrToast(WorkspacePermission.MANAGE_PROFILES, "لا تملك صلاحية تعديل أسعار الباقات")) return
        viewModelScope.launch {
            val cleanCost = if (costPrice.isFinite()) costPrice.coerceAtLeast(0.0) else 0.0
            val cleanSale = if (salePrice.isFinite()) salePrice.coerceAtLeast(0.0) else 0.0
            val timestamp = System.currentTimeMillis()
            val pricingEntity = com.example.data.local.PackagePricingEntity(
                profileName = profileName,
                costPrice = cleanCost,
                salePrice = cleanSale,
                updatedAt = timestamp
            )
            database.appDao().insertPackagePricing(pricingEntity)
            cloudSyncCoordinator?.pushPackagePricing(pricingEntity)
            recordSystemEvent(
                actionType = "تعديل أسعار",
                targetType = "باقة",
                targetName = profileName,
                description = "تم تحديث تسعيرة الباقة ($profileName): التكلفة ${cleanCost.toInt()} • البيع ${cleanSale.toInt()}",
                status = "SUCCESS"
            )
            _toastEvent.emit("تم حفظ وتحديث سعر التكلفة والبيع لباقة ($profileName) بنجاح")
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val localCardsFlow = combine(_connectionState, _currentConfig) { conn, cfg ->
        when (conn) {
            is ConnectionState.Connected -> conn.ipAddress.ifBlank { cfg.ipAddress }.trim()
            else -> cfg.ipAddress.trim()
        }
    }.distinctUntilChanged().flatMapLatest { routerIp ->
        if (routerIp.isNotBlank()) {
            database.appDao().getLocalCardsForRouterOrLegacyFlow(routerIp)
        } else {
            database.appDao().getAllLocalCardsFlow()
        }
    }
    private val archivedSessionsFlow = database.appDao().getAllArchivedSessions()
    private val initialMonthlyProfitRecordsFlow = flow {
        val saved = try {
            withContext(Dispatchers.IO) {
                database.appDao().getAllMonthlyProfitRecordsSync()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("MainViewModel", "Failed reading saved monthly profit records: ${e.message}")
            emptyList()
        }
        emit(saved)
    }

    private val mergedSavedMonthlyRecordsFlow = initialMonthlyProfitRecordsFlow.map { initialRoom ->
        initialRoom.sortedWith(
            compareByDescending<com.example.data.local.MonthlyProfitRecordEntity> { it.year }
                .thenByDescending { it.month }
        )
    }

    private data class FinancePrimaryInputs(
        val cards: List<HotspotCard>,
        val profiles: List<HotspotProfile>,
        val pricings: List<com.example.data.local.PackagePricingEntity>,
        val assignments: List<PosCardAssignmentEntity>,
        val batches: List<BatchHistoryEntity>
    )

    private data class FinanceHistoryInputs(
        val localCards: List<com.example.data.local.LocalCardEntity>,
        val loginHistory: List<com.example.data.local.UserLoginHistoryEntity>,
        val archivedSessions: List<com.example.data.local.SessionArchiveEntity>,
        val savedMonthlyRecords: List<com.example.data.local.MonthlyProfitRecordEntity>,
        val savedPackageBreakdowns: Map<String, List<MonthlyPackageSales>>
    )

    private val financePrimaryInputsFlow = combine(
        cards,
        profiles,
        packagePricings,
        database.appDao().getAllCardAssignments(),
        batchHistory
    ) { cardList, profileList, pricingList, assignmentList, batchList ->
        FinancePrimaryInputs(cardList, profileList, pricingList, assignmentList, batchList)
    }

    private val financeHistoryInputsFlow = combine(
        localCardsFlow,
        allLoginHistory,
        archivedSessionsFlow,
        mergedSavedMonthlyRecordsFlow
    ) { localCardList, loginList, sessionList, savedMonthlyList ->
        val savedBreakdowns = savedMonthlyList.associate { record ->
            record.monthKey to com.example.data.local.RouterCacheManager.parsePackageBreakdownJson(record.packageBreakdownJson)
        }.filterValues { it.isNotEmpty() }
        FinanceHistoryInputs(localCardList, loginList, sessionList, savedMonthlyList, savedBreakdowns)
    }

    val detailedPackageProfitStats: StateFlow<List<com.example.data.model.DetailedPackageProfitStat>> = combine(
        financePrimaryInputsFlow,
        financeHistoryInputsFlow,
        _selectedTimeFilter
    ) { primary, history, timeFilter ->
        FinanceAnalyticsEngine.computeDetailedPackageProfitStats(
            cardList = primary.cards,
            profileList = primary.profiles,
            pricingList = primary.pricings,
            assignmentList = primary.assignments,
            timeFilter = timeFilter,
            localCards = history.localCards,
            loginHistory = history.loginHistory,
            archivedSessions = history.archivedSessions,
            batches = primary.batches
        )
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val revenueAnalytics: StateFlow<com.example.data.model.RevenueAnalyticsSummary> = combine(
        detailedPackageProfitStats, cards, _selectedTimeFilter
    ) { stats, allCards, timeFilter ->
        FinanceAnalyticsEngine.computeRevenueAnalyticsSummary(
            stats = stats,
            allCards = allCards,
            timeFilter = timeFilter
        )
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), com.example.data.model.RevenueAnalyticsSummary())

    val monthlySalesList: StateFlow<List<com.example.data.model.MonthlySalesSummary>> = combine(
        financePrimaryInputsFlow,
        financeHistoryInputsFlow
    ) { primary, history ->
        FinanceAnalyticsEngine.computeMonthlySalesList(
            allCards = primary.cards,
            localCards = history.localCards,
            profiles = primary.profiles,
            pricings = primary.pricings,
            assignments = primary.assignments,
            batches = primary.batches,
            loginHistory = history.loginHistory,
            archivedSessions = history.archivedSessions,
            savedMonthlyRecords = history.savedMonthlyRecords,
            savedPackageBreakdownsByMonth = history.savedPackageBreakdowns
        )
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val packageConsumptionStats: StateFlow<List<com.example.data.model.PackageConsumptionStat>> = combine(
        profiles, cards, activeUsers
    ) { profileList, cardList, activeUserList ->
        val totalNetworkBytes = cardList.sumOf { it.bytesIn + it.bytesOut }.coerceAtLeast(1L)
        val distinctProfiles = if (profileList.isNotEmpty()) {
            profileList.map { it.name }.filter { it.isNotBlank() }.distinct()
        } else if (cardList.isNotEmpty()) {
            cardList.map { it.profile }.filter { it.isNotBlank() }.distinct()
        } else {
            emptyList()
        }

        distinctProfiles.map { profName ->
            val profCards = cardList.filter { it.profile.equals(profName, ignoreCase = true) }
            val profActiveUsers = activeUserList.count { user ->
                profCards.any { it.name == user.user } || user.comment.contains(profName, ignoreCase = true)
            }
            val bytes = profCards.sumOf { it.bytesIn + it.bytesOut }
            val rev = profCards.sumOf { c ->
                FinanceAnalyticsEngine.parsePriceValue(c.price)
            }
            val percentage = (bytes.toFloat() / totalNetworkBytes.toFloat()).coerceIn(0f, 1f)

            com.example.data.model.PackageConsumptionStat(
                profileName = profName,
                activeUsersCount = profActiveUsers,
                totalCardsCount = profCards.size,
                totalBytes = bytes,
                formattedTraffic = NetworkUtils.formatBytes(bytes),
                percentage = percentage,
                revenueAmount = rev
            )
        }.sortedByDescending { it.totalBytes }
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val peakHourStats: StateFlow<List<com.example.data.model.PeakHourStat>> = combine(
        activeUsers,
        allLoginHistory,
        archivedSessionsFlow
    ) { users, loginHist, archivedHist ->
        if (users.isEmpty() && loginHist.isEmpty() && archivedHist.isEmpty()) {
            return@combine emptyList()
        }
        val hourlyCounts = IntArray(24)
        val cal = java.util.Calendar.getInstance()
        val seenKeys = HashSet<String>(loginHist.size + archivedHist.size)

        loginHist.forEach { entry ->
            if (entry.timestamp > 0L) {
                cal.timeInMillis = entry.timestamp
                val hour = cal.get(java.util.Calendar.HOUR_OF_DAY).coerceIn(0, 23)
                seenKeys.add("${entry.username}_${entry.timestamp / 60_000L}")
                hourlyCounts[hour]++
            }
        }
        archivedHist.forEach { entry ->
            if (entry.timestamp > 0L && seenKeys.add("${entry.username}_${entry.timestamp / 60_000L}")) {
                cal.timeInMillis = entry.timestamp
                val hour = cal.get(java.util.Calendar.HOUR_OF_DAY).coerceIn(0, 23)
                hourlyCounts[hour]++
            }
        }
        if (users.isNotEmpty()) {
            val currentHour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY).coerceIn(0, 23)
            if (hourlyCounts[currentHour] < users.size) {
                hourlyCounts[currentHour] = users.size
            }
        }

        val maxCount = hourlyCounts.maxOrNull() ?: 0
        if (maxCount <= 0) {
            return@combine emptyList()
        }
        hourlyCounts.mapIndexed { hour, count ->
            com.example.data.model.PeakHourStat(
                hour = hour,
                userCount = count,
                isPeak = count > 0 && count >= (maxCount * 0.85f),
                percentage = if (count > 0) (count.toFloat() / maxCount.toFloat()).coerceIn(0.05f, 1.0f) else 0f
            )
        }
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun createProfileFromTemplate(template: com.example.data.model.PackageTemplate) {
        val newProfile = HotspotProfile(
            id = "prof_${System.currentTimeMillis()}",
            name = template.title.split("(").first().trim(),
            rateLimit = template.defaultRateLimit,
            sharedUsers = template.sharedUsers,
            sessionTimeout = template.defaultSessionTimeout,
            price = template.defaultPrice,
            dataLimit = template.defaultDataQuota,
            comment = "Template: ${template.id} | ${template.badge}"
        )
        createProfile(newProfile)
    }

    fun logAdminAction(adminUsername: String, actionType: String, description: String, severity: String = "INFO") {
        repository.logAdminAction(adminUsername, actionType, description, severity)
    }

    fun addAdminUser(admin: com.example.data.model.AdminUser) {
        repository.addAdminUser(admin)
    }


    // POS Database StateFlows & Calculations
    val posAgents: StateFlow<List<PosAgentEntity>> = database.appDao().getAllPosAgents()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val posAssignments: StateFlow<List<PosCardAssignmentEntity>> = database.appDao().getAllCardAssignments()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val posPayments: StateFlow<List<PosPaymentEntity>> = database.appDao().getAllPosPayments()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val posSummaries: StateFlow<List<PosAgentSummary>> = combine(
        posAgents, posAssignments, posPayments
    ) { agents, assignments, payments ->
        agents.map { agent ->
            val agentAssignments = assignments.filter { it.agentId == agent.id }
            val agentPayments = payments.filter { it.agentId == agent.id }
            val totalAssigned = agentAssignments.size
            val soldCount = agentAssignments.count { it.isSold }
            val remainingCount = (totalAssigned - soldCount).coerceAtLeast(0)

            val totalSalesVolume = agentAssignments.filter { it.isSold }.sumOf { it.priceAmount }
            val discountRate = agent.discountPercent / 100.0
            val totalCommission = totalSalesVolume * discountRate
            val totalDueToOwner = totalSalesVolume - totalCommission
            val totalPaid = agentPayments.sumOf { it.amount }
            val netDebt = (totalDueToOwner - totalPaid).coerceAtLeast(0.0)

            PosAgentSummary(
                agent = agent,
                totalAssignedCards = totalAssigned,
                soldCardsCount = soldCount,
                remainingCardsCount = remainingCount,
                totalSalesVolume = totalSalesVolume,
                totalAgentCommission = totalCommission,
                totalDueToOwner = totalDueToOwner,
                totalPaidByAgent = totalPaid,
                netRemainingDebt = netDebt,
                assignedCards = agentAssignments,
                payments = agentPayments
            )
        }
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private var previousActiveUsernames = emptySet<String>()



    private suspend fun seedInitialPosDataIfEmpty() {
        try {
            // Remove any legacy mock agents previously seeded
            val legacyNames = listOf("بقالة ياسين", "مكتبة الأمل", "محمد (موزع الحارة الغربية)")
            val currentAgents = database.appDao().getAllPosAgentsSync()
            currentAgents.filter { it.name in legacyNames }.forEach { legacy ->
                database.appDao().deletePosAgent(legacy.id)
                database.appDao().deleteAssignmentsByAgent(legacy.id)
            }

            // Ensure the primary distribution point is the Master Router (Central Distribution Point)
            val existingMain = database.appDao().getPosAgentById(1L)
            if (existingMain == null) {
                database.appDao().insertPosAgent(
                    PosAgentEntity(
                        id = 1L,
                        name = "نقطة الراوتر الرئيسية (المركزية)",
                        phone = "",
                        location = "راوتر الشبكة الرئيسي",
                        discountPercent = 0.0,
                        notes = "نقطة التوزيع المركزية الافتراضية للشبكة (كروت المالك المباشرة)"
                    )
                )
            }

            // Clean up legacy template-only rows only if no live router profile/card uses that name
            val activeProfileNames = (profiles.value.map { it.name.trim().lowercase() } +
                cards.value.map { it.profile.trim().lowercase() }).toSet()
            if (activeProfileNames.isNotEmpty()) {
                com.example.data.model.PREDEFINED_PACKAGE_TEMPLATES.forEach { tpl ->
                    val profName = tpl.title.split("(").first().trim()
                    if (!activeProfileNames.contains(profName.lowercase())) {
                        database.appDao().deletePackagePricing(profName)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("MainViewModel", "Sync pricing cleanup failed: ${e.message}")
        }
    }

    private suspend fun checkAndMarkSoldCards(cardList: List<HotspotCard>) {
        val usedNames = cardList.asSequence()
            .filter {
                (it.uptime.isNotBlank() && it.uptime != "0s") ||
                    it.bytesIn > 0L ||
                    it.bytesOut > 0L ||
                    it.isExpired ||
                    it.isActive
            }
            .map { it.name }
            .toList()
        if (usedNames.isEmpty()) return

        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val dao = database.appDao()
                val unsoldAssigned = dao.getUnsoldAssignedCardNamesSync().toSet()
                if (unsoldAssigned.isEmpty()) return@withContext
                val newlySold = usedNames.filter { unsoldAssigned.contains(it) }
                if (newlySold.isEmpty()) return@withContext

                val now = System.currentTimeMillis()
                newlySold.chunked(400).forEach { chunk ->
                    dao.markCardsAsSoldBatch(chunk, now)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("MainViewModel", "checkAndMarkSoldCards failed: ${e.message}")
            }
        }
    }

    // Session filter & search
    private val _sessionSearchQuery = MutableStateFlow("")
    val sessionSearchQuery: StateFlow<String> = _sessionSearchQuery.asStateFlow()

    private val _sessionFilter = MutableStateFlow("ALL") // ALL, ONLINE, EXPIRED_QUOTA, EXPIRED_TIME, OFFLINE, LOGS
    val sessionFilter: StateFlow<String> = _sessionFilter.asStateFlow()

    val allArchivedUserSessions: StateFlow<List<com.example.data.model.UserSessionRecord>> = combine(
        userSessions, database.appDao().getAllArchivedSessions()
    ) { liveList, archivedList ->
        val list = mutableListOf<com.example.data.model.UserSessionRecord>()
        list.addAll(liveList)
        val liveNames = liveList.map { it.username }.toSet()
        archivedList.forEach { arch ->
            if (!liveNames.contains(arch.username)) {
                list.add(arch.toUserSessionRecord())
            }
        }
        list
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val filteredUserSessions: StateFlow<List<com.example.data.model.UserSessionRecord>> = combine(
        allArchivedUserSessions, _sessionSearchQuery, _sessionFilter
    ) { sessions, query, filter ->
        sessions.filter { item ->
            val matchesQuery = query.isBlank() ||
                    item.username.contains(query, ignoreCase = true) ||
                    item.ipAddress.contains(query, ignoreCase = true) ||
                    item.macAddress.contains(query, ignoreCase = true) ||
                    item.deviceInfo.modelName.contains(query, ignoreCase = true) ||
                    item.deviceInfo.brand.contains(query, ignoreCase = true) ||
                    item.comment.contains(query, ignoreCase = true) ||
                    item.profile.contains(query, ignoreCase = true)

            val matchesFilter = when (filter) {
                "ONLINE" -> item.isOnline
                "EXPIRED_QUOTA" -> item.isQuotaExhausted || item.terminateReason.contains("رصيد") || item.terminateReason.contains("البيانات")
                "EXPIRED_TIME" -> item.terminateReason.contains("الوقت") || item.logoutTime.contains("منتهي")
                "OFFLINE" -> !item.isOnline
                else -> true
            }

            matchesQuery && matchesFilter
        }
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val filteredActivityEvents: StateFlow<List<com.example.data.model.UserActivityEvent>> = combine(
        activityEvents, _sessionSearchQuery
    ) { events, query ->
        if (query.isBlank()) events else {
            events.filter {
                it.username.contains(query, ignoreCase = true) ||
                        it.ipAddress.contains(query, ignoreCase = true) ||
                        it.macAddress.contains(query, ignoreCase = true) ||
                        it.eventType.contains(query, ignoreCase = true) ||
                        it.details.contains(query, ignoreCase = true) ||
                        it.deviceInfo.brand.contains(query, ignoreCase = true)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun updateSessionSearch(query: String) {
        _sessionSearchQuery.value = query
    }

    fun updateSessionFilter(filter: String) {
        _sessionFilter.value = filter
    }

    val networkConsumptionReport: StateFlow<com.example.data.model.NetworkConsumptionReport> = combine(
        allArchivedUserSessions,
        cards,
        _selectedTimeFilter
    ) { sessions, cardList, timeFilter ->
        var totalDown = 0L
        var totalUp = 0L
        var totalAllBytes = 0L

        sessions.forEach { s ->
            totalDown += s.bytesOut
            totalUp += s.bytesIn
            totalAllBytes += s.totalBytes
        }

        // Add cards that had historical data usage not in session list
        val sessionUsernames = sessions.map { it.username }.toSet()
        cardList.forEach { card ->
            if (!sessionUsernames.contains(card.name)) {
                totalDown += card.bytesOut
                totalUp += card.bytesIn
                totalAllBytes += (card.bytesIn + card.bytesOut)
            }
        }

        val activeCount = sessions.count { it.isOnline }
        val offlineCount = sessions.count { !it.isOnline }

        // Expired Cards tracking
        val expiredSummaries = mutableListOf<com.example.data.model.ExpiredCardSummary>()
        cardList.forEach { card ->
            val isUsed = card.uptime != "0s" || card.bytesIn > 0 || card.bytesOut > 0
            val packageLimit = card.limitBytesTotal
            val isQuotaDepleted = packageLimit > 0L && (card.bytesIn + card.bytesOut) >= packageLimit
            val isTimeOver = card.limitUptime.isNotBlank() && card.uptime.isNotBlank() && card.uptime == card.limitUptime
            val isExplicitExpired = card.comment.contains("expired", ignoreCase = true) || card.comment.contains("منتهي", ignoreCase = true) || card.isExpired

            if (isQuotaDepleted || isTimeOver || isExplicitExpired || (card.disabled && isUsed)) {
                val reason = when {
                    isQuotaDepleted -> "انتهى الرصيد (استنفاد حصة الميجابايت)"
                    isTimeOver -> "انتهت الصلاحية (انقضاء وقت الكرت: ${card.limitUptime})"
                    card.disabled -> "كرت متوقف / معطل من الإدارة"
                    else -> "كرت منتهي الصلاحية"
                }
                expiredSummaries.add(
                    com.example.data.model.ExpiredCardSummary(
                        cardId = card.id,
                        cardName = card.name,
                        profile = card.profile,
                        price = card.price.ifBlank { "غير محدد" },
                        uptime = card.uptime,
                        limitUptime = card.limitUptime.ifBlank { "غير محدد" },
                        totalBytes = card.bytesIn + card.bytesOut,
                        limitBytes = packageLimit,
                        expiredReason = reason,
                        isQuotaExhausted = isQuotaDepleted,
                        isTimeExpired = isTimeOver,
                        lastSeenDate = if (card.uptime != "0s") "تم استهلاك ${card.uptime}" else "كرت منتهي"
                    )
                )
            }
        }

        val quotaExhaustedTotal = expiredSummaries.count { it.isQuotaExhausted }
        val timeExpiredTotal = expiredSummaries.count { it.isTimeExpired }

        // Group by packages
        val packageMap = mutableMapOf<String, Long>()
        val packageCountMap = mutableMapOf<String, Int>()
        sessions.forEach { s ->
            val prof = s.profile.ifBlank { "افتراضي" }
            packageMap[prof] = (packageMap[prof] ?: 0L) + s.totalBytes
            packageCountMap[prof] = (packageCountMap[prof] ?: 0) + 1
        }
        cardList.forEach { c ->
            val prof = c.profile.ifBlank { "افتراضي" }
            packageMap[prof] = (packageMap[prof] ?: 0L) + (c.bytesIn + c.bytesOut)
        }

        val topPackages = packageMap.entries.map { (name, bytes) ->
            val pct = if (totalAllBytes > 0) (bytes.toFloat() / totalAllBytes.toFloat()) * 100f else 0f
            com.example.data.model.PackageConsumptionSummary(
                profileName = name,
                totalBytes = bytes,
                sessionsCount = packageCountMap[name] ?: 1,
                percentageOfTotal = pct
            )
        }.sortedByDescending { it.totalBytes }

        // Top devices
        val topDevices = sessions
            .filter { it.totalBytes > 0 }
            .sortedByDescending { it.totalBytes }
            .take(10)
            .map {
                com.example.data.model.DeviceConsumptionSummary(
                    deviceBrand = it.deviceInfo.brand,
                    deviceModel = it.deviceInfo.modelName,
                    macAddress = it.macAddress,
                    username = it.username,
                    totalBytes = it.totalBytes
                )
            }

        val avgBytes = if (sessions.isNotEmpty()) totalAllBytes / sessions.size else 0L

        com.example.data.model.NetworkConsumptionReport(
            totalDownloadBytes = totalDown,
            totalUploadBytes = totalUp,
            totalBytes = totalAllBytes,
            totalSessionsCount = sessions.size,
            activeSessionsCount = activeCount,
            offlineSessionsCount = offlineCount,
            expiredCardsCount = expiredSummaries.size,
            quotaExhaustedCount = quotaExhaustedTotal,
            timeExpiredCount = timeExpiredTotal,
            averageBytesPerUser = avgBytes,
            topPackagesByConsumption = topPackages,
            topDevicesByConsumption = topDevices,
            expiredCardsList = expiredSummaries,
            selectedTimeFilter = timeFilter
        )
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), com.example.data.model.NetworkConsumptionReport())

    fun reactivateCardFromReport(cardId: String) {
        val target = cards.value.firstOrNull { it.id == cardId || it.name == cardId }
        if (target != null) {
            reactivateCard(target)
        }
    }

    // Nodes Search, Sorting & Filtering
    private val _nodeSearchQuery = MutableStateFlow("")
    val nodeSearchQuery: StateFlow<String> = _nodeSearchQuery.asStateFlow()

    private val _nodeSortOption = MutableStateFlow(com.example.data.model.NodeSortOption.MOST_USERS)
    val nodeSortOption: StateFlow<com.example.data.model.NodeSortOption> = _nodeSortOption.asStateFlow()

    private val _nodeTypeFilter = MutableStateFlow<com.example.data.model.NetworkNodeType?>(null)
    val nodeTypeFilter: StateFlow<com.example.data.model.NetworkNodeType?> = _nodeTypeFilter.asStateFlow()

    fun updateNodeTypeFilter(nodeType: com.example.data.model.NetworkNodeType?) {
        _nodeTypeFilter.value = nodeType
    }

    val filteredNetworkNodes: StateFlow<List<com.example.data.model.NetworkNode>> = combine(
        networkNodes, _nodeSearchQuery, _nodeSortOption, _nodeTypeFilter
    ) { nodes, query, sortOption, typeFilter ->
        val filteredQuery = if (query.isBlank()) nodes else {
            nodes.filter {
                it.name.contains(query, ignoreCase = true) ||
                        it.ipAddress.contains(query, ignoreCase = true) ||
                        it.location.contains(query, ignoreCase = true) ||
                        it.model.contains(query, ignoreCase = true)
            }
        }

        val filtered = if (typeFilter == null) filteredQuery else {
            filteredQuery.filter { it.nodeType == typeFilter }
        }

        when (sortOption) {
            com.example.data.model.NodeSortOption.FAULTY_FIRST -> filtered.sortedWith(compareByDescending<com.example.data.model.NetworkNode> { it.hasIssue }.thenByDescending { it.connectedUsers })
            com.example.data.model.NodeSortOption.MOST_USERS -> filtered.sortedByDescending { it.connectedUsers }
            com.example.data.model.NodeSortOption.HIGHEST_CONSUMPTION -> filtered.sortedByDescending { it.totalBytesConsumed }
            com.example.data.model.NodeSortOption.HIGHEST_CPU -> filtered.sortedByDescending { it.cpuLoadPercent }
            com.example.data.model.NodeSortOption.LOWEST_PING -> filtered.sortedBy { it.pingMs }
            com.example.data.model.NodeSortOption.ONLINE_FIRST -> filtered.sortedWith(compareByDescending<com.example.data.model.NetworkNode> { it.isOnline }.thenByDescending { it.connectedUsers })
            com.example.data.model.NodeSortOption.NAME_ASC -> filtered.sortedBy { it.name }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun updateNodeSortOption(sortOption: com.example.data.model.NodeSortOption) {
        _nodeSortOption.value = sortOption
    }

    // Filtering & Search
    private val _cardSearchQuery = MutableStateFlow("")
    val cardSearchQuery: StateFlow<String> = _cardSearchQuery.asStateFlow()

    private val _cardFilter = MutableStateFlow(CardFilter.ALL)
    val cardFilter: StateFlow<CardFilter> = _cardFilter.asStateFlow()

    private val _cardSystemFilter = MutableStateFlow(CardSystemFilter.ALL)
    val cardSystemFilter: StateFlow<CardSystemFilter> = _cardSystemFilter.asStateFlow()

    private val _cardDisplayLimit = MutableStateFlow(100)
    val cardDisplayLimit: StateFlow<Int> = _cardDisplayLimit.asStateFlow()

    fun loadMoreCards() {
        _cardDisplayLimit.value += 100
    }

    data class CardStats(
        val active: Int = 0,
        val unused: Int = 0,
        val expired: Int = 0,
        val expiredQuota: Int = 0,
        val expiredValidity: Int = 0,
        val total: Int = 0
    )

    val cardStats: StateFlow<CardStats> = combine(cards, activeUsers) { allCards, liveActiveUsers ->
        val activeNames = liveActiveUsers.map { it.user }.toSet()
        val distinct = allCards.distinctBy { it.name }
        var act = 0
        var unused = 0
        var exp = 0
        var expQ = 0
        var expV = 0
        for (c in distinct) {
            val isAct = activeNames.contains(c.name) && !c.isExpired
            if (isAct) act++
            else if ((c.uptime.isBlank() || c.uptime == "0s") && c.bytesIn == 0L && c.bytesOut == 0L && !c.isExpired) unused++
            if (c.isExpired) exp++
            if (c.isExpiredQuota) expQ++
            if (c.isExpiredValidity) expV++
        }
        CardStats(act, unused, exp, expQ, expV, distinct.size)
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CardStats())

    val filteredCards: StateFlow<List<HotspotCard>> = combine(
        cards, activeUsers, _cardSearchQuery, _cardFilter, _cardSystemFilter
    ) { allCards, liveActiveUsers, query, filter, systemFilter ->
        val activeNames = liveActiveUsers.map { it.user }.toSet()
        allCards.distinctBy { it.name }.filter { card ->
            val matchesQuery = query.isBlank() ||
                    card.name.contains(query, ignoreCase = true) ||
                    card.comment.contains(query, ignoreCase = true) ||
                    card.profile.contains(query, ignoreCase = true)

            val isCurrentlyOnline = activeNames.contains(card.name)
            val isUsedOffline = !isCurrentlyOnline && (card.bytesIn > 0 || card.bytesOut > 0 || (card.uptime.isNotBlank() && card.uptime != "0s"))
            val isUnused = !isCurrentlyOnline && !isUsedOffline && !card.isExpired

            val matchesFilter = when (filter) {
                CardFilter.ALL, CardFilter.BATCHES -> true
                CardFilter.ACTIVE -> isCurrentlyOnline && !card.isExpired
                CardFilter.UNUSED -> isUnused
                CardFilter.EXPIRED -> card.isExpired
                CardFilter.EXPIRED_QUOTA -> card.isExpiredQuota
                CardFilter.EXPIRED_VALIDITY -> card.isExpiredValidity
            }

            val matchesSystem = when (systemFilter) {
                CardSystemFilter.ALL -> true
                CardSystemFilter.HOTSPOT -> card.isHotspotCard
                CardSystemFilter.USER_MANAGER -> card.isUserManagerCard
            }

            matchesQuery && matchesFilter && matchesSystem
        }.sortedWith(
            compareByDescending<HotspotCard> { repository.getCardCreationTimestamp(it) }
                .thenByDescending { it.id }
        )
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private fun cardMatchesSearchAndSystem(
        card: HotspotCard,
        query: String,
        systemFilter: CardSystemFilter,
        extraTextMatch: Boolean = false
    ): Boolean {
        val matchesQuery = query.isBlank() || extraTextMatch ||
                card.name.contains(query, ignoreCase = true) ||
                card.comment.contains(query, ignoreCase = true) ||
                card.profile.contains(query, ignoreCase = true)
        val matchesSystem = when (systemFilter) {
            CardSystemFilter.ALL -> true
            CardSystemFilter.HOTSPOT -> card.isHotspotCard
            CardSystemFilter.USER_MANAGER -> card.isUserManagerCard
        }
        return matchesQuery && matchesSystem
    }

    // Printable vouchers sheet & batch print tracking
    private val printedBatchesPrefs = appContext?.getSharedPreferences("netmanager_printed_batches", Context.MODE_PRIVATE)
    private val serialStockPrefs = appContext?.getSharedPreferences("netmanager_serial_stock_prefs", Context.MODE_PRIVATE)
    private val _printedBatchKeys = MutableStateFlow<Set<String>>(
        printedBatchesPrefs?.getStringSet("printed_keys", emptySet())?.toSet() ?: emptySet()
    )
    private val _selectedPrintableBatchKey = MutableStateFlow<String?>(null)
    val selectedPrintableBatchKey: StateFlow<String?> = _selectedPrintableBatchKey.asStateFlow()

    private val _printableCards = MutableStateFlow<List<HotspotCard>>(emptyList())
    val printableCards: StateFlow<List<HotspotCard>> = _printableCards.asStateFlow()

    val printableSerialMap: StateFlow<Map<String, String>> = _printableCards
        .map { list ->
            VoucherSerialEngine.buildSerialMap(list) { repository.getCardCreationTimestamp(it) }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    sealed class StockActivationUiState {
        data object Idle : StockActivationUiState()
        data class Activating(val completed: Int, val total: Int, val currentCardName: String) : StockActivationUiState()
        data class Error(val message: String, val partialSuccessCount: Int = 0) : StockActivationUiState()
    }

    private val _stockActivationState = MutableStateFlow<StockActivationUiState>(StockActivationUiState.Idle)
    val stockActivationState: StateFlow<StockActivationUiState> = _stockActivationState.asStateFlow()

    private fun serialWatermarkPrefKey(): String {
        val connectedIp = (_connectionState.value as? ConnectionState.Connected)?.ipAddress.orEmpty()
        val ip = connectedIp.ifBlank { _currentConfig.value.ipAddress }.trim().ifBlank { "default" }
        return "last_serial_$ip"
    }

    private val _lastSavedStockSerial = MutableStateFlow<Long?>(null)
    val lastSavedStockSerial: StateFlow<Long?> = _lastSavedStockSerial.asStateFlow()

    fun refreshSavedStockSerialForActiveRouter() {
        val raw = serialStockPrefs?.getLong(serialWatermarkPrefKey(), -1L) ?: -1L
        _lastSavedStockSerial.value = raw.takeIf { it > 0L }
    }

    private fun recordSavedStockSerial(serial: Long?) {
        if (serial == null || serial <= 0L) return
        val key = serialWatermarkPrefKey()
        val prev = serialStockPrefs?.getLong(key, -1L) ?: -1L
        if (serial > prev) {
            try {
                serialStockPrefs?.edit()?.putLong(key, serial)?.apply()
            } catch (e: Exception) {
                Log.w("MainViewModel", "recordSavedStockSerial failed: ${e.message}")
            }
            _lastSavedStockSerial.value = serial
        }
    }

    fun dismissStockActivationError() {
        if (_stockActivationState.value is StockActivationUiState.Error) {
            _stockActivationState.value = StockActivationUiState.Idle
        }
    }

    private val batchPartitionState: StateFlow<IndependentBatchPartitionResult> = combine(
        cards, activeUsers, batchHistory, _printedBatchKeys
    ) { allCards, liveActiveUsers, batches, printedKeys ->
        val activeNamesLower = liveActiveUsers.map { it.user.lowercase() }.toSet()
        partitionCardsIntoIndependentBatches(
            allCards = allCards,
            activeUserNamesLower = activeNamesLower,
            batches = batches,
            printedKeys = printedKeys,
            timestampProvider = { repository.getCardCreationTimestamp(it) }
        )
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), IndependentBatchPartitionResult())

    val allBatchGroups: StateFlow<List<CardBatchGroup>> = combine(
        batchPartitionState, _cardSearchQuery, _cardSystemFilter
    ) { partition, query, systemFilter ->
        partition.batchGroups.mapNotNull { batch ->
            val batchHeaderMatches = query.isNotBlank() && (
                batch.title.contains(query, ignoreCase = true) ||
                    batch.profile.contains(query, ignoreCase = true)
            )
            val matchingAll = batch.allBatchCards.filter {
                cardMatchesSearchAndSystem(it, query, systemFilter, batchHeaderMatches)
            }
            if (matchingAll.isEmpty()) return@mapNotNull null
            val matchingReady = batch.readyCards.filter {
                cardMatchesSearchAndSystem(it, query, systemFilter, batchHeaderMatches)
            }
            val totalVal = matchingAll.sumOf { parseBatchPriceValue(it.price.ifBlank { batch.price }) }
            batch.copy(
                cards = matchingAll,
                allBatchCards = matchingAll,
                readyCards = matchingReady,
                totalValue = totalVal
            )
        }
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allIndividualCards: StateFlow<List<HotspotCard>> = combine(
        batchPartitionState, _cardSearchQuery, _cardSystemFilter
    ) { partition, query, systemFilter ->
        partition.ungroupedCards.filter {
            cardMatchesSearchAndSystem(it, query, systemFilter)
        }.sortedWith(
            compareByDescending<HotspotCard> { repository.getCardCreationTimestamp(it) }
                .thenByDescending { it.id }
        )
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val readyCardGroups: StateFlow<List<CardBatchGroup>> = combine(
        batchPartitionState, _cardFilter, _cardSearchQuery, _cardSystemFilter
    ) { partition, filter, query, systemFilter ->
        if (filter != CardFilter.UNUSED) return@combine emptyList()
        partition.batchGroups.mapNotNull { batch ->
            val batchHeaderMatches = query.isNotBlank() && (
                batch.title.contains(query, ignoreCase = true) ||
                    batch.profile.contains(query, ignoreCase = true)
            )
            val matchingReady = batch.readyCards.filter {
                cardMatchesSearchAndSystem(it, query, systemFilter, batchHeaderMatches)
            }
            if (matchingReady.isEmpty()) return@mapNotNull null
            val readyVal = matchingReady.sumOf { parseBatchPriceValue(it.price.ifBlank { batch.price }) }
            batch.copy(
                cards = matchingReady,
                readyCards = matchingReady,
                totalValue = readyVal
            )
        }
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val readyIndividualCards: StateFlow<List<HotspotCard>> = combine(
        batchPartitionState, activeUsers, _cardFilter, _cardSearchQuery, _cardSystemFilter
    ) { partition, liveActiveUsers, filter, query, systemFilter ->
        if (filter != CardFilter.UNUSED) return@combine emptyList()
        val activeNamesLower = liveActiveUsers.map { it.user.lowercase() }.toSet()
        partition.ungroupedCards.filter { card ->
            val lower = card.name.lowercase()
            val isReady = !activeNamesLower.contains(lower) &&
                (card.uptime.isBlank() || card.uptime == "0s") &&
                card.bytesIn == 0L && card.bytesOut == 0L && !card.isExpired
            isReady && cardMatchesSearchAndSystem(card, query, systemFilter)
        }.sortedWith(
            compareByDescending<HotspotCard> { repository.getCardCreationTimestamp(it) }
                .thenByDescending { it.id }
        )
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val pagedFilteredCards: StateFlow<List<HotspotCard>> = combine(
        filteredCards, _cardDisplayLimit
    ) { list, limit ->
        list.take(limit)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun getCardCreationTimestamp(card: HotspotCard): Long {
        return repository.getCardCreationTimestamp(card)
    }

    // Profile Filtering & Search
    private val _profileSearchQuery = MutableStateFlow("")
    val profileSearchQuery: StateFlow<String> = _profileSearchQuery.asStateFlow()

    private val _profileSystemFilter = MutableStateFlow(ProfileSystemFilter.ALL)
    val profileSystemFilter: StateFlow<ProfileSystemFilter> = _profileSystemFilter.asStateFlow()

    val filteredProfiles: StateFlow<List<HotspotProfile>> = combine(
        profiles, _profileSearchQuery, _profileSystemFilter
    ) { allProfiles, query, systemFilter ->
        allProfiles.filter { prof ->
            val matchesQuery = query.isBlank() ||
                    prof.name.contains(query, ignoreCase = true) ||
                    prof.comment.contains(query, ignoreCase = true) ||
                    prof.rateLimit.contains(query, ignoreCase = true)

            val matchesSystem = when (systemFilter) {
                ProfileSystemFilter.ALL -> true
                ProfileSystemFilter.HOTSPOT -> prof.isHotspot
                ProfileSystemFilter.USER_MANAGER -> prof.isUserManager
            }

            matchesQuery && matchesSystem
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _activeUserSearch = MutableStateFlow("")
    val activeUserSearch: StateFlow<String> = _activeUserSearch.asStateFlow()

    val filteredActiveUsers: StateFlow<List<HotspotActiveUser>> = combine(
        activeUsers, _activeUserSearch
    ) { users, query ->
        if (query.isBlank()) users else {
            users.filter {
                it.user.contains(query, ignoreCase = true) ||
                        it.address.contains(query, ignoreCase = true) ||
                        it.macAddress.contains(query, ignoreCase = true) ||
                        it.comment.contains(query, ignoreCase = true)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val printableBatchOptions: StateFlow<List<com.example.data.model.PrintableBatchOption>> =
        batchPartitionState.map { it.printableOptions }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Auto-refresh loop
    private val _autoRefresh = MutableStateFlow(true)
    val autoRefresh: StateFlow<Boolean> = _autoRefresh.asStateFlow()

    private val _profileCheckState = MutableStateFlow<Result<Boolean>?>(null)
    val profileCheckState: StateFlow<Result<Boolean>?> = _profileCheckState.asStateFlow()

    fun checkProfileValidity(profileName: String) {
        viewModelScope.launch {
            _profileCheckState.value = null
            val result = repository.verifyUserConnectionAndProfile(profileName)
            _profileCheckState.value = result
            if (result.isFailure) {
                _toastEvent.emit(result.exceptionOrNull()?.message ?: "فشل فحص الباقة")
            } else {
                _toastEvent.emit("الباقة صالحة والاتصال بالراوتر سليم ✅")
            }
        }
    }

    private var refreshJob: Job? = null
    private var connectJob: Job? = null
    private var consecutiveRefreshFailures = 0
    private val seenRouterLogKeys = java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    // User message toasts / snackbars
    private val _toastEvent = MutableSharedFlow<String>()
    val toastEvent: SharedFlow<String> = _toastEvent.asSharedFlow()

    fun updateCardSearch(query: String) {
        _cardSearchQuery.value = query
    }

    fun updateCardFilter(filter: CardFilter) {
        _cardFilter.value = filter
    }

    fun updateCardSystemFilter(filter: CardSystemFilter) {
        _cardSystemFilter.value = filter
    }

    fun updateProfileSearchQuery(query: String) {
        _profileSearchQuery.value = query
    }

    fun updateProfileSystemFilter(filter: ProfileSystemFilter) {
        _profileSystemFilter.value = filter
    }

    fun updateActiveUserSearch(query: String) {
        _activeUserSearch.value = query
    }

    fun toggleAutoRefresh(enabled: Boolean) {
        _autoRefresh.value = enabled
        if (enabled) startAutoRefresh() else stopAutoRefresh()
    }

    fun checkLocalNetwork(context: Context) {
        refreshDiscovery(context, showToast = false)
    }

    private val _fallbackWebPortalUrl = MutableStateFlow<String?>(null)
    val fallbackWebPortalUrl: StateFlow<String?> = _fallbackWebPortalUrl.asStateFlow()

    private val _platformBridgeUiState = MutableStateFlow<PlatformBridgeUiState>(PlatformBridgeUiState.Idle)
    val platformBridgeUiState: StateFlow<PlatformBridgeUiState> = _platformBridgeUiState.asStateFlow()

    fun dismissPlatformBridgePrompt() {
        _platformBridgeUiState.value = PlatformBridgeUiState.Idle
    }

    fun refreshDiscovery(context: Context, showToast: Boolean = true) {
        viewModelScope.launch {
            _isDiscovering.value = true
            val info = NetworkUtils.getLocalNetworkInfo(context)
            _localNetworkInfo.value = info

            val discovered = NetworkUtils.discoverRouter(context)
            _discoveredRouter.value = discovered
            if (discovered.ip.isNotBlank()) {
                _currentConfig.value = _currentConfig.value.copy(
                    ipAddress = discovered.ip,
                    port = discovered.port,
                    useHttps = discovered.useHttps
                )
            }
            _isDiscovering.value = false
            if (showToast && discovered.ip.isNotBlank()) {
                _toastEvent.emit("تم تحديث الشبكة واكتشاف الراوتر: ${discovered.ip} (المنفذ ${discovered.port})")
            } else if (showToast) {
                _toastEvent.emit(discovered.statusMessage)
            }
        }
    }

    fun probeCustomHost(rawHost: String, customPort: Int? = null, showToast: Boolean = true) {
        viewModelScope.launch {
            _isDiscovering.value = true
            val probed = NetworkUtils.probeTargetHost(rawHost, customPort)
            _discoveredRouter.value = probed
            if (probed.ip.isNotBlank()) {
                _currentConfig.value = _currentConfig.value.copy(
                    ipAddress = probed.ip,
                    port = probed.port,
                    useHttps = probed.useHttps
                )
            }
            _isDiscovering.value = false
            if (showToast) {
                _toastEvent.emit(probed.statusMessage)
            }
        }
    }

    fun openWebPortal(
        url: String,
        serverName: String,
        username: String,
        password: String,
        isAplusWifi: Boolean = url.contains("apluswifi.com", ignoreCase = true),
        isMikroTikWebFig: Boolean = false
    ) {
        _fallbackWebPortalUrl.value = null
        _platformBridgeUiState.value = PlatformBridgeUiState.Idle
        val cachedMeta = appContext?.let { ctx ->
            com.example.data.local.WebPortalCacheManager.loadMeta(ctx, url)
        }
        val deviceOffline = appContext?.let { ctx ->
            !NetworkUtils.isNetworkOnline(ctx)
        } ?: false
        val useOfflineArchive = deviceOffline && cachedMeta?.hasValidArchive == true
        val resolvedTitle = serverName.ifBlank { cachedMeta?.serverName ?: url }
        val resumeUrl = cachedMeta?.lastVisitedUrl?.takeIf { last ->
            last.startsWith("http", ignoreCase = true) &&
                !last.contains("login", ignoreCase = true) &&
                !last.contains("signin", ignoreCase = true)
        }
        recordSystemEvent(
            actionType = if (useOfflineArchive) "تصفح أوفلاين" else "فتح لوحة ويب",
            targetType = "سيرفر",
            targetName = resolvedTitle,
            description = if (useOfflineArchive) {
                "تم فتح النسخة المحفوظة محلياً للوحة ($resolvedTitle)"
            } else {
                "تم فتح لوحة التحكم عبر المتصفح المدمج ($url)"
            },
            status = "SUCCESS"
        )
        _connectionState.value = ConnectionState.WebPortal(
            serverName = resolvedTitle,
            url = if (useOfflineArchive) (cachedMeta?.lastVisitedUrl?.ifBlank { url } ?: url) else url,
            username = username.ifBlank { cachedMeta?.username.orEmpty() },
            password = password,
            isAplusWifi = isAplusWifi || (cachedMeta?.isAplusWifi == true),
            isMikroTikWebFig = isMikroTikWebFig || (cachedMeta?.isMikroTikWebFig == true),
            subtitle = when {
                isMikroTikWebFig || cachedMeta?.isMikroTikWebFig == true -> "واجهة إدارة الراوتر WebFig"
                isAplusWifi || cachedMeta?.isAplusWifi == true -> "لوحة تحكم APlusWiFi السحابية"
                else -> "واجهة التحكم عبر الويب"
            },
            targetPathUrl = resumeUrl ?: cachedMeta?.targetPathUrl,
            isOfflinePreview = useOfflineArchive,
            cachedArchivePath = cachedMeta?.archiveFilePath,
            lastSavedTime = cachedMeta?.lastSavedTime ?: 0L
        )
    }

    private val _latestCachedSnapshot = MutableStateFlow<com.example.data.local.RouterSnapshot?>(null)
    val latestCachedSnapshot: StateFlow<com.example.data.local.RouterSnapshot?> = _latestCachedSnapshot.asStateFlow()

    private val _latestCachedPortal = MutableStateFlow<com.example.data.local.CachedPortalMeta?>(null)
    val latestCachedPortal: StateFlow<com.example.data.local.CachedPortalMeta?> = _latestCachedPortal.asStateFlow()

    fun notifyPortalSnapshotSaved(meta: com.example.data.local.CachedPortalMeta) {
        _latestCachedPortal.value = meta
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val hostKey = meta.host.ifBlank {
                com.example.data.network.RouterConnectionParser.normalizeHostInput(meta.baseUrl).host
            }.trim()
            if (hostKey.isNotBlank()) {
                val existing = database.appDao().getSavedRouterByIpAndMode(hostKey, true)
                if (existing != null) {
                    val updated = existing.copy(
                        name = meta.serverName.ifBlank { existing.name },
                        platformBaseUrl = meta.baseUrl.ifBlank { existing.platformBaseUrl },
                        lastConnectedTime = maxOf(meta.lastSavedTime, existing.lastConnectedTime),
                        connectionKind = "WEB_PORTAL",
                        isPlatformMode = true,
                        inventorySyncedAt = maxOf(meta.lastSavedTime, existing.inventorySyncedAt)
                    )
                    database.appDao().insertSavedRouter(updated)
                    cloudSyncCoordinator?.pushSavedRouter(updated)
                }
            }
        }
    }

    fun refreshCachedSnapshot(context: Context) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val snapshot = com.example.data.local.RouterCacheManager.getLatestSnapshot(context)
            _latestCachedSnapshot.value = snapshot
            val portalMeta = com.example.data.local.WebPortalCacheManager.getLatestCachedPortal(context)
            _latestCachedPortal.value = portalMeta
        }
    }

    fun enterOfflineMode(targetIp: String? = null, context: Context? = null) {
        viewModelScope.launch {
            val ctx = context ?: appContext
            if (ctx == null) {
                _toastEvent.emit("تعذر الدخول: سياق التطبيق غير متاح")
                return@launch
            }

            val snapshot = if (!targetIp.isNullOrBlank()) {
                com.example.data.local.RouterCacheManager.loadSnapshot(ctx, targetIp, false)
                    ?: com.example.data.local.RouterCacheManager.loadSnapshot(ctx, targetIp, true)
            } else {
                com.example.data.local.RouterCacheManager.getLatestSnapshot(ctx)
            }

            if (snapshot != null) {
                repository.restoreFromSnapshot(snapshot)
                _currentConfig.value = RouterConnectionConfig(
                    ipAddress = snapshot.ipAddress,
                    name = snapshot.routerName
                )

                val displayRouterName = snapshot.routerName.ifBlank { "راوتر MikroTik (${snapshot.ipAddress})" }
                _connectionState.value = ConnectionState.Connected(
                    routerName = displayRouterName,
                    ipAddress = snapshot.ipAddress,
                    isDemo = false,
                    isSyncing = false,
                    isFromCache = true,
                    isOffline = true,
                    lastSyncTime = snapshot.timestamp,
                    offlineReason = "وضع التصفح والعمل المحلي (بدون إنترنت)"
                )
                recordSystemEvent(
                    actionType = "تصفح أوفلاين",
                    targetType = "راوتر",
                    targetName = displayRouterName,
                    description = "تم الدخول لوضع العمل المحلي (${snapshot.cards.size} كرت، ${snapshot.profiles.size} باقة)",
                    status = "SUCCESS"
                )
                _toastEvent.emit("⚡ تم الدخول للبيانات المحلية بنجاح! الكروت (${snapshot.cards.size}) والباقات متاحة للعمل.")
                startAutoRefresh()
                return@launch
            }

            // Fall back to saved offline Web Portal archive if present
            val portalMeta = if (!targetIp.isNullOrBlank()) {
                com.example.data.local.WebPortalCacheManager.loadMeta(ctx, targetIp)
            } else {
                com.example.data.local.WebPortalCacheManager.getLatestCachedPortal(ctx)
            }
            if (portalMeta != null) {
                val savedRouter = if (portalMeta.host.isNotBlank()) {
                    database.appDao().getSavedRouterByIpAndMode(portalMeta.host, true)
                        ?: database.appDao().getSavedRouterByIp(portalMeta.host)
                } else null
                val resolvedPortalName = portalMeta.serverName.ifBlank { portalMeta.host }
                recordSystemEvent(
                    actionType = "تصفح أوفلاين",
                    targetType = "لوحة الويب",
                    targetName = resolvedPortalName,
                    description = "تم فتح آخر نسخة محفوظة محلياً بدون إنترنت (${portalMeta.lastVisitedUrl.ifBlank { portalMeta.baseUrl }})",
                    status = "SUCCESS"
                )
                _connectionState.value = ConnectionState.WebPortal(
                    serverName = resolvedPortalName,
                    url = portalMeta.lastVisitedUrl.ifBlank { portalMeta.baseUrl },
                    username = portalMeta.username.ifBlank { savedRouter?.username.orEmpty() },
                    password = LocalSecretCipher.decryptLocal(savedRouter?.password),
                    isAplusWifi = portalMeta.isAplusWifi,
                    isMikroTikWebFig = portalMeta.isMikroTikWebFig,
                    subtitle = "وضع الأوفلاين • نسخة محفوظة محلياً",
                    targetPathUrl = portalMeta.targetPathUrl,
                    isOfflinePreview = true,
                    cachedArchivePath = portalMeta.archiveFilePath,
                    lastSavedTime = portalMeta.lastSavedTime
                )
                _toastEvent.emit("🟠 وضع التصفح المؤقت (بدون إنترنت): تم فتح آخر نسخة محفوظة من (${portalMeta.serverName})")
                return@launch
            }

            _toastEvent.emit("لا توجد بيانات راوتر أو لوحة ويب محفوظة محلياً بعد. يرجى الاتصال أولاً لحفظ النسخة.")
        }
    }

    fun retryApiConnectionFromWebPortal(portal: ConnectionState.WebPortal) {
        val ctx = appContext
        val parsed = com.example.data.network.RouterConnectionParser.normalizeHostInput(portal.url)
        val host = parsed.host.ifBlank {
            runCatching { android.net.Uri.parse(portal.url).host }.getOrNull().orEmpty()
        }
        if (host.isBlank()) {
            viewModelScope.launch {
                _toastEvent.emit("تعذر استخراج عنوان الراوتر لإعادة تجربة منفذ API (8728)")
            }
            return
        }
        val config = RouterConnectionConfig(
            name = portal.serverName,
            ipAddress = host,
            port = 8728,
            username = portal.username,
            password = portal.password,
            useHttps = false,
            autoDetectProtocol = true,
            isDemoMode = false,
            directApiOnly = true
        )
        connectToRouter(config, saveToFavorites = true, context = ctx)
    }

    private suspend fun persistSnapshotLocalAndCloud(
        ctx: Context?,
        snapshot: com.example.data.local.RouterSnapshot,
        connectionKind: String = "AUTO_MIKROTIK",
        platformBaseUrl: String = "",
        platformEndpointsJson: String = "",
        forceCloudPush: Boolean = true,
        forceCloudIfUnchanged: Boolean = false,
        isPlatformMode: Boolean = (connectionKind == "WEB_PORTAL" || connectionKind == "SESSION_EXTRACTED")
    ) {
        if (snapshot.isDemo || snapshot.ipAddress.isBlank()) return
        val invSig = com.example.data.local.RouterCacheManager.computeInventorySignature(snapshot)
        if (ctx != null) {
            val sig = com.example.data.local.RouterCacheManager.computeSnapshotSignature(snapshot)
            val missingDiskCache = !com.example.data.local.RouterCacheManager.hasCachedSnapshot(ctx, snapshot.ipAddress, isPlatformMode)
            if (sig != lastSnapshotSignature || missingDiskCache) {
                com.example.data.local.RouterCacheManager.saveSnapshot(
                    context = ctx,
                    ipAddress = snapshot.ipAddress,
                    routerName = snapshot.routerName,
                    resource = snapshot.resource,
                    routerBoard = snapshot.routerBoard,
                    cards = snapshot.cards,
                    profiles = snapshot.profiles,
                    activeUsers = snapshot.activeUsers,
                    servers = snapshot.servers,
                    nodes = snapshot.nodes,
                    logs = snapshot.logs,
                    ipBindings = snapshot.ipBindings,
                    isDemo = false,
                    timestampOverride = snapshot.timestamp,
                    isPlatformMode = isPlatformMode
                )
                lastSnapshotSignature = sig
                lastDiskInventorySignature = invSig
                lastSnapshotSaveTimeMs = snapshot.timestamp
                _latestCachedSnapshot.value = snapshot.copy(isPlatformMode = isPlatformMode)
            }
        }
        if (forceCloudPush && (forceCloudIfUnchanged || invSig != lastCloudSyncedInventorySignature)) {
            lastCloudSyncedInventorySignature = invSig
            cloudSyncCoordinator?.pushRouterInventory(
                snapshot = snapshot,
                connectionKind = connectionKind,
                platformBaseUrl = platformBaseUrl,
                platformEndpointsJson = platformEndpointsJson,
                isPlatformMode = isPlatformMode
            )
        }
    }

    fun bridgeWebPortalToNativeSystem(
        portal: ConnectionState.WebPortal,
        currentPageUrl: String,
        cookieHeader: String,
        rawInspectionJson: String?,
        overrideHost: String? = null,
        overridePort: Int? = null,
        overrideUsername: String? = null,
        overridePassword: String? = null,
        overrideUseHttps: Boolean? = null,
        saveOverride: Boolean = true
    ) {
        val ctx = appContext
        val effectiveUrl = currentPageUrl.takeIf { it.startsWith("http", ignoreCase = true) } ?: portal.url
        val portalHost = com.example.data.local.WebPortalCacheManager.extractHostKey(portal.url)

        viewModelScope.launch {
            _platformBridgeUiState.value = PlatformBridgeUiState.Bridging("جاري تحليل جلسة المنصة والزحف التلقائي لكل الأقسام...")
            val extracted = withContext(Dispatchers.Default) {
                PlatformBridgeEngine.parseInspectionJson(rawInspectionJson, effectiveUrl)
            }
            val savedBridge = ctx?.let { com.example.data.local.WebPortalCacheManager.loadBridgeConfig(it, portal.url) }

            val outcome = PlatformBridgeEngine.bridgePlatformToSystem(
                portalUrl = effectiveUrl,
                serverName = portal.serverName,
                portalUsername = portal.username,
                portalPassword = portal.password,
                cookieHeader = cookieHeader,
                extractedFromWebView = extracted,
                savedConfig = savedBridge,
                manualOverrideHost = overrideHost,
                manualOverridePort = overridePort,
                manualOverrideUser = overrideUsername,
                manualOverridePass = overridePassword,
                manualOverrideUseHttps = overrideUseHttps,
                repository = repository,
                onStepUpdate = { step ->
                    _platformBridgeUiState.value = PlatformBridgeUiState.Bridging(step)
                }
            )

            when (outcome) {
                is BridgeAttemptOutcome.SuccessViaApi -> {
                    val activeCfg = outcome.resolvedConfig
                    _currentConfig.value = activeCfg
                    val authJson = org.json.JSONObject(extracted.authTokens).toString()
                    val endpointsJson = extracted.endpointMap.toJsonString()
                    if (ctx != null && (saveOverride || !overrideHost.isNullOrBlank() || overridePort != null)) {
                        com.example.data.local.WebPortalCacheManager.saveBridgeConfig(
                            ctx,
                            com.example.data.local.PlatformBridgeSavedConfig(
                                platformHost = portalHost,
                                routerHost = activeCfg.ipAddress,
                                apiPort = activeCfg.port,
                                username = activeCfg.username,
                                password = activeCfg.password,
                                useHttps = activeCfg.useHttps,
                                endpointsJson = endpointsJson,
                                authTokensJson = authJson,
                                cookieHeader = cookieHeader,
                                connectionKind = "API_VIA_PLATFORM"
                            )
                        )
                    }

                    val liveBoardName = repository.resourceState.value.boardName
                    val finalRouterName = portal.serverName.ifBlank {
                        liveBoardName.ifBlank { activeCfg.ipAddress }
                    }
                    val bridgeOrigin = PlatformBridgeOrigin(
                        serverName = portal.serverName.ifBlank { finalRouterName },
                        baseUrl = portal.url,
                        lastVisitedUrl = effectiveUrl,
                        username = portal.username,
                        password = portal.password,
                        isAplusWifi = portal.isAplusWifi,
                        isMikroTikWebFig = portal.isMikroTikWebFig,
                        bridgeMethod = "API_VIA_PLATFORM",
                        cachedArchivePath = portal.cachedArchivePath,
                        lastSavedTime = portal.lastSavedTime
                    )
                    _platformBridgeUiState.value = PlatformBridgeUiState.Idle
                    val nowTs = System.currentTimeMillis()
                    _connectionState.value = ConnectionState.Connected(
                        routerName = finalRouterName,
                        ipAddress = activeCfg.ipAddress,
                        isDemo = false,
                        isSyncing = false,
                        isFromCache = false,
                        isOffline = false,
                        lastSyncTime = nowTs,
                        platformBridgeOrigin = bridgeOrigin
                    )
                    val existingSaved = database.appDao().getSavedRouterByIpAndMode(activeCfg.ipAddress, true)
                    val resolvedPlainPass = activeCfg.password.ifBlank {
                        portal.password.ifBlank { LocalSecretCipher.decryptLocal(existingSaved?.password) }
                    }
                    val savedEntity = SavedRouterEntity(
                        id = existingSaved?.id ?: 0L,
                        name = finalRouterName,
                        ipAddress = activeCfg.ipAddress,
                        port = activeCfg.port,
                        username = activeCfg.username.ifBlank { portal.username },
                        password = LocalSecretCipher.encryptLocal(resolvedPlainPass),
                        useHttps = activeCfg.useHttps,
                        lastConnectedTime = nowTs,
                        connectionKind = "API_VIA_PLATFORM",
                        platformBaseUrl = effectiveUrl,
                        platformEndpointsJson = endpointsJson,
                        isPlatformMode = true,
                        inventorySyncedAt = nowTs
                    )
                    val insertedId = database.appDao().insertSavedRouter(savedEntity)
                    cloudSyncCoordinator?.pushSavedRouter(savedEntity.copy(id = insertedId))

                    val snapshot = repository.getCurrentSnapshot(activeCfg.ipAddress, finalRouterName)
                    persistSnapshotLocalAndCloud(
                        ctx = ctx,
                        snapshot = snapshot,
                        connectionKind = "API_VIA_PLATFORM",
                        platformBaseUrl = effectiveUrl,
                        platformEndpointsJson = endpointsJson
                    )
                    recordSystemEvent(
                        actionType = "ربط وسيط API",
                        targetType = "منصة وسيطة",
                        targetName = finalRouterName,
                        description = "تم جلب كامل البيانات من (${activeCfg.ipAddress}:${activeCfg.port}) عبر المنصة (${portal.serverName}) ومزامنتها محلياً وسحابياً",
                        status = "SUCCESS"
                    )
                    _toastEvent.emit("✅ تم ربط المايكروتك عبر المنصة وجلب كل البيانات وحفظها محلياً وسحابياً!")
                    startAutoRefresh()
                    viewModelScope.launch {
                        val qResult = taskQueueManager.processPendingTasks(repository)
                        if (qResult.processedCount > 0) {
                            _toastEvent.emit(qResult.message)
                        }
                    }
                }

                is BridgeAttemptOutcome.SuccessViaPlatformSession -> {
                    val snapshot = outcome.snapshot
                    val endpointsJson = outcome.endpointMap.toJsonString()
                    val nowTs = System.currentTimeMillis()
                    repository.restoreFromSnapshot(snapshot)
                    _currentConfig.value = RouterConnectionConfig(
                        name = snapshot.routerName,
                        ipAddress = snapshot.ipAddress,
                        port = if (effectiveUrl.startsWith("https", ignoreCase = true)) 443 else 80,
                        username = portal.username,
                        password = portal.password,
                        useHttps = effectiveUrl.startsWith("https", ignoreCase = true)
                    )
                    if (ctx != null) {
                        com.example.data.local.WebPortalCacheManager.saveBridgeConfig(
                            ctx,
                            com.example.data.local.PlatformBridgeSavedConfig(
                                platformHost = portalHost,
                                routerHost = snapshot.ipAddress,
                                apiPort = if (effectiveUrl.startsWith("https", ignoreCase = true)) 443 else 80,
                                username = portal.username,
                                password = portal.password,
                                useHttps = effectiveUrl.startsWith("https", ignoreCase = true),
                                endpointsJson = endpointsJson,
                                authTokensJson = outcome.authTokensJson,
                                cookieHeader = outcome.cookieHeader,
                                connectionKind = "SESSION_EXTRACTED"
                            )
                        )
                    }
                    // Persist crawled batches, sessions, nodes & cards into Room + sync batches to Firestore
                    if (outcome.batches.isNotEmpty()) {
                        outcome.batches.forEach { batch ->
                            database.appDao().insertBatch(batch)
                            cloudSyncCoordinator?.pushBatchHistory(batch)
                        }
                    }
                    if (outcome.sessions.isNotEmpty()) {
                        database.appDao().insertOrUpdateSessions(outcome.sessions)
                    }
                    if (snapshot.nodes.isNotEmpty()) {
                        val nodeEntities = snapshot.nodes.map {
                            com.example.data.local.NetworkNodeEntity.fromNetworkNode(it, snapshot.ipAddress)
                        }
                        database.appDao().insertOrUpdateNetworkNodes(nodeEntities)
                    }
                    if (snapshot.cards.isNotEmpty()) {
                        val existingCardsMap = database.appDao().getLocalCardsByRouterSync(snapshot.ipAddress).associateBy { it.name }
                        val cardEntities = snapshot.cards.mapNotNull { c ->
                            val cleanName = c.name.trim()
                            if (cleanName.isBlank()) return@mapNotNull null
                            val prev = existingCardsMap[cleanName]
                            com.example.data.local.LocalCardEntity.fromHotspotCard(
                                card = c.copy(name = cleanName),
                                existingCreatedTs = prev?.createdTimestamp,
                                source = "platform_crawler",
                                routerIp = snapshot.ipAddress
                            )
                        }
                        cardEntities.chunked(500).forEach { chunk ->
                            database.appDao().insertOrUpdateLocalCards(chunk)
                        }
                    }

                    val existingSaved = database.appDao().getSavedRouterByIpAndMode(snapshot.ipAddress, true)
                    val resolvedPlainPass = portal.password.ifBlank { LocalSecretCipher.decryptLocal(existingSaved?.password) }
                    val savedEntity = SavedRouterEntity(
                        id = existingSaved?.id ?: 0L,
                        name = portal.serverName.ifBlank { snapshot.routerName },
                        ipAddress = snapshot.ipAddress,
                        port = if (effectiveUrl.startsWith("https", ignoreCase = true)) 443 else 80,
                        username = portal.username,
                        password = LocalSecretCipher.encryptLocal(resolvedPlainPass),
                        useHttps = effectiveUrl.startsWith("https", ignoreCase = true),
                        lastConnectedTime = nowTs,
                        connectionKind = "SESSION_EXTRACTED",
                        platformBaseUrl = effectiveUrl,
                        platformEndpointsJson = endpointsJson,
                        isPlatformMode = true,
                        inventorySyncedAt = nowTs
                    )
                    val insertedId = database.appDao().insertSavedRouter(savedEntity)
                    cloudSyncCoordinator?.pushSavedRouter(savedEntity.copy(id = insertedId))

                    val bridgeOrigin = PlatformBridgeOrigin(
                        serverName = portal.serverName.ifBlank { snapshot.routerName },
                        baseUrl = portal.url,
                        lastVisitedUrl = effectiveUrl,
                        username = portal.username,
                        password = portal.password,
                        isAplusWifi = portal.isAplusWifi,
                        isMikroTikWebFig = portal.isMikroTikWebFig,
                        bridgeMethod = "SESSION_EXTRACTED",
                        cachedArchivePath = portal.cachedArchivePath,
                        lastSavedTime = portal.lastSavedTime
                    )
                    _platformBridgeUiState.value = PlatformBridgeUiState.Idle
                    _connectionState.value = ConnectionState.Connected(
                        routerName = snapshot.routerName,
                        ipAddress = snapshot.ipAddress,
                        isDemo = false,
                        isSyncing = false,
                        isFromCache = false,
                        isOffline = false,
                        lastSyncTime = nowTs,
                        platformBridgeOrigin = bridgeOrigin
                    )
                    persistSnapshotLocalAndCloud(
                        ctx = ctx,
                        snapshot = snapshot,
                        connectionKind = "SESSION_EXTRACTED",
                        platformBaseUrl = effectiveUrl,
                        platformEndpointsJson = endpointsJson
                    )
                    recordSystemEvent(
                        actionType = "جلب كل شيء",
                        targetType = "منصة وسيطة",
                        targetName = snapshot.routerName,
                        description = "تم زحف وجلب (${outcome.summaryText}) من المنصة وحفظها محلياً وسحابياً",
                        status = "SUCCESS"
                    )
                    _toastEvent.emit("✅ تم جلب كل شيء للمشروع ومزامنته: ${outcome.summaryText}")
                    startAutoRefresh()
                    viewModelScope.launch {
                        val qResult = taskQueueManager.processPendingTasks(repository)
                        if (qResult.processedCount > 0) {
                            _toastEvent.emit(qResult.message)
                        }
                    }
                }

                is BridgeAttemptOutcome.NeedsRouterDetails -> {
                    _platformBridgeUiState.value = PlatformBridgeUiState.NeedsRouterDetails(
                        reason = outcome.reason,
                        prefillHost = outcome.prefillHost,
                        prefillPort = outcome.prefillPort,
                        prefillUsername = outcome.prefillUsername,
                        prefillPassword = outcome.prefillPassword,
                        prefillUseHttps = outcome.prefillUseHttps
                    )
                }
            }
        }
    }

    fun returnToOriginPlatform() {
        val current = _connectionState.value as? ConnectionState.Connected ?: return
        val origin = current.platformBridgeOrigin ?: return
        connectJob?.cancel()
        connectJob = null
        stopAutoRefresh()
        repository.disconnect()
        _platformBridgeUiState.value = PlatformBridgeUiState.Idle
        _connectionState.value = ConnectionState.WebPortal(
            serverName = origin.serverName,
            url = origin.lastVisitedUrl.ifBlank { origin.baseUrl },
            username = origin.username,
            password = origin.password,
            isAplusWifi = origin.isAplusWifi,
            isMikroTikWebFig = origin.isMikroTikWebFig,
            subtitle = "عودة سريعة من النظام • ${origin.serverName}",
            targetPathUrl = origin.lastVisitedUrl.takeIf { it.startsWith("http", ignoreCase = true) },
            isOfflinePreview = false,
            cachedArchivePath = origin.cachedArchivePath,
            lastSavedTime = origin.lastSavedTime
        )
    }

    fun forceSaveCurrentLocalSnapshot(context: Context) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val currentConn = _connectionState.value
            if (currentConn is ConnectionState.Connected) {
                val isPlatform = isPlatformSessionMode()
                val snapshot = repository.getCurrentSnapshot(currentConn.ipAddress, currentConn.routerName)
                com.example.data.local.RouterCacheManager.saveSnapshot(
                    context = context,
                    ipAddress = currentConn.ipAddress,
                    routerName = currentConn.routerName,
                    resource = snapshot.resource,
                    routerBoard = snapshot.routerBoard,
                    cards = snapshot.cards,
                    profiles = snapshot.profiles,
                    activeUsers = snapshot.activeUsers,
                    servers = snapshot.servers,
                    nodes = snapshot.nodes,
                    logs = snapshot.logs,
                    ipBindings = snapshot.ipBindings,
                    isPlatformMode = isPlatform
                )
                refreshCachedSnapshot(context)
                _toastEvent.emit("✓ تم حفظ وتحديث قاعدة البيانات المحلية للراوتر بنجاح!")
            } else {
                _toastEvent.emit("لا توجد بيانات راوتر نشطة لحفظها حالياً")
            }
        }
    }

    fun connectToRouter(
        config: RouterConnectionConfig,
        saveToFavorites: Boolean = true,
        context: Context? = null
    ) {
        connectJob?.cancel()
        stopAutoRefresh()
        consecutiveRefreshFailures = 0
        lastSnapshotSignature = ""
        lastDiskInventorySignature = ""
        lastSnapshotSaveTimeMs = 0L
        lastCloudSyncCheckTimeMs = 0L
        lastCloudSyncedInventorySignature = ""
        lastAutoHeartbeatRunMs = 0L
        pendingPostMutationFullSync = false
        seenRouterLogKeys.clear()
        _fallbackWebPortalUrl.value = null

        val parsedHost = com.example.data.network.RouterConnectionParser.normalizeHostInput(config.ipAddress)
        val normalizedHost = parsedHost.host.ifBlank { config.ipAddress.trim() }
        if (!config.isDemoMode && !workspaceScope.value.isRouterAllowed(normalizedHost)) {
            _toastEvent.tryEmit("🔒 هذا الراوتر ($normalizedHost) خارج نطاق الراوترات المصرح لك بالوصول إليها")
            return
        }
        val normalizedConfig = config.copy(
            ipAddress = normalizedHost,
            port = parsedHost.explicitPort ?: config.port,
            useHttps = parsedHost.inferredHttps ?: config.useHttps,
            preferredPath = parsedHost.rawPath ?: config.preferredPath,
            username = com.example.data.network.RouterConnectionParser.stripInvisibleAndChatPrefix(config.username),
            password = config.password.trim()
        )

        connectJob = viewModelScope.launch {
            val targetContext = context ?: appContext
            targetContext?.let { NetworkUtils.registerContext(it) }
            _currentConfig.value = normalizedConfig

            val isStrictPlatformMode = normalizedConfig.preferWebPortal && !normalizedConfig.directApiOnly
            val savedRouter = if (!normalizedConfig.isDemoMode && normalizedConfig.ipAddress.isNotBlank()) {
                database.appDao().getSavedRouterByIpAndMode(normalizedConfig.ipAddress, isStrictPlatformMode)
            } else {
                null
            }

            val cachedPortalMeta = if (isStrictPlatformMode && !normalizedConfig.isDemoMode && targetContext != null && normalizedConfig.ipAddress.isNotBlank()) {
                com.example.data.local.WebPortalCacheManager.loadMeta(
                    targetContext,
                    savedRouter?.platformBaseUrl?.ifBlank { normalizedConfig.ipAddress } ?: normalizedConfig.ipAddress
                )
            } else {
                null
            }

            // Standalone offline fallback ONLY for Custom Platform Mode when internet is unavailable
            if (isStrictPlatformMode &&
                cachedPortalMeta != null &&
                cachedPortalMeta.hasValidArchive &&
                targetContext != null &&
                !NetworkUtils.isNetworkOnline(targetContext)
            ) {
                _toastEvent.emit("🟠 لا يوجد اتصال بالإنترنت — تم فتح آخر نسخة محفوظة من (${cachedPortalMeta.serverName}) تلقائياً")
                _connectionState.value = ConnectionState.WebPortal(
                    serverName = cachedPortalMeta.serverName.ifBlank { normalizedConfig.ipAddress },
                    url = cachedPortalMeta.lastVisitedUrl.ifBlank { cachedPortalMeta.baseUrl },
                    username = normalizedConfig.username.ifBlank { cachedPortalMeta.username },
                    password = normalizedConfig.password,
                    isAplusWifi = cachedPortalMeta.isAplusWifi,
                    isMikroTikWebFig = false,
                    subtitle = "وضع الأوفلاين • نسخة محفوظة محلياً",
                    targetPathUrl = cachedPortalMeta.targetPathUrl,
                    isOfflinePreview = true,
                    cachedArchivePath = cachedPortalMeta.archiveFilePath,
                    lastSavedTime = cachedPortalMeta.lastSavedTime
                )
                return@launch
            }

            val verifyingMessage = when {
                isStrictPlatformMode ->
                    "جاري الاتصال بالمنصة المخصصة (${normalizedConfig.ipAddress}) وفتح المتصفح المستقل..."
                else ->
                    "جاري الاتصال المباشر بالميكروتك (${normalizedConfig.ipAddress}) وجلب البيانات..."
            }
            _connectionState.value = ConnectionState.Verifying(
                verifyingMessage,
                0.65f
            )

            val effectiveConnectConfig = if (isStrictPlatformMode) {
                normalizedConfig.copy(directApiOnly = false, preferWebPortal = true)
            } else {
                normalizedConfig.copy(directApiOnly = true, preferWebPortal = false)
            }

            when (val outcome = repository.verifyAndConnectSmart(effectiveConnectConfig)) {
                is com.example.data.network.MikrotikRepository.VerifyConnectOutcome.MikroTikSuccess -> {
                    val activeCfg = outcome.resolvedConfig
                    _currentConfig.value = activeCfg
                    val liveBoardName = repository.resourceState.value.boardName
                    val isAutoPlaceholderName = activeCfg.name.equals("راوتر ${activeCfg.ipAddress}", ignoreCase = true) ||
                        activeCfg.name.startsWith("راوتر MikroTik")
                    val finalRouterName = if (activeCfg.name.isNotBlank() && !isAutoPlaceholderName) {
                        activeCfg.name
                    } else if (liveBoardName.isNotBlank() && !liveBoardName.contains("MikroTik Router")) {
                        liveBoardName
                    } else {
                        activeCfg.name.ifBlank { "راوتر MikroTik" }
                    }

                    val existing = if (!activeCfg.isDemoMode) {
                        database.appDao().getSavedRouterByIpAndMode(activeCfg.ipAddress, false)
                    } else null

                    val nowTs = System.currentTimeMillis()
                    _connectionState.value = ConnectionState.Connected(
                        routerName = finalRouterName,
                        ipAddress = activeCfg.ipAddress,
                        isDemo = activeCfg.isDemoMode,
                        isSyncing = false,
                        isFromCache = false,
                        isOffline = false,
                        lastSyncTime = nowTs,
                        platformBridgeOrigin = null
                    )
                    if (!activeCfg.isDemoMode) {
                        recordSystemEvent(
                            actionType = "اتصال مباشر API",
                            targetType = "راوتر",
                            targetName = finalRouterName,
                            description = "تم الاتصال المباشر بالميكروتك (${activeCfg.ipAddress}:${activeCfg.port}) وحفظ البيانات محلياً وسحابياً",
                            status = "SUCCESS"
                        )
                    }

                    if (activeCfg.isDemoMode) {
                        _toastEvent.emit("تم الدخول في وضع العرض التفاعلي")
                    } else {
                        _toastEvent.emit("✅ تم الاتصال بالميكروتك وجلب البيانات ومزامنتها مع التخزين السحابي!")
                    }

                    // Auto-save or update Direct MikroTik router + full inventory in local Room & cloud Firestore
                    if (!activeCfg.isDemoMode) {
                        val resolvedPlainPass = if (activeCfg.password.isNotBlank()) {
                            activeCfg.password
                        } else {
                            LocalSecretCipher.decryptLocal(existing?.password)
                        }
                        val routerEntity = SavedRouterEntity(
                            id = existing?.id ?: 0,
                            name = finalRouterName,
                            ipAddress = activeCfg.ipAddress,
                            port = activeCfg.port,
                            username = activeCfg.username,
                            password = LocalSecretCipher.encryptLocal(resolvedPlainPass),
                            useHttps = activeCfg.useHttps,
                            lastConnectedTime = nowTs,
                            connectionKind = "AUTO_MIKROTIK",
                            platformBaseUrl = "",
                            platformEndpointsJson = "",
                            isPlatformMode = false,
                            inventorySyncedAt = nowTs
                        )
                        val insertedRouterId = database.appDao().insertSavedRouter(routerEntity)
                        cloudSyncCoordinator?.pushSavedRouter(routerEntity.copy(id = insertedRouterId))

                        val snapshot = repository.getCurrentSnapshot(activeCfg.ipAddress, finalRouterName)
                        persistSnapshotLocalAndCloud(
                            ctx = targetContext,
                            snapshot = snapshot,
                            connectionKind = "AUTO_MIKROTIK",
                            platformBaseUrl = "",
                            platformEndpointsJson = ""
                        )
                    }
                    startAutoRefresh()
                    if (!activeCfg.isDemoMode) {
                        runHeartbeatCheck(targetContext, silent = true)
                    }
                    viewModelScope.launch {
                        val qResult = taskQueueManager.processPendingTasks(repository)
                        if (qResult.processedCount > 0) {
                            _toastEvent.emit(qResult.message)
                        }
                    }
                }

                is com.example.data.network.MikrotikRepository.VerifyConnectOutcome.WebPortalDetected -> {
                    val isAutoPlaceholderName = normalizedConfig.name.equals("راوتر ${normalizedConfig.ipAddress}", ignoreCase = true) ||
                        normalizedConfig.name.startsWith("راوتر MikroTik")
                    val savedName = if (normalizedConfig.name.isNotBlank() && !isAutoPlaceholderName) {
                        normalizedConfig.name
                    } else if (outcome.isAplusWifi) {
                        "منصة APlusWiFi (${normalizedConfig.ipAddress})"
                    } else {
                        outcome.serverName.ifBlank { normalizedConfig.ipAddress }
                    }
                    val resumeTargetPath = outcome.targetPathUrl ?: cachedPortalMeta?.lastVisitedUrl?.takeIf { last ->
                        last.startsWith("http", ignoreCase = true) &&
                            !last.contains("login", ignoreCase = true) &&
                            !last.contains("signin", ignoreCase = true)
                    } ?: cachedPortalMeta?.targetPathUrl
                    val nowTs = System.currentTimeMillis()
                    if (saveToFavorites && normalizedConfig.ipAddress.isNotBlank()) {
                        val existing = database.appDao().getSavedRouterByIpAndMode(normalizedConfig.ipAddress, true)
                        val resolvedPlainPass = if (normalizedConfig.password.isNotBlank()) {
                            normalizedConfig.password
                        } else {
                            LocalSecretCipher.decryptLocal(existing?.password)
                        }
                        val webRouterEntity = SavedRouterEntity(
                            id = existing?.id ?: 0,
                            name = savedName,
                            ipAddress = normalizedConfig.ipAddress,
                            port = outcome.port,
                            username = normalizedConfig.username,
                            password = LocalSecretCipher.encryptLocal(resolvedPlainPass),
                            useHttps = outcome.useHttps,
                            lastConnectedTime = nowTs,
                            connectionKind = "WEB_PORTAL",
                            platformBaseUrl = outcome.url,
                            platformEndpointsJson = "",
                            isPlatformMode = true,
                            inventorySyncedAt = maxOf(existing?.inventorySyncedAt ?: 0L, nowTs)
                        )
                        val insertedWebRouterId = database.appDao().insertSavedRouter(webRouterEntity)
                        cloudSyncCoordinator?.pushSavedRouter(webRouterEntity.copy(id = insertedWebRouterId))
                    }
                    if (targetContext != null) {
                        val initialMeta = com.example.data.local.CachedPortalMeta(
                            host = normalizedConfig.ipAddress,
                            serverName = savedName,
                            baseUrl = outcome.url,
                            lastVisitedUrl = cachedPortalMeta?.lastVisitedUrl?.ifBlank { outcome.url } ?: outcome.url,
                            lastPageTitle = cachedPortalMeta?.lastPageTitle.orEmpty(),
                            targetPathUrl = resumeTargetPath,
                            username = normalizedConfig.username,
                            isAplusWifi = outcome.isAplusWifi,
                            isMikroTikWebFig = false,
                            archiveFilePath = cachedPortalMeta?.archiveFilePath,
                            lastSavedTime = cachedPortalMeta?.lastSavedTime ?: 0L,
                            recentActions = cachedPortalMeta?.recentActions.orEmpty()
                        )
                        com.example.data.local.WebPortalCacheManager.saveMeta(targetContext, initialMeta)
                        _latestCachedPortal.value = initialMeta
                    }
                    recordSystemEvent(
                        actionType = "تسجيل دخول منصة مخصصة",
                        targetType = "منصة مخصصة",
                        targetName = savedName,
                        description = outcome.description,
                        status = "SUCCESS"
                    )
                    _toastEvent.emit(outcome.description)
                    _connectionState.value = ConnectionState.WebPortal(
                        serverName = savedName,
                        url = outcome.url,
                        username = normalizedConfig.username,
                        password = normalizedConfig.password,
                        isAplusWifi = outcome.isAplusWifi,
                        isMikroTikWebFig = false,
                        subtitle = if (outcome.isAplusWifi) "منصة APlusWiFi المستقلة" else "منصة مخصصة مستقلة",
                        targetPathUrl = resumeTargetPath,
                        isOfflinePreview = false,
                        cachedArchivePath = cachedPortalMeta?.archiveFilePath,
                        lastSavedTime = cachedPortalMeta?.lastSavedTime ?: 0L
                    )
                }

                is com.example.data.network.MikrotikRepository.VerifyConnectOutcome.Failure -> {
                    val error = outcome.message
                    _fallbackWebPortalUrl.value = null
                    logApplicationError("CONNECT", error, "Host: ${normalizedConfig.ipAddress}")

                    if (!isStrictPlatformMode) {
                        val offlineSnapshot = if (targetContext != null && !normalizedConfig.isDemoMode) {
                            com.example.data.local.RouterCacheManager.loadSnapshot(targetContext, normalizedConfig.ipAddress, false)
                                ?: savedRouter?.takeIf { !it.isPlatformMode && it.ipAddress.isNotBlank() }?.let {
                                    com.example.data.local.RouterCacheManager.loadSnapshot(targetContext, it.ipAddress, false)
                                }
                        } else null

                        if (offlineSnapshot != null && !offlineSnapshot.isDemo) {
                            repository.restoreFromSnapshot(offlineSnapshot)
                            val offlineName = offlineSnapshot.routerName.ifBlank { normalizedConfig.name.ifBlank { offlineSnapshot.ipAddress } }
                            _connectionState.value = ConnectionState.Connected(
                                routerName = offlineName,
                                ipAddress = offlineSnapshot.ipAddress,
                                isDemo = false,
                                isSyncing = false,
                                isFromCache = true,
                                isOffline = true,
                                lastSyncTime = offlineSnapshot.timestamp,
                                offlineReason = error,
                                platformBridgeOrigin = null
                            )
                            recordSystemEvent(
                                actionType = "عمل متزامن أوفلاين",
                                targetType = "راوتر",
                                targetName = offlineName,
                                description = "تعذر الوصول المباشر، تم فتح آخر نسخة متزامنة تلقائياً ($error)",
                                status = "PENDING"
                            )
                            _toastEvent.emit("🟠 تعذر الاتصال المباشر — تم فتح النسخة المتزامنة من ($offlineName) وسيتم المزامنة تلقائياً عند العودة.")
                            startAutoRefresh()
                            return@launch
                        }
                    } else if (cachedPortalMeta != null) {
                        recordSystemEvent(
                            actionType = "تصفح أوفلاين",
                            targetType = "منصة مخصصة",
                            targetName = cachedPortalMeta.serverName.ifBlank { normalizedConfig.ipAddress },
                            description = "تعذر الاتصال المباشر بالمنصة، تم فتح آخر نسخة محفوظة: $error",
                            status = "PENDING"
                        )
                        _toastEvent.emit("🟠 تعذر الاتصال بالمنصة — تم فتح آخر نسخة محفوظة محلياً.")
                        _connectionState.value = ConnectionState.WebPortal(
                            serverName = cachedPortalMeta.serverName.ifBlank { normalizedConfig.ipAddress },
                            url = cachedPortalMeta.lastVisitedUrl.ifBlank { cachedPortalMeta.baseUrl },
                            username = normalizedConfig.username.ifBlank { cachedPortalMeta.username },
                            password = normalizedConfig.password,
                            isAplusWifi = cachedPortalMeta.isAplusWifi,
                            isMikroTikWebFig = false,
                            subtitle = "وضع الأوفلاين • نسخة محفوظة محلياً",
                            targetPathUrl = cachedPortalMeta.targetPathUrl,
                            isOfflinePreview = true,
                            cachedArchivePath = cachedPortalMeta.archiveFilePath,
                            lastSavedTime = cachedPortalMeta.lastSavedTime
                        )
                        return@launch
                    }

                    recordSystemEvent(
                        actionType = "محاولة اتصال",
                        targetType = if (isStrictPlatformMode) "منصة مخصصة" else "راوتر",
                        targetName = normalizedConfig.ipAddress,
                        description = "تعذر الاتصال المباشر: $error",
                        status = "FAILED"
                    )
                    _connectionState.value = ConnectionState.Error(error)
                }
            }
        }
    }

    fun disconnect() {
        val current = _connectionState.value
        val activeTarget = when (current) {
            is ConnectionState.Connected -> current.routerName.ifBlank { current.ipAddress }
            is ConnectionState.WebPortal -> current.serverName
            else -> ""
        }
        if (activeTarget.isNotBlank()) {
            recordSystemEvent(
                actionType = "فصل اتصال",
                targetType = if (current is ConnectionState.WebPortal) "لوحة الويب" else "راوتر",
                targetName = activeTarget,
                description = "تم الخروج من الجلسة الحالية وحفظ الحالة ($activeTarget)",
                status = "SUCCESS"
            )
        }
        connectJob?.cancel()
        connectJob = null
        consecutiveRefreshFailures = 0
        _fallbackWebPortalUrl.value = null
        _platformBridgeUiState.value = PlatformBridgeUiState.Idle
        stopAutoRefresh()
        repository.disconnect()
        _connectionState.value = ConnectionState.Disconnected
    }

    private fun activeRouterIpKey(): String {
        val conn = _connectionState.value as? ConnectionState.Connected
        return conn?.ipAddress?.ifBlank { _currentConfig.value.ipAddress }
            ?: _currentConfig.value.ipAddress
    }

    private fun isPlatformSessionMode(): Boolean {
        val conn = _connectionState.value as? ConnectionState.Connected ?: return false
        return conn.platformBridgeOrigin?.bridgeMethod == "SESSION_EXTRACTED"
    }

    private fun activeTaskTargetMode(): String {
        return if (isPlatformSessionMode()) RouterTaskEntity.MODE_PLATFORM else RouterTaskEntity.MODE_API
    }

    private suspend fun syncActiveSnapshotLocalAndCloud(forceCloudIfUnchanged: Boolean = false) {
        val conn = _connectionState.value as? ConnectionState.Connected ?: return
        if (conn.isDemo || conn.ipAddress.isBlank()) return
        val isPlatform = isPlatformSessionMode()
        val savedRouter = database.appDao().getSavedRouterByIpAndMode(conn.ipAddress, isPlatform)
        val snap = repository.getCurrentSnapshot(conn.ipAddress, conn.routerName.ifBlank { conn.ipAddress })
        persistSnapshotLocalAndCloud(
            ctx = appContext,
            snapshot = snap,
            connectionKind = savedRouter?.connectionKind ?: if (isPlatform) "SESSION_EXTRACTED" else "AUTO_MIKROTIK",
            platformBaseUrl = if (isPlatform) conn.platformBridgeOrigin?.baseUrl ?: savedRouter?.platformBaseUrl.orEmpty() else "",
            platformEndpointsJson = if (isPlatform) savedRouter?.platformEndpointsJson.orEmpty() else "",
            forceCloudPush = true,
            forceCloudIfUnchanged = forceCloudIfUnchanged,
            isPlatformMode = isPlatform
        )
    }

    private suspend fun executePlatformBridgeTaskNow(taskType: String, payloadJson: String): Result<Boolean> {
        val conn = _connectionState.value as? ConnectionState.Connected
            ?: return Result.failure(IllegalStateException("لا توجد جلسة نشطة"))
        val origin = conn.platformBridgeOrigin
        val routerIp = conn.ipAddress
        val savedRouter = if (routerIp.isNotBlank()) database.appDao().getSavedRouterByIpAndMode(routerIp, true) else null
        val baseUrl = origin?.baseUrl?.takeIf { it.isNotBlank() }
            ?: savedRouter?.platformBaseUrl?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("رابط المنصة غير متوفر"))
        val savedBridge = appContext?.let { com.example.data.local.WebPortalCacheManager.loadBridgeConfig(it, baseUrl) }
        val endpointsRaw = savedBridge?.endpointsJson?.ifBlank { null }
            ?: savedRouter?.platformEndpointsJson.orEmpty()
        val endpointMap = PlatformEndpointMap.fromJsonString(endpointsRaw)
        return PlatformBridgeEngine.executePlatformMutation(
            baseUrl = baseUrl,
            endpointMap = endpointMap,
            cookieHeader = savedBridge?.cookieHeader.orEmpty(),
            authTokensJson = savedBridge?.authTokensJson.orEmpty(),
            taskType = taskType,
            payloadJson = payloadJson
        )
    }

    private suspend fun refreshSessionExtractedPlatform(): Result<Boolean> {
        val conn = _connectionState.value as? ConnectionState.Connected
            ?: return Result.failure(IllegalStateException("غير متصل"))
        val origin = conn.platformBridgeOrigin
            ?: return Result.failure(IllegalStateException("لا توجد جلسة منصة"))
        val ctx = appContext ?: return Result.failure(IllegalStateException("سياق التطبيق غير متاح"))
        val savedRouter = if (conn.ipAddress.isNotBlank()) database.appDao().getSavedRouterByIpAndMode(conn.ipAddress, true) else null
        val baseUrl = origin.baseUrl.ifBlank { savedRouter?.platformBaseUrl.orEmpty() }
        if (baseUrl.isBlank()) {
            return Result.failure(IllegalStateException("عنوان المنصة غير متاح"))
        }
        if (!NetworkUtils.isNetworkOnline(ctx)) {
            return Result.failure(IllegalStateException("لا يوجد اتصال بالإنترنت"))
        }
        val savedBridge = com.example.data.local.WebPortalCacheManager.loadBridgeConfig(ctx, baseUrl)
        val endpointMap = PlatformEndpointMap.fromJsonString(
            savedBridge?.endpointsJson?.ifBlank { null } ?: savedRouter?.platformEndpointsJson.orEmpty()
        )
        val delta = PlatformBridgeEngine.pollPlatformDeltaSync(
            baseUrl = baseUrl,
            endpointMap = endpointMap,
            cookieHeader = savedBridge?.cookieHeader.orEmpty(),
            authTokensJson = savedBridge?.authTokensJson.orEmpty()
        ) ?: return Result.failure(IllegalStateException("تعذر سحب تحديثات المنصة (قد يلزم تجديد الجلسة من المتصفح)"))

        repository.mergePlatformDelta(
            cards = delta.cards,
            profiles = delta.profiles,
            activeUsers = delta.activeUsers,
            nodes = delta.nodes
        )
        if (delta.batches.isNotEmpty()) {
            delta.batches.forEach { batch ->
                database.appDao().insertBatch(batch)
                cloudSyncCoordinator?.pushBatchHistory(batch)
            }
        }
        if (delta.sessions.isNotEmpty()) {
            database.appDao().insertOrUpdateSessions(delta.sessions)
        }
        if (delta.nodes.isNotEmpty()) {
            database.appDao().insertOrUpdateNetworkNodes(
                delta.nodes.map { com.example.data.local.NetworkNodeEntity.fromNetworkNode(it, conn.ipAddress) }
            )
        }
        if (delta.cards.isNotEmpty()) {
            val existingCardsMap = database.appDao().getLocalCardsByRouterSync(conn.ipAddress).associateBy { it.name }
            val entities = delta.cards.mapNotNull { c ->
                val cleanName = c.name.trim()
                if (cleanName.isBlank()) return@mapNotNull null
                val prev = existingCardsMap[cleanName]
                com.example.data.local.LocalCardEntity.fromHotspotCard(
                    card = c.copy(name = cleanName),
                    existingCreatedTs = prev?.createdTimestamp,
                    source = "platform_crawler",
                    routerIp = conn.ipAddress
                )
            }
            entities.chunked(500).forEach { chunk ->
                database.appDao().insertOrUpdateLocalCards(chunk)
            }
        }
        syncActiveSnapshotLocalAndCloud()
        return Result.success(true)
    }

    @Volatile
    private var lastManualOrResumeRefreshMs: Long = 0L

    fun refreshData(
        forceLiveRefresh: Boolean = false,
        forceHistorySync: Boolean = false,
        notifyOnError: Boolean = false
    ) {
        val currentConn = _connectionState.value
        if (currentConn !is ConnectionState.Connected || currentConn.isSyncing) {
            return
        }
        val nowMs = System.currentTimeMillis()
        if (!notifyOnError && !forceHistorySync && (nowMs - lastManualOrResumeRefreshMs) < 1500L) {
            return
        }
        lastManualOrResumeRefreshMs = nowMs
        viewModelScope.launch {
            val res = repository.refreshData(
                forceLiveRefresh = forceLiveRefresh,
                forceHistorySync = forceHistorySync
            )
            val latestConn = _connectionState.value as? ConnectionState.Connected ?: return@launch
            if (res.isSuccess) {
                consecutiveRefreshFailures = 0
                _connectionState.value = latestConn.copy(
                    isOffline = false,
                    isFromCache = false,
                    offlineReason = "",
                    lastSyncTime = System.currentTimeMillis()
                )
                if (forceLiveRefresh) {
                    syncActiveSnapshotLocalAndCloud()
                }
                if (pendingTasksCount.value > 0) {
                    val qRes = taskQueueManager.processPendingTasks(repository)
                    if (qRes.processedCount > 0 && notifyOnError) {
                        _toastEvent.emit(qRes.message)
                    }
                }
                triggerImmediateSync()
            } else if (notifyOnError) {
                val err = res.exceptionOrNull()?.message ?: "تعذر التحديث من السيرفر"
                _toastEvent.emit("⚠️ $err")
            }
        }
    }

    fun retrySync() {
        viewModelScope.launch {
            val currentConn = _connectionState.value
            if (currentConn is ConnectionState.Connected) {
                _connectionState.value = currentConn.copy(isSyncing = true)
                _toastEvent.emit("جاري محاولة الاتصال ومزامنة البيانات...")
                val res = if (isPlatformSessionMode()) {
                    refreshSessionExtractedPlatform()
                } else {
                    repository.refreshData(forceHistorySync = true)
                }
                val latestConn = _connectionState.value as? ConnectionState.Connected ?: return@launch
                if (res.isSuccess) {
                    consecutiveRefreshFailures = 0
                    _connectionState.value = latestConn.copy(
                        isSyncing = false,
                        isOffline = false,
                        isFromCache = false,
                        offlineReason = "",
                        lastSyncTime = System.currentTimeMillis()
                    )
                    syncActiveSnapshotLocalAndCloud()
                    triggerImmediateSync()
                    _toastEvent.emit("✅ تمت المزامنة بنجاح وتحديث كافة البيانات!")
                    viewModelScope.launch {
                        val qResult = taskQueueManager.processPendingTasks(repository)
                        if (qResult.processedCount > 0) {
                            _toastEvent.emit(qResult.message)
                        }
                    }
                } else {
                    val err = res.exceptionOrNull()?.message ?: "السيرفر غير متاح حالياً"
                    logApplicationError("SYNC_RETRY", err, "IP: ${latestConn.ipAddress}")
                    _connectionState.value = latestConn.copy(
                        isSyncing = false,
                        isOffline = true,
                        offlineReason = err
                    )
                    _toastEvent.emit("⚠️ تعذر الوصول ($err) - البيانات المحفوظة متاحة محلياً وسحابياً.")
                }
            }
        }
    }

    private var pauseAutoRefreshUntil: Long = 0L
    private val activeMutationCount = java.util.concurrent.atomic.AtomicInteger(0)
    private val immediateSyncSignal = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    fun triggerImmediateSync() {
        immediateSyncSignal.tryEmit(Unit)
    }

    fun pauseAutoRefreshFor(durationMs: Long = 0L) {
        pauseAutoRefreshUntil = if (durationMs > 0L) System.currentTimeMillis() + durationMs else 0L
    }

    private suspend fun <T> executeRouterMutationWithImmediateSync(block: suspend () -> T): T {
        activeMutationCount.incrementAndGet()
        pauseAutoRefreshUntil = System.currentTimeMillis() + 10_000L
        return try {
            block()
        } finally {
            pauseAutoRefreshUntil = 0L
            activeMutationCount.decrementAndGet()
            pendingPostMutationFullSync = true
            triggerImmediateSync()
        }
    }

    private fun startAutoRefresh() {
        stopAutoRefresh()
        consecutiveRefreshFailures = 0

        refreshJob = viewModelScope.launch {
            while (isActive && _autoRefresh.value) {
                if (activeMutationCount.get() > 0 || System.currentTimeMillis() < pauseAutoRefreshUntil) {
                    withTimeoutOrNull(150L) { immediateSyncSignal.first() }
                    continue
                }

                val currentConn = _connectionState.value
                if (currentConn is ConnectionState.Connected) {
                    if (currentConn.isDemo) {
                        repository.refreshData(forceLiveRefresh = true)
                        withTimeoutOrNull(1500L) { immediateSyncSignal.first() }
                    } else if (currentConn.platformBridgeOrigin?.bridgeMethod == "SESSION_EXTRACTED") {
                        val res = refreshSessionExtractedPlatform()
                        val latestConn = _connectionState.value as? ConnectionState.Connected ?: continue
                        if (res.isSuccess) {
                            consecutiveRefreshFailures = 0
                            if (latestConn.isOffline) {
                                _connectionState.value = latestConn.copy(
                                    isOffline = false,
                                    isFromCache = false,
                                    offlineReason = "",
                                    lastSyncTime = System.currentTimeMillis()
                                )
                                _toastEvent.emit("✅ تم استعادة الاتصال بالمنصة وتحديث البيانات!")
                                taskQueueManager.processPendingTasks(repository)
                            } else {
                                _connectionState.value = latestConn.copy(
                                    isFromCache = false,
                                    lastSyncTime = System.currentTimeMillis()
                                )
                                if (pendingTasksCount.value > 0) {
                                    taskQueueManager.processPendingTasks(repository)
                                }
                            }
                            withTimeoutOrNull(6500L) { immediateSyncSignal.first() }
                        } else {
                            consecutiveRefreshFailures++
                            if (consecutiveRefreshFailures >= 2 && !latestConn.isOffline) {
                                _connectionState.value = latestConn.copy(
                                    isOffline = true,
                                    offlineReason = res.exceptionOrNull()?.message ?: "تعذر الاتصال بالمنصة"
                                )
                            }
                            val backoffMs = (2500L * consecutiveRefreshFailures).coerceAtMost(10_000L)
                            withTimeoutOrNull(backoffMs) { immediateSyncSignal.first() }
                        }
                    } else {
                        val forceFullThisTick = pendingPostMutationFullSync
                        if (forceFullThisTick) pendingPostMutationFullSync = false
                        val res = repository.refreshData(forceLiveRefresh = forceFullThisTick)
                        val latestConn = _connectionState.value as? ConnectionState.Connected ?: continue
                        if (res.isSuccess) {
                            consecutiveRefreshFailures = 0
                            val nowMs = System.currentTimeMillis()
                            if (latestConn.isOffline) {
                                _connectionState.value = latestConn.copy(
                                    isOffline = false,
                                    isFromCache = false,
                                    offlineReason = "",
                                    lastSyncTime = nowMs
                                )
                                _toastEvent.emit("✅ تم استعادة الاتصال بالراوتر وتحديث البيانات بنجاح!")
                                taskQueueManager.processPendingTasks(repository)
                                lastCloudSyncCheckTimeMs = nowMs
                                syncActiveSnapshotLocalAndCloud()
                            } else {
                                _connectionState.value = latestConn.copy(
                                    isFromCache = false,
                                    lastSyncTime = nowMs
                                )
                                if (pendingTasksCount.value > 0) {
                                    taskQueueManager.processPendingTasks(repository)
                                }
                                // Periodic local & cloud inventory check (uploads only if inventory signature changed)
                                if (lastCloudSyncCheckTimeMs == 0L || (nowMs - lastCloudSyncCheckTimeMs) >= 45_000L) {
                                    lastCloudSyncCheckTimeMs = nowMs
                                    syncActiveSnapshotLocalAndCloud(forceCloudIfUnchanged = false)
                                }
                            }
                            if (!_isHeartbeatScanning.value && (lastAutoHeartbeatRunMs == 0L || (nowMs - lastAutoHeartbeatRunMs) >= 30_000L)) {
                                lastAutoHeartbeatRunMs = nowMs
                                runHeartbeatCheck(appContext, silent = true)
                            }
                            val adaptiveDelayMs = if (repository.activeUsers.value.isNotEmpty() || pendingTasksCount.value > 0) {
                                4000L
                            } else {
                                7500L
                            }
                            withTimeoutOrNull(adaptiveDelayMs) { immediateSyncSignal.first() }
                        } else {
                            consecutiveRefreshFailures++
                            if (consecutiveRefreshFailures >= 4 && !latestConn.isOffline) {
                                val err = res.exceptionOrNull()?.message ?: "انقطاع مؤقت في الاتصال بالراوتر"
                                _connectionState.value = latestConn.copy(
                                    isOffline = true,
                                    offlineReason = err
                                )
                            }
                            val backoffMs = (2000L * consecutiveRefreshFailures).coerceAtMost(10_000L)
                            withTimeoutOrNull(backoffMs) { immediateSyncSignal.first() }
                        }
                    }
                } else {
                    withTimeoutOrNull(1000L) { immediateSyncSignal.first() }
                }
            }
        }
    }

    private fun stopAutoRefresh() {
        refreshJob?.cancel()
        refreshJob = null
    }

    fun kickUser(user: HotspotActiveUser) {
        if (!checkPermissionOrToast(WorkspacePermission.KICK_USERS, "لا تملك صلاحية فصل المتصلين")) return
        viewModelScope.launch {
            val routerIp = activeRouterIpKey()
            val mode = activeTaskTargetMode()
            repository.removeLocalActiveUser(user.id, user.user)
            val result = executeRouterMutationWithImmediateSync {
                if (isPlatformSessionMode()) {
                    val taskPayload = RouterTaskEntity.createKickUserTask(user.id, user.user, user.address, user.macAddress, routerIp, mode).payloadJson
                    executePlatformBridgeTaskNow(RouterTaskEntity.TYPE_KICK_USER, taskPayload)
                } else {
                    repository.kickUser(user)
                }
            }
            if (result.isSuccess) {
                syncActiveSnapshotLocalAndCloud()
                recordSystemEvent("طرد", "جلسة", user.user, "تم فصل وقطع اتصال المستخدم (${user.user}) بنجاح", "WARNING", "الآيبي: ${user.address}, الماك: ${user.macAddress}, وقت الاتصال: ${user.uptime}")
                _toastEvent.emit("تم قطع اتصال المستخدم: ${user.user}")
            } else {
                val errorMsg = result.exceptionOrNull()?.message.orEmpty()
                if (isPermanentRouterRejection(errorMsg)) {
                    recordSystemEvent("طرد", "جلسة", user.user, "رفض السيرفر قطع اتصال المستخدم: $errorMsg", "FAILED", errorMsg)
                    _toastEvent.emit("❌ $errorMsg")
                } else {
                    taskQueueManager.enqueueKickUser(user, routerIp, mode)
                    syncActiveSnapshotLocalAndCloud()
                    recordSystemEvent("طابور العمليات", "جلسة", user.user, "تم حفظ أمر قطع الاتصال محلياً وسيُنفذ عند عودة الشبكة.", "PENDING", errorMsg)
                    _toastEvent.emit("تم فصل الجلسة محلياً وإضافتها لطابور المزامنة")
                }
            }
        }
    }

    private fun isPermanentRouterRejection(errorMsg: String): Boolean {
        val lower = errorMsg.lowercase()
        return lower.contains("permission denied") ||
            lower.contains("not permitted") ||
            lower.contains("not allowed") ||
            lower.contains("no such command") ||
            lower.contains("syntax error") ||
            lower.contains("bad command") ||
            lower.contains("invalid value") ||
            lower.contains("صلاحيات الحساب") ||
            lower.contains("نقص الصلاحيات") ||
            lower.contains("لا يملك صلاحية") ||
            lower.contains("رفض راوتر ميكروتك")
    }

    fun deleteCard(cardId: String, cardName: String = "") {
        if (!checkPermissionOrToast(WorkspacePermission.MANAGE_CARDS, "لا تملك صلاحية حذف الكروت")) return
        viewModelScope.launch {
            val routerIp = activeRouterIpKey()
            val mode = activeTaskTargetMode()
            val existingCard = cards.value.find { it.id == cardId || (cardName.isNotBlank() && it.name == cardName) }
            val targetName = cardName.trim().ifBlank { existingCard?.name.orEmpty() }
            repository.deleteLocalCard(cardId, targetName)
            val result = executeRouterMutationWithImmediateSync {
                if (isPlatformSessionMode()) {
                    val payload = RouterTaskEntity.createDeleteTask(cardId, targetName, routerIp, mode).payloadJson
                    executePlatformBridgeTaskNow(RouterTaskEntity.TYPE_DELETE_CARD, payload)
                } else {
                    repository.deleteCard(cardId, targetName)
                }
            }
            if (result.isSuccess) {
                if (targetName.isNotBlank()) {
                    try { database.appDao().deleteLocalCardByNameAndRouter(targetName, routerIp) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                        Log.w("MainViewModel", "deleteLocalCardByNameAndRouter failed: ${e.message}")
                    }
                }
                syncActiveSnapshotLocalAndCloud()
                recordSystemEvent("حذف", "كرت", targetName.ifBlank { cardId }, "تم حذف الكرت (${targetName.ifBlank { cardId }}) والمزامنة بنجاح", "SUCCESS")
                _toastEvent.emit("تم حذف الكرت بنجاح")
            } else {
                val errorMsg = result.exceptionOrNull()?.message.orEmpty()
                if (isPermanentRouterRejection(errorMsg)) {
                    existingCard?.let { repository.restoreLocalCard(it) }
                    recordSystemEvent("حذف", "كرت", targetName.ifBlank { cardId }, "رفض السيرفر حذف الكرت: $errorMsg", "FAILED", errorMsg)
                    _toastEvent.emit("❌ رفض حذف الكرت: $errorMsg")
                } else {
                    taskQueueManager.enqueueDeleteCard(cardId, targetName, routerIp, mode)
                    if (targetName.isNotBlank()) {
                        try { database.appDao().deleteLocalCardByNameAndRouter(targetName, routerIp) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                            Log.w("MainViewModel", "deleteLocalCardByNameAndRouter queued cleanup failed: ${e.message}")
                        }
                    }
                    syncActiveSnapshotLocalAndCloud()
                    recordSystemEvent("طابور العمليات", "كرت", targetName.ifBlank { cardId }, "تم حفظ أمر حذف الكرت محلياً وسيتم تنفيذه تلقائياً عند استعادة الاتصال.", "PENDING", errorMsg)
                    _toastEvent.emit("تم حفظ الحذف محلياً وسيُنفذ تلقائياً عند عودة الاتصال (طابور المزامنة)")
                }
            }
        }
    }

    fun reactivateCard(card: HotspotCard) {
        if (!checkPermissionOrToast(WorkspacePermission.MANAGE_CARDS, "لا تملك صلاحية إعادة تفعيل الكروت")) return
        viewModelScope.launch {
            val routerIp = activeRouterIpKey()
            val mode = activeTaskTargetMode()
            val resetCard = card.copy(uptime = "0s", bytesIn = 0L, bytesOut = 0L, disabled = false)
            repository.updateLocalCard(resetCard)
            repository.upsertLocalCardPreservingTimestamp(resetCard)

            val result = executeRouterMutationWithImmediateSync {
                if (isPlatformSessionMode()) {
                    val payload = RouterTaskEntity.createReactivateTask(card, routerIp, mode).payloadJson
                    executePlatformBridgeTaskNow(RouterTaskEntity.TYPE_REACTIVATE_CARD, payload)
                } else {
                    repository.reactivateCard(card)
                }
            }
            if (result.isSuccess) {
                syncActiveSnapshotLocalAndCloud()
                recordSystemEvent("تعديل", "كرت", card.name, "تمت إعادة تفعيل وتصفير عدادات الكرت (${card.name}) والمزامنة", "SUCCESS")
                _toastEvent.emit("تمت إعادة تفعيل وتصفير عدادات الكرت (${card.name}) بنجاح!")
            } else {
                val errorMsg = result.exceptionOrNull()?.message.orEmpty()
                if (isPermanentRouterRejection(errorMsg)) {
                    repository.updateLocalCard(card)
                    repository.upsertLocalCardPreservingTimestamp(card)
                    recordSystemEvent("تعديل", "كرت", card.name, "رفض السيرفر إعادة تفعيل الكرت: $errorMsg", "FAILED", errorMsg)
                    _toastEvent.emit("❌ رفض إعادة التفعيل: $errorMsg")
                } else {
                    taskQueueManager.enqueueReactivateCard(card, routerIp, mode)
                    syncActiveSnapshotLocalAndCloud()
                    recordSystemEvent("طابور العمليات", "كرت", card.name, "تم حفظ إعادة التفعيل محلياً وسيتم تنفيذها تلقائياً عند الاتصال.", "PENDING", errorMsg)
                    _toastEvent.emit("تم حفظ إعادة التفعيل محلياً وسيتم تنفيذها فور الاتصال (طابور المزامنة)")
                }
            }
        }
    }

    fun updateCard(updatedCard: HotspotCard) {
        if (!checkPermissionOrToast(WorkspacePermission.MANAGE_CARDS, "لا تملك صلاحية تعديل الكروت")) return
        viewModelScope.launch {
            val routerIp = activeRouterIpKey()
            val mode = activeTaskTargetMode()
            val previousCard = cards.value.find { it.id == updatedCard.id || it.name == updatedCard.name }
            repository.updateLocalCard(updatedCard)
            repository.upsertLocalCardPreservingTimestamp(updatedCard)

            val result = executeRouterMutationWithImmediateSync {
                if (isPlatformSessionMode()) {
                    val payload = RouterTaskEntity.createEditTask(updatedCard, routerIp, mode).payloadJson
                    executePlatformBridgeTaskNow(RouterTaskEntity.TYPE_EDIT_CARD, payload)
                } else {
                    repository.updateCard(updatedCard)
                }
            }
            if (result.isSuccess) {
                syncActiveSnapshotLocalAndCloud()
                recordSystemEvent("تعديل", "كرت", updatedCard.name, "تم تحديث بيانات وإعدادات الكرت (${updatedCard.name}) والمزامنة", "SUCCESS", "الباقة: ${updatedCard.profile}, التعليق: ${updatedCard.comment}")
                _toastEvent.emit("تم تحديث بيانات الكرت (${updatedCard.name}) بنجاح")
            } else {
                val errorMsg = result.exceptionOrNull()?.message.orEmpty()
                if (isPermanentRouterRejection(errorMsg)) {
                    previousCard?.let {
                        repository.updateLocalCard(it)
                        repository.upsertLocalCardPreservingTimestamp(it)
                    }
                    recordSystemEvent("تعديل", "كرت", updatedCard.name, "رفض السيرفر تعديل الكرت: $errorMsg", "FAILED", errorMsg)
                    _toastEvent.emit("❌ رفض تعديل الكرت: $errorMsg")
                } else {
                    taskQueueManager.enqueueEditCard(updatedCard, routerIp, mode)
                    syncActiveSnapshotLocalAndCloud()
                    recordSystemEvent("طابور العمليات", "كرت", updatedCard.name, "تم حفظ تعديل الكرت محلياً وسيتم إرساله تلقائياً عند الاتصال.", "PENDING", errorMsg)
                    _toastEvent.emit("تم حفظ التعديل محلياً وسيتم مزامنته عند الاتصال (طابور المزامنة)")
                }
            }
        }
    }

    fun toggleCardDisabled(cardId: String, currentDisabled: Boolean) {
        if (!checkPermissionOrToast(WorkspacePermission.MANAGE_CARDS, "لا تملك صلاحية إيقاف أو تشغيل الكروت")) return
        viewModelScope.launch {
            val routerIp = activeRouterIpKey()
            val mode = activeTaskTargetMode()
            val targetDisabled = !currentDisabled
            val targetCard = cards.value.find { it.id == cardId }
            val targetName = targetCard?.name.orEmpty()

            if (targetCard != null) {
                val updated = targetCard.copy(disabled = targetDisabled)
                repository.updateLocalCard(updated)
                repository.upsertLocalCardPreservingTimestamp(updated)
            }

            val result = executeRouterMutationWithImmediateSync {
                if (isPlatformSessionMode()) {
                    val payload = RouterTaskEntity.createToggleTask(cardId, targetName, targetDisabled, routerIp, mode).payloadJson
                    executePlatformBridgeTaskNow(RouterTaskEntity.TYPE_TOGGLE_CARD, payload)
                } else {
                    repository.toggleCardDisabled(cardId, currentDisabled, targetName)
                }
            }
            if (result.isSuccess) {
                syncActiveSnapshotLocalAndCloud()
                val actionDesc = if (targetDisabled) "تم إيقاف وتعطيل الكرت (${targetName.ifBlank { cardId }})" else "تم تفعيل وتشغيل الكرت (${targetName.ifBlank { cardId }})"
                recordSystemEvent("تعديل", "كرت", targetName.ifBlank { cardId }, actionDesc, "SUCCESS")
                _toastEvent.emit(if (targetDisabled) "تم إيقاف الكرت" else "تم تفعيل الكرت")
            } else {
                val errorMsg = result.exceptionOrNull()?.message.orEmpty()
                if (isPermanentRouterRejection(errorMsg)) {
                    targetCard?.let {
                        repository.updateLocalCard(it)
                        repository.upsertLocalCardPreservingTimestamp(it)
                    }
                    recordSystemEvent("تعديل", "كرت", targetName.ifBlank { cardId }, "رفض تغيير حالة الكرت: $errorMsg", "FAILED", errorMsg)
                    _toastEvent.emit("❌ رفض تغيير الحالة: $errorMsg")
                } else {
                    taskQueueManager.enqueueToggleDisabled(cardId, targetName, targetDisabled, routerIp, mode)
                    syncActiveSnapshotLocalAndCloud()
                    recordSystemEvent("طابور العمليات", "كرت", targetName.ifBlank { cardId }, "تم حفظ تغيير الحالة محلياً وسيتم تنفيذها تلقائياً عند الاتصال.", "PENDING", errorMsg)
                    _toastEvent.emit(if (targetDisabled) "تم حفظ إيقاف الكرت محلياً (طابور المزامنة)" else "تم حفظ تفعيل الكرت محلياً (طابور المزامنة)")
                }
            }
        }
    }

    private var lastBatchTimestamp = 0L

    fun generateBatch(config: BatchGenerationConfig) {
        if (!checkPermissionOrToast(WorkspacePermission.GENERATE_BATCH, "لا تملك صلاحية توليد دفعات الكروت")) return
        viewModelScope.launch {
            val result = executeRouterMutationWithImmediateSync { repository.generateBatch(config, database.appDao()) }
            if (result.isSuccess) {
                val batchResult = result.getOrNull()
                val cards = batchResult?.successfulCards.orEmpty()
                val failedCards = batchResult?.failedCards.orEmpty()
                val failureReasons = batchResult?.failureReasons.orEmpty()

                val batchName = config.batchComment.ifBlank { "دفعة ${cards.size} كروت" }

                if (failedCards.isEmpty()) {
                    recordSystemEvent("إضافة", "دفعة كروت", batchName, "تم توليد وتفعيل جميع الكروت (${cards.size} كرت) للباقة (${config.profile}) في الراوتر", "SUCCESS", "عدد الكروت: ${cards.size}, الباقة: ${config.profile}, البادئة: ${config.prefix}")
                    _toastEvent.emit("تم توليد وتفعيل جميع الكروت (${cards.size} كرت) في الراوتر بنجاح!")
                } else {
                    val firstErr = failureReasons.firstOrNull() ?: "رفض الراوتر بعض الكروت"
                    recordSystemEvent("إضافة", "دفعة كروت جزئية", batchName, "تم توليد ${cards.size} من أصل ${batchResult?.totalRequested ?: config.count} كرت. فشل ${failedCards.size} كرت", "PARTIAL", "الناجح: ${cards.size}, الفاشل: ${failedCards.size}, السبب: $firstErr")
                    _toastEvent.emit("نجاح جزئي: تم توليد وتفعيل ${cards.size} من أصل ${batchResult?.totalRequested ?: config.count} كرت. فشل ${failedCards.size} كرت: $firstErr")
                }

                if (cards.isNotEmpty()) {
                    val jsonArr = JSONArray()
                    cards.forEach { jsonArr.put(it.name) }
                    val nowTs = System.currentTimeMillis()
                    val timestamp = if (nowTs <= lastBatchTimestamp) lastBatchTimestamp + 1 else nowTs
                    lastBatchTimestamp = timestamp
                    val batchId = "batch_$timestamp"
                    val batchEntity = BatchHistoryEntity(
                        batchId = batchId,
                        name = batchName,
                        profileName = config.profile,
                        cardCount = cards.size,
                        price = config.price,
                        createdAt = timestamp,
                        cardsJson = jsonArr.toString(),
                        routerIp = activeRouterIpKey()
                    )
                    database.appDao().insertBatch(batchEntity)
                    cloudSyncCoordinator?.pushBatchHistory(batchEntity)

                    if (config.posAgentId > 0 && config.posAgentName.isNotBlank()) {
                        val priceNum = parseBatchPriceValue(config.price).takeIf { it > 0.0 } ?: 0.0
                        val assignments = cards.map { card ->
                            val assignAt = System.currentTimeMillis()
                            PosCardAssignmentEntity(
                                agentId = config.posAgentId,
                                agentName = config.posAgentName,
                                cardName = card.name,
                                batchId = batchId,
                                profileName = config.profile,
                                priceAmount = priceNum,
                                discountPercent = config.discountPercent,
                                assignedAt = assignAt,
                                isSold = false
                            )
                        }
                        database.appDao().insertCardAssignments(assignments)
                        cloudSyncCoordinator?.pushPosAssignments(assignments)
                        _toastEvent.emit("تم تخصيص وتسليم ${cards.size} كرت لنقطة (${config.posAgentName}) بنجاح!")
                    }

                    syncActiveSnapshotLocalAndCloud()
                    _printableCards.value = cards
                    _selectedPrintableBatchKey.value = batchId

                    if (_cardFilter.value != CardFilter.ALL &&
                        _cardFilter.value != CardFilter.BATCHES &&
                        _cardFilter.value != CardFilter.UNUSED
                    ) {
                        _cardFilter.value = CardFilter.BATCHES
                    }
                }
            } else {
                recordSystemEvent("إضافة", "دفعة كروت", config.batchComment.ifBlank { "دفعة كروت" }, "فشل توليد دفعة كروت في الراوتر", "FAILED", result.exceptionOrNull()?.message ?: "")
                _toastEvent.emit("فشل توليد الكروت: ${result.exceptionOrNull()?.message}")
            }
        }
    }

    fun addSingleCard(card: HotspotCard, posAgentId: Long = 0L, posAgentName: String = "", discountPercent: Double = 0.0) {
        if (!checkPermissionOrToast(WorkspacePermission.SELL_CARDS, "لا تملك صلاحية إضافة أو تفعيل الكروت")) return
        viewModelScope.launch {
            val routerIp = activeRouterIpKey()
            val mode = activeTaskTargetMode()
            _toastEvent.emit("جاري إنشاء وتفعيل الكرت ومزامنته...")
            val result = executeRouterMutationWithImmediateSync {
                if (isPlatformSessionMode()) {
                    val payload = RouterTaskEntity.createAddCardTask(card, routerIp, mode).payloadJson
                    executePlatformBridgeTaskNow(RouterTaskEntity.TYPE_CREATE_CARD, payload)
                } else {
                    repository.addSingleCard(card)
                }
            }
            if (result.isSuccess) {
                repository.restoreLocalCard(card)
                repository.upsertLocalCardPreservingTimestamp(card)
                syncActiveSnapshotLocalAndCloud()
                recordSystemEvent(
                    "إضافة وتفعيل",
                    "كرت",
                    card.name,
                    "تم إنشاء المستخدم وربط الباقة (${card.profile}) وتفعيل الكرت بنجاح",
                    "SUCCESS",
                    "الباقة: ${card.profile}, كلمة المرور: ${card.password}, النظام: ${card.systemLabelAr}"
                )
                if (posAgentId > 0L && posAgentName.isNotBlank()) {
                    val priceNum = parseBatchPriceValue(card.price).takeIf { it > 0.0 } ?: 0.0
                    val assignment = PosCardAssignmentEntity(
                        agentId = posAgentId,
                        agentName = posAgentName,
                        cardName = card.name,
                        batchId = "single_${System.currentTimeMillis()}",
                        profileName = card.profile,
                        priceAmount = priceNum,
                        discountPercent = discountPercent,
                        assignedAt = System.currentTimeMillis(),
                        isSold = false
                    )
                    database.appDao().insertCardAssignments(listOf(assignment))
                    cloudSyncCoordinator?.pushPosAssignments(listOf(assignment))
                    _toastEvent.emit("✅ تم إنشاء وتفعيل الكرت (${card.name}) وتخصيصه لنقطة ($posAgentName) بنجاح!")
                } else {
                    _toastEvent.emit("✅ تم إنشاء الكرت (${card.name}) وربط باقة (${card.profile}) وتفعيله بنجاح!")
                }
            } else {
                val err = result.exceptionOrNull()?.message.orEmpty()
                val shouldQueueOffline = !isPermanentRouterRejection(err) &&
                    !err.contains("already exists", ignoreCase = true) &&
                    !err.contains("الباقة المحددة", ignoreCase = true)
                if (shouldQueueOffline) {
                    repository.restoreLocalCard(card)
                    repository.upsertLocalCardPreservingTimestamp(card)
                    taskQueueManager.enqueueAddCard(card, routerIp, mode)
                    syncActiveSnapshotLocalAndCloud()
                    recordSystemEvent("طابور العمليات", "كرت", card.name, "تم حفظ إضافة الكرت محلياً وسيتم تنفيذه ومزامنته فور استعادة الاتصال.", "PENDING", err)
                    _toastEvent.emit("تم حفظ الكرت (${card.name}) محلياً وإضافته لطابور المزامنة التلقائية")
                } else {
                    val friendlyMessage = when {
                        err.contains("already exists", ignoreCase = true) ->
                            "⚠️ الكرت (${card.name}) موجود مسبقاً في السيرفر."
                        else -> "❌ فشل إضافة الكرت: $err"
                    }
                    recordSystemEvent("إضافة", "كرت", card.name, friendlyMessage, "FAILED", err)
                    _toastEvent.emit(friendlyMessage)
                }
            }
        }
    }

    // ==========================================
    // POS Agent Operations
    // ==========================================
    fun addPosAgent(agent: PosAgentEntity) {
        if (!checkPermissionOrToast(WorkspacePermission.MANAGE_POS, "لا تملك صلاحية إدارة الموزعين")) return
        viewModelScope.launch {
            val insertedId = database.appDao().insertPosAgent(agent)
            cloudSyncCoordinator?.pushPosAgent(agent.copy(id = insertedId))
            recordSystemEvent("إضافة", "نقطة بيع", agent.name, "تمت إضافة نقطة البيع (${agent.name}) بخصم ${agent.discountPercent}%")
            _toastEvent.emit("تمت إضافة نقطة البيع (${agent.name}) بنجاح")
        }
    }

    fun updatePosAgent(agent: PosAgentEntity) {
        if (!checkPermissionOrToast(WorkspacePermission.MANAGE_POS, "لا تملك صلاحية تعديل الموزعين")) return
        viewModelScope.launch {
            val updatedId = database.appDao().insertPosAgent(agent)
            cloudSyncCoordinator?.pushPosAgent(agent.copy(id = if (agent.id > 0L) agent.id else updatedId))
            recordSystemEvent("تعديل", "نقطة بيع", agent.name, "تم تحديث بيانات نقطة البيع (${agent.name})")
            _toastEvent.emit("تم حفظ وتحديث بيانات نقطة البيع (${agent.name})")
        }
    }

    fun deletePosAgent(agentId: Long) {
        if (!checkPermissionOrToast(WorkspacePermission.MANAGE_POS, "لا تملك صلاحية حذف الموزعين")) return
        viewModelScope.launch {
            val agentName = posAgents.value.firstOrNull { it.id == agentId }?.name ?: "#$agentId"
            database.appDao().deletePosAgent(agentId)
            database.appDao().deleteAssignmentsByAgent(agentId)
            cloudSyncCoordinator?.deletePosAgent(agentId)
            recordSystemEvent("حذف", "نقطة بيع", agentName, "تم حذف نقطة البيع ($agentName) وسجلاتها", "WARNING")
            _toastEvent.emit("تم حذف نقطة البيع وسجلاتها")
        }
    }

    fun recordPosPayment(agentId: Long, agentName: String, amount: Double, note: String) {
        if (!checkPermissionOrToast(WorkspacePermission.MANAGE_POS, "لا تملك صلاحية تسجيل سندات القبض")) return
        viewModelScope.launch {
            val timestamp = System.currentTimeMillis()
            val payment = PosPaymentEntity(
                agentId = agentId,
                agentName = agentName,
                amount = amount,
                paymentDate = timestamp,
                paymentNote = note.ifBlank { "دفعة نقدية / سداد" }
            )
            val insertedId = database.appDao().insertPosPayment(payment)
            cloudSyncCoordinator?.pushPosPayment(payment.copy(id = insertedId))
            recordSystemEvent("سند قبض", "نقطة بيع", agentName, "تم تسجيل دفعة مالية بمبلغ ${amount.toInt()} ر.ي من ($agentName)", "SUCCESS", payment.paymentNote)
            _toastEvent.emit("تم تسجيل سند قبض بمبلغ ${amount.toInt()} ر.ي بنجاح")
        }
    }

    fun deletePosPayment(paymentId: Long) {
        if (!checkPermissionOrToast(WorkspacePermission.MANAGE_POS, "لا تملك صلاحية حذف السندات")) return
        viewModelScope.launch {
            database.appDao().deletePosPayment(paymentId)
            cloudSyncCoordinator?.deletePosPayment(paymentId)
            recordSystemEvent("حذف", "سند قبض", "#$paymentId", "تم حذف السند المالي رقم #$paymentId", "WARNING")
            _toastEvent.emit("تم حذف السند المالي")
        }
    }

    fun assignCardsToAgent(
        agentId: Long,
        agentName: String,
        cardsToAssign: List<HotspotCard>,
        discountPercent: Double,
        batchId: String = ""
    ) {
        if (!checkPermissionOrToast(WorkspacePermission.MANAGE_POS, "لا تملك صلاحية تخصيص الكروت للموزعين")) return
        viewModelScope.launch {
            val assignments = cardsToAssign.map { card ->
                val priceNum = parseBatchPriceValue(card.price).takeIf { it > 0.0 } ?: 0.0
                PosCardAssignmentEntity(
                    agentId = agentId,
                    agentName = agentName,
                    cardName = card.name,
                    batchId = batchId,
                    profileName = card.profile,
                    priceAmount = priceNum,
                    discountPercent = discountPercent,
                    assignedAt = System.currentTimeMillis(),
                    isSold = card.isActive || card.isExpired || (card.uptime.isNotBlank() && card.uptime != "0s")
                )
            }
            database.appDao().insertCardAssignments(assignments)
            cloudSyncCoordinator?.pushPosAssignments(assignments)
            recordSystemEvent("تخصيص كروت", "نقطة بيع", agentName, "تم تسليم وتخصيص ${cardsToAssign.size} كرت لنقطة ($agentName)")
            _toastEvent.emit("تم تسليم وتخصيص ${cardsToAssign.size} كرت لنقطة ($agentName)")
        }
    }

    fun createProfile(profile: HotspotProfile) {
        if (!checkPermissionOrToast(WorkspacePermission.MANAGE_PROFILES, "لا تملك صلاحية إنشاء باقات")) return
        viewModelScope.launch {
            val routerIp = activeRouterIpKey()
            val mode = activeTaskTargetMode()
            val res = executeRouterMutationWithImmediateSync {
                if (isPlatformSessionMode()) {
                    val payload = RouterTaskEntity.createAddProfileTask(
                        profile.name, profile.sharedUsers, profile.rateLimit,
                        profile.sessionTimeout, profile.keepaliveTimeout, profile.price, profile.source,
                        routerIp, mode
                    ).payloadJson
                    executePlatformBridgeTaskNow(RouterTaskEntity.TYPE_ADD_PROFILE, payload)
                } else {
                    repository.createProfile(profile)
                }
            }
            if (res.isSuccess) {
                repository.updateLocalProfile(profile)
                syncActiveSnapshotLocalAndCloud()
                recordSystemEvent("إضافة", "باقة", profile.name, "تم إنشاء باقة جديدة (${profile.name}) والمزامنة بنجاح", "SUCCESS", "السرعة: ${profile.rateLimit}, الجلسة: ${profile.sessionTimeout}, الأجهزة: ${profile.sharedUsers}, السعر: ${profile.price}")
                _toastEvent.emit("تم إنشاء باقة: ${profile.name} ومزامنتها بنجاح")
            } else {
                val err = res.exceptionOrNull()?.message.orEmpty()
                if (isPermanentRouterRejection(err)) {
                    recordSystemEvent("إضافة", "باقة", profile.name, "رفض إنشاء باقة (${profile.name})", "FAILED", err)
                    _toastEvent.emit(err.ifBlank { "فشل إنشاء الباقة" })
                } else {
                    repository.updateLocalProfile(profile)
                    taskQueueManager.enqueueAddProfile(profile, routerIp, mode)
                    syncActiveSnapshotLocalAndCloud()
                    recordSystemEvent("طابور العمليات", "باقة", profile.name, "تم حفظ الباقة محلياً وستتم مزامنتها فور الاتصال.", "PENDING", err)
                    _toastEvent.emit("تم حفظ باقة (${profile.name}) محلياً وإضافتها لطابور المزامنة")
                }
            }
        }
    }

    fun updateProfile(profile: HotspotProfile) {
        if (!checkPermissionOrToast(WorkspacePermission.MANAGE_PROFILES, "لا تملك صلاحية تعديل الباقات")) return
        viewModelScope.launch {
            val routerIp = activeRouterIpKey()
            val mode = activeTaskTargetMode()
            val previousProfile = profiles.value.firstOrNull { it.id == profile.id || it.name.equals(profile.name, ignoreCase = true) }
            repository.updateLocalProfile(profile)
            val res = executeRouterMutationWithImmediateSync {
                if (isPlatformSessionMode()) {
                    val payload = RouterTaskEntity.createUpdateProfileTask(
                        profile.id, profile.name, profile.sharedUsers, profile.rateLimit,
                        profile.sessionTimeout, profile.keepaliveTimeout, profile.source,
                        routerIp, mode
                    ).payloadJson
                    executePlatformBridgeTaskNow(RouterTaskEntity.TYPE_UPDATE_PROFILE, payload)
                } else {
                    repository.updateProfile(profile)
                }
            }
            if (res.isSuccess) {
                syncActiveSnapshotLocalAndCloud()
                recordSystemEvent("تعديل", "باقة", profile.name, "تم تحديث إعدادات باقة (${profile.name}) والمزامنة بنجاح", "SUCCESS", "السرعة: ${profile.rateLimit}, الجلسة: ${profile.sessionTimeout}, الأجهزة: ${profile.sharedUsers}, السعر: ${profile.price}")
                _toastEvent.emit("تم حفظ وتحديث باقة: ${profile.name} بنجاح")
            } else {
                val err = res.exceptionOrNull()?.message.orEmpty()
                if (isPermanentRouterRejection(err)) {
                    previousProfile?.let { repository.updateLocalProfile(it) }
                    recordSystemEvent("تعديل", "باقة", profile.name, "رفض تحديث باقة (${profile.name})", "FAILED", err)
                    _toastEvent.emit(err.ifBlank { "فشل تحديث الباقة" })
                } else {
                    taskQueueManager.enqueueUpdateProfile(profile, routerIp, mode)
                    syncActiveSnapshotLocalAndCloud()
                    recordSystemEvent("طابور العمليات", "باقة", profile.name, "تم حفظ تعديل الباقة محلياً وسيتم إرساله عند الاتصال.", "PENDING", err)
                    _toastEvent.emit("تم حفظ تعديل باقة (${profile.name}) محلياً (طابور المزامنة)")
                }
            }
        }
    }

    fun deleteProfile(profile: HotspotProfile) {
        if (!checkPermissionOrToast(WorkspacePermission.MANAGE_PROFILES, "لا تملك صلاحية حذف الباقات")) return
        viewModelScope.launch {
            val routerIp = activeRouterIpKey()
            val mode = activeTaskTargetMode()
            repository.removeLocalProfile(profile)
            val res = executeRouterMutationWithImmediateSync {
                if (isPlatformSessionMode()) {
                    val payload = RouterTaskEntity.createDeleteProfileTask(profile.id, profile.name, profile.source, routerIp, mode).payloadJson
                    executePlatformBridgeTaskNow(RouterTaskEntity.TYPE_DELETE_PROFILE, payload)
                } else {
                    repository.deleteProfile(profile)
                }
            }
            if (res.isSuccess) {
                syncActiveSnapshotLocalAndCloud()
                recordSystemEvent("حذف", "باقة", profile.name, "تم حذف باقة (${profile.name}) والمزامنة بنجاح", "SUCCESS")
                _toastEvent.emit("تم حذف باقة: ${profile.name} بنجاح")
            } else {
                val err = res.exceptionOrNull()?.message.orEmpty()
                if (isPermanentRouterRejection(err)) {
                    repository.updateLocalProfile(profile)
                    recordSystemEvent("حذف", "باقة", profile.name, "رفض حذف باقة (${profile.name})", "FAILED", err)
                    _toastEvent.emit(err.ifBlank { "فشل حذف الباقة" })
                } else {
                    taskQueueManager.enqueueDeleteProfile(profile, routerIp, mode)
                    syncActiveSnapshotLocalAndCloud()
                    recordSystemEvent("طابور العمليات", "باقة", profile.name, "تم حفظ حذف الباقة محلياً وسيُنفذ عند الاتصال.", "PENDING", err)
                    _toastEvent.emit("تم حفظ حذف باقة (${profile.name}) في طابور المزامنة")
                }
            }
        }
    }

    fun syncProfileBetweenSystems(profile: HotspotProfile, targetSystem: String) {
        viewModelScope.launch {
            val res = executeRouterMutationWithImmediateSync { repository.syncProfileBetweenSystems(profile, targetSystem) }
            if (res.isSuccess) {
                syncActiveSnapshotLocalAndCloud()
                val targetLabel = if (targetSystem == "hotspot") "الهوتسبوت (Hotspot)" else "اليوزرمانجر (User Manager)"
                recordSystemEvent("مزامنة", "باقة", profile.name, "تمت مزامنة الباقة (${profile.name}) مع $targetLabel بنجاح", "SUCCESS")
                _toastEvent.emit("تمت مزامنة وتثبيت باقة (${profile.name}) مع $targetLabel بنجاح!")
            } else {
                val errorMsg = res.exceptionOrNull()?.message ?: "فشلت المزامنة"
                recordSystemEvent("مزامنة", "باقة", profile.name, "فشلت مزامنة الباقة (${profile.name})", "FAILED", errorMsg)
                _toastEvent.emit("فشلت المزامنة: $errorMsg")
            }
        }
    }

    fun verifyAndActivateCard(card: HotspotCard) {
        if (!checkPermissionOrToast(WorkspacePermission.SELL_CARDS, "لا تملك صلاحية بيع وتفعيل الكروت")) return
        viewModelScope.launch {
            val ws = workspaceScope.value
            val matchingQuota = if (ws.isSubUser) {
                ownQuotaCards.value.firstOrNull { it.cardName.equals(card.name, ignoreCase = true) }
                    ?: database.appDao().getWorkspaceQuotaCardByName(ws.memberUid, card.name.trim())
            } else null

            val cardPrice = when {
                matchingQuota != null && matchingQuota.priceAmount > 0.0 -> matchingQuota.priceAmount
                parseBatchPriceValue(card.price) > 0.0 -> parseBatchPriceValue(card.price)
                else -> packagePricings.value.firstOrNull { it.profileName.equals(card.profile, ignoreCase = true) }?.salePrice ?: 0.0
            }

            if (ws.isSubUser) {
                if (matchingQuota?.sold == true) {
                    _toastEvent.emit("⚠️ تم بيع هذا الكرت (${card.name}) مسبقاً من حصتك")
                    return@launch
                }
                if (!ws.canChargeAmount(cardPrice)) {
                    _toastEvent.emit("🔒 وصلت للحد الأقصى لصندوقك (${ws.creditLimit.toInt()}) — أرسل طلب توريد نقدي لصاحب الشبكة")
                    return@launch
                }
                val isOnline = appContext == null || NetworkUtils.isNetworkOnline(appContext)
                val conn = _connectionState.value
                val isOfflineMode = !isOnline || (conn is ConnectionState.Connected && conn.isOffline)
                if (isOfflineMode && matchingQuota == null && ownQuotaCards.value.isNotEmpty()) {
                    _toastEvent.emit("⚠️ البيع بدون إنترنت مسموح فقط من حصتك المسندة في «صندوقي»")
                    return@launch
                }
            }

            val routerIp = activeRouterIpKey()
            val mode = activeTaskTargetMode()
            val activated = card.copy(disabled = false)
            repository.updateLocalCard(activated)
            repository.upsertLocalCardPreservingTimestamp(activated)

            val res = executeRouterMutationWithImmediateSync {
                if (isPlatformSessionMode()) {
                    val payload = RouterTaskEntity.createVerifyActivateTask(card, routerIp, mode).payloadJson
                    executePlatformBridgeTaskNow(RouterTaskEntity.TYPE_VERIFY_ACTIVATE_CARD, payload)
                } else {
                    repository.verifyAndActivateCard(card)
                }
            }
            if (ws.isSubUser) {
                workspaceCoordinator?.recordSubUserCardSale(
                    card = activated,
                    salePrice = cardPrice,
                    isOfflineQueued = res.isFailure
                )
            }
            if (res.isSuccess) {
                syncActiveSnapshotLocalAndCloud()
                recordSystemEvent("تفعيل", "كرت", card.name, "تم التحقق وتفعيل الكرت (${card.name}) بنجاح", "SUCCESS")
                _toastEvent.emit("تم التحقق وتفعيل الكرت (${card.name}) بنجاح! جاهز لتسجيل الدخول.")
            } else {
                val errorMsg = res.exceptionOrNull()?.message ?: "فشل التحقق والتفعيل"
                taskQueueManager.enqueueVerifyAndActivateCard(card, routerIp, mode)
                syncActiveSnapshotLocalAndCloud()
                recordSystemEvent("طابور العمليات", "كرت", card.name, "تم تفعيل الكرت محلياً وسيتم المزامنة تلقائياً عند الاتصال.", "PENDING", errorMsg)
                _toastEvent.emit("تم تفعيل الكرت محلياً وسيتم تنفيذه فور الاتصال (طابور المزامنة)")
            }
        }
    }

    fun rebootRouter() {
        if (!checkPermissionOrToast(WorkspacePermission.EDIT_ROUTER, "لا تملك صلاحية إعادة تشغيل الراوتر")) return
        viewModelScope.launch {
            _toastEvent.emit("جاري إرسال أمر إعادة تشغيل الراوتر...")
            val result = repository.rebootRouter()
            if (result.isSuccess) {
                recordSystemEvent("إعادة تشغيل", "راوتر", "RouterOS", "تم إرسال أمر إعادة تشغيل راوتر ميكروتك بنجاح", "WARNING")
                _toastEvent.emit("تمت إعادة تشغيل الراوتر!")
                disconnect()
            } else {
                recordSystemEvent("إعادة تشغيل", "راوتر", "RouterOS", "فشل أمر إعادة تشغيل الراوتر", "FAILED", result.exceptionOrNull()?.message ?: "")
                _toastEvent.emit("فشل أمر إعادة التشغيل")
            }
        }
    }

    fun setPrintableCards(cardsToPrint: List<HotspotCard>, batchKey: String? = null) {
        if (!checkPermissionOrToast(WorkspacePermission.PRINT_CARDS, "لا تملك صلاحية طباعة ومشاركة الكروت")) return
        _printableCards.value = cardsToPrint
        _selectedPrintableBatchKey.value = batchKey
        refreshSavedStockSerialForActiveRouter()
    }

    fun activatePrintableCardsOnRouter(
        targetCards: List<HotspotCard> = _printableCards.value,
        onComplete: ((StockActivationResult) -> Unit)? = null
    ) {
        if (targetCards.isEmpty()) return
        viewModelScope.launch {
            val pendingCount = targetCards.count { it.disabled }
            if (pendingCount == 0) {
                val maxSerial = targetCards.mapNotNull { VoucherSerialEngine.extractCardSerial(it) }.maxOrNull()
                recordSavedStockSerial(maxSerial)
                onComplete?.invoke(
                    StockActivationResult(
                        totalRequested = targetCards.size,
                        activatedCards = emptyList(),
                        alreadyActiveCards = targetCards,
                        highestActivatedSerial = maxSerial
                    )
                )
                return@launch
            }

            _stockActivationState.value = StockActivationUiState.Activating(0, pendingCount, targetCards.first { it.disabled }.name)
            val result = executeRouterMutationWithImmediateSync {
                val batchRes = repository.batchActivateCards(targetCards) { done, total, currentName ->
                    _stockActivationState.value = StockActivationUiState.Activating(done, total, currentName)
                }
                if (batchRes.activatedCards.isNotEmpty() || batchRes.isCompleteSuccess) {
                    Result.success(batchRes)
                } else {
                    Result.failure(Exception(batchRes.errorMessages.firstOrNull() ?: "تعذر تفعيل الكروت المحددة على الراوتر"))
                }
            }

            val activationResult = result.getOrNull() ?: StockActivationResult(
                totalRequested = targetCards.size,
                activatedCards = emptyList(),
                failedCards = targetCards.filter { it.disabled },
                errorMessages = listOf(result.exceptionOrNull()?.message ?: "تعذر تفعيل الكروت على الراوتر")
            )

            if (activationResult.activatedCards.isNotEmpty()) {
                val activatedByName = activationResult.activatedCards.associateBy { it.name }
                val activatedById = activationResult.activatedCards.associateBy { it.id }
                _printableCards.value = _printableCards.value.map { existing ->
                    activatedById[existing.id] ?: activatedByName[existing.name] ?: existing
                }
            }
            recordSavedStockSerial(activationResult.highestActivatedSerial)

            if (activationResult.isCompleteSuccess) {
                _stockActivationState.value = StockActivationUiState.Idle
                val enabledCount = activationResult.activatedCards.size
                recordSystemEvent(
                    actionType = "تفعيل مخزون",
                    targetType = "دفعة تسلسلية",
                    targetName = "${targetCards.size} كرت",
                    description = "تم تفعيل $enabledCount كرت من المخزون بنجاح بالتسلسل للطباعة",
                    status = "SUCCESS"
                )
                repository.logAdminAction(
                    "النظام",
                    "تفعيل كروت المخزون",
                    "تفعيل $enabledCount كرت بالتسلسل للطباعة"
                )
                _toastEvent.emit("تم تفعيل $enabledCount كرت على الراوتر بنجاح وهي جاهزة للطباعة")
            } else {
                val errMsg = activationResult.errorMessages.firstOrNull() ?: "تعذر تفعيل بعض الكروت على الراوتر"
                _stockActivationState.value = StockActivationUiState.Error(
                    message = errMsg,
                    partialSuccessCount = activationResult.activatedCards.size
                )
                recordSystemEvent(
                    actionType = "تفعيل مخزون",
                    targetType = "دفعة تسلسلية",
                    targetName = "${targetCards.size} كرت",
                    description = "تم تفعيل ${activationResult.activatedCards.size} وفشل ${activationResult.failedCards.size} كرت",
                    status = "FAILED",
                    details = errMsg
                )
                _toastEvent.emit("تنبيه: تفعّل ${activationResult.activatedCards.size} كرت وتعذر تفعيل ${activationResult.failedCards.size}")
            }

            onComplete?.invoke(activationResult)
        }
    }

    fun markBatchAsPrinted(batchKey: String) {
        if (batchKey.isBlank()) return
        val updated = _printedBatchKeys.value + batchKey
        _printedBatchKeys.value = updated
        try {
            printedBatchesPrefs?.edit()?.putStringSet("printed_keys", updated)?.apply()
        } catch (e: Exception) {
            Log.w("MainViewModel", "markBatchAsPrinted prefs save failed: ${e.message}")
        }
    }

    fun markCurrentBatchAsPrinted() {
        val currentKey = _selectedPrintableBatchKey.value
        if (!currentKey.isNullOrBlank()) {
            markBatchAsPrinted(currentKey)
        }
        val maxSerial = _printableCards.value
            .mapNotNull { VoucherSerialEngine.extractCardSerial(it) }
            .maxOrNull()
        recordSavedStockSerial(maxSerial)
    }

    fun deleteSavedRouter(id: Long) {
        if (!checkPermissionOrToast(WorkspacePermission.EDIT_ROUTER, "لا تملك صلاحية حذف الراوترات المحفوظة")) return
        viewModelScope.launch {
            val targetRouter = savedRouters.value.firstOrNull { it.id == id }
            val targetName = targetRouter?.name ?: "#$id"
            database.appDao().deleteSavedRouter(id)
            if (targetRouter != null) {
                cloudSyncCoordinator?.deleteSavedRouter(targetRouter)
            }
            recordSystemEvent("حذف", "سيرفر محفوظ", targetName, "تم حذف السيرفر ($targetName) من قائمة المحفوظات", "WARNING")
            _toastEvent.emit("تم حذف الراوتر من المحفوظات")
        }
    }

    fun updateNodeSearch(query: String) {
        _nodeSearchQuery.value = query
    }

    fun addNetworkNode(node: com.example.data.model.NetworkNode) {
        if (!checkPermissionOrToast(WorkspacePermission.VIEW_NODES, "لا تملك صلاحية إدارة الأبراج والعقد")) return
        viewModelScope.launch {
            repository.addNetworkNode(node)
            recordSystemEvent("إضافة", "نقطة شبكة", node.name, "تمت إضافة نقطة/برج (${node.name} - ${node.ipAddress})")
            _toastEvent.emit("تمت إضافة نقطة الشبكة (${node.name}) بنجاح!")
        }
    }

    fun updateNetworkNode(node: com.example.data.model.NetworkNode) {
        if (!checkPermissionOrToast(WorkspacePermission.VIEW_NODES, "لا تملك صلاحية تعديل الأبراج والعقد")) return
        viewModelScope.launch {
            repository.updateNetworkNode(node)
            recordSystemEvent("تعديل", "نقطة شبكة", node.name, "تم تعديل بيانات نقطة الشبكة (${node.name})")
            _toastEvent.emit("تم حفظ تعديلات النقطة (${node.name}) بنجاح")
        }
    }

    fun deleteNetworkNode(nodeId: String) {
        if (!checkPermissionOrToast(WorkspacePermission.VIEW_NODES, "لا تملك صلاحية حذف الأبراج والعقد")) return
        viewModelScope.launch {
            val nodeName = networkNodes.value.firstOrNull { it.id == nodeId }?.name ?: nodeId
            repository.deleteNetworkNode(nodeId)
            recordSystemEvent("حذف", "نقطة شبكة", nodeName, "تم حذف نقطة الشبكة ($nodeName)", "WARNING")
            _toastEvent.emit("تم حذف النقطة بنجاح")
        }
    }

    fun pingNetworkNode(nodeId: String) {
        viewModelScope.launch {
            _toastEvent.emit("جاري فحص اتصال النقطة...")
            val (reachable, ms) = repository.pingNetworkNode(nodeId)
            if (reachable) {
                _toastEvent.emit("النقطة متصلة ومستجيبة (زمن الاستجابة: ${ms}ms)")
            } else {
                _toastEvent.emit("تنبيه: النقطة غير متصلة أو لا تستجيب للـ Ping!")
            }
        }
    }

    fun deleteBatchHistory(batchId: String) {
        viewModelScope.launch {
            database.appDao().deleteBatch(batchId)
            cloudSyncCoordinator?.deleteBatchHistory(batchId)
            recordSystemEvent("حذف", "دفعة كروت", batchId, "تم حذف سجل الدفعة ($batchId) من قاعدة البيانات", "SUCCESS")
        }
    }

    fun dismissUpdateBanner() {
        _showUpdateBanner.value = false
    }

    fun checkForUpdates(isManual: Boolean = false, context: Context? = null) {
        viewModelScope.launch {
            _updateCheckState.value = UpdateCheckState.Checking
            val result = AppUpdateManager.checkLatestRelease(BuildConfig.VERSION_NAME)
            result.onSuccess { (releaseInfo, isNewer) ->
                if (isNewer) {
                    _updateCheckState.value = UpdateCheckState.UpdateAvailable(
                        release = releaseInfo,
                        currentVersion = BuildConfig.VERSION_NAME,
                        isNewer = true
                    )
                    _showUpdateBanner.value = true

                    // Auto-update if it's a minor/light update and context is provided and user has auto-update enabled
                    if (releaseInfo.isMinorUpdate && _autoUpdateMinorReleases.value && context != null && updateDownloadState.value !is UpdateDownloadState.Downloading) {
                        val apkUrl = releaseInfo.apkAsset?.downloadUrl
                        if (!apkUrl.isNullOrBlank()) {
                            _toastEvent.emit("⚡ تم رصد تحديث خفيف وسريع (${releaseInfo.tagName}). جاري التحميل المباشر والتثبيت...")
                            downloadAndInstallUpdate(context, apkUrl, autoLaunchInstall = true)
                            return@launch
                        }
                    }

                    if (isManual) {
                        val msg = if (releaseInfo.isMinorUpdate) {
                            "⚡ يوجد تحديث خفيف ومباشر متاح: ${releaseInfo.tagName}"
                        } else {
                            "يوجد تحديث جديد متاح: ${releaseInfo.tagName}"
                        }
                        _toastEvent.emit(msg)
                    }
                } else {
                    _updateCheckState.value = UpdateCheckState.UpToDate(
                        currentVersion = BuildConfig.VERSION_NAME,
                        latestTag = releaseInfo.tagName,
                        release = releaseInfo
                    )
                    if (isManual) {
                        _toastEvent.emit("البرنامج محدث لأحدث إصدار (${BuildConfig.VERSION_NAME})")
                    }
                }
            }.onFailure { error ->
                _updateCheckState.value = UpdateCheckState.Error(error.localizedMessage ?: "فشل التحقق من التحديثات")
                if (isManual) {
                    _toastEvent.emit(error.localizedMessage ?: "فشل التحقق من التحديثات")
                }
            }
        }
    }

    fun forceInstallLatestRelease(context: Context) {
        viewModelScope.launch {
            _toastEvent.emit("جاري فحص وتنزيل أحدث نسخة للبرنامج...")
            _updateCheckState.value = UpdateCheckState.Checking
            val checkRes = AppUpdateManager.checkLatestRelease(BuildConfig.VERSION_NAME)
            checkRes.onSuccess { (releaseInfo, _) ->
                _updateCheckState.value = UpdateCheckState.UpdateAvailable(
                    release = releaseInfo,
                    currentVersion = BuildConfig.VERSION_NAME,
                    isNewer = true
                )
                val apkUrl = releaseInfo.apkAsset?.downloadUrl
                if (!apkUrl.isNullOrBlank()) {
                    downloadAndInstallUpdate(context, apkUrl, autoLaunchInstall = true)
                } else {
                    val directTagUrl = "https://github.com/azamfahd/netmanager-/releases/download/${releaseInfo.tagName}/NetManager-Mikrotik-Manager.apk"
                    _toastEvent.emit("جاري التنزيل المباشر لأحدث حزمة...")
                    downloadAndInstallUpdate(context, directTagUrl, autoLaunchInstall = true)
                }
            }.onFailure { err ->
                val directLatestUrl = "https://github.com/azamfahd/netmanager-/releases/latest/download/NetManager-Mikrotik-Manager.apk"
                _toastEvent.emit("جاري التنزيل المباشر لأحدث إصدار رسمي...")
                downloadAndInstallUpdate(context, directLatestUrl, autoLaunchInstall = true)
            }
        }
    }

    fun downloadAndInstallUpdate(context: Context, downloadUrl: String, autoLaunchInstall: Boolean = true) {
        _showUpdateBanner.value = true
        _toastEvent.tryEmit("⚡ جاري تنزيل التحديث في الخلفية...")
        com.example.data.util.AppUpdateService.start(context, downloadUrl)
    }



    fun installDownloadedApk(context: Context, apkFile: java.io.File) {
        val result = AppUpdateManager.installApk(context, apkFile)
        result.onFailure { err ->
            viewModelScope.launch {
                _toastEvent.emit(err.localizedMessage ?: "تعذر فتح ملف التثبيت")
            }
        }
    }

    fun getDatabaseStats(onResult: (Map<String, Int>) -> Unit) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val dao = database.appDao()
                val stats = mapOf(
                    "جلسات الأرشيف" to dao.getSessionArchiveCount(),
                    "سجلات الأحداث" to dao.getSystemEventLogCount(),
                    "سجلات الأخطاء" to dao.getRouterErrorLogCount(),
                    "تعيينات الكروت" to dao.getCardAssignmentCount(),
                    "مدفوعات الوكلاء" to dao.getPosPaymentCount()
                )
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    onResult(stats)
                }
            } catch (e: Exception) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    onResult(emptyMap())
                }
            }
        }
    }

    init {
        repository.onDataRefreshedListener = { snapshot ->
            val ctx = appContext
            if (ctx != null) {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val shouldSaveSnapshot = snapshot.ipAddress.isNotBlank() && (
                        com.example.data.local.RouterCacheManager.hasPersistableData(snapshot) ||
                            lastSnapshotSignature.startsWith("${snapshot.ipAddress}|")
                        )
                    if (shouldSaveSnapshot) {
                        val nowMs = System.currentTimeMillis()
                        val sig = com.example.data.local.RouterCacheManager.computeSnapshotSignature(snapshot)
                        val invSig = com.example.data.local.RouterCacheManager.computeInventorySignature(snapshot)
                        val inventoryChanged = invSig != lastDiskInventorySignature
                        val telemetryWindowElapsed = sig != lastSnapshotSignature && (nowMs - lastSnapshotSaveTimeMs) >= 30_000L
                        if (inventoryChanged || telemetryWindowElapsed) {
                            lastDiskInventorySignature = invSig
                            lastSnapshotSignature = sig
                            lastSnapshotSaveTimeMs = nowMs
                            val isPlatform = isPlatformSessionMode()
                            com.example.data.local.RouterCacheManager.saveSnapshot(
                                context = ctx,
                                ipAddress = snapshot.ipAddress,
                                routerName = snapshot.routerName,
                                resource = snapshot.resource,
                                routerBoard = snapshot.routerBoard,
                                cards = snapshot.cards,
                                profiles = snapshot.profiles,
                                activeUsers = snapshot.activeUsers,
                                servers = snapshot.servers,
                                nodes = snapshot.nodes,
                                logs = snapshot.logs,
                                ipBindings = snapshot.ipBindings,
                                isPlatformMode = isPlatform
                            )
                        }
                    }

                    // Persist only unseen logs to Room so 6s refreshes do not flood DB
                    val dao = database.appDao()
                    snapshot.logs.forEach { log ->
                        val logKey = "${log.time}|${log.topics}|${log.message}"
                        val isNewLog = synchronized(seenRouterLogKeys) {
                            if (seenRouterLogKeys.size > 500) {
                                val first = seenRouterLogKeys.firstOrNull()
                                if (first != null) seenRouterLogKeys.remove(first)
                            }
                            seenRouterLogKeys.add(logKey)
                        }
                        if (isNewLog && log.message.isNotBlank()) {
                            val timestamp = System.currentTimeMillis()
                            val eventEntity = SystemEventLogEntity(
                                actionType = if (log.topics.contains("firewall")) "جدار الحماية" else "أحداث النظام",
                                targetType = "راوتر",
                                targetName = "سجل خارجي",
                                description = log.message,
                                details = "Topic: ${log.topics}",
                                timestamp = timestamp
                            )
                            dao.insertSystemEventLog(eventEntity)
                            cloudSyncCoordinator?.pushSystemEventLog(eventEntity)
                        }
                    }
                }
            }
        }

        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                // Remove legacy synthetic sess_card_* archive snapshots that poisoned historical months
                database.appDao().deleteLegacyCardSnapshotSessions()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("MainViewModel", "deleteLegacyCardSnapshotSessions failed: ${e.message}")
            }
            var restoredFromPerRouterSnapshot = false
            val ctx = appContext
            if (ctx != null) {
                try {
                    val latestPortal = com.example.data.local.WebPortalCacheManager.getLatestCachedPortal(ctx)
                    _latestCachedPortal.value = latestPortal
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MainViewModel", "getLatestCachedPortal failed: ${e.message}")
                }
                try {
                    val latest = com.example.data.local.RouterCacheManager.getLatestSnapshot(ctx)
                    if (latest != null) {
                        _latestCachedSnapshot.value = latest
                        if (repository.cards.value.isEmpty() && repository.networkNodes.value.isEmpty()) {
                            repository.restoreFromSnapshot(latest)
                            lastSnapshotSignature = com.example.data.local.RouterCacheManager.computeSnapshotSignature(latest)
                            lastDiskInventorySignature = com.example.data.local.RouterCacheManager.computeInventorySignature(latest)
                            restoredFromPerRouterSnapshot = true
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MainViewModel", "getLatestSnapshot startup restore failed: ${e.message}")
                }
            }
            repository.initializeFromLocalDatabase(skipInMemoryRestore = restoredFromPerRouterSnapshot)
        }

        cloudSyncCoordinator?.let { coordinator ->
            viewModelScope.launch {
                coordinator.inventorySyncRevision.collect { rev ->
                    val ctx = appContext
                    if (rev > 0 && ctx != null) {
                        refreshCachedSnapshot(ctx)
                        val conn = _connectionState.value
                        if (conn is ConnectionState.Disconnected && repository.cards.value.isEmpty()) {
                            val latest = com.example.data.local.RouterCacheManager.getLatestSnapshot(ctx)
                            if (latest != null) {
                                repository.restoreFromSnapshot(latest)
                            }
                        }
                    }
                }
            }
        }

        // Materialized Aggregates Persistence Collector
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            revenueAnalytics.collectLatest { summary ->
                try {
                    val dao = database.appDao()
                    dao.insertOrUpdateMaterializedSummary(
                        com.example.data.local.MaterializedSummaryEntity(
                            id = "global_summary",
                            routerIp = (_connectionState.value as? ConnectionState.Connected)?.ipAddress ?: _currentConfig.value.ipAddress,
                            totalEstimatedRevenue = summary.totalEstimatedRevenue,
                            totalNetProfit = summary.totalNetProfit,
                            activeCardsCount = summary.activeCardsCount,
                            unusedCardsCount = summary.unusedCardsCount,
                            expiredCardsCount = summary.expiredCardsCount,
                            totalCardsCount = summary.totalCardsCount,
                            totalActiveUsers = activeUsers.value.size,
                            lastSyncTimestamp = System.currentTimeMillis()
                        )
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MainViewModel", "MaterializedSummary update failed: ${e.message}")
                }
            }
        }

        // Monthly Profit Records Persistence Collector (Room only, loop-free & zero-clobber guarded)
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            monthlySalesList
                .collectLatest { months ->
                    if (months.isEmpty()) return@collectLatest
                    try {
                        val existingByKey = database.appDao().getAllMonthlyProfitRecordsSync().associateBy { it.monthKey }
                        val ts = System.currentTimeMillis()
                        val entities = months.mapNotNull { m ->
                            val isZero = m.totalRevenue == 0.0 && m.totalCardsSold == 0 && m.totalCardsGenerated == 0 && m.totalBytesConsumed == 0L
                            val prev = existingByKey[m.monthKey]
                            val prevHasData = prev != null && (prev.totalRevenue > 0.0 || prev.soldCardsCount > 0 || prev.totalCardsCount > 0 || prev.totalBytesConsumed > 0L)
                            if (isZero && prevHasData) {
                                null
                            } else {
                                val yearInt = m.monthKey.substringBefore("-").toIntOrNull() ?: 2026
                                val monthInt = m.monthKey.substringAfter("-").toIntOrNull() ?: 1
                                val topPkg = m.packageBreakdown.firstOrNull()?.packageName ?: ""
                                val breakdownJson = com.example.data.local.RouterCacheManager.serializePackageBreakdownJson(m.packageBreakdown)
                                val unchanged = prev != null &&
                                    prev.monthNameAr == m.monthName &&
                                    kotlin.math.abs(prev.totalRevenue - m.totalRevenue) < 0.001 &&
                                    kotlin.math.abs(prev.totalCost - m.totalCost) < 0.001 &&
                                    kotlin.math.abs(prev.netProfit - m.netProfit) < 0.001 &&
                                    prev.soldCardsCount == m.totalCardsSold &&
                                    prev.totalCardsCount == m.totalCardsGenerated &&
                                    prev.topSellingProfile == topPkg &&
                                    prev.totalBytesConsumed == m.totalBytesConsumed &&
                                    prev.packageBreakdownJson == breakdownJson
                                if (unchanged) {
                                    null
                                } else {
                                    com.example.data.local.MonthlyProfitRecordEntity(
                                        monthKey = m.monthKey,
                                        monthNameAr = m.monthName,
                                        year = yearInt,
                                        month = monthInt,
                                        totalRevenue = m.totalRevenue,
                                        totalCost = m.totalCost,
                                        netProfit = m.netProfit,
                                        soldCardsCount = m.totalCardsSold,
                                        totalCardsCount = m.totalCardsGenerated,
                                        topSellingProfile = topPkg,
                                        totalBytesConsumed = m.totalBytesConsumed,
                                        lastUpdatedTimestamp = ts,
                                        packageBreakdownJson = breakdownJson
                                    )
                                }
                            }
                        }
                        if (entities.isNotEmpty()) {
                            database.appDao().insertOrUpdateMonthlyProfitRecords(entities)
                            cloudSyncCoordinator?.pushMonthlySummaries(months)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("MainViewModel", "MonthlyProfit persistence failed: ${e.message}")
                    }
                }
        }

        viewModelScope.launch {
            delay(2500)
            checkForUpdates(isManual = false)
        }

        viewModelScope.launch {
            cards.collectLatest { cardList ->
                checkAndMarkSoldCards(cardList)
            }
        }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            activeUsers.collectLatest { activeList ->
                val now = System.currentTimeMillis()
                val nowFormatted = com.example.data.network.NetworkUtils.formatArabicFullDateTime(now)
                val currentCards = cards.value
                val dao = database.appDao()

                if (activeList.isNotEmpty()) {
                    try {
                        val unsoldAssigned = dao.getUnsoldAssignedCardNamesSync().toSet()
                        val newlySoldActive = activeList.map { it.user }.filter { unsoldAssigned.contains(it) }
                        if (newlySoldActive.isNotEmpty()) {
                            newlySoldActive.chunked(400).forEach { chunk ->
                                dao.markCardsAsSoldBatch(chunk, now)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("MainViewModel", "Active assigned card check failed: ${e.message}")
                    }

                    activeList.forEach { user ->
                        // Persistent subscriber login tracking (تاريخ تسجيل الدخول والأجهزة والأوقات)
                        try {
                            val activeLogin = dao.getActiveLoginForUser(user.user)
                            val card = currentCards.firstOrNull { it.name == user.user }
                            val cardProf = card?.profile?.ifBlank { "افتراضي" } ?: "افتراضي"
                            val cardPrice = card?.price?.ifBlank { "غير محدد" } ?: "غير محدد"
                            val quotaLimitBytes = card?.limitBytesTotal ?: 0L
                            val detectedDevice = com.example.data.util.DeviceDetector.detectDevice(user.macAddress, user.hostName, user.user)

                            if (activeLogin == null) {
                                val loginEntity = com.example.data.local.UserLoginHistoryEntity(
                                    username = user.user,
                                    loginTime = nowFormatted,
                                    logoutTime = "متصل الآن",
                                    duration = user.uptime.ifBlank { "0s" },
                                    bytesIn = user.bytesIn,
                                    bytesOut = user.bytesOut,
                                    totalBytes = user.bytesIn + user.bytesOut,
                                    ipAddress = user.address,
                                    macAddress = user.macAddress,
                                    deviceModel = detectedDevice.modelName,
                                    deviceBrand = detectedDevice.brand,
                                    deviceCategory = detectedDevice.category.name,
                                    nodeName = user.nodeName,
                                    profile = cardProf,
                                    price = cardPrice,
                                    terminateReason = "جلسة نشطة حالياً",
                                    packageLimitBytes = quotaLimitBytes,
                                    timestamp = now
                                )
                                dao.insertLoginHistory(loginEntity)
                            } else {
                                val statsSig = "${user.bytesIn}|${user.bytesOut}|${user.uptime}"
                                if (lastActiveLoginStatsCache[user.user] != statsSig) {
                                    lastActiveLoginStatsCache[user.user] = statsSig
                                    dao.updateActiveLoginStats(
                                        username = user.user,
                                        bytesIn = user.bytesIn,
                                        bytesOut = user.bytesOut,
                                        totalBytes = user.bytesIn + user.bytesOut,
                                        duration = user.uptime.ifBlank { "0s" }
                                    )
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w("MainViewModel", "Active login tracking failed: ${e.message}")
                        }
                    }
                }

                // Detect users who disconnected since last check ONLY when actively online (never during offline drops)
                val isOnlineConnected = _connectionState.value.let { it is ConnectionState.Connected && !it.isOffline }
                val currentNames = activeList.map { it.user }.toSet()
                if (isOnlineConnected && previousActiveUsernames.isNotEmpty()) {
                    val disconnectedNames = previousActiveUsernames - currentNames
                    if (disconnectedNames.isNotEmpty()) {
                        val logoutTimeFormatted = com.example.data.network.NetworkUtils.formatArabicFullDateTime(System.currentTimeMillis())
                        disconnectedNames.forEach { discoName ->
                            lastActiveLoginStatsCache.remove(discoName)
                            val matchingCard = currentCards.firstOrNull { it.name == discoName }
                            val isQuotaOver = matchingCard != null && matchingCard.limitBytesTotal > 0L && (matchingCard.bytesIn + matchingCard.bytesOut) >= matchingCard.limitBytesTotal
                            val isTimeOver = matchingCard != null && matchingCard.limitUptime.isNotBlank() && matchingCard.uptime == matchingCard.limitUptime
                            val reason = when {
                                isQuotaOver -> "انتهى الرصيد (استنفاد حجم البيانات المقررة)"
                                isTimeOver -> "انتهت الصلاحية (انقضاء وقت الكرت: ${matchingCard.limitUptime})"
                                matchingCard?.disabled == true -> "تم إيقاف الكرت من قبل الإدارة"
                                else -> "انفصال الجلسة / خروج المستخدم"
                            }
                            try {
                                val targetSessionId = "sess_active_$discoName"
                                dao.markSessionOffline(targetSessionId, logoutTimeFormatted, reason, isQuotaOver)

                                val bytesIn = matchingCard?.bytesIn ?: 0L
                                val bytesOut = matchingCard?.bytesOut ?: 0L
                                val duration = matchingCard?.uptime ?: "0s"
                                val telemetry = repository.getLastKnownTelemetryForUser(discoName)
                                dao.finalizeUserLogin(
                                    username = discoName,
                                    logoutTime = logoutTimeFormatted,
                                    duration = duration,
                                    bytesIn = bytesIn,
                                    bytesOut = bytesOut,
                                    totalBytes = bytesIn + bytesOut,
                                    reason = reason,
                                    ipAddress = telemetry?.ipAddress ?: "",
                                    macAddress = telemetry?.macAddress ?: "",
                                    deviceModel = telemetry?.deviceInfo?.modelName ?: "",
                                    deviceBrand = telemetry?.deviceInfo?.brand ?: "",
                                    deviceCategory = telemetry?.deviceInfo?.category?.name ?: "",
                                    nodeName = telemetry?.nodeName ?: ""
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w("MainViewModel", "Finalize user login failed: ${e.message}")
                            }
                        }
                    }
                }
                if (isOnlineConnected || activeList.isNotEmpty()) {
                    previousActiveUsernames = currentNames
                }
            }
        }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            userSessions.collectLatest { sessionList ->
                // Debounce rapid emissions so Room writes aren't triggered excessively during bursts
                delay(750L)
                // Only archive real sessions (never overwrite history with synthetic sess_card_* inventory rows)
                val realSessions = sessionList.filter { !it.id.startsWith("sess_card_") }
                if (realSessions.isNotEmpty()) {
                    try {
                        val now = System.currentTimeMillis()
                        val changedEntities = mutableListOf<com.example.data.local.SessionArchiveEntity>()
                        for (session in realSessions) {
                            val sig = "${session.isOnline}|${session.duration}|${session.totalBytes}|${session.logoutTime}"
                            if (lastArchivedSessionSignatures[session.id] == sig) continue
                            lastArchivedSessionSignatures[session.id] = sig

                            val entity = com.example.data.local.SessionArchiveEntity(
                                sessionId = session.id,
                                username = session.username,
                                ipAddress = session.ipAddress,
                                macAddress = session.macAddress,
                                isOnline = session.isOnline,
                                loginTime = session.loginTime,
                                logoutTime = session.logoutTime,
                                duration = session.duration,
                                bytesIn = session.bytesIn,
                                bytesOut = session.bytesOut,
                                totalBytes = session.totalBytes,
                                terminateReason = session.terminateReason,
                                profile = session.profile,
                                price = session.price,
                                nodeName = session.nodeName,
                                deviceModel = session.deviceInfo.modelName,
                                deviceBrand = session.deviceInfo.brand,
                                deviceCategory = session.deviceInfo.category.name,
                                packageLimitBytes = session.packageLimitBytes,
                                isQuotaExhausted = session.isQuotaExhausted,
                                timestamp = now
                            )
                            changedEntities.add(entity)
                        }
                        if (changedEntities.isNotEmpty()) {
                            database.appDao().insertOrUpdateSessions(changedEntities)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("MainViewModel", "Session archive persistence failed: ${e.message}")
                    }
                }
            }
        }
        viewModelScope.launch {
            seedInitialPosDataIfEmpty()
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopAutoRefresh()
        licenseManager?.stop()
        cloudSyncCoordinator?.stop()
    }

    companion object {
        internal fun parseBatchPriceValue(priceStr: String): Double {
            return FinanceAnalyticsEngine.parsePriceValue(priceStr)
        }

        internal fun partitionCardsIntoIndependentBatches(
            allCards: List<HotspotCard>,
            activeUserNamesLower: Set<String>,
            batches: List<BatchHistoryEntity>,
            printedKeys: Set<String>,
            timestampProvider: (HotspotCard) -> Long
        ): IndependentBatchPartitionResult {
            val distinctCards = allCards.distinctBy { it.name.lowercase() }
            if (distinctCards.isEmpty()) {
                return IndependentBatchPartitionResult()
            }

            fun isCardReady(card: HotspotCard): Boolean {
                val lower = card.name.lowercase()
                return !activeUserNamesLower.contains(lower) &&
                    (card.uptime.isBlank() || card.uptime == "0s") &&
                    card.bytesIn == 0L && card.bytesOut == 0L && !card.isExpired
            }

            fun computeBatchGroup(
                batchKey: String,
                title: String,
                profile: String,
                price: String,
                timestamp: Long,
                formattedDate: String,
                cardsInBatch: List<HotspotCard>,
                expectedCount: Int,
                batchNumber: Int
            ): Pair<CardBatchGroup, com.example.data.model.PrintableBatchOption> {
                val normalized = cardsInBatch.map { card ->
                    if (card.price.isBlank() && price.isNotBlank()) card.copy(price = price) else card
                }
                val readyList = normalized.filter(::isCardReady)
                var activeCnt = 0
                var usedOfflineCnt = 0
                var expiredCnt = 0
                for (c in normalized) {
                    val lower = c.name.lowercase()
                    when {
                        c.isExpired -> expiredCnt++
                        activeUserNamesLower.contains(lower) -> activeCnt++
                        !isCardReady(c) -> usedOfflineCnt++
                    }
                }
                val totalVal = normalized.sumOf { parseBatchPriceValue(it.price.ifBlank { price }) }
                val isPrinted = printedKeys.contains(batchKey)
                val firstCard = normalized.first()
                val resolvedProfile = profile.ifBlank { firstCard.profile }
                val resolvedPrice = price.ifBlank { firstCard.price }
                val hasUm = normalized.any { it.isUserManagerCard }
                val hasHs = normalized.any { it.isHotspotCard }
                val sysLabel = when {
                    hasUm && hasHs -> "مختلط"
                    hasUm -> "يوزرمانجر"
                    else -> "هوتسبوت"
                }

                val group = CardBatchGroup(
                    batchKey = batchKey,
                    title = title,
                    profile = resolvedProfile,
                    price = resolvedPrice,
                    timestamp = timestamp,
                    formattedDate = formattedDate,
                    totalValue = totalVal,
                    cards = normalized,
                    allBatchCards = normalized,
                    readyCards = readyList,
                    totalGeneratedCount = maxOf(expectedCount, normalized.size),
                    readyCount = readyList.size,
                    activeCount = activeCnt,
                    usedOfflineCount = usedOfflineCnt,
                    expiredCount = expiredCnt,
                    isPrintedBefore = isPrinted,
                    batchNumber = batchNumber,
                    sourceSystemLabel = sysLabel
                )
                val printOption = com.example.data.model.PrintableBatchOption(
                    batchKey = batchKey,
                    title = if (batchNumber > 0) "#$batchNumber • $title" else title,
                    profileName = resolvedProfile,
                    price = resolvedPrice,
                    timestamp = timestamp,
                    formattedDate = formattedDate,
                    readyCards = readyList,
                    allCardsInBatch = normalized,
                    isPrintedBefore = isPrinted,
                    isNewlyAdded = !isPrinted && readyList.isNotEmpty()
                )
                return group to printOption
            }

            // Pre-parse explicit card sets for each saved BatchHistoryEntity
            val parsedNamesByBatchId = mutableMapOf<String, Set<String>>()
            val allExplicitSavedNames = mutableSetOf<String>()
            batches.forEach { batch ->
                val names = mutableSetOf<String>()
                if (batch.cardsJson.isNotBlank()) {
                    try {
                        val decoded = com.example.data.local.RouterCacheManager.decompressTextIfGzip(batch.cardsJson)
                        val arr = JSONArray(decoded)
                        for (i in 0 until arr.length()) {
                            val n = arr.optString(i, "").trim().lowercase()
                            if (n.isNotBlank()) {
                                names.add(n)
                                allExplicitSavedNames.add(n)
                            }
                        }
                    } catch (e: Exception) {
                        Log.w("MainViewModel", "Parse batch cardsJson failed (${batch.batchId}): ${e.message}")
                    }
                }
                parsedNamesByBatchId[batch.batchId] = names
            }

            val batchNumberById = batches
                .sortedWith(compareBy<BatchHistoryEntity> { it.createdAt }.thenBy { it.batchId })
                .mapIndexed { idx, batch -> batch.batchId to (idx + 1) }
                .toMap()

            val consumedNames = mutableSetOf<String>()
            val batchGroups = mutableListOf<CardBatchGroup>()
            val printOptions = mutableListOf<com.example.data.model.PrintableBatchOption>()

            // 1. Strictly isolate every saved BatchHistoryEntity into its own independent group
            batches.sortedWith(
                compareByDescending<BatchHistoryEntity> { it.createdAt }
                    .thenByDescending { it.batchId }
            ).forEach { batch ->
                val savedNames = parsedNamesByBatchId[batch.batchId].orEmpty()
                val directMatches = distinctCards.filter {
                    val lower = it.name.lowercase()
                    !consumedNames.contains(lower) && savedNames.contains(lower)
                }.toMutableList()

                // Fallback strictly for legacy DB entries where cardsJson was truncated to 10 names
                if (savedNames.size < batch.cardCount && directMatches.size < batch.cardCount) {
                    val needed = (batch.cardCount - directMatches.size).coerceAtLeast(0)
                    val extraMatches = distinctCards.filter { card ->
                        val lower = card.name.lowercase()
                        if (consumedNames.contains(lower) || savedNames.contains(lower)) return@filter false
                        // Never steal cards explicitly recorded under another batch
                        if (allExplicitSavedNames.contains(lower)) return@filter false
                        val matchesCommentAndProfile = batch.name.isNotBlank() &&
                            card.comment.equals(batch.name, ignoreCase = true) &&
                            card.profile.equals(batch.profileName, ignoreCase = true)
                        val cardTs = timestampProvider(card)
                        val matchesTimestampAndProfile = cardTs > 0L &&
                            kotlin.math.abs(cardTs - batch.createdAt) <= 120_000L &&
                            card.profile.equals(batch.profileName, ignoreCase = true)
                        matchesCommentAndProfile || matchesTimestampAndProfile
                    }.take(needed)
                    directMatches.addAll(extraMatches)
                }

                if (directMatches.isNotEmpty()) {
                    directMatches.forEach { consumedNames.add(it.name.lowercase()) }
                    val formattedDate = if (batch.createdAt > 0L) {
                        NetworkUtils.formatArabicFullDateTime(batch.createdAt)
                    } else {
                        "دفعة مسجلة"
                    }
                    val title = batch.name.ifBlank { "دفعة (${batch.profileName})" }
                    val (group, opt) = computeBatchGroup(
                        batchKey = batch.batchId,
                        title = title,
                        profile = batch.profileName,
                        price = batch.price,
                        timestamp = batch.createdAt,
                        formattedDate = formattedDate,
                        cardsInBatch = directMatches,
                        expectedCount = batch.cardCount,
                        batchNumber = batchNumberById[batch.batchId] ?: 0
                    )
                    batchGroups.add(group)
                    printOptions.add(opt)
                }
            }

            // 2. Group remaining batch-like router cards WITHOUT merging separate batches generated at different times
            val remainingCards = distinctCards.filter { !consumedNames.contains(it.name.lowercase()) }
            val commentCounts = remainingCards.groupingBy { it.comment.trim() }.eachCount()
            val remainingBatchCards = remainingCards.filter { card ->
                val c = card.comment.lowercase()
                when {
                    c.contains("فردي") -> false
                    c.contains("دفعة") || c.contains("batch") -> true
                    card.id.startsWith("gen_") -> true
                    card.comment.isNotBlank() && (commentCounts[card.comment.trim()] ?: 0) > 1 -> true
                    else -> false
                }
            }

            // Partition into gen_-timestamped batches vs time-clustered router groups
            val routerClusters = linkedMapOf<String, List<HotspotCard>>()
            val (genCards, nonGenCards) = remainingBatchCards.partition {
                it.id.startsWith("gen_") && (it.id.split("_").getOrNull(1)?.toLongOrNull() != null)
            }

            genCards.groupBy { card ->
                val genTs = card.id.split("_").getOrNull(1)?.toLongOrNull() ?: 0L
                val bucket = genTs / 5_000L
                "router_gen_${bucket}_${card.profile.trim().lowercase()}"
            }.forEach { (k, list) ->
                routerClusters[k] = list
            }

            nonGenCards.groupBy { card ->
                card.comment.trim().lowercase() to card.profile.trim().lowercase()
            }.forEach { (pairKey, cardsInPair) ->
                val sortedByTime = cardsInPair.sortedBy { timestampProvider(it) }
                var clusterIdx = 0
                var currentCluster = mutableListOf<HotspotCard>()
                var prevTs = 0L
                for (card in sortedByTime) {
                    val ts = timestampProvider(card)
                    if (currentCluster.isNotEmpty() && prevTs > 0L && ts > 0L && kotlin.math.abs(ts - prevTs) > 120_000L) {
                        val clusterKey = "router_grp_${pairKey.first.hashCode()}_${pairKey.second.hashCode()}_$clusterIdx"
                        routerClusters[clusterKey] = currentCluster
                        clusterIdx++
                        currentCluster = mutableListOf()
                    }
                    currentCluster.add(card)
                    if (ts > 0L) prevTs = ts
                }
                if (currentCluster.isNotEmpty()) {
                    val clusterKey = "router_grp_${pairKey.first.hashCode()}_${pairKey.second.hashCode()}_$clusterIdx"
                    routerClusters[clusterKey] = currentCluster
                }
            }

            routerClusters.forEach { (key, cardsInGroup) ->
                cardsInGroup.forEach { consumedNames.add(it.name.lowercase()) }
                val first = cardsInGroup.first()
                val ts = cardsInGroup.maxOfOrNull { timestampProvider(it) } ?: 0L
                val formattedDate = if (ts > 0L) NetworkUtils.formatArabicFullDateTime(ts) else "تاريخ محفوظ في الراوتر"
                val title = when {
                    first.comment.isNotBlank() && first.comment != "دفعة كروت" -> first.comment
                    first.price.isNotBlank() -> "مجموعة (${first.profile}) - ${first.price}"
                    else -> "مجموعة (${first.profile})"
                }
                val (group, opt) = computeBatchGroup(
                    batchKey = key,
                    title = title,
                    profile = first.profile,
                    price = first.price,
                    timestamp = ts,
                    formattedDate = formattedDate,
                    cardsInBatch = cardsInGroup,
                    expectedCount = cardsInGroup.size,
                    batchNumber = 0
                )
                batchGroups.add(group)
                printOptions.add(opt)
            }

            val ungrouped = distinctCards.filter { !consumedNames.contains(it.name.lowercase()) }
            val sortedGroups = batchGroups.sortedWith(
                compareByDescending<CardBatchGroup> { it.timestamp }
                    .thenByDescending { it.batchNumber }
                    .thenByDescending { it.batchKey }
            )
            val sortedPrintOptions = printOptions.sortedWith(
                compareByDescending<com.example.data.model.PrintableBatchOption> { it.isNewlyAdded }
                    .thenByDescending { it.timestamp }
            )
            return IndependentBatchPartitionResult(
                batchGroups = sortedGroups,
                ungroupedCards = ungrouped,
                printableOptions = sortedPrintOptions
            )
        }
    }
}

data class IndependentBatchPartitionResult(
    val batchGroups: List<CardBatchGroup> = emptyList(),
    val ungroupedCards: List<HotspotCard> = emptyList(),
    val printableOptions: List<com.example.data.model.PrintableBatchOption> = emptyList()
)

class MainViewModelFactory(
    private val repository: MikrotikRepository,
    private val database: AppDatabase,
    private val appContext: Context? = null
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(MainViewModel::class.java)) {
            return MainViewModel(repository, database, appContext) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
