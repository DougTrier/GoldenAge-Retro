/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** Release builds record nothing (the debug variant names the stage that ended a scan). */
internal object ScanTrace {
    fun elapsed(label: String, start: Long) = Unit
    fun writerHeld(start: Long) = Unit

    fun began(stage: String) = Unit

    fun ended(stage: String, outcome: Any) = Unit

    inline fun <T> time(label: String, block: () -> T): T = block()

    fun report(stage: String) = Unit

    fun count(label: String) = Unit

    fun formatInspectionWorkers(cache: java.io.File): Int = 48

    fun formatWriteGroup(cache: java.io.File): Int = 12
    fun formatWriteBudget(cache: java.io.File): Long = 200L
    fun maxDetail(label: String, value: Long) = Unit
    inline fun <T> formatBatchTransaction(enabled: Boolean, block: () -> T): T = block()

    fun providerStart() = Unit

    fun providerEnd() = Unit

    fun providerGrantBucket(): String = ""

    fun detailStart() = Unit

    fun detailEnd() = Unit

    fun detail(label: String, count: Long = 1) = Unit

    fun walkStarted(): Long = 0L
    fun walkElapsed(label: String, startNs: Long) = Unit
    fun walkBatch(kind: String, rows: Int, children: Int) = Unit
    fun statement(native: androidx.sqlite.SQLiteStatement, sql: String): androidx.sqlite.SQLiteStatement = native

    suspend fun plan(db: androidx.room.PooledConnection, name: String, sql: String) = Unit
}
