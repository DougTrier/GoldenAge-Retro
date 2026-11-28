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

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.DirectoryIteratorException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.BasicFileAttributes

/**
 * Immutable payload incident/repair evidence (INV-01/09/275/369; baseline109).
 * A repair never acknowledges damage. The shared recovery receipt owns dismissal.
 * The BBS's one state/actor owns mutations; scans retain no filename or payload list.
 */
internal class BbsPayloadRecovery(
    private val dir: File,
    private val nextStamp: () -> Long,
    private val write: (String, ByteArray) -> Unit,
    private val syncFolder: (File) -> Unit,
) {
    data class Entry(val stamp: Long, val kind: String, val key: String, val damaged: Boolean)

    fun damaged(kind: String, key: String, source: File?) {
        validate(kind, key)
        val regular = source?.let(::regularSource) == true
        if (!regular && latest(kind, key)?.damaged == true) return
        val target = File(dir, "lost-${nextStamp()}-$kind-$key")
        if (regular) {
            // Unique monotonic name, same owned directory; never replace or follow another payload.
            Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE)
            syncFolder(dir)
        } else {
            write(target.name, byteArrayOf())
        }
    }

    fun verified(kind: String, key: String) {
        validate(kind, key)
        if (latest(kind, key)?.damaged != true) return
        write("seen-${nextStamp()}-$kind-$key", byteArrayOf())
    }

    private fun latest(kind: String, key: String): Entry? {
        var latest: Entry? = null
        try {
            Files.newDirectoryStream(dir.toPath()).use { entries ->
                for (path in entries) {
                    val item = entry(path) ?: continue
                    if (item.kind == kind && item.key == key && item.stamp > (latest?.stamp ?: -1)) latest = item
                }
            }
        } catch (e: DirectoryIteratorException) { throw e.cause ?: IOException("BBS payload enumeration failed", e) }
        return latest
    }

    private fun regularSource(file: File): Boolean = try {
        if (file.toPath().toAbsolutePath().normalize().parent != dir.toPath().toAbsolutePath().normalize()) {
            throw IOException("BBS payload is outside its owned directory")
        }
        val attributes = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!attributes.isRegularFile) throw IOException("BBS payload is not a regular file")
        true
    } catch (_: NoSuchFileException) { false }

    private fun validate(kind: String, key: String) {
        require(validKey(kind, key))
    }

    companion object {
        private val AUDIO_KEY = Regex("[0-9a-f]{64}")
        private val BOARD_KEY = Regex("[0-9a-f]{16}")
        private val NAME = Regex("(lost|seen)-([0-9]{1,19})-(a|b)-([0-9a-f]{16}|[0-9a-f]{64})")

        private fun validKey(kind: String, key: String): Boolean = when (kind) {
            "a" -> key.matches(AUDIO_KEY)
            "b" -> key.matches(BOARD_KEY)
            else -> false
        }

        /** Strict names and no-follow metadata; preserved payload bytes never participate in authority. */
        fun entry(path: Path): Entry? {
            val match = NAME.matchEntire(path.fileName.toString()) ?: return null
            val stamp = match.groupValues[2].toLongOrNull()
            val kind = match.groupValues[3]
            val key = match.groupValues[4]
            return if (stamp != null && validKey(kind, key) &&
                Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).isRegularFile
            ) Entry(stamp, kind, key, match.groupValues[1] == "lost") else null
        }
    }
}
