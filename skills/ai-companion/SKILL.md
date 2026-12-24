---
name: ai-companion
description: Automate Android device interactions via the local AI Companion HTTP server and `companion` CLI. Use to read the on-screen UI hierarchy, act on the screen through POST /batch (tap, click elements, type, swipe, scroll, keys, open apps), capture screenshots, detect elements from pixels, read notifications, and launch apps or deep links.
---

# AI Companion Skill

Automate and control Android devices through the local AI Companion HTTP API running on port `18790`.

**The one rule: every action goes through `POST /batch`** (`companion batch`). There are no single action routes any more; `/tap`, `/press`, `/type` and the rest answer `410`. A batch is one action or a short sequence, and its answer ends with the screen it left, so you don't need a second call to see what happened.

The one exception is the fast input port (`127.0.0.1:18792`, `scripts/fast_client.py`): it still takes single raw taps, swipes and keys for streaming clients that watch the frame stream. It doesn't settle or send back the screen, so agents should use `/batch`.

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
Ensure `"accessibility": true` in the returned JSON. `"parse": true` means this APK supports `parse`; if it is `false` or missing, use `ui` and `screenshot` instead.

---

## 2. Acting on the Screen: `companion batch`

Send the steps you already know, in order. The phone runs them, waits for the screen to settle after each one, and answers with every step's result plus the UI tree of the screen it ended on.

```bash
# Open search, type, submit: one call
companion batch '[{"ui_click":{"text":"Search"}},{"type":"weather jakarta"},{"press":"enter"}]'

# A single action is a one-step batch
companion batch '[{"press":"back"}]'

# The same with curl
curl -s -X POST http://127.0.0.1:18790/batch -H 'Content-Type: application/json' \
  -d '{"steps":[{"tap":{"x":540,"y":1200}}]}'
```

### Steps (at most 8 per batch)

| Step | What it does |
| :--- | :--- |
| `{"ui_click":{"text":"Send"}}` | Click the visible element with that text (or `{"viewId":"..."}`). Clicks its nearest clickable parent, so a label inside a row clicks the row. **Best first choice.** |
| `{"ui_click":{"treeId":"u7","id":4}}` | Click node 4 of your latest `ui` read. |
| `{"ui_set":{"treeId":"u7","id":4,"text":"hi"}}` | Fill an editable node directly: no tap, no keyboard. `""` clears it. |
| `{"tap":{"x":540,"y":1200}}` | Tap device pixels. |
| `{"tap":{"parseId":"p41","id":7}}` | Tap element 7 of your latest `parse` (`-parse` APK). |
| `{"type":"hello"}` | Set the text of the focused field. `{"type":{"text":"hi","viewId":"..."}}` targets a field; `"mode":"insert"` types at the cursor (Android 13+). |
| `{"press":"back"}` | A key (section 6). `{"press":{"key":"backspace","repeat":3}}` repeats it. |
| `{"scroll":"down"}` | Scroll the screen; `down` shows what is below. `{"scroll":{"direction":"down","viewId":"..."}}` scrolls one list. |
| `{"swipe":{"x1":540,"y1":2000,"x2":540,"y2":600}}` | Drag. Optional `"duration"` in ms (default 300). |
| `{"longpress":{"x":540,"y":1200}}` | Press and hold. Optional `"duration"` (default 600). |
| `{"launch":"com.whatsapp"}` | Open an app, or a deep link (`{"launch":"https://..."}`). |
| `{"wait":500}` | Pause, 0 to 5000 ms. Rarely needed: the phone already waits for the screen to settle. |
| `{"ui":true}` | Read the UI tree mid-batch; later `ui_click` / `ui_set` steps use its ids without a `treeId`. |
| `{"parse":true}` | Parse mid-batch (`-parse` APK); later `tap` steps use its ids without a `parseId`. |

