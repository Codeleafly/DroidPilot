package dev.omnipilot.app.browser

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import kotlinx.coroutines.CancellationException
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import dev.omnipilot.app.capture.ScreenCaptureManager
import dev.omnipilot.app.protocol.ProtocolJson
import dev.omnipilot.app.protocol.ScreenInfo
import dev.omnipilot.app.protocol.UiElementDto
import dev.omnipilot.app.protocol.ValidatedBrowser
import dev.omnipilot.app.protocol.ValidatedKey
import dev.omnipilot.app.security.PausedByUserException
import dev.omnipilot.app.security.SafetyGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

data class WebViewTabSnapshot(
    val id: Int,
    val title: String,
    val url: String,
    val isLoading: Boolean,
    val canGoBack: Boolean,
    val canGoForward: Boolean,
    val active: Boolean,
)

data class BrowserUiState(
    val tabs: List<WebViewTabSnapshot> = emptyList(),
    val activeTabId: Int? = null,
    val desktopMode: Boolean = false,
    val lastBlockedUrl: String? = null,
)

data class WebViewCapturedScreen(
    val pngBytes: ByteArray,
    val screen: ScreenInfo,
    val activePackage: String,
    val activeWindow: String,
    val url: String,
    val elements: List<UiElementDto>,
)

class WebViewTargetNotFoundException(message: String) : IllegalStateException(message)
class WebViewUserDeniedException(message: String) : SecurityException(message)

/**
 * Service-retained in-app WebView browser engine.
 * All WebView construction, layout, rendering, JS injection, and destruction
 * execute strictly on Android's main looper.
 */
object WebViewTabManager {
    const val MAX_TABS = CommandRouter.MAX_TABS
    private const val DEFAULT_DESKTOP_UA =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private class TabEntry(
        val id: Int,
        val webView: WebView,
        var title: String = "New Tab",
        var url: String = "about:blank",
        var isLoading: Boolean = false,
        var canGoBack: Boolean = false,
        var canGoForward: Boolean = false,
        @Volatile var destroyed: Boolean = false,
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val tabs = mutableListOf<TabEntry>()
    private var nextTabId = 1
    private var activeTabId: Int? = null
    @Volatile
    private var appContext: Context? = null
    private var defaultMobileUa: String? = null
    private var desktopMode = false
    @Volatile
    private var viewportWidth = 1080
    @Volatile
    private var viewportHeight = 1920
    @Volatile
    private var hasViewportOverride = false

    private val pendingAsyncCalls = ConcurrentHashMap<String, CompletableDeferred<String>>()

    private val _uiState = MutableStateFlow(BrowserUiState())
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    private class NativeJsBridge {
        @JavascriptInterface
        fun onResult(callId: String, resultJson: String) {
            pendingAsyncCalls.remove(callId)?.complete(resultJson)
        }
    }

    private val jsBridge = NativeJsBridge()

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (!hasViewportOverride) {
            val screen = runCatching { ScreenCaptureManager.getScreenInfo(app) }.getOrNull()
            if (screen != null && screen.width > 0 && screen.height > 0) {
                viewportWidth = screen.width
                viewportHeight = (screen.height * 0.82f).toInt().coerceAtLeast(640)
            }
        }
    }

    fun updateViewportSize(width: Int, height: Int) {
        if (width >= 200 && height >= 200) {
            hasViewportOverride = true
            viewportWidth = width
            viewportHeight = height
        }
    }

