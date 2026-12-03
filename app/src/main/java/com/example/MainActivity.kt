package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.cloud.GoogleAuthManager
import com.example.data.cloud.LicenseUiState
import com.example.data.cloud.authStateFlow
import com.example.data.local.AppDatabase
import com.example.data.model.ConnectionState
import com.example.data.network.MikrotikRepository
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.ConnectRouterScreen
import com.example.ui.screens.LicenseCheckingScreen
import com.example.ui.screens.MainScreen
import com.example.ui.screens.SubscriptionGateScreen
import com.example.ui.screens.WebPortalScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.MainViewModel
import com.example.ui.viewmodel.MainViewModelFactory
import com.google.firebase.Firebase
import com.google.firebase.auth.auth

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        val database = AppDatabase.getInstance(applicationContext)
        val repository = MikrotikRepository(database.appDao())
        MainViewModelFactory(repository, database, applicationContext)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    AppRoot(viewModel = viewModel)
                }
            }
        }
    }
}

@Composable
fun AppRoot(viewModel: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }
    val auth = remember { Firebase.auth }
    val currentUser by auth.authStateFlow().collectAsStateWithLifecycle(initialValue = auth.currentUser)
    val isGuestTrialMode by viewModel.isGuestTrialMode.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        if (auth.currentUser == null && !isGuestTrialMode) {
            GoogleAuthManager.attemptAutoSignIn(
                context = context,
                credentialManager = credentialManager,
                scope = scope,
                onAuthSuccess = {},
                onUnauthenticated = {}
            )
        }
    }

    val user = currentUser
    val performSignOut: () -> Unit = {
        GoogleAuthManager.signOut(
            credentialManager = credentialManager,
            scope = scope,
            onBeforeSignOut = { viewModel.unbindCloudUser() },
            onSignOutComplete = {}
        )
    }

    if (user == null) {
        if (isGuestTrialMode) {
            LaunchedEffect(Unit) {
                viewModel.startGuestTrial()
            }
            val licenseState by viewModel.licenseUiState.collectAsStateWithLifecycle()
            when (licenseState) {
                is LicenseUiState.Checking -> {
                    LicenseCheckingScreen(
                        email = "",
                        onSignOut = { viewModel.exitGuestTrialMode() }
                    )
                }

                is LicenseUiState.Locked,
                is LicenseUiState.Error -> {
                    SubscriptionGateScreen(
                        userEmail = "",
                        userName = "مستخدم تجريبي",
                        licenseUiState = licenseState,
                        onRefreshStatus = { viewModel.refreshLicenseStatus() },
                        onSubmitRequest = { plan, phone, note ->
                            viewModel.submitActivationRequest(plan, phone, note)
                        },
                        onSignOut = { viewModel.exitGuestTrialMode() }
                    )
                }

                is LicenseUiState.AdminBypass,
                is LicenseUiState.TrialActive,
                is LicenseUiState.SubscriptionActive,
                is LicenseUiState.WorkspaceMemberActive -> {
                    AppNavigation(
                        viewModel = viewModel,
                        onSignOut = { viewModel.exitGuestTrialMode() }
                    )
                }
            }
        } else {
            val guestSummary = remember { viewModel.getGuestTrialSummary() }
            AuthScreen(
                onAuthSuccess = {},
                onStartGuestTrial = { viewModel.startGuestTrial() },
                guestTrialSummary = guestSummary,
                onStageActivationDraft = { draft -> viewModel.stagePendingActivationDraft(draft) },
                onStageInviteCode = { code -> viewModel.stageWorkspaceInviteCode(code) }
            )
        }
    } else {
        val resolvedEmail = GoogleAuthManager.resolveUserEmail(context, user)
        val resolvedDisplayName = GoogleAuthManager.resolveUserDisplayName(context, user)
        key(user.uid) {
            LaunchedEffect(user.uid, resolvedEmail) {
                viewModel.bindCloudUser(
                    uid = user.uid,
                    email = resolvedEmail,
                    displayName = resolvedDisplayName
                )
            }
            val licenseState by viewModel.licenseUiState.collectAsStateWithLifecycle()
            when (licenseState) {
                is LicenseUiState.Checking -> {
                    LicenseCheckingScreen(
                        email = resolvedEmail,
                        onSignOut = performSignOut
                    )
                }

                is LicenseUiState.Locked,
                is LicenseUiState.Error -> {
                    SubscriptionGateScreen(
                        userEmail = resolvedEmail,
                        userName = resolvedDisplayName.ifBlank { "مستخدم" },
                        licenseUiState = licenseState,
                        onRefreshStatus = { viewModel.refreshLicenseStatus() },
                        onSubmitRequest = { plan, phone, note ->
                            viewModel.submitActivationRequest(plan, phone, note)
                        },
                        onRedeemInviteCode = { code ->
                            viewModel.redeemWorkspaceInviteCode(code)
                        },
                        onSignOut = performSignOut
                    )
                }

                is LicenseUiState.AdminBypass,
                is LicenseUiState.TrialActive,
                is LicenseUiState.SubscriptionActive,
                is LicenseUiState.WorkspaceMemberActive -> {
                    AppNavigation(
                        viewModel = viewModel,
                        onSignOut = performSignOut
                    )
                }
            }
        }
    }
}

@Composable
fun AppNavigation(
    viewModel: MainViewModel,
    onSignOut: () -> Unit = {}
) {
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val platformBridgeUiState by viewModel.platformBridgeUiState.collectAsStateWithLifecycle()

    when (val state = connectionState) {
        is ConnectionState.Connected -> {
            MainScreen(
                viewModel = viewModel,
                onSignOut = onSignOut
            )
        }
        is ConnectionState.WebPortal -> {
            WebPortalScreen(
                portalState = state,
                bridgeUiState = platformBridgeUiState,
                onDisconnect = { viewModel.disconnect() },
                onRetryApiConnection = if (state.isMikroTikWebFig) {
                    { viewModel.retryApiConnectionFromWebPortal(state) }
                } else {
                    null
                },
                onBridgeToSystem = { activeUrl, cookies, rawInspectionJson ->
                    viewModel.bridgeWebPortalToNativeSystem(
                        portal = state,
                        currentPageUrl = activeUrl,
                        cookieHeader = cookies,
                        rawInspectionJson = rawInspectionJson
                    )
                },
                onSubmitBridgeDetails = { activeUrl, cookies, rawInspectionJson, host, port, user, pass, useHttps ->
                    viewModel.bridgeWebPortalToNativeSystem(
                        portal = state,
                        currentPageUrl = activeUrl,
                        cookieHeader = cookies,
                        rawInspectionJson = rawInspectionJson,
                        overrideHost = host,
                        overridePort = port,
                        overrideUsername = user,
                        overridePassword = pass,
                        overrideUseHttps = useHttps,
                        saveOverride = true
                    )
                },
                onDismissBridgePrompt = { viewModel.dismissPlatformBridgePrompt() },
                onArchiveSaved = { meta -> viewModel.notifyPortalSnapshotSaved(meta) },
                onActivityRecorded = { actionType, target, desc ->
                    viewModel.recordSystemEvent(actionType, "لوحة الويب", target, desc, "SUCCESS")
                }
            )
        }
        else -> {
            ConnectRouterScreen(
                viewModel = viewModel,
                onSignOut = onSignOut
            )
        }
    }
}
