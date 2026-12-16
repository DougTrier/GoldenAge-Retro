/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.keys

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.AtomicFile
import androidx.core.net.toUri
import com.goldenageretro.launcher.BuildConfig
import com.goldenageretro.launcher.scrape.ScreenScraperJson
import com.goldenageretro.launcher.storage.WholeJson
import com.goldenageretro.persistence.KeptAtomicFile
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

/** One game the person owns on Steam: its app id, name and total playtime in minutes. */
internal data class SteamGame(val appId: Int, val name: String, val minutes: Int)

/**
 * Steam's public Web API with the person's own key and Steam ID (IMP-26.05): the games they own, read only, through the
 * shared bounded client (INV-28, INV-434). The key travels only in the query of a request to api.steampowered.com, and
 * no rendering of a result repeats it (INV-49). Steam answers a private profile with an empty list, which is shown as
 * such, never as "no games".
 */
internal object SteamClient {
    private const val HOST = "https://api.steampowered.com"
    private val STEAM_ID = Regex("7656119[0-9]{10}")
    private val KEY = Regex("[0-9A-Fa-f]{32}")
    private const val MAX_GAMES = 20_000

    fun validId(id: String): Boolean = STEAM_ID.matches(id.trim())
    fun validKey(key: String): Boolean = KEY.matches(key.trim())

    /** The owned games, most played first; [RaResult] serves here for its three plain outcomes. */
    fun owned(https: BoundedHttps, steamId: String, key: String): RaResult<List<SteamGame>?> {
        val path = "/IPlayerService/GetOwnedGames/v1/?key=${URLEncoder.encode(key.trim(), "UTF-8")}" +
            "&steamid=${steamId.trim()}&include_appinfo=1&include_played_free_games=1&format=json"
        val target = HttpsTarget.parse(HOST + path) ?: return RaResult.Unavailable
        return when (val result = https.get(HttpsRequest(target, BodyRole.Api, "GoldenageRetro/${BuildConfig.VERSION_NAME}"))) {
            is HttpsResult.Answered -> when (result.status) {
                200 -> parseOwnedResponse(String(result.body, Charsets.UTF_8))
                401, 403 -> RaResult.WrongKey
                else -> RaResult.Unavailable
            }
            else -> RaResult.Unavailable
        }
    }

    /**
     * Validates and parses a Steam `GetOwnedGames/v1` HTTP 200 payload (INV-EX-07).
     * Requires a positive `"response"` object envelope; structurally unrelated JSON (e.g. `{"maintenance":true}`),
     * wrong-typed `"games"`, contradictory `"game_count"`, or malformed game rows return [RaResult.Unavailable] so
     * callers never authorize credential saves or wipe cached games on unexpected HTTP 200 bodies.
     */
    internal fun parseOwnedResponse(body: String): RaResult<List<SteamGame>?> {
        val root = ScreenScraperJson.parseStrictObject(body) ?: return RaResult.Unavailable
        val response = root["response"] as? Map<*, *> ?: return RaResult.Unavailable
        // A genuine private Steam profile returns an empty response object: `{"response":{}}`.
        if (response.isEmpty()) return RaResult.Ok(null)
        val count = if (response.containsKey("game_count")) {
            (response["game_count"] as? Long)?.takeIf { it >= 0L } ?: return RaResult.Unavailable
        } else null
        if (!response.containsKey("games")) {
            // Only an explicit zero-game response (`{"response":{"game_count":0}}`) is a valid empty public library.
            return if (count == 0L && response.size == 1) RaResult.Ok(emptyList()) else RaResult.Unavailable
        }
        val rawGames = response["games"] as? List<*> ?: return RaResult.Unavailable
        // INV-FA-15: Reject contradictory declared game_count vs actual array length (allowing MAX_GAMES truncation).
        if (count != null) {
            if (rawGames.size < MAX_GAMES && count != rawGames.size.toLong()) return RaResult.Unavailable
            if (rawGames.size >= MAX_GAMES && count < MAX_GAMES.toLong()) return RaResult.Unavailable
        }
        val limit = minOf(rawGames.size, MAX_GAMES)
        val parsed = ArrayList<SteamGame>(limit)
        val seenIds = HashSet<Int>(limit)
        for (index in 0 until limit) {
            val game = rawGames[index] as? Map<*, *> ?: return RaResult.Unavailable
            val id = (game["appid"] as? Long)?.takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt()
                ?: return RaResult.Unavailable
            // INV-FA-15: Duplicate app IDs indicate a contradictory/corrupted collection response.
            if (!seenIds.add(id)) return RaResult.Unavailable
            val rawName = game["name"]
            if (rawName != null && rawName !is String) return RaResult.Unavailable
            val name = rawName?.ifBlank { "App $id" }?.take(160) ?: "App $id"
            val rawMinutes = game["playtime_forever"]
            val minutes = when (rawMinutes) {
                null -> 0
                is Long -> rawMinutes.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                else -> return RaResult.Unavailable
            }
            parsed.add(SteamGame(id, name, minutes))
        }
        return RaResult.Ok(parsed.sortedWith(compareByDescending<SteamGame> { it.minutes }.thenBy { it.name.lowercase() }))
    }

    internal fun parse(games: JSONArray): List<SteamGame> = (0 until minOf(games.length(), MAX_GAMES)).mapNotNull { index ->
        val game = games.optJSONObject(index) ?: return@mapNotNull null
        val id = game.optInt("appid", -1).takeIf { it > 0 } ?: return@mapNotNull null
        SteamGame(id, game.optString("name").ifBlank { "App $id" }.take(160), game.optInt("playtime_forever"))
    }.sortedWith(compareByDescending<SteamGame> { it.minutes }.thenBy { it.name.lowercase() })
}

