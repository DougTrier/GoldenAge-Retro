/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import org.json.JSONArray
import org.json.JSONObject

/** Pure JSON record codecs and companion-file rules extracted from [GameCopies] for direct JVM testing. */
internal object CopyCodecs {
    private const val STAGED = "staged"
    private val VOLUME = Regex("[A-Za-z0-9-]{1,64}")
    private val TOC_FILE = Regex("^\\s*(?:FILE|DATAFILE|AUDIOFILE)\\s+\"([^\"]+)\"", RegexOption.IGNORE_CASE)

    /** Parses the read-only earlier-copies listing without coercing non-string JSON values into filenames. */
    fun parseEarlier(root: JSONObject): EarlierCopies {
        val folder = root.opt("folder")
        val copies = root.opt("copies")
        val staged = root.opt(STAGED)
        val kept = (copies as? JSONArray)?.let { list -> (0 until list.length()).map { earlierCopy(list.opt(it)) } }
            .orEmpty()
        val unfinished = (staged as? JSONObject)?.let { earlierUnfinished(it) }.orEmpty()
        val whole = (folder == null || folder is String) && (copies == null || copies is JSONArray) &&
            (staged == null || staged is JSONObject) && kept.all { it.second } && unfinished.all { it != null }
        return EarlierCopies(
            (folder as? String)?.ifEmpty { null },
            kept.mapNotNull { it.first },
            unfinished.filterNotNull(),
            whole,
        )
    }

    private fun earlierCopy(entry: Any?): Pair<EarlierCopy?, Boolean> {
        val o = entry as? JSONObject ?: return null to false
        val members = o.opt("members")
        val memberDocs = (members as? JSONArray)?.let { list ->
            (0 until list.length()).map { at -> (list.opt(at) as? JSONObject)?.let { recordedText(it, "copyDoc") } }
        }.orEmpty()
        val own = recordedText(o, "copyDoc")
        val size = runCatching { o.getLong("size") }.getOrNull()?.takeIf { it >= 0 }
        val title = recordedText(o, "title") ?: recordedText(o, "gameId")
        val docs = listOfNotNull(own) + memberDocs.filterNotNull()
        val whole = own != null && (members == null || members is JSONArray) && memberDocs.all { it != null } &&
            size != null && title != null
        return (if (title == null && docs.isEmpty()) null else EarlierCopy(title.orEmpty(), size, docs)) to whole
    }

    private fun earlierUnfinished(all: JSONObject): List<String?> = all.keys().asSequence().flatMap { gameId ->
        val list = all.opt(gameId) as? JSONArray ?: return@flatMap sequenceOf<String?>(null)
        (0 until list.length()).asSequence().map { at ->
            when (val entry = list.opt(at)) {
                is String -> entry.ifEmpty { null }
                is JSONObject -> recordedText(entry, "doc")
                else -> null
            }
        }
    }.toList()

    private fun recordedText(o: JSONObject, key: String): String? = (o.opt(key) as? String)?.ifEmpty { null }

    /** Splits an external-storage document ID into its volume label (null for internal) and relative path. */
    fun recordedPlace(doc: String): Pair<String?, String>? {
        val volume = doc.substringBefore(':', "")
        val path = doc.substringAfter(':', "")
        return when {
            volume == "primary" -> null to path
            volume == "home" -> null to (if (path.isEmpty()) "Documents" else "Documents/$path")
            VOLUME.matches(volume) -> volume to path
            else -> null
        }
    }

    /** Parses every valid [GameCopy] entry from a persisted record JSON object. */
    fun parseCopies(root: JSONObject): List<GameCopy> {
        val list = root.optJSONArray("copies") ?: return emptyList()
        return (0 until list.length()).mapNotNull { index ->
            val o = list.optJSONObject(index) ?: return@mapNotNull null
            runCatching {
                val members = o.optJSONArray("members")?.let { array ->
                    (0 until array.length()).map { at ->
                        val m = array.getJSONObject(at)
                        CopyFile(
                            m.getString("sourceDoc"), m.getString("copyDoc"), m.getLong("size"),
                            m.getLong("modified"), m.getString("sha256"),
                        )
                    }
                }.orEmpty()
                GameCopy(
                    o.getString("gameId"), o.optString("title"), o.getString("sourceTree"), o.getString("sourceDoc"),
                    o.getLong("size"), o.getLong("modified"), o.getString("sha256"), o.getString("copyTree"),
                    o.getString("copyDoc"), o.getLong("lastUsed"), o.optBoolean("pinned"), members,
                )
            }.getOrNull()
        }
    }

    /** Appends [copy] into the `"copies"` array of [root]. */
    fun appendCopy(root: JSONObject, copy: GameCopy) {
        val list = root.optJSONArray("copies") ?: JSONArray().also { root.put("copies", it) }
        val members = JSONArray()
        copy.members.forEach { m ->
            members.put(
                JSONObject().put("sourceDoc", m.sourceDoc).put("copyDoc", m.copyDoc).put("size", m.size)
                    .put("modified", m.modified).put("sha256", m.sha256),
            )
        }
        list.put(
            JSONObject().put("gameId", copy.gameId).put("title", copy.title).put("sourceTree", copy.sourceTree)
                .put("sourceDoc", copy.sourceDoc).put("size", copy.size).put("modified", copy.modified)
                .put("sha256", copy.sha256).put("copyTree", copy.copyTree).put("copyDoc", copy.copyDoc)
                .put("lastUsed", copy.lastUsed).put("pinned", copy.pinned).put("members", members),
        )
    }

    /**
     * Companion files required beside a CloneCD `.ccd`, Alcohol `.mds`, or cdrdao `.toc` image,
     * rejecting path traversal and bounded to at most 64 entries.
     */
    fun companions(name: String, toc: ByteArray?): List<Pair<String, Boolean>>? {
        val base = name.substringBeforeLast('.')
        return when (name.substringAfterLast('.', "").lowercase()) {
            "ccd" -> listOf("$base.img" to true, "$base.sub" to false)
            "mds" -> listOf("$base.mdf" to true)
            "toc" -> {
                val text = toc?.toString(Charsets.UTF_8) ?: return null
                val files = text.lineSequence().mapNotNull { TOC_FILE.find(it)?.groupValues?.get(1) }
                    .distinct().toList()
                if (files.isEmpty() || files.size > 64) return null
                if (files.any { it.contains('/') || it.contains('\\') || it == "." || it == ".." || it.isBlank() }) {
                    return null
                }
                files.map { it to true }
            }
            else -> null
        }
    }
}
