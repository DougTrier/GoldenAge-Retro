/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Xml
import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.xmlpull.v1.XmlPullParser

/**
 * The kinds of media a scraper saves, each a tab in the game view (Doug, 2026-09-27: "tabs for the Game cartridge or CD
 * but if not available we use whatever scraped content we have"). [PICTURE] is a scraper's combined picture (Skraper's mix).
 */
internal enum class MediaKind {
    PICTURE, BOX, PHYSICAL, SCREENSHOT,
    /** Fan art, a logo (wheel or marquee) and a video preview (IMP-09.12, Doug 2026-09-28). */
    FANART, LOGO, VIDEO,
    MANUAL,
    /** Existing 3D-box image, independently selectable; never a generated model. */
    BOX3D,
}

/**
 * What another front-end or scraper left beside one game: its details, the picture its card shows ([image]), and every kind
 * of media found ([kinds]; a manual is a PDF). Every field is optional. [ownCover] is the cover the person chose by hand
 * (IMP-32.04), shown on the card in every cover style.
 */
internal data class GameMedia(val title: String?, val description: String?, val year: String?, val publisher: String?,
    val image: Uri?, val kinds: Map<MediaKind, Uri> = emptyMap(), val ownCover: Uri? = null,
    val genre: String? = null) {
    val hasBoxArt: Boolean get() = ownCover != null || MediaKind.BOX in kinds || MediaKind.BOX3D in kinds

    val isEmpty: Boolean get() = title == null && description == null && year == null && publisher == null && image == null &&
        kinds.isEmpty() && genre == null
}

/**
 * Reads, never writes, the media a scraper the user already runs left beside their games (IMPLEMENTATION-BASELINE-53,
 * LAUNCHER-PARITY-DECISIONS §9: imported like bookmarks). Two layouts are read from the game's own folder:
 * - Skraper's generic output: `media/images/<game file name>.png` and a Logiqx list (`<System>.dat`) naming each file;
 * - an EmulationStation `gamelist.xml`, whose image paths stay inside the folder.
 *
 * Nothing is fetched from a network, generated or copied into the user's folders. The files are the user's and untrusted:
 * lists are read with document declarations off (no external entities), sizes and entry counts are bounded, and a
 * missing, unreadable or malformed file only means the game keeps its default look.
 */
