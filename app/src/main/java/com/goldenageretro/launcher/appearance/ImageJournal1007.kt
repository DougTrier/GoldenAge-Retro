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

/** This receipt is evidence of a prior confirmation, never an instruction to resume automatically. */
internal class ImageJournal1007(context: Context) {
    private val parent = context.noBackupFilesDir
    private val owner1026 = context.packageName
    private val files = ImageJournalFiles1007(parent)

    fun read(): ImageJournalRead1007 = synchronized(lock1007) {
        guarded1007<ImageJournalRead1007>(ImageJournalBlocked1007) { read1007() }
    }

    fun create(record: ImageJournalRecord1007): Boolean = synchronized(lock1007) {
        guarded1007(false) {
            val bytes = ImageJournalCodec1007.encode(record)
            if (record.phase != ImageJournalPhase1007.Confirmed || read1007() != ImageJournalMissing1007) false
            else {
                files.createDirectory()
                files.write(bytes)
            }
        }
    }

    fun advance(expected: ImageJournalRecord1007, next: ImageJournalRecord1007): Boolean = synchronized(lock1007) {
        guarded1007(false) {
            val bytes = ImageJournalCodec1007.encode(next)
            if (!imageJournalAdvance1007(expected, next) || read1007() != ImageJournalLoaded1007(expected)) false
            else files.write(bytes)
        }
    }

    fun recoveryView1009(): ImageRecoveryView1009? = synchronized(lock1007) {
        guarded1007<ImageRecoveryView1009?>(null) { ImageRecoverySlots1009(parent).view() }
    }

    fun recover1009(expectedToken: String): Boolean = synchronized(lock1007) {
        guarded1007(false) { ImageRecovery1009(parent).recover(expectedToken) }
    }

    fun resumeRecovery1009(): Boolean = synchronized(lock1007) {
        guarded1007(false) {
            if (imageNamespaceImportPending1026(parent)) ImageNamespaceImport1026(parent, owner1026).resume()
            else ImageRecovery1009(parent).resume()
        }
    }

    fun preserveUnready1009(expectedToken: String): Boolean = synchronized(lock1007) {
        guarded1007(false) { ImageRecovery1009(parent).preserveUnready(expectedToken) }
    }

    fun retire1009(expected: ImageJournalRecord1007): Boolean = synchronized(lock1007) {
        guarded1007(false) {
            read1007() == ImageJournalLoaded1007(expected) && ImageRecovery1009(parent).retire(expected)
        }
    }

    fun archives1009(): ImageRecoveryArchives1009? = synchronized(lock1007) {
        guarded1007<ImageRecoveryArchives1009?>(null) { ImageRecoverySlots1009(parent).archives() }
    }

    fun preserveUnresolved1009(expectedToken: String): Boolean = synchronized(lock1007) {
        guarded1007(false) { ImageRecovery1009(parent).preserveUnresolved(expectedToken) }
    }

    private fun read1007(): ImageJournalRead1007 {
        return when {
            files.missingDirectory() -> ImageJournalMissing1007
            files.interrupted() -> ImageJournalBlocked1007
            else -> files.read()?.let { ImageJournalLoaded1007(ImageJournalCodec1007.decode(it)) }
                ?: ImageJournalMissing1007
        }
    }

    companion object { internal val lock1007 = Any() }
}

private inline fun <T> guarded1007(failed: T, action: () -> T): T = try { action() }
    catch (_: IOException) { failed }
    catch (_: ErrnoException) { failed }
    catch (_: SecurityException) { failed }
    catch (_: IllegalArgumentException) { failed }
    catch (_: JsonException) { failed }
