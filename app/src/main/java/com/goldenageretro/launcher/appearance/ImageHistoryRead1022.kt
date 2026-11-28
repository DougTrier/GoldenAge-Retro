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
import java.nio.file.DirectoryIteratorException
import kotlinx.coroutines.CancellationException

private class ImageDiscoveryStopped1022 : RuntimeException()

/** Only discovery is stoppable. Accepted durable work keeps its completion and bounded readback. */
internal fun imageHistoryInspect1022(context: Context, service: ImageService1014, work: ImageWork1013,
    checkpoint: () -> Unit): ImageOwnerSnapshot1013 = ImageHistoryRead1022(context, service, work, checkpoint).inspect()

private class ImageHistoryRead1022(private val context: Context, private val service: ImageService1014,
    private val work: ImageWork1013, private val checkpoint: () -> Unit) {
    private val old = work.snapshot
    private val page = ImageHistoryPage1019.target(work)
    private val readOnly = ImageHistoryWindowOps1022.readOnly(work)
    private val failed = imageHistoryFailure1022(old)

    fun inspect(): ImageOwnerSnapshot1013 = imageGuard1014(failed) {
        try { discover() }
        catch (_: ImageDiscoveryStopped1022) { stopped() }
        catch (_: DirectoryIteratorException) { failed }
    }

    private fun discover(): ImageOwnerSnapshot1013 {
        if (work.historyStop1022.get() && !readOnly) return bounded()
        check()
        return when {
            ImageKeptOps1029.isOperation(work.operation) -> imageKeptInspect1029(context, service, work, ::check)
            work.operation == ImageOperation1013.ReviewNamespace ->
                imageNamespaceInspect1025(context, service, work, ::check)
            ImageNestedOps1027.isOperation(work.operation) -> imageNestedInspect1027(context, service, work, ::check)
            else -> discoverCatalog1025()
        }
    }

    private fun discoverCatalog1025(): ImageOwnerSnapshot1013 {
        val request = ImageHistoryWindowOps1022.request(work)
        return if (request == null) service.inspect(page, ImageHistoryPage1019.catalog(work)) else {
            val archives = ImageHistoryScan1022(context, ::check).read(request)
            check()
            val selected = if (readOnly && work.operation != ImageOperation1013.Refresh) 0 else page
            val observed = service.inspect(selected, archives)
            if (observed.archives == null) failed else observed
        }
    }

    private fun stopped(): ImageOwnerSnapshot1013 {
        if (readOnly) throw CancellationException("1022 history discovery stopped")
        return bounded()
    }

    private fun bounded() = service.inspect(page, old?.archives)
    private fun check() {
        checkpoint()
        if (work.historyStop1022.get()) throw ImageDiscoveryStopped1022()
    }
}

private fun imageHistoryFailure1022(old: ImageOwnerSnapshot1013?): ImageOwnerSnapshot1013 {
    val archives = old?.archives ?: ImageRecoveryArchives1009(emptyList(), false)
    val window = archives.window?.copy(failed = true) ?: ImageArchiveWindow1022(
        ImageArchiveRequest1022(), null, null, earlier = false, later = false, failed = true)
    return ImageOwnerSnapshot1013(ImageJournalBlocked1007, archives = archives.copy(window = window),
        archiveDetails = old?.archiveDetails, keptReview1029 = old?.keptReview1029?.copy(failed = true))
}
