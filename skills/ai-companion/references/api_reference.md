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
- **Apps**: no limits (default), block the ticked apps, or only allow the ticked apps. While an app is off limits, routes that see or control it answer `403` with a message naming the app: `/ui`, `/ui/find`, `/ui/click`, `/ui/set`, `/tap`, `/swipe`, `/longpress`, `/scroll`, `/type`, `/screenshot`, `/parse`, `/parse/tap`, `/press` (except `back`, `home`, `recents`), and each `/batch` step (that step gets `"status": 403`). `/intent` answers `403` when the app it would open is off limits. The frame port answers status `4` (BLOCKED) with no pixels, and the input port answers status `4` for touches and non-escape keys.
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
- **Response**: `data` is the root node, with `treeId` added to it (`u1`, `u2`, ...). `treeId` names this read; every node has an `id`, its number in this read. Use both with `POST /ui/set`. Only the latest read is kept, so ids from an older `treeId` are refused.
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
  - `"coveredBy": 31`: the middle of this interactive node sits under node 31, a clickable node drawn later (a floating search bar, a bottom sheet, a FAB). A tap at its center would hit node 31. Scroll it clear first, or click it by node. This is a best guess from tree order.
- **Bounds Format**: `"left,top,right,bottom"`.
  - Center X: `(left + right) / 2`
  - Center Y: `(top + bottom) / 2`

### `POST /ui/set`
Sets an editable node's text directly with the accessibility `ACTION_SET_TEXT` action: no tap, no keyboard. Replaces the whole text; `""` clears it. Does not press Send or Enter.
- **Request Body**:
  ```json
  { "treeId": "u8", "id": 12, "text": "hello" }
  ```
- **Response**: `{"success": true, "data": {"treeId": "u8", "id": 12, "text": "hello", "password": false}}`. `text` is read back from the field after the change (`null` for password fields).
- **Errors**:
  - `400`: missing `treeId`, `id` or `text`; no node with that id in the tree; or the node is not editable (fields show `"editable": true`; custom views that accept set-text also work).
  - `409`: `treeId` is not the latest read (or no read yet), or the node has left the screen. Call `GET /ui` again.
  - `500`: the app refused the text. Tap the field and use `/type` instead.
  - `503`: Accessibility Service off.

### `POST /ui/find`
Search for visible nodes by identifier or text.
- **Request Body**:
  ```json
  { "viewId": "com.example.app:id/send_btn" }
  // or
  { "text": "Submit" }
  ```

### `POST /ui/click`
Clicks a node by `viewId` or `text` (or taps screen coordinates).
- **Request Body**:
  ```json
  { "viewId": "com.example.app:id/send_btn" }
  // or
  { "text": "Send" }
  // or
  { "x": 540, "y": 1200 }
  ```
- By `text` or `viewId` it clicks like a person would. It picks a match the user can see over a hidden one, an exact text match over a partial one, and then clicks that match's nearest clickable ancestor, so a label inside a row clicks the row. A visible match with nothing clickable above it is tapped at its center.
- **Response**: `data` says what happened: `"method"` (`node` or `tap`), `"matches"` (how many nodes matched), `"matched"` (the node whose text matched) and `"clicked"` (the node that got the click), each with `text`, `className`, `viewId` and `bounds`. A tap gives `"tapped": [x, y]` in place of `"clicked"`.
- **Failure**: `success: false` with an `error` that says why, for example `Nothing on screen matches "Send".`, `2 nodes match "Send", but none is on screen. Scroll to it first.` or `The app refused a click on that Button (it is disabled).`

---

## 3. Gestures & Input

When a gesture, key or typing action does not happen, the answer is still HTTP 200 with `success: false`, and `error` says why: for example the coordinates are negative, Android refused the gesture, the gesture was cancelled by another touch, no text field has focus, or Android refused the key. `/batch` steps carry the same reasons.

### `POST /tap`
Simulates a touch tap at screen coordinates.
- **Request Body**:
  ```json
  { "x": 540, "y": 1200, "duration": 50, "async": false }
  ```
  - `duration` (int ms, optional, default `50`): Touch hold duration (clamped to `1..60000`).
  - `async` (bool, optional, default `false`): If `true`, dispatches fire-and-forget without waiting for gesture completion.

