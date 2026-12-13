/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class LibraryScanNotificationTest {
    @get:Rule val ui = createComposeRule()

    private class Requests(val unavailable: Boolean = false) : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry get() = this
        val pending = mutableListOf<Int>()
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
            options: ActivityOptionsCompat?) {
            check(contract is ActivityResultContracts.RequestPermission)
            assertEquals(android.Manifest.permission.POST_NOTIFICATIONS, input)
            pending += requestCode
            if (unavailable) throw android.content.ActivityNotFoundException()
        }
    }

    @Test fun aMissingPermissionDialogDoesNotPreventEitherScan() {
        val requests = Requests(unavailable = true)
        val starts = mutableListOf<Boolean>()
        lateinit var scan: (Boolean) -> Unit
        ui.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides requests) {
                scan = rememberScanStart(shouldAsk = { true }) { starts += it }
            }
        }
        ui.runOnIdle {
            scan(false)
            scan(true)
            assertEquals(listOf(false, true), starts)
            assertEquals(1, requests.pending.size)
        }
    }

    @Test fun aRefusalRunsTheRequestedScanOnceAndDoesNotPromptOnRescan() {
        val requests = Requests()
        val starts = mutableListOf<Boolean>()
        lateinit var scan: (Boolean) -> Unit
        ui.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides requests) {
                scan = rememberScanStart(shouldAsk = { true }) { starts += it }
            }
        }
        ui.runOnIdle {
            scan(true)
            scan(false)
            assertEquals(emptyList<Boolean>(), starts)
            requests.dispatchResult(requests.pending.single(), false)
            assertEquals(listOf(true), starts)
        }
        ui.runOnIdle {
            scan(false)
            assertEquals(listOf(true, false), starts)
            assertEquals(1, requests.pending.size)
        }
    }
}
