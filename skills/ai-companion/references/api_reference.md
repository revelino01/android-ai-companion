# AI Companion API Reference

Base URL: `http://127.0.0.1:18790` (or `http://localhost:18790`)

---

## 1. System & Health

### `GET /` or `GET /health`
Returns runtime status, active ports (HTTP + parallel binary servers), and subsystems.
- **Response**:
  ```json
  {
    "success": true,
    "data": {
      "status": "running",
      "port": 18790,
      "framePort": 18791,
      "inputPort": 18792,
      "accessibility": true,
      "notificationListener": true,
      "captureGranted": true,
      "captureWarm": false,
      "parse": true,
      "appLimits": "off",
      "uptime": 42
    }
  }
  ```

`appLimits` is the App access mode set in the app: `off`, `block` or `allow` (see below).

### App access limits (set on the phone)
There is no token. Instead, the person sets limits on Claw Companion's **App access** screen, and every port obeys them at once:
- **Apps**: no limits (default), block the ticked apps, or only allow the ticked apps. While an app is off limits, routes that see it answer `403` with a message naming the app: `/ui`, `/ui/find`, `/screenshot` and `/parse`. In `/batch`, each step on that app stops the batch with `"status": 403` (`press` with `back`, `home` or `recents` still works), and the closing look is refused with `afterError`. `/intent` and the `launch` step answer `403` when the app they would open is off limits. The frame port answers status `4` (BLOCKED) with no pixels, and the input port answers status `4` for touches and non-escape keys.
- While app limits are on, Claw Companion's own screens are always off limits, so the API can't change these settings.
- **Phone data**: switches for read SMS, send SMS, contacts, call log, notifications, clipboard and settings changes (`POST`/`DELETE /settings/...`). All on by default; a route that is switched off answers `403`.
- `back`, `home` and `recents` always work, so you can leave a blocked app. On a 403, go home or open an allowed app; don't retry.

### `GET /device`
Returns hardware metrics, resolution, and SDK level.
- **Response**:
  ```json
  {
    "success": true,
    "data": {
      "brand": "iQOO",
      "model": "I2401",
      "device": "I2401",
      "sdk": 36,
      "release": "16",
      "widthPixels": 1440,
      "heightPixels": 3168,
      "densityDpi": 600,
      "packageName": "ai.openclaw.companion"
    }
  }
  ```

### `POST /stop`
Remotely shuts down the HTTP server and releases WakeLock.
- **Response**: `{"success": true}`

---

## 2. UI Inspection & Finding

### `GET /ui`
Dumps the current screen accessibility hierarchy tree.
- **Query Parameters**:
  - `filter` (**required**, no default): `all` or `interactive`. Missing or any other value returns `400` with an error naming both choices.
    - `all`: the full tree, including display-only nodes (text, images, health bars, progress bars).
    - `interactive`: only nodes that are `clickable`, `longClickable`, `editable`, `scrollable`, checkable (have `checked`) or `adjustable` (sliders). The window root is always kept, and each kept node's `children` are the nearest interactive nodes inside it. An interactive node with no `text` and no `contentDescription` of its own gets `label`: the text of the display-only nodes inside it (up to 200 characters).
  - `depth` (int, default `50`): Maximum traversal depth.
  - `prune` (bool, default `false`): With `filter=all`, if `true`, strips empty structural container nodes without text/actions to drastically reduce payload size. Ignored with `filter=interactive`.
- **Error** (no or bad `filter`): `400` `{"success": false, "error": "Missing or invalid \"filter\". Choose one: filter=all (...) or filter=interactive (...)."}`
- **Response**: `data` is the root node, with `treeId` added to it (`u1`, `u2`, ...). `treeId` names this read; every node has an `id`, its number in this read. Use both with the `ui_click` and `ui_set` steps of `POST /batch`. Only the latest read is kept, so ids from an older `treeId` are refused.
- **App on screen**: `data.app` names the foreground app: `{"package": "com.whatsapp", "label": "WhatsApp", "windowTitle": "...", "keyboardOpen": true}`. `label` and `windowTitle` are `null` when Android does not give them.
- **Node Structure**:
  ```json
  {
    "id": 12,
    "className": "TextView",
    "text": "Send",
    "contentDescription": "",
    "viewId": "com.example.app:id/send_button",
    "bounds": "934,443,1290,593",
    "clickable": true,
    "scrollable": false,
    "enabled": true,
    "children": []
  }
  ```
  Only written when true: `selected`, `longClickable`, `editable`, `adjustable`. `checked` is present only on checkable nodes. `label` appears only with `filter=interactive`.
