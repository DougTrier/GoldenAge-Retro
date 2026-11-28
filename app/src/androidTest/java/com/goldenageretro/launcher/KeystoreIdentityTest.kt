/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.peer.IdentityRead
import com.goldenageretro.launcher.peer.KeyHome
import com.goldenageretro.launcher.peer.KeystoreIdentity
import com.goldenageretro.peer.HandshakeOutcome
import com.goldenageretro.peer.PeerHandshake
import com.goldenageretro.peer.PeerIdentity
import com.goldenageretro.peer.Signatures
import com.goldenageretro.peer.VersionRange
import java.security.KeyStore
import java.security.PrivateKey
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Step 1b (IMPLEMENTATION-BASELINE-58): the device identity in Android Keystore, and a handshake between two of them. */
@RunWith(AndroidJUnit4::class)
class KeystoreIdentityTest {
    private val a = "goldenage.peer.test.a"
    private val b = "goldenage.peer.test.b"

    @After fun clean() { KeystoreIdentity.forget(a); KeystoreIdentity.forget(b) }

    @Test fun anIdentityIsMadeOnceAndReadBackTheSame() {
        KeystoreIdentity.forget(a)
        assertEquals(IdentityRead.None, KeystoreIdentity.read(a))
        val made = (KeystoreIdentity.create(a) as IdentityRead.Ready).identity
        val again = (KeystoreIdentity.read(a) as IdentityRead.Ready).identity
        assertArrayEquals("the same key, so the same number", made.publicKey, again.publicKey)
        assertArrayEquals("create never replaces an existing key", made.publicKey, (KeystoreIdentity.create(a) as IdentityRead.Ready).identity.publicKey)
        val sig = made.sign("hello".toByteArray())
        assertTrue("the signature passes our strict checks", Signatures.verify(made.publicKey, "hello".toByteArray(), sig))
    }

    @Test fun thePrivateKeyNeverLeavesKeystore() {
        KeystoreIdentity.create(a)
        val private = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(a, null) as PrivateKey
        assertNull("no exportable private key material (INV-221)", private.encoded)
        val home = (KeystoreIdentity.read(a) as IdentityRead.Ready).identity.home
        println("peer identity key home on this device: $home")
        assertTrue("reported: $home", home != KeyHome.UNKNOWN)
    }

    @Test fun replacingIsExplicitAndGivesANewNumber() {
        val first = (KeystoreIdentity.create(a) as IdentityRead.Ready).identity
        val second = (KeystoreIdentity.replace(a) as IdentityRead.Ready).identity
        assertTrue("a new key", !first.publicKey.contentEquals(second.publicKey))
        assertTrue("so a new number", PeerIdentity.fingerprintOf(first.publicKey).let { f ->
            com.goldenageretro.bbs.BbsNumber.of(f) != com.goldenageretro.bbs.BbsNumber.of(PeerIdentity.fingerprintOf(second.publicKey)) })
    }

    @Test fun twoKeystoreIdentitiesCompleteTheHandshake() {
        val caller = (KeystoreIdentity.create(a) as IdentityRead.Ready).identity
        val bbs = (KeystoreIdentity.create(b) as IdentityRead.Ready).identity
        val v = VersionRange(1, 1)
        val initiator = PeerHandshake.Initiator(caller, v, expected = PeerIdentity.fingerprintOf(bbs.publicKey))
        val responder = PeerHandshake.Responder(bbs, v)
        val callerSide = initiator.receive(responder.receive(initiator.start())!!) as HandshakeOutcome.Verified
        val bbsSide = responder.finish(callerSide.finalMessage!!) as HandshakeOutcome.Verified
        assertArrayEquals(caller.publicKey, bbsSide.peer.publicKey)
        assertArrayEquals("hi".toByteArray(), bbsSide.session.open(callerSide.session.seal("hi".toByteArray())))
    }
}
