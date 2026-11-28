/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal interface LibraryPublicationWork {
    suspend fun run(action: ScanActionSnapshot): LibraryScanStatus
    fun close()
}

/** One explicit foreground continuation; the controller retains its shared gate through pinned readback. */
internal class LibraryPublicationCoordinator private constructor(
    private val writer: LibraryProjectionProgress,
    private val readerFactory: suspend () -> LibraryPublishedReader,
    private val browseWriterFactory: ((String) -> LibraryBrowseProgress)?,
    private val browseReaderFactory: (suspend (String) -> LibraryBrowseReader)?,
    private val unifiedWriterFactory: ((String) -> UnifiedLibraryPublicationProgress)?,
    private val unifiedReaderFactory: (suspend (String) -> UnifiedLibraryBrowseReader)?,
) : LibraryPublicationWork {
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val job = AtomicReference<Job?>(null)
    private val reader = AtomicReference<LibraryPublishedReader?>(null)
    private val browseReader = AtomicReference<LibraryBrowseReader?>(null)
    private val unifiedReader = AtomicReference<UnifiedLibraryBrowseReader?>(null)
    private var committed = false

    override fun close() {
        closed.set(true)
        job.get()?.cancel()
        writer.close()
        reader.get()?.close()
        browseReader.get()?.close()
        unifiedReader.get()?.close()
    }

    override suspend fun run(action: ScanActionSnapshot): LibraryScanStatus {
        if (closed.get()) return LibraryScanStatus.Stopped
        if (!started.compareAndSet(false, true)) return LibraryScanStatus.Busy
        val lifetime = Job(currentCoroutineContext()[Job])
        job.set(lifetime)
        if (closed.get()) lifetime.cancel()
        return try { withContext(lifetime) { publish(action) } }
        catch (_: CancellationException) {
            if (committed) LibraryScanStatus.UpdatedViewPending else LibraryScanStatus.PublicationUncertain
        } finally {
            close()
            lifetime.cancel()
            job.compareAndSet(lifetime, null)
        }
    }

    private suspend fun publish(action: ScanActionSnapshot): LibraryScanStatus {
        if (action.phase !in setOf("ready", "partial")) return LibraryScanStatus.NotStarted
        var started = writer.begin(action.actionId)
        if (started == LibraryProjectionResult.Changed) {
            // Explicit foreground retry may abandon only the exact active row read here.
            val prior = (writer.inspectActive() as? LibraryProjectionResult.Found)?.state
                ?: return LibraryScanStatus.StoreChanged
            started = writer.restart(action.actionId, UUID.fromString(prior.buildId), prior.buildRevision)
        }
        var state = (started as? LibraryProjectionResult.Found)?.state ?: return refused(started)
        if (state.actionId != action.actionId.toString()) return LibraryScanStatus.StoreChanged
        val buildId = UUID.fromString(state.buildId)
        repeat(MAX_STEPS) {
            currentCoroutineContext().ensureActive()
            if (closed.get()) return LibraryScanStatus.PublicationUncertain
            if (state.phase == "published") return readback(buildId, state.completeScope == 1L)
            ScanPacing.pace()
            val result = ScanTrace.time("proj.advance.${state.phase}") { writer.advance(buildId, state.buildRevision) }
            val next = (result as? LibraryProjectionResult.Found)?.state ?: return refused(result)
            if (next.buildId != state.buildId || next.buildRevision <= state.buildRevision ||
                next.actionId != action.actionId.toString()) return LibraryScanStatus.PublicationUncertain
            state = next
            if (state.phase == "published") committed = true
        }
        // Bounded work never spins indefinitely on corrupted or nonadvancing progress.
        return LibraryScanStatus.PublicationUncertain
    }

    private suspend fun readback(buildId: UUID, completeScope: Boolean): LibraryScanStatus {
        val pinned = try { readerFactory() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { return LibraryScanStatus.UpdatedViewPending }
        reader.set(pinned)
        if (closed.get()) pinned.close()
        val result = pinned.begin()
        val page = result as? LibraryPublishedResult.Page ?: return LibraryScanStatus.UpdatedViewPending
        val snapshot = page.snapshot
        if (snapshot.buildId != buildId || snapshot.completeScope != completeScope)
            return LibraryScanStatus.UpdatedViewPending
        pinned.close()
        val confirmed=LibraryScanStatus.Published(completeScope,snapshot.all.entryCount,
            snapshot.all.unavailableCount,snapshot.needsReview)
        return try { browse(snapshot,confirmed) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { LibraryScanStatus.UpdatedViewPending }
    }

    private suspend fun browse(source: LibraryPublishedSnapshot,
        confirmed: LibraryScanStatus.Published): LibraryScanStatus {
        val writerFactory=browseWriterFactory ?: return confirmed
        val readerFactory=browseReaderFactory ?: return confirmed
        currentCoroutineContext().ensureActive()
        if (closed.get()) return LibraryScanStatus.UpdatedViewPending
        val locale=Locale.getDefault().toLanguageTag()
        var result=ScanTrace.time("browse.publish") { writerFactory(locale).publish() }
        if(result is LibraryBrowseResult.RestartRequired) {
            // This explicit foreground scan may abandon only the exact stale candidate read here.
            result=writerFactory(locale).publish(LibraryBrowseProgress.Restart(result.activeId,result.revision))
        }
        currentCoroutineContext().ensureActive()
        val published=result as? LibraryBrowseResult.Published ?: return LibraryScanStatus.UpdatedViewPending
        if(published.source.buildId!=source.buildId || published.source.headRevision!=source.headRevision ||
            published.visibleCount!=source.all.entryCount) return LibraryScanStatus.UpdatedViewPending
        val pinned=try { readerFactory(locale) }
            catch(cancelled: CancellationException) { throw cancelled }
            catch(_: Exception) { return LibraryScanStatus.UpdatedViewPending }
        browseReader.set(pinned)
        if(closed.get()) pinned.close()
        val page=pinned.begin() as? LibraryBrowseRead.Page ?: return LibraryScanStatus.UpdatedViewPending
        currentCoroutineContext().ensureActive()
        if (!confirmedBrowse(page, published, source)) return LibraryScanStatus.UpdatedViewPending
        return unified(published, confirmed, locale)
    }

    /** The explicit foreground scan publishes the unified head only after the local head is qualified. */
    private suspend fun unified(local: LibraryBrowseResult.Published,
        confirmed: LibraryScanStatus.Published, locale: String): LibraryScanStatus {
        val writerFactory = unifiedWriterFactory ?: return confirmed
        val readerFactory = unifiedReaderFactory ?: return confirmed
        currentCoroutineContext().ensureActive()
        if (closed.get()) return LibraryScanStatus.UpdatedViewPending
        var result = ScanTrace.time("unified.publish") { writerFactory(locale).publish() }
        if (result is UnifiedLibraryPublication.RestartRequired) {
            // Exact abandonment is confined to this explicit scan; reads never restart or publish output.
            result = writerFactory(locale).publish(UnifiedLibraryRestart(result.activeId, result.revision))
        }
        currentCoroutineContext().ensureActive()
        val published = result as? UnifiedLibraryPublication.Published
            ?: return LibraryScanStatus.UpdatedViewPending
        if (published.source.browseId != local.browseId) return LibraryScanStatus.UpdatedViewPending
        val pinned = readerFactory(locale)
        unifiedReader.set(pinned)
        if (closed.get()) pinned.close()
        val page = ScanTrace.time("unified.final_readback") { pinned.verifyPublished() } as? UnifiedLibraryBrowseRead.Page
            ?: return LibraryScanStatus.UpdatedViewPending
        currentCoroutineContext().ensureActive()
        val same = page.pin.head.indexId == published.indexId.toString() &&
            UnifiedLibraryQueries.source(page.pin.build) == published.source &&
            page.pin.currentSource == published.source && !page.pin.updatePending &&
            page.pin.build.gameCount == published.gameCount && page.totals.games == published.gameCount
        return if (same) confirmed else LibraryScanStatus.UpdatedViewPending
    }

    private fun confirmedBrowse(page: LibraryBrowseRead.Page, published: LibraryBrowseResult.Published,
        source: LibraryPublishedSnapshot): Boolean {
        val raw = page.sourceSnapshot
        val identity=page.snapshot.browseId==published.browseId &&
            page.snapshot.sourceBuildId==source.buildId &&
            page.snapshot.sourceHeadRevision==source.headRevision &&
            raw.browseId==published.browseId && raw.sourceBuildId==source.buildId &&
            raw.sourceHeadRevision==source.headRevision
        val counts=raw.visibleCount==source.all.entryCount && raw.unavailableCount==source.all.unavailableCount &&
            raw.unclassifiedCount==source.all.unclassifiedCount && page.snapshot.visibleCount==raw.visibleCount &&
            page.snapshot.unavailableCount in 0..raw.unavailableCount &&
            page.snapshot.unclassifiedCount==raw.unclassifiedCount
        return identity && counts && page.snapshot.completeScope==source.completeScope && !page.updatePending
    }

    private fun refused(result: LibraryProjectionResult): LibraryScanStatus = when (result) {
        LibraryProjectionResult.StoreChanged, LibraryProjectionResult.Changed -> LibraryScanStatus.StoreChanged
        LibraryProjectionResult.Busy -> LibraryScanStatus.Busy
        LibraryProjectionResult.Cancelled, LibraryProjectionResult.Closed -> LibraryScanStatus.PublicationUncertain
        else -> LibraryScanStatus.Failed
    }

    companion object {
        private const val MAX_STEPS = 100_000
        suspend fun forStore(store: DurableStore, leftOut: UnifiedLibraryLeftOut = UnifiedLibraryLeftOut.NONE) =
            LibraryPublicationCoordinator(
                LibraryProjectionProgress.forStore(store), { LibraryPublishedReader.forStore(store) },
                { LibraryBrowseProgress.forStore(store,it) }, { LibraryBrowseReader.forStore(store,it) },
                { UnifiedLibraryPublicationProgress.leavingOut(store, it, leftOut) },
                { UnifiedLibraryBrowseReader.forStore(store,it) })
        internal fun forTesting(writer: LibraryProjectionProgress, readerFactory: suspend () -> LibraryPublishedReader,
            browseWriterFactory: ((String) -> LibraryBrowseProgress)?=null,
            browseReaderFactory: (suspend (String) -> LibraryBrowseReader)?=null,
            unifiedWriterFactory: ((String) -> UnifiedLibraryPublicationProgress)?=null,
            unifiedReaderFactory: (suspend (String) -> UnifiedLibraryBrowseReader)?=null) =
            LibraryPublicationCoordinator(writer, readerFactory,browseWriterFactory,browseReaderFactory,
                unifiedWriterFactory,unifiedReaderFactory)
    }
}
