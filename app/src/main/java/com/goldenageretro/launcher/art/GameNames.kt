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
import com.goldenageretro.launcher.BuildConfig
import com.goldenageretro.launcher.backup.BackupFileWrites
import com.goldenageretro.launcher.scrape.ScreenScraperJson
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import org.json.JSONException

/** One game in a name table: its exact name, its codes (as [GameNames.codeOf] gives them) and its files' CRC32 and size. */
internal data class NamedGame(val name: String, val codes: List<String>, val files: List<Pair<String, Long>>)

/**
 * One platform's names (IMP-32.16, baseline 1057, INV-651): libretro's list of every known release, with each one's
 * checksums and codes, so a game is named by what it is rather than what its file is called. The list is fetched once
 * per platform, when art is fetched for it, and kept; after that, recognising a game needs no internet.
 */
internal class NameTable(games: List<NamedGame>) {
    private val byFile = HashMap<Pair<String, Long>, String>()
    private val ambiguousFiles = HashSet<Pair<String, Long>>()
    private val byCode = HashMap<String, MutableList<String>>()
    private val byName = HashMap<String, String>()
    private val byLoose = HashMap<String, MutableList<String>>()
    private val byTitle = HashMap<String, MutableList<String>>()
    val size = games.size

    init {
        for (game in games) {
            for (file in game.files) {
                val previous = byFile.putIfAbsent(file, game.name)
                if (previous != null && previous != game.name) ambiguousFiles += file
            }
            game.codes.forEach { byCode.getOrPut(it) { mutableListOf() }.add(game.name) }
            byName.putIfAbsent(game.name.lowercase(), game.name)
            byLoose.getOrPut(loose(game.name)) { mutableListOf() }.add(game.name)
            byTitle.getOrPut(title(game.name)) { mutableListOf() }.add(game.name)
        }
    }

    /** By the file's CRC32 (upper-case hex) and size: exact. */
    fun byFile(crc: String, size: Long): String? = byFile[crc.uppercase() to size]

    /** Distinct release names claim the same bytes, so artwork cannot use this checksum as unique evidence. */
    fun ambiguousFile(crc: String, size: Long): Boolean = (crc.uppercase() to size) in ambiguousFiles

    /**
     * By the code in the file's header. Releases sharing a code (revisions, discs) are told apart by [HeaderId.revision]
     * and [HeaderId.disc]: revision 0 is the release without "(Rev", revision n the n-th revision in name order.
     */
    fun byHeader(id: HeaderId, label: String? = null): String? {
        val all = byCode[id.code]?.distinct() ?: return null
        val discs = all.filter { DISC.find(it)?.groupValues?.get(1)?.toIntOrNull() == id.disc }.ifEmpty {
            all.filter { DISC.find(it) == null }.ifEmpty { all }
        }
        val plain = discs.filter { REVISION.find(it) == null && PRERELEASE.find(it) == null }
        if (id.revision == 0) return rank(plain.ifEmpty { discs }, label).firstOrNull()
        val revisions = discs.filter { REVISION.find(it) != null }.sorted()
        return revisions.getOrNull(id.revision - 1) ?: revisions.lastOrNull() ?: rank(plain, label).firstOrNull()
    }

    /**
     * By the file's title with its brackets, punctuation and "the" set aside and "&" read as "and" (INV-652):
     * "Wipeout - Create and Crash (USA)" finds "Wipeout - Create & Crash (USA)". Releases of that title are ranked by
     * the file's own region, and a release that is not a revision, beta or demo comes first.
     */
    fun byTitle(label: String): String? {
        val all = byTitle[title(base(label))]?.distinct()?.takeIf { it.isNotEmpty() } ?: return null
        return rank(all.filter { REVISION.find(it) == null && PRERELEASE.find(it) == null }.ifEmpty { all }, label).firstOrNull()
    }

    /**
     * Other releases of [name]'s title, best first for [label] (INV-652): the art library sometimes files a game under
     * another region's release, so a picture is asked for by each in turn.
     */
    fun releases(name: String, label: String?): List<String> =
        rank(byTitle[title(name)]?.distinct().orEmpty().filter { PRERELEASE.find(it) == null }, label)

    /** Best first: the file's title, then its region, then a first release, then the usual region order, then by name. */
    internal fun rank(names: List<String>, label: String?): List<String> = Companion.rank(names, label)

    /** By the file's name without its extension: exactly, else ignoring language lists when only one release fits. */
    fun byName(label: String): String? {
        val base = base(label)
        byName[base.lowercase()]?.let { return it }
        return byLoose[loose(base)]?.distinct()?.singleOrNull()
    }

