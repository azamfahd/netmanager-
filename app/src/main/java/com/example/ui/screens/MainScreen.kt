package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ListAlt
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.data.cloud.WorkspacePermission
import com.example.data.cloud.WorkspaceSessionScope
import com.example.data.model.ConnectionState
import com.example.data.model.NodeStatus
import com.example.data.model.UpdateCheckState
import com.example.ui.components.AppUpdateDialog
import com.example.ui.components.UpdateBanner
import com.example.ui.components.StatusPill
import com.example.ui.components.StatusType
import com.example.ui.navigation.Screen
import com.example.ui.theme.StatusActiveGreen
import com.example.ui.theme.StatusActiveGreenBg
import com.example.ui.theme.StatusErrorRed
import com.example.ui.viewmodel.MainViewModel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import androidx.activity.result.contract.ActivityResultContracts

enum class MainTab(val title: String, val icon: ImageVector) {
    DASHBOARD("الرئيسية", Icons.Default.Dashboard),
    MY_CASHBOX("صندوقي", Icons.Default.AccountBalanceWallet),
    ACTIVE_USERS("المتصلين", Icons.Default.Group),
    CARDS("الكروت", Icons.Default.ConfirmationNumber),
    POS_AGENTS("الموزعون", Icons.Default.Store),
    TEAM("الفريق", Icons.Default.ManageAccounts),
    PROFILES("الباقات", Icons.Default.Tune),
    NODES("الأبراج", Icons.Default.CellTower),
    TOOLS("الأدوات", Icons.Default.Build),
    FINANCE("المالية", Icons.Default.MonetizationOn),
    LOGS("سجل العمليات", Icons.AutoMirrored.Filled.ListAlt)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    onSignOut: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val navController = rememberNavController()
    
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val activeUsers by viewModel.activeUsers.collectAsStateWithLifecycle()
    val networkNodes by viewModel.networkNodes.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val posAgents by viewModel.posAgents.collectAsStateWithLifecycle()
    val allCards by viewModel.cards.collectAsStateWithLifecycle()
    val updateCheckState by viewModel.updateCheckState.collectAsStateWithLifecycle()
    val updateDownloadState by viewModel.updateDownloadState.collectAsStateWithLifecycle()
    val showUpdateBanner by viewModel.showUpdateBanner.collectAsStateWithLifecycle()
    val cloudSyncState by viewModel.cloudSyncUiState.collectAsStateWithLifecycle()
    val licenseUiState by viewModel.licenseUiState.collectAsStateWithLifecycle()
    val workspaceScope by viewModel.workspaceScope.collectAsStateWithLifecycle()
    val isOwnerAdmin by viewModel.isOwnerAdmin.collectAsStateWithLifecycle()
    val adminSubscriptions by viewModel.adminSubscriptions.collectAsStateWithLifecycle()
    val pendingAdminCount by viewModel.pendingAdminCount.collectAsStateWithLifecycle()
    val pendingTasksCount by viewModel.pendingTasksCount.collectAsStateWithLifecycle()
    val isProcessingQueue by viewModel.isProcessingQueue.collectAsStateWithLifecycle()
    
