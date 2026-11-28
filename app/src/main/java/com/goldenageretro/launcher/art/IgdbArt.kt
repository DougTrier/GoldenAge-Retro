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
import android.os.SystemClock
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
import com.goldenageretro.security.http.HttpsBody
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import com.goldenageretro.security.http.ScopedCredential
import org.json.JSONException
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * IGDB (IMP-32.03, baseline 1087), free for non-commercial use under the Twitch Developer Service Agreement, with the
 * person's own Twitch application: its client ID and secret buy an app access token from Twitch, the secret sent only in
 * a form body to Twitch's own token origin, never in an address; the token is held in memory until shortly before it
 * expires and sent only as a bearer header to IGDB's own API origin, with the client ID beside it. One game on a press,
 * within IGDB's four requests a second; the cover comes from IGDB's own image host with nothing secret (INV-706).
 */
internal object IgdbArt : KeyedArt {
    /** Twitch's address for an app access token, a public endpoint. */
    private const val TWITCH_GRANT_URL = "https://id.twitch.tv/oauth2/token"
    const val ORIGIN = "https://api.igdb.com"
    private val ID: UUID = UUID.fromString("c1d8e4a7-6b3f-4e92-8a5d-2f7c0b9e1a46")
    private val CLIENT = Regex("[a-z0-9]{20,64}")
    private val SECRET = Regex("[a-z0-9]{20,64}")
    private val IMAGE_ID = Regex("[A-Za-z0-9_]{1,64}")
    private val PICTURE_HOSTS = Regex("images\\.igdb\\.com")
    /** Renewed a minute before Twitch says it ends. */
    private const val EARLY_MS = 60_000L

    /** A Twitch token for one client ID and secret: the secret only as its SHA-256, never kept in plain text. */
    private class Token(val client: String, val secret: String, val value: String, val until: Long)
    @Volatile private var token: Token? = null

    override val source = ArtSource.IGDB
    override val name = R.string.igdb1087_source
    override val about = R.string.igdb1087_line
    override val accountLabel: Int = R.string.igdb1087_client
    override val keyLabel = R.string.igdb1087_secret

    override fun login(context: Context) = UserKeyLogin(context, ID, "IGDB", ORIGIN)
    override fun validEntry(account: String, key: String): Boolean = CLIENT.matches(account) && SECRET.matches(key)
    override fun pictureAllowed(url: String): Boolean = KeyedArtWire.allowed(url, PICTURE_HOSTS)

    /** A token for [client], from memory while it lasts, else from Twitch; the reason when there is none. */
    private fun token(https: BoundedHttps, client: String, secret: String): RaResult<String> {
        cached(client, secret, SystemClock.elapsedRealtime())?.let { return RaResult.Ok(it) }
        val target = HttpsTarget.parse(TWITCH_GRANT_URL) ?: return RaResult.Unavailable
        val form = "client_id=${KeyedArtWire.encode(client)}&client_secret=${KeyedArtWire.encode(secret)}" +
            "&grant_type=client_credentials"
        val bytes = form.toByteArray(Charsets.US_ASCII)
        val body = ByteArrayOutputStream()
        val result = try {
            https.download(HttpsRequest(target, BodyRole.Api, KeyedArtWire.agent,
                body = HttpsBody("application/x-www-form-urlencoded", bytes)), KeyedArtWire.MAX_ANSWER) { b, n -> body.write(b, 0, n) }
        } finally { bytes.fill(0) }
        return when {
            result is HttpsResult.Answered && result.status == 200 -> try {
                val json = ScreenScraperJson.parseObject(body.toString(Charsets.UTF_8.name()))
                val value = json.optString("access_token").takeIf { it.isNotBlank() && it.all { c -> c.code in 0x21..0x7e } }
                    ?: return RaResult.Unavailable
                val seconds = json.optLong("expires_in", 0L).coerceIn(0L, 90L * 24 * 3600)
                keep(client, secret, value, SystemClock.elapsedRealtime() + seconds * 1_000 - EARLY_MS)
                RaResult.Ok(value)
            } catch (_: JSONException) { RaResult.Unavailable }
            result is HttpsResult.Answered && result.status in setOf(400, 401, 403) -> RaResult.WrongKey
            else -> RaResult.Unavailable
        }
    }

    private fun bearer(value: String): ScopedCredential? {
        val connection = ProviderConnection.create(ID, "IGDB", true, ORIGIN, ProviderNetworkScope.PublicInternet,
            ProviderAuthentication.Bearer, null) ?: return null
        val bytes = value.toByteArray(Charsets.US_ASCII)
        return try { ScopedCredential.of(connection, bytes) } finally { bytes.fill(0) }
    }

    /** Whether Twitch gives this client ID and secret a token. */
    override fun check(https: BoundedHttps, account: String, key: String): RaResult<Unit> =
        when (token(https, account, key)) {
            is RaResult.Ok -> RaResult.Ok(Unit)
            RaResult.WrongKey -> RaResult.WrongKey
            RaResult.Unavailable -> RaResult.Unavailable
        }

    override fun boxArt(https: BoundedHttps, account: String, key: String, title: String, platform: String?): RaResult<String?> {
        val name = KeyedArtWire.name(title).filter { it != '"' && it != '\\' && it.code >= 0x20 }.take(MAX_NAME)
            .takeIf { it.isNotBlank() } ?: return RaResult.Ok(null)
        val access = when (val got = token(https, account, key)) {
            is RaResult.Ok -> got.value
            RaResult.WrongKey -> return RaResult.WrongKey
            RaResult.Unavailable -> return RaResult.Unavailable
        }
        val target = HttpsTarget.parse("$ORIGIN/v4/games") ?: return RaResult.Unavailable
        val query = "search \"$name\"; fields name,cover.image_id; limit 1;".toByteArray(Charsets.UTF_8)
        val body = ByteArrayOutputStream()
        val result = bearer(access)?.use { credential ->
            https.download(HttpsRequest(target, BodyRole.Api, KeyedArtWire.agent, ProviderNetworkScope.PublicInternet, credential,
                HttpsBody("text/plain", query), "Client-ID" to account), KeyedArtWire.MAX_ANSWER) { b, n -> body.write(b, 0, n) }
        } ?: return RaResult.Unavailable
        return when {
            result is HttpsResult.Answered && result.status == 200 -> try {
                val image = ScreenScraperJson.parseArray(body.toString(Charsets.UTF_8.name())).optJSONObject(0)?.optJSONObject("cover")
                    ?.optString("image_id")?.takeIf { IMAGE_ID.matches(it) }
                RaResult.Ok(image?.let { "https://images.igdb.com/igdb/image/upload/t_cover_big/$it.jpg" })
            } catch (_: JSONException) { RaResult.Unavailable }
            result is HttpsResult.Answered && (result.status == 401 || result.status == 403) -> { token = null; RaResult.WrongKey }
            else -> RaResult.Unavailable
        }
    }

    /**
     * The token kept for exactly this client ID and secret while it lasts (baseline 1095): a wrong secret with the
     * same client ID is asked of Twitch again, never answered from memory as if it were right.
     */
    internal fun cached(client: String, secret: String, now: Long): String? =
        token?.takeIf { it.client == client && it.secret == fingerprint(secret) && now < it.until }?.value

    internal fun keep(client: String, secret: String, value: String, until: Long) {
        token = Token(client, fingerprint(secret), value, until)
    }

    /** The person forgot the key: its token goes too (baseline 1095). */
    override fun forgetKey() { token = null }

    private fun fingerprint(secret: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(secret.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private const val MAX_NAME = 120
}
