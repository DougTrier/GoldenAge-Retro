/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog

import android.content.Context
import com.goldenageretro.launcher.BuildConfig
import com.goldenageretro.launcher.catalog.timemachine.LocalOwnershipMatcher
import com.goldenageretro.launcher.catalog.timemachine.normalizedMatchTitle
import com.goldenageretro.launcher.scrape.ScreenScraperJson
import com.goldenageretro.launcher.storage.BoundedRead
import com.goldenageretro.launcher.storage.ListEdit
import com.goldenageretro.launcher.storage.StoredList
import com.goldenageretro.launcher.storage.StoredListFile
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder

/** One release as the catalog lists it: its Wikidata item, title, year and any sourced review scores. */
internal data class CatalogRelease(val qid: String, val title: String, val year: Int?, val scores: List<Pair<String, String>>)

/** A platform's catalog as kept on the device, with when it was fetched (attributed freshness, IMP-18.01). */
internal data class CatalogList(val platform: String, val fetchedAt: Long, val total: Int, val releases: List<CatalogRelease>)

/** Where a release stands against the Library (DISCOVERY-CATALOG.md status table, IMP-18.02). */
internal enum class MatchState { InLibrary, NotInLibrary, StorageOffline, Uncertain, Checking }

/**
 * Discover's source (IMP-18.01, decided October 14 as recommended): Wikidata, which is CC0, free and needs no account
 * or developer registration. A platform's video games are found with Wikidata's own search
 * (`haswbstatement:P400=<platform>` and instance of video game), then read 50 at a time for their English title,
 * publication date (P577) and review scores (P444, with the reviewer named from P447). Only on the person's press, one
 * request at a time through the shared bounded client with its pauses (INV-28, INV-434), at most [MAX_RELEASES] a
 * platform, and kept on the device with the date it was fetched. Nothing is downloaded but the list itself; no game is
 * ever acquired.
 */
internal object WikidataCatalog {
    private const val API = "https://www.wikidata.org/w/api.php"
    const val MAX_RELEASES = 10_000
    private const val SEARCH_PAGE = 500
    private const val ENTITY_PAGE = 50

    /** Wikidata items for the systems it lists games under, each checked against Wikidata's own search. */
    val PLATFORMS = linkedMapOf(
        "nes" to "Q172742", "super-nintendo" to "Q183259", "nintendo-64" to "Q184839", "gamecube" to "Q182172",
        "wii" to "Q8079", "wii-u" to "Q56942", "switch" to "Q19610114", "gameboy" to "Q186437",
        "gameboy-color" to "Q203992", "gameboy-advance" to "Q188642", "nintendo-ds" to "Q170323",
        "nintendo-3ds" to "Q203597", "virtual-boy" to "Q164651", "famicom-disk" to "Q135321",
        "mega-drive" to "Q10676", "master-system" to "Q209868", "game-gear" to "Q751719",
        "sega-cd" to "Q1047516", "sega-32x" to "Q1063978", "saturn" to "Q200912", "dreamcast" to "Q184198",
        "sg-1000" to "Q1136956", "playstation" to "Q10677", "playstation-2" to "Q10680",
        "playstation-3" to "Q10683", "psp" to "Q170325", "ps-vita" to "Q188808",
        "xbox" to "Q132020", "xbox-360" to "Q48263", "atari-2600" to "Q206261", "atari-5200" to "Q743222",
        "atari-7800" to "Q753600", "atari-lynx" to "Q753657", "atari-jaguar" to "Q650601",
        "atari-st" to "Q627302", "pc-engine" to "Q1057377", "neo-geo-pocket" to "Q939881",
        "wonderswan" to "Q1065792", "3do" to "Q229429", "colecovision" to "Q1046862",
        "intellivision" to "Q1061441", "vectrex" to "Q946223", "c64" to "Q99775",
        "amiga" to "Q100047", "dos" to "Q47604", "msx" to "Q465902", "zx-spectrum" to "Q23882",
        "apple-ii" to "Q201652", "arcade" to "Q192851",
    )

