/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import android.graphics.pdf.PdfRenderer
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.persistence.CoverStyle
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.net.toUri
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchSource
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** One page of a game's manual, drawn for the screen, with its place in the manual. */
internal class ManualPage(val image: ImageBitmap, val index: Int, val count: Int)

/** A game's card: what the user's scraper left for it, and its picture decoded for the screen (either may be absent). */
internal data class GameCardArt(val media: GameMedia?, val picture: ImageBitmap?, val coverKind: MediaKind? = null)

/**
 * Finds and decodes one game's picture and details for its card (IMPLEMENTATION-BASELINE-53 slice B). The user's file is
 * read, never changed: it is decoded at a size for the screen only, and the few most recent cards are kept in memory so
 * moving back and forth through results does not read the card again. Anything that fails leaves the default card.
 */
internal class GameArt(private val context: Context) {
    /** Advances only on title/library changes that require rebuilding search pools, never bulk art downloads. */
    var searchRevision by mutableLongStateOf(0L)
        private set
    private val media = FrontEndMedia(context.contentResolver)
    @Volatile private var libraryRevision = 0L
    private var searchTitlesActive = false
    private val mutatedDuringSearch = HashSet<String>()
    private val titleCache = ConcurrentHashMap<String, String>()
    private val searchTitlesMutex = Mutex()
    private val maxCachedTitles = 100_000
    private val diskTitleCache = SearchTitleCache(context)
    private val diskCacheScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val diskCacheMutex = Mutex()
    private var pendingDiskClear = false
    private val pendingDiskDeletes = HashSet<String>()
    @Volatile private var diskHydrated = false
    @Volatile private var diskStamp: String? = null
    private val launches by lazy { GameLaunches.open(context.applicationContext) }
    private val cards = CoverCardCache(::loadMedia) { uri, width -> decode(uri, width) }
    private val scraped = ScrapedMedia(context)
    private val edits = GameEdits(context)

    /** One complete media observation; inaccessible game folders never establish a negative cached result. */
    private suspend fun loadMedia(gameId: String): CoverMediaRead {
        val source = launches.source(gameId) as? LaunchSource.Ready
        // The person's hand edits above everything found (IMP-32.04, INV-684).
        val found = GameEdits.overlay(edits.media(gameId),
            merged(source?.let { media.find(it.treeUri.toUri(), it.documentId) }, scraped.read(gameId)))
        return CoverMediaRead(found, cacheable = source != null)
    }

    /** Shared bounded card request; style, width and current media revision own its publication. */
    suspend fun card(gameId: String, widthPx: Int, style: CoverStyle = CoverStyle.Flat): GameCardArt =
        withContext(Dispatchers.IO) { cards.card(gameId, widthPx, style) }

    /**
     * [card], or an empty card when it cannot be read. A cancelled load is never an empty card: it is passed on, so a load
     * the card replaced (its size or art changed) can never write "No picture" over the newer load's picture (found on the
     * Odin 2026-09-28: Mario Golf's list card read its box, then the cancelled first load overwrote it; INV-203).
     */
    suspend fun cardOrEmpty(gameId: String, widthPx: Int, style: CoverStyle = CoverStyle.Flat): GameCardArt =
        emptyOnFailure { card(gameId, widthPx, style) }

    /**
     * How many times [gameId]'s art has changed while the app runs. Cards read it as a key, so a scrape redraws the game's
     * card in the list and in the game view alike (found on the Odin 2026-09-28: the list kept the old picture).
     */
    fun version(gameId: String): Long = cards.version(gameId)

    /**
     * Whether [gameId] already has a picture, the user's own or a scraped one, without decoding it: a scrape of many games
     * skips those (Doug 2026-09-28: "Skip them"). A game whose folder cannot be read counts as having none.
     */
    suspend fun hasPicture(gameId: String): Boolean = cards.media(gameId)?.image?.let { true } ?: withContext(Dispatchers.IO) {
        val source = launches.source(gameId) as? LaunchSource.Ready
        GameEdits.overlay(edits.media(gameId),
            merged(source?.let { media.find(it.treeUri.toUri(), it.documentId) }, scraped.read(gameId)))?.image != null
    }

