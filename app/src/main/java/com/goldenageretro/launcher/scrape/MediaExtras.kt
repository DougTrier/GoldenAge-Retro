/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import com.goldenageretro.launcher.backup.BackupFileWrites
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.io.File
import java.io.IOException

/**
 * Video previews and manuals (IMP-26.02): optional and off by default. Their one qualified source is the person's own
 * ScreenScraper account, the same as the artwork; they are downloaded only while this is on, only when chosen, and only
 * while the stored videos and manuals stay within [BUDGET_BYTES] (RESOURCE-EFFICIENCY.md: large optional media only on
 * explicit request). Turning it off downloads nothing more and deletes nothing already kept. Media another front-end
 * left in the person's own folders is theirs and is shown as before.
 */
internal object MediaExtras {
    val KINDS = setOf(MediaKind.VIDEO, MediaKind.MANUAL)

    /** The proposed share of storage for downloaded videos and manuals together, until qualified (IMP-14.01). */
    const val BUDGET_BYTES = 2L * 1024 * 1024 * 1024

    private val lock = Any()
    @Volatile private var on: Boolean? = null
    private var used: Long? = null

    private fun file(context: Context) = KeptAtomicFile(File(context.applicationContext.filesDir, "media-extras"))

    fun on(context: Context): Boolean = on ?: synchronized(lock) {
        on ?: (try { String(file(context).readFully(), Charsets.UTF_8).trim() == "1" } catch (_: IOException) { false }).also { on = it }
    }

    /** Keeps the switch; true once it is on disk. */
    fun set(context: Context, value: Boolean): Boolean =
        BackupFileWrites.changing {
            synchronized(lock) {
                val target = file(context)
                val stream = try { target.startWrite() } catch (_: IOException) { return@changing false }
                try {
                    stream.write((if (value) "1" else "0").toByteArray(Charsets.UTF_8))
                    target.finishWrite(stream); on = value; true
                } catch (_: IOException) { target.failWrite(stream); false }
            }
        }

    /** [kinds] without videos and manuals while this is off. */
    fun allowed(context: Context, kinds: Set<MediaKind>): Set<MediaKind> = if (on(context)) kinds else kinds - KINDS

    /** Whether [incoming] more bytes of video or manual still fit the budget; counted once per run, then kept current. */
    fun fits(context: Context, incoming: Long): Boolean = synchronized(lock) {
        val now = used ?: measure(context).also { used = it }
        now + incoming <= BUDGET_BYTES
    }

    /** Records [bytes] of video or manual just kept. */
    fun kept(bytes: Long) = synchronized(lock) { used = used?.plus(bytes) }

    /** Forgets the counted total after videos and manuals were removed, so it is measured again. */
    fun forget() = synchronized(lock) { used = null }

    private fun measure(context: Context): Long {
        val root = File(context.applicationContext.filesDir, "scraped")
        var total = 0L
        root.listFiles()?.forEach { folder ->
            KINDS.forEach { kind -> File(folder, kind.name.lowercase()).takeIf { it.isFile }?.let { total += it.length() } }
        }
        return total
    }
}

/** The switch on the ScreenScraper page: Video previews and manuals, off until turned on. */
@Composable
internal fun MediaExtrasSwitch(theme: Theme) {
    val context = LocalContext.current.applicationContext
    var on by remember { mutableStateOf(MediaExtras.on(context)) }
    var notSaved by remember { mutableStateOf(false) }
    val state = stringResource(if (on) R.string.panels_on else R.string.panels_off)
    Action("${stringResource(R.string.extras_title)}: $state", theme, compact = true) {
        if (MediaExtras.set(context, !on)) { on = !on; notSaved = false } else notSaved = true
    }
    Copy(stringResource(R.string.extras_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
    if (notSaved) Copy(stringResource(R.string.panels_not_saved), theme, MetricRole.CAPTION, ColorRole.ACCENT)
}
