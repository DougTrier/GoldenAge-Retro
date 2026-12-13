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
import android.content.pm.PackageInfo
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.goldenageretro.hardware.ControllerMatch
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.CompanionDialog
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.LocalPrimary
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.controls.AndroidControllerProbe
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.controls.EmulatorMappingSpec
import com.goldenageretro.launcher.controls.EmulatorSafVault
import com.goldenageretro.launcher.controls.ControllerDelivery
import com.goldenageretro.launcher.controls.ControllerPad
import com.goldenageretro.launcher.controls.ReviewControls
import com.goldenageretro.launcher.controls.MappingOrigin
import com.goldenageretro.launcher.controls.SafWriteReceipt
import com.goldenageretro.launcher.controls.rememberControllerPickerHint
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.update.DeviceSetupDecisions
import com.goldenageretro.launcher.update.DeviceSetupStore
import com.goldenageretro.launcher.update.EmulatorPackageInstaller
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog
import com.goldenageretro.launcher.update.PreLaunchUpdatePolicy
import com.goldenageretro.launcher.update.tryOpenUpdateLink
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pending pre-launch dialog paired with the deferred launch continuation (INV-177). */
internal class PendingPreLaunchPrompt(
    val decision: PreLaunchGateDecision,
    val fromDetails: Boolean,
    val ownsSource: () -> Boolean,
    val onProceed: () -> Unit,
)

/** Only local state for the package and installation already verified by Play (INV-918). Call off-main. */
internal fun evaluatePreLaunchForRoute(
    context: Context,
    platformId: String,
    pkg: String,
    installation: String,
): PreLaunchGateDecision {
    val spec = PreLaunchAutomationGate.mappingForPlatform(pkg, platformId)
    val entry = EmulatorUpdateCatalog.entryForPackage(pkg)
    if (spec == null && entry == null) return PreLaunchGateDecision.ProceedImmediately
    val info = installationInfo(context, pkg)
    if (info.applicationInfo?.enabled != true || GameLauncher.packageIdentity(info) != installation) {
        return PreLaunchGateDecision.ProceedImmediately
    }
    val store = DeviceSetupStore(context)
    val record = store.recordFor(pkg)
    val providerOk = spec != null && EmulatorMappingProfiles.canRequestControllerTree(spec, info.versionName) &&
        EmulatorMappingProfiles.hasExportedDocumentsProvider(context, spec) &&
        AndroidControllerProbe.detectRealControllers().let { ControllerPad.canUse(spec, it.firstOrNull(), it) }
    val savedTree = if (providerOk) store.savedSafTreeUri(pkg)?.toUri() else null
    val hasGrant = savedTree != null && context.hasPersistedControlsAccess(savedTree)
    val cached = if (entry != null) store.cachedRelease(pkg) else null
    val cert = if (entry != null && cached != null) {
        EmulatorPackageInstaller.installedCertSha256(context, pkg)
    } else null
    val decision = PreLaunchAutomationGate.evaluate(
        record = record,
        mappingSpec = spec,
        mappingProviderAvailable = providerOk,
        currentFirstInstallTime = info.firstInstallTime,
        hasPersistedSafGrant = hasGrant,
        catalogEntry = entry,
        installedVersionName = info.versionName,
        installedCertSha256 = cert,
        cachedRelease = cached,
    )
    return when (decision) {
        is PreLaunchGateDecision.OfferFirstLaunchMapping -> decision.copy(installation = installation)
        is PreLaunchGateDecision.OfferUpdate -> decision.copy(installation = installation)
        PreLaunchGateDecision.ProceedImmediately -> decision
    }
}

private fun installationInfo(context: Context, pkg: String) =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
    } else {
        // The typed PackageInfoFlags overload requires Android 13.
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(pkg, 0)
    }

internal fun PreLaunchGateDecision.OfferFirstLaunchMapping.matchesInstallation(info: PackageInfo): Boolean =
    installedAt > 0L && info.firstInstallTime == installedAt && spec.packageName == info.packageName &&
        info.applicationInfo?.enabled == true && installation != null &&
        GameLauncher.packageIdentity(info) == installation

