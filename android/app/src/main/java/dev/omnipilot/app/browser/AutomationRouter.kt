package dev.omnipilot.app.browser

/**
 * App-level automation mode governing hybrid routing between native Android OS automation
 * (AccessibilityService / MediaProjection) and the built-in WebView browser engine.
 */
enum class AutomationMode(val wireName: String, val label: String) {
    AUTO("auto", "Auto"),
    WEBVIEW_ONLY("webview_only", "WebView Only"),
    NATIVE_ONLY("native_only", "Native Only");

    companion object {
        fun fromWireName(value: String?): AutomationMode {
            return entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: AUTO
        }
    }
}

enum class ExecutionTarget {
    WEBVIEW,
    NATIVE,
    UNSUPPORTED,
    ACCESSIBILITY_REQUIRED,
}

data class RoutingDecision(
    val target: ExecutionTarget,
    val reason: String? = null,
)

/**
 * Pure deterministic command router shared between PilotForegroundService and JVM unit tests.
 */
object CommandRouter {
    private val GENERAL_WEBVIEW_OR_NATIVE_COMMANDS = setOf(
        "ui_tree",
        "tap",
        "click",
        "move",
        "scroll",
        "swipe",
        "long_press",
        "pinch",
        "gesture",
        "multi_tap",
        "joystick",
        "two_finger_swipe",
        "rotate",
        "combo",
        "type",
        "key",
        "open_url",
    )

    private val ALWAYS_NATIVE_OR_SYSTEM_COMMANDS = setOf(
        "device_info",
        "clipboard",
        "audio",
        "files.ls",
        "files.read",
        "files.write",
        "files.mkdir",
    )

    fun resolve(
        command: String,
        mode: AutomationMode,
        accessibilityActive: Boolean,
        screenshotMethod: String = "auto",
    ): RoutingDecision {
        return when (command) {
            "browser" -> {
                if (mode == AutomationMode.NATIVE_ONLY) {
                    RoutingDecision(
                        ExecutionTarget.UNSUPPORTED,
                        "In-app browser engine is disabled while Automation Mode is set to Native Only.",
                    )
                } else {
                    RoutingDecision(ExecutionTarget.WEBVIEW)
                }
            }

            "screenshot" -> resolveScreenshot(mode, accessibilityActive, screenshotMethod)

            in GENERAL_WEBVIEW_OR_NATIVE_COMMANDS -> {
                when (mode) {
                    AutomationMode.WEBVIEW_ONLY -> RoutingDecision(ExecutionTarget.WEBVIEW)
                    AutomationMode.NATIVE_ONLY -> RoutingDecision(ExecutionTarget.NATIVE)
                    AutomationMode.AUTO -> if (accessibilityActive) {
                        RoutingDecision(ExecutionTarget.NATIVE)
                    } else {
                        RoutingDecision(ExecutionTarget.WEBVIEW)
                    }
                }
            }

            "launch" -> {
                when (mode) {
                    AutomationMode.WEBVIEW_ONLY -> RoutingDecision(
                        ExecutionTarget.UNSUPPORTED,
                        "App launch is disabled in WebView Only mode; use open_url or browser new-tab.",
                    )
                    AutomationMode.AUTO -> if (accessibilityActive) {
                        RoutingDecision(ExecutionTarget.NATIVE)
                    } else {
                        RoutingDecision(
                            ExecutionTarget.ACCESSIBILITY_REQUIRED,
                            "AccessibilityService is disabled; enable Accessibility or use open_url / browser commands.",
                        )
                    }
                    AutomationMode.NATIVE_ONLY -> RoutingDecision(ExecutionTarget.NATIVE)
                }
            }

            "windows", "shell" -> RoutingDecision(
                ExecutionTarget.UNSUPPORTED,
                "Desktop window/shell commands are not supported on Android (zero-ADB policy).",
            )

            in ALWAYS_NATIVE_OR_SYSTEM_COMMANDS -> RoutingDecision(ExecutionTarget.NATIVE)

            else -> RoutingDecision(ExecutionTarget.NATIVE)
        }
    }

    private fun resolveScreenshot(
        mode: AutomationMode,
        accessibilityActive: Boolean,
        method: String,
    ): RoutingDecision {
        return when (method) {
            "webview", "browser" -> {
                if (mode == AutomationMode.NATIVE_ONLY) {
                    RoutingDecision(
                        ExecutionTarget.UNSUPPORTED,
                        "WebView screenshot (--method $method) is disabled while Automation Mode is Native Only.",
                    )
                } else {
                    RoutingDecision(ExecutionTarget.WEBVIEW)
                }
            }

            "accessibility", "projection" -> {
                if (mode == AutomationMode.WEBVIEW_ONLY) {
                    RoutingDecision(
                        ExecutionTarget.UNSUPPORTED,
                        "Native screenshot (--method $method) is disabled while Automation Mode is WebView Only.",
                    )
                } else {
                    RoutingDecision(ExecutionTarget.NATIVE)
                }
            }

            else -> { // "auto"
                when (mode) {
                    AutomationMode.WEBVIEW_ONLY -> RoutingDecision(ExecutionTarget.WEBVIEW)
                    AutomationMode.NATIVE_ONLY -> RoutingDecision(ExecutionTarget.NATIVE)
                    AutomationMode.AUTO -> if (accessibilityActive) {
                        RoutingDecision(ExecutionTarget.NATIVE)
                    } else {
                        RoutingDecision(ExecutionTarget.WEBVIEW)
                    }
                }
            }
        }
    }

    /**
     * Pure tab cap & selection rules shared with WebViewTabManager.
     */
    const val MAX_TABS = 10

    fun canOpenTab(currentTabCount: Int): Boolean = currentTabCount < MAX_TABS

    fun nextActiveTabAfterClose(
        tabIds: List<Int>,
        currentActiveTabId: Int?,
        closingTabId: Int,
    ): Int? {
        val idx = tabIds.indexOf(closingTabId)
        if (idx == -1) return currentActiveTabId
        val remaining = tabIds.filter { it != closingTabId }
        if (remaining.isEmpty()) return null
        if (currentActiveTabId != null && currentActiveTabId != closingTabId && currentActiveTabId in remaining) {
            return currentActiveTabId
        }
        val nextIdx = idx.coerceAtMost(remaining.lastIndex)
        return remaining[nextIdx]
    }
}
