import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';

const WEBVIEW_DOM_BRIDGE_KT = fileURLToPath(
  new URL('../../android/app/src/main/java/dev/omnipilot/app/browser/WebViewDomBridge.kt', import.meta.url),
);

async function extractBridgeScript() {
  const kt = await fs.readFile(WEBVIEW_DOM_BRIDGE_KT, 'utf8');
  const startMarker = 'val BRIDGE_SCRIPT: String = """\n';
  const startIdx = kt.indexOf(startMarker);
  assert.ok(startIdx !== -1, 'Could not find BRIDGE_SCRIPT start in WebViewDomBridge.kt');
  const bodyStart = startIdx + startMarker.length;
  const endMarker = '\n""".trimIndent()';
  const endIdx = kt.indexOf(endMarker, bodyStart);
  assert.ok(endIdx !== -1, 'Could not find BRIDGE_SCRIPT end in WebViewDomBridge.kt');
  return kt.slice(bodyStart, endIdx);
}

async function loadWebViewBridgeHarness({
  innerWidth = 360,
  innerHeight = 640,
  dpr = 3,
  visualViewport = { scale: 1, width: 360, height: 640, offsetLeft: 0, offsetTop: 0 },
} = {}) {
  const source = await extractBridgeScript();
  const pendingCallbacks = new Map();
  const dispatched = [];
  const scrolled = [];

  class FakeEvent {
    constructor(type, init = {}) {
      this.type = type;
      Object.assign(this, init);
      this.defaultPrevented = false;
    }
    preventDefault() {
      this.defaultPrevented = true;
    }
  }

  class FakeElement {
    constructor({ tagName = 'DIV', text = '', editable = false, rect = { left: 0, top: 0, right: 100, bottom: 40 }, attrs = {} } = {}) {
      this.nodeType = 1;
      this.tagName = tagName;
      this.textContent = text;
      this.value = text;
      this.selectionStart = text.length;
      this.selectionEnd = text.length;
      this.isContentEditable = editable;
      this.disabled = false;
      this.readOnly = false;
      this.offsetParent = {};
      this.children = [];
      this.parentElement = null;
      this.attrs = { ...attrs };
      this.id = attrs.id || '';
      this.type = attrs.type || '';
      this._rect = rect;
      this.focused = false;
      this.clicked = false;
    }
    getAttribute(k) {
      return this.attrs[k] ?? null;
    }
    hasAttribute(k) {
      return Object.prototype.hasOwnProperty.call(this.attrs, k);
    }
    getBoundingClientRect() {
      return {
        ...this._rect,
        width: this._rect.right - this._rect.left,
        height: this._rect.bottom - this._rect.top,
      };
    }
    dispatchEvent(evt) {
      dispatched.push({ target: this.tagName, evt });
      return !evt.defaultPrevented;
    }
    focus() {
      this.focused = true;
      document.activeElement = this;
    }
    click() {
      this.clicked = true;
    }
    closest(sel) {
      let cur = this;
      while (cur) {
        if (sel.includes(cur.tagName.toLowerCase())) return cur;
        cur = cur.parentElement;
      }
      return null;
    }
    getRootNode() {
      return document;
    }
  }

  const button = new FakeElement({
    tagName: 'BUTTON',
    text: 'Submit',
    rect: { left: 60, top: 100, right: 260, bottom: 150 },
    attrs: { id: 'submit-btn', role: 'button' },
  });
  const input = new FakeElement({
    tagName: 'INPUT',
    text: '',
    editable: false,
    rect: { left: 20, top: 200, right: 320, bottom: 244 },
    attrs: { id: 'email', type: 'text' },
  });
  const body = new FakeElement({
    tagName: 'BODY',
    rect: { left: 0, top: 0, right: innerWidth, bottom: innerHeight },
  });
  body.children = [button, input];
  button.parentElement = body;
  input.parentElement = body;

  const document = {
    title: 'WebView Test',
    documentElement: { clientWidth: innerWidth, clientHeight: innerHeight, scrollWidth: innerWidth, scrollHeight: 2400 },
    body,
    scrollingElement: body,
    activeElement: body,
    elementFromPoint(x, y) {
      if (x >= 60 && x <= 260 && y >= 100 && y <= 150) return button;
      if (x >= 20 && x <= 320 && y >= 200 && y <= 244) return input;
      return body;
    },
    querySelectorAll() {
      return [button, input];
    },
    getSelection: () => null,
  };

  const windowObj = {
    innerWidth,
    innerHeight,
    scrollX: 0,
    scrollY: 120,
    devicePixelRatio: dpr,
    visualViewport,
    location: { origin: 'https://app.example', hostname: 'app.example', href: 'https://app.example/home' },
    getComputedStyle: () => ({ display: 'block', visibility: 'visible', opacity: '1', cursor: 'pointer', overflowX: 'visible', overflowY: 'auto' }),
    scrollBy(dx, dy) {
      windowObj.scrollX += dx;
      windowObj.scrollY += dy;
      scrolled.push({ type: 'scrollBy', dx, dy });
    },
    scrollTo(x, y) {
      windowObj.scrollX = x;
      windowObj.scrollY = y;
      scrolled.push({ type: 'scrollTo', x, y });
    },
    getSelection: () => null,
  };

  const sandbox = {
    globalThis: null,
    window: windowObj,
    document,
    Node: { ELEMENT_NODE: 1 },
    Event: FakeEvent,
    MouseEvent: FakeEvent,
    PointerEvent: FakeEvent,
    WheelEvent: FakeEvent,
    KeyboardEvent: FakeEvent,
    InputEvent: FakeEvent,
    HTMLTextAreaElement: function HTMLTextAreaElement() {},
    HTMLSelectElement: function HTMLSelectElement() {},
    HTMLInputElement: function HTMLInputElement() {},
    __omniPilotNative: {
      onResult(callId, jsonStr) {
        const resolve = pendingCallbacks.get(callId);
        if (resolve) {
          pendingCallbacks.delete(callId);
          resolve(JSON.parse(jsonStr));
        }
      },
    },
    Math,
    JSON,
    performance,
    setTimeout,
    clearTimeout,
    Promise,
    Error,
    Array,
    Set,
    Map,
    Object,
    Number,
    String,
    Boolean,
  };
  sandbox.globalThis = sandbox;
  vm.runInNewContext(source, sandbox, { filename: 'WebViewDomBridge.js' });

  const invokeSync = (cmd, params = {}, vp = { viewWidth: innerWidth * dpr, viewHeight: innerHeight * dpr, densityDpi: 480, rotation: 0 }) =>
    JSON.parse(sandbox.__omniPilotWvSync(cmd, params, vp));

  const invokeAsync = (cmd, params = {}, vp = { viewWidth: innerWidth * dpr, viewHeight: innerHeight * dpr, densityDpi: 480, rotation: 0 }) =>
    new Promise((resolve) => {
      const callId = `call-${Math.random().toString(36).slice(2)}`;
      pendingCallbacks.set(callId, resolve);
      sandbox.__omniPilotWvAsync(callId, cmd, params, vp);
    });

  windowObj.document = document;
  return { sandbox, invokeSync, invokeAsync, button, input, windowObj, document, dispatched, scrolled };
}

