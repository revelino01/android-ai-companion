# 🤖 AI Companion

A lightweight, high-performance Android companion app for autonomous AI agents (OpenClaw, Claude Computer Use, AutoGPT, LangChain, local LLMs, Termux agents, etc.) — provides a fast, secure local HTTP API for accessibility hierarchy inspection, UI automation gestures, screenshot capture, notifications, clipboard, SMS, calls, and device control.

## Overview

AI Companion runs entirely on your Android device as a foreground service with a local HTTP server bound to `127.0.0.1:18790`. It enables local AI agents (such as agents running directly in Termux or Python) or remote AI agents (via ADB port-forwarding or reverse proxy) to interact with Android applications just like a human user without requiring root.

## Features

| API | Method | Description |
|-----|--------|-------------|
| `/` or `/health` | GET | Health check & service status |
| `/ui` | GET | Accessibility tree as JSON. `filter=all` (full tree) or `filter=interactive` (actionable nodes only) is required (`?filter=all&depth=50&prune=true`) |
| `/ui/find` | POST | Find nodes by `viewId` or `text` |
| `/ui/click` | POST | Click by `viewId`, `text` or `x,y`; says which node it clicked, or why not |
| `/ui/set` | POST | Set an editable node's text by `treeId` and node `id` from the latest `/ui` read (no tap, no keyboard) |
| `/tap` | POST | Tap at `x,y` coordinates |
| `/swipe` | POST | Swipe gesture (`x1, y1, x2, y2, duration`) |
| `/longpress` | POST | Long press at `x,y` coordinates |
| `/scroll` | POST | Scroll up/down by `viewId` or directional swipe |
| `/press` | POST | Global key (`back`, `home`, `recents`, `notifications`, `quick_settings`, `power`, `enter`), or an editing key in the focused field on Android 13+ (`backspace`, `delete`, arrows, `select_all`, `paste`, ...; `repeat`) |
| `/batch` | POST | Up to 8 fixed steps (tap, type, press, wait, parse) in one call, ending with a fresh parse |
| `/type` | POST | Set text on field by `viewId`, or type into currently focused input; `mode: insert` types at the cursor (Android 13+) |
| `/intent` | POST | Launch app by package name or action intent |
| `/notifications` | GET | Get recent active notifications |
| `/notifications/dismiss` | POST | Dismiss a single notification by `key` |
| `/notifications/dismiss/all` | POST | Dismiss all notifications |
| `/sms` | GET | Read SMS messages (`?limit=25`) |
| `/sms/send` | POST | Send SMS |
| `/contacts` | GET | Search contacts (`?q=name&limit=50`) |
| `/calls` | GET | Read call logs (`?limit=25`) |
| `/clipboard` | GET/POST | Read or write device clipboard |
| `/device` | GET | Device info (screen resolution, model, SDK level) |
| `/packages` | GET | List installed packages, a page at a time with a total (`?q=name&offset=0&limit=100&launchable=true`) |
| `/screenshot` | GET | Screenshot capture (`?format=jpeg|png|webp&quality=80`) |
| `/parse` | GET | Detect text and icons from screen pixels (on-device OmniParser V2; `-parse` APK only). `?format=lines` gives one compact line per element |
| `/parse/tap` | POST | Tap an element from the latest parse by `parseId` and `id`; `409` if that parse is no longer the latest (`-parse` APK only) |
| `/screenshot/grant` | GET | Request screen recording permission |
| `/settings/system` | GET/POST/DELETE | System settings (read/write/delete) |
| `/settings/secure` | GET/POST/DELETE | Secure settings — requires `WRITE_SECURE_SETTINGS` via ADB |
| `/settings/global` | GET/POST/DELETE | Global settings — requires `WRITE_SECURE_SETTINGS` via ADB |
| `/stop` | POST | Stop foreground service remotely |
| `/agent/run` | POST | Give the on-device agent a task (`{"task":"open Display settings"}`); answers at once |
| `/agent/status` | GET | What the agent is doing, its question if it has one, and how the last task ended |
| `/agent/answer` | POST | Answer the agent's question before a risky tap (`{"yes":true}`) |
| `/agent/stop` | POST | Stop the agent's task |

**App access** (in the app): block chosen apps or allow only chosen apps, and switch off SMS, contacts, call log, notifications, clipboard or settings changes. Every port obeys it at once and answers `403` (or status `4` on the binary ports) for anything off limits. Back, home and recents always work. While app limits are on, the API can't use Claw Companion's own screens.

