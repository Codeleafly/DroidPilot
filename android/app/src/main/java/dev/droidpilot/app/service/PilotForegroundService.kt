package dev.droidpilot.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import dev.droidpilot.app.BuildConfig
import dev.droidpilot.app.MainActivity
import dev.droidpilot.app.R
import dev.droidpilot.app.accessibility.ComboPlanner
import dev.droidpilot.app.accessibility.ComboRunner
import dev.droidpilot.app.accessibility.ComboStepExecutor
import dev.droidpilot.app.accessibility.GestureEngine
import dev.droidpilot.app.accessibility.PilotAccessibilityService
import dev.droidpilot.app.capture.AudioBlockedException
import dev.droidpilot.app.capture.InternalAudioRecorder
import dev.droidpilot.app.capture.MediaProjectionRequiredException
import dev.droidpilot.app.capture.ScreenCaptureManager
import dev.droidpilot.app.files.FlavorStorageImpl
import dev.droidpilot.app.files.StorageBridge
import dev.droidpilot.app.files.StoragePermissionException
import dev.droidpilot.app.network.ConnectionState
import dev.droidpilot.app.network.ConnectionUiStatus
import dev.droidpilot.app.network.PilotWsClient
import dev.droidpilot.app.protocol.CmdErrorDto
import dev.droidpilot.app.protocol.ComboStepSpec
import dev.droidpilot.app.protocol.DeviceStatusMsg
import dev.droidpilot.app.protocol.ErrorCodes
import dev.droidpilot.app.protocol.GestureSegmentSpec
import dev.droidpilot.app.protocol.GestureStrokeSpec
import dev.droidpilot.app.protocol.JoystickButtonSpec
import dev.droidpilot.app.protocol.PermissionsState
import dev.droidpilot.app.protocol.ProtocolJson
import dev.droidpilot.app.security.HmacAuth
import dev.droidpilot.app.security.PausedByUserException
import dev.droidpilot.app.security.SafetyGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.FileNotFoundException
import java.time.Instant

class PilotForegroundService : Service() {

