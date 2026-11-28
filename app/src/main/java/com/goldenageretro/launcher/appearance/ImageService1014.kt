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
import android.system.ErrnoException
import com.goldenageretro.peer.relay.JsonException
import java.io.IOException

internal data object ImageInspected1015 : ImagePublication1008

/** IO-only orchestration. Inspection never resumes work or creates durable authorization. */
internal class ImageService1014(private val context: Context,
    private val store: ImagePublicStore1008 = ImageMediaStore1008(context)) {
    private val journal = ImageJournal1007(context)
    private val maintenance = ImageMaintenance1009(context)

    fun inspect(page: Int = 0, catalog: ImageRecoveryArchives1009? = null): ImageOwnerSnapshot1013 =
        imageGuard1014(ImageOwnerSnapshot1013(ImageJournalBlocked1007)) {
        synchronized(ImageJournal1007.lock1007) {
            val discard = ImageDiscardFiles1011(context)
            val record = imageGuard1014<ImageJournalRecord1007?>(null) { discard.inspectRecord1014() }
            val archives = catalog ?: maintenance.archives()
            ImageOwnerSnapshot1013(journal.read(), maintenance.inspect(), archives,
                discard.exists(), record, archives?.let { imageArchiveDetails1016(context, it, page) })
        }
    }

    fun inspectWork1022(work: ImageWork1013, checkpoint: () -> Unit = {}): ImageOwnerSnapshot1013 =
        imageHistoryInspect1022(context, this, work, checkpoint)

    fun run(work: ImageWork1013): ImagePublication1008 =
        if (ImageKeptOps1029.isOperation(work.operation)) imageKeptRun1029(context, work) else legacyRun1029(work)

    private fun legacyRun1029(work: ImageWork1013): ImagePublication1008 = imageGuard1014(ImageFailed1008) {
        val snapshot = work.snapshot
        if (!ImageReclaimChecks1018.admitsWork(work)) return@imageGuard1014 ImageFailed1008
        val record = (snapshot?.read as? ImageJournalLoaded1007)?.record
        val token = snapshot?.recovery?.token
        when (work.operation) {
            ImageOperation1013.Publish -> ImagePublisher1008(context, store).confirm(checkNotNull(work.prepared))
            ImageOperation1013.Continue -> ImagePublisher1008(context, store).continueConfirmed(checkNotNull(record))
            ImageOperation1013.Remove -> ImageDiscard1011(context, store).discard(checkNotNull(record))
            ImageOperation1013.ResumeRemoval ->
                ImageDiscard1011(context, store).discard(checkNotNull(snapshot?.discardRecord))
            ImageOperation1013.Recover, ImageOperation1013.ResumeRecovery,
            ImageOperation1013.Preserve, ImageOperation1013.Retire ->
                maintenance1026(work.operation, snapshot, token, record)
            ImageOperation1013.Refresh, ImageOperation1013.PreviousHistory,
            ImageOperation1013.NextHistory, ImageOperation1013.BrowseHistory,
            ImageOperation1013.EarlierHistory, ImageOperation1013.LaterHistory -> ImageInspected1015
            ImageOperation1013.Reclaim, ImageOperation1013.ReclaimNamespace -> reclaim1029(work)
            ImageOperation1013.RestoreArchive -> ImageArchiveRestoreChecks1024.run(context, work)
            ImageOperation1013.ReviewNamespace -> ImageNamespaceChecks1025.result(work)
            ImageOperation1013.RestoreNamespace -> ImageNamespaceRestoreChecks1026.run(context, work)
            ImageOperation1013.BrowseNestedHistory, ImageOperation1013.RefreshNestedHistory,
            ImageOperation1013.EarlierNestedBatch, ImageOperation1013.LaterNestedBatch,
            ImageOperation1013.EarlierNestedPage, ImageOperation1013.LaterNestedPage -> ImageNestedOps1027.result(work)
            else -> ImageFailed1008
        }
    }

    private fun reclaim1029(work: ImageWork1013): ImagePublication1008 =
        if (work.operation == ImageOperation1013.Reclaim) ImageReclaimChecks1018.run(context, work)
        else ImageNamespaceCleanupChecks1028.run(context, work)

    private fun maintenance1026(operation: ImageOperation1013, snapshot: ImageOwnerSnapshot1013?,
        token: String?, record: ImageJournalRecord1007?): ImagePublication1008 = when (operation) {
        ImageOperation1013.Recover -> maintenance.recover(checkNotNull(token))
        ImageOperation1013.ResumeRecovery -> maintenance.resume()
        ImageOperation1013.Preserve -> preserve1014(checkNotNull(snapshot), checkNotNull(token))
        ImageOperation1013.Retire -> maintenance.retire(checkNotNull(record))
        else -> ImageFailed1008
    }

    private fun preserve1014(snapshot: ImageOwnerSnapshot1013, token: String): ImagePublication1008 = when {
        snapshot.discardFence -> ImageDiscard1011(context, store).preserveInterrupted(token)
        snapshot.recovery?.fenced == true -> maintenance.preserveUnready(token)
        else -> maintenance.preserveUnresolved(token)
    }
}

internal inline fun <T> imageGuard1014(failed: T, action: () -> T): T = try { action() }
    catch (_: IOException) { failed }
    catch (_: ErrnoException) { failed }
    catch (_: SecurityException) { failed }
    catch (_: IllegalArgumentException) { failed }
    catch (_: JsonException) { failed }
