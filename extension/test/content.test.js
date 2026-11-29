import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';

const CONTENT_JS_PATH = fileURLToPath(new URL('../src/content.js', import.meta.url));

async function loadContentHarness() {
  const source = await fs.readFile(CONTENT_JS_PATH, 'utf8');
  let listener = null;
  const dispatched = [];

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
    constructor({ tagName = 'DIV', text = '', editable = false, rect = { left: 10, top: 20, right: 210, bottom: 80 }, attrs = {} } = {}) {
      this.nodeType = 1;
      this.tagName = tagName;
      this.textContent = text;
      this.value = text;
      this.selectionStart = text.length;
      this.selectionEnd = text.length;
      this.isContentEditable = editable;
      this.disabled = false;
      this.offsetParent = {};
      this.children = [];
      this.parentElement = null;
      this.attrs = { ...attrs };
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
    querySelectorAll() {
      return [];
    }
    getRootNode() {
      return document;
    }
  }

  const button = new FakeElement({
    tagName: 'BUTTON',
    text: 'Pay Now',
    rect: { left: 100, top: 200, right: 260, bottom: 260 },
    attrs: { id: 'pay-btn', role: 'button' },
  });
  const editableDiv = new FakeElement({
    tagName: 'DIV',
    text: '',
    editable: true,
    rect: { left: 50, top: 300, right: 400, bottom: 350 },
    attrs: { contenteditable: '' },
  });
  const body = new FakeElement({
    tagName: 'BODY',
    rect: { left: 0, top: 0, right: 1280, bottom: 720 },
  });
  body.children = [button, editableDiv];
  button.parentElement = body;
  editableDiv.parentElement = body;

  const document = {
    title: 'Checkout Test',
    documentElement: { clientWidth: 1280, clientHeight: 720, scrollWidth: 1280, scrollHeight: 2000 },
    body,
    scrollingElement: body,
    activeElement: body,
    elementFromPoint(x, y) {
      if (x >= 100 && x <= 260 && y >= 200 && y <= 260) return button;
      if (x >= 50 && x <= 400 && y >= 300 && y <= 350) return editableDiv;
      return body;
    },
    querySelectorAll(sel) {
      if (sel.includes('[contenteditable]')) return [button, editableDiv];
      return [body, button, editableDiv];
    },
    createTreeWalker() {
      const list = [body, button, editableDiv];
      let idx = 0;
      return {
        nextNode() {
          return idx < list.length ? list[idx++] : null;
        },
      };
    },
    getSelection: () => null,
  };

  const windowObj = {
    innerWidth: 1280,
    innerHeight: 720,
    scrollX: 0,
    scrollY: 0,
    devicePixelRatio: 2,
    location: { origin: 'https://shop.example', hostname: 'shop.example', href: 'https://shop.example/checkout' },
    screen: { orientation: { angle: 0 } },
    getComputedStyle: () => ({ display: 'block', visibility: 'visible', opacity: '1', pointerEvents: 'auto', cursor: 'pointer', overflowX: 'visible', overflowY: 'auto' }),
    scrollBy: () => {},
    scrollTo: () => {},
    getSelection: () => null,
  };

  const sandbox = {
    globalThis: null,
    window: windowObj,
    document,
    Node: { ELEMENT_NODE: 1 },
    NodeFilter: { SHOW_ELEMENT: 1 },
    Event: FakeEvent,
    MouseEvent: FakeEvent,
    PointerEvent: FakeEvent,
    WheelEvent: FakeEvent,
    KeyboardEvent: FakeEvent,
    InputEvent: FakeEvent,
    HTMLTextAreaElement: function HTMLTextAreaElement() {},
    HTMLSelectElement: function HTMLSelectElement() {},
    HTMLInputElement: function HTMLInputElement() {},
    chrome: {
      runtime: {
        onMessage: {
          addListener(fn) {
            listener = fn;
          },
        },
      },
    },
    Math,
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
  vm.runInNewContext(source, sandbox, { filename: 'content.js' });

  const invoke = (msg) =>
    new Promise((resolve) => {
      listener(msg, {}, resolve);
    });

  return { invoke, button, editableDiv, dispatched };
}

test('content.js extracts interactive ui_tree, validates bad payloads, and types into contenteditable=""', async () => {
  const { invoke, button, editableDiv, dispatched } = await loadContentHarness();

  const tree = await invoke({ type: 'omnipilot_cmd', command: 'ui_tree', params: { includeAll: false } });
  assert.equal(tree.ok, true);
  assert.equal(tree.data.screen.width, 1280);
  assert.equal(tree.data.screen.devicePixelRatio, 2);
  assert.ok(tree.data.elements.some((el) => el.text === 'Pay Now' && el.center.x === 180));

  // Invalid numeric coordinates rejected cleanly
  const badTap = await invoke({ type: 'omnipilot_cmd', command: 'tap', params: { x: 'oops', y: 10 } });
  assert.equal(badTap.ok, false);
  assert.equal(badTap.error.code, 'ERR_INVALID_PAYLOAD');

  const badType = await invoke({ type: 'omnipilot_cmd', command: 'type', params: { text: 123 } });
  assert.equal(badType.ok, false);
  assert.equal(badType.error.code, 'ERR_INVALID_PAYLOAD');

  // Tap button + check click & Tab moves to [contenteditable=""] + type works
  const tapRes = await invoke({ type: 'omnipilot_cmd', command: 'tap', params: { x: 180, y: 230, durationMs: 10 } });
  assert.equal(tapRes.ok, true, tapRes.error?.message);
  assert.equal(button.clicked, true);

  await invoke({
    type: 'omnipilot_cmd',
    command: 'key',
    params: { canonical: 'TAB', modifiers: [], primary: 'TAB', primarySpec: { key: 'Tab', code: 'Tab', keyCode: 9 }, modSpecs: [], action: 'press', repeat: 1 },
  });
  assert.equal(editableDiv.focused, true);

  const typed = await invoke({ type: 'omnipilot_cmd', command: 'type', params: { text: 'ok', mode: 'paste' } });
  assert.equal(typed.ok, true, typed.error?.message);
  assert.equal(editableDiv.textContent, 'ok');
  assert.ok(dispatched.length > 0);
});
