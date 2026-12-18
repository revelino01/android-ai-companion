# Agent storage

What the on-device agent reads and writes. Code: `app/src/main/java/ai/openclaw/companion/agent/store/`.

## Folder

```
<external files dir>/agent/          = /sdcard/Android/data/ai.openclaw.companion/files/agent
  model/                             model file(s); the loop decides names
  notes/_system.md                   back, home, recents, search, common dialogs
  notes/<package>.md                 one note per app, named by exact package (com.android.settings.md)
  notes/skill-<name>.md              skills, used in any app when the task mentions their words
  notes/.seeded                      sample notes already copied once (delete a line to get that sample back)
  state/last.json                    hand-off from the last run
  state/last.jpg                     optional screenshot of the last screen
  runs.db                            SQLite run log
```

Notes are read fresh on every call, so edits apply on the next step. The folder is deleted when the app is uninstalled.

`AgentStorage.open(context)` creates the folder, copies the sample notes in `assets/agent/notes/` once each (an edited or deleted sample is never put back), and marks runs left `running` by a crash as `stopped`.

## Editing notes

In the app: **Agent card > Notes and skills** lists the general note, one note per app and the skills.

- Tap a note to edit it as plain Markdown. **Save** writes it (and sets `updated:` to today); the agent uses it from the next step. Leaving with unsaved changes asks first.
- **New app note** picks an app from the installed list and starts from a template (Screen, How to, Rules, Learned).
- **New skill** asks for a name and starts `skill-<name>.md` from a template.
- **Import** takes a `.md` file. The note's `package:` or `skill:` line names it; otherwise its file name, otherwise you pick the app. Nothing is written until Save, and Save replaces a note with the same name.
- **Share** sends the note as a `.md` file (chat, email, Drive), so people can trade notes.
- **Original** puts the shipped text back in the editor; **Delete** removes the note. A deleted shipped note shows as "(removed)" in the list, and opening it brings back the original.

### Shared folder

`Android/data` can't be opened by most file managers and text editors on Android 11+ (and on some phones not even by adb), so the notes can live in a folder you pick instead: **Use a shared folder**, then pick or create one, e.g. `Documents/AI Companion/notes`. The app keeps access to it through the system file picker (Storage Access Framework, a persisted tree permission; no storage permission). Then any text editor, Obsidian or a sync app like Syncthing can change the notes, and the agent reads them from there.

- Moving to a folder copies your notes in; notes already in that folder are kept (a folder synced from another phone wins). `.seeded` moves along, so a sample you deleted stays deleted.
- **Move back to app storage** copies the folder's notes back over the app's copies (the folder was the live one). The files in the folder are left alone.
- If the app loses access to the folder (folder deleted, permission removed), it falls back to app storage and the Notes screen says so.
- Code: `NotesLocation` picks the folder, `SafNoteDir` reads and writes it, `FileNoteDir` is app storage. Both are `NoteDir`; `FileAppNotes` asks for the current one on every call.

Old way, still works while notes are in app storage:

```
adb pull /sdcard/Android/data/ai.openclaw.companion/files/agent/notes .
adb push com.whatsapp.md /sdcard/Android/data/ai.openclaw.companion/files/agent/notes/
```

## Notes

The note is picked by the exact package name Claw reports in `app.package`. No embeddings. If notes outgrow the prompt later, an optional `sqlite-vec` table in runs.db or a separate notes.db can index sections; nothing here depends on that.

```markdown
---
package: com.android.settings
app_version: Android 15        # the version the note was checked on
updated: 2026-12-17            # when you last reviewed it
---
# Settings

## Screen: Wi-Fi
What is on the screen and how to get around it. Describe what to look for, not exact ids,
so small app updates don't break the note.

## How to
- Turn Wi-Fi on or off: open Wi-Fi, tap the switch at the top.

## Stops
Any other `##` section is kept and given to the model too (rules, stops, tips).

## Learned
- 2026-12-18: Wi-Fi is under Network on this phone
```

- Every part is optional; a note without a header still loads (package from the file name).
- `## Screen: <name>`: one per screen. `## How to`: `- ` bullets, indented lines continue a bullet. `## Learned`: `- YYYY-MM-DD: text`.
- The agent only ever appends to `## Learned` (`AppNotes.appendLearned`), one line of at most 300 characters, skipping exact repeats. A missing note gets a stub. Nothing else in your note is touched. Review the lines and move what's right into the sections above.
- `AppNote.promptText(maxChars, screen)` cuts a note to a budget: current screen, How to, your other sections, other screens, Learned (newest first). Whole blocks while they fit, then one cut block.
- `AppNote.ref` is `package@<first 12 hex of sha256>`, logged with each run so a step can be traced to the exact note text.

### Skills

A skill is a note that isn't about one app: `skill-<name>.md` (lowercase letters, digits and dashes).

```markdown
---
skill: Send a photo
use_when: photo, picture, image   # comma separated words or phrases
updated: 2026-12-18
---
# Send a photo

## How to
- Open the chat, tap the attach (paperclip) button, pick Gallery, then the photo, then Send.

## Rules
- Ask before sending.
```

- At the start of a run the agent picks up to 2 skills whose `use_when` words appear in the task as whole words (a plural s or es counts), most matches first. No embeddings.
- They go in the prompt under `# Skills for this task`, after the general note, sharing about 1,200 characters, and stay the same for the whole run. Their refs are logged in `runs.notes_json`.
- A skill without `use_when` words is never used.

