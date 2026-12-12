/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.hardware.ControllerMatch
import com.goldenageretro.hardware.DetectedController
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.LocalPrimary
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.RegisterLocalCompanionInput
import com.goldenageretro.launcher.controls.AndroidControllerProbe
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.controls.EmulatorSafVault
import com.goldenageretro.launcher.controls.MappingOrigin
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.update.DeviceSetupStore
import com.goldenageretro.launcher.update.EmulatorMappingStatus
import com.goldenageretro.launcher.update.EmulatorPackageInstaller
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog
import com.goldenageretro.launcher.update.PreLaunchUpdatePolicy
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pending pre-launch dialog paired with the deferred launch continuation (INV-177). */
internal class PendingPreLaunchPrompt(
    val decision: PreLaunchGateDecision,
    val onProceed: () -> Unit,
)

/**
 * Evaluates pre-launch mapping & cached update prompts strictly from local state (INV-918: zero network).
 * Only fires when a single installed emulator package handles [platformId]. Call off-main.
 */
internal fun evaluatePreLaunchForPlatform(context: Context, platformId: String): PreLaunchGateDecision {
    val pkgs = try {
        EmulatorRoutes.installedSystem(context, platformId).map { it.packageName }.distinct()
    } catch (_: Exception) {
        emptyList()
    }
    val pkg = pkgs.singleOrNull() ?: return PreLaunchGateDecision.ProceedImmediately
    val store = DeviceSetupStore(context)
    val record = store.recordFor(pkg)
    val spec = EmulatorMappingProfiles.specForPackage(pkg)
    val providerOk = spec != null && EmulatorMappingProfiles.hasExportedDocumentsProvider(context, spec)
    val info = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(pkg, 0)
        }
    } catch (_: Exception) {
        null
    }
    val savedTree = store.savedSafTreeUri(pkg)?.let(Uri::parse)
    val hasGrant = savedTree != null && context.contentResolver.persistedUriPermissions.any {
        it.uri == savedTree && it.isReadPermission && it.isWritePermission
    }
    val entry = EmulatorUpdateCatalog.entryForPackage(pkg)
    val cached = store.cachedRelease(pkg)
    val cert = if (entry != null && cached != null) {
        EmulatorPackageInstaller.installedCertSha256(context, pkg)
    } else null
    return PreLaunchAutomationGate.evaluate(
        record = record,
        mappingSpec = spec,
        mappingProviderAvailable = providerOk,
        currentFirstInstallTime = info?.firstInstallTime ?: 0L,
        hasPersistedSafGrant = hasGrant,
        catalogEntry = entry,
        installedVersionName = info?.versionName,
        installedCertSha256 = cert,
        cachedRelease = cached,
    )
}

/**
 * Renders the appropriate calm pre-launch dialog (first-launch controls or cached update)
 * strictly before [com.goldenageretro.launcher.launch.GameLauncher] records a launch (INV-177).
 */
