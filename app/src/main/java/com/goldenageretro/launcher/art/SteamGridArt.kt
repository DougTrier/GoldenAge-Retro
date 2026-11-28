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
import com.goldenageretro.persistence.ProviderAuthentication
import com.goldenageretro.persistence.ProviderConnection
import com.goldenageretro.persistence.ProviderNetworkScope
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import com.goldenageretro.security.http.ScopedCredential
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * SteamGridDB (IMP-32.03, baseline 1086). Its terms allow personal, non-commercial use through the service's normal
 * functionality and forbid automated use, so it is asked about one game at a time on the person's press (INV-706). The
 * key travels only as a bearer header to SteamGridDB's own origin; pictures come from its own image hosts with no key.
 */
internal object SteamGridArt : KeyedArt {
    const val ORIGIN = "https://www.steamgriddb.com"
    private val ID: UUID = UUID.fromString("3e7a9c21-5b4d-4f6e-8a1c-7d2e9b0f4a63")
    private const val API = "$ORIGIN/api/v2"
    private val KEY = Regex("[A-Za-z0-9]{16,64}")
    private val PICTURE_HOSTS = Regex("(cdn[0-9]*|img)\\.steamgriddb\\.com")

    override val source = ArtSource.STEAMGRIDDB
    override val name = R.string.sgdb1086_source
    override val about = R.string.sgdb1086_line
    override val accountLabel: Int? = null
    override val keyLabel = R.string.sgdb1086_key

    override fun login(context: Context) = UserKeyLogin(context, ID, "SteamGridDB", ORIGIN)
    override fun validEntry(account: String, key: String): Boolean = KEY.matches(key)
    fun validKey(key: String): Boolean = validEntry("", key)
    override fun pictureAllowed(url: String): Boolean = KeyedArtWire.allowed(url, PICTURE_HOSTS)

    private fun credential(key: String): ScopedCredential? {
        val connection = ProviderConnection.create(ID, "SteamGridDB", true, ORIGIN, ProviderNetworkScope.PublicInternet,
            ProviderAuthentication.Bearer, null) ?: return null
        val bytes = key.toByteArray(Charsets.US_ASCII)
        return try { ScopedCredential.of(connection, bytes) } finally { bytes.fill(0) }
    }

    /** One answer from SteamGridDB's API with the key, or the reason there is none. */
    private fun ask(https: BoundedHttps, key: String, path: String): RaResult<JSONObject> {
        val target = HttpsTarget.parse("$API/$path") ?: return RaResult.Unavailable
        val body = ByteArrayOutputStream()
        val result = credential(key)?.use { credential ->
            https.download(HttpsRequest(target, BodyRole.Api, KeyedArtWire.agent, ProviderNetworkScope.PublicInternet, credential),
                KeyedArtWire.MAX_ANSWER) { bytes, count -> body.write(bytes, 0, count) }
        } ?: return RaResult.WrongKey
        return when {
            result is HttpsResult.Answered && result.status == 200 -> try {
                val json = ScreenScraperJson.parseObject(body.toString(Charsets.UTF_8.name()))
                if (json.optBoolean("success")) RaResult.Ok(json) else RaResult.Unavailable
            } catch (_: JSONException) { RaResult.Unavailable }
            result is HttpsResult.Answered && (result.status == 401 || result.status == 403) -> RaResult.WrongKey
            else -> RaResult.Unavailable
        }
    }

    /** Whether SteamGridDB accepts [key]: one search for a well-known game. */
    override fun check(https: BoundedHttps, account: String, key: String): RaResult<Unit> =
        when (ask(https, key, "search/autocomplete/Tetris")) {
            is RaResult.Ok -> RaResult.Ok(Unit)
            RaResult.WrongKey -> RaResult.WrongKey
            RaResult.Unavailable -> RaResult.Unavailable
        }
    fun check(https: BoundedHttps, key: String): RaResult<Unit> = check(https, "", key)

    /** The first 600x900 static grid for [title], SteamGridDB's best match; null when it has none. */
    override fun boxArt(https: BoundedHttps, account: String, key: String, title: String, platform: String?): RaResult<String?> {
        val name = KeyedArtWire.name(title).takeIf { it.isNotBlank() } ?: return RaResult.Ok(null)
        val search = when (val answer = ask(https, key, "search/autocomplete/${KeyedArtWire.encode(name)}")) {
            is RaResult.Ok -> answer.value
            RaResult.WrongKey -> return RaResult.WrongKey
            RaResult.Unavailable -> return RaResult.Unavailable
        }
        val gameId = search.optJSONArray("data")?.optJSONObject(0)?.optLong("id")?.takeIf { it > 0 } ?: return RaResult.Ok(null)
        val grids = when (val answer = ask(https, key, "grids/game/$gameId?dimensions=600x900&types=static&nsfw=false&humor=false")) {
            is RaResult.Ok -> answer.value
            RaResult.WrongKey -> return RaResult.WrongKey
            RaResult.Unavailable -> return RaResult.Unavailable
        }
        val url = grids.optJSONArray("data")?.optJSONObject(0)?.optString("url").orEmpty()
        return RaResult.Ok(url.takeIf { pictureAllowed(it) })
    }
}