    fun qid(platformId: String): String? = PLATFORMS[SearchLibrary.canonicalSystem(platformId)]

    /** Reads [platform]'s catalog; [progress] hears how many releases are read of the total. Null when unreachable. */
    fun fetch(https: BoundedHttps, platform: String, progress: (Int, Int) -> Unit): CatalogList? {
        val qid = qid(platform) ?: return null
        val ids = ArrayList<String>()
        var total = 0
        var offset = 0
        while (offset < MAX_RELEASES) {
            val page = get(https, "action=query&list=search&format=json&srlimit=$SEARCH_PAGE&sroffset=$offset&srinfo=totalhits" +
                "&srsearch=" + enc("haswbstatement:P400=$qid haswbstatement:P31=Q7889")) ?: return null
            val query = page.optJSONObject("query") ?: return null
            total = minOf(query.optJSONObject("searchinfo")?.optInt("totalhits") ?: 0, MAX_RELEASES)
            val hits = query.optJSONArray("search") ?: JSONArray()
            for (i in 0 until hits.length()) hits.optJSONObject(i)?.optString("title")?.takeIf { it.matches(QID) }?.let(ids::add)
            progress(0, total)
            val next = page.optJSONObject("continue")?.optInt("sroffset", -1) ?: -1
            if (next <= offset || hits.length() == 0) break
            offset = next
        }
        val releases = ArrayList<CatalogRelease>()
        val reviewers = HashSet<String>()
        val raw = ArrayList<Triple<String, String, Pair<Int?, List<Pair<String, String>>>>>()
        for (chunk in ids.distinct().chunked(ENTITY_PAGE)) {
            val entities = get(https, "action=wbgetentities&format=json&props=labels%7Cclaims&languages=en&ids=" +
                enc(chunk.joinToString("|")))?.optJSONObject("entities") ?: return null
            for (id in chunk) {
                val e = entities.optJSONObject(id) ?: continue
                val title = e.optJSONObject("labels")?.optJSONObject("en")?.optString("value")?.takeIf { it.isNotBlank() } ?: continue
                val claims = e.optJSONObject("claims")
                val year = claims?.optJSONArray("P577")?.let { year(it, qid) }
                val scores = claims?.optJSONArray("P444")?.let { scores(it, reviewers) }.orEmpty()
                raw += Triple(id, title.take(200), year to scores)
            }
            progress(raw.size, total)
        }
        val names = labels(https, reviewers.take(ENTITY_PAGE * 4))
        raw.forEach { (id, title, rest) ->
            releases += CatalogRelease(id, title, rest.first, rest.second.map { (score, reviewer) -> score to (names[reviewer] ?: reviewer) })
        }
        return CatalogList(SearchLibrary.canonicalSystem(platform), System.currentTimeMillis(), total,
            releases.sortedBy { it.title.lowercase() })
    }

    internal data class WikidataDateClaim(
        val year: Int,
        val precision: Int,
        val deprecated: Boolean,
        val platformQualifiers: List<String>,
    )

    /**
     * Pure selection rule for Wikidata `P577` publication-date statements (`INV-924`, `INV-926`):
     * skips `deprecated` claims, requires `precision >= 9`, and prefers statements qualified with
     * `pq:P400 == platformQid` instead of leaking another platform's release year.
     */
    internal fun selectPlatformReleaseYear(
        claims: List<WikidataDateClaim>,
        platformQid: String? = null,
    ): Int? {
        val exactPlatformYears = ArrayList<Int>()
        val unqualifiedYears = ArrayList<Int>()
        for (c in claims) {
            if (c.deprecated || c.precision < 9) continue
            if (c.platformQualifiers.isNotEmpty() && platformQid != null) {
                if (platformQid in c.platformQualifiers) exactPlatformYears += c.year
            } else if (c.platformQualifiers.isEmpty()) {
                unqualifiedYears += c.year
            }
        }
        return exactPlatformYears.minOrNull() ?: unqualifiedYears.minOrNull()
    }