@Composable
internal fun PreLaunchAutomationPromptHost(
    theme: Theme,
    prompt: PendingPreLaunchPrompt,
    onDone: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val store = remember(context) { DeviceSetupStore(context) }
    val controllerMatch by produceState<ControllerMatch?>(null, context) {
        value = withContext(Dispatchers.IO) { AndroidControllerProbe.detectAndMatchPrimary(context) }
    }
    var applying by remember(prompt) { mutableStateOf(false) }
    val safLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val decision = prompt.decision as? PreLaunchGateDecision.OfferFirstLaunchMapping
        val uri = if (res.resultCode == Activity.RESULT_OK) res.data?.data else null
        if (decision != null && uri != null &&
            EmulatorSafVault.isAuthorityAllowed(uri.authority, decision.spec.providerAuthority)
        ) {
            applying = true
            val flags = (res.data?.flags ?: 0) and
                (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            scope.launch {
                withContext(Dispatchers.IO) {
                    try {
                        context.contentResolver.takePersistableUriPermission(uri, flags)
                    } catch (_: SecurityException) {
                    }
                    store.saveSafTreeUri(decision.spec.packageName, uri.toString())
                    applyNonDestructiveOnFirstLaunch(context, store, decision, uri, controllerMatch?.controller)
                }
                applying = false
                onDone()
                prompt.onProceed()
            }
        } else {
            onDone()
            prompt.onProceed()
        }
    }

    LaunchedEffect(prompt) {
        if (prompt.decision is PreLaunchGateDecision.ProceedImmediately) {
            onDone()
            prompt.onProceed()
        }
    }

    when (val d = prompt.decision) {
        PreLaunchGateDecision.ProceedImmediately -> Unit
        is PreLaunchGateDecision.OfferFirstLaunchMapping -> FirstLaunchMappingOfferDialog(
            theme = theme,
            emulatorLabel = d.spec.label,
            controllerLabel = controllerMatch?.controller?.name ?: "controller",
            applying = applying,
            onSetupAndPlay = {
                if (!applying) safLauncher.launch(EmulatorMappingProfiles.buildDirectJumpSafIntent(d.spec))
            },
            onLaunchWithoutSetup = {
                if (!applying) {
                    onDone()
                    prompt.onProceed()
                }
            },
            onDontAskAgain = {
                if (!applying) {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            val rec = store.recordFor(d.spec.packageName)
                            store.saveRecord(rec.copy(mappingStatus = EmulatorMappingStatus.DONT_ASK_AGAIN))
                        }
                        onDone()
                        prompt.onProceed()
                    }
                }
            },
        )
        is PreLaunchGateDecision.OfferUpdate -> PreLaunchEmulatorUpdateDialog(
            theme = theme,
            emulatorLabel = d.entry.label,
            installedVersion = d.installedVersion,
            latestVersion = d.latestVersion,
            managedByPlayStore = d.managedByPlayStore,
            onUpdateNow = {
                val targetUrl = if (d.managedByPlayStore) {
                    "https://play.google.com/store/apps/details?id=${d.entry.packageName}"
                } else {
                    d.entry.officialPageUrl
                }
                val view = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(view)
                } catch (_: Exception) {
                }
                onDone()
            },
            onDontUpdate = {
                scope.launch {
                    withContext(Dispatchers.IO) {
                        val rec = store.recordFor(d.entry.packageName)
                        store.saveRecord(rec.copy(dismissedUpdateVersion = d.latestVersion))
                    }
                    onDone()
                    prompt.onProceed()
                }
            },
            onDontAskAgain = {
                scope.launch {
                    withContext(Dispatchers.IO) {
                        val rec = store.recordFor(d.entry.packageName)
                        store.saveRecord(rec.copy(updatePolicy = PreLaunchUpdatePolicy.DONT_ASK_AGAIN))
                    }
                    onDone()
                    prompt.onProceed()
                }
            },
        )
    }
}

private fun applyNonDestructiveOnFirstLaunch(
    context: Context,
    store: DeviceSetupStore,
    offer: PreLaunchGateDecision.OfferFirstLaunchMapping,
    treeUri: Uri,
    pad: DetectedController?,
) {
    try {
        val inspect = EmulatorSafVault.inspectReadOnly(context, treeUri, offer.spec)
        val layout = store.preferredFaceLayout()
        val sec = EmulatorMappingProfiles.generateProfile(offer.spec, pad, layout, isSecondary = true)
        val secondaryOnly = inspect.origin == MappingOrigin.USER_CUSTOMIZED
        val receipt = if (secondaryOnly) {
            EmulatorSafVault.applySecondaryProfile(context, treeUri, offer.spec, sec)
        } else {
            val act = EmulatorMappingProfiles.generateProfile(offer.spec, pad, layout, isSecondary = false)
            EmulatorSafVault.applyAndMakeDefaultWithBackup(context, treeUri, offer.spec, sec, act)
        }
        if (!receipt.readbackVerified) return
        val installTime = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(offer.spec.packageName, PackageManager.PackageInfoFlags.of(0L))
                    .firstInstallTime
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(offer.spec.packageName, 0).firstInstallTime
            }
        } catch (_: Exception) {
            0L
        }
        val rec = store.recordFor(offer.spec.packageName)
        store.saveRecord(
            rec.copy(
                mappingStatus = EmulatorMappingStatus.MAPPED,
                mappedFirstInstallTime = installTime,
                mappedControllerKey = pad?.name ?: "generic",
                mappedLayout = layout.name,
                mappedSecondaryOnly = secondaryOnly,
                lastBackupRelPath = receipt.backupRelPath ?: rec.lastBackupRelPath,
            ),
        )
    } catch (_: Exception) {
    }
}

