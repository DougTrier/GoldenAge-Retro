/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.core.graphics.get
import com.goldenageretro.launcher.backup.BackupFileWrites
import com.goldenageretro.launcher.storage.WholeJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

/** Why a picture was not made the game's cover. */
internal enum class CoverRefusal { Unreadable, TooLarge, TooManyPixels, NotAPicture, NoRoom, NotSaved,
    /** An overlay with nothing see-through, which would hide the cover it is drawn over (IMP-32.09, INV-694). */
    NoSeeThrough }

/**
 * A game's details as the person edited them by hand (IMP-32.04): a title, a description and a cover from a picture on
 * the device. Kept in Goldenage's own storage, one folder per game under `edited`, apart from downloaded art: a scrape,
 * free art, an ES-DE import or Storage's Remove never writes or removes it (INV-684). Shown before everything else
 * (INV-684, [overlay]). The game's file and the picture's source are only read (INV-195).
 *
 * The cover is decoded once by Android's own decoder within the limits below, upright from its EXIF orientation, and
 * kept re-encoded at display size, never as the original bytes: the photo's location and other EXIF data are not kept,
 * and the source can be moved or deleted afterwards (INV-685).
 */
internal class GameEdits(context: Context) {
    private val root = File(context.applicationContext.filesDir, ROOT)
    private val app = context.applicationContext

    /** [gameId]'s details file as written: none, its JSON, or one that cannot be read (15's sweep). */
    private fun details(gameId: String): Pair<Boolean, JSONObject?> {
        val file = File(folder(gameId), DETAILS)
        if (!file.exists()) return true to null
        return try {
            if (file.length() > MAX_DETAILS_BYTES) false to null else {
                val json = WholeJson.obj(file.readText(Charsets.UTF_8))
                val typed = listOf(TITLE, DESCRIPTION).all { !json.has(it) || json.opt(it) is String }
                if (typed) true to json else false to null
            }
        } catch (_: IOException) { false to null } catch (_: org.json.JSONException) { false to null }
    }

    /** Folder names under `edited` that exist right now, to skip per-game `stat()` calls during bulk title search. */
    fun editedFolderSet(): Set<String> = root.list()?.toHashSet().orEmpty()

    /** Lightweight stamp covering folder count and details timestamps so edits stay synced with the title cache. */
    fun editStamp(): String {
        val children = root.listFiles() ?: return "${root.lastModified()}:0:0"
        var maxMod = root.lastModified()
        var sumMod = 0L
        for (child in children) {
            val childMod = child.lastModified()
            if (childMod > maxMod) maxMod = childMod
            sumMod += childMod
            val detailsFile = File(child, DETAILS)
            if (detailsFile.exists()) {
                val detMod = detailsFile.lastModified()
                if (detMod > maxMod) maxMod = detMod
                sumMod += detMod
            }
        }
        return "${children.size}:$maxMod:$sumMod"
    }

    /** The person's edited title for [gameId] alone, without stat'ing the cover file. */
    fun readTitle(gameId: String): String? {
        val folder = folder(gameId).takeIf { it.isDirectory } ?: return null
        val file = File(folder, DETAILS)
        if (!file.exists()) return null
        return details(gameId).second?.optString(TITLE)?.takeIf { it.isNotBlank() }?.let(::cleanTitle)
    }

    /** The person's own details for [gameId] as media to show above all others; null when there are none. */
    fun media(gameId: String): GameMedia? {
        val folder = folder(gameId).takeIf { it.isDirectory } ?: return null
        val details = details(gameId).second
        fun text(key: String) = details?.optString(key)?.takeIf { it.isNotBlank() }
        val cover = File(folder, COVER).takeIf { it.isFile && it.length() > 0 }?.let(Uri::fromFile)
        return GameMedia(text(TITLE)?.let(::cleanTitle), text(DESCRIPTION)?.let(::cleanDescription), null, null, cover,
            cover?.let { mapOf(MediaKind.BOX to it) }.orEmpty(), ownCover = cover).takeUnless { it.isEmpty }
    }

