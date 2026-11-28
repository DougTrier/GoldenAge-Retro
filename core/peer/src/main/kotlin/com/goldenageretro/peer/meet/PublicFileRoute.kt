/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.meet

/**
 * A separately owned, pinned, encrypted public file stream for an already approved call (baseline725).
 * All actor operations return promptly. Signals travel inside the parent's authenticated Session;
 * network workers never use that Session or inspect file paths. Close aborts IO; retired includes worker/key cleanup.
 */
interface PublicFileRoute {
    data class Frame(val channel: Int, val bytes: ByteArray)
    val ready: Boolean
    /** Bounded diagnostic only; never credentials, file names or authorization. */
    val failureReason: String? get() = null
    val failed: Boolean
    val retired: Boolean
    fun request()
    fun receiveSignal(bytes: ByteArray)
    fun pollSignal(): ByteArray?
    fun pollFrame(): Frame?
    fun offer(channel: Int, bytes: ByteArray): Boolean
    fun close()

    companion object {
        const val MAX_FILE_BYTES = 8L * 1024 * 1024 * 1024
        const val MAX_FRAME_BYTES = 16 * 1024
        const val MAX_SIGNAL_BYTES = 4096
    }
}
