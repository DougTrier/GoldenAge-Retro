/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class CompanionRefreshTest {
    @get:Rule val ui = createComposeRule()

    /** Keep the real host and foreground checks. An unavailable display service always resolves locally. */
    @Test fun focusAndResumeRecheckDisplaysWithoutRecomposingAnUnchangedShell() {
        val owner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }
        val checks = AtomicInteger()
        val commits = AtomicInteger()
        val surface = AtomicReference<CompanionSurface>()
        ui.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        ui.setContent {
            val context = LocalContext.current
            val local = remember(context) {
                object : ContextWrapper(context) {
                    override fun getSystemService(name: String): Any? {
                        if (name != Context.DISPLAY_SERVICE) return super.getSystemService(name)
                        checks.incrementAndGet()
                        return null
                    }
                }
            }
            CompositionLocalProvider(LocalContext provides local, LocalLifecycleOwner provides owner) {
                val current = rememberCompanionSurface()
                SideEffect {
                    commits.incrementAndGet()
                    surface.set(current)
                }
            }
        }
        ui.waitUntil(5_000) { surface.get()?.resolved == true }
        val baseline = ui.runOnIdle { commits.get() }
        fun checkRefresh(change: () -> Unit) {
            val before = ui.runOnIdle { checks.get().also { change() } }
            ui.waitUntil(5_000) { checks.get() > before }
            ui.runOnIdle {
                assertEquals(baseline, commits.get())
                assertNull(surface.get().display)
            }
        }
        checkRefresh { surface.get().occupation.focusRevision++ }
        checkRefresh {
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        ui.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.DESTROYED }
    }
}