    companion object {
        private val EXTENSION = Regex("\\.[A-Za-z0-9]{1,5}$")
        private val LANGUAGES = Regex("\\s*\\((?:[A-Z][a-z](?:-[A-Za-z]+)?)(?:,[A-Z][a-z](?:-[A-Za-z]+)?)*\\)")
        private val DISC = Regex("\\(Disc (\\d+)\\)")
        private val REVISION = Regex("\\(Rev [^)]*\\)")
        private val PRERELEASE = Regex("\\((?:Beta|Proto|Demo|Sample|Kiosk)[^)]*\\)")

        /** A name with its language lists taken out, lower-case: "Animal Crossing - New Leaf (Europe) (En,Fr)" → "...(europe)". */
        fun loose(name: String): String = name.replace(LANGUAGES, "").trim().lowercase()

        private val BRACKETS = Regex("\\([^)]*\\)|\\[[^\\]]*\\]|\\{[^}]*\\}")
        private val ORDER = listOf("USA", "World", "Europe", "Japan")
        private val REGION_WORDS = setOf("USA", "Europe", "Japan", "World", "Asia", "Australia", "Korea", "China", "Brazil",
            "Canada", "France", "Germany", "Italy", "Spain", "Netherlands", "Sweden", "UK")

        /** The file's name without folders or extension. */
        fun base(label: String): String =
            label.substringAfterLast('/').let { if (EXTENSION.containsMatchIn(it)) it.replace(EXTENSION, "") else it }

        /** A title to compare: brackets, punctuation and a leading "the" set aside, "&" read as "and", lower-case. */
        fun title(name: String): String = name.replace(BRACKETS, " ").replace('&', ' ').replace('_', ' ')
            .lowercase().map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").split(Regex("\\s+"))
            .filter { it.isNotEmpty() && it != "and" }.let { if (it.firstOrNull() == "the") it.drop(1) else it }
            .joinToString(" ")

        /** Best first for [label]: its title, its region (else [also]'s), a first release, USA, World, Europe, Japan, name. */
        fun rank(names: List<String>, label: String?, also: String? = null): List<String> {
            val wanted = label?.let { title(base(it)) }
            val region = label?.let(::regions).orEmpty().ifEmpty { also?.let(::regions).orEmpty() }
            return names.sortedWith(compareBy<String>(
                { if (wanted != null && title(it) == wanted) 0 else 1 },
                { if (region.isNotEmpty() && regions(it).any { r -> r in region }) 0 else 1 },
                { if (REVISION.find(it) == null) 0 else 1 },
                { regions(it).minOfOrNull { r -> ORDER.indexOf(r).let { i -> if (i < 0) ORDER.size else i } } ?: ORDER.size },
                { it }))
        }

        /** The region words in a name's brackets: "(USA, Europe)" gives USA and Europe. */
        fun regions(name: String): Set<String> = Regex("\\(([^)]*)\\)").findAll(name)
            .flatMap { it.groupValues[1].split(',').map(String::trim) }.filter { it in REGION_WORDS }.toSet()
    }
}

/**
 * The art library's own names for one platform (IMP-32.16, baseline 1057, INV-653): its box pictures' file names, from
 * the library's folder listing, fetched once with the platform's name list and kept. The library names some releases
 * differently from the name lists ("Power Rangers - Megaforce", "SEGA 3D Classics Collection", "Mario _ Luigi"), so a
 * picture is chosen from what is really there, by title and region, rather than guessed.
 */
internal class ArtNames(names: List<String>) {
    private val byTitle = HashMap<String, MutableList<String>>()
    val size = names.size

    init { names.forEach { byTitle.getOrPut(NameTable.title(it)) { mutableListOf() }.add(it) } }

    /** The library's names for [release]'s title (else [label]'s), best first for the file named [label]. */
    fun best(release: String?, label: String?, preferIdentifiedRelease: Boolean = false): List<String> {
        val found = listOfNotNull(release?.let(NameTable::title), label?.let { NameTable.title(NameTable.base(it)) })
            .firstNotNullOfOrNull { byTitle[it] } ?: return emptyList()
        val ranked = NameTable.rank(found.distinct().filter { PRERELEASE.find(it) == null }.ifEmpty { found }, label, release)
        if (!preferIdentifiedRelease || release == null) return ranked
        val exact = FreeBoxArt.libraryName(release, fileLabel = false)
        return ranked.sortedBy { it != exact }
    }

    private companion object { val PRERELEASE = Regex("\\((?:Beta|Proto|Demo|Sample|Kiosk)[^)]*\\)") }
}