- **What the user can see**:
  - `bounds` is clipped to the screen. A node with nothing on screen keeps its own bounds (corners in order), so you can tell which way to scroll to it.
  - `"visibleToUser": false` (written only when false): the node is hidden, or none of it is on screen. Don't tap it. `filter=interactive` leaves these nodes out, with everything under them, and never uses their text in a `label`.
  - `"coveredBy": 31`: the middle of this interactive node sits under node 31, a clickable node drawn later (a floating search bar, a bottom sheet, a FAB). A tap at its center would hit node 31. Scroll it clear first, or click it by node (`ui_click` with its id). This is a best guess from tree order.
- **Bounds Format**: `"left,top,right,bottom"`.
  - Center X: `(left + right) / 2`
  - Center Y: `(top + bottom) / 2`

### `POST /ui/find`
Search for visible nodes by identifier or text.
- **Request Body**:
  ```json
  { "viewId": "com.example.app:id/send_btn" }
  // or
  { "text": "Submit" }
  ```

---

## 3. Actions: `POST /batch`

Every action on the screen goes through `POST /batch`, even a single tap. A batch is one action or a short sequence of up to 8, and every answer ends with a look at the screen it left, so you never need a second request to see what happened.

The old single action routes are gone (the binary input port in section 6 still takes single raw touches for streaming clients): `/tap`, `/swipe`, `/longpress`, `/scroll`, `/press`, `/type`, `/ui/click`, `/ui/set` and `/parse/tap` answer `410` with the `/batch` step to use instead. Reads (`/ui`, `/ui/find`, `/screenshot`, `/parse`, `/device`, `/health`) and the other routes (`/intent`, `/sms/send`, `/clipboard`, `/settings/...`, `/notifications/...`) are unchanged.

- **Request Body**:
  ```json
  {
    "steps": [
      { "ui_click": { "text": "Search" } },
      { "type": "weather jakarta" },
      { "press": "enter" }
    ],
    "after": "ui"
  }
  ```
  A single action is a one-step batch: `{"steps":[{"tap":{"x":540,"y":1200}}]}`.

### Steps
One key each, at most 8 per batch:

| Step | What it does |
| :--- | :--- |
| `{"tap":{"x":540,"y":1200}}` | Tap device pixels. |
| `{"tap":{"parseId":"p41","id":7}}` | Tap the center of element 7 of your latest `GET /parse`. |
| `{"tap":{"id":7}}` | Tap element 7 of this batch's latest `{"parse":true}` step. |
| `{"longpress":{"x":540,"y":1200,"duration":800}}` | Press and hold. `duration` is optional (ms, default 600, at most 10000). |
| `{"swipe":{"x1":540,"y1":1800,"x2":540,"y2":600,"duration":300}}` | Drag from `(x1, y1)` to `(x2, y2)`. `duration` optional (default 300). |
| `{"scroll":"down"}` or `{"scroll":{"direction":"down","viewId":"..."}}` | Scroll the screen, or a container by `viewId`. The direction names where the content you want lies: `down` brings what is below into view (the finger moves up). Without a `viewId` it swipes over the middle third of the screen. |
| `{"type":"hello"}` | Set the text of the focused field. Fails with a reason when no field has focus (there is no clipboard fallback). |
| `{"type":{"text":"hello","viewId":"com.app:id/input"}}` | Set the text of the field with that `viewId`. |
| `{"type":{"text":" more","mode":"insert"}}` | Type at the cursor of the focused field and keep its text (Android 13+). Leave out `viewId`. |
| `{"press":"back"}` or `{"press":{"key":"backspace","repeat":3}}` | A key, see Keys below. `repeat` presses it several times: up to 200 for editing keys, 10 for other keys (each waits for the screen to settle). |
| `{"ui_click":{"text":"Send"}}` or `{"ui_click":{"viewId":"..."}}` | Click like a person would: a match the user can see over a hidden one, an exact text match over a partial one, then that match's nearest clickable ancestor, so a label inside a row clicks the row. A visible match with nothing clickable above it is tapped at its center. |
| `{"ui_click":{"treeId":"u7","id":4}}` | Click node 4 of your latest `GET /ui` read (its nearest clickable ancestor, or a tap at its center). |
| `{"ui_click":{"id":4}}` | Click node 4 of this batch's latest `{"ui":true}` step. |
| `{"ui_set":{"treeId":"u7","id":4,"text":"hello"}}` | Set an editable node's text with `ACTION_SET_TEXT`: no tap, no keyboard. Replaces the whole text; `""` clears it. Leave out `treeId` after a `{"ui":true}` step. |
| `{"launch":"com.android.settings"}` | Open an app by package, or a deep link when the text has a `:` (`{"launch":"https://example.com"}`). |
| `{"launch":{"package":"..","uri":"..","action":"..","className":"..","extras":{"k":"v"}}}` | Start an activity, the same fields as `POST /intent`. |
| `{"wait":500}` | Pause, 0 to 5000 ms. |
| `{"ui":true}` or `{"ui":"all"}` | Read the UI tree again, mid-batch. Its `treeId` and the tree are in that step's result, and later `ui_click` / `ui_set` steps can use its ids without a `treeId`. |
| `{"parse":true}` | Parse the screen again (`-parse` APK). Later `tap` steps can use its ids without a `parseId`. |

### Options next to `steps`
- `after` (default `"ui"`): the look at the screen after the last step. Runs even when a step failed, so you see where the batch stopped.
  - `"ui"`: the UI tree, the same as `GET /ui` (`data.ui`, with its `treeId`). Works on every APK.
  - `"parse"`: a fresh parse, the same as `GET /parse` (`data.parse`). `-parse` APK only; on the standard APK the batch is refused with `501`.
  - `"screenshot"`: a half-size JPEG as base64 (`data.screenshot`: `format`, `width`, `height`, `screenWidth`, `screenHeight`, `base64`). Device pixels are image pixels times `screenWidth / width`.
  - `"none"`: no look (the phone still waits for the screen to settle). Use it only when your next call reads the screen anyway.
- `filter` (`"interactive"` default, or `"all"`): which tree `after:"ui"` and `{"ui":true}` return, as in `GET /ui`.
- `settle` (default `true`): after each action the phone waits for the screen to stop changing before the next step and before the closing look. It waits until Android has reported no window or content change for 150 ms. If the screen doesn't react at all it waits 300 ms. After a `launch` it first waits for the opened app's window, up to 3000 ms, because an app's first start can take seconds. Otherwise it never waits longer than 1000 ms, because video, spinners and animations never go quiet. `false` turns this off; a number sets the longest wait in ms (0 to 5000). A `wait` step counts as settling, and a step that failed is not waited for. Each action's result says how long it waited (`settledMs`), and `"stillChanging": true` when the screen was still changing at the limit.

### IDs
Element and node IDs describe one screen. Steps that may change the screen are `tap`, `longpress`, `swipe`, `scroll`, `press`, `ui_click` and `launch`; `type`, `ui_set` and `wait` keep IDs valid.
- Your own `parseId` or `treeId` is allowed only before the batch's first step that may change the screen.
- After such a step, an id needs a `{"parse":true}` or `{"ui":true}` step before it, and then leaves out `parseId` / `treeId`.
- The whole request is checked before anything runs, so a batch that breaks these rules runs nothing.

### Keys
`back`, `home`, `recents`, `notifications`, `quick_settings`, `power`, `enter`. `enter` presses the keyboard's action key (Enter, Send, Search) in the focused field (Android 11+).