internal class FrontEndMedia(private val resolver: ContentResolver) {
    private data class FolderKey(val tree: Uri, val parent: String)
    private var folderRevision = 0L
    // Game cards from one folder often appear together. Share the first listing without
    // holding the cache lock across provider calls or retaining locks for every folder.
    private val folderReads = Array(FOLDER_CACHE) { Mutex() }
    private val folders = object : LinkedHashMap<FolderKey, Folder>(FOLDER_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<FolderKey, Folder>?) = size > FOLDER_CACHE
    }
    private val titleFolders = object : LinkedHashMap<FolderKey, FolderTitles>(TITLE_FOLDER_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<FolderKey, FolderTitles>?) = size > TITLE_FOLDER_CACHE
    }

    /** Result of a title-only lookup; [cacheable] is false on transient SAF read failure so misses are never sticky. */
    internal data class TitleLookup(val title: String?, val cacheable: Boolean)

    /**
     * Reads only the game's display title from `.dat` / `gamelist.xml` in its parent folder, without listing media
     * subfolders (`images/`, `videos/`, `boxes/`, etc.). Matches [find]'s title precedence exactly.
     */
    fun findTitle(treeUri: Uri, documentId: String): TitleLookup {
        val slash = documentId.lastIndexOf('/')
        if (slash <= 0) return TitleLookup(null, cacheable = true)
        val parent = documentId.substring(0, slash)
        val fileName = documentId.substring(slash + 1)
        val key = FolderKey(treeUri, parent)
        val revision: Long
        val cachedFull: Folder?
        val cachedTitles: FolderTitles?
        synchronized(folders) {
            revision = folderRevision
            cachedFull = folders[key]
            cachedTitles = if (cachedFull == null) titleFolders[key] else null
        }
        if (cachedFull != null) {
            val details = cachedFull.details[fileName] ?: cachedFull.detailsByTitle[titleKey(fileName)]
            return TitleLookup(details?.title, cacheable = true)
        }
        val ft = cachedTitles ?: readTitles(treeUri, parent)?.also { found ->
            synchronized(folders) {
                if (folderRevision != revision) throw kotlinx.coroutines.CancellationException("Media folders changed")
                titleFolders[key] = found
            }
        } ?: return TitleLookup(null, cacheable = false)
        val entry = ft.entries[fileName] ?: ft.byTitle[titleKey(fileName)]
        return TitleLookup(entry?.title, cacheable = true)
    }

    /**
     * Reads only the game's `<genre>` from `gamelist.xml` in its parent folder, reusing the lightweight [titleFolders]
     * cache without listing any media subfolders (`images/`, `videos/`, `boxes/`, etc.).
     */
    fun findGenre(treeUri: Uri, documentId: String): String? {
        val slash = documentId.lastIndexOf('/')
        if (slash <= 0) return null
        val parent = documentId.substring(0, slash)
        val fileName = documentId.substring(slash + 1)
        val key = FolderKey(treeUri, parent)
        val revision: Long
        val cachedFull: Folder?
        val cachedTitles: FolderTitles?
        synchronized(folders) {
            revision = folderRevision
            cachedFull = folders[key]
            cachedTitles = if (cachedFull == null) titleFolders[key] else null
        }
        if (cachedFull != null) {
            val details = cachedFull.details[fileName] ?: cachedFull.detailsByTitle[titleKey(fileName)]
            return details?.genre
        }
        val ft = cachedTitles ?: readTitles(treeUri, parent)?.also { found ->
            synchronized(folders) {
                if (folderRevision != revision) throw kotlinx.coroutines.CancellationException("Media folders changed")
                titleFolders[key] = found
            }
        } ?: return null
        val entry = ft.entries[fileName] ?: ft.byTitle[titleKey(fileName)]
        return entry?.genre
    }

    /**
     * Reads only the game's release `<year>` / `<releasedate>` from `.dat` / `gamelist.xml` in its parent folder,
     * reusing the lightweight [titleFolders] cache without listing any media subfolders.
     */
    fun findYear(treeUri: Uri, documentId: String): String? {
        val slash = documentId.lastIndexOf('/')
        if (slash <= 0) return null
        val parent = documentId.substring(0, slash)
        val fileName = documentId.substring(slash + 1)
        val key = FolderKey(treeUri, parent)
        val revision: Long
        val cachedFull: Folder?
        val cachedTitles: FolderTitles?
        synchronized(folders) {
            revision = folderRevision
            cachedFull = folders[key]
            cachedTitles = if (cachedFull == null) titleFolders[key] else null
        }
        if (cachedFull != null) {
            val details = cachedFull.details[fileName] ?: cachedFull.detailsByTitle[titleKey(fileName)]
            return details?.releaseDate ?: details?.year
        }
        val ft = cachedTitles ?: readTitles(treeUri, parent)?.also { found ->
            synchronized(folders) {
                if (folderRevision != revision) throw kotlinx.coroutines.CancellationException("Media folders changed")
                titleFolders[key] = found
            }
        } ?: return null
        val entry = ft.entries[fileName] ?: ft.byTitle[titleKey(fileName)]
        return entry?.releaseDate ?: entry?.year
    }

    /** Concurrent requests for the same folder share a listing until the next cache invalidation. */
    private suspend fun folder(key: FolderKey): Folder {
        val revision = synchronized(folders) {
            folders[key]?.let { return it }
            folderRevision
        }
        val gate = folderReads[(key.hashCode() and Int.MAX_VALUE) % folderReads.size]
        return gate.withLock {
            synchronized(folders) {
                if (folderRevision != revision) throw kotlinx.coroutines.CancellationException("Media folders changed")
                folders[key]?.let { return@withLock it }
            }
            currentCoroutineContext().ensureActive()
            val found = read(key.tree, key.parent)
            currentCoroutineContext().ensureActive()
            synchronized(folders) {
                if (folderRevision != revision) throw kotlinx.coroutines.CancellationException("Media folders changed")
                folders[key] = found
            }
            found
        }
    }

    /** The media for the game at [documentId] in the granted [treeUri], or null when there is none. */
    suspend fun find(treeUri: Uri, documentId: String): GameMedia? {
        val slash = documentId.lastIndexOf('/')
        if (slash <= 0) return null
        val parent = documentId.substring(0, slash)
        val fileName = documentId.substring(slash + 1)
        val folder = folder(FolderKey(treeUri, parent))
        // The exact file name first (the scraper's own match); then the game's title, for the same game under another
        // file name, such as "Burnout Dominator.iso" scraped on a PC and "Burnout Dominator (USA).cso" on the Odin.
        val title = titleKey(fileName)
        val details = folder.details[fileName] ?: folder.detailsByTitle[title]
        fun listed(path: String?) = path?.let { folder.files[it] ?: folder.path(it) { id -> list(treeUri, id) } }
        val base = baseName(fileName)
        val found = java.util.EnumMap<MediaKind, String>(MediaKind::class.java)
        MediaKind.entries.forEach { kind -> (folder.kinds[kind]?.get(base) ?: folder.kindsByTitle[kind]?.get(title))?.let { found[kind] = it } }
        // A gamelist's own paths name the game's picture, cover and manual exactly, so they win over folder names.
        listed(details?.image)?.let { found[MediaKind.PICTURE] = it }
        listed(details?.thumbnail)?.let { found[MediaKind.BOX] = it }
        listed(details?.manual)?.let { found[MediaKind.MANUAL] = it }
        listed(details?.marquee)?.let { found[MediaKind.LOGO] = it }
        listed(details?.video)?.let { found[MediaKind.VIDEO] = it }
        listed(details?.fanart)?.let { found[MediaKind.FANART] = it }
        val uris = found.mapValues { DocumentsContract.buildDocumentUriUsingTree(treeUri, it.value) }
        val card = CARD_ORDER.firstNotNullOfOrNull { uris[it] }
        val media = GameMedia(details?.title, details?.description, details?.year, details?.publisher, card, uris,
            genre = details?.genre)
        return media.takeUnless { it.isEmpty }
    }

    /** Forgets what was read, so the next look sees the user's latest files (after a scan, or when a folder changes). */
    fun forget() = synchronized(folders) {
        check(folderRevision < Long.MAX_VALUE)
        folderRevision++
        folders.clear()
        titleFolders.clear()
    }

    internal class Details(val title: String?, val description: String?, val year: String?, val publisher: String?,
        val image: String?, val thumbnail: String? = null, val manual: String? = null, val marquee: String? = null,
        val video: String? = null, val fanart: String? = null, val genre: String? = null, val releaseDate: String? = null)

    /**
     * One game folder: its list details by game file name, pictures by base name, and gamelist image paths. A gamelist may
     * keep pictures in any sub-folder (Skraper's `downloaded_images`, found on the Odin 2026-09-27, not only `media`), so
     * its paths are followed one folder at a time, each folder listed once.
     */
    private class Folder(val id: String, val details: Map<String, Details>, val kinds: Map<MediaKind, Map<String, String>>,
        val files: Map<String, String>) {
        private val listings = HashMap<String, List<Child>?>()
        val detailsByTitle = byTitle(details)
        val kindsByTitle = kinds.mapValues { byTitle(it.value) }

        fun path(path: String, list: (String) -> List<Child>?): String? = synchronized(listings) {
            follow(id, path) { folder -> listings.getOrPut(folder) { list(folder) } }
        }
    }

    private class TitleEntry(val title: String?, val genre: String? = null, val year: String? = null, val releaseDate: String? = null)

    private class FolderTitles(val entries: Map<String, TitleEntry>) {
        val byTitle: Map<String, TitleEntry> = byTitle(entries)
    }

    private fun readTitles(treeUri: Uri, parent: String): FolderTitles? {
        val children = list(treeUri, parent) ?: return null
        val details = HashMap<String, Details>()
        children.filter { !it.directory && it.name.endsWith(".dat", ignoreCase = true) && it.size in 1..MAX_LIST_BYTES }
            .forEach { open(treeUri, it.id)?.use { input -> readDat(input, details) } }
        children.firstOrNull { !it.directory && it.name.equals("gamelist.xml", ignoreCase = true) && it.size in 1..MAX_LIST_BYTES }
            ?.let { open(treeUri, it.id)?.use { input -> readGamelist(input, details) } }
        if (details.isEmpty()) return EMPTY_TITLES
        val map = HashMap<String, TitleEntry>(details.size)
        for ((k, v) in details) map[k] = TitleEntry(v.title, v.genre, v.year, v.releaseDate)
        return FolderTitles(map)
    }

    private fun read(treeUri: Uri, parent: String): Folder {
        val children = list(treeUri, parent) ?: return Folder(parent, emptyMap(), emptyMap(), emptyMap())
        val details = HashMap<String, Details>()
        val files = HashMap<String, String>()
        children.filter { !it.directory && it.name.endsWith(".dat", ignoreCase = true) && it.size in 1..MAX_LIST_BYTES }
            .forEach { open(treeUri, it.id)?.use { input -> readDat(input, details) } }
        children.firstOrNull { !it.directory && it.name.equals("gamelist.xml", ignoreCase = true) && it.size in 1..MAX_LIST_BYTES }
            ?.let { open(treeUri, it.id)?.use { input -> readGamelist(input, details) } }
        // Media folders by what their names mean, under `media` (Skraper) or beside the games (`downloaded_images`, `manuals`):
        // users keep their media in many layouts, and an unknown folder is simply not read.
        val kinds = HashMap<MediaKind, HashMap<String, String>>()
        fun take(prefix: String, sub: Child) {
            val kind = kindOf(sub.name) ?: return
            val entries = list(treeUri, sub.id) ?: return
            entries.filter { !it.directory }.forEach { entry ->
                files["$prefix${sub.name}/${entry.name}"] = entry.id
                val fits = when (kind) {
                    MediaKind.MANUAL -> entry.name.endsWith(".pdf", ignoreCase = true)
                    MediaKind.VIDEO -> VIDEO_FILES.any { ext -> entry.name.endsWith(ext, ignoreCase = true) }
                    else -> IMAGE.any { ext -> entry.name.endsWith(ext, ignoreCase = true) }
                }
                if (fits) kinds.getOrPut(kind) { HashMap() }[baseName(entry.name)] = entry.id
            }
        }
        children.filter { it.directory }.forEach { dir ->
            if (dir.name.equals("media", ignoreCase = true)) list(treeUri, dir.id)?.filter { it.directory }?.forEach { take("media/", it) }
            else take("", dir)
        }
        return Folder(parent, details, kinds, files)
    }

    internal data class Child(val id: String, val name: String, val directory: Boolean, val size: Long)

    private fun list(treeUri: Uri, documentId: String): List<Child>? = try {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        resolver.query(uri, COLUMNS, null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext() && size < MAX_CHILDREN) {
                    add(Child(c.getString(0) ?: continue, c.getString(1) ?: continue,
                        c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR, if (c.isNull(3)) 0 else c.getLong(3)))
                }
            }
        }
    } catch (_: Exception) {
        null // A folder we cannot list has no media; the game keeps its default look.
    }

    private fun open(treeUri: Uri, documentId: String): InputStream? = try {
        resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId))
    } catch (_: Exception) {
        null
    }

    internal companion object {
        const val MAX_LIST_BYTES: Long = 32L * 1024 * 1024
        const val MAX_ENTRIES: Int = 50_000
        const val MAX_TEXT: Int = 4_000
        private const val MAX_CHILDREN = 100_000
        private const val FOLDER_CACHE = 64
        private const val TITLE_FOLDER_CACHE = 2048
        private val EMPTY_TITLES = FolderTitles(emptyMap())
        private val IMAGE = listOf(".png", ".jpg", ".jpeg", ".webp")
        private val COLUMNS = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE)

        fun baseName(name: String): String = name.substringBeforeLast('.')

        /** The card shows the richest picture there is: the combined picture, then the box, a screenshot, the disc. */
        private val CARD_ORDER = listOf(MediaKind.PICTURE, MediaKind.BOX, MediaKind.SCREENSHOT, MediaKind.PHYSICAL, MediaKind.FANART, MediaKind.BOX3D)
        private val VIDEO_FILES = listOf(".mp4", ".webm", ".mkv", ".m4v", ".3gp")

        /** What a media folder's name means, in the layouts of Skraper, EmulationStation and ES-DE; null when unknown. */
        fun kindOf(folder: String): MediaKind? = KIND_FOLDERS[folder.lowercase().replace("-", "").replace("_", "").replace(" ", "")]

        private val KIND_FOLDERS: Map<String, MediaKind> = buildMap {
            listOf("images", "image", "mix", "mixrbv1", "mixrbv2", "downloadedimages", "miximages").forEach { put(it, MediaKind.PICTURE) }
            listOf("box2dfront", "box", "boxes", "boxart", "cover", "covers", "boxfront", "thumbnails")
                .forEach { put(it, MediaKind.BOX) }
            listOf("box3d", "3dboxes").forEach { put(it, MediaKind.BOX3D) }
            listOf("support", "physicalmedia", "cartridge", "cartridges", "disc", "discs", "cd", "cds", "label", "labels")
                .forEach { put(it, MediaKind.PHYSICAL) }
            listOf("screenshot", "screenshots", "snap", "snaps", "ss", "titlescreen", "titlescreens").forEach { put(it, MediaKind.SCREENSHOT) }
            listOf("manual", "manuals").forEach { put(it, MediaKind.MANUAL) }
            listOf("fanart", "fanarts", "background", "backgrounds").forEach { put(it, MediaKind.FANART) }
            listOf("wheel", "wheels", "logo", "logos", "marquee", "marquees", "wheelcarbon", "wheelsteel").forEach { put(it, MediaKind.LOGO) }
            listOf("video", "videos", "videonormalized", "snapvideo", "snapvideos").forEach { put(it, MediaKind.VIDEO) }
        }

        /**
         * A game's title for matching another copy of the same game: the file name without its extension, bracketed tags,
         * region words and punctuation, in lower case ("Burnout Dominator (USA).cso" and "Burnout Dominator.iso" are both
         * "burnout dominator"). Empty when nothing is left.
         */
        fun titleKey(name: String): String {
            val stem = name.substringAfterLast('/').let { n -> IMAGE_OR_GAME.find(n)?.let { n.substring(0, it.range.first) } ?: n }
            return stem.lowercase().replace(TAG, " ").split(WORD).filter { it.isNotEmpty() && it !in REGIONS }.joinToString(" ")
        }

        /** [entries] by [titleKey]; a title two entries share is left out, so a game never borrows another's art. */
        fun <V> byTitle(entries: Map<String, V>): Map<String, V> {
            val seen = HashMap<String, V>()
            val shared = HashSet<String>()
            entries.forEach { (name, value) ->
                val key = titleKey(name)
                if (key.isEmpty() || key in shared) return@forEach
                if (seen.put(key, value) != null) { seen.remove(key); shared += key }
            }
            return seen
        }

        private val IMAGE_OR_GAME = Regex("""\.[A-Za-z0-9]{1,5}$""")
        private val TAG = Regex("""[(\[][^)\]]*[)\]]""")
        private val WORD = Regex("""[^\p{L}\p{N}]+""")
        private val REGIONS = setOf("usa", "us", "eur", "europe", "jpn", "japan", "world", "en")

        private fun parser(input: InputStream): XmlPullParser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(input, null)
        }

        private fun clean(text: String?): String? = text?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_TEXT)

        /** A Logiqx list, as Skraper writes it: `<game name>` with `<description>`, `<year>`, `<manufacturer>`, `<rom name>`. */
        fun readDat(input: InputStream, into: MutableMap<String, Details>) = guarded {
            val p = parser(input)
            if (!root(p, "datafile")) return@guarded
            var title: String? = null; var description: String? = null; var year: String? = null; var maker: String? = null
            val roms = ArrayList<String>()
            while (p.next() != XmlPullParser.END_DOCUMENT && into.size < MAX_ENTRIES) {
                if (p.eventType == XmlPullParser.START_TAG && p.depth == 2 && (p.name == "game" || p.name == "machine")) {
                    title = clean(p.getAttributeValue(null, "name")); description = null; year = null; maker = null; roms.clear()
                } else if (p.eventType == XmlPullParser.START_TAG && p.depth == 3) when (p.name) {
                    "description" -> description = clean(p.nextText())
                    "year" -> year = clean(p.nextText())
                    "manufacturer" -> maker = clean(p.nextText())
                    "rom" -> p.getAttributeValue(null, "name")?.let(roms::add)
                } else if (p.eventType == XmlPullParser.END_TAG && p.depth == 2 && (p.name == "game" || p.name == "machine")) {
                    // A Logiqx description is the game's name when it is short (No-Intro lists); a long one is prose.
                    val prose = description?.takeIf { it != title && it.length > PROSE }
                    roms.forEach { into.putIfAbsent(it, Details(title, prose, year, maker, null)) }
                }
            }
        }

        /** An EmulationStation `gamelist.xml`: `<game>` with `<path>`, `<name>`, `<desc>`, `<releasedate>`, `<publisher>`, `<image>`. */
        fun readGamelist(input: InputStream, into: MutableMap<String, Details>) = guarded {
            val p = parser(input)
            if (!root(p, "gameList")) return@guarded
            val fields = HashMap<String, String>()
            while (p.next() != XmlPullParser.END_DOCUMENT && into.size < MAX_ENTRIES) {
                if (p.eventType == XmlPullParser.START_TAG && p.depth == 2 && p.name == "game") fields.clear()
                else if (p.eventType == XmlPullParser.START_TAG && p.depth == 3 && p.name in GAMELIST_FIELDS) {
                    val name = p.name
                    clean(p.nextText())?.let { fields[name] = it }
                } else if (p.eventType == XmlPullParser.END_TAG && p.depth == 2 && p.name == "game") {
                    val file = inside(fields["path"]) ?: continue
                    if ('/' in file) continue // Only games directly in this folder are this folder's games.
                    into[file] = Details(fields["name"], fields["desc"], fields["releasedate"]?.take(4)?.takeIf { y -> y.all(Char::isDigit) },
                        fields["publisher"] ?: fields["developer"], inside(fields["image"]), inside(fields["thumbnail"]), inside(fields["manual"]),
                        inside(fields["marquee"]), inside(fields["video"]), inside(fields["fanart"]), fields["genre"], fields["releasedate"])
                }
            }
        }

        /**
         * The document for [path] (already checked by [inside]) under the folder [root], one name at a time through [list]:
         * folders on the way, a file at the end. Null when any step is missing or unreadable.
         */
        fun follow(root: String, path: String, list: (String) -> List<Child>?): String? {
            var at = root
            val names = path.split('/')
            names.forEachIndexed { index, name ->
                val last = index == names.lastIndex
                at = list(at)?.firstOrNull { it.name == name && it.directory != last }?.id ?: return null
            }
            return at
        }

        /** A relative path that stays inside the folder (`./media/x.png` → `media/x.png`); anything else is refused. */
        fun inside(path: String?): String? {
            val p = path?.replace('\\', '/')?.removePrefix("./") ?: return null
            if (p.isEmpty() || p.startsWith("/") || ':' in p || p.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
            return p
        }

        private fun root(p: XmlPullParser, name: String): Boolean {
            while (p.next() != XmlPullParser.START_TAG) if (p.eventType == XmlPullParser.END_DOCUMENT) return false
            return p.name == name
        }

        /** A malformed or hostile list stops reading; what was read before it stays, and nothing else is affected. */
        private inline fun guarded(block: () -> Unit) {
            try { block() } catch (_: Exception) { }
        }

        private const val PROSE = 80
        private val GAMELIST_FIELDS = setOf("path", "name", "desc", "releasedate", "publisher", "developer", "image", "thumbnail", "manual",
            "marquee", "video", "fanart", "genre")
    }
}
