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
import android.os.Process
import android.system.Os
import android.system.OsConstants
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.goldenageretro.security.DraftDeathFixture.bytes
import com.goldenageretro.security.DraftDeathFixture.digest
import com.goldenageretro.security.DraftDeathFixture.hex
import com.goldenageretro.security.DraftDeathFixture.id
import com.goldenageretro.security.DraftDeathFixture.ordinary
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*

/**
 * Actual process termination inside the person's explicit credential-store replacement
 * (`VaultRecoveryCoordinator.replace`, IMP-17.01, baseline 528), then fresh-process recovery.
 *
 * Allocation, preparation, selection and completion re-derive their exact requests from the full
 * durable intent, and their in-step deaths already have matrices of their own; this family cuts at
 * each of their ends. The intent's own publication is different — until its rename nothing durable
 * names it — so every one of its steps is cut here, through the coordinator itself.
 *
 * At every cut: the damaged generation is byte for byte as it was, the ordinary provider rows are
 * untouched, startup neither starts nor finishes nor selects a partial replacement, and the
 * explicit request then finishes exactly once — one fresh generation, the durable intent resumed
 * rather than replaced, an unpublished one preserved rather than adopted or deleted.
 */
internal class RecoveryReplacementProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        if (request.cut == LEGACY) {
            val f = VaultJournalFixture(request.session, create = request.phase == "kill")
            if (request.phase == "kill") killLegacy(f, request) else verifyLegacy(f, request)
            return
        }
        val f = ProviderActivationFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") kill(f, request) else verify(f, request)
    }

    private suspend fun kill(f: ProviderActivationFixture, request: JournalDeathRequest) {
        val v = f.vault; val session = request.session
        success(v.open()); success(f.owner.bindProviderStore(f.ordinary))
        val adapter = ProviderCredentials(f.owner, f.ordinary)
        for ((role, text) in listOf("provider" to "old-secret", "neighbor" to "neighbor-secret")) {
            val target = configuration(f, session, role); val bytes = text.toByteArray()
            try { ok(adapter.put(target, ok(adapter.observe(target.providerId)), bytes)) } finally { bytes.fill(0) }
        }
        val oldVault = success(f.owner.status()).vault
        val keys = keys(v.database) // Named while the journal still opens, for exact cleanup later.
        v.closeOwner()
        val damaged = generations(v.sandbox).single()
        Os.remove(File(damaged, "journal.anchor").path)
        assertTrue(VaultJournal.open(v.context) is VaultJournalResult.Failure) // Absorb whatever a refused open does.
        val marker = JSONObject().put("format", 1).put("session", session.toString()).put("cut", request.cut)
            .put("damaged", damaged.name).put("tree", tree(damaged)).put("oldVault", oldVault.toString())
            .put("provider", ordinary(f.ordinary, id(session, "provider")))
            .put("neighbor", ordinary(f.ordinary, id(session, "neighbor")))
            .put("oldFinal", hex(File(container(v.sandbox), "replacement.bin").readBytes())).put("keys", keys)
        fun terminate() {
            val container = container(v.sandbox)
            val staged = File(container, "replacement.pending/record.bin")
            marker.put("pid", Process.myPid()).put("final", hex(File(container, "replacement.bin").readBytes()))
                .put("stage", if (staged.exists()) hex(staged.readBytes()) else "")
                .put("stageInode", if (staged.exists()) Os.lstat(staged.path).st_ino else 0L)
            DraftDeathFixture.writeMarker(File(v.sandbox, MARKER), marker)
            trace("CUT_REACHED session=$session cut=${request.cut} pid=${Process.myPid()}")
            Process.killProcess(Process.myPid()); error("Process kill returned")
        }
        // One publication probe serves the intent and both phases; the step that ran last names which.
        var stage = "Intent"; var phases = 0
        VaultAllocationProbe.callback = { step -> stage = "Allocation"; if (request.cut == "$PREFIX$stage${step.name}") terminate() }
        VaultPreparationProbe.callback = { step, _ -> stage = "Preparation"; if (request.cut == "$PREFIX$stage${step.name}") terminate() }
        VaultPhaseProbe.callback = { step ->
            if (step == VaultPhaseStep.ReadinessVerified) { phases++; stage = if (phases == 1) "Selection" else "Completion" }
        }
        VaultPublicationProbe.callback = { step -> if (request.cut == "$PREFIX$stage${step.name}") terminate() }
        success(VaultRecoveryCoordinator.reopen(v.context))
        if (request.cut == AFTER_REPLY) terminate()
        error("Replacement boundary not reached: ${request.cut}")
    }

    private suspend fun verify(f: ProviderActivationFixture, request: JournalDeathRequest) {
        val v = f.vault; val session = request.session
        val marker = DraftDeathFixture.readMarker(File(v.sandbox, MARKER))
        DraftDeathFixture.checkMarker(marker, request, policy = false)
        var fresh: File? = null; var passed = false
        try {
            val damaged = File(container(v.sandbox), marker.getString("damaged"))
            val tree = marker.getString("tree")
            assertEquals("the damaged generation is exactly as the killed process left it", tree, tree(damaged))
            assertEquals("recovery never writes provider rows", marker.getString("provider"), ordinary(f.ordinary, id(session, "provider")))
            assertEquals(marker.getString("neighbor"), ordinary(f.ordinary, id(session, "neighbor")))
            val final = bytes(marker.getString("final"))
            val resumed = if (final.contentEquals(bytes(marker.getString("oldFinal")))) null
                else VaultControlCodec.decode(final) as VaultControlRecord.Replacement
            val unpublished = bytes(marker.getString("stage")).takeIf { resumed == null && it.isNotEmpty() }
            val completed = request.cut == COMPLETED || request.cut == AFTER_REPLY

            // Ordinary startup neither starts nor finishes the replacement, and never selects a partial one.
            val before = generations(v.sandbox)
            repeat(2) {
                val opened = VaultJournal.open(v.context)
                if (completed) success(success(opened).close()) else assertTrue("startup refuses ${request.cut}", opened is VaultJournalResult.Failure)
            }
            assertEquals("startup never adds or removes a generation", before, generations(v.sandbox))
            assertEquals(tree, tree(damaged))
            assertEquals(completed, selection(v.context)?.kind == VaultStartupSelection.Kind.Selected)

            // The person's request finishes it exactly once.
            val owner = success(VaultRecoveryCoordinator.reopen(v.context))
            success(v.open())
            val roots = generations(v.sandbox)
            assertEquals("the damaged generation and exactly one fresh one", 2, roots.size)
            val created = roots.single { it != damaged }
            fresh = created
            resumed?.let { assertEquals("a durable intent is resumed, never replaced by a second", it.candidate.root.toString(), created.name) }
            assertEquals(VaultStartupSelection.Kind.Selected, selection(v.context)?.kind)
            assertEquals(created.name, selection(v.context)?.root?.root.toString())
            assertEquals(tree, tree(damaged))
            val container = container(v.sandbox)
            val retained = File(container, VaultControlSlot.Retained0.fileName)
            if (unpublished != null) {
                val record = File(retained, "record.bin")
                assertArrayEquals("an unpublished intent is kept byte for byte, never adopted or deleted", unpublished, record.readBytes())
                assertEquals(marker.getLong("stageInode"), Os.lstat(record.path).st_ino)
            } else assertFalse("nothing to preserve, nothing preserved", retained.exists())
            assertFalse(File(container, VaultControlSlot.ReplacementPending.fileName).exists())
            assertNotEquals(marker.getString("oldVault"), success(owner.status()).vault.toString())
            assertEquals(marker.getString("provider"), ordinary(f.ordinary, id(session, "provider")))

            // An old reference releases nothing; deliberate re-entry works and leaves the neighbour alone.
            success(owner.bindProviderStore(f.ordinary))
            val config = configuration(f, session, "provider")
            val oldReference = checkNotNull(f.ordinary.read(config.providerId).record?.reference)
            assertTrue(owner.withProviderSecret(f.ordinary, config.providerId, oldReference) { _, _ ->
                fail("an old reference must release nothing")
            } is VaultJournalResult.Failure)
            val replaced = ProviderCredentials(owner, f.ordinary)
            val bytes = "re-entered".toByteArray()
            try { ok(replaced.put(config, ok(replaced.observe(config.providerId)), bytes)) } finally { bytes.fill(0) }
            assertEquals("re-entered", ok(replaced.use(ok(replaced.observe(config.providerId)),
                checkNotNull(config.credentialScope())) { it.toString(Charsets.UTF_8) }))
            assertEquals(marker.getString("neighbor"), ordinary(f.ordinary, id(session, "neighbor")))

            // Asking again changes nothing: no second intent, no third generation.
            val intent = File(container, "replacement.bin").readBytes()
            v.closeOwner()
            success(VaultRecoveryCoordinator.reopen(v.context)); success(v.open())
            assertEquals(roots, generations(v.sandbox)); assertArrayEquals(intent, File(container, "replacement.bin").readBytes())
            assertEquals(tree, tree(damaged))
            trace("RECOVERED session=$session cut=${request.cut} killedPid=${marker.getInt("pid")} freshPid=${Process.myPid()} " +
                "damagedExact=true startupInert=true oneFreshGeneration=true intentResumedOrPreserved=true providerRowsKept=true")
            passed = true
        } finally {
            v.closeOwner()
            fresh?.let { deleteKeys(v.context, File(it, "journal.db")) }
            if (passed) deleteRecorded(v.context, marker.getJSONArray("keys"))
            f.finish(passed)
        }
    }

    /** The first durable act beside a retained v1 root, exactly the call replace makes, then death. */
    private suspend fun killLegacy(f: VaultJournalFixture, request: JournalDeathRequest) {
        f.createLegacyVault(VaultJournalFixture.LegacyStage.RowsOpenWithKey)
        val keys = keys(f.database)
        repeat(2) { failure(VaultJournalFailure.RecoveryRequired, VaultJournal.open(f.context)) }
        val marker = JSONObject().put("format", 1).put("session", request.session.toString()).put("cut", request.cut)
            .put("tree", tree(legacy(f.sandbox))).put("keys", keys)
        assertTrue(VaultFiles.createRecoveryContainer(f.context) is VaultFileResult.Success)
        marker.put("pid", Process.myPid())
        DraftDeathFixture.writeMarker(File(f.sandbox, MARKER), marker)
        trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
        Process.killProcess(Process.myPid()); error("Process kill returned")
    }

    private suspend fun verifyLegacy(f: VaultJournalFixture, request: JournalDeathRequest) {
        val marker = DraftDeathFixture.readMarker(File(f.sandbox, MARKER))
        DraftDeathFixture.checkMarker(marker, request, policy = false)
        val tree = marker.getString("tree"); val v1 = legacy(f.sandbox)
        assertEquals(tree, tree(v1))
        assertTrue(container(f.sandbox).isDirectory)
        assertEquals("an empty container beside v1 is not a replacement", 0, container(f.sandbox).list()!!.size)
        repeat(2) { assertTrue(VaultJournal.open(f.context) is VaultJournalResult.Failure) }
        assertEquals(0, container(f.sandbox).list()!!.size); assertEquals(tree, tree(v1))
        assertNotEquals(VaultStartupSelection.Kind.Selected, selection(f.context)?.kind)

        val owner = success(VaultRecoveryCoordinator.reopen(f.context))
        success(f.open())
        val root = generations(f.sandbox).single()
        assertEquals(VaultStartupSelection.Kind.Selected, selection(f.context)?.kind)
        assertEquals(root.name, selection(f.context)?.root?.root.toString())
        assertEquals("the legacy root is byte for byte where it was", tree, tree(v1))
        f.request(binding = id(request.session, "binding")).use { success(f.stage(it)) }
        val vault = success(owner.status()).vault
        f.closeOwner()
        success(VaultRecoveryCoordinator.reopen(f.context))
        assertEquals(vault, success(success(f.open()).status()).vault)
        assertEquals(listOf(root), generations(f.sandbox)); assertEquals(tree, tree(v1))
        f.closeOwner()
        deleteRecorded(f.context, marker.getJSONArray("keys"))
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} freshPid=${Process.myPid()} " +
            "legacyExact=true startupInert=true oneFreshGeneration=true")
        f.close()
    }

    private fun configuration(f: ProviderActivationFixture, session: UUID, role: String) =
        f.configuration(id = id(session, role), enabled = true)

    private fun legacy(sandbox: File) = File(sandbox, "credential-vault/v1")
    private fun container(sandbox: File) = File(sandbox, "credential-vault/v2")
    private fun generations(sandbox: File): List<File> = container(sandbox).listFiles().orEmpty().filter { child ->
        child.isDirectory && runCatching { UUID.fromString(child.name).toString() == child.name }.getOrDefault(false)
    }.sortedBy { it.name }

    private suspend fun selection(context: Context): VaultStartupSelection? =
        VaultStartupSelection.inspect((VaultStartupInspection.inspect(context) as VaultFileResult.Success).value)

    /** Digest of bytes, modes and inode identities of one exact synthetic tree, without following links. */
    private fun tree(root: File): String = digest(Files.walk(root.toPath()).use { paths ->
        paths.map { path ->
            val file = path.toFile()
            val stat = Os.lstat(file.path)
            val content = if (OsConstants.S_ISREG(stat.st_mode)) digest(file.readBytes()) else "directory"
            "${file.relativeTo(root).path}|${stat.st_dev}|${stat.st_ino}|${stat.st_mode}|$content"
        }.sorted().toArray().joinToString("\n")
    })

    /** Every key one journal names, recorded as data so a later process can delete exactly those. */
    private fun keys(journal: File): JSONArray = JSONArray().also { keys ->
        BundledSQLiteDriver().open(journal.path).use { db ->
            db.prepare("SELECT keyId FROM admission_epochs").use { while (it.step()) keys.put("mac:${VaultSql.id(it.getBlob(0))}") }
            db.prepare("SELECT keyId FROM secret_generations").use { while (it.step()) keys.put("aes:${VaultSql.id(it.getBlob(0))}") }
        }
    }

    private fun deleteKeys(context: Context, journal: File) {
        if (journal.isFile) deleteRecorded(context, keys(journal))
    }

    private fun deleteRecorded(context: Context, keys: JSONArray) {
        for (index in 0 until keys.length()) {
            val (kind, text) = keys.getString(index).split(':', limit = 2)
            val id = UUID.fromString(text)
            val deleted = if (kind == "mac") KeystoreRequestMac(context).deleteRetired(EpochKey(id))
                else KeystoreRecords(context).deleteRevoked(GenerationKey(id))
            assertTrue(deleted is VaultCryptoResult.Success)
        }
    }

    private fun <T> ok(result: CredentialResult<T>): T {
        assertTrue("Expected success, got $result", result is CredentialResult.Success)
        return (result as CredentialResult.Success).value
    }

    companion object {
        private const val PREFIX = "RecoveryReplace"
        private const val COMPLETED = "${PREFIX}CompletionVerified"
        private const val AFTER_REPLY = "${PREFIX}AfterReply"
        private const val LEGACY = "${PREFIX}LegacyContainerCreated"
        private const val MARKER = "replacement-death.json"

        val cuts: Set<String> = VaultPublicationStep.entries.map { "${PREFIX}Intent${it.name}" }.toSet() +
            setOf("${PREFIX}AllocationVerified", "${PREFIX}PreparationVerified", "${PREFIX}SelectionVerified",
                COMPLETED, AFTER_REPLY, LEGACY)
    }
}
