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
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.keys.RaResult
import com.goldenageretro.launcher.keys.UserKeyLogin
import com.goldenageretro.launcher.scrape.ArtSource
import com.goldenageretro.launcher.scrape.ScreenScraperJson
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * TheGamesDB (IMP-32.03, baseline 1086), through its documented v1 API with the person's own key and its monthly
 * allowance: a search by name, then that game's front box art. TheGamesDB takes its key as the `apikey` query value, so
 * the address is built only here, sent only over HTTPS to TheGamesDB's own API host and never logged or shown; pictures
 * come from its own image host with no key (INV-706).
 */
internal object TheGamesDbArt : KeyedArt {
    const val ORIGIN = "https://api.thegamesdb.net"
    private val ID: UUID = UUID.fromString("9b4e2d7a-1c6f-4a83-b5e0-6f2a8d1c3e57")
    private val KEY = Regex("[A-Za-z0-9]{32,128}")
    private val PICTURE_HOSTS = Regex("cdn\\.thegamesdb\\.net")

    override val source = ArtSource.THEGAMESDB
    override val name = R.string.tgdb1086_source
    override val about = R.string.tgdb1086_line
    override val accountLabel: Int? = null
    override val keyLabel = R.string.tgdb1086_key

    override fun login(context: Context) = UserKeyLogin(context, ID, "TheGamesDB", ORIGIN)
    override fun validEntry(account: String, key: String): Boolean = KEY.matches(key)
    override fun pictureAllowed(url: String): Boolean = KeyedArtWire.allowed(url, PICTURE_HOSTS)

    /** One answer from TheGamesDB with the key in its query, or the reason there is none. The address is never kept. */
    private fun ask(https: BoundedHttps, key: String, path: String, query: String): RaResult<JSONObject> {
        val target = HttpsTarget.parse("$ORIGIN/$path?apikey=${KeyedArtWire.encode(key)}&$query") ?: return RaResult.WrongKey
        val body = ByteArrayOutputStream()
        val result = https.download(HttpsRequest(target, BodyRole.Api, KeyedArtWire.agent), KeyedArtWire.MAX_ANSWER) { bytes, count ->
            body.write(bytes, 0, count)
        }
        return when {
            result is HttpsResult.Answered && result.status == 200 -> try {
                val json = ScreenScraperJson.parseObject(body.toString(Charsets.UTF_8.name()))
                if (json.optInt("code") == 200) RaResult.Ok(json) else RaResult.Unavailable
            } catch (_: JSONException) { RaResult.Unavailable }
            result is HttpsResult.Answered && (result.status == 401 || result.status == 403) -> RaResult.WrongKey
            else -> RaResult.Unavailable
        }
    }

    /** Whether TheGamesDB accepts [key]: one search for a well-known game. */
    override fun check(https: BoundedHttps, account: String, key: String): RaResult<Unit> =
        when (ask(https, key, "v1.1/Games/ByGameName", "name=Tetris")) {
            is RaResult.Ok -> RaResult.Ok(Unit)
            RaResult.WrongKey -> RaResult.WrongKey
            RaResult.Unavailable -> RaResult.Unavailable
        }

    override fun boxArt(https: BoundedHttps, account: String, key: String, title: String, platform: String?): RaResult<String?> {
        val name = KeyedArtWire.name(title).takeIf { it.isNotBlank() } ?: return RaResult.Ok(null)
        val search = when (val answer = ask(https, key, "v1.1/Games/ByGameName", "name=${KeyedArtWire.encode(name)}")) {
            is RaResult.Ok -> answer.value
            RaResult.WrongKey -> return RaResult.WrongKey
            RaResult.Unavailable -> return RaResult.Unavailable
        }
        val gameId = search.optJSONObject("data")?.optJSONArray("games")?.optJSONObject(0)?.optLong("id")
            ?.takeIf { it > 0 } ?: return RaResult.Ok(null)
        val images = when (val answer = ask(https, key, "v1/Games/Images", "games_id=$gameId&filter%5Btype%5D=boxart")) {
            is RaResult.Ok -> answer.value
            RaResult.WrongKey -> return RaResult.WrongKey
            RaResult.Unavailable -> return RaResult.Unavailable
        }
        return RaResult.Ok(frontBox(images, gameId))
    }

    /** The front box art's address in an images answer, or null. */
    internal fun frontBox(images: JSONObject, gameId: Long): String? {
        val data = images.optJSONObject("data") ?: return null
        val base = data.optJSONObject("base_url")?.optString("original").orEmpty()
        val list = data.optJSONObject("images")?.optJSONArray(gameId.toString()) ?: return null
        for (i in 0 until list.length()) {
            val image = list.optJSONObject(i) ?: continue
            if (image.optString("type") == "boxart" && image.optString("side") == "front") {
                val file = image.optString("filename")
                if (file.isNotBlank() && !file.contains("..")) return (base + file).takeIf { pictureAllowed(it) }
            }
        }
        return null
    }
}