test('WebViewDomBridge.kt BRIDGE_SCRIPT scales HiDPI coordinates, handles null optional params, long_press, type, and HOME key', async () => {
  const { sandbox, invokeSync, invokeAsync, button, input, windowObj, scrolled } = await loadWebViewBridgeHarness({
    innerWidth: 360,
    innerHeight: 640,
    dpr: 3,
  });

  // HiDPI ui_tree: button rect [60..260, 100..150] in CSS px at 3x DPR -> [180..780, 300..450] bitmap px
  const tree = invokeSync('ui_tree', { includeAll: false });
  assert.equal(tree.ok, true);
  assert.equal(tree.data.screen.width, 1080);
  assert.equal(tree.data.screen.height, 1920);
  const btnNode = tree.data.elements.find((e) => e.resourceId === '#submit-btn');
  assert.ok(btnNode);
  assert.deepEqual(btnNode.bounds, { left: 180, top: 300, right: 780, bottom: 450 });
  assert.deepEqual(btnNode.center, { x: 480, y: 375 });

  // Tap at bitmap center (480, 375) hits button at CSS (160, 125)
  const tapRes = await invokeAsync('tap', { x: 480, y: 375, durationMs: 10 });
  assert.equal(tapRes.ok, true, tapRes.error?.message);
  assert.equal(button.clicked, true);

  // Tap input and type quotes/backslashes/newlines/unicode cleanly
  await invokeAsync('tap', { x: 150, y: 660, durationMs: 10 });
  assert.equal(input.focused, true);
  const typeRes = await invokeAsync('type', { text: 'a"b\\c\nd 🚀', mode: 'paste' });
  assert.equal(typeRes.ok, true, typeRes.error?.message);
  assert.equal(input.value, 'a"b\\c\nd 🚀');

  // Optional null fields from Kotlin JsonNull (waypoints: null, dx: null, dy: null) must not break move/scroll
  const moveRes = await invokeAsync('move', { x: 480, y: 375, waypoints: null, durationMs: 0 });
  assert.equal(moveRes.ok, true, moveRes.error?.message);

  const scrollRes = await invokeAsync('scroll', { direction: 'down', amount: 2, dx: null, dy: null, durationMs: 0 });
  assert.equal(scrollRes.ok, true, scrollRes.error?.message);

  // Verify long_press defaults to 600ms hold when durationMs is omitted and abort interrupts sleep cleanly
  let abortErr = null;
  const longPressPromise = invokeAsync('long_press', { x: 480, y: 375 }).then((r) => {
    abortErr = r;
  });
  setTimeout(() => {
    sandbox.__omniPilotWvAbort();
  }, 25);
  await longPressPromise;
  assert.equal(abortErr.ok, false);
  assert.equal(abortErr.error.code, 'ERR_PAUSED_BY_USER');

  // HOME key on non-editable target scrolls to top (0, 0)
  input.focused = false;
  windowObj.document.activeElement = windowObj.document.body;
  const homeRes = await invokeAsync('key', {
    canonical: 'HOME',
    modifiers: [],
    primary: 'HOME',
    primarySpec: { key: 'Home', code: 'Home', keyCode: 36 },
    modSpecs: [],
    action: 'press',
    repeat: 1,
  });
  assert.equal(homeRes.ok, true, homeRes.error?.message);
  assert.equal(windowObj.scrollY, 0);
  assert.ok(scrolled.some((s) => s.type === 'scrollTo' && s.y === 0));
});