### What comes back
- `data.steps`: one result per step, with `"ok"` and, on failure, `"error"` saying why. The batch stops at the first failed step (`data.failedStep`). Read the error before retrying.
- `data.ui`: the UI tree of the screen the batch left (interactive nodes, with a new `treeId`), also when a step failed. Use it to decide your next batch.
- Choose another closing look with `--after` (CLI) or `"after"` (JSON): `ui` (default), `parse` (`-parse` APK), `screenshot` (base64 JPEG) or `none`. `--all` / `"filter":"all"` returns the full tree.
- Each action's result has `settledMs`: how long the phone waited for the screen to go quiet. `"stillChanging": true` means it was still moving after 1 s (video, a spinner); look again before trusting the tree.

### Rules for ids
- Ids describe one screen. Your own `treeId` or `parseId` works only before the first step that may change the screen (tap, long press, swipe, scroll, key, click, launch). Typing and `ui_set` keep ids valid.
- To use ids after such a step, put `{"ui":true}` (or `{"parse":true}`) before it and leave out `treeId` (or `parseId`).
- A batch that breaks these rules is refused before anything runs (400, with the step and the reason).

### How much to put in one batch
- Put in every step you are sure of. Typing then Enter, back twice, tap a field then type, open an app then click a tab you know is there.
- Stop the batch where the next step depends on what the screen shows. Read the closing tree, then send the next batch.
- Weaker models can send one step per batch: the answer still shows the new screen.

---

## 3. CLI Command Reference

Run `companion -h` for top-level help or `companion <command> -h` for command-specific flags. The action commands (marked *batch*) each send a one-step `/batch` and print its answer, closing tree included; they take `--after ui|parse|screenshot|none` and `--all`.

| Command | Arguments & Flags | Description |
| :--- | :--- | :--- |
| `health` | — | Check server health, accessibility, and notification listener status |
| `device` | — | Get screen resolution (`widthPixels`, `heightPixels`), model, and Android SDK |
| `ui` | `<all\|interactive> [--find <query>] [--click] [--depth N] [--no-prune]` | Dump UI tree, search nodes by text/description/viewId/label, and optionally click the first match (by its node id, through `/batch`). `all` or `interactive` is required on every call (see section 4) |
| `batch` | `'<json steps>' [--after ...] [--all] [--settle ms\|off]` | **Run up to 8 actions in one call** (section 2). Also takes a whole body `'{"steps":[...],"after":"ui"}'` |
| `ui-set` | `<treeId> <id> <text>` | *batch*: fill an editable node from the latest `ui` read |
| `tap` | `<x> <y>` | *batch*: tap screen coordinates |
| `longpress` | `<x> <y> [--duration 800]` | *batch*: long press at coordinates |
| `swipe` | `<x1> <y1> <x2> <y2> [--duration 300]` | *batch*: drag from `(x1, y1)` to `(x2, y2)` |
| `scroll` | `<up\|down\|left\|right> [--id <viewId>]` | *batch*: scroll screen or target container; `down` shows what is below |
| `type` | `<text> [--id <viewId>] [--insert]` | *batch*: set the text of the focused input or target `viewId` |
| `press` | `<back\|home\|recents\|power\|notifications\|quick_settings\|enter\|backspace\|delete\|left\|right\|select_all\|...> [--repeat N]` | *batch*: system navigation, or an editing key in the focused field (Android 13+) |
| `parse-tap` | `<parseId> <id>` | *batch*: tap an element by its id from the latest parse. `-parse` APK only |
| `launch` | `<package_or_uri> [--package pkg] [--uri uri] [--action act]` | Launch an app by package name or open a deep-link URI (`/intent`) |
| `packages` | `[query] [--query <q>] [--limit 100] [--offset 0] [--launchable]` | List or search installed apps, a page at a time; the answer has `total` and `nextOffset` |
| `screenshot` | `[output.jpg] [--format jpeg\|png\|webp] [--quality 80]` | Capture screen pixels to a file |
| `parse` | `[--find <text>] [--click] [--lines]` | Detect text and icons from screen pixels, for screens the UI tree cannot describe. `--lines` prints one compact line per element. `-parse` APK only |
| `notifications` | `[--dismiss <key>] [--dismiss-all]` | Read active notifications or dismiss them |
| `clipboard` | `[text]` | Get clipboard contents or set clipboard text |
| `sms` | `[--limit 25] [--send-to <phone> --message <text>]` | Read recent SMS messages or send an SMS |
| `contacts` | `[query] [--query <q>] [--limit 50]` | Search device contacts |
| `calls` | `[limit] [--limit 25]` | Read recent call logs |
| `stop` | — | Stop the companion foreground service |

