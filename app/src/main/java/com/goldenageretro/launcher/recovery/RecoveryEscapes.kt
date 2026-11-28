/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import kotlin.coroutines.cancellation.CancellationException

/**
 * Outcome of attempting to open an external Android system management screen.
 */
internal sealed interface EscapeOutcome {
    /** The targeted intent was directly accepted by Android. */
    data object AcceptedDirect : EscapeOutcome

    /** The targeted screen was unavailable on this device; Android accepted opening main Settings instead. */
    data object AcceptedFallbackSettings : EscapeOutcome

    /** Android refused to start any activity. */
    data object Refused : EscapeOutcome
}

/**
 * Robust escape dispatches for minimal recovery (IMPLEMENTATION-BASELINE-260; INV-23).
 *
 * Never performs implicit Home intents to prevent looping back into GoldenAge.
 * If a targeted settings activity is missing or refused, falls back to the main Android Settings screen.
 * Returns typed [EscapeOutcome] to distinguish direct acceptance from fallback or refusal.
 * Cancellation is rethrown first; fatal Errors propagate naturally.
 */
internal object RecoveryEscapes {

    /**
     * Opens Android Home settings to allow changing the default launcher.
     * Falls back to general Android Settings if the device does not provide Home settings.
     */
    fun openHomeSettings(context: Context): EscapeOutcome {
        val homeIntent = Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            com.goldenageretro.launcher.CompanionLaunches.start(context, homeIntent)
            EscapeOutcome.AcceptedDirect
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ActivityNotFoundException) {
            dispatchSettingsFallback(context)
        } catch (_: SecurityException) {
            dispatchSettingsFallback(context)
        } catch (_: Exception) {
            dispatchSettingsFallback(context)
        }
    }

    /**
     * Opens the main Android Settings screen.
     */
    fun openAndroidSettings(context: Context): EscapeOutcome {
        val settingsIntent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            com.goldenageretro.launcher.CompanionLaunches.start(context, settingsIntent)
            EscapeOutcome.AcceptedDirect
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            EscapeOutcome.Refused
        }
    }

    /**
     * Opens Android's App Info management screen for Goldenage Retro.
     */
    fun openAppInfo(context: Context): EscapeOutcome {
        val appInfoIntent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        return try {
            com.goldenageretro.launcher.CompanionLaunches.start(context, appInfoIntent)
            EscapeOutcome.AcceptedDirect
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ActivityNotFoundException) {
            dispatchSettingsFallback(context)
        } catch (_: SecurityException) {
            dispatchSettingsFallback(context)
        } catch (_: Exception) {
            dispatchSettingsFallback(context)
        }
    }

    private fun dispatchSettingsFallback(context: Context): EscapeOutcome {
        val settingsIntent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            com.goldenageretro.launcher.CompanionLaunches.start(context, settingsIntent)
            EscapeOutcome.AcceptedFallbackSettings
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            EscapeOutcome.Refused
        }
    }
}
