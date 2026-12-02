package dev.omnipilot.app.browser

import dev.omnipilot.app.ime.KeyCodeMapper
import dev.omnipilot.app.protocol.ProtocolJson
import dev.omnipilot.app.protocol.ValidatedKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class DomKeySpec(
    val key: String,
    val code: String,
    val keyCode: Int,
    val location: Int = 0,
    val isModifier: Boolean = false,
)

/**
 * Shared DOM JS bridge and DOM key-spec mapper for Android WebView,
 * aligned 1:1 with OmniPilot's extension/src/content.js & extension/src/protocol.js.
 */
object WebViewDomBridge {

    private val DOM_KEY_MAP: Map<String, DomKeySpec> = mapOf(
        "ENTER" to DomKeySpec("Enter", "Enter", 13),
        "NUMPAD_ENTER" to DomKeySpec("Enter", "NumpadEnter", 13, location = 3),
        "ESCAPE" to DomKeySpec("Escape", "Escape", 27),
        "BACKSPACE" to DomKeySpec("Backspace", "Backspace", 8),
        "TAB" to DomKeySpec("Tab", "Tab", 9),
        "SPACE" to DomKeySpec(" ", "Space", 32),
        "DELETE" to DomKeySpec("Delete", "Delete", 46),
        "INSERT" to DomKeySpec("Insert", "Insert", 45),
        "HOME" to DomKeySpec("Home", "Home", 36),
        "END" to DomKeySpec("End", "End", 35),
        "PAGE_UP" to DomKeySpec("PageUp", "PageUp", 33),
        "PAGE_DOWN" to DomKeySpec("PageDown", "PageDown", 34),
        "UP" to DomKeySpec("ArrowUp", "ArrowUp", 38),
        "DOWN" to DomKeySpec("ArrowDown", "ArrowDown", 40),
        "LEFT" to DomKeySpec("ArrowLeft", "ArrowLeft", 37),
        "RIGHT" to DomKeySpec("ArrowRight", "ArrowRight", 39),
        "DPAD_UP" to DomKeySpec("ArrowUp", "ArrowUp", 38),
        "DPAD_DOWN" to DomKeySpec("ArrowDown", "ArrowDown", 40),
        "DPAD_LEFT" to DomKeySpec("ArrowLeft", "ArrowLeft", 37),
        "DPAD_RIGHT" to DomKeySpec("ArrowRight", "ArrowRight", 39),
        "DPAD_CENTER" to DomKeySpec("Enter", "Enter", 13),
        "CAPS_LOCK" to DomKeySpec("CapsLock", "CapsLock", 20),
        "NUM_LOCK" to DomKeySpec("NumLock", "NumLock", 144),
        "SCROLL_LOCK" to DomKeySpec("ScrollLock", "ScrollLock", 145),
        "PRINT_SCREEN" to DomKeySpec("PrintScreen", "PrintScreen", 44),
        "PAUSE" to DomKeySpec("Pause", "Pause", 19),
        "MENU" to DomKeySpec("ContextMenu", "ContextMenu", 93),
        "APPS" to DomKeySpec("ContextMenu", "ContextMenu", 93),
        "MINUS" to DomKeySpec("-", "Minus", 189),
        "EQUALS" to DomKeySpec("=", "Equal", 187),
        "PLUS" to DomKeySpec("+", "Equal", 187),
        "LEFT_BRACKET" to DomKeySpec("[", "BracketLeft", 219),
        "RIGHT_BRACKET" to DomKeySpec("]", "BracketRight", 221),
        "BACKSLASH" to DomKeySpec("\\", "Backslash", 220),
        "SEMICOLON" to DomKeySpec(";", "Semicolon", 186),
        "APOSTROPHE" to DomKeySpec("'", "Quote", 222),
        "GRAVE" to DomKeySpec("`", "Backquote", 192),
        "COMMA" to DomKeySpec(",", "Comma", 188),
        "PERIOD" to DomKeySpec(".", "Period", 190),
        "SLASH" to DomKeySpec("/", "Slash", 191),
        "NUMPAD_ADD" to DomKeySpec("+", "NumpadAdd", 107, location = 3),
        "NUMPAD_SUB" to DomKeySpec("-", "NumpadSubtract", 109, location = 3),
        "NUMPAD_MUL" to DomKeySpec("*", "NumpadMultiply", 106, location = 3),
        "NUMPAD_DIV" to DomKeySpec("/", "NumpadDivide", 111, location = 3),
        "NUMPAD_DECIMAL" to DomKeySpec(".", "NumpadDecimal", 110, location = 3),
        "CTRL" to DomKeySpec("Control", "ControlLeft", 17, location = 1, isModifier = true),
        "LCTRL" to DomKeySpec("Control", "ControlLeft", 17, location = 1, isModifier = true),
        "RCTRL" to DomKeySpec("Control", "ControlRight", 17, location = 2, isModifier = true),
        "ALT" to DomKeySpec("Alt", "AltLeft", 18, location = 1, isModifier = true),
        "LALT" to DomKeySpec("Alt", "AltLeft", 18, location = 1, isModifier = true),
        "RALT" to DomKeySpec("Alt", "AltRight", 18, location = 2, isModifier = true),
        "SHIFT" to DomKeySpec("Shift", "ShiftLeft", 16, location = 1, isModifier = true),
        "LSHIFT" to DomKeySpec("Shift", "ShiftLeft", 16, location = 1, isModifier = true),
        "RSHIFT" to DomKeySpec("Shift", "ShiftRight", 16, location = 2, isModifier = true),
        "META" to DomKeySpec("Meta", "MetaLeft", 91, location = 1, isModifier = true),
        "LWIN" to DomKeySpec("Meta", "MetaLeft", 91, location = 1, isModifier = true),
        "RWIN" to DomKeySpec("Meta", "MetaRight", 92, location = 2, isModifier = true),
    )

    fun normalizeCanonicalModifier(token: String): String = when (token) {
        "LCTRL", "RCTRL" -> "CTRL"
        "LALT", "RALT" -> "ALT"
        "LSHIFT", "RSHIFT" -> "SHIFT"
        "LWIN", "RWIN" -> "META"
        else -> token
    }

    fun keyTokenToDomSpec(token: String, shiftActive: Boolean = false): DomKeySpec {
        DOM_KEY_MAP[token]?.let { return it }
        if (token.startsWith("F") && token.length in 2..3) {
            val n = token.substring(1).toIntOrNull()
            if (n != null && n in 1..24) {
                return DomKeySpec(token, token, 111 + n)
            }
        }
        if (token.length == 1 && token[0] in 'A'..'Z') {
            val keyStr = if (shiftActive) token else token.lowercase()
            return DomKeySpec(keyStr, "Key$token", token[0].code)
        }
        if (token.length == 1 && token[0] in '0'..'9') {
            return DomKeySpec(token, "Digit$token", token[0].code)
        }
        if (token.startsWith("NUMPAD_") && token.length == 8 && token[7] in '0'..'9') {
            val d = token[7] - '0'
            return DomKeySpec(d.toString(), "Numpad$d", 96 + d, location = 3)
        }
        return DomKeySpec(token, token, 0)
    }

    fun buildKeyPayload(req: ValidatedKey, clipboardText: String? = null): JsonObject {
        val modifiers = linkedSetOf<String>()
        var primary: String? = null
        val canonicalTokens = mutableListOf<String>()
        for (token in req.tokens) {
            if (token in KeyCodeMapper.MODIFIER_KEYS) {
                val norm = normalizeCanonicalModifier(token)
                modifiers.add(norm)
                if (norm !in canonicalTokens) canonicalTokens.add(norm)
            } else {
                primary = token
                canonicalTokens.add(token)
            }
        }
        val canonical = canonicalTokens.joinToString("+")
        val shiftActive = "SHIFT" in modifiers
        val primarySpec = primary?.let { keyTokenToDomSpec(it, shiftActive) }
        val modSpecs = modifiers.map { keyTokenToDomSpec(it, shiftActive) }

        return buildJsonObject {
            put("canonical", canonical)
            put("modifiers", buildJsonArray { modifiers.forEach { add(JsonPrimitive(it)) } })
            if (primary != null) put("primary", primary)
            if (primarySpec != null) {
                put("primarySpec", domSpecToJson(primarySpec))
            }
            put("modSpecs", buildJsonArray { modSpecs.forEach { add(domSpecToJson(it)) } })
            put("action", req.action)
            put("repeat", req.repeat)
            put("human", req.human)
            if (clipboardText != null) put("clipboardText", clipboardText)
        }
    }

    private fun domSpecToJson(spec: DomKeySpec): JsonObject = buildJsonObject {
        put("key", spec.key)
        put("code", spec.code)
        put("keyCode", spec.keyCode)
        put("location", spec.location)
        put("isModifier", spec.isModifier)
    }

    /**
     * Unwraps the JSON string returned by Android WebView.evaluateJavascript().
     */
    fun decodeEvaluateJavascriptString(raw: String?): String? {
        if (raw == null || raw == "null") return null
        val parsed = runCatching {
            ProtocolJson.json.parseToJsonElement(raw)
        }.getOrNull() ?: return null
        return when (parsed) {
            is JsonNull -> null
            is JsonPrimitive -> parsed.content
            else -> parsed.toString()
        }
    }

    /**
     * Encodes a string or JsonObject as a JavaScript literal safe on all Android API 26+ WebViews
     * (escaping U+2028/U+2029 line/paragraph separators).
     */
    fun encodeJsStringLiteral(value: String): String {
        return ProtocolJson.json.encodeToString(value)
            .replace("\u2028", "\\u2028")
            .replace("\u2029", "\\u2029")
    }

