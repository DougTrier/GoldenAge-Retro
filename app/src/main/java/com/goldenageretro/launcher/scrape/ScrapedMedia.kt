/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import com.goldenageretro.launcher.backup.BackupFileWrites
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.net.toUri
import com.goldenageretro.launcher.art.GameMedia
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.LibraryGamePreview
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import org.json.JSONObject

/**
 * Art and details ScreenScraper gave for a game, kept in Goldenage's own storage and never in the user's folders (INV-200).
 * One folder per game, named by its library ID; each file is written beside and renamed over, so a failed scrape never
 * leaves half a picture. The user's own media always comes first: this only fills what theirs lacks.
 */
internal class ScrapedMedia internal constructor(private val root: File) {
    constructor(context: Context) : this(File(context.filesDir, "scraped"))

    /** Folder names under `scraped` that exist right now, to skip per-game `stat()` calls during bulk title search. */
    fun scrapedFolderSet(): Set<String> = root.list()?.toHashSet().orEmpty()

    /** Only the scraped or identified title for [gameId], without stat'ing media asset files. */
    fun readTitle(gameId: String): String? {
        val folder = File(root, safe(gameId)).takeIf { it.isDirectory } ?: return null
        val details = File(folder, DETAILS).takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
        return details?.optString("title")?.takeIf { it.isNotBlank() } ?: identified(folder)
    }

    /** What was scraped for [gameId], as media the game view can show; null when nothing was. */
    fun read(gameId: String): GameMedia? {
        val folder = File(root, safe(gameId)).takeIf { it.isDirectory } ?: return null
        // A swap a stopped process left is put back before anything is shown, so the chosen picture is what a card, a
        // picture check or the game's details read (Codex release re-audit 17, finding 17-05).
        if (ArtSources.swapsLeft(folder)) ArtSources.locked(folder) { }
        val details = File(folder, DETAILS).takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
        val kinds = MediaKind.entries.mapNotNull { kind -> File(folder, kind.name.lowercase()).takeIf { it.isFile }?.let { kind to Uri.fromFile(it) } }.toMap()
        fun text(key: String) = details?.optString(key)?.takeIf { it.isNotBlank() }
        // A scraped title first; else the name this game was identified by (IMP-32.16, INV-683); the person's own title
        // still comes before both (GameArt.merged), and the file's label after.
        return GameMedia(text("title") ?: identified(folder), text("description"), text("year"), text("publisher"),
            image = kinds[MediaKind.BOX] ?: kinds[MediaKind.SCREENSHOT], kinds = kinds).takeUnless { it.isEmpty }
    }

    /**
     * Keeps the downloaded [files] for [gameId], and [game]'s details when [details] is true; a kind not fetched this time keeps
     * what an earlier scrape saved. Returns how many media files were kept.
     */
    fun save(gameId: String, game: ScrapedGame, files: Map<MediaKind, ByteArray>, details: Boolean = true): Int =
        saveAcknowledged(gameId, game, files, details).files

    /** Actual local publication results; a requested details write is never its own acknowledgment. */
    data class Publication(val files: Int, val details: Boolean, val failures: Int, val extraBytesDelta: Long = 0L)

    /**
     * Keeps partial outputs and reports refused writes without implying process-death or power-loss recovery.
     *
     * Sources side by side (baseline 1058, INV-654; Doug, October 29: "Which art is considered for the main one or does it
     * over write the previous one?"): each picture records the source it came from. When [source] brings a picture the
     * game already has from another source, the one shown is kept beside it as that source's copy, never deleted, and the
     * new one is shown, unless the person chose the one shown: their choice is never replaced, and the new picture waits
     * beside it. Videos and manuals are replaced as before.
     */
    fun saveAcknowledged(gameId: String, game: ScrapedGame, files: Map<MediaKind, ByteArray>,
        details: Boolean = true, source: ArtSource = ArtSource.SCREENSCRAPER,
        onlyMissing: Boolean = false, stillExists: (() -> Boolean)? = null): Publication = BackupFileWrites.changing {
        if (stillExists != null && !stillExists()) return@changing Publication(0, false, 0)
        val folder = File(root, safe(gameId)).apply { mkdirs() }
        ArtSources.locked(folder) {
            if (stillExists != null && !stillExists()) {
                if (folder.list().isNullOrEmpty()) folder.delete()
                return@locked Publication(0, false, 0)
            }
            // INV-FA-16 / F16: require at least one usable detail field (id or malformed year alone must never overwrite details.json).
            val cleanYear = ScrapedGame.cleanYear(game.year)
            val hasDetails = details && (game.title != null || game.description != null ||
                cleanYear != null || game.publisher != null)
            val detailsFile = File(folder, DETAILS)
            val sources = ArtSources.readStrict(folder) ?: run {
                // No picture is placed over a record that cannot be read; the game's details do not depend on it.
                val detailsKept = hasDetails && replace(detailsFile, mergedDetailsBytes(detailsFile, game))
                return@locked Publication(0, detailsKept, files.size + if (hasDetails && !detailsKept) 1 else 0)
            }
            val recorded = HashMap(sources)
            val placed = mutableListOf<ArtSources.Placed>()
            // Free lookups may finish after another action has already filled a kind. Recheck under the same lock as publication.
            val eligible = if (onlyMissing) files.filterKeys { !File(folder, it.name.lowercase()).isFile } else files
            // INV-5D-11 / N11: validate every external media payload before touching disk so error/truncated bodies never overwrite good art.
            val validFiles = linkedMapOf<MediaKind, ByteArray>()
            var rejectedInvalid = 0
            for ((kind, bytes) in eligible) {
                if (MediaByteAdmission.isValid(kind, bytes)) validFiles[kind] = bytes else rejectedInvalid++
            }
            // X07: Measure prior on-disk byte size for each extra kind before replacement so net budget delta is exact.
            val priorExtraSizes = validFiles.keys
                .filter { it in MediaExtras.KINDS }
                .associateWith { kind -> File(folder, kind.name.lowercase()).takeIf { it.isFile }?.length() ?: 0L }
            val committedExtras = linkedMapOf<MediaKind, Long>()
            var kept = validFiles.count { (kind, bytes) ->
                val ok = ArtSources.place(folder, sources, kind, source, placed) { replace(it, bytes) }
                if (ok && kind in MediaExtras.KINDS) {
                    val afterLen = File(folder, kind.name.lowercase()).takeIf { it.isFile }?.length() ?: bytes.size.toLong()
                    committedExtras[kind] = afterLen - (priorExtraSizes[kind] ?: 0L)
                }
                ok
            }
            // A picture counts as published only once its record is written; one that cannot be recorded is taken back,
            // so the shown picture and its record always agree (INV-859).
            if (sources != recorded && !ArtSources.write(folder, sources)) {
                placed.forEach {
                    if (it is ArtSources.Placed.Created) {
                        File(folder, it.kind.name.lowercase()).delete()
                        committedExtras.remove(it.kind)
                    }
                }
                kept -= placed.size
            }
            val extraBytesDelta = committedExtras.values.sum()
            val detailsKept = hasDetails && replace(detailsFile, mergedDetailsBytes(detailsFile, game))
            Publication(
                files = kept,
                details = detailsKept,
                failures = rejectedInvalid + (validFiles.size - kept) + if (hasDetails && !detailsKept) 1 else 0,
                extraBytesDelta = extraBytesDelta,
            )
        }
    }

    /** Where [gameId]'s shown [kind] came from, and the other sources kept beside it (INV-654). */
    fun sources(gameId: String, kind: MediaKind): Pair<ArtSource?, List<ArtSource>> {
        val folder = File(root, safe(gameId)).takeIf { it.isDirectory } ?: return null to emptyList()
        val shown = ArtSources.read(folder)[kind]?.source
        return shown to ArtSource.entries.filter { it != shown && ArtSources.copy(folder, kind, it).isFile }
    }

