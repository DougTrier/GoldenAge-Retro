/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import android.content.Context
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.SoundPool
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Deterministic asset keys for all 50 brass combination-lock Time Machine sprites. */
internal object TimeMachineAssetKeys {
    const val CANOPY = "time-machine/cockpit/canopy.webp"
    const val MAIN_CONSOLE = "time-machine/panels/main_console.webp"
    const val WHEEL_BLANK_WIDE = "time-machine/date-drums/wheel_blank_wide.webp"
    const val WHEEL_BLANK_NARROW = "time-machine/date-drums/wheel_blank_narrow.webp"
    const val BEZEL_NARROW = "time-machine/date-drums/bezel_narrow.webp"
    const val BEZEL_WIDE = "time-machine/date-drums/bezel_wide.webp"
    fun wheelDigit(digit: Int): String = "time-machine/date-drums/wheel_${digit.coerceIn(0, 9)}.webp"

    const val GAUGE_POWER = "time-machine/gauges/faces/power_face.webp"
    const val GAUGE_STABILITY = "time-machine/gauges/faces/stability_face.webp"
    const val NEEDLE_STEEL = "time-machine/gauges/needles/needle_steel.webp"
    const val NEEDLE_BRASS = "time-machine/gauges/needles/needle_brass.webp"

    const val DIAL_BEZEL = "time-machine/controls/rotary-dials/bezel.webp"
    const val DIAL_KNOB = "time-machine/controls/rotary-dials/knob.webp"

    const val WARP_OFF = "time-machine/controls/warp-button/off.webp"
    const val WARP_LIT = "time-machine/controls/warp-button/lit.webp"
    const val WARP_GLOW = "time-machine/controls/warp-button/glow.webp"
    const val WARP_PRESSED = "time-machine/controls/warp-button/pressed.webp"

    const val LEVER_UP = "time-machine/controls/return-lever/up.webp"
    const val LEVER_MID = "time-machine/controls/return-lever/mid.webp"
    const val LEVER_DOWN = "time-machine/controls/return-lever/down.webp"

    const val POWER_OFF = "time-machine/controls/switches/power_off.webp"
    const val POWER_ON = "time-machine/controls/switches/power_on.webp"

    fun tube(level: Int): String = "time-machine/lighting/vacuum-tubes/tube_${level.coerceIn(0, 3)}.webp"
    const val BULB_OFF = "time-machine/lighting/bulbs/off.webp"
    const val BULB_WARM = "time-machine/lighting/bulbs/warm.webp"
    const val BULB_AMBER = "time-machine/lighting/bulbs/amber.webp"
    const val BULB_RED_DIM = "time-machine/lighting/bulbs/red_dim.webp"
    const val BULB_RED_BRIGHT = "time-machine/lighting/bulbs/red_bright.webp"

    const val LAMP_OFF = "time-machine/lighting/warning-lamps/off.webp"
    const val LAMP_AMBER = "time-machine/lighting/warning-lamps/amber.webp"
    const val LAMP_RED = "time-machine/lighting/warning-lamps/red.webp"

    const val GEAR_LARGE = "time-machine/mechanisms/gear_large.webp"
    const val GEAR_MEDIUM = "time-machine/mechanisms/gear_medium.webp"
    const val GEAR_SMALL = "time-machine/mechanisms/gear_small.webp"

    const val PLATE_LONG = "time-machine/panels/plate_long.webp"
    const val PLATE_MEDIUM = "time-machine/panels/plate_medium.webp"
    const val PLATE_ARCHED = "time-machine/panels/plate_arched.webp"
    const val PLATE_SLATE = "time-machine/panels/plate_slate.webp"

    // Newspaper Year in Review broadsheet assets (43 RGBA WebP sprites)
    const val NP_PAPER_BROADSHEET = "time-machine/newspaper/papers/paper_broadsheet.webp"
    const val NP_PAPER_PARCHMENT = "time-machine/newspaper/papers/paper_parchment.webp"
    const val NP_PANEL_ARTICLE = "time-machine/newspaper/papers/panel_article_wide.webp"
    const val NP_PANEL_CARD = "time-machine/newspaper/papers/panel_aged_card.webp"
    const val NP_CLIPPING_TORN = "time-machine/newspaper/papers/clipping_torn.webp"
    const val NP_PLAQUE_ORNATE = "time-machine/newspaper/papers/plaque_ornate.webp"