    /** Reads artwork roles for scrape admission without decoding a card. */
    suspend fun scrapeMedia(gameId: String): GameMedia? =
        cards.media(gameId)?.takeIf { it.hasBoxArt } ?: withContext(Dispatchers.IO) { loadMedia(gameId).media }

    /** What was found for [gameId] without the person's hand edits: what an emptied edit field shows again (IMP-32.04). */
    suspend fun found(gameId: String): GameMedia? = withContext(Dispatchers.IO) {
        val source = launches.source(gameId) as? LaunchSource.Ready
        merged(source?.let { media.find(it.treeUri.toUri(), it.documentId) }, scraped.read(gameId))
    }

    /**
     * Lightweight `gamelist.xml` `<genre>` lookup for the Slot Machine reel; never walks image/video subfolders.
     */
    suspend fun gamelistGenre(gameId: String): String? = withContext(Dispatchers.IO) {
        val source = launches.source(gameId) as? LaunchSource.Ready ?: return@withContext null
        media.findGenre(source.treeUri.toUri(), source.documentId)
    }

    /**
     * Lightweight `gamelist.xml` / `.dat` release-year lookup for the Time Machine; never walks media subfolders.
     */
    suspend fun gamelistYear(gameId: String): String? = withContext(Dispatchers.IO) {
        val source = launches.source(gameId) as? LaunchSource.Ready ?: return@withContext null
        media.findYear(source.treeUri.toUri(), source.documentId)
    }

    /** The person's own edits for [gameId] alone (IMP-32.04). */
    suspend fun edits(gameId: String): GameMedia? = withContext(Dispatchers.IO) { edits.media(gameId) }

    /** Forgets [gameId]'s card and tells every card showing it to read it again (after a scrape). */
    @Synchronized
    fun changed(gameId: String, refreshSearch: Boolean = true) {
        cards.changed(gameId)
        titleCache.remove(gameId)
        pendingDiskDeletes.add(gameId)
        diskCacheScope.launch { flushPendingDiskMutations() }
        if (searchTitlesActive) mutatedDuringSearch.add(gameId)
        if (refreshSearch) searchRevision++
    }

    /** Publishes accumulated bulk-scrape title updates to search pools once a batch finishes or pauses. */
    @Synchronized
    fun refreshSearch() {
        searchRevision++
    }

    /** Clears cached titles and folder listings after a scan publishes or library folders change. */
    @Synchronized
    fun onLibraryChanged() {
        titleCache.clear()
        diskHydrated = false
        diskStamp = null
        pendingDiskClear = true
        pendingDiskDeletes.clear()
        diskCacheScope.launch { flushPendingDiskMutations() }
        media.forget()
        mutatedDuringSearch.clear()
        libraryRevision++
        searchRevision++
    }

    private suspend fun flushPendingDiskMutations() {
        diskCacheMutex.withLock {
            while (true) {
                val (doClear, deletes) = synchronized(this@GameArt) {
                    val clearNow = pendingDiskClear
                    pendingDiskClear = false
                    val delNow = if (clearNow || pendingDiskDeletes.isEmpty()) emptyList()
                    else ArrayList(pendingDiskDeletes).also { pendingDiskDeletes.clear() }
                    clearNow to delNow
                }
                if (!doClear && deletes.isEmpty()) break
                if (doClear) diskTitleCache.clear()
                else for (id in deletes) diskTitleCache.delete(id)
            }
        }
    }

