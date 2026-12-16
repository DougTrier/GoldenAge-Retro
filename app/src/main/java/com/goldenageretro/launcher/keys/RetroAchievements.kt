/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.keys

import com.goldenageretro.launcher.BuildConfig
import com.goldenageretro.launcher.scrape.ScreenScraperJson
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import java.net.URLEncoder
import java.util.Locale

/** A RetroAchievements answer: the value, or a plain reason; never an exception or the key. */
internal sealed interface RaResult<out T> {
    data class Ok<T>(val value: T) : RaResult<T>
    /** The username or key was refused. */
    data object WrongKey : RaResult<Nothing>
    /** The service could not be reached, asked for less, or answered with something unreadable. */
    data object Unavailable : RaResult<Nothing>
}

internal data class RaRecentGame(val gameId: Int, val title: String, val console: String, val achieved: Int?, val total: Int?)
internal data class RaSummary(val points: Int?, val recent: List<RaRecentGame>)
internal data class RaProgress(val title: String, val achieved: Int, val total: Int)

/**
 * One console's games as RetroAchievements lists them: by unique file MD5, by unique edition-preserving title, and by
 * unique coarse plain title (INV-EX-08). Ambiguous collisions between distinct game IDs are excluded from lookup rather
 * than resolved by server response order.
 */
internal class RaConsoleGames(
    val byHash: Map<String, Int>,
    val byTitle: Map<String, Int>,
    val byExactTitle: Map<String, Int> = emptyMap(),
) {
    /**
     * The game for [md5] when RetroAchievements hashes this console's files whole, else an unambiguous exact title
     * match, else an unambiguous coarse plain-title match; null when absent or ambiguous across editions.
     */
    fun match(md5: String?, title: String): Int? =
        md5?.lowercase(Locale.ROOT)?.let { byHash[it] }
            ?: byExactTitle[RetroAchievementsClient.exactTitle(title)]
            ?: byTitle[RetroAchievementsClient.plain(title)]
}

/**
 * RetroAchievements' public Web API with the person's own username and web API key (IMP-26.06; Doug, October 9: build
 * it, read-only). Read only: the summary of recent games and points, one game's progress, and a console's game list to
 * find a game by its file's MD5 or its title. Requests go through the shared bounded client with its pauses (INV-28,
 * INV-434); the key travels only in the query of a request to retroachievements.org, and no rendering of a result
 * repeats it (INV-49).
 */
internal object RetroAchievementsClient {
    private const val HOST = "https://retroachievements.org"
    private const val MAX_CACHED_CONSOLES = 8
    private val consoleLists = LinkedHashMap<Int, RaConsoleGames>()

    /** RetroAchievements' console id for each canonical system it covers. */
    private val CONSOLES = mapOf(
        "mega-drive" to 1, "nintendo-64" to 2, "super-nintendo" to 3, "gameboy" to 4, "gameboy-advance" to 5,
        "gameboy-color" to 6, "nes" to 7, "pc-engine" to 8, "sega-cd" to 9, "sega-32x" to 10, "master-system" to 11,
        "playstation" to 12, "atari-lynx" to 13, "neo-geo-pocket" to 14, "game-gear" to 15, "gamecube" to 16,
        "atari-jaguar" to 17, "nintendo-ds" to 18, "playstation-2" to 21, "atari-2600" to 25, "arcade" to 27,
        "virtual-boy" to 28, "sg-1000" to 33, "saturn" to 39, "dreamcast" to 40, "psp" to 41, "atari-7800" to 51,
        "wonderswan" to 53, "pc-engine-cd" to 76, "famicom-disk" to 81, "neo-geo-pocket-color" to 14,
        "wonderswan-color" to 53,
    )

    /**
     * Consoles whose files RetroAchievements hashes whole, so the file's own (cached) MD5 is its hash. Cartridge consoles
     * that strip a header or reorder bytes are hashed by RaHash (INV-802); disc consoles, whose hash reads a disc's boot
     * files, are matched by title only rather than by a wrong hash.
     */
    private val WHOLE_FILE = setOf(1, 4, 5, 6, 10, 11, 14, 15, 17, 25, 28, 33, 53)

    fun console(platformId: String?): Int? = platformId?.let { CONSOLES[SearchLibrary.canonicalSystem(it)] }

    fun hashesWholeFile(console: Int): Boolean = console in WHOLE_FILE

