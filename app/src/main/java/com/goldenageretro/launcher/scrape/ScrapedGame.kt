/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import com.goldenageretro.launcher.art.GameEdits
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.persistence.ScreenScraperGenreMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * What ScreenScraper knows about one game (`jeuInfos`): its name, details and, per kind of media, the URL of the best
 * region's file. Regions and languages prefer the user's likeliest (US, world, Europe, ScreenScraper's own, Japan).
 * [genres] is what the answer said about its genres (baseline 122): an observation only, never stored or applied here.
 */
internal data class ScrapedGame(val id: String?, val title: String?, val description: String?, val year: String?,
    val publisher: String?, val media: Map<MediaKind, ScrapedFile>,
    val genres: ScreenScraperGenreMap.Observation = ScreenScraperGenreMap.Observation.Absent) {

    companion object {
        private val REGIONS = listOf("us", "wor", "eu", "ss", "jp")
        private val LANGUAGES = listOf("en", "fr")
        /** ScreenScraper's media types for each kind Goldenage shows, best first. */
        private val TYPES = linkedMapOf(
            MediaKind.BOX to listOf("box-2D"),
            MediaKind.BOX3D to listOf("box-3D"),
            MediaKind.PHYSICAL to listOf("support-2D"),
            MediaKind.SCREENSHOT to listOf("ss"),
            MediaKind.FANART to listOf("fanart"),
            MediaKind.LOGO to listOf("wheel-hd", "wheel"),
            // The normalized video first: the same clip, smaller (Mario Golf N64: 1.9 MB against 5 MB).
            MediaKind.VIDEO to listOf("video-normalized", "video"),
            MediaKind.MANUAL to listOf("manuel"),
        )

        fun read(game: JSONObject): ScrapedGame {
            val medias = game.optJSONArray("medias").objects()
            val media = TYPES.mapNotNull { (kind, types) ->
                types.firstNotNullOfOrNull { type -> best(medias.filter { it.optString("type") == type }, "region") }
                    ?.takeIf { it.optString("url").isNotBlank() }
                    ?.let { kind to ScrapedFile(it.optString("url"), it.optString("size").toLongOrNull(), it.optString("format").ifBlank { null }) }
            }.toMap()
            return ScrapedGame(
                id = game.optString("id").takeIf { it.isNotBlank() },
                // Cleaned and bounded as a person's own edits are (baseline 1096): the answer's text has no limit of its own.
                title = best(game.optJSONArray("noms").objects(), "region")?.optString("text")?.let(GameEdits::cleanTitle),
                description = byLanguage(game.optJSONArray("synopsis").objects())?.optString("text")?.let(GameEdits::cleanDescription),
                year = cleanYear(best(game.optJSONArray("dates").objects(), "region")?.optString("text")),
                publisher = game.optJSONObject("editeur")?.optString("text")?.let(GameEdits::cleanTitle),
                media = media,
                genres = ScreenScraperGenres.read(game),
            )
        }

        /**
         * Shared strict 4-digit release-year validator used during ScreenScraper parsing, affirmative evidence checks,
         * and `details.json` merge (F16 / INV-FA-16) so malformed strings like `"unknown"`/`"unkn"` never overwrite valid years.
         */
        internal fun cleanYear(raw: String?): String? {
            val trimmed = raw?.trim() ?: return null
            if (trimmed.length < 4) return null
            val prefix = trimmed.substring(0, 4)
            if (prefix.any { it !in '0'..'9' }) return null
            val numeric = prefix.toIntOrNull() ?: return null
            return if (numeric in 1950..2100) prefix else null
        }

        private fun best(items: List<JSONObject>, key: String): JSONObject? =
            REGIONS.firstNotNullOfOrNull { region -> items.firstOrNull { it.optString(key) == region } } ?: items.firstOrNull()

        private fun byLanguage(items: List<JSONObject>): JSONObject? =
            LANGUAGES.firstNotNullOfOrNull { language -> items.firstOrNull { it.optString("langue") == language } } ?: items.firstOrNull()

        private fun JSONArray?.objects(): List<JSONObject> =
            if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
    }
}

/** One file ScreenScraper offers: where to fetch it, its size in bytes when given, and its format ("png", "mp4", "pdf"). */
internal data class ScrapedFile(val url: String, val size: Long?, val format: String?) {
    // Media URLs can carry both ScreenScraper credential pairs.
    override fun toString(): String = "ScrapedFile"
}

/**
 * Goldenage's platforms to ScreenScraper's system numbers, checked against ScreenScraper's own `systemesListe` on
 * 2026-09-28 (a private copy is kept under local-only/reference). A platform ScreenScraper has no system for is absent,
 * and a game on it simply cannot be scraped.
 */
internal object ScreenScraperSystems {
    private val IDS = mapOf(
        "nes" to 3, "famicom-disk" to 106, "super-nintendo" to 4, "satellaview" to 107, "sufami-turbo" to 108,
        "nintendo-64" to 14, "nintendo-64dd" to 122, "gamecube" to 13, "wii" to 16, "wii-u" to 18, "switch" to 225,
        "gameboy" to 9, "gameboy-color" to 10, "gameboy-advance" to 12, "nintendo-ds" to 15, "nintendo-3ds" to 17,
        "virtual-boy" to 11, "pokemon-mini" to 211, "game-and-watch" to 52,
        "sg-1000" to 109, "master-system" to 2, "game-gear" to 21, "mega-drive" to 1, "sega-pico" to 250, "sega-cd" to 20,
        "sega-32x" to 19, "saturn" to 22, "dreamcast" to 23, "naomi" to 56, "atomiswave" to 53, "sega-model-2" to 54,
        "sega-model-3" to 55, "sega-st-v" to 69,
        "playstation" to 57, "playstation-2" to 58, "playstation-3" to 59, "psp" to 61, "ps-vita" to 62,
        "xbox" to 32, "xbox-360" to 33,
        "msx" to 113, "pc-engine" to 31, "supergrafx" to 105, "pc-engine-cd" to 114, "pc-fx" to 72, "pc-88" to 221, "pc-98" to 208,
        "neo-geo-cd" to 70, "neo-geo-pocket" to 25, "neo-geo-pocket-color" to 82,
        "wonderswan" to 45, "wonderswan-color" to 46, "pocket-challenge-v2" to 237,
        "atari-2600" to 26, "atari-5200" to 40, "atari-7800" to 41, "atari-8bit" to 43, "atari-st" to 42, "atari-lynx" to 28,
        "atari-jaguar" to 27, "atari-jaguar-cd" to 171,
        "3do" to 29, "cd-i" to 133, "colecovision" to 48, "coleco-adam" to 89, "intellivision" to 115, "odyssey-2" to 104,
        "vectrex" to 102, "channel-f" to 80, "astrocade" to 44, "arcadia-2001" to 94, "creativision" to 241, "v-smile" to 120,
        "super-cassette-vision" to 67, "casio-pv-1000" to 74, "super-acan" to 100, "gamate" to 266, "game-master" to 103,
        "mega-duck" to 90, "supervision" to 207, "game-com" to 121,
        "arcade" to 75, "dos" to 135, "windows" to 138,
        "amiga" to 64, "amiga-cd32" to 130, "cdtv" to 129, "c64" to 66, "vic-20" to 73, "commodore-plus4" to 99,
        "commodore-pet" to 240, "zx-spectrum" to 76, "zx81" to 77, "amstrad-cpc" to 65, "apple-ii" to 86, "apple-iigs" to 217,
        "macintosh" to 146, "bbc-micro" to 37, "acorn-electron" to 85, "acorn-archimedes" to 84, "tandy-coco" to 144,
        "dragon" to 91, "fm-7" to 97, "fm-towns" to 253, "sharp-x1" to 220, "sharp-x68000" to 79, "thomson" to 141,
        "oric" to 131, "sam-coupe" to 213, "spectravideo" to 218, "ti-99" to 205, "palm-os" to 219, "j2me" to 302,
        "pico-8" to 234, "tic-80" to 222, "wasm-4" to 262, "lowres-nx" to 244, "uzebox" to 216, "vircon32" to 272,
        "arduboy" to 263, "scummvm" to 123, "openbor" to 214, "easyrpg" to 231, "lutro" to 206, "z-machine" to 215,
    )

    fun of(platformId: String?): Int? = platformId?.let { IDS[it] }
}