private fun PreLaunchGateDecision.OfferFirstLaunchMapping.isInstalled(context: Context): Boolean = try {
    matchesInstallation(installationInfo(context, spec.packageName))
} catch (_: PackageManager.NameNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

internal fun PreLaunchGateDecision.OfferUpdate.matchesInstallation(info: PackageInfo): Boolean =
    installation != null && entry.packageName == info.packageName && info.applicationInfo?.enabled == true &&
        info.versionName == installedVersion && GameLauncher.packageIdentity(info) == installation

/** A policy choice only authorizes continuing if it was saved for the offer that is still on screen. */
internal suspend fun savePreLaunchPolicy(write: () -> Unit): Boolean = try {
    withContext(Dispatchers.IO) { write() }
    true
} catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
    throw cancelled
} catch (_: Exception) {
    false
}

private fun saveUpdateChoice(
    context: Context,
    store: DeviceSetupStore,
    offer: PreLaunchGateDecision.OfferUpdate,
    stopAsking: Boolean,
) {
    val pkg = offer.entry.packageName
    check(offer.matchesInstallation(installationInfo(context, pkg)))
    val cached = store.cachedRelease(pkg)
    check(cached?.latestVersionName == offer.latestVersion)
    store.updateRecord(pkg) { record ->
        check(DeviceSetupDecisions.shouldOfferPreLaunchUpdate(record, offer.installedVersion, cached))
        if (stopAsking) record.copy(updatePolicy = PreLaunchUpdatePolicy.DONT_ASK_AGAIN)
        else record.copy(dismissedUpdateVersion = offer.latestVersion)
    }
}

internal sealed interface FirstLaunchWrite {
    data object Active : FirstLaunchWrite
    data object Extra : FirstLaunchWrite
    data class Failed(val message: String) : FirstLaunchWrite
}

/** An active file created from scratch also leaves the original untouched. Check the actual verified destination. */
internal fun firstLaunchWrite(
    target: EmulatorMappingSpec,
    secondaryOnly: Boolean,
    receipt: SafWriteReceipt,
): FirstLaunchWrite {
    val path = if (secondaryOnly) target.secondaryRelPath else target.primaryRelPath
    check(receipt.readbackVerified && receipt.writtenRelPath == path.joinToString("/"))
    check(!secondaryOnly || receipt.originalUntouched)
    return if (secondaryOnly) FirstLaunchWrite.Extra else FirstLaunchWrite.Active
}

/**
 * Renders the appropriate calm pre-launch dialog (first-launch controls or cached update)
 * strictly before [com.goldenageretro.launcher.launch.GameLauncher] records a launch (INV-177).
 */