/**
 * The last owned-games list, kept so the page shows it without the network; nonsecret, replaced whole. It is kept with
 * the Steam account it belongs to (Codex release re-audit 18, finding 18-07), and read only for that account, so one
 * account's games are never shown or brought into the Library under another. A list written before lists named their
 * account is shown to none, since whose it is cannot be known; the next Refresh keeps the list with its account.
 */
internal class SteamGamesCache(context: Context) {
    private val file = KeptAtomicFile(File(context.filesDir, "steam-owned.json"))

    /**
     * A kept list and the account it is kept for: an empty [owner] is a list kept with no account, and a null one a
     * list kept before lists named their account, whose account is not known (18-07).
     */
    data class Kept(val owner: String?, val games: List<SteamGame>) {
        /**
         * The list when it is [account]'s (null when no account is signed in) or kept with no account; else none. A
         * list from before lists named their account is never shown, as it may be another account's: the next Refresh
         * lists the signed-in account's games again (the review after 18-07).
         */
        fun forAccount(account: String?): List<SteamGame> =
            if (owner != null && (owner.isEmpty() || owner == account)) games else emptyList()
    }

    /** The list as it is kept, with its account; nothing kept when it cannot be read. */
    fun readKept(): Kept = synchronized(cacheLock) {
        try {
            when (val kept = WholeJson.value(String(file.readFully(), Charsets.UTF_8))) {
                is JSONArray -> Kept(null, SteamClient.parse(kept))
                is JSONObject -> {
                    val owner = kept.opt(ACCOUNT) as? String ?: return@synchronized NOTHING
                    val games = kept.opt(GAMES) as? JSONArray ?: return@synchronized NOTHING
                    Kept(owner, SteamClient.parse(games))
                }
                else -> NOTHING
            }
        } catch (_: IOException) { NOTHING } catch (_: JSONException) { NOTHING }
    }

    /** The list kept for [account] (null when no account is signed in), or one kept with no account; else none. */
    fun read(account: String? = null): List<SteamGame> = readKept().forAccount(account)

    /** Keeps [games] as [account]'s list; whether it was kept. */
    fun save(games: List<SteamGame>, account: String = ""): Boolean = synchronized(cacheLock) {
        val stream = try { file.startWrite() } catch (_: IOException) { return@synchronized false }
        try {
            val array = JSONArray()
            games.forEach { array.put(JSONObject().put("appid", it.appId).put("name", it.name).put("playtime_forever", it.minutes)) }
            stream.write(JSONObject().put(ACCOUNT, account).put(GAMES, array).toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(stream); true
        } catch (_: IOException) { file.failWrite(stream); false }
    }

    /**
     * Removes the list; whether nothing of it is left (the inventory sweep after Codex's seventeenth re-audit: Sign out
     * never leaves a signed-out account's games behind to be listed and brought into the Library).
     */
    fun clear(): Boolean = synchronized(cacheLock) {
        file.delete()
        listOf(file.baseFile, File(file.baseFile.path + ".bak"), File(file.baseFile.path + ".new")).none { it.exists() }
    }

    /** A stale sign-out may only erase its own list. The snapshot can restore it if the vault refuses. */
    fun clearForSignOut(account: String?): Kept? = synchronized(cacheLock) {
        val previous = readKept()
        if (!previous.owner.isNullOrEmpty() && previous.owner != account) return@synchronized NOTHING
        previous.takeIf { clear() }
    }

    /** A later refresh or account switch owns any replacement and must always win. */
    fun restoreAfterRefusal(previous: Kept, account: String?) = synchronized(cacheLock) {
        val owner = previous.owner ?: return@synchronized
        if (previous.games.isEmpty() || (owner.isNotEmpty() && owner != account)) return@synchronized
        val paths = listOf(file.baseFile, File(file.baseFile.path + ".bak"), File(file.baseFile.path + ".new"))
        if (paths.all { java.nio.file.Files.notExists(it.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) }) {
            save(previous.games, owner)
        }
    }

    private companion object {
        // Page recreation creates separate cache objects; AtomicFile provides no thread exclusion.
        val cacheLock = Any()
        const val ACCOUNT = "account"
        const val GAMES = "games"
        val NOTHING = Kept("", emptyList())
    }
}

/** How starting a Steam game went. */
internal enum class SteamStart { Sent, OpenedSteamLink, NoSteamApp }

/**
 * Starts a Steam game through an installed app (IMP-26.05): a `steam://run/<id>` link when an app handles it, otherwise
 * Steam Link opened to its own library. Nothing is installed or changed for the person.
 */
internal object SteamLauncher {
    const val STEAM_LINK = "com.valvesoftware.steamlink"

    fun start(context: Context, appId: Int): SteamStart {
        val run = Intent(Intent.ACTION_VIEW, "steam://run/$appId".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (run.resolveActivity(context.packageManager) != null) {
            try { context.startActivity(run); return SteamStart.Sent } catch (_: ActivityNotFoundException) { } catch (_: SecurityException) { }
        }
        val link = context.packageManager.getLaunchIntentForPackage(STEAM_LINK)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: return SteamStart.NoSteamApp
        return try { context.startActivity(link); SteamStart.OpenedSteamLink } catch (_: ActivityNotFoundException) {
            SteamStart.NoSteamApp
        } catch (_: SecurityException) { SteamStart.NoSteamApp }
    }
}
