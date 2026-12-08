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

import com.goldenageretro.bbs.BbsEngine
import com.goldenageretro.bbs.BbsState
import com.goldenageretro.bbs.BbsStateStore
import com.goldenageretro.peer.IdentityKey
import com.goldenageretro.peer.noise.P256Dh
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Verifies [BbsService.runningFlow] emits null -> live -> null transitions in sync with [BbsService.current]. */
class BbsServiceRunningFlowTest {
    @get:Rule val temp = TemporaryFolder()

    @After fun reset() {
        BbsService.publishEngine(null)
    }

    private fun testIdentity(): IdentityKey {
        val kp = KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
        return object : IdentityKey {
            override val publicKey: ByteArray = kp.public.encoded
            override fun sign(data: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
                initSign(kp.private); update(data); sign()
            }
        }
    }

    @Test fun runningFlowEmitsStandbyToLiveToStandbyTransitions() = runBlocking {
        BbsService.publishEngine(null)
        val observed = ArrayList<BbsEngine?>()
        val collector = launch(Dispatchers.Unconfined) {
            BbsService.runningFlow.collect { observed += it }
        }
        val engine = BbsEngine(
            identity = testIdentity(),
            sealKeys = P256Dh.generateKeyPair(),
            state = BbsState.open(BbsStateStore(File(temp.root, "bbs-state"), syncFolder = {}), clock = { 1_000L }),
            relays = emptyList(),
            name = "Test BBS",
            welcome = "Hello",
            clock = { 1_000L },
            candidates = { emptyList() },
        )

        BbsService.publishEngine(engine)
        assertSame(engine, BbsService.current)
        assertSame(engine, BbsService.runningFlow.value)

        BbsService.publishEngine(null)
        assertNull(BbsService.current)
        assertNull(BbsService.runningFlow.value)

        collector.cancel()
        assertEquals(listOf(null, engine, null), observed)
    }
}
