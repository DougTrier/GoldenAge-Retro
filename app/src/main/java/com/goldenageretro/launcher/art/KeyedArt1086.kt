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
import androidx.annotation.StringRes
import com.goldenageretro.launcher.keys.RaResult
import com.goldenageretro.launcher.keys.UserKeyLogin
import com.goldenageretro.launcher.scrape.ArtSource
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import java.io.ByteArrayOutputStream

/**
 * An art source the person uses with their own key (IMP-32.03, baseline 1086): SteamGridDB, TheGamesDB, IGDB. Each is
 * asked about one game at a time, only on the person's press, as each one's terms allow (INV-706). The key is checked
 * with the source before it is kept, encrypted, on this device (INV-49, INV-113); a picture is fetched only from the
 * source's own image hosts, and kept beside any picture the game already has, where the person chooses (INV-654).
 */
internal interface KeyedArt {
    val source: ArtSource
    @get:StringRes val name: Int
    @get:StringRes val about: Int
    /** The account field's label when the source needs one (IGDB's client ID), or null when only a key is asked. */
    @get:StringRes val accountLabel: Int?
    @get:StringRes val keyLabel: Int
    fun login(context: Context): UserKeyLogin
    fun validEntry(account: String, key: String): Boolean
    fun check(https: BoundedHttps, account: String, key: String): RaResult<Unit>
    /** The address of [title]'s front box art, or null when the source has none. */
    fun boxArt(https: BoundedHttps, account: String, key: String, title: String, platform: String?): RaResult<String?>
    fun pictureAllowed(url: String): Boolean
    /** Drops anything kept in memory for the key the person just forgot; most sources keep nothing. */
    fun forgetKey() {}

    companion object {
        val ALL: List<KeyedArt> get() = listOf(SteamGridArt, TheGamesDbArt, IgdbArt)
    }
}

/** Fetches [art]'s box art for [gameId] and keeps it beside what the game has; one game, on the person's press. */
internal fun KeyedArt.fetch(context: Context, gameId: String, title: String?, platform: String?, https: BoundedHttps,
    account: String, key: String): FreeArtOutcome {
    val url = when (val found = boxArt(https, account, key, title.orEmpty(), platform)) {
        is RaResult.Ok -> found.value ?: return FreeArtOutcome.NotFound
        RaResult.WrongKey -> return FreeArtOutcome.CredentialsRejected
        RaResult.Unavailable -> return FreeArtOutcome.Unavailable
    }
    if (!pictureAllowed(url)) return FreeArtOutcome.NotFound
    val target = HttpsTarget.parse(url) ?: return FreeArtOutcome.NotFound
    val body = ByteArrayOutputStream()
    val result = https.download(HttpsRequest(target, BodyRole.Media, KeyedArtWire.agent), KeyedArtWire.MAX_PICTURE) { bytes, count ->
        body.write(bytes, 0, count)
    }
    if (result is HttpsResult.Paused || result is HttpsResult.Throttled)
        return FreeArtOutcome.Blocked(FreeArtStop.RateLimited)
    if (result !is HttpsResult.Answered || result.status != 200) return FreeArtOutcome.Unavailable
    val bytes = body.toByteArray()
    if (!KeyedArtWire.picture(bytes)) return FreeArtOutcome.NotFound
    val kept = ScrapedMedia(context).saveAcknowledged(gameId, ScrapedGame(null, null, null, null, null, emptyMap()),
        mapOf(MediaKind.BOX to bytes), details = false, source = source)
    return FreeArtOutcome.Saved(kept.files, kept.failures)
}

/** What every keyed source shares: its user agent, size bounds, picture check and name cleaning. */
internal object KeyedArtWire {
    const val MAX_ANSWER = 512 * 1024L
    const val MAX_PICTURE = 8 * 1024 * 1024L
    val agent: String get() = "GoldenageRetro/${com.goldenageretro.launcher.BuildConfig.VERSION_NAME}"

    /** A PNG, JPEG or WebP picture by its first bytes; anything else is never kept. */
    fun picture(bytes: ByteArray): Boolean {
        fun starts(vararg b: Int) = bytes.size > b.size && b.indices.all { bytes[it] == b[it].toByte() }
        return starts(0x89, 0x50, 0x4E, 0x47) || starts(0xFF, 0xD8, 0xFF) ||
            (starts(0x52, 0x49, 0x46, 0x46) && bytes.size > 12 && String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP")
    }

    /** The game's name without its file's tags, as free art cleans it. */
    fun name(title: String): String = FreeBoxArt.libraryName(title, fileLabel = true)

    fun encode(text: String): String = java.net.URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    /** Only https on port 443 to a host [hosts] matches whole. */
    fun allowed(url: String, hosts: Regex): Boolean {
        val target = HttpsTarget.parse(url) ?: return false
        return url.startsWith("https://") && target.port == 443 && hosts.matches(target.host)
    }
}
