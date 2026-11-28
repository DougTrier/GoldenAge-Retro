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
import android.provider.DocumentsContract
import androidx.core.net.toUri
import com.goldenageretro.launcher.launch.StoreIds
import com.goldenageretro.launcher.scrape.ArtSource
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.launcher.scrape.ScreenScraperJson
import com.goldenageretro.launcher.keys.SteamClient
import com.goldenageretro.launcher.keys.UserKeyLogin
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.security.CredentialResult
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLEncoder

/**
 * Steam's own pictures for a Windows game that carries its Steam ID (baseline 1145). With the person's own Steam Web
 * API key (Settings, Steam), Steam's store service names each picture the game has, hashed names included, which newer
 * games use and an address built from the ID alone misses. Without a key, no API is asked: Steam's plain public picture
 * addresses are tried, and one Steam does not have is a 404 and gives nothing. Goldenage holds no key of its own: Steam's
 * terms make a key personal to its holder (Doug, 2026-11-05). Only kinds the game lacks are fetched, nothing already
 * saved is replaced, and pictures come only from Steam's own store image host (INV-834).
 */
/** The game view's line for free art, in Steam's words for a Windows game (INV-835) and the free library's otherwise. */
internal object FreeArtWords {
    fun line(asking: Boolean, outcome: FreeArtOutcome?, steam: Boolean): Int? = when {
        asking -> if (steam) com.goldenageretro.launcher.R.string.steamart1146_asking else com.goldenageretro.launcher.R.string.freeart_asking
        outcome is FreeArtOutcome.Saved -> if (outcome.kept > 0) {
            if (steam) com.goldenageretro.launcher.R.string.steamart1146_saved else com.goldenageretro.launcher.R.string.freeart_saved
        } else if (outcome.failures > 0) com.goldenageretro.launcher.R.string.freeart_save_failed
        else outcome.stoppedBy?.message()
            ?: if (steam) com.goldenageretro.launcher.R.string.steamart1146_not_found
            else com.goldenageretro.launcher.R.string.freeart_not_found
        outcome == FreeArtOutcome.AlreadyHasArt -> com.goldenageretro.launcher.R.string.freeart_already
        outcome == FreeArtOutcome.NoSystem ->
            if (steam) com.goldenageretro.launcher.R.string.steamart1146_no_id else com.goldenageretro.launcher.R.string.freeart_no_system
        outcome == FreeArtOutcome.NotFound ->
            if (steam) com.goldenageretro.launcher.R.string.steamart1146_not_found else com.goldenageretro.launcher.R.string.freeart_not_found
        outcome == FreeArtOutcome.LookupIncomplete -> com.goldenageretro.launcher.R.string.freeart_lookup_incomplete
        outcome == FreeArtOutcome.IdentityConflict -> com.goldenageretro.launcher.R.string.freeart_identity_conflict
        outcome is FreeArtOutcome.Blocked -> outcome.reason.message()
        outcome == FreeArtOutcome.Unavailable ->
            if (steam) com.goldenageretro.launcher.R.string.steamart1146_unavailable else com.goldenageretro.launcher.R.string.freeart_unavailable
        else -> null
    }
}

internal object SteamStoreArt {
    private const val API = "https://api.steampowered.com/IStoreBrowseService/GetItems/v1/"
    const val IMAGES = "https://shared.steamstatic.com/store_item_assets/"
    private const val MAX_ANSWER = 256 * 1024L

    /** A picture name as Steam gives it: a file name, optionally under one 40-character hash folder. */
    private val NAME = Regex("(?:[0-9a-f]{40}/)?[A-Za-z0-9_]{1,64}\\.(?:jpg|png)")
    private val STAMP = Regex("\\?t=[0-9]{1,12}")

    /** For each kind, Steam's picture names best first: the tall library cover, then the wide library background. */
    val KINDS: Map<MediaKind, List<String>> = linkedMapOf(
        MediaKind.BOX to listOf("library_capsule_2x", "library_capsule"),
        MediaKind.FANART to listOf("library_hero_2x", "library_hero"))