    companion object {
        const val ACTION_CONNECT = "dev.droidpilot.action.CONNECT"
        const val ACTION_DISCONNECT = "dev.droidpilot.action.DISCONNECT"
        const val ACTION_TOGGLE_PAUSE = "dev.droidpilot.action.TOGGLE_PAUSE"
        const val ACTION_GRANT_PROJECTION = "dev.droidpilot.action.GRANT_PROJECTION"
        const val ACTION_CONFIRM_DECISION = "dev.droidpilot.action.CONFIRM_DECISION"

        const val EXTRA_URL = "extra_url"
        const val EXTRA_ALLOW_INSECURE_WS = "extra_allow_insecure_ws"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_CONFIRM_ID = "extra_confirm_id"
        const val EXTRA_CONFIRM_APPROVED = "extra_confirm_approved"

        private const val CHANNEL_STATUS_ID = "droidpilot_status"
        private const val CHANNEL_CONFIRM_ID = "droidpilot_confirm"
        private const val NOTIFICATION_ID = 1001
        private const val CONFIRM_NOTIFICATION_ID = 1002

        private val _connectionStatus = MutableStateFlow(ConnectionUiStatus())
        val connectionStatus: StateFlow<ConnectionUiStatus> = _connectionStatus.asStateFlow()

        val storageBridge: StorageBridge = FlavorStorageImpl()

        fun startConnect(context: Context, url: String, allowInsecureWs: Boolean) {
            val intent = Intent(context, PilotForegroundService::class.java).apply {
                action = ACTION_CONNECT
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_ALLOW_INSECURE_WS, allowInsecureWs)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun sendDisconnect(context: Context) {
            val intent = Intent(context, PilotForegroundService::class.java).apply {
                action = ACTION_DISCONNECT
            }
            context.startService(intent)
        }

        fun sendTogglePause(context: Context) {
            val intent = Intent(context, PilotForegroundService::class.java).apply {
                action = ACTION_TOGGLE_PAUSE
            }
            context.startService(intent)
        }

        fun sendProjectionGrant(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, PilotForegroundService::class.java).apply {
                action = ACTION_GRANT_PROJECTION
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var wsClient: PilotWsClient
    @Volatile
    private var isForegroundStarted = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        wsClient = PilotWsClient(this) { id, command, params, uploadedBytes ->
            executeRemoteCommand(id, command, params, uploadedBytes)
        }

        serviceScope.launch {
            wsClient.status.collectLatest { st ->
                _connectionStatus.value = st
                if (isForegroundStarted) {
                    updateNotification()
                }
                if (st.state == ConnectionState.CONNECTED) {
                    pushDeviceStatus()
                }
            }
        }
        serviceScope.launch {
            SafetyGate.isPaused.collectLatest {
                if (isForegroundStarted) {
                    updateNotification()
                }
                pushDeviceStatus()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent.action) {
            ACTION_CONNECT -> {
                startForegroundSafe(
                    includeProjection = ScreenCaptureManager.hasProjection.value,
                    includeMicIfGranted = true,
                )
                val url = intent.getStringExtra(EXTRA_URL).orEmpty()
                val allowInsecure = intent.getBooleanExtra(EXTRA_ALLOW_INSECURE_WS, false)
                wsClient.connect(url, allowInsecure)
            }

            ACTION_DISCONNECT -> {
                shutdownService()
            }

            ACTION_TOGGLE_PAUSE -> {
                val paused = SafetyGate.togglePaused()
                if (paused) {
                    SafetyGate.cancelPendingConfirmation()
                    cancelConfirmationNotification()
                }
                SafetyGate.recordLog(if (paused) "Paused by user" else "Resumed by user", true)
                if (isForegroundStarted) {
                    updateNotification()
                } else {
                    stopSelf()
                }
            }

            ACTION_GRANT_PROJECTION -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data = IntentCompat.getParcelableExtra(intent, EXTRA_RESULT_DATA, Intent::class.java)
                if (resultCode == Activity.RESULT_OK && data != null) {
                    startForegroundSafe(
                        includeProjection = true,
                        includeMicIfGranted = true,
                    )
                    ScreenCaptureManager.setProjectionGrant(this, resultCode, data)
                    val ok = ScreenCaptureManager.hasProjection.value
                    SafetyGate.recordLog(if (ok) "MediaProjection granted" else "MediaProjection grant failed", ok)
                } else if (!isForegroundStarted) {
                    startForegroundSafe(includeProjection = false, includeMicIfGranted = false)
                    stopSelf()
                }
            }

            ACTION_CONFIRM_DECISION -> {
                val confirmId = intent.getStringExtra(EXTRA_CONFIRM_ID).orEmpty()
                val approved = intent.getBooleanExtra(EXTRA_CONFIRM_APPROVED, false)
                SafetyGate.resolveConfirmation(confirmId, approved)
                cancelConfirmationNotification()
                if (!isForegroundStarted) {
                    stopSelf()
                }
            }

            else -> {
                if (!isForegroundStarted) {
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        SafetyGate.recordLog("Foreground service timeout reached; disconnecting", false)
        shutdownService()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            super.onTimeout(startId, fgsType)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        wsClient.disconnect(clearCredentials = true)
        ScreenCaptureManager.releaseProjection()
        SafetyGate.cancelPendingConfirmation()
        cancelConfirmationNotification()
        _connectionStatus.value = ConnectionUiStatus()
        isForegroundStarted = false
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun shutdownService() {
        wsClient.disconnect(clearCredentials = true)
        ScreenCaptureManager.releaseProjection()
        SafetyGate.cancelPendingConfirmation()
        cancelConfirmationNotification()
        _connectionStatus.value = ConnectionUiStatus()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        isForegroundStarted = false
        stopSelf()
    }

    private fun cancelConfirmationNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(CONFIRM_NOTIFICATION_ID)
    }

    private fun startForegroundSafe(includeProjection: Boolean, includeMicIfGranted: Boolean) {
        val notification = buildStatusNotification()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, 0)
            isForegroundStarted = true
            return
        }

        val micGranted = includeMicIfGranted &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        var primaryType = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        if (includeProjection) {
            primaryType = primaryType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        }
        if (micGranted) {
            primaryType = primaryType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }

        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, primaryType)
            isForegroundStarted = true
        } catch (se: SecurityException) {
            // Retry without optional microphone/projection types if background eligibility was denied on API 34+
            val fallbackType = if (includeProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
            try {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fallbackType)
                isForegroundStarted = true
            } catch (_: SecurityException) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
                isForegroundStarted = true
            }
        }
    }

