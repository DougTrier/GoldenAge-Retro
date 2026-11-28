/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONException
import org.json.JSONObject

/** The four legacy names and one canonical inspection-only operation record; no arbitrary field registry. */
internal object PanelChoiceCodec {
    fun decodePending(raw: String): PendingPanels =
        try {
            val json = com.goldenageretro.launcher.scrape.ScreenScraperJson.parseObject(raw)
            header(json)
            val id = json.opt("id") as? String ?: throw IOException("Missing panel operation")
            if (UUID.fromString(id).toString() != id) throw IOException("Invalid panel operation")
            val value = json.opt("base")
            val base = when {
                json.isNull("base") -> null
                value is String -> value
                else -> throw IOException("Invalid panel basis")
            }
            if (base != null && !base.matches(Regex("[0-9a-f]{64}"))) throw IOException("Invalid panel basis")
            val selected = json.opt("selected") as? String ?: throw IOException("Missing panel intent")
            PendingPanels(id, base, decode(selected)).also {
                if (draftBytes(it) != raw) throw IOException("Noncanonical panel intent")
            }
        } catch (error: JSONException) { throw IOException("Unreadable panel intent", error) }
          catch (error: IllegalArgumentException) { throw IOException("Unreadable panel intent", error) }


    private fun header(json: JSONObject) {
        if (json.keys().asSequence().toSet() != setOf("version", "id", "base", "selected") ||
            json.opt("version") != 1) throw IOException("Unreadable panel intent")
    }

    fun decode(raw: String): Set<LibraryPanel> {
        if (raw.isEmpty()) return emptySet()
        val parts = raw.split(',').map { it.trim() }
        if (parts.size > LibraryPanel.entries.size || parts.distinct().size != parts.size) {
            throw IOException("Unreadable panel choices")
        }
        return parts.map { part -> LibraryPanel.entries.firstOrNull { it.name == part }
            ?: throw IOException("Unknown panel choice") }.toSet()
    }

    fun encode(on: Set<LibraryPanel>): String =
        LibraryPanel.entries.filter { it in on }.joinToString(",") { it.name }
    fun basis(raw: String?): String? = raw?.let {
        MessageDigest.getInstance("SHA-256").digest(it.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and BYTE_MASK) }
    }
    fun draftBytes(operation: PendingPanels): String = JSONObject().put("version", 1)
        .put("id", operation.id).put("base", operation.base ?: JSONObject.NULL)
        .put("selected", encode(operation.selected)).toString()
    private const val BYTE_MASK = 255
}