    fun encodeJsJsonLiteral(value: JsonObject): String {
        return ProtocolJson.json.encodeToString(value)
            .replace("\u2028", "\\u2028")
            .replace("\u2029", "\\u2029")
    }

    /**
     * Idempotent JS runtime injected into WebView tabs to provide DOM ui_tree extraction,
     * viewport-aligned input simulation, text input, and keyboard/combo dispatch.
     */
    val BRIDGE_SCRIPT: String = """
(function() {
  if (globalThis.__omniPilotWvBridgeInstalled) return;
  globalThis.__omniPilotWvBridgeInstalled = true;

  var abortCounter = 0;
  var lastPointer = { x: 0, y: 0, initialized: false, overEl: null };

  function makeError(code, message) {
    return { ok: false, error: { code: code, message: message } };
  }

  function invalidPayload(message) {
    var err = new Error(message);
    err.code = 'ERR_INVALID_PAYLOAD';
    return err;
  }

  function requireFiniteNum(value, label) {
    if (typeof value !== 'number' || !Number.isFinite(value)) {
      throw invalidPayload(label + ' must be a finite number.');
    }
    return value;
  }

  function requirePointPair(pt, label) {
    if (!Array.isArray(pt) || pt.length < 2) {
      throw invalidPayload(label + ' must be a [x, y] coordinate pair.');
    }
    return [requireFiniteNum(pt[0], label + '[0]'), requireFiniteNum(pt[1], label + '[1]')];
  }

  function clamp(v, lo, hi) {
    if (!Number.isFinite(v)) return lo;
    return Math.max(lo, Math.min(hi, v));
  }

  function getScaleContext(vp) {
    var layoutW = Math.max(1, window.innerWidth || (document.documentElement && document.documentElement.clientWidth) || 1);
    var layoutH = Math.max(1, window.innerHeight || (document.documentElement && document.documentElement.clientHeight) || 1);
    var vv = window.visualViewport;
    var isZoomed = Boolean(vv && typeof vv.scale === 'number' && Math.abs(vv.scale - 1) > 0.01 && vv.width > 0 && vv.height > 0);
    var cssW = isZoomed ? vv.width : layoutW;
    var cssH = isZoomed ? vv.height : layoutH;
    var offsetLeft = (isZoomed && typeof vv.offsetLeft === 'number') ? vv.offsetLeft : 0;
    var offsetTop = (isZoomed && typeof vv.offsetTop === 'number') ? vv.offsetTop : 0;
    var viewW = Math.max(1, Math.round((vp && vp.viewWidth) || (cssW * (window.devicePixelRatio || 1))));
    var viewH = Math.max(1, Math.round((vp && vp.viewHeight) || (cssH * (window.devicePixelRatio || 1))));
    var dpr = window.devicePixelRatio || (viewW / cssW) || 1;
    var densityDpi = Math.round((vp && vp.densityDpi) || (96 * dpr));
    var rotation = (vp && typeof vp.rotation === 'number') ? vp.rotation : 0;
    return {
      layoutW: layoutW,
      layoutH: layoutH,
      cssW: cssW,
      cssH: cssH,
      offsetLeft: offsetLeft,
      offsetTop: offsetTop,
      viewW: viewW,
      viewH: viewH,
      scaleX: viewW / cssW,
      scaleY: viewH / cssH,
      screen: {
        width: viewW,
        height: viewH,
        densityDpi: densityDpi,
        rotation: rotation
      }
    };
  }

  function clampViewPoint(x, y, ctx) {
    return {
      x: Math.round(clamp(x, 0, Math.max(0, ctx.viewW - 1))),
      y: Math.round(clamp(y, 0, Math.max(0, ctx.viewH - 1)))
    };
  }

  function toCssPoint(vx, vy, ctx) {
    return {
      x: clamp(ctx.offsetLeft + (vx / ctx.scaleX), 0, Math.max(0, ctx.layoutW - 0.5)),
      y: clamp(ctx.offsetTop + (vy / ctx.scaleY), 0, Math.max(0, ctx.layoutH - 0.5))
    };
  }

  function jitterViewPoint(x, y, jitterPx, ctx) {
    if (!jitterPx || jitterPx <= 0) return clampViewPoint(x, y, ctx);
    var j = Math.min(200, jitterPx);
    var dx = (Math.random() * 2 - 1) * j;
    var dy = (Math.random() * 2 - 1) * j;
    return clampViewPoint(x + dx, y + dy, ctx);
  }

  function effectiveJitter(human, explicitJitter, fallbackHuman) {
    if (typeof explicitJitter === 'number' && explicitJitter > 0) return Math.min(200, explicitJitter);
    return human ? (fallbackHuman || 3) : 0;
  }

  function humanDuration(baseMs, human) {
    var safe = clamp(baseMs, 1, 60000);
    if (!human) return safe;
    if (safe < 200) {
      var low = Math.max(20, Math.round(safe * 0.75));
      var high = Math.min(180, Math.round(safe * 1.45) + 15);
      return low + Math.floor(Math.random() * Math.max(1, high - low + 1));
    }
    var low2 = Math.max(100, Math.round(safe * 0.88));
    var high2 = Math.min(60000, Math.round(safe * 1.15));
    return low2 + Math.floor(Math.random() * Math.max(1, high2 - low2 + 1));
  }

  function easeInOutCubic(t) {
    if (t <= 0) return 0;
    if (t >= 1) return 1;
    if (t < 0.5) return 4 * t * t * t;
    var f = -2 * t + 2;
    return 1 - (f * f * f) / 2;
  }

  function sampleQuadraticBezier(p0, ctrl, p2, steps, ctx, eased) {
    var count = clamp(steps, 2, 128);
    var out = [];
    for (var i = 0; i <= count; i++) {
      var rawT = i / count;
      var t = eased ? easeInOutCubic(rawT) : rawT;
      var inv = 1 - t;
      var x = inv * inv * p0.x + 2 * inv * t * ctrl.x + t * t * p2.x;
      var y = inv * inv * p0.y + 2 * inv * t * ctrl.y + t * t * p2.y;
      out.push(clampViewPoint(x, y, ctx));
    }
    return out;
  }

  function sampleCatmullRom(points, samplesPerSeg, ctx) {
    if (!points.length) return [];
    if (points.length <= 2) {
      return points.map(function(p) { return clampViewPoint(p.x, p.y, ctx); });
    }
    var sp = clamp(samplesPerSeg, 2, 32);
    var out = [];
    for (var i = 0; i < points.length - 1; i++) {
      var p0 = i > 0 ? points[i - 1] : points[0];
      var p1 = points[i];
      var p2 = points[i + 1];
      var p3 = i + 2 < points.length ? points[i + 2] : points[points.length - 1];
      for (var s = 0; s < sp; s++) {
        var t = s / sp;
        var t2 = t * t;
        var t3 = t2 * t;
        var x = 0.5 * ((2 * p1.x) + (-p0.x + p2.x) * t + (2 * p0.x - 5 * p1.x + 4 * p2.x - p3.x) * t2 + (-p0.x + 3 * p1.x - 3 * p2.x + p3.x) * t3);
        var y = 0.5 * ((2 * p1.y) + (-p0.y + p2.y) * t + (2 * p0.y - 5 * p1.y + 4 * p2.y - p3.y) * t2 + (-p0.y + 3 * p1.y - 3 * p2.y + p3.y) * t3);
        out.push(clampViewPoint(x, y, ctx));
      }
    }
    out.push(clampViewPoint(points[points.length - 1].x, points[points.length - 1].y, ctx));
    return out;
  }

  function buildLineTrajectory(p0, p2, curve, human, ctx, durationMs) {
    var dist = Math.hypot(p2.x - p0.x, p2.y - p0.y);
    var steps = clamp(Math.round(Math.max(durationMs / 16, dist / 24)), 4, 60);
    var curveOffset = typeof curve === 'number' ? curve : 0;
    if (human && curveOffset === 0 && dist >= 20) {
      curveOffset = Math.round((Math.random() * 2 - 1) * Math.min(60, dist * 0.14));
    }
    var midX = (p0.x + p2.x) / 2;
    var midY = (p0.y + p2.y) / 2;
    var ctrl = { x: midX, y: midY };
    if (curveOffset !== 0 && dist > 1) {
      var nx = -(p2.y - p0.y) / dist;
      var ny = (p2.x - p0.x) / dist;
      ctrl = { x: midX + nx * curveOffset, y: midY + ny * curveOffset };
    }
    return sampleQuadraticBezier(p0, ctrl, p2, steps, ctx, Boolean(human));
  }

  function ensureNotAborted(token) {
    if (token !== abortCounter) {
      var err = new Error('Remote control is paused by user.');
      err.code = 'ERR_PAUSED_BY_USER';
      throw err;
    }
  }

  function sleepUnlessAborted(ms, token) {
    ensureNotAborted(token);
    if (!ms || ms <= 0) return Promise.resolve();
    var slice = Math.min(ms, 40);
    return new Promise(function(resolve, reject) {
      var start = performance.now();
      function step() {
        if (token !== abortCounter) {
          var err = new Error('Remote control is paused by user.');
          err.code = 'ERR_PAUSED_BY_USER';
          reject(err);
          return;
        }
        var elapsed = performance.now() - start;
        if (elapsed >= ms) {
          resolve();
          return;
        }
        setTimeout(step, Math.min(slice, ms - elapsed));
      }
      setTimeout(step, slice);
    });
  }

  function deepElementFromCssPoint(x, y) {
    var el = document.elementFromPoint(x, y);
    var depth = 0;
    while (el && el.shadowRoot && depth < 16) {
      var inner = el.shadowRoot.elementFromPoint(x, y);
      if (!inner || inner === el) break;
      el = inner;
      depth += 1;
    }
    return el || document.body || document.documentElement;
  }

  function deepActiveElement() {
    var el = document.activeElement;
    var depth = 0;
    while (el && el.shadowRoot && el.shadowRoot.activeElement && depth < 16) {
      el = el.shadowRoot.activeElement;
      depth += 1;
    }
    return el;
  }

  function isElementEditable(el) {
    if (!el || el.nodeType !== Node.ELEMENT_NODE) return false;
    if (el.isContentEditable) return true;
    var tag = el.tagName.toLowerCase();
    if (tag === 'textarea') return !el.disabled && !el.readOnly;
    if (tag === 'input') {
      var t = (el.type || 'text').toLowerCase();
      if (['button', 'submit', 'reset', 'checkbox', 'radio', 'image', 'file', 'hidden', 'range', 'color'].indexOf(t) !== -1) {
        return false;
      }
      return !el.disabled && !el.readOnly;
    }
    return false;
  }

  function buildResourceSelector(el) {
    var tag = el.tagName.toLowerCase();
    if (el.id) return '#' + el.id;
    var testId = el.getAttribute('data-testid') || el.getAttribute('data-test') || el.getAttribute('name');
    if (testId) {
      var attrName = el.hasAttribute('data-testid') ? 'data-testid' : (el.hasAttribute('data-test') ? 'data-test' : 'name');
      return tag + '[' + attrName + '="' + String(testId).slice(0, 64) + '"]';
    }
    var parts = [];
    var cur = el;
    var depth = 0;
    while (cur && cur.nodeType === Node.ELEMENT_NODE && depth < 3) {
      var cTag = cur.tagName.toLowerCase();
      if (cur.id) {
        parts.unshift('#' + cur.id);
        break;
      }
      var seg = cTag;
      if (typeof cur.className === 'string' && cur.className.trim()) {
        var classes = cur.className.trim().split(/\s+/).filter(Boolean).slice(0, 2);
        if (classes.length) seg += '.' + classes.join('.');
      }
      parts.unshift(seg);
      cur = cur.parentElement;
      depth += 1;
    }
    return parts.join(' > ');
  }

  function extractElementText(el, tag) {
    if (tag === 'input') {
      var type = (el.type || 'text').toLowerCase();
      if (type === 'password') {
        return el.value ? '\u2022'.repeat(Math.min(el.value.length, 8)) : (el.placeholder || '');
      }
      return String(el.value || '').trim().slice(0, 200);
    }
    if (tag === 'textarea') {
      return String(el.value || '').trim().slice(0, 200);
    }
    if (tag === 'select') {
      var opt = el.selectedOptions && el.selectedOptions[0];
      return String((opt && opt.textContent) || el.value || '').trim().slice(0, 200);
    }
    var raw = el.innerText || el.textContent || '';
    return raw.trim().replace(/\s+/g, ' ').slice(0, 200);
  }

  function collectUiTree(params, vp) {
    var includeAll = Boolean(params && params.includeAll);
    var ctx = getScaleContext(vp);
    var cssW = ctx.cssW;
    var cssH = ctx.cssH;
    var activeEl = deepActiveElement();
    var elements = [];
    var maxElements = includeAll ? 800 : 600;
    var skipTags = { script: 1, style: 1, noscript: 1, template: 1, meta: 1, link: 1, head: 1, title: 1 };
    var interactiveTags = { a: 1, button: 1, summary: 1, select: 1, option: 1, label: 1 };
    var interactiveRoles = {
      button: 1, link: 1, menuitem: 1, menuitemcheckbox: 1, menuitemradio: 1,
      tab: 1, 'switch': 1, checkbox: 1, radio: 1, option: 1, combobox: 1,
      textbox: 1, searchbox: 1, slider: 1, spinbutton: 1
    };
    var editableRoles = { textbox: 1, searchbox: 1, combobox: 1, spinbutton: 1 };
    var checkableRoles = { checkbox: 1, radio: 1, 'switch': 1, menuitemcheckbox: 1, menuitemradio: 1 };

    var root = document.body || document.documentElement;
    if (root) {
      var stack = [root];
      while (stack.length > 0 && elements.length < maxElements) {
        var el = stack.pop();
        if (!el || el.nodeType !== Node.ELEMENT_NODE) continue;

        var tag = el.tagName.toLowerCase();
        if (skipTags[tag]) continue;
        if (el.hasAttribute('hidden') || el.hasAttribute('inert') || el.getAttribute('aria-hidden') === 'true') continue;

        var style = window.getComputedStyle(el);
        if (style.display === 'none' || style.visibility === 'hidden' || parseFloat(style.opacity) === 0) continue;

        var children = el.children;
        for (var i = children.length - 1; i >= 0; i--) {
          stack.push(children[i]);
        }
        if (el.shadowRoot && el.shadowRoot.children) {
          var sChildren = el.shadowRoot.children;
          for (var j = sChildren.length - 1; j >= 0; j--) {
            stack.push(sChildren[j]);
          }
        }

        var rect = el.getBoundingClientRect();
        if (rect.width < 2 || rect.height < 2) continue;
        if (
          rect.right <= ctx.offsetLeft ||
          rect.bottom <= ctx.offsetTop ||
          rect.left >= (ctx.offsetLeft + cssW) ||
          rect.top >= (ctx.offsetTop + cssH)
        ) continue;

        var role = (el.getAttribute('role') || '').toLowerCase();
        var inputType = tag === 'input' ? (el.type || 'text').toLowerCase() : '';
        if (tag === 'input' && inputType === 'hidden') continue;

        var tabIndexAttr = el.getAttribute('tabindex');
        var hasPositiveTabIndex = tabIndexAttr != null && tabIndexAttr !== '-1';
        var clickable = Boolean(
          interactiveTags[tag] ||
          tag === 'input' ||
          interactiveRoles[role] ||
          el.isContentEditable ||
          typeof el.onclick === 'function' ||
          el.hasAttribute('onclick') ||
          hasPositiveTabIndex ||
          style.cursor === 'pointer'
        );

        var editable = Boolean(
          tag === 'textarea' ||
          el.isContentEditable ||
          (tag === 'input' && ['button', 'submit', 'reset', 'checkbox', 'radio', 'image', 'file', 'hidden', 'range', 'color'].indexOf(inputType) === -1) ||
          editableRoles[role]
        );

        var scrollable = Boolean(
          (el.scrollHeight > el.clientHeight + 4 && ['auto', 'scroll', 'overlay'].indexOf(style.overflowY) !== -1) ||
          (el.scrollWidth > el.clientWidth + 4 && ['auto', 'scroll', 'overlay'].indexOf(style.overflowX) !== -1)
        );

        var checkable = Boolean(
          (tag === 'input' && (inputType === 'checkbox' || inputType === 'radio')) ||
          checkableRoles[role]
        );

        var focused = activeEl === el;
        var isInteractive = clickable || editable || scrollable || checkable || focused;
        if (!includeAll && !isInteractive) continue;

        var contentDesc = String(
          el.getAttribute('aria-label') ||
          el.getAttribute('title') ||
          el.getAttribute('alt') ||
          el.getAttribute('placeholder') ||
          ''
        ).trim().slice(0, 200);

        var text = '';
        if (isInteractive || el.childElementCount <= 4) {
          text = extractElementText(el, tag);
        }

        if (!isInteractive && !text && !contentDesc && !el.id) continue;

        var left = Math.round(clamp((rect.left - ctx.offsetLeft) * ctx.scaleX, 0, ctx.viewW));
        var top = Math.round(clamp((rect.top - ctx.offsetTop) * ctx.scaleY, 0, ctx.viewH));
        var right = Math.round(clamp((rect.right - ctx.offsetLeft) * ctx.scaleX, 0, ctx.viewW));
        var bottom = Math.round(clamp((rect.bottom - ctx.offsetTop) * ctx.scaleY, 0, ctx.viewH));
        if (right <= left || bottom <= top) continue;

        var className = (typeof el.className === 'string' && el.className.trim())
          ? tag + '.' + el.className.trim().split(/\s+/).filter(Boolean).slice(0, 3).join('.')
          : tag;

        elements.push({
          index: elements.length,
          text: text,
          contentDesc: contentDesc,
          resourceId: buildResourceSelector(el),
          className: className,
          bounds: { left: left, top: top, right: right, bottom: bottom },
          center: {
            x: Math.round((left + right) / 2),
            y: Math.round((top + bottom) / 2)
          },
          clickable: clickable,
          longClickable: clickable,
          editable: editable,
          scrollable: scrollable,
          checkable: checkable,
          checked: Boolean(el.checked || el.getAttribute('aria-checked') === 'true'),
          focused: focused,
          enabled: !el.disabled && el.getAttribute('aria-disabled') !== 'true'
        });
      }
    }

    return {
      timestamp: new Date().toISOString(),
      screen: ctx.screen,
      activePackage: window.location.origin || window.location.hostname || window.location.href,
      activeWindow: document.title || window.location.href,
      url: window.location.href,
      elementCount: elements.length,
      elements: elements
    };
  }

  function buttonCode(buttonName) {
    if (buttonName === 'right') return 2;
    if (buttonName === 'middle') return 1;
    return 0;
  }

  function buttonMask(buttonName) {
    if (buttonName === 'right') return 2;
    if (buttonName === 'middle') return 4;
    return 1;
  }

  function dispatchPointerAndMouse(el, pointerTypeName, mouseTypeName, opts) {
    if (!el) return true;
    var x = opts.x;
    var y = opts.y;
    var button = opts.button || 0;
    var buttons = opts.buttons || 0;
    var detail = opts.detail || 0;
    var pointerId = opts.pointerId || 1;
    var pointerType = opts.pointerType || 'mouse';
    var isPrimary = opts.isPrimary !== undefined ? opts.isPrimary : true;

    var notCanceled = true;
    if (pointerTypeName && typeof PointerEvent === 'function') {
      try {
        var pe = new PointerEvent(pointerTypeName, {
          bubbles: true, cancelable: true, composed: true, view: window,
          clientX: x, clientY: y, screenX: x, screenY: y,
          button: button, buttons: buttons, detail: detail,
          pointerId: pointerId, pointerType: pointerType, isPrimary: isPrimary,
          width: pointerType === 'touch' ? 16 : 1,
          height: pointerType === 'touch' ? 16 : 1,
          pressure: buttons > 0 ? 0.5 : 0
        });
        notCanceled = el.dispatchEvent(pe) && notCanceled;
      } catch (_) {}
    }
    if (mouseTypeName) {
      try {
        var me = new MouseEvent(mouseTypeName, {
          bubbles: true, cancelable: true, composed: true, view: window,
          clientX: x, clientY: y, screenX: x, screenY: y,
          button: button, buttons: buttons, detail: detail
        });
        notCanceled = el.dispatchEvent(me) && notCanceled;
      } catch (_) {}
    }
    return notCanceled;
  }

  function syncHoverTransition(target, cssX, cssY) {
    if (lastPointer.overEl && lastPointer.overEl !== target && lastPointer.overEl.isConnected) {
      dispatchPointerAndMouse(lastPointer.overEl, 'pointerout', 'mouseout', { x: cssX, y: cssY });
      dispatchPointerAndMouse(lastPointer.overEl, 'pointerleave', 'mouseleave', { x: cssX, y: cssY });
    }
    if (target && lastPointer.overEl !== target) {
      dispatchPointerAndMouse(target, 'pointerover', 'mouseover', { x: cssX, y: cssY });
      dispatchPointerAndMouse(target, 'pointerenter', 'mouseenter', { x: cssX, y: cssY });
    }
    lastPointer.overEl = target;
    lastPointer.x = cssX;
    lastPointer.y = cssY;
    lastPointer.initialized = true;
  }

  function tryFocusTarget(el) {
    if (!el || typeof el.focus !== 'function') return;
    var focusable = (el.closest && el.closest('input, textarea, select, button, a[href], [tabindex], [contenteditable="true"], [contenteditable=""]')) || el;
    try { focusable.focus({ preventScroll: true }); } catch (_) {}
  }

  function triggerElementClick(target, cssX, cssY, detail) {
    var nativeClickable = target.closest && target.closest('a[href], button, input, select, textarea, label, summary');
    if (nativeClickable && typeof nativeClickable.click === 'function') {
      nativeClickable.click();
      return;
    }
    target.dispatchEvent(new MouseEvent('click', {
      bubbles: true, cancelable: true, composed: true, view: window,
      clientX: cssX, clientY: cssY, screenX: cssX, screenY: cssY,
      button: 0, buttons: 0, detail: detail
    }));
  }

  async function handleTapOrClick(params, vp, token, defaultDur) {
    requireFiniteNum(params && params.x, 'x');
    requireFiniteNum(params && params.y, 'y');
    var ctx = getScaleContext(vp);
    var human = Boolean(params.human);
    var jitter = effectiveJitter(human, params.jitter, 3);
    var buttonName = params.button || 'left';
    if (['left', 'middle', 'right'].indexOf(buttonName) === -1) {
      throw invalidPayload('Unsupported mouse button "' + buttonName + '".');
    }
    var bCode = buttonCode(buttonName);
    var bMask = buttonMask(buttonName);
    var clicks = clamp(params.clicks || 1, 1, 5);
    var baseDur = params.durationMs != null ? params.durationMs : (defaultDur || 50);

    var lastPt = clampViewPoint(params.x, params.y, ctx);
    for (var c = 1; c <= clicks; c++) {
      ensureNotAborted(token);
      var pt = jitterViewPoint(params.x, params.y, jitter, ctx);
      lastPt = pt;
      var cssPt = toCssPoint(pt.x, pt.y, ctx);
      var target = deepElementFromCssPoint(cssPt.x, cssPt.y);
      syncHoverTransition(target, cssPt.x, cssPt.y);
      dispatchPointerAndMouse(target, 'pointermove', 'mousemove', { x: cssPt.x, y: cssPt.y });

      if (bCode === 0) tryFocusTarget(target);

      dispatchPointerAndMouse(target, 'pointerdown', 'mousedown', {
        x: cssPt.x, y: cssPt.y, button: bCode, buttons: bMask, detail: c
      });

      await sleepUnlessAborted(humanDuration(baseDur, human), token);

      dispatchPointerAndMouse(target, 'pointerup', 'mouseup', {
        x: cssPt.x, y: cssPt.y, button: bCode, buttons: 0, detail: c
      });

      if (bCode === 0) {
        triggerElementClick(target, cssPt.x, cssPt.y, c);
        if (c === 2 && clicks >= 2) {
          target.dispatchEvent(new MouseEvent('dblclick', {
            bubbles: true, cancelable: true, composed: true, view: window,
            clientX: cssPt.x, clientY: cssPt.y, button: 0, detail: 2
          }));
        }
      } else if (bCode === 2) {
        target.dispatchEvent(new MouseEvent('contextmenu', {
          bubbles: true, cancelable: true, composed: true, view: window,
          clientX: cssPt.x, clientY: cssPt.y, button: 2, buttons: 0
        }));
      }

      if (c < clicks) {
        await sleepUnlessAborted(human ? 60 + Math.floor(Math.random() * 50) : 70, token);
      }
    }

    return { x: lastPt.x, y: lastPt.y, button: buttonName, clicks: clicks };
  }

  async function handleMove(params, vp, token) {
    var hasWaypoints = params && params.waypoints != null;
    var hasXY = params && (params.x != null || params.y != null);
    if (!hasWaypoints && !hasXY) throw invalidPayload('move requires (x, y) or waypoints.');
    if (hasWaypoints) {
      if (!Array.isArray(params.waypoints) || params.waypoints.length === 0) {
        throw invalidPayload('move waypoints must be a non-empty array of [x, y].');
      }
      params.waypoints.forEach(function(pt, idx) { requirePointPair(pt, 'waypoints[' + idx + ']'); });
    } else {
      requireFiniteNum(params && params.x, 'x');
      requireFiniteNum(params && params.y, 'y');
    }
    var ctx = getScaleContext(vp);
    var human = Boolean(params.human);
    var jitter = effectiveJitter(human, params.jitter, 3);
    var start = lastPointer.initialized
      ? { x: Math.round(lastPointer.x * ctx.scaleX), y: Math.round(lastPointer.y * ctx.scaleY) }
      : { x: Math.round(ctx.viewW / 2), y: Math.round(ctx.viewH / 2) };
    var totalMs = params.durationMs === 0 ? 0 : humanDuration(params.durationMs != null ? params.durationMs : 250, human);

    var path;
    if (Array.isArray(params.waypoints)) {
      var pts = [start].concat(params.waypoints.map(function(p) { return jitterViewPoint(p[0], p[1], jitter, ctx); }));
      path = sampleCatmullRom(pts, 8, ctx);
    } else {
      var target = jitterViewPoint(params.x, params.y, jitter, ctx);
      path = buildLineTrajectory(start, target, params.curve, human, ctx, totalMs);
    }

    var stepDelay = totalMs > 0 && path.length > 1 ? totalMs / (path.length - 1) : 0;
    for (var i = 0; i < path.length; i++) {
      ensureNotAborted(token);
      var pt = path[i];
      var cssPt = toCssPoint(pt.x, pt.y, ctx);
      var el = deepElementFromCssPoint(cssPt.x, cssPt.y);
      syncHoverTransition(el, cssPt.x, cssPt.y);
      dispatchPointerAndMouse(el, 'pointermove', 'mousemove', { x: cssPt.x, y: cssPt.y });
      if (stepDelay >= 4 && i < path.length - 1) {
        await sleepUnlessAborted(stepDelay, token);
      }
    }

    var end = path[path.length - 1] || start;
    return { x: end.x, y: end.y, steps: path.length };
  }

  function isAxisScrollable(el, axis) {
    if (!el || el === document.documentElement || el === document.body) return false;
    var style = window.getComputedStyle(el);
    if (axis === 'y') {
      return el.scrollHeight > el.clientHeight + 2 && ['auto', 'scroll', 'overlay'].indexOf(style.overflowY) !== -1;
    }
    return el.scrollWidth > el.clientWidth + 2 && ['auto', 'scroll', 'overlay'].indexOf(style.overflowX) !== -1;
  }

  function findScrollableAncestor(startEl, totalDx, totalDy) {
    var cur = startEl;
    while (cur && cur.nodeType === Node.ELEMENT_NODE) {
      var canY = Math.abs(totalDy) > 0 && isAxisScrollable(cur, 'y');
      var canX = Math.abs(totalDx) > 0 && isAxisScrollable(cur, 'x');
      if (canY || canX) return cur;
      var rootNode = cur.getRootNode ? cur.getRootNode() : null;
      cur = cur.parentElement || (rootNode && rootNode.host) || null;
    }
    return document.scrollingElement || document.documentElement || window;
  }

  async function handleScroll(params, vp, token) {
    if (params && params.direction != null && ['up', 'down', 'left', 'right'].indexOf(params.direction) === -1) {
      throw invalidPayload('Unsupported scroll direction "' + params.direction + '".');
    }
    if (!params || (!params.direction && params.dx == null && params.dy == null)) {
      throw invalidPayload('scroll requires direction or dx/dy.');
    }
    if (params.x != null) requireFiniteNum(params.x, 'x');
    if (params.y != null) requireFiniteNum(params.y, 'y');
    if (params.dx != null) requireFiniteNum(params.dx, 'dx');
    if (params.dy != null) requireFiniteNum(params.dy, 'dy');

    var ctx = getScaleContext(vp);
    var vx = params.x != null ? clamp(params.x, 0, ctx.viewW - 1) : Math.round(ctx.viewW / 2);
    var vy = params.y != null ? clamp(params.y, 0, ctx.viewH - 1) : Math.round(ctx.viewH / 2);
    var cssPt = toCssPoint(vx, vy, ctx);
    var human = Boolean(params.human);

    var totalDx = 0;
    var totalDy = 0;
    var unitPx = 120;
    if (params.direction) {
      var amount = params.amount || 3;
      if (params.direction === 'down') totalDy = amount * unitPx;
      if (params.direction === 'up') totalDy = -amount * unitPx;
      if (params.direction === 'right') totalDx = amount * unitPx;
      if (params.direction === 'left') totalDx = -amount * unitPx;
    }
    if (params.dx != null) totalDx = params.dx * unitPx;
    if (params.dy != null) totalDy = params.dy * unitPx;

    var target = deepElementFromCssPoint(cssPt.x, cssPt.y);
    var scrollTarget = findScrollableAncestor(target, totalDx, totalDy);
    var durationMs = params.durationMs === 0 ? 0 : humanDuration(params.durationMs != null ? params.durationMs : 200, human);
    var steps = durationMs > 0 ? clamp(Math.round(durationMs / 16), 2, 24) : 1;

    var appliedX = 0;
    var appliedY = 0;
    for (var i = 1; i <= steps; i++) {
      ensureNotAborted(token);
      var rawT = i / steps;
      var t = human ? easeInOutCubic(rawT) : rawT;
      var nextX = Math.round(totalDx * t);
      var nextY = Math.round(totalDy * t);
      var stepDx = nextX - appliedX;
      var stepDy = nextY - appliedY;
      appliedX = nextX;
      appliedY = nextY;

      if (target && typeof WheelEvent === 'function') {
        target.dispatchEvent(new WheelEvent('wheel', {
          bubbles: true, cancelable: true, composed: true, view: window,
          clientX: cssPt.x, clientY: cssPt.y,
          deltaX: stepDx, deltaY: stepDy, deltaMode: 0
        }));
      }

      if (scrollTarget === window) {
        window.scrollBy(stepDx, stepDy);
      } else if (typeof scrollTarget.scrollBy === 'function') {
        scrollTarget.scrollBy(stepDx, stepDy);
      } else {
        scrollTarget.scrollLeft += stepDx;
        scrollTarget.scrollTop += stepDy;
      }

      if (i < steps && durationMs > 0) {
        await sleepUnlessAborted(durationMs / steps, token);
      }
    }

    return { dx: totalDx, dy: totalDy, scrollX: window.scrollX, scrollY: window.scrollY };
  }

  function dispatchTouchFrame(type, activeTouches, changedIndices) {
    if (typeof Touch !== 'function' || typeof TouchEvent !== 'function') return true;
    try {
      var touchObjs = activeTouches.map(function(t) {
        return new Touch({
          identifier: t.id,
          target: t.target,
          clientX: t.x,
          clientY: t.y,
          pageX: t.x + window.scrollX,
          pageY: t.y + window.scrollY,
          screenX: t.x,
          screenY: t.y,
          radiusX: 10,
          radiusY: 10,
          force: type === 'touchend' ? 0 : 0.5
        });
      });
      var changedSet = {};
      changedIndices.forEach(function(idx) { changedSet[idx] = true; });
      var changedTouches = touchObjs.filter(function(_, idx) { return Boolean(changedSet[idx]); });
      var remainingTouches = touchObjs.filter(function(_, idx) { return !changedSet[idx]; });
      var target = (touchObjs[0] && touchObjs[0].target) || document.body || document.documentElement;
      var evt = new TouchEvent(type, {
        bubbles: true,
        cancelable: true,
        composed: true,
        touches: type === 'touchend' ? remainingTouches : touchObjs,
        targetTouches: type === 'touchend' ? remainingTouches : touchObjs,
        changedTouches: changedTouches
      });
      return target.dispatchEvent(evt);
    } catch (_) {
      return true;
    }
  }

  async function handleSwipe(params, vp, token) {
    requireFiniteNum(params && params.x1, 'x1');
    requireFiniteNum(params && params.y1, 'y1');
    requireFiniteNum(params && params.x2, 'x2');
    requireFiniteNum(params && params.y2, 'y2');
    var ctx = getScaleContext(vp);
    var human = Boolean(params.human);
    var jitter = effectiveJitter(human, params.jitter, 4);
    var start = jitterViewPoint(params.x1, params.y1, jitter, ctx);
    var end = jitterViewPoint(params.x2, params.y2, jitter, ctx);
    var holdStartMs = params.holdStartMs || 0;
    var durationMs = humanDuration(params.durationMs != null ? params.durationMs : 300, human);
    var holdEndMs = params.holdEndMs || 0;

    var startCss = toCssPoint(start.x, start.y, ctx);
    var startEl = deepElementFromCssPoint(startCss.x, startCss.y);
    var startTag = startEl && startEl.tagName ? startEl.tagName.toLowerCase() : '';
    var isDragWidget = holdStartMs > 0 || startTag === 'canvas' || (startTag === 'input' && (startEl.type || '').toLowerCase() === 'range') || (startEl && startEl.draggable === true);

    syncHoverTransition(startEl, startCss.x, startCss.y);
    var pDownOk = dispatchPointerAndMouse(startEl, 'pointerdown', 'mousedown', {
      x: startCss.x, y: startCss.y, button: 0, buttons: 1, detail: 1, pointerType: 'touch'
    });
    var tDownOk = dispatchTouchFrame('touchstart', [{ id: 1, x: startCss.x, y: startCss.y, target: startEl }], [0]);

    if (holdStartMs > 0) {
      await sleepUnlessAborted(holdStartMs, token);
    }

    var path = buildLineTrajectory(start, end, params.curve, human, ctx, durationMs);
    var scrollTarget = !isDragWidget ? findScrollableAncestor(startEl, -(end.x - start.x), -(end.y - start.y)) : null;
    var prevCss = startCss;
    var stepDelay = durationMs / Math.max(1, path.length - 1);

    for (var i = 1; i < path.length; i++) {
      ensureNotAborted(token);
      var pt = path[i];
      var cssPt = toCssPoint(pt.x, pt.y, ctx);
      var moveEl = deepElementFromCssPoint(cssPt.x, cssPt.y);
      syncHoverTransition(moveEl, cssPt.x, cssPt.y);
      var pMoveOk = dispatchPointerAndMouse(moveEl, 'pointermove', 'mousemove', {
        x: cssPt.x, y: cssPt.y, button: 0, buttons: 1, pointerType: 'touch'
      });
      var tMoveOk = dispatchTouchFrame('touchmove', [{ id: 1, x: cssPt.x, y: cssPt.y, target: startEl }], [0]);

      if (!isDragWidget && pDownOk && tDownOk && pMoveOk && tMoveOk && scrollTarget) {
        var stepScrollX = -(cssPt.x - prevCss.x);
        var stepScrollY = -(cssPt.y - prevCss.y);
        if (Math.abs(stepScrollX) >= 0.5 || Math.abs(stepScrollY) >= 0.5) {
          if (scrollTarget === window) window.scrollBy(stepScrollX, stepScrollY);
          else if (typeof scrollTarget.scrollBy === 'function') scrollTarget.scrollBy(stepScrollX, stepScrollY);
          else {
            scrollTarget.scrollLeft += stepScrollX;
            scrollTarget.scrollTop += stepScrollY;
          }
        }
      }
      prevCss = cssPt;

      if (i < path.length - 1 && stepDelay >= 4) {
        await sleepUnlessAborted(stepDelay, token);
      }
    }

    if (holdEndMs > 0) {
      await sleepUnlessAborted(holdEndMs, token);
    }

    var endCss = toCssPoint(end.x, end.y, ctx);
    var endEl = deepElementFromCssPoint(endCss.x, endCss.y);
    dispatchTouchFrame('touchend', [{ id: 1, x: endCss.x, y: endCss.y, target: startEl }], [0]);
    dispatchPointerAndMouse(endEl, 'pointerup', 'mouseup', {
      x: endCss.x, y: endCss.y, button: 0, buttons: 0, detail: 1, pointerType: 'touch'
    });

    return { start: start, end: end, steps: path.length };
  }

  async function executeMultiStrokes(strokes, ctx, token) {
    if (!Array.isArray(strokes) || strokes.length === 0) {
      throw invalidPayload('Expected a non-empty array of gesture strokes.');
    }
    for (var i = 0; i < strokes.length; i++) {
      var s = strokes[i];
      if (!Array.isArray(s && s.points) || s.points.length === 0) {
        throw invalidPayload('strokes[' + i + '].points must be a non-empty array of [x, y].');
      }
      s.points.forEach(function(pt, j) { requirePointPair(pt, 'strokes[' + i + '].points[' + j + ']'); });
    }
    var totalEndMs = strokes.reduce(function(m, s) {
      return Math.max(m, (s.startMs || 0) + (s.durationMs != null ? s.durationMs : 300));
    }, 0);
    var frameMs = 16;
    var totalFrames = Math.max(2, Math.ceil(totalEndMs / frameMs));
    var active = new Map();

    for (var frame = 0; frame <= totalFrames; frame++) {
      ensureNotAborted(token);
      var tMs = Math.min(totalEndMs, frame * frameMs);
      var started = [];
      var moved = [];
      var ended = [];

      for (var k = 0; k < strokes.length; k++) {
        var sk = strokes[k];
        var sStart = sk.startMs || 0;
        var sDur = sk.durationMs != null ? sk.durationMs : 300;
        var sEnd = sStart + sDur;
        var pointerId = k + 1;
        if (tMs < sStart) continue;

        var pts = sk._sampled || (sk._sampled = sampleCatmullRom(
          sk.points.map(function(p) { return clampViewPoint(p[0], p[1], ctx); }),
          8,
          ctx
        ));
        var prog = sDur <= 0 ? 1 : clamp((tMs - sStart) / sDur, 0, 1);
        var idx = Math.min(pts.length - 1, Math.round(prog * (pts.length - 1)));
        var vpt = pts[idx];
        var cpt = toCssPoint(vpt.x, vpt.y, ctx);
        var target = deepElementFromCssPoint(cpt.x, cpt.y);

        if (!active.has(pointerId) && tMs <= sEnd) {
          active.set(pointerId, { id: pointerId, x: cpt.x, y: cpt.y, target: target });
          dispatchPointerAndMouse(target, 'pointerdown', k === 0 ? 'mousedown' : null, {
            x: cpt.x, y: cpt.y, buttons: 1, pointerId: pointerId, pointerType: 'touch', isPrimary: k === 0
          });
          started.push(pointerId);
        } else if (active.has(pointerId)) {
          var entry = active.get(pointerId);
          entry.x = cpt.x;
          entry.y = cpt.y;
          entry.target = target;
          if (tMs >= sEnd) {
            dispatchPointerAndMouse(target, 'pointerup', k === 0 ? 'mouseup' : null, {
              x: cpt.x, y: cpt.y, buttons: 0, pointerId: pointerId, pointerType: 'touch', isPrimary: k === 0
            });
            ended.push(pointerId);
          } else {
            dispatchPointerAndMouse(target, 'pointermove', k === 0 ? 'mousemove' : null, {
              x: cpt.x, y: cpt.y, buttons: 1, pointerId: pointerId, pointerType: 'touch', isPrimary: k === 0
            });
            moved.push(pointerId);
          }
        }
      }

      var touchList = Array.from(active.values());
      if (started.length > 0) {
        dispatchTouchFrame('touchstart', touchList, touchList.map(function(t, i2) { return started.indexOf(t.id) !== -1 ? i2 : -1; }).filter(function(x) { return x >= 0; }));
      }
      if (moved.length > 0) {
        dispatchTouchFrame('touchmove', touchList, touchList.map(function(t, i2) { return moved.indexOf(t.id) !== -1 ? i2 : -1; }).filter(function(x) { return x >= 0; }));
      }
      if (ended.length > 0) {
        dispatchTouchFrame('touchend', touchList, touchList.map(function(t, i2) { return ended.indexOf(t.id) !== -1 ? i2 : -1; }).filter(function(x) { return x >= 0; }));
        ended.forEach(function(id) { active.delete(id); });
      }

      if (frame < totalFrames) {
        await sleepUnlessAborted(frameMs, token);
      }
    }
  }

  async function handlePinch(params, vp, token) {
    requireFiniteNum(params && params.x, 'x');
    requireFiniteNum(params && params.y, 'y');
    requireFiniteNum(params && params.scale, 'scale');
    if (params.scale <= 0) throw invalidPayload('pinch scale must be > 0.');
    var ctx = getScaleContext(vp);
    var human = Boolean(params.human);
    var spread = params.spread || 250;
    var halfStart = spread / 2;
    var halfEnd = clamp(halfStart * params.scale, 10, Math.max(ctx.viewW, ctx.viewH));
    var durationMs = humanDuration(params.durationMs != null ? params.durationMs : 350, human);

    await executeMultiStrokes([
      { points: [[params.x - halfStart, params.y], [params.x - halfEnd, params.y]], startMs: 0, durationMs: durationMs },
      { points: [[params.x + halfStart, params.y], [params.x + halfEnd, params.y]], startMs: 0, durationMs: durationMs }
    ], ctx, token);

    var cpt = toCssPoint(clamp(params.x, 0, ctx.viewW - 1), clamp(params.y, 0, ctx.viewH - 1), ctx);
    var target = deepElementFromCssPoint(cpt.x, cpt.y);
    if (target && typeof WheelEvent === 'function') {
      target.dispatchEvent(new WheelEvent('wheel', {
        bubbles: true, cancelable: true, composed: true, view: window,
        clientX: cpt.x, clientY: cpt.y, deltaY: params.scale >= 1 ? -120 : 120, ctrlKey: true, deltaMode: 0
      }));
    }
    return { x: params.x, y: params.y, scale: params.scale };
  }

  async function handleMultiTap(params, vp, token) {
    if (!Array.isArray(params && params.points) || params.points.length < 2) {
      throw invalidPayload('multi_tap requires at least 2 [x, y] points.');
    }
    params.points.forEach(function(pt, idx) { requirePointPair(pt, 'points[' + idx + ']'); });
    var ctx = getScaleContext(vp);
    var human = Boolean(params.human);
    var jitter = effectiveJitter(human, params.jitter, 3);
    var dur = humanDuration(params.durationMs != null ? params.durationMs : 50, human);
    var stagger = (params.staggerMs || 0) + (human ? 8 : 0);

    var strokes = params.points.map(function(p, idx) {
      var pt = jitterViewPoint(p[0], p[1], jitter, ctx);
      return { points: [[pt.x, pt.y]], startMs: idx * stagger, durationMs: dur };
    });
    await executeMultiStrokes(strokes, ctx, token);
    return { count: strokes.length };
  }

  async function handleTwoFingerSwipe(params, vp, token) {
    requireFiniteNum(params && params.x1, 'x1');
    requireFiniteNum(params && params.y1, 'y1');
    requireFiniteNum(params && params.x2, 'x2');
    requireFiniteNum(params && params.y2, 'y2');
    var ctx = getScaleContext(vp);
    var human = Boolean(params.human);
    var jitter = effectiveJitter(human, params.jitter, 3);
    var spacing = params.spacing || 140;
    var durationMs = humanDuration(params.durationMs != null ? params.durationMs : 350, human);
    var dx = params.x2 - params.x1;
    var dy = params.y2 - params.y1;
    var len = Math.max(1, Math.hypot(dx, dy));
    var nx = (-dy / len) * (spacing / 2);
    var ny = (dx / len) * (spacing / 2);

    var p1a = jitterViewPoint(params.x1 + nx, params.y1 + ny, jitter, ctx);
    var p1b = jitterViewPoint(params.x2 + nx, params.y2 + ny, jitter, ctx);
    var p2a = jitterViewPoint(params.x1 - nx, params.y1 - ny, jitter, ctx);
    var p2b = jitterViewPoint(params.x2 - nx, params.y2 - ny, jitter, ctx);

    await executeMultiStrokes([
      { points: [[p1a.x, p1a.y], [p1b.x, p1b.y]], startMs: 0, durationMs: durationMs },
      { points: [[p2a.x, p2a.y], [p2b.x, p2b.y]], startMs: human ? 10 : 0, durationMs: durationMs }
    ], ctx, token);
    return { spacing: spacing, durationMs: durationMs };
  }

  async function handleRotate(params, vp, token) {
    requireFiniteNum(params && params.x, 'x');
    requireFiniteNum(params && params.y, 'y');
    requireFiniteNum(params && params.angle, 'angle');
    if (params.angle === 0) throw invalidPayload('rotate angle must be non-zero.');
    var ctx = getScaleContext(vp);
    var human = Boolean(params.human);
    var radius = params.radius || 200;
    var startRad = ((params.startAngle || 0) * Math.PI) / 180;
    var sweepRad = (params.angle * Math.PI) / 180;
    var durationMs = humanDuration(params.durationMs != null ? params.durationMs : 400, human);
    var steps = 16;

    var pts1 = [];
    var pts2 = [];
    for (var i = 0; i <= steps; i++) {
      var a = startRad + (sweepRad * i) / steps;
      pts1.push([params.x + radius * Math.cos(a), params.y + radius * Math.sin(a)]);
      pts2.push([params.x - radius * Math.cos(a), params.y - radius * Math.sin(a)]);
    }
    await executeMultiStrokes([
      { points: pts1, startMs: 0, durationMs: durationMs },
      { points: pts2, startMs: 0, durationMs: durationMs }
    ], ctx, token);
    return { angle: params.angle, radius: radius };
  }

  async function handleJoystick(params, vp, token) {
    requireFiniteNum(params && params.x, 'x');
    requireFiniteNum(params && params.y, 'y');
    if (params.waypoints != null) {
      if (!Array.isArray(params.waypoints) || params.waypoints.length === 0) {
        throw invalidPayload('joystick waypoints must be a non-empty array of [x, y].');
      }
      params.waypoints.forEach(function(pt, idx) { requirePointPair(pt, 'waypoints[' + idx + ']'); });
    }
    var ctx = getScaleContext(vp);
    var human = Boolean(params.human);
    var jitter = effectiveJitter(human, params.jitter, 3);
    var origin = jitterViewPoint(params.x, params.y, jitter, ctx);
    var targetPts = [];
    if (Array.isArray(params.waypoints)) {
      targetPts = params.waypoints.map(function(p) { return [p[0], p[1]]; });
    } else if (params.angle != null && params.distance != null) {
      var rad = (params.angle * Math.PI) / 180;
      targetPts = [[origin.x + params.distance * Math.cos(rad), origin.y - params.distance * Math.sin(rad)]];
    } else {
      targetPts = [[origin.x + (params.dx || 0), origin.y + (params.dy || 0)]];
    }
    var moveMs = params.moveMs != null ? params.moveMs : Math.max(120, targetPts.length * 80);
    var holdMs = params.holdMs != null ? params.holdMs : 500;
    var lastPt = targetPts[targetPts.length - 1];
    var strokes = [
      { points: [[origin.x, origin.y]].concat(targetPts, [lastPt]), startMs: 0, durationMs: moveMs + holdMs }
    ];
    if (Array.isArray(params.buttons)) {
      params.buttons.forEach(function(btn) {
        var bPt = jitterViewPoint(btn.x, btn.y, jitter, ctx);
        strokes.push({
          points: [[bPt.x, bPt.y]],
          startMs: btn.atMs || 0,
          durationMs: btn.durationMs || 50
        });
      });
    }
    await executeMultiStrokes(strokes, ctx, token);
    return { moveMs: moveMs, holdMs: holdMs };
  }

  async function handleGesture(params, vp, token) {
    var ctx = getScaleContext(vp);
    if (Array.isArray(params && params.strokes)) {
      await executeMultiStrokes(params.strokes, ctx, token);
      return { strokes: params.strokes.length };
    }
    if (Array.isArray(params && params.segments) && params.segments.length > 0) {
      for (var i = 0; i < params.segments.length; i++) {
        ensureNotAborted(token);
        var seg = params.segments[i];
        await executeMultiStrokes(seg && seg.strokes, ctx, token);
      }
      return { segments: params.segments.length };
    }
    throw invalidPayload('gesture requires non-empty strokes or segments.');
  }

  function setNativeControlValue(el, nextValue) {
    var proto = el instanceof HTMLTextAreaElement
      ? HTMLTextAreaElement.prototype
      : (el instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype);
    var desc = Object.getOwnPropertyDescriptor(proto, 'value');
    if (desc && typeof desc.set === 'function') {
      desc.set.call(el, nextValue);
    } else {
      el.value = nextValue;
    }
  }

  function insertIntoTextControl(el, str) {
    var start = typeof el.selectionStart === 'number' ? el.selectionStart : el.value.length;
    var end = typeof el.selectionEnd === 'number' ? el.selectionEnd : el.value.length;
    var next = el.value.slice(0, start) + str + el.value.slice(end);
    setNativeControlValue(el, next);
    var caret = start + str.length;
    try { el.setSelectionRange(caret, caret); } catch (_) {}
  }

  function insertIntoContentEditable(el, str) {
    try { el.focus({ preventScroll: true }); } catch (_) {}
    if (typeof document.execCommand === 'function') {
      try {
        if (document.execCommand('insertText', false, str)) return;
      } catch (_) {}
    }
    var sel = window.getSelection();
    if (sel && sel.rangeCount > 0) {
      var range = sel.getRangeAt(0);
      range.deleteContents();
      var node = document.createTextNode(str);
      range.insertNode(node);
      range.setStartAfter(node);
      range.collapse(true);
      sel.removeAllRanges();
      sel.addRange(range);
    } else {
      el.textContent = (el.textContent || '') + str;
    }
  }

  function dispatchInputEvents(el, inputType, data) {
    try {
      el.dispatchEvent(new InputEvent('beforeinput', { bubbles: true, cancelable: true, composed: true, inputType: inputType, data: data }));
    } catch (_) {}
    try {
      el.dispatchEvent(new InputEvent('input', { bubbles: true, cancelable: false, composed: true, inputType: inputType, data: data }));
    } catch (_) {
      el.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
    }
  }

  function clearEditableElement(el) {
    if (el.isContentEditable) {
      var sel = window.getSelection();
      if (sel) {
        sel.selectAllChildren(el);
        sel.deleteFromDocument();
      } else {
        el.textContent = '';
      }
      dispatchInputEvents(el, 'deleteContentBackward', null);
    } else {
      setNativeControlValue(el, '');
      dispatchInputEvents(el, 'deleteContentBackward', null);
    }
  }

  function dispatchCharKeyEvents(el, ch) {
    var code = ch === ' ' ? 'Space'
      : (ch === '\n' ? 'Enter'
      : (/^[a-zA-Z]$/.test(ch) ? 'Key' + ch.toUpperCase()
      : (/^[0-9]$/.test(ch) ? 'Digit' + ch : '')));
    var key = ch === '\n' ? 'Enter' : ch;
    var keyCode = ch === '\n' ? 13 : ch.toUpperCase().charCodeAt(0);
    var init = {
      bubbles: true, cancelable: true, composed: true, view: window,
      key: key, code: code, keyCode: keyCode, which: keyCode,
      shiftKey: ch !== ch.toLowerCase() && ch === ch.toUpperCase()
    };
    var kd = new KeyboardEvent('keydown', init);
    el.dispatchEvent(kd);
    el.dispatchEvent(new KeyboardEvent('keypress', Object.assign({}, init, { charCode: ch.charCodeAt(0) })));
    return kd;
  }

  function submitElementForm(el) {
    var kd = new KeyboardEvent('keydown', {
      bubbles: true, cancelable: true, composed: true, view: window,
      key: 'Enter', code: 'Enter', keyCode: 13, which: 13
    });
    var notCanceled = el.dispatchEvent(kd);
    el.dispatchEvent(new KeyboardEvent('keypress', { bubbles: true, cancelable: true, view: window, key: 'Enter', code: 'Enter', keyCode: 13, which: 13, charCode: 13 }));
    el.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true, cancelable: true, view: window, key: 'Enter', code: 'Enter', keyCode: 13, which: 13 }));
    if (notCanceled && el.form) {
      if (typeof el.form.requestSubmit === 'function') el.form.requestSubmit();
      else el.form.submit();
    }
  }

  async function handleType(params, token) {
    if (typeof (params && params.text) !== 'string') {
      throw invalidPayload('type requires string "text".');
    }
    var el = deepActiveElement();
    if (!isElementEditable(el)) {
      return makeError('ERR_TARGET_NOT_FOUND', 'No editable input or contenteditable element is currently focused. Tap or click an input field first.');
    }

    if (params.clear) clearEditableElement(el);

    var text = String(params.text || '');
    var mode = params.mode || 'auto';
    var human = Boolean(params.human);
    var baseDelay = params.delayMs != null ? params.delayMs : (mode === 'step' ? 35 : (human && mode !== 'paste' ? 42 : 0));
    var shouldStep = mode === 'step' || (mode !== 'paste' && (human || baseDelay > 0));

    if (!shouldStep) {
      if (el.isContentEditable) insertIntoContentEditable(el, text);
      else insertIntoTextControl(el, text);
      dispatchInputEvents(el, 'insertText', text);
      el.dispatchEvent(new Event('change', { bubbles: true }));
    } else {
      var chars = Array.from(text);
      for (var i = 0; i < chars.length; i++) {
        ensureNotAborted(token);
        var ch = chars[i];
        dispatchCharKeyEvents(el, ch);
        if (el.isContentEditable) insertIntoContentEditable(el, ch);
        else insertIntoTextControl(el, ch);
        dispatchInputEvents(el, 'insertText', ch);
        el.dispatchEvent(new KeyboardEvent('keyup', {
          bubbles: true, cancelable: true, composed: true, view: window,
          key: ch === '\n' ? 'Enter' : ch
        }));
        if (i < chars.length - 1) {
          var d = human ? clamp(Math.round(baseDelay * (0.65 + Math.random() * 0.85)), 12, 2000) : baseDelay;
          if (d > 0) await sleepUnlessAborted(d, token);
        }
      }
      el.dispatchEvent(new Event('change', { bubbles: true }));
    }

    if (params.submit) {
      ensureNotAborted(token);
      submitElementForm(el);
    }

    return { ok: true, data: { typed: true, length: text.length, mode: shouldStep ? 'step' : 'paste', method: 'webview', submitted: Boolean(params.submit) } };
  }

  function focusAdjacentElement(backward) {
    var focusables = Array.from(
      document.querySelectorAll('a[href], button:not([disabled]), input:not([disabled]):not([type="hidden"]), textarea:not([disabled]), select:not([disabled]), [tabindex]:not([tabindex="-1"]), [contenteditable]:not([contenteditable="false"])')
    ).filter(function(el) { return el.offsetParent !== null || window.getComputedStyle(el).position === 'fixed'; });
    if (!focusables.length) return;
    var cur = deepActiveElement();
    var idx = focusables.indexOf(cur);
    var nextIdx = idx === -1
      ? (backward ? focusables.length - 1 : 0)
      : (idx + (backward ? -1 : 1) + focusables.length) % focusables.length;
    focusables[nextIdx].focus();
  }

  function applyBackspaceOrDelete(el, isDelete) {
    if (el.isContentEditable) {
      if (typeof document.execCommand === 'function') {
        document.execCommand(isDelete ? 'forwardDelete' : 'delete', false);
      }
      dispatchInputEvents(el, isDelete ? 'deleteContentForward' : 'deleteContentBackward', null);
      return;
    }
    var start = typeof el.selectionStart === 'number' ? el.selectionStart : el.value.length;
    var end = typeof el.selectionEnd === 'number' ? el.selectionEnd : el.value.length;
    var next = el.value;
    var caret = start;
    if (start !== end) {
      next = el.value.slice(0, start) + el.value.slice(end);
    } else if (!isDelete && start > 0) {
      next = el.value.slice(0, start - 1) + el.value.slice(end);
      caret = start - 1;
    } else if (isDelete && end < el.value.length) {
      next = el.value.slice(0, start) + el.value.slice(end + 1);
    }
    setNativeControlValue(el, next);
    try { el.setSelectionRange(caret, caret); } catch (_) {}
    dispatchInputEvents(el, isDelete ? 'deleteContentForward' : 'deleteContentBackward', null);
  }

  function getSelectedText(el) {
    if (el && (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA') && typeof el.selectionStart === 'number') {
      return el.value.slice(el.selectionStart, el.selectionEnd);
    }
    var s = window.getSelection();
    return s ? s.toString() : '';
  }

  async function handlePageKey(params, token) {
    var action = params.action || 'press';
    var repeat = clamp(params.repeat || 1, 1, 50);
    var human = Boolean(params.human);
    var mods = {};
    (params.modifiers || []).forEach(function(m) { mods[m] = true; });
    var modFlags = {
      ctrlKey: Boolean(mods.CTRL),
      altKey: Boolean(mods.ALT),
      shiftKey: Boolean(mods.SHIFT),
      metaKey: Boolean(mods.META)
    };
    var primarySpec = params.primarySpec;
    var modSpecs = params.modSpecs || [];
    var copiedText;

    for (var r = 0; r < repeat; r++) {
      ensureNotAborted(token);
      var target = deepActiveElement() || document.body || document.documentElement;

      if (action === 'press' || action === 'down') {
        for (var mi = 0; mi < modSpecs.length; mi++) {
          var ms = modSpecs[mi];
          target.dispatchEvent(new KeyboardEvent('keydown', Object.assign({
            bubbles: true, cancelable: true, composed: true, view: window,
            key: ms.key, code: ms.code, keyCode: ms.keyCode, which: ms.keyCode, location: ms.location || 1
          }, modFlags)));
        }
        if (primarySpec) {
          var kd = new KeyboardEvent('keydown', Object.assign({
            bubbles: true, cancelable: true, composed: true, view: window,
            key: primarySpec.key, code: primarySpec.code, keyCode: primarySpec.keyCode, which: primarySpec.keyCode,
            location: primarySpec.location || 0, repeat: r > 0
          }, modFlags));
          var notCanceled = target.dispatchEvent(kd);
          if (notCanceled) {
            var canonical = params.canonical;
            var editable = isElementEditable(target);
            if (canonical === 'CTRL+A' || canonical === 'META+A') {
              if (editable && typeof target.select === 'function') target.select();
              else if (editable && target.isContentEditable) {
                var sel1 = window.getSelection();
                if (sel1) sel1.selectAllChildren(target);
              } else {
                var sel2 = window.getSelection();
                if (sel2) sel2.selectAllChildren(document.body || document.documentElement);
              }
            } else if (canonical === 'CTRL+C' || canonical === 'META+C') {
              copiedText = getSelectedText(target);
            } else if (canonical === 'CTRL+X' || canonical === 'META+X') {
              copiedText = getSelectedText(target);
              if (editable) applyBackspaceOrDelete(target, false);
            } else if ((canonical === 'CTRL+V' || canonical === 'META+V') && editable) {
              var pasteStr = params.clipboardText;
              if (typeof pasteStr === 'string' && pasteStr.length > 0) {
                if (target.isContentEditable) insertIntoContentEditable(target, pasteStr);
                else insertIntoTextControl(target, pasteStr);
                dispatchInputEvents(target, 'insertFromPaste', pasteStr);
              }
            } else if (canonical === 'BACKSPACE' && editable) {
              applyBackspaceOrDelete(target, false);
            } else if (canonical === 'DELETE' && editable) {
              applyBackspaceOrDelete(target, true);
            } else if (canonical === 'TAB' || canonical === 'SHIFT+TAB') {
              focusAdjacentElement(Boolean(mods.SHIFT));
            } else if ((canonical === 'ENTER' || canonical === 'NUMPAD_ENTER') && editable) {
              if (target.tagName === 'TEXTAREA' || target.isContentEditable) {
                if (target.isContentEditable) insertIntoContentEditable(target, '\n');
                else insertIntoTextControl(target, '\n');
                dispatchInputEvents(target, 'insertLineBreak', '\n');
              } else if (target.form) {
                if (typeof target.form.requestSubmit === 'function') target.form.requestSubmit();
                else target.form.submit();
              }
            } else if (!editable) {
              if (canonical === 'SPACE' || canonical === 'PAGE_DOWN') window.scrollBy(0, Math.round(window.innerHeight * 0.85));
              else if (canonical === 'PAGE_UP') window.scrollBy(0, -Math.round(window.innerHeight * 0.85));
              else if (canonical === 'HOME') window.scrollTo(0, 0);
              else if (canonical === 'END') window.scrollTo(0, document.documentElement.scrollHeight);
              else if (canonical === 'DOWN') window.scrollBy(0, 80);
              else if (canonical === 'UP') window.scrollBy(0, -80);
              else if (canonical === 'RIGHT') window.scrollBy(80, 0);
              else if (canonical === 'LEFT') window.scrollBy(-80, 0);
            }
          }
        }
      }

      if (action === 'press' || action === 'up') {
        if (primarySpec) {
          target.dispatchEvent(new KeyboardEvent('keyup', Object.assign({
            bubbles: true, cancelable: true, composed: true, view: window,
            key: primarySpec.key, code: primarySpec.code, keyCode: primarySpec.keyCode, which: primarySpec.keyCode,
            location: primarySpec.location || 0
          }, modFlags)));
        }
        for (var mj = modSpecs.length - 1; mj >= 0; mj--) {
          var ms2 = modSpecs[mj];
          target.dispatchEvent(new KeyboardEvent('keyup', Object.assign({
            bubbles: true, cancelable: true, composed: true, view: window,
            key: ms2.key, code: ms2.code, keyCode: ms2.keyCode, which: ms2.keyCode, location: ms2.location || 1
          }, modFlags)));
        }
      }

      if (r < repeat - 1) {
        await sleepUnlessAborted(human ? 25 + Math.floor(Math.random() * 25) : 20, token);
      }
    }

    var outData = { performed: true, key: params.canonical, action: action, repeat: repeat };
    if (copiedText !== undefined) outData.copiedText = copiedText;
    return { ok: true, data: outData };
  }

  globalThis.__omniPilotWvAbort = function() {
    abortCounter += 1;
    return 'ok';
  };

  globalThis.__omniPilotWvSync = function(command, params, vp) {
    try {
      if (command === 'viewport_info') {
        var ctx = getScaleContext(vp);
        return JSON.stringify({
          ok: true,
          data: {
            screen: ctx.screen,
            activePackage: window.location.origin || window.location.hostname || window.location.href,
            activeWindow: document.title || window.location.href,
            url: window.location.href
          }
        });
      }
      if (command === 'ui_tree') {
        return JSON.stringify({ ok: true, data: collectUiTree(params || {}, vp) });
      }
      return JSON.stringify(makeError('ERR_UNSUPPORTED', 'Unsupported sync command: ' + command));
    } catch (err) {
      return JSON.stringify(makeError((err && err.code) || 'ERR_INTERNAL', (err && err.message) || String(err)));
    }
  };

  globalThis.__omniPilotWvAsync = function(callId, command, params, vp) {
    var token = abortCounter;
    (async function() {
      try {
        var res;
        switch (command) {
          case 'tap':
          case 'click':
            res = { ok: true, data: await handleTapOrClick(params || {}, vp, token, 50) };
            break;
          case 'long_press':
            res = { ok: true, data: await handleTapOrClick(params || {}, vp, token, 600) };
            break;
          case 'move':
            res = { ok: true, data: await handleMove(params || {}, vp, token) };
            break;
          case 'scroll':
            res = { ok: true, data: await handleScroll(params || {}, vp, token) };
            break;
          case 'swipe':
            res = { ok: true, data: await handleSwipe(params || {}, vp, token) };
            break;
          case 'pinch':
            res = { ok: true, data: await handlePinch(params || {}, vp, token) };
            break;
          case 'multi_tap':
            res = { ok: true, data: await handleMultiTap(params || {}, vp, token) };
            break;
          case 'two_finger_swipe':
            res = { ok: true, data: await handleTwoFingerSwipe(params || {}, vp, token) };
            break;
          case 'rotate':
            res = { ok: true, data: await handleRotate(params || {}, vp, token) };
            break;
          case 'joystick':
            res = { ok: true, data: await handleJoystick(params || {}, vp, token) };
            break;
          case 'gesture':
            res = { ok: true, data: await handleGesture(params || {}, vp, token) };
            break;
          case 'type':
            res = await handleType(params || {}, token);
            break;
          case 'key':
            res = await handlePageKey(params || {}, token);
            break;
          default:
            res = makeError('ERR_UNSUPPORTED', 'Unsupported WebView command: ' + command);
        }
        if (globalThis.__omniPilotNative && typeof globalThis.__omniPilotNative.onResult === 'function') {
          globalThis.__omniPilotNative.onResult(callId, JSON.stringify(res));
        }
      } catch (err) {
        var errPayload = makeError((err && err.code) || 'ERR_INTERNAL', (err && err.message) || String(err));
        if (globalThis.__omniPilotNative && typeof globalThis.__omniPilotNative.onResult === 'function') {
          globalThis.__omniPilotNative.onResult(callId, JSON.stringify(errPayload));
        }
      }
    })();
  };
})();
""".trimIndent()
}
