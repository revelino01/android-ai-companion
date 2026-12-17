package ai.openclaw.companion.agent.store

import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.Types

/** [SqlDriver] over sqlite-jdbc, standing in for android.database.sqlite in JVM tests. */
class JdbcSqlDriver(url: String = "jdbc:sqlite::memory:") : SqlDriver {
    private val conn: Connection = DriverManager.getConnection(url)
    private var depth = 0

    override fun execute(sql: String, args: List<Any?>) {
        conn.prepareStatement(sql).use { st -> bind(st, args); st.execute() }
    }

    override fun insert(sql: String, args: List<Any?>): Long {
        conn.prepareStatement(sql).use { st -> bind(st, args); st.executeUpdate() }
        return conn.createStatement().use { s -> s.executeQuery("SELECT last_insert_rowid()").use { it.next(); it.getLong(1) } }
    }

    override fun query(sql: String, args: List<Any?>): List<Map<String, Any?>> =
        conn.prepareStatement(sql).use { st ->
            bind(st, args)
            st.executeQuery().use { rs ->
                val md = rs.metaData
                val rows = mutableListOf<Map<String, Any?>>()
                while (rs.next()) {
                    val row = LinkedHashMap<String, Any?>()
                    for (i in 1..md.columnCount) {
                        val v = rs.getObject(i)
                        row[md.getColumnLabel(i)] = when (v) {
                            is Int -> v.toLong()
                            is Float -> v.toDouble()
                            else -> v
                        }
                    }
                    rows += row
                }
                rows
            }
        }

    override fun <T> transaction(block: () -> T): T {
        if (depth == 0) conn.autoCommit = false
        depth++
        try {
            val r = block()
            depth--
            if (depth == 0) { conn.commit(); conn.autoCommit = true }
            return r
        } catch (e: Throwable) {
            depth--
            if (depth == 0) { conn.rollback(); conn.autoCommit = true }
            throw e
        }
    }

    override var userVersion: Int
        get() = query("PRAGMA user_version").first().values.first().let { (it as Number).toInt() }
        set(value) = execute("PRAGMA user_version = $value")

    override fun close() = conn.close()

    private fun bind(st: PreparedStatement, args: List<Any?>) {
        args.forEachIndexed { i, a ->
            val idx = i + 1
            when (a) {
                null -> st.setNull(idx, Types.NULL)
                is Long -> st.setLong(idx, a)
                is Int -> st.setLong(idx, a.toLong())
                is Double -> st.setDouble(idx, a)
                is ByteArray -> st.setBytes(idx, a)
                else -> st.setString(idx, a.toString())
            }
        }
    }
}
