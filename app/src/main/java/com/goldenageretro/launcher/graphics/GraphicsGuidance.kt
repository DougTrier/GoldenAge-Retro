/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.graphics

import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.scrape.ScreenScraperJson
import com.goldenageretro.launcher.storage.WholeJson
import com.goldenageretro.persistence.KeptAtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** What an emulator documents about choosing a graphics driver (DRIVER-INTERFACES-550 §2). Unknown is never a default. */
internal enum class DriverSupport { CustomDriver, RendererOnly, None, Unknown }

/**
 * Embedded, version-bound guidance for one emulator (IMP-04.03): where its own driver or renderer setting lives, its
 * scope, and from which version the steps were checked. Goldenage never changes the setting (INV-147); it only opens
 * the emulator. Outside the checked range the steps say they were not checked for that version.
 */
internal data class EmulatorGraphics(
    val packageName: String,
    val support: DriverSupport,
    @StringRes val steps: Int,
    @StringRes val scope: Int,
    /** The first version the steps were checked against, as a comparable version, or null when no steps apply. */
    val checkedFrom: List<Int>?,
)

internal object GraphicsGuidance {
    val EMULATORS: List<EmulatorGraphics> = listOf(
        EmulatorGraphics("org.ppsspp.ppsspp", DriverSupport.CustomDriver, R.string.graphics550_steps_ppsspp,
            R.string.graphics550_scope_all_games, listOf(1, 17)),
        EmulatorGraphics("org.dolphinemu.dolphinemu", DriverSupport.CustomDriver, R.string.graphics550_steps_dolphin,
            R.string.graphics550_scope_all_games, listOf(5, 0, 19611)),
        EmulatorGraphics("org.dolphinemu.handheld", DriverSupport.CustomDriver, R.string.graphics550_steps_dolphin,
            R.string.graphics550_scope_all_games, listOf(5, 0, 19611)),
        EmulatorGraphics("com.flycast.emulator", DriverSupport.CustomDriver, R.string.graphics550_steps_flycast,
            R.string.graphics550_scope_all_games, listOf(2, 4)),
        EmulatorGraphics("com.armsx2", DriverSupport.CustomDriver, R.string.graphics550_steps_armsx2,
            R.string.graphics550_scope_per_game, null),
        EmulatorGraphics("org.yuzu.yuzu_emu", DriverSupport.CustomDriver, R.string.graphics550_steps_yuzu,
            R.string.graphics550_scope_unknown, null),
        EmulatorGraphics("com.retroarch.aarch64", DriverSupport.RendererOnly, R.string.graphics550_steps_retroarch,
            R.string.graphics550_scope_all_games, listOf(1, 0)),
        EmulatorGraphics("com.retroarch.ra32", DriverSupport.RendererOnly, R.string.graphics550_steps_retroarch,
            R.string.graphics550_scope_all_games, listOf(1, 0)),
        EmulatorGraphics("org.mupen64plusae.v3.fzurita", DriverSupport.RendererOnly, R.string.graphics550_steps_mupen,
            R.string.graphics550_scope_per_game, null),
        EmulatorGraphics("com.github.stenzek.duckstation", DriverSupport.Unknown, R.string.graphics550_steps_unknown,
            R.string.graphics550_scope_unknown, null),
        EmulatorGraphics("io.recompiled.redream", DriverSupport.None, R.string.graphics550_steps_none,
            R.string.graphics550_scope_unknown, null),
        EmulatorGraphics("com.dsemu.drastic", DriverSupport.Unknown, R.string.graphics550_steps_unknown,
            R.string.graphics550_scope_unknown, null),
    )

    fun of(packageName: String): EmulatorGraphics? = EMULATORS.firstOrNull { it.packageName == packageName }

    /**
     * Whether [build] is in the range the steps were checked for: its version name read as numbers (any separator) is at
     * least [EmulatorGraphics.checkedFrom]. An unreadable version is not checked.
     */
    fun checked(entry: EmulatorGraphics, build: EmulatorBuild): Boolean {
        val from = entry.checkedFrom ?: return false
        val parts = Regex("[0-9]{1,6}").findAll(build.versionName).map { it.value.toInt() }.take(4).toList()
        if (parts.isEmpty()) return false
        for (index in from.indices) {
            val have = parts.getOrElse(index) { 0 }
            if (have != from[index]) return have > from[index]
        }
        return true
    }

