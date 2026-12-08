/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** Local device choices stored with the current look, outside portable looks and named snapshots. */
internal data class AppearanceMotion(
    val musicOn: Boolean = false,
    val song: String? = null,
    val enabled: Set<MotionSound.Choice> = emptySet(),
) {
    fun toJson() = JSONObject().put("music-on", musicOn).put("music-file", song).also { json ->
        enabled.forEach { json.put(it.key, true) }
    }

    companion object {
        const val PREFS = "motion-sound"

        fun readLegacy(context: Context): AppearanceMotion {
            val values = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
            return AppearanceMotion(values["music-on"] == true, values["music-file"] as? String,
                MotionSound.Choice.entries.filter { values[it.key] == true }.toSet())
        }

        fun fromRecord(json: JSONObject, legacy: AppearanceMotion?): AppearanceMotion? =
            json.optJSONObject("motionSound")?.let(::fromJson) ?: legacy

        fun fromJson(json: JSONObject) = AppearanceMotion(
            json.optBoolean("music-on"), json.optString("music-file").ifEmpty { null },
            MotionSound.Choice.entries.filter { json.optBoolean(it.key) }.toSet(),
        )
    }
}

/**
 * Appearance's Motion and sound choices beside background music (IMP-32.08, baseline 1084), each off by default and kept
 * at once: the focused cover sways and a disc in Game details turns, never while Android's animations are off; and a
 * soft click sounds as the person moves and chooses (INV-704).
 */
internal object MotionSound {
    enum class Choice(val key: String) { COVER_SPIN("cover-spin"), UI_SOUNDS("ui-sounds"), LAUNCH("launch-animation") }

    private val states = MutableStateFlow<Map<Choice, Boolean>?>(null)

    private fun load(context: Context): Map<Choice, Boolean> = states.value ?: run {
        val prefs = context.applicationContext.getSharedPreferences(AppearanceMotion.PREFS, Context.MODE_PRIVATE)
        val loaded = Choice.entries.associateWith { prefs.getBoolean(it.key, false) }
        states.compareAndSet(null, loaded)
        states.value ?: loaded
    }

    fun on(context: Context, choice: Choice): Boolean =
        Appearance.motionFor(context)?.let { choice in it.enabled } ?: (load(context)[choice] == true)

    /** Keeps [choice] on or off; the screen changes only once it is written. */
    fun set(context: Context, choice: Choice, on: Boolean): Boolean {
        Appearance.updateMotion(context) {
            it.copy(enabled = if (on) it.enabled + choice else it.enabled - choice)
        }?.let { return it }
        val written = context.applicationContext
            .getSharedPreferences(AppearanceMotion.PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(choice.key, on).commit()
        if (written) states.value = load(context) + (choice to on)
        return written
    }

    /** For tests: forget the remembered choices so the next read comes from the file. */
    internal fun forget() { states.value = null }

    @Composable
    fun rememberOn(choice: Choice): Boolean {
        val context = LocalContext.current
        val stored = Appearance.motionShown.collectAsState().value
        if (stored != null && Appearance.motionFor(context) != null) return choice in stored.enabled
        load(context)
        val shown by states.collectAsState()
        return shown?.get(choice) == true
    }

    /** Whether a cover sways or a disc turns: the choice is on, and Android's animations are not off (Remove animations). */
    fun moving(on: Boolean, still: Boolean): Boolean = on && !still

    /** A focused cover sways ±12 degrees, each way in this long; a disc turns once round in [TURN_MS]. */
    const val SWAY_MS = 1_500
    const val TURN_MS = 4_000
}

/** The two interface sounds, made here as short tones and played quietly through Android's own sound pool. */
internal object UiSounds {
    enum class Kind(val hz: Double, val ms: Int) { MOVE(1_400.0, 18), CHOOSE(700.0, 34) }

    private var pool: SoundPool? = null
    private val loaded = HashMap<Kind, Int>()
    private val ready = HashSet<Int>()

    /** Which sound a key press makes, or none: the direction pad moves, A and Enter choose; repeats stay silent. */
    fun kindFor(event: KeyEvent): Kind? {
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return null
        return when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> Kind.MOVE
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> Kind.CHOOSE
            else -> null
        }
    }

    /** Plays [kind] when interface sounds are on; the stream ID, or 0 when nothing was played. */
    fun play(context: Context, kind: Kind): Int {
        if (!MotionSound.on(context, MotionSound.Choice.UI_SOUNDS)) return 0
        val sounds = synchronized(this) { pool ?: open(context.applicationContext).also { pool = it } }
        val id = synchronized(this) { loaded[kind]?.takeIf { it in ready } } ?: return 0
        return sounds.play(id, VOLUME, VOLUME, 0, 0, 1f)
    }

    private fun open(context: Context): SoundPool {
        val made = SoundPool.Builder().setMaxStreams(2).setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
        made.setOnLoadCompleteListener { _, id, status -> if (status == 0) synchronized(this) { ready += id } }
        val folder = File(context.noBackupFilesDir, "ui-sounds").apply { mkdirs() }
        for (kind in Kind.entries) {
            val file = File(folder, "${kind.name.lowercase()}.wav")
            file.writeBytes(tone(kind))
            synchronized(this) { loaded[kind] = made.load(file.path, 1) }
        }
        return made
    }

    /** A short tone that fades out, 16-bit mono at 22,050 Hz, as a WAV file. */
    internal fun tone(kind: Kind): ByteArray {
        val rate = 22_050
        val samples = rate * kind.ms / 1_000
        val pcm = ByteArray(samples * 2)
        for (i in 0 until samples) {
            val fade = exp(-5.0 * i / samples)
            val v = (sin(2 * PI * kind.hz * i / rate) * 9_000 * fade).toInt()
            pcm[2 * i] = (v and 0xff).toByte(); pcm[2 * i + 1] = (v shr 8 and 0xff).toByte()
        }
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            fun le32(x: Int) = writeInt(Integer.reverseBytes(x))
            fun le16(x: Int) = writeShort(java.lang.Short.reverseBytes(x.toShort()).toInt())
            writeBytes("RIFF"); le32(36 + pcm.size); writeBytes("WAVEfmt "); le32(16); le16(1); le16(1)
            le32(rate); le32(rate * 2); le16(2); le16(16); writeBytes("data"); le32(pcm.size); write(pcm)
        }
        return out.toByteArray()
    }

    private const val VOLUME = 0.35f
}