### `POST /swipe`
Simulates a finger drag from `(x1, y1)` to `(x2, y2)`.
- **Request Body**:
  ```json
  {
    "x1": 540,
    "y1": 1800,
    "x2": 540,
    "y2": 600,
    "duration": 300,
    "async": false
  }
  ```

### `POST /longpress`
Long press at coordinates.
- **Request Body**:
  ```json
  { "x": 540, "y": 1200, "duration": 500, "async": false }
  ```

### `POST /scroll`
Scrolls the active window or container. `direction` names where the content you want to see lies, with or without a `viewId`: `down` brings what is below into view (the finger moves up the screen), `right` brings what is to the right into view. Without a `viewId` it swipes over the middle third of the screen. The response says `"method": "node"` or `"swipe"`. An unknown direction answers 400.
- **Request Body**:
  ```json
  {
    "direction": "up|down|left|right",
    "viewId": "optional:container_id"
  }
  ```

### `POST /press`
Presses hardware or standard navigation actions.
- **Request Body**:
  ```json
  { "key": "back" }
  ```
- **Allowed Keys**:
  `"back"`, `"home"`, `"recents"`, `"notifications"`, `"quick_settings"`, `"power"`, `"enter"`
  - `enter` presses the keyboard's action key (Enter, Send, Search) in the focused text field. Android 11+; returns `success: false` with a reason when no field has focus or the field has no action key.
- **Editing keys** (Android 13+, into the focused text field): `"backspace"`, `"delete"` (forward), `"left"`, `"right"`, `"up"`, `"down"`, `"tab"`, `"move_home"`, `"move_end"`, `"escape"`, `"space"`, `"select_all"`, `"cut"`, `"copy"`, `"paste"`. Aliases such as `"ctrl+a"`, `"del"` and `"arrow_left"` work too. Add `"repeat": 5` to press one several times (at most 200). They are real key events, so apps that react to keys (chat boxes, search fields, autocomplete) see them as typing. On older Android, or with no focused field, the answer is `success: false` with a reason.
  ```json
  { "key": "backspace", "repeat": 3 }
  ```

### `POST /type`
Enters text into an active input field or specific viewId.
- **Request Body**:
  ```json
  {
    "text": "Hello world",
    "viewId": "com.example:id/input" // optional
  }
  ```
- `"mode": "insert"` (Android 13+) types at the cursor of the focused field and keeps the text that is there; leave out `viewId`. The default, `"replace"`, sets the whole text.
- **Response**: `data.method` is `node` (by `viewId`), `focused` (into the focused field) or `clipboard`. With no focused field the text is copied to the clipboard instead, and `data.note` says so; nothing was typed on screen.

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
- **Mapping headers** (`jpeg`, `png`, `webp`): `X-Screen-Width`, `X-Screen-Height`, `X-Region` (the area shown, the whole screen without `region`), `X-Image-Width`, `X-Image-Height`, `X-Scale-X`, `X-Scale-Y`. A point `(ix, iy)` in the image is the screen point `x = regionLeft + ix * X-Scale-X`, `y = regionTop + iy * X-Scale-Y`, which is what `/tap` takes.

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
  - `parseId` names this parse. The phone keeps only the latest parse, so `POST /parse/tap` can tap an element by `id`.
  - `bounds` / `center` are device pixels, ready for `/tap`.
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

### `POST /parse/tap`
Taps the center of one element from the latest parse, by its `id`, so the client never copies coordinates.
- **Request Body**: `{"parseId": "p41", "id": 7}`
- **Response**:
  ```json
  { "success": true, "data": { "parseId": "p41", "id": 7, "type": "icon", "text": "", "x": 1148, "y": 238 } }
  ```
