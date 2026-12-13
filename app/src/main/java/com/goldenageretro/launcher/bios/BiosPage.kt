/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.bios

import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.launch.RetroArchSystemFolder
import com.goldenageretro.launcher.rememberFolderSelection
import com.goldenageretro.persistence.AndroidStorageFolderBrowser
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibrarySearchInput
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.SharedStorageAccess
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlin.coroutines.cancellation.CancellationException

/** Present files shown per system before "and N more". */
private const val SHOWN = 3

/**
 * BIOS files, in Settings, Library and files (baseline 1051, INV-632; Doug, 2026-10-28): for each system in the person's
 * Library, whether a BIOS file for it was found anywhere on the device's storage, recognised by checksum; files only named
 * like a BIOS are listed apart as not recognised. It only reads, and names files, never where to get one (INV-631). The
 * RetroArch system folder the launch check reads (INV-630) is chosen here too.
 */
@Composable
internal fun BiosPage(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var allowed by remember { mutableStateOf(Environment.isExternalStorageManager()) }
    var inventory by remember { mutableStateOf(BiosInventory()) }
    var library by remember { mutableStateOf<List<Pair<String, Long>>?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var scanFailed by remember { mutableStateOf(false) }
    var looked by remember { mutableIntStateOf(0) }
    var showUnrecognised by remember { mutableStateOf(false) }
    var folder by remember { mutableStateOf<String?>(null) }
    var folderSaid by remember { mutableStateOf<Int?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    // Access is asked for in Android's own settings: read again each time the page is shown.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { allowed = Environment.isExternalStorageManager() }
    }
    LaunchedEffect(refresh) {
        val (previous, chosen, groups) = withContext(Dispatchers.IO) {
            try {
                BiosCatalog.load(context)
            } catch (_: IOException) {
                // A fresh scan retries loading the table before it can replace the saved inventory.
            }
            val systems = (LibrarySearchInput.platforms(context) as? LibraryPlatformRead.Ready)?.groups
                ?.mapNotNull { g -> g.platformId?.let { it to g.games } }
            Triple(BiosScanStore.read(context), RetroArchSystemFolder.folder(context), systems)
        }
        inventory = inventory.withStored(previous)
        folder = chosen
        library = groups
    }
    // Android's own access screen, opened from this activity as the folder sheet does; its answer is read on return.
    val access = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        allowed = Environment.isExternalStorageManager()
    }
    val browser = remember { AndroidStorageFolderBrowser(context) }
    val pickFolder = rememberFolderSelection(theme, browser, initialUri = RetroArchSystemFolder.initialUri) { picked ->
        val kept = withContext(Dispatchers.IO) {
            picked.data?.let { RetroArchSystemFolder.set(context, it) } ?: false
        }
        folderSaid = if (kept) R.string.bios1050_folder_kept else R.string.bios1050_folder_refused
        refresh++
        kept
    }
    fun scan() {
        if (scanning) return
        scanning = true
        scanFailed = false
        looked = 0
        scope.launch {
            try {
                inventory = withContext(Dispatchers.IO) {
                    BiosCatalog.load(context)
                    val roots = SharedStorageAccess.locations(context).map { it.directory }
                    val active = currentCoroutineContext()
                    BiosScan.scanAndSave(roots, BiosCatalog, { active.isActive }, { looked = it }) { result ->
                        BiosScanStore.write(context, result) { active.ensureActive() }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                scanFailed = true
                allowed = Environment.isExternalStorageManager()
            } finally {
                scanning = false
            }
        }
    }
    val result = inventory.result
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Panel(theme) {
            Copy(stringResource(R.string.bios1051_title), theme, MetricRole.HEAD, ColorRole.ACCENT)
            Copy(stringResource(R.string.bios1051_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
            if (!allowed) {
                Copy(stringResource(R.string.bios1051_needs_access), theme, color = ColorRole.ACCENT)
                Action(stringResource(R.string.bios1051_allow), theme) {
                    SharedStorageAccess.request(context)?.let { runCatching { access.launch(it) } }
                }
            } else {
                Action(stringResource(if (result == null) R.string.bios1051_scan else R.string.bios1051_scan_again), theme,
                    primary = true) { scan() }
            }
            when {
                scanning -> Copy(stringResource(R.string.bios1051_scanning, looked), theme, MetricRole.CAPTION, ColorRole.MUTED)
                result != null -> result.let { r ->
                    Copy(stringResource(if (r.complete) R.string.bios1051_last_scan else R.string.bios1051_last_scan_partial,
                        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(r.at)), r.files),
                        theme, MetricRole.CAPTION, ColorRole.MUTED)
                }
            }
            if (scanFailed) {
                Copy(stringResource(R.string.bios1051_scan_failed), theme, MetricRole.CAPTION, ColorRole.ACCENT)
            }
            if (!inventory.saved) {
                Copy(stringResource(R.string.bios1051_not_saved), theme, MetricRole.CAPTION, ColorRole.ACCENT)
            }
        }
        val shown = result
        val systems = library
        if (shown != null && systems != null) {
            val rows = BiosStatus.rows(systems, shown, BiosCatalog.platforms)
            Panel(theme) {
                Copy(stringResource(R.string.bios1051_systems), theme, MetricRole.HEAD, ColorRole.ACCENT)
                if (rows.isEmpty()) Copy(stringResource(R.string.bios1051_no_systems), theme, MetricRole.CAPTION, ColorRole.MUTED)
                rows.forEach { row ->
                    Copy(SearchLibrary.systemName(row.platformId), theme, weight = 600)
                    if (row.present.isEmpty()) {
                        val message = if (shown.complete) R.string.bios1051_not_found else R.string.bios1051_not_checked
                        Copy(stringResource(message), theme, MetricRole.CAPTION, ColorRole.ACCENT)
                    } else {
                        row.present.take(SHOWN).forEach { f ->
                            Copy(stringResource(R.string.bios1051_present, f.name, f.path.substringBeforeLast('/')), theme,
                                MetricRole.CAPTION)
                        }
                        if (row.present.size > SHOWN) {
                            Copy(stringResource(R.string.bios1051_more, row.present.size - SHOWN), theme, MetricRole.CAPTION,
                                ColorRole.MUTED)
                        }
                    }
                }
                Copy(stringResource(R.string.bios1051_other_systems), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
            val unrecognised = BiosStatus.unrecognised(shown)
            if (unrecognised.isNotEmpty()) Panel(theme) {
                Copy(stringResource(R.string.bios1051_unrecognised, unrecognised.size), theme)
                Action(stringResource(if (showUnrecognised) R.string.bios1051_hide else R.string.bios1051_show), theme) {
                    showUnrecognised = !showUnrecognised
                }
                if (showUnrecognised) unrecognised.forEach { f ->
                    Copy(stringResource(R.string.bios1051_present, f.name, f.path.substringBeforeLast('/')), theme, MetricRole.CAPTION)
                }
            }
        }
        Panel(theme) {
            Copy(stringResource(R.string.bios1050_title), theme, MetricRole.HEAD, ColorRole.ACCENT)
            Copy(stringResource(R.string.bios1050_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
            val chosen = folder?.let(RetroArchSystemFolder::shown)
            Copy(chosen?.let { stringResource(R.string.bios1050_folder, it) } ?: stringResource(R.string.bios1050_folder_none), theme)
            Action(stringResource(R.string.bios1050_choose), theme) { pickFolder() }
            folderSaid?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
        }
    }
}