Editing keys (Android 13+, into the focused text field): `backspace`, `delete` (forward), `left`, `right`, `up`, `down`, `tab`, `move_home`, `move_end`, `escape`, `space`, `select_all`, `cut`, `copy`, `paste`. Aliases such as `ctrl+a`, `del` and `arrow_left` work too. They are real key events, so apps that react to keys see them as typing.

### Response
HTTP 200 once the batch ran, even if a step failed.
```json
{
  "success": true,
  "data": {
    "completed": 3,
    "total": 3,
    "steps": [
      { "step": 0, "op": "ui_click", "text": "Search", "method": "node", "matches": 1, "ok": true, "settledMs": 180 },
      { "step": 1, "op": "type", "text": "weather jakarta", "ok": true, "settledMs": 120 },
      { "step": 2, "op": "press", "key": "enter", "ok": true, "settledMs": 640 }
    ],
    "after": "ui",
    "ui": { "treeId": "u12", "app": { "package": "com.google.android.googlequicksearchbox" }, "className": "...", "children": [] }
  }
}
```
- The batch stops at the first failed step: `success` is `false`, `error` names the step, `data.failedStep` is its index and that step has `"ok": false` with an `error` saying why (no field has focus, nothing matched, the app refused, the gesture was cancelled...). A stale `parseId` or `treeId`, or a node that left the screen, gives that step `"status": 409`: read the screen again.
- `ui_click` results carry `method` (`node` or `tap`), `matched` and `clicked` (or `tapped`); `ui_set` results carry the `text` read back (`null` for password fields).
- When the closing look fails, `data.ui` / `data.parse` / `data.screenshot` is `null` and `data.afterError` says why.
- **Errors** (nothing ran): `400` for a malformed batch, more than 8 steps, an unknown step or an id that breaks the rules above (the message says which step and why); `501` for a `parse` step or `after:"parse"` on the standard APK; `503` when the Accessibility Service is off.

---

## 4. App Intents & Screenshots

### `POST /intent`
Launches an application by package name, opens a deep-link URI, or starts an activity intent.
- **Request Body**:
  ```json
  { "package": "com.whatsapp" }
  // or
  { "action": "android.intent.action.VIEW", "uri": "https://google.com" }
  // or URI targeted at a specific package
  { "package": "com.instagram.android", "action": "android.intent.action.VIEW", "uri": "https://instagram.com/zulk.a" }
  ```

### `GET /screenshot`
Captures screen pixels from the warm `MediaProjection` pipeline (GPU-side downscaling, automatic idle pause after 10 s via `VirtualDisplay.setSurface(null)`).
- **Query Parameters**:
  - `format`: `"jpeg"` (default), `"png"`, `"webp"`, or `"raw"` (`application/octet-stream` `RGBA_8888`)
  - `quality`: `10` to `100` (default `80`; ignored for `png` and `raw`)
  - `width` / `height` (int, optional): Target capture dimensions (set one to preserve aspect ratio; clamped to native max dimension)
  - `scale` (float `0.1`–`1.0`, optional): Uniform downscale factor when `width` and `height` are omitted
  - `region` (`left,top,right,bottom` in screen pixels, optional): crop to that part of the screen, at full detail. It is clipped to the screen. With a region, `width`, `height` and `scale` size the crop. Not with `format=raw`. A bad region answers `400` saying why.
- **Response**: Binary image bytes with appropriate `Content-Type`. When `format=raw`, includes headers `X-Frame-Width`, `X-Frame-Height`, `X-Frame-Stride`, `X-Frame-Seq`, `X-Native-Width`, `X-Native-Height`.
- **Mapping headers** (`jpeg`, `png`, `webp`): `X-Screen-Width`, `X-Screen-Height`, `X-Region` (the area shown, the whole screen without `region`), `X-Image-Width`, `X-Image-Height`, `X-Scale-X`, `X-Scale-Y`. A point `(ix, iy)` in the image is the screen point `x = regionLeft + ix * X-Scale-X`, `y = regionTop + iy * X-Scale-Y`, which is what a `tap` step takes.

### `GET /screenshot/grant`
Launches the companion app on-screen to trigger the Android MediaProjection consent prompt if screen capture permission is inactive.

