/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.os.SystemClock
import com.goldenageretro.launcher.AppProviderPauses
import com.goldenageretro.launcher.BuildConfig
import com.goldenageretro.launcher.CompanionLaunches
import com.goldenageretro.launcher.hop.HopHandoff
import com.goldenageretro.launcher.scrape.ScreenScraperJson
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import java.io.File
import java.io.InputStream
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Popular gaming system and its authentic period retail price for a given year. */
internal data class AlmanacSystemPrice(
    val name: String,
    val price: String,
)

/** Period-accurate consumer price check for a given year with pricing context. */
internal data class AlmanacPrices(
    val album: String,
    val cassette: String,
    val newGame: String,
    val movieTicket: String,
    val gasGallon: String,
    val arcadePlay: String,
    val pizza: String = "—",
    val soda: String = "—",
    val comic: String = "—",
    val colorTv: String = "—",
    val stereo: String = "—",
    val priceBasis: String = "US Historical Average / Retail MSRP",
)

/** Safe curated external web link or clearly labeled search action. */
internal data class AlmanacLink(
    val label: String,
    val subtitle: String,
    val url: String,
    val isSearchAction: Boolean = false,
)

/** Contextual detail sheet payload opened when tapping any article, song, movie, console, or price tag. */
internal data class NewspaperClippingDetail(
    val category: String,
    val title: String,
    val summary: String,
    val provenance: String,
    val actions: List<AlmanacLink>,
    val localGame: LibraryGamePreview? = null,
)

/** Bounded cached Wikipedia historical dispatch for progressive newspaper enrichment. */
internal data class OnlineYearDispatch(
    val year: Int,
    val summary: String,
    val sourceName: String,
    val sourceUrl: String,
    val retrievedAtMs: Long,
    val fromCache: Boolean,
)

/** Real month-specific historical events fetched from Wikipedia's year Events section and cached in SQLite. */
internal data class MonthlyHistoryDispatch(
    val year: Int,
    val month: Int,
    val monthName: String,
    val leadHeadline: String,
    val events: List<String>,
    val sourceName: String,
    val sourceUrl: String,
    val fromCache: Boolean,
)

/** Period-accurate monthly Billboard Hot 100 #1 hits and US Box Office #1 films cached in SQLite by `(year, month)`. */
internal data class MonthlyEntertainmentDispatch(
    val year: Int,
    val month: Int,
    val monthName: String,
    val songs: List<String>,
    val movies: List<String>,
    val musicSourceUrl: String,
    val movieSourceUrl: String,
)

/** Verified video game release parsed from Wikipedia's `<year>_in_video_games` release table and cached by `(year, month)`. */
internal data class MonthlyGameRelease(
    val title: String,
    val platformIds: List<String>,
    val month: Int,
    val dayLabel: String,
)

/** Complete offline historical "Year in Review" record for a single year (1958..2026+). */
internal data class YearInReview(
    val year: Int,
    val eraTag: String,
    val motif: String,
    val headline: String,
    val industryOut: String,
    val industryUpcoming: String,
    val popularSystems: List<AlmanacSystemPrice>,
    val prices: AlmanacPrices,
    val boxOfficeMovies: List<String>,
    val musicVibe: String,
    val hitSongs: List<String>,
    val links: List<AlmanacLink>,
)

/**
 * Offline loader, contextual action builder, and bounded on-demand Wikipedia enrichment cache
 * for GoldenAge Retro's Interactive Year in Review Newspaper.
 */
