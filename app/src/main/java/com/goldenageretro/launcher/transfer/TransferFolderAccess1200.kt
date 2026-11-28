/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import java.io.Closeable
import java.io.File
import java.io.IOException

internal data class FolderIntentReply1200(val prepared: Int = 0, val declared: DeclaredFolder1200? = null,
    val refusal: FolderRefusal1200? = null)
internal data class FolderSource1200(val folder: ReceivingFolder1200, val source: TransferSource1200)

internal fun itemRefusal1200(refusal: FolderRefusal1200?): ItemRefusal = when (refusal) {
    FolderRefusal1200.NoRoom -> ItemRefusal.NoRoom
    FolderRefusal1200.NameConflict -> ItemRefusal.NameConflict
    FolderRefusal1200.Ambiguous -> ItemRefusal.Ambiguous
    FolderRefusal1200.HistoryUnavailable -> ItemRefusal.HistoryUnavailable
    FolderRefusal1200.UnverifiedSource -> ItemRefusal.UnverifiedSource
    FolderRefusal1200.BadName -> ItemRefusal.BadName
    FolderRefusal1200.TooLarge, FolderRefusal1200.TooMany -> ItemRefusal.TooLarge
    else -> ItemRefusal.InvalidIntent
}

private class OpenIntent1200(file: File, canPrepare: (Long) -> Boolean, existingRequired: Boolean) {
    val database = TransferIntentDatabase1200(file, existingRequired)
    val preparation = TransferIntentPreparation1200(database, canPrepare)
    val folders = TransferIntentFolders1200(database, preparation)
    val completion = TransferCompletionIndex1200(database, canPrepare)
}

/** Receiving-session admission plus the store's existing writer lock; metadata never grants live authorization. */
internal class TransferFolderAccess1200(private val file: File, private val writer: Any,
    private val existingHistory: () -> Boolean = { false },
    private val canPrepare: (Long) -> Boolean) : Closeable {
    private val session = Any()
    @Volatile private var owner: String? = null
    private var opened: OpenIntent1200? = null

    val receiving: Boolean get() = owner != null

    fun begin(id: String) = synchronized(session) {
        require(KEY.matches(id))
        check(owner == null || owner == id)
        owner = id
    }

    /** Live authorization ends immediately; never wait for a metadata transaction on Android's UI thread. */
    fun end(id: String) = synchronized(session) {
        if (owner == id) owner = null
    }

    override fun close() {
        synchronized(writer) {
            synchronized(session) { owner = null }
            opened?.database?.close()
            opened = null
        }
    }

    fun page(id: String, nonce: String, expected: Int, offset: Int, files: List<TransferSource1200>,
        activity: () -> Unit): FolderIntentReply1200 = synchronized(writer) {
        val (reply, failure) = guarded {
            requireOwner(id, nonce)
            val state = history
            val sealed = state.folders.receipt(nonce)
            if (sealed != null) FolderIntentReply1200(declared = sealed) else {
                state.preparation.clearObsoleteOwners(id)
                val count = state.preparation.stage(id, nonce, expected, offset, files) {
                    intentRequires1200(owner == id && !Thread.currentThread().isInterrupted)
                    activity()
                }
                requireOwner(id, nonce)
                FolderIntentReply1200(prepared = count)
            }
        }
        reply ?: FolderIntentReply1200(refusal = failure)
    }

    fun seal(id: String, nonce: String, separate: Boolean,
        continueIntent: String? = null): FolderIntentReply1200 = synchronized(writer) {
        val (reply, failure) = guarded {
            requireOwner(id, nonce)
            intentRequires1200(continueIntent == null || KEY.matches(continueIntent))
            val state = history
            val previous = state.folders.receipt(nonce)
            if (previous != null && continueIntent == null) FolderIntentReply1200(declared = previous) else {
                if (previous == null) {
                    intentRequires1200(canPrepare(state.preparation.estimatedSeal(nonce)), FolderRefusal1200.NoRoom)
                }
                val declared = state.folders.seal(id, nonce, separate, continueIntent)
                requireOwner(id, nonce)
                FolderIntentReply1200(declared = declared)
            }
        }
        reply ?: FolderIntentReply1200(refusal = failure)
    }

    fun abandon(id: String, nonce: String): FolderIntentReply1200 = synchronized(writer) {
        val (_, failure) = guarded {
            requireOwner(id, nonce)
            history.preparation.abandon(id, nonce)
        }
        FolderIntentReply1200(refusal = failure)
    }

    fun resolve(intent: String, path: String, size: Long, sha256: String):
        Pair<FolderSource1200?, FolderRefusal1200?> = synchronized(writer) {
        guarded {
            intentRequires1200(owner != null && KEY.matches(intent))
            val folders = history.folders
            val folder = folders.declared(intent) ?: throw TransferIntentRefused1200(FolderRefusal1200.InvalidIntent)
            val source = folders.source(folder.id, path)
                ?: throw TransferIntentRefused1200(FolderRefusal1200.InvalidIntent)
            intentRequires1200(source.size == size && source.sha256 == sha256, FolderRefusal1200.NameConflict)
            FolderSource1200(folder, source)
        }
    }

    fun source(folder: String, path: String): Pair<FolderSource1200?, FolderRefusal1200?> = synchronized(writer) {
        guarded {
            intentRequires1200(owner != null && KEY.matches(folder))
            val folders = history.folders
            val found = folders.folder(folder) ?: throw TransferIntentRefused1200(FolderRefusal1200.NameConflict)
            val source = folders.source(folder, path)
                ?: throw TransferIntentRefused1200(FolderRefusal1200.InvalidIntent)
            FolderSource1200(found, source)
        }
    }

    fun block(folder: String): Boolean = synchronized(writer) {
        val (_, failure) = guarded {
            intentRequires1200(owner != null && KEY.matches(folder))
            history.folders.block(folder)
        }
        failure == null
    }

    fun <T> completion(action: (TransferCompletionIndex1200) -> T): Pair<T?, FolderRefusal1200?> =
        synchronized(writer) {
            guarded {
                intentRequires1200(owner != null && !Thread.currentThread().isInterrupted)
                action(history.completion).also { intentRequires1200(owner != null) }
            }
        }

    private fun requireOwner(id: String, nonce: String) {
        intentRequires1200(owner == id && KEY.matches(nonce))
    }

    private val history: OpenIntent1200 get() {
        val current = opened
        return current ?: run {
            intentRequires1200(owner != null)
            val existingRequired = existingHistory()
            if (!file.exists()) {
                intentRequires1200(!existingRequired, FolderRefusal1200.HistoryUnavailable)
                intentRequires1200(canPrepare(TransferIntentPreparation1200.MIN_METADATA_BYTES),
                    FolderRefusal1200.NoRoom)
            }
            OpenIntent1200(file, canPrepare, existingRequired).also { opened = it }
        }
    }

    companion object {
        private val KEY = Regex("[0-9a-f]{32}")
    }
}

private fun <T> guarded(action: () -> T): Pair<T?, FolderRefusal1200?> = try {
    action() to null
} catch (refused: TransferIntentRefused1200) { null to refused.refusal }
    catch (_: SQLiteFullException) { null to FolderRefusal1200.NoRoom }
    catch (_: SQLiteException) { unavailable() }
    catch (_: IOException) { unavailable() }
    catch (_: SecurityException) { unavailable() }
    catch (_: IllegalStateException) { unavailable() }

private fun unavailable(): Pair<Nothing?, FolderRefusal1200> {
    return null to FolderRefusal1200.HistoryUnavailable
}
