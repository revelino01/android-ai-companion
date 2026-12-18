# On-device agent loop

Claw Companion can run a small language model inside the app and use it to do short tasks on the phone, such as "open Display settings" or "turn on Wi-Fi". It uses the same screen and input code as the HTTP API; nothing goes through Termux or the network.

## How a task runs

1. You give a task in the floating panel (or with `POST /agent/run`).
2. Each step, the loop builds a short prompt and asks the model for one JSON action.
3. The harness checks the action, does it, waits for the screen to settle, and goes again.
4. The task ends with `done`, `ask` (needs input), `fail`, a stop, or a limit. The loop writes the result file and stops. The next task starts fresh.

There is no chat history. Every prompt holds only:

- the rules (fixed, in `PromptBuilder.DEFAULT_RULES`);
- the general note `notes/_system.md`, up to two skills whose `use_when` words the task mentions (`notes/skill-<name>.md`), and the note for the app on screen `notes/<package>.md`;
- the last task's result (`state/last.json`), marked as possibly unrelated;
- the current screen as a numbered list of interactive elements, from the same accessibility tree and `filter=interactive` that `/ui` uses;
- the last 3 actions and what came of them.

The rules and notes form a fixed prefix. Its model state is cached and reused while the app on screen stays the same, so most steps only process the screen part.

## Actions

The model must answer with one of these; a GBNF grammar (`ActionGrammar.kt`) makes anything else impossible:

```json
{"why":"...","action":"tap","id":12}
{"why":"...","action":"type","id":4,"text":"hello"}
{"why":"...","action":"scroll","dir":"down"}
{"why":"...","action":"back"}   // also home, wait
{"why":"...","action":"open","app":"Settings"}
{"why":"...","action":"done","app":"com.android.settings","label":"Display"}
{"why":"...","action":"ask","question":"Which contact?"}
{"why":"...","action":"fail","reason":"..."}
```

## Guards (in the harness, not the model)

- **Done is checked.** `done` names the app package and a label that should be on screen. The harness checks both against the real screen. If they don't match, the model is told why and the task goes on.
- **Step and time caps:** 15 steps and 5 minutes by default.
- **Risky taps:** before tapping an element whose label means send, pay, delete, buy and similar (English and Indonesian), the panel asks Yes or No. No ends the task as `needs_input`. No answer in 2 minutes counts as No.
- **Stuck:** if the screen doesn't change for 2 actions, the model is told; at 4 the task fails.
- **Bad replies:** a wrong element id or a bad reply is fed back; 3 bad replies in a row end the task.
- **App access** limits apply as for the API.
- **Opening the task's app:** a task that starts "Open X and ..." (or "Buka X lalu ...") has the harness open X itself when X is an installed app's exact name or package, before the model is asked. The model then sees "X is open. What's left of the task: ..." on every step. "Open X" alone ends as done once X is on screen. A page name such as "Display settings" isn't an app, so it is left to the model.
- **Opens that can't be right:** opening the app already on screen is refused (it only restarts the app), and so is opening another app while in the task's app, unless the rest of the task itself says to open one. Both count as bad replies.

## Result file

`<external files>/agent/state/last.json` is rewritten when a task ends:

It uses format 1 from [agent-storage.md](agent-storage.md#lastjson-format-1): task, status, reason, app, screen name, key labels, steps, screenshot and time.

`status` is `done`, `failed`, `needs_input` or `stopped`. When the task didn't finish, `last.jpg` holds a screenshot of where it stopped. Every step is also logged in `runs.db` (SQLite) with its prompt, the model's reply and the result. See [agent-storage.md](agent-storage.md).

## Floating panel

The accessibility service draws it as a `TYPE_ACCESSIBILITY_OVERLAY` window: a small bubble docked to a screen edge (drag to move). Tap it to type a task. While a task runs it shows a status line ("Tapping Display, step 3") and a Stop button. When the agent needs an answer, the bubble opens with the question.

The panel is left out of what the agent and the API see: UI tree reads skip overlay windows, and the panel is hidden for the moment a screenshot or `/parse` capture is taken. Taps that land on the panel's area pass through to the app below. The frame stream on port 18791 still shows the panel. Switch it off in the app under Agent → Floating bubble.

## Model

- Runtime: [llama.cpp](https://github.com/ggml-org/llama.cpp) built with the NDK (CPU only), pinned in `app/src/main/cpp/CMakeLists.txt`. It runs Qwen3.5's hybrid architecture, supports grammars and saves/restores model state.
- Default model: **Qwen3.5-2B**, GGUF, `Q4_0` (about 1.2 GB; `Q4_0` is the fastest quant on phone CPUs). Any chat GGUF that llama.cpp supports should load; the prompt uses ChatML.
- The model is not in the APK. Either tap **Choose model** in the app's Agent card and pick the `.gguf` file, or copy it to `Android/data/ai.openclaw.companion/files/agent/model/` (for example `adb push Qwen3.5-2B-Q4_0.gguf /sdcard/Android/data/ai.openclaw.companion/files/agent/model/`). The newest `.gguf` there is used.
- The model loads on the first task and unloads after 10 idle minutes.
- Settings (preferences `agent`): threads 4, context 4096, max steps 15, temperature 0.2, confirm risky taps on.

## App notes

Notes are Markdown files. `_system.md` is read for every task, `<package>.md` for the app on screen, and `skill-<name>.md` skills when the task mentions one of their words. Open **Notes and skills** in the Agent card to read, edit, add, import, share or delete them on the phone, or move them to a shared folder that any text editor can open. The app copies the bundled samples in on first run and never writes over your edits. See [agent-storage.md](agent-storage.md).