    const val NP_MASTHEAD_LARGE = "time-machine/newspaper/headers/masthead_large.webp"
    const val NP_MASTHEAD_COMPACT = "time-machine/newspaper/headers/masthead_compact.webp"
    const val NP_BANNER_SPECIAL = "time-machine/newspaper/headers/banner_special_edition.webp"
    const val NP_BANNER_GAZETTE = "time-machine/newspaper/headers/banner_vintage_gazette.webp"
    const val NP_PLATE_YIR = "time-machine/newspaper/headers/plate_year_in_review.webp"
    const val NP_BADGE_PIT = "time-machine/newspaper/headers/badge_point_in_time.webp"
    const val NP_BADGE_YIR = "time-machine/newspaper/headers/badge_year_in_review.webp"

    fun npDigit(digit: Int): String = "time-machine/newspaper/digits/digit_${digit.coerceIn(0, 9)}.webp"

    const val NP_ILLUS_ARCADE = "time-machine/newspaper/illustrations/illus_arcade.webp"
    const val NP_ILLUS_CONSOLE = "time-machine/newspaper/illustrations/illus_console.webp"
    const val NP_ILLUS_CRT_TV = "time-machine/newspaper/illustrations/illus_crt_tv.webp"
    const val NP_ILLUS_JOYSTICK = "time-machine/newspaper/illustrations/illus_joystick.webp"
    const val NP_ILLUS_CASSETTE = "time-machine/newspaper/illustrations/illus_cassette.webp"
    const val NP_ILLUS_VINYL = "time-machine/newspaper/illustrations/illus_vinyl.webp"
    const val NP_ILLUS_MOVIE = "time-machine/newspaper/illustrations/illus_movie_reel.webp"
    const val NP_ILLUS_SODA = "time-machine/newspaper/illustrations/illus_soda.webp"
    const val NP_ILLUS_PIZZA = "time-machine/newspaper/illustrations/illus_pizza.webp"
    const val NP_ILLUS_COMIC = "time-machine/newspaper/illustrations/illus_comic.webp"
    const val NP_ILLUS_GAS = "time-machine/newspaper/illustrations/illus_gas_pump.webp"
    const val NP_ILLUS_BOOMBOX = "time-machine/newspaper/illustrations/illus_boombox.webp"

    const val NP_RULE_SHORT = "time-machine/newspaper/decor/rule_short.webp"
    const val NP_RULE_LONG = "time-machine/newspaper/decor/rule_long.webp"
    const val NP_RULE_VERT = "time-machine/newspaper/decor/rule_vertical.webp"
    const val NP_TAG_STARBURST = "time-machine/newspaper/decor/tag_starburst.webp"
    const val NP_TAG_MANILA = "time-machine/newspaper/decor/tag_manila.webp"
    const val NP_TAG_PLAQUE = "time-machine/newspaper/decor/tag_plaque.webp"
    const val NP_SEAL_ARCHIVE = "time-machine/newspaper/decor/seal_archive.webp"
    const val NP_SEAL_HIGHLIGHTS = "time-machine/newspaper/decor/seal_highlights.webp"
    const val POCKET_WATCH = "time-machine/pocket_watch.webp"

