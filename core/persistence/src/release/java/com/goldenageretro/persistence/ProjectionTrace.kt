/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

internal object ProjectionTrace {
    suspend inline fun <T> transaction(crossinline block: suspend () -> T): T = block()
    fun phase(phase: String) = Unit
    inline fun <T> time(label: String, block: () -> T): T = block()
    inline fun <T> graph(block: () -> T): T = block()
    inline fun <T> graphRead(table: String, sql: String, arguments: List<String>, block: () -> T): T = block()
    fun start(): Long = 0L
    fun elapsed(label: String, started: Long) = Unit
}