/** Reads libretro's clrmamepro data files: `game ( name "…" serial "…" rom ( … crc … size … ) )`, bounded. */
internal object DatFile {
    const val MAX_GAMES = 100_000
    private const val MAX_TOKEN = 1024

    fun parse(text: String, platformId: String): List<NamedGame> {
        val tokens = tokens(text)
        val games = ArrayList<NamedGame>()
        var i = 0
        while (i < tokens.size && games.size < MAX_GAMES) {
            if (tokens[i] == "game" && tokens.getOrNull(i + 1) == "(") {
                var depth = 0
                var name: String? = null
                val serials = mutableListOf<String>()
                val files = mutableListOf<Pair<String, Long>>()
                var crc: String? = null
                var size: Long? = null
                var j = i + 1
                while (j < tokens.size) {
                    when (tokens[j]) {
                        "(" -> depth++
                        ")" -> {
                            if (depth == 2) { if (crc != null && size != null) files += crc to size; crc = null; size = null }
                            depth--
                            if (depth == 0) break
                        }
                        "name" -> if (depth == 1) name = tokens.getOrNull(j + 1)
                        "serial" -> tokens.getOrNull(j + 1)?.let { serials += it }
                        "crc" -> if (depth == 2) crc = tokens.getOrNull(j + 1)?.uppercase()?.takeIf { HEX8.matches(it) }
                        "size" -> if (depth == 2) size = tokens.getOrNull(j + 1)?.toLongOrNull()
                    }
                    j++
                }
                if (name != null) {
                    val codes = serials.flatMap { it.split(',') }.mapNotNull { GameNames.codeOf(platformId, it.trim()) }.distinct()
                    games += NamedGame(name, codes, files.distinct())
                }
                i = j + 1
            } else i++
        }
        return games
    }

    private val HEX8 = Regex("[0-9A-F]{8}")

    /** Words, quoted strings and parentheses; a quoted string longer than [MAX_TOKEN] is cut there. */
    private fun tokens(text: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isWhitespace() -> i++
                c == '(' || c == ')' -> { out += c.toString(); i++ }
                c == '"' -> {
                    val end = text.indexOf('"', i + 1).let { if (it < 0) text.length else it }
                    out += text.substring(i + 1, minOf(end, i + 1 + MAX_TOKEN))
                    i = end + 1
                }
                else -> {
                    var end = i
                    while (end < text.length && !text[end].isWhitespace() && text[end] != '(' && text[end] != ')') end++
                    out += text.substring(i, minOf(end, i + MAX_TOKEN))
                    i = end
                }
            }
        }
        return out
    }
}

/**
 * The name tables on this device (INV-651): one file per platform under `names`, fetched from libretro's database
 * through the shared bounded client only when the person fetches art for that platform, and read from the device
 * afterwards. A platform libretro has no list for is simply not recognised this way.
 */
internal object GameNames {
    private const val HOST = "https://raw.githubusercontent.com/libretro/libretro-database/master/metadat"
    private const val MAX_BYTES = 8L * 1024 * 1024
    private const val FORMAT = "goldenage-names 2"

    /** Disc platforms whose list is Redump's; every other platform's is No-Intro's. */
    private val REDUMP = setOf("gamecube", "wii", "playstation", "playstation-2", "psp", "saturn", "dreamcast", "sega-cd",
        "pc-engine-cd")

    /**
     * Further lists merged into a platform's own (INV-652): download-only and newer-model releases, which the main
     * list leaves out (on the Thor, eShop "CTR-N" and New 3DS "KTR" games). A list that is not there is skipped.
     */
    private val EXTRA = mapOf(
        "nintendo-3ds" to listOf("Nintendo - Nintendo 3DS (Digital)", "Nintendo - New Nintendo 3DS",
            "Nintendo - New Nintendo 3DS (Digital)"),
        "nintendo-ds" to listOf("Nintendo - Nintendo DSi", "Nintendo - Nintendo DS (Download Play)"),
        "wii" to listOf("Nintendo - Wii (Digital)"),
        "psp" to listOf("Sony - PlayStation Portable (PSN)"),
    )

    private val memory = HashMap<String, NameTable>()
    private val artMemory = HashMap<String, ArtNames>()
    private const val ART_HOST = "https://thumbnails.libretro.com"
    private const val ART_TREE_HOST = "https://api.github.com/repos/libretro-thumbnails"
    private const val ART_FORMAT = "goldenage-art-names 1"
    private val ART_TREE_SHA = Regex("[0-9a-f]{40}")
    private val HREF = Regex("href=\"([^\"?/][^\"]*\\.png)\"")

