---
name: ai-companion
description: Automate Android device interactions via the local AI Companion HTTP server and `companion` CLI. Use to inspect the on-screen UI hierarchy, find and click elements, tap coordinates, swipe/scroll, type text, capture screenshots, detect elements from pixels, read notifications, and launch apps or deep links.
---

# AI Companion Skill

Automate and control Android devices through the local AI Companion HTTP API running on port `18790`.

## 1. Quick Start & CLI Entrypoints

- **Local Endpoint**: `http://127.0.0.1:18790`
- **Remote / ADB Endpoint**: If connecting from a computer, forward the port first:
  ```bash
  adb forward tcp:18790 tcp:18790
  ```
- **Global CLI (`companion`)**:
  Use `companion` directly from `PATH` (delegates to `companion.py` when `python3` is installed, with a bash/curl fallback). Run `companion -h` or `companion <command> -h` for full options.
- **Fallback Script Paths** (if `companion` is not in `PATH`):
  - `~/.gemini/config/skills/ai-companion/scripts/companion.py` (Python 3 CLI — supports `--find`, `--click`, and all flags)
  - `~/.agents/skills/ai-companion/scripts/companion.sh` (Bash wrapper / curl fallback)

### Health Check
Always verify the companion is active before executing tasks:
```bash
companion health
# or curl -s http://127.0.0.1:18790/health
```
Ensure `"accessibility": true` in the returned JSON. `"parse": true` means this APK supports `companion parse`; if it is `false` or missing, use `ui` and `screenshot` instead.

---

## 2. CLI Command Reference

Run `companion -h` for top-level help or `companion <command> -h` for command-specific flags.

| Command | Arguments & Flags | Description |
| :--- | :--- | :--- |
| `health` | — | Check server health, accessibility, and notification listener status |
| `device` | — | Get screen resolution (`widthPixels`, `heightPixels`), model, and Android SDK |
| `ui` | `<all\|interactive> [--find <query>] [--click] [--depth N] [--no-prune]` | Dump UI tree, search nodes by text/description/viewId/label, and optionally click the first match. `all` or `interactive` is required on every call (see section 3) |
| `ui-set` | `<treeId> <id> <text>` | Fill an editable node from the latest `ui` read by its id. No tap, no keyboard |
| `tap` | `<x> <y>` | Tap exact screen coordinates |
| `longpress` | `<x> <y> [--duration 800]` | Long press at coordinates |
| `swipe` | `<x1> <y1> <x2> <y2> [--duration 300]` | Drag from `(x1, y1)` to `(x2, y2)` |
| `scroll` | `<up\|down\|left\|right> [--id <viewId>]` | Scroll screen or target container; `down` shows what is below |
| `type` | `<text> [--id <viewId>]` | Enter text into currently focused input or target `viewId` |
| `press` | `<back\|home\|recents\|power\|notifications\|quick_settings\|enter\|backspace\|delete\|left\|right\|select_all\|...> [--repeat N]` | System navigation, or an editing key in the focused field (Android 13+) |
| `launch` | `<package_or_uri> [--package pkg] [--uri uri] [--action act]` | Launch an app by package name or open a deep-link URI |
| `packages` | `[query] [--query <q>] [--limit 100] [--offset 0] [--launchable]` | List or search installed apps, a page at a time; the answer has `total` and `nextOffset` |
| `screenshot` | `[output.jpg] [--format jpeg\|png\|webp] [--quality 80]` | Capture screen pixels to a file |
| `parse` | `[--find <text>] [--click] [--lines]` | Detect text and icons from screen pixels, for screens the UI tree cannot describe. `--lines` prints one compact line per element. `-parse` APK only |
| `parse-tap` | `<parseId> <id>` | Tap an element by its id from the latest parse. `-parse` APK only |
| `batch` | `'<json steps>' [--no-parse]` | Run up to 8 fixed steps in one call (see Flow 7) |
| `notifications` | `[--dismiss <key>] [--dismiss-all]` | Read active notifications or dismiss them |
| `clipboard` | `[text]` | Get clipboard contents or set clipboard text |
| `sms` | `[--limit 25] [--send-to <phone> --message <text>]` | Read recent SMS messages or send an SMS |
| `contacts` | `[query] [--query <q>] [--limit 50]` | Search device contacts |
| `calls` | `[limit] [--limit 25]` | Read recent call logs |
| `stop` | — | Stop the companion foreground service |