- **Errors**:
  - `409` when `parseId` is not the latest parse ("Screen changed, parse again"), or nothing has been parsed yet. Call `GET /parse` again and use the new ids.
  - `409` also when anything has tapped, swiped, pressed a key, typed, clicked a node or opened an app since that parse was taken, including a `/parse/tap` on it. A parse describes one screen, so each id is good for one action: parse again after every action.
  - `400` when the body is missing `parseId` or `id`, or `id` is not in that parse.
  - `501` on the standard APK, `503` when the Accessibility Service is off.
- The phone does not watch the screen between calls. After a tap that changes the screen, parse again before the next `/parse/tap`; the old ids may point at the wrong place even though the `parseId` is still the latest.

### `POST /batch`
Runs a short, fixed sequence of steps in one call. For sequences that need no look at the screen in between (type then Enter, back twice). When the next step depends on what the screen shows, use `/parse` and `/parse/tap` one step at a time instead.
- **Request Body**:
  ```json
  {
    "steps": [
      { "tap": { "parseId": "p41", "id": 7 } },
      { "type": "hi" },
      { "press": "enter" },
      { "wait": 500 },
      { "parse": true }
    ],
    "parse": true
  }
  ```
- **Steps** (one key each, at most 8):
  - `{"tap":{"x":540,"y":1200}}`: tap device pixels.
  - `{"tap":{"parseId":"p41","id":7}}`: tap an element of your latest parse. Allowed only before the batch's first tap or key press.
  - `{"tap":{"id":7}}`: tap an element of the batch's latest `{"parse":true}` step. Allowed only when no tap or key press came after that parse step.
  - `{"type":"hi"}`: type into the focused text field. Fails when no field has focus.
  - `{"press":"back"}`: any `/press` key.
  - `{"wait":500}`: pause, 0 to 5000 ms.
  - `{"parse":true}`: parse the screen again (`-parse` APK). It becomes the latest parse, so earlier parseIds go stale.
- `parse` (optional, default `true`): end with a fresh parse. Ignored on the standard APK.
- Steps run in order, and each gesture finishes before the next starts. The phone waits 300 ms before a parse that follows a tap, key press or typing, unless a `wait` step came in between.
- **Response**: HTTP 200 once the batch ran, even if a step failed.
  ```json
  {
    "success": true,
    "data": {
      "completed": 3,
      "total": 3,
      "steps": [
        { "step": 0, "op": "tap", "id": 7, "parseId": "p41", "x": 1148, "y": 238, "ok": true },
        { "step": 1, "op": "type", "text": "hi", "ok": true },
        { "step": 2, "op": "press", "key": "enter", "ok": true }
      ],
      "parse": { "parseId": "p42", "width": 1080, "height": 2400, "elapsedMs": 2100, "elements": [] }
    }
  }
  ```
  - The batch stops at the first failed step: `success` is `false`, `error` names the step, `data.failedStep` is its index and that step has `"ok": false` with an `error`. A stale or expired `parseId` gives that step `"status": 409`; parse again.
  - `data.parse` is the closing parse (same shape as `GET /parse`), or `null` with `data.parseError` if it failed.
- **Errors** (nothing ran): `400` for a malformed batch, more than 8 steps, or an element id after a tap or key press without a parse step between; `501` for a `parse` step on the standard APK; `503` when the Accessibility Service is off.

---

### On-device agent: `/agent/run`, `/agent/status`, `/agent/answer`, `/agent/stop`
The app's own agent (a small local model) can take a task from the API too. Only one task runs at a time.
- `POST /agent/run` `{"task": "open Display settings"}` starts a task and answers at once with the status below. `400` with no task, `503` without accessibility, `409` while a task runs.
- `GET /agent/status` answers `{phase, status, task, question, modelLoaded, last}`. `phase` is `idle`, `loading`, `running` or `confirm`. `question` is set while the agent waits for a yes before a risky tap. `last` is the last task's result file: `{task, status, reason, app, screen, labels, steps, screenshot, at, runId}`, where `status` is `done`, `failed`, `needs_input` or `stopped`.
- `POST /agent/answer` `{"yes": true}` answers that question (`409` if none is waiting).
- `POST /agent/stop` stops the task.

The agent's floating panel never shows in `/ui`, `/parse` or `/screenshot`. It can still show in the frame stream on port 18791.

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
