/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs

import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.NostrEvent
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * The BBS's durable state (INV-275; BBS-SERVICE.md §3): the SYSOP's decisions survive a restart and a damaged write.
 *
 * Two slot files, written in turn. Each is one header line — `goldenage-bbs-state 1 <sequence> <sha256 of the body>` —
 * then the JSON body. [save] writes the next slot to a temporary file, flushes it to the disk, renames it over the
 * slot and then flushes the folder with [syncFolder] (the caller's: Android's own on a device), because a rename alone
 * can reach the disk before the data and leave an empty file. [load] takes the highest sequence whose checksum and JSON
 * are right, so a torn write loses at most the last change. If files exist and none is readable, they are moved aside
 * untouched and [Load.Unreadable] says so: the caller starts empty and tells the SYSOP, never a silent reset. Audio is
 * never in the state; [writeFile] keeps it beside the slots the same durable way.
 */
class BbsStateStore(
    private val dir: File,
    private val syncFolder: (File) -> Unit,
    /** Flushes a written file's data to the disk before it is renamed into place; tests record the order. */
    private val syncData: (FileOutputStream) -> Unit = { it.fd.sync() },
) {
    sealed class Load {
        class Loaded(val state: Map<String, Any?>, val sequence: Long) : Load()
        object Empty : Load()
        class Unreadable(val keptAside: List<File>) : Load()
    }

    private var sequence = 0L

    /**
     * Whether the last [save] was confirmed whole. After one that failed, the newest copy on the disk may be the one it
     * renamed into place without its folder flushed, so it is not evidence of what survives (finding 13-02).
     */
    var settled = true
        private set
    internal val recovery = BbsRecovery(dir, ::writeFile, syncFolder)
    internal val payloadRecovery = BbsPayloadRecovery(dir, recovery::nextStamp, ::writeFile, syncFolder)

    fun load(): Load {
        dir.mkdirs()
        if (!Files.isDirectory(dir.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw java.nio.file.NotDirectoryException(dir.path)
        }
        checkOwnedRoot()
        val slots = SLOTS.map { File(dir, it) }.filter { it.isFile }
        if (slots.isEmpty()) return Load.Empty
        val best = slots.mapNotNull { read(it) }.maxByOrNull { it.second }
        if (best != null) { sequence = best.second; return Load.Loaded(best.first, best.second) }
        return Load.Unreadable(keepAside())
    }

    private fun checkOwnedRoot() {
        // Windows junctions can still report directory metadata with NOFOLLOW_LINKS.
        // Resolve the parent independently: legitimate parent aliases do not authorize a linked BBS root.
        val path = dir.toPath().toAbsolutePath().normalize()
        val parent = path.parent ?: throw java.io.IOException("BBS storage has no owned parent")
        if (path.toRealPath() != parent.toRealPath().resolve(path.fileName)) {
            throw java.io.IOException("BBS storage root is linked")
        }
    }

    /**
     * Moves both slots aside untouched, for a state that could not be read or could not be understood, so later saves
     * can never overwrite it; the next save starts a fresh sequence.
     */
    fun keepAside(): List<File> {
        val stamp = recovery.nextStamp()
        val aside = SLOTS.map { File(dir, it) }.filter { it.isFile }
            .map { slot -> File(dir, "unreadable-$stamp-${slot.name}").also { Files.move(slot.toPath(), it.toPath()) } }
        sequence = 0
        syncFolder(dir)
        return aside
    }

    /**
     * The newest readable copy's state as the disk holds it now, or null when none is readable. It changes nothing: no
     * sequence, no copy moved aside. For a caller whose [save] failed and that must say what was kept (finding 13-02).
     */
    fun newest(): Map<String, Any?>? =
        SLOTS.map { File(dir, it) }.filter { it.isFile }.mapNotNull { read(it) }.maxByOrNull { it.second }?.first

    /** Writes [state] as the next sequence into the slot not holding the newest copy. */
    fun save(state: Map<String, Any?>) {
        val body = Json.write(state).toByteArray(Charsets.UTF_8)
        require(body.size <= MAX_BODY) { "BBS state too large" }
        val next = sequence + 1
        val header = "$MAGIC $VERSION $next ${NostrEvent.hex(sha256(body))}\n".toByteArray(Charsets.US_ASCII)
        settled = false
        writeFile(SLOTS[(next % 2).toInt()], header + body)
        sequence = next
        settled = true
    }

    /** One file beside the slots, written durably: data flushed, renamed into place, folder flushed. */
    fun writeFile(name: String, bytes: ByteArray) {
        require(name.matches(SAFE_NAME)) { "not a state file name" }
        dir.mkdirs()
        val temp = File(dir, "$name.tmp")
        FileOutputStream(temp).use { it.write(bytes); syncData(it) }
        Files.move(temp.toPath(), File(dir, name).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        syncFolder(dir)
    }

    fun readFile(name: String): ByteArray? {
        require(name.matches(SAFE_NAME)) { "not a state file name" }
        val file = File(dir, name)
        val attributes = try {
            Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java,
                java.nio.file.LinkOption.NOFOLLOW_LINKS)
        } catch (_: java.nio.file.NoSuchFileException) { return null }
        if (!attributes.isRegularFile) throw java.io.IOException("BBS payload is not a regular file")
        return file.readBytes()
    }

    internal fun payloadFile(name: String): File {
        require(name.matches(SAFE_NAME)) { "not a state file name" }
        return File(dir, name)
    }

    fun deleteFile(name: String) {
        require(name.matches(SAFE_NAME)) { "not a state file name" }
        if (File(dir, name).delete()) syncFolder(dir)
    }

    /** A slot's state and sequence, or null if anything about it is wrong. */
    private fun read(slot: File): Pair<Map<String, Any?>, Long>? = try {
        val bytes = slot.readBytes()
        val newline = bytes.indexOf('\n'.code.toByte())
        if (newline < 0 || newline > 200) null else {
            val parts = String(bytes, 0, newline, Charsets.US_ASCII).split(' ')
            val body = bytes.copyOfRange(newline + 1, bytes.size)
            if (parts.size != 4 || parts[0] != MAGIC || parts[1] != VERSION.toString() || body.size > MAX_BODY) null
            else {
                val seq = parts[2].toLongOrNull()
                val rawState = Json.parse(String(body, Charsets.UTF_8)) as? Map<*, *>
                val state = rawState?.entries?.mapNotNull { (k, v) -> (k as? String)?.let { it to v } }?.toMap()
                    ?.takeIf { it.size == rawState.size }
                if (seq == null || seq < 1 || !MessageDigest.isEqual(NostrEvent.hex(sha256(body)).toByteArray(), parts[3].toByteArray()) ||
                    state == null) null else state to seq
            }
        }
    } catch (_: Exception) {
        null
    }

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

    companion object {
        const val MAGIC = "goldenage-bbs-state"
        const val VERSION = 1
        val SLOTS = listOf("state-a", "state-b")
        const val MAX_BODY = 1 shl 20
        private val SAFE_NAME = Regex("[a-z0-9][a-z0-9.-]{0,95}")
    }
}
