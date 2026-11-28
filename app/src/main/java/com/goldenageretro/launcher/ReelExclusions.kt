/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import com.goldenageretro.launcher.launch.PlatformLaunchProblem
import com.goldenageretro.persistence.KeptAtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/** Device-local Play outcomes. User-controlled reel switches live in ReelSystemsEditor. */
internal class ReelExclusions(destination: File) {
    constructor(context: Context) : this(File(context.applicationContext.noBackupFilesDir, "random-platform-exclusions"))

    private val file = KeptAtomicFile(destination)

    fun read(): Map<String, PlatformLaunchProblem>? = synchronized(lock) { readLocked() }

    fun change(system: String, problem: PlatformLaunchProblem?): Map<String, PlatformLaunchProblem>? = synchronized(lock) {
        if (!validKey.matches(system)) return@synchronized null
        val current = readLocked() ?: return@synchronized null
        val next = if (problem == null) current - system else current + (system to problem)
        if (next == current) return@synchronized current
        val payload = next.toSortedMap().entries.joinToString("\n") { (id, reason) -> "$id\t${reason.name}" }
            .toByteArray(Charsets.UTF_8)
        if (payload.size > MAX_BYTES) return@synchronized null
        try {
            val stream = file.startWrite()
            try {
                stream.write(payload)
                file.finishWrite(stream)
            } catch (failure: IOException) {
                file.failWrite(stream)
                throw failure
            }
            readLocked()?.takeIf { it == next }
        } catch (_: IOException) { null }
    }

    private fun readLocked(): Map<String, PlatformLaunchProblem>? = try {
        file.openRead().use { input ->
            if (input.channel.size() > MAX_BYTES) null else decode(input.readBytes().toString(Charsets.UTF_8))
        }
    } catch (_: FileNotFoundException) {
        val base = file.baseFile
        if (!base.exists() && !base.resolveSibling(base.name + ".bak").exists()) emptyMap() else null
    } catch (_: IOException) { null }

    companion object {
        private val lock = Any()
        private const val MAX_BYTES = 16L * 1024
        private val validKey = Regex("[a-z0-9][a-z0-9-]{0,63}")

        internal fun decode(data: String): Map<String, PlatformLaunchProblem>? {
            if (data.isEmpty()) return emptyMap()
            val items = LinkedHashMap<String, PlatformLaunchProblem>()
            for (line in data.split('\n')) {
                val fields = line.split('\t', limit = 2)
                val id = fields.first()
                val problem = PlatformLaunchProblem.entries.firstOrNull { it.name == fields.getOrNull(1) }
                if (!validKey.matches(id) || problem == null || items.put(id, problem) != null) return null
            }
            return items
        }
    }
}
