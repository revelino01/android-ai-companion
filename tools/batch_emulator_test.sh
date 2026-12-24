#!/usr/bin/env bash
# Checks POST /batch on a booted emulator: every action step, the closing look, settling,
# the removed single action routes (410) and the CLI scripts.
# Usage: tools/batch_emulator_test.sh <app.apk> <out dir>
# Needs adb, curl, jq and python3 on the host.
set -uo pipefail
APK=$1; OUT=$2
PKG=ai.openclaw.companion
API=http://127.0.0.1:18790
CLI_DIR=skills/ai-companion/scripts
mkdir -p "$OUT"
PASS=0; FAIL=0
say() { echo; echo "=== $*"; }
ok() { PASS=$((PASS + 1)); echo "PASS: $*"; }
bad() { FAIL=$((FAIL + 1)); echo "FAIL: $*"; }
# check <name> <jq filter that must print true> <json>
check() { if [ "$(printf '%s' "$3" | jq -r "$2" 2>/dev/null)" = true ]; then ok "$1"; else bad "$1"; printf '%s' "$3" | jq -c 'del(.data.ui, .data.screenshot.base64)' 2>/dev/null | head -c 1500; echo; fi; }
batch() { curl -s --max-time 120 -X POST $API/batch -H 'Content-Type: application/json' -d "$1"; }
# Short view of a batch answer: steps without the tree, and the app on screen at the end.
brief() { printf '%s' "$1" | jq -c '{success, error, steps: [.data.steps[]? | {op, ok, error, settledMs, stillChanging}], app: .data.ui.app.package}'; }
# All texts in the closing tree, lower case.
texts() { printf '%s' "$1" | jq -r '[.data.ui | .. | objects | (.text // empty), (.label // empty), (.contentDescription // empty)] | join(" | ") | ascii_downcase'; }

