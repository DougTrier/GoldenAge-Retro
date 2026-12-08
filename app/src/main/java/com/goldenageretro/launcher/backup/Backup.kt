/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.goldenageretro.launcher.BuildConfig
import com.goldenageretro.launcher.apps.AndroidGameChoices
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.AppearancePictures
import com.goldenageretro.launcher.appearance.Look
import com.goldenageretro.launcher.appearance.IconDependency984
import com.goldenageretro.launcher.appearance.ScreenScope
import com.goldenageretro.launcher.appearance.pictureHashes
import com.goldenageretro.launcher.custom.CustomCheck
import com.goldenageretro.launcher.custom.CustomProviders
import com.goldenageretro.launcher.scrape.MediaExtras
import com.goldenageretro.launcher.scrape.ScrapeChoice
import com.goldenageretro.launcher.scrape.ScreenScraperJson
import com.goldenageretro.launcher.storage.OwnedDownloads
import com.goldenageretro.launcher.storage.StoredList
import com.goldenageretro.launcher.storage.WholeJson
import com.goldenageretro.persistence.CollectionListRead
import com.goldenageretro.persistence.CollectionMembersRead
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBackupCapture
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.PortableSettingsBackup
import com.goldenageretro.persistence.SearchLibrary
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** One part of a backup, chosen separately on restore. */
internal enum class BackupSection(val file: String) {
    APPEARANCE("appearance.json"), SETTINGS("settings.json"), FAVORITES("favorites.json"), HIDDEN("hidden.json"),
    COLLECTIONS("collections.json"), ANDROID_GAMES("android-games.json"), CUSTOM_SOURCE("custom-source.json"),
    FOLDERS("folders.json"),
    /** A game's title, description and cover edited by hand (IMP-32.04, baseline 1074). */
    GAME_EDITS("game-edits.json"),
}

/** A game as a backup names it: never by this device's identifiers, so another device can find its own copy. */
internal data class GameRef(val platform: String, val title: String, val file: String?) {
    fun toJson(): JSONObject = JSONObject().put("platform", platform).put("title", title).put("file", file ?: JSONObject.NULL)

    companion object {
        fun of(json: JSONObject): GameRef? {
            val platform = json.optString("platform").takeIf { it.isNotEmpty() } ?: return null
            val title = json.optString("title").takeIf { it.isNotEmpty() } ?: return null
            return GameRef(platform, title, if (json.isNull("file")) null else json.optString("file"))
        }
    }
}

/** What a staged backup holds, checked whole before anything is applied. */
internal class StagedBackup(val created: Long, val appVersion: String, val sections: Map<BackupSection, ByteArray>,
    val pictures: Map<String, ByteArray>, val counts: Map<BackupSection, Int>)

/** Why a backup was refused; nothing was changed. */
internal enum class BackupRefusal { NotABackup, Newer, Damaged, TooLarge, Unsafe }

/** One section's restore outcome, reported plainly. */
internal data class SectionResult(val section: BackupSection, val applied: Int, val notFound: Int, val failed: Int,
    /** Collections not added because this device already keeps the most it can (INV-614); never counted as failed. */
    val full: Int = 0)

/**
 * Backup and restore (IMP-11.01 to IMP-11.04). A backup is a ZIP with a versioned manifest and one file per section, each
 * with its SHA-256, read through the app's own stores rather than copying live database files. Failed or invalidated
 * reads abort capture; assembling sections alone does not establish a cross-store snapshot.
 * Games' hand edits are in it with their covers (baseline 1074); downloaded art is not.
 * Never in it (THEMING.md "Never in either", PERSISTENCE.md): games, saves, BIOS, emulator settings,
 * credentials and keys, device identifiers, folder grants and paths, play history, and downloaded art, which can be
 * fetched again. A restore is staged and verified whole first; nothing changes until the person chooses sections, a
 * recovery backup of the current state is written before the first change, and every restore only adds or sets what it
 * names, so newer or unrelated work stays.
 */
internal object Backups {
    const val SCHEMA = 1
    const val FEATURE = 3
    private const val SETTINGS_FEATURE = 2
    private const val ICON_FEATURE = 3
    private const val FORMAT = "goldenage-backup"
    private const val MAX_PACKAGE = 512L * 1024 * 1024
    private const val MAX_ENTRY = 64L * 1024 * 1024
    private const val MAX_TOTAL = 1024L * 1024 * 1024
    private const val MAX_ENTRIES = 10_000
    /** The smallest staging bound, so a small heap still opens an ordinary settings-only backup. */
    private const val MAX_ENTRY_FLOOR = 16L * 1024 * 1024
    private const val PICTURES = "pictures/"
    private const val MANIFEST = "manifest.json"
    /** A ZIP entry's local and central headers and data descriptor, with room to spare. */
    private const val ZIP_ENTRY = 256L
    /** The ZIP's end records, with room to spare. */
    private const val ZIP_END = 1024L
    /** Deflate's stored blocks add at most a few bytes per block: well under one byte in this many. */
    private const val ZIP_GROWTH = 1000L
    /** The custom-source section when no source is saved. */
    private val EMPTY_SOURCE = "{}".toByteArray(Charsets.UTF_8)

    /** Small choice files kept as they are; each is replaced whole on restore. */
    private val SETTINGS_FILES = listOf("panels-choice", "scrape-choice", "manual-follow",
        "manual-follow.pending", "media-extras")

    val EXCLUDED = listOf("games", "saves", "bios", "emulator-settings", "credentials", "device-identifiers",
        "folder-grants", "play-history", "downloaded-art", "library-arrival-order")

    // ---- export (IMP-11.01) ----

    private data class CapturedBackup(val sections: Map<BackupSection, ByteArray>,
        val counts: Map<BackupSection, Int>, val pictures: Map<String, ByteArray>, val minimumFeature: Int)

