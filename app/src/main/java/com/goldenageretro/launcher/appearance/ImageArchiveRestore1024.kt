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
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

internal data object ImageRestored1024 : ImagePublication1008

/** Restores private progress only. Existing explicit Continue owns all shared-file verification/publication. */
internal class ImageArchiveRestore1024(private val context: Context,
    private val checkpoint: (String) -> Unit = {}) {
    private val journal = ImageJournal1007(context)
    private val parent get() = context.noBackupFilesDir
    private val root get() = File(parent, "image-exports")

    fun restore(name: String, expected: ImageJournalRecord1007): ImagePublication1008 =
        ImagePublicationLane1008.run(journal) {
            synchronized(ImageJournal1007.lock1007) {
                if (journal.read() != ImageJournalMissing1007 || !eligible(name, expected)) ImageFailed1008 else {
                    copy1024(ImageJournalCodec1007.encode(expected))
                    checkpoint("copied")
                    val recovery = ImageRecovery1009(parent, checkpoint)
                    val recovered = recovery.recover(ImageRecoverySlots1009(parent).view().token)
                    if (recovered && journal.read() == ImageJournalLoaded1007(expected)) ImageRestored1024
                    else ImagePending1008(journal.read())
                }
            }
        }

    /** A read-only hint; every explicit restore repeats these strict source checks under the journal lock. */
    fun eligible(name: String, expected: ImageJournalRecord1007): Boolean = imageGuard1014(false) {
        require(Regex("active\\.json\\.preserved-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}").matches(name))
        require(expected.phase != ImageJournalPhase1007.Completed)
        val group = File(root, name)
        imageRecoveryDirectory1009(parent)
        imageRecoveryDirectory1009(root)
        imageRecoveryDirectory1009(group)
        val reader = ImageJournalFiles1007(parent)
        val clean = listOf("active.json.new", "active.json.bak", "selected", "record",
            "active.json.recovery", "active.json.discard").all {
            Files.notExists(File(group, it).toPath(), NOFOLLOW_LINKS)
        }
        clean && reader.readFile1007(File(group, "ready")).contentEquals("retire".toByteArray(Charsets.US_ASCII)) &&
            ImageJournalCodec1007.decode(reader.readFile1007(File(group, "active.json"))) == expected
    }

    private fun copy1024(bytes: ByteArray) {
        val target = File(root, "active.json.new")
        val fd = Os.open(target.path, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or
            OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0x180)
        try {
            FileOutputStream(fd).use { output -> output.write(bytes); output.fd.sync() }
        } finally { if (fd.valid()) Os.close(fd) }
        if (!ImageJournalFiles1007(parent).readFile1007(target).contentEquals(bytes))
            imageFailure1008("Restored image status not verified")
        sync1001(root)
    }
}

internal object ImageArchiveRestoreChecks1024 {
    fun admits(snapshot: ImageOwnerSnapshot1013, entry: ImageArchiveEntry1016): Boolean =
        entry.restorable1024 && entry.kind == ImageArchiveKind1016.Receipt &&
            entry.record?.phase?.let { it != ImageJournalPhase1007.Completed } == true &&
            snapshot.read == ImageJournalMissing1007 && snapshot.recovery?.fenced != true && !snapshot.discardFence &&
            snapshot.archives?.window?.failed != true && snapshot.archiveDetails?.entries?.any { it === entry } == true

    fun run(context: Context, work: ImageWork1013): ImagePublication1008 {
        val snapshot = work.snapshot
        val entry = work.archive
        return if (snapshot == null || entry == null || !admits(snapshot, entry)) ImageFailed1008
        else ImageArchiveRestore1024(context).restore(entry.name, checkNotNull(entry.record))
    }
}