    /** The emulator's own launch, for "Open <emulator>": a plain start of the app, never a setting or a game. */
    fun openIntent(context: Context, packageName: String): Intent? =
        context.packageManager.getLaunchIntentForPackage(packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/** One bundled catalog observation (IMP-04.02): bound to a route, an emulator version range and an exact GPU renderer. */
internal data class GraphicsObservation(
    val routeId: String,
    val packageName: String,
    val versionCodeFrom: Long,
    val versionCodeTo: Long,
    /** The exact GL_RENDERER this was seen with; similar hardware never counts as the same. */
    val renderer: String,
    val summary: String,
    /** True only for an exact GPU, emulator version and route match that should pause Play (decision 17c). */
    val pausesPlay: Boolean,
    val source: String,
)

/** How a catalog observation relates to this device, this emulator build and this route; never "compatible". */
internal enum class GraphicsMatch { Exact, SimilarHardware, OtherVersion, Unrelated }

internal sealed interface GraphicsCatalogRead {
    data class Read(val revision: Int, val observations: List<GraphicsObservation>) : GraphicsCatalogRead
    /** The catalog could not be read: Play stays usable and graphics guidance is unknown (INV-64). */
    data object Unreadable : GraphicsCatalogRead
}

internal object GraphicsCatalog {
    private const val ASSET = "graphics-catalog.json"
    private const val MAX_BYTES = 256 * 1024
    private const val MAX_ENTRIES = 2000

    fun read(context: Context): GraphicsCatalogRead = try {
        context.assets.open(ASSET).use { stream ->
            // Read at most one byte past the bound by hand (InputStream.readNBytes needs API 33; the floor is 30).
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (out.size() <= MAX_BYTES) {
                val count = stream.read(buffer, 0, minOf(buffer.size, MAX_BYTES + 1 - out.size()))
                if (count < 0) break
                out.write(buffer, 0, count)
            }
            if (out.size() > MAX_BYTES) GraphicsCatalogRead.Unreadable else parse(out.toString(Charsets.UTF_8.name()))
        }
    } catch (_: IOException) {
        GraphicsCatalogRead.Unreadable
    }

    /** Strict: schema 1, a revision, and at most [MAX_ENTRIES] complete observations; anything else is unreadable. */
    fun parse(text: String): GraphicsCatalogRead = try {
        val root = ScreenScraperJson.parseObject(text)
        if (integer(root, "schema") != 1L) GraphicsCatalogRead.Unreadable else {
            val revision = integer(root, "revision")
            if (revision !in 0..Int.MAX_VALUE.toLong()) throw org.json.JSONException("Invalid catalog revision")
            val entries = root.getJSONArray("observations")
            if (entries.length() > MAX_ENTRIES) GraphicsCatalogRead.Unreadable else {
                GraphicsCatalogRead.Read(revision.toInt(), (0 until entries.length()).map { index ->
                    observation(entries.getJSONObject(index))
                })
            }
        }
    } catch (_: org.json.JSONException) {
        GraphicsCatalogRead.Unreadable
    }

    private fun integer(entry: JSONObject, key: String): Long = when (val value = entry.get(key)) {
        is Int -> value.toLong()
        is Long -> value
        else -> throw org.json.JSONException("Catalog field is not an integer")
    }

    private fun text(entry: JSONObject, key: String): String = entry.get(key) as? String
        ?: throw org.json.JSONException("Catalog field is not text")

    private fun observation(entry: JSONObject): GraphicsObservation {
        val from = integer(entry, "versionCodeFrom")
        val to = integer(entry, "versionCodeTo")
        if (from < 0 || to < from) throw org.json.JSONException("Invalid catalog version range")
        val pause = entry.get("pausesPlay") as? Boolean
            ?: throw org.json.JSONException("Catalog pause is not Boolean")
        return GraphicsObservation(text(entry, "route"), text(entry, "package"), from, to, text(entry, "renderer"),
            text(entry, "summary").take(512), pause, text(entry, "source").take(256))
    }

    fun match(observation: GraphicsObservation, routeId: String, build: EmulatorBuild, renderer: String?): GraphicsMatch {
        if (observation.routeId != routeId || observation.packageName != build.packageName) return GraphicsMatch.Unrelated
        val sameVersion = build.versionCode in observation.versionCodeFrom..observation.versionCodeTo
        val sameGpu = renderer != null && observation.renderer == renderer
        return when {
            sameGpu && sameVersion -> GraphicsMatch.Exact
            sameGpu -> GraphicsMatch.OtherVersion
            else -> GraphicsMatch.SimilarHardware
        }
    }

    /** The observation that pauses Play for this route, build and GPU, or null (decision 17c: exact matches only). */
    fun pausing(read: GraphicsCatalogRead, routeId: String, build: EmulatorBuild, renderer: String?): GraphicsObservation? =
        (read as? GraphicsCatalogRead.Read)?.observations?.firstOrNull {
            it.pausesPlay && match(it, routeId, build, renderer) == GraphicsMatch.Exact
        }
}

/** A result the person reports for a game in an emulator build on this GPU; labelled user-reported everywhere. */
internal enum class GraphicsResult { Works, VisualProblems, Slower, Crashed, BlackScreen }

internal data class GraphicsReport(val packageName: String, val versionCode: Long, val renderer: String?,
    val result: GraphicsResult, val reportedAt: Long)

/**
 * "My results" (IMP-04.03): the person's own reports, kept on this device in one atomically replaced file, newest last,
 * at most [MAX] (the oldest go first). A later "works" never erases an earlier crash: every report is kept as said.
 */
internal class GraphicsReports(private val file: File) {
    fun read(): List<GraphicsReport> = synchronized(LOCK) {
        try {
            val array = WholeJson.array(String(KeptAtomicFile(file).readFully(), Charsets.UTF_8))
            (0 until array.length()).mapNotNull { index ->
                val entry = array.getJSONObject(index)
                val result = GraphicsResult.entries.firstOrNull { it.name == entry.optString("result") } ?: return@mapNotNull null
                GraphicsReport(entry.getString("package"), entry.getLong("versionCode"),
                    entry.optString("renderer").ifBlank { null }, result, entry.getLong("at"))
            }
        } catch (_: IOException) {
            emptyList()
        } catch (_: org.json.JSONException) {
            emptyList()
        }
    }

    /** Adds [report]; true once the file holding it is written and synced, false when nothing was saved. */
    fun add(report: GraphicsReport): Boolean = synchronized(LOCK) {
        val all = (read() + report).takeLast(MAX)
        val array = JSONArray()
        all.forEach {
            array.put(JSONObject().put("package", it.packageName).put("versionCode", it.versionCode)
                .put("renderer", it.renderer ?: "").put("result", it.result.name).put("at", it.reportedAt))
        }
        val atomic = KeptAtomicFile(file)
        file.parentFile?.mkdirs()
        val stream = try { atomic.startWrite() } catch (_: IOException) { return false }
        try {
            stream.write(array.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
            true
        } catch (_: IOException) {
            atomic.failWrite(stream)
            false
        }
    }

    companion object {
        private const val MAX = 500
        private val LOCK = Any()
        fun open(context: Context) = GraphicsReports(File(context.filesDir, "graphics/reports.json"))
    }
}

/**
 * The graphics check before Play (IMP-04.02; decision 17c): true only when a bundled observation that pauses Play matches
 * this route, the installed emulator build and this GPU exactly. The GPU is read only when the catalog holds such an
 * observation for the route; an unreadable catalog, build or GPU never pauses (INV-64).
 */
internal object GraphicsCheck {
    suspend fun pauses(context: Context, routeId: String, packageName: String): Boolean =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val catalog = GraphicsCatalog.read(context) as? GraphicsCatalogRead.Read ?: return@withContext false
            if (catalog.observations.none { it.pausesPlay && it.routeId == routeId }) return@withContext false
            val build = EmulatorBuilds.read(context, packageName) ?: return@withContext false
            val renderer = (AndroidGpuReader.read(context).glRenderer as? com.goldenageretro.hardware.Observed.Known)?.value
            GraphicsCatalog.pausing(catalog, routeId, build, renderer) != null
        }
}
