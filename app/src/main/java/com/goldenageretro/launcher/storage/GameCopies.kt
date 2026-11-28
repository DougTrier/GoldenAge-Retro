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
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.AtomicFile
import androidx.core.net.toUri
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.persistence.DescriptorMembers
import com.goldenageretro.persistence.GameAliases
import com.goldenageretro.persistence.KeptAtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** One further file of a copied set: a disc or track a sheet or playlist names. */
internal data class CopyFile(val sourceDoc: String, val copyDoc: String, val size: Long, val modified: Long, val sha256: String)

/**
 * One verified copy of a network game, kept in the person's chosen folder on this device: its own file, and for a sheet
 * or playlist every file it names ([members]). [size] is the whole set's.
 */
internal data class GameCopy(
    val gameId: String, val title: String, val sourceTree: String, val sourceDoc: String, val size: Long, val modified: Long,
    val sha256: String, val copyTree: String, val copyDoc: String, val lastUsed: Long, val pinned: Boolean,
    val members: List<CopyFile> = emptyList(),
)

/**
 * What an earlier version recorded, from one read of the record (Codex release re-audit 12), for the Storage page's
 * read-only list while kept copies are not offered: the copies folder, each kept copy, each name an interrupted copy
 * journaled, and whether every entry could be read whole. Recorded names only: nothing checks what is at them now.
 */
internal data class EarlierCopies(val folder: String?, val kept: List<EarlierCopy>, val unfinished: List<String>,
    val whole: Boolean)

/** One copy an earlier version kept: its title, its size when recorded, and every file name it recorded. */
internal data class EarlierCopy(val title: String, val size: Long?, val docs: List<String>)

/** How a copy run stands, for the game's details and the Storage page. */
internal data class CopyProgress(val gameId: String, val title: String, val total: Long, val done: Long = 0,
    val state: CopyState = CopyState.COPYING, val run: Long = 0)

internal enum class CopyState { COPYING, VERIFYING, KEPT, STOPPED, FAILED, CHANGED, NO_ROOM, OVER_LIMIT, SET_INCOMPLETE }

/** Why a copy did not start; [OFF] while kept copies are not offered ([keptCopiesOffered]). */
internal enum class CopyStart { STARTED, BUSY, NO_FOLDER, FOLDER_LOST, NOT_NETWORK, UNREADABLE, OFF }

/**
 * Whether kept copies of network games are offered. Not in 1.33.0.0 (Doug, November 26, 2026, after Codex's tenth
 * release re-audit and two more internal review rounds found further defects: "Turn it off"): no copy is made, Play
 * never sends one, and Copy and play is not offered. What an earlier version kept is listed, read only, in Settings,
 * Storage, and nothing there is deleted (Doug, November 26, 2026: "List, don't delete"). The feature's code stays for a
 * later update.
 */
internal val keptCopiesOffered = false

/**
 * Not offered in 1.33.0.0 ([keptCopiesOffered]; Doug, November 26, 2026: "Turn it off"): what follows describes the
 * feature kept for a later update; in 1.33.0.0 the Storage page only lists what an earlier version recorded.
 *
 * Copies of network games on this device (IMP-31.06, IMP-31.08; baselines 613 and 614). A game on a network share opened
 * through Android's storage provider (baseline 608) can be kept as a verified copy in a folder the person chooses on this
 * device, so emulators that need a file on the device can start it, and it plays when the share is away.
 *
 * - Each file is written as "name.part", read back and checked against the original's size and SHA-256, the originals
 *   are checked unchanged, and only then is each renamed into place; a stopped, failed or changed copy leaves no file
 *   under the game's name (INV-531).
 * - A sheet or playlist (cue, gdi, m3u) is copied with every file it names, read by the scanner's own strict grammar,
 *   all from its own folder; the sheet is renamed last, so an incomplete set is never sent (INV-533).
 * - Each game has its own folder named by its ID. Removing a copy deletes only the copied files: anything an emulator
 *   saved beside them stays (INV-531). The originals are only ever read.
 * - A copy is used at launch only while every original is unchanged (same size and modification time) or cannot be read
 *   now; a changed original is played from the share, and its copy is stale until copied again.
 * - The copies stay within the person's limit, the least recently played unpinned copies going first, and never below
 *   the device's low-space floor.
 */
internal object GameCopies {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val state = MutableStateFlow<CopyProgress?>(null)
    val progress: StateFlow<CopyProgress?> = state
    private var job: Job? = null
    private val lock = Any()

    val running: Boolean get() = state.value?.state.let { it == CopyState.COPYING || it == CopyState.VERIFYING }