    /**
     * Keeps [title] and [description] for [gameId] as they are cleaned ([cleanTitle], [cleanDescription]); a null or
     * blank one means the game has no own value there, and the found one shows again. True once it is on storage.
     */
    fun saveText(gameId: String, title: String?, description: String?): Boolean = BackupFileWrites.changing {
        synchronized(LOCK) {
            val shownTitle = title?.let(::cleanTitle)
            val shownDescription = description?.let(::cleanDescription)
            val folder = folder(gameId)
            val target = File(folder, DETAILS)
            if (shownTitle == null && shownDescription == null) return@changing !target.exists() || target.delete()
            folder.mkdirs()
            val json = JSONObject().put("schema", 1)
            shownTitle?.let { json.put(TITLE, it) }
            shownDescription?.let { json.put(DESCRIPTION, it) }
            replace(target, json.toString().toByteArray(Charsets.UTF_8))
        }
    }

    /**
     * Keeps [title] for [gameId] with the description already kept, read under the same lock as the write, so a
     * description saved meanwhile is never put back to an older one (baseline 1095). True once it is on storage.
     */
    fun saveTitle(gameId: String, title: String?): Boolean = synchronized(LOCK) {
        // A details file that cannot be read is never written over by a change to its title alone.
        details(gameId).first && saveText(gameId, title, media(gameId)?.description)
    }

    /** Makes the picture at [uri] the cover of [gameId]; null when it was kept, else why not. */
    fun importCover(gameId: String, uri: Uri): CoverRefusal? {
        val stream = try { app.contentResolver.openInputStream(uri) } catch (_: IOException) { null } catch (_: SecurityException) { null }
            ?: return CoverRefusal.Unreadable
        val bytes = try { stream.use { bounded(it) } } catch (_: IOException) { return CoverRefusal.Unreadable }
            ?: return CoverRefusal.TooLarge
        return storeCover(gameId, bytes)
    }

    /** [importCover] for bytes already read. */
    fun storeCover(gameId: String, bytes: ByteArray): CoverRefusal? {
        val encoded = when (val made = coverBytes(bytes)) {
            is CoverMade.Refused -> return made.refusal
            is CoverMade.Ready -> made.bytes
        }
        if (!com.goldenageretro.launcher.storage.StorageCare.roomFor(app, encoded.size * 2L)) return CoverRefusal.NoRoom
        return BackupFileWrites.changing {
            synchronized(LOCK) {
                val folder = folder(gameId).apply { mkdirs() }
                if (replace(File(folder, COVER), encoded)) null else CoverRefusal.NotSaved
            }
        }
    }

    /**
     * Makes [bytes] [gameId]'s own cover overlay (IMP-32.09): a frame such as a cartridge or a case, drawn over its cover
     * before any platform's (INV-695). Kept only as a re-encoded PNG with its transparency, and refused when nothing in
     * it is see-through (INV-694). Null when it was kept, else why not.
     */
    fun storeOverlay(gameId: String, bytes: ByteArray): CoverRefusal? {
        val encoded = when (val made = coverBytes(bytes, overlay = true)) {
            is CoverMade.Refused -> return made.refusal
            is CoverMade.Ready -> made.bytes
        }
        if (!com.goldenageretro.launcher.storage.StorageCare.roomFor(app, encoded.size * 2L)) return CoverRefusal.NoRoom
        return BackupFileWrites.changing {
            synchronized(LOCK) {
                val folder = folder(gameId).apply { mkdirs() }
                if (replace(File(folder, OVERLAY), encoded)) null else CoverRefusal.NotSaved
            }
        }
    }

    /** Takes [gameId]'s own overlay away, so its platform's shows again, if any; true when none is left. */
    fun removeOverlay(gameId: String): Boolean = BackupFileWrites.changing {
        synchronized(LOCK) { File(folder(gameId), OVERLAY).let { !it.exists() || it.delete() } }
    }

