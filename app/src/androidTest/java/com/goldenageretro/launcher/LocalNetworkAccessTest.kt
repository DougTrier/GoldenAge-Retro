/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.pm.PackageManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.android.LocalNetworkAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real permission state and adversarial pending-action ownership (baseline 96); no saved permission answer. */
@RunWith(AndroidJUnit4::class)
class LocalNetworkAccessTest {
    @Test fun backgroundingDropsTheAnswerAndKeepsTheOutstandingRequestExclusive() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val pending = com.goldenageretro.bbs.android.ui.PendingNetworkAction()
        lateinit var registry: androidx.lifecycle.LifecycleRegistry
        val owner = object : androidx.lifecycle.LifecycleOwner {
            override val lifecycle: androidx.lifecycle.Lifecycle get() = registry
        }
        registry = androidx.lifecycle.LifecycleRegistry(owner)
        registry.handleLifecycleEvent(androidx.lifecycle.Lifecycle.Event.ON_CREATE)
        registry.handleLifecycleEvent(androidx.lifecycle.Lifecycle.Event.ON_START)
        val watch = pending.watch(registry)
        try {
        var started = 0
        assertTrue(pending.begin { started++ })
        registry.handleLifecycleEvent(androidx.lifecycle.Lifecycle.Event.ON_STOP)
        repeat(100) { assertFalse(pending.begin { started++ }) }
        pending.finish()
        assertEquals(0, started)
        registry.handleLifecycleEvent(androidx.lifecycle.Lifecycle.Event.ON_START)
        assertTrue(pending.begin { started++ })
        pending.finish()
        assertEquals(1, started)
        } finally { watch.close() }
        }
    }
    @Test fun currentCandidatesHonorActualPermission() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        java.net.DatagramSocket().use { socket ->
            val candidates = com.goldenageretro.bbs.android.AndroidBbs.candidates(socket, LocalNetworkAccess.allowed(context))
            val local = candidates.filter { it.address.isSiteLocalAddress || it.address.isLinkLocalAddress }
            if (!LocalNetworkAccess.allowed(context)) assertTrue("denied local addresses are not advertised", local.isEmpty())
            else if (Build.MODEL.contains("sdk_gphone")) assertTrue("emulator LAN address is advertised", local.isNotEmpty())
        }
    }
    /** Disposable emulator only: a real host echo receiver is opened explicitly for this planned run. */
    @Test fun actualLanUdpFollowsThePlatformsCurrentPermission() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("this LAN fixture is emulator-only", Build.FINGERPRINT.contains("generic") ||
            Build.MODEL.contains("sdk_gphone"))
        java.net.DatagramSocket().use { socket ->
            socket.soTimeout = 2_000
            val bytes = "goldenage-local-permission".toByteArray(Charsets.UTF_8)
            val packet = java.net.DatagramPacket(bytes, bytes.size, java.net.InetAddress.getByName("10.0.2.2"), 18996)
            if (LocalNetworkAccess.allowed(context)) {
                socket.send(packet)
                val reply = java.net.DatagramPacket(ByteArray(64), 64)
                socket.receive(reply)
                assertEquals(String(bytes, Charsets.UTF_8), String(reply.data, 0, reply.length, Charsets.UTF_8))
            } else {
                var refused = false
                try { socket.send(packet) } catch (_: java.io.IOException) { refused = true }
                assertTrue("denied LAN UDP must fail at the socket", refused)
            }
        }
    }

    @Test fun manifestAndActualPermissionAgree() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        assertTrue(info.requestedPermissions?.contains(LocalNetworkAccess.PERMISSION) == true)
        assertEquals(Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(LocalNetworkAccess.PERMISSION) ==
            PackageManager.PERMISSION_GRANTED, LocalNetworkAccess.allowed(context))
    }

    @Test fun mashingCannotReplaceOrDuplicateThePendingAction() {
        val pending = com.goldenageretro.bbs.android.ui.PendingNetworkAction()
        var original = 0
        var replacement = 0
        assertTrue(pending.begin { original++ })
        repeat(100) { assertFalse(pending.begin { replacement++ }) }
        pending.finish()
        pending.finish()
        assertEquals(1, original)
        assertEquals(0, replacement)
    }

    @Test fun leavingBeforeTheAnswerNeverStartsTheAction() {
        val pending = com.goldenageretro.bbs.android.ui.PendingNetworkAction()
        var started = 0
        assertTrue(pending.begin { started++ })
        pending.close()
        repeat(100) { pending.finish() }
        assertFalse(pending.begin { started++ })
        assertEquals(0, started)
    }

    @Test fun anExplicitLaterActionCanFollowAnAnsweredRequest() {
        val pending = com.goldenageretro.bbs.android.ui.PendingNetworkAction()
        var started = 0
        repeat(2) {
            assertTrue(pending.begin { started++ })
            pending.finish()
        }
        assertEquals(2, started)
    }
}