### `POST /screenshot/release`
Immediately pauses screen mirroring (`VirtualDisplay.setSurface(null)`) and frees cached frame buffers while keeping the `MediaProjection` session alive for Android 14+ resume.

### `GET /parse`
Detects elements from screen pixels, on the device: the OmniParser V2 icon detector plus ML Kit Latin OCR. No icon captions. Uses screen capture, falling back to the Accessibility Service screenshot. Takes seconds; allow a long timeout.
- **Response**:
  ```json
  {
    "success": true,
    "data": {
      "app": { "package": "com.google.android.apps.nexuslauncher", "label": "Pixel Launcher", "windowTitle": null, "keyboardOpen": false },
      "parseId": "p41",
      "width": 1080,
      "height": 2400,
      "elapsedMs": 2100,
      "elements": [
        { "id": 0, "type": "text", "text": "Fri, Dec 11", "bounds": "128,233,337,285", "center": [232, 259] },
        { "id": 1, "type": "icon", "text": "Gmail", "bounds": "321,1442,498,1691", "center": [409, 1566] }
      ]
    }
  }
  ```
  - `parseId` names this parse. The phone keeps only the latest parse, so a `/batch` step `{"tap":{"parseId":"p41","id":7}}` can tap an element by `id`. Each id is good until something acts on the screen: parse again after every action, or end the batch with `"after":"parse"`.
  - `bounds` / `center` are device pixels, ready for a `tap` step.
  - `type` is `text` (OCR line) or `icon` (detected control). `text` is the OCR content inside it, or empty.
