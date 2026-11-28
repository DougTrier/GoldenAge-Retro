/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.content.Context
import android.system.Os
import android.system.OsConstants
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/**
 * The explicit recovery coordinator against real files, journals and Keystore keys (IMP-17.01 R1).
 *
 * Every case asks the same questions of a damaged store: does ordinary startup leave it alone, does
 * the explicit request produce a fresh generation that opens, is the damaged generation still there
 * byte for byte, is an old reference refused, and are the ordinary library/settings rows untouched.
 */
class VaultRecoveryCoordinatorTest {
    private enum class Damage { CorruptJournal, MissingAnchor }

    private suspend fun selection(context: Context): VaultStartupSelection? =
        VaultStartupSelection.inspect((VaultStartupInspection.inspect(context) as VaultFileResult.Success).value)

    private fun parent(f: VaultJournalFixture) = File(f.sandbox, "credential-vault")
    private fun container(f: VaultJournalFixture) = File(parent(f), "v2")
    private fun generations(f: VaultJournalFixture): List<File> = container(f).listFiles().orEmpty().filter { child ->
        child.isDirectory && runCatching { UUID.fromString(child.name).toString() == child.name }.getOrDefault(false)
    }.sortedBy { it.name }

    /** Bytes, modes and inode identities of one exact synthetic tree, without following links. */
    private fun tree(root: File): List<String> = Files.walk(root.toPath()).use { paths ->
        paths.map { path ->
            val file = path.toFile()
            val stat = Os.lstat(file.path)
            val content = if (OsConstants.S_ISREG(stat.st_mode)) MessageDigest.getInstance("SHA-256")
                .digest(file.readBytes()).joinToString("") { "%02x".format(it) } else "directory"
            "${file.relativeTo(root).path}|${stat.st_dev}|${stat.st_ino}|${stat.st_mode}|$content"
        }.sorted().toArray().map { it as String }
    }

    /** The live journal's own sidecars change on every open; everything else must not. */
    private fun withoutLiveJournal(lines: List<String>) = lines.filter { "journal.db" !in it }

    /** One generation's recorded keys, read from its journal while it can still be read. */
    private class GenerationKeys(val epochs: List<EpochKey>, val records: List<GenerationKey>)

    private fun keysOf(journal: File): GenerationKeys? {
        if (!journal.isFile) return null
        val epochs = ArrayList<EpochKey>()
        val records = ArrayList<GenerationKey>()
        BundledSQLiteDriver().open(journal.path).use { db ->
            db.prepare("SELECT keyId FROM admission_epochs").use { while (it.step()) epochs += EpochKey(VaultSql.id(it.getBlob(0))) }
            db.prepare("SELECT keyId FROM secret_generations").use { while (it.step()) records += GenerationKey(VaultSql.id(it.getBlob(0))) }
        }
        return GenerationKeys(epochs, records)
    }

    /** Deletes exactly those keys; a key already gone is fine (the delete then finds nothing). */
    private fun delete(context: Context, keys: GenerationKeys) {
        keys.epochs.forEach { assertTrue(KeystoreRequestMac(context).deleteRetired(it) is VaultCryptoResult.Success) }
        keys.records.forEach { assertTrue(KeystoreRecords(context).deleteRevoked(it) is VaultCryptoResult.Success) }
    }

    /** Keys of a generation the fixture cannot resolve once two roots exist; exact recorded rows only. */
    private fun deleteKeys(context: Context, journal: File) { keysOf(journal)?.let { delete(context, it) } }

    private fun damage(root: File, kind: Damage) = when (kind) {
        Damage.CorruptJournal -> File(root, "journal.db").writeBytes(ByteArray(8192) { 0x5A })
        Damage.MissingAnchor -> Os.remove(File(root, "journal.anchor").path)
    }

    private fun <T> ok(result: CredentialResult<T>): T {
        assertTrue("Expected success, got $result", result is CredentialResult.Success)
        return (result as CredentialResult.Success).value
    }

    @Test fun aRetainedLegacyRootIsPreservedAsTheSourceOfAnExplicitReplacement() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            val legacy = f.createLegacyVault(VaultJournalFixture.LegacyStage.RowsOpenWithKey)
            val v1 = File(parent(f), "v1")
            val before = tree(v1)
            // Ordinary startup refuses and never starts a recovery: no container, no change to v1.
            repeat(2) { failure(VaultJournalFailure.RecoveryRequired, VaultJournal.open(f.context)) }
            assertFalse("startup must not create a container", container(f).exists())
            assertEquals(before, tree(v1))

