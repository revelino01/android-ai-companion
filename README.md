# 🤖 AI Companion

A lightweight, high-performance Android companion app for autonomous AI agents (OpenClaw, Claude Computer Use, AutoGPT, LangChain, local LLMs, Termux agents, etc.) — provides a fast, secure local HTTP API for accessibility hierarchy inspection, UI automation gestures, screenshot capture, notifications, clipboard, reading SMS, call logs, and device control.

## Overview

AI Companion runs entirely on your Android device as a foreground service with a local HTTP server bound to `127.0.0.1:18790`. It enables local AI agents (such as agents running directly in Termux or Python) or remote AI agents (via ADB port-forwarding or reverse proxy) to interact with Android applications just like a human user without requiring root.

## Features

| API | Method | Description |
|-----|--------|-------------|
| `/` or `/health` | GET | Health check & service status |
| `/ui` | GET | Accessibility tree as JSON. `filter=all` (full tree) or `filter=interactive` (actionable nodes only) is required (`?filter=all&depth=50&prune=true`) |
| `/ui/find` | POST | Find nodes by `viewId` or `text` |
| `/batch` | POST | **Every action on the screen**, alone or up to 8 in one call: `tap`, `longpress`, `swipe`, `scroll`, `type`, `press` (with `repeat`), `ui_click` (by text, `viewId` or node id), `ui_set` (fill a field by node id), `launch`, `wait`, `ui`, `parse`. Waits for the screen to settle after each action and ends with the screen it left (`after`: `ui` by default, `parse`, `screenshot` or `none`) |
| `/intent` | POST | Launch app by package name or action intent |
| `/notifications` | GET | Get recent active notifications |
| `/notifications/dismiss` | POST | Dismiss a single notification by `key` |
| `/notifications/dismiss/all` | POST | Dismiss all notifications |
| `/sms` | GET | Read SMS messages (`?limit=25`), read only |
| `/contacts` | GET | Search contacts (`?q=name&limit=50`) |
| `/calls` | GET | Read call logs (`?limit=25`) |
| `/clipboard` | GET/POST | Read or write device clipboard |
| `/device` | GET | Device info (screen resolution, model, SDK level) |
| `/packages` | GET | List installed packages, a page at a time with a total (`?q=name&offset=0&limit=100&launchable=true`) |
| `/screenshot` | GET | Screenshot capture (`?format=jpeg|png|webp&quality=80`) |
| `/parse` | GET | Detect text and icons from screen pixels (on-device OmniParser V2; `-parse` APK only). `?format=lines` gives one compact line per element |
| `/screenshot/grant` | GET | Request screen recording permission |
| `/settings/system` | GET/POST/DELETE | System settings (read/write/delete) |
| `/settings/secure` | GET/POST/DELETE | Secure settings — requires `WRITE_SECURE_SETTINGS` via ADB |
| `/settings/global` | GET/POST/DELETE | Global settings — requires `WRITE_SECURE_SETTINGS` via ADB |
| `/stop` | POST | Stop foreground service remotely |

The single action routes (`/tap`, `/swipe`, `/longpress`, `/scroll`, `/press`, `/type`, `/ui/click`, `/ui/set`, `/parse/tap`) were removed so that every agent, even a weak one, acts through `/batch` and gets the new screen back. They answer `410` with the `/batch` step to use instead. The one exception is the fast binary input port (`18792`), which still takes single raw taps, swipes and keys for streaming clients such as `fast_client.py`.

**App access** (in the app): block chosen apps or allow only chosen apps, and switch off reading SMS, contacts, call log, notifications, clipboard or settings changes. Every port obeys it at once and answers `403` (or status `4` on the binary ports) for anything off limits. Back, home and recents always work. While app limits are on, the API can't use Claw Companion's own screens.

## Setup

1. Install one APK from [Releases](https://github.com/revelino01/claw-companion/releases): `ai-companion-vX.Y.Z.apk` (small, any CPU), or `ai-companion-vX.Y.Z-parse.apk` if you want `/parse` (64-bit ARM). Switching between them may need an uninstall first.
2. Enable **Accessibility Service** for AI Companion.
3. Enable **Notification Access** for AI Companion.
4. Enable **Draw Over Other Apps** (Overlay).
5. Grant Read SMS, Contacts, and Call Log permissions when prompted.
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
   companion batch '[{"ui_click":{"text":"Search"}},{"type":"hello"},{"press":"enter"}]'
   companion tap 540 1200                  # a one-step batch; prints the screen it left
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

# Every action goes through /batch; the answer ends with the UI tree of the screen it left.
# Tap coordinates
curl -s -X POST http://localhost:18790/batch -H 'Content-Type: application/json' -d '{"steps":[{"tap":{"x":540,"y":1200}}]}'

# Find and click a button, type, submit
curl -s -X POST http://localhost:18790/batch -H 'Content-Type: application/json' \
  -d '{"steps":[{"ui_click":{"text":"Search"}},{"type":"Hello from AI Companion!"},{"press":"enter"}]}'

# Fill field 12 from tree read u8 (409 on that step if a newer read replaced it)
curl -s -X POST http://localhost:18790/batch -H 'Content-Type: application/json' -d '{"steps":[{"ui_set":{"treeId":"u8","id":12,"text":"hello"}}]}'

# Press back twice, then go home, and skip the closing tree
curl -s -X POST http://localhost:18790/batch -H 'Content-Type: application/json' \
  -d '{"steps":[{"press":{"key":"back","repeat":2}},{"press":"home"}],"after":"none"}'

# Read notifications
curl -s http://localhost:18790/notifications | jq

# Get a screenshot (JPEG default, or lossless PNG)
curl -s http://localhost:18790/screenshot --output screenshot.jpg
curl -s "http://localhost:18790/screenshot?format=png" --output screenshot.png

# Detect text and icons from screen pixels (-parse APK only)
curl -s --max-time 120 http://localhost:18790/parse | jq
curl -s --max-time 120 "http://localhost:18790/parse?format=lines"   # 7 icon "" @1148,238

# Tap element 7 from parse p41 and parse again (409 on that step if a newer parse replaced it)
curl -s -X POST http://localhost:18790/batch -H 'Content-Type: application/json' -d '{"steps":[{"tap":{"parseId":"p41","id":7}}],"after":"parse"}'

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
| `ai-companion-vX.Y.Z.apk` | No (returns 501) | Any | MIT |
| `ai-companion-vX.Y.Z-parse.apk` | Yes | arm64-v8a | AGPL-3.0 |

The export step above is only needed for the `-parse` build.

CI signs release APKs with one release key kept in the repo secrets. [docs/signing.md](docs/signing.md) has the steps to make the key and add the secrets.

## License

The source code is [MIT](LICENSE).

The `-parse` APK also contains the `icon_detect` model from [microsoft/OmniParser-v2.0](https://huggingface.co/microsoft/OmniParser-v2.0), which is **AGPL-3.0**, so that APK as a whole is distributed under [AGPL-3.0](https://www.gnu.org/licenses/agpl-3.0.html). Its corresponding source is this repository plus the model at the revision pinned in `tools/export_icon_detect.py`. OCR uses Google ML Kit, under Google's terms. OmniParser's Florence-2 icon captioning is not included.

## Requirements

- Android 8.0+ (API 26)
- The `-parse` APK additionally needs a 64-bit ARM (arm64-v8a) device
- No root required
- Permissions: Accessibility, Notification Access, Read SMS, Contacts, Call Log