    /** [gameId]'s own overlay file, a PNG; null when it has none. */
    fun overlayFile(gameId: String): File? = File(folder(gameId), OVERLAY).takeIf { it.isFile && it.length() in 1..MAX_FILE }

    /** [gameId]'s own overlay as stored, for a backup; null when it has none. */
    fun overlayBytes(gameId: String): ByteArray? = overlayFile(gameId)
        ?.let { file -> try { file.inputStream().use(::bounded) } catch (_: IOException) { null } }

    /** Takes [gameId]'s own cover away, so the found one shows again; true when none is left. */
    fun removeCover(gameId: String): Boolean = BackupFileWrites.changing {
        synchronized(LOCK) { File(folder(gameId), COVER).let { !it.exists() || it.delete() } }
    }

    /** The games with edits kept here, by game ID: each folder's name is its game's ID ([folderName]). */
    fun editedGames(): List<String> = (root.listFiles() ?: emptyArray()).filter { it.isDirectory }.map { it.name }.sorted()

    /** [gameId]'s kept cover as stored (already re-encoded, INV-685), at most [MAX_FILE] bytes; null when there is none. */
    fun coverBytes(gameId: String): ByteArray? = File(folder(gameId), COVER).takeIf { it.isFile && it.length() in 1..MAX_FILE }
        ?.let { file -> try { file.inputStream().use(::bounded) } catch (_: IOException) { null } }

    /** What a backup carries of one game's edits: its text as shown, and its cover and overlay as stored. */
    class Kept(val title: String?, val description: String?, val cover: ByteArray?, val overlay: ByteArray?)

    /**
     * The games a backup reads edits for: none when no edit was ever kept, and [IOException] when the folder of edits
     * is there but cannot be listed, never read as none (Codex release re-audit 16, finding 16-04).
     */
    fun editedGamesForBackup(): List<String> {
        if (!root.exists()) return emptyList()
        val folders = root.listFiles() ?: throw IOException("The games' own edits could not be listed")
        return folders.filter { it.isDirectory }.map { it.name }.sorted()
    }

    /**
     * [gameId]'s edits for a backup, read strictly and under the editor's lock (16-04): a details file, cover or
     * overlay that is there but cannot be read whole is an [IOException], so a backup or the copy kept before a
     * restore fails rather than recording the game as having no edits. A missing or empty one is none, as it is shown.
     * Null when the game has none.
     *
     * Each picture's SHA-256 is read first without holding its bytes, and given to [admit] with its size before any
     * are held: [admit] answers with the bytes when that picture is already held (the same picture used by the look,
     * another game, or this game's cover and overlay alike), which are then carried as they are, and otherwise counts
     * the size against what the backup can hold, refusing past it (Codex release re-audit 18, finding 18-01, and 19,
     * finding 19-01: a picture used twice is never counted twice, whatever order the games come in).
     */
    fun backup(gameId: String, admit: (hash: String, size: Long) -> ByteArray? = { _, _ -> null }): Kept? =
        synchronized(LOCK) {
        val folder = folder(gameId).takeIf { it.isDirectory } ?: return@synchronized null
        val (readable, details) = details(gameId)
        if (!readable) throw IOException("A game's own details could not be read")
        fun text(key: String) = details?.optString(key)?.takeIf { it.isNotBlank() }
        // This game's cover and overlay may be one picture: read once, never counted twice.
        val read = HashMap<String, ByteArray>()
        val take = { hash: String, size: Long -> read[hash] ?: admit(hash, size) }
        val kept = Kept(text(TITLE)?.let(::cleanTitle), text(DESCRIPTION)?.let(::cleanDescription),
            stored(File(folder, COVER), take, read), stored(File(folder, OVERLAY), take, read))
        kept.takeIf { it.title != null || it.description != null || it.cover != null || it.overlay != null }
    }

