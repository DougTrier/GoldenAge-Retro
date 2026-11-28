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
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

internal data object ImageReclaimed1010 : ImagePublication1008

/** Separate completed-retirement and completed-discard authorities; private fixed-slot removal only. */
internal class ImageReclamation1010(private val context: Context,
    private val checkpoint1010: (String) -> Unit = {}) {
    private val journal = ImageJournal1007(context)
    private val root = File(context.noBackupFilesDir, "image-exports")

    fun reclaim(archive: String, expected: ImageJournalRecord1007): ImagePublication1008 =
        ImagePublicationLane1008.run(journal) {
            synchronized(ImageJournal1007.lock1007) {
                authority1010(archive, expected)
                remove1010(expected.plan)
                ImageReclaimed1010
            }
        }

    fun reclaimDiscarded1020(archive: String, expected: ImageJournalRecord1007): ImagePublication1008 =
        ImagePublicationLane1008.run(journal) {
            synchronized(ImageJournal1007.lock1007) {
                ImageDiscardFiles1011(context).readArchived1020(archive, expected)
                current1010(expected)
                remove1010(expected.plan)
                ImageReclaimed1010
            }
        }

    private fun authority1010(archive: String, expected: ImageJournalRecord1007) {
        ImageJournalCodec1007.encode(expected)
        require(expected.phase == ImageJournalPhase1007.Completed)
        require(Regex("active\\.json\\.preserved-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}").matches(archive))
        imageRecoveryDirectory1009(context.noBackupFilesDir)
        imageRecoveryDirectory1009(root)
        val preserved = File(root, archive)
        imageRecoveryDirectory1009(preserved)
        val reader = ImageJournalFiles1007(context.noBackupFilesDir)
        require(reader.readFile1007(File(preserved, "ready")).contentEquals("retire".toByteArray(Charsets.US_ASCII)))
        require(ImageJournalCodec1007.decode(reader.readFile1007(File(preserved, "active.json"))) == expected)
        current1010(expected)
    }

    private fun current1010(expected: ImageJournalRecord1007) {
        when (val current = journal.read()) {
            ImageJournalBlocked1007 -> imageFailure1008("Image recovery must finish before reclamation")
            is ImageJournalLoaded1007 -> require(current.record.plan.snapshot != expected.plan.snapshot)
            ImageJournalMissing1007 -> Unit
        }
    }

    private fun remove1010(plan: ImageJournalPlan1007) {
        val directory = File(root, "snapshot-" + plan.snapshot)
        if (Files.notExists(directory.toPath(), NOFOLLOW_LINKS)) { sync1001(root); return }
        imageRecoveryDirectory1009(directory)
        val identity = identity1010(directory)
        val artifacts = linkedMapOf("payload" to plan.image, "credits.json" to plan.credits)
        for (artifact in listOf(plan.image, plan.credits)) {
            val intent = imageInsertion1008(plan, context.packageName, artifact)
            artifacts[intent.slot] = intent.artifact
        }
        Files.newDirectoryStream(directory.toPath()).use { entries ->
            for (entry in entries) require(artifacts.containsKey(entry.fileName.toString()))
        }
        for ((slot, artifact) in artifacts) verify1010(File(directory, slot), artifact)
        checkpoint1010("verified")
        for ((slot, artifact) in artifacts) {
            imageRecoveryDirectory1009(root)
            imageRecoveryDirectory1009(directory)
            require(identity1010(directory) == identity)
            val file = File(directory, slot)
            if (verify1010(file, artifact)) {
                Files.delete(file.toPath())
                sync1001(directory)
                checkpoint1010(slot)
            }
        }
        require(identity1010(directory) == identity)
        Files.delete(directory.toPath())
        sync1001(root)
    }

    private fun verify1010(file: File, artifact: ImageJournalArtifact1007): Boolean {
        if (Files.notExists(file.toPath(), NOFOLLOW_LINKS)) return false
        val stat = Os.lstat(file.path)
        val snapshot = ImageSnapshot1006(file, artifact.bytes, artifact.sha256, stat.st_dev, stat.st_ino)
        ImageBlob1006(snapshot, artifact.name, artifact.mime).copyVerifiedTo(discard1010)
        return true
    }

    private fun identity1010(directory: File): Pair<Long, Long> =
        Os.lstat(directory.path).let { it.st_dev to it.st_ino }

    companion object {
        private val discard1010 = object : OutputStream() {
            override fun write(value: Int) = Unit
            override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
        }
    }
}
