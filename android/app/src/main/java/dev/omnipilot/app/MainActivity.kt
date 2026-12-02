package dev.omnipilot.app

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import dev.omnipilot.app.accessibility.PilotAccessibilityService
import dev.omnipilot.app.browser.AutomationMode
import dev.omnipilot.app.browser.UrlPolicy
import dev.omnipilot.app.browser.WebViewTabManager
import dev.omnipilot.app.capture.ScreenCaptureManager
import dev.omnipilot.app.files.StorageStatus
import dev.omnipilot.app.ime.OmniPilotImeService
import dev.omnipilot.app.security.SafetyGate
import dev.omnipilot.app.service.PilotForegroundService
import dev.omnipilot.app.ui.BrowserScreen
import dev.omnipilot.app.ui.HomeScreen
import dev.omnipilot.app.ui.OmniPilotTheme
import dev.omnipilot.app.ui.PilotBackground
import dev.omnipilot.app.ui.PilotSurface
import kotlinx.coroutines.launch

private enum class AppTab {
    HOME,
    BROWSER,
}

class MainActivity : ComponentActivity() {

    private var urlInput by mutableStateOf("")
    private var allowInsecureWs by mutableStateOf(false)
    private var storageStatusState by mutableStateOf(StorageStatus(false, "Checking..."))
    private var notificationGrantedState by mutableStateOf(true)
    private var imeEnabledState by mutableStateOf(false)
    private var imeSelectedState by mutableStateOf(false)

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        refreshPermissions()
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            PilotForegroundService.sendProjectionGrant(this, result.resultCode, data)
        }
    }

    private val storageLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        PilotForegroundService.storageBridge.onTreeUriGranted(this, result.data)
        refreshPermissions()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("omnipilot_ui", Context.MODE_PRIVATE)
        urlInput = prefs.getString("last_url", "").orEmpty()
        allowInsecureWs = prefs.getBoolean("allow_insecure_ws", false)
        val savedMode = AutomationMode.fromWireName(prefs.getString("automation_mode", AutomationMode.AUTO.wireName))
        SafetyGate.setAutomationMode(savedMode)
        WebViewTabManager.init(applicationContext)
        refreshPermissions()

        setContent {
            OmniPilotTheme {
                val connStatus by PilotForegroundService.connectionStatus.collectAsState()
                val isPaused by SafetyGate.isPaused.collectAsState()
                val accConnected by PilotAccessibilityService.isConnected.collectAsState()
                val imeServiceActive by OmniPilotImeService.isImeActive.collectAsState()
                val projGranted by ScreenCaptureManager.hasProjection.collectAsState()
                val confirmSensitive by SafetyGate.confirmSensitiveActions.collectAsState()
                val includeAllNodes by SafetyGate.includeNonInteractiveNodes.collectAsState()
                val allowBrowserEval by SafetyGate.allowBrowserEval.collectAsState()
                val automationMode by SafetyGate.automationMode.collectAsState()
                val recentLogs by SafetyGate.recentLogs.collectAsState()
                val pendingConfirm by SafetyGate.pendingConfirmation.collectAsState()
                val browserState by WebViewTabManager.uiState.collectAsState()

                var selectedTab by rememberSaveable { mutableStateOf(AppTab.HOME) }
                val uiScope = rememberCoroutineScope()

                LaunchedEffect(selectedTab) {
                    if (selectedTab == AppTab.BROWSER) {
                        WebViewTabManager.ensureActiveTab(this@MainActivity)
                    }
                }

                if (pendingConfirm != null) {
                    val confirm = pendingConfirm!!
                    AlertDialog(
                        onDismissRequest = { SafetyGate.resolveConfirmation(confirm.id, false) },
                        title = { Text("Confirm: ${confirm.actionTitle}") },
                        text = { Text(confirm.description) },
                        confirmButton = {
                            Button(onClick = { SafetyGate.resolveConfirmation(confirm.id, true) }) {
                                Text("Allow")
                            }
                        },
                        dismissButton = {
                            OutlinedButton(onClick = { SafetyGate.resolveConfirmation(confirm.id, false) }) {
                                Text("Deny")
                            }
                        },
                    )
                }

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = PilotBackground,
                    bottomBar = {
                        NavigationBar(containerColor = PilotSurface) {
                            NavigationBarItem(
                                selected = selectedTab == AppTab.HOME,
                                onClick = { selectedTab = AppTab.HOME },
                                icon = { Icon(Icons.Default.Home, contentDescription = "Home") },
                                label = { Text("Home") },
                            )
                            NavigationBarItem(
                                selected = selectedTab == AppTab.BROWSER,
                                onClick = { selectedTab = AppTab.BROWSER },
                                icon = { Icon(Icons.Default.Language, contentDescription = "Browser") },
                                label = { Text("Browser (${browserState.tabs.size})") },
                            )
                        }
                    },
                ) { innerPadding ->
                    when (selectedTab) {
                        AppTab.HOME -> HomeScreen(
                            modifier = Modifier.padding(innerPadding),
                            urlInput = urlInput,
                            onUrlChange = {
                                urlInput = it
                                prefs.edit().putString("last_url", it).apply()
                            },
                            onPasteUrl = {
                                val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val pasted = cb.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                                    ?.coerceToText(this)?.toString()?.trim()
                                if (!pasted.isNullOrEmpty()) {
                                    urlInput = pasted
                                    prefs.edit().putString("last_url", pasted).apply()
                                }
                            },
                            allowInsecureWs = allowInsecureWs,
                            onAllowInsecureWsChange = {
                                allowInsecureWs = it
                                prefs.edit().putBoolean("allow_insecure_ws", it).apply()
                            },
                            connectionStatus = connStatus,
                            isPaused = isPaused,
                            onConnect = {
                                ensureBasePermissions()
                                PilotForegroundService.startConnect(this, urlInput, allowInsecureWs)
                            },
                            onDisconnect = { PilotForegroundService.sendDisconnect(this) },
                            onTogglePause = { PilotForegroundService.sendTogglePause(this) },
                            automationMode = automationMode,
                            onAutomationModeChange = { mode ->
                                SafetyGate.setAutomationMode(mode)
                                prefs.edit().putString("automation_mode", mode.wireName).apply()
                            },
                            webviewTabCount = browserState.tabs.size,
                            onOpenBrowser = { selectedTab = AppTab.BROWSER },
                            accessibilityGranted = accConnected,
                            onGrantAccessibility = {
                                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            },
                            onOpenAppInfo = {
                                startActivity(
                                    Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:$packageName"),
                                    ),
                                )
                            },
                            projectionGranted = projGranted,
                            onGrantProjection = {
                                val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                                projectionLauncher.launch(mgr.createScreenCaptureIntent())
                            },
                            storageStatus = storageStatusState,
                            onManageStorage = {
                                val intent = PilotForegroundService.storageBridge.createPermissionIntent(this)
                                storageLauncher.launch(intent)
                            },
                            notificationGranted = notificationGrantedState,
                            onGrantNotification = { ensureBasePermissions() },
                            imeEnabled = imeEnabledState,
                            imeActive = imeSelectedState || imeServiceActive,
                            onManageIme = {
                                if (!imeEnabledState) {
                                    OmniPilotImeService.openImeSettings(this)
                                } else {
                                    OmniPilotImeService.showImePicker(this)
                                }
                            },
                            onOpenImeSettings = {
                                OmniPilotImeService.openImeSettings(this)
                            },
                            confirmSensitive = confirmSensitive,
                            onConfirmSensitiveChange = { SafetyGate.setConfirmSensitiveActions(it) },
                            includeAllNodes = includeAllNodes,
                            onIncludeAllNodesChange = { SafetyGate.setIncludeNonInteractiveNodes(it) },
                            allowBrowserEval = allowBrowserEval,
                            onAllowBrowserEvalChange = { SafetyGate.setAllowBrowserEval(it) },
                            recentLogs = recentLogs,
                        )

                        AppTab.BROWSER -> BrowserScreen(
                            modifier = Modifier.padding(innerPadding),
                            browserState = browserState,
                            connectionStatus = connStatus,
                            isPaused = isPaused,
                            onTogglePause = { PilotForegroundService.sendTogglePause(this) },
                            onDisconnect = { PilotForegroundService.sendDisconnect(this) },
                            onNewTab = {
                                uiScope.launch {
                                    runCatching { WebViewTabManager.openTab(this@MainActivity, null) }
                                }
                            },
                            onSelectTab = { tabId ->
                                uiScope.launch {
                                    runCatching { WebViewTabManager.selectTab(tabId) }
                                }
                            },
                            onCloseTab = { tabId ->
                                uiScope.launch {
                                    runCatching { WebViewTabManager.closeTab(tabId) }
                                }
                            },
                            onNavigateUrl = { rawInput ->
                                val parsed = runCatching { UrlPolicy.normalizeUserUrlInput(rawInput) }
                                parsed.fold(
                                    onSuccess = { safeUrl ->
                                        uiScope.launch {
                                            runCatching {
                                                WebViewTabManager.navigateTab(
                                                    this@MainActivity,
                                                    browserState.activeTabId,
                                                    safeUrl,
                                                )
                                            }
                                        }
                                        null
                                    },
                                    onFailure = { err ->
                                        err.message ?: "Only http:// and https:// URLs are allowed."
                                    },
                                )
                            },
                            onBack = {
                                uiScope.launch {
                                    runCatching { WebViewTabManager.goBack(browserState.activeTabId) }
                                }
                            },
                            onForward = {
                                uiScope.launch {
                                    runCatching { WebViewTabManager.goForward(browserState.activeTabId) }
                                }
                            },
                            onReload = {
                                uiScope.launch {
                                    runCatching { WebViewTabManager.reload(browserState.activeTabId) }
                                }
                            },
                            onToggleDesktopMode = { enabled ->
                                uiScope.launch {
                                    runCatching { WebViewTabManager.setDesktopMode(this@MainActivity, enabled) }
                                }
                            },
                            onDismissBlockedUrl = { WebViewTabManager.clearBlockedUrlBanner() },
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            refreshPermissions()
        }
    }

    private fun refreshPermissions() {
        storageStatusState = PilotForegroundService.storageBridge.getStatus(this)
        notificationGrantedState = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        imeEnabledState = OmniPilotImeService.isImeEnabled(this)
        imeSelectedState = OmniPilotImeService.isImeSelected(this)
    }

    private fun ensureBasePermissions() {
        val missing = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (missing.isNotEmpty()) {
            requestPermissionLauncher.launch(missing.toTypedArray())
        }
    }
}
