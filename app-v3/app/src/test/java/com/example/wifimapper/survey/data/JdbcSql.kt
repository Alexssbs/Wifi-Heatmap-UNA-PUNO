package com.example.wifimapper.survey.data

import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.Types

/**
 * [Sql] sobre SQLite JDBC para las pruebas en la computadora. Imita a Android: las consultas
 * reciben los argumentos como texto (rawQuery) y las escrituras conservan los tipos.
 */
class JdbcSql(val connection: Connection) : Sql {

    private var depth = 0

    override fun query(sql: String, vararg args: Any?): List<Row> {
        connection.prepareStatement(sql).use { st ->
            args.forEachIndexed { i, a ->
                requireNotNull(a) { "Android no admite null en los argumentos de rawQuery" }
                st.setString(i + 1, asText(a))
            }
            st.executeQuery().use { rs ->
                val md = rs.metaData
                val columns = (1..md.columnCount).map { md.getColumnLabel(it) }
                val index = Row.indexOf(columns)
                val out = ArrayList<Row>()
                while (rs.next()) {
                    out.add(Row(index, columns.indices.map { normalize(rs.getObject(it + 1)) }))
                }
                return out
            }
        }
    }

    override fun exec(sql: String, vararg args: Any?) {
        connection.prepareStatement(sql).use { st ->
            bind(st, args)
            st.execute()
        }
    }

    override fun insert(sql: String, vararg args: Any?): Long {
        exec(sql, *args)
        connection.createStatement().use { st ->
            st.executeQuery("SELECT last_insert_rowid()").use { rs ->
                rs.next()
                return rs.getLong(1)
            }
        }
    }

    override fun <T> transaction(block: () -> T): T {
        if (depth > 0) {
            depth++
            try {
                return block()
            } finally {
                depth--
            }
        }
        connection.autoCommit = false
        depth = 1
        try {
            val result = block()
            connection.commit()
            return result
        } catch (t: Throwable) {
            connection.rollback()
            throw t
        } finally {
            depth = 0
            connection.autoCommit = true
        }
    }

    private fun bind(st: PreparedStatement, args: Array<out Any?>) {
        args.forEachIndexed { i, a ->
            val n = i + 1
            when (a) {
                null -> st.setNull(n, Types.NULL)
                is Long -> st.setLong(n, a)
                is Int -> st.setLong(n, a.toLong())
                is Short -> st.setLong(n, a.toLong())
                is Boolean -> st.setLong(n, if (a) 1L else 0L)
                is Double -> st.setDouble(n, a)
                is Float -> st.setDouble(n, a.toDouble())
                is ByteArray -> st.setBytes(n, a)
                else -> st.setString(n, a.toString())
            }
        }
    }

    private fun asText(a: Any): String = when (a) {
        is Boolean -> if (a) "1" else "0"
        else -> a.toString()
    }

    private fun normalize(v: Any?): Any? = when (v) {
        is Int -> v.toLong()
        is Short -> v.toLong()
        is Float -> v.toDouble()
        else -> v
    }

    fun close() = connection.close()

    companion object {
        init {
            Class.forName("org.sqlite.JDBC")
        }

        fun memory(): JdbcSql = JdbcSql(DriverManager.getConnection("jdbc:sqlite::memory:"))

        fun file(path: String): JdbcSql = JdbcSql(DriverManager.getConnection("jdbc:sqlite:$path"))
    }
}
