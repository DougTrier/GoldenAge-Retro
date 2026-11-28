/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.graphics

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.goldenageretro.hardware.GpuObservation
import com.goldenageretro.hardware.Observed
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** What the page has read: the GPU, the installed emulator builds with their guidance, and the person's reports. */
internal class GraphicsView(val gpu: GpuObservation, val emulators: List<Pair<EmulatorGraphics, EmulatorBuild>>,
    val catalogReadable: Boolean)

/**
 * Settings, Graphics (IMP-04.01 to IMP-04.03; WF-16; decision 17e approved the design). It shows this device's GPU as
 * Goldenage's own process reads it, each installed emulator's build with where its own driver or renderer setting lives
 * and that setting's scope, "Open <emulator>", the person's own results, and a read-only check of a driver package they
 * pick. It writes nothing to any emulator (INV-147, INV-57).
 */
@Composable
internal fun GraphicsPage(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var view by remember { mutableStateOf<GraphicsView?>(null) }
    val reports = remember(context) { GraphicsReports.open(context) }
    val history = remember(context) { GraphicsPackageHistory889.open(context) }
    var savedReports by remember { mutableStateOf<List<GraphicsReport>>(emptyList()) }
    val notices = remember { mutableStateMapOf<String, String>() }
    var packageLine by remember { mutableStateOf<List<String>?>(null) }
    var packageInspectionJob by remember { mutableStateOf<Job?>(null) }
    val resources = context.resources
    LaunchedEffect(context) {
        val previous = withContext(Dispatchers.IO) { history.read() }
        if (packageLine == null) packageLine = historicalPackageLines889(context, previous)
        view = withContext(Dispatchers.IO) {
            val gpu = AndroidGpuReader.read(context)
            val installed = GraphicsGuidance.EMULATORS.mapNotNull { entry ->
                EmulatorBuilds.read(context, entry.packageName)?.let { entry to it }
            }.distinctBy { it.second.packageName }
            GraphicsView(gpu, installed, GraphicsCatalog.read(context) is GraphicsCatalogRead.Read)
        }
        savedReports = withContext(Dispatchers.IO) { reports.read() }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        packageInspectionJob?.cancel()
        val ticket = history.begin()
        packageLine = listOf(resources.getString(R.string.graphics550_package_reading))
        packageInspectionJob = scope.launch {
            packageLine = try {
                inspectAndRemember889(context, uri, history, ticket)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                listOf(resources.getString(R.string.graphics550_package_refused,
                    resources.getString(R.string.graphics550_refused_unreadable)))
            }
        }
    }
    GraphicsPanel869(theme, view, savedReports, notices.toMap(), packageLine,
        onOpen = { build ->
            val intent = GraphicsGuidance.openIntent(context, build.packageName)
            val opened = intent != null && try { context.startActivity(intent); true } catch (_: Exception) { false }
            if (!opened) notices[build.packageName] = resources.getString(R.string.graphics550_open_failed, build.label)
        },
        onReport = { build, result ->
            val renderer = (view?.gpu?.glRenderer as? Observed.Known)?.value
            scope.launch {
                val report = GraphicsReport(build.packageName, build.versionCode, renderer, result,
                    System.currentTimeMillis())
                val saved = withContext(Dispatchers.IO) { reports.add(report) }
                notices[build.packageName] = if (saved) resources.getString(R.string.graphics550_result_saved,
                    resources.getString(resultLabel(result))) else resources.getString(R.string.graphics550_result_not_saved)
                if (saved) savedReports = withContext(Dispatchers.IO) { reports.read() }
            }
        },
        onChoosePackage = {
            picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        })
}

@Composable
internal fun ColumnScope.GpuSection(theme: Theme, gpu: GpuObservation) {
    val unknown = stringResource(R.string.graphics550_unknown)
    fun text(value: Observed<String>) = (value as? Observed.Known)?.value ?: unknown
    Copy(stringResource(R.string.graphics550_gpu_line, text(gpu.glRenderer)), theme, MetricRole.CAPTION, ColorRole.TEXT)
    Copy(stringResource(R.string.graphics550_gl_line, text(gpu.glVersion)), theme, MetricRole.CAPTION, ColorRole.TEXT)
    val vulkan = (gpu.vulkan as? Observed.Known)?.value
    Copy(vulkan?.apiVersion?.let { stringResource(R.string.graphics550_vulkan_line, it) }
        ?: stringResource(R.string.graphics550_vulkan_none), theme, MetricRole.CAPTION, ColorRole.TEXT)
    Copy(stringResource(R.string.graphics550_own_view), theme, MetricRole.CAPTION, ColorRole.MUTED)
}