    // Vintage letterpress game-card & inner-page broadsheet sprite atlas
    const val NP_CARD_CORNER_TL = "time-machine/newspaper/cards/card_corner_tl.webp"
    const val NP_CARD_CORNER_TR = "time-machine/newspaper/cards/card_corner_tr.webp"
    const val NP_CARD_CORNER_BL = "time-machine/newspaper/cards/card_corner_bl.webp"
    const val NP_CARD_CORNER_BR = "time-machine/newspaper/cards/card_corner_br.webp"
    const val NP_CARD_EDGE_V = "time-machine/newspaper/cards/card_edge_v.webp"
    const val NP_CARD_EDGE_H = "time-machine/newspaper/cards/card_edge_h.webp"
    const val NP_CARD_BADGE_ARCHIVE = "time-machine/newspaper/cards/badge_archive.webp"
    const val NP_CARD_RIBBON_CURVED = "time-machine/newspaper/cards/ribbon_curved.webp"
    const val NP_CARD_RIBBON_DARK = "time-machine/newspaper/cards/ribbon_dark.webp"
    const val NP_CARD_PILL_DARK = "time-machine/newspaper/cards/pill_dark_sepia.webp"
    const val NP_CARD_BTN_PLAY_DARK = "time-machine/newspaper/cards/btn_play_dark.webp"
    const val NP_CARD_BTN_PLAY_LIGHT = "time-machine/newspaper/cards/btn_play_light.webp"
    const val NP_CARD_BTN_FAV_OFF = "time-machine/newspaper/cards/btn_fav_off.webp"
    const val NP_CARD_BTN_FAV_ON = "time-machine/newspaper/cards/btn_fav_on.webp"
    const val NP_CARD_BTN_FAV_DARK = "time-machine/newspaper/cards/btn_fav_dark.webp"
    const val NP_CARD_ICON_GAMEPAD = "time-machine/newspaper/cards/icon_gamepad.webp"
    const val NP_CARD_ICON_P1 = "time-machine/newspaper/cards/icon_players_1.webp"
    const val NP_CARD_ICON_P2 = "time-machine/newspaper/cards/icon_players_2.webp"
    const val NP_CARD_ARROW_LEFT = "time-machine/newspaper/cards/icon_arrow_left.webp"
    const val NP_CARD_ARROW_RIGHT = "time-machine/newspaper/cards/icon_arrow_right.webp"
    const val NP_CARD_JOYSTICK = "time-machine/newspaper/cards/icon_joystick.webp"
    const val NP_CARD_LAUREL_LEFT = "time-machine/newspaper/cards/laurel_left.webp"
    const val NP_CARD_LAUREL_RIGHT = "time-machine/newspaper/cards/laurel_right.webp"
    const val NP_CARD_FLEUR = "time-machine/newspaper/cards/ornament_fleur.webp"
    const val NP_CARD_FLOURISH = "time-machine/newspaper/cards/ornament_flourish.webp"
    const val NP_CARD_RULE_FLEUR = "time-machine/newspaper/cards/rule_fleur.webp"
    const val NP_CARD_PAPER_AGED = "time-machine/newspaper/cards/paper_aged_sheet.webp"
}

/** Byte-bounded 12 MiB async LRU cache for Time Machine WebP sprites. */
internal object TimeMachineSprites {
    private const val MAX_BYTES = 12 * 1024 * 1024

    private val cache = object : LruCache<String, ImageBitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            (value.width * value.height * 4).coerceAtLeast(1)
    }

    fun getCached(path: String): ImageBitmap? = cache.get(path)

    suspend fun load(context: Context, path: String): ImageBitmap? {
        cache.get(path)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open(path).use { stream ->
                    BitmapFactory.decodeStream(stream)?.asImageBitmap()
                }
            }.getOrNull()?.also { cache.put(path, it) }
        }
    }

    fun evictAll() {
        cache.evictAll()
    }
}

@Composable
internal fun rememberTimeMachineSprite(path: String): ImageBitmap? {
    val context = LocalContext.current.applicationContext
    var bitmap by remember(path) { mutableStateOf(TimeMachineSprites.getCached(path)) }
    LaunchedEffect(path) {
        if (bitmap == null) {
            bitmap = TimeMachineSprites.load(context, path)
        }
    }
    return bitmap
}

