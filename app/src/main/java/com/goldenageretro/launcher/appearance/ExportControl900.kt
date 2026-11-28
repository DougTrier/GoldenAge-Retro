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
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val lookExportIo900 = Mutex()

internal class LookExportControl900(val owner: LookExportOwner900, val open: (LookExportInput900) -> Unit)

@Composable
internal fun LookExportButton900(theme: Theme, control: LookExportControl900, input: LookExportInput900) {
    Action(stringResource(if (control.owner.preparing) R.string.look900_preparing else R.string.look_export),
        theme, compact = true) { control.open(input) }
}

/** Composed only in the Share form; leaving it retires the owner and its scoped preparation work. */
@Composable
internal fun rememberLookExport900(theme: Theme, onResult: (Uri?) -> Unit): LookExportControl900 {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val owner = remember { LookExportOwner900() }
    val result by rememberUpdatedState(onResult)
    DisposableEffect(owner) { onDispose { owner.close() } }
    owner.preview?.let { ready ->
        ExportReview900(theme, ready, owner.publishing, onBack = { owner.cancel(ready) }, onConfirm = {
            val token = owner.begin(ready)
            if (token != null) scope.launch {
                val published = publishLookExport900(context, ready)
                if (owner.completed(token, ready)) result(published)
            }
        })
    }
    return remember(owner, scope, context) { LookExportControl900(owner) { input ->
        val token = owner.open()
        if (token != null) scope.launch {
            val ready = readLookExport900(context, input)
            owner.prepared(token, ready)
        }
    } }
}

private suspend fun readLookExport900(context: Context, input: LookExportInput900): LookExportPreview900 = try {
    withContext(Dispatchers.IO) { lookExportIo900.withLock { prepareLookExport900(context, input) } }
} catch (cancelled: CancellationException) { throw cancelled }
  catch (_: Exception) {
    LookExportPreview900(input.copy(look = Look.EMPTY), "", "", emptyList(), emptyList(), 0,
        R.string.look900_prepare_failed)
}

/** The published file, or null when nothing was exported. */
private suspend fun publishLookExport900(context: Context, ready: LookExportPreview900): Uri? = try {
    withContext(Dispatchers.IO) { lookExportIo900.withLock {
        val input = ready.input
        var published: Uri? = null
        val ok = if (input.selection == null) {
            LookPackages.export(context, input.name, input.author, input.notes, input.look) { published = it }
        } else ScopedLookPackage955.export(context, input.name, input.author, input.notes, input.look, input.selection) {
            published = it
        }
        published.takeIf { ok }
    } }
} catch (cancelled: CancellationException) { throw cancelled }
  catch (_: Exception) { null }
