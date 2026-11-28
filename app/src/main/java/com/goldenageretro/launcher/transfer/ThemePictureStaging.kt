/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.goldenageretro.launcher.appearance.AppearancePictures
import com.goldenageretro.launcher.appearance.ThemePictureTargets
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import org.json.JSONObject

/** A bounded data-only upload plan, with no user-controlled filesystem destination or file type authority. */
internal data class ThemePicturePlan(val id: String, val revision: Long, val key: String,
    val size: Long, val sha256: String) {
    fun json(): JSONObject = JSONObject().put("id", id).put("revision", revision).put("key", key)
        .put("size", size).put("sha256", sha256)

    companion object {
        fun read(json: JSONObject?): ThemePicturePlan? {
            val id = json?.opt("id") as? String
            val key = json?.opt("key") as? String
            val sha = json?.opt("sha256") as? String
            val revision = integer(json?.opt("revision"))?.takeIf { it >= 0 }
            val size = integer(json?.opt("size"))?.takeIf { it in 1..AppearancePictures.MAX_FILE }
            val shape = json?.keys()?.asSequence()?.toSet() == setOf("id", "revision", "key", "size", "sha256")
            val identity = id?.let(ThemePictureTargets.identity::matches) == true && key in ThemePictureTargets.keys
            val bounds = size != null && revision != null && sha?.let(ThemePictureTargets.hash::matches) == true
            return if (shape && identity && bounds) ThemePicturePlan(checkNotNull(id), checkNotNull(revision),
                checkNotNull(key), checkNotNull(size), checkNotNull(sha)) else null
        }

        private fun integer(value: Any?): Long? = (value as? Number)
            ?.takeIf { it is Int || it is Long }?.toLong()
    }
}

internal data class ThemeStageResult(val status: String, val offset: Long = 0)