adb wait-for-device
until [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; do sleep 2; done

say "Install"
adb install -r -g "$APK" || exit 1
cat > "$OUT/ai_companion_prefs.xml" <<'XML'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <boolean name="service_enabled" value="true" />
</map>
XML
adb shell run-as $PKG mkdir -p shared_prefs
adb push "$OUT/ai_companion_prefs.xml" /data/local/tmp/ai_companion_prefs.xml >/dev/null
adb shell "cat /data/local/tmp/ai_companion_prefs.xml | run-as $PKG sh -c 'cat > shared_prefs/ai_companion_prefs.xml'"

say "Start"
adb shell settings put secure enabled_accessibility_services $PKG/$PKG.service.ClawAccessibilityService
adb shell settings put secure accessibility_enabled 1
adb shell am start-foreground-service -n $PKG/.service.ClawForegroundService
adb forward tcp:18790 tcp:18790
up=0
for i in $(seq 1 30); do
  if curl -sf $API/health >/dev/null; then up=1; break; fi; sleep 2
done
if [ $up = 0 ]; then
  echo "Server didn't start from am; trying the app's Start button"
  adb shell am start -n $PKG/.MainActivity; sleep 4
  adb shell uiautomator dump /data/local/tmp/ui.xml >/dev/null
  xy=$(adb shell cat /data/local/tmp/ui.xml | grep -o 'text="Start"[^>]*bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' | grep -o '\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]' | tr '[],' '   ' | awk '{print int(($1+$3)/2), int(($2+$4)/2)}')
  [ -n "$xy" ] && adb shell input tap $xy; sleep 3; adb shell input keyevent BACK
  for i in $(seq 1 20); do curl -sf $API/health >/dev/null && up=1 && break; sleep 2; done
fi
[ $up = 1 ] || { echo "Server never came up"; adb logcat -d | tail -80; exit 1; }
for i in $(seq 1 20); do
  [ "$(curl -s $API/health | jq -r .data.accessibility)" = true ] && break; sleep 2
done
curl -s $API/health; echo
H=$(curl -s $API/health)
check "health reports accessibility on" '.data.accessibility == true' "$H"
W=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); SW=${W%x*}; SH=${W#*x}
echo "Screen ${SW}x${SH}"

say "Removed single action routes answer 410"
for r in /tap /swipe /longpress /scroll /press /type /ui/click /ui/set /parse/tap; do
  body=$(curl -s -w '\n%{http_code}' -X POST $API$r -H 'Content-Type: application/json' -d '{"x":1,"y":1}')
  code=$(printf '%s' "$body" | tail -1)
  if [ "$code" = 410 ] && printf '%s' "$body" | head -1 | jq -e '.error | test("/batch")' >/dev/null; then ok "$r -> 410"; else bad "$r -> $code"; echo "$body"; fi
done

say "Reads and other routes stay"
for r in "/ui?filter=interactive" /device /health "/packages?limit=1"; do
  code=$(curl -s -o /dev/null -w '%{http_code}' "$API$r")
  [ "$code" = 200 ] && ok "GET $r -> 200" || bad "GET $r -> $code"
done
code=$(curl -s -o /dev/null -w '%{http_code}' -X POST $API/ui/find -H 'Content-Type: application/json' -d '{"text":"Settings"}')
[ "$code" = 200 ] && ok "POST /ui/find -> 200" || bad "POST /ui/find -> $code"
R=$(curl -s -X POST $API/intent -H 'Content-Type: application/json' -d '{"package":"com.android.settings"}')
check "POST /intent still opens an app" '.success == true' "$R"
sleep 2

fresh_settings() { adb shell am force-stop com.android.settings; adb shell am force-stop com.google.android.settings.intelligence; }
say "SMS: read only, no send permission or route"
code=$(curl -s -o /dev/null -w '%{http_code}' -X POST $API/sms/send -H 'Content-Type: application/json' -d '{"phone":"+10000000000","message":"x"}')
[ "$code" = 404 ] && ok "POST /sms/send -> 404" || bad "POST /sms/send -> $code"
code=$(curl -s -o /dev/null -w '%{http_code}' "$API/sms?limit=1")
[ "$code" = 200 ] && ok "GET /sms -> 200" || bad "GET /sms -> $code"
PERMS=$(adb shell dumpsys package $PKG | tr -d '\r')
if printf '%s' "$PERMS" | grep -q 'android.permission.SEND_SMS'; then bad "SEND_SMS still requested"; else ok "SEND_SMS not requested"; fi
printf '%s' "$PERMS" | grep -q 'android.permission.READ_SMS' && ok "READ_SMS still requested" || bad "READ_SMS missing"
R=$(python3 "$CLI_DIR/companion.py" sms --limit 1 2>&1)
check "companion.py sms reads" '.success == true' "$R"
python3 "$CLI_DIR/companion.py" sms --send-to 1 --message x >/dev/null 2>&1 && bad "companion.py still takes --send-to" || ok "companion.py has no --send-to"

say "Accessibility service description"
A11Y=$(adb shell dumpsys accessibility | tr -d '\r')
printf '%s' "$A11Y" | grep -i "ai agents" | head -3
printf '%s' "$A11Y" | grep -qi "ai agents" && ok "service shows its description" || echo "NOTE: dumpsys accessibility doesn't print the description on this image"

say "Launch + closing UI tree (default after)"
fresh_settings
batch '{"steps":[{"press":"home"}],"after":"none"}' >/dev/null
T0=$(date +%s%N)
R=$(batch '{"steps":[{"launch":{"action":"android.settings.SETTINGS"}}]}')
T1=$(date +%s%N)
brief "$R"; echo "Wall time: $(( (T1 - T0) / 1000000 )) ms"
check "launch step ok" '.success == true and .data.steps[0].ok == true' "$R"
check "closing look is the UI tree with a treeId" '.data.after == "ui" and (.data.ui.treeId | startswith("u"))' "$R"
check "closing tree shows Settings" '.data.ui.app.package == "com.android.settings"' "$R"
check "launch step has settledMs" '.data.steps[0].settledMs != null' "$R"

say "ui_click by text"
R=$(batch '{"steps":[{"ui_click":{"text":"Network & internet"}}]}')
brief "$R"
check "ui_click Network & internet ok" '.success == true and .data.steps[0].clicked != null' "$R"
echo "$(texts "$R")" | head -c 400; echo
if texts "$R" | grep -q 'airplane\|internet'; then ok "closing tree shows the Network screen"; else bad "closing tree shows the Network screen"; fi
R=$(batch '{"steps":[{"ui_click":{"text":"No such button here"}}]}')
check "ui_click with no match fails with a reason" '.success == false and (.data.steps[0].error | test("matches"))' "$R"

say "press back with repeat, then the tree id rules"
R=$(batch '{"steps":[{"press":{"key":"back","repeat":2}}]}')
brief "$R"
check "press back x2 ok" '.success == true and .data.steps[0].repeat == 2' "$R"
check "back twice leaves Settings" '.data.ui.app.package != "com.android.settings"' "$R"
R=$(batch '{"steps":[{"press":"home"},{"ui_click":{"id":1}}]}')
check "id after a screen change without a ui step is refused (400)" '.success == false and (.error | test("ids are not allowed"))' "$R"
R=$(batch '{"steps":[{"wait":1}],"parse":false}')
check "old parse option gives a hint" '.success == false and (.error | test("after"))' "$R"
R=$(batch '{"steps":[{"parse":true}]}')
check "parse step on the standard APK is refused (501)" '.success == false and (.error | test("parse"))' "$R"

say "Gestures on the home screen and in Settings"
R=$(batch "{\"steps\":[{\"press\":\"home\"},{\"swipe\":{\"x1\":$((SW/2)),\"y1\":$((SH*3/4)),\"x2\":$((SW/2)),\"y2\":$((SH/4)),\"duration\":250}}]}")
brief "$R"
check "home then swipe up ok" '.success == true and .data.steps[1].ok == true' "$R"
R=$(batch "{\"steps\":[{\"press\":\"home\"},{\"longpress\":{\"x\":$((SW/2)),\"y\":$((SH/2)),\"duration\":800}}]}")
brief "$R"
check "longpress ok" '.success == true and .data.steps[1].ok == true' "$R"
R=$(batch '{"steps":[{"press":"back"},{"press":"home"},{"launch":"com.android.settings"},{"scroll":"down"},{"scroll":{"direction":"up"}}]}')
brief "$R"
check "launch by package, scroll down and up ok" '.success == true and .data.completed == 5' "$R"
R=$(batch "{\"steps\":[{\"tap\":{\"x\":$((SW/2)),\"y\":$((SH/2))}},{\"press\":\"back\"}]}")
check "tap then back ok" '.success == true' "$R"

say "Typing: ui_set by node id, type, insert, editing keys"
fresh_settings
batch '{"steps":[{"press":"home"},{"launch":"com.android.settings"}],"after":"none"}' >/dev/null
R=$(batch '{"steps":[{"ui_click":{"text":"Search settings"}}]}')
brief "$R"
check "open Settings search" '.success == true' "$R"
TREE=$(printf '%s' "$R" | jq -r '.data.ui.treeId')
FIELD=$(printf '%s' "$R" | jq -r '[.data.ui | .. | objects | select(.editable == true) | .id] | first // empty')
echo "tree $TREE field $FIELD"
[ -n "$FIELD" ] && ok "closing tree after opening search shows the field" || {
  bad "closing tree after opening search shows the field"
  echo "Closing tree texts: $(texts "$R" | head -c 300)"
  R=$(curl -s "$API/ui?filter=interactive")
  TREE=$(printf '%s' "$R" | jq -r '.data.treeId')
  FIELD=$(printf '%s' "$R" | jq -r '[.data | .. | objects | select(.editable == true) | .id] | first // empty')
  echo "Fresh GET /ui: tree $TREE field $FIELD"
}
if [ -n "$FIELD" ]; then
  R=$(batch "{\"steps\":[{\"ui_set\":{\"treeId\":\"$TREE\",\"id\":$FIELD,\"text\":\"wifi\"}}]}")
  brief "$R"
  check "ui_set with your own treeId" '.success == true and .data.steps[0].text == "wifi"' "$R"
  # A ui step then ui_set by id with no treeId, in one batch.
  R=$(batch "{\"steps\":[{\"ui\":true},{\"ui_set\":{\"id\":$FIELD,\"text\":\"display\"}}]}")
  brief "$R"
  check "ui step then ui_set without treeId" '.success == true and .data.steps[1].text == "display"' "$R"
else
  bad "no editable field found in Settings search"
fi
R=$(batch '{"steps":[{"type":"network"}]}')
brief "$R"
check "type into the focused field" '.success == true' "$R"
R=$(batch '{"steps":[{"press":{"key":"backspace","repeat":3}},{"type":{"text":"s","mode":"insert"}}]}')
brief "$R"
check "backspace x3 then insert" '.success == true and .data.steps[0].repeat == 3' "$R"
NOW=$(printf '%s' "$R" | jq -r '[.data.ui | .. | objects | select(.editable == true) | .text] | first // ""')
echo "Field now: $NOW"
[ "$NOW" = "netws" ] && ok "field reads netws (network, 3 backspaces, then s)" || bad "field reads netws, got '$NOW'"
R=$(batch '{"steps":[{"press":"home"},{"type":"x"}]}')
check "type with no focused field fails with a reason" '.success == false and .data.failedStep == 1 and (.data.steps[1].error | length > 0)' "$R"
check "a failed batch still ends with the UI tree" '.data.ui.treeId != null' "$R"

say "Other closing looks"
R=$(batch '{"steps":[{"press":"home"}],"after":"none"}')
check "after none has no tree" '.success == true and (.data | has("ui") | not)' "$R"
R=$(batch '{"steps":[{"press":"home"}],"after":"screenshot"}')
printf '%s' "$R" | jq -c '{success, after: .data.after, shot: (.data.screenshot | if . then del(.base64) else null end), afterError: .data.afterError}'
check "after screenshot returns a JPEG" '.data.screenshot.format == "jpeg" and (.data.screenshot.base64 | length > 1000)' "$R"
R=$(batch '{"steps":[{"press":"home"}],"filter":"all"}')
check "filter all closing tree" '.success == true and .data.ui.treeId != null' "$R"

say "Settle timings"
for s in true false; do
  fresh_settings
  T0=$(date +%s%N)
  R=$(batch "{\"steps\":[{\"press\":\"home\"},{\"launch\":\"com.android.settings\"},{\"ui_click\":{\"text\":\"Network & internet\"}},{\"press\":\"back\"}],\"settle\":$s}")
  T1=$(date +%s%N)
  echo "settle=$s: $(( (T1 - T0) / 1000000 )) ms, $(printf '%s' "$R" | jq -c '[.data.steps[] | {op, ok, settledMs}]')"
done
check "settle=false still runs the batch" '.data.completed >= 2' "$R"

say "CLI (companion.py)"
fresh_settings
PY="python3 $CLI_DIR/companion.py"
$PY press home --after none >/dev/null && ok "companion press home" || bad "companion press home"
$PY batch '[{"launch":"com.android.settings"}]' > "$OUT/cli_batch.json" && ok "companion batch" || bad "companion batch"
check "companion batch prints the closing tree" '.data.ui.app.package == "com.android.settings"' "$(cat "$OUT/cli_batch.json")"
$PY ui interactive --find "Network & internet" --click > "$OUT/cli_click.txt" && grep -q "Clicked node" "$OUT/cli_click.txt" && ok "companion ui --find --click" || { bad "companion ui --find --click"; tail -5 "$OUT/cli_click.txt"; }
$PY scroll down --after none >/dev/null && ok "companion scroll" || bad "companion scroll"
$PY swipe $((SW/2)) $((SH*2/3)) $((SW/2)) $((SH/3)) --after none >/dev/null && ok "companion swipe" || bad "companion swipe"
$PY tap $((SW/2)) 5 --after none >/dev/null && ok "companion tap" || bad "companion tap"
$PY longpress $((SW/2)) $((SH/2)) --duration 700 --after none >/dev/null && ok "companion longpress" || bad "companion longpress"
$PY press back --repeat 2 --after none >/dev/null && ok "companion press --repeat" || bad "companion press --repeat"
$PY batch '[{"press":"home"}]' --after none --settle off >/dev/null && ok "companion batch --settle off" || bad "companion batch --settle off"
$PY type "x" --after none >/dev/null; [ $? = 1 ] && ok "companion type with no field exits 1" || bad "companion type with no field exits 1"

say "CLI (companion.sh curl fallback, without companion.py next to it)"
TMP=$(mktemp -d); cp $CLI_DIR/companion.sh "$TMP/"
R=$(bash "$TMP/companion.sh" press home)
check "companion.sh press goes through /batch" '.success == true and .data.steps[0].op == "press"' "$R"
R=$(bash "$TMP/companion.sh" tap $((SW/2)) $((SH/2)))
check "companion.sh tap goes through /batch" '.success == true and .data.steps[0].op == "tap"' "$R"
R=$(bash "$TMP/companion.sh" scroll down)
check "companion.sh scroll goes through /batch" '.data.steps[0].op == "scroll"' "$R"

say "Settle log (ClawSettle)"
adb logcat -d -s ClawSettle:D | tail -150

say "Collect"
batch '{"steps":[{"press":"home"}],"after":"none"}' >/dev/null
adb logcat -d > "$OUT/logcat.txt"
say "Result: $PASS passed, $FAIL failed"
[ $FAIL = 0 ]