    /** Same title precedence as the card, without decoding pictures or listing media subfolders. */
    suspend fun searchTitles(ids: List<String>): Map<String, String> = withContext(Dispatchers.IO) {
        searchTitlesMutex.withLock {
            for (attempt in 0..1) {
                val beforeHydrate = synchronized(this@GameArt) {
                    searchTitlesActive = true
                    mutatedDuringSearch.clear()
                    libraryRevision
                }
                try {
                    flushPendingDiskMutations()
                    hydrateTitleCacheFromDisk(beforeHydrate)
                    val titles = HashMap<String, String>(ids.size)
                    val missing = ArrayList<String>()
                    val beforeLibrary = synchronized(this@GameArt) {
                        for (id in ids) {
                            val cached = titleCache[id]
                            if (cached != null) {
                                if (cached.isNotEmpty()) titles[id] = cached
                            } else {
                                missing.add(id)
                            }
                        }
                        libraryRevision
                    }
                    if (beforeLibrary != beforeHydrate && attempt == 0) continue
                    if (missing.isEmpty()) return@withLock titles
                    val (resolved, resolvedBrowseId) = resolveMissingTitles(missing, beforeLibrary)
                    val (recheckLibrary, mutated, toPersist) = synchronized(this@GameArt) {
                        val cacheValid = beforeLibrary == libraryRevision
                        val changedIds = if (mutatedDuringSearch.isEmpty()) emptySet()
                        else HashSet(mutatedDuringSearch)
                        val persist = if (cacheValid) HashMap<String, String>(resolved.size) else null
                        for ((id, resolvedTitle, cacheable) in resolved) {
                            if (resolvedTitle != null && id !in changedIds) titles[id] = resolvedTitle
                            if (persist != null && cacheable && id !in changedIds) {
                                persist[id] = resolvedTitle ?: NO_TITLE
                            }
                        }
                        Triple(!cacheValid, changedIds, persist)
                    }
                    if (!recheckLibrary && toPersist != null && toPersist.isNotEmpty()) {
                        val stamp = resolvedBrowseId?.let { "$it|e:${edits.editStamp()}" } ?: diskStamp
                        if (stamp != null) {
                            diskCacheMutex.withLock {
                                flushPendingDiskMutationsLocked()
                                val persistNow = synchronized(this@GameArt) {
                                    if (beforeLibrary == libraryRevision && !pendingDiskClear) {
                                        toPersist.filterKeys { it !in mutatedDuringSearch }
                                    } else {
                                        null
                                    }
                                }
                                if (!persistNow.isNullOrEmpty()) {
                                    diskStamp = stamp
                                    diskTitleCache.putAll(stamp, persistNow)
                                }
                            }
                        }
                    }
                    if (recheckLibrary && attempt == 0) continue
                    if (mutated.isNotEmpty()) {
                        val affected = ids.filter { it in mutated }
                        val (fresh, _) = resolveMissingTitles(affected, cacheLibrary = -1L)
                        for ((id, freshTitle, _) in fresh) {
                            if (freshTitle != null) titles[id] = freshTitle else titles.remove(id)
                        }
                    }
                    return@withLock titles
                } finally {
                    synchronized(this@GameArt) {
                        searchTitlesActive = false
                        mutatedDuringSearch.clear()
                    }
                }
            }
            emptyMap()
        }
    }

    private fun flushPendingDiskMutationsLocked() {
        while (true) {
            val (doClear, deletes) = synchronized(this@GameArt) {
                val clearNow = pendingDiskClear
                pendingDiskClear = false
                val delNow = if (clearNow || pendingDiskDeletes.isEmpty()) emptyList()
                else ArrayList(pendingDiskDeletes).also { pendingDiskDeletes.clear() }
                clearNow to delNow
            }
            if (!doClear && deletes.isEmpty()) break
            if (doClear) diskTitleCache.clear()
            else for (id in deletes) diskTitleCache.delete(id)
        }
    }

