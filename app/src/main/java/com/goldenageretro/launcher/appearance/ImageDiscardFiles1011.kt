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
import java.util.UUID

internal data class ImageDiscardIntent1011(val record: ImageJournalRecord1007,
    val image: String?, val credits: String?)

/** Durable fixed targets before any deletion; unknown or incomplete intent never authorizes removal. */
internal class ImageDiscardFiles1011(context: Context, private val checkpoint1011: (String) -> Unit = {}) {
    private val parent = context.noBackupFilesDir
    private val root = File(parent, "image-exports")
    private val marker = File(root, "active.json.discard")
    private val reader = ImageJournalFiles1007(parent)

    fun exists(): Boolean = !Files.notExists(marker.toPath(), NOFOLLOW_LINKS)

    /** Observation only; explicit removal must still validate and reseal the complete intent. */
    fun inspectRecord1014(): ImageJournalRecord1007? {
        if (!exists()) return null
        imageRecoveryDirectory1009(parent)
        imageRecoveryDirectory1009(root)
        imageRecoveryDirectory1009(marker)
        return ImageJournalCodec1007.decode(reader.readFile1007(File(marker, "record")))
            .takeIf { it.phase != ImageJournalPhase1007.Completed }
    }

    fun prepare(intent: ImageDiscardIntent1011) {
        imageRecoveryDirectory1009(parent)
        imageRecoveryDirectory1009(root)
        if (!marker.mkdir()) imageFailure1008("Image removal intent already exists")
        sync1001(root)
        write1011(File(marker, "record"), ImageJournalCodec1007.encode(intent.record))
        checkpoint1011("before-ready")
        write1011(File(marker, "ready"), ready1011(intent))
        sync1001(marker)
        sync1001(root)
        require(load(intent.record) == intent)
    }

    fun load(expected: ImageJournalRecord1007): ImageDiscardIntent1011 {
        imageRecoveryDirectory1009(parent)
        imageRecoveryDirectory1009(root)
        imageRecoveryDirectory1009(marker)
        val recordFile = File(marker, "record")
        require(ImageJournalCodec1007.decode(reader.readFile1007(recordFile)) == expected)
        require(expected.phase != ImageJournalPhase1007.Completed)
        val readyFile = File(marker, "ready")
        val intent = decodeReady1020(reader.readFile1007(readyFile), expected)
        val active = File(root, "active.json")
        val archived = File(marker, "active.json")
        val activeMissing = Files.notExists(active.toPath(), NOFOLLOW_LINKS)
        require(activeMissing || Files.notExists(archived.toPath(), NOFOLLOW_LINKS))
        val current = if (activeMissing) archived else active
        require(ImageJournalCodec1007.decode(reader.readFile1007(current)) == expected)
        require(listOf("active.json.new", "active.json.bak", "active.json.recovery").all {
            Files.notExists(File(root, it).toPath(), NOFOLLOW_LINKS)
        })
        seal1011(recordFile)
        seal1011(readyFile)
        sync1001(marker)
        sync1001(root)
        return intent
    }

    fun archive(expected: ImageJournalRecord1007): String {
        load(expected)
        val active = File(root, "active.json")
        if (!Files.notExists(active.toPath(), NOFOLLOW_LINKS)) {
            Files.move(active.toPath(), File(marker, "active.json").toPath())
            sync1001(marker)
            sync1001(root)
            checkpoint1011("receipt-moved")
        }
        val name = "active.json.discarded-" + UUID.randomUUID()
        val destination = File(root, name)
        Files.move(marker.toPath(), destination.toPath())
        sync1001(root)
        require(ImageJournalCodec1007.decode(reader.readFile1007(File(destination, "active.json"))) == expected)
        return name
    }

    /** Read-only completed-discard evidence, never a live removal intent or a public-store operation. */
    fun readArchived1020(archive: String, expected: ImageJournalRecord1007): ImageDiscardIntent1011 {
        require(Regex("active\\.json\\.discarded-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}").matches(archive))
        require(expected.phase != ImageJournalPhase1007.Completed)
        imageRecoveryDirectory1009(parent)
        imageRecoveryDirectory1009(root)
        val group = File(root, archive)
        imageRecoveryDirectory1009(group)
        for (slot in listOf("record", "active.json")) {
            require(ImageJournalCodec1007.decode(reader.readFile1007(File(group, slot))) == expected)
        }
        return decodeReady1020(reader.readFile1007(File(group, "ready")), expected)
    }

    private fun decodeReady1020(bytes: ByteArray, expected: ImageJournalRecord1007): ImageDiscardIntent1011 {
        val lines = bytes.toString(Charsets.US_ASCII).split('\n')
        require(lines.size == READY_LINES1011 && lines.last().isEmpty())
        fun item(value: String): String? = if (value == "-") null else value.also { require(imageItem1008(it)) }
        val intent = ImageDiscardIntent1011(expected, item(lines[2]), item(lines[3]))
        require(bytes.contentEquals(ready1011(intent)))
        require(expected.imageUri == null || expected.imageUri == intent.image)
        require(expected.creditsUri == null || expected.creditsUri == intent.credits)
        return intent
    }

    private fun ready1011(intent: ImageDiscardIntent1011): ByteArray = listOf("goldenage-image-discard-1",
        imageRecoveryHash1009(ImageJournalCodec1007.encode(intent.record)), intent.image ?: "-",
        intent.credits ?: "-", "").joinToString("\n").toByteArray(Charsets.US_ASCII)

    private fun write1011(file: File, bytes: ByteArray) {
        require(bytes.size in 1..IMAGE_JOURNAL_BYTES1007)
        val fd = Os.open(file.path, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or
            OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, PRIVATE_MODE1011)
        try {
            FileOutputStream(fd).use { it.write(bytes); it.fd.sync() }
        } finally { if (fd.valid()) Os.close(fd) }
        require(reader.readFile1007(file).contentEquals(bytes))
    }

    private fun seal1011(file: File) {
        val bytes = reader.readFile1007(file)
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK or
            OsConstants.O_CLOEXEC, 0)
        try {
            require(Os.fstat(fd).st_size == bytes.size.toLong())
            Os.fsync(fd)
        } finally { Os.close(fd) }
        require(reader.readFile1007(file).contentEquals(bytes))
    }

    companion object {
        private const val READY_LINES1011 = 5
        private const val PRIVATE_MODE1011 = 0x180
    }
}