    /**
     * [file]'s bytes; null when it is missing or empty; [IOException] when it is there but cannot be read whole. Its
     * SHA-256 and size go to [admit] before a byte is held (see [backup]); bytes read are kept in [read] by that hash.
     * Read under the editor's lock, so what is read is what was hashed; anything else is never carried as that picture.
     */
    private fun stored(file: File, admit: (String, Long) -> ByteArray?,
        read: MutableMap<String, ByteArray>): ByteArray? {
        if (!file.exists() || (file.isFile && file.length() == 0L)) return null
        if (!file.isFile || file.length() > MAX_FILE) throw IOException("${file.name} cannot be read whole")
        val size = file.length()
        val hash = file.inputStream().use(::digest) ?: throw IOException("${file.name} cannot be read whole")
        admit(hash, size)?.let { return it }
        val bytes = file.inputStream().use(::bounded) ?: throw IOException("${file.name} cannot be read whole")
        if (bytes.size.toLong() != size || sha256(bytes) != hash) throw IOException("${file.name} changed while read")
        read[hash] = bytes
        return bytes
    }

    /**
     * Sets what a backup names for [gameId] and keeps what it does not (INV-688): a title, a description or a cover the
     * backup leaves out stays as this device has it. Nothing from a backup is trusted as it is (INV-689): its text is
     * cleaned again and its cover decoded and written anew within the same limits as a picked picture. True when
     * everything named was kept.
     */
    fun restore(gameId: String, title: String?, description: String?, cover: ByteArray?, overlay: ByteArray? = null): Boolean {
        // The read and the write are one step with the editor's (15's sweep), and a details file that cannot be read is
        // never written over by a backup that names only part of it.
        val text = if (title == null && description == null) true else synchronized(LOCK) {
            val before = media(gameId)
            val partial = title == null || description == null
            (!partial || details(gameId).first) &&
                saveText(gameId, title?.let(::cleanTitle) ?: before?.title,
                    description?.let(::cleanDescription) ?: before?.description)
        }
        val picture = cover == null || storeCover(gameId, cover) == null
        // An overlay from a backup meets the same rules as a picked one (INV-694).
        val frame = overlay == null || storeOverlay(gameId, overlay) == null
        return text && picture && frame
    }

    private fun folder(gameId: String) = File(root, folderName(gameId))

    private fun replace(target: File, bytes: ByteArray): Boolean {
        var next: File? = null
        return try {
            val owned = File.createTempFile("${target.name}.", ".next", target.parentFile)
            next = owned
            FileOutputStream(owned).use { stream -> stream.write(bytes); stream.fd.sync() }
            owned.renameTo(target)
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        } finally {
            next?.delete()
        }
    }

    internal sealed interface CoverMade {
        class Ready(val bytes: ByteArray) : CoverMade
        class Refused(val refusal: CoverRefusal) : CoverMade
    }