    /**
     * Shows [source]'s copy of [kind] for [gameId] and keeps the one shown beside it (INV-655): the person's choice, kept
     * on the device and never replaced by a later fetch. False when that copy is not there or a rename failed; nothing is
     * lost either way.
     */
    fun choose(gameId: String, kind: MediaKind, source: ArtSource): Boolean = BackupFileWrites.changing {
        val folder = File(root, safe(gameId))
        ArtSources.locked(folder) { ArtSources.choose(folder, kind, source) }
    }

    /** Merges non-null incoming fields over any existing details.json so partial or malformed metadata never wipes saved fields (INV-FA-16 / F16). */
    private fun mergedDetailsBytes(existingFile: File, game: ScrapedGame): ByteArray {
        val base = runCatching {
            if (existingFile.isFile) {
                (com.goldenageretro.launcher.storage.WholeJson.value(existingFile.readText(Charsets.UTF_8)) as? JSONObject)
                    ?: JSONObject()
            } else {
                JSONObject()
            }
        }.getOrDefault(JSONObject())
        val existingMap = linkedMapOf<String, String>()
        base.keys().forEach { k ->
            val v = base.opt(k)
            if (v is String) existingMap[k] = v
        }
        val merged = mergeDetailsFields(existingMap, game)
        merged.forEach { (k, v) -> base.put(k, v) }
        return base.toString().toByteArray(Charsets.UTF_8)
    }

    internal fun mergeDetailsFields(existing: Map<String, String>, game: ScrapedGame): Map<String, String> {
        val out = LinkedHashMap(existing)
        game.id?.let { out["screenscraper"] = it }
        game.title?.let { out["title"] = it }
        game.description?.let { out["description"] = it }
        ScrapedGame.cleanYear(game.year)?.let { out["year"] = it }
        game.publisher?.let { out["publisher"] = it }
        return out
    }

    /**
     * Gives [to] the art and details [from] has, only when [to] has none of its own (baseline 622: a copy shown once
     * fills in for the game kept). Each file is written beside and renamed over; [from] is left as it is.
     */
    fun adopt(from: String, to: String): Boolean = BackupFileWrites.changing { adoptFiles(from, to) }

    private fun adoptFiles(from: String, to: String): Boolean {
        val source = File(root, safe(from)).takeIf { it.isDirectory } ?: return false
        val target = File(root, safe(to))
        // Both games' folders held, always in the same order, so two adoptions can never wait on each other (INV-859).
        val (first, second) = listOf(source, target).sortedBy { it.absolutePath }
        return ArtSources.locked(first) { ArtSources.locked(second) { adoptLocked(source, target) } }
    }

    private fun adoptLocked(source: File, target: File): Boolean {
        if (target.isDirectory && !target.listFiles().isNullOrEmpty()) return false
        target.mkdirs()
        return source.listFiles().orEmpty().filter { it.isFile && !it.name.endsWith(".next") }.all { file ->
            try { replace(File(target, file.name), file.readBytes()) } catch (_: java.io.IOException) { false }
        }
    }

    private fun replace(target: File, bytes: ByteArray): Boolean {
        var next: File? = null
        return try {
            val owned = File.createTempFile("${target.name}.", ".next", target.parentFile)
            next = owned
            FileOutputStream(owned).use { stream -> stream.write(bytes); stream.fd.sync() }
            owned.renameTo(target)
        } catch (_: java.io.IOException) {
            false
        } catch (_: SecurityException) {
            false
        } finally {
            next?.delete()
        }
    }

    /**
     * Keeps the title [gameId] was surely identified by (GameIdentify.shownTitle), written beside and renamed over like
     * every file here. A null or blank title keeps whatever was there.
     */
    fun saveIdentified(gameId: String, title: String?): Boolean = BackupFileWrites.changing {
        val shown = title?.trim()?.take(MAX_TITLE)?.takeIf { it.isNotEmpty() && '\n' !in it } ?: return@changing false
        val folder = File(root, safe(gameId)).apply { mkdirs() }
        ArtSources.locked(folder) { replace(File(folder, IDENTIFIED), shown.toByteArray(Charsets.UTF_8)) }
    }

    private fun identified(folder: File): String? = File(folder, IDENTIFIED).takeIf { it.isFile && it.length() in 1..MAX_TITLE * 4L }
        ?.let { runCatching { it.readText(Charsets.UTF_8).trim() }.getOrNull() }?.takeIf { it.isNotEmpty() }

    private fun safe(gameId: String) = folderName(gameId)

    internal companion object {
        private const val DETAILS = "details.json"
        private const val IDENTIFIED = "identified.txt"
        private const val MAX_TITLE = 300

        /** The folder under `scraped` that holds [gameId]'s downloaded art and details. */
        fun folderName(gameId: String) = gameId.filter { it.isLetterOrDigit() || it == '-' }

        /** That folder, in the app's own files. */
        fun folder(context: Context, gameId: String) = File(File(context.filesDir, "scraped"), folderName(gameId))
    }
}

/** Where a downloaded picture came from (INV-654); [EARLIER] is one saved before sources were recorded. */
internal enum class ArtSource(val key: String) { SCREENSCRAPER("screenscraper"), LIBRETRO("libretro"), EARLIER("earlier"),
    // Sources used with the person's own key (IMP-32.03, baseline 1086); appended, so earlier records read as before.
    STEAMGRIDDB("steamgriddb"), THEGAMESDB("thegamesdb"), IGDB("igdb"),
    // Steam's own pictures for a game with its Steam ID, no key (baseline 1145).
    STEAM("steam") }

/** The record of each picture's source in a game's folder: a `sources` file, one `KIND=source[,chosen]` line each. */
internal object ArtSources {
    data class Entry(val source: ArtSource, val chosen: Boolean)

    const val FILE = "sources"

    /** [source]'s copy of [kind] kept beside the shown one: `box.libretro`. */
    fun copy(folder: File, kind: MediaKind, source: ArtSource) = File(folder, "${kind.name.lowercase()}.${source.key}")

    /**
     * The record as written, every line a known kind and source; null when it cannot be read, or holds a line this
     * version does not know, so a fetch or a choice never rewrites it without the person's choices (15's sweep).
     */
    fun readStrict(folder: File): MutableMap<MediaKind, Entry>? = try {
        val record = File(folder, FILE)
        if (!record.exists()) java.util.EnumMap(MediaKind::class.java) else {
            val out = java.util.EnumMap<MediaKind, Entry>(MediaKind::class.java)
            for (line in record.readLines().filter { it.isNotEmpty() }) {
                val kind = MediaKind.entries.firstOrNull { it.name == line.substringBefore('=', "") } ?: return null
                val parts = line.substringAfter('=').split(',')
                val source = ArtSource.entries.firstOrNull { it.key == parts[0] } ?: return null
                if (parts.drop(1).any { it != "chosen" }) return null
                out[kind] = Entry(source, "chosen" in parts.drop(1))
            }
            out
        }
    } catch (_: java.io.IOException) { null }

    fun read(folder: File): MutableMap<MediaKind, Entry> = try {
        File(folder, FILE).takeIf { it.isFile }?.readLines()?.mapNotNull { line ->
            val kind = MediaKind.entries.firstOrNull { it.name == line.substringBefore('=') } ?: return@mapNotNull null
            val parts = line.substringAfter('=').split(',')
            val source = ArtSource.entries.firstOrNull { it.key == parts[0] } ?: return@mapNotNull null
            kind to Entry(source, "chosen" in parts.drop(1))
        }?.toMap(java.util.EnumMap(MediaKind::class.java)) ?: java.util.EnumMap(MediaKind::class.java)
    } catch (_: java.io.IOException) { java.util.EnumMap(MediaKind::class.java) }

