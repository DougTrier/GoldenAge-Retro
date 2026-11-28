/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.pm.LauncherApps
import android.os.Build
import android.os.Handler
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.apps.AppsNativeCalls
import com.goldenageretro.launcher.apps.InstalledApps
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Closure388 (baselines 244, 303, 305, 388; INV-19/20/21/89/90/127/191): InstalledApps.watch's stop retires the exact
 * product-created callback's authority before it unregisters, for each injected unregister failure: an ordinary
 * RuntimeException is absorbed, while a CancellationException and a fatal Error escape. Registration is Android's own
 * (the default native call); only unregistration carries a labelled, test-local injected failure, never a claim that
 * Android refused it. The captured callback is invoked directly on the main thread as a test-local probe, never as an
 * Android event. The real native registration is always unregistered in finally. Root opts in on an isolated emulator.
 */
@RunWith(AndroidJUnit4::class)
class AppsUnregisterRefusalTest {
    companion object {
        private const val OPT_IN_ARG = "goldenageAppsFailurePaths"
        private const val OPT_IN = "closure388-root-owned"
    }

    /** A fatal Error injected at unregistration, distinct from any Error Android or the runtime could raise. */
    private class InjectedFatal(message: String) : Error(message)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private lateinit var myUser: UserHandle

    @Before fun prerequisites() {
        assertEquals("prerequisite: execution requires $OPT_IN_ARG=$OPT_IN", OPT_IN,
            InstrumentationRegistry.getArguments().getString(OPT_IN_ARG))
        assertTrue("prerequisite: isolated emulator hardware (ranchu/goldfish)",
            Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        assertEquals("prerequisite: this process runs as GoldenAge's own UID", target.applicationInfo.uid, Process.myUid())
        assertNotNull("prerequisite: LauncherApps", target.getSystemService(LauncherApps::class.java))
        assertNotNull("prerequisite: UserManager", target.getSystemService(UserManager::class.java))
        myUser = Process.myUserHandle()
    }

    /**
     * Ordinary, cancellation and fatal injected unregister failures, each on a fresh InstalledApps with a genuine native
     * registration: the captured callback acts while registered, its authority is already retired when unregistration
     * is attempted, the failure is absorbed or escapes exactly as the boundary says, and afterwards it still cannot act.
     */
    @Test fun stopRetiresTheExactCallbackBeforeEveryInjectedUnregisterFailure() {
        val failures = listOf<Pair<String, () -> Throwable>>(
            "ordinary" to { IllegalStateException("injected ordinary unregister failure (not an Android refusal)") },
            "cancellation" to { CancellationException("injected cancellation during unregister (not an Android refusal)") },
            "fatal" to { InjectedFatal("injected fatal Error during unregister (not an Android refusal)") },
        )
        for ((kind, make) in failures) retiresBeforeFailure(kind, make(), escapes = kind != "ordinary")
    }

    private fun retiresBeforeFailure(kind: String, failure: Throwable, escapes: Boolean) {
        val changes = AtomicInteger()
        var registeredOn: LauncherApps? = null
        var captured: LauncherApps.Callback? = null
        var attempts = 0
        var sameCallback = false
        var countAtFailure: Int? = null
        fun probe(callback: LauncherApps.Callback) = callback.onPackageChanged(target.packageName, myUser)
        val calls = object : AppsNativeCalls by AppsNativeCalls.NATIVE {
            override fun register(launcher: LauncherApps, callback: LauncherApps.Callback, handler: Handler) {
                AppsNativeCalls.NATIVE.register(launcher, callback, handler)
                registeredOn = launcher
                captured = callback
            }
            override fun unregister(launcher: LauncherApps, callback: LauncherApps.Callback) {
                attempts++
                sameCallback = callback === captured && launcher === registeredOn
                // Authority must already be retired when unregistration is attempted.
                probe(callback)
                countAtFailure = changes.get()
                throw failure
            }
        }
        val installed = InstalledApps(target, calls)
        var stop: (() -> Unit)? = null
        try {
            instrumentation.runOnMainSync { stop = installed.watch { changes.incrementAndGet() } }
            assertNotNull("$kind: Android's genuine registration succeeded and a stop was returned", stop)
            val callback = checkNotNull(captured) { "$kind: the product-created callback was captured" }
            assertNotNull("$kind: registered on Android's LauncherApps", registeredOn)

            instrumentation.runOnMainSync { probe(callback) }
            assertEquals("$kind: the captured callback acts while registered", 1, changes.get())

            var escaped: Throwable? = null
            instrumentation.runOnMainSync { escaped = runCatching { checkNotNull(stop)() }.exceptionOrNull() }
            assertEquals("$kind: unregistration was attempted exactly once", 1, attempts)
            assertTrue("$kind: unregistration targeted exactly the captured callback and service", sameCallback)
            assertEquals("$kind: authority was retired before the injected failure", 1, countAtFailure)
            if (escapes) assertSame("$kind: the injected failure escapes stop", failure, escaped)
            else assertNull("$kind: the ordinary injected failure is absorbed", escaped)

            instrumentation.runOnMainSync { probe(callback) }
            assertEquals("$kind: the retired callback cannot act after stop", 1, changes.get())
        } finally {
            val callback = captured
            val launcher = registeredOn
            if (callback != null && launcher != null) {
                instrumentation.runOnMainSync { AppsNativeCalls.NATIVE.unregister(launcher, callback) }
            }
        }
    }
}
