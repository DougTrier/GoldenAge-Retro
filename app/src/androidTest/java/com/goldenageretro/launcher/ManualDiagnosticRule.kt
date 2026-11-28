/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * A passive diagnosis around an original Manual test method (baseline 186), changing nothing it asserts. Declared
 * with the public type `TestRule`, so no internal type is exposed (`@get:Rule(order = 1) val diagnosis: TestRule`).
 * While the method runs, [install] hands the harness a hook that its bounded wait calls at its own timeout: the moment
 * ([observe]) is taken there, at the failure's boundary, before the method's own cleanup and before the failure is
 * thrown; at most [KEPT] such moments are kept. When the method fails, the kept moments are reported, or their absence
 * is named (a failure that did not come from the harness's bounded wait); then the very same failure is thrown again.
 * Nothing is read after cleanup. The report's own failure, and even its fallback's, never replaces the original. No
 * focus, scroll, keyboard or draw is ever forced; no credit is ever earned.
 */
internal class ManualDiagnosticRule(
    private val install: ((() -> Unit)?) -> Unit,
    private val observe: () -> String,
    private val print: (String) -> Unit = ::println,
) : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val moments = mutableListOf<String>()
            install {
                if (moments.size < KEPT) {
                    moments += runCatching(observe).getOrElse { "unreadable (${it.javaClass.simpleName})" }
                }
            }
            try {
                base.evaluate()
            } catch (failure: Throwable) {
                report(description.methodName, failure, moments)
                throw failure
            } finally {
                install(null)
            }
        }
    }

    private fun report(method: String, failure: Throwable, moments: List<String>) {
        runCatching {
            print("$TAG $method failed: ${failure.javaClass.name}: ${failure.message}")
            if (moments.isEmpty()) {
                print("$TAG no boundary observation: this failure did not come from the harness's bounded wait " +
                    "(missing, not invented)")
            }
            moments.forEachIndexed { index, moment ->
                print("$TAG at the failure boundary ${index + 1}/${moments.size}, before cleanup: $moment")
            }
        }.onFailure { problem ->
            runCatching {
                print("$TAG the diagnosis itself failed (${problem.javaClass.simpleName}: ${problem.message}); " +
                    "the original failure stands")
            }
        }
    }

    companion object {
        const val TAG = "186 manual"
        const val KEPT = 3
    }
}
