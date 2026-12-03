package com.example.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Login
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.CachedPortalMeta
import com.example.data.local.RouterCacheManager
import com.example.data.local.RouterCacheSummary
import com.example.data.local.WebPortalCacheManager
import com.example.data.model.ConnectionState
import com.example.data.model.RouterConnectionConfig
import com.example.data.model.UpdateCheckState
import com.example.data.network.NetworkUtils
import com.example.data.network.RouterConnectionParser
import com.example.ui.components.AppUpdateDialog
import com.example.ui.components.StatusPill
import com.example.ui.components.StatusType
import com.example.ui.components.UpdateBanner
import com.example.ui.theme.RouterBlue
import com.example.ui.theme.StatusActiveGreen
import com.example.ui.viewmodel.MainViewModel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectRouterScreen(
    viewModel: MainViewModel,
    onSignOut: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val localNetwork by viewModel.localNetworkInfo.collectAsStateWithLifecycle()
    val discoveredRouter by viewModel.discoveredRouter.collectAsStateWithLifecycle()
    val isDiscovering by viewModel.isDiscovering.collectAsStateWithLifecycle()
    val savedRouters by viewModel.savedRouters.collectAsStateWithLifecycle()
    val fallbackWebPortalUrl by viewModel.fallbackWebPortalUrl.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val updateCheckState by viewModel.updateCheckState.collectAsStateWithLifecycle()
    val updateDownloadState by viewModel.updateDownloadState.collectAsStateWithLifecycle()
    val showUpdateBanner by viewModel.showUpdateBanner.collectAsStateWithLifecycle()
    val cloudSyncState by viewModel.cloudSyncUiState.collectAsStateWithLifecycle()
    val licenseUiState by viewModel.licenseUiState.collectAsStateWithLifecycle()
    val workspaceScope by viewModel.workspaceScope.collectAsStateWithLifecycle()
    val isOwnerAdmin by viewModel.isOwnerAdmin.collectAsStateWithLifecycle()
    val adminSubscriptions by viewModel.adminSubscriptions.collectAsStateWithLifecycle()
    val pendingAdminCount by viewModel.pendingAdminCount.collectAsStateWithLifecycle()
    var showUpdateDialog by remember { mutableStateOf(false) }
    var showCloudSyncDialog by remember { mutableStateOf(false) }
    var showRequestActivationDialog by remember { mutableStateOf(false) }
    var showAdminDashboard by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    val visibleSavedRouters = remember(savedRouters, workspaceScope) {
        if (workspaceScope.isSubUser) {
            savedRouters.filter { workspaceScope.isRouterAllowed(it.ipAddress) }
        } else {
            savedRouters
        }
    }
    val canEditRouters = !workspaceScope.isSubUser || workspaceScope.hasPermission(com.example.data.cloud.WorkspacePermission.EDIT_ROUTER)

    val formPrefs = remember(context) {
        context.getSharedPreferences("netmanager_connect_form_prefs", Context.MODE_PRIVATE)
    }

    // Credentials (remembered cleanly across launches)
    var rememberCredentials by remember {
        mutableStateOf(formPrefs.getBoolean("remember_credentials", true))
    }
    var username by remember { mutableStateOf(formPrefs.getString("username", "admin") ?: "admin") }
    var password by remember {
        mutableStateOf(
            if (formPrefs.getBoolean("remember_credentials", true)) {
                formPrefs.getString("saved_password", "") ?: ""
            } else {
                ""
            }
        )
    }
    var isPasswordVisible by remember { mutableStateOf(false) }

    // Two clean modes ONLY:
    // 1) false (default): Auto MikroTik Network Connection -> connects natively into our app (NEVER opens browser)
    // 2) true: Custom Server / Domain / Platform -> custom IP, domain, URL, or subscribed intermediary web platform
    var isCustomPlatformMode by remember {
        val migratedV3 = formPrefs.getBoolean("two_mode_default_v3", false)
        val initialCustom = if (!migratedV3) {
            false
        } else {
            formPrefs.getBoolean("use_custom_platform_mode_v3", false)
        }
        mutableStateOf(initialCustom)
    }
    var preferWebPlatformBrowser by remember {
        mutableStateOf(formPrefs.getBoolean("prefer_web_platform_browser", false))
    }
    var showAdvancedSettings by remember { mutableStateOf(false) }
    var manualIp by remember { mutableStateOf(formPrefs.getString("manual_ip", "") ?: "") }
    var autoIpOverride by remember { mutableStateOf(formPrefs.getString("auto_ip_override", "") ?: "") }
    var autoCustomPortText by remember { mutableStateOf(formPrefs.getString("auto_custom_port_text", "") ?: "") }
    var autoCustomUseHttps by remember { mutableStateOf(formPrefs.getBoolean("auto_custom_https", false)) }
    var manualPort by remember { mutableIntStateOf(formPrefs.getInt("manual_port", 443)) }
    var manualPortText by remember { mutableStateOf(formPrefs.getInt("manual_port", 443).toString()) }
    var manualUseHttps by remember { mutableStateOf(formPrefs.getBoolean("manual_https", true)) }
    var manualPreferredPath by remember { mutableStateOf<String?>(formPrefs.getString("manual_path", null)) }
    var manualRouterName by remember { mutableStateOf(formPrefs.getString("manual_name", "") ?: "") }

    // Pre-fill saved username/password if blank on launch
    LaunchedEffect(savedRouters) {
        val latestRouter = savedRouters.firstOrNull()
        if (latestRouter != null && rememberCredentials && password.isBlank() && latestRouter.password.isNotBlank()) {
            val match = savedRouters.firstOrNull {
                username.isBlank() || it.username.equals(username, ignoreCase = true)
            } ?: latestRouter
            if (username.isBlank() || username == "admin") {
                username = match.username
            }
            if (match.password.isNotBlank()) {
                password = match.password
            }
        }
    }

    LaunchedEffect(
        username,
        password,
        rememberCredentials,
        isCustomPlatformMode,
        preferWebPlatformBrowser,
        manualIp,
        autoIpOverride,
        autoCustomPortText,
        autoCustomUseHttps,
        manualPort,
        manualUseHttps,
        manualPreferredPath,
        manualRouterName
    ) {
        formPrefs.edit()
            .putString("username", username)
            .putBoolean("remember_credentials", rememberCredentials)
            .putString("saved_password", if (rememberCredentials) password else "")
            .putBoolean("use_custom_platform_mode_v3", isCustomPlatformMode)
            .putBoolean("two_mode_default_v3", true)
            .putBoolean("prefer_web_platform_browser", preferWebPlatformBrowser)
            .putString("manual_ip", manualIp)
            .putString("auto_ip_override", autoIpOverride)
            .putString("auto_custom_port_text", autoCustomPortText)
            .putBoolean("auto_custom_https", autoCustomUseHttps)
            .putInt("manual_port", manualPort)
            .putBoolean("manual_https", manualUseHttps)
            .putString("manual_path", manualPreferredPath)
            .putString("manual_name", manualRouterName)
            .apply()
    }

    fun applySmartPaste(rawText: String, showFeedback: Boolean = true): Boolean {
        val parsed = RouterConnectionParser.parseSmartCredentialsPaste(rawText) ?: return false
        val extractedFields = listOfNotNull(parsed.host, parsed.username, parsed.password).size
        val isMultiLineOrBatch = rawText.contains('\n') || extractedFields >= 2
        if (!isMultiLineOrBatch && parsed.host == null) return false

        parsed.host?.let { extractedHost ->
            manualIp = extractedHost
            manualPreferredPath = parsed.path
            isCustomPlatformMode = true
            val resolvedPort = parsed.port ?: if (parsed.useHttps == true) 443 else manualPort
            if (parsed.port != null || parsed.useHttps == true) {
                manualPort = resolvedPort
                manualPortText = resolvedPort.toString()
            }
            if (parsed.useHttps != null) {
                manualUseHttps = parsed.useHttps
            }
            val isWebScheme = rawText.contains("http://", ignoreCase = true) ||
                rawText.contains("https://", ignoreCase = true) ||
                extractedHost.contains("apluswifi.com", ignoreCase = true)
            if (isWebScheme && parsed.port !in listOf(8728, 8729)) {
                preferWebPlatformBrowser = true
            }
            viewModel.probeCustomHost(extractedHost, parsed.port, showToast = false)
        }
        parsed.username?.let { username = it }
        parsed.password?.let { password = it }

        if (showFeedback) {
            val summaryParts = buildList {
                parsed.host?.let { add("السيرفر: $it") }
                parsed.username?.let { add("المستخدم: $it") }
                if (!parsed.password.isNullOrBlank()) add("كلمة المرور ✓")
            }
            if (summaryParts.isNotEmpty()) {
                scope.launch {
                    snackbarHostState.showSnackbar("تم استخراج البيانات تلقائياً: ${summaryParts.joinToString(" • ")}")
                }
            }
        }
        return true
    }

    LaunchedEffect(Unit) {
        viewModel.toastEvent.collectLatest { message ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.checkLocalNetwork(context)
        viewModel.refreshCachedSnapshot(context)
    }

    val autoDetectedIp = discoveredRouter?.ip?.ifBlank { null }
        ?: localNetwork.gatewayIp?.ifBlank { null }
        ?: ""
    val autoDetectedApiPort = discoveredRouter?.port?.takeIf {
        it in listOf(8728, 8729, 8727, 8730, 8292, 8777, 8828, 8726, 8028, 8128, 80, 443, 8080, 8443)
    } ?: 8728
    val autoDetectedApiHttps = autoDetectedApiPort in listOf(8729, 443, 8443)

    val parsedAutoCustomPort = autoCustomPortText.trim().toIntOrNull()?.takeIf { it in 1..65535 }
    val normalizedAutoOverride = remember(autoIpOverride) { RouterConnectionParser.normalizeHostInput(autoIpOverride) }
    val resolvedAutoIp = normalizedAutoOverride.host.ifBlank { autoDetectedIp }
    val resolvedAutoPort = normalizedAutoOverride.explicitPort ?: parsedAutoCustomPort ?: autoDetectedApiPort
    val resolvedAutoHttps = normalizedAutoOverride.inferredHttps ?: if (parsedAutoCustomPort != null) autoCustomUseHttps else autoDetectedApiHttps

    val normalizedManual = remember(manualIp) { RouterConnectionParser.normalizeHostInput(manualIp) }
    val activeIp = if (isCustomPlatformMode) {
        normalizedManual.host.ifBlank { manualIp.trim() }
    } else {
        resolvedAutoIp
    }
    val activePort = if (isCustomPlatformMode) {
        normalizedManual.explicitPort ?: manualPort
    } else {
        resolvedAutoPort
    }
    val activeHttps = if (isCustomPlatformMode) {
        normalizedManual.inferredHttps ?: manualUseHttps
    } else {
        resolvedAutoHttps
    }
    val hasActiveAdvancedCustomization = manualRouterName.isNotBlank() ||
        (!isCustomPlatformMode && (parsedAutoCustomPort != null || autoIpOverride.isNotBlank() || autoCustomUseHttps)) ||
        (isCustomPlatformMode && manualPort != 443)

    val currentLicenseState = licenseUiState
    val showLicenseBanner = currentLicenseState is com.example.data.cloud.LicenseUiState.TrialActive ||
        (currentLicenseState is com.example.data.cloud.LicenseUiState.SubscriptionActive &&
            currentLicenseState.remainingMs <= 3L * com.example.data.cloud.MILLIS_PER_DAY)

    val bannerTargetIndex = remember(workspaceScope.isSubUser, showLicenseBanner, showUpdateBanner, updateCheckState) {
        var idx = 1 // top spacer
        if (workspaceScope.isSubUser) idx++
        if (showLicenseBanner) idx++
        if (showUpdateBanner && updateCheckState is UpdateCheckState.UpdateAvailable) idx++
        idx++ // network hero card
        idx
    }

    LaunchedEffect(connectionState) {
        if (connectionState is ConnectionState.Error || connectionState is ConnectionState.Verifying) {
            runCatching { listState.animateScrollToItem(bannerTargetIndex) }
        }
    }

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
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Router,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        Column {
                            Text(
                                text = "مدير شبكات ميكروتك",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (!isCustomPlatformMode) {
                                    "الاتصال التلقائي بالراوتر • داخل النظام"
                                } else {
                                    "دومين / منصة مخصصة (IP أو وسيط)"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                actions = {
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

                    IconButton(
                        onClick = { viewModel.refreshDiscovery(context, showToast = true) },
                        enabled = !isDiscovering,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("refresh_discovery_btn")
                    ) {
                        if (isDiscovering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "فحص وتحديث الشبكة",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    if (updateCheckState is UpdateCheckState.UpdateAvailable) {
                        IconButton(
                            onClick = { showUpdateDialog = true },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("btn_connect_screen_update_badge")
                        ) {
                            BadgedBox(badge = {
                                Badge(containerColor = MaterialTheme.colorScheme.error) {
                                    Text("تحديث", fontSize = 9.sp)
                                }
                            }) {
                                Icon(
                                    imageVector = Icons.Default.SystemUpdate,
                                    contentDescription = "تحديث جديد متاح",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    Box {
                        IconButton(
                            onClick = { showOverflowMenu = true },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("connect_overflow_menu_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = "خيارات إضافية",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        DropdownMenu(
                            expanded = showOverflowMenu,
                            onDismissRequest = { showOverflowMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("دخول تجريبي فوري (Demo)") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.PlayArrow,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    val demoConfig = RouterConnectionConfig(
                                        name = "راوتر تجريبي (Demo MikroTik)",
                                        ipAddress = activeIp,
                                        port = activePort,
                                        username = username,
                                        password = password,
                                        useHttps = false,
                                        isDemoMode = true
                                    )
                                    viewModel.connectToRouter(demoConfig, saveToFavorites = false)
                                },
                                modifier = Modifier.testTag("demo_mode_menu_item")
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item { Spacer(modifier = Modifier.height(2.dp)) }

            if (workspaceScope.isSubUser) {
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("connect_workspace_member_banner"),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "مساحة عمل: ${workspaceScope.workspaceName.ifBlank { "فريق الشبكة" }}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "دورك: ${workspaceScope.roleTemplate.titleAr} • ${workspaceScope.permissions.size} صلاحية مفعّلة",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                val netDue = workspaceScope.netCustodyDue
                                if (netDue > 0.0 || workspaceScope.assignedCardsCount > 0) {
                                    Text(
                                        text = "حصتك: ${workspaceScope.assignedCardsCount - workspaceScope.soldCardsCount} كرت متاح • العهدة: ${netDue.toInt()}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = RouterBlue
                                    )
                                }
                            }
                            StatusPill(
                                text = if (workspaceScope.allowedRouterKeys.contains("*")) "كل الراوترات" else "${visibleSavedRouters.size} راوتر مسموح",
                                type = StatusType.INFO
                            )
                        }
                    }
                }
            }

            if (showLicenseBanner) {
                item {
                    TrialOrExpiryBanner(
                        licenseUiState = licenseUiState,
                        onRequestActivationClick = { showRequestActivationDialog = true }
                    )
                }
            }

            if (showUpdateBanner && updateCheckState is UpdateCheckState.UpdateAvailable) {
                val updateState = updateCheckState as UpdateCheckState.UpdateAvailable
                item {
                    UpdateBanner(
                        tagName = updateState.release.tagName,
                        isMinorUpdate = updateState.release.isMinorUpdate,
                        downloadState = updateDownloadState,
                        onUpdateClick = { showUpdateDialog = true },
                        onDismiss = { viewModel.dismissUpdateBanner() },
                        onStopDownload = { viewModel.cancelDownloadUpdate() }
                    )
                }
            }

            // 1. Network Status Hero Card (Clean, Focused, Zero Clutter)
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("auto_discovered_router_card"),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (!isCustomPlatformMode) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.68f)
                        }
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.5.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .background(if (!isCustomPlatformMode) StatusActiveGreen else RouterBlue),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (!isCustomPlatformMode) Icons.Default.Router else Icons.Default.Language,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                                Column {
                                    Text(
                                        text = if (!isCustomPlatformMode) {
                                            "التعرف التلقائي على الميكروتك"
                                        } else {
                                            "سيرفر / دومين أو منصة مخصصة"
                                        },
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = if (!isCustomPlatformMode) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        }
                                    )
                                    Text(
                                        text = if (!isCustomPlatformMode) {
                                            "يجلب جميع البيانات إلى النظام مباشرةً بدون متصفح"
                                        } else {
                                            "للدخول عبر IP أو دومين أو المنصة المشترك بها"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            if (isDiscovering) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "جاري الفحص...",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            } else {
                                val hasDiscoveredApiPort = (discoveredRouter?.openPorts ?: emptyList()).any {
                                    it !in listOf(80, 443, 8080, 8443)
                                }
                                StatusPill(
                                    text = when {
                                        !isCustomPlatformMode && autoDetectedIp.isNotBlank() && discoveredRouter?.isReachable == true && hasDiscoveredApiPort ->
                                            "راوتر API جاهز"
                                        !isCustomPlatformMode && autoDetectedIp.isNotBlank() && discoveredRouter?.isReachable == true ->
                                            "منفذ ويب / REST"
                                        !isCustomPlatformMode && autoDetectedIp.isNotBlank() ->
                                            "تم رصد الشبكة"
                                        !isCustomPlatformMode ->
                                            "بانتظار الواي فاي"
                                        activeIp.isNotBlank() && discoveredRouter?.isCloudWebPortal == true ->
                                            "منصة / لوحة ويب"
                                        activeIp.isNotBlank() && discoveredRouter?.isReachable == true ->
                                            "سيرفر مستجيب"
                                        else ->
                                            "إدخال مخصص"
                                    },
                                    type = when {
                                        !isCustomPlatformMode && autoDetectedIp.isNotBlank() && (discoveredRouter?.isReachable != true || hasDiscoveredApiPort) -> StatusType.SUCCESS
                                        !isCustomPlatformMode && autoDetectedIp.isNotBlank() -> StatusType.INFO
                                        !isCustomPlatformMode -> StatusType.WARNING
                                        discoveredRouter?.isReachable == true -> StatusType.SUCCESS
                                        else -> StatusType.INFO
                                    }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (!isCustomPlatformMode) "عنوان الراوتر المكتشف:" else "السيرفر / المنصة المحددة:",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = activeIp.ifBlank {
                                            if (!isCustomPlatformMode) {
                                                "اتصل بشبكة واي فاي الراوتر أو اختر «دومين / منصة مخصصة»"
                                            } else {
                                                "أدخل IP أو الدومين في الحقل بالأسفل"
                                            }
                                        },
                                        style = MaterialTheme.typography.titleMedium,
                                        fontFamily = if (activeIp.isNotBlank()) FontFamily.Monospace else FontFamily.Default,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = if (activeIp.isNotBlank()) 14.sp else 11.sp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }

                                if (activeIp.isNotBlank()) {
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            text = "المسار:",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = if (!isCustomPlatformMode) {
                                                when (activePort) {
                                                    80, 8080 -> "REST / Web ($activePort)"
                                                    443, 8443 -> "HTTPS REST ($activePort)"
                                                    else -> "API ($activePort)"
                                                }
                                            } else if (preferWebPlatformBrowser) {
                                                "متصفح المنصة"
                                            } else {
                                                "منفذ $activePort"
                                            },
                                            style = MaterialTheme.typography.labelMedium,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp,
                                            color = StatusActiveGreen
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = if (localNetwork.isConnectedToWifi) Icons.Default.Wifi else Icons.Default.SignalCellularAlt,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = localNetwork.wifiSsid ?: if (localNetwork.isConnectedToWifi) "شبكة Wi-Fi متصلة" else "بيانات الجوال / خارج Wi-Fi",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            Text(
                                text = "IP جهازك: ${localNetwork.deviceIp ?: "--"}",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Connection Progress & Error Cards
            item {
                AnimatedVisibility(visible = connectionState is ConnectionState.Verifying) {
                    val verifying = connectionState as? ConnectionState.Verifying
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)
                        )
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    strokeWidth = 2.5.dp
                                )
                                Text(
                                    text = verifying?.step ?: "جاري التحقق والمصادقة...",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            LinearProgressIndicator(
                                progress = { verifying?.progress ?: 0.5f },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(4.dp))
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = connectionState is ConnectionState.Error) {
                    val err = (connectionState as? ConnectionState.Error)?.message.orEmpty()
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.error),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Lock,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onError,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Text(
                                    text = "تعذر تسجيل الدخول والاتصال",
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            Surface(
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = err,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            Text(
                                text = if (!isCustomPlatformMode) {
                                    "• تأكد من اتصال الهاتف بنفس شبكة الواي فاي للراوتر، وصحة اسم المستخدم وكلمة المرور، وتفعيل خدمة API في الراوتر (IP -> Services)."
                                } else {
                                    "• تأكد من صحة عنوان الدومين أو الـ IP واسم المستخدم وكلمة المرور وتوفر الاتصال بالشبكة أو الإنترنت."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.9f),
                                lineHeight = 18.sp
                            )

                            Spacer(modifier = Modifier.height(12.dp))

                            // Optional WebFig / Web portal button when confirmed open while API port is disabled
                            if (!fallbackWebPortalUrl.isNullOrBlank()) {
                                Button(
                                    onClick = {
                                        viewModel.openWebPortal(
                                            url = fallbackWebPortalUrl!!,
                                            serverName = manualRouterName.ifBlank { activeIp },
                                            username = username.trim(),
                                            password = password
                                        )
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("open_fallback_web_portal_btn")
                                ) {
                                    Icon(Icons.Default.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (isCustomPlatformMode) {
                                            "فتح المنصة عبر المتصفح المدمج"
                                        } else {
                                            "فتح واجهة الراوتر (WebFig) كخيار بديل"
                                        },
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                            }

                            OutlinedButton(
                                onClick = {
                                    showAdvancedSettings = true
                                    scope.launch {
                                        runCatching { listState.animateScrollToItem(bannerTargetIndex + 1) }
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .testTag("open_advanced_from_error_btn"),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                                )
                            ) {
                                Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("فتح الخيارات المتقدمة (تغيير المنفذ / الاسم)", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            OutlinedButton(
                                onClick = { viewModel.refreshDiscovery(context, showToast = true) },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .testTag("retry_discovery_from_error_btn"),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                                )
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("إعادة فحص الشبكة والمحاولة", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // 2. Main Clean Login Card: Strictly 2 Clear Modes (Hidden for scoped sub-users without EDIT_ROUTER)
            if (canEditRouters) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                    ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "تسجيل الدخول",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = if (!isCustomPlatformMode) {
                                        "اتصال تلقائي بالميكروتك وجلب كل شيء للنظام"
                                    } else {
                                        "الاتصال عبر IP مخصص، دومين، أو منصة خارجية"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            if (isCustomPlatformMode) {
                                OutlinedButton(
                                    onClick = {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        val clipText = clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                        if (clipText.isBlank() || !applySmartPaste(clipText, showFeedback = true)) {
                                            scope.launch {
                                                snackbarHostState.showSnackbar("انسخ بيانات السيرفر أو الدومين أولاً ثم اضغط لصق ذكي")
                                            }
                                        }
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("smart_paste_button")
                                ) {
                                    Icon(Icons.Default.ContentPaste, contentDescription = "لصق ذكي من الحافظة", modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("لصق ذكي", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }

                        // Strictly Two Clear Connection Options (Zero Redundant IP-Direct Chip)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                onClick = {
                                    isCustomPlatformMode = false
                                    viewModel.refreshDiscovery(context, showToast = false)
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = if (!isCustomPlatformMode) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                },
                                border = BorderStroke(
                                    width = if (!isCustomPlatformMode) 1.5.dp else 1.dp,
                                    color = if (!isCustomPlatformMode) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    }
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("mode_auto_chip")
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Router,
                                        contentDescription = null,
                                        tint = if (!isCustomPlatformMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Text(
                                        text = "اتصال تلقائي بالميكروتك",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = if (!isCustomPlatformMode) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "في النظام • بدون متصفح",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                            }

                            Surface(
                                onClick = { isCustomPlatformMode = true },
                                shape = RoundedCornerShape(12.dp),
                                color = if (isCustomPlatformMode) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                },
                                border = BorderStroke(
                                    width = if (isCustomPlatformMode) 1.5.dp else 1.dp,
                                    color = if (isCustomPlatformMode) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    }
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("mode_custom_server_chip")
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Language,
                                        contentDescription = null,
                                        tint = if (isCustomPlatformMode) RouterBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Text(
                                        text = "دومين / منصة مخصصة",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isCustomPlatformMode) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "عبر IP أو دومين أو وسيط",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                            }
                        }

                        // Auto Mode Helper Notice when no Wi-Fi router gateway is detected yet
                        AnimatedVisibility(
                            visible = !isCustomPlatformMode && autoDetectedIp.isBlank(),
                            enter = fadeIn() + expandVertically(),
                            exit = fadeOut() + shrinkVertically()
                        ) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "لم يتم العثور على راوتر ميكروتك في الشبكة الحالية. تأكد من اتصالك بشبكة الواي فاي للراوتر أو اختر «دومين / منصة مخصصة».",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = { viewModel.refreshDiscovery(context, showToast = true) },
                                            enabled = !isDiscovering,
                                            modifier = Modifier
                                                .weight(1f)
                                                .minimumInteractiveComponentSize()
                                        ) {
                                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("فحص الشبكة", fontSize = 12.sp)
                                        }
                                        TextButton(
                                            onClick = { isCustomPlatformMode = true },
                                            modifier = Modifier
                                                .weight(1f)
                                                .minimumInteractiveComponentSize()
                                        ) {
                                            Text("دخول عبر IP / دومين", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }

                        // Custom Server / Domain / Platform Host Input (Visible ONLY in Option 2)
                        AnimatedVisibility(
                            visible = isCustomPlatformMode,
                            enter = fadeIn() + expandVertically(),
                            exit = fadeOut() + shrinkVertically()
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedTextField(
                                    value = manualIp,
                                    onValueChange = { input ->
                                        if (input.contains('\n') || input.contains("]:")) {
                                            if (!applySmartPaste(input, showFeedback = true)) {
                                                manualIp = input
                                            }
                                        } else {
                                            manualIp = input
                                            val parsed = RouterConnectionParser.normalizeHostInput(input)
                                            manualPreferredPath = parsed.rawPath
                                            parsed.explicitPort?.let { p ->
                                                manualPort = p
                                                manualPortText = p.toString()
                                            }
                                            parsed.inferredHttps?.let { manualUseHttps = it }
                                            if (input.contains("http://", ignoreCase = true) ||
                                                input.contains("https://", ignoreCase = true) ||
                                                parsed.host.contains("apluswifi.com", ignoreCase = true)
                                            ) {
                                                if (parsed.explicitPort !in listOf(8728, 8729)) {
                                                    preferWebPlatformBrowser = true
                                                }
                                            }
                                        }
                                    },
                                    label = { Text("عنوان السيرفر أو المنصة (IP أو دومين أو رابط)") },
                                    placeholder = { Text("مثال: panel.apluswifi.com أو 192.168.1.50") },
                                    leadingIcon = {
                                        Icon(Icons.Default.Language, contentDescription = null, tint = RouterBlue)
                                    },
                                    trailingIcon = {
                                        IconButton(
                                            onClick = {
                                                val target = manualIp.ifBlank { activeIp }
                                                viewModel.probeCustomHost(target, normalizedManual.explicitPort, showToast = true)
                                            },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("probe_custom_host_btn")
                                        ) {
                                            Icon(Icons.Default.Search, contentDescription = "فحص السيرفر والمنافذ")
                                        }
                                    },
                                    supportingText = {
                                        Text(
                                            text = "أدخل الدومين أو عنوان IP الخاص بالمنصة المشترك بها أو السيرفر المخصص",
                                            fontSize = 11.sp
                                        )
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("router_host_input"),
                                    shape = RoundedCornerShape(12.dp),
                                    singleLine = true
                                )

                                // Option to open target directly as subscribed web platform browser
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { preferWebPlatformBrowser = !preferWebPlatformBrowser }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "فتح كمنصة / متصفح ويب مشترك بها",
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                text = "فعّله لجلب المنصة والمتصفح حتى عند إدخال IP أو دومين مخصص",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontSize = 10.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = preferWebPlatformBrowser,
                                            onCheckedChange = { preferWebPlatformBrowser = it },
                                            modifier = Modifier.testTag("prefer_web_browser_switch")
                                        )
                                    }
                                }
                            }
                        }

                        // Username Input
                        OutlinedTextField(
                            value = username,
                            onValueChange = { input ->
                                if (input.contains('\n')) {
                                    if (!applySmartPaste(input, showFeedback = true)) {
                                        username = input
                                    }
                                } else {
                                    username = input
                                }
                            },
                            label = {
                                Text(
                                    if (!isCustomPlatformMode) "اسم المستخدم للراوتر" else "اسم المستخدم أو البريد الإلكتروني"
                                )
                            },
                            placeholder = {
                                Text(if (!isCustomPlatformMode) "admin" else "admin أو user@example.com")
                            },
                            leadingIcon = {
                                Icon(Icons.Default.Person, contentDescription = null, tint = RouterBlue)
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = if (isCustomPlatformMode) KeyboardType.Email else KeyboardType.Text
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("router_user_input"),
                            shape = RoundedCornerShape(12.dp),
                            singleLine = true
                        )

                        // Password Input
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text("كلمة المرور (Password)") },
                            leadingIcon = {
                                Icon(Icons.Default.Lock, contentDescription = null, tint = RouterBlue)
                            },
                            trailingIcon = {
                                IconButton(
                                    onClick = { isPasswordVisible = !isPasswordVisible },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Icon(
                                        imageVector = if (isPasswordVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                        contentDescription = "إظهار كلمة المرور"
                                    )
                                }
                            },
                            visualTransformation = if (isPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("router_password_input"),
                            shape = RoundedCornerShape(12.dp),
                            singleLine = true
                        )

                        // Remember credentials Checkbox
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .clickable { rememberCredentials = !rememberCredentials }
                        ) {
                            Checkbox(
                                checked = rememberCredentials,
                                onCheckedChange = { rememberCredentials = it }
                            )
                            Text(
                                text = "تذكر بيانات الدخول للاتصال التلقائي",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }

                        // Collapsible Unified Advanced Options (Router Name, Port, SSL, optional IP override) for BOTH modes
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
                            border = BorderStroke(
                                width = if (hasActiveAdvancedCustomization) 1.2.dp else 0.8.dp,
                                color = if (hasActiveAdvancedCustomization) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .minimumInteractiveComponentSize()
                                        .clickable { showAdvancedSettings = !showAdvancedSettings }
                                        .testTag("advanced_settings_toggle"),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Settings,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Column {
                                            Text(
                                                text = "الخيارات المتقدمة (الاسم، المنفذ، التشفير)",
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                text = if (hasActiveAdvancedCustomization) {
                                                    val aliasInfo = manualRouterName.takeIf { it.isNotBlank() } ?: "تلقائي"
                                                    "الاسم: $aliasInfo • المنفذ: $activePort"
                                                } else {
                                                    "اضغط لتعيين اسم للراوتر أو تغيير رقم المنفذ"
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                fontSize = 10.sp,
                                                color = if (hasActiveAdvancedCustomization) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Icon(
                                        imageVector = if (showAdvancedSettings) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                        contentDescription = if (showAdvancedSettings) "إخفاء الخيارات المتقدمة" else "إظهار الخيارات المتقدمة"
                                    )
                                }

                                AnimatedVisibility(
                                    visible = showAdvancedSettings,
                                    enter = fadeIn() + expandVertically(),
                                    exit = fadeOut() + shrinkVertically()
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 10.dp, bottom = 4.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        // 1. Custom Router / Network Name
                                        OutlinedTextField(
                                            value = manualRouterName,
                                            onValueChange = { manualRouterName = it },
                                            label = { Text("تعيين اسم للراوتر / الشبكة (اختياري)") },
                                            placeholder = { Text(if (!isCustomPlatformMode) "مثال: شبكة النور أو راوتر الرئيسي" else "اسم السيرفر أو المنصة") },
                                            leadingIcon = {
                                                Icon(Icons.Default.Router, contentDescription = null, tint = RouterBlue)
                                            },
                                            singleLine = true,
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("router_alias_input")
                                        )

                                        // 2. Quick Port Chips
                                        Text(
                                            text = "اختيار سريع للمنفذ (Port):",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            if (!isCustomPlatformMode) {
                                                FilterChip(
                                                    selected = autoCustomPortText.isBlank(),
                                                    onClick = {
                                                        autoCustomPortText = ""
                                                        autoCustomUseHttps = false
                                                    },
                                                    label = { Text("تلقائي ($autoDetectedApiPort)", fontSize = 11.sp) },
                                                    modifier = Modifier.height(48.dp)
                                                )
                                                listOf(
                                                    8728 to "8728 (API)",
                                                    8729 to "8729 (API-SSL)",
                                                    80 to "80 (REST)",
                                                    443 to "443 (REST SSL)",
                                                    8080 to "8080 (بديل)"
                                                ).forEach { (port, label) ->
                                                    FilterChip(
                                                        selected = parsedAutoCustomPort == port,
                                                        onClick = {
                                                            autoCustomPortText = port.toString()
                                                            autoCustomUseHttps = (port == 8729 || port == 443 || port == 8443)
                                                        },
                                                        label = { Text(label, fontSize = 11.sp) },
                                                        modifier = Modifier.height(48.dp)
                                                    )
                                                }
                                            } else {
                                                listOf(
                                                    443 to "443 (HTTPS)",
                                                    80 to "80 (HTTP)",
                                                    8080 to "8080 (بديل)",
                                                    8728 to "8728 (API)",
                                                    8729 to "8729 (SSL)"
                                                ).forEach { (port, label) ->
                                                    FilterChip(
                                                        selected = manualPort == port,
                                                        onClick = {
                                                            manualPort = port
                                                            manualPortText = port.toString()
                                                            manualUseHttps = (port == 443 || port == 8729)
                                                            if (port in listOf(8728, 8729)) {
                                                                preferWebPlatformBrowser = false
                                                            }
                                                        },
                                                        label = { Text(label, fontSize = 11.sp) },
                                                        modifier = Modifier.height(48.dp)
                                                    )
                                                }
                                            }
                                        }

                                        // 3. Custom Port Numeric Field
                                        OutlinedTextField(
                                            value = if (!isCustomPlatformMode) autoCustomPortText else manualPortText,
                                            onValueChange = { input ->
                                                val digits = input.filter { it.isDigit() }.take(5)
                                                if (!isCustomPlatformMode) {
                                                    autoCustomPortText = digits
                                                    val p = digits.toIntOrNull()
                                                    if (p == 8729 || p == 443 || p == 8443) {
                                                        autoCustomUseHttps = true
                                                    } else if (p == 8728 || p == 80) {
                                                        autoCustomUseHttps = false
                                                    }
                                                } else {
                                                    manualPortText = digits
                                                    val p = digits.toIntOrNull()
                                                    if (p != null && p in 1..65535) {
                                                        manualPort = p
                                                    }
                                                }
                                            },
                                            label = { Text("تغيير رقم المنفذ المخصص (Port)") },
                                            placeholder = { Text(if (!isCustomPlatformMode) "تلقائي ($autoDetectedApiPort) — مثال: 8728 أو 8730" else "443") },
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            singleLine = true,
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("advanced_port_input")
                                        )

                                        // 4. Optional Router IP override in Auto MikroTik Mode only
                                        if (!isCustomPlatformMode) {
                                            OutlinedTextField(
                                                value = autoIpOverride,
                                                onValueChange = { input ->
                                                    autoIpOverride = input
                                                    val parsedOv = RouterConnectionParser.normalizeHostInput(input)
                                                    parsedOv.explicitPort?.let { p ->
                                                        autoCustomPortText = p.toString()
                                                    }
                                                    parsedOv.inferredHttps?.let { autoCustomUseHttps = it }
                                                },
                                                label = { Text("تعديل عنوان IP للراوتر (اختياري)") },
                                                placeholder = { Text("تلقائي ($autoDetectedIp)") },
                                                supportingText = {
                                                    Text(
                                                        text = "اتركه فارغاً لاستخدام IP الشبكة المكتشف تلقائياً، أو أدخل IP الإدارة إذا كان مختلفاً",
                                                        fontSize = 10.sp
                                                    )
                                                },
                                                singleLine = true,
                                                shape = RoundedCornerShape(12.dp),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .testTag("advanced_ip_override_input")
                                            )
                                        }

                                        // 5. SSL / TLS Switch + Reset Button
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .minimumInteractiveComponentSize()
                                                .clickable {
                                                    if (!isCustomPlatformMode) {
                                                        autoCustomUseHttps = !autoCustomUseHttps
                                                    } else {
                                                        manualUseHttps = !manualUseHttps
                                                    }
                                                },
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(18.dp), tint = RouterBlue)
                                                Text("اتصال مشفر (SSL / TLS / HTTPS)", style = MaterialTheme.typography.bodySmall)
                                            }
                                            Switch(
                                                checked = if (!isCustomPlatformMode) resolvedAutoHttps else manualUseHttps,
                                                onCheckedChange = { checked ->
                                                    if (!isCustomPlatformMode) {
                                                        autoCustomUseHttps = checked
                                                        if (autoCustomPortText.isBlank()) {
                                                            autoCustomPortText = if (checked) "8729" else "8728"
                                                        }
                                                    } else {
                                                        manualUseHttps = checked
                                                    }
                                                },
                                                modifier = Modifier.testTag("advanced_https_switch")
                                            )
                                        }

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.End
                                        ) {
                                            TextButton(
                                                onClick = {
                                                    manualRouterName = ""
                                                    if (!isCustomPlatformMode) {
                                                        autoCustomPortText = ""
                                                        autoCustomUseHttps = false
                                                        autoIpOverride = ""
                                                    } else {
                                                        manualPort = 443
                                                        manualPortText = "443"
                                                        manualUseHttps = true
                                                    }
                                                    Toast.makeText(context, "تمت إعادة الخيارات المتقدمة للافتراضي", Toast.LENGTH_SHORT).show()
                                                },
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("reset_advanced_btn")
                                            ) {
                                                Text("إعادة ضبط للافتراضي", fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Primary Login CTA Button
                        Button(
                            onClick = {
                                if (!isCustomPlatformMode) {
                                    val targetIp = resolvedAutoIp.trim()
                                    val resolvedName = manualRouterName.trim().ifBlank { "راوتر $targetIp" }
                                    val config = RouterConnectionConfig(
                                        name = resolvedName,
                                        ipAddress = targetIp,
                                        port = resolvedAutoPort,
                                        username = username.trim(),
                                        password = password,
                                        useHttps = resolvedAutoHttps,
                                        autoDetectProtocol = true,
                                        preferredPath = null,
                                        isDemoMode = false,
                                        directApiOnly = true,
                                        preferWebPortal = false
                                    )
                                    viewModel.connectToRouter(config, saveToFavorites = rememberCredentials, context = context)
                                } else {
                                    val rawTarget = manualIp.trim()
                                    val parsedTarget = RouterConnectionParser.normalizeHostInput(rawTarget)
                                    val cleanHost = parsedTarget.host.ifBlank { activeIp.trim() }
                                    val resolvedPort = parsedTarget.explicitPort ?: manualPort
                                    val resolvedHttps = parsedTarget.inferredHttps ?: manualUseHttps
                                    val resolvedPath = parsedTarget.rawPath ?: manualPreferredPath
                                    val config = RouterConnectionConfig(
                                        name = if (manualRouterName.isNotBlank()) manualRouterName else cleanHost,
                                        ipAddress = cleanHost,
                                        port = resolvedPort,
                                        username = username.trim(),
                                        password = password,
                                        useHttps = resolvedHttps,
                                        autoDetectProtocol = parsedTarget.explicitPort == null && !preferWebPlatformBrowser,
                                        preferredPath = resolvedPath,
                                        isDemoMode = false,
                                        directApiOnly = false,
                                        preferWebPortal = preferWebPlatformBrowser
                                    )
                                    viewModel.connectToRouter(config, saveToFavorites = rememberCredentials, context = context)
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .testTag("connect_router_button"),
                            shape = RoundedCornerShape(14.dp),
                            enabled = connectionState !is ConnectionState.Verifying && username.isNotBlank() && activeIp.isNotBlank()
                        ) {
                            Icon(
                                imageVector = if (!isCustomPlatformMode) Icons.Default.Bolt else Icons.Default.Login,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (!isCustomPlatformMode) {
                                    "اتصال تلقائي وجلب بيانات الميكروتك"
                                } else {
                                    "اتصال بالسيرفر / المنصة الآن"
                                },
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp
                            )
                        }
                    }
                }
                }
            } else {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "الدخول عبر الشبكات المسموحة لك",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (visibleSavedRouters.isNotEmpty()) {
                                    "اختر أحد الراوترات المصرح لك بالأسفل واضغط «دخول» للبدء فوراً (حتى في وضع عدم الاتصال إذا تمت مزامنة الحصة مسبقاً)."
                                } else {
                                    "بانتظار مزامنة الراوترات المصرح لك بها من صاحب الشبكة الرئيسية."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // 3. Single Unified Saved Routers / Platforms Quick Reconnect Card
            if (visibleSavedRouters.isNotEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Dns,
                                        contentDescription = null,
                                        tint = RouterBlue,
                                        modifier = Modifier.size(18.dp)
                                    )
                                Text(
                                    text = "الشبكات والمنصات المحفوظة (${visibleSavedRouters.size})",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Text(
                                text = "متزامن محلياً وسحابياً",
                                style = MaterialTheme.typography.labelSmall,
                                color = StatusActiveGreen
                            )
                        }

                        visibleSavedRouters.forEach { router ->
                            var cacheSummary by remember(router.ipAddress) { mutableStateOf<RouterCacheSummary?>(null) }
                            var portalCacheMeta by remember(router.ipAddress) { mutableStateOf<CachedPortalMeta?>(null) }
                            LaunchedEffect(router.ipAddress, router.inventorySyncedAt) {
                                cacheSummary = RouterCacheManager.getCacheSummary(context, router.ipAddress)
                                portalCacheMeta = WebPortalCacheManager.loadMeta(
                                    context,
                                    router.platformBaseUrl.ifBlank { router.ipAddress }
                                )
                            }
                            val isPlatformSaved = router.isPlatformMode ||
                                router.connectionKind in listOf("API_VIA_PLATFORM", "SESSION_EXTRACTED", "WEB_PORTAL") ||
                                router.platformBaseUrl.isNotBlank() ||
                                router.ipAddress.contains("apluswifi.com", ignoreCase = true) ||
                                (portalCacheMeta != null && cacheSummary == null && !portalCacheMeta!!.isMikroTikWebFig)
                            val isSyncedReady = cacheSummary != null ||
                                router.inventorySyncedAt > 0L ||
                                (portalCacheMeta?.hasValidArchive == true)

                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            username = router.username
                                            if (router.password.isNotBlank()) password = router.password
                                            val isDefaultPlaceholderName = router.name.equals("راوتر ${router.ipAddress}", ignoreCase = true) ||
                                                router.name.startsWith("راوتر MikroTik")
                                            if (!isDefaultPlaceholderName) {
                                                manualRouterName = router.name
                                            }
                                            if (isPlatformSaved) {
                                                isCustomPlatformMode = true
                                                preferWebPlatformBrowser = router.connectionKind == "WEB_PORTAL" ||
                                                    (router.connectionKind == "SESSION_EXTRACTED" && cacheSummary == null)
                                                manualIp = router.platformBaseUrl.ifBlank { router.ipAddress }
                                                manualPort = router.port
                                                manualPortText = router.port.toString()
                                                manualUseHttps = router.useHttps
                                            } else if (autoDetectedIp.isNotBlank() && router.ipAddress.equals(autoDetectedIp, ignoreCase = true)) {
                                                isCustomPlatformMode = false
                                                preferWebPlatformBrowser = false
                                                autoCustomPortText = if (router.port != 8728 && router.port > 0) router.port.toString() else ""
                                                autoCustomUseHttps = router.useHttps
                                            } else {
                                                isCustomPlatformMode = true
                                                preferWebPlatformBrowser = false
                                                manualIp = router.ipAddress
                                                val normalizedPort = if (router.port in listOf(80, 443, 8080)) 8728 else router.port
                                                manualPort = normalizedPort
                                                manualPortText = normalizedPort.toString()
                                                manualUseHttps = (normalizedPort == 8729)
                                            }
                                            Toast.makeText(context, "تم تحديد بيانات ${router.name}", Toast.LENGTH_SHORT).show()
                                        }
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(38.dp)
                                                    .clip(CircleShape)
                                                    .background(RouterBlue.copy(alpha = 0.12f)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = if (isPlatformSaved) Icons.Default.Language else Icons.Default.Router,
                                                    contentDescription = null,
                                                    tint = RouterBlue,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                            Column {
                                                Text(
                                                    text = router.name,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = "${router.ipAddress} • ${router.username}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    fontFamily = FontFamily.Monospace,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }

                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Button(
                                                onClick = {
                                                    username = router.username
                                                    if (router.password.isNotBlank()) password = router.password
                                                    val targetPort = if (router.port > 0) router.port else if (isPlatformSaved) 443 else 8728
                                                    val config = RouterConnectionConfig(
                                                        id = router.id,
                                                        name = router.name,
                                                        ipAddress = router.ipAddress,
                                                        port = targetPort,
                                                        username = router.username,
                                                        password = router.password,
                                                        useHttps = router.useHttps,
                                                        autoDetectProtocol = true,
                                                        isDemoMode = false,
                                                        directApiOnly = !isPlatformSaved && router.connectionKind != "API_VIA_PLATFORM",
                                                        preferWebPortal = router.connectionKind == "WEB_PORTAL"
                                                    )
                                                    viewModel.connectToRouter(config, saveToFavorites = true, context = context)
                                                },
                                                shape = RoundedCornerShape(10.dp),
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = if (isSyncedReady) StatusActiveGreen else RouterBlue
                                                ),
                                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("saved_router_connect_btn_${router.id}")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Login,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(15.dp)
                                                )
                                                Spacer(modifier = Modifier.width(5.dp))
                                                Text(
                                                    text = "دخول",
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }

                                            if (canEditRouters) {
                                                IconButton(
                                                    onClick = { viewModel.deleteSavedRouter(router.id) },
                                                    modifier = Modifier
                                                        .minimumInteractiveComponentSize()
                                                        .testTag("saved_router_delete_btn_${router.id}")
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Delete,
                                                        contentDescription = "حذف من المحفوظات",
                                                        tint = MaterialTheme.colorScheme.error,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    Surface(
                                        color = if (isSyncedReady) {
                                            StatusActiveGreen.copy(alpha = 0.08f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(
                                            0.6.dp,
                                            if (isSyncedReady) {
                                                StatusActiveGreen.copy(alpha = 0.3f)
                                            } else {
                                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                                            }
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 8.dp, vertical = 5.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.CloudDone,
                                                    contentDescription = null,
                                                    tint = if (isSyncedReady) StatusActiveGreen else RouterBlue,
                                                    modifier = Modifier.size(13.dp)
                                                )
                                                Text(
                                                    text = when {
                                                        cacheSummary != null ->
                                                            "متزامن محلياً وسحابياً • ${cacheSummary?.cardsCount} كرت • ${cacheSummary?.profilesCount} باقة"
                                                        isSyncedReady ->
                                                            "متزامن محلياً وسحابياً • جاهز للاتصال والعمل أوفلاين"
                                                        isPlatformSaved ->
                                                            "منصة محفوظة • متزامن مع السحابة"
                                                        else ->
                                                            "شبكة محفوظة • متزامن مع السحابة"
                                                    },
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = if (isSyncedReady) StatusActiveGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            val syncedTimeLabel = cacheSummary?.formattedTime?.takeIf { it.isNotBlank() }
                                                ?: portalCacheMeta?.lastSavedTime?.takeIf { it > 0L }?.let {
                                                    WebPortalCacheManager.formatSavedTimeAr(it)
                                                }
                                            if (!syncedTimeLabel.isNullOrBlank()) {
                                                Text(
                                                    text = syncedTimeLabel,
                                                    fontSize = 9.sp,
                                                    color = MaterialTheme.colorScheme.outline
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(24.dp)) }
        }
    }

    val autoUpdateMinor by viewModel.autoUpdateMinorReleases.collectAsStateWithLifecycle()
    if (showUpdateDialog) {
        val checkState = updateCheckState
        if (checkState is UpdateCheckState.UpdateAvailable) {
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
