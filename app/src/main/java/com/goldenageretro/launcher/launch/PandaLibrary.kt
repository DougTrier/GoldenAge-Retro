/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import androidx.core.net.toUri
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.DocumentsContract
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject

/** An explicitly imported native library. Only exact document identities and native UUIDs are retained. */
internal object PandaLibrary {
    const val PACKAGE = "com.panda3ds.pandroid"
    const val MAX_BYTES = 2 * 1024 * 1024
    private const val MAX_GAMES = 4096
    private const val PREFS = "panda-launch-library"
    private const val RECORD = "record"
    private const val EXTERNAL = "com.android.externalstorage.documents"
    private val lock = Any()
    private val liveDigest = AtomicReference<Pair<String, String?>?>(null)

    data class Entry(val documentId: String, val nativeId: String)
    data class Library(val entries: List<Entry>, val digest: String) {
        fun target(document: Uri): String? {
            val id = identity(document) ?: return null
            return entries.singleOrNull { it.documentId == id }?.nativeId
        }
    }

    fun validId(id: String): Boolean = try {
        UUID.fromString(id).toString() == id
    } catch (_: IllegalArgumentException) { false }

    /** Normalize only the grant prefix, retaining authority, volume, case and every document component. */
    fun identity(uri: Uri): String? = try {
        val parts = uri.pathSegments
        if (uri.scheme != "content" || uri.authority != EXTERNAL || uri.query != null ||
            uri.fragment != null) null else {
            val id = when {
                parts.size == 2 && parts[0] == "document" -> parts[1].takeIf {
                    DocumentsContract.buildDocumentUri(EXTERNAL, it) == uri }
                parts.size == 4 && parts[0] == "tree" && parts[2] == "document" -> parts[3].takeIf {
                    EmulatorRoutes.documentInsideTree(parts[1], it) &&
                        DocumentsContract.buildDocumentUriUsingTree(
                            DocumentsContract.buildTreeDocumentUri(EXTERNAL, parts[1]), it) == uri }
                else -> null
            }
            id?.takeIf { it.length <= 16_384 && EmulatorRoutes.documentInsideTree(it.substringBefore(':') + ":", it) }
        }
    } catch (_: IllegalArgumentException) { null }

