#!/usr/bin/env bash
# AI Companion Shell Helper
# A zero-dependency bash/curl script for AI agents to interact with the Android AI Companion HTTP server.

set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")" 2>/dev/null && pwd || echo "")"
if [ -n "$SCRIPT_DIR" ] && [ -f "${SCRIPT_DIR}/companion.py" ] && command -v python3 >/dev/null 2>&1; then
    exec python3 "${SCRIPT_DIR}/companion.py" "$@"
fi

BASE_URL="${AI_COMPANION_URL:-http://127.0.0.1:18790}"

json_escape() {
    if command -v jq >/dev/null 2>&1; then
        printf '%s' "$1" | jq -Rs .
        return
    fi
    printf '%sX' "$1" | awk '
        { lines[NR] = $0 }
        END {
            sub(/X$/, "", lines[NR])
            printf "\""
            for (i = 1; i <= NR; i++) {
                s = lines[i]
                gsub(/\\/, "\\\\", s)
                gsub(/"/, "\\\"", s)
                gsub(/\r/, "\\r", s)
                gsub(/\t/, "\\t", s)
                if (i > 1) printf "\\n"
                printf "%s", s
            }
            printf "\""
        }
    '
}

usage() {
    cat << 'EOF'
AI Companion CLI Helper (Bash/curl)

Usage: companion.sh <command> [arguments...]

Commands:
  health                     Check companion server health and status
  device                     Get device resolution, model, and OS version
  ui <all|interactive> [prune]
                             Dump accessibility UI hierarchy. all or interactive is
                             required (no default); prune applies to all (default true)
  ui-set <treeId> <id> <text>
                             Fill an editable node from the latest ui read (no tap, no keyboard)
  tap <x> <y>                Tap screen coordinates
  swipe <x1> <y1> <x2> <y2> [duration_ms]
                             Swipe from (x1,y1) to (x2,y2)
  scroll <up|down|left|right>
                             Scroll screen direction
  press <back|home|recents|power|notifications|quick_settings|enter>
                             Trigger a system navigation/hardware key
  type <text> [viewId]       Type text into focused field (or specific viewId)
  launch <package_or_uri>    Launch an app package or deep-link URI
  packages [query]           List or search installed packages
  screenshot [output.jpg]    Capture device screenshot
  parse [lines]              Detect on-screen elements from pixels (lines: compact output)
  parse-tap <parseId> <id>   Tap an element by id from the latest parse
  batch '<json steps>'       Run up to 8 fixed steps in one call
  notifications              List recent active notifications
  clipboard [text]           Get or set clipboard contents
  sms [limit]                Read recent SMS messages (default 25)
  contacts [query]           Search contacts
  calls [limit]              Read call logs (default 25)
  stop                       Stop companion service remotely
EOF
    exit "${1:-1}"
}

CMD="${1:-}"
shift || usage 1