    /** The record, written beside, flushed to storage and only then renamed over (INV-859; LWN, ext4 and data loss). */
    fun write(folder: File, sources: Map<MediaKind, Entry>): Boolean = try {
        val next = File(folder, "$FILE.next")
        java.io.FileOutputStream(next).use { out ->
            out.write(sources.entries.joinToString("") { (kind, entry) ->
                "${kind.name}=${entry.source.key}${if (entry.chosen) ",chosen" else ""}\n"
            }.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        move(next, File(folder, FILE))
    } catch (_: java.io.IOException) { false }

    /**
     * Runs [action] holding [folder]'s own lock (INV-859): every change to one game's pictures and their record (a
     * fetch, a choice, adopting another copy's art, removing art) runs one at a time, never interleaved. Before it
     * runs, a swap a stopped process left half done is put back ([heal]).
     */
    fun <T> locked(folder: File,
        action: () -> T): T = synchronized(LOCKS.computeIfAbsent(folder.absolutePath) { Any() }) {
        heal(folder)
        action()
    }

    /** What one placement did, so a picture whose record could not be written is taken back (INV-859). */
    sealed interface Placed {
        /** [kind] is newly shown where there was no picture before. */
        data class Created(val kind: MediaKind) : Placed
    }

    /**
     * Saves one picture of [kind] from [source] into [folder] with [write], keeping [sources] current (INV-654, INV-655):
     * a picture from another source already shown is kept beside the new one, never deleted; a picture the person chose
     * stays shown and the new one waits beside it; videos and manuals are replaced as before. A new picture replacing
     * one from another source is written whole beside it first, and only then swapped in with its record written; a
     * failed write or swap leaves the shown picture and its record as they were (INV-859). Call holding [locked].
     */
    fun place(folder: File, sources: MutableMap<MediaKind, Entry>, kind: MediaKind, source: ArtSource,
        placed: MutableList<Placed>? = null, write: (File) -> Boolean): Boolean {
        // Nothing is placed over a swap of this kind that is not yet put back (16-06).
        if (swapLeft(folder, kind)) return false
        val main = File(folder, kind.name.lowercase())
        val before = sources[kind]
        val shown = before?.source ?: ArtSource.EARLIER
        val sideBySide = kind !in MediaExtras.KINDS && main.isFile && shown != source
        return when {
            sideBySide && before?.chosen == true -> write(copy(folder, kind, source))
            sideBySide -> write(copy(folder, kind, source)) &&
                swapRecorded(folder, sources, kind, shown, source, Entry(source, chosen = false))
            else -> {
                val existed = main.isFile
                write(main).also {
                    if (it) {
                        sources[kind] = Entry(source, before?.chosen == true)
                        if (!existed) placed?.add(Placed.Created(kind))
                    }
                }
            }
        }
    }

    /**
     * Shows [source]'s copy of [kind] in [folder], keeps the one shown beside it, and records the person's choice.
     * False when that copy is not there or a step failed; the shown picture and its record then stay as they were
     * (INV-859). Call holding [locked].
     */
    fun choose(folder: File, kind: MediaKind, source: ArtSource): Boolean {
        val sources = readStrict(folder) ?: return false
        if (swapLeft(folder, kind)) return false
        if (!copy(folder, kind, source).isFile || !File(folder, kind.name.lowercase()).isFile) return false
        val shown = sources[kind]?.source ?: ArtSource.EARLIER
        return swapRecorded(folder, sources, kind, shown, source, Entry(source, chosen = true))
    }

    /**
     * The journal of a swap in progress: what was shown, what comes in, the record entry before it and the one after it
     * (the last so [heal] tells a swap recorded but not yet cleared up from one to put back: Codex re-audit 16, 16-06).
     */
    private fun intent(folder: File, kind: MediaKind) = File(folder, "${kind.name.lowercase()}.swapping")

    /** Where a swap stands the shown picture while the incoming one is moved in. */
    private fun aside(folder: File, kind: MediaKind) = File(folder, "${kind.name.lowercase()}.swap")

    /**
     * Where putting a swap back stands the incoming picture while the shown one is moved in again: a name of its own,
     * so [heal] always knows which picture stands aside and which way to finish (Codex release re-audit 16, 16-06).
     */
    private fun backAside(folder: File, kind: MediaKind) = File(folder, "${kind.name.lowercase()}.unswap")

    /** Whether anything of a swap is left in [folder] for [heal] to put back: a journal or a picture standing aside. */
    fun swapsLeft(folder: File): Boolean = folder.list()?.any {
        it.endsWith(".swapping") || it.endsWith(".swap") || it.endsWith(".unswap")
    } == true

    /** A swap of [kind] whose journal is still there: no fetch or choice of that kind runs over it (16-06). */
    private fun swapLeft(folder: File, kind: MediaKind): Boolean = intent(folder, kind).exists()

    /** A picture of [kind] stands aside: no swap starts, so no rename ever writes over it. */
    private fun standingAside(folder: File, kind: MediaKind): Boolean =
        aside(folder, kind).exists() || backAside(folder, kind).exists()

    /**
     * Shows [incoming]'s copy of [kind] in place of [shown]'s and records [after]: the intent is written and flushed
     * first and removed last, so a process stopped at any step is put back by [heal]; a step that fails is undone at
     * once, and the record keeps its earlier entry. The journal goes only once nothing is left to put back (16-06).
     */
    private fun swapRecorded(folder: File, sources: MutableMap<MediaKind, Entry>, kind: MediaKind, shown: ArtSource,
        incoming: ArtSource, after: Entry): Boolean {
        val before = sources[kind]
        // Nothing to swap, or a picture still stands aside: no journal is written.
        if (!copy(folder, kind, incoming).isFile || !File(folder, kind.name.lowercase()).isFile ||
            standingAside(folder, kind)) return false
        val journal = intent(folder, kind)
        val earlier = before?.let { "${it.source.key},${it.chosen}" } ?: NO_ENTRY
        if (!flushed(journal, "${shown.key},${incoming.key},$earlier,${after.source.key},${after.chosen}")) {
            journal.delete()
            return false
        }
        if (!swapFiles(folder, kind, shown, incoming)) {
            if (settled(folder, kind, shown, incoming)) journal.delete()
            return false
        }
        sources[kind] = after
        if (!write(folder, sources)) {
            // The record on storage is still the earlier one: its write publishes only by its last rename.
            if (before == null) sources.remove(kind) else sources[kind] = before
            if (putBack(folder, kind, shown, incoming)) journal.delete()
            return false
        }
        journal.delete()
        return true
    }

    /**
     * Nothing of a swap of [kind] from [shown] to [incoming] is left to put back: no picture stands aside, and
     * [incoming]'s copy is beside the shown one again, or there is no [shown] copy beside to put back either (the
     * pictures were removed). A swap that went through has [shown]'s copy beside and not [incoming]'s: never settled.
     */
    private fun settled(folder: File, kind: MediaKind, shown: ArtSource, incoming: ArtSource): Boolean =
        !standingAside(folder, kind) && (copy(folder, kind, incoming).isFile || !copy(folder, kind, shown).isFile)

    /**
     * Three renames, each undone when a later one fails: the shown picture is never lost. An undo that cannot finish
     * leaves both pictures where [heal] finds them, never one moved over the other.
     */
    private fun swapFiles(folder: File, kind: MediaKind, shown: ArtSource, incoming: ArtSource): Boolean {
        val main = File(folder, kind.name.lowercase())
        val coming = copy(folder, kind, incoming)
        val aside = aside(folder, kind)
        if (!coming.isFile || !main.isFile) return false
        if (!move(main, aside)) return false
        if (!move(coming, main)) { move(aside, main); return false }
        if (!move(aside, copy(folder, kind, shown))) {
            // The incoming picture goes back beside first; only then is the shown one put back over the main name.
            if (move(main, coming)) move(aside, main)
            return false
        }
        return true
    }

    /**
     * Puts a swap of [kind] that went through back: [incoming]'s picture, shown now, stands aside under its own name,
     * [shown]'s comes back to the main name, and the incoming one goes beside again. Never undone, only finished: each
     * step is taken only when the one before it is done, so it carries on from wherever a stopped process or a failed
     * rename left it. Whether it is finished.
     */
    private fun putBack(folder: File, kind: MediaKind, shown: ArtSource, incoming: ArtSource): Boolean {
        val main = File(folder, kind.name.lowercase())
        val back = backAside(folder, kind)
        if (!back.exists() && !move(main, back)) return false
        if (!main.exists() && !move(copy(folder, kind, shown), main)) return false
        return move(back, copy(folder, kind, incoming))
    }

    /**
     * Puts back any swap a stopped process left in [folder]: the picture that was shown is shown again, the incoming
     * one goes back beside it, and the record entry is what it was before (INV-859). A journal is removed only once
     * both are done: a move or the record's write that fails, a record that cannot be read now, or a journal that
     * cannot be read now keeps it, so the next change or showing tries again and the chosen picture is never left
     * aside with nothing to say where it goes (Codex release re-audit 16, finding 16-06). A picture standing aside
     * with no journal (left by an earlier version) is shown again when nothing is shown.
     */
    fun heal(folder: File) {
        val left = folder.listFiles { file ->
            file.name.endsWith(".swapping") || file.name.endsWith(".swap") || file.name.endsWith(".unswap")
        }.orEmpty()
        if (left.isEmpty()) return
        // A record that cannot be read is never rewritten from what could be read of it; pictures are still put back.
        val sources = readStrict(folder)
        for (journal in left.filter { it.name.endsWith(".swapping") }) {
            val kind = MediaKind.entries.firstOrNull { it.name.lowercase() == journal.name.removeSuffix(".swapping") }
            val parts = try {
                journal.readText(Charsets.UTF_8).trim().split(',')
            } catch (_: java.io.IOException) {
                continue
            }
            val shown = ArtSource.entries.firstOrNull { it.key == parts.getOrNull(0) }
            val incoming = ArtSource.entries.firstOrNull { it.key == parts.getOrNull(1) }
            // A journal not written whole was left before its swap began: it is flushed before the first move.
            if (kind == null || shown == null || incoming == null) { journal.delete(); continue }
            val after = ArtSource.entries.firstOrNull { it.key == parts.getOrNull(4) }
                ?.let { Entry(it, parts.getOrNull(5) == "true") }
            if (completed(folder, kind, shown, incoming)) {
                // A swap that went through and whose record was written is kept, never put back; while the record
                // cannot be read nothing is moved, so the pictures never disagree with it.
                if (sources == null) continue
                if (after != null && sources[kind] == after) { journal.delete(); continue }
            }
            putBackSwap(folder, kind, shown, incoming)
            // The record is put back only once the pictures are, and the journal goes only once both are.
            if (!settled(folder, kind, shown, incoming)) continue
            val before = ArtSource.entries.firstOrNull { it.key == parts.getOrNull(2) }
            val recorded = sources != null && run {
                if (before == null) sources.remove(kind)
                else sources[kind] = Entry(before, parts.getOrNull(3) == "true")
                write(folder, sources)
            }
            if (recorded) journal.delete()
        }
        for (kind in MediaKind.entries) if (!intent(folder, kind).exists()) leftAside(folder, kind)
    }

    /**
     * A picture of [kind] an earlier version left standing aside with no journal: nothing is lost and nothing is left
     * aside. The shown picture's name takes the one a swap stood aside, the picture shown in its place kept beside
     * under a free copy name; a picture a put-back stood aside goes beside under a free copy name.
     */
    private fun leftAside(folder: File, kind: MediaKind) {
        val main = File(folder, kind.name.lowercase())
        val free = { (listOf(ArtSource.EARLIER) + ArtSource.entries).map { copy(folder, kind, it) }
            .firstOrNull { !it.exists() } }
        val swapped = aside(folder, kind)
        if (swapped.isFile) {
            if (!main.exists()) move(swapped, main)
            else if (main.isFile) free()?.let { spare -> if (move(main, spare)) move(swapped, main) }
        }
        val back = backAside(folder, kind)
        if (back.isFile) {
            if (!main.exists()) move(back, main) else if (main.isFile) free()?.let { spare -> move(back, spare) }
        }
    }

    /** A swap of [kind] from [shown] to [incoming] that went through: [incoming]'s picture shown, [shown]'s beside. */
    private fun completed(folder: File, kind: MediaKind, shown: ArtSource, incoming: ArtSource): Boolean =
        shown != incoming && !standingAside(folder, kind) && File(folder, kind.name.lowercase()).isFile &&
            !copy(folder, kind, incoming).isFile && copy(folder, kind, shown).isFile

    /** One step of putting back a swap of [kind] from [shown] to [incoming], from whichever state it stands in. */
    private fun putBackSwap(folder: File, kind: MediaKind, shown: ArtSource, incoming: ArtSource) {
        val main = File(folder, kind.name.lowercase())
        val aside = aside(folder, kind)
        when {
            // Stopped in the swap itself: the shown picture stands aside.
            aside.isFile && !main.isFile -> move(aside, main)
            aside.isFile -> if (move(main, copy(folder, kind, incoming))) move(aside, main)
            // Stopped while being put back, or after the swap went through: finished the same way.
            backAside(folder, kind).isFile -> putBack(folder, kind, shown, incoming)
            !copy(folder, kind, incoming).isFile && copy(folder, kind, shown).isFile && main.isFile ->
                putBack(folder, kind, shown, incoming)
        }
    }

    /** [text] written to [file] and flushed to storage; false when it could not be. */
    private fun flushed(file: File, text: String): Boolean = try {
        java.io.FileOutputStream(file).use { out -> out.write(text.toByteArray(Charsets.UTF_8)); out.fd.sync() }
        true
    } catch (_: java.io.IOException) { false }

    private val LOCKS = java.util.concurrent.ConcurrentHashMap<String, Any>()

    /** A journal's record entry when there was none: two fields, so the entry after it is the fifth and sixth. */
    private const val NO_ENTRY = "-,-"

    /** Renames [from] over [to], replacing it; false when it could not. */
    fun move(from: File, to: File): Boolean = try {
        java.nio.file.Files.move(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING); true
    } catch (_: java.io.IOException) { false } catch (_: SecurityException) { false }
}

/**
 * What one Scrape press ended with, for the game view's line. [Saved.genres] is the separate genre import (435): the
 * line reports media and details only, and a saved scrape never implies its genres were stored.
 */
internal sealed interface ScrapeOutcome {
    /** Shared batch classification: failed/no-output publication cannot increment saved games. */
    val savedSuccessfully: Boolean get() = (this as? Saved)?.successful == true

    data class Saved(val files: Int, val details: Boolean,
        val genres: ScraperGenreOutcome = ScraperGenreOutcome.NotAttempted(ScraperGenreSkip.LEGACY_ROUTE),
        val failures: Int = 0,
        val mediaOffered: Boolean = false) : ScrapeOutcome {
        /** A batch success needs an acknowledged output and no refused local publication. */
        val successful: Boolean get() = failures == 0 && (files > 0 || details)
    }
    data object NoSystem : ScrapeOutcome
    data object NoFile : ScrapeOutcome
    data object BackgroundBusy : ScrapeOutcome
    data class Failed(val result: ScraperResult<*>) : ScrapeOutcome
}

/**
 * The first step of a scrape: what ScreenScraper has for the game, for the user to choose from, or why there is nothing.
 * A [Found] offer carries the [ScraperGenreScope] frozen for its own preview before the request (435); the old string
 * route has none and can never import genres.
 */
internal sealed interface ScrapeLookup {
    data class Found(val game: ScrapedGame,
        val genreScope: ScraperGenreScope = ScraperGenreScope.None(ScraperGenreSkip.LEGACY_ROUTE)) : ScrapeLookup
    data class Stopped(val outcome: ScrapeOutcome) : ScrapeLookup
}

/**
 * Scrapes one game (Doug, 2026-09-28: "the ability to just scrape that one game from the card"), in two steps so the user
 * chooses what to pull ("when we press scrape maybe we should have option on what they want to pull"): [lookup] reads the
 * game's file name and size from its folder and asks ScreenScraper, with the user's own login when one is kept, what it has;
 * [fetch] downloads only the chosen kinds into [ScrapedMedia]. The game file itself is only looked at, never opened or changed.
 * Blocking I/O; call it on an I/O dispatcher.
 *
 * Genres (435): the preview-aware [lookup] freezes the source scope of that exact canonical preview before its fingerprint
 * or request, and the offer carries it to the preview-aware [fetch], which imports the lookup's own observation only when
 * details were chosen. The string routes remain for existing callers and never import genres.
 *
 * [lookupStage] (Root C1) is a test-only stand-in for the string lookup inside the preview-aware [lookup]; null, the
 * production default, is the unchanged string [lookup]. It never replaces preparation, the scope or the fetch.
 */
internal class OneGameScrape(private val context: Context,
    private val credentials: ScraperLogin = ScraperLogin(context.applicationContext),
    private val genres: ScraperGenreImport = ScraperGenreImport.open(context),
    private val lookupStage: (suspend (String, (Long, Long) -> Unit) -> ScrapeLookup)? = null,
    private val expected: ScraperLogin.Observed? = null,
    private val requestStarted: () -> Unit = {}) {
    private val launches by lazy { GameLaunches.open(context.applicationContext) }
    private val fingerprints by lazy { FingerprintCache(java.io.File(context.filesDir, "fingerprints")) }

    /**
     * [lookup] for the canonical [game], with its source scope frozen first from the preview's own ID and identity
     * link; the scope is never taken from ScreenScraper's title or ID, nor refreshed after the answer. Any scope the
     * answer itself carries is discarded for the one prepared here. Cancellation after preparation stops before the
     * request.
     */
    suspend fun lookup(game: LibraryGamePreview, reading: (Long, Long) -> Unit = { _, _ -> }): ScrapeLookup {
        val scope = genres.prepare(game.gameId, game.identityLinkRevision)
        kotlin.coroutines.coroutineContext.ensureActive()
        val id = game.gameId.toString()
        return when (val found = lookupStage?.invoke(id, reading) ?: lookup(id, reading)) {
            is ScrapeLookup.Found -> ScrapeLookup.Found(found.game, scope)
            is ScrapeLookup.Stopped -> found
        }
    }

    /**
     * What ScreenScraper has for the game: asked by the file's fingerprints with its name beside them; ScreenScraper uses
     * the name when it does not have the checksums (hash-first matching, IMP-09.11). Reading the file for its fingerprints reports [reading] (bytes read,
     * of the file's size) and stops when the coroutine is cancelled; an unchanged file is never read twice.
     */
    suspend fun lookup(gameId: String, reading: (Long, Long) -> Unit = { _, _ -> }): ScrapeLookup {
        if (!ScreenScraperCredentials.available) {
            return ScrapeLookup.Stopped(ScrapeOutcome.Failed(ScraperResult.NotInThisBuild))
        }
        val signedIn = expected ?: credentials.artworkAccount()
        if (signedIn?.signedIn != true) {
            return ScrapeLookup.Stopped(ScrapeOutcome.Failed(ScraperResult.CredentialsUnavailable))
        }
        val source = launches.source(gameId) as? LaunchSource.Ready ?: return ScrapeLookup.Stopped(ScrapeOutcome.NoFile)
        val system = ScreenScraperSystems.of(source.platformId) ?: return ScrapeLookup.Stopped(ScrapeOutcome.NoSystem)
        val file = facts(source) ?: return ScrapeLookup.Stopped(ScrapeOutcome.NoFile)
        val job = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
        val fingerprint = if (RomFingerprint.byNameOnly(source.platformId.orEmpty())) null
            else fingerprint(source, file, reading) { job?.isActive == false }
        kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]?.let { if (!it.isActive) throw kotlinx.coroutines.CancellationException() }
        val answer = credentials.request(signedIn) { login ->
            if (login == null) ScraperResult.CredentialsUnavailable
            else {
                requestStarted()
                find(login, system, file.name, file.size, fingerprint)
            }
        }
        return when (answer) {
            is ScraperResult.Ok -> ScrapeLookup.Found(answer.value)
            else -> ScrapeLookup.Stopped(ScrapeOutcome.Failed(answer))
        }
    }

    private class Facts(val name: String, val size: Long?, val modified: Long?)

    companion object {
        /**
         * Tracks offered+selected vs actually downloaded media, validating format/dimensions via [MediaByteAdmission]
         * so error bodies, truncated images, or failed downloads always increment failures (INV-FA-17, INV-5D-11).
         */
        internal fun collectFetchedMedia(
            offered: Map<MediaKind, ScrapedFile>,
            selectedAllowed: Set<MediaKind>,
            canFit: (MediaKind, ScrapedFile) -> Boolean,
            download: (MediaKind, ScrapedFile) -> ByteArray?,
            acceptBytes: (MediaKind, ByteArray) -> Boolean,
        ): FetchedMediaBatch {
            val files = linkedMapOf<MediaKind, ByteArray>()
            var fetchFailures = 0
            for ((kind, file) in offered.filterKeys { it in selectedAllowed }) {
                if (!canFit(kind, file)) {
                    fetchFailures++
                    continue
                }
                val bytes = download(kind, file)
                if (bytes != null && MediaByteAdmission.isValid(kind, bytes) && acceptBytes(kind, bytes)) {
                    files[kind] = bytes
                } else {
                    fetchFailures++
                }
            }
            return FetchedMediaBatch(files, fetchFailures)
        }

        /**
         * One request, checksums and name together: ScreenScraper matches by the checksums and, when it does not have them,
         * by the name itself (proven against the live service, 2026-09-29), so "not found" means neither matched and asking
         * again by the name would only spend another request of the day's allowance.
         */
        fun find(login: ScraperLogin.Saved?, system: Int, name: String, size: Long?, fingerprint: Fingerprint?): ScraperResult<ScrapedGame> =
            ScreenScraperClient.game(login, system, name, size, fingerprint)
    }

    /**
     * [gameId]'s file fingerprints, from the cache when the file is unchanged (RetroAchievements matching, IMP-26.06);
     * null when it has no readable file. Blocking: the file is read whole the first time.
     */
    suspend fun fingerprint(gameId: String): Fingerprint? {
        val source = launches.source(gameId) as? LaunchSource.Ready ?: return null
        val file = facts(source) ?: return null
        return fingerprint(source, file, { _, _ -> }) { false }
    }

    /**
     * [gameId]'s file hashed as RetroAchievements identifies [console]'s games (RaHash, INV-802): without its header, or in
     * the Nintendo 64's big-endian order, or by the arcade file's name. Null when it has no readable file or no such hash.
     * Blocking: the file is read whole, at most [com.goldenageretro.launcher.keys.RaHash.MAX_BYTES].
     */
    suspend fun raHash(gameId: String, console: Int): String? {
        val source = launches.source(gameId) as? LaunchSource.Ready ?: return null
        val file = facts(source) ?: return null
        if (console == com.goldenageretro.launcher.keys.RaHash.ARCADE) return com.goldenageretro.launcher.keys.RaHash.arcade(file.name)
        val size = file.size ?: return null
        val uri = DocumentsContract.buildDocumentUriUsingTree(source.treeUri.toUri(), source.documentId)
        return try {
            if (console in com.goldenageretro.launcher.keys.RaHash.BOOT_SECTOR_CONSOLES) {
                // A disc's first sector, through the disc reader's bounded read of the image's start.
                val prefix = context.contentResolver.openInputStream(uri)?.use {
                    com.goldenageretro.launcher.keys.RaHash.prefix(it, com.goldenageretro.persistence.DiscGameCodes.PREFIX_BYTES)
                }
                prefix?.let { com.goldenageretro.launcher.keys.RaHash.bootSector(it, size) }
            } else com.goldenageretro.launcher.keys.RaHash.of(console, size) { context.contentResolver.openInputStream(uri) }
        } catch (_: java.io.IOException) { null } catch (_: SecurityException) { null }
    }

    /** The file's fingerprints, from the cache when the file is unchanged; null if it cannot be read or was cancelled. */
    private fun fingerprint(source: LaunchSource.Ready, file: Facts, reading: (Long, Long) -> Unit, cancelled: () -> Boolean): Fingerprint? {
        val size = file.size ?: return null
        val key = FingerprintCache.key(source.treeUri + "|" + source.documentId, size, file.modified ?: return null, file.name)
        fingerprints.get(key)?.let { return it }
        val uri = DocumentsContract.buildDocumentUriUsingTree(source.treeUri.toUri(), source.documentId)
        val found = try {
            context.contentResolver.openInputStream(uri)?.use { RomFingerprint.of(it, file.name, size, { n -> reading(n, size) }, cancelled) }
        } catch (_: java.io.IOException) { null } catch (_: SecurityException) { null }
        return found?.also { fingerprints.put(key, it) }
    }

    /**
     * Fetches selected offered media, validates every payload via [MediaByteAdmission], accounts extra budget only
     * after publication, and preserves `mediaOffered` so opt-out is never reported as provider absence (INV-FA-17, INV-5D-11).
     */
    fun fetch(gameId: String, game: ScrapedGame, kinds: Set<MediaKind>, details: Boolean): ScrapeOutcome {
        // Videos and manuals only while switched on and within their aggregate reserved budget (IMP-26.02, X07).
        val allowed = MediaExtras.allowed(context, kinds)
        var reservedExtraBytes = 0L
        var settled = false
        try {
            val batch = collectFetchedMedia(
                offered = game.media,
                selectedAllowed = allowed,
                canFit = { kind, file -> canDownload(kind, file) },
                download = { _, file -> ScreenScraperClient.download(file.url) },
                acceptBytes = { kind, bytes ->
                    if (kind !in MediaExtras.KINDS) {
                        true
                    } else {
                        val res = MediaExtras.tryReserve(context, bytes.size.toLong())
                        if (res >= 0L) {
                            reservedExtraBytes += res
                            true
                        } else {
                            false
                        }
                    }
                },
            )
            val kept = ScrapedMedia(context).saveAcknowledged(gameId, game, batch.files, details)
            MediaExtras.settle(reservedExtraBytes, kept.extraBytesDelta)
            settled = true
            return ScrapeOutcome.Saved(
                files = kept.files,
                details = kept.details,
                failures = kept.failures + batch.fetchFailures,
                mediaOffered = game.media.isNotEmpty(),
            )
        } finally {
            if (!settled && reservedExtraBytes > 0L) MediaExtras.release(reservedExtraBytes)
        }
    }

    /** Batch downloads revalidate the same credential owner per dispatch, without refreshing the selected account. */
    suspend fun fetchBound(gameId: String, offer: ScrapeLookup.Found, kinds: Set<MediaKind>,
        details: Boolean): ScrapeOutcome {
        val frozen = checkNotNull(expected)
        val allowed = MediaExtras.allowed(context, kinds)
        val files = linkedMapOf<MediaKind, ByteArray>()
        var fetchFailures = 0
        var reservedExtraBytes = 0L
        var settled = false
        try {
            for ((kind, file) in offer.game.media.filterKeys { it in allowed }) {
                val extra = kind in MediaExtras.KINDS
                if (!canDownload(kind, file)) {
                    fetchFailures++
                    continue
                }
                val downloaded = credentials.request(frozen) {
                    requestStarted()
                    ScraperResult.Ok(ScreenScraperClient.download(file.url))
                }
                if (downloaded !is ScraperResult.Ok) return ScrapeOutcome.Failed(downloaded)
                val bytes = downloaded.value
                val admitted = if (bytes == null || !MediaByteAdmission.isValid(kind, bytes)) {
                    false
                } else if (!extra) {
                    true
                } else {
                    val res = MediaExtras.tryReserve(context, bytes.size.toLong())
                    if (res >= 0L) {
                        reservedExtraBytes += res
                        true
                    } else {
                        false
                    }
                }
                if (admitted && bytes != null) {
                    files[kind] = bytes
                } else {
                    fetchFailures++
                }
            }
            if (launches.source(gameId) is LaunchSource.NotInLibrary) {
                MediaExtras.release(reservedExtraBytes)
                settled = true
                return ScrapeOutcome.Saved(
                    files = 0,
                    details = false,
                    genres = genres.import(offer, gameId, details),
                    failures = fetchFailures,
                    mediaOffered = offer.game.media.isNotEmpty(),
                )
            }
            val kept = ScrapedMedia(context).saveAcknowledged(
                gameId = gameId,
                game = offer.game,
                files = files,
                details = details,
            )
            MediaExtras.settle(reservedExtraBytes, kept.extraBytesDelta)
            settled = true
            return ScrapeOutcome.Saved(
                files = kept.files,
                details = kept.details,
                genres = genres.import(offer, gameId, details),
                failures = kept.failures + fetchFailures,
                mediaOffered = offer.game.media.isNotEmpty(),
            )
        } finally {
            if (!settled && reservedExtraBytes > 0L) MediaExtras.release(reservedExtraBytes)
        }
    }

    internal data class FetchedMediaBatch(val files: Map<MediaKind, ByteArray>, val fetchFailures: Int)

    private fun canDownload(kind: MediaKind, file: ScrapedFile): Boolean =
        (kind !in MediaExtras.KINDS || MediaExtras.fits(context, file.size ?: 0L)) &&
            com.goldenageretro.launcher.storage.StorageCare.roomFor(context, file.size ?: 0L)

    /** Whether a scrape of [game] would add genres it lacks (INV-777); see [ScraperGenreImport.lacksGenres]. */
    suspend fun lacksGenres(game: LibraryGamePreview): Boolean = genres.lacksGenres(game.gameId, game.identityLinkRevision)

    /**
     * Only [offer]'s genres, under the scope frozen at its lookup (INV-777): for a game that already has art, so nothing
     * is downloaded and no media or details are written. Its outcome saves no files and no details.
     */
    suspend fun genresOnly(gameId: String, offer: ScrapeLookup.Found): ScrapeOutcome =
        ScrapeOutcome.Saved(0, false, genres.import(offer, gameId, details = true))

    /**
     * [fetch] of [offer]'s media exactly as before, then its genres under the scope frozen at its lookup. The media
     * outcome stands on its own; the genre outcome is only Durable when the facade acknowledged it.
     */
    suspend fun fetch(gameId: String, offer: ScrapeLookup.Found, kinds: Set<MediaKind>, details: Boolean): ScrapeOutcome {
        val media = fetch(gameId, offer.game, kinds, details)
        return if (media is ScrapeOutcome.Saved) media.copy(genres = genres.import(offer, gameId, details)) else media
    }

    private fun facts(source: LaunchSource.Ready): Facts? = try {
        val uri = DocumentsContract.buildDocumentUriUsingTree(source.treeUri.toUri(), source.documentId)
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { row ->
            if (!row.moveToFirst()) null
            else row.getString(0)?.let { Facts(it, if (row.isNull(1)) null else row.getLong(1), if (row.isNull(2)) null else row.getLong(2)) }
        }
    } catch (_: Exception) { null }
}

/**
 * What the user last chose to pull, remembered on this device so the chooser starts from it (automatic persistence: no Save).
 * The first time, everything is chosen. Written beside and renamed over.
 */
internal class ScrapeChoice(context: Context) {
    private val app = context.applicationContext
    private val file = File(context.filesDir, "scrape-choice")

