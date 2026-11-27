package dev.droidpilot.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import dev.droidpilot.app.protocol.UiElementDto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class PilotAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: PilotAccessibilityService? = null
            private set

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _activePackage = MutableStateFlow<String?>(null)
        val activePackage: StateFlow<String?> = _activePackage.asStateFlow()
    }

    private val screenshotExecutor = Executors.newSingleThreadExecutor()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString()
        if (!pkg.isNullOrBlank()) {
            _activePackage.value = pkg
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        _isConnected.value = false
        screenshotExecutor.shutdownNow()
        super.onDestroy()
    }

    fun dumpUiTree(includeAll: Boolean): List<UiElementDto> {
        val root = rootInActiveWindow ?: return emptyList()
        return UiTreeSerializer.serialize(root, includeAll)
    }

    fun getCurrentPackage(): String? {
        return rootInActiveWindow?.packageName?.toString() ?: _activePackage.value
    }

    fun performNamedGlobalAction(key: String): Boolean {
        val normalized = key.uppercase()
        if (normalized == "ENTER") {
            val root = rootInActiveWindow
            val target = findFocusNode(root) ?: root?.let { findFirstEditable(it) }
            if (target != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                    return true
                }
            }
            return false
        }
        val actionId = when (normalized) {
            "HOME" -> GLOBAL_ACTION_HOME
            "BACK" -> GLOBAL_ACTION_BACK
            "RECENTS" -> GLOBAL_ACTION_RECENTS
            "NOTIFICATIONS" -> GLOBAL_ACTION_NOTIFICATIONS
            "QUICK_SETTINGS" -> GLOBAL_ACTION_QUICK_SETTINGS
            "POWER_DIALOG" -> GLOBAL_ACTION_POWER_DIALOG
            else -> return false
        }
        return performGlobalAction(actionId)
    }

    fun typeText(text: String, clear: Boolean, submit: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = findFocusNode(root) ?: findFirstEditable(root) ?: return false

        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val existingText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && target.isShowingHintText) {
            ""
        } else {
            target.text?.toString().orEmpty()
        }
        val payloadText = if (clear) text else existingText + text

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, payloadText)
        }
        var applied = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        // Fallback to clipboard paste for custom WebViews or editors blocking ACTION_SET_TEXT
        if (!applied) {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (clipboard != null) {
                if (clear) {
                    val emptyArgs = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                    }
                    if (!target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, emptyArgs) && existingText.isNotEmpty()) {
                        val selArgs = Bundle().apply {
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existingText.length)
                        }
                        target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                    }
                }
                clipboard.setPrimaryClip(ClipData.newPlainText("droidpilot_input", text))
                applied = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }
        }

        if (applied && submit && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return applied
    }

    @RequiresApi(Build.VERSION_CODES.R)
    suspend fun captureScreenshotPng(): ByteArray {
        return suspendCancellableCoroutine { cont ->
            try {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    screenshotExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            val hwBuffer = screenshot.hardwareBuffer
                            try {
                                val wrapped = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                                    ?: error("Failed to wrap screenshot hardware buffer")
                                val soft = try {
                                    wrapped.copy(Bitmap.Config.ARGB_8888, false)
                                        ?: error("Failed to copy screenshot bitmap")
                                } finally {
                                    wrapped.recycle()
                                }
                                val bytes = try {
                                    ByteArrayOutputStream().use { out ->
                                        soft.compress(Bitmap.CompressFormat.PNG, 100, out)
                                        out.toByteArray()
                                    }
                                } finally {
                                    soft.recycle()
                                }
                                if (cont.isActive) cont.resume(bytes)
                            } catch (t: Throwable) {
                                if (cont.isActive) cont.resumeWithException(t)
                            } finally {
                                hwBuffer.close()
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            if (cont.isActive) {
                                cont.resumeWithException(
                                    IllegalStateException("AccessibilityService.takeScreenshot failed with code $errorCode"),
                                )
                            }
                        }
                    },
                )
            } catch (e: RejectedExecutionException) {
                if (cont.isActive) {
                    cont.resumeWithException(IllegalStateException("AccessibilityService screenshot executor unavailable.", e))
                }
            }
        }
    }

    private fun findFocusNode(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        return root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo, depth: Int = 0): AccessibilityNodeInfo? {
        if (depth > 40) return null
        if (node.isEditable && node.isEnabled) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = findFirstEditable(child, depth + 1)
            if (match != null) return match
        }
        return null
    }
}
