/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.launcher.setup.DetectedFolderCandidate

/** One explicit Library action. Only the current picker can advance the plan, on the main thread.
 * No grant, picker continuation or start request survives leaving the Library or process recreation.
 */
internal class QuickScanPlan {
    class Pick(val remaining: List<DetectedFolderCandidate>, val approved: Set<String> = emptySet()) {
        val drive get() = remaining.first()
    }

    var pick by mutableStateOf<Pick?>(null)
        private set
    var retry by mutableStateOf<Pick?>(null)
        private set
    var token by mutableStateOf<String?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    private var saving: Pick? = null

    fun begin(drives: List<DetectedFolderCandidate>) {
        if (pick != null || token != null || retry != null || drives.size !in 1..2 ||
            drives.distinctBy { it.volumeId.lowercase() }.size != drives.size) return
        failed = false
        pick = Pick(drives.toList())
    }

    fun resume() {
        val previous = retry ?: return
        retry = null
        failed = false
        pick = Pick(previous.remaining, previous.approved)
    }

    fun cancel(request: Pick, rejected: Boolean) {
        if (pick !== request) return
        saving = null
        pick = null
        if (request.approved.isNotEmpty()) retry = request
        failed = rejected
    }

    fun claim(request: Pick, documentId: String): Boolean {
        if (pick !== request || saving != null ||
            !documentId.substringBefore(':').equals(request.drive.volumeId, ignoreCase = true)) return false
        val path = documentId.substringAfter(':', "")
        if ('\\' in path || '\u0000' in path ||
            path.split('/').any { it.isBlank() || it == "." || it == ".." }) return false
        saving = request
        return true
    }

    /** Called only after matching all durable, active roots and resuming the activity. */
    fun accepted(request: Pick, uri: String, start: () -> String?) {
        if (saving !== request || pick !== request) return
        saving = null
        pick = null
        if (request.remaining.size > 1) {
            pick = Pick(request.remaining.drop(1), request.approved + uri)
        } else {
            token = try { start() } catch (_: IllegalStateException) { null } catch (_: SecurityException) { null }
            failed = token == null
        }
    }
}