    internal companion object {
        const val ROOT = "edited"
        private const val DETAILS = "details.json"
        private const val COVER = "cover"
        private const val OVERLAY = "overlay"
        /** The least share of an overlay that must be see-through for the cover under it to show (INV-694). */
        private const val MIN_SEE_THROUGH = 0.1
        private const val TITLE = "title"
        private const val DESCRIPTION = "description"
        const val MAX_TITLE = 300
        const val MAX_DESCRIPTION = 8_000
        private const val MAX_DETAILS_BYTES = 64L * 1024
        /** The longest side a kept cover has: sharp on the game view, small on storage. */
        const val COVER_SIDE = 1_600
        const val MAX_FILE = 32L * 1024 * 1024
        private const val MAX_SIDE = 8_192
        private const val MAX_PIXELS = 40_000_000L
        private val LOCK = Any()

        fun folderName(gameId: String) = gameId.filter { it.isLetterOrDigit() || it == '-' }

        /** [gameId]'s folder in the app's own files. */
        fun folder(context: Context, gameId: String) = File(File(context.filesDir, ROOT), folderName(gameId))

        /**
         * The person's edits shown above [found] (INV-684): their title, description and cover where they set one;
         * everything else, and every other kind of media, as found. The card shows their cover in every cover style.
         */
        fun overlay(edit: GameMedia?, found: GameMedia?): GameMedia? = when {
            edit == null -> found
            found == null -> edit
            else -> GameMedia(edit.title ?: found.title, edit.description ?: found.description, found.year, found.publisher,
                edit.image ?: found.image, found.kinds + edit.kinds, ownCover = edit.ownCover ?: found.ownCover,
                genre = edit.genre ?: found.genre)
        }

        /**
         * A title as kept: one line, without control or bidirectional embedding, override and isolate characters, which
         * make text display differently from what it holds (Trojan Source, INV-686); spaces run together; at most
         * [MAX_TITLE] characters, never splitting one. Null when nothing is left.
         */
        fun cleanTitle(raw: String): String? =
            limit(strip(raw.replace(Regex("[\\r\\n\\t]+"), " ")).replace(Regex(" {2,}"), " ").trim(), MAX_TITLE)
                .trim().takeIf { it.isNotEmpty() }

        /** A description as kept: [cleanTitle]'s rules, keeping its lines (any line ending becomes `\n`), at most [MAX_DESCRIPTION]. */
        fun cleanDescription(raw: String): String? =
            limit(strip(raw.replace("\r\n", "\n").replace('\r', '\n').replace('\t', ' ')).trim(), MAX_DESCRIPTION)
                .trim().takeIf { it.isNotEmpty() }

        private fun strip(text: String): String = buildString(text.length) {
            for (c in text) if (c == '\n' || !(c.isISOControl() || c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069')) append(c)
        }

        private fun limit(text: String, max: Int): String {
            if (text.length <= max) return text
            val end = if (Character.isHighSurrogate(text[max - 1])) max - 1 else max
            return text.substring(0, end)
        }

        /** The SHA-256 of at most [MAX_FILE] bytes, as lowercase hex, holding none; null when there are more. */
        fun digest(input: InputStream): String? {
            val sha = java.security.MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_FILE) return null
                sha.update(buffer, 0, read)
            }
            return sha.digest().joinToString("") { "%02x".format(it) }
        }

        /** The SHA-256 of [bytes], as lowercase hex, as a backup names a picture. */
        fun sha256(bytes: ByteArray): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        /** Reads at most [MAX_FILE] bytes; null when there are more. */
        fun bounded(input: InputStream): ByteArray? {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_FILE) return null
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }

        /**
         * The cover to keep from a picture's [bytes] (INV-685): its size read first and refused past the limits before
         * any pixels are decoded; then decoded by Android at no more than [COVER_SIDE], upright, and written anew as
         * JPEG, or PNG when it has transparency, so none of the source file's metadata is carried over.
         */
        fun coverBytes(bytes: ByteArray, overlay: Boolean = false): CoverMade {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return CoverMade.Refused(CoverRefusal.NotAPicture)
            if (bounds.outWidth > MAX_SIDE || bounds.outHeight > MAX_SIDE ||
                bounds.outWidth.toLong() * bounds.outHeight > MAX_PIXELS) return CoverMade.Refused(CoverRefusal.TooManyPixels)
            val bitmap = try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                    val scale = minOf(1f, COVER_SIDE.toFloat() / maxOf(info.size.width, info.size.height))
                    decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1),
                        (info.size.height * scale).toInt().coerceAtLeast(1))
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } catch (_: IOException) { return CoverMade.Refused(CoverRefusal.NotAPicture) }
              catch (_: IllegalArgumentException) { return CoverMade.Refused(CoverRefusal.NotAPicture) }
              catch (_: OutOfMemoryError) { return CoverMade.Refused(CoverRefusal.TooManyPixels) }
            return try {
                // An overlay keeps its transparency: always PNG, never JPEG, which has none, and refused when too little
                // of it is see-through to show the cover (INV-694).
                if (overlay && seeThrough(bitmap) < MIN_SEE_THROUGH) return CoverMade.Refused(CoverRefusal.NoSeeThrough)
                val out = ByteArrayOutputStream()
                val ok = if (overlay || bitmap.hasAlpha()) bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    else bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                if (ok && out.size() > 0) CoverMade.Ready(out.toByteArray()) else CoverMade.Refused(CoverRefusal.NotAPicture)
            } finally {
                bitmap.recycle()
            }
        }

        /** The share of [bitmap] that is mostly see-through (alpha under half), from an even grid of up to 4,096 samples. */
        internal fun seeThrough(bitmap: Bitmap): Double {
            if (!bitmap.hasAlpha()) return 0.0
            val step = maxOf(1, kotlin.math.sqrt(bitmap.width.toDouble() * bitmap.height / SAMPLES).toInt())
            var total = 0
            var clear = 0
            var y = step / 2
            while (y < bitmap.height) {
                var x = step / 2
                while (x < bitmap.width) {
                    total++
                    if ((bitmap[x, y] ushr 24) < 128) clear++
                    x += step
                }
                y += step
            }
            return if (total == 0) 0.0 else clear.toDouble() / total
        }

        private const val SAMPLES = 4_096
        private const val JPEG_QUALITY = 90
    }
}