/** One reserved temporary spool. Only ThemeColorSession owns peer authority and Appearance owns theme publication. */
internal class ThemePictureStaging(
    private val directory: File, private val io: ThemePictureStageIo = SystemPictureStageIo
) {
    private val spool = File(directory, "picture.part")
    private var descriptor: FileDescriptor? = null
    private var plan: ThemePicturePlan? = null
    private var offset = 0L
    private var last: PictureChunk? = null
    private var lease: String? = null

    @Synchronized fun begin(requested: ThemePicturePlan): ThemeStageResult {
        if (ThemePicturePlan.read(requested.json()) != requested) return ThemeStageResult("refused")
        val current = plan
        return if (current != null) ThemeStageResult(if (current == requested) "ready" else "conflict", offset)
        else open(requested)
    }

    private fun open(requested: ThemePicturePlan): ThemeStageResult = try {
        check(directory.isDirectory || directory.mkdirs())
        check(OsConstants.S_ISDIR(Os.lstat(directory.path).st_mode))
        val key = directory.canonicalPath
        check(PictureStageLeases.claim(key))
        lease = key
        if (spool.exists() || java.nio.file.Files.isSymbolicLink(spool.toPath())) {
            check(OsConstants.S_ISREG(Os.lstat(spool.path).st_mode) && spool.delete())
        }
        // Conservative snapshot, not a reservation: descriptor write failures still retire this temporary spool.
        check(android.os.StatFs(directory.path).availableBytes >= requested.size)
        descriptor = Os.open(spool.path, OsConstants.O_RDWR or OsConstants.O_CREAT or
            OsConstants.O_EXCL or OsConstants.O_NOFOLLOW, PRIVATE_FILE_MODE)
        plan = requested; offset = 0; last = null
        ThemeStageResult("ready")
    } catch (_: IOException) { release(); ThemeStageResult("notStaged") }
      catch (_: ErrnoException) { release(); ThemeStageResult("notStaged") }
      catch (_: IllegalArgumentException) { release(); ThemeStageResult("notStaged") }
      catch (_: IllegalStateException) { release(); ThemeStageResult("notStaged") }

    /** A retried last chunk is read-only. Any checksum/offset/length mismatch is refused before positioned writing. */
    @Synchronized fun append(id: String, at: Long, sha256: String, bytes: ByteArray): ThemeStageResult {
        val current = plan?.takeIf { it.id == id }
        if (current == null || bytes.isEmpty() || bytes.size > MAX_CHUNK) return ThemeStageResult("refused", offset)
        val digest = AppearancePictures.sha256(bytes)
        val chunk = PictureChunk(at, bytes.size, digest)
        return when {
            digest != sha256 -> ThemeStageResult("refused", offset)
            last == chunk -> ThemeStageResult("ready", offset)
            at != offset || bytes.size > current.size - offset -> ThemeStageResult("conflict", offset)
            else -> write(chunk, bytes)
        }
    }

    private fun write(chunk: PictureChunk, bytes: ByteArray): ThemeStageResult = try {
        val target = checkNotNull(descriptor)
        var written = 0
        while (written < bytes.size) {
            val count = io.write(target, bytes, written, bytes.size - written, offset + written)
            if (count <= 0) throw IOException("Incomplete picture chunk")
            written += count
        }
        offset += bytes.size; last = chunk
        ThemeStageResult("ready", offset)
    } catch (_: IOException) { release(); ThemeStageResult("notStaged") }
      catch (_: ErrnoException) { release(); ThemeStageResult("notStaged") }

    /** No partial, replaced or changed spool can become an importer input. Staging itself is not a durable save. */
    @Synchronized fun bytes(id: String): ByteArray? {
        val current = plan?.takeIf { it.id == id && offset == it.size } ?: return null
        return try {
            val source = checkNotNull(descriptor)
            val stat = Os.fstat(source)
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size != current.size) null
            else readStagedPicture(source, current.size.toInt(), io).takeIf {
                AppearancePictures.sha256(it) == current.sha256
            }
        } catch (_: IOException) { null } catch (_: ErrnoException) { null }
    }

    @Synchronized fun cancel(id: String): Boolean = when {
        plan?.id == id -> release()
        plan == null -> descriptor == null && lease == null && !spool.exists()
        else -> false
    }

    @Synchronized fun close() { release() }

    private fun release(): Boolean {
        descriptor?.let { runCatching { Os.close(it) } }; descriptor = null
        val owned = lease
        val removed = owned == null || !spool.exists() ||
            runCatching { OsConstants.S_ISREG(Os.lstat(spool.path).st_mode) && spool.delete() }.getOrDefault(false)
        lease = null; plan = null; offset = 0; last = null
        owned?.let(PictureStageLeases::release)
        return removed
    }

    companion object {
        const val MAX_CHUNK = 256 * 1024
        private const val PRIVATE_FILE_MODE = 384 // 0600; no world/group access.
    }
}

private data class PictureChunk(val offset: Long, val size: Int, val sha256: String)

private fun readStagedPicture(source: FileDescriptor, size: Int, io: ThemePictureStageIo): ByteArray {
    val bytes = ByteArray(size)
    var read = 0
    while (read < bytes.size) {
        val count = io.read(source, bytes, read, bytes.size - read, read.toLong())
        if (count <= 0) throw IOException("Incomplete staged picture")
        read += count
    }
    return bytes
}

/** Positioned IO seam for real-descriptor short-read/write and failure proofs; it cannot choose a destination. */
internal interface ThemePictureStageIo {
    fun write(fd: FileDescriptor, bytes: ByteArray, start: Int, count: Int, offset: Long): Int
    fun read(fd: FileDescriptor, bytes: ByteArray, start: Int, count: Int, offset: Long): Int
}

private object SystemPictureStageIo : ThemePictureStageIo {
    override fun write(fd: FileDescriptor, bytes: ByteArray, start: Int, count: Int, offset: Long): Int =
        Os.pwrite(fd, bytes, start, count, offset)
    override fun read(fd: FileDescriptor, bytes: ByteArray, start: Int, count: Int, offset: Long): Int =
        Os.pread(fd, bytes, start, count, offset)
}

/** Single-process editor/cache namespace ownership, matching the existing Appearance/ComputerThemeEditor owners. */
private object PictureStageLeases {
    private val directories = mutableSetOf<String>()
    @Synchronized fun claim(path: String): Boolean = directories.add(path)
    @Synchronized fun release(path: String) { directories.remove(path) }
}