    data class Choice(val kinds: Set<MediaKind>, val details: Boolean)

    fun read(): Choice = effective(try {
        val bytes = try {
            KeptAtomicFile(file).readFully()
        } catch (_: java.io.FileNotFoundException) { null }
        bytes?.toString(Charsets.UTF_8)?.let { text ->
            val parts = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            Choice(parts.mapNotNull { name -> MediaKind.entries.firstOrNull { it.name == name } }.toSet(), DETAILS in parts)
        }
    } catch (_: java.io.IOException) { null } ?: Choice(FIRST, true), MediaExtras.on(app))

    /** Keeps [choice]; false when it could not be written, so the chooser can say so. */
    fun save(choice: Choice): Boolean = BackupFileWrites.changing {
        // One writer at a time, the chooser's or a backup's restore, and read back, so "kept" names these bytes (15's
        // sweep).
        synchronized(LOCK) {
            val text = (choice.kinds.map { it.name } + listOfNotNull(DETAILS.takeIf { choice.details }))
                .joinToString(",")
            val bytes = text.toByteArray(Charsets.UTF_8)
            val saved = try {
                val target = KeptAtomicFile(file)
                val out = target.startWrite()
                try {
                    out.write(bytes)
                    out.flush()
                    target.finishWrite(out)
                    true
                } catch (e: java.io.IOException) {
                    target.failWrite(out)
                    false
                }
            } catch (_: java.io.IOException) { false }
            // The rename went through: a read-back that cannot run now says nothing against these bytes, never "not
            // kept" over a choice on storage (the inventory sweep after Codex's seventeenth re-audit); other bytes read
            // back are not kept.
            saved && try { file.readText() == text } catch (_: java.io.IOException) { true }
        }
    }