/**
 * The person's text edits written in the order they were made, one at a time, and only the latest for each game (INV-687):
 * an older edit still waiting never lands over a newer one. Writes run on the app's own scope, so closing the editor or
 * a rotation never cancels one already asked for; [states] tells each editor whether its latest edit is kept.
 */
internal object GameEditWrites {
    sealed interface State {
        val ticket: Long
        data class Saving(override val ticket: Long) : State
        data class Saved(override val ticket: Long) : State
        data class Failed(override val ticket: Long) : State
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val tickets = java.util.concurrent.atomic.AtomicLong()
    private val latest = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val all = MutableStateFlow<Map<String, State>>(emptyMap())
    val states: StateFlow<Map<String, State>> = all

    /** Asks for [gameId]'s text to be [title] and [description]; returns the ticket [states] reports it by. */
    fun saveText(context: Context, gameId: String, title: String?, description: String?): Long {
        val app = context.applicationContext
        val ticket = tickets.incrementAndGet()
        latest[gameId] = ticket
        all.update { it + (gameId to State.Saving(ticket)) }
        scope.launch {
            if (latest[gameId] != ticket) return@launch
            val kept = try { GameEdits(app).saveText(gameId, title, description) } catch (_: Exception) { false }
            if (kept) GameArt.shared(app).changed(gameId)
            all.update { now ->
                if ((now[gameId]?.ticket ?: 0L) > ticket) now
                else now + (gameId to if (kept) State.Saved(ticket) else State.Failed(ticket))
            }
        }
        return ticket
    }

    /**
     * A title from File Transfer's browser page for [gameId], written after the edits already asked for and before
     * any asked for later (baseline 1095). It takes no editor's ticket, so an edit the handheld has waiting still
     * lands; true once kept.
     */
    fun saveTitle(context: Context, gameId: String, title: String?): kotlinx.coroutines.Deferred<Boolean> {
        val app = context.applicationContext
        return scope.async {
            val kept = try { GameEdits(app).saveTitle(gameId, title) } catch (_: Exception) { false }
            if (kept) GameArt.shared(app).changed(gameId)
            kept
        }
    }

    /**
     * Runs one cover [change] for [gameId] after the writes already asked for; it finishes and the cards are told even
     * when the editor that asked has closed. Null when it was kept, else why not.
     */
    fun changeCover(context: Context, gameId: String, change: (GameEdits) -> CoverRefusal?): kotlinx.coroutines.Deferred<CoverRefusal?> {
        val app = context.applicationContext
        return scope.async {
            val refusal = try { change(GameEdits(app)) } catch (_: Exception) { CoverRefusal.NotSaved }
            if (refusal == null) GameArt.shared(app).changed(gameId)
            refusal
        }
    }

    /** Waits for every write asked for so far (a test's join). */
    internal suspend fun idle() { scope.launch { }.join() }
}
