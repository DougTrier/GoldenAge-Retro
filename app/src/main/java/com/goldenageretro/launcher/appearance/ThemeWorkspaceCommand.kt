/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import com.goldenageretro.theme.ThemeElement
import org.json.JSONObject

/** One bounded theme operation; no paths, authorization, input events or executable theme data. */
internal data class ThemeWorkspaceCommand(val id: String, val expected: Long, val action: String,
    val key: String? = null, val value: String? = null) {
    fun json(): JSONObject = JSONObject().put("id", id).put("revision", expected).put("action", action).also {
        if (action != "undo") it.put("key", key).put("value", value ?: JSONObject.NULL)
    }

    fun changes(): Map<String, String?> {
        val target = key ?: return emptyMap()
        val edits = linkedMapOf(target to value)
        if (action == "match") {
            val property = target.removePrefix("all.")
            ThemeElement.entries.forEach { edits["el.${it.key}.$property"] = null }
        }
        return edits
    }

    companion object {
        const val MAX_BYTES = 512
        private const val MAX_KEY = 64
        private const val MAX_VALUE = 128
        private val ID = Regex("[0-9a-f]{32}")
        private val HEADER = setOf("action", "id", "revision")
        private val PROPERTY = HEADER + setOf("key", "value")

        fun read(body: JSONObject?): ThemeWorkspaceCommand? = body
            ?.takeIf { it.toString().toByteArray(Charsets.UTF_8).size <= MAX_BYTES }?.let(::readBounded)

        private fun readBounded(body: JSONObject): ThemeWorkspaceCommand? {
            val (id, expected) = identity(body) ?: return null
            return when (val action = body.opt("action") as? String) {
                "undo" -> body.takeIf { it.keys().asSequence().toSet() == HEADER }
                    ?.let { ThemeWorkspaceCommand(id, expected, "undo") }
                "set", "match" -> property(body, id, expected, action)
                "picture", "restore", "pictureDefault" -> picture(body, id, expected, action)
                "name" -> name(body, id, expected)
                "look", "try", "keep", "cancel" -> selection(body, id, expected, action)
                else -> null
            }
        }

        private fun selection(body: JSONObject, id: String, expected: Long, action: String): ThemeWorkspaceCommand? {
            val key = if (action in setOf("keep", "cancel")) "trial" else "look"
            return body.takeIf {
                it.keys().asSequence().toSet() == PROPERTY && it.opt("key") == key &&
                    (it.opt("value") as? String)?.let(ID::matches) == true
            }?.let { ThemeWorkspaceCommand(id, expected, action, key, it.getString("value")) }
        }

        private fun name(body: JSONObject, id: String, expected: Long): ThemeWorkspaceCommand? = body.takeIf {
            it.keys().asSequence().toSet() == PROPERTY &&
                (it.opt("key") == "look" || (it.opt("key") as? String)?.let(ID::matches) == true) &&
                ThemeLookNaming.acceptedName(it.opt("value") as? String) != null
        }?.let { ThemeWorkspaceCommand(id, expected, "name", it.getString("key"), it.getString("value")) }

        private fun identity(body: JSONObject): Pair<String, Long>? =
            (body.opt("id") as? String)?.takeIf(ID::matches)?.let { id ->
                workspaceInteger(body.opt("revision"))?.takeIf { it >= 0 }?.let { id to it }
            }

        private fun picture(body: JSONObject, id: String, expected: Long, action: String): ThemeWorkspaceCommand? {
            val key = body.opt("key") as? String
            val value = body.opt("value") as? String
            if (key == null) return null
            val valid = when (action) {
                "pictureDefault" -> body.opt("value") === JSONObject.NULL
                "picture" -> value?.let(ThemePictureTargets.hash::matches) == true
                else -> value?.let(ThemePictureTargets.identity::matches) == true
            }
            return if (valid && key in ThemePictureTargets.keys && body.keys().asSequence().toSet() == PROPERTY)
                ThemeWorkspaceCommand(id, expected, action, key, value) else null
        }

        private fun property(body: JSONObject, id: String, expected: Long, action: String): ThemeWorkspaceCommand? {
            val key = (body.opt("key") as? String)?.takeIf {
                it.length <= MAX_KEY && ThemeWorkspaceCatalog.accepts(it)
            } ?: return null
            val raw = body.opt("value")
            val validValue = raw === JSONObject.NULL || raw is String && if (key == IconDependency984.KEY) {
                raw.isEmpty() || IconDependency984.valid(raw)
            } else raw.length <= MAX_VALUE
            val validMatch = action != "match" || key.startsWith("all.") && raw is String
            val shape = body.keys().asSequence().toSet() == PROPERTY
            return if (shape && validValue && validMatch) {
                ThemeWorkspaceCommand(id, expected, action, key, raw as? String)
            } else null
        }
    }
}

internal data class ThemeWorkspaceReceipt(val command: ThemeWorkspaceCommand, val revision: Long) {
    fun json(): JSONObject = JSONObject().put("command", command.json()).put("revision", revision)

    companion object {
        fun read(body: JSONObject?, current: Long): ThemeWorkspaceReceipt? = body
            ?.takeIf { it.keys().asSequence().toSet() == setOf("command", "revision") }?.let {
                val command = ThemeWorkspaceCommand.read(it.optJSONObject("command"))
                val revision = workspaceInteger(it.opt("revision"))
                if (command != null && revision != null) receipt(command, revision, current) else null
            }

        private fun receipt(command: ThemeWorkspaceCommand, revision: Long, current: Long): ThemeWorkspaceReceipt? {
            if (command.action in setOf("try", "cancel")) return null
            val next = command.action != "name" && command.expected < Long.MAX_VALUE && revision == command.expected + 1
            val unchanged = command.action != "undo" && revision == command.expected
            return if (revision in 0..current && (next || unchanged)) ThemeWorkspaceReceipt(command, revision) else null
        }
    }
}

internal data class ThemeWorkspaceState(val revision: Long, val look: Look, val undoDepth: Int,
    val pictures: ThemePictureRestores = ThemePictureRestores.EMPTY,
    val named: List<NamedLook> = emptyList(), val savedLooksAvailable: Boolean = true,
    val trial: ThemeTrialInfo? = null) {
    val canUndo: Boolean get() = undoDepth > 0 && trial == null
}

internal data class ThemeWorkspaceOutcome(val status: String, val state: ThemeWorkspaceState?,
    val replayed: Boolean = false)

private fun workspaceInteger(value: Any?): Long? =
    (value as? Number)?.takeIf { it is Long || it is Int }?.toLong()