    internal companion object {
        private const val DETAILS = "DETAILS"
        private val LOCK = Any()

        /** A kept choice's text when every part is a kind or the details mark; null otherwise (a restore check). */
        fun parse(text: String): Choice? {
            val parts = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.any { part -> part != DETAILS && MediaKind.entries.none { it.name == part } }) return null
            return Choice(MediaKind.entries.filter { it.name in parts }.toSet(), DETAILS in parts)
        }

        /** The first choice: every kind but videos and manuals, which take the most space (INV-649). */
        val FIRST: Set<MediaKind> = MediaKind.entries.toSet() - MediaExtras.KINDS

        /**
         * Videos and manuals count as chosen only once the person has ticked one in the chooser, which records it
         * ([MediaExtras.on]); a choice kept before then, which held every kind by default, never brings them (INV-649).
         */
        fun effective(choice: Choice, extrasChosen: Boolean): Choice =
            if (extrasChosen) choice else choice.copy(kinds = choice.kinds - MediaExtras.KINDS)
    }
}

/**
 * Bounded format, header-structure, and dimension validation for external media payloads before disk publication
 * (`INV-5D-11`). Rejects HTML/JSON/text error bodies, truncated headers, zero-dimension images, and oversized bitmaps
 * on both host JVM tests and Android devices.
 */