    /** The person's changes, queued in the order they were asked for and run one at a time (INV-884, INV-903). */
    private val queue = Channel<() -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch { for (change in queue) change() }
    }

    /** Each copy run, numbered as it starts, so a request can know its own run (INV-905). */
    private var runs = 0L

    /**
     * Runs one change the person asked for (Make a copy, Remove, Keep, the limit, the folder) off the main thread, in
     * the order the changes were asked for and one at a time (INV-884, INV-903): queued at once, so a later press never
     * overtakes an earlier one. [block] reads and writes storage. It runs in the copies' own scope, not the caller's: a
     * change queued is carried out even if the screen that asked closes first (INV-894); only its answer is dropped.
     */
    suspend fun <T> edit(block: () -> T): T {
        val done = CompletableDeferred<T>()
        queue.trySend {
            try { done.complete(block()) } catch (failure: Throwable) { done.completeExceptionally(failure) }
        }
        return done.await()
    }

    /** Whether [tree] is a network or other provider folder rather than this device's own storage. */
    // A folder on this device (Android's storage, or Goldenage's own direct device folders) is not a network source,
    // so no copy of it is offered (Codex release re-audit 8).
    fun isNetwork(tree: String): Boolean {
        val uri = tree.toUri()
        val treeId = try { DocumentsContract.getTreeDocumentId(uri) } catch (_: RuntimeException) { "" }
        return !GameAliases.deviceFolder(uri.authority.orEmpty(), treeId)
    }

    fun folder(context: Context): String? = read(context).optString("folder").ifEmpty { null }

    /** Keeps [tree] as the copies' folder: only a folder on this device's own storage, held with read and write access. */
    fun setFolder(context: Context, tree: Uri): Boolean {
        if (tree.authority != EXTERNAL_STORAGE) return false
        return try {
            context.contentResolver.takePersistableUriPermission(tree,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            update(context) { it.put("folder", tree.toString()) }
        } catch (_: SecurityException) { false }
    }

    fun limit(context: Context): Long = read(context).optLong("limit", DEFAULT_LIMIT)

    fun setLimit(context: Context, bytes: Long): Boolean = update(context) { it.put("limit", bytes) }

    fun all(context: Context): List<GameCopy> = copies(read(context))

    fun of(context: Context, gameId: String): GameCopy? = all(context).firstOrNull { it.gameId == gameId }

    /**
     * Where to send [gameId] instead of its original, or null for the original: a kept copy of exactly this document whose
     * files are all still whole, while every original is unchanged or cannot be read ([present] is null, or its details
     * cannot be read). Blocking; bounded by the launcher's own preparation budget.
     */
    fun forLaunch(context: Context, gameId: String, tree: String, doc: String, present: Boolean?): Pair<String, String>? {
        // A game on this device's own storage plays from itself; only a network game's kept copy stands in.
        if (!isNetwork(tree)) return null
        val copy = of(context, gameId)?.takeIf { it.sourceTree == tree && it.sourceDoc == doc } ?: return null
        val files = listOf(CopyFile(copy.sourceDoc, copy.copyDoc, copy.size - copy.members.sumOf { it.size }, copy.modified,
            copy.sha256)) + copy.members
        for (file in files) {
            val kept = details(context, DocumentsContract.buildDocumentUriUsingTree(copy.copyTree.toUri(), file.copyDoc))
            if (kept == null || kept.size != file.size) return null
            if (present == true) {
                val now = details(context, DocumentsContract.buildDocumentUriUsingTree(tree.toUri(), file.sourceDoc))
                if (now != null && (now.size != file.size || now.modified != file.modified)) return null
            }
        }
        // The bytes offered are the bytes verified (Doug, 2026-11-25, after Codex's eighth release re-audit: "Full
        // check if fast, else fingerprint"). A small file is read whole and its SHA-256 compared with the one
        // recorded, every time. A large one is accepted while its identity (size, modified and change times, read
        // from the open file; the change time moves on any write and cannot be set back) is the one recorded when its
        // bytes were last proven; otherwise it is read whole within [LAUNCH_VERIFY_MS]. A copy that fails, or cannot
        // be proven in time, is not sent: the original plays if it can, otherwise the game is refused as away.
        val until = android.os.SystemClock.elapsedRealtime() + LAUNCH_VERIFY_MS
        val proven = HashMap<String, String>()
        for (file in files) {
            val uri = DocumentsContract.buildDocumentUriUsingTree(copy.copyTree.toUri(), file.copyDoc)
            val before = identity(context, uri) ?: return null
            if (file.size > FULL_CHECK_BYTES && before == identities(context)[uri.toString()]) {
                verified[uri.toString()] = before
                continue
            }
            val digest = try {
                context.contentResolver.openInputStream(uri)?.use {
                    hashWithin(it, file.size, until) { android.os.SystemClock.elapsedRealtime() }
                }
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            if (digest != file.sha256 || identity(context, uri) != before) return null
            verified[uri.toString()] = before
            proven[uri.toString()] = before
        }
        if (proven.isNotEmpty()) update(context) { root -> rememberIdentities(root, proven) }
        return synchronized(lock) {
            // Provider reads may outlive a newer pin, removal or replacement. Only metadata may differ.
            of(context, gameId)?.takeIf { current ->
                current.copy(lastUsed = copy.lastUsed, pinned = copy.pinned) == copy
            }?.let { current ->
                update(context) { root -> replace(root, current.copy(lastUsed = System.currentTimeMillis())) }
                current.copyTree to current.copyDoc
            }
        }
    }

    /**
     * Whether the copy [forLaunch] chose for [gameId] at [tree]/[doc] is still that copy, each of its files the
     * identity (size, modified and change times) it had when it was verified for this launch. Checked again off the
     * main thread just before the start's last check, and before RetroArch's repeat, so a copy moved, removed or
     * replaced since is not sent. Not reached in 1.33.0.0, where no press carries a kept copy ([keptCopiesOffered]).
     */
    fun unchangedSinceVerified(context: Context, gameId: String, tree: String, doc: String): Boolean {
        val copy = of(context, gameId)?.takeIf { it.copyTree == tree && it.copyDoc == doc } ?: return false
        return (listOf(copy.copyDoc) + copy.members.map { it.copyDoc }).all { name ->
            val uri = DocumentsContract.buildDocumentUriUsingTree(copy.copyTree.toUri(), name)
            val seen = verified[uri.toString()] ?: return@all false
            identity(context, uri) == seen
        }
    }

    /**
     * The SHA-256 of exactly [size] bytes of [input], as lowercase hex, or null when it holds more or fewer bytes, or
     * the read is still going at [until] by [now].
     */
    internal fun hashWithin(input: InputStream, size: Long, until: Long, now: () -> Long): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(VERIFY_BUFFER)
        var total = 0L
        while (true) {
            if (now() > until) return null
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > size) return null
            digest.update(buffer, 0, read)
        }
        // A read that ends past the deadline is not proven, even at the end of the file (Codex release re-audit 9).
        if (now() > until) return null
        return if (total == size) hex(digest.digest()) else null
    }

    fun pin(context: Context, gameId: String, pinned: Boolean): Boolean = synchronized(lock) {
        val current = of(context, gameId)
        if (current == null) false
        else update(context) { root -> replace(root, current.copy(pinned = pinned)) }
    }

    /**
     * Deletes the copied files only, then forgets them; what an emulator saved beside them stays. With them goes what a
     * stopped copy run of this game journaled (its parts and set-aside files, INV-618), and only that: a file of the
     * person's with a set-aside or part name is never taken for one (INV-883).
     */
    fun remove(context: Context, gameId: String): Boolean {
        val copy = of(context, gameId) ?: return true
        if (running && state.value?.gameId == gameId) return false
        val tree = copy.copyTree.toUri()
        val docs = listOf(copy.copyDoc) + copy.members.map { it.copyDoc } + staged(context, gameId).map { it.doc }
        val gone = docs.distinct().all { doc ->
            deleteDocument(context, DocumentsContract.buildDocumentUriUsingTree(tree, doc))
        }
        return gone && update(context) { root ->
            drop(root, gameId)
            root.optJSONObject(STAGED)?.remove(gameId)
        }
    }

    /** Starts copying [gameId]'s file at [tree]/[doc], with every file it names; one copy at a time. */
    fun start(context: Context, gameId: String, title: String, tree: String, doc: String): CopyStart {
        if (!isNetwork(tree)) return CopyStart.NOT_NETWORK
        if (!readable(context)) return CopyStart.UNREADABLE
        if (!keptCopiesOffered) return CopyStart.OFF
        val folder = folder(context) ?: return CopyStart.NO_FOLDER
        val app = context.applicationContext
        if (app.contentResolver.persistedUriPermissions.none { it.uri.toString() == folder && it.isWritePermission }) {
            return CopyStart.FOLDER_LOST
        }
        synchronized(lock) {
            // A run is over only once its clean-up has finished too, so no new run meets its journal half-settled.
            if (running || job?.isActive == true) return CopyStart.BUSY
            state.value = CopyProgress(gameId, title, 0, run = ++runs)
            job = scope.launch { copy(app, gameId, title, tree, doc, folder) }
        }
        return CopyStart.STARTED
    }

    /** Stops the copy under way; its partial files are removed. */
    fun stop() { job?.cancel() }

    fun dismiss() { if (!running) state.value = null }

    /** One original to copy: its document and what it was when the copy began. */
    private data class Source(val doc: String, val details: Details)

    /** One copied file still under its part name, with what was read back from it. */
    private data class Written(val source: Source, val part: Uri, val sha256: String)

    private suspend fun copy(context: Context, gameId: String, title: String, tree: String, doc: String, folder: String) {
        val resolver = context.contentResolver
        val parts = mutableListOf<Uri>()
        // Every document this run made or set aside, as journaled; cleared from the journal once it is gone (INV-883).
        val staged = mutableListOf<Uri>()
        fun end(how: CopyState) { state.value = state.value?.copy(state = how) }
        try {
            val original = details(context, DocumentsContract.buildDocumentUriUsingTree(tree.toUri(), doc))
                ?: return end(CopyState.FAILED)
            val sources = mutableListOf(Source(doc, original))
            if (DescriptorMembers.handles(original.name)) {
                sources += members(context, tree, doc, original) ?: return end(CopyState.SET_INCOMPLETE)
            } else if (original.name.substringAfterLast('.', "").lowercase() in CONVENTIONAL) {
                sources += companionsOf(context, tree, doc, original) ?: return end(CopyState.SET_INCOMPLETE)
            }
            val total = sources.sumOf { it.details.size }
            state.value = CopyProgress(gameId, title, total, run = state.value?.run ?: 0)
            if (!makeRoom(context, gameId, total, folder)) return
            val parent = gameFolder(context, folder.toUri(), gameId) ?: return end(CopyState.FAILED)
            // What an earlier run made and never settled: its parts removed, its set-aside files put back or removed
            // (INV-618). Only files the journal names as made here; a same-named file of the person's stays (INV-883).
            settleStaged(context, gameId, folder, parent)
            // This run's own mark in every name it makes, so a journal entry left by a crash can only ever name a file
            // this feature made, never one of the person's that later took the same name (INV-895).
            val run = "." + RunMark.next()
            val written = mutableListOf<Written>()
            var done = 0L
            for (source in sources) {
                val part = DocumentsContract.createDocument(resolver, parent, OCTET, source.details.name + run + PART)
                    ?: return end(CopyState.FAILED)
                parts += part
                staged += part
                if (!stage(context, gameId, DocumentsContract.getDocumentId(part))) return end(CopyState.FAILED)
                val hash = copyOne(context, DocumentsContract.buildDocumentUriUsingTree(tree.toUri(), source.doc), part,
                    source.details.size) { done += it; state.value = state.value?.copy(done = done) } ?: return end(CopyState.FAILED)
                written += Written(source, part, hash)
            }
            // An original that changed while the set was copied: nothing is kept under any name.
            for (source in sources) {
                val after = details(context, DocumentsContract.buildDocumentUriUsingTree(tree.toUri(), source.doc))
                if (after == null || after.size != source.details.size || after.modified != source.details.modified) {
                    return end(CopyState.CHANGED)
                }
            }
            // An earlier copy is set aside, the new set renamed into place (named files first, the sheet last, so it is
            // launchable only once whole), the record switched, and only then is the earlier copy removed; any failure
            // puts the earlier copy back under its own names (audit A-14, INV-600).
            val earlier = setAsideFrom(of(context, gameId), folder)
                .map { DocumentsContract.buildDocumentUriUsingTree(folder.toUri(), it) }
            val order = written.drop(1) + written.first()
            val placed = CopySwap.swap(documents(context) { aside, asideName ->
                staged += aside
                // Its name before this run set it aside is journaled with it, never guessed later (INV-904).
                val original = asideName.removeSuffix(run + CopySwap.ASIDE)
                stage(context, gameId, DocumentsContract.getDocumentId(aside), original)
            }, earlier, order.map { it.part to it.source.details.name }, run + CopySwap.ASIDE) { done ->
                val named = order.zip(done).associate { (file, uri) -> file to DocumentsContract.getDocumentId(uri) }
                val main = written.first()
                val entry = GameCopy(gameId, title, tree, doc, total, main.source.details.modified, main.sha256, folder,
                    named.getValue(main), System.currentTimeMillis(), pinned = of(context, gameId)?.pinned ?: false,
                    members = written.drop(1).map { CopyFile(it.source.doc, named.getValue(it), it.source.details.size,
                        it.source.details.modified, it.sha256) })
                update(context) { root -> replace(root, entry) }
            } ?: return end(CopyState.FAILED)
            parts -= order.map { it.part }.toSet()
            check(placed.size == order.size)
            // Each placed file's identity is trusted only once the final file itself, under its final name, has been
            // read whole again and matched its digest, its identity the same before and after that read (Codex
            // release re-audit 9). One that changed in placement gets no trusted identity: Play then checks it whole.
            // The copy is kept from here whatever happens: a run stopped during this read only leaves the remaining
            // identities untrusted, and the read ends at once.
            val proven = HashMap<String, String>()
            val job = currentCoroutineContext()[Job]
            for ((file, uri) in order.zip(placed)) {
                if (job?.isActive == false) break
                val before = identity(context, uri) ?: continue
                val digest = try {
                    resolver.openInputStream(uri)?.use {
                        hashWithin(it, file.source.details.size, Long.MAX_VALUE - 1) {
                            if (job?.isActive == false) Long.MAX_VALUE else 0L
                        }
                    }
                } catch (_: Exception) { null }
                if (digest == file.sha256 && identity(context, uri) == before) proven[uri.toString()] = before
            }
            if (proven.isNotEmpty()) update(context) { root -> rememberIdentities(root, proven) }
            end(CopyState.KEPT)
        } catch (cancelled: CancellationException) {
            end(CopyState.STOPPED)
            throw cancelled
        } catch (_: IOException) {
            end(CopyState.FAILED)
        } catch (_: SecurityException) {
            end(CopyState.FAILED)
        } catch (_: IllegalArgumentException) {
            end(CopyState.FAILED)
        } finally {
            parts.forEach { deleteDocument(context, it) }
            // Renamed into place, put back or removed: no longer this run's to settle. One still there stays journaled.
            val gone = staged.filter { !exists(context, it) }.map { DocumentsContract.getDocumentId(it) }
            unstage(context, gameId, gone.toSet())
        }
    }

    /** One journaled document: a part, or a set-aside file with the [original] name it had (INV-883, INV-904). */
    private data class Staged(val doc: String, val original: String?)

    /**
     * Journals [doc] as made by a copy run of [gameId] and not yet settled (INV-883), with the [original] name of a
     * file it set aside (INV-904). Whether it was written.
     */
    private fun stage(context: Context, gameId: String, doc: String, original: String? = null): Boolean =
        update(context) { root ->
            val all = root.optJSONObject(STAGED) ?: JSONObject().also { root.put(STAGED, it) }
            val entry: Any = original?.let { JSONObject().put("doc", doc).put("original", it) } ?: doc
            (all.optJSONArray(gameId) ?: JSONArray().also { all.put(gameId, it) }).put(entry)
        }

    private fun stagedEntry(list: JSONArray, at: Int): Staged? = when (val entry = list.opt(at)) {
        is JSONObject -> entry.optString("doc").ifEmpty { null }?.let {
            Staged(it, entry.optString("original").ifEmpty { null })
        }
        is String -> entry.ifEmpty { null }?.let { Staged(it, null) }
        else -> null
    }

    /**
     * What an earlier version recorded, for the Storage page while kept copies are not offered, from ONE read of the
     * record, so the folder, the kept copies and the interrupted copies' names always come from the same record (Codex
     * release re-audit 12); null when the record cannot be read (INV-881). Nothing is changed.
     */
    fun earlier(context: Context): EarlierCopies? = when (val now = record(context)) {
        Record.Missing -> EarlierCopies(null, emptyList(), emptyList(), whole = true)
        Record.Unreadable -> null
        is Record.Ready -> earlier(now.root)
    }

    /**
     * [earlier] from a record already read: every name it can read, an entry missing a part kept with what it has
     * (a copy whose member cannot be read still lists its own file), and [EarlierCopies.whole] false when any entry
     * could not be read whole, so an empty list is never said to be empty while part of the record was unreadable.
     * Names are taken only where the record holds text; nothing else is turned into a name.
     */
    internal fun earlier(root: JSONObject): EarlierCopies {
        val folder = root.opt("folder")
        val copies = root.opt("copies")
        val staged = root.opt(STAGED)
        val kept = (copies as? JSONArray)?.let { list -> (0 until list.length()).map { earlierCopy(list.opt(it)) } }
            .orEmpty()
        val unfinished = (staged as? JSONObject)?.let { earlierUnfinished(it) }.orEmpty()
        val whole = (folder == null || folder is String) && (copies == null || copies is JSONArray) &&
            (staged == null || staged is JSONObject) && kept.all { it.second } && unfinished.all { it != null }
        return EarlierCopies((folder as? String)?.ifEmpty { null }, kept.mapNotNull { it.first },
            unfinished.filterNotNull(), whole)
    }

    /** One kept copy as recorded, null when nothing of it can be read, and whether it was read whole. */
    private fun earlierCopy(entry: Any?): Pair<EarlierCopy?, Boolean> {
        val o = entry as? JSONObject ?: return null to false
        val members = o.opt("members")
        val memberDocs = (members as? JSONArray)?.let { list ->
            (0 until list.length()).map { at -> (list.opt(at) as? JSONObject)?.let { recordedText(it, "copyDoc") } }
        }.orEmpty()
        val own = recordedText(o, "copyDoc")
        val size = runCatching { o.getLong("size") }.getOrNull()?.takeIf { it >= 0 }
        val title = recordedText(o, "title") ?: recordedText(o, "gameId")
        val docs = listOfNotNull(own) + memberDocs.filterNotNull()
        val whole = own != null && (members == null || members is JSONArray) && memberDocs.all { it != null } &&
            size != null && title != null
        return (if (title == null && docs.isEmpty()) null else EarlierCopy(title.orEmpty(), size, docs)) to whole
    }

    /** Every name the journal of interrupted copies holds, in order, with null for each entry that cannot be read. */
    private fun earlierUnfinished(all: JSONObject): List<String?> = all.keys().asSequence().flatMap { gameId ->
        val list = all.opt(gameId) as? JSONArray ?: return@flatMap sequenceOf<String?>(null)
        (0 until list.length()).asSequence().map { at ->
            when (val entry = list.opt(at)) {
                is String -> entry.ifEmpty { null }
                is JSONObject -> recordedText(entry, "doc")
                else -> null
            }
        }
    }.toList()

    /** [key] of [o] when the record holds it as text, else null; a number or null is never read as a name. */
    private fun recordedText(o: JSONObject, key: String): String? = (o.opt(key) as? String)?.ifEmpty { null }

    /**
     * Where a recorded file was, for the Storage page (Codex release re-audit 12): null for internal storage or a
     * removable volume's own name, and the path exactly as recorded, folders separated by "/", so two cards, or a
     * folder whose own name holds "›", never read the same. The provider's Documents root is internal storage's
     * Documents folder. Null when [doc] names no volume; the page then shows it exactly as recorded.
     */
    fun recordedPlace(doc: String): Pair<String?, String>? {
        val volume = doc.substringBefore(':', "")
        val path = doc.substringAfter(':', "")
        return when {
            volume == "primary" -> null to path
            volume == "home" -> null to (if (path.isEmpty()) "Documents" else "Documents/$path")
            VOLUME.matches(volume) -> volume to path
            else -> null
        }
    }

    /** What a copy run of [gameId] made or set aside and has not settled, as journaled (INV-883). */
    private fun staged(context: Context, gameId: String): List<Staged> {
        val list = read(context).optJSONObject(STAGED)?.optJSONArray(gameId) ?: return emptyList()
        return (0 until list.length()).mapNotNull { stagedEntry(list, it) }
    }

    private fun unstage(context: Context, gameId: String, docs: Set<String>) {
        if (docs.isEmpty()) return
        update(context) { root ->
            val all = root.optJSONObject(STAGED) ?: return@update
            val list = all.optJSONArray(gameId) ?: return@update
            val left = JSONArray()
            for (at in 0 until list.length()) {
                if (stagedEntry(list, at)?.doc?.let { it !in docs } == true) left.put(list.opt(at))
            }
            if (left.length() == 0) all.remove(gameId) else all.put(gameId, left)
        }
    }

    /**
     * The earlier copy's files a renewal sets aside (INV-896): only a copy kept in [folder], the copies folder now. A
     * copy kept in a folder chosen before is left exactly as it is, under its own names, since nothing here may rename
     * or remove in that folder any more (INV-531); renaming it there would strand it under a set-aside name.
     */
    internal fun setAsideFrom(old: GameCopy?, folder: String): List<String> =
        old?.takeIf { it.copyTree == folder }?.let { listOf(it.copyDoc) + it.members.map { member -> member.copyDoc } }
            .orEmpty()

    /** A short mark unique to one copy run, in every name the run makes (INV-895). */
    internal object RunMark {
        fun next(): String = "%08x".format(kotlin.random.Random.nextInt())
    }

    /**
     * Settles what an earlier run of [gameId] journaled and left (INV-618, INV-883): a part is removed; a set-aside
     * file is put back under its own name when that name is free in [parent], else removed; a file already renamed
     * into place is left. Each document settled or gone leaves the journal; only journaled documents are ever touched.
     */
    internal fun settleStaged(context: Context, gameId: String, folder: String, parent: Uri) {
        val tree = folder.toUri()
        val settled = staged(context, gameId).filter { entry ->
            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, entry.doc)
            val name = details(context, uri)?.name
            when {
                name == null -> !exists(context, uri)
                name.endsWith(PART) -> deleteDocument(context, uri)
                name.endsWith(CopySwap.ASIDE) -> CopySwap.originalOf(name, entry.original).let { original ->
                    CopySwap.settle(documents(context), uri, original, child(context, tree, parent, original))
                }
                else -> true
            }
        }.map { it.doc }
        unstage(context, gameId, settled.toSet())
    }

    /**
     * Copies [source] into [part] while hashing it, then reads [part] back: the hash, or null when the sizes or the
     * hash read back do not match. Read back what the device holds, not what was sent to it. Both passes stop as soon
     * as more than [size] arrives, before the extra is written or read: the room was made for [size] (INV-857).
     */
    private suspend fun copyOne(context: Context, source: Uri, part: Uri, size: Long, progress: (Long) -> Unit): String? {
        val resolver = context.contentResolver
        val active = currentCoroutineContext()
        active.ensureActive()
        val io = object : CopyIo {
            override fun source() = resolver.openInputStream(source)
            override fun part(): CopyTarget? {
                val descriptor = resolver.openFileDescriptor(part, "w") ?: return null
                return CopyTarget(java.io.FileOutputStream(descriptor.fileDescriptor),
                    { descriptor.fileDescriptor.sync() },
                    { descriptor.close() })
            }
            override fun readBack() = resolver.openInputStream(part)
        }
        return verifiedCopy(io, size, BUFFER, progress, { active.ensureActive() },
            verifying = { state.value = state.value?.copy(state = CopyState.VERIFYING) })
            .also { state.value = state.value?.copy(state = CopyState.COPYING) }
    }

    /**
     * Where one copy reads, writes and reads back: the device's storage providers in the app, temporary files in
     * tests.
     */
    internal interface CopyIo {
        fun source(): java.io.InputStream?
        fun part(): CopyTarget?
        fun readBack(): java.io.InputStream?
    }

    /** The copy being written: its stream, how to put it on storage, and how to close it. */
    internal class CopyTarget(val output: java.io.OutputStream, val sync: () -> Unit, private val closer: () -> Unit) :
        java.io.Closeable {
        override fun close() = closer()
    }

    /**
     * One copy and its proof (INV-601, INV-857): the bytes are written, flushed, put on storage with `sync` and the
     * copy closed, and only then read back, so the hash compared is what the device holds, not what was sent. The
     * SHA-256 of the copy, or null when either pass gets more than [size], a count differs from [size], or the two
     * hashes differ.
     */
    internal fun verifiedCopy(io: CopyIo, size: Long, bufferSize: Int, progress: (Long) -> Unit, active: () -> Unit,
        verifying: () -> Unit = {}): String? {
        val written = MessageDigest.getInstance("SHA-256")
        val sent = (io.source() ?: return null).use { input ->
            (io.part() ?: return null).use { target ->
                val copied = BoundedRead.copy(input, target.output, size, bufferSize) { chunk, read ->
                    written.update(chunk, 0, read)
                    progress(read.toLong())
                    active()
                } ?: return null
                target.output.flush()
                target.sync()
                copied
            }
        }
        verifying()
        val readBack = MessageDigest.getInstance("SHA-256")
        val kept = (io.readBack() ?: return null).use { input ->
            BoundedRead.copy(input, BoundedRead.DISCARD, size, bufferSize) { chunk, read ->
                readBack.update(chunk, 0, read)
                active()
            } ?: return null
        }
        val hash = hex(written.digest())
        return hash.takeIf { sent == size && kept == size && hex(readBack.digest()) == it }
    }

    /** A sheet's bytes, counted as they arrive within [MAX_SHEET]; null when more arrives (INV-857, INV-533). */
    private fun sheetBytes(context: Context, uri: Uri): ByteArray? = try {
        context.contentResolver.openInputStream(uri)?.use { BoundedRead.within(it, MAX_SHEET.toInt()) }
    } catch (_: BoundedRead.TooLarge) {
        null
    }

    /**
     * Every file the sheet or playlist at [doc] names, found by name in its own folder, and for a playlist the files its
     * sheets name; null when one is missing, lies in another folder, or the sheet cannot be read safely (INV-533).
     */
    private fun members(context: Context, tree: String, doc: String, sheet: Details): List<Source>? {
        val folder = parentOf(context, tree, doc) ?: return null
        val siblings = children(context, tree, folder)
        fun named(source: Source): List<Source>? {
            if (source.details.size > MAX_SHEET) return null
            val bytes = sheetBytes(context, DocumentsContract.buildDocumentUriUsingTree(tree.toUri(),
                source.doc)) ?: return null
            val names = DescriptorMembers.of(source.details.name, bytes) ?: return null
            // Only files beside the sheet: a name with a folder in it would need a copy of that folder too.
            if (names.any { it.size != 1 }) return null
            return names.map { siblings[it.single()] ?: return null }
        }
        val first = named(Source(doc, sheet)) ?: return null
        val nested = first.filter { DescriptorMembers.handles(it.details.name) }.flatMap { named(it) ?: return null }
        return (first + nested).filter { it.doc != doc }.distinctBy { it.doc }
    }

    /**
     * The files a CloneCD, Alcohol or cdrdao image needs beside it (baseline 623), found by name in the image's own
     * folder ignoring case; null when a required one is missing or a toc names a file in another folder.
     */
    private fun companionsOf(context: Context, tree: String, doc: String, sheet: Details): List<Source>? {
        val folder = parentOf(context, tree, doc) ?: return null
        val siblings = children(context, tree, folder).mapKeys { it.key.lowercase() }
        val bytes = if (sheet.name.lowercase().endsWith(".toc")) {
            if (sheet.size > MAX_SHEET) return null
            sheetBytes(context, DocumentsContract.buildDocumentUriUsingTree(tree.toUri(), doc)) ?: return null
        } else null
        val wanted = companions(sheet.name, bytes) ?: return null
        return wanted.mapNotNull { (name, required) ->
            siblings[name.lowercase()] ?: if (required) return null else null
        }.filter { it.doc != doc }.distinctBy { it.doc }
    }

    /** The folder holding [doc]: the provider's own path when it gives one, else a path-like document ID's parent. */
    private fun parentOf(context: Context, tree: String, doc: String): String? {
        val path = try {
            DocumentsContract.findDocumentPath(context.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree.toUri(), doc))?.path
        } catch (_: RuntimeException) { null } catch (_: java.io.FileNotFoundException) { null }
        if (path != null && path.size >= 2 && path.last() == doc) return path[path.size - 2]
        return doc.substringBeforeLast('/', "").ifEmpty { null }
    }

    private fun children(context: Context, tree: String, folder: String): Map<String, Source> = try {
        val listing = DocumentsContract.buildChildDocumentsUriUsingTree(tree.toUri(), folder)
        context.contentResolver.query(listing, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { cursor ->
            buildMap {
                while (cursor.moveToNext()) {
                    val name = cursor.getString(1) ?: continue
                    if (cursor.isNull(2)) continue
                    put(name, Source(cursor.getString(0), Details(name, cursor.getLong(2), if (cursor.isNull(3)) 0L else cursor.getLong(3))))
                }
            }
        }.orEmpty()
    } catch (_: RuntimeException) { emptyMap() }

    /**
     * Room for [size] more: within the person's limit, removing the least recently played unpinned copies first, and
     * above the device's low-space floor. False after saying which one stopped it.
     */
    private fun makeRoom(context: Context, gameId: String, size: Long, folder: String): Boolean {
        val path = EmulatorRoutes.folderPath(folder.toUri())
        val free = try { path?.let { StatFs(it).availableBytes } } catch (_: IllegalArgumentException) { null }
        // Everything is checked before any copy is removed: a copy that cannot start never costs a working one
        // (INV-882).
        val planned = when (val plan = admission(all(context), gameId, size, limit(context), folder, free)) {
            Admission.OverLimit -> { state.value = state.value?.copy(state = CopyState.OVER_LIMIT); return false }
            Admission.NoRoom -> { state.value = state.value?.copy(state = CopyState.NO_ROOM); return false }
            is Admission.Admit -> plan.evict
        }
        // Every planned copy is checked, still the copy planned and still not pinned, before any is removed (INV-893):
        // one pinned or replaced meanwhile leaves the plan unmet and costs no other copy. A pin made meanwhile waits
        // for this and is kept. A removal the provider refuses still leaves the plan unmet.
        val removed = synchronized(lock) {
            stillPlanned(planned) { of(context, it) } &&
                planned.all { old -> of(context, old.gameId) == null || remove(context, old.gameId) }
        }
        if (!removed) { state.value = state.value?.copy(state = CopyState.OVER_LIMIT); return false }
        return true
    }

    /**
     * Whether every copy in [planned] is still as planned (INV-893): gone, or the same copy (only when it was last
     * played may differ) and not pinned, as [now] reads it. Checked for all before any is removed.
     */
    internal fun stillPlanned(planned: List<GameCopy>, now: (String) -> GameCopy?): Boolean = planned.all { old ->
        val current = now(old.gameId)
        current == null || (!current.pinned && current.copy(lastUsed = old.lastUsed) == old)
    }

    /** Whether a copy of [size] may start, and which copies it removes first (INV-882). */
    internal sealed interface Admission {
        data class Admit(val evict: List<GameCopy>) : Admission
        data object OverLimit : Admission
        data object NoRoom : Admission
    }

    /**
     * The plan for [size] more in [folder] with [free] bytes free there (null when unknown), decided before anything is
     * removed: within [limit] by [evictions], every planned copy in [folder] (one elsewhere cannot be removed from
     * here, INV-531), and above the low-space floor counting the room the removals give back.
     */
    internal fun admission(copies: List<GameCopy>, gameId: String, size: Long, limit: Long, folder: String,
        free: Long?): Admission {
        val planned = evictions(copies, gameId, size, limit) ?: return Admission.OverLimit
        if (planned.any { it.copyTree != folder }) return Admission.OverLimit
        if (free == null || free + planned.sumOf { it.size } - size < StorageCare.LOW_SPACE) return Admission.NoRoom
        return Admission.Admit(planned)
    }

    private data class Details(val name: String, val size: Long, val modified: Long)

    private fun details(context: Context, uri: Uri): Details? = try {
        context.contentResolver.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(1)) null
            else Details(cursor.getString(0) ?: return@use null, cursor.getLong(1), if (cursor.isNull(2)) 0L else cursor.getLong(2))
        }
    } catch (_: RuntimeException) { null }

    /**
     * The copies' document operations for [CopySwap], each refused outside the copies folder like deleteDocument; a
     * file set aside is handed to [setAside] once renamed, so the run journals it (INV-883). The rename stands either
     * way: the swap itself still puts it back or removes it.
     */
    private fun documents(context: Context, setAside: (Uri, String) -> Unit = { _, _ -> }) =
        object : CopySwap.Docs<Uri> {
        override fun exists(doc: Uri): String? = details(context, doc)?.name
        override fun rename(doc: Uri, name: String): Uri? = try {
            DocumentsContract.renameDocument(context.contentResolver, doc, name)
                ?.also { if (name.endsWith(CopySwap.ASIDE)) setAside(it, name) }
        } catch (_: FileNotFoundException) { null } catch (_: RuntimeException) { null }
        override fun delete(doc: Uri): Boolean = deleteDocument(context, doc)
    }

    /** The game's own folder under the copies' folder, made the first time. */
    private fun gameFolder(context: Context, tree: Uri, gameId: String): Uri? {
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        return child(context, tree, root, gameId)
            ?: DocumentsContract.createDocument(context.contentResolver, root, Document.MIME_TYPE_DIR, gameId)
    }

    private fun child(context: Context, tree: Uri, parent: Uri, name: String): Uri? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        return context.contentResolver.query(children, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME),
            null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getString(1) == name) return@use DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0))
            }
            null
        }
    }

    /**
     * Deletes [uri] only when it is inside the copies folder, below a game's own folder: anything else, an original above
     * all, is refused here whatever a record says (INV-531).
     */
    private fun deleteDocument(context: Context, uri: Uri): Boolean = try {
        val folder = folder(context)?.toUri()
        val root = folder?.let { DocumentsContract.getTreeDocumentId(it) }
        val doc = DocumentsContract.getDocumentId(uri)
        if (root == null || uri.authority != EXTERNAL_STORAGE || !deletable(root, doc)) false
        // A file that is not there is already gone: Android's storage provider answers deleting a missing document with
        // a general error, not FileNotFoundException, so every Remove the copy kept its record (found on the Thor
        // 2026-11-05: the file was deleted, the copy still listed, its usually-absent set-aside file the cause).
        else if (!exists(context, uri)) true
        else DocumentsContract.deleteDocument(context.contentResolver, uri)
    } catch (_: java.io.FileNotFoundException) { true } catch (_: RuntimeException) { false }

    /** Whether [uri] names a document that is there now; a failed read is not proof it is gone. */
    private fun exists(context: Context, uri: Uri): Boolean = try {
        context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
            ?.use { it.moveToFirst() } ?: true
    } catch (_: java.io.FileNotFoundException) { false } catch (_: IllegalArgumentException) { false }

    /** Whether [doc] is a file directly in a game's own folder under the copies folder [root] (INV-531). */
    internal fun deletable(root: String, doc: String): Boolean {
        if (!doc.startsWith("$root/")) return false
        val parts = doc.removePrefix("$root/").split('/')
        return parts.size == 2 && parts.none { it.isEmpty() || it == "." || it == ".." }
    }

    /**
     * The copies to remove, least recently played first and never a pinned one or [gameId]'s own, so that [size] more
     * fits within [limit]; null when even removing all of them would not make room.
     */
    internal fun evictions(copies: List<GameCopy>, gameId: String, size: Long, limit: Long): List<GameCopy>? {
        val others = copies.filter { it.gameId != gameId }
        var used = others.sumOf { it.size }
        val out = mutableListOf<GameCopy>()
        for (old in others.filter { !it.pinned }.sortedBy { it.lastUsed }) {
            if (used + size <= limit) break
            out += old
            used -= old.size
        }
        return if (used + size <= limit) out else null
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    // The record: one small JSON file replaced whole on each change.
    private fun file(context: Context) = KeptAtomicFile(File(context.filesDir, RECORD))

    /** What the record file holds: nothing yet, a record, or bytes that cannot be read as one (INV-881). */
    private sealed interface Record {
        data object Missing : Record
        data class Ready(val root: JSONObject) : Record
        data object Unreadable : Record
    }

    private fun record(context: Context): Record = synchronized(lock) {
        // Never on the main thread (INV-884): a slow card would hold the screen while the record is read or written.
        check(Looper.myLooper() != Looper.getMainLooper()) { "kept copies are read and written off the main thread" }
        val record = file(context)
        val bytes = try { record.readFully() }
            catch (_: FileNotFoundException) { return@synchronized missingOrUnreadable(record) }
            catch (_: IOException) { return@synchronized Record.Unreadable }
        try { Record.Ready(WholeJson.obj(String(bytes, Charsets.UTF_8))) }
            catch (_: org.json.JSONException) { Record.Unreadable }
    }

    /**
     * Android says "file not found" for a record that is not there and also for one it cannot open: refused permission,
     * or a folder standing at its name (Codex release re-audit 13, finding 13-03). The record is missing only when the
     * disk says no file or folder of either name is there; anything else, or a disk that cannot say, is unreadable, so
     * it is never shown as "No copies are recorded" or written over as a new record (INV-881).
     */
    private fun missingOrUnreadable(record: AtomicFile): Record {
        val names = listOf(record.baseFile, File(record.baseFile.path + ".bak"))
        val absent = try {
            names.all { Files.notExists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
        } catch (_: SecurityException) { false }
        return if (absent) Record.Missing else Record.Unreadable
    }

    /** The record, or an empty one to read from when there is none or it cannot be read; never written back as is. */
    private fun read(context: Context): JSONObject = (record(context) as? Record.Ready)?.root ?: JSONObject()

    /**
     * Whether the record can be read, or there is none yet. An unreadable record is kept byte for byte and nothing is
     * changed over it: an empty record written in its place would forget every kept copy, its pin and its files
     * (INV-881).
     */
    fun readable(context: Context): Boolean = record(context) != Record.Unreadable

    private fun update(context: Context, change: (JSONObject) -> Unit): Boolean = synchronized(lock) {
        val root = when (val now = record(context)) {
            Record.Missing -> JSONObject()
            is Record.Ready -> now.root
            Record.Unreadable -> return@synchronized false
        }
        change(root)
        val record = file(context)
        val out = try { record.startWrite() } catch (_: IOException) { return false }
        try {
            out.write(root.toString().toByteArray(Charsets.UTF_8))
            record.finishWrite(out)
            true
        } catch (_: IOException) { record.failWrite(out); false }
    }

    private fun copies(root: JSONObject): List<GameCopy> {
        val list = root.optJSONArray("copies") ?: return emptyList()
        return (0 until list.length()).mapNotNull { index ->
            val o = list.optJSONObject(index) ?: return@mapNotNull null
            runCatching {
                val members = o.optJSONArray("members")?.let { array ->
                    (0 until array.length()).map { at ->
                        val m = array.getJSONObject(at)
                        CopyFile(m.getString("sourceDoc"), m.getString("copyDoc"), m.getLong("size"), m.getLong("modified"),
                            m.getString("sha256"))
                    }
                }.orEmpty()
                GameCopy(o.getString("gameId"), o.optString("title"), o.getString("sourceTree"), o.getString("sourceDoc"),
                    o.getLong("size"), o.getLong("modified"), o.getString("sha256"), o.getString("copyTree"),
                    o.getString("copyDoc"), o.getLong("lastUsed"), o.optBoolean("pinned"), members)
            }.getOrNull()
        }
    }

    private fun replace(root: JSONObject, copy: GameCopy) {
        drop(root, copy.gameId)
        val list = root.optJSONArray("copies") ?: JSONArray().also { root.put("copies", it) }
        val members = JSONArray()
        copy.members.forEach { m ->
            members.put(JSONObject().put("sourceDoc", m.sourceDoc).put("copyDoc", m.copyDoc).put("size", m.size)
                .put("modified", m.modified).put("sha256", m.sha256))
        }
        list.put(JSONObject().put("gameId", copy.gameId).put("title", copy.title).put("sourceTree", copy.sourceTree)
            .put("sourceDoc", copy.sourceDoc).put("size", copy.size).put("modified", copy.modified).put("sha256", copy.sha256)
            .put("copyTree", copy.copyTree).put("copyDoc", copy.copyDoc).put("lastUsed", copy.lastUsed).put("pinned", copy.pinned)
            .put("members", members))
    }

    /**
     * A file's identity read from its open descriptor: size, modified time and change time to the nanosecond. The
     * change time moves on any write or rename and no app can set it back. Null when it cannot be read.
     */
    private fun identity(context: Context, uri: Uri): String? = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { held ->
            val stat = android.system.Os.fstat(held.fileDescriptor)
            "${stat.st_size}:${stat.st_mtim.tv_sec}.${stat.st_mtim.tv_nsec}:" +
                "${stat.st_ctim.tv_sec}.${stat.st_ctim.tv_nsec}"
        }
    } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }

    /** The identities recorded for kept files whose bytes were proven, by document address. */
    private fun identities(context: Context): Map<String, String> {
        val held = read(context).optJSONObject(IDENTITIES) ?: return emptyMap()
        return held.keys().asSequence().associateWith { held.optString(it) }
    }

    private fun rememberIdentities(root: JSONObject, proven: Map<String, String>) {
        val held = root.optJSONObject(IDENTITIES) ?: JSONObject().also { root.put(IDENTITIES, it) }
        proven.forEach { (uri, id) -> held.put(uri, id) }
    }

    private fun drop(root: JSONObject, gameId: String) {
        val list = root.optJSONArray("copies") ?: return
        // The identities of the dropped copy's documents go with it (Codex release re-audit 9).
        copies(root).firstOrNull { it.gameId == gameId }?.let { gone ->
            val held = root.optJSONObject(IDENTITIES)
            for (name in listOf(gone.copyDoc) + gone.members.map { it.copyDoc }) {
                held?.remove(DocumentsContract.buildDocumentUriUsingTree(gone.copyTree.toUri(), name).toString())
            }
        }
        val kept = JSONArray()
        for (index in 0 until list.length()) {
            val o = list.optJSONObject(index) ?: continue
            if (o.optString("gameId") != gameId) kept.put(o)
        }
        root.put("copies", kept)
    }

    /** How long Play may spend reading a kept copy whose identity is new; past it the copy is not proven. */
    private const val LAUNCH_VERIFY_MS = 5_000L
    /** Kept files up to this size are read whole at every launch. */
    private const val FULL_CHECK_BYTES = 256L * 1024 * 1024
    private const val VERIFY_BUFFER = 1 shl 20
    private const val IDENTITIES = "identities"
    /** Each kept file's identity as verified for the launch under way, by its document address. */
    private val verified = java.util.concurrent.ConcurrentHashMap<String, String>()
    private const val RECORD = "game-copies.json"
    private const val PART = ".part"
    private const val STAGED = "staged"

    /** A storage volume's own name, as Android's storage provider gives it in a document ID. */
    private val VOLUME = Regex("[A-Za-z0-9-]{1,64}")
    private const val OCTET = "application/octet-stream"
    private const val BUFFER = 1 shl 20
    /** The scanner's own limit for a sheet or playlist. */
    private const val MAX_SHEET = 1_048_576L
    private const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
    /** 32 GiB until the person chooses. */
    const val DEFAULT_LIMIT = 32L * 1024 * 1024 * 1024
    /** Images whose other files follow their own conventions rather than the scanner's sheet grammar (baseline 623). */
    private val CONVENTIONAL = setOf("ccd", "mds", "toc")

    /** A cdrdao FILE, DATAFILE or AUDIOFILE line's quoted file name. */
    private val TOC_FILE = Regex("^\\s*(?:FILE|DATAFILE|AUDIOFILE)\\s+\"([^\"]+)\"", RegexOption.IGNORE_CASE)

    /**
     * The files [name] needs beside it, each with whether it is required, or null when it cannot be told safely:
     * a CloneCD `.ccd` needs its `.img` (its `.sub` when there is one); an Alcohol `.mds` its `.mdf`; a cdrdao `.toc`
     * every file its FILE, DATAFILE or AUDIOFILE lines name, each beside it (no folder, no traversal), at most 64.
     */
    internal fun companions(name: String, toc: ByteArray?): List<Pair<String, Boolean>>? {
        val base = name.substringBeforeLast('.')
        return when (name.substringAfterLast('.', "").lowercase()) {
            "ccd" -> listOf("$base.img" to true, "$base.sub" to false)
            "mds" -> listOf("$base.mdf" to true)
            "toc" -> {
                val text = toc?.toString(Charsets.UTF_8) ?: return null
                val files = text.lineSequence().mapNotNull { TOC_FILE.find(it)?.groupValues?.get(1) }.distinct().toList()
                if (files.isEmpty() || files.size > 64) return null
                if (files.any { it.contains('/') || it.contains('\\') || it == "." || it == ".." || it.isBlank() }) return null
                files.map { it to true }
            }
            else -> null
        }
    }
}

