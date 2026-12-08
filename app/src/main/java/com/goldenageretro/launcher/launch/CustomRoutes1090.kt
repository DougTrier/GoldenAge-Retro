/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.net.toUri
import com.goldenageretro.launcher.storage.OwnedDownloads
import com.goldenageretro.persistence.RegisteredPlatforms
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Custom platforms (IMP-32.10, baseline 1090): for any system Goldenage knows, the person may add any installed Android
 * app that opens files, handed the game as a "view this file" link, and any RetroArch core by name, offered only where
 * that core's file is verified present, as every RetroArch route is (INV-377). A system's additions can be shared as a
 * small file and added from one; a file is data only, checked whole before anything in it is kept (INV-710). A saved
 * list that cannot all be read is never added to, removed from or replaced until the person chooses to keep only what
 * can be read (Codex release re-audit 13, finding 13-04).
 */
internal object CustomRoutes {
    /** One addition: an app's file-opening activity, or a RetroArch core, for [system]. */
    data class Entry(val system: String, val app: String? = null, val activity: String? = null, val core: String? = null) {
        val route: EmulatorRoute? get() = when {
            app != null && activity != null -> EmulatorRoute(EmulatorRoutes.customRouteId("custom.app.$system.$app"),
                app, activity, setOf(system),
                Handoff.ViewData())
            else -> null
        }
    }

    private const val PREFS = "custom-routes"
    private const val ENTRIES = "entries"
    const val MAX_ENTRIES = 64
    private const val MAX_FILE = 16 * 1024
    private val PACKAGE = Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")
    private val CLASS = Regex("[a-zA-Z_][a-zA-Z0-9_]*(\\.[a-zA-Z_$][a-zA-Z0-9_$]*)+")
    private val CORE = Regex("[a-z0-9][a-z0-9_]{0,63}")

    /**
     * Whether [entry] is one Goldenage could keep: a known system and exactly one well-formed app or core. An app is never
     * one of Goldenage's own, so a shared file can never aim a game at Goldenage's private parts (intent redirection).
     */
    fun valid(entry: Entry): Boolean = entry.system in RegisteredPlatforms.ids && when {
        entry.core != null -> entry.app == null && entry.activity == null && CORE.matches(entry.core)
        else -> entry.app != null && entry.activity != null && PACKAGE.matches(entry.app) && entry.app.length <= 128 &&
            CLASS.matches(entry.activity) && entry.activity.length <= 256 && !own(entry.app) && !own(entry.activity)
    }

    private fun own(name: String): Boolean = name == OWN || name.startsWith("$OWN.")
    private const val OWN = "com.goldenageretro"

    /** The saved list as one JSON list and nothing after it, or null when it is not one. */
    private fun saved(context: Context): JSONArray? = try {
        whole(prefs(context).getString(ENTRIES, "[]") ?: "[]") as? JSONArray
    } catch (_: ClassCastException) { null }

    /** The additions that can be read; [inventoryReadable] says whether that is all of them. */
    fun entries(context: Context): List<Entry> = saved(context)?.let(::parse).orEmpty()

    /**
     * A broken custom inventory cannot support a platform-wide absence conclusion. Every entry must be read exactly as
     * written: a field that is not text (a number, null) is not read as text, so it makes the list unreadable and is
     * never rewritten as text by the next change (Codex release re-audit 14, finding 14-05).
     */
    fun inventoryReadable(context: Context): Boolean {
        val value = saved(context) ?: return false
        return value.length() <= MAX_ENTRIES && (0 until value.length()).all { entryOf(value.opt(it)) != null }
    }

    /** All custom routes across every system from a single parse of the saved inventory. */
    fun allRoutes(context: Context): List<EmulatorRoute> = entries(context).flatMap { entry ->
        entry.core?.let { core ->
            EmulatorRoutes.retroArchPackages.map { EmulatorRoutes.customCore(it, entry.system, core) }
        } ?: listOfNotNull(entry.route)
    }

    /** The routes [system]'s additions give: each app, and each core in every RetroArch build Goldenage knows. */
    fun forSystem(context: Context, system: String): List<EmulatorRoute> = entries(context).filter { it.system == system }
        .flatMap { entry ->
            entry.core?.let { core -> EmulatorRoutes.retroArchPackages.map { EmulatorRoutes.customCore(it, system, core) } }
                ?: listOfNotNull(entry.route)
        }

    // Each change reads the list and writes it whole: one at a time, so two quick presses never lose one of them.
    private val changes = Any()

    /** Adds [entry] when valid and not there yet; false when it is not kept, or the saved list cannot all be read. */
    fun add(context: Context, entry: Entry): Boolean {
        if (!valid(entry)) return false
        return synchronized(changes) {
            val now = entries(context)
            when {
                !inventoryReadable(context) -> false
                entry in now -> true
                now.size >= MAX_ENTRIES -> false
                else -> write(context, now + entry)
            }
        }
    }

    /** Removes [entry]; false when it could not be saved, or the saved list cannot all be read. */
    fun remove(context: Context, entry: Entry): Boolean =
        synchronized(changes) { inventoryReadable(context) && write(context, entries(context) - entry) }

    /**
     * The person's explicit recovery for a saved list that cannot all be read: only the additions that can be read are
     * kept, for every system, and the rest are removed. Whether it was saved.
     */
    fun keepReadable(context: Context): Boolean = synchronized(changes) { write(context, entries(context)) }