    /** The art library's names kept for [platformId], fetched once when missing; null when they cannot be had. */
    fun art(context: Context, platformId: String, https: BoundedHttps?): ArtNames? {
        val canonical = com.goldenageretro.persistence.SearchLibrary.canonicalSystem(platformId)
        synchronized(this) { artMemory[canonical] }?.let { return it }
        val system = system(canonical) ?: return null
        val kept = File(File(context.filesDir, "names"), system.filter { it.isLetterOrDigit() || it == ' ' || it == '-' } + ".art.txt")
        val list = readLines(kept, ART_FORMAT) ?: https?.let { client ->
            artListing(client, system).takeIf { it.isNotEmpty() }?.also { writeLines(kept, ART_FORMAT, it) }
        } ?: return null
        return synchronized(this) { ArtNames(list).also { artMemory[canonical] = it } }
    }

    private fun artListing(https: BoundedHttps, system: String): List<String> {
        val encoded = URLEncoder.encode(system, "UTF-8").replace("+", "%20")
        val html = artListingBody(https, "$ART_HOST/$encoded/Named_Boxarts/")
        val names = html?.let(::listing).orEmpty()
        if (names.isNotEmpty()) return names
        // The official Libretro mirror exposes the same files when the thumbnail server has no directory listing.
        val repository = FreeBoxArt.systemRepository(system)
        val origin = "$ART_TREE_HOST/$repository/git/trees"
        val root = artListingBody(https, "$origin/master")?.let(::treeEntries) ?: return emptyList()
        val folder = (0 until root.length()).asSequence().mapNotNull(root::optJSONObject).firstOrNull {
            it.optString("path") == "Named_Boxarts" && it.optString("type") == "tree"
        } ?: return emptyList()
        val sha = folder.optString("sha").takeIf(ART_TREE_SHA::matches) ?: return emptyList()
        return artListingBody(https, "$origin/$sha")?.let(::treeListing).orEmpty()
    }

    private fun artListingBody(https: BoundedHttps, url: String): String? {
        val target = HttpsTarget.parse(url) ?: return null
        val body = ByteArrayOutputStream()
        val result = https.download(HttpsRequest(target, BodyRole.Media, "GoldenageRetro/${BuildConfig.VERSION_NAME}"),
            MAX_BYTES) { bytes, count -> body.write(bytes, 0, count) }
        return if (result is HttpsResult.Answered && result.status == 200) body.toString(Charsets.UTF_8.name()) else null
    }

    private fun treeEntries(body: String): org.json.JSONArray? {
        val answer = try { ScreenScraperJson.parseObject(body) } catch (_: JSONException) { return null }
        if (answer.opt("truncated") != false) return null
        return answer.optJSONArray("tree")?.takeIf { it.length() <= DatFile.MAX_GAMES }
    }

    /** Only ordinary PNG blobs directly in the independently selected box-art folder count. */
    private fun treeListing(body: String): List<String> {
        val tree = treeEntries(body) ?: return emptyList()
        return buildSet {
            for (index in 0 until tree.length()) {
                val entry = tree.optJSONObject(index) ?: continue
                if (entry.optString("type") != "blob" || entry.optString("mode") != "100644") continue
                val path = entry.optString("path")
                if (!path.endsWith(".png")) continue
                val name = path.removeSuffix(".png")
                if (name.isNotBlank() && '/' !in name && '\\' !in name) add(name)
            }
        }.toList()
    }

    /** The picture names in a folder listing: each link to a .png, decoded, without ".png". */
    internal fun listing(html: String): List<String> = HREF.findAll(html).mapNotNull { match ->
        try { java.net.URLDecoder.decode(match.groupValues[1].replace("+", "%2B"), "UTF-8").removeSuffix(".png") }
        catch (_: IllegalArgumentException) { null }
    }.filter { it.isNotBlank() && '/' !in it }.distinct().take(DatFile.MAX_GAMES).toList()

    private fun readLines(source: File, format: String): List<String>? = try {
        if (!source.isFile) null else source.readLines(Charsets.UTF_8).takeIf { it.firstOrNull() == format }?.drop(1)
    } catch (_: IOException) { null }

    private fun writeLines(target: File, format: String, lines: List<String>): Boolean = BackupFileWrites.changing {
        try {
            target.parentFile?.mkdirs()
            val next = File(target.parentFile, "${target.name}.next")
            next.writeText((listOf(format) + lines).joinToString("\n", postfix = "\n"), Charsets.UTF_8)
            next.renameTo(target)
        } catch (_: IOException) { false }
    }

