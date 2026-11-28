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
import android.content.Intent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.core.net.toUri
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import com.goldenageretro.launcher.launch.RetroArchCoreAccessResult
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Exercises the real shared ActivityResult return path without external UI, grants or provider writes (281). */
class CoreAccessSelectionTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private class ReturnedPicker(private val code: Int, private val data: Intent?) : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry get() = this
        var launches = 0
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
            options: ActivityOptionsCompat?) {
            launches++
            dispatchResult(requestCode, code, data)
        }
    }

    private fun returned(code: Int, data: Intent?, owned: Boolean, expected: List<RetroArchCoreAccessResult?>) {
        val registry = ReturnedPicker(code, data)
        val context = ui.activity
        val before = context.contentResolver.persistedUriPermissions.map { Triple(it.uri, it.isReadPermission, it.isWritePermission) }.toSet()
        val results = mutableListOf<RetroArchCoreAccessResult?>()
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val request = RetroArchCoreAccessRequest("com.retroarch.ra32", "RetroArch", "com.example.absent281",
            "/data/user/0/com.retroarch.ra32", "0".repeat(64), "content://com.example.absent281/document/cores".toUri())
        // Admission was owned when selection opened; owner may retire before Android delivers its result.
        var live = true
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) {
                CoreAccessSelection(theme, request, owns = { live }, resolve = {
                    live = owned
                    ComponentName(context, MainActivity::class.java)
                }) { results += it }
            }
        } }
        ui.waitUntil(5_000) { registry.launches == 1 }
        ui.waitForIdle()
        assertEquals(expected, results)
        assertEquals(1, registry.launches)
        assertEquals(before, context.contentResolver.persistedUriPermissions.map { Triple(it.uri, it.isReadPermission, it.isWritePermission) }.toSet())
    }

    @Test fun anUnreadablePickerResultCompletesAsRejectedWithoutTakingPermissions() {
        returned(Activity.RESULT_OK, Intent().setData("content://com.example.absent281/tree/cores".toUri()), true,
            listOf(RetroArchCoreAccessResult.Rejected))
    }

    @Test fun aMissingPickerPayloadCompletesAsRejectedWithoutTakingPermissions() {
        returned(Activity.RESULT_OK, null, true, listOf(RetroArchCoreAccessResult.Rejected))
    }

    @Test fun pickerCancellationCompletesAsCancellationWithoutTakingPermissions() {
        returned(Activity.RESULT_CANCELED, null, true, listOf(null))
    }

    @Test fun aReturnAfterOwnerRetirementCannotCompleteTheOldRequest() {
        returned(Activity.RESULT_OK, Intent().setData("content://com.example.absent281/tree/cores".toUri()), false, emptyList())
    }
}
