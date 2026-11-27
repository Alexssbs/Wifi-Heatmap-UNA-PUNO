package com.example.wifimapper.survey.data

/**
 * Acceso mínimo a SQLite. La app usa [com.example.wifimapper.survey.AndroidSql]; las pruebas
 * en la computadora usan JDBC. Así la misma lógica de migración, importación y exportación se
 * prueba sin teléfono.
 *
 * Reglas para que ambas implementaciones se comporten igual:
 * - en [query] los argumentos se envían como texto (igual que `SQLiteDatabase.rawQuery`), por eso
 *   las comparaciones se hacen siempre contra columnas con afinidad conocida;
 * - en [exec] e [insert] los argumentos conservan su tipo (Long, Double, String o null).
 */
interface Sql {
    fun query(sql: String, vararg args: Any?): List<Row>
    fun exec(sql: String, vararg args: Any?)

    /** Ejecuta un INSERT y devuelve el rowid creado. */
    fun insert(sql: String, vararg args: Any?): Long

    /** Ejecuta [block] en una transacción. Si lanza una excepción, no se guarda nada. */
    fun <T> transaction(block: () -> T): T
}

/** Una fila leída. Los valores son Long, Double, String, ByteArray o null. */
class Row(private val index: Map<String, Int>, val values: List<Any?>) {

    val columns: List<String> get() = index.entries.sortedBy { it.value }.map { it.key }

    operator fun get(column: String): Any? {
        val i = index[column] ?: throw IllegalArgumentException("Columna inexistente: $column")
        return values[i]
    }

    fun isNull(column: String): Boolean = get(column) == null

    fun str(column: String): String? = when (val v = get(column)) {
        null -> null
        is String -> v
        is Double -> if (v == Math.floor(v) && !v.isInfinite() && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()
        else -> v.toString()
    }

    fun text(column: String): String = str(column) ?: ""

    fun long(column: String): Long? = when (val v = get(column)) {
        null -> null
        is Long -> v
        is Int -> v.toLong()
        is Double -> v.toLong()
        is String -> v.trim().toLongOrNull() ?: v.trim().toDoubleOrNull()?.toLong()
        else -> null
    }

    fun int(column: String): Int? = long(column)?.toInt()

    fun double(column: String): Double? = when (val v = get(column)) {
        null -> null
        is Double -> v
        is Long -> v.toDouble()
        is Int -> v.toDouble()
        is String -> v.trim().toDoubleOrNull()
        else -> null
    }

    companion object {
        /** Crea el índice de columnas compartido por todas las filas de una consulta. */
        fun indexOf(columns: List<String>): Map<String, Int> {
            val map = LinkedHashMap<String, Int>()
            columns.forEachIndexed { i, name -> if (!map.containsKey(name)) map[name] = i }
            return map
        }
    }
}