    /** The apps that say they open files, as (package, activity, label); read off the main thread. */
    fun fileApps(context: Context): List<Triple<String, String, String>> {
        val manager = context.packageManager
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType("content://goldenage/game".toUri(), "*/*")
        return manager.queryIntentActivities(intent, 0).mapNotNull { info ->
            val activity = info.activityInfo ?: return@mapNotNull null
            if (activity.packageName == context.packageName) return@mapNotNull null
            Triple(activity.packageName, activity.name, info.loadLabel(manager).toString().take(80))
        }.distinctBy { it.first to it.second }.sortedBy { it.third.lowercase() }
    }

    /** [system]'s additions as a shareable file in Download, Goldenage, Platforms; its address, or null. */
    fun export(context: Context, system: String): Uri? {
        val mine = entries(context).filter { it.system == system }
        if (mine.isEmpty()) return null
        val json = JSONObject().put("schema", 1).put("system", system)
            .put("apps", JSONArray(mine.filter { it.app != null }.map { JSONObject().put("app", it.app).put("activity", it.activity) }))
            .put("cores", JSONArray(mine.mapNotNull { it.core }))
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "$system.goldenage-platform.json")
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Goldenage/Platforms")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = OwnedDownloads.insert(context, values) ?: return null
        return try {
            resolver.openOutputStream(uri, "w")?.use { it.write(json.toString().toByteArray(Charsets.UTF_8)) } ?: throw IOException("no stream")
            if (!OwnedDownloads.publish(context, uri)) throw IOException("not published")
            uri
        } catch (_: Exception) {
            // Removed while still pending; one already published whole is kept (18-06's pattern).
            uri.takeIf { OwnedDownloads.settle(context, uri) == OwnedDownloads.State.VISIBLE }
        }
    }

    /**
     * Reads a shared file at [uri] whole and checks every entry before any is kept; the entries added, or null if
     * refused. Strict (13-04): a schema that is not the number 1, a system that is not text, an apps or cores part that
     * is there but not a list, an app that is not an object of two texts, or a core that is not text refuses the whole
     * file, so a file is never kept in part. A saved list that cannot all be read refuses it too.
     */
    fun import(context: Context, uri: Uri): List<Entry>? {
        val text = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream(); val buffer = ByteArray(4096); var total = 0
                while (true) { val n = input.read(buffer); if (n < 0) break; total += n; if (total > MAX_FILE) return null; out.write(buffer, 0, n) }
                out.toString("UTF-8")
            } ?: return null
        } catch (_: IOException) { return null } catch (_: SecurityException) { return null }
        val found = try {
            // The whole file is one JSON object: anything after it refuses the file, never keeps its first part.
            val json = whole(text) as? JSONObject ?: return null
            if (json.opt("schema") != 1) return null
            val system = json.opt("system") as? String ?: return null
            val apps = part(json, "apps") ?: return null
            val cores = part(json, "cores") ?: return null
            (0 until apps.length()).map { i ->
                val a = apps.opt(i) as? JSONObject ?: return null
                Entry(system, a.opt("app") as? String ?: return null, a.opt("activity") as? String ?: return null)
            } + (0 until cores.length()).map { i -> Entry(system, core = cores.opt(i) as? String ?: return null) }
        } catch (_: JSONException) { return null }
        if (found.isEmpty() || found.size > MAX_ENTRIES || !found.all(::valid)) return null
        return synchronized(changes) {
            if (!inventoryReadable(context)) return@synchronized null
            val merged = (entries(context) + found).distinct()
            if (merged.size > MAX_ENTRIES || !write(context, merged)) null else found
        }
    }

    /** A shared file's [key] part: an empty list when it is not there, null when it is there but not a list. */
    private fun part(json: JSONObject, key: String): JSONArray? =
        if (!json.has(key)) JSONArray() else json.opt(key) as? JSONArray

    private fun parse(array: JSONArray): List<Entry> =
        (0 until array.length()).mapNotNull { entryOf(array.opt(it)) }.take(MAX_ENTRIES)

    /** One saved entry, every field text as written, and one Goldenage could keep; null otherwise. */
    private fun entryOf(item: Any?): Entry? {
        val o = item as? JSONObject ?: return null
        if (o.keys().asSequence().any { o.opt(it) !is String }) return null
        return Entry(o.optString("system"), o.optString("app").ifEmpty { null },
            o.optString("activity").ifEmpty { null }, o.optString("core").ifEmpty { null }).takeIf(::valid)
    }

    /**
     * [text] as one JSON value with nothing but white space after it; null when it is not. What follows is read a raw
     * character at a time: the tokener's own skipping would pass a comment as white space.
     */
    private fun whole(text: String): Any? = try {
        val tokener = JSONTokener(text)
        val value = tokener.nextValue()
        while (tokener.more()) if (!tokener.next().isWhitespace()) return null
        value
    } catch (_: JSONException) { null }

    private fun write(context: Context, entries: List<Entry>): Boolean {
        val array = JSONArray(entries.map { e ->
            JSONObject().put("system", e.system).apply {
                e.app?.let { put("app", it) }; e.activity?.let { put("activity", it) }; e.core?.let { put("core", it) }
            }
        })
        val written = prefs(context).edit().putString(ENTRIES, array.toString()).commit()
        return written
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