---

## 4. Choosing Between UI Hierarchy, Parse & Screenshots

| Strategy | When to Use | Advantages |
| :--- | :--- | :--- |
| **UI Hierarchy (`companion ui all\|interactive`)** | **Default choice** for apps, settings, forms, chat apps, and system UI. Every batch already ends with it. | Fast (<50ms), exact bounds/centers, node ids for `ui_click` / `ui_set`, no OCR needed. |
| **Parse (`companion parse`)** | Games, canvases, maps, WebViews: anywhere the UI tree is empty or incomplete. | Tap centers from pixels, on-device. Takes seconds. Icons without text have empty `text`. Needs the `-parse` APK. |
| **Screenshot (`companion screenshot`)** | Games, custom canvases, image viewers, maps, or visual verification. | Shows true pixel rendering when accessibility nodes are obscured. |

**Every `companion ui` call must say `all` or `interactive`.** There is no default; leaving it out is an error.
- `interactive`: only nodes you can tap, long press, type into, scroll, check or slide. Use it to find something to act on. A clickable row with no text of its own gets a `label` made from the text inside it, and `--find` searches that label too.
- `all`: every node, including display-only ones (plain text, images, scores, health bars, progress bars, status values). Use it to read what the screen shows, or when `interactive` doesn't list what you expected.
- Nodes the user can't see carry `"visibleToUser": false` (hidden, or below or above the screen). Don't tap them. A node with `"coveredBy": <id>` sits under another view, so a tap at its center hits that view instead: scroll first.

---

**403 means the person has put that app or data off limits** on Claw Companion's App access screen. Don't retry or look for a way around it: press `home` (back, home and recents always work), use an allowed app, or tell the person what was blocked.

## 5. Standard Automation Workflows

### Flow 1: Find Installed App & Launch (Package or Deep Link)
1. **Find package name if unknown**:
   ```bash
   companion packages instagram
   ```
2. **Open it and act in one batch** when you know the screen:
   ```bash
   companion batch '[{"launch":"com.instagram.android"},{"ui_click":{"text":"Search"}}]'
   # or open a deep link directly:
   companion batch '[{"launch":"https://instagram.com/zulk.a"}]'
   ```
   `companion launch <package_or_uri>` still works (it uses `/intent`), but returns no screen.

### Flow 2: Locate & Click Elements
1. **Click by text** (the closing tree shows the result):
   ```bash
   companion batch '[{"ui_click":{"text":"Send"}}]'
   ```
2. **Or click a node you found in a read**:
   ```bash
   companion ui interactive --find "Send"        # note treeId (e.g. u7) and the node's id
   companion batch '[{"ui_click":{"treeId":"u7","id":12}}]'
   ```
   Node bounds format is `"left,top,right,bottom"`; `companion ui <all|interactive> --find` also prints `"center": [cx, cy]` for a `tap` step.
- A click answers with `matched` and `clicked` nodes. When it fails, read `error`: it says whether nothing matched, the match is off screen (scroll first) or the app refused.

### Flow 3: Form Input & Typing
**Fastest: set fields by their node ids (no tap, no keyboard).** Typing keeps ids valid, so several fields go in one batch:
```bash
companion ui interactive            # note the treeId (e.g. u7) and the fields' ids; fields show "editable": true
companion batch '[{"ui_set":{"treeId":"u7","id":4,"text":"Ana"}},{"ui_set":{"treeId":"u7","id":6,"text":"ana@example.com"}},{"ui_click":{"text":"Next"}}]'
```
- `ui_set` replaces the whole text; `""` clears it. It does not press Send or Enter.
- If the app refuses (`"status": 500` on that step), tap the field and type instead.

