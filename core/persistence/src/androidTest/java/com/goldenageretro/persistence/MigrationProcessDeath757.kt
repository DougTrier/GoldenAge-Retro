/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import android.os.Bundle
import java.util.UUID

/** Explicit test-APK-only admission; the existing migration scenario owns all fixtures and assertions. */
internal class MigrationProcessDeath757(private val context: Context, private val trace: (String) -> Unit) {
    suspend fun run(args: Bundle): String {
        check(args.getString("migrationHarness757") == "owned-app-only757-v1")
        check(context.packageName == "com.goldenageretro.persistence.test")
        check(listOf("class", "family", "faultHarness", "powerHarness", "knownGoodCopyHarness752")
            .none(args::containsKey)) { "Ambiguous migration operator invocation" }
        val text = requireNotNull(args.getString("session"))
        val session = UUID.fromString(text).also { check(it.toString() == text) }
        val cut = requireNotNull(args.getString("cut"))
        val phase = requireNotNull(args.getString("phase"))
        check(cut in MigrationProcessDeath.cuts && phase in setOf("kill", "verify"))
        MigrationProcessDeath(context, trace).run(session, cut, phase)
        check(phase == "verify") { "Expected process death was not reached" }
        return "$session/LegacyMigration/$cut"
    }
}
