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
import android.os.OperationCanceledException
import android.provider.DocumentsContract
import androidx.room.PooledConnection
import java.io.FileNotFoundException
import java.util.UUID

internal data class RootScopeAndroidSnapshot(val observation: RootScopeObservation, val grantUri: Uri)

/** Exactly two primary-key reads in one store generation; no provider work under the writer. */
internal class RootScopeAndroidSnapshots(private val store: DurableStore, private val generation: UUID) {
    suspend fun current(observed: Pair<RootScopeObservation, RootScopeObservation>): Pair<RootScopeAndroidSnapshot, RootScopeAndroidSnapshot>? =
        store.assetTransaction { meta ->
            if (meta.generation != generation.toString() || observed.first.rootId.isBlank() ||
                observed.first.rootId >= observed.second.rootId) return@assetTransaction null
            val first = read(this, observed.first) ?: return@assetTransaction null
            val second = read(this, observed.second) ?: return@assetTransaction null
            first to second
        }

    private suspend fun read(db: PooledConnection, expected: RootScopeObservation): RootScopeAndroidSnapshot? = db.usePrepared(
        "SELECT grantUri,androidProfile,providerAuthority,treeDocumentId,availabilityRevision FROM library_root " +
            "WHERE rootId=? AND availability='available' AND typeof(availabilityRevision)='integer' AND availabilityRevision>0",
    ) {
        it.bindText(1, expected.rootId)
        if (!it.step() || (0..3).any(it::isNull)) return@usePrepared null
        val actual = RootScopeObservation(expected.rootId, it.getLong(4), RootScopeDescriptor(it.getText(1), it.getText(2), it.getText(3)))
        if (actual != expected) return@usePrepared null
        RootScopeAndroidSnapshot(actual, Uri.parse(it.getText(0)))
    }
}

internal interface RootScopeAndroidCalls {
    fun hasPersistedRead(treeUri: Uri): Boolean
    fun isChild(parent: Uri, child: Uri): Boolean
}

/** A read-only, exact-grant proof operation. Its caller retains ownership through actual quiescence. */
internal class RootScopeAndroidAuthority(
    private val snapshots: RootScopeAndroidSnapshots,
    private val calls: RootScopeAndroidCalls,
    private val currentProfile: () -> String,
    private val lifetimeFactory: () -> ForegroundProviderLifetime = { ForegroundProviderLifetime() },
) : RootScopeProofVerifier {
    companion object {
        suspend fun forStore(store: DurableStore, resolver: ContentResolver, currentProfile: () -> String): RootScopeAndroidAuthority =
            RootScopeAndroidAuthority(RootScopeAndroidSnapshots(store, store.snapshot().generation), object : RootScopeAndroidCalls {
                override fun hasPersistedRead(treeUri: Uri) = rootReadAccess(resolver, treeUri)
                override fun isChild(parent: Uri, child: Uri) = DocumentsContract.isChildDocument(resolver, parent, child)
            }, currentProfile)
    }

    // A descriptor has no exact persisted grant or root revision and cannot authorize provider access.
    override suspend fun verify(first: RootScopeDescriptor, second: RootScopeDescriptor) = unknown(RootScopeProofKind.Unsupported)

    override suspend fun verifyObserved(observed: Pair<RootScopeObservation, RootScopeObservation>): Pair<RootScopeRelation, RootScopeProofKind> = try {
        lifetimeFactory().run {
            val initial = snapshots.current(observed) ?: return@run unknown(RootScopeProofKind.Failed)
            val first = initial.first; val second = initial.second
            if (!permitted(first) || !permitted(second)) return@run unknown(RootScopeProofKind.Failed)
            val rawFirst = raw(first); val rawSecond = raw(second)
            val scopedFirst = scoped(first); val scopedSecond = scoped(second)
            val verified = RootScopeVerifier { parent, child ->
                ensureOpen()
                if (!permitted(first) || !permitted(second)) throw SecurityException("Root grant changed")
                fun map(uri: Uri): Uri = when (uri) {
                    rawFirst -> scopedFirst
                    rawSecond -> scopedSecond
                    else -> throw IllegalArgumentException("Unobserved root")
                }
                calls.isChild(map(parent), map(child))
            }.verify(first.observation.descriptor, second.observation.descriptor)
            ensureOpen()
            if (!permitted(first) || !permitted(second) || snapshots.current(observed) != initial) unknown(RootScopeProofKind.Failed)
            else verified
        }
    } catch (_: ForegroundProviderDeadline) { unknown(RootScopeProofKind.TimedOut) }
    catch (_: FileNotFoundException) { unknown(RootScopeProofKind.Failed) }
    catch (_: SecurityException) { unknown(RootScopeProofKind.Failed) }
    catch (_: UnsupportedOperationException) { unknown(RootScopeProofKind.Unsupported) }
    catch (_: IllegalArgumentException) { unknown(RootScopeProofKind.Failed) }
    catch (_: OperationCanceledException) { unknown(RootScopeProofKind.TimedOut) }

    private fun permitted(root: RootScopeAndroidSnapshot): Boolean {
        val descriptor = root.observation.descriptor
        return descriptor.androidProfile == currentProfile() && !descriptor.providerAuthority.isNullOrBlank() &&
            !descriptor.treeDocumentId.isNullOrBlank() && root.grantUri.scheme == ContentResolver.SCHEME_CONTENT &&
            root.grantUri.authority == descriptor.providerAuthority &&
            DocumentsContract.getTreeDocumentId(root.grantUri) == descriptor.treeDocumentId && calls.hasPersistedRead(root.grantUri)
    }
    private fun raw(root: RootScopeAndroidSnapshot) = DocumentsContract.buildDocumentUri(
        requireNotNull(root.observation.descriptor.providerAuthority), requireNotNull(root.observation.descriptor.treeDocumentId))
    private fun scoped(root: RootScopeAndroidSnapshot) = DocumentsContract.buildDocumentUriUsingTree(
        root.grantUri, requireNotNull(root.observation.descriptor.treeDocumentId))
    private fun unknown(kind: RootScopeProofKind) = RootScopeRelation.Unknown to kind
}