internal object MediaByteAdmission {
    private const val MAX_IMAGE_SIDE = 8192
    private const val MAX_IMAGE_PIXELS = 40_000_000L

    fun isValid(kind: MediaKind, bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        return when (kind) {
            MediaKind.MANUAL -> isValidPdf(bytes)
            MediaKind.VIDEO -> isValidVideo(bytes)
            else -> isValidImage(bytes)
        }
    }

    private fun isValidImage(bytes: ByteArray): Boolean {
        val dims = parsePngDimensions(bytes)
            ?: parseJpegDimensions(bytes)
            ?: parseWebpDimensions(bytes)
            ?: return false
        if (!dimensionsAllowed(dims.first, dims.second)) return false
        // When running on Android (non-mocked BitmapFactory), also verify platform bounds decoding agrees.
        val platformCheck = try {
            val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (opts.outWidth == 0 && opts.outHeight == 0 && opts.outMimeType == null) {
                true
            } else {
                dimensionsAllowed(opts.outWidth, opts.outHeight)
            }
        } catch (e: RuntimeException) {
            e.message?.contains("not mocked", ignoreCase = true) == true
        }
        return platformCheck
    }

    private fun dimensionsAllowed(width: Int, height: Int): Boolean =
        width in 1..MAX_IMAGE_SIDE && height in 1..MAX_IMAGE_SIDE && width.toLong() * height.toLong() <= MAX_IMAGE_PIXELS

