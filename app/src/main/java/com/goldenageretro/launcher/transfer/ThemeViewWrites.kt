/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import java.io.IOException
import java.io.OutputStream
import java.net.Socket
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** One editor-owned deadline thread; input SO_TIMEOUT cannot end a blocked image response write. */
internal class ThemeViewWrites : AutoCloseable {
    private val deadlines = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "goldenage-theme-view-write").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true; setExecuteExistingDelayedTasksAfterShutdownPolicy(false) }

    fun write(request: Request, client: Socket, response: Response, output: OutputStream) {
        if (request.method != "GET" || request.path !in IMAGE_PATHS) {
            response.write(output)
        } else bounded(client) { response.write(output) }
    }

    private fun bounded(client: Socket, write: () -> Unit) {
        val previous = client.sendBufferSize
        client.sendBufferSize = SEND_BUFFER_BYTES
        val alarm = try { deadlines.schedule({
            try { client.close() } catch (_: IOException) { /* Already closed by the owner. */ }
        }, WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS) } catch (stopped: RejectedExecutionException) {
            throw IOException("Computer editing stopped", stopped)
        }
        try { write() } finally {
            alarm.cancel(false)
            if (!client.isClosed) try { client.sendBufferSize = previous }
                catch (_: IOException) { /* The peer or owner closed during completion. */ }
        }
    }

    override fun close() { deadlines.shutdownNow() }

    private companion object {
        val IMAGE_PATHS = setOf("/theme/view/frame", "/theme/picture/thumbnail")
        const val WRITE_TIMEOUT_MS = 5_000L
        const val SEND_BUFFER_BYTES = 16 * 1024
    }
}

/** Keep the ordinary receiver's writer and the serving loop's control flow unchanged. */
internal fun writeTransferResponse(writer: ThemeViewWrites?, request: Request, client: Socket,
    response: Response, output: OutputStream) {
    if (writer == null) response.write(output) else writer.write(request, client, response, output)
}
