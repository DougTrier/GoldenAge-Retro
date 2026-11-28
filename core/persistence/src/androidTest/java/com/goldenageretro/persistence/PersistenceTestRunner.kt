/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Process
import androidx.test.runner.AndroidJUnitRunner
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** Explicitly invoked only by the owned-AVD harness; never included in an application/library release. */
class PersistenceTestRunner : AndroidJUnitRunner() {
    private lateinit var arguments: Bundle
    override fun onCreate(arguments: Bundle?) {
        // Every batched published-library page is also read game by game and must match (IMPLEMENTATION-BASELINE-51).
        LibraryProjectionSelections.crossCheck = true
        this.arguments = Bundle(arguments ?: Bundle())
        super.onCreate(arguments)
    }

    override fun onStart() {
        if (arguments.containsKey("bulkDeath829")) {
            try {
                val passed = runBlocking { LibraryBulkDeath829(targetContext, ::trace).run(arguments) }
                finish(Activity.RESULT_OK, Bundle().apply { putString("passed", passed) })
            } catch (failure: Throwable) {
                TransactionProbe.onStep = { _, _ -> }
                trace(failure.stackTraceToString().take(8192))
                finish(Activity.RESULT_CANCELED, Bundle().apply {
                    putString("failure", "${failure.javaClass.simpleName}: ${failure.message}")
                })
            }
            return
        }
        if (arguments.containsKey("migrationHarness757")) {
            try {
                val passed = runBlocking { MigrationProcessDeath757(targetContext, ::trace).run(arguments) }
                finish(Activity.RESULT_OK, Bundle().apply { putString("passed", passed) })
            } catch (failure: Exception) {
                UpgradeProbe.onStep = {}
                trace(failure.stackTraceToString().take(8192))
                finish(Activity.RESULT_CANCELED, Bundle().apply {
                    putString("failure", "${failure.javaClass.simpleName}: ${failure.message}")
                })
            }
            return
        }
        if (arguments.containsKey("knownGoodCopyHarness752")) {
            try {
                val passed = runBlocking { KnownGoodCopyProcessDeath752Test(targetContext, ::trace).run(arguments) }
                finish(Activity.RESULT_OK, Bundle().apply { putString("passed", passed) })
            } catch (failure: Exception) {
                KnownGoodCopy.probe = null
                trace(failure.stackTraceToString().take(8192))
                finish(Activity.RESULT_CANCELED, Bundle().apply {
                    putString("failure", "${failure.javaClass.simpleName}: ${failure.message}")
                })
            }
            return
        }
        if (!arguments.containsKey("faultHarness") && !arguments.containsKey("powerHarness")) { super.onStart(); return }
        try {
            check(targetContext.packageName == "com.goldenageretro.persistence.test")
            check(Build.HARDWARE in setOf("ranchu", "goldfish")) { "Disposable emulator required" }
            if (arguments.containsKey("powerHarness")) {
                check(!arguments.containsKey("faultHarness")) { "Ambiguous harness" }
                val passed = runBlocking { PowerBoundary(targetContext, ::trace).run(arguments) }
                finish(Activity.RESULT_OK, Bundle().apply { putString("passed", passed) })
                return
            }
            check(arguments.getString("faultHarness") == "owned-avd-v1")
            val sessionText = requireNotNull(arguments.getString("session"))
            val session = UUID.fromString(sessionText); check(session.toString() == sessionText)
            val familyName = arguments.getString("family") ?: "Scalar"
            val migration = familyName == "LegacyMigration"
            val protectedPublication = familyName == "ProtectedPublication"
            val maintenance = familyName == "MaintenanceRecovery"
            val providerClear = familyName == "ProviderReferenceClear"
            val scanStaging = familyName == "ScanStagingRecovery"
            val scanAdmission = familyName == "ScanAdmissionRecovery"
            val adoption = AdoptionDeathFamily.entries.singleOrNull { it.name == familyName }
            val cleanup = CleanupDeathFamily.entries.singleOrNull { it.name == familyName }
            val fileFamily = FileDeathFamily.entries.singleOrNull { it.name == familyName }
            val launchJournal = LaunchDeathFamily.entries.singleOrNull { it.name == familyName }
            val family = if (fileFamily == null && !migration && !protectedPublication && !maintenance && !providerClear && !scanStaging && !scanAdmission && adoption == null && cleanup == null && launchJournal == null) DeathFamily.valueOf(familyName) else null
            val cut = requireNotNull(arguments.getString("cut"))
            val supported = when {
                providerClear -> ProviderClearProcessDeath.cuts
                scanStaging -> ScanStagingProcessDeath.cuts
                scanAdmission -> ScanAdmissionProcessDeath.cuts
                migration -> MigrationProcessDeath.cuts
                protectedPublication -> ProtectedAssetProcessDeath.cuts
                maintenance -> MaintenanceProcessDeath.cuts
                adoption != null -> AdoptionProcessDeath.cuts
                cleanup != null -> cleanup.cuts()
                launchJournal != null -> launchJournal.cuts()
                else -> fileFamily?.cuts() ?: requireNotNull(family).cuts()
            }
            check(cut in supported) { "Unsupported family/cut" }
            val phase = requireNotNull(arguments.getString("phase")); check(phase in setOf("kill", "verify"))
            runBlocking {
                if (providerClear) ProviderClearProcessDeath(targetContext, ::trace).run(session, cut, phase)
                else if (scanStaging) ScanStagingProcessDeath(targetContext, ::trace).run(session, cut, phase)
                else if (scanAdmission) ScanAdmissionProcessDeath(targetContext, ::trace).run(session, cut, phase)
                else if (migration) MigrationProcessDeath(targetContext, ::trace).run(session, cut, phase)
                else if (protectedPublication) ProtectedAssetProcessDeath(targetContext, ::trace).run(session, cut, phase)
                else if (maintenance) MaintenanceProcessDeath(targetContext, ::trace).run(session, cut, phase)
                else if (adoption != null) AdoptionProcessDeath(targetContext, ::trace).run(session, adoption, cut, phase)
                else if (cleanup != null) RetirementProcessDeath(targetContext, ::trace).run(session, cleanup, cut, phase)
                else if (fileFamily != null) FileProcessDeath(targetContext, ::trace).run(session, fileFamily, cut, phase)
                else if (launchJournal != null) LaunchJournalProcessDeath(targetContext, ::trace).run(session, launchJournal, cut, phase)
                else if (phase == "kill") killPhase(session, cut, requireNotNull(family)) else verifyPhase(session, cut, requireNotNull(family))
            }
            check(phase == "verify") { "Expected process death was not reached" }
            finish(Activity.RESULT_OK, Bundle().apply { putString("passed", "$session/$familyName/$cut") })
        } catch (failure: Exception) {
            TransactionProbe.onStep = { _, _ -> }
            UpgradeProbe.onStep = {}
            trace(failure.stackTraceToString().take(8192))
            finish(Activity.RESULT_CANCELED, Bundle().apply {
                putString("failure", "${failure.javaClass.simpleName}: ${failure.message}")
            })
        }
    }