    /** The store service's request for [appId]'s pictures, with the person's own [key]. */
    fun request(appId: Long, key: String): String = API + "?key=" + URLEncoder.encode(key.trim(), "UTF-8") + "&input_json=" + URLEncoder.encode(
        "{\"ids\":[{\"appid\":$appId}],\"context\":{\"language\":\"english\",\"country_code\":\"US\"}," +
            "\"data_request\":{\"include_assets\":true}}", "UTF-8")

    /**
     * The address of [name] under Steam's [format] for [appId]; null unless the format is exactly this game's
     * ("steam/apps/<id>/${FILENAME}", with Steam's optional "?t=" stamp) and the name is a plain picture name.
     */
    fun pictureUrl(format: String, name: String, appId: Long): String? {
        val prefix = "steam/apps/$appId/"
        val token = "${'$'}{FILENAME}"
        if (!format.startsWith(prefix + token)) return null
        val stamp = format.removePrefix(prefix + token)
        if (stamp.isNotEmpty() && !STAMP.matches(stamp)) return null
        if (!NAME.matches(name)) return null
        return IMAGES + prefix + name + stamp
    }

    /** Only Steam's own store image host, over HTTPS, under this project's path, is ever fetched from. */
    fun pictureAllowed(url: String): Boolean = url.startsWith(IMAGES + "steam/apps/") &&
        url.removePrefix(IMAGES).let { rest -> ".." !in rest && "//" !in rest && "@" !in rest && "\\" !in rest }

    /** For each kind the game lacks, the address of Steam's best picture of it; kinds Steam does not list are left out. */
    fun choose(format: String, names: Map<String, String>, appId: Long, lacking: Set<MediaKind>): Map<MediaKind, String> =
        KINDS.filterKeys { it in lacking }.mapNotNull { (kind, keys) ->
            keys.firstNotNullOfOrNull { key -> names[key]?.let { pictureUrl(format, it, appId) } }?.let { kind to it }
        }.toMap()

    /** Steam's long-standing plain picture names, best first, for when its store service does not answer (INV-834). */
    private val PLAIN: Map<MediaKind, List<String>> = linkedMapOf(
        MediaKind.BOX to listOf("library_600x900_2x.jpg", "library_600x900.jpg"),
        MediaKind.FANART to listOf("library_hero.jpg"))

    /**
     * The addresses to try, best first, for the kinds the game lacks with no Steam key saved, or when the store
     * service is refused or does not answer. A plain name Steam does not have answers 404 and is passed over.
     */
    fun plainCandidates(appId: Long, lacking: Set<MediaKind>): Map<MediaKind, List<String>> =
        PLAIN.filterKeys { it in lacking }.mapValues { (_, names) ->
            names.mapNotNull { pictureUrl("steam/apps/$appId/${'$'}{FILENAME}", it, appId) }
        }.filterValues { it.isNotEmpty() }