/** Mechanical & cinematic sound cues for Discover: The Time Machine. */
internal enum class TimeMachineSound(
    val assetPath: String,
    val isWarpCue: Boolean = false,
    val isPaperCue: Boolean = false,
) {
    TOGGLE_SWITCH("time-machine/audio/toggle_switch.ogg"),
    RELAY_CLICK("time-machine/audio/relay_click.ogg"),
    DIAL_RATCHET("time-machine/audio/dial_ratchet.ogg"),
    DRUM_CLICK("time-machine/audio/drum_click.ogg"),
    WARP_BUTTON("time-machine/audio/warp_button.ogg"),
    DRIVE_CHARGE("time-machine/audio/drive_charge.ogg", isWarpCue = true),
    VORTEX_RUSH("time-machine/audio/vortex_rush.ogg", isWarpCue = true),
    ARRIVAL_SETTLE("time-machine/audio/arrival_settle.ogg", isWarpCue = true),
    RETURN_LEVER("time-machine/audio/return_lever.ogg"),
    ANOMALY_ALARM("time-machine/audio/anomaly_alarm.ogg", isWarpCue = true),
    ABORT_SHUTDOWN("time-machine/audio/abort_shutdown.ogg"),
    CARTRIDGE_BLOW("time-machine/audio/cartridge_blow.ogg", isWarpCue = true),
    PAGE_TURN("time-machine/audio/page_turn.ogg", isPaperCue = true),
    PAPER_UNFOLD("time-machine/audio/paper_unfold.ogg", isPaperCue = true),
}

/** Lazy, off-main-thread SoundPool engine with OnLoadCompleteListener readiness gate. */
internal class TimeMachineAudio(context: Context) : AutoCloseable {
    private val appContext = context.applicationContext
    private val soundIds = ConcurrentHashMap<TimeMachineSound, Int>()
    private val readyIds = ConcurrentHashMap.newKeySet<Int>()
    private val activeStreams = ConcurrentHashMap.newKeySet<Int>()
    private val initLock = Any()
    @Volatile private var pool: SoundPool? = null
    @Volatile private var loadingStarted = false
    @Volatile private var released = false

    private fun ensureLoadedAsync() {
        if (released || loadingStarted) return
        synchronized(initLock) {
            if (released || loadingStarted) return
            loadingStarted = true
            val created = SoundPool.Builder()
                .setMaxStreams(6)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .build()
                .apply {
                    setOnLoadCompleteListener { _, sampleId, status ->
                        if (status == 0) readyIds.add(sampleId)
                    }
                }
            pool = created
            Thread(
                {
                    for (cue in TimeMachineSound.entries) {
                        if (released) break
                        runCatching {
                            appContext.assets.openFd(cue.assetPath).use { afd ->
                                if (!released) {
                                    val id = created.load(afd, 1)
                                    if (id > 0) soundIds[cue] = id
                                }
                            }
                        }
                    }
                },
                "goldenage-tm-audio-load",
            ).apply { isDaemon = true; start() }
        }
    }

    fun play(cue: TimeMachineSound, cfg: TimeMachineConfig) {
        if (released) return
        if (cue.isWarpCue && !cfg.warpAudio) return
        if (cue.isPaperCue && !cfg.newspaperPaperSounds) return
        if (!cue.isWarpCue && !cue.isPaperCue && !cfg.mechanicalSounds) return
        val vol = com.goldenageretro.launcher.hop.HopHandoff.warpVolume(cfg.soundVolume.coerceIn(0f, 1f))
        if (vol <= 0.01f) return
        ensureLoadedAsync()
        val p = pool ?: return
        val id = soundIds[cue] ?: return
        if (id !in readyIds) return
        val stream = runCatching { p.play(id, vol, vol, 1, 0, 1.0f) }.getOrDefault(0)
        if (stream > 0 && cue.isWarpCue) activeStreams.add(stream)
    }

    fun stopWarpStreams() {
        if (released) return
        val p = pool ?: return
        val copy = activeStreams.toList()
        activeStreams.clear()
        for (s in copy) runCatching { p.stop(s) }
    }

    override fun close() {
        synchronized(initLock) {
            if (released) return
            released = true
            activeStreams.clear()
            readyIds.clear()
            soundIds.clear()
            pool?.let { runCatching { it.release() } }
            pool = null
        }
    }
}

@Composable
internal fun rememberTimeMachineAudio(): TimeMachineAudio {
    val context = LocalContext.current.applicationContext
    val audio = remember(context) { TimeMachineAudio(context) }
    DisposableEffect(audio) { onDispose { audio.close() } }
    return audio
}
