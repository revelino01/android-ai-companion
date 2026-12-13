package ai.openclaw.companion.uitree

/**
 * Keeps the nodes from the latest GET /ui so a client can act on a node by its id
 * (POST /ui/set) instead of a viewId, which many fields lack or share.
 *
 * Only the newest tree is kept. A request that names an older treeId is refused, because
 * the screen may have changed since that read. [T] is AccessibilityNodeInfo on the phone.
 * Pure Kotlin, JVM testable. UI tree mode only: it knows nothing about parse or streaming.
 */
class UiTreeStore<T> {

    sealed interface Lookup<out T> {
        data class Found<T>(val treeId: String, val id: Int, val node: T) : Lookup<T>
        /** [latestTreeId] is null when the tree has not been read yet. */
        data class Stale(val latestTreeId: String?) : Lookup<Nothing>
        data class NoSuchNode(val treeId: String, val count: Int) : Lookup<Nothing>
    }

    private class Snapshot<T>(val treeId: String, val nodes: List<T>)

    private var counter = 0L
    @Volatile
    private var latest: Snapshot<T>? = null

    /** Stores the nodes of a new read under the next treeId ("u1", "u2", ...). Node id = list index. */
    @Synchronized
    fun store(nodes: List<T>): String {
        counter++
        val treeId = "u$counter"
        latest = Snapshot(treeId, nodes.toList())
        return treeId
    }

    fun latestTreeId(): String? = latest?.treeId

    fun lookup(treeId: String, id: Int): Lookup<T> {
        val snapshot = latest
        if (snapshot == null || snapshot.treeId != treeId) return Lookup.Stale(snapshot?.treeId)
        if (id < 0 || id >= snapshot.nodes.size) return Lookup.NoSuchNode(treeId, snapshot.nodes.size)
        return Lookup.Found(treeId, id, snapshot.nodes[id])
    }
}

/**
 * Checks a POST /ui/set body before anything touches the screen.
 * Returns an error message for a 400 answer, or null when the request is complete.
 */
fun validateSetValue(treeId: String?, id: Int?, text: String?): String? = when {
    treeId.isNullOrBlank() -> "Missing treeId. Read the tree with GET /ui first and pass its treeId."
    id == null -> "Missing id. Pass the node's id from GET /ui."
    text == null -> "Missing text. Pass \"text\": \"...\" (an empty string clears the field)."
    else -> null
}