    /** One complete import, not a first-match or basename lookup; ambiguity refuses the entire replacement. */
    fun parse(text: String): Library? = try {
        if (text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) null else {
            val root = NativeLibraryJson().read(text)
            val games = root.getJSONArray("games")
            val folders = root.getJSONObject("folders")
            val entries = mutableListOf<Entry>()
            fun add(game: JSONObject, folder: Pair<String, String>? = null) {
                val id = game.get("id") as? String ?: error("Missing native ID")
                val path = game.get("romPath") as? String ?: error("Missing document")
                require(validId(id))
                val document = if (folder == null) identity(path.toUri()) else {
                    val uri = path.toUri()
                    val leaf = uri.pathSegments.singleOrNull() ?: error("Invalid folder game")
                    require(uri.scheme == "folder" && uri.authority == folder.first && uri.query == null &&
                        uri.fragment == null && Uri.Builder().scheme("folder").authority(folder.first)
                            .appendPath(leaf).build() == uri)
                    val parent = folder.second
                    val child = if (parent.endsWith(':')) parent + leaf else parent.trimEnd('/') + "/" + leaf
                    require(EmulatorRoutes.documentInsideTree(parent, child))
                    child
                } ?: error("Unsupported native document")
                require(entries.size < MAX_GAMES)
                entries += Entry(document, id)
            }
            for (i in 0 until games.length()) add(games.getJSONObject(i))
            val keys = folders.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                require(validId(key))
                val folder = folders.getJSONObject(key)
                require(folder.get("id") == key)
                val uri = (folder.get("path") as? String ?: error("Missing folder")).toUri()
                val parts = uri.pathSegments
                require(uri.scheme == "content" && uri.authority == EXTERNAL && uri.query == null &&
                    uri.fragment == null)
                val parent = when {
                    parts.size == 2 && parts[0] == "tree" &&
                        DocumentsContract.buildTreeDocumentUri(EXTERNAL, parts[1]) == uri -> parts[1]
                    parts.size == 4 && parts[0] == "tree" && parts[2] == "document" && parts[1] == parts[3] &&
                        DocumentsContract.buildDocumentUriUsingTree(
                            DocumentsContract.buildTreeDocumentUri(EXTERNAL, parts[1]), parts[3]) == uri -> parts[3]
                    else -> error("Unsupported folder")
                }
                val children = folder.getJSONObject("games")
                val names = children.keys()
                while (names.hasNext()) {
                    val name = names.next()
                    val game = children.getJSONObject(name)
                    val nativePath = game.getString("romPath").toUri()
                    require(nativePath.pathSegments.singleOrNull() == name)
                    add(game, key to parent)
                }
            }
            require(entries.isNotEmpty() && entries.map { it.documentId }.distinct().size == entries.size &&
                entries.map { it.nativeId }.distinct().size == entries.size)
            val sorted = entries.sortedBy { it.documentId }.toList()
            Library(sorted, hash(encode(sorted)))
        }
    } catch (_: Exception) { null }

    private fun encode(entries: List<Entry>): String = JSONObject().put("folders", JSONObject()).put("games",
        JSONArray(entries.map { JSONObject().put("id", it.nativeId).put("romPath",
            DocumentsContract.buildDocumentUri(EXTERNAL, it.documentId).toString()) })).toString()

    private fun hash(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }

    /** IO only. A changed emulator installation requires another explicit import of its native library. */
    fun read(context: Context, installation: String): Library? = synchronized(lock) {
        val library = try {
            val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(RECORD, null)
            val record = saved?.let { NativeLibraryJson().read(it) }
            if (record?.getString("installation") == installation) {
                parse(record.getJSONObject("library").toString())
            } else null
        } catch (_: Exception) { null }
        liveDigest.set(context.packageName to library?.digest)
        library
    }

    /** Memory-only final-dispatch fence; imports and reads update it under the same lock. */
    fun currentDigest(context: Context): String? =
        liveDigest.get()?.takeIf { it.first == context.packageName }?.second

    /** Read the user-picked JSON once. Retain no provider grant, titles, credentials or native settings. IO only. */
    fun import(context: Context, uri: Uri,
        currentInstallation: () -> String? = { installation(context) }): Int? {
        return try {
            val before = currentInstallation() ?: return null
            val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (out.size() <= MAX_BYTES) {
                    val count = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES + 1 - out.size()))
                    if (count < 0) break
                    if (count == 0) return null
                    out.write(buffer, 0, count)
                }
                out.toByteArray()
            } ?: return null
            if (bytes.size > MAX_BYTES) return null
            val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            val library = parse(text) ?: return null
            val normalized = encode(library.entries)
            if (parse(normalized)?.digest != library.digest) return null
            synchronized(lock) {
                if (currentInstallation() != before) return null
                val record = JSONObject().put("installation", before).put("library", JSONObject(normalized)).toString()
                // Validate the complete persisted record with the same limits used on reload.
                NativeLibraryJson().read(record)
                // Withdraw old Main-thread dispatch proofs before committing the replacement on IO.
                liveDigest.set(context.packageName to null)
                val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(RECORD, record).commit()
                if (!saved) {
                    liveDigest.set(context.packageName to null)
                    return null
                }
                liveDigest.set(context.packageName to library.digest)
                library.entries.size
            }
        } catch (_: Exception) { null }
    }

    fun installation(context: Context): String? = try {
        val info = context.packageManager.getPackageInfo(PACKAGE, 0)
        val version = info.versionName.orEmpty()
        if (version.length > 256 || info.longVersionCode < 0 || info.lastUpdateTime < 0) null
        else "${info.longVersionCode}\n${info.lastUpdateTime}\n$version"
    } catch (_: PackageManager.NameNotFoundException) { null } catch (_: RuntimeException) { null }

    fun forget(context: Context): Boolean = synchronized(lock) {
        liveDigest.set(context.packageName to null)
        val removed = try {
            val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(RECORD).commit()
            saved
        } catch (_: Exception) { false }
        // Even a failed removal invalidates this process's in-flight dispatch proof.
        liveDigest.set(context.packageName to null)
        removed
    }
}