    private fun createNotificationChannels() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val statusChannel = NotificationChannel(
            CHANNEL_STATUS_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_desc)
        }
        val confirmChannel = NotificationChannel(
            CHANNEL_CONFIRM_ID,
            getString(R.string.confirm_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = getString(R.string.confirm_channel_desc)
        }
        nm.createNotificationChannel(statusChannel)
        nm.createNotificationChannel(confirmChannel)
    }

    private fun buildStatusNotification(): Notification {
        val status = _connectionStatus.value
        val paused = SafetyGate.isPaused.value
        val title = when {
            paused -> "DroidPilot Paused"
            status.state == ConnectionState.CONNECTED -> "DroidPilot Active — Connected to ${status.host ?: "server"}"
            status.state == ConnectionState.RECONNECTING -> "DroidPilot Reconnecting..."
            status.state == ConnectionState.CONNECTING || status.state == ConnectionState.AUTHENTICATING -> "DroidPilot Connecting..."
            else -> "DroidPilot Standby"
        }

        val openAppIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val pauseIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, PilotForegroundService::class.java).setAction(ACTION_TOGGLE_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val disconnectIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, PilotForegroundService::class.java).setAction(ACTION_DISCONNECT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(this, CHANNEL_STATUS_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(if (paused) "Remote gestures & captures blocked" else "Tap Pause or Disconnect anytime")
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, if (paused) "Resume" else "Pause", pauseIntent)
            .addAction(0, "Disconnect", disconnectIntent)
            .build()
    }

    @SuppressLint("MissingPermission")
    private fun updateNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildStatusNotification())
    }

    @SuppressLint("MissingPermission")
    private fun postConfirmationNotification(id: String, title: String, description: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val allowIntent = PendingIntent.getService(
            this,
            10,
            Intent(this, PilotForegroundService::class.java).apply {
                action = ACTION_CONFIRM_DECISION
                putExtra(EXTRA_CONFIRM_ID, id)
                putExtra(EXTRA_CONFIRM_APPROVED, true)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val denyIntent = PendingIntent.getService(
            this,
            11,
            Intent(this, PilotForegroundService::class.java).apply {
                action = ACTION_CONFIRM_DECISION
                putExtra(EXTRA_CONFIRM_ID, id)
                putExtra(EXTRA_CONFIRM_APPROVED, false)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_CONFIRM_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("DroidPilot Approval: $title")
            .setContentText(description)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .addAction(0, "Allow", allowIntent)
            .addAction(0, "Deny", denyIntent)
            .build()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(CONFIRM_NOTIFICATION_ID, notif)
    }

    private fun collectPermissionsState(): PermissionsState {
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val audioOk = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        return PermissionsState(
            accessibility = PilotAccessibilityService.instance != null,
            mediaProjection = ScreenCaptureManager.hasProjection.value,
            storage = storageBridge.getStatus(this).granted,
            audioRecord = audioOk,
            notification = notifOk,
        )
    }

    private fun getBatteryLevel(): Int {
        val bm = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        return bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
    }

    private fun pushDeviceStatus() {
        val screen = ScreenCaptureManager.getScreenInfo(this)
        val msg = DeviceStatusMsg(
            paused = SafetyGate.isPaused.value,
            permissions = collectPermissionsState(),
            screen = screen,
            activePackage = PilotAccessibilityService.instance?.getCurrentPackage(),
            batteryLevel = getBatteryLevel(),
            sdkInt = Build.VERSION.SDK_INT,
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            appVersion = BuildConfig.VERSION_NAME,
            flavor = BuildConfig.FLAVOR_NAME,
        )
        wsClient.sendDeviceStatus(msg)
    }

    private suspend fun executeRemoteCommand(
        id: String,
        command: String,
        params: JsonObject,
        uploadedBytes: ByteArray?,
    ) {
        if (SafetyGate.isPaused.value && command != "device_info") {
            SafetyGate.recordLog("$command blocked (paused)", false)
            wsClient.sendCommandResponse(
                id = id,
                ok = false,
                error = CmdErrorDto(ErrorCodes.ERR_PAUSED_BY_USER, "Remote control is paused on the Android device."),
            )
            return
        }

        try {
            val data: JsonElement = when (command) {
                "device_info" -> {
                    val screen = ScreenCaptureManager.getScreenInfo(this)
                    buildJsonObject {
                        put("deviceName", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                        put("manufacturer", Build.MANUFACTURER)
                        put("model", Build.MODEL)
                        put("sdkInt", Build.VERSION.SDK_INT)
                        put("release", Build.VERSION.RELEASE)
                        put("flavor", BuildConfig.FLAVOR_NAME)
                        put("appVersion", BuildConfig.VERSION_NAME)
                        put("batteryLevel", getBatteryLevel())
                        put("activePackage", PilotAccessibilityService.instance?.getCurrentPackage() ?: "")
                        put("paused", SafetyGate.isPaused.value)
                        put("screen", ProtocolJson.json.encodeToJsonElement(screen))
                        put("permissions", ProtocolJson.json.encodeToJsonElement(collectPermissionsState()))
                    }
                }

                "ui_tree" -> {
                    val acc = requireAccessibility()
                    val includeAll = params["includeAll"]?.jsonPrimitive?.booleanOrNull
                        ?: SafetyGate.includeNonInteractiveNodes.value
                    val elements = acc.dumpUiTree(includeAll)
                    val screen = ScreenCaptureManager.getScreenInfo(this)
                    buildJsonObject {
                        put("timestamp", Instant.now().toString())
                        put("screen", ProtocolJson.json.encodeToJsonElement(screen))
                        put("activePackage", acc.getCurrentPackage() ?: "")
                        put("elementCount", elements.size)
                        put("elements", ProtocolJson.json.encodeToJsonElement(elements))
                    }
                }

                "screenshot" -> {
                    val includeUi = params["includeUi"]?.jsonPrimitive?.booleanOrNull ?: true
                    val method = params["method"]?.jsonPrimitive?.contentOrNull ?: "auto"
                    val acc = PilotAccessibilityService.instance
                    if (includeUi && acc == null) {
                        throw AccessibilityDisabledException()
                    }
                    val captured = ScreenCaptureManager.capturePng(this, method, acc)
                    val elements = if (includeUi && acc != null) {
                        acc.dumpUiTree(SafetyGate.includeNonInteractiveNodes.value)
                    } else {
                        emptyList()
                    }
                    val sha256 = HmacAuth.sha256Hex(captured.pngBytes)
                    val totalChunks = wsClient.sendBinaryPayload(
                        id = id,
                        kind = "screenshot",
                        mime = "image/png",
                        bytes = captured.pngBytes,
                        sha256 = sha256,
                    )
                    buildJsonObject {
                        put("timestamp", Instant.now().toString())
                        put("screen", ProtocolJson.json.encodeToJsonElement(captured.screen))
                        put("activePackage", acc?.getCurrentPackage() ?: "")
                        put("captureMethod", captured.method)
                        put("elementCount", elements.size)
                        put("elements", ProtocolJson.json.encodeToJsonElement(elements))
                        put("hasBinary", true)
                        put("totalChunks", totalChunks)
                        put("sha256", sha256)
                    }
                }

                "tap", "long_press" -> {
                    val acc = requireAccessibility()
                    val screen = ScreenCaptureManager.getScreenInfo(this)
                    val x = params["x"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing x")
                    val y = params["y"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing y")
                    val defaultDur = if (command == "long_press") 600L else 50L
                    val durationMs = params["durationMs"]?.jsonPrimitive?.longOrNull ?: defaultDur
                    val human = params["human"]?.jsonPrimitive?.booleanOrNull ?: false
                    val jitter = params["jitter"]?.jsonPrimitive?.intOrNull
                    val ok = GestureEngine.tap(acc, x, y, durationMs, screen.width, screen.height, human, jitter)
                    buildJsonObject { put("dispatched", ok); put("x", x); put("y", y) }
                }

                "swipe" -> {
                    val acc = requireAccessibility()
                    val screen = ScreenCaptureManager.getScreenInfo(this)
                    val x1 = params["x1"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing x1")
                    val y1 = params["y1"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing y1")
                    val x2 = params["x2"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing x2")
                    val y2 = params["y2"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing y2")
                    val durationMs = params["durationMs"]?.jsonPrimitive?.longOrNull ?: 300L
                    val human = params["human"]?.jsonPrimitive?.booleanOrNull ?: false
                    val curve = params["curve"]?.jsonPrimitive?.intOrNull
                    val jitter = params["jitter"]?.jsonPrimitive?.intOrNull
                    val ok = GestureEngine.swipe(acc, x1, y1, x2, y2, durationMs, screen.width, screen.height, human, curve, jitter)
                    buildJsonObject { put("dispatched", ok) }
                }

                "pinch" -> {
                    val acc = requireAccessibility()
                    val screen = ScreenCaptureManager.getScreenInfo(this)
                    val x = params["x"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing x")
                    val y = params["y"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing y")
                    val scale = params["scale"]?.jsonPrimitive?.doubleOrNull ?: throw IllegalArgumentException("Missing scale")
                    val spread = params["spread"]?.jsonPrimitive?.intOrNull ?: 250
                    val durationMs = params["durationMs"]?.jsonPrimitive?.longOrNull ?: 350L
                    val ok = GestureEngine.pinch(acc, x, y, scale, spread, durationMs, screen.width, screen.height)
                    buildJsonObject { put("dispatched", ok); put("scale", scale) }
                }

                "gesture" -> {
                    val acc = requireAccessibility()
                    val screen = ScreenCaptureManager.getScreenInfo(this)
                    val segmentsJson = params["segments"] as? JsonArray
                    if (segmentsJson != null) {
                        val segments = ProtocolJson.json.decodeFromJsonElement<List<GestureSegmentSpec>>(segmentsJson)
                        val ok = GestureEngine.customGestureSegments(acc, segments, screen.width, screen.height)
                        buildJsonObject { put("dispatched", ok); put("segmentCount", segments.size) }
                    } else {
                        val strokesJson = params["strokes"] as? JsonArray ?: throw IllegalArgumentException("Missing strokes or segments")
                        val strokes = ProtocolJson.json.decodeFromJsonElement<List<GestureStrokeSpec>>(strokesJson)
                        val ok = GestureEngine.customGesture(acc, strokes, screen.width, screen.height)
                        buildJsonObject { put("dispatched", ok); put("strokeCount", strokes.size) }
                    }
                }

                "multi_tap" -> {
                    val acc = requireAccessibility()
                    val screen = ScreenCaptureManager.getScreenInfo(this)
                    val ptsJson = params["points"] as? JsonArray ?: throw IllegalArgumentException("Missing points")
                    val points = ProtocolJson.json.decodeFromJsonElement<List<List<Float>>>(ptsJson)
                    val durationMs = params["durationMs"]?.jsonPrimitive?.longOrNull ?: 50L
                    val staggerMs = params["staggerMs"]?.jsonPrimitive?.longOrNull ?: 0L
                    val human = params["human"]?.jsonPrimitive?.booleanOrNull ?: false
                    val jitter = params["jitter"]?.jsonPrimitive?.intOrNull
                    val ok = GestureEngine.multiTap(acc, points, durationMs, staggerMs, human, jitter, screen.width, screen.height)
                    buildJsonObject { put("dispatched", ok); put("fingerCount", points.size) }
                }

                "joystick" -> {
                    val acc = requireAccessibility()
                    val screen = ScreenCaptureManager.getScreenInfo(this)
                    val x = params["x"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing x")
                    val y = params["y"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing y")
                    val angle = params["angle"]?.jsonPrimitive?.doubleOrNull
                    val distance = params["distance"]?.jsonPrimitive?.intOrNull
                    val dx = params["dx"]?.jsonPrimitive?.intOrNull
                    val dy = params["dy"]?.jsonPrimitive?.intOrNull
                    val waypoints = (params["waypoints"] as? JsonArray)?.let {
                        ProtocolJson.json.decodeFromJsonElement<List<List<Float>>>(it)
                    }
                    val moveMs = params["moveMs"]?.jsonPrimitive?.longOrNull
                    val holdMs = params["holdMs"]?.jsonPrimitive?.longOrNull ?: 500L
                    val buttons = (params["buttons"] as? JsonArray)?.let {
                        ProtocolJson.json.decodeFromJsonElement<List<JoystickButtonSpec>>(it)
                    } ?: emptyList()
                    val human = params["human"]?.jsonPrimitive?.booleanOrNull ?: false
                    val jitter = params["jitter"]?.jsonPrimitive?.intOrNull
                    val ok = GestureEngine.joystick(
                        service = acc,
                        x = x,
                        y = y,
                        angleDeg = angle,
                        distance = distance,
                        dx = dx,
                        dy = dy,
                        waypoints = waypoints,
                        moveMs = moveMs,
                        holdMs = holdMs,
                        buttons = buttons,
                        human = human,
                        jitter = jitter,
                        screenWidth = screen.width,
                        screenHeight = screen.height,
                    )
                    buildJsonObject { put("dispatched", ok); put("buttonCount", buttons.size) }
                }

                "two_finger_swipe" -> {
                    val acc = requireAccessibility()
                    val screen = ScreenCaptureManager.getScreenInfo(this)
                    val x1 = params["x1"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing x1")
                    val y1 = params["y1"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing y1")
                    val x2 = params["x2"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing x2")
                    val y2 = params["y2"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing y2")
                    val spacing = params["spacing"]?.jsonPrimitive?.intOrNull ?: 140
                    val durationMs = params["durationMs"]?.jsonPrimitive?.longOrNull ?: 350L
                    val human = params["human"]?.jsonPrimitive?.booleanOrNull ?: false
                    val jitter = params["jitter"]?.jsonPrimitive?.intOrNull
                    val ok = GestureEngine.twoFingerSwipe(acc, x1, y1, x2, y2, spacing, durationMs, human, jitter, screen.width, screen.height)
                    buildJsonObject { put("dispatched", ok); put("spacing", spacing) }
                }

                "rotate" -> {
                    val acc = requireAccessibility()
                    val screen = ScreenCaptureManager.getScreenInfo(this)
                    val x = params["x"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing x")
                    val y = params["y"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing y")
                    val angle = params["angle"]?.jsonPrimitive?.doubleOrNull ?: throw IllegalArgumentException("Missing angle")
                    val radius = params["radius"]?.jsonPrimitive?.intOrNull ?: 200
                    val startAngle = params["startAngle"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                    val durationMs = params["durationMs"]?.jsonPrimitive?.longOrNull ?: 400L
                    val human = params["human"]?.jsonPrimitive?.booleanOrNull ?: false
                    val ok = GestureEngine.rotate(acc, x, y, angle, radius, startAngle, durationMs, human, screen.width, screen.height)
                    buildJsonObject { put("dispatched", ok); put("angle", angle) }
                }

                "combo" -> {
                    val acc = requireAccessibility()
                    val screen = ScreenCaptureManager.getScreenInfo(this)
                    val stepsJson = params["steps"] as? JsonArray
                    val items = if (stepsJson != null) {
                        val steps = ProtocolJson.json.decodeFromJsonElement<List<ComboStepSpec>>(stepsJson)
                        ComboPlanner.planSteps(steps)
                    } else {
                        val x = params["x"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing x")
                        val y = params["y"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing y")
                        val count = params["count"]?.jsonPrimitive?.intOrNull ?: throw IllegalArgumentException("Missing count")
                        val intervalMs = params["intervalMs"]?.jsonPrimitive?.longOrNull ?: 40L
                        val durationMs = params["durationMs"]?.jsonPrimitive?.longOrNull ?: 30L
                        val jitter = params["jitter"]?.jsonPrimitive?.intOrNull
                        val human = params["human"]?.jsonPrimitive?.booleanOrNull ?: false
                        ComboPlanner.planBurst(x, y, count, intervalMs, durationMs, jitter, human)
                    }
                    val runResult = ComboRunner.execute(
                        items = items,
                        isPausedFlow = SafetyGate.isPaused,
                        executor = object : ComboStepExecutor {
                            override suspend fun executeStep(step: ComboStepSpec): Boolean {
                                return when (step.type) {
                                    "tap" -> GestureEngine.tap(
                                        acc,
                                        step.x!!,
                                        step.y!!,
                                        step.durationMs ?: 50L,
                                        screen.width,
                                        screen.height,
                                        step.human,
                                        step.jitter,
                                    )
                                    "swipe" -> GestureEngine.swipe(
                                        acc,
                                        step.x1!!,
                                        step.y1!!,
                                        step.x2!!,
                                        step.y2!!,
                                        step.durationMs ?: 300L,
                                        screen.width,
                                        screen.height,
                                        step.human,
                                        step.curve,
                                        step.jitter,
                                    )
                                    "multi_tap" -> GestureEngine.multiTap(
                                        acc,
                                        step.points!!,
                                        step.durationMs ?: 50L,
                                        step.staggerMs,
                                        step.human,
                                        step.jitter,
                                        screen.width,
                                        screen.height,
                                    )
                                    "key" -> withContext(Dispatchers.Main) {
                                        acc.performNamedGlobalAction(step.key!!)
                                    }
                                    "joystick" -> GestureEngine.joystick(
                                        service = acc,
                                        x = step.x!!,
                                        y = step.y!!,
                                        angleDeg = step.angle,
                                        distance = step.distance,
                                        dx = step.dx,
                                        dy = step.dy,
                                        waypoints = step.waypoints,
                                        moveMs = step.moveMs,
                                        holdMs = step.holdMs ?: 500L,
                                        buttons = step.buttons ?: emptyList(),
                                        human = step.human,
                                        jitter = step.jitter,
                                        screenWidth = screen.width,
                                        screenHeight = screen.height,
                                    )
                                    else -> false
                                }
                            }
                        },
                    )
                    buildJsonObject {
                        put("completedSteps", runResult.completedSteps)
                        put("totalSteps", runResult.totalSteps)
                        put("dispatched", runResult.allSucceeded)
                    }
                }

                "type" -> {
                    val acc = requireAccessibility()
                    val text = params["text"]?.jsonPrimitive?.contentOrNull ?: throw IllegalArgumentException("Missing text")
                    val clear = params["clear"]?.jsonPrimitive?.booleanOrNull ?: false
                    val submit = params["submit"]?.jsonPrimitive?.booleanOrNull ?: false
                    val mode = params["mode"]?.jsonPrimitive?.contentOrNull ?: "auto"
                    val delayMs = params["delayMs"]?.jsonPrimitive?.longOrNull ?: if (mode == "step") 35L else 0L
                    val ok = acc.typeText(text, clear, submit, mode, delayMs)
                    buildJsonObject { put("typed", ok); put("length", text.length); put("mode", mode) }
                }

                "key" -> {
                    val acc = requireAccessibility()
                    val key = params["key"]?.jsonPrimitive?.contentOrNull ?: throw IllegalArgumentException("Missing key")
                    val ok = withContext(Dispatchers.Main) {
                        acc.performNamedGlobalAction(key)
                    }
                    buildJsonObject { put("performed", ok); put("key", key.uppercase()) }
                }

                "launch" -> {
                    val pkg = params["packageName"]?.jsonPrimitive?.contentOrNull
                    val comp = params["component"]?.jsonPrimitive?.contentOrNull
                    val launchIntent = when {
                        !comp.isNullOrBlank() -> {
                            val cn = ComponentName.unflattenFromString(comp)
                                ?: throw IllegalArgumentException("Invalid component format: $comp")
                            Intent().setComponent(cn)
                        }
                        !pkg.isNullOrBlank() -> packageManager.getLaunchIntentForPackage(pkg)
                            ?: throw IllegalArgumentException("App not installed or not launchable: $pkg")
                        else -> throw IllegalArgumentException("launch requires packageName or component")
                    }
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        (PilotAccessibilityService.instance ?: this).startActivity(launchIntent)
                    } catch (e: ActivityNotFoundException) {
                        throw IllegalArgumentException("Target activity not found: ${comp ?: pkg}", e)
                    }
                    buildJsonObject { put("launched", comp ?: pkg ?: "") }
                }

                "open_url" -> {
                    val url = params["url"]?.jsonPrimitive?.contentOrNull?.trim()
                        ?: throw IllegalArgumentException("Missing url")
                    val uri = Uri.parse(url)
                    require(!uri.scheme.isNullOrBlank()) { "URL must include a scheme (e.g. https://...)" }
                    val viewIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    try {
                        (PilotAccessibilityService.instance ?: this).startActivity(viewIntent)
                    } catch (e: ActivityNotFoundException) {
                        throw IllegalArgumentException("No app available to open URL: $url", e)
                    }
                    buildJsonObject { put("opened", url) }
                }

                "clipboard" -> {
                    val action = params["action"]?.jsonPrimitive?.contentOrNull
                        ?: throw IllegalArgumentException("Missing action")
                    withContext(Dispatchers.Main) {
                        val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        if (action == "set") {
                            val text = params["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            cb.setPrimaryClip(ClipData.newPlainText("droidpilot", text))
                            buildJsonObject { put("updated", true) }
                        } else if (action == "get") {
                            val text = cb.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                                ?.coerceToText(this@PilotForegroundService)?.toString().orEmpty()
                            buildJsonObject { put("text", text) }
                        } else {
                            throw IllegalArgumentException("clipboard action must be 'get' or 'set'")
                        }
                    }
                }

                "audio" -> {
                    val durationSec = params["durationSec"]?.jsonPrimitive?.intOrNull ?: 5
                    val source = params["source"]?.jsonPrimitive?.contentOrNull ?: "internal"
                    val capture = InternalAudioRecorder.recordWav(this, durationSec, source)
                    val sha256 = HmacAuth.sha256Hex(capture.wavBytes)
                    val totalChunks = wsClient.sendBinaryPayload(
                        id = id,
                        kind = "audio",
                        mime = "audio/wav",
                        bytes = capture.wavBytes,
                        sha256 = sha256,
                    )
                    buildJsonObject {
                        put("durationSec", capture.durationSec)
                        put("source", capture.source)
                        put("sampleRate", capture.sampleRate)
                        put("channels", capture.channels)
                        put("drmOrOptOutWarning", capture.drmOrOptOutWarning)
                        put("hasBinary", true)
                        put("totalChunks", totalChunks)
                        put("sha256", sha256)
                    }
                }

                "files.ls" -> {
                    val path = params["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val entries = storageBridge.list(this, path)
                    buildJsonObject {
                        put("path", path)
                        put("entries", ProtocolJson.json.encodeToJsonElement(entries))
                    }
                }

                "files.read" -> {
                    val path = params["path"]?.jsonPrimitive?.contentOrNull ?: throw IllegalArgumentException("Missing path")
                    val bytes = storageBridge.read(this, path)
                    val sha256 = HmacAuth.sha256Hex(bytes)
                    val totalChunks = wsClient.sendBinaryPayload(
                        id = id,
                        kind = "file_download",
                        mime = "application/octet-stream",
                        bytes = bytes,
                        sha256 = sha256,
                    )
                    buildJsonObject {
                        put("path", path)
                        put("byteLength", bytes.size)
                        put("hasBinary", true)
                        put("totalChunks", totalChunks)
                        put("sha256", sha256)
                    }
                }

                "files.write" -> {
                    val path = params["path"]?.jsonPrimitive?.contentOrNull ?: throw IllegalArgumentException("Missing path")
                    val bytes = uploadedBytes ?: throw IllegalArgumentException("Missing binary upload payload for files.write")
                    val expectedSha = params["sha256"]?.jsonPrimitive?.contentOrNull
                    if (!expectedSha.isNullOrBlank()) {
                        val actualSha = HmacAuth.sha256Hex(bytes)
                        require(actualSha == expectedSha.lowercase()) {
                            "files.write SHA-256 checksum mismatch."
                        }
                    }
                    val approved = SafetyGate.requestConfirmationIfNeeded(
                        actionTitle = "Write File",
                        description = "Allow agent to write ${bytes.size} bytes to \"$path\"?",
                        onPromptDismissed = { cancelConfirmationNotification() },
                    ) { pending ->
                        postConfirmationNotification(pending.id, pending.actionTitle, pending.description)
                    }
                    if (!approved) {
                        throw UserDeniedException("User denied files.write to $path")
                    }
                    val written = storageBridge.write(this, path, bytes)
                    buildJsonObject { put("path", path); put("bytesWritten", written) }
                }

                "files.mkdir" -> {
                    val path = params["path"]?.jsonPrimitive?.contentOrNull ?: throw IllegalArgumentException("Missing path")
                    val created = storageBridge.mkdir(this, path)
                    buildJsonObject { put("path", path); put("created", created) }
                }

                else -> throw IllegalArgumentException("Unknown command: $command")
            }

            SafetyGate.recordLog(command, true)
            wsClient.sendCommandResponse(id = id, ok = true, data = data)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            val code = when (t) {
                is PausedByUserException -> ErrorCodes.ERR_PAUSED_BY_USER
                is AccessibilityDisabledException -> ErrorCodes.ERR_ACCESSIBILITY_DISABLED
                is MediaProjectionRequiredException -> ErrorCodes.ERR_MEDIA_PROJECTION_REQUIRED
                is AudioBlockedException -> ErrorCodes.ERR_AUDIO_BLOCKED_BY_APP
                is StoragePermissionException -> ErrorCodes.ERR_STORAGE_PERMISSION
                is UserDeniedException -> ErrorCodes.ERR_USER_DENIED
                is IllegalArgumentException,
                is FileNotFoundException,
                is SecurityException,
                -> ErrorCodes.ERR_INVALID_PAYLOAD
                else -> ErrorCodes.ERR_INTERNAL
            }
            SafetyGate.recordLog("$command ($code)", false)
            wsClient.sendCommandResponse(
                id = id,
                ok = false,
                error = CmdErrorDto(code, t.message ?: "Command failed"),
            )
        }
    }

    private fun requireAccessibility(): PilotAccessibilityService {
        return PilotAccessibilityService.instance ?: throw AccessibilityDisabledException()
    }

    private class AccessibilityDisabledException : IllegalStateException("AccessibilityService is not enabled.")
    private class UserDeniedException(message: String) : SecurityException(message)
}
