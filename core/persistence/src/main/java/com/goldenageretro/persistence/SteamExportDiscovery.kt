/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.Process
import android.os.UserManager
import android.provider.DocumentsContract
import com.goldenageretro.persistence.providers.SteamGameNativeExports
import com.goldenageretro.persistence.providers.SteamMarker
import com.goldenageretro.persistence.providers.SteamMarkerBatch
import java.io.IOException
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Read-only GameNative export discovery for one owner (IMPLEMENTATION-BASELINE-232). It composes SafChildReader,
 * the persisted read-grant boundary and the existing Steam parser; it never takes or releases grants, recurses,
 * writes, imports, launches or claims absence. One attempt at a time: a concurrent call is Busy, a closed owner is
 * Closed, and cancel/close record their intent under the publication lock before signalling the active attempt, so a
 * late provider or source callback cannot complete it. Caller cancellation and every Error propagate with any cleanup
 * failure suppressed onto them; ownership is released even when signal cancellation throws. A blocked provider is not
 * abandoned on a timer.
 */
internal class SteamExportDiscovery(
    private val reader: SafChildReader,
    private val documents: SteamExportDocuments,
    private val grants: PersistedSafGrants,
    /** Delivers an owner cancellation to the attempt's signal outside the lock; tests may delay it. */
    private val dispatchCancel: (CancellationSignal) -> Unit = { it.cancel() },
    private val currentUserSerial: () -> Long,
) : AutoCloseable {
    private val lock = Any()
    private var closed = false
    private var active: Attempt? = null
    private var retained: SteamExportOutcome.Discovered? = null

    /** The latest attempt's completed observation, cleared by a new attempt, cancel or close. */
    fun retained(): SteamExportOutcome.Discovered? = synchronized(lock) { retained }

    /** [liveSource] is the caller's current configuration; null or any difference refuses as SourceChanged. */
    suspend fun discover(
        source: SteamExportSource,
        liveSource: suspend () -> SteamExportSource?,
    ): SteamExportOutcome {
        val current = Attempt(CancellationSignal())
        return admit(current) ?: current.use {
            publish(it, attempt(SteamExportFence(source, liveSource, it.signal)))
        }
    }

    /** Stops the active attempt, if any, and forgets the retained observation; the owner stays usable. */
    fun cancel() {
        val current = synchronized(lock) {
            retained = null
            active?.also { it.cancelRequested = true }
        }
        current?.let { dispatchCancel(it.signal) }
    }

    override fun close() {
        val current = synchronized(lock) {
            closed = true
            retained = null
            active?.also { it.cancelRequested = true }
        }
        current?.let { dispatchCancel(it.signal) }
    }

    private fun admit(current: Attempt): SteamExportOutcome? = synchronized(lock) {
        when {
            closed -> SteamExportOutcome.Closed
            active != null -> SteamExportOutcome.Busy
            else -> {
                active = current
                retained = null
                null
            }
        }
    }

    private fun publish(current: Attempt, outcome: SteamExportOutcome): SteamExportOutcome =
        synchronized(lock) {
            when {
                closed -> SteamExportOutcome.Closed
                current.cancelRequested -> SteamExportOutcome.Cancelled
                else -> outcome.also {
                    if (it is SteamExportOutcome.Discovered) {
                        retained = it
                        current.published = it
                    }
                }
            }
        }

    /** One admitted attempt. Its lock-guarded fields are read and written only under [lock]. */
    private inner class Attempt(val signal: CancellationSignal) : AutoCloseable {
        var cancelRequested = false
        var published: SteamExportOutcome.Discovered? = null

        /** Signals the attempt; ownership is released even if a provider's cancel listener throws. */
        override fun close() {
            var dispatched = false
            try {
                signal.cancel()
                dispatched = true
            } finally {
                synchronized(lock) {
                    if (active === this) active = null
                    if (!dispatched && published != null && retained === published) retained = null
                }
            }
        }
    }

    private suspend fun attempt(fence: SteamExportFence): SteamExportOutcome = try {
        withContext(Dispatchers.IO) { observe(fence) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (refused: SteamExportRefused) {
        SteamExportOutcome.Refused(refused.reason)
    } catch (_: OperationCanceledException) {
        SteamExportOutcome.Refused(SteamExportRefusal.ProviderFailure)
    } catch (_: IOException) {
        SteamExportOutcome.Refused(SteamExportRefusal.IoFailure)
    } catch (_: SecurityException) {
        SteamExportOutcome.Refused(SteamExportRefusal.AccessDenied)
    } catch (_: IllegalArgumentException) {
        SteamExportOutcome.Refused(SteamExportRefusal.ProviderFailure)
    } catch (_: IllegalStateException) {
        SteamExportOutcome.Refused(SteamExportRefusal.ProviderFailure)
    }

    private suspend fun observe(fence: SteamExportFence): SteamExportOutcome {
        val source = fence.expected
        authorize(fence)
        val parent = DocumentsContract.getTreeDocumentId(source.treeUri)
        val candidates = SteamExportCandidates(parent)
        val listing = reader.read(source.treeUri, parent, fence.cancellation) { batch ->
            fence.checkpoint()
            candidates.accept(batch)
            fence.checkpoint()
        }
        if (listing != SafChildReadResult.Complete) return SteamExportOutcome.Incomplete(listing)
        fence.source()
        val buffer = ByteArray(SteamMarkerPayload.BUFFER_BYTES)
        val markers = candidates.candidates().map { marker(fence, it, buffer) }
        authorize(fence)
        val batch = SteamGameNativeExports.batch(markers)
        val owned = SteamMarkerBatch(Collections.unmodifiableList(ArrayList(batch.observed)))
        return SteamExportOutcome.Discovered(source, owned)
    }

    /** Exact profile and persisted read grant, then the live source; before the query and before any result. */
    private suspend fun authorize(fence: SteamExportFence) {
        fence.checkpoint()
        refuseSteamExportIf(currentUserSerial() != fence.expected.userSerial, SteamExportRefusal.ProfileMismatch)
        refuseSteamExportIf(!grants.hasPersistedRead(fence.expected.treeUri), SteamExportRefusal.GrantMissing)
        fence.source()
    }

    private suspend fun marker(
        fence: SteamExportFence,
        candidate: SteamExportCandidate,
        buffer: ByteArray,
    ): SteamMarker {
        fence.source()
        val document = DocumentsContract.buildDocumentUriUsingTree(fence.expected.treeUri, candidate.documentId)
        val context = currentCoroutineContext()
        val payload = documents.open(document, fence.cancellation)?.use { stream ->
            val bytes = SteamMarkerPayload.read(stream, buffer) {
                context.ensureActive()
                fence.cancellation.throwIfCanceled()
            }
            fence.source()
            bytes
        }
        refuseSteamExportIf(payload == null, SteamExportRefusal.OpenUnavailable)
        fence.source()
        val marker = payload?.let { SteamGameNativeExports.parse(candidate.displayName, it) }
        refuseSteamExportIf(marker == null, SteamExportRefusal.MalformedMarker)
        return requireNotNull(marker)
    }

    internal companion object {
        /** Production wiring; the profile serial is read at each fence, never cached. */
        fun android(context: Context): SteamExportDiscovery {
            val resolver = context.contentResolver
            val users = context.getSystemService(UserManager::class.java)
            return SteamExportDiscovery(
                SafChildReader(resolver),
                AndroidSteamExportDocuments(resolver),
                AndroidPersistedSafGrants(resolver),
            ) { users.getSerialNumberForUser(Process.myUserHandle()) }
        }
    }
}
