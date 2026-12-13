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
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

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
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, FILE_NAME)
            put(MediaStore.Downloads.MIME_TYPE, "application/json")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        return publishNewPack(
            count,
            insert = { resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) },
            write = { uri ->
                val stream = resolver.openOutputStream(uri) ?: throw IOException("Could not write Downloads file.")
                stream.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            },
            publishedName = { uri ->
                // MediaStore can allocate the duplicate suffix only when IS_PENDING changes to zero.
                val columns = arrayOf(MediaStore.Downloads.DISPLAY_NAME)
                resolver.query(uri, columns, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            },
            publish = { uri ->
                val ready = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                resolver.update(uri, ready, null, null)
            },
            discard = { uri ->
                // A provider can publish and then lose the reply. Never remove an already visible export.
                resolver.delete(uri, "${MediaStore.Downloads.IS_PENDING} = ?", arrayOf("1"))
            },
        )
    }

    /** Only the newly inserted pending row can be discarded. Previously published exports are never removed. */
    internal fun <T : Any> publishNewPack(
        count: Int,
        insert: () -> T?,
        write: (T) -> Unit,
        publish: (T) -> Int,
        publishedName: (T) -> String?,
        discard: (T) -> Unit,
    ): ObtainiumPackExportResult = try {
        val row = insert() ?: throw IOException("Could not create Downloads file.")
        try {
            write(row)
            if (publish(row) != 1) throw IOException("Could not publish Downloads file.")
        } catch (failure: Exception) {
            runCatching { discard(row) }
            throw failure
        }
        // A provider can disappear after publication. Never discard a visible file or invent its name.
        val name = try {
            publishedName(row)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        ObtainiumPackExportResult(name.orEmpty(), count, saved = true)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        ObtainiumPackExportResult(FILE_NAME, count, saved = false, error = failure.message ?: "Export failed")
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
