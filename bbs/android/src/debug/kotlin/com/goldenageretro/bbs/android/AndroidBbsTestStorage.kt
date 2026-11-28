/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import java.io.File
import java.util.UUID

/** Debug-only real storage for native UI tests; never moves the person's original state or call book. */
object AndroidBbsTestStorage {
    /**
     * Baseline 1164: the app under test must not be the device's Home app. As Home it is brought up in the test's own
     * process, which marks the BBS in front, and a test cannot close it; a run that was interrupted after making it
     * Home left these tests failing for reasons that named neither ("BBS storage is in use"). Said plainly here
     * instead.
     */
    fun requireNotHome(context: Context) {
        val home = context.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY,
        )?.activityInfo?.packageName
        check(home != context.packageName) {
            "${context.packageName} is this device's Home app, and these BBS tests need another launcher as " +
                "Home. Give Home back to the device's own launcher (the nightly does so before its passes) and run " +
                "again."
        }
    }

    /** Allocates an owned cache directory and acquires storage before an activity or call can use it. */
    fun open(context: Context): Lease {
        requireNotHome(context)
        val cache = context.applicationContext.cacheDir.canonicalFile
        val directory = File(cache, "bbs-fixture-${UUID.randomUUID()}")
        check(directory.mkdir()) { "Could not create BBS fixture storage" }
        check(directory.canonicalFile.parentFile == cache) { "BBS fixture escaped the app cache" }
        return Lease(directory, AndroidBbs.useStorageForTesting(directory))
    }

    /**
     * Takes up again the fixture storage named [name] that [open] made in an earlier process of this app, which the host
     * ended before it could close it (QA-09.15, IMPLEMENTATION-BASELINE-540): only an existing `bbs-fixture-<uuid>` folder
     * directly in the app cache, never a link or anything else.
     */
    fun resume(context: Context, name: String): Lease {
        requireNotHome(context)
        check(FIXTURE.matches(name)) { "Not a BBS fixture folder name" }
        val cache = context.applicationContext.cacheDir.canonicalFile
        val directory = File(cache, name)
        check(directory.isDirectory) { "The BBS fixture storage is missing" }
        check(directory.canonicalFile == directory.absoluteFile && directory.canonicalFile.parentFile == cache) {
            "BBS fixture escaped the app cache"
        }
        return Lease(directory, AndroidBbs.useStorageForTesting(directory))
    }

    private val FIXTURE = Regex("bbs-fixture-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    /** Restores original cached objects only after the test's activity, service and caller are gone. */
    class Lease internal constructor(val directory: File, private val restore: () -> Unit) : AutoCloseable {
        override fun close() = restore()
    }
}