    /** An edition-preserving case-folded title key (keeps punctuation such as `+` or `!`, INV-EX-08). */
    fun exactTitle(title: String): String =
        title.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

    /** A title reduced for comparison: lower case, without region or version tags in brackets, letters and digits only. */
    fun plain(title: String): String =
        title.lowercase(Locale.ROOT).replace(Regex("[(\\[][^)\\]]*[)\\]]"), " ").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun q(text: String) = URLEncoder.encode(text, "UTF-8")

    private fun get(https: BoundedHttps, path: String): RaResult<String> {
        val target = HttpsTarget.parse("$HOST/API/$path") ?: return RaResult.Unavailable
        return when (val result = https.get(HttpsRequest(target, BodyRole.Api, "GoldenageRetro/${BuildConfig.VERSION_NAME}"))) {
            is HttpsResult.Answered -> when (result.status) {
                200 -> String(result.body, Charsets.UTF_8).let { body ->
                    // A refused key comes back as a small error object, sometimes with status 200.
                    if (refusal(body)) RaResult.WrongKey else RaResult.Ok(body)
                }
                401, 403 -> RaResult.WrongKey
                else -> RaResult.Unavailable
            }
            else -> RaResult.Unavailable
        }
    }

    private fun refusal(body: String): Boolean = body.length < 512 && body.trimStart().startsWith("{") &&
        (body.contains("Invalid API Key", ignoreCase = true) || body.contains("\"Error\""))

    /** The person's points and up to five recently played games with their progress. */
    fun summary(https: BoundedHttps, user: String, key: String): RaResult<RaSummary> =
        when (val body = get(https, "API_GetUserSummary.php?u=${q(user)}&y=${q(key)}&g=5&a=0")) {
            is RaResult.Ok -> parseSummaryResponse(body.value)
            RaResult.WrongKey -> RaResult.WrongKey
            RaResult.Unavailable -> RaResult.Unavailable
        }

    /**
     * Validates and parses a RetroAchievements `API_GetUserSummary.php` response (INV-EX-07).
     * Requires positive profile summary fields with valid types so unrelated HTTP 200 JSON (such as
     * `{"maintenance":true}`) returns [RaResult.Unavailable] and never authorizes saving credentials.
     */
    internal fun parseSummaryResponse(body: String): RaResult<RaSummary> {
        if (refusal(body)) return RaResult.WrongKey
        val json = ScreenScraperJson.parseStrictObject(body) ?: return RaResult.Unavailable
        if (json["Error"] != null || json["error"] != null) return RaResult.Unavailable
        val totalPoints: Int? = if (json.containsKey("TotalPoints") && json["TotalPoints"] != null) {
            (json["TotalPoints"] as? Long)?.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt()
                ?: return RaResult.Unavailable
        } else null
        val rawRecent = if (json.containsKey("RecentlyPlayed") && json["RecentlyPlayed"] != null) {
            json["RecentlyPlayed"] as? List<*> ?: return RaResult.Unavailable
        } else null
        val rawAwarded = json["Awarded"]
        val awarded: Map<*, *>? = when (rawAwarded) {
            null -> null
            is Map<*, *> -> rawAwarded
            is List<*> -> if (rawAwarded.isEmpty()) emptyMap<Any?, Any?>() else return RaResult.Unavailable
            else -> return RaResult.Unavailable
        }
        val hasProfileIdentity =
            (json["MemberSince"] as? String)?.isNotBlank() == true ||
                (json["Status"] as? String)?.isNotBlank() == true ||
                (json["User"] as? String)?.isNotBlank() == true ||
                (json["ID"] as? Long)?.let { it > 0L } == true ||
                (json["RecentlyPlayedCount"] as? Long)?.let { it >= 0L } == true ||
                (json["TotalTruePoints"] as? Long)?.let { it >= 0L } == true
        if (totalPoints == null && (rawRecent == null || !hasProfileIdentity)) return RaResult.Unavailable
        val recentList = rawRecent.orEmpty()
        val parsedRecent = ArrayList<RaRecentGame>(minOf(recentList.size, 5))
        for (index in 0 until minOf(recentList.size, 5)) {
            val game = recentList[index] as? Map<*, *> ?: return RaResult.Unavailable
            val id = (game["GameID"] as? Long)?.takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt()
                ?: return RaResult.Unavailable
            val title = (game["Title"] as? String)?.take(128) ?: return RaResult.Unavailable
            val consoleName = (game["ConsoleName"] as? String)?.take(64) ?: ""
            val award = awarded?.get(id.toString()) as? Map<*, *>
            val achieved = (award?.get("NumAchieved") as? Long)?.toInt()
            val total = (award?.get("NumPossibleAchievements") as? Long)?.toInt()
            parsedRecent.add(RaRecentGame(id, title, consoleName, achieved, total))
        }
        return RaResult.Ok(RaSummary(totalPoints, parsedRecent))
    }

