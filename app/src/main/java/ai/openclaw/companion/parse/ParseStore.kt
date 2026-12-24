package ai.openclaw.companion.parse

/**
 * Keeps the latest /parse result so a client can tap an element by its short id
 * (a tap step in POST /batch) instead of copying coordinates. Pure Kotlin, JVM testable.
 *
 * Only the newest parse is kept. A tap that names an older parseId is refused, because
 * the screen may have changed since that parse. A parse also expires as soon as anything
 * acts on the screen (a tap, swipe, key press or typing, from any route or port): each
 * snapshot keeps the phone's action count from when it was taken.
 */
class ParseStore {

    data class Item(
        val id: Int,
        val type: String,
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    ) {
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2
    }

    data class Snapshot(
        val parseId: String,
        val width: Int,
        val height: Int,
        val elapsedMs: Long,
        val items: List<Item>,
        /** The phone's action count when the screen was captured for this parse. */
        val actionSeq: Long = 0L
    )

    sealed interface Lookup {
        data class Found(val parseId: String, val item: Item) : Lookup
        /** [latestParseId] is null when nothing has been parsed yet. */
        data class Stale(val latestParseId: String?) : Lookup
        data class NoSuchElement(val parseId: String, val count: Int) : Lookup
        /** [parseId] is the latest parse, but something acted on the screen after it was taken. */
        data class Expired(val parseId: String) : Lookup
    }

    private var counter = 0L
    @Volatile
    private var latest: Snapshot? = null

    /** Stores a new parse result under the next parseId ("p1", "p2", ...) and returns it. */
    @Synchronized
    fun store(width: Int, height: Int, elapsedMs: Long, items: List<Item>, actionSeq: Long = 0L): Snapshot {
        counter++
        val snapshot = Snapshot("p$counter", width, height, elapsedMs, items, actionSeq)
        latest = snapshot
        return snapshot
    }

    fun latest(): Snapshot? = latest

    /** [currentActionSeq] is the phone's action count now; null skips the expiry check. */
    fun lookup(parseId: String, id: Int, currentActionSeq: Long? = null): Lookup {
        val snapshot = latest
        if (snapshot == null || snapshot.parseId != parseId) {
            return Lookup.Stale(snapshot?.parseId)
        }
        if (currentActionSeq != null && currentActionSeq != snapshot.actionSeq) {
            return Lookup.Expired(parseId)
        }
        val item = snapshot.items.firstOrNull { it.id == id }
            ?: return Lookup.NoSuchElement(parseId, snapshot.items.size)
        return Lookup.Found(parseId, item)
    }

    companion object {
        /** The 409 message for [Lookup.Expired]. */
        fun expiredMessage(parseId: String): String =
            "Parse $parseId expired: something tapped, swiped, pressed a key or typed since it was taken, so the screen may have changed. Parse again."

        /**
         * Compact text form of a parse, one element per line, for clients that pay per token:
         *
         *     p41 1080x2400 2100ms
         *     0 text "Fri, Dec 11" @232,259
         *     7 icon "" @1148,238
         *
         * The first line is the parseId, the screen size and how long the parse took.
         * Each element line is its id, type, quoted text and center. Quotes, backslashes
         * and line breaks inside text are escaped so every element stays on one line.
         */
        fun formatLines(snapshot: Snapshot): String = buildString {
            append(snapshot.parseId).append(' ')
                .append(snapshot.width).append('x').append(snapshot.height).append(' ')
                .append(snapshot.elapsedMs).append("ms\n")
            for (item in snapshot.items) {
                append(item.id).append(' ').append(item.type).append(' ')
                    .append('"').append(escape(item.text)).append('"')
                    .append(" @").append(item.centerX).append(',').append(item.centerY)
                    .append('\n')
            }
        }

        private fun escape(text: String): String = buildString(text.length) {
            for (c in text) {
                when (c) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(c)
                }
            }
        }
    }
}