---

## 3. Choosing Between UI Hierarchy, Parse & Screenshots

| Strategy | When to Use | Advantages |
| :--- | :--- | :--- |
| **UI Hierarchy (`companion ui all\|interactive`)** | **Default choice** for apps, settings, forms, chat apps, and system UI. | Fast (<50ms), exact bounds/centers, `--find` & `--click` support, no OCR needed. |
| **Parse (`companion parse`)** | Games, canvases, maps, WebViews: anywhere the UI tree is empty or incomplete. | Tap centers from pixels, on-device. Takes seconds. Icons without text have empty `text`. Needs the `-parse` APK. |
| **Screenshot (`companion screenshot`)** | Games, custom canvases, image viewers, maps, or visual verification. | Shows true pixel rendering when accessibility nodes are obscured. |

**Every `companion ui` call must say `all` or `interactive`.** There is no default; leaving it out is an error.
- `interactive`: only nodes you can tap, long press, type into, scroll, check or slide. Use it to find something to act on. A clickable row with no text of its own gets a `label` made from the text inside it, and `--find` searches that label too.
- `all`: every node, including display-only ones (plain text, images, scores, health bars, progress bars, status values). Use it to read what the screen shows, or when `interactive` doesn't list what you expected.
- Nodes the user can't see carry `"visibleToUser": false` (hidden, or below or above the screen). Don't tap them. A node with `"coveredBy": <id>` sits under another view, so a tap at its center hits that view instead: scroll first.

---

**403 means the person has put that app or data off limits** on Claw Companion's App access screen. Don't retry or look for a way around it: press `home` (back, home and recents always work), use an allowed app, or tell the person what was blocked.

## 4. Standard Automation Workflows

### Flow 1: Find Installed App & Launch (Package or Deep Link)
1. **Find package name if unknown**:
   ```bash
   companion packages instagram
   ```
2. **Launch by package name or deep-link URI**:
   ```bash
   companion launch com.instagram.android
   # or open a URI / deep link directly:
   companion launch "https://instagram.com/zulk.a"
   # or specify both package and URI explicitly:
   companion launch --package com.instagram.android --uri "https://instagram.com/zulk.a"
   ```

### Flow 2: Locate & Click Elements Quickly
1. **Find and click in one command**:
   ```bash
   companion ui interactive --find "Search" --click
   ```
2. **Or inspect matching bounds/centers manually**:
   ```bash
   companion ui interactive --find "Send"
   companion tap <center_x> <center_y>
   ```
   Node bounds format is `"left,top,right,bottom"`; `companion ui <all|interactive> --find` automatically computes `"center": [cx, cy]`.
- A click by text or viewId clicks the nearest clickable parent of a visible match and answers with `matched` and `clicked` nodes. When it fails, read `error`: it says whether nothing matched, the match is off screen (scroll first) or the app refused.
- Any action that fails answers `success: false` with an `error` reason. Read it before retrying.

### Flow 3: Form Input & Typing
**Fastest: set the field by its node id (no tap, no keyboard).**
```bash
companion ui interactive            # note the treeId (e.g. u7) and the field's id; fields show "editable": true
companion ui-set u7 4 "My Message"  # sets the text directly
```
- `ui-set` only works with the latest `ui` read. After any other `ui` call, or when it answers that the tree is not the latest or the node is no longer on screen, run `companion ui` again and use the new ids.
- `ui-set` replaces the whole text; `""` clears the field. It does not press Send or Enter.
- If the app refuses (error 500), fall back to tapping and typing below.

