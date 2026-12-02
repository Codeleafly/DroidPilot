package dev.omnipilot.app

import dev.omnipilot.app.browser.AutomationMode
import dev.omnipilot.app.browser.CommandRouter
import dev.omnipilot.app.browser.ExecutionTarget
import dev.omnipilot.app.browser.UrlPolicy
import dev.omnipilot.app.browser.WebViewDomBridge
import dev.omnipilot.app.protocol.ValidatedKey
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WebViewBrowserEngineTest {

    @Test
    fun urlPolicy_allowsOnlyHttpAndHttps() {
        assertTrue(UrlPolicy.isAllowedHttpUrl("https://example.com"))
        assertTrue(UrlPolicy.isAllowedHttpUrl("http://127.0.0.1:8080/path?q=1"))
        assertEquals("https://example.com/a", UrlPolicy.requireAllowedHttpUrl("  https://example.com/a  "))

        val blocked = listOf(
            "",
            "   ",
            "example.com",
            "file:///etc/passwd",
            "content://media/external/images/1",
            "intent://scan/#Intent;scheme=zxing;end",
            "javascript:alert(1)",
            "vbscript:msgbox(1)",
            "data:text/html,<h1>hi</h1>",
            "ftp://files.example.com/a.zip",
            "https://",
        )
        for (bad in blocked) {
            assertFalse("Expected URL to be blocked: $bad", UrlPolicy.isAllowedHttpUrl(bad))
            assertThrows(IllegalArgumentException::class.java) {
                UrlPolicy.requireAllowedHttpUrl(bad)
            }
        }
    }

    @Test
    fun urlPolicy_normalizesUserInputSafely() {
        assertEquals("https://example.com", UrlPolicy.normalizeUserUrlInput("example.com"))
        assertEquals("http://localhost:3000/test", UrlPolicy.normalizeUserUrlInput("http://localhost:3000/test"))
        assertThrows(IllegalArgumentException::class.java) {
            UrlPolicy.normalizeUserUrlInput("javascript:alert(1)")
        }
        assertThrows(IllegalArgumentException::class.java) {
            UrlPolicy.normalizeUserUrlInput("file:///sdcard/secret.txt")
        }
        assertThrows(IllegalArgumentException::class.java) {
            UrlPolicy.normalizeUserUrlInput("content://settings/secure")
        }
        assertThrows(IllegalArgumentException::class.java) {
            UrlPolicy.normalizeUserUrlInput("intent://example.com")
        }
        assertThrows(IllegalArgumentException::class.java) {
            UrlPolicy.normalizeUserUrlInput("data:text/plain,hello")
        }
    }

    @Test
    fun commandRouter_autoModeSwitchesCleanlyByAccessibilityState() {
        val generalCmds = listOf(
            "ui_tree", "tap", "click", "move", "scroll", "swipe",
            "long_press", "type", "key", "combo", "open_url",
        )
        for (cmd in generalCmds) {
            assertEquals(
                "AUTO + Acc OFF should route $cmd to WEBVIEW",
                ExecutionTarget.WEBVIEW,
                CommandRouter.resolve(cmd, AutomationMode.AUTO, accessibilityActive = false).target,
            )
            assertEquals(
                "AUTO + Acc ON should route $cmd to NATIVE",
                ExecutionTarget.NATIVE,
                CommandRouter.resolve(cmd, AutomationMode.AUTO, accessibilityActive = true).target,
            )
        }

        // Browser & webview screenshots always route to WebView in AUTO regardless of Accessibility
        for (acc in listOf(false, true)) {
            assertEquals(ExecutionTarget.WEBVIEW, CommandRouter.resolve("browser", AutomationMode.AUTO, acc).target)
            assertEquals(ExecutionTarget.WEBVIEW, CommandRouter.resolve("screenshot", AutomationMode.AUTO, acc, "webview").target)
            assertEquals(ExecutionTarget.WEBVIEW, CommandRouter.resolve("screenshot", AutomationMode.AUTO, acc, "browser").target)
            assertEquals(ExecutionTarget.UNSUPPORTED, CommandRouter.resolve("windows", AutomationMode.AUTO, acc).target)
            assertEquals(ExecutionTarget.UNSUPPORTED, CommandRouter.resolve("shell", AutomationMode.AUTO, acc).target)
        }

        assertEquals(ExecutionTarget.WEBVIEW, CommandRouter.resolve("screenshot", AutomationMode.AUTO, false, "auto").target)
        assertEquals(ExecutionTarget.NATIVE, CommandRouter.resolve("screenshot", AutomationMode.AUTO, true, "auto").target)
        assertEquals(ExecutionTarget.ACCESSIBILITY_REQUIRED, CommandRouter.resolve("launch", AutomationMode.AUTO, false).target)
        assertEquals(ExecutionTarget.NATIVE, CommandRouter.resolve("launch", AutomationMode.AUTO, true).target)
    }

    @Test
    fun commandRouter_webviewOnlyAndNativeOnlyEnforceBoundaries() {
        // WEBVIEW_ONLY
        for (acc in listOf(false, true)) {
            assertEquals(ExecutionTarget.WEBVIEW, CommandRouter.resolve("screenshot", AutomationMode.WEBVIEW_ONLY, acc, "auto").target)
            assertEquals(ExecutionTarget.WEBVIEW, CommandRouter.resolve("screenshot", AutomationMode.WEBVIEW_ONLY, acc, "webview").target)
            assertEquals(ExecutionTarget.WEBVIEW, CommandRouter.resolve("tap", AutomationMode.WEBVIEW_ONLY, acc).target)
            assertEquals(ExecutionTarget.WEBVIEW, CommandRouter.resolve("browser", AutomationMode.WEBVIEW_ONLY, acc).target)
            assertEquals(ExecutionTarget.UNSUPPORTED, CommandRouter.resolve("screenshot", AutomationMode.WEBVIEW_ONLY, acc, "accessibility").target)
            assertEquals(ExecutionTarget.UNSUPPORTED, CommandRouter.resolve("screenshot", AutomationMode.WEBVIEW_ONLY, acc, "projection").target)
            assertEquals(ExecutionTarget.UNSUPPORTED, CommandRouter.resolve("launch", AutomationMode.WEBVIEW_ONLY, acc).target)
            assertEquals(ExecutionTarget.UNSUPPORTED, CommandRouter.resolve("windows", AutomationMode.WEBVIEW_ONLY, acc).target)
            assertEquals(ExecutionTarget.UNSUPPORTED, CommandRouter.resolve("shell", AutomationMode.WEBVIEW_ONLY, acc).target)
        }

        // NATIVE_ONLY
        for (acc in listOf(false, true)) {
            assertEquals(ExecutionTarget.NATIVE, CommandRouter.resolve("screenshot", AutomationMode.NATIVE_ONLY, acc, "auto").target)
            assertEquals(ExecutionTarget.NATIVE, CommandRouter.resolve("screenshot", AutomationMode.NATIVE_ONLY, acc, "accessibility").target)
            assertEquals(ExecutionTarget.NATIVE, CommandRouter.resolve("tap", AutomationMode.NATIVE_ONLY, acc).target)
            assertEquals(ExecutionTarget.NATIVE, CommandRouter.resolve("launch", AutomationMode.NATIVE_ONLY, acc).target)
            assertEquals(ExecutionTarget.UNSUPPORTED, CommandRouter.resolve("browser", AutomationMode.NATIVE_ONLY, acc).target)
            assertEquals(ExecutionTarget.UNSUPPORTED, CommandRouter.resolve("screenshot", AutomationMode.NATIVE_ONLY, acc, "webview").target)
            assertEquals(ExecutionTarget.UNSUPPORTED, CommandRouter.resolve("screenshot", AutomationMode.NATIVE_ONLY, acc, "browser").target)
        }

        assertEquals(AutomationMode.AUTO, AutomationMode.fromWireName(null))
        assertEquals(AutomationMode.AUTO, AutomationMode.fromWireName("unknown"))
        assertEquals(AutomationMode.WEBVIEW_ONLY, AutomationMode.fromWireName("webview_only"))
        assertEquals(AutomationMode.NATIVE_ONLY, AutomationMode.fromWireName("native_only"))
    }

    @Test
    fun tabManagerRules_enforceTabCapAndActiveFallback() {
        assertEquals(10, CommandRouter.MAX_TABS)
        assertTrue(CommandRouter.canOpenTab(0))
        assertTrue(CommandRouter.canOpenTab(9))
        assertFalse(CommandRouter.canOpenTab(10))

        assertEquals(2, CommandRouter.nextActiveTabAfterClose(listOf(1, 2, 3), 1, 1))
        assertEquals(2, CommandRouter.nextActiveTabAfterClose(listOf(1, 2, 3), 3, 3))
        assertEquals(1, CommandRouter.nextActiveTabAfterClose(listOf(1, 2, 3), 1, 2))
        assertNull(CommandRouter.nextActiveTabAfterClose(listOf(1), 1, 1))
    }

    @Test
    fun webViewDomBridge_buildsKeyPayloadsAndUnwrapsEvalJson() {
        val payload = WebViewDomBridge.buildKeyPayload(
            ValidatedKey(
                canonical = "CTRL+V",
                tokens = listOf("CTRL", "V"),
                action = "press",
                repeat = 1,
                human = false,
            ),
            clipboardText = "hello",
        )
        assertEquals("CTRL+V", payload["canonical"]?.jsonPrimitive?.content)
        assertEquals("hello", payload["clipboardText"]?.jsonPrimitive?.content)
        assertEquals(1, payload["modSpecs"]?.jsonArray?.size)
        assertEquals("v", payload["primarySpec"]?.jsonObject?.get("key")?.jsonPrimitive?.content)

        val f12 = WebViewDomBridge.keyTokenToDomSpec("F12")
        assertEquals("F12", f12.key)
        assertEquals(123, f12.keyCode)

        assertNull(WebViewDomBridge.decodeEvaluateJavascriptString("null"))
        assertEquals("{\"ok\":true}", WebViewDomBridge.decodeEvaluateJavascriptString("\"{\\\"ok\\\":true}\""))
    }
}
