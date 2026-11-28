/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.system.Os
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.util.UUID
import org.junit.Assert.*

/** Production-prepared synthetic candidate; exact fixture keys only, never an alias sweep. */
internal class VaultPhaseFixture(val prepared: VaultPreparationFixture) : AutoCloseable {
    val layout get() = prepared.layout
    val context get() = prepared.context
    val intent get() = prepared.intent
    val root get() = prepared.root
    suspend fun request(kind: VaultPhaseKind) = checkNotNull(VaultPhasePublication.create(layout.observe(), intent, kind))
    suspend fun publish(kind: VaultPhaseKind) = VaultJournal.publishReplacementPhase(context, request(kind))
    fun target(kind: VaultPhaseKind) = File(layout.container, kind.target.fileName)
    fun stage(kind: VaultPhaseKind) = File(layout.container, kind.pending.fileName)
    fun checkPreserved() {
        assertArrayEquals(VaultControlCodec.encode(intent), File(layout.container, "replacement.bin").readBytes())
        assertArrayEquals(VaultPreparationFixture.SOURCE,
            File(layout.container, "${UUID(0, 10)}/journal.db").readBytes())
        assertArrayEquals(layout.retained, layout.marker.readBytes())
    }
    suspend fun checkPublished(kind: VaultPhaseKind) {
        checkPreserved()
        assertArrayEquals(kind.bytes(intent), target(kind).readBytes())
        assertFalse(stage(kind).exists())
        assertEquals(kind.after, VaultReplacementPhases(intent).inspect(layout.observe()))
    }
    override fun close() {
        VaultPhaseProbe.callback = null; VaultPublicationProbe.callback = null
        prepared.close()
    }
    companion object {
        suspend fun create(kind: VaultPhaseKind, prior: Boolean = false, maximum: Boolean = false,
            layout: VaultArchiveFixture = VaultArchiveFixture()): VaultPhaseFixture {
            if (maximum) for (id in listOf(20L, 30L)) {
                VaultArchiveFixture.mkdir(File(layout.container, UUID(0, id).toString()))
            }
            if (prior) {
                val operation = UUID(0, 77)
                layout.source(VaultControlSlot.Selected, VaultControlCodec.encode(VaultControlRecord.Selection(
                    operation, VaultRootIdentity(UUID(0, 10), UUID(0, 11)), emptyList())))
                layout.source(VaultControlSlot.Completed, VaultControlCodec.encode(VaultControlRecord.Completion(
                    operation, VaultControlDigest(ByteArray(32) { 1 }), VaultControlDigest(ByteArray(32) { 2 }))))
            }
            val prepared = VaultPreparationFixture.create(layout)
            try {
                success(prepared.prepare())
                val fixture = VaultPhaseFixture(prepared)
                if (kind == VaultPhaseKind.Completion) success(fixture.publish(VaultPhaseKind.Selection))
                return fixture
            } catch (error: Throwable) { prepared.close(); throw error }
        }
    }
}
