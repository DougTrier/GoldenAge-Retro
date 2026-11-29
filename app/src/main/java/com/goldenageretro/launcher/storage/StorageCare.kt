/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import android.content.Context
import android.os.StatFs
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.backup.BackupFileWrites
import com.goldenageretro.launcher.scrape.ArtSource
import com.goldenageretro.launcher.scrape.ArtSources
import com.goldenageretro.launcher.scrape.MediaExtras
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.theme.Theme
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What Remove downloaded art took away: files and bytes, and whether everything asked for went. */
internal data class ArtRemoved(val files: Int, val bytes: Long, val complete: Boolean) {
    /** What the platform menu says (INV-648): a partial removal first, then nothing to remove, then the size removed. */
    enum class Said { PARTLY, NOTHING, REMOVED }

    val said: Said get() = when {
        !complete -> Said.PARTLY
        files == 0 -> Said.NOTHING
        else -> Said.REMOVED
    }
}

/** What Goldenage keeps on this device, by what clearing it would cost the person. */
internal data class StorageUse(val art: Long, val extras: Long, val fingerprints: Long, val temporary: Long,
    val databases: Long, val free: Long, val total: Long, val downloaded: DownloadedArtUse = DownloadedArtUse())

internal data class DownloadedArtUse(val box: Long = 0, val images: Long = 0, val details: Long = 0,
    val extras: Long = 0) {
    val art: Long get() = box + images + details
}

/**
 * Storage care (IMP-14.01, IMP-14.02): what the app's own data uses and the safe ways to reclaim it. Only Goldenage's
 * own reclaimable copies are ever removed: temporary files, the fingerprint cache (re-read from the file when needed)
 * and downloaded videos and manuals (downloadable again). Never the person's games, saves, own art, preferences,
 * Favorites, history or library, and never a path outside the app's own folders.
 */
internal object StorageCare {
    /** How many game folders [kindAverages] reads at most, so opening the chooser stays quick on a large library. */
    const val SAMPLE = 500

    /** The temporary folder's limit; older files go first when it is passed (proposed, RESOURCE-EFFICIENCY.md). */
    const val TEMPORARY_LIMIT = 64L * 1024 * 1024

    /** Below this much free space, optional downloads wait rather than fill the device (low-space recovery). */
    const val LOW_SPACE = 256L * 1024 * 1024

    /** A leftover from an interrupted replace-whole write older than this is removed at start. */
    private const val LEFTOVER_AGE_MS = 24L * 60 * 60 * 1000

    fun measure(context: Context): StorageUse {
        val files = context.filesDir
        val scraped = File(files, "scraped")
        val downloaded = downloadedArt(scraped)
        val stat = try { StatFs(files.path) } catch (_: IllegalArgumentException) { null }
        // The library store keeps its generations and assets in no_backup (database-*, assets-*), beside Room's own folder;
        // measuring Room's folder alone said 0 B on the Odin with a 950 MB library (October 14).
        val store = context.noBackupFilesDir.listFiles()
            ?.filter { it.isDirectory && (it.name.startsWith("database-") || it.name.startsWith("assets-")) }
            ?.sumOf { size(it) } ?: 0L
        return StorageUse(downloaded.art, downloaded.extras, size(File(files, "fingerprints")), size(context.cacheDir),
            store + size(context.getDatabasePath("x").parentFile), stat?.availableBytes ?: 0L, stat?.totalBytes ?: 0L,
            downloaded)
    }

    /** All regular files once, including retained provider copies. Links never contribute target bytes. */
    fun downloadedArt(scraped: File): DownloadedArtUse {
        val roles = MediaKind.entries.associateBy { it.name.lowercase(java.util.Locale.ROOT) }
        val sources = ArtSource.entries.map { it.key }.toSet()
        var box = 0L
        var images = 0L
        var details = 0L
        var extras = 0L
        for (file in regularFiles(scraped)) {
            val name = file.name
            val stem = name.substringBefore('.')
            val provider = name.substringAfter('.', "")
            val role = roles[stem].takeIf {
                file.parentFile?.parentFile == scraped && (provider.isEmpty() || provider in sources)
            }
            val bytes = file.length()
            when (role) {
                MediaKind.BOX, MediaKind.BOX3D -> box += bytes
                MediaKind.VIDEO, MediaKind.MANUAL -> extras += bytes
                null -> details += bytes
                else -> images += bytes
            }
        }
        return DownloadedArtUse(box, images, details, extras)
    }

