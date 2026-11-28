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
import org.json.JSONArray
import org.json.JSONException
import java.net.URLEncoder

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

/** One console's games as RetroAchievements lists them: by file MD5 and by plain title. */
internal class RaConsoleGames(val byHash: Map<String, Int>, val byTitle: Map<String, Int>) {
    /** The game for [md5] when RetroAchievements hashes this console's files whole, else by [title]; null when neither. */
    fun match(md5: String?, title: String): Int? = md5?.let { byHash[it.lowercase()] } ?: byTitle[RetroAchievementsClient.plain(title)]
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

    /** A title reduced for comparison: lower case, without region or version tags in brackets, letters and digits only. */
    fun plain(title: String): String =
        title.lowercase().replace(Regex("[(\\[][^)\\]]*[)\\]]"), " ").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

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
            is RaResult.Ok -> try {
                val json = ScreenScraperJson.parseObject(body.value)
                val awarded = json.optJSONObject("Awarded")
                val recent = json.optJSONArray("RecentlyPlayed") ?: JSONArray()
                RaResult.Ok(RaSummary(if (json.has("TotalPoints")) json.optInt("TotalPoints") else null,
                    (0 until minOf(recent.length(), 5)).map { index ->
                        val game = recent.getJSONObject(index)
                        val id = game.getInt("GameID")
                        val award = awarded?.optJSONObject(id.toString())
                        RaRecentGame(id, game.optString("Title").take(128), game.optString("ConsoleName").take(64),
                            award?.optInt("NumAchieved"), award?.optInt("NumPossibleAchievements"))
                    }))
            } catch (_: JSONException) { RaResult.Unavailable }
            RaResult.WrongKey -> RaResult.WrongKey
            RaResult.Unavailable -> RaResult.Unavailable
        }

    /** The person's progress in RetroAchievements' game [gameId]. */
    fun progress(https: BoundedHttps, user: String, key: String, gameId: Int): RaResult<RaProgress> =
        when (val body = get(https, "API_GetGameInfoAndUserProgress.php?g=$gameId&u=${q(user)}&y=${q(key)}")) {
            is RaResult.Ok -> try {
                val json = ScreenScraperJson.parseObject(body.value)
                RaResult.Ok(RaProgress(json.optString("Title").take(128), json.optInt("NumAwardedToUser"),
                    json.optInt("NumAchievements")))
            } catch (_: JSONException) { RaResult.Unavailable }
            RaResult.WrongKey -> RaResult.WrongKey
            RaResult.Unavailable -> RaResult.Unavailable
        }

    /** [console]'s games with achievements, asked once per run and kept for the few consoles used most recently. */
    fun games(https: BoundedHttps, key: String, console: Int): RaResult<RaConsoleGames> {
        synchronized(consoleLists) { consoleLists[console] }?.let { return RaResult.Ok(it) }
        return when (val body = get(https, "API_GetGameList.php?i=$console&h=1&f=1&y=${q(key)}")) {
            is RaResult.Ok -> try {
                val list = ScreenScraperJson.parseArray(body.value)
                val byHash = HashMap<String, Int>()
                val byTitle = HashMap<String, Int>()
                for (index in 0 until list.length()) {
                    val game = list.getJSONObject(index)
                    val id = game.getInt("ID")
                    val title = game.optString("Title")
                    // Hacks, homebrew and test kits are marked with a leading tilde; a title never matches them.
                    if (title.isNotBlank() && !title.startsWith("~")) byTitle.putIfAbsent(plain(title), id)
                    val hashes = game.optJSONArray("Hashes") ?: continue
                    for (h in 0 until hashes.length()) byHash[hashes.getString(h).lowercase()] = id
                }
                val games = RaConsoleGames(byHash, byTitle)
                synchronized(consoleLists) {
                    consoleLists[console] = games
                    while (consoleLists.size > MAX_CACHED_CONSOLES) consoleLists.remove(consoleLists.keys.first())
                }
                RaResult.Ok(games)
            } catch (_: JSONException) { RaResult.Unavailable }
            RaResult.WrongKey -> RaResult.WrongKey
            RaResult.Unavailable -> RaResult.Unavailable
        }
    }
}