    internal fun year(claims: JSONArray, platformQid: String? = null): Int? {
        val parsed = ArrayList<WikidataDateClaim>(claims.length())
        for (i in 0 until claims.length()) {
            val claim = claims.optJSONObject(i) ?: continue
            val valueObj = claim.optJSONObject("mainsnak")?.optJSONObject("datavalue")?.optJSONObject("value")
                ?: continue
            val yr = valueObj.optString("time")
                .let { Regex("^[+]?(\\d{4})-").find(it)?.groupValues?.get(1)?.toIntOrNull() }
                ?: continue
            val platQuals = claim.optJSONObject("qualifiers")?.optJSONArray("P400")
            val plats = buildList {
                if (platQuals != null) {
                    for (j in 0 until platQuals.length()) {
                        val id = platQuals.optJSONObject(j)
                            ?.optJSONObject("datavalue")?.optJSONObject("value")?.optString("id")
                        if (!id.isNullOrBlank()) add(id)
                    }
                }
            }
            parsed += WikidataDateClaim(
                year = yr,
                precision = valueObj.optInt("precision", 9),
                deprecated = claim.optString("rank").equals("deprecated", ignoreCase = true),
                platformQualifiers = plats,
            )
        }
        return selectPlatformReleaseYear(parsed, platformQid)
    }

    private fun scores(claims: JSONArray, reviewers: MutableSet<String>): List<Pair<String, String>> =
        (0 until minOf(claims.length(), 6)).mapNotNull { i ->
            val claim = claims.optJSONObject(i) ?: return@mapNotNull null
            val value = claim.optJSONObject("mainsnak")?.optJSONObject("datavalue")?.opt("value") as? String ?: return@mapNotNull null
            val reviewer = claim.optJSONObject("qualifiers")?.optJSONArray("P447")?.optJSONObject(0)?.optJSONObject("datavalue")
                ?.optJSONObject("value")?.optString("id")?.takeIf { it.matches(QID) } ?: return@mapNotNull null
            reviewers += reviewer
            value.take(20) to reviewer
        }

    private fun labels(https: BoundedHttps, ids: List<String>): Map<String, String> {
        val out = HashMap<String, String>()
        for (chunk in ids.chunked(ENTITY_PAGE)) {
            val entities = get(https, "action=wbgetentities&format=json&props=labels&languages=en&ids=" +
                enc(chunk.joinToString("|")))?.optJSONObject("entities") ?: continue
            chunk.forEach { id -> entities.optJSONObject(id)?.optJSONObject("labels")?.optJSONObject("en")?.optString("value")?.let { out[id] = it.take(60) } }
        }
        return out
    }

    private fun get(https: BoundedHttps, query: String): JSONObject? {
        val target = HttpsTarget.parse("$API?$query&maxlag=5") ?: return null
        // Wikimedia asks every client to name itself (User-Agent policy).
        val agent = "GoldenageRetro/${BuildConfig.VERSION_NAME} (offline game launcher; no account)"
        val answer = https.get(HttpsRequest(target, BodyRole.Api, agent)) as? HttpsResult.Answered ?: return null
        if (answer.status != 200) return null
        return try { ScreenScraperJson.parseObject(String(answer.body, Charsets.UTF_8)).takeIf { !it.has("error") } }
        catch (_: JSONException) { null }
    }

    private fun enc(text: String) = URLEncoder.encode(text, "UTF-8")
    private val QID = Regex("Q[0-9]{1,12}")
}