    /** The person's progress in RetroAchievements' game [gameId]. */
    fun progress(https: BoundedHttps, user: String, key: String, gameId: Int): RaResult<RaProgress> =
        when (val body = get(https, "API_GetGameInfoAndUserProgress.php?g=$gameId&u=${q(user)}&y=${q(key)}")) {
            is RaResult.Ok -> parseProgressResponse(body.value)
            RaResult.WrongKey -> RaResult.WrongKey
            RaResult.Unavailable -> RaResult.Unavailable
        }

    internal fun parseProgressResponse(body: String): RaResult<RaProgress> {
        if (refusal(body)) return RaResult.WrongKey
        val json = ScreenScraperJson.parseStrictObject(body) ?: return RaResult.Unavailable
        val title = (json["Title"] as? String)?.take(128) ?: return RaResult.Unavailable
        val awarded = (json["NumAwardedToUser"] as? Long)?.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt()
            ?: return RaResult.Unavailable
        val total = (json["NumAchievements"] as? Long)?.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt()
            ?: return RaResult.Unavailable
        return RaResult.Ok(RaProgress(title, awarded, total))
    }

    /**
     * Parses a console's `API_GetGameList.php` response into an order-independent lookup table (INV-EX-08).
     * Any hash, exact title, or coarse plain title claimed by more than one distinct game ID is marked ambiguous and
     * excluded rather than resolved by array order.
     */
    internal fun parseGameList(body: String): RaConsoleGames? {
        val list = ScreenScraperJson.parseStrictArray(body) ?: return null
        val byHash = HashMap<String, Int>()
        val byExact = HashMap<String, Int>()
        val byPlain = HashMap<String, Int>()
        fun recordUnique(target: MutableMap<String, Int>, key: String, id: Int) {
            if (key.isEmpty()) return
            val existing = target[key]
            when {
                existing == null -> target[key] = id
                existing != id -> target[key] = AMBIGUOUS_ID
            }
        }
        for (entry in list) {
            val game = entry as? Map<*, *> ?: return null
            val id = (game["ID"] as? Long)?.takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt() ?: return null
            val title = game["Title"] as? String ?: ""
            // Hacks, homebrew and test kits are marked with a leading tilde; a title never matches them.
            if (title.isNotBlank() && !title.startsWith("~")) {
                recordUnique(byExact, exactTitle(title), id)
                recordUnique(byPlain, plain(title), id)
            }
            val hashes = game["Hashes"] as? List<*> ?: continue
            for (rawHash in hashes) {
                val hash = rawHash as? String ?: return null
                recordUnique(byHash, hash.lowercase(Locale.ROOT), id)
            }
        }
        return RaConsoleGames(
            byHash = byHash.filterValues { it != AMBIGUOUS_ID },
            byTitle = byPlain.filterValues { it != AMBIGUOUS_ID },
            byExactTitle = byExact.filterValues { it != AMBIGUOUS_ID },
        )
    }

    private const val AMBIGUOUS_ID = -1

    /** [console]'s games with achievements, asked once per run and kept for the few consoles used most recently. */
    fun games(https: BoundedHttps, key: String, console: Int): RaResult<RaConsoleGames> {
        synchronized(consoleLists) { consoleLists[console] }?.let { return RaResult.Ok(it) }
        return when (val body = get(https, "API_GetGameList.php?i=$console&h=1&f=1&y=${q(key)}")) {
            is RaResult.Ok -> {
                val games = parseGameList(body.value) ?: return RaResult.Unavailable
                synchronized(consoleLists) {
                    consoleLists[console] = games
                    while (consoleLists.size > MAX_CACHED_CONSOLES) consoleLists.remove(consoleLists.keys.first())
                }
                RaResult.Ok(games)
            }
            RaResult.WrongKey -> RaResult.WrongKey
            RaResult.Unavailable -> RaResult.Unavailable
        }
    }
}