@Composable
internal fun PreLaunchAutomationPromptHost(
    theme: Theme,
    prompt: PendingPreLaunchPrompt,
    isCurrent: () -> Boolean,
    onFinish: (proceed: Boolean) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { DeviceSetupStore(context) }
    val controllerMatch by produceState<ControllerMatch?>(null, context) {
        value = withContext(Dispatchers.IO) { AndroidControllerProbe.detectAndMatchPrimary(context) }
    }
    val choice = remember(controllerMatch) { store.controllerLayout(controllerMatch) }
    val mapping = prompt.decision as? PreLaunchGateDecision.OfferFirstLaunchMapping
    val pickerHint = rememberControllerPickerHint(mapping?.spec, prompt)
    val controllerLabel = choice.pad?.name ?: stringResource(R.string.device_setup_controller)
    var pickerReview by rememberSaveable(prompt) { mutableStateOf<String?>(null) }
    var pickerPackage by rememberSaveable(prompt) { mutableStateOf<String?>(null) }
    var pickerInstall by rememberSaveable(prompt) { mutableStateOf(0L) }
    var applying by remember(prompt) { mutableStateOf(false) }
    var savedExtra by remember(prompt) { mutableStateOf(false) }
    fun ready() = isCurrent() && !applying && pickerReview == null
    fun canChoose() = ready() && !savedExtra
    fun cancel() {
        if (ready()) onFinish(false)
    }
    fun playWithCurrentControls() {
        if (ready() && savedExtra) onFinish(true)
    }
    fun savePolicy(write: () -> Unit) {
        if (!canChoose()) return
        applying = true
        scope.launch {
            val saved = savePreLaunchPolicy(write)
            if (!isCurrent()) return@launch
            if (!saved) Toast.makeText(context, R.string.controller_prompt_policy_failed, Toast.LENGTH_LONG).show()
            onFinish(saved)
        }
    }
    val safLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (!isCurrent() || applying || savedExtra) return@rememberLauncherForActivityResult
        val reviewKey = pickerReview ?: return@rememberLauncherForActivityResult
        pickerReview = null
        val decision = prompt.decision as? PreLaunchGateDecision.OfferFirstLaunchMapping
        if (decision == null || pickerPackage != decision.spec.packageName || pickerInstall != decision.installedAt) {
            Toast.makeText(context, R.string.controller_prompt_update_changed, Toast.LENGTH_LONG).show()
            onFinish(false)
            return@rememberLauncherForActivityResult
        }
        val uri = if (res.resultCode == Activity.RESULT_OK) res.data?.data else null
        val needed = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val flags = (res.data?.flags ?: 0) and needed
        if (uri != null && flags == needed && uri.scheme == "content" &&
            DocumentsContract.isTreeUri(uri) &&
            EmulatorSafVault.isAuthorityAllowed(uri.authority, decision.spec.providerAuthority)
        ) {
            applying = true
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    try {
                        applyNonDestructiveOnFirstLaunch(
                            context, store, decision, uri, reviewKey, flags,
                        )
                    } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
                        throw cancelled
                    } catch (_: DeviceSetupStore.InstallationChanged) {
                        FirstLaunchWrite.Failed(context.getString(R.string.controller_prompt_update_changed))
                    } catch (missing: ControllerPad.Unavailable) {
                        FirstLaunchWrite.Failed(context.getString(missing.guidance))
                    } catch (old: ControllerDelivery.LegacyProfileConflict) {
                        FirstLaunchWrite.Failed(context.getString(R.string.controls_legacy_conflict, old.relativePath))
                    } catch (_: EmulatorSafVault.MissingProfileFolder) {
                        FirstLaunchWrite.Failed(context.getString(controllerPickerHelp(decision.spec),
                            decision.spec.label))
                    } catch (request: ReviewControls) {
                        FirstLaunchWrite.Failed(request.guidance(context))
                    } catch (_: Exception) {
                        FirstLaunchWrite.Failed(context.getString(R.string.device_setup_write_failed))
                    }
                }
                if (!isCurrent()) return@launch
                when (result) {
                    FirstLaunchWrite.Active -> onFinish(true)
                    FirstLaunchWrite.Extra -> {
                        savedExtra = true
                        applying = false
                    }
                    is FirstLaunchWrite.Failed -> {
                        Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                        onFinish(false)
                    }
                }
            }
        } else {
            if (res.resultCode == Activity.RESULT_OK) {
                val help = context.getString(controllerPickerHelp(decision.spec), decision.spec.label)
                Toast.makeText(context, help, Toast.LENGTH_LONG).show()
            }
            onFinish(false)
        }
    }

    LaunchedEffect(prompt) {
        if (isCurrent() && prompt.decision is PreLaunchGateDecision.ProceedImmediately) {
            onFinish(true)
        }
    }

    when (val d = prompt.decision) {
        PreLaunchGateDecision.ProceedImmediately -> Unit
        is PreLaunchGateDecision.OfferFirstLaunchMapping -> FirstLaunchMappingOfferDialog(
            theme = theme,
            emulatorLabel = if (d.spec.id == "dolphin") stringResource(R.string.controls_dolphin_player_one)
                else d.spec.label,
            pickerHelp = stringResource(controllerPickerHelp(d.spec), d.spec.label),
            controllerLabel = "$controllerLabel (${stringResource(layoutLabel(choice.layout))})",
            applying = applying,
            onPlayWithCurrent = if (savedExtra) ::playWithCurrentControls else null,
            onCancel = ::cancel,
            onSetupAndPlay = {
                if (canChoose() && (d.installedAt <= 0L || d.installation == null)) {
                    Toast.makeText(context, R.string.controller_prompt_update_changed, Toast.LENGTH_LONG).show()
                    onFinish(false)
                } else if (canChoose()) {
                    pickerReview = choice.reviewKey()
                    pickerPackage = d.spec.packageName
                    pickerInstall = d.installedAt
                    val opened = tryOpenSetupPicker {
                        safLauncher.launch(EmulatorMappingProfiles.buildDirectJumpSafIntent(d.spec, pickerHint))
                    }
                    if (!opened) {
                        pickerReview = null
                        Toast.makeText(context, R.string.device_setup_picker_unavailable, Toast.LENGTH_LONG).show()
                    }
                }
            },
            onLaunchWithoutSetup = {
                if (canChoose()) onFinish(true)
            },
            onDontAskAgain = {
                savePolicy {
                    check(d.isInstalled(context))
                    store.updateRecord(d.spec.packageName) { current ->
                        d.decline(current).also { check(it !== current) }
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
            applying = applying,
            onCancel = ::cancel,
            onUpdateNow = update@{
                if (!canChoose()) return@update
                // Check the installed identity at the same user gesture that opens the official page.
                val current = try {
                    d.matchesInstallation(installationInfo(context, d.entry.packageName))
                } catch (_: PackageManager.NameNotFoundException) {
                    false
                } catch (_: SecurityException) {
                    false
                }
                if (!current) {
                    Toast.makeText(context, R.string.controller_prompt_update_changed, Toast.LENGTH_LONG).show()
                    onFinish(false)
                    return@update
                }
                val targetUrl = if (d.managedByPlayStore) {
                    "https://play.google.com/store/apps/details?id=${d.entry.packageName}"
                } else {
                    d.entry.officialPageUrl
                }
                val view = Intent(Intent.ACTION_VIEW, targetUrl.toUri())
                    .addCategory(Intent.CATEGORY_BROWSABLE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (targetUrl.startsWith("https://") && tryOpenUpdateLink { context.startActivity(view) }) {
                    onFinish(false)
                } else {
                    val msg = resources.getString(R.string.emulator_catalog_page_failed, d.entry.label)
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
            },
            onDontUpdate = { savePolicy { saveUpdateChoice(context, store, d, stopAsking = false) } },
            onDontAskAgain = { savePolicy { saveUpdateChoice(context, store, d, stopAsking = true) } },
        )
    }
}

private fun applyNonDestructiveOnFirstLaunch(
    context: Context,
    store: DeviceSetupStore,
    offer: PreLaunchGateDecision.OfferFirstLaunchMapping,
    treeUri: Uri,
    reviewKey: String?,
    flags: Int,
): FirstLaunchWrite {
    val changed = FirstLaunchWrite.Failed(context.getString(R.string.controller_prompt_update_changed))
    if (!offer.isInstalled(context)) return changed
    val choice = store.controllerLayout(AndroidControllerProbe.detectAndMatchPrimary(context))
    choice.requireReviewed(reviewKey)
    val pad = choice.pad
    val destination = ControllerDelivery.destinationForWrite(offer.spec, treeUri, pad)
    EmulatorSafVault.requireProfileFolder(context, treeUri, destination)
    val inspect = EmulatorSafVault.inspectReadOnly(context, treeUri, destination)
    if (!offer.isInstalled(context)) return changed
    val secondaryOnly = inspect.origin == MappingOrigin.USER_CUSTOMIZED
    val receipt = ControllerDelivery.apply(
        context, store, offer.spec, treeUri, pad, choice.layout, secondaryOnly, inspect.existingSha256,
        pickedFlags = flags, expectedInstalledAt = offer.installedAt,
    )
    return firstLaunchWrite(destination, secondaryOnly, receipt)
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
    pickerHelp: String? = null,
    applying: Boolean = false,
    onPlayWithCurrent: (() -> Unit)? = null,
    onCancel: () -> Unit,
    onSetupAndPlay: () -> Unit,
    onLaunchWithoutSetup: () -> Unit,
    onDontAskAgain: () -> Unit,
) {
    val dialogPrimary = remember { FocusRequester() }
    CompanionDialog(onDismissRequest = { if (!applying) onCancel() }, dismissOnClickOutside = !applying) {
        LibraryDialogInput()
        val focused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(focused, applying, onPlayWithCurrent != null) {
            if (focused && !applying) runCatching { dialogPrimary.requestFocus() }
        }
        CompositionLocalProvider(LocalPrimary provides dialogPrimary) {
            Box(Modifier.widthIn(max = 580.dp).padding(horizontal = 20.dp, vertical = 14.dp)) {
                Panel(theme) {
                    val scroll = key(onPlayWithCurrent != null) { rememberScrollState() }
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(scroll),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (applying) {
                            ControllerSetupStatus(
                                theme, stringResource(R.string.controller_prompt_saving, emulatorLabel),
                            )
                            return@Column
                        }
                        if (onPlayWithCurrent != null) {
                            ExtraProfileSaved(theme, emulatorLabel, onCancel, onPlayWithCurrent)
                            return@Column
                        }
                        Copy(stringResource(R.string.controller_prompt_title, emulatorLabel), theme, MetricRole.TITLE)
                        Copy(
                            stringResource(R.string.controller_prompt_details, controllerLabel),
                            theme, MetricRole.BODY, ColorRole.MUTED,
                        )
                        if (pickerHelp != null) Copy(pickerHelp, theme, MetricRole.CAPTION, ColorRole.MUTED)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Action(stringResource(R.string.controller_prompt_apply), theme,
                                primary = true, action = onSetupAndPlay)
                            Action(
                                stringResource(R.string.controller_prompt_skip), theme, action = onLaunchWithoutSetup,
                            )
                            Action(stringResource(R.string.controller_prompt_stop), theme,
                                compact = true, action = onDontAskAgain)
                            Action(stringResource(R.string.controller_prompt_cancel), theme, action = onCancel)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExtraProfileSaved(theme: Theme, emulatorLabel: String, onReturn: () -> Unit, onPlay: () -> Unit) {
    Copy(stringResource(R.string.controller_prompt_extra_title), theme, MetricRole.TITLE)
    Copy(stringResource(R.string.device_setup_controls_added, emulatorLabel), theme)
    Copy(
        stringResource(
            R.string.controller_prompt_extra_manage, stringResource(R.string.settings),
            stringResource(R.string.emulators_hub_title), stringResource(R.string.emulators_hub_tab_installed),
            stringResource(R.string.emulators_hub_manage), stringResource(R.string.controls_activate_extra),
        ),
        theme, MetricRole.CAPTION, ColorRole.MUTED,
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Action(stringResource(R.string.controller_prompt_return), theme, primary = true, action = onReturn)
        Action(stringResource(R.string.controller_prompt_play_current), theme, action = onPlay)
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
    applying: Boolean,
    onCancel: () -> Unit,
    onUpdateNow: () -> Unit,
    onDontUpdate: () -> Unit,
    onDontAskAgain: () -> Unit,
) {
    val dialogPrimary = remember { FocusRequester() }
    CompanionDialog(onDismissRequest = { if (!applying) onCancel() }, dismissOnClickOutside = !applying) {
        LibraryDialogInput()
        val focused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(focused, applying) {
            if (focused && !applying) runCatching { dialogPrimary.requestFocus() }
        }
        CompositionLocalProvider(LocalPrimary provides dialogPrimary) {
            Box(Modifier.widthIn(max = 580.dp).padding(horizontal = 20.dp, vertical = 14.dp)) {
                Panel(theme) {
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (applying) {
                            ControllerSetupStatus(theme, stringResource(R.string.controller_prompt_policy_saving))
                            return@Column
                        }
                        Copy(stringResource(R.string.controller_prompt_update_title, emulatorLabel),
                            theme, MetricRole.TITLE)
                        val detail = if (managedByPlayStore) R.string.controller_prompt_update_store
                            else R.string.controller_prompt_update_site
                        Copy(stringResource(detail, latestVersion, installedVersion),
                            theme, MetricRole.BODY, ColorRole.MUTED)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val update = if (managedByPlayStore) R.string.controller_prompt_play_store
                                else R.string.controller_prompt_update_now
                            Action(stringResource(update), theme, primary = true, action = onUpdateNow)
                            Action(stringResource(R.string.controller_prompt_dont_update), theme, action = onDontUpdate)
                            Action(stringResource(R.string.controller_prompt_stop), theme,
                                compact = true, action = onDontAskAgain)
                            Action(stringResource(R.string.controller_prompt_cancel), theme, action = onCancel)
                        }
                    }
                }
            }
        }
    }
}