    /** Validate one common DB/file interval before any ZIP output; concurrent edits remain ordinary durable writes. */
    suspend fun write(context: Context, out: OutputStream,
        collectionReads: BackupCollectionReads? = null): Map<BackupSection, Int> {
        val stamp = restoreWrites.stamp()
        val captured = captureStable(context, collectionReads)
        restoreWrites.verify(stamp)
        return writeCaptured(out, captured)
    }

    private val restoreWrites = BackupWriteClock()
    private val restoreLock = kotlinx.coroutines.sync.Mutex()

    private suspend fun captureStable(context: Context, collectionReads: BackupCollectionReads?): CapturedBackup =
        LibraryBackupCapture.capture(context) {
            val stamp = BackupFileWrites.stamp()
            val value = capture(context, collectionReads)
            BackupFileWrites.verify(stamp)
            value
        }

    private suspend fun capture(context: Context, collectionReads: BackupCollectionReads?): CapturedBackup {
        val app = context.applicationContext
        val sections = LinkedHashMap<BackupSection, ByteArray>()
        val counts = LinkedHashMap<BackupSection, Int>()
        val pictures = LinkedHashMap<String, ByteArray>()

        val look = Appearance.snapshotForBackup(app)
        sections[BackupSection.APPEARANCE] = look.toJson().toString().toByteArray(Charsets.UTF_8)
        counts[BackupSection.APPEARANCE] = appearanceCount984(look)
        // A chosen picture that is there but cannot be read fails the backup, never carried as missing (Codex release
        // re-audit 17, finding 17-02); one with no file at all is already missing here and is counted so on restore.
        // What a capture holds is counted as it is read, against what this device's reader opens, so a backup too
        // large is refused before memory runs short, never after (Codex release re-audit 18, finding 18-01).
        val budget = CaptureBudget(stagingLimit())
        look.pictureHashes().filterNot { it in pictures }.forEach { hash ->
            AppearancePictures.originalForBackup(app, hash, budget::reserve, budget::release)
                ?.let { pictures[hash] = it }
        }

        val settings = captureSettingsFiles(app, SETTINGS_FILES)
        PortableSettingsBackup.read(app).forEach { (name, value) -> settings.put(name, value) }
        sections[BackupSection.SETTINGS] = settings.toString().toByteArray(Charsets.UTF_8)
        counts[BackupSection.SETTINGS] = settings.length()

        val launches = GameLaunches.open(app)
        suspend fun refs(scope: LibraryBrowseScope): JSONArray {
            val list = JSONArray()
            for (game in LibraryShelf.every(app, scope, null)) ref(launches, game)?.let { list.put(it.toJson()) }
            return list
        }
        refs(LibraryBrowseScope.LOCAL_FAVORITES).let { sections[BackupSection.FAVORITES] = it.toString().toByteArray(); counts[BackupSection.FAVORITES] = it.length() }
        refs(LibraryBrowseScope.LOCAL_HIDDEN).let { sections[BackupSection.HIDDEN] = it.toString().toByteArray(); counts[BackupSection.HIDDEN] = it.length() }

        val collections = collections(app, launches, collectionReads)
        sections[BackupSection.COLLECTIONS] = collections.toString().toByteArray(Charsets.UTF_8)
        counts[BackupSection.COLLECTIONS] = collections.length()

        // A list of hand-added apps that cannot be read fails the backup, never recorded as none (15's sweep).
        val addedRows = AndroidGameChoices(app).stored()
        if (addedRows is StoredList.Unreadable) {
            throw IOException("The apps added by hand could not be read", addedRows.cause)
        }
        val added = JSONArray().apply { addedRows.rows.forEach { put(it.first) } }
        sections[BackupSection.ANDROID_GAMES] = added.toString().toByteArray(Charsets.UTF_8)
        counts[BackupSection.ANDROID_GAMES] = added.length()

        // As the reader finds it, an older AtomicFile's backup of it included (15-04), and checked exactly as staging
        // checks it (Codex release re-audit 16, finding 16-03): a source that is there but that staging would refuse
        // fails the backup, never written as none and never as a section that makes the whole backup damaged.
        val customBytes = CustomProviders.backupBytes(app)
        val customCount = customBytes?.let { stagedCount(BackupSection.CUSTOM_SOURCE, it, FEATURE.toLong())
            ?: throw IOException("The custom art source could not be read") } ?: 0
        sections[BackupSection.CUSTOM_SOURCE] = if (customCount == 0) EMPTY_SOURCE else checkNotNull(customBytes)
        counts[BackupSection.CUSTOM_SOURCE] = customCount

        // Folder names only, as a request to choose them again: grants and paths belong to this device.
        val folders = JSONArray().apply { LibraryFolderSelection.open(app).folders().forEach { folder -> folder.name?.let { put(it) } } }
        sections[BackupSection.FOLDERS] = folders.toString().toByteArray(Charsets.UTF_8)
        counts[BackupSection.FOLDERS] = folders.length()

        // The person's hand edits to games, with their covers (IMP-32.04, baseline 1074, INV-688). The library is read for
        // their names only when there are edits to name.
        val edits = com.goldenageretro.launcher.art.GameEdits(app)
        val edited = if (edits.editedGamesForBackup().isEmpty()) JSONArray() else {
            val byId = LibraryShelf.every(app, LibraryBrowseScope.SOURCE_ALL, null).associateBy { it.gameId.toString() }
            GameEditsBackup.capture(edits, { id -> byId[id]?.let { ref(launches, it) } }, pictures, budget)
        }
        sections[BackupSection.GAME_EDITS] = edited.toString().toByteArray(Charsets.UTF_8)
        counts[BackupSection.GAME_EDITS] = edited.length()

        return CapturedBackup(sections, counts, pictures,
            minimumFeature984(look, PortableSettingsBackup.names.any { settings.has(it) }))
    }

    /** Keep old archives' minimum reader unchanged unless the captured value needs a newer semantic. */
    internal fun minimumFeature984(look: Look, portableSettings: Boolean): Int = when {
        look.iconDependency != null -> ICON_FEATURE
        portableSettings -> SETTINGS_FEATURE
        else -> 1
    }