**On-device agent** (in the app): a small model (Qwen3.5-2B by default) runs inside Claw Companion through llama.cpp and does short tasks on the phone, one at a time. Tap the floating bubble, type a task, and watch its status line; Stop ends it. It asks before tapping anything that sends, pays or deletes. When a task ends it writes `agent/state/last.json` (and a screenshot unless it finished) and stops. See [docs/agent-loop.md](docs/agent-loop.md).

## Setup

1. Install one APK from [Releases](https://github.com/revelino01/claw-companion/releases): `ai-companion-vX.Y.Z.apk` (64-bit ARM or x86), or `ai-companion-vX.Y.Z-parse.apk` if you want `/parse` (64-bit ARM). Switching between them may need an uninstall first.
2. Enable **Accessibility Service** for AI Companion.
3. Enable **Notification Access** for AI Companion.
4. Enable **Draw Over Other Apps** (Overlay).
5. Grant SMS, Contacts, and Call Log permissions when prompted.
6. *(Optional)* For secure/global settings editing:
   ```bash
   adb shell pm grant ai.openclaw.companion android.permission.WRITE_SECURE_SETTINGS
   ```
7. Start the service in the app — tapping **Start** launches the local HTTP server and prompts for screen capture permission:
   * If approved, the screenshot endpoint is active.
   * If declined, the server continues running normally with screenshots disabled. Simply toggle the service off and on again to re-prompt.

## ⚡ One-Line Skill Installation

Install the AI Companion skill and global `companion` CLI across your AI harnesses (**Antigravity**, **OpenClaw**, **Hermes Agent**, and **Pi Agent**) with a single command:

### Linux / macOS / Android Termux (Bash)
```bash
curl -fsSL https://raw.githubusercontent.com/revelino01/claw-companion/main/install.sh | bash
```

### Windows (PowerShell)
```powershell
irm https://raw.githubusercontent.com/revelino01/claw-companion/main/install.ps1 | iex
```

### Windows (Command Prompt - CMD)
```cmd
powershell -NoProfile -ExecutionPolicy Bypass -Command "irm https://raw.githubusercontent.com/revelino01/claw-companion/main/install.ps1 | iex"
```

The installer automatically:
1. Deploys the skill definition ([`SKILL.md`](skills/ai-companion/SKILL.md)) and API schemas to:
   - **Antigravity**: `~/.gemini/config/skills/ai-companion`, `~/.gemini/antigravity-cli/skills/ai-companion`, and `~/.agents/skills/ai-companion`
   - **OpenClaw**: `~/.openclaw/skills/ai-companion`
   - **Hermes Agent**: `~/.hermes/skills/ai-companion`
   - **Pi Agent**: `~/.pi/skills/ai-companion`
2. Installs the `companion` command globally into your `PATH` so your agent or terminal can execute automation tasks directly:
   ```bash
   companion health
   companion ui interactive
   companion tap 540 1200
   companion screenshot screen.jpg
   companion parse --find "Play" --click   # -parse APK only
   companion parse --lines                 # then: companion parse-tap p41 7
   ```

## AI Agent Skill Guide

This repository includes a ready-to-use AI Agent Skill in [`skills/ai-companion/`](skills/ai-companion/) for autonomous agents, featuring zero-dependency CLI wrappers:

- **Agent Playbook**: [`skills/ai-companion/SKILL.md`](skills/ai-companion/SKILL.md)
- **API Reference**: [`skills/ai-companion/references/api_reference.md`](skills/ai-companion/references/api_reference.md)
- **Bash & curl CLI**: [`skills/ai-companion/scripts/companion.sh`](skills/ai-companion/scripts/companion.sh)
- **Python CLI**: [`skills/ai-companion/scripts/companion.py`](skills/ai-companion/scripts/companion.py)
- **Windows Batch CLI**: [`skills/ai-companion/scripts/companion.cmd`](skills/ai-companion/scripts/companion.cmd)

## Usage

The server securely binds to `127.0.0.1:18790`.

### On-Device (e.g. Termux or Local Python)
AI agents running locally on the device can query the API directly:
```bash
curl -s http://localhost:18790/health | jq
```

### Over ADB / USB / Wi-Fi
If connecting an agent running on an external computer:
```bash
adb forward tcp:18790 tcp:18790
curl -s http://localhost:18790/health | jq
```

### Examples

```bash
# Health check
curl -s http://localhost:18790/ | jq

# Get UI tree: filter is required (all or interactive), there is no default
curl -s "http://localhost:18790/ui?filter=all&prune=true" | jq
curl -s "http://localhost:18790/ui?filter=interactive" | jq

# Fill field 12 from tree read u8 (409 if a newer read replaced it)
curl -s -X POST http://localhost:18790/ui/set -H 'Content-Type: application/json' -d '{"treeId":"u8","id":12,"text":"hello"}'

# Tap coordinates
curl -s -X POST http://localhost:18790/tap -H 'Content-Type: application/json' -d '{"x":540,"y":1200}'

# Find and click a button
curl -s -X POST http://localhost:18790/ui/click -H 'Content-Type: application/json' -d '{"viewId":"com.android.settings:id/button"}'

# Type text into currently active input field
curl -s -X POST http://localhost:18790/type -H 'Content-Type: application/json' -d '{"text":"Hello from AI Companion!"}'

# Press back or home
curl -s -X POST http://localhost:18790/press -H 'Content-Type: application/json' -d '{"key":"back"}'
curl -s -X POST http://localhost:18790/press -H 'Content-Type: application/json' -d '{"key":"home"}'

# Read notifications
curl -s http://localhost:18790/notifications | jq

# Get a screenshot (JPEG default, or lossless PNG)
curl -s http://localhost:18790/screenshot --output screenshot.jpg
curl -s "http://localhost:18790/screenshot?format=png" --output screenshot.png

# Detect text and icons from screen pixels (-parse APK only)
curl -s --max-time 120 http://localhost:18790/parse | jq
curl -s --max-time 120 "http://localhost:18790/parse?format=lines"   # 7 icon "" @1148,238

# Tap element 7 from parse p41 (409 if a newer parse replaced it)
curl -s -X POST http://localhost:18790/parse/tap -H 'Content-Type: application/json' -d '{"parseId":"p41","id":7}'

# Launch an app
curl -s -X POST http://localhost:18790/intent -H 'Content-Type: application/json' -d '{"package":"com.whatsapp"}'

# Read / write settings
curl -s "http://localhost:18790/settings/secure?key=wifi_on"
curl -s -X POST http://localhost:18790/settings/system \
  -H 'Content-Type: application/json' -d '{"key":"screen_brightness","value":"128","type":"int"}'
```

## Building

The project builds via GitHub Actions. CI builds both APKs; a push to `main` also releases them.

The screen parser's model is not in the repository. Export it before a local build:

```bash
pip install ultralytics onnx onnxslim
python tools/export_icon_detect.py
./gradlew assembleStandardDebug    # no /parse
./gradlew assembleParseDebug       # with /parse; add -Pemulator for x86_64 emulators
```

| APK | `/parse` | CPU | License |
|-----|----------|-----|---------|
| `ai-companion-vX.Y.Z.apk` | No (returns 501) | arm64-v8a, x86_64 | MIT |
| `ai-companion-vX.Y.Z-parse.apk` | Yes | arm64-v8a | AGPL-3.0 |

The export step above is only needed for the `-parse` build.

Both APKs build llama.cpp (pinned in `app/src/main/cpp/CMakeLists.txt`) with the NDK, so a build needs the NDK and CMake 3.22.1 from the Android SDK and network access to GitHub. Pass `-PllamaDir=/path/to/llama.cpp` to build from a local checkout instead. The agent's model file is not in the APK; see [docs/agent-loop.md](docs/agent-loop.md).

## License

The source code is [MIT](LICENSE).

The `-parse` APK also contains the `icon_detect` model from [microsoft/OmniParser-v2.0](https://huggingface.co/microsoft/OmniParser-v2.0), which is **AGPL-3.0**, so that APK as a whole is distributed under [AGPL-3.0](https://www.gnu.org/licenses/agpl-3.0.html). Its corresponding source is this repository plus the model at the revision pinned in `tools/export_icon_detect.py`. OCR uses Google ML Kit, under Google's terms. OmniParser's Florence-2 icon captioning is not included.

## Requirements

- Android 8.0+ (API 26)
- The `-parse` APK additionally needs a 64-bit ARM (arm64-v8a) device
- No root required
- Permissions: Accessibility, Notification Access, SMS, Contacts, Call Log