test('WebViewDomBridge.kt BRIDGE_SCRIPT transforms visualViewport zoom offset accurately', async () => {
  const { invokeSync, invokeAsync, button } = await loadWebViewBridgeHarness({
    innerWidth: 360,
    innerHeight: 640,
    dpr: 3,
    visualViewport: { scale: 2, width: 180, height: 320, offsetLeft: 60, offsetTop: 100 },
  });

  // Button is at layout CSS [60..260, 100..150]. With visualViewport offset (60, 100) and scaleX = 1080/180 = 6:
  // left = (60 - 60) * 6 = 0, top = (100 - 100) * 6 = 0, right = clamp((260 - 60) * 6, 0, 1080) = 1080, bottom = (150 - 100) * 6 = 300
  const tree = invokeSync('ui_tree', { includeAll: false });
  assert.equal(tree.ok, true);
  const btnNode = tree.data.elements.find((e) => e.resourceId === '#submit-btn');
  assert.ok(btnNode);
  assert.deepEqual(btnNode.bounds, { left: 0, top: 0, right: 1080, bottom: 300 });

  // Tapping (300, 150) bitmap px maps back to layout CSS (60 + 300/6, 100 + 150/6) = (110, 125) -> hits button!
  const tapRes = await invokeAsync('tap', { x: 300, y: 150, durationMs: 10 });
  assert.equal(tapRes.ok, true, tapRes.error?.message);
  assert.equal(button.clicked, true);
});
