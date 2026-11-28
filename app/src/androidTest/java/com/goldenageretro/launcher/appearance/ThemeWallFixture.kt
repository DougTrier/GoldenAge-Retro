/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.provider.DocumentsContract
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import com.goldenageretro.launcher.CompanionWall
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.GameEdits
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryFolderSelectionResult
import com.goldenageretro.persistence.LibraryScanController
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.persistence.ProviderStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Two newly generated, nonlaunchable files, public scan/read APIs and real private cover PNGs; no personal library. */
internal class ThemeWallFixture(private val activity: Activity) : AutoCloseable {
    private val root = File(activity.cacheDir, "theme-wall-owner-" + UUID.randomUUID())
    private val files = File(File(activity.filesDir, "games"), "theme-wall-generated-" + UUID.randomUUID())
    private val data = object : ContextWrapper(activity) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = File(root, "files").apply { mkdirs() }
        override fun getNoBackupFilesDir(): File = File(root, "no-backup").apply { mkdirs() }
        override fun getDatabasePath(name: String): File {
            val candidate = if (File(name).isAbsolute) File(name) else File(root, name)
            require(candidate.canonicalFile.toPath().startsWith(root.canonicalFile.toPath()))
            return candidate
        }
    }
    // Keep Activity unwrapping/resources native, while every application-owned data reader uses this UUID store.
    val context: Context get() = data
    private val artField = GameArt::class.java.getDeclaredField("one").apply { isAccessible = true }
    private val priorArt = artField.get(null)
    private var boundArt: GameArt? = null
    lateinit var games: List<String>
        private set

    init {
        check(activity.packageName == "com.goldenageretro.launcher.themeproof")
        check(root.mkdir() && files.mkdirs())
        try { prepare() } catch (failure: Throwable) { close(); throw failure }
    }

    private fun prepare() = runBlocking {
        repeat(2) { index ->
            val child = File(files, "slot$index").apply { check(mkdir()) }
            File(child, "SyntheticWall.bin").writeBytes(ByteArray(64) { (index + it).toByte() })
        }
        val uri = DocumentsContract.buildTreeDocumentUri(activity.packageName + ".ownedfolders",
            "internal:" + files.name)
        val admitted = LibraryFolderSelection.open(data).accept(Intent().setData(uri).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
        assertTrue("Synthetic owned folder admission: $admitted", admitted is LibraryFolderSelectionResult.Ready)
        assertTrue(LibraryScanController.open(data).scanGames(fresh = true) is LibraryScanStatus.Published)
        val service = NeedsReviewService.open(data)
        val review = service.load() as NeedsReviewService.Load.Ready
        val unresolved = review.snapshot.unresolved.flatMap { it.files }
        assertEquals(2, unresolved.size)
        for (file in unresolved) {
            assertTrue(service.chooseFile(file, "mega-drive") is NeedsReviewService.Result.Recorded)
        }
        assertTrue(LibraryScanController.open(data).scanGames(fresh = true) is LibraryScanStatus.Published)
        games = LibraryShelf.every(data, LibraryBrowseScope.SOURCE_ALL, null).map { it.gameId.toString() }.sorted()
        assertEquals(2, games.size)
        for (game in games) assertTrue(GameLaunches.open(data).source(game) is LaunchSource.Ready)
        assertEquals(games.toSet(), CompanionWall.read(data).toSet())
        for ((index, game) in games.withIndex()) {
            assertEquals(null, GameEdits(data).storeCover(game, png(if (index == 0) GREEN else PINK)))
        }
        boundArt = GameArt(data).also { artField.set(null, it) }
    }

    private fun png(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(120, 180, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    /** Public removal/reselection changes only the private owner's root; all generated source bytes remain intact. */
    fun withdrawSource() = runBlocking {
        val folders = LibraryFolderSelection.open(data)
        assertTrue(folders.remove(folders.folders().single().id))
        for (game in games) assertTrue(GameLaunches.open(data).source(game) !is LaunchSource.Ready)
    }

    fun reconnectSource() = runBlocking {
        val uri = DocumentsContract.buildTreeDocumentUri(activity.packageName + ".ownedfolders",
            "internal:" + files.name)
        val admitted = LibraryFolderSelection.open(data).accept(Intent().setData(uri).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
        assertTrue("Synthetic folder reconnection: $admitted", admitted is LibraryFolderSelectionResult.Ready)
        for (game in games) assertTrue(GameLaunches.open(data).source(game) is LaunchSource.Ready)
    }

    /** Remove only this synthetic owner's grants; native cover rendering still has the two real hand edits. */
    fun removeSourceGrants() = runBlocking {
        val namespace = data.noBackupFilesDir.listFiles().orEmpty().single { it.name.startsWith("database-") }
        val generation = namespace.listFiles().orEmpty().single { it.isDirectory && it.name.startsWith("g-") }
        val database = File(generation, "database.db").canonicalFile
        check(database.toPath().startsWith(root.canonicalFile.toPath()))
        BundledSQLiteDriver().open(database.path, SQLITE_OPEN_READWRITE or SQLITE_OPEN_NOFOLLOW).use { db ->
            db.prepare("UPDATE library_root SET grantUri=NULL").use { it.step() }
        }
        for (game in games) assertEquals(LaunchSource.FolderUnavailable, GameLaunches.open(data).source(game))
        assertEquals(games.toSet(), CompanionWall.read(data).toSet())
        for (game in games) assertTrue(GameArt.shared(data).cardOrEmpty(game, 180).picture != null)
    }

    override fun close() {
        if (boundArt != null) {
            check(artField.get(null) === boundArt)
            artField.set(null, priorArt)
            boundArt = null
        }
        runBlocking { ProviderStore.open(data, "goldenage-retro.db").close() }
        check(root.canonicalFile.toPath().startsWith(activity.cacheDir.canonicalFile.toPath()))
        check(files.canonicalFile.toPath().startsWith(File(activity.filesDir, "games").canonicalFile.toPath()))
        if (root.exists()) check(root.deleteRecursively())
        if (files.exists()) check(files.deleteRecursively())
    }

    companion object {
        const val GREEN = 0xff13ef81.toInt()
        const val PINK = 0xffef3388.toInt()
    }
}
