/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.core.net.toUri
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.launch.RetroArchCoreAccess
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import com.goldenageretro.launcher.launch.RetroArchCoreAccessResult
import com.goldenageretro.persistence.StorageBrowserFolder
import com.goldenageretro.persistence.StorageBrowserPage
import com.goldenageretro.persistence.StorageFolderBrowser
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Core selection never opens private filesystem paths. The fallback can offer only an exact cores tree Android has
 * already persisted for this app. An initial URI, displayed folder or constructed Intent never creates permission.
 * Retention revalidates the installation, directory and genuine read grant before acknowledging it (baseline281).
 */
internal class GrantedCoreFolderBrowser(private val context: Context, private val request: RetroArchCoreAccessRequest) :
    StorageFolderBrowser {
    private val cores = request.dataDir + "/cores"

    override suspend fun locations(): List<StorageBrowserFolder> = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        context.contentResolver.persistedUriPermissions.asSequence().filter { it.isReadPermission }
            .map { it.uri }.filter { uri ->
                uri.scheme == "content" && uri.authority == request.authority && uri.query == null && uri.fragment == null &&
                    uri.pathSegments == listOf("tree", cores) && context.checkUriPermission(uri, Process.myPid(),
                    Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
            }.distinct().take(2).map { uri ->
                StorageBrowserFolder(uri.toString(), cores, request.label, true)
            }.toList()
    }

    // Core files are never selectable directories; no traversal into configurations, saves or sibling folders.
    override suspend fun children(folder: StorageBrowserFolder, offset: Int): StorageBrowserPage = StorageBrowserPage(emptyList(), null)

    override suspend fun selection(folder: StorageBrowserFolder): Intent? {
        val current = locations().singleOrNull { it == folder } ?: return null
        return Intent().setData(current.location.toUri())
    }
}

/**
 * Mounted only after an explicitly admitted chooser action. Disposal retires the result; the live parent retains the
 * game/query/page occurrence independently from the old input/capture authority that picker focus loss retires.
 * Completion only reports access. A new explicit Play-with read is required; no remembered choice or Play is resumed.
 */
@Composable
internal fun CoreAccessSelection(theme: Theme, request: RetroArchCoreAccessRequest, owns: () -> Boolean,
    resolve: ((Intent) -> ComponentName?)? = null, completed: (RetroArchCoreAccessResult?) -> Unit) {
    val context = LocalContext.current
    val access = remember(context) { RetroArchCoreAccess(context) }
    val browser = remember(context, request) { GrantedCoreFolderBrowser(context, request) }
    val currentOwner by rememberUpdatedState(owns)
    val finish by rememberUpdatedState(completed)
    val note = stringResource(R.string.core281_access_note, request.label)
    val select = rememberFolderSelection(theme, browser, resolve = resolve, initialUri = request.initialUri, note = note, coreFolder = true,
        rejectedSelection = { if (currentOwner()) finish(RetroArchCoreAccessResult.Rejected) }, cancel = {
        if (currentOwner()) finish(null)
    }) { result ->
        if (!currentOwner()) false else {
            val retained = access.retain(request, result)
            if (currentOwner()) finish(retained)
            retained == RetroArchCoreAccessResult.Granted
        }
    }
    LaunchedEffect(request) { if (currentOwner()) select() }
}

/** Distinct truthful access outcomes; none establishes installed core bytes, launch success or durable choice. */
internal fun coreAccessMessage(result: RetroArchCoreAccessResult?): Int = when (result) {
    RetroArchCoreAccessResult.Granted -> R.string.core281_access_granted
    RetroArchCoreAccessResult.Rejected -> R.string.core281_access_rejected
    RetroArchCoreAccessResult.Changed -> R.string.core281_access_changed
    RetroArchCoreAccessResult.Unknown -> R.string.core281_access_unknown
    null -> R.string.core281_access_cancelled
}

/** Exact Library view lineage, excluding capture authority which a picker stop must retire. */
internal fun coreAccessView(expected: PlayWithAuthority, live: PlayWithAuthority): Boolean =
    expected.view === live.view && expected.exclusions === live.exclusions && expected.words == live.words &&
        expected.heard == live.heard && expected.scope == live.scope && expected.choice == live.choice &&
        expected.reload == live.reload

internal class LibraryCoreAccess(val sheet: LibraryPlayWithSheet, val request: RetroArchCoreAccessRequest, val viewed: String?)