    /** Whether [bytes] more can be downloaded without bringing the device below [LOW_SPACE]. */
    fun roomFor(context: Context, bytes: Long): Boolean = try {
        StatFs(context.filesDir.path).availableBytes - bytes >= LOW_SPACE
    } catch (_: IllegalArgumentException) { false }

    /**
     * What a scraped game takes here, measured: the scraped folder's size over its games, or null before any game has art.
     * A bulk run's room is estimated from it, never from an assumed size (baseline 611).
     */
    fun scrapedAverage(context: Context): Long? = scrapedAverage(File(context.filesDir, "scraped"))

    /** Only games with downloaded media contribute to the estimate (INV-647). Metadata-only folders stay intact. */
    fun scrapedAverage(scraped: File): Long? {
        var games = 0
        var bytes = 0L
        for (folder in directories(scraped)) {
            val hasMedia = MediaKind.entries.any { kind ->
                val file = File(folder, kind.name.lowercase())
                plainFile(file) && file.length() > 0
            }
            if (!hasMedia) continue
            games++
            bytes += size(folder)
        }
        return if (games == 0) null else bytes / games
    }

    /** The free space where Goldenage keeps its media, or null when it cannot be read. */
    fun free(context: Context): Long? = try { StatFs(context.filesDir.path).availableBytes } catch (_: IllegalArgumentException) { null }

    /** Temporary folders another part of the app re-creates while it runs; clearing them mid-use would break it. */
    private val IN_USE = setOf("genre-string-package")

    fun clearTemporary(context: Context): Boolean {
        val root = context.cacheDir
        return if (!plainDirectory(root)) !Files.exists(root.toPath(), NOFOLLOW_LINKS)
        else root.listFiles()?.filter { it.name !in IN_USE }
            ?.fold(true) { ok, entry -> removeTree(entry) && ok } ?: false
    }

    fun clearFingerprints(context: Context): Boolean = File(context.filesDir, "fingerprints").let { !it.exists() || it.delete() }

    /** Downloaded videos and manuals only; artwork, details and anything the person added stay. */
    fun clearExtras(context: Context): Boolean {
        try {
            val root = File(context.filesDir, "scraped")
            return if (!plainDirectory(root)) !Files.exists(root.toPath(), NOFOLLOW_LINKS)
            else root.listFiles()?.fold(true) { ok, folder -> removeGameExtras(folder) && ok } ?: false
        } finally {
            MediaExtras.forget()
        }
    }

    /**
     * Each media kind's average file size over the first [SAMPLE] game folders under [scraped] that hold it (baseline
     * 1056, INV-650): the chooser for many games shows it beside each kind, so a person sees what videos and manuals cost
     * before choosing them. A kind never downloaded here has no figure.
     */
    fun kindAverages(scraped: File): Map<MediaKind, Long> {
        val totals = HashMap<MediaKind, Pair<Long, Int>>()
        directories(scraped).take(SAMPLE).forEach { folder ->
            for (kind in MediaKind.entries) {
                val file = File(folder, kind.name.lowercase())
                if (plainFile(file)) totals[kind] = (totals[kind] ?: (0L to 0)).let { (sum, n) -> sum + file.length() to n + 1 }
            }
        }
        return totals.mapValues { (_, value) -> value.first / value.second }
    }

    /** The bytes in [file] or under it: regular files only, never through a link (the art limit, baseline 1055). */
    fun bytes(file: File): Long = size(file)