/** The platform catalogs kept on the device, one file each, replaced whole (IMP-18.04: offline after the first read). */
internal class CatalogCache(
    context: Context,
    /** A device test gives its own folder, so the installed app's catalogs are never written by a test. */
    folder: File = File(context.applicationContext.filesDir, "catalog"),
) {
    private val folder = folder.apply { mkdirs() }

    fun read(platform: String): CatalogList? = try {
        val o = JSONObject(String(KeptAtomicFile(File(folder, "$platform.json")).readFully(), Charsets.UTF_8))
        val list = o.getJSONArray("releases")
        CatalogList(o.getString("platform"), o.getLong("fetchedAt"), o.optInt("total"), (0 until list.length()).map { i ->
            val r = list.getJSONObject(i)
            val scores = r.optJSONArray("scores") ?: JSONArray()
            CatalogRelease(r.getString("qid"), r.getString("title"), if (r.isNull("year")) null else r.getInt("year"),
                (0 until scores.length()).map { s -> scores.getJSONArray(s).let { it.getString(0) to it.getString(1) } })
        })
    } catch (_: IOException) { null } catch (_: JSONException) { null }

    fun save(list: CatalogList): Boolean {
        val file = KeptAtomicFile(File(folder, "${list.platform}.json"))
        val stream = try { file.startWrite() } catch (_: IOException) { return false }
        return try {
            val releases = JSONArray()
            list.releases.forEach { r ->
                releases.put(JSONObject().put("qid", r.qid).put("title", r.title).put("year", r.year ?: JSONObject.NULL)
                    .put("scores", JSONArray(r.scores.map { JSONArray(listOf(it.first, it.second)) })))
            }
            stream.write(JSONObject().put("platform", list.platform).put("fetchedAt", list.fetchedAt).put("total", list.total)
                .put("releases", releases).toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(stream); true
        } catch (_: IOException) { file.failWrite(stream); false }
    }
}

/**
 * Catalog releases the person favorited, by Wikidata item; kept at once, never a Library Favorite until linked. Kept as
 * a [StoredListFile] (INV-854; the pre-audit sweep before Codex's fourteenth re-audit): a file that cannot be read, or
 * a line that is not an item, is unreadable and never written over, so one favorite never forgets the others.
 */
internal class CatalogFavorites(
    context: Context,
    /** A device test gives its own file, so the installed app's favorites are never written by a test. */
    where: File = File(context.applicationContext.filesDir, "catalog-favorites"),
) {
    private val file = KeptAtomicFile(where)
    // One lock for every instance: two pages' stores never read and write the same list over each other (14-04).
    private val list = StoredListFile(LOCK, { BoundedRead.atomic(file, MAX_BYTES) },
        { BoundedRead.replaceChecked(file, it, MAX_BYTES) }, ::decode) { it.joinToString("\n").toByteArray() }

    /** The favorites that can be read; none when the file cannot be read. */
    fun read(): Set<String> = list.read().rows.toSet()

    fun readChecked(): Set<String>? = when (val stored = list.read()) {
        is StoredList.Unreadable -> null
        else -> stored.rows.toSet()
    }

    /** Toggle against the locked file, even if a different screen edited it since the last read. */
    fun toggle(qid: String): Set<String>? {
        if (!qid.matches(ITEM)) return null
        var updated: Set<String>? = null
        val receipt = list.edit { rows ->
            val ids = rows.toSet()
            val next = if (qid in ids) ids - qid else ids + qid
            updated = next
            next.toList()
        }
        return if (receipt == ListEdit.SAVED) updated else null
    }

    /** Favorites or unfavorites [qid]; false for one that is not a catalog item, which is never written. */
    fun set(qid: String, on: Boolean): Boolean = qid.matches(ITEM) &&
        list.edit { rows -> (if (on) rows.toSet() + qid else rows.toSet() - qid).toList() } == ListEdit.SAVED

    private companion object {
        const val MAX_BYTES = 1 shl 20
        val LOCK = Any()
        val ITEM = Regex("Q[0-9]{1,12}")

        fun decode(bytes: ByteArray): List<String> = String(bytes, Charsets.UTF_8).lines().filter { it.isNotEmpty() }
            .onEach { if (!it.matches(ITEM)) throw IOException("not a catalog item") }
    }
}

/**
 * Matches catalog releases to the Library (IMP-18.02): the same platform and the same plain title is In Library (or
 * Storage offline when its storage is away); a local title on that platform that only begins with the release's, or the
 * other way round, is Uncertain and never claimed absent; anything else is Not in Library. Title similarity on another
 * platform never counts.
 */
internal class LibraryMatcher(private val games: List<LibraryGamePreview>) {
    private val byPlatform: Map<String, List<Pair<String, LibraryGamePreview>>> = games
        .mapNotNull { g ->
            val p = g.platformId ?: return@mapNotNull null
            val t = g.title ?: return@mapNotNull null
            SearchLibrary.canonicalSystem(p) to (plain(t) to g)
        }
        .groupBy({ it.first }, { it.second })

    fun match(platform: String, release: CatalogRelease): Pair<MatchState, LibraryGamePreview?> {
        val local = byPlatform[platform].orEmpty()
        val title = plain(release.title)
        if (title.isBlank()) return MatchState.NotInLibrary to null
        val exact = local.filter { it.first == title }
        if (exact.size > 1) {
            val multiDiscFirst = resolveUniqueMultiDiscSet(exact.map { it.second })
            return if (multiDiscFirst != null) {
                (if (multiDiscFirst.unavailable) MatchState.StorageOffline else MatchState.InLibrary) to multiDiscFirst
            } else {
                MatchState.Uncertain to null
            }
        }
        exact.singleOrNull()?.let { (_, game) ->
            return (if (game.unavailable) MatchState.StorageOffline else MatchState.InLibrary) to game
        }
        val near = local.firstOrNull { (name, _) -> title.length >= 4 && (name.startsWith(title) || title.startsWith(name)) && name.length >= 4 }
        return if (near != null) MatchState.Uncertain to null else MatchState.NotInLibrary to null
    }

    private fun resolveUniqueMultiDiscSet(candidates: List<LibraryGamePreview>): LibraryGamePreview? {
        val discEntries = candidates.map { g ->
            val raw = g.title.orEmpty()
            val discKey = extractMultiDiscSortKey(raw) ?: return null
            val regions = LocalOwnershipMatcher.extractExplicitRegions(raw)
            Triple(g, discKey, regions)
        }
        if (discEntries.map { it.third }.distinct().size != 1) return null
        if (discEntries.map { it.second }.distinct().size != discEntries.size) return null
        return discEntries.minWith(compareBy<Triple<LibraryGamePreview, Int, Set<String>>> { it.second }
            .thenBy { it.first.unavailable }
            .thenBy { it.first.gameId.toString() }).first
    }

    private fun extractMultiDiscSortKey(raw: String): Int? {
        var discNum = 0
        var sideNum = 0
        var found = false
        for (match in MULTI_DISC_TAG_RE.findAll(raw)) {
            found = true
            val d = match.groupValues[1].toIntOrNull()
            if (d != null && discNum == 0) discNum = d
            val s = match.groupValues[2]
            if (s.isNotEmpty() && sideNum == 0) {
                sideNum = s.toIntOrNull() ?: (s[0].uppercaseChar() - 'A' + 1)
            }
        }
        return if (found) discNum * 100 + sideNum else null
    }

    companion object {
        private val MULTI_DISC_TAG_RE = Regex(
            """[\(\[]\s*(?:(?:disc|disk|part|tape)\s*(\d+)(?:\s+of\s+\d+)?|side\s*([a-z]|\d+))\s*[\)\]]""",
            RegexOption.IGNORE_CASE,
        )

        suspend fun load(context: Context): LibraryMatcher =
            LibraryMatcher(LibraryShelf.every(context, LibraryBrowseScope.SOURCE_ALL, null))

        fun plain(title: String): String = normalizedMatchTitle(title)
    }
}
