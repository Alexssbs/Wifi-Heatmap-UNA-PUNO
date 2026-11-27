package com.example.wifimapper.survey.data

import java.math.BigDecimal

/**
 * CSV del paquete de proyecto (RFC 4180, UTF-8, separador coma). A diferencia de las tablas
 * pensadas para Excel, no altera el contenido de las celdas: el paquete debe restaurarse tal cual.
 */
object CsvTable {

    class Table(val header: List<String>, val rows: List<List<String>>) {
        private val index: Map<String, Int> = header.withIndex().associate { it.value to it.index }

        fun has(column: String): Boolean = index.containsKey(column)

        fun value(row: List<String>, column: String): String = index[column]?.let { row.getOrNull(it) } ?: ""
    }

    class MalformedCsv(message: String) : Exception(message)

    fun cell(value: Any?): String {
        val s = when (value) {
            null -> ""
            is Double -> number(value)
            is Float -> number(value.toDouble())
            is Boolean -> if (value) "1" else "0"
            else -> value.toString()
        }
        val needsQuotes = s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (needsQuotes) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }

    fun line(values: List<Any?>): String = values.joinToString(",") { cell(it) }

    /** Número sin notación científica que se relee exactamente igual. */
    fun number(value: Double): String =
        if (value.isNaN() || value.isInfinite()) "" else BigDecimal.valueOf(value).toPlainString()

    fun parse(text: String): Table {
        val records = records(text.removePrefix("﻿"))
        if (records.isEmpty()) throw MalformedCsv("archivo vacío")
        val header = records.first().map { it.trim() }
        if (header.any { it.isEmpty() }) throw MalformedCsv("encabezado con columnas vacías")
        if (header.toSet().size != header.size) throw MalformedCsv("encabezado con columnas repetidas")
        val rows = records.drop(1)
        rows.forEachIndexed { i, r ->
            if (r.size != header.size) {
                throw MalformedCsv("la fila ${i + 2} tiene ${r.size} columnas; se esperaban ${header.size}")
            }
        }
        return Table(header, rows)
    }

    private fun records(text: String): List<List<String>> {
        val out = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val field = StringBuilder()
        var inQuotes = false
        var fieldStarted = false
        var i = 0
        val n = text.length
        fun endField() {
            row.add(field.toString())
            field.setLength(0)
            fieldStarted = false
        }
        fun endRow() {
            endField()
            // Una línea completamente vacía no es una fila
            if (!(row.size == 1 && row[0].isEmpty())) out.add(row)
            row = ArrayList()
        }
        while (i < n) {
            val c = text[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < n && text[i + 1] == '"') {
                        field.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(c)
                }
            } else {
                when (c) {
                    '"' -> {
                        if (field.isNotEmpty() || fieldStarted) throw MalformedCsv("comillas en medio de un campo (fila ${out.size + 1})")
                        inQuotes = true
                        fieldStarted = true
                    }
                    ',' -> endField()
                    '\r' -> {
                        endRow()
                        if (i + 1 < n && text[i + 1] == '\n') i++
                    }
                    '\n' -> endRow()
                    else -> field.append(c)
                }
            }
            i++
        }
        if (inQuotes) throw MalformedCsv("comillas sin cerrar")
        if (field.isNotEmpty() || row.isNotEmpty() || fieldStarted) endRow()
        return out
    }
}
