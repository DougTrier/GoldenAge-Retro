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
import com.goldenageretro.launcher.scrape.ScraperLogin
import com.goldenageretro.security.CredentialResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-700 (baseline 1080), on a disposable emulator with the app's real Keystore: batch 3 found ScrapeCheckpoint973Test
 * refused with BudgetExceeded in one run on cleared data. Each ScraperGenreImportFixture that signs in opens a vault
 * under its own cache root, and that vault's keys go to the app's one Keystore; closing the fixture erased the root
 * and left the keys, so the fifth fixture met the vault's four-epoch budget. Six fixtures in a row must each open a
 * usable vault and leave the Keystore's vault keys as they found them.
 */
@RunWith(AndroidJUnit4::class)
class FixtureVaultKeys1080Test {
    @Test fun fixturesThatSignInNeverFillTheVaultsKeyBudget() = runBlocking {
        val before = vaultKeys()
        repeat(6) { index ->
            val fixture = ScraperGenreImportFixture()
            try {
                val read = ScraperLogin(fixture.context).observe()
                val problem = (read as? CredentialResult.Failure)?.reason ?: (read as? CredentialResult.Success)?.value?.problem
                assertTrue("fixture ${index + 1} opens a usable vault: $problem", read is CredentialResult.Success && problem == null)
            } finally {
                fixture.close()
            }
        }
        assertEquals("the vault keys the fixtures made are gone", before, vaultKeys())
    }
}