internal fun resultLabel(result: GraphicsResult): Int = when (result) {
    GraphicsResult.Works -> R.string.graphics550_result_works
    GraphicsResult.VisualProblems -> R.string.graphics550_result_visual
    GraphicsResult.Slower -> R.string.graphics550_result_slower
    GraphicsResult.Crashed -> R.string.graphics550_result_crashed
    GraphicsResult.BlackScreen -> R.string.graphics550_result_black
}

/** Inspects the picked package read-only and returns the lines to show (IMP-04.01). */
internal fun inspectPicked(context: android.content.Context, uri: Uri, onValidHash: (String) -> Unit = {},
    ensureActive: () -> Unit): List<String> {
    val resources = context.resources
    fun refused(reason: Int) = listOf(resources.getString(R.string.graphics550_package_refused, resources.getString(reason)))
    val bytes = when (val opening = PickedPackageBytes.openChecked(context, uri)) {
        is PickedPackageBytes.Opening.Ready -> opening.bytes
        is PickedPackageBytes.Opening.Refused -> return refused(driverPackageRefusalText(opening.reason))
    }
    val inspected = bytes.use {
        DriverPackages.inspect(it, PackageSource.PickedFile(PickedPackageBytes.displayName(context, uri)),
            System.currentTimeMillis(), ensureActive)
    }
    return when (val inspection = inspected.inspection) {
        is PackageInspection.Valid -> listOfNotNull(
            with(inspection.declared) {
                resources.getString(R.string.graphics550_package_valid, name, packageVersion, driverVersion, author, minApi)
            },
            resources.getString(R.string.graphics550_package_self_declared),
            inspected.sha256?.let { resources.getString(R.string.graphics550_package_hash, it.take(16)) }).also {
                inspected.sha256?.let(onValidHash)
            }
        is PackageInspection.Refused -> refused(driverPackageRefusalText(inspection.reason))
    }
}


/** Both opening and parsed-package refusals use the same existing user-facing classification. */
internal fun driverPackageRefusalText(reason: DriverPackageRefusal): Int = when (reason) {
    DriverPackageRefusal.TooLarge, DriverPackageRefusal.EntryTooLarge, DriverPackageRefusal.TooManyEntries ->
        R.string.graphics550_refused_size
    DriverPackageRefusal.NotZip, DriverPackageRefusal.UnsupportedZip, DriverPackageRefusal.NotSeekable ->
        R.string.graphics550_refused_zip
    DriverPackageRefusal.NoMetadata, DriverPackageRefusal.MetadataUnreadable, DriverPackageRefusal.UnsupportedSchema,
    DriverPackageRefusal.UnknownField, DriverPackageRefusal.BadField -> R.string.graphics550_refused_metadata
    DriverPackageRefusal.LibraryMissing, DriverPackageRefusal.ElfTruncated, DriverPackageRefusal.NotArm64Elf ->
        R.string.graphics550_refused_library
    DriverPackageRefusal.ChangedWhileRead -> R.string.graphics550_refused_changed
    DriverPackageRefusal.Unreadable, DriverPackageRefusal.NotAPickedDocument -> R.string.graphics550_refused_unreadable
    DriverPackageRefusal.MalformedDirectory, DriverPackageRefusal.HiddenData, DriverPackageRefusal.UnsafeEntryName,
    DriverPackageRefusal.LinkEntry, DriverPackageRefusal.DuplicateEntry, DriverPackageRefusal.CorruptEntry ->
        R.string.graphics550_refused_contents
}

/** Remembered identity stays historical and never reconstructs old metadata or file authorization. */
private fun historicalPackageLines889(context: android.content.Context,
    previous: GraphicsHistoryRead889): List<String>? =
    when (previous) {
        GraphicsHistoryRead889.Absent -> null
        is GraphicsHistoryRead889.Stored -> listOf(
            context.getString(R.string.graphics889_last_hash, previous.sha256.take(HISTORY_FINGERPRINT_CHARS)),
            context.getString(R.string.graphics889_historical))
        GraphicsHistoryRead889.Unavailable -> listOf(context.getString(R.string.graphics889_history_unreadable))
    }

private suspend fun inspectAndRemember889(context: android.content.Context, uri: Uri,
    history: GraphicsPackageHistory889, ticket: Long): List<String> = withContext(Dispatchers.IO) {
    var saved: GraphicsHistoryWrite889? = null
    val lines = inspectPicked(context, uri, onValidHash = { hash ->
        coroutineContext.ensureActive()
        saved = history.record(ticket, hash)
    }) { coroutineContext.ensureActive() }
    if (saved != null && saved != GraphicsHistoryWrite889.Saved) {
        lines + context.getString(R.string.graphics889_hash_not_saved)
    } else lines
}

private const val HISTORY_FINGERPRINT_CHARS = 16
