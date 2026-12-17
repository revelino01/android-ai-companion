#!/usr/bin/env bash
# Runs a few short tasks through the in-app agent on a booted emulator and prints what happened.
# Usage: tools/agent_emulator_test.sh <app.apk> <model.gguf> <out dir>
# Needs a rootable image (google_apis), adb, curl, jq and sqlite3 on the host.
set -uo pipefail
APK=$1; MODEL=$2; OUT=$3
PKG=ai.openclaw.companion
API=http://127.0.0.1:18790
mkdir -p "$OUT"
say() { echo; echo "=== $*"; }

adb wait-for-device
until [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; do sleep 2; done
adb root >/dev/null 2>&1; sleep 4; adb wait-for-device
until [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; do sleep 2; done

say "Emulator"
echo "Android $(adb shell getprop ro.build.version.release | tr -d '\r'), ABI $(adb shell getprop ro.product.cpu.abi | tr -d '\r'), $(adb shell nproc | tr -d '\r') cores"
adb shell grep MemTotal /proc/meminfo
echo "SIMD: $(adb shell grep -m1 flags /proc/cpuinfo | tr ' ' '\n' | tr -d '\r' | grep -xE 'sse4_2|avx|avx2|fma|f16c|bmi2' | tr '\n' ' ')"

say "Install"
adb install -r -g "$APK" || exit 1
adb shell run-as $PKG mkdir -p files shared_prefs
DATA=$(adb shell run-as $PKG pwd | tr -d '\r')
adb push "$MODEL" /data/local/tmp/model.gguf >/dev/null || exit 1
adb shell "cat /data/local/tmp/model.gguf | run-as $PKG sh -c 'cat > files/model.gguf'"
adb shell rm /data/local/tmp/model.gguf
adb shell run-as $PKG ls -l files/model.gguf

cat > "$OUT/agent.xml" <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="model">$DATA/files/model.gguf</string>
    <int name="threads" value="4" />
    <int name="minutes" value="10" />
    <boolean name="panel" value="true" />
</map>
XML
cat > "$OUT/ai_companion_prefs.xml" <<'XML'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <boolean name="service_enabled" value="true" />
</map>
XML
for f in agent.xml ai_companion_prefs.xml; do
  adb push "$OUT/$f" /data/local/tmp/$f >/dev/null
  adb shell "cat /data/local/tmp/$f | run-as $PKG sh -c 'cat > shared_prefs/$f'"
done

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
curl -s $API/health; echo
sleep 3
curl -s "$API/ui?filter=interactive" | head -c 300; echo

# Runs one task; $2 = "home" to start from the home screen, "settings" to start in Settings.
run_task() {
  local task=$1 start=$2 before after phase t0 t1 st
  if [ "$start" = settings ]; then adb shell am start -a android.settings.SETTINGS >/dev/null; else adb shell input keyevent KEYCODE_HOME; fi
  sleep 3
  before=$(curl -s $API/agent/status | jq -r '.data.last.runId // 0')
  say "Task: $task (from $start)"
  t0=$(date +%s)
  curl -s -X POST $API/agent/run -H 'Content-Type: application/json' -d "$(jq -nc --arg t "$task" '{task:$t}')" | jq -c '.data | {phase,status}' 
  while :; do
    sleep 3
    st=$(curl -s $API/agent/status)
    phase=$(echo "$st" | jq -r '.data.phase')
    after=$(echo "$st" | jq -r '.data.last.runId // 0')
    t1=$(date +%s)
    if [ "$phase" = confirm ]; then
      echo "Asked: $(echo "$st" | jq -r '.data.question'); answering No"
      curl -s -X POST $API/agent/answer -H 'Content-Type: application/json' -d '{"yes":false}' >/dev/null
    fi
    if [ "$phase" = idle ] && [ "$after" != "$before" ]; then break; fi
    if [ $((t1 - t0)) -gt 900 ]; then echo "Gave up waiting after 15 min"; curl -s -X POST $API/agent/stop >/dev/null; sleep 5; break; fi
  done
  echo "Wall time: $((t1 - t0)) s"
  curl -s $API/agent/status | jq -c '.data.last | {status, reason, app, screen, steps}'
  echo "On screen now: $(adb shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | tr -s ' ')"
  if [ "$(curl -s $API/agent/status | jq -r '.data.last.status')" != done ]; then
    echo "Screen tree at the end (interactive):"
    curl -s "$API/ui?filter=interactive" | jq -c '.' | head -c 4000; echo
  fi
}

run_task "Open Display settings" home
run_task "Turn on dark theme" home
run_task "Open Wi-Fi settings" home
run_task "Go to the home screen" settings
run_task "Open the Clock app and show the alarms" home
run_task "Open the battery settings" home

say "Collect"
adb shell input keyevent KEYCODE_HOME
adb pull /data/media/0/Android/data/$PKG/files/agent "$OUT/agent" >/dev/null 2>&1 || adb pull /sdcard/Android/data/$PKG/files/agent "$OUT/agent" >/dev/null
adb logcat -d > "$OUT/logcat.txt"
DB="$OUT/agent/runs.db"
if [ -f "$DB" ]; then
  say "Runs"
  sqlite3 -header -column "$DB" "SELECT r.id, r.status, r.step_count AS steps, round((r.ended_at - r.started_at)/1000.0) AS secs,
    (SELECT round(avg(model_ms)/1000.0,1) FROM steps s WHERE s.run_id = r.id) AS model_s_avg,
    (SELECT max(tokens_in) FROM steps s WHERE s.run_id = r.id) AS max_tok_in,
    substr(r.prompt,1,40) AS task, substr(r.reason,1,90) AS reason FROM runs r ORDER BY r.id"
  say "Steps"
  sqlite3 -separator ' | ' "$DB" "SELECT run_id, step, round(model_ms/1000.0,1)||'s', tokens_in, tokens_out, ok, ifnull(verified,'-'),
    replace(ifnull(action_json, 'PARSE ERROR: '||ifnull(parse_error,'')),char(10),' '), ifnull(error,''), app_after FROM steps ORDER BY run_id, step"
  say "Raw replies"
  sqlite3 -separator ' | ' "$DB" "SELECT run_id, step, replace(model_output,char(10),' ') FROM steps ORDER BY run_id, step"
  say "First prompt (system part, once)"
  sqlite3 "$DB" "SELECT prompt_text FROM steps ORDER BY run_id, step LIMIT 1" | sed -n '/<|im_start|>system/,/<|im_end|>/p' | head -c 5000; echo
  say "What the model saw (user part) at steps 2, 3 and the last step of each run"
  for r in $(sqlite3 "$DB" "SELECT id FROM runs ORDER BY id"); do
    for s in $(sqlite3 "$DB" "SELECT step FROM steps WHERE run_id=$r AND (step IN (2,3) OR step=(SELECT max(step) FROM steps WHERE run_id=$r)) ORDER BY step"); do
      echo "--- run $r step $s"
      sqlite3 "$DB" "SELECT prompt_text FROM steps WHERE run_id=$r AND step=$s" | sed -n '/<|im_start|>user/,/<|im_end|>/p' | head -c 2500; echo
    done
  done
else
  echo "No runs.db"; ls -R "$OUT/agent" 2>/dev/null | head
fi
say "Model and crash log"
grep -E "ClawLlm|AgentController|FATAL|AndroidRuntime|libclaw|SIGILL|SIGSEGV" "$OUT/logcat.txt" | tail -60
