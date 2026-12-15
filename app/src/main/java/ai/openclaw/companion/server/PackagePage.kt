package ai.openclaw.companion.server

/** GET /packages paging: offset, limit and the totals. Pure Kotlin so it can be tested off the phone. */
object PackagePage {
    const val DEFAULT_LIMIT = 100
    const val MAX_LIMIT = 500

    data class App(val pkg: String, val name: String, val launchable: Boolean)

    sealed class Parsed {
        data class Ok(val offset: Int, val limit: Int) : Parsed()
        data class Error(val message: String) : Parsed()
    }

    fun parse(offset: String?, limit: String?): Parsed {
        val o = if (offset == null) 0 else offset.toIntOrNull()?.takeIf { it >= 0 }
            ?: return Parsed.Error("offset must be a whole number, 0 or more.")
        val l = if (limit == null) DEFAULT_LIMIT else limit.toIntOrNull()?.takeIf { it > 0 }
            ?: return Parsed.Error("limit must be a whole number, 1 or more.")
        return Parsed.Ok(o, l.coerceAtMost(MAX_LIMIT))
    }

    /** Filter, sort by name then package (stable pages), and cut one page. */
    fun page(apps: List<App>, query: String?, launchableOnly: Boolean, offset: Int, limit: Int): Map<String, Any?> {
        val q = query?.lowercase()?.takeIf { it.isNotBlank() }
        val matching = apps
            .filter { !launchableOnly || it.launchable }
            .filter { q == null || it.pkg.lowercase().contains(q) || it.name.lowercase().contains(q) }
            .sortedWith(compareBy<App> { it.name.lowercase() }.thenBy { it.pkg })
        val slice = matching.drop(offset).take(limit)
        val next = offset + slice.size
        return linkedMapOf(
            "total" to matching.size,
            "offset" to offset,
            "limit" to limit,
            "nextOffset" to if (next < matching.size) next else null,
            "packages" to slice.map { mapOf("package" to it.pkg, "name" to it.name, "launchable" to it.launchable) }
        )
    }
}
