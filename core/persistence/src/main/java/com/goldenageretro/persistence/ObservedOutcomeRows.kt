/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

internal class ObservedOutcomeInvalid : RuntimeException()

/** Bounded typed database input; identifiers/clauses below come exclusively from first-party code. */
internal class ObservedOutcomeRows(private val db: PooledConnection, private val caller: CoroutineContext) {
    data class Column(val name: String, val textLimit: Int? = null, val nullable: Boolean = false, val allowEmpty: Boolean = false)
    data class Row(val cells: List<Any?>) {
        fun text(index: Int): String = cells[index] as String
        fun optionalText(index: Int): String? = cells[index] as String?
        fun number(index: Int): Long = cells[index] as Long
        fun optionalNumber(index: Int): Long? = cells[index] as Long?
        fun int(index: Int): Int = number(index).let { if (it !in 0..Int.MAX_VALUE.toLong()) invalid(); it.toInt() }
    }
    private var bytes = 0L

    suspend fun read(table: String, columns: List<Column>, where: String, args: List<String>, limit: Int,
        order: String = ""): List<Row> {
        caller.ensureActive()
        require(limit in 1..4_096)
        val sql = sql(table, columns, where, order, limit)
        return ProjectionTrace.graphRead(table, sql, args) {
            db.usePrepared(sql) { statement ->
                args.forEachIndexed { index, value -> statement.bindText(index + 1, value) }
                val result = ArrayList<Row>()
                while (statement.step()) {
                    caller.ensureActive()
                    if (result.size == limit) invalid()
                    val cells = columns.mapIndexed { index, column ->
                        val valueIndex = index * 2
                        val type = statement.getText(valueIndex + 1)
                        if (type == "null" && column.nullable) null else if (statement.isNull(valueIndex)) invalid()
                        else if (column.textLimit == null) statement.getLong(valueIndex) else {
                            val text = statement.getText(valueIndex)
                            if (!DescriptorClosurePlans.StringBudget().text(text, column.textLimit, column.allowEmpty)) invalid()
                            bytes += text.length.toLong() * 3
                            if (bytes > 32L * 1_024 * 1_024) invalid()
                            text
                        }
                    }
                    result += Row(cells)
                }
                result
            }
        }
    }

    companion object {
        /**
         * The checked SELECT for one query shape. Building it cost a quarter of every read on the Odin, and a shape's
         * text never changes (IMPLEMENTATION-BASELINE-48), so it is built once. Bounded: shapes come from first-party
         * code, and beyond the bound a query is simply built each time.
         */
        private val statements = java.util.concurrent.ConcurrentHashMap<List<Any>, String>()
        private const val MAX_SHAPES = 1_024

        internal fun sql(table: String, columns: List<Column>, where: String, order: String, limit: Int): String {
            val key = listOf(table, columns, where, order, limit)
            statements[key]?.let { return it }
            val projection = columns.joinToString(",") { column ->
                val type = if (column.textLimit == null) "integer" else "text"
                val size = column.textLimit?.let { " AND length(CAST(${column.name} AS BLOB))<=${it * 4}" }.orEmpty()
                "CASE WHEN typeof(${column.name})='$type'$size THEN ${column.name} ELSE NULL END,typeof(${column.name})"
            }
            val sorted = if (order.isEmpty()) "" else " ORDER BY $order"
            val built = "SELECT $projection FROM $table WHERE $where$sorted LIMIT ${limit + 1}"
            if (statements.size < MAX_SHAPES) statements.putIfAbsent(key, built)
            return built
        }

        fun text(name: String, limit: Int = 4_096, nullable: Boolean = false, allowEmpty: Boolean = false) = Column(name, limit, nullable, allowEmpty)
        fun number(name: String, nullable: Boolean = false) = Column(name, null, nullable)
        fun invalid(): Nothing = throw ObservedOutcomeInvalid()
    }
}
