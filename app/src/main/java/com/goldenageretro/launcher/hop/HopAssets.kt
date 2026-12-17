/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** A rectangle on the deck or on a sprite, in deck units. */
internal class DeckRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centre: DeckPoint get() = DeckPoint((left + right) / 2, (top + bottom) / 2)
    fun contains(point: DeckPoint): Boolean = point.x in left..right && point.y in top..bottom
}

/** A round control: where it is and how big. */
internal class DeckDisc(val centre: DeckPoint, val radius: Float)

/** The asset pack's measurements, read from `the-hop/manifest.json`: where everything on the artwork is. */
internal class HopManifest(
    val pixelsPerUnit: Float,
    val deckWidth: Float,
    val deckHeight: Float,
    val spindle: DeckPoint,
    val platterRadius: Float,
    val powerLamp: DeckRect,
    val buttons: Map<String, DeckDisc>,
    val arm: TonearmGeometry,
    val armSpritePivot: DeckPoint,
    val lp: RecordShape,
    val single: RecordShape,
    val labelColours: List<Long>,
    val vuFaces: List<DeckRect>,
    val vuPivots: List<DeckPoint>,
    val vuNeedleLength: Float,
    val vuSweepDegrees: Float,
    val speedKnob: DeckDisc,
    val speedMarks: List<DeckPoint>,
    val liftSlot: DeckRect,
) {
    companion object {
        fun parse(text: String): HopManifest {
            val root = JSONObject(text)
            val deck = root.getJSONObject("deck")
            val arm = root.getJSONObject("tonearm")
            val records = root.getJSONObject("records")
            val vu = root.getJSONObject("vu")
            val panels = root.getJSONObject("panels")
            val spindle = point(deck.getJSONArray("spindle"))
            val controls = deck.getJSONObject("controls")
            val armPivot = point(arm.getJSONArray("pivot"))
            val colours = records.getJSONArray("labelColours")
            return HopManifest(
                pixelsPerUnit = root.getDouble("pixelsPerUnit").toFloat(),
                deckWidth = deck.getDouble("width").toFloat(),
                deckHeight = deck.getDouble("height").toFloat(),
                spindle = spindle,
                platterRadius = deck.getDouble("platterRadius").toFloat(),
                powerLamp = rect(deck.getJSONArray("powerLamp")),
                buttons = controls.keys().asSequence().associateWith { disc(controls.getJSONArray(it)) },
                arm = TonearmGeometry(point(deck.getJSONArray("tonearmPivot")), spindle, armPivot,
                    point(arm.getJSONArray("stylus")), arm.getDouble("restRadius").toFloat()),
                armSpritePivot = armPivot,
                lp = shape(records.getJSONObject("lp")),
                single = shape(records.getJSONObject("single")),
                labelColours = (0 until colours.length()).map { colours.getString(it).removePrefix("#").toLong(16) },
                vuFaces = listOf("left", "right").map { rect(vu.getJSONObject("faces").getJSONArray(it)) },
                vuPivots = listOf("left", "right").map { point(vu.getJSONObject("needlePivots").getJSONArray(it)) },
                vuNeedleLength = vu.getDouble("needleLength").toFloat(),
                vuSweepDegrees = vu.getDouble("sweepDegrees").toFloat(),
                speedKnob = disc(panels.getJSONObject("speed").getJSONArray("knob")),
                speedMarks = listOf("mark33", "mark45").map { point(panels.getJSONObject("speed").getJSONArray(it)) },
                liftSlot = rect(panels.getJSONObject("lift").getJSONArray("slot")),
            )
        }

        private fun number(array: JSONArray, index: Int): Float = array.getDouble(index).toFloat()
        private fun point(array: JSONArray) = DeckPoint(number(array, 0), number(array, 1))
        private fun disc(array: JSONArray) = DeckDisc(point(array), number(array, 2))
        private fun rect(array: JSONArray) = DeckRect(number(array, 0), number(array, 1), number(array, 2), number(array, 3))
        private fun shape(json: JSONObject) = RecordShape(
            sprite = json.getString("sprite"),
            radius = json.getDouble("radius").toFloat(),
            labelRadius = json.getDouble("labelRadius").toFloat(),
            leadIn = json.getDouble("leadIn").toFloat(),
            leadOut = json.getDouble("leadOut").toFloat(),
            holeRadius = json.getDouble("holeRadius").toFloat(),
        )
    }
}

/** Every picture the turntable draws, decoded once. */
internal class HopArt(val manifest: HopManifest, private val sprites: Map<String, ImageBitmap>) {
    fun sprite(name: String): ImageBitmap? = sprites[name]
}

