/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import android.system.Os
import android.system.OsConstants
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One independent, atomically published whole-database copy, refreshed only by the verified-start hook (750). */
internal object KnownGoodCopy {
    const val MIN_REFRESH_MILLIS = 24L * 60 * 60 * 1000
    enum class Step { Checking, BeforePublication, AfterPublication }
    /** Deterministic tests only; production has no observer or background task. */
    @Volatile var probe: ((Step) -> Unit)? = null

    fun file(context: Context, name: String, markers: File): File =
        File(File(markers, "known-good-copy-${DatabaseGenerations.directory(context, name).name}"), "database.db")

    /**
     * Whether the published copy is still within its day, checked outside store admission: it is a closed file
     * independent of the live database (INV-910; the Thor's 3.5 GB copy held every edit and Library read for 30 to
     * 110 s while it was checked). A copy within its day that fails its check throws, as before; false means a refresh
     * is due. Backwards wall time cannot cause repeated refreshes or consume the retained copy.
     */
    fun current(context: Context, name: String, markers: File): Boolean {
        val published = file(context, name, markers)
        if (!DatabaseGenerations.exists(published)) return false
        regularSingleLink(published)
        val modified = published.lastModified()
        val now = System.currentTimeMillis()
        check(modified > 0 && now > 0)
        if (now >= modified && now - modified >= MIN_REFRESH_MILLIS) return false
        probe?.invoke(Step.Checking)
        DatabaseGenerations.validateSqlite(published)
        check(DatabaseGenerations.version(published) in 1..DatabaseGenerations.VERSION)
        return true
    }

    /**
     * Copies the live database into the staging file. Called under the store's replacement lease and writer admission,
     * the one step that reads the live database; never reads the live file as raw bytes.
     */
    suspend fun stage(context: Context, name: String, markers: File): File {
        currentCoroutineContext().ensureActive()
        val source = DatabaseGenerations.activeFile(context, name)
        val published = file(context, name, markers)
        DatabaseGenerations.makeDirectory(markers)
        val directory = requireNotNull(published.parentFile)
        DatabaseGenerations.makeDirectory(directory)
        val staged = File(directory, "database.tmp")
        // All stage connections have closed before this path is reused. Never follow links or delete recursively.
        for (suffix in listOf("-wal", "-shm", "-journal", "")) {
            val leftover = File(staged.path + suffix)
            if (DatabaseGenerations.exists(leftover)) {
                regularSingleLink(leftover)
                Os.remove(leftover.path)
            }
        }
        DatabaseGenerations.syncDirectory(directory)
        DatabaseGenerations.reserve(directory, source)
        currentCoroutineContext().ensureActive()
        DatabaseGenerations.vacuum(source, staged)
        return staged
    }

    /**
     * Checks the closed staged copy and publishes it atomically, outside store admission (INV-910): nothing here
     * reads the live database. A failed check or rename leaves the earlier published copy as it was.
     */
    suspend fun publish(context: Context, name: String, markers: File, staged: File): Boolean {
        val published = file(context, name, markers)
        val directory = requireNotNull(published.parentFile)
        check(staged.parentFile == directory)
        probe?.invoke(Step.Checking)
        DatabaseGenerations.validateStage(context, staged)
        regularSingleLink(staged)
        check(staged.setLastModified(System.currentTimeMillis()))
        DatabaseGenerations.synchronizeFile(staged)
        currentCoroutineContext().ensureActive()
        probe?.invoke(Step.BeforePublication)
        Os.rename(staged.path, published.path)
        DatabaseGenerations.syncDirectory(directory)
        probe?.invoke(Step.AfterPublication)
        return true
    }

    /** The fixed, closed copy is independent of the live database and is never consumed by restoration. */
    fun readable(context: Context, name: String, markers: File): File {
        val copy = file(context, name, markers)
        regularSingleLink(copy)
        DatabaseGenerations.validateSqlite(copy)
        check(DatabaseGenerations.version(copy) in 1..DatabaseGenerations.VERSION)
        return copy
    }

    private fun regularSingleLink(file: File) {
        val stat = Os.lstat(file.path)
        check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink == 1L)
        check(OsConstants.S_ISDIR(Os.lstat(requireNotNull(file.parentFile).path).st_mode))
    }
}
