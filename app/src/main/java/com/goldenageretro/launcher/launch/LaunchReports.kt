/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.Context
import android.content.Intent
import com.goldenageretro.launcher.storage.WholeJson
import java.io.File
import java.io.IOException
import java.util.UUID
import org.json.JSONObject

/**
 * One launch's report (IMP-32.20, INV-782): whether Goldenage handed the game over to its emulator, and what it checked
 * and sent. [handedOver] is true only when Android accepted the start: a launch stopped before that names the check
 * that stopped it in [reason] ([LaunchOutcome.Reason]'s name), with its [emulator] and [format] for its sentence. A
 * handed-over launch names its [emulator], [packageName], [version], [route] and what was [sent]; [returnedMillis] is
 * when Goldenage had the screen back. Never a path, an account or a file's contents.
 */
internal data class LaunchReport(
    val id: String, val gameId: String, val system: String, val title: String?, val atMillis: Long,
    val handedOver: Boolean, val reason: String?, val format: String?,
    val emulator: String?, val packageName: String?, val version: String?, val route: String?, val sent: String?,
    val launchId: String?, val returnedMillis: Long? = null, val kept: Boolean = false,
) {
    /** The refusal this report records, to be said in the launcher's own words, or null for a handed-over launch. */
    fun refusal(): LaunchOutcome.Refused? = if (handedOver) null else
        LaunchOutcome.Reason.entries.firstOrNull { it.name == reason }?.let { LaunchOutcome.Refused(it, emulator, format) }
}

/**
 * The launch reports on this device, one small file each in this app's own storage (INV-782). An unkept report is
 * kept seven days (Doug, 2026-11-04: "We should only allow a 7 day history unless they choose to save one long term"),
 * and at most [MAX_UNKEPT] of them; older ones are removed whenever a report is written or read. A report the person
 * keeps stays until they let it go. The play record behind Play history is separate and unchanged. A failure to write
 * a report never touches the launch it describes.
 */
internal class LaunchReports(private val folder: File, private val now: () -> Long = System::currentTimeMillis) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "launch-reports"))

    fun write(report: LaunchReport): Boolean = synchronized(LOCK) {
        prune()
        save(report)
    }

    /** This game's reports, newest first, within their keeping. */
    fun forGame(gameId: String): List<LaunchReport> = synchronized(LOCK) {
        prune()
        all().filter { it.gameId == gameId }.sortedByDescending { it.atMillis }
    }

    /** Records when Goldenage had the screen back after the launch [launchId]. */
    fun returned(launchId: String, atMillis: Long): Boolean = synchronized(LOCK) {
        all().firstOrNull { it.launchId == launchId && it.returnedMillis == null }
            ?.let { save(it.copy(returnedMillis = atMillis)) } ?: false
    }

    /** Keeps [id] past seven days, or lets it go again. */
    fun keep(id: String, kept: Boolean): Boolean = synchronized(LOCK) {
        all().firstOrNull { it.id == id }?.let { save(it.copy(kept = kept)) } ?: false
    }

    /** Removes unkept reports older than [KEEP_MILLIS] or past [MAX_UNKEPT], and anything an interrupted write left. */
    fun prune() = synchronized(LOCK) {
        val cutoff = now() - KEEP_MILLIS
        val unkept = mutableListOf<Pair<File, LaunchReport>>()
        folder.listFiles().orEmpty().forEach { file ->
            if (!file.name.endsWith(".json")) { file.delete(); return@forEach }
            // One that cannot be read just now (a storage error) may be one the person chose to keep: it stays. One
            // that reads but is not a report is cleared, as before.
            val report = if (file.length() > MAX_BYTES) null else {
                val bytes = try { file.readBytes() } catch (_: IOException) { return@forEach }
                decoded(bytes)
            }
            when {
                report == null -> file.delete()
                report.kept -> Unit
                report.atMillis < cutoff -> file.delete()
                else -> unkept += file to report
            }
        }
        unkept.sortedByDescending { it.second.atMillis }.drop(MAX_UNKEPT).forEach { it.first.delete() }
    }

    private fun save(report: LaunchReport): Boolean = try {
        folder.mkdirs()
        val next = File(folder, "${report.id}.next")
        next.writeText(encode(report).toString())
        next.renameTo(File(folder, "${report.id}.json")) || run { next.delete(); false }
    } catch (_: IOException) { false } catch (_: SecurityException) { false }

    private fun all(): List<LaunchReport> = folder.listFiles().orEmpty().filter { it.name.endsWith(".json") }.mapNotNull(::read)

    private fun read(file: File): LaunchReport? = try {
        if (file.length() > MAX_BYTES) null else decoded(file.readBytes())
    } catch (_: IOException) { null }

    /** [bytes] as a report; null when they are not one. */
    private fun decoded(bytes: ByteArray): LaunchReport? = try {
        decode(WholeJson.obj(String(bytes, Charsets.UTF_8)))
    } catch (_: Exception) { null }

    companion object {
        /** Seven days (INV-782). */
        const val KEEP_MILLIS = 7L * 24 * 60 * 60 * 1000
        /** Unkept reports beyond this many, newest first, are removed (INV-782): a busy week never fills the drive. */
        const val MAX_UNKEPT = 300
        private const val MAX_BYTES = 16 * 1024L
        private const val MAX_TEXT = 512
        private val LOCK = Any()

        fun newId(): String = UUID.randomUUID().toString()

        /**
         * What was sent, without a path or a value: the action, the activity's class, the data's scheme, the extras'
         * names and the flags. A value can hold a file's location, so none is kept.
         */
        fun sentSummary(intent: Intent): String = listOfNotNull(
            intent.action,
            intent.component?.className,
            intent.data?.scheme?.let { "data $it" },
            intent.extras?.keySet()?.sorted()?.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "extras "),
            "flags 0x" + Integer.toHexString(intent.flags),
        ).joinToString(" · ").take(MAX_TEXT)

        internal fun encode(r: LaunchReport): JSONObject = JSONObject().apply {
            put("id", r.id); put("gameId", r.gameId); put("system", r.system); putOpt("title", r.title); put("at", r.atMillis)
            put("handedOver", r.handedOver); putOpt("reason", r.reason); putOpt("format", r.format)
            putOpt("emulator", r.emulator); putOpt("package", r.packageName); putOpt("version", r.version)
            putOpt("route", r.route); putOpt("sent", r.sent); putOpt("launchId", r.launchId)
            r.returnedMillis?.let { put("returned", it) }; put("kept", r.kept)
        }

        internal fun decode(j: JSONObject): LaunchReport? {
            fun text(key: String) = if (j.has(key) && !j.isNull(key)) j.getString(key).take(MAX_TEXT) else null
            val id = text("id") ?: return null
            val gameId = text("gameId") ?: return null
            return LaunchReport(id, gameId, text("system").orEmpty(), text("title"), j.getLong("at"), j.getBoolean("handedOver"),
                text("reason"), text("format"), text("emulator"), text("package"), text("version"), text("route"),
                text("sent"), text("launchId"), if (j.has("returned")) j.getLong("returned") else null, j.optBoolean("kept"))
        }
    }
}