    private suspend fun hydrateTitleCacheFromDisk(beforeLibrary: Long) {
        if (diskHydrated) return
        val browseId = launches.currentBrowseId() ?: return
        val stamp = "$browseId|e:${edits.editStamp()}"
        val cached = diskCacheMutex.withLock {
            flushPendingDiskMutationsLocked()
            diskTitleCache.readAll(stamp)
        }
        synchronized(this@GameArt) {
            if (beforeLibrary != libraryRevision) return
            diskStamp = stamp
            diskHydrated = true
            if (cached != null && cached.isNotEmpty()) {
                for ((id, title) in cached) {
                    if (id !in mutatedDuringSearch) titleCache.putIfAbsent(id, title)
                }
            }
        }
    }

    private fun commitResolvedBatch(beforeLibrary: Long, batch: List<Triple<String, String?, Boolean>>) {
        if (beforeLibrary < 0L || batch.isEmpty()) return
        synchronized(this@GameArt) {
            if (beforeLibrary != libraryRevision) return
            if (titleCache.size + batch.size > maxCachedTitles) titleCache.clear()
            for ((id, resolvedTitle, cacheable) in batch) {
                if (!cacheable || id in mutatedDuringSearch) continue
                titleCache[id] = resolvedTitle ?: NO_TITLE
            }
        }
    }

    private suspend fun resolveMissingTitles(
        missing: List<String>,
        cacheLibrary: Long,
    ): Pair<List<Triple<String, String?, Boolean>>, String?> {
        val editedFolders = edits.editedFolderSet()
        val scrapedFolders = scraped.scrapedFolderSet()
        fun editTitle(id: String): String? =
            if (GameEdits.folderName(id) in editedFolders) edits.readTitle(id) else null
        fun scrapedTitle(id: String): String? =
            if (ScrapedMedia.folderName(id) in scrapedFolders) {
                scraped.readTitle(id)
            } else null

        val snapshot = launches.searchSources()
        val sources = LinkedHashMap<String, LaunchSource.Ready>()
        val cacheableUnbacked = HashSet<String>()
        if (snapshot != null) {
            for (id in missing) {
                val ready = snapshot.ready[id]
                if (ready != null) {
                    sources[id] = ready
                } else if (id !in snapshot.unreadyIds) {
                    cacheableUnbacked.add(id)
                }
            }
        }
        val folders = sources.entries.groupBy { (_, source) ->
            source.treeUri to source.documentId.substringBeforeLast('/', "")
        }
        val permits = Semaphore(12)
        // Triple(id, resolvedTitle, cacheable)
        val resolved = coroutineScope {
            val folderJobs = folders.values.map { folder ->
                async(Dispatchers.IO) {
                    permits.withPermit {
                        var folderUnreadable = false
                        val batch = buildList<Triple<String, String?, Boolean>>(folder.size) {
                            for ((id, source) in folder) {
                                currentCoroutineContext().ensureActive()
                                val edited = editTitle(id)
                                if (edited != null) {
                                    add(Triple(id, edited, true))
                                    continue
                                }
                                if (folderUnreadable) {
                                    add(Triple(id, scrapedTitle(id), false))
                                    continue
                                }
                                val front = media.findTitle(source.treeUri.toUri(), source.documentId)
                                if (!front.cacheable) folderUnreadable = true
                                val title = front.title ?: scrapedTitle(id)
                                add(Triple(id, title, front.cacheable))
                            }
                        }
                        commitResolvedBatch(cacheLibrary, batch)
                        batch
                    }
                }
            }
            val unbacked = missing.filter { it !in sources }
            val unbackedJobs = unbacked.chunked(128).map { chunk ->
                async(Dispatchers.IO) {
                    permits.withPermit {
                        val batch = chunk.map { id ->
                            currentCoroutineContext().ensureActive()
                            val edited = editTitle(id)
                            val title = edited ?: scrapedTitle(id)
                            Triple(id, title, edited != null || id in cacheableUnbacked)
                        }
                        commitResolvedBatch(cacheLibrary, batch)
                        batch
                    }
                }
            }
            (folderJobs + unbackedJobs).awaitAll().flatten()
        }
        return resolved to snapshot?.browseId
    }

