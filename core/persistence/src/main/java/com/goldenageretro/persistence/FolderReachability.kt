/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/** Whether a library folder can be read now: its tree grant and the folder's own document ID (IMP-06.02, INV-428). */
internal fun interface FolderReachability {
    suspend fun check(tree: Uri, document: String): SafRootReachabilityResult
}

/**
 * Asks the question a scan asks first, the folder's children through the scan's own [SafChildReader], and stops after the
 * first batch. Rows, an empty folder or a provider still loading are Available. No answer (Android's storage provider
 * gives none once a card is removed: "No root for …"), a provider failure, or no answer within [deadlineMs] are
 * TemporaryUnavailable; past the deadline the query's cancellation signal is raised and the read is no longer waited
 * for, since Android bounds no provider query. A refusal by permission is PermissionLost.
 */
internal class AndroidFolderReachability(private val reader: SafChildReader, private val deadlineMs: Long = DEADLINE_MS) :
    FolderReachability {
    constructor(resolver: ContentResolver) : this(SafChildReader(resolver))

    private class Reached : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    override suspend fun check(tree: Uri, document: String): SafRootReachabilityResult {
        val signal = CancellationSignal()
        val read = probes.async {
            try {
                when (reader.read(tree, document, signal) { throw Reached() }) {
                    SafChildReadResult.Unavailable -> SafRootReachabilityResult.TemporaryUnavailable
                    else -> SafRootReachabilityResult.Available
                }
            } catch (_: Reached) {
                SafRootReachabilityResult.Available
            } catch (_: SecurityException) {
                SafRootReachabilityResult.PermissionLost
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                SafRootReachabilityResult.TemporaryUnavailable
            }
        }
        try {
            return withTimeoutOrNull(deadlineMs) { read.await() } ?: SafRootReachabilityResult.TemporaryUnavailable
        } finally {
            if (!read.isCompleted) { signal.cancel(); read.cancel() }
        }
    }

    companion object {
        const val DEADLINE_MS = 5_000L
        // Reads run apart from the caller, so one a provider holds cannot hold the scan that asked.
        private val probes = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
