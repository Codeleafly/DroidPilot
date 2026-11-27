package dev.droidpilot.app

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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import dev.droidpilot.app.accessibility.PilotAccessibilityService
import dev.droidpilot.app.capture.ScreenCaptureManager
import dev.droidpilot.app.files.StorageStatus
import dev.droidpilot.app.security.SafetyGate
import dev.droidpilot.app.service.PilotForegroundService
import dev.droidpilot.app.ui.DroidPilotTheme
import dev.droidpilot.app.ui.HomeScreen

class MainActivity : ComponentActivity() {

    private var urlInput by mutableStateOf("")
    private var allowInsecureWs by mutableStateOf(false)
    private var storageStatusState by mutableStateOf(StorageStatus(false, "Checking..."))
    private var notificationGrantedState by mutableStateOf(true)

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

        val prefs = getSharedPreferences("droidpilot_ui", Context.MODE_PRIVATE)
        urlInput = prefs.getString("last_url", "").orEmpty()
        allowInsecureWs = prefs.getBoolean("allow_insecure_ws", false)
        refreshPermissions()

        setContent {
            DroidPilotTheme {
                val connStatus by PilotForegroundService.connectionStatus.collectAsState()
                val isPaused by SafetyGate.isPaused.collectAsState()
                val accConnected by PilotAccessibilityService.isConnected.collectAsState()
                val projGranted by ScreenCaptureManager.hasProjection.collectAsState()
                val confirmSensitive by SafetyGate.confirmSensitiveActions.collectAsState()
                val includeAllNodes by SafetyGate.includeNonInteractiveNodes.collectAsState()
                val recentLogs by SafetyGate.recentLogs.collectAsState()
                val pendingConfirm by SafetyGate.pendingConfirmation.collectAsState()

                HomeScreen(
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
                    confirmSensitive = confirmSensitive,
                    onConfirmSensitiveChange = { SafetyGate.setConfirmSensitiveActions(it) },
                    includeAllNodes = includeAllNodes,
                    onIncludeAllNodesChange = { SafetyGate.setIncludeNonInteractiveNodes(it) },
                    recentLogs = recentLogs,
                    pendingConfirmation = pendingConfirm,
                    onResolveConfirmation = { id, ok -> SafetyGate.resolveConfirmation(id, ok) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
    }

    private fun refreshPermissions() {
        storageStatusState = PilotForegroundService.storageBridge.getStatus(this)
        notificationGrantedState = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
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