    var showBatchGeneratorDialog by remember { mutableStateOf(false) }
    var preselectedAgentIdForBatch by remember { mutableLongStateOf(0L) }
    var showWelcomeDialog by remember { mutableStateOf(true) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var showCloudSyncDialog by remember { mutableStateOf(false) }
    var showRequestActivationDialog by remember { mutableStateOf(false) }
    var showAdminDashboard by remember { mutableStateOf(false) }
    
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.toastEvent.collectLatest { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                viewModel.refreshData(forceLiveRefresh = true)
                viewModel.runHeartbeatCheck(silent = true)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val connectedState = connectionState as? ConnectionState.Connected
    val routerTitle = connectedState?.routerName ?: "راوتر ميكروتك"
    val routerIp = connectedState?.ipAddress ?: ""

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                            modifier = Modifier.size(38.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Router,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        Column {
                            Text(
                                text = routerTitle,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                            val bridgeOrigin = connectedState?.platformBridgeOrigin
                            if (workspaceScope.isSubUser) {
                                Text(
                                    text = "${workspaceScope.roleTemplate.titleAr} • ${workspaceScope.workspaceName.ifBlank { routerIp }}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1
                                )
                            } else if (bridgeOrigin != null) {
                                Text(
                                    text = "وسيط: ${bridgeOrigin.serverName}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1
                                )
                            } else if (routerIp.isNotBlank()) {
                                Text(
                                    text = routerIp,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                },
                actions = {
                    if (connectedState?.platformBridgeOrigin != null) {
                        FilledTonalButton(
                            onClick = { viewModel.returnToOriginPlatform() },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .height(36.dp)
                                .padding(end = 4.dp)
                                .testTag("btn_return_to_platform")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Public,
                                contentDescription = "العودة للمنصة",
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "للمنصة",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    if (pendingTasksCount > 0) {
                        IconButton(
                            onClick = { viewModel.processTaskQueueNow() },
                            enabled = !isProcessingQueue,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("pending_sync_tasks_badge")
                        ) {
                            BadgedBox(
                                badge = {
                                    Badge(
                                        containerColor = MaterialTheme.colorScheme.tertiary,
                                        contentColor = MaterialTheme.colorScheme.onTertiary
                                    ) {
                                        Text("$pendingTasksCount", fontSize = 9.sp)
                                    }
                                }
                            ) {
                                if (isProcessingQueue) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.tertiary
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.CloudUpload,
                                        contentDescription = "مزامنة $pendingTasksCount عملية مؤجلة",
                                        tint = MaterialTheme.colorScheme.tertiary
                                    )
                                }
                            }
                        }
                    }

                    IconButton(
                        onClick = {
                            viewModel.refreshData(forceLiveRefresh = true, forceHistorySync = true, notifyOnError = true)
                            viewModel.runHeartbeatCheck(silent = true)
                        },
                        modifier = Modifier.testTag("btn_top_refresh")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "تحديث البيانات",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }

                    if (updateCheckState is UpdateCheckState.UpdateAvailable) {
                        IconButton(onClick = { showUpdateDialog = true }) {
                            BadgedBox(badge = {
                                Badge { Text("!", fontSize = 10.sp) }
                            }) {
                                Icon(Icons.Default.SystemUpdate, "تحديث متاح", tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }

                    if (isOwnerAdmin) {
                        AdminDashboardTopBarButton(
                            pendingCount = pendingAdminCount,
                            onClick = { showAdminDashboard = true },
                            modifier = Modifier.padding(end = 4.dp)
                        )
                    }

                    CloudSyncTopBarChip(
                        syncUiState = cloudSyncState,
                        onClick = { showCloudSyncDialog = true },
                        modifier = Modifier.padding(end = 4.dp)
                    )

                    StatusPill(
                        text = when {
                            connectedState?.isSyncing == true -> "جاري المزامنة..."
                            connectedState?.isOffline == true -> "أوفلاين"
                            connectedState?.platformBridgeOrigin?.bridgeMethod == "SESSION_EXTRACTED" -> "جلسة منصة"
                            else -> "متصل"
                        },
                        type = when {
                            connectedState?.isSyncing == true -> StatusType.INFO
                            connectedState?.isOffline == true -> StatusType.WARNING
                            else -> StatusType.SUCCESS
                        },
                        modifier = Modifier.padding(end = 8.dp)
                    )
                }
            )
        }
    ) { innerPadding ->
        val context = LocalContext.current
        val notificationPermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { isGranted ->
            if (!isGranted) {
                viewModel.logApplicationError("PERMISSION", "تم رفض إذن التنبيهات، لن يظهر شريط تقدم التحديث في التنبيهات.")
            }
        }

        LaunchedEffect(updateCheckState) {
            if (updateCheckState is UpdateCheckState.UpdateAvailable && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                val permission = android.Manifest.permission.POST_NOTIFICATIONS
                if (androidx.core.content.ContextCompat.checkSelfPermission(context, permission) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    notificationPermissionLauncher.launch(permission)
                }
            }
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (connectedState?.isSyncing == true) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                )
            }
            // Trial / Expiring Soon Banner
            TrialOrExpiryBanner(
                licenseUiState = licenseUiState,
                onRequestActivationClick = { showRequestActivationDialog = true }
            )

            // Update Banner
            if (showUpdateBanner && updateCheckState is UpdateCheckState.UpdateAvailable) {
                val availableRelease = (updateCheckState as UpdateCheckState.UpdateAvailable).release
                UpdateBanner(
                    tagName = availableRelease.tagName,
                    isMinorUpdate = availableRelease.isMinorUpdate,
                    downloadState = updateDownloadState,
                    onUpdateClick = { showUpdateDialog = true },
                    onDismiss = { viewModel.dismissUpdateBanner() },
                    onStopDownload = { viewModel.cancelDownloadUpdate() }
                )
            }

            NavHost(
                navController = navController,
                startDestination = Screen.MainPager,
                modifier = Modifier.weight(1f),
                enterTransition = { fadeIn() + slideInHorizontally() },
                exitTransition = { fadeOut() + slideOutHorizontally() },
                popEnterTransition = { fadeIn() + slideInHorizontally() },
                popExitTransition = { fadeOut() + slideOutHorizontally() }
            ) {
                composable<Screen.MainPager> {
                    MainPagerContent(
                        viewModel = viewModel,
                        workspaceScope = workspaceScope,
                        activeUsersCount = activeUsers.size,
                        hasOfflineNodes = networkNodes.any { it.effectiveStatus == NodeStatus.OFFLINE },
                        onOpenBatchGenerator = { preselectedId ->
                            preselectedAgentIdForBatch = preselectedId
                            showBatchGeneratorDialog = true
                        },
                        onNavigateToPrintStudio = {
                            navController.navigate(Screen.VoucherPrint)
                        },
                        onOpenPrintScreen = { cards ->
                            viewModel.setPrintableCards(cards)
                            navController.navigate(Screen.VoucherPrint)
                        },
                        onOpenSessionDetail = { username ->
                            navController.navigate(Screen.UserSessionDetail(username))
                        },
                        onOpenAdminAudit = {
                            navController.navigate(Screen.AdminAudit)
                        },
                        onOpenAnalytics = { username, type ->
                            navController.navigate(Screen.UsageAnalytics(username, type))
                        },
                        onSignOut = onSignOut
                    )
                }
                composable<Screen.UsageAnalytics> { backStackEntry ->
                    val args = backStackEntry.toRoute<Screen.UsageAnalytics>()
                    UsageAnalyticsScreen(
                        username = args.username,
                        type = args.type,
                        viewModel = viewModel,
                        onBackClick = { navController.popBackStack() }
                    )
                }
                composable<Screen.AdminAudit> {
                    val adminUsers by viewModel.adminUsers.collectAsStateWithLifecycle()
                    val auditLogs by viewModel.auditLogs.collectAsStateWithLifecycle()
                    AdminAuditScreen(
                        adminUsers = adminUsers,
                        auditLogs = auditLogs,
                        onBackClick = { navController.popBackStack() },
                        onAddAdmin = { newAdmin -> viewModel.addAdminUser(newAdmin) }
                    )
                }
                composable<Screen.VoucherPrint> {
                    val printableCards by viewModel.printableCards.collectAsStateWithLifecycle()
                    val batchOptions by viewModel.printableBatchOptions.collectAsStateWithLifecycle()
                    val activeBatchKey by viewModel.selectedPrintableBatchKey.collectAsStateWithLifecycle()
                    val printableSerialMap by viewModel.printableSerialMap.collectAsStateWithLifecycle()
                    val stockActivationState by viewModel.stockActivationState.collectAsStateWithLifecycle()
                    VoucherPrintScreen(
                        cards = printableCards,
                        onBackClick = { navController.popBackStack() },
                        batchOptions = batchOptions,
                        activeBatchKey = activeBatchKey,
                        onSelectBatchCards = { batchCards, batchKey ->
                            viewModel.setPrintableCards(batchCards, batchKey)
                        },
                        onMarkPrinted = {
                            viewModel.markCurrentBatchAsPrinted()
                        },
                        serialMap = printableSerialMap,
                        stockActivationState = stockActivationState,
                        onActivatePendingCards = { onReady ->
                            viewModel.activatePrintableCardsOnRouter { activationResult ->
                                if (activationResult.failedCards.isEmpty()) {
                                    onReady()
                                }
                            }
                        }
                    )
                }
                composable<Screen.UserSessionDetail> { backStackEntry ->
                    val args = backStackEntry.toRoute<Screen.UserSessionDetail>()
                    val sessionHistory by viewModel.getLoginHistoryForUser(args.username).collectAsStateWithLifecycle(emptyList())
                    val subscriberProfile by viewModel.getSubscriberProfileFlow(args.username).collectAsStateWithLifecycle(null)
                    val activeUsersList by viewModel.activeUsers.collectAsStateWithLifecycle()
                    val userSessionsList by viewModel.userSessions.collectAsStateWithLifecycle()
                    val allCardsList by viewModel.cards.collectAsStateWithLifecycle()

                    val targetActive = activeUsersList.find { it.user.equals(args.username, ignoreCase = true) }
                    val targetArchived = userSessionsList.find { it.username.equals(args.username, ignoreCase = true) }
                    val targetCard = allCardsList.find { it.name.equals(args.username, ignoreCase = true) }

                    val userSessionRecord = if (targetActive != null) {
                        com.example.data.model.UserSessionRecord(
                            id = targetActive.id,
                            username = targetActive.user,
                            ipAddress = targetActive.address,
                            macAddress = targetActive.macAddress,
                            duration = targetActive.uptime,
                            bytesIn = targetActive.bytesIn,
                            bytesOut = targetActive.bytesOut,
                            isOnline = true,
                            profile = targetActive.serverName
                        )
                    } else if (targetArchived != null) {
                        targetArchived
                    } else if (targetCard != null) {
                        com.example.data.model.UserSessionRecord(
                            id = targetCard.id,
                            username = targetCard.name,
                            ipAddress = "غير متصل",
                            macAddress = "غير مسجل",
                            duration = targetCard.uptime.ifBlank { "0s" },
                            bytesIn = targetCard.bytesIn,
                            bytesOut = targetCard.bytesOut,
                            totalBytes = targetCard.bytesIn + targetCard.bytesOut,
                            isOnline = false,
                            profile = targetCard.profile,
                            price = targetCard.price,
                            comment = targetCard.comment.ifBlank { "كرت جاهز للبيع" }
                        )
                    } else {
                        com.example.data.model.UserSessionRecord(
                            id = "card_${args.username}",
                            username = args.username,
                            ipAddress = "غير متصل",
                            macAddress = "غير مسجل",
                            duration = "0s",
                            isOnline = false,
                            comment = "تفاصيل الكرت"
                        )
                    }

                    UserSessionDetailScreen(
                        session = userSessionRecord,
                        subscriberProfile = subscriberProfile,
                        loginHistory = sessionHistory,
                        onBackClick = { navController.popBackStack() },
                        onKickUser = {
                            if (targetActive != null) {
                                viewModel.kickUser(targetActive)
                            }
                            navController.popBackStack()
                        },
                        onOpenAnalytics = { type ->
                            navController.navigate(Screen.UsageAnalytics(args.username, type))
                        },
                        onRefresh = { viewModel.refreshData(forceLiveRefresh = true, notifyOnError = true) }
                    )
                }
            }
        }
    }

    if (showBatchGeneratorDialog) {
        val suggestedSerialStart = remember(allCards) {
            com.example.data.util.VoucherSerialEngine.suggestNextStartSerial(allCards)
        }
        VoucherBatchDialog(
            profiles = profiles,
            posAgents = posAgents,
            preselectedAgentId = preselectedAgentIdForBatch,
            suggestedSerialStart = suggestedSerialStart,
            onDismiss = {
                showBatchGeneratorDialog = false
                preselectedAgentIdForBatch = 0L
            },
            onGenerate = { config ->
                viewModel.generateBatch(config)
            },
            onAddSingleCard = { card, agentId, agentName, discount ->
                viewModel.addSingleCard(card, agentId, agentName, discount)
            }
        )
    }

    if (showWelcomeDialog) {
        WelcomeDialog(
            routerTitle = routerTitle,
            routerIp = routerIp,
            activeUsersCount = activeUsers.size,
            cardsCount = allCards.size,
            onDismiss = { showWelcomeDialog = false }
        )
    }

    val autoUpdateMinor by viewModel.autoUpdateMinorReleases.collectAsStateWithLifecycle()
    if (showUpdateDialog) {
        val checkState = updateCheckState
        if (checkState is UpdateCheckState.UpdateAvailable) {
            val context = LocalContext.current
            AppUpdateDialog(
                release = checkState.release,
                currentVersion = viewModel.currentAppVersion,
                downloadState = updateDownloadState,
                autoUpdateMinorReleases = autoUpdateMinor,
                onToggleAutoUpdateMinor = { viewModel.setAutoUpdateMinorReleases(it) },
                onDownloadAndInstall = { url ->
                    viewModel.downloadAndInstallUpdate(context, url)
                    showUpdateDialog = false
                },
                onInstallDownloaded = { file ->
                    viewModel.installDownloadedApk(context, file)
                },
                onDismiss = { showUpdateDialog = false },
                onPauseDownload = { viewModel.cancelDownloadUpdate() }
            )
        }
    }

    val conflictState by viewModel.conflictPromptState.collectAsStateWithLifecycle()
    conflictState?.let { conflict ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissConflictPrompt(keepLocal = true) },
            shape = RoundedCornerShape(18.dp),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    Text("تنبيه تعارض بيانات (${conflict.recordType})", fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("تم اكتشاف اختلاف بين التعديل المحلي والبيانات الحالية في الراوتر للنقطة (${conflict.recordName}):")
                    Text("• التعديل المحلي: ${conflict.localValue}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text("• بيانات الراوتر: ${conflict.remoteValue}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                    Text("أي القيمتين تريد الاحتفاظ به وتطبيقها؟")
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.dismissConflictPrompt(keepLocal = true) },
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("الاحتفاظ بالتعديل المحلي")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { viewModel.dismissConflictPrompt(keepLocal = false) },
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("تطبيق بيانات الراوتر")
                }
            }
        )
    }
    if (showCloudSyncDialog) {
        CloudSyncStatusDialog(
            syncUiState = cloudSyncState,
            onSyncNow = { viewModel.syncCloudNow() },
            onSignOut = onSignOut,
            onSignedInSuccess = { showCloudSyncDialog = false },
            onDismiss = { showCloudSyncDialog = false },
            licenseUiState = licenseUiState,
            isOwnerAdmin = isOwnerAdmin,
            onOpenRequestActivation = { showRequestActivationDialog = true },
            onOpenAdminDashboard = { showAdminDashboard = true }
        )
    }

    if (showRequestActivationDialog) {
        RequestActivationDialog(
            licenseUiState = licenseUiState,
            onSubmitRequest = { plan, phone, note ->
                viewModel.submitActivationRequest(plan, phone, note)
            },
            onDismiss = { showRequestActivationDialog = false }
        )
    }

    if (showAdminDashboard && isOwnerAdmin) {
        AdminSubscriptionsDialog(
            subscriptions = adminSubscriptions,
            onApproveOrExtend = { targetUid, days, label, adminNote, extendIfActive ->
                viewModel.adminApproveOrExtendSubscription(targetUid, days, label, adminNote, extendIfActive)
            },
            onRejectRequest = { targetUid, adminNote ->
                viewModel.adminRejectSubscriptionRequest(targetUid, adminNote)
            },
            onSetSuspended = { targetUid, suspended, adminNote ->
                viewModel.adminSetUserSuspended(targetUid, suspended, adminNote)
            },
            onGrantFreshTrial = { targetUid, days, adminNote ->
                viewModel.adminGrantFreshTrial(targetUid, days, adminNote)
            },
            onDismiss = { showAdminDashboard = false }
        )
    }
}

@Composable
fun MainPagerContent(
    viewModel: MainViewModel,
    workspaceScope: WorkspaceSessionScope,
    activeUsersCount: Int,
    hasOfflineNodes: Boolean,
    onOpenBatchGenerator: (Long) -> Unit,
    onNavigateToPrintStudio: () -> Unit,
    onOpenPrintScreen: (List<com.example.data.model.HotspotCard>) -> Unit,
    onOpenSessionDetail: (String) -> Unit,
    onOpenAdminAudit: () -> Unit,
    onOpenAnalytics: (String, String) -> Unit,
    onSignOut: () -> Unit = {}
) {
    val visibleTabs = remember(workspaceScope) {
        if (!workspaceScope.isSubUser) {
            listOf(
                MainTab.DASHBOARD,
                MainTab.ACTIVE_USERS,
                MainTab.CARDS,
                MainTab.POS_AGENTS,
                MainTab.TEAM,
                MainTab.PROFILES,
                MainTab.NODES,
                MainTab.TOOLS,
                MainTab.FINANCE,
                MainTab.LOGS
            )
        } else {
            buildList {
                if (workspaceScope.hasPermission(WorkspacePermission.VIEW_DASHBOARD)) add(MainTab.DASHBOARD)
                add(MainTab.MY_CASHBOX)
                if (workspaceScope.hasPermission(WorkspacePermission.VIEW_ACTIVE_USERS)) add(MainTab.ACTIVE_USERS)
                if (workspaceScope.hasPermission(WorkspacePermission.VIEW_CARDS)) add(MainTab.CARDS)
                if (workspaceScope.hasPermission(WorkspacePermission.MANAGE_POS)) add(MainTab.POS_AGENTS)
                if (workspaceScope.hasPermission(WorkspacePermission.MANAGE_TEAM)) add(MainTab.TEAM)
                if (workspaceScope.hasPermission(WorkspacePermission.MANAGE_PROFILES)) add(MainTab.PROFILES)
                if (workspaceScope.hasPermission(WorkspacePermission.VIEW_NODES)) add(MainTab.NODES)
                if (workspaceScope.hasPermission(WorkspacePermission.USE_TOOLS)) add(MainTab.TOOLS)
                if (workspaceScope.hasPermission(WorkspacePermission.VIEW_FINANCE)) add(MainTab.FINANCE)
                if (workspaceScope.hasPermission(WorkspacePermission.VIEW_DASHBOARD) ||
                    workspaceScope.hasPermission(WorkspacePermission.USE_TOOLS)
                ) {
                    add(MainTab.LOGS)
                }
            }
        }
    }

    val pagerState = rememberPagerState(initialPage = 0) { visibleTabs.size }
    val scope = rememberCoroutineScope()
    val tabScrollState = rememberScrollState()
    var showDashboardPrintDialog by remember { mutableStateOf(false) }

    LaunchedEffect(visibleTabs.size) {
        if (pagerState.currentPage >= visibleTabs.size && visibleTabs.isNotEmpty()) {
            pagerState.scrollToPage(0)
        }
    }

    fun navigateToTab(target: MainTab) {
        val targetIndex = visibleTabs.indexOf(target)
        if (targetIndex >= 0) {
            scope.launch {
                pagerState.animateScrollToPage(targetIndex)
            }
        }
    }

    // Smoothly scroll the floating dock so that the selected tab is always in view and sync fresh data
    LaunchedEffect(pagerState.currentPage, visibleTabs) {
        val totalTabs = visibleTabs.size
        if (totalTabs > 1 && tabScrollState.maxValue > 0) {
            val clampedPage = pagerState.currentPage.coerceIn(0, totalTabs - 1)
            val targetScroll = (tabScrollState.maxValue.toFloat() * (clampedPage.toFloat() / (totalTabs - 1).toFloat())).toInt()
            tabScrollState.animateScrollTo(targetScroll)
        }
        val currentTab = visibleTabs.getOrNull(pagerState.currentPage)
        when (currentTab) {
            MainTab.NODES -> {
                viewModel.refreshData(forceLiveRefresh = true)
                viewModel.runHeartbeatCheck(silent = true)
            }
            MainTab.ACTIVE_USERS, MainTab.CARDS, MainTab.PROFILES, MainTab.DASHBOARD, MainTab.TOOLS, MainTab.FINANCE -> {
                viewModel.refreshData(forceLiveRefresh = true)
            }
            else -> {}
        }
    }

    // BackHandler: if not on first tab (page 0), return smoothly
    BackHandler(enabled = pagerState.currentPage != 0) {
        scope.launch {
            pagerState.animateScrollToPage(0)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            beyondViewportPageCount = 1
        ) { page ->
            when (visibleTabs.getOrNull(page) ?: MainTab.MY_CASHBOX) {
                MainTab.DASHBOARD -> DashboardScreen(
                    viewModel = viewModel,
                    onNavigateToActiveUsers = { navigateToTab(MainTab.ACTIVE_USERS) },
                    onNavigateToCards = { navigateToTab(MainTab.CARDS) },
                    onNavigateToProfiles = { navigateToTab(MainTab.PROFILES) },
                    onNavigateToNodes = { navigateToTab(MainTab.NODES) },
                    onOpenBatchGenerator = { onOpenBatchGenerator(0L) },
                    onOpenPrintScreen = {
                        showDashboardPrintDialog = true
                    },
                    onNavigateToFinance = { navigateToTab(MainTab.FINANCE) },
                    modifier = Modifier.padding(bottom = 78.dp)
                )
                MainTab.MY_CASHBOX -> MemberCashboxScreen(
                    viewModel = viewModel,
                    modifier = Modifier.padding(bottom = 78.dp)
                )
                MainTab.ACTIVE_USERS -> ActiveUsersScreen(
                    viewModel = viewModel,
                    onOpenSessionDetail = { session ->
                        onOpenSessionDetail(session.username)
                    },
                    onOpenAnalytics = { username, type ->
                        onOpenAnalytics(username, type)
                    },
                    modifier = Modifier.padding(bottom = 78.dp)
                )
                MainTab.CARDS -> CardsScreen(
                    viewModel = viewModel,
                    onOpenBatchGenerator = {
                        onOpenBatchGenerator(0L)
                    },
                    onOpenPrintScreen = { onNavigateToPrintStudio() },
                    onOpenSessionDetail = { session ->
                        onOpenSessionDetail(session.username)
                    },
                    onOpenAnalytics = { username, type ->
                        onOpenAnalytics(username, type)
                    },
                    modifier = Modifier.padding(bottom = 78.dp)
                )
                MainTab.POS_AGENTS -> PosAgentsScreen(
                    viewModel = viewModel,
                    onOpenBatchGeneratorForAgent = { agent ->
                        onOpenBatchGenerator(agent.id)
                    },
                    modifier = Modifier.padding(bottom = 78.dp)
                )
                MainTab.TEAM -> TeamManagementScreen(
                    viewModel = viewModel,
                    modifier = Modifier.padding(bottom = 78.dp)
                )
                MainTab.PROFILES -> ProfilesScreen(
                    viewModel = viewModel,
                    modifier = Modifier.padding(bottom = 78.dp)
                )
                MainTab.NODES -> NetworkNodesScreen(
                    viewModel = viewModel,
                    modifier = Modifier.padding(bottom = 78.dp)
                )
                MainTab.TOOLS -> NetworkToolsScreen(
                    viewModel = viewModel,
                    onOpenSystemEventLog = { navigateToTab(MainTab.LOGS) },
                    onOpenAdminAudit = onOpenAdminAudit,
                    modifier = Modifier.padding(bottom = 78.dp)
                )
                MainTab.FINANCE -> FinanceAnalyticsScreen(
                    viewModel = viewModel,
                    onNavigateToCards = { navigateToTab(MainTab.CARDS) },
                    onNavigateToPosAgents = { navigateToTab(MainTab.POS_AGENTS) },
                    onSignOut = onSignOut,
                    modifier = Modifier.padding(bottom = 78.dp)
                )
                MainTab.LOGS -> SystemEventLogScreen(
                    viewModel = viewModel,
                    onBackClick = {
                        scope.launch { pagerState.animateScrollToPage(0) }
                    },
                    modifier = Modifier.padding(bottom = 78.dp)
                )
            }
        }

        // Floating Bottom Navigation Dock with Neon / Glowing Effect
        FloatingBottomNavigationDock(
            visibleTabs = visibleTabs,
            pagerState = pagerState,
            tabScrollState = tabScrollState,
            activeUsersCount = activeUsersCount,
            hasOfflineNodes = hasOfflineNodes,
            onTabSelected = { index ->
                scope.launch {
                    pagerState.animateScrollToPage(index)
                }
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }

    if (showDashboardPrintDialog) {
        val allCards by viewModel.cards.collectAsStateWithLifecycle()
        val batchOptions by viewModel.printableBatchOptions.collectAsStateWithLifecycle()
        var pendingBatchKey by remember { mutableStateOf<String?>(null) }
        com.example.ui.components.PrintSelectionDialog(
            allCards = allCards,
            batchOptions = batchOptions,
            onDismiss = { showDashboardPrintDialog = false },
            onBatchSelectedForPrint = { key -> pendingBatchKey = key },
            onConfirmSelection = { selectedCards ->
                viewModel.setPrintableCards(selectedCards, pendingBatchKey)
                showDashboardPrintDialog = false
                onNavigateToPrintStudio()
            }
        )
    }
}

@Composable
fun FloatingBottomNavigationDock(
    visibleTabs: List<MainTab>,
    pagerState: PagerState,
    tabScrollState: androidx.compose.foundation.ScrollState,
    activeUsersCount: Int,
    hasOfflineNodes: Boolean,
    onTabSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(58.dp)
            .shadow(
                elevation = 16.dp,
                shape = RoundedCornerShape(29.dp),
                spotColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                ambientColor = MaterialTheme.colorScheme.surfaceTint.copy(alpha = 0.2f)
            ),
        shape = RoundedCornerShape(29.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
        border = BorderStroke(
            1.2.dp,
            Brush.horizontalGradient(
                listOf(
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f),
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                )
            )
        ),
        tonalElevation = 6.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .horizontalScroll(tabScrollState)
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            visibleTabs.forEachIndexed { index, tab ->
                val isSelected = pagerState.currentPage == index

                val activeBackground = Brush.horizontalGradient(
                    listOf(
                        MaterialTheme.colorScheme.primary,
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                    )
                )

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(22.dp))
                        .then(
                            if (isSelected) {
                                Modifier
                                    .background(activeBackground)
                                    .shadow(
                                        elevation = 6.dp,
                                        shape = RoundedCornerShape(22.dp),
                                        spotColor = MaterialTheme.colorScheme.primary
                                    )
                            } else {
                                Modifier.background(Color.Transparent)
                            }
                        )
                        .clickable { onTabSelected(index) }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                        .testTag("floating_tab_${tab.name.lowercase()}"),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(contentAlignment = Alignment.TopEnd) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.title,
                                modifier = Modifier.size(18.dp),
                                tint = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                            )
                            if (tab == MainTab.ACTIVE_USERS && activeUsersCount > 0) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .offset(x = 2.dp, y = (-2).dp)
                                        .clip(CircleShape)
                                        .background(if (isSelected) Color(0xFFFFEB3B) else StatusErrorRed)
                                )
                            } else if (tab == MainTab.NODES && hasOfflineNodes) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .offset(x = 2.dp, y = (-2).dp)
                                        .clip(CircleShape)
                                        .background(StatusErrorRed)
                                )
                            }
                        }

                        Text(
                            text = tab.title,
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.Medium,
                            color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun WelcomeDialog(
    routerTitle: String,
    routerIp: String,
    activeUsersCount: Int,
    cardsCount: Int,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        icon = {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(StatusActiveGreenBg),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.CheckCircle, null, tint = StatusActiveGreen, modifier = Modifier.size(32.dp))
            }
        },
        title = { Text("تم الاتصال بنجاح!", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("متصل بـ $routerTitle ($routerIp)")
                Text("المستخدمون النشطون: $activeUsersCount")
                Text("الكروت المتاحة: $cardsCount")
            }
        },
        confirmButton = {
            Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text("بدء الاستخدام")
            }
        }
    )
}