    private fun name(session: UUID) = "persistence-test-kill-$session.db"
    private fun marker(session: UUID) = File(targetContext.noBackupFilesDir, "persistence-kill-$session.json")
    private fun policy(value: WriterPolicy) {
        check(value.synchronous == 2L && value.foreignKeys == 1L && value.journal == "wal")
        check(value.sqliteVersion.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")))
    }
    private fun save(file: File, data: JSONObject) {
        val bytes = data.toString().toByteArray(Charsets.UTF_8); check(bytes.size <= 8192)
        FileOutputStream(file).use { it.write(bytes); it.flush(); it.fd.sync() }
    }
    private fun trace(value: String) { sendStatus(0, Bundle().apply { putString("stream", "$value\n") }) }

    private suspend fun killPhase(session: UUID, cut: String, family: DeathFamily) {
        val marker = marker(session)
        check(!marker.exists() && !DatabaseGenerations.directory(targetContext, name(session)).exists()) { "Fixture already exists" }
        val store = DurableStore.open(targetContext, name(session))
        val initial = store.snapshot(); policy(initial.writerPolicy); check(initial.revision == 0L)
        val subject = ProcessDeathScenario(family, session, initial.generation, initial.epoch)
        subject.prepare(store)
        val evidence = JSONObject().put("format", 2).put("family", family.name).put("session", session.toString()).put("cut", cut)
            .put("pid", Process.myPid()).put("schema", DatabaseGenerations.VERSION).put("api", Build.VERSION.SDK_INT)
            .put("abi", Build.SUPPORTED_ABIS.first()).put("generation", initial.generation.toString())
            .put("epoch", initial.epoch).put("operation", subject.operationId.toString()).put("digest", subject.digest)
            .put("reached", false).put("acknowledged", false)
        save(marker, evidence)
        val steps = mutableListOf<String>()
        var writer: WriterPolicy? = null
        fun terminate() {
            val actual = requireNotNull(writer); policy(actual)
            evidence.put("reached", true).put("steps", JSONArray(steps))
                .put("synchronous", actual.synchronous).put("foreignKeys", actual.foreignKeys)
                .put("journal", actual.journal).put("sqlite", actual.sqliteVersion)
            save(marker, evidence)
            trace("CUT_REACHED session=$session family=$family cut=$cut pid=${Process.myPid()} writer=$actual")
            Process.killProcess(Process.myPid())
            error("Process.killProcess returned without termination")
        }
        TransactionProbe.onStep = { step, actual ->
            if (actual != null) writer = actual
            steps += step.name
            if (step.name == cut) terminate()
        }
        subject.execute(store)
        check(cut == "AfterDurableReply") { "Requested cut was not reached" }
        evidence.put("acknowledged", true); steps += "AfterDurableReply"
        trace("ACKNOWLEDGED session=$session operation=${subject.operationId} revision=${subject.revision}")
        terminate() // Deliberately no finally/close: this is real process death, not a reopen simulation.
    }

    private suspend fun verifyPhase(session: UUID, cut: String, family: DeathFamily) {
        val file = marker(session); check(file.isFile && file.length() in 1..8192)
        val evidence = JSONObject(file.readText(Charsets.UTF_8))
        check(evidence.getInt("format") == 2 && evidence.getInt("schema") == DatabaseGenerations.VERSION && evidence.getString("family") == family.name)
        check(evidence.getString("session") == session.toString() && evidence.getString("cut") == cut)
        check(evidence.getBoolean("reached") && evidence.getInt("pid") != Process.myPid())
        check(evidence.getInt("api") == Build.VERSION.SDK_INT && evidence.getString("abi") == Build.SUPPORTED_ABIS.first())
        check(evidence.getBoolean("acknowledged") == (cut == "AfterDurableReply"))
        policy(WriterPolicy(evidence.getLong("synchronous"), evidence.getLong("foreignKeys"),
            evidence.getString("journal"), evidence.getString("sqlite")))
        check(evidence.getJSONArray("steps").getString(0) == "BeforeBegin")
        val steps = evidence.getJSONArray("steps")
        check(steps.length() <= 32 && steps.getString(steps.length() - 1) == cut)
        check(DatabaseGenerations.activeFile(targetContext, name(session)).isFile)
        val generation = UUID.fromString(evidence.getString("generation")); val epoch = evidence.getLong("epoch")
        val subject = ProcessDeathScenario(family, session, generation, epoch)
        check(subject.operationId.toString() == evidence.getString("operation") && subject.digest == evidence.getString("digest"))
        val committed = cut in setOf("AfterCommitBeforeReply", "AfterDurableReply")
        val store = DurableStore.open(targetContext, name(session))
        try {
            val reopened = store.snapshot(); check(reopened.generation == generation && reopened.epoch == epoch)
            policy(reopened.writerPolicy)
            subject.verify(store, if (committed) 1 else 0)
            subject.execute(store); subject.verify(store, 1)
            subject.advance(store)
            subject.execute(store); subject.verify(store, 2)
            trace("VERIFIED session=$session family=$family cut=$cut oldPid=${evidence.getInt("pid")} newPid=${Process.myPid()} committed=$committed exactRetry=true laterEditPreserved=true writer=${reopened.writerPolicy} steps=${evidence.getJSONArray("steps")}")
        } finally { store.close() }
        deleteTestDatabase(targetContext, name(session)); check(file.delete())
    }
}
