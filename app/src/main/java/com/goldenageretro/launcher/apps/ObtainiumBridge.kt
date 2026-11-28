/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.net.toUri
import java.net.URI
import java.net.URISyntaxException
import kotlin.coroutines.cancellation.CancellationException

/**
 * Result of attempting to hand off a source URL to the Obtainium application.
 */
internal sealed class ObtainiumResult {
    /**
     * The intent was accepted by the Android platform. This is only a successful handoff for review,
     * and does not imply a successful app install, update, tracking import, or game launch.
     */
    data object OpenedForReview : ObtainiumResult()
    /** The official package is entirely absent. */
    data object Missing : ObtainiumResult()
    /** A platform service was unavailable or a query failed. */
    data object Unavailable : ObtainiumResult()
    /** The installed package does not have the verified official signing certificate. */
    data object Untrusted : ObtainiumResult()
    /** The resolved component is disabled, suspended, not exported, or cannot handle the request. */
    data object Unsupported : ObtainiumResult()
    /** Android explicitly refused to start the activity. */
    data object Refused : ObtainiumResult()
    /** The source URL violates the strict validation boundaries. */
    data object InvalidSource : ObtainiumResult()
}

/**
 * What the off-main preflight found (baseline 257 UI R1): every check passed for this exact [source] and its eligible
 * official handlers, or the named refusal. A [Prepared] grants nothing by itself; [ObtainiumBridge.dispatch] checks
 * everything again at the moment of sending.
 */
internal sealed class ObtainiumPreparation {
    class Prepared internal constructor(val source: String, internal val handlers: Set<String>) : ObtainiumPreparation()
    class Refusal(val result: ObtainiumResult) : ObtainiumPreparation()
}

/** The explicit official-website action's outcome: Android accepted the ordinary HTTPS view, or refused it. */
internal enum class ObtainiumWebsite { Opened, Refused }

/**
 * Bounded adapter for handing off a reviewed HTTPS source to the external Obtainium application.
 */
internal class ObtainiumBridge(context: Context) {
    // Keep only the applicationContext as required by baseline, ensuring no UI Activity leakage.
    private val app = context.applicationContext

    companion object {
        private const val TARGET_PACKAGE = "dev.imranr.obtainium"
        const val MAX_URL_LENGTH = 2048

        /** The official installation site, opened only by its own explicit action; never an Add fallback. */
        private const val OFFICIAL_WEBSITE = "https://obtainium.imranr.dev/"

        // Official Obtainium signing certificate SHA-256 published in baseline 257.
        private val OFFICIAL_CERT_SHA256 = "B353601F6A1D5FD6603AE2F50BE80CF301367B86B6AB8B1F66243DA96CD57362"
            .chunked(2)
            .map { it.toInt(16).toByte() }
            .toByteArray()

        private fun usable(info: ApplicationInfo): Boolean =
            info.packageName == TARGET_PACKAGE && info.enabled &&
                info.flags and ApplicationInfo.FLAG_SUSPENDED == 0

        private fun eligible(info: ActivityInfo?): Boolean =
            info != null && info.packageName == TARGET_PACKAGE && info.enabled && info.exported &&
                info.applicationInfo?.let(::usable) == true

        // Below Android 13 only the int-flags form exists; the branch uses the newer form from 13 on.
        @Suppress("DEPRECATION")
        private fun getAppInfo(pm: PackageManager): android.content.pm.ApplicationInfo =
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                pm.getApplicationInfo(TARGET_PACKAGE, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                pm.getApplicationInfo(TARGET_PACKAGE, 0)
            }

        // Below Android 13 only the int-flags form exists; the branch uses the newer form from 13 on.
        @Suppress("DEPRECATION")
        private fun queryIntent(pm: PackageManager, intent: Intent): List<android.content.pm.ResolveInfo> =
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
            } else {
                pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }

        /**
         * True when [source] is one scalar HTTPS address within bounds (baseline 257): at most [MAX_URL_LENGTH]
         * characters, no control, whitespace or backslash, a host, no user-info or fragment, and no nested Obtainium
         * action, plain or percent-encoded. Never trimmed, lowercased or repaired; pure, so the dialog shows the same
         * verdict the adapter applies.
         *
         * Only printable ASCII is accepted, as RFC 3986 spells an address (anything else arrives percent-encoded): an
         * invisible or direction-reversing character could make the address shown for review read differently from the
         * one sent, and a lookalike letter could pass for the real host (IMP-17.03, baseline 493). The nested-action
         * search decodes every layer of percent-encoding, so `obt%61inium%3A` and `obtainium%253a` are refused too.
         */
        fun validSource(source: String): Boolean {
            if (source.isEmpty() || source.length > MAX_URL_LENGTH) return false

            for (c in source) {
                if (c <= ' ' || c > '~' || c == '\\' || c.isWhitespace() || c.isISOControl()) {
                    return false
                }
            }
            // A source carrying another Obtainium action (a hostile link's parameter) is never handed on (baseline 257).
            if (carriesObtainiumAction(source)) {
                return false
            }

            return try {
                val uri = URI(source)
                // Case-insensitive scheme check avoids mutating/lowercasing the original validated source string
                if (uri.scheme == null || !uri.scheme.equals("https", ignoreCase = true)) false
                else if (uri.host.isNullOrEmpty()) false
                else if (uri.userInfo != null) false
                else if (uri.fragment != null) false
                else true
            } catch (_: URISyntaxException) {
                false
            }
        }

