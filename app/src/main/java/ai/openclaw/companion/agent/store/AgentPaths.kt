package ai.openclaw.companion.agent.store

import java.io.File

/**
 * The agent folder:
 *
 *     agent/
 *       model/            model file(s)
 *       notes/            _system.md and one <package>.md per app
 *       state/last.json   hand-off from the last run (+ last.jpg)
 *       runs.db           SQLite run log
 *
 * On the phone the root is <external files dir>/agent, i.e.
 * /sdcard/Android/data/ai.openclaw.companion/files/agent.
 */
class AgentPaths(val root: File) {
    val model = File(root, "model")
    val notes = File(root, "notes")
    val state = File(root, "state")
    val lastJson = File(state, "last.json")
    val lastJpg = File(state, "last.jpg")
    val runsDb = File(root, "runs.db")

    fun ensure(): AgentPaths {
        for (dir in listOf(root, model, notes, state)) {
            if (!dir.isDirectory && !dir.mkdirs()) {
                throw java.io.IOException("Can't create ${dir.path}")
            }
        }
        return this
    }
}
