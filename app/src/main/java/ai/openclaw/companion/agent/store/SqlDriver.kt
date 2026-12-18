package ai.openclaw.companion.agent.store

import java.io.Closeable
import java.io.File

/**
 * The little bit of SQLite the run log needs. On the phone it is android.database.sqlite
 * (AndroidSqlDriver); in JVM tests it is sqlite-jdbc. Arguments and values are
 * Long, Double, String, ByteArray or null (callers turn Int and Boolean into Long).
 */
interface SqlDriver : Closeable {
    fun execute(sql: String, args: List<Any?> = emptyList())

    /** Runs an INSERT and returns the new row id. */
    fun insert(sql: String, args: List<Any?> = emptyList()): Long

    /** Rows as column name to value. */
    fun query(sql: String, args: List<Any?> = emptyList()): List<Map<String, Any?>>

    fun <T> transaction(block: () -> T): T

    /** PRAGMA user_version, used as the schema version. */
    var userVersion: Int

    /**
     * Writes a consistent copy of the whole database, write-ahead log included, to [target],
     * replacing it. The live database stays open and usable.
     */
    fun snapshotTo(target: File) {
        target.delete()
        execute("VACUUM INTO ?", listOf(target.absolutePath))
    }
}