        /**
         * True when any percent-decoding layer of [source] names the Obtainium scheme. Each layer only shortens the
         * text, so the search ends within [MAX_URL_LENGTH] / 3 layers; an escape that is not two hex digits stays as
         * written, exactly as the receiving decoder would leave it.
         */
        private fun carriesObtainiumAction(source: String): Boolean {
            var layer = source
            while (true) {
                if (layer.contains("obtainium:", ignoreCase = true)) return true
                val decoded = percentDecodedOnce(layer)
                if (decoded == layer) return false
                layer = decoded
            }
        }

        /** One layer of %XX decoding, byte for character; only the ASCII scheme name matters to the caller. */
        private fun percentDecodedOnce(text: String): String {
            val out = StringBuilder(text.length)
            var i = 0
            while (i < text.length) {
                val high = if (text[i] == '%' && i + 2 < text.length) Character.digit(text[i + 1], 16) else -1
                val low = if (high >= 0) Character.digit(text[i + 2], 16) else -1
                if (low >= 0) {
                    out.append((high * 16 + low).toChar())
                    i += 3
                } else {
                    out.append(text[i])
                    i += 1
                }
            }
            return out.toString()
        }
    }

    /** The documented Add request for exactly [source], built by the URI builder, never by concatenation. */
    private fun addUri(source: String): Uri = Uri.Builder()
        .scheme("obtainium")
        .authority("add")
        .appendQueryParameter("url", source)
        .build()

    /**
     * One full package check (baseline 257): installed in this profile, enabled and not suspended, signed by the
     * official certificate, and every eligible exported handler of the official package for [intent]. Returns the
     * eligible handler class names, or the named refusal.
     */
    private fun check(pm: PackageManager, intent: Intent): Pair<Set<String>?, ObtainiumResult?> {
        val appInfo = try {
            getAppInfo(pm)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: PackageManager.NameNotFoundException) {
            return null to ObtainiumResult.Missing
        } catch (e: RuntimeException) {
            return null to ObtainiumResult.Unavailable
        }

        // Disabled or suspended app maps to Unsupported, not Missing
        if (!usable(appInfo)) {
            return null to ObtainiumResult.Unsupported
        }

        val isTrusted = try {
            pm.hasSigningCertificate(TARGET_PACKAGE, OFFICIAL_CERT_SHA256, PackageManager.CERT_INPUT_SHA256)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: RuntimeException) {
            return null to ObtainiumResult.Unavailable
        }

        if (!isTrusted) {
            return null to ObtainiumResult.Untrusted
        }

        val resolved = try {
            queryIntent(pm, intent)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: RuntimeException) {
            return null to ObtainiumResult.Unavailable
        }

        // All eligible handlers, never merely the first resolved one: each must be the official package's own enabled,
        // exported activity in an enabled, non-suspended official app.
        val handlers = resolved.mapNotNull { it.activityInfo?.takeIf(::eligible)?.name }.toSet()
        return if (handlers.isEmpty()) null to ObtainiumResult.Unsupported else handlers to null
    }

    /**
     * The off-main preflight for [source] (baseline 257 UI R1): validation and the full package check, sending
     * nothing. Call [dispatch] from the live foreground UI with its result.
     */
    fun prepare(source: String): ObtainiumPreparation {
        if (!validSource(source)) return ObtainiumPreparation.Refusal(ObtainiumResult.InvalidSource)
        val intent = Intent(Intent.ACTION_VIEW, addUri(source)).setPackage(TARGET_PACKAGE)
        val (handlers, refusal) = check(app.packageManager, intent)
        return if (handlers != null) ObtainiumPreparation.Prepared(source, handlers)
            else ObtainiumPreparation.Refusal(refusal ?: ObtainiumResult.Unavailable)
    }

    /**
     * Sends [prepared]'s exact source, once (baseline 257 UI R1). Called on the main thread by the live foreground UI
     * right after its own ownership checks. Immediately before sending, the package, signer and handlers are checked
     * again and the handler must still be one prepared; the explicit component then receives the documented Add
     * intent. [ObtainiumResult.OpenedForReview] means only that Android accepted it.
     */
    fun dispatch(prepared: ObtainiumPreparation.Prepared): ObtainiumResult {
        val source = prepared.source
        if (!validSource(source)) return ObtainiumResult.InvalidSource
        val uri = addUri(source)
        val intent = Intent(Intent.ACTION_VIEW, uri).setPackage(TARGET_PACKAGE)
        val (handlers, refusal) = check(app.packageManager, intent)
        if (handlers == null) return refusal ?: ObtainiumResult.Unavailable
        val target = handlers.filter { it in prepared.handlers }.minOrNull() ?: return ObtainiumResult.Unsupported

        val explicitIntent = Intent(Intent.ACTION_VIEW, uri)
        explicitIntent.component = ComponentName(TARGET_PACKAGE, target)
        explicitIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        return try {
            com.goldenageretro.launcher.CompanionLaunches.start(app, explicitIntent)
            ObtainiumResult.OpenedForReview
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            ObtainiumResult.Refused
        }
    }

    /** Preflight and send in one call, for callers without a separate live UI step. */
    fun add(source: String): ObtainiumResult = when (val prepared = prepare(source)) {
        is ObtainiumPreparation.Prepared -> dispatch(prepared)
        is ObtainiumPreparation.Refusal -> prepared.result
    }

    /**
     * Opens the official Obtainium website, and only it, through an ordinary HTTPS view the user's browser handles
     * (baseline 257). An explicit action of its own; never chosen because Obtainium is missing or refused.
     */
    fun openWebsite(): ObtainiumWebsite {
        val intent = Intent(Intent.ACTION_VIEW, OFFICIAL_WEBSITE.toUri())
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            com.goldenageretro.launcher.CompanionLaunches.start(app, intent)
            ObtainiumWebsite.Opened
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            ObtainiumWebsite.Refused
        }
    }
}
