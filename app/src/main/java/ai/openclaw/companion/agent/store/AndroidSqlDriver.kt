package ai.openclaw.companion.agent.store

import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteProgram
import java.io.File

/** [SqlDriver] over android.database.sqlite. */
class AndroidSqlDriver private constructor(private val db: SQLiteDatabase) : SqlDriver {

    override fun execute(sql: String, args: List<Any?>) {
        if (args.isEmpty()) {
            // PRAGMA statements may return rows, which execSQL refuses; rawQuery takes both.
            if (sql.trimStart().startsWith("PRAGMA", ignoreCase = true)) {
                db.rawQuery(sql, null).use { it.moveToFirst() }
            } else {
                db.execSQL(sql)
            }
            return
        }
        db.compileStatement(sql).use { st ->
            bind(st, args)
            st.executeUpdateDelete()
        }
    }

    override fun insert(sql: String, args: List<Any?>): Long =
        db.compileStatement(sql).use { st ->
            bind(st, args)
            st.executeInsert()
        }

    override fun query(sql: String, args: List<Any?>): List<Map<String, Any?>> {
        // rawQuery binds text only; SQLite's column affinity turns '5' back into 5 for INTEGER columns.
        val strArgs = args.map { a ->
            requireNotNull(a) { "Use IS NULL in the SQL instead of a null argument" }
            when (a) {
                is ByteArray -> throw IllegalArgumentException("Blob arguments aren't supported in queries")
                else -> a.toString()
            }
        }.toTypedArray()
        return db.rawQuery(sql, strArgs).use { c ->
            val rows = ArrayList<Map<String, Any?>>(c.count.coerceAtLeast(0))
            while (c.moveToNext()) {
                val row = LinkedHashMap<String, Any?>(c.columnCount)
                for (i in 0 until c.columnCount) {
                    row[c.getColumnName(i)] = when (c.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> null
                        Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                        Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                        Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
                        else -> c.getString(i)
                    }
                }
                rows += row
            }
            rows
        }
    }

    override fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        try {
            val result = block()
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    override var userVersion: Int
        get() = db.version
        set(value) { db.version = value }

    override fun close() = db.close()

    override fun snapshotTo(target: File) {
        target.delete()
        File(target.path + "-wal").delete()
        try {
            db.execSQL("VACUUM INTO ?", arrayOf<Any>(target.absolutePath))
            return
        } catch (e: SQLiteException) {
            // SQLite older than 3.27 (Android 10 and older) has no VACUUM INTO.
            target.delete()
        }
        // Fold the write-ahead log into the file, then copy the file and whatever log is left while
        // holding the write lock, so no commit lands between the two copies.
        db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        val source = File(db.path)
        db.beginTransaction()
        try {
            source.copyTo(target, overwrite = true)
            val wal = File(source.path + "-wal")
            if (wal.isFile && wal.length() > 0) wal.copyTo(File(target.path + "-wal"), overwrite = true)
        } finally {
            db.endTransaction()
        }
    }

    private fun bind(st: SQLiteProgram, args: List<Any?>) {
        args.forEachIndexed { i, a ->
            val idx = i + 1
            when (a) {
                null -> st.bindNull(idx)
                is Long -> st.bindLong(idx, a)
                is Int -> st.bindLong(idx, a.toLong())
                is Boolean -> st.bindLong(idx, if (a) 1 else 0)
                is Double -> st.bindDouble(idx, a)
                is Float -> st.bindDouble(idx, a.toDouble())
                is ByteArray -> st.bindBlob(idx, a)
                else -> st.bindString(idx, a.toString())
            }
        }
    }

    companion object {
        fun open(file: File): AndroidSqlDriver {
            file.absoluteFile.parentFile?.mkdirs()
            val db = SQLiteDatabase.openOrCreateDatabase(file, null)
            db.enableWriteAheadLogging()
            db.setForeignKeyConstraintsEnabled(true)
            return AndroidSqlDriver(db)
        }
    }
}
