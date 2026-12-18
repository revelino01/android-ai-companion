#!/usr/bin/env bash
# Emulator smoke test for Notes and skills: list, edit, new skill, new app note, delete, shared folder.
# Usage: notes_ui_smoke.sh app.apk outdir
set -u
APK=$1; OUT=$2; mkdir -p "$OUT"
PKG=ai.openclaw.companion
NOTES=/sdcard/Android/data/$PKG/files/agent/notes
FAIL=0
step=0
log() { echo "=== $*" | tee -a "$OUT/steps.txt"; }
shot() { step=$((step+1)); adb exec-out screencap -p > "$OUT/$(printf %02d $step)-$1.png"; }
dump() {
  rm -f "$OUT/ui.xml"
  local msg; msg=$(adb shell uiautomator dump /sdcard/ui.xml 2>&1)
  adb pull /sdcard/ui.xml "$OUT/ui.xml" >/dev/null 2>&1 || echo "dump failed: $msg" >&2
}
# The texts on screen, for the log when something is missing.
texts() {
  dump
  python3 - "$OUT/ui.xml" <<'PY'
import sys, xml.etree.ElementTree as ET
try:
    root = ET.parse(sys.argv[1]).getroot()
except Exception as e:
    print("  (no ui dump:", e, ")"); sys.exit(0)
seen = [ (n.get('text') or n.get('content-desc') or '').strip() for n in root.iter('node') ]
print("  on screen:", " | ".join(t[:40] for t in seen if t)[:1500])
PY
}
# Prints "x y" of the first node whose text (or content-desc) equals $1, ignoring case.
find_xy() {
  dump
  python3 - "$1" "$OUT/ui.xml" <<'PY'
import sys, re, xml.etree.ElementTree as ET
want = sys.argv[1].lower()
try:
    root = ET.parse(sys.argv[2]).getroot()
except Exception:
    sys.exit(1)
for n in root.iter('node'):
    if n.get('class') == 'android.widget.EditText':
        continue  # never tap a text box by the text typed into it
    t = (n.get('text') or '').strip().lower(); d = (n.get('content-desc') or '').strip().lower()
    if t == want or d == want or (want.endswith('*') and t.startswith(want[:-1])):
        x1, y1, x2, y2 = map(int, re.findall(r'\d+', n.get('bounds')))
        print((x1 + x2) // 2, (y1 + y2) // 2); sys.exit(0)
sys.exit(1)
PY
}
tap() {
  for i in 1 2 3 4 5 6; do
    if xy=$(find_xy "$1"); then adb shell input tap $xy; sleep 2; return 0; fi
    [ "${2:-}" = scroll ] && adb shell input swipe $((W/2)) $((H*3/4)) $((W/2)) $((H/4)) 400
    sleep 1
  done
  log "FAIL: no '$1' on screen"; texts | tee -a "$OUT/steps.txt"; FAIL=1; return 1
}
# The emulator's keyboard drops or swaps letters when typing fast, so type one at a time.
type_text() {
  local s=$1 c
  for ((k=0; k<${#s}; k++)); do c=${s:k:1}; [ "$c" = " " ] && c=%s; adb shell input text "$c"; sleep 0.3; done
}
expect() { if find_xy "$1" >/dev/null; then log "ok: '$1' shown"; else log "FAIL: '$1' not shown"; FAIL=1; fi; }
expect_file() { if adb shell ls "$1" >/dev/null 2>&1; then log "ok: $1 exists"; else log "FAIL: $1 missing"; FAIL=1; fi; }

adb install -r -g "$APK" || exit 1
# Screen size, for scrolling ("Physical size: 1080x2400"; an override line wins).
read W H < <(adb shell wm size | tail -1 | sed 's/.*: //; s/x/ /' | tr -d '\r')
log "screen ${W}x${H}"
adb logcat -c
adb shell am start -n $PKG/.MainActivity; sleep 6
shot main
adb shell dumpsys window | grep -E "mCurrentFocus|mFocusedApp" | tee -a "$OUT/steps.txt"
texts | tee -a "$OUT/steps.txt"
log "Open Notes and skills"
tap "Notes and skills" scroll; sleep 2; shot list
expect "General note"; expect "Settings"
adb shell ls -la $NOTES | tee -a "$OUT/steps.txt"

log "Open the general note"
tap "General note"; sleep 2; shot general-note
expect "Save"; expect "Original"
adb shell input keyevent KEYCODE_BACK; sleep 2

log "New skill"
tap "New skill"; sleep 1
type_text "Send a photo"; sleep 1; shot skill-name
tap "Create"; sleep 2; shot skill-editor
tap "Save"; sleep 2; shot skill-saved
expect_file $NOTES/skill-send-a-photo.md
adb shell cat $NOTES/skill-send-a-photo.md | tee "$OUT/skill-send-a-photo.md"
adb shell input keyevent KEYCODE_BACK; sleep 2; shot list-with-skill
expect "Skill: Send a photo"

log "New app note"
tap "New app note"; sleep 3
type_text "Clock"; sleep 2; shot app-picker
if xy=$(find_xy "Clock*"); then adb shell input tap $xy; sleep 3; else log "FAIL: Clock not in picker"; FAIL=1; fi
shot app-editor
tap "Save"; sleep 2
adb shell ls $NOTES | tee -a "$OUT/steps.txt"
adb shell input keyevent KEYCODE_BACK; sleep 2; shot list-with-clock

log "Unsaved changes ask first"
tap "General note"; sleep 2
adb shell input keyevent KEYCODE_MOVE_END; adb shell input text "x"; adb shell input keyevent KEYCODE_BACK; sleep 1
adb shell input keyevent KEYCODE_BACK; sleep 2; shot unsaved-dialog
expect "Save your changes?"
tap "Discard"; sleep 2

log "Delete the Settings note, then see it offered back"
tap "Settings"; sleep 2
tap "Delete"; sleep 1; shot delete-dialog
tap "Delete"; sleep 3; shot list-after-delete
expect "Settings (removed)"
if adb shell ls $NOTES/com.android.settings.md >/dev/null 2>&1; then log "FAIL: settings note still there"; FAIL=1; else log "ok: settings note deleted"; fi

log "Move to a shared folder (Documents)"
tap "Use a shared folder"; sleep 1
tap "Pick folder"; sleep 4; shot saf-picker
tap "Use this folder"; sleep 2; shot saf-allow
tap "Allow"; sleep 4; shot list-shared
adb shell ls -la /sdcard/Documents | tee -a "$OUT/steps.txt"
expect_file /sdcard/Documents/_system.md
expect_file /sdcard/Documents/skill-send-a-photo.md
expect "Move back to app storage"

log "Edit a note outside the app, then read it in the app"
adb shell "printf -- '---\nskill: Edited outside\nuse_when: outside\n---\n# Edited outside\n' > /sdcard/Documents/skill-edited-outside.md"
adb shell am start -n $PKG/.MainActivity; sleep 2
adb shell input keyevent KEYCODE_BACK; sleep 1
adb shell am start -n $PKG/.MainActivity; sleep 3
tap "Notes and skills" scroll; sleep 3; shot list-after-outside-edit
expect "Skill: Edited outside"

adb logcat -d -b crash > "$OUT/crash.txt"
adb logcat -d | grep -iE "NotesLocation|NoteEdit|NotesActivity|AndroidRuntime" > "$OUT/logcat.txt" || true
if grep -q "$PKG" "$OUT/crash.txt"; then log "FAIL: crash"; FAIL=1; fi
log "RESULT: $([ $FAIL = 0 ] && echo PASS || echo FAIL)"
exit $FAIL