**Tap and type:**
1. Tap the text field first (or target its `viewId` directly):
   ```bash
   companion type "My Message" --id com.whatsapp:id/entry
   ```
2. If typing into an already focused input without specifying `--id`:
   ```bash
   companion type "My Message"
   ```
   If the answer has `"method": "clipboard"`, no field had focus and nothing was typed: tap the field and try again.
3. Fix a typo or add to a field without retyping it (Android 13+):
   ```bash
   companion press backspace --repeat 3
   companion type " and more" --insert
   companion press select_all
   ```
4. Hide keyboard if necessary:
   ```bash
   companion press back
   ```

### Flow 4: Scrolling & Lists
```bash
companion scroll down
# Or precise swipe gesture (e.g., swipe up to scroll content down)
companion swipe 720 2000 720 600 --duration 300
```

### Flow 5: Screens Without a Usable UI Tree (`-parse` APK)
1. Check `companion health` reports `"parse": true`.
2. Find and tap by visible text:
   ```bash
   companion parse --find "Play" --click
   ```
3. For icons without text, list everything compactly and tap the chosen element by its id:
   ```bash
   companion parse --lines
   # p41 1080x2400 2100ms
   # 0 text "Fri, Dec 11" @232,259
   # 7 icon "" @1148,238
   companion parse-tap p41 7
   ```
   The first line's `p41` is the parseId. Use the id, not the coordinates: the phone taps that element's center for you.
4. If `parse-tap` answers `409` ("Screen changed, parse again"), a newer parse exists or none was kept. Parse again and use the new ids. After any tap that changes the screen, parse again before the next `parse-tap`.

`--find` matches only text read on screen; icons are not described. Parsing takes a few seconds (longer on the first call).

### Flow 6: Reading Notifications & OTP Codes
```bash
companion notifications
companion sms --limit 5
```

---

### Flow 7: Fixed Sequences in One Call (`batch`)
Use `batch` only when you already know every step and none depends on what the screen shows next, for example typing then pressing Enter, or pressing back twice:
```bash
companion batch '[{"type":"hello"},{"press":"enter"}]'
companion batch '[{"press":"back"},{"wait":300},{"press":"back"}]'
```
- Steps: `{"tap":{"x":540,"y":1200}}`, `{"tap":{"parseId":"p41","id":7}}`, `{"type":"text"}`, `{"press":"back"}`, `{"wait":500}`, `{"parse":true}`. At most 8.
- Steps run in order, each gesture finishing before the next. The batch stops at the first failed step, returns each step's result and ends with a fresh parse (`-parse` APK; skip it with `--no-parse`).
- Element ids are allowed only before the first tap or key press. After that, an id needs a `{"parse":true}` step before it (and no `parseId`), or the batch is refused before anything runs.
- If you can't be sure what the screen will show after a step, don't batch it. Parse, decide, and use `parse-tap` one step at a time. Weaker models should always work that way and keep `batch` for the fixed sequences above.

## 5. Key Navigation Reference

Use `companion press <key>` for hardware and system navigation:
- `back`: Back button / dismiss modal or keyboard
- `home`: Return to Android launcher home screen
- `recents`: App switcher / recent apps overview
- `notifications`: Pull down the notification drawer
- `quick_settings`: Pull down system quick settings tiles
- `power`: Screen lock / wake
- `enter`: The keyboard's action key (Enter, Send, Search) in the focused text field. Android 11+

---

## 6. Robustness Guidelines
- **Always Prune Empty Nodes**: `companion ui all` prunes empty layout containers by default (`prune=true`). Pass `--no-prune` only if structural hierarchy debugging is required. (`interactive` has no empty containers to prune.)
- **Dynamic Content**: After tapping buttons or launching apps that trigger transitions, pause `0.5–2s` before querying `companion ui` again.
- **Coordinate Scaling**: Always use the screen dimensions reported by `companion device` and the node centers returned by `companion ui <all|interactive> --find`.
