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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Actual startup metadata snapshots qualify policy; normal open is not yet routed through this classifier. */
class VaultStartupSelectionAndroidTest {
    private suspend fun observe(context: android.content.Context) =
        (VaultStartupInspection.inspect(context) as VaultFileResult.Success).value

    @Test fun actualPreparationAndSelectionRemainFencedUntilCompletion() = runBlocking<Unit> {
        VaultPhaseFixture.create(VaultPhaseKind.Selection, maximum = true).use { f ->
            assertNull(VaultStartupSelection.inspect(observe(f.context)))
            success(f.publish(VaultPhaseKind.Selection))
            assertNull(VaultStartupSelection.inspect(observe(f.context)))
            success(f.publish(VaultPhaseKind.Completion))
            val route = checkNotNull(VaultStartupSelection.inspect(observe(f.context)))
            assertEquals(VaultStartupSelection.Kind.Selected, route.kind)
            assertEquals(f.intent.candidate, route.root)
            f.checkPreserved()
        }
    }

    @Test fun completedStageStillFencesUntilExactHistoricalCleanup() = runBlocking<Unit> {
        VaultPhaseFixture.create(VaultPhaseKind.Completion).use { f ->
            success(f.publish(VaultPhaseKind.Completion))
            f.layout.source(VaultControlSlot.CompletedPending, null)
            assertNull(VaultStartupSelection.inspect(observe(f.context)))
            success(f.publish(VaultPhaseKind.Completion))
            assertEquals(f.intent.candidate, VaultStartupSelection.inspect(observe(f.context))?.root)
            f.checkPreserved()
        }
    }

    @Test fun missingFinalNeverSelectsRetainedMaterialAndLaterRecordsRemainUntouched() = runBlocking<Unit> {
        VaultPhaseFixture.create(VaultPhaseKind.Completion).use { f ->
            success(f.publish(VaultPhaseKind.Completion))
            val later = File(f.root, "records/${UUID.randomUUID()}.record")
            VaultArchiveFixture.mkdir(later)
            val file = File(later, "envelope.bin")
            val bytes = byteArrayOf(91, 7, 4)
            VaultArchiveFixture.write(file, bytes)
            assertEquals(f.intent.candidate, VaultStartupSelection.inspect(observe(f.context))?.root)
            for (slot in listOf(VaultControlSlot.Selected, VaultControlSlot.Replacement, VaultControlSlot.Completed)) {
                val final = File(f.layout.container, slot.fileName)
                val held = File(f.layout.sandbox, "held-control")
                Os.rename(final.path, held.path)
                try { assertNull(VaultStartupSelection.inspect(observe(f.context))) }
                finally { Os.rename(held.path, final.path) }
            }
            assertArrayEquals(bytes, file.readBytes())
            f.checkPreserved()
        }
    }

    @Test fun freshAndLegacyAreDistinctAndAnyV2PresenceFencesLegacy() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            assertEquals(VaultStartupSelection.Kind.Fresh,
                VaultStartupSelection.inspect(observe(f.context))?.kind)
            // Normal opening no longer creates v1, so the legacy layout is built through the
            // retained legacy primitive that explicit recovery still uses.
            val files = (VaultFiles.open(f.context, allowCreate = true) as VaultFileResult.Success).value
            val vault = (files.prepareJournal(allowCreate = true) as VaultFileResult.Success).value.vault
            val legacy = checkNotNull(VaultStartupSelection.inspect(observe(f.context)))
            assertEquals(VaultStartupSelection.Kind.Legacy, legacy.kind)
            assertEquals(VaultRootIdentity(null, vault), legacy.root)
            VaultArchiveFixture.mkdir(File(f.directory.parentFile, "v2"))
            assertNull(VaultStartupSelection.inspect(observe(f.context)))
        }
    }
}
