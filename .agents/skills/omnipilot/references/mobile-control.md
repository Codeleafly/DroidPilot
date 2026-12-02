# Android Mobile Control Reference (Native OS & In-App WebView)

Use this reference when controlling an Android target (`--target android`).

## 1. Choosing Between Native OS Mode and In-App WebView Mode

Check the device's current capabilities and mode first:

```bash
omnic device-info --target android --json
```

Look at `automationMode` (`"auto"`, `"webview_only"`, `"native_only"`), `permissions.accessibility`, `permissions.imeActive`, `permissions.webview`, and `permissions.evalAllowed`:

| Goal | Recommended Android Mode | Required Permissions |
| :--- | :--- | :--- |
| Automate web pages without enabling Accessibility | `Auto` (Accessibility OFF) or `WebView Only` | Foreground Service + Notification only |
| Automate external Android apps (Settings, WhatsApp, games) | `Auto` (Accessibility ON) or `Native Only` | `AccessibilityService` (+ optional `OmniPilot Keyboard` IME) |
| Mix native app navigation with in-app browser tabs | `Auto` (Accessibility ON) + explicit `omnic browser ...` / `--method webview` | `AccessibilityService` for native; none for `browser` / `--method webview` |

## 2. In-App WebView Playbook (Zero Accessibility Required)

1. Open or inspect tabs:
   ```bash
   omnic browser tabs --target android --json
   omnic browser new-tab --url "https://example.com" --target android --json
   ```
   - `UrlPolicy` allows **only `http://` and `https://`** URLs (`file://`, `content://`, `intent://`, `javascript:`, `vbscript:`, `data:` are blocked).
   - Maximum `10` tabs (`MAX_TABS = 10`). `open-url` opens a new tab until `10` tabs are open, then loads into the active tab.
2. Capture WebView pixels + DOM coordinates:
   ```bash
   omnic screenshot --method webview --target android --json
   ```
   - Captures the WebView via software `Canvas` translated by `(-scrollX, -scrollY)` and extracts DOM + open Shadow DOM coordinates normalized via `window.visualViewport`.
   - Coordinates in `elements[].center` map 1:1 to the saved PNG pixels.
3. Interact with the page:
   ```bash
   omnic tap --x 360 --y 640 --human --target android --json
   omnic type --text "search query" --clear --submit --human --target android --json
   omnic scroll --direction down --amount 4 --human --target android --json
   omnic browser back --target android --json
   ```
4. WebView caveats to keep in mind:
   - Isolated cookie/storage session (separate from external Chrome).
   - Strict OAuth providers (such as Google Sign-In) may reject embedded WebViews; the user can toggle **Desktop UA: ON** in the app's `Browser` tab or switch to Native Chrome if needed.
   - Hardware DRM video frames appear blank in software `Canvas` screenshots.
   - `browser eval` requires the user to enable **Allow Browser Eval** in the Android app (and approve the confirmation prompt if **Confirm sensitive actions** is ON).

## 3. Native Android OS Playbook (`AccessibilityService` + Optional IME)

1. Capture current screen:
   ```bash
   omnic screenshot --target android --json
   ```
   - On Android 11+ (API 30+), `auto` uses `AccessibilityService.takeScreenshot()`. On Android 8–10 (`< API 30`), `MediaProjection` must be granted by the user (`--method projection`).
2. Launch an app by package or component:
   ```bash
   omnic launch --package com.android.settings --target android --json
   ```
   *(Disabled in `WebView Only` mode -> returns `ERR_UNSUPPORTED`.)*
3. Input text & keys reliably:
   - **With `OmniPilot Keyboard` IME active (`imeActive: true`):** Full hardware-equivalent key combos (`CTRL+W`, `CTRL+SHIFT+T`, `ALT+TAB`, `F1..F24`, `down`/`up` holds) and direct `InputConnection` typing work in Chrome, WhatsApp, Compose inputs, and games.
   - **Without IME active (`imeActive: false`):** `type` uses Accessibility `ACTION_SET_TEXT` (or clipboard paste fallback for `clear=false` / `mode=paste`); `key` supports global actions (`HOME`, `BACK`, `RECENTS`, `NOTIFICATIONS`, `QUICK_SETTINGS`, `POWER_DIALOG`, `LOCK_SCREEN`, `TAKE_SCREENSHOT`), media keys, `ENTER`, `ESCAPE`, `TAB`, `DPAD_*`, arrow keys, and `CTRL+A`/`CTRL+C`/`CTRL+V`/`CTRL+X` (`press` only).
4. Multi-touch gestures & gaming:
   - `swipe --hold-start-ms 150 --hold-end-ms 100` (or `omnic drag`) chains smooth Accessibility segments for drag-and-drop.
   - `joystick`, `multi-tap`, `pinch`, `two-finger-swipe`, `rotate`, and `gesture` (`--strokes` / `--segments` / `--smooth`) execute native multi-stroke gestures (up to 10 concurrent strokes, 20 chained segments, 60s total cap).

## 4. Storage & Audio on Android

- **Files (`github` vs `play` flavor):**
  - `github` flavor uses `MANAGE_EXTERNAL_STORAGE` (paths relative to `/sdcard/`, e.g. `Download/file.txt`).
  - `play` flavor uses Scoped Storage / SAF (paths relative to the user-granted folder tree).
- **Audio:** `omnic audio --duration 5 --source internal --target android --json` requires `MediaProjection` on Android (`AudioPlaybackCapture`); `--source mic` requires microphone permission.
