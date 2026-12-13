/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.goldenageretro.persistence.StorageFolderBrowser
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One directory-dispatch boundary for every consumer (INV-375). File pickers remain separate. */
internal fun folderPickerComponent(context: Context, request: Intent): ComponentName? =
    context.packageManager.queryIntentActivities(request, PackageManager.MATCH_DEFAULT_ONLY or PackageManager.GET_META_DATA)
        .firstOrNull { match ->
            val activity = match.activityInfo
            activity != null && functionalFolderPicker(activity.name, activity.metaData?.getBoolean("com.android.tv.stub") == true,
                activity.enabled && activity.applicationInfo.enabled, activity.exported, activity.permission.isNullOrEmpty())
        }?.activityInfo?.let { ComponentName(it.packageName, it.name) }

/** A returned URI is evidence only after Android confirms the required access and an actual directory. */
internal fun accessiblePickedTree(context: Context, result: Intent, writable: Boolean): Boolean = try {
    val uri = result.data
    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or if (writable) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
    uri != null && uri.scheme == "content" && uri.query == null && uri.fragment == null &&
        uri.pathSegments.size == 2 && uri.pathSegments.first() == "tree" &&
        context.checkUriPermission(uri, Process.myPid(), Process.myUid(), flags) == PackageManager.PERMISSION_GRANTED &&
        context.contentResolver.query(DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri)),
            arrayOf(DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use {
                it.moveToFirst() && it.getString(0) == DocumentsContract.Document.MIME_TYPE_DIR
            } == true
} catch (_: RuntimeException) { false }

/** Consumer admission owns durability; cancellation never calls it. Only this service launches directory intents. */
@Composable
internal fun rememberFolderSelection(theme: Theme, browser: StorageFolderBrowser, writable: Boolean = false,
    cancel: () -> Unit = {}, resolve: ((Intent) -> ComponentName?)? = null, initialUri: android.net.Uri? = null, note: String? = null,
    rejectedSelection: () -> Unit = {}, coreFolder: Boolean = false, useAppBrowser: Boolean = false,
    systemOnly: Boolean = false, accept: suspend (Intent) -> Boolean): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val admission by rememberUpdatedState(accept)
    val cancelled by rememberUpdatedState(cancel)
    val rejection by rememberUpdatedState(rejectedSelection)
    var fallback by remember { mutableStateOf<FolderPickerRoute?>(null) }
    var pending by remember { mutableStateOf(false) }
    var rejected by remember { mutableStateOf(false) }
    val lifetime = remember { booleanArrayOf(true) }
    DisposableEffect(Unit) { onDispose { lifetime[0] = false } }
    suspend fun admit(result: Intent, system: Boolean): Boolean {
        if (!lifetime[0]) return false
        return try {
            if (system && !withContext(Dispatchers.IO) { accessiblePickedTree(context, result, writable) }) false
            else if (lifetime[0]) admission(result) else false
        } catch (failure: CancellationException) { throw failure }
        catch (_: Exception) { false }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (pending && lifetime[0]) {
            if (result.resultCode != Activity.RESULT_OK) { pending = false; cancelled() }
            else scope.launch {
                try {
                    rejected = result.data?.let { !admit(it, true) } ?: true
                    if (rejected && lifetime[0]) rejection()
                }
                finally { pending = false }
            }
        }
    }
    if (rejected) Copy(stringResource(R.string.storage_selection_rejected), theme, color = ColorRole.ACCENT)
    fallback?.let { reason ->
        StorageFolderSheet(theme, browser, reason, choose = { folder ->
            val selected = browser.selection(folder)
            val kept = selected != null && admit(selected, false)
            if (kept) { fallback = null; pending = false }
            kept
        }, cancel = { fallback = null; pending = false; cancelled() }, writable = writable, note = note, coreFolder = coreFolder)
    }
    return {
        if (!pending && lifetime[0]) {
            rejected = false; pending = true
            val request = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION or
                if (writable) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
            initialUri?.let { request.putExtra(DocumentsContract.EXTRA_INITIAL_URI, it) }
            val route = if (useAppBrowser) FolderPickerRoute.App else chooseFolderPicker(resolve = {
                resolve?.invoke(request) ?: if (resolve == null) folderPickerComponent(context, request) else null
            },
                launch = { picker.launch(request.setComponent(it)) })
            if (route != FolderPickerRoute.System) {
                // Guided per-drive scans require a real SAF tree. Never escalate to special access.
                if (systemOnly) {
                    pending = false
                    rejection()
                } else fallback = route
            }
        }
    }
}
