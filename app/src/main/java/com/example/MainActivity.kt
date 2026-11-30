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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.AppDatabase
import com.example.data.model.ConnectionState
import com.example.data.network.MikrotikRepository
import com.example.ui.screens.ConnectRouterScreen
import com.example.ui.screens.MainScreen
import com.example.ui.screens.WebPortalScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.MainViewModel
import com.example.ui.viewmodel.MainViewModelFactory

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
                    AppNavigation(viewModel = viewModel)
                }
            }
        }
    }
}

@Composable
fun AppNavigation(viewModel: MainViewModel) {
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val platformBridgeUiState by viewModel.platformBridgeUiState.collectAsStateWithLifecycle()

    when (val state = connectionState) {
        is ConnectionState.Connected -> {
            MainScreen(viewModel = viewModel)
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
            ConnectRouterScreen(viewModel = viewModel)
        }
    }
}