- **Query Parameters**:
  - `format` (`json` | `lines`, default `json`): `lines` returns compact `text/plain`, one element per line. The first line is the parseId, screen size and parse time (the foreground app's package is in the `X-App-Package` header):
    ```
    p41 1080x2400 2100ms
    0 text "Fri, Dec 11" @232,259
    1 icon "Gmail" @409,1566
    7 icon "" @1148,238
    ```
    Each line is `id type "text" @centerX,centerY`. Quotes, backslashes and line breaks inside `text` are escaped with `\`.
- **Errors**: `501` on the standard APK (only the `-parse` APK has this endpoint; `/health` reports `"parse": true|false`), `503` when no capture method is available, `400` for an unknown `format`.

---

## 5. Device Utilities

### `GET /notifications`
Returns recent active system notifications.
- **Response Data**: Array of notification objects (`key`, `package`, `title`, `text`, `postTime`, `isClearable`).

### `POST /notifications/dismiss`
Dismisses a notification.
- **Request Body**: `{"key": "0|package|id|null|uid"}`

### `POST /notifications/dismiss/all`
Clears all non-ongoing notifications.

### `GET /clipboard` & `POST /clipboard`
- **GET**: Returns `{"data": {"text": "..."}}`
- **POST**: Sets device clipboard: `{"text": "copied text"}`

### `GET /sms` & `POST /sms/send`
- **GET**: `?limit=25`
- **POST**: `{"phone": "+1234567890", "message": "Text"}`

### `GET /contacts`
- `?q=name&limit=50`

### `GET /calls`
- `?limit=25`

### `GET /packages`
- `?q=query&offset=0&limit=100&launchable=true`
  - `q` (optional): part of a package or app name, ignoring case.
  - `offset` (default `0`) and `limit` (default `100`, at most `500`): one page of the list, sorted by app name.
  - `launchable` (default `false`): `true` keeps only apps with a home-screen icon, leaving out system parts.
- **Response**: `data` is `{"total": 212, "offset": 0, "limit": 100, "nextOffset": 100, "packages": [{"package": "com.whatsapp", "name": "WhatsApp", "launchable": true}, ...]}`. `total` counts every match, and `nextOffset` is `null` on the last page.

### `GET` / `POST` / `DELETE /settings/{system|secure|global}`
Read, write, or clear Android settings entries (`system` requires **Modify system settings** / `WRITE_SETTINGS`; `secure` and `global` require `WRITE_SECURE_SETTINGS` granted via ADB).
- **GET**: `?key=name` (single entry) or `?prefix=foo` (list entries)
- **POST**: `{"key": "name", "value": "val", "type": "string|int|float"}` (`type` defaults to `"string"`)
- **DELETE**: JSON body `{"key": "name"}` or query `?key=name`

---

## 6. Low-Latency Parallel Binary TCP Servers

For high-FPS loops (e.g., from Termux), the companion runs two separate loopback binary TCP servers (`TCP_NODELAY`, big-endian / Python `struct` `!`) so frame transfers never head-of-line block input commands. See `scripts/fast_client.py` for a zero-dependency Python client and benchmark (`python fast_client.py bench --width 540 --seconds 5`).

### Frame Stream Server (`127.0.0.1:18791`)
Every response begins with a fixed **36-byte** header (`!BBHHHHHIIQQ`):
`status:u8, format:u8, width:u16, height:u16, nativeWidth:u16, nativeHeight:u16, flags:u16, rowStride:u32, payloadLen:u32, seq:u64, timestampNs:u64`
followed by `payloadLen` raw `RGBA_8888` bytes (`0` when `status != 0`).
- `status`: `0` = OK, `1` = UNCHANGED, `2` = NOT_GRANTED, `3` = ERROR, `4` = BLOCKED (the app on screen is off limits in App access; while pushing, this repeats every 500 ms until an allowed app is on screen)
- `flags`: bit 0 = `granted`, bit 1 = `warm`

| Opcode | Name | Request Payload |
| :--- | :--- | :--- |
| `0x01` | `GET_FRAME` | `afterSeq:u64, waitMs:u16` |
| `0x02` | `GET_ROI` | `afterSeq:u64, waitMs:u16, x:u16, y:u16, w:u16, h:u16` |
| `0x03` | `CONFIGURE` | `width:u16, height:u16, idleTimeoutMs:u32` (`0xFFFFFFFF` = unchanged, `0` = no auto-pause) |
| `0x04` | `START_PUSH` | `maxFps:u16` (`0` = uncapped; streams until `STOP_PUSH` or close) |
| `0x05` | `RELEASE` | *(none)* — pauses `VirtualDisplay` immediately |
| `0x06` | `INFO` | *(none)* — returns dimensions, flags, and latest `seq` |
| `0x07` | `STOP_PUSH` | *(none)* — exits push loop |

### Input Control Server (`127.0.0.1:18792`)
The one place single actions remain, on purpose: raw touches and keys for streaming clients such as `fast_client.py`, which watch the frame stream. No settling and no look at the screen. Agents should act through `POST /batch` instead.

Commands take `flags:u8` (`0x01` = `FLAG_ASYNC`, `0x02` = `FLAG_NO_ACK`). Unless `FLAG_NO_ACK` is set, responds with 2 bytes `[opcode:u8, status:u8]` (`0` = OK, `1` = FAILED, `2` = NO_ACCESSIBILITY, `3` = BAD_CMD, `4` = BLOCKED: the app on screen is off limits in App access; back, home and recents keys still work).

| Opcode | Name | Request Payload |
| :--- | :--- | :--- |
| `0x01` | `TAP` | `flags:u8, x:u16, y:u16, durMs:u16` |
| `0x02` | `SWIPE` | `flags:u8, x1:u16, y1:u16, x2:u16, y2:u16, durMs:u16` |
| `0x03` | `LONG_PRESS` | `flags:u8, x:u16, y:u16, durMs:u16` |
| `0x04` | `MULTI_TAP` | `flags:u8, durMs:u16, count:u8, (x:u16, y:u16) * count` |
| `0x05` | `TOUCH_DOWN` | `flags:u8, x:u16, y:u16, durMs:u16` |
| `0x06` | `TOUCH_MOVE` | `flags:u8, x:u16, y:u16, durMs:u16` |
| `0x07` | `TOUCH_UP` | `flags:u8, x:u16, y:u16, durMs:u16` |
| `0x08` | `KEY` | `flags:u8, keyCode:u8` (`1=back, 2=home, 3=recents, 4=notifications, 5=quick_settings, 6=power`) |
| `0x09` | `PING` | *(none)* — returns `[0x09, 0x00]` |
