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
import android.os.ParcelFileDescriptor
import com.goldenageretro.persistence.providers.SteamMarkerBatch
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * One caller-proven export folder: provider instance, Android profile, exact picked tree and revisions. A returned
 * stamp is an observation; any later writer must revalidate it. Identity never comes from a folder or filename.
 */
internal data class SteamExportSource(
    val providerInstance: UUID,
    val userSerial: Long,
    val treeUri: Uri,
    val configurationRevision: Long,
    val observationRevision: Long,
) {
    init {
        require(userSerial >= 0 && configurationRevision > 0 && observationRevision > 0)
        require(treeUri.scheme == ContentResolver.SCHEME_CONTENT && treeUri.query == null && treeUri.fragment == null)
        val authority = treeUri.authority
        require(!authority.isNullOrBlank() && authority.length <= MAX_AUTHORITY_LENGTH)
        val segments = treeUri.pathSegments
        require(segments.size == 2 && segments.first() == "tree")
        require(segments.last().isNotBlank() && segments.last().length <= MAX_TREE_ID_LENGTH)
    }

    private companion object {
        const val MAX_AUTHORITY_LENGTH = 512
        const val MAX_TREE_ID_LENGTH = 4_096
    }
}

/** One attempt's typed result. Only [Discovered] carries markers, and its absence is never authoritative. */
internal sealed interface SteamExportOutcome {
    data class Discovered(val source: SteamExportSource, val batch: SteamMarkerBatch) : SteamExportOutcome

    /** Loading, Unavailable or ProviderNotice: the listing was partial or unknown, so nothing was opened or kept. */
    data class Incomplete(val listing: SafChildReadResult) : SteamExportOutcome {
        init { require(listing != SafChildReadResult.Complete) }
    }

    data class Refused(val reason: SteamExportRefusal) : SteamExportOutcome

    data object Busy : SteamExportOutcome

    data object Closed : SteamExportOutcome

    data object Cancelled : SteamExportOutcome
}

/** Read-only document opening; the caller owns and closes every returned stream. */
internal fun interface SteamExportDocuments {
    fun open(document: Uri, cancellation: CancellationSignal): InputStream?
}

/** Android read-only descriptor boundary; no raw path, private provider database or write mode. */
internal class AndroidSteamExportDocuments(
    private val openDescriptor: (Uri, String, CancellationSignal) -> ParcelFileDescriptor?,
) : SteamExportDocuments {
    constructor(resolver: ContentResolver) : this(
        { uri, mode, cancellation -> resolver.openFileDescriptor(uri, mode, cancellation) },
    )

    override fun open(document: Uri, cancellation: CancellationSignal): InputStream? {
        val descriptor = openDescriptor(document, READ_ONLY, cancellation) ?: return null
        var owned = false
        try {
            val stream = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            owned = true
            return stream
        } finally {
            if (!owned) descriptor.close()
        }
    }

    private companion object {
        const val READ_ONLY = "r"
    }
}

/** Coroutine/signal checks plus the caller's live configuration, compared with the complete admitted stamp. */
internal class SteamExportFence(
    val expected: SteamExportSource,
    private val liveSource: suspend () -> SteamExportSource?,
    val cancellation: CancellationSignal,
) {
    suspend fun checkpoint() {
        currentCoroutineContext().ensureActive()
        cancellation.throwIfCanceled()
    }

    /** The callback may suspend; nothing is locked here, so an explicit close can still signal this attempt. */
    suspend fun source() {
        checkpoint()
        val live = liveSource()
        checkpoint()
        refuseSteamExportIf(live != expected, SteamExportRefusal.SourceChanged)
    }
}