internal object TimeMachineAlmanac {
    private const val ASSET_PATH = "time-machine/year_almanac.json"
    private const val CACHE_DIR = "newspaper-cache"
    private const val CACHE_TTL_MS = 30L * 24L * 60L * 60L * 1000L
    private const val CAT_MONTH_EVENTS = "month_events_v2"
    private const val CAT_MONTH_MUSIC = "month_music_v1"
    private const val CAT_MONTH_MOVIES = "month_movies_v1"
    private const val CAT_MONTH_GAMES = "month_games_v1"
    internal val FULL_MONTH_NAMES = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December",
    )

    @Volatile
    private var cached: Map<Int, YearInReview>? = null

    internal fun annualSongs(context: Context): Map<Int, List<String>> =
        load(context).mapValues { it.value.hitSongs }

    fun forYear(context: Context, year: Int): YearInReview {
        val map = load(context)
        if (year > 2026) return futureProofRecord(year, map[2026])
        val clamped = year.coerceAtLeast(1958)
        return map[clamped] ?: map.values.minByOrNull { kotlin.math.abs(it.year - clamped) }
            ?: fallbackRecord(clamped)
    }

    /** Parses the almanac JSON from an [InputStream]. */
    internal fun parse(stream: InputStream): Map<Int, YearInReview> {
        val root = JSONObject(stream.bufferedReader().use { it.readText() })
        val arr = root.optJSONArray("years") ?: JSONArray()
        val out = LinkedHashMap<Int, YearInReview>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val y = obj.optInt("year", 0)
            if (y < 1958) continue
            val systemsArr = obj.optJSONArray("popularSystems") ?: JSONArray()
            val systems = buildList {
                for (s in 0 until systemsArr.length()) {
                    val so = systemsArr.optJSONObject(s) ?: continue
                    val n = so.optString("name").takeIf { it.isNotBlank() } ?: continue
                    val p = so.optString("price").takeIf { it.isNotBlank() } ?: continue
                    add(AlmanacSystemPrice(n, p))
                }
            }
            val pr = obj.optJSONObject("prices") ?: JSONObject()
            val prices = AlmanacPrices(
                album = pr.optString("album", "—"),
                cassette = pr.optString("cassette", "—"),
                newGame = pr.optString("newGame", "—"),
                movieTicket = pr.optString("movieTicket", "—"),
                gasGallon = pr.optString("gasGallon", "—"),
                arcadePlay = pr.optString("arcadePlay", "—"),
                pizza = pr.optString("pizza", "—"),
                soda = pr.optString("soda", "—"),
                comic = pr.optString("comic", "—"),
                colorTv = pr.optString("colorTv", "—"),
                stereo = pr.optString("stereo", "—"),
                priceBasis = pr.optString("priceBasis", "US Historical Average / Retail MSRP"),
            )
            val moviesArr = obj.optJSONArray("boxOfficeMovies") ?: JSONArray()
            val movies = buildList {
                for (m in 0 until moviesArr.length()) {
                    moviesArr.optString(m).takeIf { it.isNotBlank() }?.let(::add)
                }
            }
            val songsArr = obj.optJSONArray("hitSongs") ?: JSONArray()
            val songs = buildList {
                for (s in 0 until songsArr.length()) {
                    songsArr.optString(s).takeIf { it.isNotBlank() }?.let(::add)
                }
            }
            val musicVibe = obj.optString("musicVibe", "")
            out[y] = YearInReview(
                year = y,
                eraTag = obj.optString("eraTag", "$y ERA"),
                motif = obj.optString("motif", "eight_bit"),
                headline = obj.optString("headline", "Gaming History — $y"),
                industryOut = obj.optString("industryOut", ""),
                industryUpcoming = obj.optString("industryUpcoming", ""),
                popularSystems = systems,
                prices = prices,
                boxOfficeMovies = movies,
                musicVibe = musicVibe,
                hitSongs = songs.ifEmpty { musicVibe.split("/").map(String::trim).filter(String::isNotEmpty) },
                links = buildCuratedLinks(y),
            )
        }
        return out
    }

    /** Generates safe, verified HTTPS reference links for any historical or future [year] (>= 1958). */
    internal fun buildCuratedLinks(year: Int): List<AlmanacLink> {
        val y = year.coerceIn(1958, 2999)
        return listOf(
            AlmanacLink("$y in Video Games", "Wikipedia Timeline", "https://en.wikipedia.org/wiki/${y}_in_video_games"),
            AlmanacLink("MobyGames $y Hits", "Top Rated Releases", "https://www.mobygames.com/game/from:$y/until:$y/sort:moby_score/page:1/"),
            AlmanacLink("Internet Archive $y", "Preserved Software", "https://archive.org/details/software?query=year%3A$y"),
            AlmanacLink("$y Box Office & Film", "Wikipedia Cinema", "https://en.wikipedia.org/wiki/${y}_in_film"),
            AlmanacLink("$y in Music", "Charts & Albums", "https://en.wikipedia.org/wiki/${y}_in_music"),
        )
    }

    /** Contextual actions for tapping a hit song in the Music & Record Store section. */
    internal fun detailForSong(song: String, year: Int): NewspaperClippingDetail {
        val q = enc("$song $year official")
        val qClean = enc(song)
        return NewspaperClippingDetail(
            category = "MUSIC & RECORD STORE · $year",
            title = song,
            summary = "Popular recording from $year. Choose an authorized destination below to listen, watch an official video, or explore discography history.",
            provenance = "Source: GoldenAge Retro Bundled Historical Almanac ($year) · External searches open in your browser.",
            actions = listOf(
                AlmanacLink("Search YouTube (Official Video)", "Search YouTube for $song", "https://www.youtube.com/results?search_query=$q", isSearchAction = true),
                AlmanacLink("MusicBrainz Discography", "Search MusicBrainz records", "https://musicbrainz.org/search?query=$qClean&type=recording", isSearchAction = true),
                AlmanacLink("$year in Music (Wikipedia)", "Verified Reference", "https://en.wikipedia.org/wiki/${year}_in_music"),
            ),
        )
    }

    /** Contextual actions for tapping a Box Office movie in the At the Movies section. */
    internal fun detailForMovie(movie: String, year: Int): NewspaperClippingDetail {
        val qTrailer = enc("$movie $year official trailer")
        val qTitle = enc("$movie $year")
        return NewspaperClippingDetail(
            category = "AT THE MOVIES · $year",
            title = movie,
            summary = "Major theatrical release of $year. Watch trailers or look up cast, box office figures, and production history via the verified destinations below.",
            provenance = "Source: GoldenAge Retro Bundled Historical Almanac ($year) · No unauthorized streaming.",
            actions = listOf(
                AlmanacLink("Search Official Trailer", "Search YouTube trailers", "https://www.youtube.com/results?search_query=$qTrailer", isSearchAction = true),
                AlmanacLink("Look Up on IMDb", "Cast, Ratings & Box Office", "https://www.imdb.com/find/?q=$qTitle", isSearchAction = true),
                AlmanacLink("$year in Film (Wikipedia)", "Verified Reference", "https://en.wikipedia.org/wiki/${year}_in_film"),
            ),
        )
    }

    /** Contextual actions for tapping a popular gaming system in the Shopping Circular. */
    internal fun detailForSystem(sys: AlmanacSystemPrice, year: Int): NewspaperClippingDetail {
        val qSys = enc(sys.name)
        val qAd = enc("${sys.name} $year advertisement catalog")
        return NewspaperClippingDetail(
            category = "HARDWARE & RETAIL · $year",
            title = "${sys.name} — ${sys.price}",
            summary = "Original period retail reference price in $year (US retail / launch context). Explore hardware specs, original magazine ads, or classic games below.",
            provenance = "Source: Original US Retail MSRP / Historical Catalog Archives ($year).",
            actions = listOf(
                AlmanacLink("Hardware History (Wikipedia)", "Search Wikipedia specs", "https://en.wikipedia.org/w/index.php?search=$qSys", isSearchAction = true),
                AlmanacLink("Original Ads & Magazines", "Internet Archive search", "https://archive.org/search?query=$qAd", isSearchAction = true),
                AlmanacLink("MobyGames $year Catalog", "Top Releases of $year", "https://www.mobygames.com/game/from:$year/until:$year/sort:moby_score/page:1/"),
            ),
        )
    }

    /** Contextual detail for tapping any historical everyday price tag. */
    internal fun detailForPrice(itemLabel: String, priceValue: String, basis: String, year: Int): NewspaperClippingDetail {
        val q = enc("$year $itemLabel price history")
        return NewspaperClippingDetail(
            category = "WHAT THINGS COST · $year",
            title = "$itemLabel: $priceValue",
            summary = "Recorded historical $year reference price ($basis, Country: United States, Currency: USD). Retail prices varied by region and store promotions.",
            provenance = "Source: US Bureau of Labor Statistics & Period Retail Catalogs ($year).",
            actions = listOf(
                AlmanacLink("Internet Archive $year Catalogs", "Browse period circulars", "https://archive.org/search?query=$q", isSearchAction = true),
                AlmanacLink("$year Historical Overview", "Wikipedia Reference", "https://en.wikipedia.org/wiki/$year"),
            ),
        )
    }

    /** Contextual actions and full Source/Evidence Provenance for tapping a game in Page 4 or Show Games. */
    internal fun detailForGame(
        item: TemporalGameMatch,
        evidence: List<HistoricalEvidenceRecord> = emptyList(),
        conflicts: List<HistoricalConflictRecord> = emptyList(),
    ): NewspaperClippingDetail {
        val qGame = enc("${item.title} ${item.platformName}")
        val qWalk = enc("${item.title} ${item.platformName} walkthrough guide")
        val qPlay = enc("${item.title} ${item.platformName} gameplay")
        val scoreLine = item.scores.takeIf { it.isNotEmpty() }
            ?.joinToString(" · ") { "${it.first}: ${it.second}" }
            ?.let { " Critics & Ratings: $it." }.orEmpty()
        val dateText = when (item.datePrecision) {
            HistoricalDatePrecision.EXACT_DAY -> if (item.releaseMonth != null && item.releaseDay != null) {
                "%04d-%02d-%02d (Exact day)".format(item.releaseYear, item.releaseMonth, item.releaseDay)
            } else "${item.releaseYear}"
            HistoricalDatePrecision.EXACT_MONTH -> if (item.releaseMonth != null) {
                "%04d-%02d (Exact month)".format(item.releaseYear, item.releaseMonth)
            } else "${item.releaseYear}"
            HistoricalDatePrecision.YEAR_ONLY -> "${item.releaseYear} (Year only)"
            HistoricalDatePrecision.DISPUTED -> "${item.releaseYear} (Disputed across sources)"
            HistoricalDatePrecision.APPROXIMATE -> "c. ${item.releaseYear} (Approximate)"
            else -> if (item.yearOnlyPrecision) "${item.releaseYear} (Year verified)" else "${item.releaseYear}"
        }
        val metaBits = buildList {
            item.originalTitle?.let { add("Original title: $it") }
            item.region?.takeIf { it != "UNSPECIFIED" }?.let { add("Region: $it") }
            item.publisher?.let { add("Publisher: $it") }
            item.originalPrice?.let { add("Original Price: $it") }
            item.verificationStatus?.let { add("Status: ${it.badge}") }
            item.evidenceTier?.let { add(it.label) }
            if (item.lineageCount >= 2) add("${item.lineageCount} independent sources")
        }
        val conflictNote = buildString {
            when (item.conflictStatus) {
                HistoricalConflictStatus.DISPUTED ->
                    append(" Note: Independent providers disagree on this date; conflict is preserved.")
                HistoricalConflictStatus.CONFLICT_HIGHER_TIER_PREFERRED ->
                    append(" Note: Higher-authority archive evidence preferred over conflicting source.")
                else -> Unit
            }
            if (conflicts.isNotEmpty()) {
                val cText = conflicts.take(2).joinToString("; ") { c ->
                    "${c.providerA} (${c.dateA}, Tier ${c.tierA.name}) vs " +
                        "${c.providerB} (${c.dateB}, Tier ${c.tierB.name})"
                }
                append("\nRecorded conflicts: $cText.")
            }
        }
        val metaLine = if (metaBits.isNotEmpty()) "\n\n${metaBits.joinToString(" · ")}." else ""
        val provLine = buildString {
            val provName = item.primaryProviderName
                ?: if (item.qid != null) "Wikidata" else "Local Library Metadata"
            val recId = item.primaryRecordId ?: item.qid
            append("Source: $provName")
            if (!recId.isNullOrBlank()) append(" ($recId)")
            append(" · Date: $dateText")
            if (evidence.size > 1) {
                val evNames = evidence.map { "${it.providerName} (${it.providerRecordId})" }.distinct().take(3)
                append("\nEvidence records: ${evNames.joinToString(" · ")}")
            }
            item.providerAttribution?.let { append("\nAttribution: $it") }
        }
        val actions = buildList {
            item.primaryRecordUrl?.let { url ->
                add(
                    AlmanacLink(
                        label = "Inspect Original Record (${item.primaryProviderName ?: "Source"})",
                        subtitle = "Verified source provenance (${item.primaryRecordId.orEmpty()})",
                        url = url,
                    ),
                )
            }
            add(
                AlmanacLink(
                    "Wikipedia Game History",
                    "Read historical background",
                    "https://en.wikipedia.org/w/index.php?search=$qGame",
                    isSearchAction = true,
                ),
            )
            add(
                AlmanacLink(
                    "Watch Gameplay Footage",
                    "Search YouTube gameplay",
                    "https://www.youtube.com/results?search_query=$qPlay",
                    isSearchAction = true,
                ),
            )
            add(
                AlmanacLink(
                    "Find Walkthrough & Guide",
                    "Search strategy guides",
                    "https://www.google.com/search?q=$qWalk",
                    isSearchAction = true,
                ),
            )
        }
        return NewspaperClippingDetail(
            category = "${item.platformName.uppercase()} · $dateText",
            title = item.title,
            summary = if (item.inLibrary) {
                "Installed in your GoldenAge Retro library on ${item.platformName} ($dateText).$scoreLine" +
                    "$metaLine$conflictNote"
            } else {
                "Documented release for ${item.platformName} ($dateText).$scoreLine$metaLine$conflictNote"
            },
            provenance = provLine,
            actions = actions,
            localGame = item.localGame,
        )
    }

    /** Contextual Source & Evidence Inspector detail for Music, Film, Print, Hardware & Open Media records. */
    internal fun detailForArchiveRecord(rec: HistoricalArchiveRecord): NewspaperClippingDetail {
        val catLabel = when (rec.category) {
            HistoricalCategory.HARDWARE -> "GAMING HARDWARE LAUNCH"
            HistoricalCategory.MUSIC -> if (rec.releaseType == "GAME_SOUNDTRACK") "GAME SOUNDTRACK" else "MUSIC ARCHIVE"
            HistoricalCategory.FILM_TV -> "CINEMA & ANIME ARCHIVE"
            HistoricalCategory.PRINT -> "HISTORICAL PRINT & MAGAZINES"
            HistoricalCategory.VIDEO_REF -> "OPEN ARCHIVAL MEDIA"
            HistoricalCategory.GAME -> "HISTORICAL GAME ARCHIVE"
        }
        val dateStr = "${rec.formattedDate()} (${rec.datePrecision.label})"
        val uploadNote = rec.mediaUploadDate?.let {
            "\nArchival upload timestamp: $it (kept strictly separate from original historical date)."
        }.orEmpty()
        val displayTitle = rec.readableTitle()
        val extra = buildList {
            if (displayTitle != rec.title) add("Original title: ${rec.title}")
            if (rec.region != "UNSPECIFIED") add("Region: ${rec.region}")
            rec.publisher?.let { add("Publisher/Artist: $it") }
            rec.originalPrice?.let { add("Original Price: $it") }
            add("Status: ${rec.verificationStatus.badge}")
            add(rec.evidenceTier.label)
        }.joinToString(" · ")
        val actions = buildList {
            rec.primaryRecordUrl?.let { url ->
                add(AlmanacLink("Open ${rec.primaryProviderName} Record", rec.primaryRecordId, url))
            }
            if (rec.evidenceUrl != null && rec.evidenceUrl != rec.primaryRecordUrl) {
                add(AlmanacLink("Inspect Supporting Evidence", "Primary reference link", rec.evidenceUrl))
            }
        }
        return NewspaperClippingDetail(
            category = "$catLabel · $dateStr",
            title = displayTitle,
            summary = "$extra$uploadNote",
            provenance = "Source: ${rec.primaryProviderName} (${rec.primaryRecordId}) · " +
                "License: ${rec.license}\n${rec.attribution}",
            actions = actions,
        )
    }

    /**
     * Tier 2 + Tier 3 progressive enrichment backed by SQLite (`TimeMachineSqlIndex` indexed by year & month):
     * returns a cached Wikipedia historical dispatch instantly offline, or fetches once on demand via
     * GoldenAge Retro's shared [BoundedHttps] client when online enrichment is enabled.
     */
    suspend fun loadOnlineDispatch(
        context: Context,
        year: Int,
        onlineAllowed: Boolean,
        cacheLimitMb: Int,
    ): OnlineYearDispatch? = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val sql = TimeMachineSqlIndex(app)
        sql.readDispatch(year, month = 0, category = "gaming", ttlMs = CACHE_TTL_MS, allowStale = !onlineAllowed)?.let {
            return@withContext if (it.summary == NEGATIVE_CACHE_SENTINEL) null else it
        }
        if (!onlineAllowed) return@withContext null
        try {
            currentCoroutineContext().ensureActive()
            val apiUrl = "https://en.wikipedia.org/api/rest_v1/page/summary/${year}_in_video_games"
            val target = HttpsTarget.parse(apiUrl) ?: return@withContext null
            val agent = "GoldenageRetro/${BuildConfig.VERSION_NAME} (offline game launcher; no account)"
            val answer = wikipediaGet(AppProviderPauses.client(app), target, agent)
                ?: return@withContext sql.readDispatch(year, 0, "gaming", CACHE_TTL_MS, allowStale = true)
                    ?.takeIf { it.summary != NEGATIVE_CACHE_SENTINEL }
            currentCoroutineContext().ensureActive()
            if (answer.status != 200) {
                return@withContext sql.readDispatch(year, 0, "gaming", CACHE_TTL_MS, allowStale = true)
                    ?.takeIf { it.summary != NEGATIVE_CACHE_SENTINEL }
            }
            val json = ScreenScraperJson.parseObject(String(answer.body, Charsets.UTF_8))
            val extract = json.optString("extract").trim().replace(Regex("\\s+"), " ").take(420)
            if (extract.length < 30) return@withContext null
            val rawPageUrl = json.optJSONObject("content_urls")?.optJSONObject("desktop")?.optString("page")
            val pageUrl = rawPageUrl?.let { u ->
                val parsed = HttpsTarget.parse(u)
                if (parsed != null && parsed.port == 443 && parsed.host.equals("en.wikipedia.org", ignoreCase = true) &&
                    isAllowedExternalReferenceUrl(u)) u else null
            } ?: "https://en.wikipedia.org/wiki/${year}_in_video_games"
            val now = System.currentTimeMillis()
            val dispatch = OnlineYearDispatch(
                year = year,
                summary = extract,
                sourceName = "Wikipedia (${year} in video games)",
                sourceUrl = pageUrl,
                retrievedAtMs = now,
                fromCache = false,
            )
            val maxRows = (cacheLimitMb.coerceIn(25, 500) * 24).coerceIn(400, 4000)
            currentCoroutineContext().ensureActive()
            sql.saveDispatch(year, month = 0, category = "gaming", dispatch = dispatch, maxRows = maxRows)
            dispatch
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            sql.readDispatch(year, month = 0, category = "gaming", ttlMs = CACHE_TTL_MS, allowStale = true)
                ?.takeIf { it.summary != NEGATIVE_CACHE_SENTINEL }
        }
    }

    /**
     * Loads real month-specific historical events for `(year, month)` from SQLite first, or fetches the
     * year's Wikipedia `Events` section once in a single request and caches ALL 12 months in SQLite so
     * every month (e.g. Jan, Aug, Sep, Dec 1969) displays genuinely distinct historical headlines.
     */
    suspend fun loadMonthlyHistoryDispatch(
        context: Context,
        year: Int,
        month: Int,
        onlineAllowed: Boolean,
        cacheLimitMb: Int,
    ): MonthlyHistoryDispatch? = withContext(Dispatchers.IO) {
        val safeMonth = month.coerceIn(1, 12)
        val monthName = FULL_MONTH_NAMES[safeMonth - 1]
        val app = context.applicationContext
        val sql = TimeMachineSqlIndex(app)
        fun fromCached(cached: OnlineYearDispatch?): MonthlyHistoryDispatch? {
            if (cached == null || cached.summary == NEGATIVE_CACHE_SENTINEL) return null
            val lines = cached.summary.lines().map(String::trim).filter(String::isNotEmpty)
            if (lines.isEmpty()) return null
            return MonthlyHistoryDispatch(
                year = year,
                month = safeMonth,
                monthName = monthName,
                leadHeadline = deriveMonthlyLeadHeadline(lines, monthName, year),
                events = lines,
                sourceName = cached.sourceName,
                sourceUrl = cached.sourceUrl,
                fromCache = true,
            )
        }
        sql.readDispatch(year, safeMonth, CAT_MONTH_EVENTS, CACHE_TTL_MS, allowStale = !onlineAllowed)
            ?.let { cached ->
                if (cached.summary == NEGATIVE_CACHE_SENTINEL) return@withContext null
                fromCached(cached)?.let { return@withContext it }
            }
        if (!onlineAllowed) return@withContext null
        try {
            currentCoroutineContext().ensureActive()
            val eventsWikitext = fetchYearEventsWikitext(app, year)
                ?: return@withContext fromCached(
                    sql.readDispatch(year, safeMonth, CAT_MONTH_EVENTS, CACHE_TTL_MS, allowStale = true),
                )
            currentCoroutineContext().ensureActive()
            val byMonth = parseYearEventsByMonth(eventsWikitext)
            val now = System.currentTimeMillis()
            val maxRows = (cacheLimitMb.coerceIn(25, 500) * 24).coerceIn(400, 4000)
            if (byMonth.isEmpty()) {
                sql.saveDispatch(
                    year, safeMonth, CAT_MONTH_EVENTS,
                    OnlineYearDispatch(year, NEGATIVE_CACHE_SENTINEL, "Wikipedia", "https://en.wikipedia.org/wiki/$year", now, false),
                    maxRows = maxRows,
                )
                return@withContext null
            }
            val batch = byMonth.mapNotNull { (m, items) ->
                if (items.isEmpty()) return@mapNotNull null
                val mName = FULL_MONTH_NAMES[m - 1]
                val rec = OnlineYearDispatch(
                    year = year,
                    summary = items.joinToString("\n"),
                    sourceName = "Wikipedia ($mName $year)",
                    sourceUrl = "https://en.wikipedia.org/wiki/$year#$mName",
                    retrievedAtMs = now,
                    fromCache = false,
                )
                Triple(year, m, CAT_MONTH_EVENTS) to rec
            }
            currentCoroutineContext().ensureActive()
            sql.saveDispatches(batch, maxRows = maxRows)
            val chosen = byMonth[safeMonth].orEmpty()
            if (chosen.isEmpty()) return@withContext null
            MonthlyHistoryDispatch(
                year = year,
                month = safeMonth,
                monthName = monthName,
                leadHeadline = deriveMonthlyLeadHeadline(chosen, monthName, year),
                events = chosen,
                sourceName = "Wikipedia ($monthName $year)",
                sourceUrl = "https://en.wikipedia.org/wiki/$year#$monthName",
                fromCache = false,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            fromCached(sql.readDispatch(year, safeMonth, CAT_MONTH_EVENTS, CACHE_TTL_MS, allowStale = true))
        }
    }

    /**
     * Loads period-accurate #1 Billboard Hot 100 songs AND #1 US Box Office movies for `(year, month)`.
     * Checks SQLite first (0 ms offline), otherwise fetches each annual Wikipedia chart table ONCE and
     * caches ALL 12 months in SQLite so every month (e.g. Jan vs Aug vs Sep vs Dec 1969) shows the real
     * hits playing on the radio and in theaters during that exact month.
     */
    suspend fun loadMonthlyEntertainment(
        context: Context,
        year: Int,
        month: Int,
        onlineAllowed: Boolean,
        cacheLimitMb: Int,
    ): MonthlyEntertainmentDispatch? = withContext(Dispatchers.IO) {
        val safeMonth = month.coerceIn(1, 12)
        val monthName = FULL_MONTH_NAMES[safeMonth - 1]
        val app = context.applicationContext
        val sql = TimeMachineSqlIndex(app)
        val musicPage = "List_of_Billboard_Hot_100_number_ones_of_$year"
        val moviePage = "List_of_${year}_box_office_number-one_films_in_the_United_States"
        val musicUrl = "https://en.wikipedia.org/wiki/$musicPage"
        val movieUrl = "https://en.wikipedia.org/wiki/$moviePage"
        val maxRows = (cacheLimitMb.coerceIn(25, 500) * 24).coerceIn(400, 4000)

        var songs = sql.readDispatch(year, safeMonth, CAT_MONTH_MUSIC, CACHE_TTL_MS, allowStale = !onlineAllowed)
            ?.takeIf { it.summary != NEGATIVE_CACHE_SENTINEL }
            ?.summary?.lines()?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()
        var movies = sql.readDispatch(year, safeMonth, CAT_MONTH_MOVIES, CACHE_TTL_MS, allowStale = !onlineAllowed)
            ?.takeIf { it.summary != NEGATIVE_CACHE_SENTINEL }
            ?.summary?.lines()?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()

        if (onlineAllowed) {
            val agent = "GoldenageRetro/${BuildConfig.VERSION_NAME} (offline game launcher; no account)"
            val client = AppProviderPauses.client(app)
            val now = System.currentTimeMillis()
            if (songs.isEmpty()) {
                try {
                    currentCoroutineContext().ensureActive()
                    val raw = fetchWikiFullWikitext(client, agent, musicPage)
                    currentCoroutineContext().ensureActive()
                    if (raw != null) {
                        val byMonth = parseBillboardHot100ByMonth(raw)
                        val batch = byMonth.mapNotNull { (m, list) ->
                            if (list.isEmpty()) return@mapNotNull null
                            val mName = FULL_MONTH_NAMES[m - 1]
                            Triple(year, m, CAT_MONTH_MUSIC) to OnlineYearDispatch(
                                year = year,
                                summary = list.joinToString("\n"),
                                sourceName = "Billboard Hot 100 ($mName $year)",
                                sourceUrl = musicUrl,
                                retrievedAtMs = now,
                                fromCache = false,
                            )
                        }
                        currentCoroutineContext().ensureActive()
                        sql.saveDispatches(batch, maxRows = maxRows)
                        songs = byMonth[safeMonth].orEmpty()
                    } else {
                        songs = sql.readDispatch(year, safeMonth, CAT_MONTH_MUSIC, CACHE_TTL_MS, allowStale = true)
                            ?.takeIf { it.summary != NEGATIVE_CACHE_SENTINEL }
                            ?.summary?.lines()?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    songs = sql.readDispatch(year, safeMonth, CAT_MONTH_MUSIC, CACHE_TTL_MS, allowStale = true)
                        ?.takeIf { it.summary != NEGATIVE_CACHE_SENTINEL }
                        ?.summary?.lines()?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()
                }
            }
            if (movies.isEmpty() && year >= 1969) {
                try {
                    currentCoroutineContext().ensureActive()
                    val raw = fetchWikiFullWikitext(client, agent, moviePage)
                    currentCoroutineContext().ensureActive()
                    if (raw != null) {
                        val byMonth = parseBoxOfficeMoviesByMonth(raw)
                        val batch = byMonth.mapNotNull { (m, list) ->
                            if (list.isEmpty()) return@mapNotNull null
                            val mName = FULL_MONTH_NAMES[m - 1]
                            Triple(year, m, CAT_MONTH_MOVIES) to OnlineYearDispatch(
                                year = year,
                                summary = list.joinToString("\n"),
                                sourceName = "US Box Office ($mName $year)",
                                sourceUrl = movieUrl,
                                retrievedAtMs = now,
                                fromCache = false,
                            )
                        }
                        currentCoroutineContext().ensureActive()
                        sql.saveDispatches(batch, maxRows = maxRows)
                        movies = byMonth[safeMonth].orEmpty()
                    } else {
                        movies = sql.readDispatch(year, safeMonth, CAT_MONTH_MOVIES, CACHE_TTL_MS, allowStale = true)
                            ?.takeIf { it.summary != NEGATIVE_CACHE_SENTINEL }
                            ?.summary?.lines()?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    movies = sql.readDispatch(year, safeMonth, CAT_MONTH_MOVIES, CACHE_TTL_MS, allowStale = true)
                        ?.takeIf { it.summary != NEGATIVE_CACHE_SENTINEL }
                        ?.summary?.lines()?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()
                }
            }
        }
        if (songs.isEmpty() && movies.isEmpty()) return@withContext null
        MonthlyEntertainmentDispatch(
            year = year,
            month = safeMonth,
            monthName = monthName,
            songs = songs,
            movies = movies,
            musicSourceUrl = musicUrl,
            movieSourceUrl = movieUrl,
        )
    }

    private suspend fun fetchWikiFullWikitext(
        client: BoundedHttps,
        agent: String,
        pageTitle: String,
    ): String? {
        val url = "https://en.wikipedia.org/w/api.php?action=parse&page=$pageTitle&prop=wikitext&format=json"
        val target = HttpsTarget.parse(url) ?: return null
        val ans = wikipediaGet(client, target, agent) ?: return null
        if (ans.status != 200) return null
        return ScreenScraperJson.parseObject(String(ans.body, Charsets.UTF_8))
            .optJSONObject("parse")?.optJSONObject("wikitext")?.optString("*")
            ?.takeIf { it.isNotBlank() }
    }

    /** Parses Wikipedia `List_of_Billboard_Hot_100_number_ones_of_<year>` into 1..12 month lists of `"Artist — Song"`. */
    internal fun parseBillboardHot100ByMonth(wikitext: String): Map<Int, List<String>> {
        val capped = wikitext.take(MAX_WIKITEXT_CHARS)
        val start = capped.indexOf("{|")
        if (start < 0) return emptyMap()
        val table = capped.substring(start)
        val out = LinkedHashMap<Int, LinkedHashSet<String>>()
        var activeSong: String? = null
        var activeArtist: String? = null

        for (rawRow in table.split("|-")) {
            val row = rawRow.trim()
            if (row.isEmpty() || row.startsWith("! scope=\"col\"") || row.startsWith("!scope=col")) continue
            val mMatch = RE_MONTH_DAY.find(row) ?: continue
            val monthIdx = FULL_MONTH_NAMES.indexOfFirst { it.equals(mMatch.groupValues[1], ignoreCase = true) } + 1
            if (monthIdx !in 1..12) continue

            val lines = row.lines().map(String::trim).filter { it.startsWith("|") || it.startsWith("!") }
            var foundSong: String? = null
            var foundArtist: String? = null
            var songLineIdx = -1
            lines.forEachIndexed { idx, ln ->
                if (foundSong == null) {
                    val cellValue = stripLeadingCellAttr(ln)
                    val qm = RE_QUOTED_SONG.find(cellValue)
                    if (qm != null) {
                        val cleaned = cleanWikitext(qm.groupValues[1]).trim('"', ' ', '†', '*')
                        if (cleaned.length >= 2) {
                            foundSong = cleaned
                            songLineIdx = idx
                        }
                    }
                }
            }
            if (songLineIdx >= 0 && songLineIdx + 1 < lines.size) {
                val rawArtist = stripLeadingCellAttr(lines[songLineIdx + 1])
                val cleanedArtist = cleanWikitext(rawArtist).trim('"', ' ', '†', '*')
                if (cleanedArtist.length >= 2 && !cleanedArtist.startsWith("http", ignoreCase = true)) {
                    foundArtist = cleanedArtist
                }
            }
            if (foundSong != null) {
                activeSong = foundSong
                activeArtist = foundArtist ?: activeArtist
            }
            val song = activeSong ?: continue
            val label = if (!activeArtist.isNullOrBlank()) "$activeArtist — \"$song\"" else "\"$song\""
            out.getOrPut(monthIdx) { LinkedHashSet() }.add(label)
        }
        return out.mapValues { it.value.toList() }
    }

    /** Parses Wikipedia `List_of_<year>_box_office_number-one_films_in_the_United_States` into 1..12 month lists. */
    internal fun parseBoxOfficeMoviesByMonth(wikitext: String): Map<Int, List<String>> {
        val capped = wikitext.take(MAX_WIKITEXT_CHARS)
        val headerPos = capped.indexOf("Week ending", ignoreCase = true)
            .takeIf { it >= 0 } ?: capped.indexOf("Weekend end", ignoreCase = true)
        if (headerPos < 0) return emptyMap()
        val table = capped.substring(headerPos)
        val out = LinkedHashMap<Int, LinkedHashSet<String>>()
        var activeFilm: String? = null
        val monthRe = Regex("\\b(${FULL_MONTH_NAMES.joinToString("|")})\\b", RegexOption.IGNORE_CASE)
        val italicLinkRe = Regex("''\\s*(\\[\\[[^\\]]+]]|[^'|\n]{2,80})\\s*''")

        for (rawRow in table.split("|-")) {
            val row = rawRow.trim()
            if (row.isEmpty()) continue
            val flat = row.replace('\n', ' ')
            val cells = flat.split("||").map(String::trim).let { parts ->
                if (parts.size > 1) parts else row.lines().map(String::trim).filter { it.startsWith("|") || it.startsWith("!") }
            }
            val dateCell = cells.firstOrNull { monthRe.containsMatchIn(it) } ?: continue
            val mMatch = monthRe.find(dateCell) ?: continue
            val monthIdx = FULL_MONTH_NAMES.indexOfFirst { it.equals(mMatch.groupValues[1], ignoreCase = true) } + 1
            if (monthIdx !in 1..12) continue

            val dateIdx = cells.indexOf(dateCell)
            val filmCell = cells.getOrNull(dateIdx + 1).orEmpty()
            val italic = italicLinkRe.find(filmCell)
            if (italic != null) {
                val title = cleanWikitext(italic.groupValues[1]).trim('"', '\'', ' ', '†', '*')
                if (title.length >= 2 && !title.equals("TBD", ignoreCase = true) && !title.equals("N/A", ignoreCase = true)) {
                    activeFilm = title
                }
            }
            val film = activeFilm ?: continue
            out.getOrPut(monthIdx) { LinkedHashSet() }.add(film)
        }
        return out.mapValues { it.value.toList() }
    }

    internal data class MonthlyGameReleasesResult(
        val releases: List<MonthlyGameRelease>,
        val status: OnlineFetchStatus,
    )

    /**
     * Loads real month-by-month video game releases for `(year, month)` from SQLite first (0 ms offline),
     * or fetches `<year>_in_video_games`'s release section ONCE (~300 ms) and caches ALL 12 months in SQLite.
     */
    suspend fun loadMonthlyGameReleases(
        context: Context,
        year: Int,
        month: Int,
        onlineAllowed: Boolean,
        cacheLimitMb: Int,
    ): List<MonthlyGameRelease> =
        loadMonthlyGameReleasesDetailed(context, year, month, onlineAllowed, cacheLimitMb).releases

    suspend fun loadMonthlyGameReleasesDetailed(
        context: Context,
        year: Int,
        month: Int,
        onlineAllowed: Boolean,
        cacheLimitMb: Int,
    ): MonthlyGameReleasesResult = withContext(Dispatchers.IO) {
        val safeMonth = month.coerceIn(1, 12)
        val app = context.applicationContext
        val sql = TimeMachineSqlIndex(app)
        sql.readDispatch(year, safeMonth, CAT_MONTH_GAMES, CACHE_TTL_MS, allowStale = !onlineAllowed)?.let { cached ->
            if (cached.summary == NEGATIVE_CACHE_SENTINEL) {
                val age = System.currentTimeMillis() - cached.retrievedAtMs
                if (!onlineAllowed || age in 0L..NEGATIVE_CACHE_TTL_MS) {
                    return@withContext MonthlyGameReleasesResult(emptyList(), OnlineFetchStatus.EMPTY_VERIFIED)
                }
            } else {
                val parsed = decodeMonthlyGameReleases(cached.summary, safeMonth)
                if (parsed.isNotEmpty()) {
                    return@withContext MonthlyGameReleasesResult(parsed, OnlineFetchStatus.LOADED)
                }
            }
        }
        if (!onlineAllowed) {
            return@withContext MonthlyGameReleasesResult(emptyList(), OnlineFetchStatus.OFFLINE_DISABLED)
        }
        fun staleFallback(): MonthlyGameReleasesResult {
            val stale = sql.readDispatch(year, safeMonth, CAT_MONTH_GAMES, CACHE_TTL_MS, allowStale = true)
                ?.takeIf { it.summary != NEGATIVE_CACHE_SENTINEL }
                ?.let { decodeMonthlyGameReleases(it.summary, safeMonth) }
                .orEmpty()
            return if (stale.isNotEmpty()) {
                MonthlyGameReleasesResult(stale, OnlineFetchStatus.LOADED)
            } else {
                MonthlyGameReleasesResult(emptyList(), OnlineFetchStatus.FAILED)
            }
        }
        try {
            currentCoroutineContext().ensureActive()
            val agent = "GoldenageRetro/${BuildConfig.VERSION_NAME} (offline game launcher; no account)"
            val client = AppProviderPauses.client(app)
            val page = "${year}_in_video_games"
            val secUrl = "https://en.wikipedia.org/w/api.php?action=parse&page=$page&prop=sections&format=json"
            val secTarget = HttpsTarget.parse(secUrl) ?: return@withContext staleFallback()
            val secAns = wikipediaGet(client, secTarget, agent)
                ?: return@withContext staleFallback()
            currentCoroutineContext().ensureActive()
            if (secAns.status != 200) return@withContext staleFallback()
            val secArr = ScreenScraperJson.parseObject(String(secAns.body, Charsets.UTF_8))
                .optJSONObject("parse")?.optJSONArray("sections") ?: return@withContext staleFallback()
            var releaseSecIdx: String? = null
            for (i in 0 until secArr.length()) {
                val sec = secArr.optJSONObject(i) ?: continue
                val line = sec.optString("line").lowercase()
                if (line.contains("hardware") || line.contains("cancelled") || line.contains("canceled") || line.contains("delisted")) continue
                if (line.contains("games released") || line.contains("notable releases") || line.contains("game releases")) {
                    releaseSecIdx = safeWikiSectionIndex(sec.optString("index"))
                    if (releaseSecIdx != null) break
                }
            }
            val secIdx = releaseSecIdx
                ?: return@withContext MonthlyGameReleasesResult(emptyList(), OnlineFetchStatus.EMPTY_VERIFIED)
            currentCoroutineContext().ensureActive()
            val wtUrl = "https://en.wikipedia.org/w/api.php?action=parse&page=$page&section=$secIdx&prop=wikitext&format=json"
            val wtTarget = HttpsTarget.parse(wtUrl) ?: return@withContext staleFallback()
            val wtAns = wikipediaGet(client, wtTarget, agent)
                ?: return@withContext staleFallback()
            currentCoroutineContext().ensureActive()
            if (wtAns.status != 200) return@withContext staleFallback()
            val wikitext = ScreenScraperJson.parseObject(String(wtAns.body, Charsets.UTF_8))
                .optJSONObject("parse")?.optJSONObject("wikitext")?.optString("*")
                ?.takeIf { it.isNotBlank() } ?: return@withContext staleFallback()

            val byMonth = parseYearlyVideoGameReleasesByMonth(wikitext)
            val now = System.currentTimeMillis()
            val maxRows = (cacheLimitMb.coerceIn(25, 500) * 24).coerceIn(400, 4000)
            val batch = ArrayList<Pair<Triple<Int, Int, String>, OnlineYearDispatch>>(12)
            for (m in 1..12) {
                val list = byMonth[m].orEmpty()
                val mName = FULL_MONTH_NAMES[m - 1]
                val encoded = if (list.isEmpty()) {
                    NEGATIVE_CACHE_SENTINEL
                } else {
                    list.joinToString("\n") { r ->
                        "${r.dayLabel}\t${r.title}\t${r.platformIds.joinToString(",")}"
                    }
                }
                batch.add(
                    Triple(year, m, CAT_MONTH_GAMES) to OnlineYearDispatch(
                        year = year,
                        summary = encoded,
                        sourceName = "Wikipedia ($mName $year Games)",
                        sourceUrl = "https://en.wikipedia.org/wiki/$page",
                        retrievedAtMs = now,
                        fromCache = false,
                    ),
                )
            }
            currentCoroutineContext().ensureActive()
            sql.saveDispatches(batch, maxRows = maxRows)
            val resultList = byMonth[safeMonth].orEmpty()
            val st = if (resultList.isNotEmpty()) OnlineFetchStatus.LOADED else OnlineFetchStatus.EMPTY_VERIFIED
            MonthlyGameReleasesResult(resultList, st)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            staleFallback()
        }
    }

    private fun decodeMonthlyGameReleases(summary: String, month: Int): List<MonthlyGameRelease> =
        summary.lines().mapNotNull { ln ->
            val parts = ln.split('\t')
            if (parts.size < 3) return@mapNotNull null
            val dayLabel = parts[0].trim()
            val title = parts[1].trim()
            val plats = parts[2].split(',').map(String::trim).filter(String::isNotEmpty)
            if (title.isEmpty() || plats.isEmpty()) null else MonthlyGameRelease(title, plats, month, dayLabel)
        }

    /**
     * Parses Wikipedia `<year>_in_video_games` release sections into 1..12 month buckets of verified
     * game releases — supporting BOTH wikitables (including `{{dts|...}}` templates) AND prose bullet
     * lists used on classic years such as 1989 and 1990.
     */
    internal fun parseYearlyVideoGameReleasesByMonth(wikitext: String): Map<Int, List<MonthlyGameRelease>> {
        val capped = wikitext.take(MAX_WIKITEXT_CHARS)
        val out = LinkedHashMap<Int, ArrayList<MonthlyGameRelease>>()
        val seen = HashSet<String>()
        val fullMonthRe = RE_FULL_MONTH_OPT_DAY
        val italicRe = RE_ITALIC_TITLE

        fun addRelease(month: Int, dayLabel: String, title: String, platforms: List<String>) {
            if (month !in 1..12 || title.length < 2 || platforms.isEmpty()) return
            val dedupeKey = "$month::${title.lowercase()}::${platforms.joinToString(",")}"
            if (!seen.add(dedupeKey)) return
            out.getOrPut(month) { ArrayList() }.add(
                MonthlyGameRelease(
                    title = title,
                    platformIds = platforms,
                    month = month,
                    dayLabel = dayLabel.ifEmpty { FULL_MONTH_NAMES[month - 1].take(3) },
                ),
            )
        }

        // Pass 1: Wikitable rows (extracting dates from raw {{dts|...}} BEFORE cleanWikitext strips templates!)
        var activeMonth = 0
        var activeDayLabel = ""
        for (rawRow in capped.split("|-")) {
            val row = rawRow.trim()
            if (row.isEmpty()) continue
            val lines = row.lines().map(String::trim).filter { it.startsWith("|") || it.startsWith("!") }
            if (lines.isEmpty()) continue
            val cells = ArrayList<String>()
            for (ln in lines) {
                if (ln.contains("||")) {
                    ln.trimStart('|', '!').split("||").forEach { cells.add(stripLeadingCellAttr(it)) }
                } else {
                    cells.add(stripLeadingCellAttr(ln))
                }
            }
            var titleCellIdx = -1
            for (i in cells.indices) {
                val rawCell = cells[i]
                val c = cleanWikitext(rawCell)
                if (i <= 1 && !rawCell.contains("''")) {
                    val dtsMatch = extractDateFromRawOrClean(rawCell, c, fullMonthRe)
                    if (dtsMatch != null) {
                        activeMonth = dtsMatch.first
                        activeDayLabel = dtsMatch.second
                    } else if (activeMonth in 1..12 && c.matches(Regex("^\\d{1,2}$"))) {
                        activeDayLabel = "${FULL_MONTH_NAMES[activeMonth - 1].take(3)} $c"
                    }
                }
                if (titleCellIdx < 0 && italicRe.containsMatchIn(rawCell)) {
                    titleCellIdx = i
                }
            }
            if (activeMonth !in 1..12 || titleCellIdx < 0) continue
            val titleMatch = italicRe.find(cells[titleCellIdx]) ?: continue
            val title = cleanWikitext(titleMatch.groupValues[1]).trim('"', '\'', ' ', '†', '*')
            val platCellRaw = cells.getOrNull(titleCellIdx + 1).orEmpty()
            val platforms = parseWikiPlatformCodes(cleanWikitext(platCellRaw))
            addRelease(activeMonth, activeDayLabel, title, platforms)
        }

        // Pass 2: Prose bullet-list releases (1989 / 1990 use `=== Month ===` or `* Month Day – ''Title''`).
        var proseMonth = 0
        var proseDayLabel = ""
        for (rawLine in capped.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("=")) {
                val heading = line.trim('=', ' ')
                val mIdx = FULL_MONTH_NAMES.indexOfFirst { heading.contains(it, ignoreCase = true) } + 1
                if (mIdx in 1..12) {
                    proseMonth = mIdx
                    proseDayLabel = FULL_MONTH_NAMES[mIdx - 1].take(3)
                } else if (
                    heading.contains("date unknown", ignoreCase = true) ||
                    heading.contains("unknown", ignoreCase = true)
                ) {
                    proseMonth = 0
                    proseDayLabel = ""
                }
                continue
            }
            if (!line.startsWith("*")) continue
            val body = line.trimStart('*').trim()
            if (body.isEmpty()) continue
            // Extract date prefix before first italic title if present
            val firstItalicPos = body.indexOf("''")
            val datePrefix = if (firstItalicPos > 0) body.substring(0, firstItalicPos) else body
            val cleanPrefix = cleanWikitext(datePrefix)
            val dateHit = extractDateFromRawOrClean(datePrefix, cleanPrefix, fullMonthRe)
            if (dateHit != null) {
                proseMonth = dateHit.first
                proseDayLabel = dateHit.second
            }
            if (proseMonth !in 1..12) continue
            val cleanLine = cleanWikitext(body)
            val platforms = parseProsePlatformMentions(cleanLine)
            if (platforms.isEmpty()) continue
            for (m in italicRe.findAll(body)) {
                val title = cleanWikitext(m.groupValues[1]).trim('"', '\'', ' ', '†', '*', ',', '.')
                if (title.length >= 2) {
                    addRelease(proseMonth, proseDayLabel, title, platforms)
                }
            }
        }
        return out
    }

    private fun extractDateFromRawOrClean(
        raw: String,
        cleaned: String,
        fullMonthRe: Regex,
    ): Pair<Int, String>? {
        // Check {{dts|...}} templates before cleanWikitext strips them (both named-month and numeric YYYY|MM|DD).
        val dtsMatch = RE_DTS_MONTH.find(raw)
        if (dtsMatch != null) {
            val mIdx = FULL_MONTH_NAMES.indexOfFirst { it.equals(dtsMatch.groupValues[2], ignoreCase = true) } + 1
            if (mIdx in 1..12) {
                val day = dtsMatch.groupValues[3].trim().ifEmpty { dtsMatch.groupValues[1].trim() }
                val shortM = FULL_MONTH_NAMES[mIdx - 1].take(3)
                val label = if (day.isNotEmpty()) "$shortM $day" else shortM
                return mIdx to label
            }
        }
        val dtsNumeric = RE_DTS_NUMERIC.find(raw)
        if (dtsNumeric != null) {
            val mIdx = dtsNumeric.groupValues[1].toIntOrNull() ?: 0
            if (mIdx in 1..12) {
                val day = dtsNumeric.groupValues[2].trimStart('0')
                val shortM = FULL_MONTH_NAMES[mIdx - 1].take(3)
                val label = if (day.isNotEmpty()) "$shortM $day" else shortM
                return mIdx to label
            }
        }
        val mMatch = fullMonthRe.find(cleaned) ?: return null
        val mIdx = FULL_MONTH_NAMES.indexOfFirst { it.equals(mMatch.groupValues[1], ignoreCase = true) } + 1
        if (mIdx !in 1..12) return null
        val d = mMatch.groupValues[2]
        val shortM = FULL_MONTH_NAMES[mIdx - 1].take(3)
        val label = if (d.isNotEmpty()) "$shortM $d" else shortM
        return mIdx to label
    }

    internal fun parseProsePlatformMentions(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val out = LinkedHashSet<String>()
        // Check parentheticals first via exact code parser
        for (p in RE_PAREN_GROUP.findAll(text)) {
            out.addAll(parseWikiPlatformCodes(p.groupValues[1]))
        }
        // Scan prose mentions for canonical console/computer names
        for ((pattern, platformId) in PROSE_PLATFORM_PATTERNS) {
            if (pattern.containsMatchIn(text)) out.add(platformId)
        }
        return out.toList()
    }

    internal fun parseWikiPlatformCodes(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        val out = LinkedHashSet<String>()
        for (token in raw.split(',', '/', ';', '\n')) {
            val code = token.trim().replace(Regex("\\([^)]*\\)"), "").trim().uppercase()
            val mapped = when (code) {
                "GCN", "GC", "GAMECUBE", "NINTENDO GAMECUBE" -> "gamecube"
                "PS2", "PLAYSTATION 2" -> "playstation-2"
                "PS3", "PLAYSTATION 3" -> "playstation-3"
                "PS1", "PS", "PSX", "PLAYSTATION" -> "playstation"
                "PSP", "PLAYSTATION PORTABLE" -> "psp"
                "PSV", "VITA", "PLAYSTATION VITA" -> "ps-vita"
                "XB", "XBOX" -> "xbox"
                "X360", "XBOX 360" -> "xbox-360"
                "GBA", "GAME BOY ADVANCE" -> "gameboy-advance"
                "GBC", "GAME BOY COLOR" -> "gameboy-color"
                "GB", "GAME BOY" -> "gameboy"
                "NDS", "DS", "NINTENDO DS" -> "nintendo-ds"
                "3DS", "NINTENDO 3DS" -> "nintendo-3ds"
                "NS", "NSW", "SWITCH", "NINTENDO SWITCH" -> "switch"
                "WII", "NINTENDO WII" -> "wii"
                "WIIU", "WII U" -> "wii-u"
                "N64", "NINTENDO 64" -> "nintendo-64"
                "SNES", "SFC", "SUPER NES", "SUPER NINTENDO" -> "super-nintendo"
                "NES", "FC", "FAMICOM" -> "nes"
                "FDS", "FAMICOM DISK SYSTEM" -> "famicom-disk"
                "GEN", "MD", "SMD", "MEGA DRIVE", "SEGA GENESIS", "GENESIS" -> "mega-drive"
                "SMS", "MASTER SYSTEM" -> "master-system"
                "GG", "GAME GEAR" -> "game-gear"
                "SCD", "MCD", "SEGA CD" -> "sega-cd"
                "32X", "SEGA 32X" -> "sega-32x"
                "SAT", "SS", "SEGA SATURN", "SATURN" -> "saturn"
                "DC", "DREAMCAST" -> "dreamcast"
                "PCE", "TG16", "TG-16", "PC ENGINE", "TURBOGRAFX-16" -> "pc-engine"
                "NG", "NEO GEO", "NEOGEO" -> "neo-geo"
                "NGP", "NGPC" -> "neo-geo-pocket"
                "WS", "WSC", "WONDERSWAN" -> "wonderswan"
                "ARC", "ARCADE" -> "arcade"
                "2600", "ATARI 2600" -> "atari-2600"
                "5200", "ATARI 5200" -> "atari-5200"
                "7800", "ATARI 7800" -> "atari-7800"
                "LYNX", "ATARI LYNX" -> "atari-lynx"
                "JAG", "JAGUAR", "ATARI JAGUAR" -> "atari-jaguar"
                "WIN", "PC", "WINDOWS", "DOS", "MS-DOS" -> "windows"
                else -> null
            }
            if (mapped != null) out.add(mapped)
        }
        return out.toList()
    }

    private suspend fun fetchYearEventsWikitext(app: Context, year: Int): String? {
        val agent = "GoldenageRetro/${BuildConfig.VERSION_NAME} (offline game launcher; no account)"
        val client = AppProviderPauses.client(app)
        // Fast path: Wikipedia year articles place "Events" at section 1 (all 12 months in one ~35 KB call).
        val direct = fetchWikiSectionWikitext(client, agent, year, sectionIndex = "1")
        if (direct != null && hasMonthSubheadings(direct)) return direct
        // Fallback: look up exact "Events" section index via prop=sections (never Births or Deaths).
        val secUrl = "https://en.wikipedia.org/w/api.php?action=parse&page=$year&prop=sections&format=json"
        val secTarget = HttpsTarget.parse(secUrl) ?: return direct
        val secAns = wikipediaGet(client, secTarget, agent) ?: return direct
        if (secAns.status != 200) return direct
        val secArr = ScreenScraperJson.parseObject(String(secAns.body, Charsets.UTF_8))
            .optJSONObject("parse")?.optJSONArray("sections") ?: return direct
        var eventsIndex: String? = null
        for (i in 0 until secArr.length()) {
            val sec = secArr.optJSONObject(i) ?: continue
            if (sec.optString("line").equals("Events", ignoreCase = true)) {
                eventsIndex = safeWikiSectionIndex(sec.optString("index"))
                if (eventsIndex != null) break
            }
        }
        if (eventsIndex == null || eventsIndex == "1") return direct
        return fetchWikiSectionWikitext(client, agent, year, eventsIndex)
    }

    internal fun safeWikiSectionIndex(raw: String?): String? =
        raw?.trim()?.toIntOrNull()?.takeIf { it in 1..9999 }?.toString()

    private suspend fun fetchWikiSectionWikitext(
        client: BoundedHttps,
        agent: String,
        year: Int,
        sectionIndex: String,
    ): String? {
        val safeIdx = safeWikiSectionIndex(sectionIndex) ?: return null
        val url = "https://en.wikipedia.org/w/api.php?action=parse&page=$year&section=$safeIdx&prop=wikitext&format=json"
        val target = HttpsTarget.parse(url) ?: return null
        val ans = wikipediaGet(client, target, agent) ?: return null
        if (ans.status != 200) return null
        return ScreenScraperJson.parseObject(String(ans.body, Charsets.UTF_8))
            .optJSONObject("parse")?.optJSONObject("wikitext")?.optString("*")
            ?.takeIf { it.isNotBlank() }
    }

    private fun hasMonthSubheadings(wikitext: String): Boolean =
        wikitext.contains("=== January ===", ignoreCase = true) ||
            wikitext.contains("===January===", ignoreCase = true) ||
            wikitext.contains("=== August ===", ignoreCase = true) ||
            wikitext.contains("===August===", ignoreCase = true)

    /** Splits a Wikipedia year `Events` section into 1..12 month buckets of crisp, evenly sampled headlines. */
    internal fun parseYearEventsByMonth(eventsWikitext: String, maxPerMonth: Int = 10): Map<Int, List<String>> {
        val buckets = LinkedHashMap<Int, StringBuilder>()
        var currentMonth: Int? = null
        for (rawLine in eventsWikitext.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("==")) {
                val heading = trimmed.trim('=').trim()
                val idx = FULL_MONTH_NAMES.indexOfFirst { it.equals(heading, ignoreCase = true) }
                currentMonth = if (idx >= 0) idx + 1 else null
                continue
            }
            val m = currentMonth ?: continue
            buckets.getOrPut(m) { StringBuilder() }.append(rawLine).append('\n')
        }
        val out = LinkedHashMap<Int, List<String>>()
        for ((m, sb) in buckets) {
            val items = extractMonthlyWikiEvents(sb.toString(), FULL_MONTH_NAMES[m - 1], maxPerMonth)
            if (items.isNotEmpty()) out[m] = items
        }
        return out
    }

    /**
     * Parses a single month's Wikipedia `Events` wikitext into clean, dated newspaper bullets, handling both
     * single-star (`* Month Day – text`) and grouped sub-bullets (`* Month Day` followed by `** text`).
     */
    internal fun extractMonthlyWikiEvents(
        monthWikitext: String,
        monthName: String,
        maxItems: Int = 10,
    ): List<String> {
        val all = ArrayList<String>()
        var currentDatePrefix: String? = null
        val shortMonth = monthName.take(3)
        val dateOnlyRe = Regex("^$monthName\\s+(\\d{1,2})(?:\\s*[–—-]\\s*\\d{1,2})?$", RegexOption.IGNORE_CASE)
        val inlineDateRe = Regex("^$monthName\\s+(\\d{1,2})(?:\\s*[–—-]\\s*(?:$monthName\\s+)?\\d{1,2})?\\s*[–—:-]\\s*(.+)$", RegexOption.IGNORE_CASE)

        for (raw in monthWikitext.lineSequence()) {
            val line = raw.trim()
            if (!line.startsWith("*")) continue
            val isSubBullet = line.startsWith("**") && !line.startsWith("***")
            val isTopBullet = line.startsWith("*") && !line.startsWith("**")
            if (!isTopBullet && !isSubBullet) continue
            val cleaned = cleanWikitext(line.trimStart('*').trim())
            if (cleaned.isBlank()) continue

            if (isTopBullet) {
                val inline = inlineDateRe.matchEntire(cleaned)
                if (inline != null) {
                    val day = inline.groupValues[1]
                    val body = inline.groupValues[2].trim()
                    currentDatePrefix = "$shortMonth $day"
                    if (body.length >= 24) all.add(clipAtWord("$shortMonth $day — $body", 260))
                } else {
                    val bare = dateOnlyRe.matchEntire(cleaned)
                    if (bare != null) {
                        currentDatePrefix = "$shortMonth ${bare.groupValues[1]}"
                    } else if (cleaned.length >= 28 && !cleaned.startsWith("See also", ignoreCase = true)) {
                        currentDatePrefix = null
                        all.add(clipAtWord(cleaned, 260))
                    }
                }
            } else {
                val prefix = currentDatePrefix
                if (cleaned.length >= 24) {
                    val entry = if (prefix != null) "$prefix — $cleaned" else cleaned
                    all.add(clipAtWord(entry, 260))
                }
            }
        }
        if (all.size <= maxItems) return all
        // Evenly sample across the whole month so early, mid-month, and late-month milestones all appear.
        val picked = ArrayList<String>(maxItems)
        val step = (all.size - 1).toDouble() / (maxItems - 1).coerceAtLeast(1)
        for (i in 0 until maxItems) {
            val idx = (i * step).toInt().coerceIn(0, all.lastIndex)
            val candidate = all[idx]
            if (candidate !in picked) picked.add(candidate)
        }
        return picked
    }

    /** Produces a crisp broadsheet front-page lead headline from the month's real historical events. */
    internal fun deriveMonthlyLeadHeadline(events: List<String>, monthName: String, year: Int): String {
        val lead = events.firstOrNull() ?: return "$monthName $year World & Gaming Dispatch"
        val body = lead.substringAfter(" — ", lead).trim()
        // Find a real sentence break (never splitting on abbreviations like "U.S.", "U.K.", "St.", "Mr.").
        var endIdx = -1
        var searchFrom = 24
        while (searchFrom < body.length) {
            val dot = body.indexOf(". ", searchFrom)
            if (dot < 0) break
            val before = body.substring(0, dot + 1)
            val isAbbrev = Regex("(?:^|\\s)(?:[A-Z]\\.|U\\.S\\.|U\\.K\\.|U\\.N\\.|St\\.|Mr\\.|Mrs\\.|Dr\\.|Gen\\.|Lt\\.|Jr\\.|Sr\\.|No\\.)$")
                .containsMatchIn(before)
            if (!isAbbrev) {
                endIdx = dot
                break
            }
            searchFrom = dot + 2
        }
        val sentence = (if (endIdx > 0) body.substring(0, endIdx) else body).trim().trimEnd('.', ',', ';', ':')
        val clipped = clipAtWord(sentence, 84)
        return clipped.ifBlank { "$monthName $year World & Gaming Dispatch" }
    }

    internal fun clipAtWord(text: String, maxChars: Int): String {
        val t = text.trim()
        if (t.length <= maxChars) return t
        val cut = t.take(maxChars)
        val space = cut.lastIndexOf(' ')
        val base = (if (space > maxChars / 2) cut.substring(0, space) else cut).trimEnd(',', ';', ':', '-', '—', '–')
        return "$base…"
    }

    private const val MAX_WIKITEXT_CHARS = 512 * 1024
    private const val MAX_CELL_CHARS = 2_048

    private val ALLOWED_EXTERNAL_HOSTS = setOf(
        "en.wikipedia.org",
        "www.wikidata.org",
        "gacn.jp",
        "mediaarts-db.artmuseums.go.jp",
        "jasonsperske.github.io",
        "musicbrainz.org",
        "commons.wikimedia.org",
        "archive.gamehistory.org",
        "www.loc.gov",
        "id.ndl.go.jp",
        "www.mobygames.com",
        "archive.org",
        "www.youtube.com",
        "www.imdb.com",
        "www.google.com",
    )

    private const val NEGATIVE_CACHE_SENTINEL = "__EMPTY__"
    private const val NEGATIVE_CACHE_TTL_MS = 24L * 60L * 60L * 1000L

    private val RE_DTS_MONTH = Regex(
        "\\{\\{\\s*dts\\s*\\|[^{}]*?(?:(?<!\\d)(\\d{1,2})(?!\\d)[\\s|]+)?(January|February|March|April|May|June|July|" +
            "August|September|October|November|December)(?:[\\s|]+(\\d{1,2})(?!\\d))?[^{}]*\\}\\}",
        RegexOption.IGNORE_CASE,
    )
    private val RE_DTS_NUMERIC = Regex(
        "\\{\\{\\s*dts\\s*\\|(?:[^{}|]*=[^{}|]*\\|)*\\s*\\d{4}\\s*\\|\\s*0?(\\d{1,2})(?!\\d)" +
            "(?:\\s*\\|\\s*0?(\\d{1,2})(?!\\d))?[^{}]*\\}\\}",
        RegexOption.IGNORE_CASE,
    )
    private val RE_PAREN_GROUP = Regex("\\(([^()]{2,80})\\)")
    private val PROSE_PLATFORM_PATTERNS: List<Pair<Regex, String>> = listOf(
        Regex("\\b(?:Nintendo Entertainment System|Famicom|NES)\\b", RegexOption.IGNORE_CASE) to "nes",
        Regex("\\b(?:Super Nintendo|Super Famicom|SNES)\\b", RegexOption.IGNORE_CASE) to "super-nintendo",
        Regex("\\b(?:Game Boy Advance|GBA)\\b", RegexOption.IGNORE_CASE) to "gameboy-advance",
        Regex("\\b(?:Game Boy Color|GBC)\\b", RegexOption.IGNORE_CASE) to "gameboy-color",
        Regex("\\b(?:Game Boy)\\b", RegexOption.IGNORE_CASE) to "gameboy",
        Regex("\\b(?:Sega Genesis|Mega Drive|Genesis)\\b", RegexOption.IGNORE_CASE) to "mega-drive",
        Regex("\\b(?:Master System)\\b", RegexOption.IGNORE_CASE) to "master-system",
        Regex("\\b(?:Game Gear)\\b", RegexOption.IGNORE_CASE) to "game-gear",
        Regex("\\b(?:Sega CD|Mega-CD)\\b", RegexOption.IGNORE_CASE) to "sega-cd",
        Regex("\\b(?:Sega Saturn|Saturn)\\b", RegexOption.IGNORE_CASE) to "saturn",
        Regex("\\b(?:Dreamcast)\\b", RegexOption.IGNORE_CASE) to "dreamcast",
        Regex("\\b(?:TurboGrafx-16|PC Engine)\\b", RegexOption.IGNORE_CASE) to "pc-engine",
        Regex("\\b(?:Atari Lynx|Lynx)\\b", RegexOption.IGNORE_CASE) to "atari-lynx",
        Regex("\\b(?:Atari 2600)\\b", RegexOption.IGNORE_CASE) to "atari-2600",
        Regex("\\b(?:Atari 7800)\\b", RegexOption.IGNORE_CASE) to "atari-7800",
        Regex("\\b(?:Nintendo 64|N64)\\b", RegexOption.IGNORE_CASE) to "nintendo-64",
        Regex("\\b(?:GameCube)\\b", RegexOption.IGNORE_CASE) to "gamecube",
        Regex("\\b(?:Nintendo DS|NDS)\\b", RegexOption.IGNORE_CASE) to "nintendo-ds",
        Regex("\\b(?:Nintendo 3DS|3DS)\\b", RegexOption.IGNORE_CASE) to "nintendo-3ds",
        Regex("\\b(?:PlayStation 2|PS2)\\b", RegexOption.IGNORE_CASE) to "playstation-2",
        Regex("\\b(?:PlayStation 3|PS3)\\b", RegexOption.IGNORE_CASE) to "playstation-3",
        Regex("\\b(?:PlayStation Portable|PSP)\\b", RegexOption.IGNORE_CASE) to "psp",
        Regex("\\b(?:PlayStation Vita|PS Vita)\\b", RegexOption.IGNORE_CASE) to "ps-vita",
        Regex("\\b(?:PlayStation|PS1|PSX)\\b", RegexOption.IGNORE_CASE) to "playstation",
        Regex("\\b(?:Nintendo Wii|Wii)\\b", RegexOption.IGNORE_CASE) to "wii",
        Regex("\\b(?:Nintendo Switch)\\b", RegexOption.IGNORE_CASE) to "switch",
        Regex("\\b(?:Xbox 360)\\b", RegexOption.IGNORE_CASE) to "xbox-360",
        Regex("\\b(?:Xbox)\\b", RegexOption.IGNORE_CASE) to "xbox",
        Regex("\\b(?:Neo Geo)\\b", RegexOption.IGNORE_CASE) to "neo-geo",
        Regex("\\b(?:Arcade|arcades)\\b", RegexOption.IGNORE_CASE) to "arcade",
        Regex(
            "\\b(?:MS-DOS|DOS|Windows|Amiga|Commodore 64|C64|Apple II|Macintosh)\\b",
            RegexOption.IGNORE_CASE,
        ) to "windows",
    )

    private val RE_MONTH_DAY = Regex("\\b(January|February|March|April|May|June|July|August|September|October|November|December)\\s+\\d{1,2}\\b", RegexOption.IGNORE_CASE)
    private val RE_FULL_MONTH_OPT_DAY = Regex("\\b(January|February|March|April|May|June|July|August|September|October|November|December)(?:\\s+(\\d{1,2}))?\\b", RegexOption.IGNORE_CASE)
    private val RE_QUOTED_SONG = Regex("\"\\s*(\\[\\[[^\\]]+]]|[^\"|\n]{2,80})\\s*\"")
    private val RE_ITALIC_TITLE = Regex("''\\s*(\\[\\[[^\\]]+]]|[^'|\n]{2,110})\\s*''")
    private val RE_REF_SELF = Regex("<ref[^>]*/\\s*>", RegexOption.IGNORE_CASE)
    private val RE_FILE_LINK = Regex("\\[\\[(?:File|Image):[^\\]]*]]", RegexOption.IGNORE_CASE)
    private val RE_APOS = Regex("\\{\\{(?:'s|apos)\\}\\}", RegexOption.IGNORE_CASE)
    private val RE_DASH = Regex("\\{\\{(?:ndash|mdash|snd|spnd)\\}\\}", RegexOption.IGNORE_CASE)
    private val RE_CONVERT = Regex("\\{\\{(?:convert|cvt)\\|([0-9.,]+)\\|([a-zA-Z0-9 /]+)(?:\\|[^{}]*)?\\}\\}", RegexOption.IGNORE_CASE)
    private val RE_SORTNAME3 = Regex("\\{\\{sortname\\|([^{}|]+)\\|([^{}|]+)\\|([^{}|]+)(?:\\|[^{}]*)?\\}\\}", RegexOption.IGNORE_CASE)
    private val RE_SORTNAME2 = Regex("\\{\\{sortname\\|([^{}|]+)\\|([^{}|]+)\\}\\}", RegexOption.IGNORE_CASE)
    private val RE_SORT = Regex("\\{\\{sort\\|[^{}|]+\\|([^{}]+)\\}\\}", RegexOption.IGNORE_CASE)
    private val RE_NOWRAP = Regex("\\{\\{nowrap\\|([^{}|]+)\\}\\}", RegexOption.IGNORE_CASE)
    private val RE_LANG = Regex("\\{\\{(?:lang|transl)\\|[^|{}]+\\|([^{}|]+)\\}\\}", RegexOption.IGNORE_CASE)
    private val RE_GENERIC_TPL = Regex("\\{\\{[^{}]*\\}\\}")
    private val RE_WIKILINK_PIPE = Regex("\\[\\[[^\\]|]+\\|([^\\]]+)]]")
    private val RE_WIKILINK = Regex("\\[\\[([^\\]]+)]]")
    private val RE_EXTLINK_LABEL = Regex("\\[https?://\\S+\\s+([^\\]]+)]")
    private val RE_EXTLINK = Regex("\\[https?://\\S+]")
    private val RE_HTML_TAG = Regex("<[^>]+>")
    private val RE_EMPTY_PARENS = Regex("\\([\\s,;:\\-–—]*\\)")
    private val RE_SPACE_PUNCT = Regex("\\s+([.,;:!?])")
    private val RE_MULTI_SPACE = Regex("\\s+")

    /** Linear-time leading table-cell attribute stripper (zero quadratic regex backtracking). */
    private fun stripLeadingCellAttr(raw: String): String {
        val s = raw.take(MAX_CELL_CHARS).trimStart('|', '!').trimStart()
        val pipe = s.indexOf('|')
        if (pipe <= 0) return s.trim()
        val prefix = s.substring(0, pipe)
        // Only strip if the prefix looks strictly like HTML table attributes (never wikilink `[[A|B]]` or templates `{{...}}`).
        if ('[' in prefix || '{' in prefix) return s.trim()
        val attrOnly = prefix.all { c ->
            c.isLetterOrDigit() || c in " _\"'=-#%;:"
        }
        return if (attrOnly) s.substring(pipe + 1).trim() else s.trim()
    }

    /** Linear-time block stripper for `<!--...-->` and `<ref>...</ref>` (immune to ReDoS on unclosed tokens). */
    private fun stripTagBlock(input: String, open: String, close: String, ignoreCase: Boolean = false): String {
        var idx = input.indexOf(open, ignoreCase = ignoreCase)
        if (idx < 0) return input
        val sb = StringBuilder(input.length)
        var cursor = 0
        while (idx >= 0) {
            sb.append(input, cursor, idx)
            val closeIdx = input.indexOf(close, startIndex = idx + open.length, ignoreCase = ignoreCase)
            if (closeIdx < 0) {
                cursor = input.length
                break
            }
            cursor = closeIdx + close.length
            idx = input.indexOf(open, startIndex = cursor, ignoreCase = ignoreCase)
        }
        if (cursor < input.length) sb.append(input, cursor, input.length)
        return sb.toString()
    }

    internal fun cleanWikitext(raw: String): String {
        var s = raw.take(MAX_CELL_CHARS)
        s = stripTagBlock(s, "<!--", "-->", ignoreCase = false)
        // Strip self-closing <ref name="..."/> BEFORE paired <ref>...</ref> so self-closing refs never swallow trailing text.
        s = s.replace(RE_REF_SELF, "")
        s = stripTagBlock(s, "<ref", "</ref>", ignoreCase = true)
        // Remove embedded File/Image wikilinks before general link unwrapping
        s = s.replace(RE_FILE_LINK, "")
        // Unwrap common readable inline templates before stripping remaining metadata templates
        s = s.replace(RE_APOS, "'s")
        s = s.replace(RE_DASH, " — ")
        s = s.replace(RE_CONVERT, "$1 $2")
        s = s.replace(RE_SORTNAME3, "$3")
        s = s.replace(RE_SORTNAME2, "$1 $2")
        s = s.replace(RE_SORT, "$1")
        s = s.replace(RE_NOWRAP, "$1")
        s = s.replace(RE_LANG, "$1")
        repeat(4) {
            val next = s.replace(RE_GENERIC_TPL, "")
            if (next == s) return@repeat
            s = next
        }
        // Unwrap [[Target|Display]] -> Display and [[Target]] -> Target
        s = s.replace(RE_WIKILINK_PIPE, "$1")
        s = s.replace(RE_WIKILINK, "$1")
        // Unwrap external links [https://... label] -> label
        s = s.replace(RE_EXTLINK_LABEL, "$1")
        s = s.replace(RE_EXTLINK, "")
        s = s.replace("'''", "").replace("''", "")
        s = s.replace(RE_HTML_TAG, "")
        s = s.replace("&nbsp;", " ")
            .replace("&ndash;", "–")
            .replace("&mdash;", "—")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
        // Clean up empty parentheses left behind by stripped templates and tidy punctuation spacing
        s = s.replace(RE_EMPTY_PARENS, "")
        s = s.replace(RE_SPACE_PUNCT, "$1")
        return s.replace(RE_MULTI_SPACE, " ").trim()
    }

    /** Current disk footprint of the bounded SQLite historical cache in bytes (call off Main thread). */
    fun cacheSizeBytes(context: Context): Long = TimeMachineSqlIndex(context).databaseSizeBytes()

    /** Clears downloaded newspaper enrichment dispatches without touching games or bundled almanac (call off Main thread). */
    fun clearCache(context: Context): Boolean {
        val dbOk = TimeMachineSqlIndex(context).clearDispatches()
        val legacyDir = File(context.applicationContext.filesDir, CACHE_DIR)
        var dirOk = true
        if (legacyDir.exists() && !java.nio.file.Files.isSymbolicLink(legacyDir.toPath())) {
            legacyDir.listFiles()?.forEach { child ->
                if (!java.nio.file.Files.isSymbolicLink(child.toPath()) && child.isFile) {
                    if (!child.delete()) dirOk = false
                }
            }
        }
        return dbOk && dirOk
    }

    private val wikipediaGate = Mutex()
    @Volatile private var lastWikipediaRequestMs = 0L
    private const val WIKIPEDIA_MIN_GAP_MS = 120L

    /** Serializes all Wikipedia HTTPS enrichment requests with polite spacing (INV-28 / GEM-AUDIT-010). */
    internal suspend fun <T> runSerializedWikipediaRequest(
        nowMs: () -> Long = { runCatching { SystemClock.elapsedRealtime() }.getOrElse { System.currentTimeMillis() } },
        minGapMs: Long = WIKIPEDIA_MIN_GAP_MS,
        block: suspend () -> T,
    ): T = wikipediaGate.withLock {
        currentCoroutineContext().ensureActive()
        val elapsed = nowMs() - lastWikipediaRequestMs
        if (lastWikipediaRequestMs > 0L && elapsed in 0 until minGapMs) {
            delay(minGapMs - elapsed)
        }
        currentCoroutineContext().ensureActive()
        try {
            block()
        } finally {
            lastWikipediaRequestMs = nowMs()
        }
    }

    private suspend fun wikipediaGet(
        client: BoundedHttps,
        target: HttpsTarget,
        agent: String,
    ): HttpsResult.Answered? = runSerializedWikipediaRequest {
        client.get(HttpsRequest(target, BodyRole.Api, agent)) as? HttpsResult.Answered
    }

    private val SAFE_URL_FRAGMENT_RE = Regex("^[A-Za-z0-9_.-]{1,64}$")
    private const val FORBIDDEN_EXTERNAL_URL_CHARS = "\"<>^`{|} "

    /** Curated-host URL validator rejecting non-HTTPS, non-443 ports, userinfo, whitespace, and unsafe fragments. */
    internal fun isAllowedExternalReferenceUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.any { it.isISOControl() || it.isWhitespace() || it in FORBIDDEN_EXTERNAL_URL_CHARS }) return false
        val hashIdx = trimmed.indexOf('#')
        val baseUrl = if (hashIdx >= 0) {
            val fragment = trimmed.substring(hashIdx + 1)
            if (!SAFE_URL_FRAGMENT_RE.matches(fragment)) return false
            trimmed.substring(0, hashIdx)
        } else {
            trimmed
        }
        val target = HttpsTarget.parse(baseUrl) ?: return false
        return target.port == 443 && target.host.lowercase() in ALLOWED_EXTERNAL_HOSTS
    }

    /**
     * Opens a validated HTTPS reference link on an allowlisted host (`INV-HOP-DISCOVER-002`, `INV-613`):
     * - Dual-screen devices launch the browser on the companion screen so Discovery and music stay active on top.
     * - Single-screen devices keep background music alive across `ON_STOP` and return straight here on Back/B.
     * Never throws on missing browser.
     */
    fun openExternalLink(context: Context, url: String): Boolean {
        if (!isAllowedExternalReferenceUrl(url)) return false
        val uri = runCatching { url.trim().toUri() }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) return false
        val baseIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        val companionIntent = Intent(baseIntent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val companionDisplay = CompanionLaunches.screen(context, companionIntent)
        if (companionDisplay != null) {
            return runCatching {
                CompanionLaunches.start(context, baseIntent)
                true
            }.getOrDefault(false)
        }
        if (context !is Activity) baseIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        HopHandoff.beginExternalReferenceBrowse()
        val launched = runCatching {
            context.startActivity(baseIntent)
            true
        }.getOrDefault(false)
        if (!launched) HopHandoff.clearExternalReferenceBrowse()
        return launched
    }

    private fun enc(raw: String): String = URLEncoder.encode(raw, "UTF-8")

    private fun load(context: Context): Map<Int, YearInReview> {
        cached?.let { return it }
        val loaded = runCatching {
            context.applicationContext.assets.open(ASSET_PATH).use(::parse)
        }.getOrDefault(emptyMap())
        if (loaded.isNotEmpty()) cached = loaded
        return loaded
    }

    /** Dynamic future-proof edition for January 2027 and any year beyond the bundled offline almanac. */
    internal fun futureProofRecord(year: Int, latestBundled: YearInReview? = null): YearInReview {
        val basePrices = latestBundled?.prices?.copy(
            priceBasis = "Latest Bundled Baseline (2026) · Live Links Fetch $year Data",
        ) ?: AlmanacPrices("—", "—", "—", "—", "—", "—", priceBasis = "Live $year Edition")
        return YearInReview(
            year = year,
            eraTag = "$year LIVE EDITION",
            motif = "modern",
            headline = "Live Gaming & Culture Dispatch — $year",
            industryOut = "Welcome to $year! This live edition dynamically renders the exact $year calendar, fetches real $year Wikipedia video-game dispatches when online, and indexes your local library & Wikidata catalogs.",
            industryUpcoming = "Spin the brass destination dials to jump anywhere from 1958 through $year, or tap the Archive links on Page 4 for live $year news, film, and music.",
            popularSystems = latestBundled?.popularSystems.orEmpty(),
            prices = basePrices,
            boxOfficeMovies = listOf("Explore $year Box Office on Wikipedia & IMDb"),
            musicVibe = "Explore $year Charts & Releases via MusicBrainz & Wikipedia",
            hitSongs = listOf("$year Top Charts & New Releases"),
            links = buildCuratedLinks(year),
        )
    }

    private fun fallbackRecord(year: Int): YearInReview = YearInReview(
        year = year,
        eraTag = "$year RETRO ARCHIVE",
        motif = "eight_bit",
        headline = "Gaming History Snapshot — $year",
        industryOut = "Explore verified releases and preserved software from $year using the catalogs and links below.",
        industryUpcoming = "Spin the brass destination dials to explore neighboring years and eras.",
        popularSystems = emptyList(),
        prices = AlmanacPrices("—", "—", "—", "—", "—", "—"),
        boxOfficeMovies = emptyList(),
        musicVibe = "",
        hitSongs = emptyList(),
        links = buildCuratedLinks(year),
    )
}
