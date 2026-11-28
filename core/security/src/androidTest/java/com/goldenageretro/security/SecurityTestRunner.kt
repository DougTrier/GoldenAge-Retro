/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.app.Activity
import android.os.Build
import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner
import kotlinx.coroutines.runBlocking

/** Only the explicit disposable test route can kill a process; absent from the release AAR. */
class SecurityTestRunner : AndroidJUnitRunner() {
    private lateinit var arguments: Bundle

    override fun onCreate(arguments: Bundle?) {
        this.arguments = Bundle(arguments ?: Bundle())
        super.onCreate(arguments)
    }

    override fun onStart() {
        if (!arguments.containsKey("faultHarness")) { clearEarlierRunVaultKeys(); super.onStart(); return }
        try {
            check(targetContext.packageName == "com.goldenageretro.security.test")
            check(Build.HARDWARE in setOf("ranchu", "goldfish"))
            val request = JournalDeathRequest.parse(arguments)
            runBlocking { JournalProcessDeath(::trace).run(request) }
            check(request.phase == "verify")
            finish(Activity.RESULT_OK, Bundle().apply { putString("passed", "${request.session}/${request.cut}") })
        } catch (error: Exception) {
            VaultPreparationProbe.callback = null
            VaultPhaseProbe.callback = null
            VaultAllocationProbe.callback = null
            VaultPublicationProbe.callback = null
            VaultArchiveProbe.callback = null
            VaultJournalProbe.callback = null
            VaultFileProbe.callback = null
            // Fixed class/method diagnostics only; preserve the failed fixture for inspection.
            trace("DEATH_FAILURE ${error.javaClass.simpleName} ${error.stackTrace.take(5).map { it.methodName }}")
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("failure", error.javaClass.simpleName) })
        }
    }

    /**
     * An ordinary run starts with none of an earlier run's vault keys. They live in this test package's own Android
     * Keystore, which survives between runs on the same emulator, and the tests do not delete what they provision, so
     * nightly runs filled the inventory's budget and later tests failed with BudgetExceeded (2026-10-12 nightly,
     * API 37). Only this package's vault-prefixed aliases are removed; the phased fault harness keeps its keys.
     */
    private fun clearEarlierRunVaultKeys() {
        check(targetContext.packageName == "com.goldenageretro.security.test")
        val store = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        for (alias in store.aliases().toList()) {
            if (alias.startsWith(GenerationKey.PREFIX) || alias.startsWith(EpochKey.PREFIX)) store.deleteEntry(alias)
        }
    }

    // Telemetry must occupy whole lines. Without a leading newline it merges with runner
    // progress marks and makes the compact log ambiguous to parse; the browse scale tests
    // already follow this convention.
    private fun trace(text: String) = sendStatus(0, Bundle().apply { putString("stream", "\n$text\n") })
}
