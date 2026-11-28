/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import org.json.JSONArray
import org.json.JSONObject

/** Receipt value held exclusively under Appearance's lock; it has no file, thread or write authority. */
internal class ThemeWorkspaceJournal {
    var envelope: Any? = null
        private set
    var ready = false
        private set
    var fault: Any? = null
        private set
    val problem: Boolean get() = fault != null
    private var receipt: ThemeWorkspaceReceipt? = null
    val tags = ArrayDeque<Boolean>()
    private var originalTags: Any? = null
    private var validTags = true
    private var originalPictures: Any? = null
    private var validPictures = true
    var pictures: ThemePictureRestores = ThemePictureRestores.EMPTY


    fun clear(ready: Boolean = false, historySize: Int = 0) {
        receipt = null; envelope = null; this.ready = ready
        tags.clear(); repeat(historySize) { tags.addLast(false) }
        originalTags = null; validTags = true; fault = null
        originalPictures = null; validPictures = true; pictures = ThemePictureRestores.EMPTY
    }

    fun load(json: JSONObject, revision: Long, historySize: Int) = load(json, revision, historySize, false)

    fun load(json: JSONObject, revision: Long, historySize: Int, damagedHistory: Boolean) {
        envelope = json.opt("workspaceReceipt").takeUnless { it === JSONObject.NULL }
        receipt = ThemeWorkspaceReceipt.read(envelope as? JSONObject, revision)
        originalTags = json.opt("workspaceHistory").takeUnless { it === JSONObject.NULL }
        val saved = originalTags as? JSONArray
        validTags = validHistory(originalTags, historySize, damagedHistory)
        tags.clear()
        repeat(historySize) { tags.addLast(validTags && saved?.opt(it) == true) }
        val validReceipt = envelope == null || receipt != null
        originalPictures = json.opt("workspacePictures").takeUnless { it === JSONObject.NULL }
        val restored = (originalPictures as? JSONObject)?.let(ThemePictureRestores::read)
        validPictures = originalPictures == null || restored != null
        pictures = restored ?: ThemePictureRestores.EMPTY
        val previousFault = json.opt("workspaceFault").takeUnless { it === JSONObject.NULL || it == false }
        val healthy = validReceipt && validTags && validPictures
        fault = previousFault ?: if (healthy) null else true
        ready = json.optInt("schema") == 1 && healthy && fault == null
    }

    private fun validHistory(saved: Any?, size: Int, damaged: Boolean): Boolean =
        !damaged && when (saved) {
            null -> true
            is JSONArray -> saved.length() == size && (0 until size).all { saved.opt(it) is Boolean }
            else -> false
        }

    fun historyEnvelope(): Any? = when {
        !validTags -> originalTags
        tags.any { it } -> JSONArray(tags.toList())
        else -> null
    }

    fun picturesEnvelope(): Any? = if (validPictures) pictures.json() else originalPictures

    fun admission(command: ThemeWorkspaceCommand, state: ThemeWorkspaceState): ThemeWorkspaceOutcome? = when {
        ThemeWorkspaceCommand.read(command.json()) != command -> ThemeWorkspaceOutcome("refused", state)
        receipt?.command?.id == command.id -> {
            val same = receipt?.command == command
            ThemeWorkspaceOutcome(if (same) "saved" else "conflict", state, same)
        }
        command.expected != state.revision -> ThemeWorkspaceOutcome("conflict", state)
        state.revision == Long.MAX_VALUE -> ThemeWorkspaceOutcome("refused", state)
        command.action == "undo" && !state.canUndo -> ThemeWorkspaceOutcome("nothingToUndo", state)
        else -> null
    }

    fun stage(command: ThemeWorkspaceCommand, revision: Long): ThemeWorkspaceCheckpoint {
        val before = ThemeWorkspaceCheckpoint(receipt, envelope, pictures)
        receipt = ThemeWorkspaceReceipt(command, revision)
        envelope = receipt?.json()
        return before
    }

    fun rollback(before: ThemeWorkspaceCheckpoint) {
        receipt = before.receipt; envelope = before.envelope; pictures = before.pictures
    }
}

internal data class ThemeWorkspaceCheckpoint(val receipt: ThemeWorkspaceReceipt?, val envelope: Any?,
    val pictures: ThemePictureRestores)

/** Pure candidate composition; the Appearance owner supplies its validator and performs the sole publication. */
internal fun workspaceCandidate(current: Look, changes: Map<String, String?>,
    refused: (Look) -> Set<String>): Look? {
    var next = current
    for ((key, value) in changes) {
        val candidate = if (key == IconDependency984.KEY) workspaceIconCandidate(next, value)
            else next.copy(overrides = if (value == null) next.overrides - key else next.overrides + (key to value))
        next = candidate?.let { LookParts955.localEdit(next, it, key) } ?: return null
    }
    val rejected = refused(next)
    val invalid = changes.any { (key, value) -> value != null && key in rejected }
    return next.takeUnless { "package-size" in rejected || invalid }
}

/** Explicit own icons remain a typed dependency so legacy selection cannot reappear after reload. */
private fun workspaceIconCandidate(current: Look, value: String?): Look? =
    if (value.isNullOrEmpty() || IconDependency984.valid(value))
        current.copy(iconDependency = IconDependency984(value?.takeIf { it.isNotEmpty() })) else null