    /**
     * Remove downloaded art (IMP-32.01, baseline 1055, INV-644) for exactly the game folders named in [folders] under
     * [root], one platform's games: the pictures, videos and manuals Goldenage downloaded, nothing else. Each folder is
     * found by its exact name, never by a prefix or pattern (ES-DE's orphaned-data cleanup once removed too much over a
     * trailing separator), and a name that is empty or not a folder name is refused, since it would mean [root] itself.
     * Details stay, a linked folder or file is never followed or removed, and the person's own art, kept beside their
     * games, is never under [root].
     */
    fun removeDownloadedArt(root: File, folders: Collection<String>): ArtRemoved {
        if (!plainDirectory(root)) return ArtRemoved(0, 0L, !Files.exists(root.toPath(), NOFOLLOW_LINKS))
        var files = 0
        var bytes = 0L
        var complete = true
        for (name in folders.toSet()) {
            if (name.isEmpty() || !name.all { it.isLetterOrDigit() || it == '-' }) { complete = false; continue }
            val folder = File(root, name)
            if (Files.isSymbolicLink(folder.toPath())) { complete = false; continue }
            if (!plainDirectory(folder)) continue
            // Held like every other change to this game's pictures, so a fetch or a choice never runs beside it
            // (INV-859).
            ArtSources.locked(folder) {
                // Each kind's shown file and the copies kept beside it from other sources (INV-654), with any swap
                // left to put back (its picture aside and journal: Codex re-audit 16, 16-06), then their record.
                val named = MediaKind.entries.flatMap { kind ->
                    listOf(kind.name.lowercase()) + ArtSource.entries.map { "${kind.name.lowercase()}.${it.key}" } +
                        listOf("${kind.name.lowercase()}.swap", "${kind.name.lowercase()}.unswap",
                            "${kind.name.lowercase()}.swapping")
                } + ArtSources.FILE
                for (name in named) {
                    val file = File(folder, name)
                    // A journal goes only once no picture it speaks for stands aside.
                    val base = name.removeSuffix(".swapping")
                    if (name != base && listOf("$base.swap", "$base.unswap").any { File(folder, it).exists() }) {
                        complete = false
                        continue
                    }
                    when {
                        Files.isSymbolicLink(file.toPath()) -> complete = false
                        plainFile(file) -> {
                            val length = file.length()
                            val picture = name != ArtSources.FILE && !name.endsWith(".swapping")
                            if (file.delete()) { if (picture) files++; bytes += length }
                            else complete = false
                        }
                    }
                }
                // A folder this left empty goes too (INV-647); delete() never removes one that still holds anything.
                if (folder.list()?.isEmpty() == true) folder.delete()
            }
        }
        return ArtRemoved(files, bytes, complete)
    }

    /** [removeDownloadedArt] for these games in the app's own folder, under the backup write clock. */
    fun removeDownloadedArt(context: Context, gameIds: Collection<String>): ArtRemoved = BackupFileWrites.changing {
        try {
            removeDownloadedArt(File(context.filesDir, "scraped"), gameIds.map(ScrapedMedia::folderName))
        } finally {
            MediaExtras.forget()
        }
    }

    /**
     * At start: removes leftovers of interrupted replace-whole writes (`.next`, `.tmp`, AtomicFile's `.new`) older than a
     * day from the app's own top-level files, and trims the temporary folder to [TEMPORARY_LIMIT], oldest first. Nothing else is
     * touched; a file in use is younger than a day.
     */
    fun sweep(context: Context) {
        val cutoff = System.currentTimeMillis() - LEFTOVER_AGE_MS
        val files = context.filesDir
        // The app's own top-level files only: a walk through every game's folder would slow every start on a large library.
        files.listFiles()?.forEach { file ->
            if (plainFile(file) && file.lastModified() < cutoff &&
                file.extension in setOf("next", "tmp", "new")) {
                file.delete()
            }
        }
        val cache = context.cacheDir
        val tops = if (plainDirectory(cache)) cache.listFiles()?.filter { it.name !in IN_USE }.orEmpty()
            else emptyList()
        val cached = tops
            .flatMap(::regularFiles).sortedBy { it.lastModified() }.toMutableList()
        var total = cached.sumOf { it.length() }
        while (total > TEMPORARY_LIMIT && cached.isNotEmpty()) {
            val oldest = cached.removeAt(0)
            val length = oldest.length()
            if (oldest.delete()) total -= length
        }
    }
}

private fun plainFile(file: File): Boolean = Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)

private fun plainDirectory(file: File): Boolean = Files.isDirectory(file.toPath(), NOFOLLOW_LINKS)