/**
 * Replacing one verified copy set with another without a moment where neither is whole (audit A-14, INV-600). The new
 * files keep the old names, because an emulator's saves sit beside them, so the old set is first renamed aside, the new
 * set renamed into place, the record switched, and only then the old set deleted. A failure at any step deletes what this
 * run placed and puts every set-aside file back under its own name.
 */
internal object CopySwap {
    /** Suffix of an earlier copy's file while its replacement is placed. */
    const val ASIDE = ".previous"

    interface Docs<D> {
        /** The document's current name, or null when it no longer exists. */
        fun exists(doc: D): String?
        fun rename(doc: D, name: String): D?
        fun delete(doc: D): Boolean
    }

    /**
     * Places [fresh] (part, final name) in order, with [earlier] set aside first; [record] gets the placed documents in
     * the same order and returns whether the switch is durable. The placed documents, or null with nothing changed.
     */
    fun <D> swap(docs: Docs<D>, earlier: List<D>, fresh: List<Pair<D, String>>, asideSuffix: String = ASIDE,
        record: (List<D>) -> Boolean): List<D>? {
        val aside = ArrayList<Pair<D, String>>()
        val placed = ArrayList<D>()
        fun undo(): List<D>? {
            placed.forEach { docs.delete(it) }
            aside.forEach { (doc, name) -> docs.rename(doc, name) }
            return null
        }
        for (doc in earlier) {
            val name = docs.exists(doc) ?: continue // already gone: nothing to keep or remove
            aside += (docs.rename(doc, name + asideSuffix) ?: return undo()) to name
        }
        for ((part, name) in fresh) placed += docs.rename(part, name) ?: return undo()
        if (!record(placed.toList())) return undo()
        aside.forEach { (doc, _) -> docs.delete(doc) }
        return placed.toList()
    }

    /**
     * A file [aside] that a swap stopped part-way left under its set-aside name (INV-618): put back as [name] when that
     * name is free, so the earlier copy is whole and its record finds it again; otherwise [current] already holds a
     * newer copy under that name and the set-aside one is deleted. Whether it was settled.
     */
    fun <D> settle(docs: Docs<D>, aside: D, name: String, current: D?): Boolean =
        if (current == null) docs.rename(aside, name) != null else docs.delete(aside)

    /**
     * The name a set-aside file had before its run set it aside (INV-904): the name the run [journaled] with it, or,
     * for an entry from before names were journaled, the set-aside name without its suffix. Never guessed from the
     * name's shape: `track.deadbeef.previous` without a journaled name is `track.deadbeef`.
     */
    fun originalOf(aside: String, journaled: String?): String = journaled ?: aside.removeSuffix(ASIDE)
}
