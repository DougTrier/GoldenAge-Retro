/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.system.Os
import android.system.OsConstants
import android.os.Process
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID

/** Explicit private preservation only. Never queries, creates, deletes or publishes a shared item. */
internal class ImageRecovery1009(parent: File, private val checkpoint1009: (String) -> Unit = {}) {
    private val slots = ImageRecoverySlots1009(parent)
    private val root get() = slots.root
    private val marker get() = slots.marker

    fun recover(expectedToken: String): Boolean {
        val view = slots.view()
        val chosen = view.candidate()
        return if (view.fenced || view.token != expectedToken || chosen == null) false
        else {
            begin1009(ImageJournalCodec1007.encode(chosen))
            resume()
        }
    }

    fun retire(expected: ImageJournalRecord1007): Boolean {
        val view = slots.view()
        val only = view.entries.filter { it.identity != "absent" }
        if (view.fenced || expected.phase != ImageJournalPhase1007.Completed ||
            only.singleOrNull()?.record != expected) return false
        begin1009(null)
        return resume()
    }

    private fun begin1009(selected: ByteArray?) {
        imageRecoveryDirectory1009(root)
        if (!marker.mkdir()) imageFailure1008("Image recovery already pending")
        imageRecoveryDirectory1009(marker)
        if (selected != null) write1009(File(marker, "selected"), selected)
        val ready = selected?.let { "restore:" + imageRecoveryHash1009(it) } ?: "retire"
        write1009(File(marker, "ready"), ready.toByteArray(Charsets.US_ASCII))
        sync1001(marker)
        sync1001(root)
        checkpoint1009("prepared")
    }

    fun resume(): Boolean {
        imageRecoveryDirectory1009(root)
        imageRecoveryDirectory1009(marker)
        val ready = slots.bytes(File(marker, "ready")).toString(Charsets.US_ASCII)
        if (ready != "retire" && !Regex("restore:[0-9a-f]{64}").matches(ready))
            imageFailure1008("Image recovery decision unavailable")
        val selected = File(marker, "selected")
        val restoring = ready.startsWith("restore:")
        val installed = restoring && Files.notExists(selected.toPath(), NOFOLLOW_LINKS)
        if (restoring) validate1009(if (installed) File(root, "active.json") else selected,
            ready.removePrefix("restore:"))
        checkpoint1009("before-resume-seal")
        seal1009(File(marker, "ready"))
        sync1001(marker)
        sync1001(root)
        move1009(installed)
        if (restoring && !installed) {
            Files.move(selected.toPath(), File(root, "active.json").toPath())
            sync1001(marker)
            sync1001(root)
            checkpoint1009("installed")
        }
        if (restoring) validate1009(File(root, "active.json"), ready.removePrefix("restore:"))
        else if (IMAGE_RECOVERY_SLOTS1009.any { !Files.notExists(File(root, it).toPath(), NOFOLLOW_LINKS) })
            imageFailure1008("Image retirement incomplete")
        archive1009()
        return true
    }

    /** Explicit preservation never follows a fence entry or deletes a shared item. */
    fun preserveUnready(expectedToken: String): Boolean {
        val view = slots.view()
        if (!view.fenced || view.token != expectedToken) return false
        val directory = Files.isDirectory(marker.toPath(), NOFOLLOW_LINKS)
        return if (directory && !Files.notExists(File(marker, "ready").toPath(), NOFOLLOW_LINKS))
            slots.preserveNamespace(expectedToken)
        else { archive1009(); true }
    }

    /** Explicitly keep unresolved records intact; this neither removes their public items nor resumes them. */
    fun preserveUnresolved(expectedToken: String): Boolean {
        val view = slots.view()
        if (view.fenced || view.token != expectedToken || view.entries.none { it.identity != "absent" }) return false
        begin1009(null)
        return resume()
    }

    private fun move1009(installed: Boolean) {
        for (name in IMAGE_RECOVERY_SLOTS1009) {
            val source = File(root, name)
            val destination = File(marker, name)
            val keepInstalled = installed && name == "active.json"
            if (!keepInstalled && !Files.notExists(source.toPath(), NOFOLLOW_LINKS)) {
                if (!Files.notExists(destination.toPath(), NOFOLLOW_LINKS))
                    imageFailure1008("Conflicting image recovery entry")
                Files.move(source.toPath(), destination.toPath())
                sync1001(marker)
                sync1001(root)
                checkpoint1009(name)
            }
        }
    }

    private fun validate1009(file: File, expectedHash: String) {
        val bytes = slots.bytes(file)
        if (imageRecoveryHash1009(bytes) != expectedHash) imageFailure1008("Image recovery state changed")
        ImageJournalCodec1007.decode(bytes)
        seal1009(file)
    }

    private fun archive1009() {
        val destination = File(root, "active.json.preserved-" + UUID.randomUUID())
        Files.move(marker.toPath(), destination.toPath())
        sync1001(root)
        checkpoint1009("archived")
    }

    private fun write1009(file: File, bytes: ByteArray) {
        require(bytes.size in 1..IMAGE_JOURNAL_BYTES1007)
        val fd = Os.open(file.path, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or
            OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, PRIVATE_MODE1009)
        try {
            FileOutputStream(fd).use { output -> output.write(bytes); output.fd.sync() }
        } finally { if (fd.valid()) Os.close(fd) }
        if (!slots.bytes(file).contentEquals(bytes)) imageFailure1008("Image recovery decision not verified")
    }

    private fun seal1009(file: File) {
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or
            OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC, 0)
        try {
            val stat = Os.fstat(fd)
            val owned = stat.st_uid == Process.myUid() && stat.st_nlink == 1L && OsConstants.S_ISREG(stat.st_mode)
            if (!owned || stat.st_size !in 1..IMAGE_JOURNAL_BYTES1007.toLong())
                imageFailure1008("Unsafe image recovery decision")
            Os.fsync(fd)
        } finally { Os.close(fd) }
    }

    companion object { private const val PRIVATE_MODE1009 = 0x180 }
}
