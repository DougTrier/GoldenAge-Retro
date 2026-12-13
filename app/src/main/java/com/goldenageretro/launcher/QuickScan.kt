/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.provider.DocumentsContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.setup.DeviceStorageProbe
import com.goldenageretro.persistence.AndroidStorageFolderBrowser
import com.goldenageretro.persistence.LibraryFolderReadiness
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryFolderSelectionResult
import com.goldenageretro.persistence.LibraryFolderState
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal class QuickScan(val folders: LibraryFolderSelection, val plan: QuickScanPlan = QuickScanPlan())
internal val LocalQuickScan = staticCompositionLocalOf<QuickScan?> { null }

/** Keep the picker registration outside the empty grid. Saving the first tree can replace the grid. */
@Composable
internal fun rememberQuickScan(theme: Theme, folders: LibraryFolderSelection?): QuickScan? {
    if (folders == null) return null
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val quick = remember(folders) { QuickScan(folders) }
    val plan = quick.plan
    val request = plan.pick ?: return quick
    key(request) {
        val browser = remember(context) { AndroidStorageFolderBrowser(context) }
        val initial = DocumentsContract.buildDocumentUri(DeviceStorageProbe.EXTERNAL_STORAGE_AUTHORITY,
            request.drive.documentId)
        val pick = rememberFolderSelection(theme, browser, initialUri = initial, systemOnly = true,
            cancel = { plan.cancel(request, rejected = false) },
            rejectedSelection = { plan.cancel(request, rejected = true) },
        ) { result ->
            val tree = result.data ?: return@rememberFolderSelection false
            if (tree.scheme != "content" || tree.authority != DeviceStorageProbe.EXTERNAL_STORAGE_AUTHORITY ||
                !DocumentsContract.isTreeUri(tree) || tree.pathSegments.size != 2 ||
                !plan.claim(request, DocumentsContract.getTreeDocumentId(tree))) return@rememberFolderSelection false
            if (!quick.matches(context, request.approved) || ScanSession.owner != null ||
                folders.accept(result) != LibraryFolderSelectionResult.Ready(reconnected = false)
            ) return@rememberFolderSelection false

            lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
            val uri = tree.toString()
            if (!quick.matches(context, request.approved + uri) || ScanSession.owner != null ||
                lifecycle.currentState != Lifecycle.State.RESUMED) return@rememberFolderSelection false
            plan.accepted(request, uri) { ScanSession.start(context, fresh = false) }
            true
        }
        LaunchedEffect(request) {
            lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
            if (plan.pick === request && ScanSession.owner == null) pick()
            else plan.cancel(request, rejected = true)
        }
    }
    return quick
}

// Count alone cannot detect replacement, a revoked first grant, or a change to selected subfolders.
internal suspend fun QuickScan.matches(context: Context, approved: Set<String>): Boolean =
    withContext(Dispatchers.IO) {
        if (approved.isEmpty()) return@withContext folders.readiness() == LibraryFolderReadiness.NoFolders
        if (folders.readiness() != LibraryFolderReadiness.Ready(approved.size)) return@withContext false
        val roots = folders.folders()
        roots.size == approved.size && roots.all { it.state == LibraryFolderState.Active && it.chosenFolders == 0 } &&
            roots.map { it.location }.toSet() == approved &&
            context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }
                .map { it.uri.toString() }.containsAll(approved)
    }