private fun directories(root: File): List<File> =
    if (plainDirectory(root)) root.listFiles()?.filter(::plainDirectory).orEmpty() else emptyList()

/** No FOLLOW_LINKS option: a linked root or child never contributes target bytes or trim candidates. */
private fun regularFiles(root: File): List<File> {
    val found = mutableListOf<File>()
    try {
        Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile) found.add(file.toFile())
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, failure: IOException): FileVisitResult =
                FileVisitResult.CONTINUE
        })
    } catch (_: IOException) {
        // A missing/unreadable cache cannot prevent startup; its bytes are not trim candidates.
    }
    return found
}

/** Unlinks symbolic entries themselves; unlike File.deleteRecursively this walk never follows them. */
private fun removeTree(root: File): Boolean {
    var ok = true
    try {
        Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
            private fun remove(entry: Path): FileVisitResult {
                try { Files.deleteIfExists(entry) } catch (_: IOException) { ok = false }
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult = remove(file)

            override fun postVisitDirectory(dir: Path, failure: IOException?): FileVisitResult {
                if (failure != null) ok = false
                return remove(dir)
            }

            override fun visitFileFailed(file: Path, failure: IOException): FileVisitResult {
                ok = false
                return FileVisitResult.CONTINUE
            }
        })
    } catch (_: IOException) { ok = false }
    return ok
}

private fun size(file: File?): Long = file?.let(::regularFiles)?.sumOf { it.length() } ?: 0L

private fun removeGameExtras(folder: File): Boolean = when {
    Files.isSymbolicLink(folder.toPath()) -> false
    !plainDirectory(folder) -> true
    // Held like every other change to this game's media (INV-859).
    else -> ArtSources.locked(folder) {
        MediaExtras.KINDS.fold(true) { ok, kind ->
            val file = File(folder, kind.name.lowercase())
            val removed = when {
                Files.isSymbolicLink(file.toPath()) -> false
                plainFile(file) -> file.delete()
                else -> true
            }
            removed && ok
        }
    }
}

/**
 * Settings, Storage (IMP-14.01): what Goldenage's own data uses and the free space, with Clear temporary files, Clear
 * fingerprint cache and Remove downloaded videos and manuals. Each says what it keeps; the person's games, saves and own
 * art are not on this page because they are never Goldenage's to clear.
 */
@Composable
internal fun StoragePage(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var use by remember { mutableStateOf<StorageUse?>(null) }
    var status by remember { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) { use = withContext(Dispatchers.IO) { StorageCare.measure(context) } }
    var artLimit by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(Unit) { artLimit = withContext(Dispatchers.IO) { ArtLimit(context).read() } }
    fun run(done: Int, action: (Context) -> Boolean) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { action(context) }
            status = if (ok) done else R.string.storage_not_cleared
            refresh++
        }
    }
    var area by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(StorageArea873.Cleanup) }
    var cache by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(StorageCache873.Extras) }
    val copies = rememberGameCopiesContent873(theme)
    val notices = listOfNotNull(status.takeIf { it != 0 }, copies.notice)
    StorageShell873(theme, area, { area = it }, notices) {
        when (area) {
            StorageArea873.Cleanup -> StorageCleanup873(theme, use, cache, { cache = it }, onClear = {
                when (it) {
                    StorageCache873.Extras -> run(R.string.storage_extras_cleared, StorageCare::clearExtras)
                    StorageCache873.Fingerprints ->
                        run(R.string.storage_fingerprints_cleared, StorageCare::clearFingerprints)
                    StorageCache873.Temporary -> run(R.string.storage_temporary_cleared, StorageCare::clearTemporary)
                }
            }, artLimit = artLimit, onArtLimit = { picked ->
                // Kept at once (automatic persistence); a failed write says so and shows what is really kept.
                artLimit = picked
                scope.launch {
                    val limits = ArtLimit(context)
                    val kept = withContext(Dispatchers.IO) { limits.save(picked) }
                    if (!kept) { status = R.string.art_limit_not_saved; artLimit = withContext(Dispatchers.IO) { limits.read() } }
                }
            })
            StorageArea873.Copies -> copies.content()
        }
    }
}