    private fun parsePngDimensions(b: ByteArray): Pair<Int, Int>? {
        if (b.size < 33) return null
        if (b[0] != 0x89.toByte() || b[1] != 0x50.toByte() || b[2] != 0x4E.toByte() || b[3] != 0x47.toByte() ||
            b[4] != 0x0D.toByte() || b[5] != 0x0A.toByte() || b[6] != 0x1A.toByte() || b[7] != 0x0A.toByte()
        ) return null
        val ihdrLen = be32(b, 8)
        if (ihdrLen != 13 || b[12] != 'I'.code.toByte() || b[13] != 'H'.code.toByte() ||
            b[14] != 'D'.code.toByte() || b[15] != 'R'.code.toByte()
        ) return null
        val width = be32(b, 16)
        val height = be32(b, 20)
        return width to height
    }

    private fun parseJpegDimensions(b: ByteArray): Pair<Int, Int>? {
        if (b.size < 16 || b[0] != 0xFF.toByte() || b[1] != 0xD8.toByte() || b[2] != 0xFF.toByte()) return null
        var pos = 2
        while (pos + 4 <= b.size) {
            while (pos < b.size && b[pos] != 0xFF.toByte()) pos++
            while (pos < b.size && b[pos] == 0xFF.toByte()) pos++
            if (pos >= b.size) return null
            val marker = b[pos++].toInt() and 0xFF
            if (marker == 0xD9 || marker == 0xDA) return null
            if (marker == 0x01 || marker in 0xD0..0xD8) continue
            if (pos + 2 > b.size) return null
            val segLen = ((b[pos].toInt() and 0xFF) shl 8) or (b[pos + 1].toInt() and 0xFF)
            if (segLen < 2 || pos + segLen > b.size) return null
            val isSof = marker in 0xC0..0xC3 || marker in 0xC5..0xC7 || marker in 0xC9..0xCB || marker in 0xCD..0xCF
            if (isSof) {
                if (segLen < 7) return null
                val height = ((b[pos + 3].toInt() and 0xFF) shl 8) or (b[pos + 4].toInt() and 0xFF)
                val width = ((b[pos + 5].toInt() and 0xFF) shl 8) or (b[pos + 6].toInt() and 0xFF)
                return width to height
            }
            pos += segLen
        }
        return null
    }

