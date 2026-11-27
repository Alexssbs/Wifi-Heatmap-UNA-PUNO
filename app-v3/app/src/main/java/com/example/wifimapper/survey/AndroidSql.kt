package com.example.wifimapper.survey

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import com.example.wifimapper.survey.data.Row
import com.example.wifimapper.survey.data.Sql

/** [Sql] sobre la SQLite de Android. Las transacciones anidadas se apoyan en las de SQLiteDatabase. */
class AndroidSql(private val db: SQLiteDatabase) : Sql {

    override fun query(sql: String, vararg args: Any?): List<Row> {
        val text = Array(args.size) { i ->
            when (val a = args[i]) {
                null -> throw IllegalArgumentException("rawQuery no admite argumentos nulos")
                is Boolean -> if (a) "1" else "0"
                else -> a.toString()
            }
        }
        db.rawQuery(sql, text).use { c ->
            val columns = c.columnNames.toList()
            val index = Row.indexOf(columns)
            val out = ArrayList<Row>(c.count.coerceAtLeast(0))
            while (c.moveToNext()) {
                val values = ArrayList<Any?>(columns.size)
                for (i in columns.indices) {
                    values.add(
                        when (c.getType(i)) {
                            Cursor.FIELD_TYPE_NULL -> null
                            Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                            Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                            Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
                            else -> c.getString(i)
                        }
                    )
                }
                out.add(Row(index, values))
            }
            return out
        }
    }

    override fun exec(sql: String, vararg args: Any?) {
        if (args.isEmpty()) {
            db.execSQL(sql)
        } else {
            db.compileStatement(sql).use { st ->
                bindAll(st, args)
                st.execute()
            }
        }
    }

    override fun insert(sql: String, vararg args: Any?): Long =
        db.compileStatement(sql).use { st ->
            bindAll(st, args)
            st.executeInsert()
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

    private fun bindAll(st: SQLiteStatement, args: Array<out Any?>) {
        args.forEachIndexed { i, a ->
            val n = i + 1
            when (a) {
                null -> st.bindNull(n)
                is Long -> st.bindLong(n, a)
                is Int -> st.bindLong(n, a.toLong())
                is Short -> st.bindLong(n, a.toLong())
                is Boolean -> st.bindLong(n, if (a) 1L else 0L)
                is Double -> st.bindDouble(n, a)
                is Float -> st.bindDouble(n, a.toDouble())
                is ByteArray -> st.bindBlob(n, a)
                else -> st.bindString(n, a.toString())
            }
        }
    }
}
