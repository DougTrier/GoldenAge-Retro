/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import com.goldenageretro.persistence.ProviderAuthentication
import com.goldenageretro.persistence.ProviderConnection
import com.goldenageretro.persistence.ProviderCredentialReference
import com.goldenageretro.persistence.ProviderNetworkScope
import com.goldenageretro.persistence.ProviderRead
import com.goldenageretro.persistence.ProviderRecord
import com.goldenageretro.persistence.ProviderStatus
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Pure synthetic observations, not secret use or a live-vault replacement/revocation qualification. */
class ProviderCredentialSnapshotBinding971Test {
    @Test fun independentLiteralBindsTheReviewedOwnerFields971() {
        val snapshot = original()
        // Python struct/ASCII writeUTF + hashlib, independently authored160 bytes under the971 layout.
        assertEquals("f883944813fe8d6fcfed8132901b33a068d75007aefbc397767e3100cb1cc118",
            snapshot.observationFingerprint)
        assertEquals("ProviderCredentialSnapshot", snapshot.toString())
        assertEquals(snapshot.observationFingerprint, snapshot.observationFingerprint)
    }

    @Test fun sameRevisionOtherOwnerCannotMatch971() {
        val original = original()
        val observed = original.observed
        val record = checkNotNull(observed.read.record)
        fun snapshot(vault: UUID = observed.vault, epoch: UUID = observed.epoch,
            read: ProviderRead = observed.read, secret: Long = observed.secretRevision) =
            ProviderCredentialSnapshot(original.authority, original.provider,
                VaultProviderObservation(vault, epoch, read, secret), false)
        val variants = linkedMapOf(
            "authority" to ProviderCredentialSnapshot("owner-b", original.provider, observed, false),
            "vault" to snapshot(vault = id(100)), "epoch" to snapshot(epoch = id(101)),
            "provider" to ProviderCredentialSnapshot(original.authority, id(102), observed, false),
            "ordinary generation" to snapshot(read = ProviderRead(ProviderStatus(id(103), 99, 1), record)),
            "row revision" to snapshot(read = ProviderRead(observed.read.status,
                ProviderRecord(8, record.configuration, record.reference, null))),
            "secret revision" to snapshot(secret = 10),
            "pending" to ProviderCredentialSnapshot(original.authority, original.provider, observed, true),
            "reference" to snapshot(read = ProviderRead(observed.read.status,
                ProviderRecord(7, record.configuration, ProviderCredentialReference(id(1), id(104), 9), null))),
            "absence" to snapshot(read = ProviderRead(observed.read.status, null), secret = 0),
        )
        for ((label, changed) in variants) assertNotEquals("changed $label must not retain a binding",
            original.observationFingerprint, changed.observationFingerprint)
    }

    @Test fun unrelatedOrdinaryClockDoesNotChangeProviderBinding971() {
        val original = original()
        val observed = original.observed
        val changedRead = ProviderRead(ProviderStatus(observed.read.status.generation, 1000, 999), observed.read.record)
        val changed = ProviderCredentialSnapshot(original.authority, original.provider,
            VaultProviderObservation(observed.vault, observed.epoch, changedRead, observed.secretRevision), false)
        assertEquals(original.observationFingerprint, changed.observationFingerprint)
    }

    private fun original(): ProviderCredentialSnapshot {
        val configuration = checkNotNull(ProviderConnection.create(id(3), "Synthetic", true,
            "https://example.com", ProviderNetworkScope.PublicInternet, ProviderAuthentication.Bearer))
        val read = ProviderRead(ProviderStatus(id(4), 99, 1),
            ProviderRecord(7, configuration, ProviderCredentialReference(id(1), id(2), 9), null))
        return ProviderCredentialSnapshot("owner-a", id(3), VaultProviderObservation(id(1), id(2), read, 9), false)
    }

    private fun id(value: Long) = UUID(0, value)
}