    /** The Steam ID in [gameId]'s own ID file, or null when its file is not a Steam ID file or cannot be read. */
    private suspend fun appId(context: Context, gameId: String): Long? {
        val source = try { GameLaunches.open(context).source(gameId) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { null } as? LaunchSource.Ready ?: return null
        if (!source.documentId.endsWith(".steam", ignoreCase = true)) return null
        val uri = try { DocumentsContract.buildDocumentUriUsingTree(source.treeUri.toUri(), source.documentId) }
            catch (_: IllegalArgumentException) { return null }
        return StoreIds.read(context.contentResolver, uri)?.toLongOrNull()
    }

    /** Asks Steam for the kinds [gameId] lacks and keeps those found; its reads and downloads block the thread. */
    suspend fun fetch(context: Context, gameId: String, https: BoundedHttps,
        onRequest: () -> Unit = {}): FreeArtOutcome {
        val appId = appId(context, gameId) ?: return FreeArtOutcome.NoSystem
        val media = ScrapedMedia(context)
        val have = media.read(gameId)?.kinds?.keys.orEmpty()
        val lacking = KINDS.keys.filter { it !in have }.toSet()
        if (lacking.isEmpty()) return FreeArtOutcome.AlreadyHasArt
        // The store service's own names with the person's key, hashed ones included; with no key, or when it is refused,
        // does not answer or cannot be read, Steam's plain names (INV-834). A plain name Steam lacks is a 404, nothing.
        val assets = storeAssets(context, https, appId, onRequest)
        val listed = assets?.let(::names).orEmpty()
        val wanted = if (assets != null) choose(assets.optString("asset_url_format"), listed, appId, lacking)
            .mapValues { listOf(it.value) } else plainCandidates(appId, lacking)
        val found = LinkedHashMap<MediaKind, ByteArray>()
        var unavailable = lacking.any { kind -> kind !in wanted && KINDS.getValue(kind).any(listed::containsKey) }
        var stopped: FreeArtStop? = null
        pictures@ for ((kind, urls) in wanted) for (url in urls) {
            val picture = url.takeIf(::pictureAllowed)?.let { HttpsTarget.parse(it) }
            if (picture == null) {
                unavailable = true
                continue
            }
            val bytes = ByteArrayOutputStream()
            onRequest()
            val result = https.download(HttpsRequest(picture, BodyRole.Media, KeyedArtWire.agent), KeyedArtWire.MAX_PICTURE) { b, n ->
                bytes.write(b, 0, n)
            }
            stopped = FreeBoxArt.providerStop(result)
            if (stopped != null) break@pictures
            val body = bytes.toByteArray()
            when (pictureFailure((result as? HttpsResult.Answered)?.status, body)) {
                null -> { found[kind] = body; break }
                FreeArtOutcome.NotFound -> Unit
                else -> unavailable = true
            }
        }
        if (found.isEmpty()) return stopped?.let { FreeArtOutcome.Blocked(it) }
            ?: if (unavailable) FreeArtOutcome.Unavailable else FreeArtOutcome.NotFound
        val kept = media.saveAcknowledged(gameId, ScrapedGame(null, null, null, null, null, emptyMap()), found,
            details = false, source = ArtSource.STEAM, onlyMissing = true)
        if (kept.files == 0 && kept.failures == 0 && stopped == null) return FreeArtOutcome.AlreadyHasArt
        return FreeArtOutcome.Saved(kept.files, kept.failures, stopped)
    }

    internal fun pictureFailure(status: Int?, body: ByteArray): FreeArtOutcome? = when {
        status == 404 -> FreeArtOutcome.NotFound
        status == 200 && KeyedArtWire.picture(body) -> null
        else -> FreeArtOutcome.Unavailable
    }

    /**
     * The store service's picture names for [appId], asked with the person's own Steam key inside the vault's use of
     * it (INV-49: the key goes only in the query of this request to api.steampowered.com); null with no valid key saved
     * or any other answer.
     */
    private suspend fun storeAssets(context: Context, https: BoundedHttps, appId: Long,
        onRequest: () -> Unit): JSONObject? {
        val login = UserKeyLogin.steam(context)
        val observed = (login.observe() as? CredentialResult.Success)?.value
            ?.takeIf { it.signedIn } ?: return null
        val used = login.use(observed) { saved ->
            if (!SteamClient.validKey(saved.key)) return@use null
            val target = HttpsTarget.parse(request(appId, saved.key)) ?: return@use null
            val body = ByteArrayOutputStream()
            onRequest()
            val call = HttpsRequest(target, BodyRole.Api, KeyedArtWire.agent)
            val answer = https.download(call, MAX_ANSWER) { bytes, count -> body.write(bytes, 0, count) }
            if (answer !is HttpsResult.Answered || answer.status != 200) return@use null
            try {
                ScreenScraperJson.parseObject(body.toString(Charsets.UTF_8.name())).optJSONObject("response")
                    ?.optJSONArray("store_items")?.optJSONObject(0)
                    ?.takeIf { it.optLong("appid") == appId }?.optJSONObject("assets")
            } catch (_: JSONException) { null }
        }
        return (used as? CredentialResult.Success)?.value
    }

    /** Steam's picture names by key: text values only, nothing nested. */
    private fun names(assets: JSONObject): Map<String, String> =
        KINDS.values.flatten().mapNotNull { key -> assets.optString(key).takeIf { it.isNotEmpty() }?.let { key to it } }.toMap()
}