    suspend fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return block()
        }
        return withContext(Dispatchers.Main.immediate) {
            block()
        }
    }

    suspend fun ensureActiveTab(context: Context): Int {
        init(context)
        return onMain {
            val current = resolveTabEntry(null)
            if (current != null) return@onMain current.id
            createTabOnMain("about:blank", makeActive = true).id
        }
    }

    suspend fun openTab(context: Context, url: String? = null): WebViewTabSnapshot {
        init(context)
        val validatedUrl = if (url != null) UrlPolicy.requireAllowedHttpUrl(url) else "about:blank"
        return onMain {
            val entry = createTabOnMain(validatedUrl, makeActive = true)
            snapshotFor(entry)
        }
    }

    suspend fun openUrl(context: Context, url: String): WebViewTabSnapshot {
        init(context)
        val validatedUrl = UrlPolicy.requireAllowedHttpUrl(url)
        return onMain {
            val entry = if (CommandRouter.canOpenTab(tabs.size)) {
                createTabOnMain(validatedUrl, makeActive = true)
            } else {
                val active = resolveTabEntry(null)
                    ?: throw IllegalStateException("Maximum tab limit ($MAX_TABS) reached.")
                activeTabId = active.id
                active.url = validatedUrl
                active.isLoading = true
                active.webView.loadUrl(validatedUrl)
                publishStateOnMain()
                active
            }
            snapshotFor(entry)
        }
    }

    suspend fun navigateTab(context: Context, tabId: Int?, url: String) {
        init(context)
        val validated = UrlPolicy.requireAllowedHttpUrl(url)
        onMain {
            val entry = resolveTabEntry(tabId) ?: createTabOnMain(validated, makeActive = true)
            if (entry.url != validated || entry.webView.url != validated) {
                entry.url = validated
                entry.isLoading = true
                entry.webView.loadUrl(validated)
            }
            publishStateOnMain()
        }
    }

    suspend fun selectTab(tabId: Int) {
        onMain {
            val entry = tabs.firstOrNull { it.id == tabId }
                ?: throw WebViewTargetNotFoundException("Tab [$tabId] not found.")
            activeTabId = entry.id
            publishStateOnMain()
        }
    }

    suspend fun closeTab(tabId: Int? = null): Int {
        return onMain {
            val entry = resolveTabEntry(tabId)
                ?: throw WebViewTargetNotFoundException(
                    if (tabId != null) "Tab [$tabId] not found." else "No open browser tabs to close.",
                )
            val closedId = entry.id
            val tabIds = tabs.map { it.id }
            activeTabId = CommandRouter.nextActiveTabAfterClose(tabIds, activeTabId, closedId)
            tabs.remove(entry)
            destroyWebViewOnMain(entry)
            publishStateOnMain()
            closedId
        }
    }

    suspend fun goBack(tabId: Int? = null): Pair<Int, Boolean> {
        return onMain {
            val entry = resolveTabEntry(tabId)
                ?: throw WebViewTargetNotFoundException("No matching browser tab found.")
            val can = entry.webView.canGoBack()
            if (can) {
                entry.webView.goBack()
            }
            entry.canGoBack = entry.webView.canGoBack()
            entry.canGoForward = entry.webView.canGoForward()
            publishStateOnMain()
            entry.id to can
        }
    }

    suspend fun goForward(tabId: Int? = null): Pair<Int, Boolean> {
        return onMain {
            val entry = resolveTabEntry(tabId)
                ?: throw WebViewTargetNotFoundException("No matching browser tab found.")
            val can = entry.webView.canGoForward()
            if (can) {
                entry.webView.goForward()
            }
            entry.canGoBack = entry.webView.canGoBack()
            entry.canGoForward = entry.webView.canGoForward()
            publishStateOnMain()
            entry.id to can
        }
    }

    suspend fun reload(tabId: Int? = null): Int {
        return onMain {
            val entry = resolveTabEntry(tabId)
                ?: throw WebViewTargetNotFoundException("No matching browser tab found.")
            entry.isLoading = true
            entry.webView.reload()
            publishStateOnMain()
            entry.id
        }
    }

    suspend fun setDesktopMode(context: Context, enabled: Boolean) {
        init(context)
        onMain {
            desktopMode = enabled
            for (entry in tabs) {
                applyUserAgentOnMain(entry.webView, enabled)
            }
            resolveTabEntry(null)?.let {
                it.isLoading = true
                it.webView.reload()
            }
            publishStateOnMain()
        }
    }

    fun clearBlockedUrlBanner() {
        _uiState.update { it.copy(lastBlockedUrl = null) }
    }

    /**
     * Returns the live active WebView on the main thread, detaching it only if attached to a different
     * parent, and binding its MutableContextWrapper safely to [targetContainer]'s context while displayed.
     */
    fun obtainActiveWebViewForDisplay(targetContainer: ViewGroup? = null): WebView? {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "obtainActiveWebViewForDisplay must run on the main looper."
        }
        val entry = resolveTabEntry(null) ?: return null
        val wv = entry.webView
        val currentParent = wv.parent as? ViewGroup
        if (currentParent != null && currentParent !== targetContainer) {
            currentParent.removeView(wv)
            resetWebViewContextOnMain(wv)
        }
        if (targetContainer != null) {
            (wv.context as? MutableContextWrapper)?.baseContext = targetContainer.context
        }
        return wv
    }

    fun detachContainerWebViews(container: ViewGroup) {
        val detach = {
            for (i in 0 until container.childCount) {
                val child = container.getChildAt(i)
                if (child is WebView) {
                    resetWebViewContextOnMain(child)
                }
            }
            container.removeAllViews()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            detach()
        } else {
            mainHandler.post(detach)
        }
    }

    fun detachWebViewFromDisplay(webView: WebView) {
        val detach = {
            (webView.parent as? ViewGroup)?.removeView(webView)
            resetWebViewContextOnMain(webView)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            detach()
        } else {
            mainHandler.post(detach)
        }
    }

    private fun resetWebViewContextOnMain(webView: WebView) {
        val app = appContext ?: return
        (webView.context as? MutableContextWrapper)?.baseContext = app
    }

    fun abortPendingActions() {
        val entries = pendingAsyncCalls.entries.toList()
        for ((callId, deferred) in entries) {
            pendingAsyncCalls.remove(callId)
            deferred.cancel(CancellationException("Paused by user"))
        }
        mainHandler.post {
            for (entry in tabs) {
                runCatching {
                    entry.webView.evaluateJavascript(
                        "globalThis.__omniPilotWvAbort && globalThis.__omniPilotWvAbort();",
                        null,
                    )
                }
            }
        }
    }

    fun destroyAll() {
        val entries = pendingAsyncCalls.entries.toList()
        for ((callId, deferred) in entries) {
            pendingAsyncCalls.remove(callId)
            deferred.cancel(CancellationException("Service stopped"))
        }
        val cleanup = {
            val copy = tabs.toList()
            tabs.clear()
            activeTabId = null
            nextTabId = 1
            for (entry in copy) {
                destroyWebViewOnMain(entry)
            }
            publishStateOnMain()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            cleanup()
        } else {
            mainHandler.post(cleanup)
        }
    }

    suspend fun listTabs(context: Context): JsonObject {
        init(context)
        return onMain {
            val list = tabs.mapIndexed { idx, entry ->
                buildJsonObject {
                    put("id", entry.id)
                    put("windowId", 1)
                    put("index", idx)
                    put("title", entry.title.ifBlank { "(untitled)" })
                    put("url", entry.url)
                    put("active", entry.id == activeTabId)
                    put("status", if (entry.isLoading) "loading" else "complete")
                    put("canGoBack", entry.canGoBack)
                    put("canGoForward", entry.canGoForward)
                }
            }
            buildJsonObject {
                put("tabs", buildJsonArray { list.forEach { add(it) } })
                if (activeTabId != null) put("activeTabId", activeTabId!!) else put("activeTabId", JsonNull)
                put("windowCount", 1)
            }
        }
    }

    suspend fun executeBrowserCommand(
        context: Context,
        req: ValidatedBrowser,
        onConfirmPost: (String, String, String) -> Unit,
        onConfirmDismiss: (String) -> Unit,
    ): JsonElement {
        if (SafetyGate.isPaused.value) throw PausedByUserException()
        init(context)
        return when (req.action) {
            "tabs" -> listTabs(context)
            "new-tab" -> {
                val validatedUrl = if (req.url != null) UrlPolicy.requireAllowedHttpUrl(req.url) else "about:blank"
                val (created, index) = onMain {
                    val entry = createTabOnMain(validatedUrl, makeActive = true)
                    snapshotFor(entry) to tabs.indexOfFirst { it.id == entry.id }.coerceAtLeast(0)
                }
                buildJsonObject {
                    put("tab", tabSnapshotToJson(created, index))
                }
            }
            "close-tab" -> {
                val closedId = closeTab(req.tabId)
                buildJsonObject { put("closedTabId", closedId) }
            }
            "back" -> {
                val (tid, navigated) = goBack(req.tabId)
                buildJsonObject { put("tabId", tid); put("navigated", navigated) }
            }
            "forward" -> {
                val (tid, navigated) = goForward(req.tabId)
                buildJsonObject { put("tabId", tid); put("navigated", navigated) }
            }
            "reload" -> {
                val tid = reload(req.tabId)
                buildJsonObject { put("tabId", tid) }
            }
            "eval" -> {
                val script = req.script ?: throw IllegalArgumentException("browser eval requires non-empty script.")
                if (!SafetyGate.allowBrowserEval.value) {
                    throw WebViewUserDeniedException(
                        "Remote browser eval is disabled. Enable \"Allow Browser Eval\" in OmniPilot app.",
                    )
                }
                val tabMeta = onMain {
                    val entry = resolveTabEntry(req.tabId)
                        ?: throw WebViewTargetNotFoundException(
                            if (req.tabId != null) "Tab [${req.tabId}] not found." else "No active browser tab.",
                        )
                    Triple(entry.id, entry.title, entry.url)
                }
                val preview = script.trim().take(180)
                val approved = SafetyGate.requestConfirmationIfNeeded(
                    actionTitle = "Allow Browser JS Eval?",
                    description = "Tab [${tabMeta.first}]: ${tabMeta.second.ifBlank { tabMeta.third }}\nScript: $preview",
                    onPromptDismissed = onConfirmDismiss,
                    onPromptPosted = { pending ->
                        onConfirmPost(pending.id, pending.actionTitle, pending.description)
                    },
                )
                if (SafetyGate.isPaused.value) {
                    throw PausedByUserException()
                }
                if (!approved) {
                    throw WebViewUserDeniedException("Browser JS evaluation denied by user or timed out.")
                }
                val result = evaluateUserScript(tabMeta.first, script)
                buildJsonObject {
                    put("tabId", tabMeta.first)
                    put("result", result)
                }
            }
            else -> throw IllegalArgumentException("Unsupported browser action '${req.action}'.")
        }
    }

    suspend fun getUiTree(
        context: Context,
        includeAll: Boolean,
        tabId: Int? = null,
    ): JsonObject {
        if (SafetyGate.isPaused.value) throw PausedByUserException()
        init(context)
        val (entry, dims) = prepareTabForCommand(context, tabId)
        val vpJson = buildViewportJson(context, dims.first, dims.second)
        val paramsJson = buildJsonObject { put("includeAll", includeAll) }
        val resObj = invokeSyncBridge(entry.webView, "ui_tree", paramsJson, vpJson)
        if (SafetyGate.isPaused.value) throw PausedByUserException()
        val dataObj = resObj["data"]?.jsonObject
            ?: throw IllegalStateException("Malformed ui_tree response from WebView.")
        return dataObj
    }

    suspend fun captureScreenshot(
        context: Context,
        includeUi: Boolean,
        includeAll: Boolean,
        tabId: Int? = null,
    ): WebViewCapturedScreen {
        if (SafetyGate.isPaused.value) throw PausedByUserException()
        init(context)
        val (entry, _) = prepareTabForCommand(context, tabId)
        val screenInfo = ScreenCaptureManager.getScreenInfo(context)
        // Wait briefly for visual state if attached, else do a roundtrip so layout is committed.
        if (onMain { entry.webView.isAttachedToWindow }) {
            awaitVisualState(entry.webView)
        } else {
            evaluateRawJs(entry.webView, "void 0")
        }
        if (SafetyGate.isPaused.value) throw PausedByUserException()

        val (bitmap, actualW, actualH) = onMain {
            val (curW, curH) = ensureMeasuredAndLaidOutOnMain(entry.webView)
            val bmp = Bitmap.createBitmap(curW, curH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.WHITE)
            canvas.save()
            // View.draw(canvas) expects the canvas to be translated by (-scrollX, -scrollY)
            // so scrolled content aligns 1:1 with viewport-relative getBoundingClientRect() bounds.
            canvas.translate(-entry.webView.scrollX.toFloat(), -entry.webView.scrollY.toFloat())
            entry.webView.draw(canvas)
            canvas.restore()
            Triple(bmp, curW, curH)
        }

        val vpScreen = ScreenInfo(
            width = actualW,
            height = actualH,
            densityDpi = screenInfo.densityDpi,
            rotation = screenInfo.rotation,
        )

        val pngBytes = try {
            withContext(Dispatchers.Default) {
                ByteArrayOutputStream().use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    out.toByteArray()
                }
            }
        } finally {
            bitmap.recycle()
        }

        val vpJson = buildViewportJson(context, actualW, actualH)
        val syncCmd = if (includeUi) "ui_tree" else "viewport_info"
        val syncParams = buildJsonObject { put("includeAll", includeAll) }
        val syncRes = runCatching { invokeSyncBridge(entry.webView, syncCmd, syncParams, vpJson) }.getOrNull()
        val dataObj = syncRes?.get("data")?.jsonObject

        val elements = if (includeUi && dataObj?.get("elements") != null) {
            runCatching {
                ProtocolJson.json.decodeFromJsonElement<List<UiElementDto>>(dataObj["elements"]!!)
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        val activePackage = dataObj?.get("activePackage")?.jsonPrimitive?.content ?: entry.url
        val activeWindow = dataObj?.get("activeWindow")?.jsonPrimitive?.content ?: entry.title
        val currentUrl = dataObj?.get("url")?.jsonPrimitive?.content ?: entry.url

        return WebViewCapturedScreen(
            pngBytes = pngBytes,
            screen = vpScreen,
            activePackage = activePackage,
            activeWindow = activeWindow,
            url = currentUrl,
            elements = elements,
        )
    }

    suspend fun dispatchDomCommand(
        context: Context,
        command: String,
        params: JsonObject,
        tabId: Int? = null,
        timeoutMs: Long = 65_000L,
    ): JsonObject {
        if (SafetyGate.isPaused.value) throw PausedByUserException()
        init(context)
        val (entry, dims) = prepareTabForCommand(context, tabId)
        val vpJson = buildViewportJson(context, dims.first, dims.second)
        val resObj = invokeAsyncBridge(entry.webView, command, params, vpJson, timeoutMs)
        return resObj["data"]?.jsonObject ?: JsonObject(emptyMap())
    }

    suspend fun dispatchKey(
        context: Context,
        req: ValidatedKey,
        tabId: Int? = null,
    ): JsonObject {
        if (SafetyGate.isPaused.value) throw PausedByUserException()
        init(context)
        val parsed = req.toParsedCombo()
        val normMods = parsed.modifiers.map { WebViewDomBridge.normalizeCanonicalModifier(it) }.distinct()
        val canonical = buildList {
            addAll(normMods)
            parsed.primaryKey?.let { add(it) }
        }.joinToString("+")

        if (req.action == "press") {
            val browserHandled = handleBrowserShortcutIfApplicable(context, canonical, req.repeat, tabId)
            if (browserHandled != null) return browserHandled
        }

        var clipboardText: String? = null
        if ((canonical == "CTRL+V" || canonical == "META+V") && req.action == "press") {
            clipboardText = onMain {
                val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cb?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                    ?.coerceToText(context)?.toString()
            }
        }

        val payload = WebViewDomBridge.buildKeyPayload(req, clipboardText)
        val data = dispatchDomCommand(context, "key", payload, tabId)
        val copiedText = (data["copiedText"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (copiedText != null) {
            onMain {
                val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cb?.setPrimaryClip(ClipData.newPlainText("omnipilot", copiedText))
            }
        }
        return data
    }

    private suspend fun handleBrowserShortcutIfApplicable(
        context: Context,
        canonical: String,
        repeat: Int,
        tabId: Int?,
    ): JsonObject? {
        val isShortcut = canonical in setOf(
            "CTRL+W", "META+W", "CTRL+T", "META+T",
            "CTRL+R", "META+R", "F5",
            "ALT+LEFT", "BACK", "ALT+RIGHT",
            "CTRL+TAB", "CTRL+SHIFT+TAB",
        ) || Regex("^(CTRL|META)\\+[1-9]$").matches(canonical)

        if (!isShortcut) return null

        for (i in 0 until repeat) {
            if (SafetyGate.isPaused.value) throw PausedByUserException()
            when {
                canonical == "CTRL+W" || canonical == "META+W" -> closeTab(tabId)
                canonical == "CTRL+T" || canonical == "META+T" -> openTab(context, null)
                canonical == "CTRL+R" || canonical == "META+R" || canonical == "F5" -> reload(tabId)
                canonical == "ALT+LEFT" || canonical == "BACK" -> goBack(tabId)
                canonical == "ALT+RIGHT" -> goForward(tabId)
                canonical == "CTRL+TAB" || canonical == "CTRL+SHIFT+TAB" -> {
                    onMain {
                        if (tabs.size > 1) {
                            val idx = tabs.indexOfFirst { it.id == activeTabId }.coerceAtLeast(0)
                            val delta = if (canonical == "CTRL+SHIFT+TAB") -1 else 1
                            val nextIdx = (idx + delta + tabs.size) % tabs.size
                            activeTabId = tabs[nextIdx].id
                            publishStateOnMain()
                        }
                    }
                }
                Regex("^(CTRL|META)\\+[1-9]$").matches(canonical) -> {
                    val digit = canonical.last().digitToInt()
                    onMain {
                        if (tabs.isNotEmpty()) {
                            val idx = if (digit == 9) tabs.lastIndex else (digit - 1).coerceAtMost(tabs.lastIndex)
                            activeTabId = tabs[idx].id
                            publishStateOnMain()
                        }
                    }
                }
            }
        }
        return buildJsonObject {
            put("performed", true)
            put("key", canonical)
            put("browserAction", true)
            put("repeat", repeat)
        }
    }

    private suspend fun prepareTabForCommand(context: Context, tabId: Int?): Pair<TabEntry, Pair<Int, Int>> {
        val (entry, dims) = onMain {
            val resolved = if (tabId != null) {
                resolveTabEntry(tabId) ?: throw WebViewTargetNotFoundException("Tab [$tabId] not found.")
            } else {
                resolveTabEntry(null) ?: createTabOnMain("about:blank", makeActive = true)
            }
            val measured = ensureMeasuredAndLaidOutOnMain(resolved.webView)
            resolved to measured
        }
        ensureBridgeInjected(entry.webView)
        return entry to dims
    }

    private suspend fun ensureBridgeInjected(webView: WebView) {
        val installed = evaluateRawJs(webView, "Boolean(globalThis.__omniPilotWvBridgeInstalled)")
        if (installed != "true") {
            evaluateRawJs(webView, WebViewDomBridge.BRIDGE_SCRIPT)
        }
    }

    private suspend fun invokeSyncBridge(
        webView: WebView,
        command: String,
        params: JsonObject,
        vpJson: JsonObject,
    ): JsonObject {
        val cmdLiteral = WebViewDomBridge.encodeJsStringLiteral(command)
        val paramsLiteral = WebViewDomBridge.encodeJsJsonLiteral(params)
        val vpLiteral = WebViewDomBridge.encodeJsJsonLiteral(vpJson)
        val raw = evaluateRawJs(
            webView,
            "globalThis.__omniPilotWvSync($cmdLiteral, $paramsLiteral, $vpLiteral)",
        )
        val jsonStr = WebViewDomBridge.decodeEvaluateJavascriptString(raw)
            ?: throw IllegalStateException("WebView bridge returned empty response for '$command'.")
        val resObj = ProtocolJson.json.parseToJsonElement(jsonStr).jsonObject
        throwIfBridgeError(resObj)
        return resObj
    }

    private suspend fun invokeAsyncBridge(
        webView: WebView,
        command: String,
        params: JsonObject,
        vpJson: JsonObject,
        timeoutMs: Long,
    ): JsonObject {
        val callId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<String>()
        pendingAsyncCalls[callId] = deferred
        try {
            val callLiteral = WebViewDomBridge.encodeJsStringLiteral(callId)
            val cmdLiteral = WebViewDomBridge.encodeJsStringLiteral(command)
            val paramsLiteral = WebViewDomBridge.encodeJsJsonLiteral(params)
            val vpLiteral = WebViewDomBridge.encodeJsJsonLiteral(vpJson)
            onMain {
                webView.evaluateJavascript(
                    "globalThis.__omniPilotWvAsync($callLiteral, $cmdLiteral, $paramsLiteral, $vpLiteral)",
                    null,
                )
            }
            val resultStr = withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: throw IllegalStateException("WebView command '$command' timed out after ${timeoutMs}ms.")
            val resObj = ProtocolJson.json.parseToJsonElement(resultStr).jsonObject
            throwIfBridgeError(resObj)
            return resObj
        } finally {
            pendingAsyncCalls.remove(callId)
        }
    }

    private suspend fun evaluateUserScript(tabId: Int, script: String): JsonElement {
        val entry = onMain {
            resolveTabEntry(tabId) ?: throw WebViewTargetNotFoundException("Tab [$tabId] not found.")
        }
        val callId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<String>()
        pendingAsyncCalls[callId] = deferred
        try {
            val exprWrapped = buildEvalWrapper(script, asExpression = true, callId = callId)
            var raw = evaluateRawJs(entry.webView, exprWrapped)
            var decoded = WebViewDomBridge.decodeEvaluateJavascriptString(raw)
            if (decoded == null) {
                val stmtWrapped = buildEvalWrapper(script, asExpression = false, callId = callId)
                raw = evaluateRawJs(entry.webView, stmtWrapped)
                decoded = WebViewDomBridge.decodeEvaluateJavascriptString(raw)
            }
            if (decoded == null) {
                throw IllegalStateException("Browser eval script failed to parse or returned null.")
            }
            var obj = ProtocolJson.json.parseToJsonElement(decoded).jsonObject
            if (obj["pending"]?.jsonPrimitive?.booleanOrNull == true) {
                val asyncStr = withTimeoutOrNull(30_000L) { deferred.await() }
                    ?: throw IllegalStateException("Browser eval Promise timed out after 30000ms.")
                obj = ProtocolJson.json.parseToJsonElement(asyncStr).jsonObject
            }
            val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
            if (!ok) {
                val errMsg = obj["error"]?.jsonPrimitive?.content ?: "Eval error"
                throw IllegalStateException("Eval error: $errMsg")
            }
            return obj["result"] ?: JsonNull
        } finally {
            pendingAsyncCalls.remove(callId)
        }
    }

    private fun buildEvalWrapper(code: String, asExpression: Boolean, callId: String): String {
        val body = if (asExpression) {
            "var __v = (\n$code\n);"
        } else {
            "var __v = (function(){\n$code\n})();"
        }
        val callLiteral = WebViewDomBridge.encodeJsStringLiteral(callId)
        return """
(function(){
  function __opSer(v){
    if(v===undefined)return null;
    if(v===null||typeof v==='string'||typeof v==='number'||typeof v==='boolean')return v;
    try{return JSON.parse(JSON.stringify(v));}catch(_){return String(v);}
  }
  try{
    $body
    if(__v && typeof __v.then==='function'){
      if(globalThis.__omniPilotNative && typeof globalThis.__omniPilotNative.onResult==='function'){
        Promise.resolve(__v).then(
          function(val){globalThis.__omniPilotNative.onResult($callLiteral, JSON.stringify({ok:true,result:__opSer(val)}));},
          function(err){globalThis.__omniPilotNative.onResult($callLiteral, JSON.stringify({ok:false,error:(err&&err.message)?err.message:String(err)}));}
        );
        return JSON.stringify({pending:true});
      }
      return JSON.stringify({ok:true,result:'[Promise]'});
    }
    return JSON.stringify({ok:true,result:__opSer(__v)});
  }catch(e){
    return JSON.stringify({ok:false,error:(e&&e.message)?e.message:String(e)});
  }
})()
        """.trimIndent()
    }

    private fun throwIfBridgeError(resObj: JsonObject) {
        val ok = resObj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
        if (!ok) {
            val err = resObj["error"]?.jsonObject
            val code = err?.get("code")?.jsonPrimitive?.content ?: "ERR_INTERNAL"
            val msg = err?.get("message")?.jsonPrimitive?.content ?: "WebView command failed."
            when (code) {
                "ERR_PAUSED_BY_USER" -> throw PausedByUserException(msg)
                "ERR_TARGET_NOT_FOUND" -> throw WebViewTargetNotFoundException(msg)
                "ERR_USER_DENIED" -> throw WebViewUserDeniedException(msg)
                "ERR_UNSUPPORTED" -> throw UnsupportedOperationException(msg)
                else -> throw IllegalArgumentException(msg)
            }
        }
    }

    private suspend fun evaluateRawJs(webView: WebView, script: String): String? {
        return withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { cont ->
                webView.evaluateJavascript(script) { value ->
                    if (cont.isActive) cont.resume(value)
                }
            }
        }
    }

    private suspend fun awaitVisualState(webView: WebView) {
        withTimeoutOrNull(150L) {
            withContext(Dispatchers.Main.immediate) {
                suspendCancellableCoroutine { cont ->
                    val reqId = System.nanoTime()
                    webView.postVisualStateCallback(
                        reqId,
                        object : WebView.VisualStateCallback() {
                            override fun onComplete(requestId: Long) {
                                if (cont.isActive) cont.resume(Unit)
                            }
                        },
                    )
                }
            }
        }
    }

    private fun buildViewportJson(context: Context, viewWidth: Int, viewHeight: Int): JsonObject {
        val screen = ScreenCaptureManager.getScreenInfo(context)
        return buildJsonObject {
            put("viewWidth", viewWidth)
            put("viewHeight", viewHeight)
            put("densityDpi", screen.densityDpi)
            put("rotation", screen.rotation)
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun createTabOnMain(initialUrl: String, makeActive: Boolean): TabEntry {
        require(CommandRouter.canOpenTab(tabs.size)) {
            "Maximum tab limit ($MAX_TABS) reached; close a tab first."
        }
        val ctx = appContext ?: throw IllegalStateException("WebViewTabManager is not initialized.")
        val tabId = nextTabId++
        val wvContext = MutableContextWrapper(ctx)
        val wv = WebView(wvContext).apply {
            setBackgroundColor(Color.WHITE)
            if (defaultMobileUa == null) {
                defaultMobileUa = runCatching { WebSettings.getDefaultUserAgent(ctx) }.getOrNull()
            }
            configureSecureSettings(this, desktopMode)
            addJavascriptInterface(jsBridge, "__omniPilotNative")
        }

        val entry = TabEntry(
            id = tabId,
            webView = wv,
            title = if (initialUrl == "about:blank") "New Tab" else initialUrl,
            url = initialUrl,
            isLoading = initialUrl != "about:blank",
        )

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                if (entry.destroyed) return true
                val targetUrl = request?.url?.toString()
                val isMain = request?.isForMainFrame ?: true
                if (UrlPolicy.isAllowedWebViewNavigation(targetUrl, isMain)) {
                    return false
                }
                val blocked = targetUrl ?: "(unknown)"
                SafetyGate.recordLog("Blocked non-HTTP(S) URL: $blocked", false)
                _uiState.update { it.copy(lastBlockedUrl = blocked) }
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (entry.destroyed) return
                entry.isLoading = true
                if (!url.isNullOrBlank()) entry.url = url
                entry.canGoBack = view?.canGoBack() ?: false
                entry.canGoForward = view?.canGoForward() ?: false
                publishStateOnMain()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (entry.destroyed) return
                entry.isLoading = false
                if (!url.isNullOrBlank()) entry.url = url
                val t = view?.title?.trim()
                if (!t.isNullOrEmpty()) entry.title = t
                entry.canGoBack = view?.canGoBack() ?: false
                entry.canGoForward = view?.canGoForward() ?: false
                view?.evaluateJavascript(WebViewDomBridge.BRIDGE_SCRIPT, null)
                publishStateOnMain()
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                if (entry.destroyed) return
                if (request?.isForMainFrame == true) {
                    entry.isLoading = false
                    publishStateOnMain()
                }
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (entry.destroyed) return
                val t = title?.trim()
                if (!t.isNullOrEmpty()) {
                    entry.title = t
                    publishStateOnMain()
                }
            }

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (entry.destroyed) return
                entry.isLoading = newProgress < 100
                entry.canGoBack = view?.canGoBack() ?: false
                entry.canGoForward = view?.canGoForward() ?: false
                publishStateOnMain()
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?,
            ): Boolean = false

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?,
            ): Boolean = false

            override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                result?.cancel()
                return true
            }

            override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                result?.cancel()
                return true
            }

            override fun onJsPrompt(
                view: WebView?,
                url: String?,
                message: String?,
                defaultValue: String?,
                result: JsPromptResult?,
            ): Boolean {
                result?.cancel()
                return true
            }

            override fun onJsBeforeUnload(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?,
            ): Boolean {
                result?.confirm()
                return true
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?,
            ) {
                callback?.invoke(origin, false, false)
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                request?.deny()
            }
        }

        tabs.add(entry)
        if (makeActive || activeTabId == null) {
            activeTabId = entry.id
        }
        ensureMeasuredAndLaidOutOnMain(wv)
        wv.onResume()
        wv.loadUrl(initialUrl)
        publishStateOnMain()
        return entry
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureSecureSettings(webView: WebView, desktop: Boolean) {
        val s = webView.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = false
        s.allowFileAccess = false
        s.allowContentAccess = false
        @Suppress("DEPRECATION")
        s.allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        s.allowUniversalAccessFromFileURLs = false
        s.javaScriptCanOpenWindowsAutomatically = false
        s.setSupportMultipleWindows(false)
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            s.safeBrowsingEnabled = true
        }
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.builtInZoomControls = true
        s.displayZoomControls = false
        applyUserAgentOnMain(webView, desktop)
    }

    private fun applyUserAgentOnMain(webView: WebView, desktop: Boolean) {
        webView.settings.userAgentString = if (desktop) {
            DEFAULT_DESKTOP_UA
        } else {
            defaultMobileUa
        }
    }

    private fun ensureMeasuredAndLaidOutOnMain(webView: WebView): Pair<Int, Int> {
        if (webView.parent != null && webView.width > 0 && webView.height > 0) {
            return webView.width to webView.height
        }
        val targetW = viewportWidth.coerceAtLeast(360)
        val targetH = viewportHeight.coerceAtLeast(640)
        if (webView.width != targetW || webView.height != targetH) {
            val wSpec = View.MeasureSpec.makeMeasureSpec(targetW, View.MeasureSpec.EXACTLY)
            val hSpec = View.MeasureSpec.makeMeasureSpec(targetH, View.MeasureSpec.EXACTLY)
            webView.measure(wSpec, hSpec)
            webView.layout(0, 0, targetW, targetH)
        }
        return targetW to targetH
    }

    private fun destroyWebViewOnMain(entry: TabEntry) {
        entry.destroyed = true
        val webView = entry.webView
        runCatching {
            webView.stopLoading()
            (webView.parent as? ViewGroup)?.removeView(webView)
            resetWebViewContextOnMain(webView)
            webView.removeJavascriptInterface("__omniPilotNative")
            webView.webChromeClient = null
            webView.loadUrl("about:blank")
            webView.clearHistory()
            webView.removeAllViews()
            webView.destroy()
        }
    }

    private fun resolveTabEntry(tabId: Int?): TabEntry? {
        if (tabId != null) {
            return tabs.firstOrNull { it.id == tabId }
        }
        return tabs.firstOrNull { it.id == activeTabId } ?: tabs.firstOrNull()
    }

    private fun snapshotFor(entry: TabEntry): WebViewTabSnapshot {
        return WebViewTabSnapshot(
            id = entry.id,
            title = entry.title.ifBlank { "(untitled)" },
            url = entry.url,
            isLoading = entry.isLoading,
            canGoBack = entry.canGoBack,
            canGoForward = entry.canGoForward,
            active = entry.id == activeTabId,
        )
    }

    private fun tabSnapshotToJson(tab: WebViewTabSnapshot, index: Int): JsonObject = buildJsonObject {
        put("id", tab.id)
        put("windowId", 1)
        put("index", index)
        put("title", tab.title)
        put("url", tab.url)
        put("active", tab.active)
        put("status", if (tab.isLoading) "loading" else "complete")
    }

    private fun publishStateOnMain() {
        _uiState.update { prev ->
            prev.copy(
                tabs = tabs.map { snapshotFor(it) },
                activeTabId = activeTabId,
                desktopMode = desktopMode,
            )
        }
    }
}
