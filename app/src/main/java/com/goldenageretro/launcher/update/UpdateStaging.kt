/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** One queue per private staging directory. Each operation owns its files until it returns. */
internal class UpdateStagingQueue {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    fun launch(work: () -> Unit) = scope.launch { work() }

    /** Opening a page or resetting a result can enqueue cleanup just before another file is selected. */
    fun clearIfIdle(idle: () -> Boolean, clear: () -> Unit) = launch { if (idle()) clear() }
}

internal enum class StagingFailure {
    /** The published size is over the cap, or the stream kept going past it. */
    TOO_LARGE,

    /** The stream ended before the published size. */
    INCOMPLETE,

    /** Reading the download failed part way. */
    INTERRUPTED,

    /** The file could not be written, for example because storage is full. */
    STORAGE,
}

internal sealed interface Staging {
    data class Staged(val file: File, val apk: StagedApk) : Staging
    data class Failed(val reason: StagingFailure) : Staging
}

/** Whether a download can be staged: a writer for it, or why not, decided before any byte is read. */
internal sealed interface Opened {
    class Writing(val writer: StagingWriter) : Opened
    data class Failed(val reason: StagingFailure) : Opened
}

/** Thrown by [StagingWriter.write] once the download must stop; [StagingWriter.failure] says why. */
internal class StagingStoppedException : IOException("Staging stopped")

/**
 * Bounded staging of one download (IMP-17.04, IMPLEMENTATION-BASELINE-495). Pure java.io: the bytes go to a partial
 * file in the app's own no-backup directory while their SHA-256 is computed, and every outcome but an exact-length
 * download deletes what was written. A staged file is only a candidate for [UpdateAdmission]; nothing here makes it
 * installable.
 */
internal object UpdateStaging {
    const val CANDIDATE = "candidate.apk"
    private const val PARTIAL = "candidate.apk.partial"

    /** Removes every file left in [directory] (an earlier session's download) and makes sure it exists. */
    fun clear(directory: File): Boolean {
        directory.listFiles()?.forEach { if (it.isFile) it.delete() }
        return directory.isDirectory || directory.mkdirs()
    }

    /**
     * A writer for a download of exactly [expected] bytes into a cleared [directory], [expected] being at most [cap],
     * or why there can be none. [progress] hears the running count. The caller closes the writer.
     */
    fun open(expected: Long, cap: Long, directory: File, progress: (Long) -> Unit = {}): Opened {
        if (expected !in 1..cap) return Opened.Failed(StagingFailure.TOO_LARGE)
        if (!clear(directory)) return Opened.Failed(StagingFailure.STORAGE)
        val partial = File(directory, PARTIAL)
        val output = try { FileOutputStream(partial) } catch (_: IOException) {
            partial.delete()
            return Opened.Failed(StagingFailure.STORAGE)
        }
        return Opened.Writing(StagingWriter(output, partial, File(directory, CANDIDATE), expected, progress))
    }
}

/**
 * One download being staged: bytes are pushed in as they arrive ([write]), [finish] keeps the file only when it is
 * exactly the expected size, and [close] deletes whatever was not kept. One download, one thread.
 */
internal class StagingWriter internal constructor(
    private val output: FileOutputStream,
    private val partial: File,
    private val candidate: File,
    private val expected: Long,
    private val progress: (Long) -> Unit,
) : Closeable {
    private val digest = MessageDigest.getInstance("SHA-256")
    private var kept = false
    private var open = true

    /** The bytes kept so far. */
    var received = 0L
        private set

    /** Why this download stopped, or null while it may go on. */
    var failure: StagingFailure? = null
        private set

    /**
     * Adds [count] bytes of [bytes]. A piece that would take the download past its expected size is refused unwritten,
     * as is anything after a failure: each throws [StagingStoppedException] with [failure] set.
     */
    fun write(bytes: ByteArray, count: Int) {
        if (failure != null) throw StagingStoppedException()
        if (received + count > expected) stop(StagingFailure.TOO_LARGE)
        try {
            output.write(bytes, 0, count)
        } catch (_: IOException) {
            stop(StagingFailure.STORAGE)
        }
        digest.update(bytes, 0, count)
        received += count
        progress(received)
    }

    /** The staged candidate when exactly the expected bytes arrived and are on storage, or why not. */
    fun finish(): Staging {
        failure?.let { return Staging.Failed(it) }
        if (received != expected) return failed(StagingFailure.INCOMPLETE)
        try {
            output.flush()
            output.fd.sync()
            open = false
            output.close()
        } catch (_: IOException) {
            return failed(StagingFailure.STORAGE)
        }
        if (!partial.renameTo(candidate)) return failed(StagingFailure.STORAGE)
        kept = true
        return Staging.Staged(candidate, StagedApk(received, UpdateAdmission.hex(digest.digest())))
    }

    /** Releases the file, deleting it unless [finish] kept it. */
    override fun close() {
        if (open) {
            open = false
            try { output.close() } catch (_: IOException) { }
        }
        if (!kept) {
            partial.delete()
            candidate.delete()
        }
    }

    private fun stop(reason: StagingFailure): Nothing {
        failure = reason
        throw StagingStoppedException()
    }

    private fun failed(reason: StagingFailure): Staging {
        failure = reason
        return Staging.Failed(reason)
    }
}
