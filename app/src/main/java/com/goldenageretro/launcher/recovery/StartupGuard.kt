/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import android.util.AtomicFile
import com.goldenageretro.hardware.StartupLadder
import com.goldenageretro.hardware.StartupLevel
import com.goldenageretro.persistence.KeptAtomicFile
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/**
 * Counts consecutive failed starts in a small file outside the database (IMPLEMENTATION-BASELINE-54, INV-23), so a broken
 * database cannot disable the count. [begin] runs once per app process before anything risky and adds one; [succeeded]
 * resets it after a verified start. Anything that goes wrong reading or writing the count means the minimal screen.
 */
internal class StartupGuard(private val directory: File) {
    private val file get() = File(directory, FILE)

    /** The level for this start, after counting it as a failure until [succeeded] says otherwise. */
    @Synchronized
    fun begin(): StartupLevel = try {
        val failed = read()
        if (failed == null) StartupLevel.Minimal
        else {
            val level = StartupLadder.levelFor(failed)
            // Counted before anything risky runs; a count that cannot be kept is itself a reason for the minimal screen.
            val next = if (failed == Int.MAX_VALUE) failed else failed + 1
            if (write(next)) level else StartupLevel.Minimal
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        StartupLevel.Minimal
    }

    /**
     * Try again, from the minimal screen: one more attempt, set so that a further failure returns straight to the minimal
     * screen rather than after five more.
     */
    @Synchronized
    fun oneMoreTry(): Boolean = writeSafely(StartupLadder.MINIMAL_AT - 1)

    /** A verified start (the first frame drawn and the store read): the run of failed starts is over. */
    @Synchronized
    fun succeeded(): Boolean = writeSafely(0)

    /** The consecutive failed starts so far, 0 when nothing was ever counted, or null when the count cannot be read. */
    @Synchronized
    fun read(): Int? {
        val counted = file
        if (!counted.exists() && !File(directory, "$FILE.bak").exists()) return 0
        if (counted.exists() && !counted.isFile) return null
        return KeptAtomicFile(counted).openRead().use { input ->
            val bytes = ByteArray(65)
            var size = 0
            while (size < bytes.size) {
                val amount = input.read(bytes, size, bytes.size - size)
                if (amount < 0) break
                size += amount
            }
            if (size == bytes.size) null
            else String(bytes, 0, size, Charsets.UTF_8).trim().toIntOrNull()?.takeIf { it >= 0 }
        }
    }

    private fun writeSafely(value: Int): Boolean = try {
        write(value)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private fun write(value: Int): Boolean {
        if (!directory.isDirectory && !directory.mkdirs()) return false
        val atomic = KeptAtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(value.toString().toByteArray(Charsets.UTF_8))
            stream.fd.sync()
            atomic.finishWrite(stream)
        } catch (error: Exception) {
            atomic.failWrite(stream)
            throw error
        }
        // AtomicFile logs some publication failures; acknowledgment requires the actual retained value.
        return read() == value
    }

    internal companion object {
        const val FILE = "startup-failures"
    }
}

/** Once per app process: the first activity of a process counts a start; later activities in it do not. */
internal object StartupOnce {
    @Volatile var level: StartupLevel? = null
    /** Level 3's rollback runs once per process, before the rest of the app opens the store. */
    @Volatile var restored: Boolean = false
}
