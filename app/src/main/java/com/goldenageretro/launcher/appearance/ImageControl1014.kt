/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher.appearance

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Occurrence identity admits callbacks; durable jobs drain while full-history discovery can stop. */
internal class ImageControl1014(context: Context) {
    val owner = ImageOwner1013()
    private val tasks = ImageOwnerTasks1013()
    private val service = ImageService1014(context)
    private val app = context

    fun open(input: ImageInput1006, history: Boolean = false) {
        val ticket = owner.open(input, history) ?: return
        tasks.launch {
            val snapshot = withContext(Dispatchers.IO) { service.inspect() }
            if (owner.inspected(ticket, snapshot)) prepare(ticket)
        }
    }

    private suspend fun prepare(ticket: ImageTicket1013) {
        val result = withContext(Dispatchers.IO) { prepareImage1006(app, ticket.input) }
        if (!owner.prepared(ticket, result) && result is ImageReady1006) release(result.prepared)
    }

    fun mode(ready: ImageReview1013, mode: ImageMode1006) {
        val change = owner.mode(ready, mode) ?: return
        tasks.launch { release(change.released); prepare(change.ticket) }
    }

    fun confirm(ready: ImageReview1013) { owner.confirm(ready)?.let(::run) }
    fun operate(status: ImageStatus1013, operation: ImageOperation1013, archive: ImageArchiveEntry1016? = null,
        namespaceSlot1026: ImageNamespaceSlot1025? = null,
        keptLocation1029: ImageKeptLocation1029? = null, keptChoice1029: ImageKeptChoice1029? = null) {
        owner.operate(status, operation, archive, namespaceSlot1026, keptLocation1029, keptChoice1029)?.let(::run)
    }

    fun reclaim(status: ImageStatus1013, archive: ImageArchiveEntry1016) {
        owner.operate(status, ImageOperation1013.Reclaim, archive)?.let(::run)
    }

    fun restore1024(status: ImageStatus1013, archive: ImageArchiveEntry1016) {
        owner.operate(status, ImageOperation1013.RestoreArchive, archive)?.let(::run)
    }

    private fun run(work: ImageWork1013) {
        tasks.launch {
            val result = try { withContext(Dispatchers.IO) { service.run(work) } }
                finally { work.prepared?.let { release(it) } }
            val snapshot = withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                service.inspectWork1022(work) { job.ensureActive() }
            }
            owner.finished(work, result, snapshot)
        }
    }

    private suspend fun release(prepared: ImagePrepared1006) {
        withContext(Dispatchers.IO) { imageGuard1014(Unit) { prepared.discard() } }
    }

    fun back() { owner.dismiss()?.let { tasks.launch { release(it) } } }
    fun close() {
        owner.close()?.let { tasks.launch { release(it) } }
        tasks.stopAfterAcceptedJobs()
    }
}

@Composable
internal fun ImageShare1014(theme: Theme, input: ImageInput1006) {
    val context = LocalContext.current.applicationContext
    val control = remember(context) { ImageControl1014(context) }
    ImageHistoryLifetime1022(control.owner)
    DisposableEffect(control) { onDispose { control.close() } }
    if (imageScope1006(input.selection) != null) {
        Action(stringResource(R.string.image1014_export), theme, compact = true) { control.open(input) }
    }
    Action(stringResource(R.string.image1014_history), theme, compact = true) { control.open(input, history = true) }
    ImageDialog1014(theme, control)
}