    /** Explicit app-own/default icons are a choice too; legacy absence is not an additional setting. */
    internal fun appearanceCount984(look: Look): Int = look.overrides.size + look.backdrops.size +
        if (look.iconDependency != null) 1 else 0

    private fun writeCaptured(out: OutputStream, captured: CapturedBackup): Map<BackupSection, Int> {
        val sections = captured.sections
        val counts = captured.counts
        val pictures = captured.pictures
        // Nothing is written that this version's staging would refuse (16-03): each section is checked as staging
        // checks it, with the count it will be listed under, before any byte of the backup is written.
        sections.forEach { (section, bytes) ->
            if (stagedCount(section, bytes, captured.minimumFeature.toLong()) != (counts[section] ?: 0)) {
                throw IOException("The ${section.file} section could not be restored as written")
            }
        }
        val manifest = JSONObject().put("format", FORMAT).put("schemaVersion", SCHEMA)
            .put("minimumFeatureVersion", captured.minimumFeature)
            .put("appVersion", BuildConfig.VERSION_NAME).put("created", System.currentTimeMillis())
            .put("excluded", JSONArray(EXCLUDED))
        val list = JSONObject()
        sections.forEach { (section, bytes) ->
            list.put(section.name, JSONObject().put("file", section.file).put("sha256", sha256(bytes)).put("count", counts[section] ?: 0))
        }
        manifest.put("sections", list)
        manifest.put("pictures", JSONObject().apply { pictures.keys.forEach { put(it, it) } })
        val manifestBytes = manifest.toString(2).toByteArray(Charsets.UTF_8)
        // And the whole of it within what this device's own reader opens (17-01), before any byte is written.
        checkStageable(listOf(MANIFEST to manifestBytes.size.toLong()) +
            sections.map { (section, bytes) -> section.file to bytes.size.toLong() } +
            pictures.map { (hash, bytes) -> PICTURES + hash to bytes.size.toLong() })
        ZipOutputStream(BorrowedBackupOutput(out)).use { zip ->
            fun entry(name: String, bytes: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
            entry(MANIFEST, manifestBytes)
            sections.forEach { (section, bytes) -> entry(section.file, bytes) }
            pictures.forEach { (hash, bytes) -> entry(PICTURES + hash, bytes) }
        }
        return counts
    }

    /** A backup that would be too large for this device's own reader to open again (17-01); nothing was written. */
    class TooLarge : IOException("The backup would be too large for this device to open again")

    /**
     * The bytes a capture holds, counted before each picture is read (18-01): past [limit], what [stage] would hold on
     * this device, the capture stops with [TooLarge] before it reads more, so memory never runs short first.
     */
    class CaptureBudget(private val limit: Long) {
        private var held = 0L

        /** Counts [bytes] about to be read; [TooLarge] when they would pass the limit. */
        fun reserve(bytes: Long) {
            if (bytes < 0 || bytes > limit - held) throw TooLarge()
            held += bytes
        }

        /** Gives back [bytes] counted for a picture already held. */
        fun release(bytes: Long) {
            held = maxOf(0L, held - bytes)
        }
    }

    /** Why an [export] or a [restore] did nothing, when it is more than "could not be written". */
    enum class Failure {
        /** What would be written is more than this device opens again: too many entries or bytes ([stage]). */
        TOO_LARGE,
    }

    /**
     * Refuses, with [TooLarge], a backup of [entries] (each name and its bytes) that [stage] would refuse on this
     * device: more entries than it reads, an entry or a total past its bounds, or a package past what it counts
     * (Codex release re-audit 17, finding 17-01). The same arithmetic as [stage], so what one writes the other opens.
     */
    internal fun checkStageable(entries: List<Pair<String, Long>>, limit: Long = stagingLimit()) {
        if (entries.size > MAX_ENTRIES) throw TooLarge()
        val entryLimit = minOf(MAX_ENTRY, limit)
        var total = 0L
        var packaged = ZIP_END
        for ((name, size) in entries) {
            val nameCost = name.length.toLong() * 2L
            if (nameCost > limit - total) throw TooLarge()
            total += nameCost + size
            if (size > entryLimit || total > limit) throw TooLarge()
            // Stored or deflated, an entry never takes much more than its bytes, its name twice and its headers.
            packaged += size + size / ZIP_GROWTH + nameCost + ZIP_ENTRY
        }
        if (packaged > MAX_PACKAGE) throw TooLarge()
    }

    /**
     * A new backup file in Download/Goldenage/Backups (INV-158: Android names a collision anew). Null when none was
     * written; [why] is told when that is for a reason the person can act on (17-01).
     */
    suspend fun export(context: Context, why: (Failure) -> Unit = {}): Map<BackupSection, Int>? {
        val name = "Goldenage backup ${java.text.SimpleDateFormat("yyyy-MM-dd HH.mm", java.util.Locale.ROOT).format(java.util.Date())}.zip"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Goldenage/Backups")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = OwnedDownloads.insert(context, values) ?: return null
        var counts: Map<BackupSection, Int>? = null
        return try {
            val descriptor = resolver.openFileDescriptor(uri, "w") ?: throw IOException("no backup descriptor")
            counts = ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { out ->
                val written = write(context, out)
                out.fd.sync()
                written
            }
            check(OwnedDownloads.publish(context, uri)) { "backup publication was not acknowledged" }
            counts
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            OwnedDownloads.settle(context, uri)
            throw cancelled
        } catch (failure: Exception) {
            // A half-written backup is our own new file and is removed while still pending; one already published
            // whole is the person's backup, kept and reported (18-06's pattern). Nothing of the person's is touched.
            if (failure is TooLarge) why(Failure.TOO_LARGE)
            val end = OwnedDownloads.settle(context, uri)
            counts?.takeIf { end == OwnedDownloads.State.VISIBLE }
        }
    }

    /** The recovery backup written before a restore changes anything (IMP-11.02), in the app's own storage. */
    fun recoveryFile(context: Context) = File(context.applicationContext.filesDir, "backup-before-restore.zip")

    /** Where the person finds every backup, the pre-restore copies included (INV-597). */
    const val BACKUP_FOLDER = "Goldenage/Backups"

    /** A new name for each pre-restore copy, to the second; Android renames a collision (INV-158). */
    internal fun recoveryName(now: java.util.Date): String =
        "Goldenage backup before restore ${java.text.SimpleDateFormat("yyyy-MM-dd HH.mm.ss", java.util.Locale.ROOT).format(now)}.zip"

    /** Copies the verified recovery archive, byte for byte, as a new pending backup published only when whole. */
    private fun publishRecoveryCopy(context: Context): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, recoveryName(java.util.Date()))
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$BACKUP_FOLDER")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = OwnedDownloads.insert(context, values)
            ?: return false
        return try {
            val descriptor = resolver.openFileDescriptor(uri, "w") ?: throw IOException("no recovery descriptor")
            ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { out ->
                recoveryFile(context).inputStream().use { it.copyTo(out) }
                out.fd.sync()
            }
            check(OwnedDownloads.publish(context, uri))
            true
        } catch (_: Exception) {
            // Our own unfinished copy is removed while still pending; one already published whole is kept (18-06's
            // pattern). The private recovery archive is kept either way.
            OwnedDownloads.settle(context, uri) == OwnedDownloads.State.VISIBLE
        }
    }

    private suspend fun ref(launches: GameLaunches, game: LibraryGamePreview): GameRef? {
        // A game with no platform or title cannot be named portably, and staging refuses an empty one (16-03).
        val platform = game.platformId?.takeIf { it.isNotEmpty() } ?: return null
        val title = game.title?.takeIf { it.isNotEmpty() } ?: return null
        val file = (launches.source(game.gameId.toString()) as? LaunchSource.Ready)?.documentId?.substringAfterLast('/')
        return GameRef(SearchLibrary.canonicalSystem(platform), title, file)
    }

    private suspend fun collections(context: Context, launches: GameLaunches,
        suppliedReads: BackupCollectionReads?): JSONArray {
        val result = JSONArray()
        val reads = suppliedReads ?: BackupCollectionReads.open(context)
        val byId = LibraryShelf.every(context, LibraryBrowseScope.SOURCE_ALL, null).associateBy { it.gameId }
        var listCursor: com.goldenageretro.persistence.CollectionListCursor? = null
        do {
            val page = reads.list(listCursor) as? CollectionListRead.Ready
                ?: throw IOException("Collection list changed or unavailable")
            for (collection in page.items) {
                val members = JSONArray()
                var memberCursor: com.goldenageretro.persistence.CollectionMemberCursor? = null
                do {
                    val read = reads.members(collection, memberCursor) as? CollectionMembersRead.Ready
                        ?: throw IOException("Collection members changed or unavailable")
                    read.items.forEach { member -> byId[member.gameId]?.let { ref(launches, it) }?.let { members.put(it.toJson()) } }
                    memberCursor = read.next
                } while (memberCursor != null)
                result.put(JSONObject().put("name", collection.name).put("position", collection.position).put("members", members))
            }
            listCursor = page.next
        } while (listCursor != null)
        return result
    }

    // ---- staging (IMP-11.02) ----

    /** Reads [uri] whole and checks it before anything changes: format, versions, limits, paths and every hash. */
    fun stage(context: Context, uri: Uri): Pair<StagedBackup?, BackupRefusal?> = try {
        context.contentResolver.openInputStream(uri)?.use { stage(it) } ?: (null to BackupRefusal.NotABackup)
    } catch (_: java.io.FileNotFoundException) {
        // Nothing could be opened there (its app or file is gone): not a backup to read, never "damaged" (baseline 663).
        null to BackupRefusal.NotABackup
    } catch (_: IOException) { null to BackupRefusal.Damaged } catch (_: SecurityException) { null to BackupRefusal.NotABackup }

    /** Android 14+'s own zip path check ("Invalid zip entry path: ..."), as distinct from a damaged archive. */
    internal fun unsafeName(error: java.util.zip.ZipException): Boolean =
        error.message?.startsWith("Invalid zip entry path") == true

    /**
     * Everything staged is held in memory, so the total is bounded by a quarter of the app's heap as well as by
     * [MAX_TOTAL] (audit A-13, INV-599): a larger archive is refused as too large, never an out-of-memory crash.
     */
    internal fun stagingLimit(maxHeap: Long = Runtime.getRuntime().maxMemory()): Long =
        minOf(MAX_TOTAL, (maxHeap / 4).coerceAtLeast(MAX_ENTRY_FLOOR))

    fun stage(input: InputStream, limit: Long = stagingLimit()): Pair<StagedBackup?, BackupRefusal?> {
        val entries = HashMap<String, ByteArray>()
        val entryLimit = minOf(MAX_ENTRY, limit)
        var total = 0L
        val counted = CountingStream(input, MAX_PACKAGE)
        try {
            ZipInputStream(counted).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entries.size >= MAX_ENTRIES) return null to BackupRefusal.TooLarge
                    val name = entry.name
                    // Traversal, absolute paths, folders and duplicates are refused by construction (THEMING.md limits).
                    if (entry.isDirectory || name.startsWith("/") || name.contains('\\') || name.split('/').any { it == ".." || it.isEmpty() } ||
                        name in entries) return null to BackupRefusal.Unsafe
                    // Entry names remain in the staging map even when their bodies are empty.
                    val nameCost = name.length.toLong() * 2L
                    if (nameCost > limit - total) return null to BackupRefusal.TooLarge
                    total += nameCost
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(64 * 1024)
                    var size = 0L
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        size += n; total += n
                        if (size > entryLimit || total > limit) return null to BackupRefusal.TooLarge
                        out.write(buffer, 0, n)
                    }
                    entries[name] = out.toByteArray()
                }
            }
        } catch (_: CountingStream.TooLong) { return null to BackupRefusal.TooLarge } catch (zip: java.util.zip.ZipException) {
            // From Android 14, getNextEntry itself refuses a name holding ".." or starting with "/" before this code sees it;
            // that is the same unsafe name, so it is named Unsafe, not Damaged (baseline 663, INV-562).
            return null to if (unsafeName(zip)) BackupRefusal.Unsafe else BackupRefusal.Damaged
        }
        return stageManifest(entries)
    }

    /** Typed metadata and complete known section shapes are checked before any restore can be offered (baseline745). */
    private fun stageManifest(entries: Map<String, ByteArray>): Pair<StagedBackup?, BackupRefusal?> {
        val manifest = try { ScreenScraperJson.parseObject(String(entries["manifest.json"] ?: return null to BackupRefusal.NotABackup, Charsets.UTF_8)) }
            catch (_: JSONException) { return null to BackupRefusal.NotABackup }
        if (manifest.opt("format") != FORMAT) return null to BackupRefusal.NotABackup
        val schema = integer(manifest, "schemaVersion") ?: return null to BackupRefusal.Damaged
        val feature = integer(manifest, "minimumFeatureVersion") ?: return null to BackupRefusal.Damaged
        if (schema > SCHEMA || feature > FEATURE) return null to BackupRefusal.Newer
        if (schema != SCHEMA.toLong() || feature < 1) return null to BackupRefusal.Damaged
        val created = integer(manifest, "created")?.takeIf { it >= 0 } ?: return null to BackupRefusal.Damaged
        val version = manifest.opt("appVersion") as? String ?: return null to BackupRefusal.Damaged
        return try { stageSections(entries, manifest, created, version) }
            catch (_: JSONException) { null to BackupRefusal.Damaged }
    }

    private fun stageSections(entries: Map<String, ByteArray>, manifest: JSONObject, created: Long,
        version: String): Pair<StagedBackup?, BackupRefusal?> {
        val listed = manifest.optJSONObject("sections") ?: return null to BackupRefusal.Damaged
        val sections = LinkedHashMap<BackupSection, ByteArray>()
        val counts = LinkedHashMap<BackupSection, Int>()
        for (key in listed.keys()) {
            val section = BackupSection.entries.firstOrNull { it.name == key } ?: continue
            val spec = listed.getJSONObject(key)
            val file = spec.opt("file") as? String ?: return null to BackupRefusal.Damaged
            val bytes = entries[file] ?: return null to BackupRefusal.Damaged
            if (sha256(bytes) != spec.opt("sha256")) return null to BackupRefusal.Damaged
            val count = integer(spec, "count")?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()
                ?: return null to BackupRefusal.Damaged
            val feature = integer(manifest, "minimumFeatureVersion") ?: return null to BackupRefusal.Damaged
            if (stagedCount(section, bytes, feature) != count) return null to BackupRefusal.Damaged
            sections[section] = bytes
            counts[section] = count
        }
        val pictures = entries.filterKeys { it.startsWith(PICTURES) }.mapKeys { it.key.removePrefix(PICTURES) }
            .filter { (hash, bytes) -> sha256(bytes) == hash }
        return StagedBackup(created, version.take(32), sections, pictures, counts) to null
    }

    private fun integer(json: JSONObject, key: String): Long? {
        val value = json.opt(key)
        if (value is Int) return value.toLong()
        if (value is Long) return value
        return null
    }

    /**
     * [bytes]'s count as staging admits [section] in a backup whose minimum feature is [feature]; null when staging
     * refuses it as damaged. Export checks every section with it before writing (16-03), so the two never differ.
     */
    private fun stagedCount(section: BackupSection, bytes: ByteArray, feature: Long): Int? = try {
        sectionCount(section, bytes, feature)?.takeUnless {
            // Portable settings need a reader that knows them.
            section == BackupSection.SETTINGS && feature == 1L &&
                WholeJson.obj(String(bytes, Charsets.UTF_8)).let { settings ->
                    PortableSettingsBackup.names.any { settings.has(it) }
                }
        }
    } catch (_: JSONException) {
        null
    }

    /** Null means invalid format; unavailable game/package identities remain the restore adapter's reports. */
    private fun sectionCount(section: BackupSection, bytes: ByteArray, minimumFeature: Long): Int? {
        // A source larger than restore can write is refused here too, never staged and then failed (16's sweep).
        if (section == BackupSection.CUSTOM_SOURCE && bytes.size > CustomProviders.MAX_DEFINITION) return null
        val text = String(bytes, Charsets.UTF_8)
        // Each section is one whole JSON value, read after its depth was admitted below: text after it refuses the
        // backup as damaged, never restores its first part (Codex release re-audit 15, finding 15-07).
        return sectionCountOf(section, text, minimumFeature)?.also { WholeJson.value(text) }
    }

    private fun sectionCountOf(section: BackupSection, text: String, minimumFeature: Long): Int? {
        return when (section) {
            BackupSection.APPEARANCE -> {
                val look = ScreenScraperJson.parseObject(text)
                if (look.has(IconDependency984.FIELD) && minimumFeature < ICON_FEATURE) return null
                val overrides = look.getJSONObject("overrides")
                val backdrops = look.getJSONObject("backdrops")
                if (look.keys().asSequence().any {
                    it !in setOf("overrides", "backdrops", "sourceCredits", "elementCredits", IconDependency984.FIELD)
                } ||
                    overrides.keys().asSequence().any { overrides.opt(it) !is String } ||
                    backdrops.keys().asSequence().any { key ->
                        ScreenScope.entries.none { it.name == key } || backdrops.opt(key) !is String
                    }) return null
                appearanceCount984(Look.of(look)) // Validate typed ownership and attribution before staging.
            }
            BackupSection.SETTINGS -> ScreenScraperJson.parseObject(text).let { settings ->
                if (settings.keys().asSequence().any { settings.opt(it) !is String }) return null
                if (PortableSettingsBackup.names.any { settings.has(it) &&
                    !PortableSettingsBackup.valid(it, settings.getString(it)) }) return null
                settings.length()
            }
            BackupSection.FAVORITES, BackupSection.HIDDEN -> ScreenScraperJson.parseArray(text).let { refs ->
                if (!validRefs(refs)) return null
                refs.length()
            }
            BackupSection.COLLECTIONS -> ScreenScraperJson.parseArray(text).let { collections ->
                for (index in 0 until collections.length()) {
                    val item = collections.getJSONObject(index)
                    if (item.opt("name") !is String) return null
                    if (item.has("position") && (integer(item, "position")?.let { it >= 0 } != true)) return null
                    if (item.has("members") && !validRefs(item.getJSONArray("members"))) return null
                }
                collections.length()
            }
            BackupSection.ANDROID_GAMES, BackupSection.FOLDERS -> ScreenScraperJson.parseArray(text).let { names ->
                if ((0 until names.length()).any { names.opt(it) !is String }) return null
                names.length()
            }
            BackupSection.GAME_EDITS -> GameEditsBackup.count(ScreenScraperJson.parseArray(text))
            BackupSection.CUSTOM_SOURCE -> {
                val custom = ScreenScraperJson.parseObject(text)
                if (custom.length() == 0) return 0
                val name = custom.opt("name") as? String ?: return null
                val header = if (custom.has("keyHeader")) {
                    custom.opt("keyHeader") as? String ?: return null
                } else ""
                val definition = custom.opt("definition") as? String ?: return null
                ScreenScraperJson.parseObject(definition)
                if (CustomProviders.check(name, header, definition) !is CustomCheck.Ready) return null
                1
            }
        }
    }

    private fun validRefs(refs: JSONArray): Boolean {
        for (index in 0 until refs.length()) {
            val ref = refs.getJSONObject(index)
            if (ref.opt("platform") !is String || ref.getString("platform").isEmpty() ||
                ref.opt("title") !is String || ref.getString("title").isEmpty() ||
                (ref.has("file") && !ref.isNull("file") && ref.opt("file") !is String)) return false
        }
        return true
    }

    // ---- restore (IMP-11.02 to IMP-11.04) ----

    /**
     * Applies [chosen] sections of [staged]. The recovery backup of the current state is written first; if it cannot
     * be, nothing changes. Favorites, hidden games and collections are linked to this device's own games by platform
     * and title, the file name deciding between copies (IMP-11.03); a game not found here is reported, never invented.
     */
    suspend fun restore(context: Context, staged: StagedBackup, chosen: Set<BackupSection>,
        why: (Failure) -> Unit = {}): List<SectionResult>? {
        if (!restoreLock.tryLock()) return null
        return try {
            restoreWrites.changingAsync { restoreSelected(context.applicationContext, staged, chosen, why) }
        } finally { restoreLock.unlock() }
    }

    private suspend fun restoreSelected(app: Context, staged: StagedBackup, chosen: Set<BackupSection>,
        why: (Failure) -> Unit): List<SectionResult>? {
        // A copy of what is here now that this device could not open again is never made: the last usable one is kept,
        // nothing is restored, and the person is told why (Codex release re-audit 17, finding 17-01).
        var tooLarge = false
        if (!writeRecovery(app) { tooLarge = true }) {
            if (tooLarge) why(Failure.TOO_LARGE)
            return null
        }
        // The state before the restore is also kept as an ordinary, never-overwritten backup that Restore can open
        // (audit A-11, INV-597); without it, nothing is restored, as the screen says.
        if (!publishRecoveryCopy(app)) return null
        return BackupFileWrites.changingAsync {
            val results = ArrayList<SectionResult>()
            val local by lazy { LocalGames(app) }
            for (section in chosen) {
                val bytes = staged.sections[section] ?: continue
                results += try {
                    when (section) {
                        BackupSection.APPEARANCE -> restoreAppearance(app, bytes, staged.pictures)
                        BackupSection.SETTINGS -> restoreSettings(app, bytes)
                        BackupSection.FAVORITES -> restoreFlags(app, bytes, local, favorite = true)
                        BackupSection.HIDDEN -> restoreFlags(app, bytes, local, favorite = false)
                        BackupSection.COLLECTIONS -> restoreCollections(app, bytes, local)
                        BackupSection.ANDROID_GAMES -> restoreAndroid(app, bytes)
                        BackupSection.CUSTOM_SOURCE -> restoreCustom(app, bytes)
                        BackupSection.FOLDERS -> SectionResult(section, 0, WholeJson.array(String(bytes)).length(), 0)
                        BackupSection.GAME_EDITS -> GameEditsBackup.restore(com.goldenageretro.launcher.art.GameEdits(app),
                            WholeJson.array(String(bytes, Charsets.UTF_8)), staged.pictures,
                            { ref -> local.find(ref)?.gameId?.toString() }) {
                            com.goldenageretro.launcher.art.GameArt.shared(app).changed(it)
                        }
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) {
                    SectionResult(section, 0, 0, 1)
                }
            }
            results
        }
    }

    private suspend fun writeRecovery(context: Context, tooLarge: () -> Unit = {}): Boolean {
        return BackupRecoveryFile.write(recoveryFile(context)) {
            try { writeCaptured(it, captureStable(context, null)) }
            catch (refused: TooLarge) { tooLarge(); throw refused }
        }
    }

    private fun restoreAppearance(context: Context, bytes: ByteArray, pictures: Map<String, ByteArray>): SectionResult {
        val look = Look.of(WholeJson.obj(String(bytes, Charsets.UTF_8)))
        var missing = 0
        val kept = look.backdrops.filterValues { hash ->
            val stored = pictures[hash]?.let { AppearancePictures.store(context, it).first }
            (stored == hash).also { if (!it) missing++ }
        }
        // A cover overlay whose picture is not in the backup is left out and counted, never drawn missing (INV-695).
        val overlays = look.overrides.filterKeys(com.goldenageretro.theme.ThemeResolver::isOverlayKey).filter { (_, hash) ->
            val stored = pictures[hash]?.let { AppearancePictures.store(context, it).first }
            (stored == hash).also { if (!it) missing++ }
        }
        val overrides = look.overrides.filterKeys { !com.goldenageretro.theme.ThemeResolver.isOverlayKey(it) } + overlays
        val restored = look.copy(backdrops = kept, overrides = overrides)
        val ok = Appearance.commit(restored)
        return SectionResult(BackupSection.APPEARANCE, if (ok) appearanceCount984(restored) else 0, missing, if (ok) 0 else 1)
    }

    private suspend fun restoreSettings(context: Context, bytes: ByteArray): SectionResult {
        val json = WholeJson.obj(String(bytes, Charsets.UTF_8))
        val legacy = if (json.has("manual-follow") || json.has("manual-follow.pending")) {
            com.goldenageretro.launcher.ManualFollowStorage.restoring(context) {
                restoreSettingsEntries(context, json, SETTINGS_FILES)
            }
        } else restoreSettingsEntries(context, json, SETTINGS_FILES)
        var applied = legacy.applied
        var failed = legacy.failed
        for (name in PortableSettingsBackup.names.filter { json.has(it) }) {
            val restored = try { PortableSettingsBackup.restore(context, name, json.getString(name)) }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { false }
            if (restored) applied++ else failed++
        }
        return legacy.copy(applied = applied, failed = failed)
    }

    private suspend fun restoreFlags(context: Context, bytes: ByteArray, local: LocalGames, favorite: Boolean): SectionResult {
        val shelf = LibraryShelf.open(context)
        val list = WholeJson.array(String(bytes, Charsets.UTF_8))
        var applied = 0; var notFound = 0; var failed = 0
        for (index in 0 until list.length()) {
            val ref = GameRef.of(list.getJSONObject(index)) ?: continue
            val game = local.find(ref)
            if (game == null) { notFound++; continue }
            if ((if (favorite) game.favorite else game.hidden) == true) { applied++; continue }
            try {
                val write = if (favorite) shelf.favorite(game, true) else shelf.hide(game, true)
                if (write == com.goldenageretro.persistence.ShelfWrite.Saved) applied++ else failed++
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { failed++ }
        }
        return SectionResult(if (favorite) BackupSection.FAVORITES else BackupSection.HIDDEN, applied, notFound, failed)
    }

    private suspend fun restoreCollections(context: Context, bytes: ByteArray, local: LocalGames): SectionResult {
        val list = WholeJson.array(String(bytes, Charsets.UTF_8))
        var applied = 0; var notFound = 0; var failed = 0; var full = 0
        // Restoring again adds to the collection of the same name, never a duplicate (audit A-12, INV-598). Without a
        // readable list nothing is created, so a retry cannot duplicate either.
        val existing = existingCollections(context) ?: return SectionResult(BackupSection.COLLECTIONS, 0, 0, list.length())
        for (index in 0 until list.length()) {
            val item = list.getJSONObject(index)
            val name = item.getString("name")
            val (id, create) = collectionTarget(existing, name) { java.util.UUID.randomUUID() }
            if (create) {
                when (BackupCollectionWrites.create(context, name, item.optLong("position", index.toLong()), id)) {
                    BackupCollectionWrites.Created.YES -> existing[name] = id
                    // At the device's limit the rest are named as such, not as failures (INV-614).
                    BackupCollectionWrites.Created.FULL -> { full++; continue }
                    BackupCollectionWrites.Created.NO -> { failed++; continue }
                }
            }
            val members = item.optJSONArray("members") ?: JSONArray()
            for (m in 0 until members.length()) {
                val game = GameRef.of(members.getJSONObject(m))?.let { local.find(it) }
                if (game == null) { notFound++; continue }
                if (BackupCollectionWrites.member(context, id, game)) applied++ else failed++
            }
        }
        return SectionResult(BackupSection.COLLECTIONS, applied, notFound, failed, full)
    }

    /** The collection [name] restores into: an existing one of that name, or a new one to create. */
    internal fun collectionTarget(existing: Map<String, java.util.UUID>, name: String,
        fresh: () -> java.util.UUID): Pair<java.util.UUID, Boolean> =
        existing[name]?.let { it to false } ?: (fresh() to true)

    /** This device's collections by name, from one complete paged read (one retry), or null when it cannot be read. */
    private suspend fun existingCollections(context: Context): MutableMap<String, java.util.UUID>? {
        repeat(2) {
            val reads = BackupCollectionReads.open(context)
            val found = HashMap<String, java.util.UUID>()
            var cursor: com.goldenageretro.persistence.CollectionListCursor? = null
            var whole = true
            do {
                val page = reads.list(cursor) as? CollectionListRead.Ready
                if (page == null) { whole = false; break }
                page.items.forEach { found.putIfAbsent(it.name, it.collectionId) }
                cursor = page.next
            } while (cursor != null)
            if (whole) return found
        }
        return null
    }

    private fun restoreAndroid(context: Context, bytes: ByteArray): SectionResult {
        val list = WholeJson.array(String(bytes, Charsets.UTF_8))
        val serial = (context.getSystemService(Context.USER_SERVICE) as? android.os.UserManager)
            ?.getSerialNumberForUser(android.os.Process.myUserHandle()) ?: return SectionResult(BackupSection.ANDROID_GAMES, 0, 0, 1)
        var applied = 0; var notFound = 0; var failed = 0
        val choices = AndroidGameChoices(context)
        for (index in 0 until list.length()) {
            val pkg = list.optString(index)
            val installed = try { context.packageManager.getApplicationInfo(pkg, 0); true } catch (_: android.content.pm.PackageManager.NameNotFoundException) { false }
            if (!installed) { notFound++; continue }
            if (choices.set(pkg, serial, add = true)) applied++ else failed++
        }
        return SectionResult(BackupSection.ANDROID_GAMES, applied, notFound, failed)
    }

    private fun restoreCustom(context: Context, bytes: ByteArray): SectionResult {
        // No source, however the empty object is spaced, as staging counts it (16's sweep): never written as one.
        if (WholeJson.obj(String(bytes, Charsets.UTF_8)).length() == 0) {
            return SectionResult(BackupSection.CUSTOM_SOURCE, 0, 0, 0)
        }
        // An existing source of the person's is kept; a backup never replaces newer work. The check and the write are
        // one step with the editor's Save and Remove (Codex release re-audit 15, findings 15-01 and 15-04).
        return when (CustomProviders.restore(context, bytes)) {
            CustomProviders.Restoring.APPLIED -> SectionResult(BackupSection.CUSTOM_SOURCE, 1, 0, 0)
            CustomProviders.Restoring.KEPT_EXISTING -> SectionResult(BackupSection.CUSTOM_SOURCE, 0, 1, 0)
            CustomProviders.Restoring.FAILED -> SectionResult(BackupSection.CUSTOM_SOURCE, 0, 0, 1)
        }
    }

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

/** This device's games, indexed by platform and plain title once per restore (IMP-11.03 identity linkage). */
private class LocalGames(private val context: Context) {
    private var index: Map<Pair<String, String>, List<LibraryGamePreview>>? = null
    private val launches = GameLaunches.open(context)

    suspend fun find(ref: GameRef): LibraryGamePreview? {
        val all = index ?: LibraryShelf.every(context, LibraryBrowseScope.SOURCE_ALL, null)
            .mapNotNull { g ->
                val p = g.platformId ?: return@mapNotNull null
                val t = g.title ?: return@mapNotNull null
                (SearchLibrary.canonicalSystem(p) to plain(t)) to g
            }
            .groupBy({ it.first }, { it.second }).also { index = it }
        val candidates = all[SearchLibrary.canonicalSystem(ref.platform) to plain(ref.title)].orEmpty()
        if (candidates.size <= 1 || ref.file == null) return candidates.singleOrNull()
        // Several copies: the file name decides; still ambiguous means not found rather than a guess.
        return candidates.filter { game ->
            (launches.source(game.gameId.toString()) as? LaunchSource.Ready)?.documentId?.substringAfterLast('/') == ref.file
        }.singleOrNull()
    }

    private fun plain(title: String) = title.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
}

/** Ends a read past [limit] bytes, so a huge or endless file cannot fill memory. */
private class CountingStream(private val input: InputStream, private val limit: Long) : InputStream() {
    class TooLong : IOException("too long")
    private var count = 0L
    override fun read(): Int = input.read().also { if (it >= 0 && ++count > limit) throw TooLong() }
    override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len).also { if (it > 0) { count += it; if (count > limit) throw TooLong() } }
    override fun close() = input.close()
}

private const val SMALL_SETTING_BYTES = 64 * 1024

/** Settings file capture preserves unrelated legacy bytes and bounds the two Manual values. */
private fun captureSettingsFiles(context: Context, names: List<String>): JSONObject {
    val settings = JSONObject()
    names.forEach { name ->
        if (name == com.goldenageretro.launcher.PanelChoice.SAVED) {
            com.goldenageretro.launcher.PanelChoice(context).backupValue()?.let { settings.put(name, it) }
        } else if (name == "manual-follow" || name == "manual-follow.pending") {
            com.goldenageretro.launcher.ManualFollowStorage(context).backupValue(name)?.let { settings.put(name, it) }
        } else if (name == "media-extras") {
            // As its own reader finds it, an older AtomicFile's backup of it included (15's sweep).
            val file = File(context.filesDir, name)
            val bytes = try { KeptAtomicFile(file).readFully() } catch (missing: java.io.FileNotFoundException) {
                if (file.exists() || File(file.path + ".bak").exists()) throw missing else null
            }
            bytes?.takeIf { it.size < SMALL_SETTING_BYTES }?.let { settings.put(name, String(it, Charsets.UTF_8)) }
        } else File(context.filesDir, name).takeIf { it.isFile && it.length() < SMALL_SETTING_BYTES }
            ?.let { settings.put(name, it.readText()) }
    }
    return settings
}

private fun restoreSettingsEntries(context: Context, json: JSONObject, names: List<String>): SectionResult {
    var applied = 0; var failed = 0
    for (name in json.keys()) {
        if (name !in names) continue
        if (name == com.goldenageretro.launcher.PanelChoice.SAVED) {
            val kept = try {
                com.goldenageretro.launcher.PanelChoice(context)
                    .save(com.goldenageretro.launcher.PanelChoice.decode(json.getString(name)))
            } catch (_: IOException) { false } catch (_: SecurityException) { false }
            if (kept) applied++ else failed++
            continue
        }
        if (name == "manual-follow" || name == "manual-follow.pending") {
            val storage = com.goldenageretro.launcher.ManualFollowStorage(context)
            val kept = storage.restoreValue(name, json.getString(name))
            if (kept) applied++ else failed++
            continue
        }
        // Each through its own store, after its own check (the pre-audit sweep before Codex's fifteenth re-audit): a
        // value the store would not read is counted failed, never written raw and counted applied, and the store's
        // remembered value changes with it.
        val value = json.getString(name)
        val kept = when (name) {
            "media-extras" -> value.trim().let { it == "0" || it == "1" } &&
                MediaExtras.set(context, value.trim() == "1")
            "scrape-choice" -> ScrapeChoice.parse(value)?.let { ScrapeChoice(context).save(it) } == true
            else -> false
        }
        if (kept) applied++ else failed++
    }
    return SectionResult(BackupSection.SETTINGS, applied, 0, failed)
}