## last.json (format 1)

Written once when a run ends, instead of a chat reply. The next command starts from it.

```json
{
  "format": 1,
  "task": "Open Wi-Fi settings",
  "status": "done",
  "reason": "Wi-Fi page is open",
  "app": {"package": "com.android.settings", "label": "Settings"},
  "screen": "Wi-Fi",
  "labels": ["Wi-Fi", "Use Wi-Fi", "Saved networks"],
  "steps": 3,
  "screenshot": "last.jpg",
  "at": "2026-12-17T14:30:00Z",
  "run_id": 12
}
```

- `status`: `done`, `failed`, `needs_input` or `stopped` (your Stop button, or a crash). Never `running`.
- `reason`: one line, at most 200 characters. `task` at most 500.
- `app` is null when unknown. `screen` is the screen name in the note's words, or null.
- `labels`: key visible labels, most useful first, at most 30 of 80 characters, no repeats.
- `screenshot`: `"last.jpg"` next to last.json, or null. Writing a state without a screenshot deletes the old last.jpg.
- Writes go through a temp file and a rename, so a reader never sees half a file.

## runs.db (schema 1, `PRAGMA user_version = 1`)

For debugging and as fine-tuning data. Never fed to the model. Times are epoch milliseconds (UTC).

```sql
runs(
  id INTEGER PRIMARY KEY,
  prompt TEXT NOT NULL,                 -- the command you gave
  status TEXT NOT NULL,                 -- running | done | failed | needs_input | stopped
  reason TEXT,
  app_start TEXT, app_end TEXT, screen_end TEXT,
  started_at INTEGER NOT NULL, ended_at INTEGER,
  step_count INTEGER NOT NULL,          -- counted from steps when the run ends
  model TEXT,                           -- model file or name
  harness_version TEXT,                 -- Claw Companion version, e.g. "0.0.42 (42)"
  notes_json TEXT NOT NULL,             -- ["_system@1a2b3c4d5e6f", "com.android.settings@..."]
  rating INTEGER                        -- yours: 1 good, -1 bad, NULL not rated
)

steps(
  id INTEGER PRIMARY KEY,
  run_id INTEGER NOT NULL REFERENCES runs(id) ON DELETE CASCADE,
  step INTEGER NOT NULL,                -- 1, 2, 3...; UNIQUE(run_id, step)
  started_at INTEGER NOT NULL, ended_at INTEGER,
  app_before TEXT, app_after TEXT,      -- package on screen before and after the action
  prompt_sha256 TEXT NOT NULL,          -- sha256 of the exact prompt text
  prompt_text TEXT,                     -- the exact prompt (NULL if opened with keepPromptText=false)
  model_output TEXT NOT NULL,           -- raw, unedited
  action_json TEXT,                     -- the action the harness parsed; NULL if it couldn't
  parse_error TEXT,
  result_json TEXT,                     -- what the Claw API answered
  ok INTEGER NOT NULL,                  -- 1 the action ran without an error
  verified INTEGER,                     -- 1 screen changed as expected, 0 it didn't, NULL not checked
  error TEXT,
  model_ms INTEGER, tokens_in INTEGER, tokens_out INTEGER
)

VIEW training_steps  -- steps joined with their run, finished runs only:
  run_id, task, run_status, rating, model, step, prompt_sha256, prompt_text,
  model_output, action_json, ok, verified, app_before, app_after
```

### Training export

`RunLog.trainingExamples(TrainingFilter)` reads `training_steps`. By default: runs that ended `done`, steps that ran ok, verified or not checked (never a failed check), runs you rated -1 left out, steps without prompt text left out. `onlyVerified`, `minRating` and `runStatuses` narrow it.

`SqliteRunLog.writeJsonl(examples, writer)` writes chat-format SFT lines:

```json
{"messages":[{"role":"user","content":"<exact prompt>"},{"role":"assistant","content":"<raw model output>"}],
 "meta":{"run_id":3,"step":1,"task":"Open Wi-Fi","action":{"action":"tap","id":1},"verified":true,"run_status":"done","rating":1}}
```

### Export button (debug builds)

Debug builds show **Export logs to Downloads** in the Agent card. It writes `Download/AI Companion/agent-<yyyyMMdd-HHmmss>/` through MediaStore (Android 10+, no storage permission): a consistent copy of `runs.db` (`VACUUM INTO`, or a checkpoint and copy on older SQLite), `last.json` and `last.jpg`, `notes/*.md`, `logcat.txt` (the app's own log lines, crashes and accessibility service connects and unbinds included) and `info.txt` (phone, Android, app version, whether restricted settings are allowed). Downloads can be read where `Android/data` can't, for example `adb pull "/sdcard/Download/AI Companion"`.

Without the app, the same data comes out of a pulled runs.db with `sqlite3`:

```
adb pull /sdcard/Android/data/ai.openclaw.companion/files/agent/runs.db
sqlite3 runs.db "SELECT prompt_text, model_output FROM training_steps WHERE run_status='done' AND ok=1 AND (verified IS NULL OR verified=1) AND (rating IS NULL OR rating>=0)"
```

Schema changes bump `user_version` and add a migration in `SqliteRunLog.migrate()`; an app that finds a newer schema refuses to open it rather than guess.
