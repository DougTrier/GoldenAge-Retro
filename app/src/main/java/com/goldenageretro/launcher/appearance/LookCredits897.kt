/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import org.json.JSONException
import org.json.JSONObject

/** Imported attribution belongs to the durable composition, independent of editable export drafts. */
internal data class LookCredits897(val author: String, val credits: String) {
    init {
        require(author.length <= MAX_AUTHOR && credits.length <= MAX_CREDITS)
    }

    fun toJson(): JSONObject = JSONObject().put("author", author).put("credits", credits)

    companion object {
        private const val MAX_AUTHOR = 64
        private const val MAX_CREDITS = 2_000

        fun fromPackage(json: JSONObject): LookCredits897 =
            LookCredits897(text(json, "author", MAX_AUTHOR), text(json, "credits", MAX_CREDITS))

        fun fromLook(json: JSONObject): LookCredits897? {
            if (!json.has("sourceCredits")) return null
            val source = json.getJSONObject("sourceCredits")
            if (source.keys().asSequence().toSet() != setOf("author", "credits")) {
                throw JSONException("Unsupported source attribution")
            }
            return fromPackage(source)
        }

        private fun text(json: JSONObject, key: String, limit: Int): String {
            if (!json.has(key)) return ""
            val raw = json.get(key)
            if (raw !is String || raw.length > limit) throw JSONException("Invalid source attribution: $key")
            return raw
        }

        /** Never trim inherited text to make room for new notes; failure precedes MediaStore insertion. */
        fun forExport(source: LookCredits897?, author: String, notes: String): LookCredits897? {
            if (source == null) return LookCredits897(author.take(MAX_AUTHOR), notes.take(MAX_CREDITS))
            val outgoingAuthor = author.take(MAX_AUTHOR).ifBlank { source.author }
            val parts = ArrayList<String>()
            if (source.credits.isNotEmpty()) parts += source.credits
            if (source.author.isNotBlank() && source.author != outgoingAuthor) {
                parts += "Source author: ${source.author}"
            }
            if (notes.isNotEmpty() && notes != source.credits) parts += notes
            val protected = parts.joinToString("\n\n")
            return if (protected.length <= MAX_CREDITS) LookCredits897(outgoingAuthor, protected) else null
        }
    }
}