case "$CMD" in
    -h|--help|help)
        usage 0
        ;;
    health)
        curl -s "${BASE_URL}/health"
        echo ""
        ;;
    device)
        curl -s "${BASE_URL}/device"
        echo ""
        ;;
    ui)
        # No default for the filter: pass it through so the server's error names the choices.
        FILTER="${1:-}"
        PRUNE="${2:-true}"
        curl -s "${BASE_URL}/ui?filter=${FILTER}&prune=${PRUNE}"
        echo ""
        ;;
    ui-set)
        if [ -z "${1:-}" ] || [ -z "${2:-}" ] || [ "$#" -lt 3 ]; then
            echo "Usage: companion.sh ui-set <treeId> <id> <text>"
            exit 1
        fi
        case "$2" in
            ''|*[!0-9]*) echo "id must be a number"; exit 1 ;;
        esac
        PAYLOAD=$(printf '{"treeId":%s,"id":%s,"text":%s}' "$(json_escape "$1")" "$2" "$(json_escape "$3")")
        curl -s -X POST "${BASE_URL}/ui/set" \
            -H "Content-Type: application/json" \
            -d "$PAYLOAD"
        echo ""
        ;;
    tap)
        if [ -z "$1" ] || [ -z "$2" ]; then
            echo "Usage: companion.sh tap <x> <y>"
            exit 1
        fi
        curl -s -X POST "${BASE_URL}/tap" \
            -H "Content-Type: application/json" \
            -d "{\"x\":$1,\"y\":$2}"
        echo ""
        ;;
    swipe)
        if [ -z "$1" ] || [ -z "$2" ] || [ -z "$3" ] || [ -z "$4" ]; then
            echo "Usage: companion.sh swipe <x1> <y1> <x2> <y2> [duration_ms]"
            exit 1
        fi
        DURATION="${5:-300}"
        curl -s -X POST "${BASE_URL}/swipe" \
            -H "Content-Type: application/json" \
            -d "{\"x1\":$1,\"y1\":$2,\"x2\":$3,\"y2\":$4,\"duration\":$DURATION}"
        echo ""
        ;;
    scroll)
        if [ -z "$1" ]; then
            echo "Usage: companion.sh scroll <up|down|left|right>"
            exit 1
        fi
        curl -s -X POST "${BASE_URL}/scroll" \
            -H "Content-Type: application/json" \
            -d "{\"direction\":\"$1\"}"
        echo ""
        ;;
    press)
        if [ -z "$1" ]; then
            echo "Usage: companion.sh press <back|home|recents|power|notifications|quick_settings|enter|backspace|delete|left|right|select_all|...>"
            exit 1
        fi
        curl -s -X POST "${BASE_URL}/press" \
            -H "Content-Type: application/json" \
            -d "{\"key\":\"$1\"}"
        echo ""
        ;;
    type)
        if [ -z "$1" ]; then
            echo "Usage: companion.sh type <text> [viewId]"
            exit 1
        fi
        TEXT="$1"
        VIEW_ID="${2:-}"
        if [ -n "$VIEW_ID" ]; then
            PAYLOAD=$(printf '{"text":%s,"viewId":%s}' "$(json_escape "$TEXT")" "$(json_escape "$VIEW_ID")")
        else
            PAYLOAD=$(printf '{"text":%s}' "$(json_escape "$TEXT")")
        fi
        curl -s -X POST "${BASE_URL}/type" \
            -H "Content-Type: application/json" \
            -d "$PAYLOAD"
        echo ""
        ;;
    launch)
        if [ -z "$1" ]; then
            echo "Usage: companion.sh launch <package_or_uri>"
            exit 1
        fi
        if [[ "$1" == *"://"* ]]; then
            PAYLOAD=$(printf '{"action":"android.intent.action.VIEW","uri":%s}' "$(json_escape "$1")")
        else
            PAYLOAD=$(printf '{"package":%s}' "$(json_escape "$1")")
        fi
        curl -s -X POST "${BASE_URL}/intent" \
            -H "Content-Type: application/json" \
            -d "$PAYLOAD"
        echo ""
        ;;
    packages)
        Q="${1:-}"
        curl -s -G "${BASE_URL}/packages" --data-urlencode "q=${Q}" --data-urlencode "limit=100"
        echo ""
        ;;
    parse)
        if [ "${1:-}" = "lines" ]; then
            curl -s -m 120 "${BASE_URL}/parse?format=lines"
        else
            curl -s -m 120 "${BASE_URL}/parse"
            echo ""
        fi
        ;;
    batch)
        if [ -z "${1:-}" ]; then
            echo "Usage: companion.sh batch '[{\"type\":\"hi\"},{\"press\":\"enter\"}]'"
            exit 1
        fi
        case "$1" in
            \[*) body="{\"steps\":$1}" ;;
            *) body="$1" ;;
        esac
        printf '%s' "$body" | curl -s --max-time 120 -X POST "${BASE_URL}/batch" \
            -H "Content-Type: application/json" \
            --data-binary @-
        echo ""
        ;;
    parse-tap)
        if [ -z "${1:-}" ] || [ -z "${2:-}" ]; then
            echo "Usage: companion.sh parse-tap <parseId> <id>"
            exit 1
        fi
        case "$1" in *[!A-Za-z0-9]*) echo "parseId must be letters and digits, e.g. p41" >&2; exit 1 ;; esac
        case "$2" in *[!0-9]*) echo "id must be a number" >&2; exit 1 ;; esac
        curl -s -X POST "${BASE_URL}/parse/tap" \
            -H "Content-Type: application/json" \
            -d "{\"parseId\":\"$1\",\"id\":$2}"
        echo ""
        ;;
    screenshot)
        OUT="${1:-screenshot.jpg}"
        if curl -fsS "${BASE_URL}/screenshot" -o "$OUT"; then
            echo "Screenshot saved to $OUT"
        else
            rm -f "$OUT"
            echo "Failed to capture screenshot" >&2
            exit 1
        fi
        ;;
    notifications)
        curl -s "${BASE_URL}/notifications"
        echo ""
        ;;
    clipboard)
        if [ -n "${1:-}" ]; then
            PAYLOAD=$(printf '{"text":%s}' "$(json_escape "$1")")
            curl -s -X POST "${BASE_URL}/clipboard" \
                -H "Content-Type: application/json" \
                -d "$PAYLOAD"
        else
            curl -s "${BASE_URL}/clipboard"
        fi
        echo ""
        ;;
    sms)
        LIMIT="${1:-25}"
        curl -s "${BASE_URL}/sms?limit=${LIMIT}"
        echo ""
        ;;
    contacts)
        Q="${1:-}"
        curl -s -G "${BASE_URL}/contacts" --data-urlencode "q=${Q}" --data-urlencode "limit=50"
        echo ""
        ;;
    calls)
        LIMIT="${1:-25}"
        curl -s "${BASE_URL}/calls?limit=${LIMIT}"
        echo ""
        ;;
    stop)
        curl -s -X POST "${BASE_URL}/stop"
        echo ""
        ;;
    *)
        usage
        ;;
esac