    private fun parseWebpDimensions(b: ByteArray): Pair<Int, Int>? {
        if (b.size < 30) return null
        if (b[0] != 'R'.code.toByte() || b[1] != 'I'.code.toByte() || b[2] != 'F'.code.toByte() || b[3] != 'F'.code.toByte()) return null
        if (b[8] != 'W'.code.toByte() || b[9] != 'E'.code.toByte() || b[10] != 'B'.code.toByte() || b[11] != 'P'.code.toByte()) return null
        val chunk = String(b, 12, 4, Charsets.US_ASCII)
        return when (chunk) {
            "VP8 " -> {
                if (b[23] != 0x9D.toByte() || b[24] != 0x01.toByte() || b[25] != 0x2A.toByte()) null
                else {
                    val width = ((b[26].toInt() and 0xFF) or ((b[27].toInt() and 0xFF) shl 8)) and 0x3FFF
                    val height = ((b[28].toInt() and 0xFF) or ((b[29].toInt() and 0xFF) shl 8)) and 0x3FFF
                    width to height
                }
            }
            "VP8L" -> {
                if (b[20] != 0x2F.toByte()) null
                else {
                    val bits = le32(b, 21)
                    ((bits and 0x3FFF) + 1) to (((bits ushr 14) and 0x3FFF) + 1)
                }
            }
            "VP8X" -> {
                val width = ((b[24].toInt() and 0xFF) or ((b[25].toInt() and 0xFF) shl 8) or ((b[26].toInt() and 0xFF) shl 16)) + 1
                val height = ((b[27].toInt() and 0xFF) or ((b[28].toInt() and 0xFF) shl 8) or ((b[29].toInt() and 0xFF) shl 16)) + 1
                width to height
            }
            else -> null
        }
    }

    private fun isValidPdf(b: ByteArray): Boolean {
        if (b.size < 64) return false
        if (b[0] != '%'.code.toByte() || b[1] != 'P'.code.toByte() || b[2] != 'D'.code.toByte() ||
            b[3] != 'F'.code.toByte() || b[4] != '-'.code.toByte() ||
            (b[5] != '1'.code.toByte() && b[5] != '2'.code.toByte()) || b[6] != '.'.code.toByte()
        ) return false
        val tailStart = (b.size - 2048).coerceAtLeast(0)
        val tail = String(b, tailStart, b.size - tailStart, Charsets.ISO_8859_1)
        if (!tail.contains("%%EOF")) return false
        // Bounded structural scan (first 64 KiB + last 64 KiB) for PDF object & page/catalog structure (N11).
        val headLen = b.size.coerceAtMost(65536)
        val head = String(b, 0, headLen, Charsets.ISO_8859_1)
        val endStart = (b.size - 65536).coerceAtLeast(0)
        val end = if (endStart == 0) head else String(b, endStart, b.size - endStart, Charsets.ISO_8859_1)
        val hasObj = (head.contains("obj") && head.contains("endobj")) || (end.contains("obj") && end.contains("endobj"))
        val hasPages = head.contains("/Page") || end.contains("/Page") || head.contains("/Root") || end.contains("/Root")
        return hasObj && hasPages
    }

    private fun isValidVideo(b: ByteArray): Boolean {
        if (b.size < 64) return false
        return isValidMp4(b) || isValidWebm(b) || isValidAvi(b) || isValidOgg(b)
    }

    private fun isValidMp4(b: ByteArray): Boolean {
        if (b.size < 64) return false
        if (b[4] != 'f'.code.toByte() || b[5] != 't'.code.toByte() || b[6] != 'y'.code.toByte() || b[7] != 'p'.code.toByte()) {
            return false
        }
        var pos = 0L
        var boxes = 0
        var hasFtyp = false
        var hasMoovWithTrack = false
        var hasMdatPayload = false
        while (pos + 8 <= b.size && boxes < 256) {
            boxes++
            val p = pos.toInt()
            val rawSize = be32(b, p).toLong() and 0xFFFFFFFFL
            val type = String(b, p + 4, 4, Charsets.US_ASCII)
            val headerLen: Long
            val boxSize: Long
            when (rawSize) {
                0L -> { headerLen = 8L; boxSize = b.size.toLong() - pos }
                1L -> {
                    if (pos + 16 > b.size) return false
                    headerLen = 16L
                    boxSize = be64(b, p + 8)
                }
                else -> { headerLen = 8L; boxSize = rawSize }
            }
            if (boxSize < headerLen || pos + boxSize > b.size.toLong()) return false
            when (type) {
                "ftyp" -> if (boxSize >= 12L) hasFtyp = true
                "moov" -> {
                    val contentStart = (pos + headerLen).toInt()
                    val contentEnd = (pos + boxSize).toInt()
                    if (containsAscii(b, contentStart, contentEnd, "mvhd") || containsAscii(b, contentStart, contentEnd, "trak")) {
                        hasMoovWithTrack = true
                    }
                }
                "mdat" -> if (boxSize > headerLen) hasMdatPayload = true
            }
            pos += boxSize
        }
        return hasFtyp && hasMoovWithTrack && hasMdatPayload
    }

    private fun isValidWebm(b: ByteArray): Boolean {
        if (b[0] != 0x1A.toByte() || b[1] != 0x45.toByte() || b[2] != 0xDF.toByte() || b[3] != 0xA3.toByte()) return false
        val scanLimit = b.size.coerceAtMost(65536)
        val hasSegment = containsBytes(b, 4, scanLimit, byteArrayOf(0x18, 0x53, 0x80.toByte(), 0x67))
        val hasTracksOrCluster = containsBytes(b, 4, scanLimit, byteArrayOf(0x16, 0x54, 0xAE.toByte(), 0x6B)) ||
            containsBytes(b, 4, scanLimit, byteArrayOf(0x1F, 0x43, 0xB6.toByte(), 0x75))
        return hasSegment && hasTracksOrCluster
    }

    private fun isValidAvi(b: ByteArray): Boolean {
        if (b[0] != 'R'.code.toByte() || b[1] != 'I'.code.toByte() || b[2] != 'F'.code.toByte() || b[3] != 'F'.code.toByte()) return false
        if (b[8] != 'A'.code.toByte() || b[9] != 'V'.code.toByte() || b[10] != 'I'.code.toByte() || b[11] != ' '.code.toByte()) return false
        val scanLimit = b.size.coerceAtMost(65536)
        return containsAscii(b, 12, scanLimit, "hdrl") && containsAscii(b, 12, b.size, "movi")
    }

    private fun isValidOgg(b: ByteArray): Boolean {
        if (b[0] != 'O'.code.toByte() || b[1] != 'g'.code.toByte() || b[2] != 'g'.code.toByte() || b[3] != 'S'.code.toByte()) return false
        return containsAscii(b, 27, b.size.coerceAtMost(65536), "OggS")
    }

    private fun containsAscii(b: ByteArray, start: Int, end: Int, needle: String): Boolean =
        containsBytes(b, start, end, needle.toByteArray(Charsets.US_ASCII))

    private fun containsBytes(b: ByteArray, start: Int, end: Int, needle: ByteArray): Boolean {
        val last = end - needle.size
        if (start < 0 || last < start) return false
        outer@ for (i in start..last) {
            for (j in needle.indices) {
                if (b[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }

    private fun be64(b: ByteArray, offset: Int): Long =
        ((be32(b, offset).toLong() and 0xFFFFFFFFL) shl 32) or (be32(b, offset + 4).toLong() and 0xFFFFFFFFL)

    private fun be32(b: ByteArray, offset: Int): Int =
        ((b[offset].toInt() and 0xFF) shl 24) or
            ((b[offset + 1].toInt() and 0xFF) shl 16) or
            ((b[offset + 2].toInt() and 0xFF) shl 8) or
            (b[offset + 3].toInt() and 0xFF)

    private fun le32(b: ByteArray, offset: Int): Int =
        (b[offset].toInt() and 0xFF) or
            ((b[offset + 1].toInt() and 0xFF) shl 8) or
            ((b[offset + 2].toInt() and 0xFF) shl 16) or
            ((b[offset + 3].toInt() and 0xFF) shl 24)
}
