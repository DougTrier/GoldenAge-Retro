/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.Context
import android.content.pm.PackageManager
import java.security.MessageDigest

/** An emulator edition borrows a benchmark package ID. Package text alone must never change the benchmark's role. */
internal object BorrowedEmulatorPackages {
    const val PACKAGE = "com.antutu.ABenchMark"
    const val ACTIVITY = "org.citra.emu.ui.EmulationActivity"
    // Public certificate fingerprint from the exact upstream StorageAccess_Antutu edition; not a private key.
    private val reviewed = setOf("5ebda360d963001a31b3a062b6151f7d38345d8da49540e74895825ed0ca5e1a")

    fun conditional(pkg: String): Boolean = pkg == PACKAGE

    fun matches(pkg: String, activity: String, currentSigners: Set<String>): Boolean =
        pkg == PACKAGE && activity == ACTIVITY && currentSigners == reviewed

    /** Checked again through the normal availability fence, including before final dispatch. No APK file read. */
    fun allows(context: Context, route: EmulatorRoute): Boolean = !conditional(route.packageName) ||
        matches(route.packageName, route.activity, signers(context))

    /** Fresh current-user metadata, never a cached package-name classification. No activity is started. */
    fun installed(context: Context): Boolean {
        val route = EmulatorRoutes.ALL.singleOrNull { it.id == "citra-antutu.gamepath" } ?: return false
        return EmulatorAvailability(context).entryPoint(route)
    }

    @Suppress("DEPRECATION") // Int flags support every admitted Android version, including before API33.
    private fun signers(context: Context): Set<String> = try {
        val info = context.packageManager.getPackageInfo(PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES)
        val signatures = info.signingInfo?.apkContentsSigners
        if (signatures?.size != 1) emptySet() else {
            val bytes = signatures.single().toByteArray()
            if (bytes.size !in 1..131_072) emptySet() else setOf(MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it.toInt() and 255) })
        }
    } catch (_: Exception) { emptySet() }
}