/**
 * Calm Just-In-Time pre-launch controller offer shown ONLY on the first launch of an unmapped
 * emulator when the user skipped initial setup (INV-177, INV-915, INV-919).
 */
@Composable
internal fun FirstLaunchMappingOfferDialog(
    theme: Theme,
    emulatorLabel: String,
    controllerLabel: String,
    applying: Boolean = false,
    onSetupAndPlay: () -> Unit,
    onLaunchWithoutSetup: () -> Unit,
    onDontAskAgain: () -> Unit,
) {
    val dialogPrimary = remember { FocusRequester() }
    Dialog(onDismissRequest = onLaunchWithoutSetup, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LibraryDialogInput()
        RegisterLocalCompanionInput()
        val focused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(focused) { if (focused) runCatching { dialogPrimary.requestFocus() } }
        CompositionLocalProvider(LocalPrimary provides dialogPrimary) {
            Box(Modifier.widthIn(max = 580.dp).padding(horizontal = 20.dp, vertical = 14.dp)) {
                Panel(theme) {
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Copy("Set up $emulatorLabel controls?", theme, MetricRole.TITLE)
                        Copy(
                            if (applying) "Applying your $controllerLabel profile safely..."
                            else "Apply your $controllerLabel mapping before starting? Existing custom controls are never overwritten.",
                            theme, MetricRole.BODY, ColorRole.MUTED,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Action("Set up controls & play", theme, primary = true, action = onSetupAndPlay)
                            Action("Launch without setup", theme, action = onLaunchWithoutSetup)
                            Action("Don't ask again", theme, compact = true, action = onDontAskAgain)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Calm pre-launch emulator update dialog offering Update, Don't update, and Don't ask again (INV-913, INV-916).
 * Manual updates always remain available in the Emulators tab even after choosing Don't ask again.
 */
@Composable
internal fun PreLaunchEmulatorUpdateDialog(
    theme: Theme,
    emulatorLabel: String,
    installedVersion: String,
    latestVersion: String,
    managedByPlayStore: Boolean,
    onUpdateNow: () -> Unit,
    onDontUpdate: () -> Unit,
    onDontAskAgain: () -> Unit,
) {
    val dialogPrimary = remember { FocusRequester() }
    Dialog(onDismissRequest = onDontUpdate, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LibraryDialogInput()
        RegisterLocalCompanionInput()
        val focused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(focused) { if (focused) runCatching { dialogPrimary.requestFocus() } }
        CompositionLocalProvider(LocalPrimary provides dialogPrimary) {
            Box(Modifier.widthIn(max = 580.dp).padding(horizontal = 20.dp, vertical = 14.dp)) {
                Panel(theme) {
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Copy("Update $emulatorLabel before playing?", theme, MetricRole.TITLE)
                        val detail = if (managedByPlayStore) {
                            "Version $latestVersion is available (installed: $installedVersion). Open Google Play to keep saves safe."
                        } else {
                            "Version $latestVersion is available (installed: $installedVersion). Your saves and controls stay intact."
                        }
                        Copy(detail, theme, MetricRole.BODY, ColorRole.MUTED)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Action(
                                if (managedByPlayStore) "Open in Google Play" else "Update now",
                                theme, primary = true, action = onUpdateNow,
                            )
                            Action("Don't update", theme, action = onDontUpdate)
                            Action("Don't ask again", theme, compact = true, action = onDontAskAgain)
                        }
                    }
                }
            }
        }
    }
}
