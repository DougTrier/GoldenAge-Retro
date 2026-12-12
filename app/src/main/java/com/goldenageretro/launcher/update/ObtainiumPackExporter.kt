/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore

/** Result of exporting GoldenAge Retro's verified emulator sources as an Obtainium import pack. */
internal data class ObtainiumPackExportResult(
    val fileName: String,
    val appCount: Int,
    val saved: Boolean,
    val error: String? = null,
)

/**
 * Generates and saves a clean-room Obtainium JSON import pack from [EmulatorUpdateCatalog.ENTRIES].
 *
 * Matches Obtainium's `App.fromJson()` schema (`additionalSettings` serialized as a JSON string) and
 * writes to public Downloads via `MediaStore.Downloads` without requesting any storage permissions.
 */
internal object ObtainiumPackExporter {
    const val FILE_NAME = "goldenage-retro-emulators-obtainium.json"

    fun buildPackJson(entries: List<EmulatorReleaseEntry> = EmulatorUpdateCatalog.ENTRIES): Pair<String, Int> {
        val items = mutableListOf<String>()
        for (entry in entries) {
            val url = entry.obtainiumSourceUrl ?: continue
            val author = extractGithubOwner(url) ?: continue
            val settingsJson = buildString {
                append("{")
                append("\"includePrereleases\":").append(entry.obtainiumIncludePrereleases).append(",")
                append("\"fallbackToOlderReleases\":true,")
                append("\"filterReleaseTitlesByRegEx\":\"\",")
                append("\"filterReleaseNotesByRegEx\":\"\",")
                append("\"verifyLatestTag\":false,")
                append("\"dontSortReleasesList\":false,")
                append("\"useLatestAssetDateAsReleaseDate\":false,")
                append("\"trackOnly\":false,")
                append("\"versionExtractionRegEx\":\"\",")
                append("\"matchGroupToUse\":\"\",")
                append("\"versionDetection\":true,")
                append("\"releaseDateAsVersion\":false,")
                append("\"useVersionCodeAsOSVersion\":false,")
                append("\"apkFilterRegEx\":").append(jsonString(entry.obtainiumApkFilter)).append(",")
                append("\"invertAPKFilter\":false,")
                append("\"autoApkFilterByArch\":true,")
                append("\"appName\":\"\",")
                append("\"shizukuPretendToBeGooglePlay\":false,")
                append("\"allowInsecure\":false,")
                append("\"exemptFromBackgroundUpdates\":false,")
                append("\"skipUpdateNotifications\":false,")
                append("\"about\":").append(jsonString(entry.systemsSummary))
                append("}")
            }
            val appJson = buildString {
                append("    {\n")
                append("      \"id\": ").append(jsonString(entry.packageName)).append(",\n")
                append("      \"url\": ").append(jsonString(url)).append(",\n")
                append("      \"author\": ").append(jsonString(author)).append(",\n")
                append("      \"name\": ").append(jsonString(entry.label)).append(",\n")
                append("      \"preferredApkIndex\": 0,\n")
                append("      \"additionalSettings\": ").append(jsonString(settingsJson)).append(",\n")
                append("      \"categories\": [\"Emulators\"],\n")
                append("      \"overrideSource\": \"GitHub\"\n")
                append("    }")
            }
            items += appJson
        }
        val root = "{\n  \"apps\": [\n${items.joinToString(",\n")}\n  ]\n}\n"
        return root to items.size
    }

    fun exportToDownloads(context: Context): ObtainiumPackExportResult {
        val (json, count) = buildPackJson()
        if (count == 0) {
            return ObtainiumPackExportResult(FILE_NAME, 0, saved = false, error = "No Obtainium sources available.")
        }
        var insertedUri: android.net.Uri? = null
        return try {
            val resolver = context.contentResolver
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            runCatching {
                resolver.delete(
                    collection,
                    "${MediaStore.Downloads.DISPLAY_NAME} = ?",
                    arrayOf(FILE_NAME),
                )
            }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, FILE_NAME)
                put(MediaStore.Downloads.MIME_TYPE, "application/json")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values)
                ?: return ObtainiumPackExportResult(FILE_NAME, count, saved = false, error = "Could not create Downloads file.")
            insertedUri = uri
            val stream = resolver.openOutputStream(uri)
                ?: run {
                    runCatching { resolver.delete(uri, null, null) }
                    return ObtainiumPackExportResult(FILE_NAME, count, saved = false, error = "Could not write Downloads file.")
                }
            stream.use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
                out.flush()
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            ObtainiumPackExportResult(FILE_NAME, count, saved = true)
        } catch (e: Exception) {
            insertedUri?.let { orphan -> runCatching { context.contentResolver.delete(orphan, null, null) } }
            ObtainiumPackExportResult(FILE_NAME, count, saved = false, error = e.message ?: "Export failed")
        }
    }

    internal fun extractGithubOwner(url: String): String? {
        if (!url.startsWith("https://github.com/")) return null
        val trimmed = url.removePrefix("https://github.com/").trim('/')
        val parts = trimmed.split('/')
        return parts.firstOrNull()?.takeIf { parts.size >= 2 && it.isNotBlank() }
    }

    private fun jsonString(raw: String): String {
        val out = StringBuilder(raw.length + 2)
        out.append('"')
        for (ch in raw) {
            when (ch) {
                '\\' -> out.append("\\\\")
                '"' -> out.append("\\\"")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (ch.code < 0x20) out.append("\\u%04x".format(ch.code)) else out.append(ch)
            }
        }
        out.append('"')
        return out.toString()
    }
}