**Tap and type:**
```bash
companion batch '[{"ui_click":{"viewId":"com.whatsapp:id/entry"}},{"type":"My Message"},{"press":"enter"}]'
# or type straight into a field by viewId
companion batch '[{"type":{"text":"My Message","viewId":"com.whatsapp:id/entry"}}]'
```
- `type` fails with a reason when no field has focus: click the field first.
- Fix a typo or add to a field without retyping it (Android 13+):
  ```bash
  companion batch '[{"press":{"key":"backspace","repeat":3}},{"type":{"text":" and more","mode":"insert"}}]'
  ```
- Hide the keyboard: `companion batch '[{"press":"back"}]'`.

### Flow 4: Scrolling & Lists
```bash
companion batch '[{"scroll":"down"}]'
# Or a precise swipe gesture (swipe up to scroll content down)
companion batch '[{"swipe":{"x1":720,"y1":2000,"x2":720,"y2":600,"duration":300}}]'
```
Scroll twice and read once: `[{"scroll":"down"},{"scroll":"down"}]`.

### Flow 5: Screens Without a Usable UI Tree (`-parse` APK)
1. Check `companion health` reports `"parse": true`.
2. List everything compactly and tap the chosen element by its id:
   ```bash
   companion parse --lines
   # p41 1080x2400 2100ms
   # 0 text "Fri, Dec 11" @232,259
   # 7 icon "" @1148,238
   companion batch '[{"tap":{"parseId":"p41","id":7}}]' --after parse
   ```
   The first line's `p41` is the parseId. Use the id, not the coordinates: the phone taps that element's center for you. `--after parse` returns a fresh parse with new ids for your next batch.
3. Tap and read again in one batch: `[{"tap":{"parseId":"p41","id":7}},{"parse":true},{"tap":{"id":3}}]`.
4. If a tap answers `"status": 409` ("Screen changed, parse again"), a newer parse exists or the screen changed. Parse again and use the new ids.

`companion parse --find "Play" --click` finds and taps in one command. `--find` matches only text read on screen; icons are not described. Parsing takes a few seconds (longer on the first call).

### Flow 6: Reading Notifications & OTP Codes
```bash
companion notifications
companion sms --limit 5
```

---

## 6. Key Navigation Reference

Use a `press` step (`{"press":"<key>"}`, or `companion press <key>`) for hardware and system navigation:
- `back`: Back button / dismiss modal or keyboard
- `home`: Return to Android launcher home screen
- `recents`: App switcher / recent apps overview
- `notifications`: Pull down the notification drawer
- `quick_settings`: Pull down system quick settings tiles
- `power`: Screen lock / wake
- `enter`: The keyboard's action key (Enter, Send, Search) in the focused text field. Android 11+
- Editing keys (Android 13+): `backspace`, `delete`, `left`, `right`, `up`, `down`, `tab`, `move_home`, `move_end`, `escape`, `space`, `select_all`, `cut`, `copy`, `paste`

---

## 7. Robustness Guidelines
- **Read the closing tree**: every batch answer ends with the screen it left. Decide the next batch from it instead of guessing.
- **Settling is automatic**: the phone waits for the screen to stop changing after each action (up to 1 s, or up to 3 s for the app a `launch` step opened). Add a `wait` step only for slow loads, such as a page fetching from the network, and check `"stillChanging"` in the step results.
- **Always Prune Empty Nodes**: `companion ui all` prunes empty layout containers by default (`prune=true`). Pass `--no-prune` only if structural hierarchy debugging is required. (`interactive` has no empty containers to prune.)
- **Coordinate Scaling**: Always use the screen dimensions reported by `companion device` and the node centers from the UI tree.

See `references/api_reference.md` for every route and field.