            val reopened = success(VaultRecoveryCoordinator.reopen(f.context))
            success(f.open()) // Bind fixture cleanup to the cached owner and its new keys.
            val status = success(reopened.status())
            assertNotEquals("the replacement is a fresh vault", legacy, status.vault)
            assertEquals("the legacy root is byte-for-byte where it was", before, tree(v1))
            val route = checkNotNull(selection(f.context))
            assertEquals(VaultStartupSelection.Kind.Selected, route.kind)
            assertEquals(generations(f).single().name, route.root?.root.toString())

            // The fresh generation admits new work and survives an ordinary restart.
            f.request(binding = UUID.randomUUID()).use { success(f.stage(it)) }
            f.closeOwner()
            assertEquals(status.vault, success(success(f.open()).status()).vault)
            assertEquals(before, tree(v1))
        }
    }

    @Test fun aDamagedSelectedGenerationIsKeptWhileAFreshOneReplacesIt() = runBlocking<Unit> {
        for (kind in Damage.entries) {
            val f = ProviderActivationFixture(); var passed = false; var fresh: File? = null
            // The damaged generation's keys are read before it is damaged (a corrupt journal cannot be read after), and
            // deleted at the end: the fixture cannot resolve them once a fresh generation exists (baseline 567).
            var damagedKeys: GenerationKeys? = null
            try {
                success(f.vault.open()); success(f.owner.bindProviderStore(f.ordinary))
                val adapter = ProviderCredentials(f.owner, f.ordinary)
                val config = f.configuration(enabled = true); val neighbor = f.configuration(enabled = true)
                for ((target, text) in listOf(config to "old-secret", neighbor to "neighbor-secret")) {
                    val bytes = text.toByteArray()
                    try { ok(adapter.put(target, ok(adapter.observe(target.providerId)), bytes)) } finally { bytes.fill(0) }
                }
                val old = success(f.owner.status())
                val oldReference = checkNotNull(f.ordinary.read(config.providerId).record?.reference)
                val rows = listOf(config, neighbor).map { checkNotNull(f.ordinary.read(it.providerId).record) }
                f.vault.closeOwner()
                val damaged = generations(f.vault).single()
                damagedKeys = keysOf(File(damaged, "journal.db"))
                damage(damaged, kind)
                // Absorb whatever a refused ordinary open does, then require repeated startup to be inert.
                assertTrue(VaultJournal.open(f.vault.context) is VaultJournalResult.Failure)
                val before = tree(damaged)
                assertTrue("startup refuses $kind", VaultJournal.open(f.vault.context) is VaultJournalResult.Failure)
                assertEquals("startup never starts a replacement for $kind", listOf(damaged), generations(f.vault))
                assertEquals(before, tree(damaged))

                val owner = success(VaultRecoveryCoordinator.reopen(f.vault.context))
                success(f.vault.open())
                fresh = generations(f.vault).single { it != damaged }
                assertEquals("the damaged generation is byte-for-byte unchanged after $kind", before, tree(damaged))
                val status = success(owner.status())
                assertNotEquals(old.vault, status.vault)
                assertEquals(fresh.name, checkNotNull(selection(f.vault.context)).root?.root.toString())

                // Library/settings rows are exactly as they were: the coordinator never writes them.
                for ((expected, provider) in rows.zip(listOf(config, neighbor))) {
                    val actual = checkNotNull(f.ordinary.read(provider.providerId).record)
                    assertEquals(expected.revision, actual.revision); assertEquals(expected.reference, actual.reference)
                    assertArrayEquals(expected.configuration.encode(), actual.configuration.encode())
                }

                // An old reference names the retained vault and is refused, releasing nothing.
                success(owner.bindProviderStore(f.ordinary))
                val replaced = ProviderCredentials(owner, f.ordinary)
                assertTrue(owner.withProviderSecret(f.ordinary, config.providerId, oldReference) { _, _ ->
                    fail("an old reference must release nothing")
                } is VaultJournalResult.Failure)
                val stale = ok(replaced.observe(config.providerId))
                assertTrue(replaced.use(stale, checkNotNull(config.credentialScope())) { fail("old login") } is CredentialResult.Failure)

                // Deliberate re-entry works and leaves the neighbor's row alone until its own re-entry.
                val bytes = "re-entered".toByteArray()
                try { ok(replaced.put(config, stale, bytes)) } finally { bytes.fill(0) }
                assertEquals("re-entered", ok(replaced.use(ok(replaced.observe(config.providerId)),
                    checkNotNull(config.credentialScope())) { it.toString(Charsets.UTF_8) }))
                assertEquals(rows[1].reference, f.ordinary.read(neighbor.providerId).record?.reference)
                assertEquals(before, tree(damaged))
                passed = true
            } finally {
                f.vault.closeOwner()
                fresh?.let { deleteKeys(f.vault.context, File(it, "journal.db")) }
                damagedKeys?.let { delete(f.vault.context, it) }
                f.finish(passed)
            }
        }
    }

    @Test fun anInterruptedReplacementFencesStartupAndResumesOnlyOnRequest() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open()); f.closeOwner()
            val damaged = generations(f).single()
            damage(damaged, Damage.MissingAnchor)
            val before = tree(damaged)
            VaultPublicationProbe.callback = { step ->
                if (step == VaultPublicationStep.Verified) throw IOException("synthetic lost reply")
            }
            try {
                failure(VaultJournalFailure.OutcomeUnknown, VaultRecoveryCoordinator.replace(f.context))
            } finally { VaultPublicationProbe.callback = null }
            // The intent is durable but nothing is selected: startup stays fenced and does not resume it.
            repeat(2) { assertTrue(VaultJournal.open(f.context) is VaultJournalResult.Failure) }
            assertNull("an in-progress replacement is never classified Selected", selection(f.context))
            assertEquals(listOf(damaged), generations(f))
            var fresh: File? = null
            try {
                success(VaultRecoveryCoordinator.reopen(f.context))
                success(f.open())
                fresh = generations(f).single { it != damaged }
                assertEquals("the resume completes the one recorded request, no second candidate", 2, generations(f).size)
                assertEquals(before, tree(damaged))
                assertEquals(VaultStartupSelection.Kind.Selected, selection(f.context)?.kind)
            } finally {
                f.closeOwner()
                fresh?.let { deleteKeys(f.context, File(it, "journal.db")) }
            }
        }
    }

    /**
     * Baseline 528. A request cut inside its own intent publication: before the rename that intent
     * never became durable, so its stage is preserved byte for byte and a fresh intent follows; after
     * the rename the same intent is finished. Startup stays inert in between, and the request then
     * leaves exactly one fresh generation — asking again adds none.
     */
    @Test fun aReplacementCutInsideItsIntentPublicationFinishesExactlyOnceOnRequest() = runBlocking<Unit> {
        val published = setOf(VaultPublicationStep.Published, VaultPublicationStep.BeforeStageRemoval)
        for (cut in listOf(VaultPublicationStep.FirstAppendWritten, VaultPublicationStep.BeforePublish) + published) {
            VaultJournalFixture().use { f ->
                success(f.open()); f.closeOwner()
                val damaged = generations(f).single()
                damage(damaged, Damage.MissingAnchor)
                assertTrue(VaultJournal.open(f.context) is VaultJournalResult.Failure)
                val before = tree(damaged)
                val genesis = File(container(f), "replacement.bin").readBytes()
                var reached = false
                VaultPublicationProbe.callback = { step ->
                    if (!reached && step == cut) { reached = true; throw IOException("synthetic cut") }
                }
                try { failure(VaultJournalFailure.OutcomeUnknown, VaultRecoveryCoordinator.replace(f.context)) }
                finally { VaultPublicationProbe.callback = null }
                val final = File(container(f), "replacement.bin").readBytes()
                assertEquals("$cut", cut in published, !final.contentEquals(genesis))
                val staged = File(container(f), "replacement.pending/record.bin").takeIf { it.exists() }?.readBytes()
                repeat(2) { assertTrue(VaultJournal.open(f.context) is VaultJournalResult.Failure) }
                assertEquals(listOf(damaged), generations(f)); assertEquals(before, tree(damaged))

                var fresh: File? = null
                try {
                    success(VaultRecoveryCoordinator.reopen(f.context))
                    success(f.open())
                    val created = generations(f).single { it != damaged }
                    fresh = created
                    val retained = File(container(f), VaultControlSlot.Retained0.fileName)
                    if (cut in published) {
                        val intent = VaultControlCodec.decode(final) as VaultControlRecord.Replacement
                        assertEquals("$cut: the durable intent is finished, never replaced", intent.candidate.root.toString(), created.name)
                        assertFalse(retained.exists())
                    } else assertArrayEquals("$cut: the unpublished intent is preserved, never adopted",
                        checkNotNull(staged), File(retained, "record.bin").readBytes())
                    assertFalse(File(container(f), VaultControlSlot.ReplacementPending.fileName).exists())
                    assertEquals(VaultStartupSelection.Kind.Selected, selection(f.context)?.kind)
                    assertEquals(before, tree(damaged))
                    f.closeOwner()
                    success(VaultRecoveryCoordinator.reopen(f.context)); success(f.open())
                    assertEquals("$cut: asking again adds nothing", 2, generations(f).size)
                } finally {
                    f.closeOwner()
                    fresh?.let { deleteKeys(f.context, File(it, "journal.db")) }
                }
            }
        }
    }

    /** Baseline 528. An unpublished stage with every retained-control slot taken refuses and moves nothing. */
    @Test fun anUnpublishedStageWithEveryRetainedSlotTakenRefusesAndChangesNothing() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open()); f.closeOwner()
            val damaged = generations(f).single()
            damage(damaged, Damage.MissingAnchor)
            for (slot in listOf(VaultControlSlot.Retained0, VaultControlSlot.Retained1, VaultControlSlot.Retained2)) {
                VaultArchiveFixture.mkdir(File(container(f), slot.fileName))
            }
            assertTrue(VaultJournal.open(f.context) is VaultJournalResult.Failure)
            VaultPublicationProbe.callback = { step -> if (step == VaultPublicationStep.RecordComplete) throw IOException("synthetic cut") }
            try { failure(VaultJournalFailure.OutcomeUnknown, VaultRecoveryCoordinator.replace(f.context)) }
            finally { VaultPublicationProbe.callback = null }
            val before = tree(parent(f))
            failure(VaultJournalFailure.BudgetExceeded, VaultRecoveryCoordinator.replace(f.context))
            assertEquals("a refusal moves nothing and removes nothing", before, tree(parent(f)))
            assertEquals(listOf(damaged), generations(f))
        }
    }

    @Test fun aHealthyVaultIsReturnedAndNeverReplaced() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            val original = success(success(f.open()).status()); f.closeOwner()
            val root = generations(f).single(); val before = withoutLiveJournal(tree(container(f)))
            val reopened = success(VaultRecoveryCoordinator.reopen(f.context))
            success(f.open())
            assertEquals(original.vault, success(reopened.status()).vault)
            assertEquals(listOf(root), generations(f))
            f.closeOwner()
            assertEquals("a healthy layout is not rewritten", before, withoutLiveJournal(tree(container(f))))
        }
    }

    @Test fun aLiveOwnerMakesReplacementBusyAndChangesNothing() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            val before = withoutLiveJournal(tree(container(f)))
            failure(VaultJournalFailure.Busy, VaultRecoveryCoordinator.replace(f.context))
            assertEquals(before, withoutLiveJournal(tree(container(f))))
            assertEquals(1, generations(f).size)
        }
    }

    @Test fun theRetainedRootCeilingRefusesRatherThanDroppingTheOldest() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            VaultArchiveFixture.mkdir(parent(f)); VaultArchiveFixture.mkdir(container(f))
            repeat(VaultControlRecord.MAX_PRESERVED + 1) {
                VaultArchiveFixture.mkdir(File(container(f), UUID.randomUUID().toString()))
            }
            val before = tree(parent(f))
            repeat(2) { assertTrue(VaultJournal.open(f.context) is VaultJournalResult.Failure) }
            failure(VaultJournalFailure.BudgetExceeded, VaultRecoveryCoordinator.replace(f.context))
            assertEquals("a refusal writes nothing and removes nothing", before, tree(parent(f)))
        }
    }
}