    /** The code a data file's serial stands for, in the form [GameHeader] reads from a file; null when there is none. */
    fun codeOf(platformId: String, serial: String): String? {
        val parts = serial.uppercase().split('-').map { part -> part.filter { it in 'A'..'Z' || it in '0'..'9' } }
        val code = when (platformId) {
            "gamecube" -> parts.getOrNull(2) // DL-DOL-GW7E-USA
            "wii" -> parts.getOrNull(1) // RVL-SP3E-USA-B0
            "nintendo-3ds" -> parts.lastOrNull() // CTR-P-ANDE
            "nintendo-64", "nintendo-ds" -> parts.joinToString("") // NO7P, BKAJ
            else -> parts.joinToString("") // SLPS-01204, ULJM-06340, T-4305G
        }
        return code?.takeIf { it.isNotEmpty() }
    }

    private fun system(platformId: String): String? = FreeBoxArt.system(platformId)

    private fun file(context: Context, system: String) =
        File(File(context.filesDir, "names"), system.filter { it.isLetterOrDigit() || it == ' ' || it == '-' } + ".tsv")

    /** The table kept on the device for [platformId], or null when none has been fetched. Never uses the network. */
    @Synchronized
    fun kept(context: Context, platformId: String): NameTable? {
        val canonical = com.goldenageretro.persistence.SearchLibrary.canonicalSystem(platformId)
        memory[canonical]?.let { return it }
        val system = system(canonical) ?: return null
        val games = read(file(context, system)) ?: return null
        return NameTable(games).also { memory[canonical] = it }
    }

    /**
     * The table for [platformId], fetched once and kept when it is not on the device yet. Null when the platform has no
     * list or it could not be fetched; art then falls back to the file's name, as before.
     */
    fun ensure(context: Context, platformId: String, https: BoundedHttps): NameTable? {
        kept(context, platformId)?.let { return it }
        val canonical = com.goldenageretro.persistence.SearchLibrary.canonicalSystem(platformId)
        val system = system(canonical) ?: return null
        val folder = if (canonical in REDUMP) "redump" else "no-intro"
        val games = fetch(https, folder, system, canonical)?.takeIf { it.isNotEmpty() } ?: return null
        val extra = EXTRA[canonical].orEmpty().flatMap { list -> fetch(https, "no-intro", list, canonical).orEmpty() }
        if (!write(file(context, system), games + extra)) return null
        return synchronized(this) { NameTable(games + extra).also { memory[canonical] = it } }
    }

    private fun fetch(https: BoundedHttps, folder: String, list: String, platformId: String): List<NamedGame>? {
        val target = HttpsTarget.parse("$HOST/$folder/${URLEncoder.encode("$list.dat", "UTF-8").replace("+", "%20")}")
            ?: return null
        val body = ByteArrayOutputStream()
        val result = https.download(HttpsRequest(target, BodyRole.Media, "GoldenageRetro/${BuildConfig.VERSION_NAME}"),
            MAX_BYTES) { bytes, count -> body.write(bytes, 0, count) }
        if (result !is HttpsResult.Answered || result.status != 200) return null
        return DatFile.parse(body.toString(Charsets.UTF_8.name()), platformId)
    }

    /** The kept file: a format line, then one game a line: name, codes, then CRC:size pairs, tab-separated. */
    internal fun write(target: File, games: List<NamedGame>): Boolean = BackupFileWrites.changing {
        try {
            target.parentFile?.mkdirs()
            val next = File(target.parentFile, "${target.name}.next")
            next.bufferedWriter(Charsets.UTF_8).use { out ->
                out.write(FORMAT); out.write("\n")
                for (game in games) {
                    out.write(game.name.replace('\t', ' ').replace('\n', ' '))
                    out.write("\t"); out.write(game.codes.joinToString(","))
                    out.write("\t"); out.write(game.files.joinToString(",") { (crc, size) -> "$crc:$size" })
                    out.write("\n")
                }
            }
            next.renameTo(target)
        } catch (_: IOException) { false }
    }

    internal fun read(source: File): List<NamedGame>? = try {
        if (!source.isFile) null else source.bufferedReader(Charsets.UTF_8).useLines { lines ->
            val all = lines.toList()
            if (all.firstOrNull() != FORMAT) null else all.drop(1).mapNotNull { line ->
                val parts = line.split('\t')
                if (parts.size != 3 || parts[0].isEmpty()) null
                else NamedGame(parts[0], parts[1].split(',').filter { it.isNotEmpty() },
                    parts[2].split(',').mapNotNull { pair ->
                        val crc = pair.substringBefore(':', "")
                        pair.substringAfter(':', "").toLongOrNull()?.let { crc to it }?.takeIf { crc.length == 8 }
                    })
            }
        }
    } catch (_: IOException) { null }
}