/** Loads and keeps the asset pack. The cache is dropped when the app is hidden and memory is wanted. */
internal object HopSprites {
    private const val FOLDER = "the-hop"
    private const val MAX_BYTES = 64 * 1024 * 1024
    val NAMES: List<String> = listOf(
        "deck.webp", "tonearm.webp", "record-lp.webp", "record-single.webp", "adapter-45.webp", "vu-housing.webp",
        "vinyl-gloss-blank.webp", "vinyl-rings-2.webp", "vinyl-rings-3.webp", "vinyl-rings-4.webp", "vinyl-rings-5.webp",
        "panel-speed.webp", "panel-lift.webp", "panel-anti-skate.webp", "lens-start.webp", "lens-stop.webp",
        "lens-cue.webp", "lamp-amber.webp", "lamp-off.webp", "lamp-red.webp", "sleeve-kraft.webp", "sleeve-black.webp",
        "crate.webp", "sleeve-goldenage-1.webp", "sleeve-goldenage-2.webp", "sleeve-goldenage-3.webp",
        "low-angle/chassis.webp", "low-angle/dustcover.webp", "low-angle/platter.webp", "low-angle/lp.webp",
        "low-angle/needle.png",
        "low-angle/single.webp", "low-angle/spindle.webp", "low-angle/adapter45.webp", "low-angle/arm.webp",
        "low-angle/gimbal.webp", "low-angle/cue-lever.webp", "low-angle/reflection.webp", "low-angle/label-blank.webp",
        "low-angle/power-off.webp", "low-angle/power-on.webp", "low-angle/btn-sub.webp",
        "low-angle/btn-speed-33.webp", "low-angle/btn-speed-45.webp", "low-angle/nameplate.webp",
        "cd-player/cd-player-closed.webp", "cd-player/cd-player-ajar.webp", "cd-player/cd-player-mid.webp",
        "cd-player/cd-player-open.webp", "cd-player/cd-body-empty.webp", "cd-player/cd-lid-top.webp",
        "cd-player/cd-lid-inner.webp", "cd-player/cd-lcd-blank.webp", "cd-player/cd-hinge.webp",
        "cd-player/cd-spindle.webp", "cd-player/cd-pickup.webp", "cd-player/cd-disc-rainbow.webp",
        "cd-player/cd-disc-label.webp", "cd-player/cd-disc-rainbow-persp.webp", "cd-player/cd-disc-label-persp.webp",
        "cd-player/cd-jewel-closed.webp", "cd-player/cd-jewel-open.webp", "cd-player/cd-btn-play.webp",
        "cd-player/cd-btn-pause.webp", "cd-player/cd-btn-stop.webp", "cd-player/cd-btn-prev.webp",
        "cd-player/cd-btn-next.webp", "cd-player/cd-btn-eject.webp", "cd-player/cd-hold-slider.webp",
        "cd-player/cd-led-off.webp", "cd-player/cd-led-on.webp", "cd-player/cd-headphone-jack.webp",
        "tape-player/tape-player-closed.webp", "tape-player/tape-player-ajar.webp", "tape-player/tape-player-mid.webp",
        "tape-player/tape-player-open.webp", "tape-player/tape-body-empty.webp", "tape-player/tape-door-outer.webp",
        "tape-player/tape-door-inner.webp", "tape-player/tape-spindle-l.webp", "tape-player/tape-spindle-r.webp",
        "tape-player/tape-head.webp", "tape-player/tape-capstan-roller.webp", "tape-player/tape-led-off.webp",
        "tape-player/tape-led-on.webp", "tape-player/tape-counter-blank.webp", "tape-player/cassette-cream.webp",
        "tape-player/cassette-clear.webp", "tape-player/cassette-charcoal.webp", "tape-player/cassette-hub.webp",
        "tape-player/cassette-pack-small.webp", "tape-player/cassette-pack-med.webp", "tape-player/cassette-pack-large.webp",
        "tape-player/cassette-case-closed.webp", "tape-player/cassette-case-open.webp", "tape-player/cassette-jcard.webp",
        "tape-player/tape-volume-wheel.webp", "tape-player/tape-headphone-jack.webp",
    )

    private val cache = object : LruCache<String, ImageBitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = (value.width * value.height * 4).coerceAtLeast(1)
    }

    /** The whole pack, or null when the manifest or the deck itself cannot be read: the screen then says so. */
    suspend fun load(context: Context): HopArt? = withContext(Dispatchers.IO) {
        val manifest = runCatching {
            context.assets.open("$FOLDER/manifest.json").bufferedReader().use { HopManifest.parse(it.readText()) }
        }.getOrNull() ?: return@withContext null
        HopVinylSurface.pressed // Pre-warm the shared static lacquer on the IO dispatcher.
        val sprites = NAMES.mapNotNull { name -> sprite(context, name)?.let { name to it } }.toMap()
        if ("deck.webp" !in sprites || "tonearm.webp" !in sprites) null else HopArt(manifest, sprites)
    }

    private fun sprite(context: Context, name: String): ImageBitmap? {
        cache.get(name)?.let { return it }
        return runCatching {
            context.assets.open("$FOLDER/$name").use { BitmapFactory.decodeStream(it)?.asImageBitmap() }
        }.getOrNull()?.also { cache.put(name, it) }
    }

    /** Selects the exact studio-gloss LP vinyl sprite matching this side's track count (N tracks -> N-1 separator rings). */
    fun lpSpriteForTrackCount(sideTrackCount: Int): String = when {
        sideTrackCount <= 2 -> "record-lp.webp"
        sideTrackCount == 3 -> "vinyl-rings-2.webp"
        sideTrackCount == 4 -> "vinyl-rings-3.webp"
        sideTrackCount == 5 -> "vinyl-rings-4.webp"
        else -> "vinyl-rings-5.webp"
    }

    fun evictAll() {
        cache.evictAll()
    }
}