    /** One of the game's pictures for the game view, no wider than [widthPx]; null when it cannot be read. */
    suspend fun picture(uri: Uri, widthPx: Int): ImageBitmap? = withContext(Dispatchers.IO) { decode(uri, widthPx) }

    /**
     * Page [index] of a manual PDF, drawn no wider than [widthPx], with the page count; null when the file cannot be read.
     * The user's file is only read (INV-195).
     */
    suspend fun manualPage(uri: Uri, index: Int, widthPx: Int): ManualPage? = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
                PdfRenderer(fd).use { pdf ->
                    if (pdf.pageCount == 0) return@use null
                    val at = index.coerceIn(0, pdf.pageCount - 1)
                    pdf.openPage(at).use { page ->
                        val width = widthPx.coerceIn(1, MAX_PAGE_WIDTH)
                        val height = (width.toLong() * page.height / page.width.coerceAtLeast(1)).toInt().coerceIn(1, MAX_PAGE_WIDTH * 2)
                        val bitmap = androidx.core.graphics.createBitmap(width, height)
                        bitmap.eraseColor(android.graphics.Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        ManualPage(bitmap.asImageBitmap(), at, pdf.pageCount)
                    }
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // A damaged or protected manual only means its tab says it cannot be shown.
        }
    }

    private fun decode(uri: Uri, widthPx: Int): ImageBitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0 || width.toLong() * height > MAX_PIXELS) null
        else {
            var sample = 1
            while (width / (sample * 2) >= widthPx) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }?.asImageBitmap()
        }
    } catch (_: Exception) {
        null // An unreadable or broken picture only means the card shows no picture.
    }

    companion object {
        // Holds only the application context (below), which lives as long as the process: not an activity leak.
        @android.annotation.SuppressLint("StaticFieldLeak")
        @Volatile private var one: GameArt? = null

        /** The app's one art loader, so every page's cards share its memory and hear when a game's art changes. */
        fun shared(context: Context): GameArt {
            val application = context.applicationContext
            return one?.takeIf { it.context === application } ?: synchronized(this) {
                one?.takeIf { it.context === application } ?: GameArt(application).also { one = it }
            }
        }

        /**
         * The user's media with ScreenScraper's filling its gaps: every kind and detail the user has is theirs; a kind or detail
         * they lack comes from the scrape. The card's picture is the user's when they have one (INV-200).
         */
        internal fun merged(user: GameMedia?, scraped: GameMedia?): GameMedia? = when {
            scraped == null -> user
            user == null -> scraped
            else -> GameMedia(user.title ?: scraped.title, user.description ?: scraped.description, user.year ?: scraped.year,
                user.publisher ?: scraped.publisher, user.image ?: scraped.image, scraped.kinds + user.kinds,
                genre = user.genre ?: scraped.genre)
        }

        /**
         * [load]'s card, or an empty one when it fails; a cancelled load is passed on as its cancellation, never empty
         * (INV-203). That includes a load cancelled while it failed another way: kotlinx reports the other failure,
         * not the cancellation (found October 15, 2026, on API 30: the cancelled load still handed back an empty card;
         * INV-564).
         */
        internal suspend fun emptyOnFailure(load: suspend () -> GameCardArt): GameCardArt = try {
            load()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            GameCardArt(null, null)
        }

        /** Sentinel cached when a game is proven to have no custom display title, avoiding repeated cold SAF walks. */
        private const val NO_TITLE = ""
        /** A picture larger than this is not decoded (a 32-megapixel image), so one file cannot exhaust memory. */
        private const val MAX_PIXELS = 32L * 1024 * 1024
        /** A manual page is drawn at most this wide, so one page cannot exhaust memory on a small device. */
        private const val MAX_PAGE_WIDTH = 1600
    }
}
