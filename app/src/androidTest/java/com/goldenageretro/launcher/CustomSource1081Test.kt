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
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.custom.CustomCheck
import com.goldenageretro.launcher.custom.CustomProviders
import com.goldenageretro.launcher.custom.CustomTest
import com.goldenageretro.persistence.EndpointRefusal
import com.goldenageretro.security.http.BoundedHttps
import kotlinx.coroutines.runBlocking
import com.goldenageretro.security.CredentialResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * IMP-09.04 and IMP-17.02's custom-source path (baseline 1081), on a disposable emulator against a real free source,
 * Wikipedia's search API: a definition is refused for a plain-HTTP origin, a credential in the query, a bad key header
 * or a malformed response map; Test one game's request asks the source about a game over HTTPS and reads its answer,
 * keeping only pictures from the definition's own media origins; an answer larger than the definition allows is
 * refused.
 */
@RunWith(AndroidJUnit4::class)
class CustomSource1081Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val game = ReelGame(UUID.randomUUID().toString(), "Tetris", "gb", 0)

    private fun definition(origin: String = "https://en.wikipedia.org", query: String = "\"q\":\"{title}\",\"limit\":\"1\"",
        maxResponse: Int = 65_536, response: String = "\"results\":\"pages\",\"title\":\"title\",\"images\":{\"box\":\"thumbnail.url\"}") =
        "{\"endpoint\":{\"version\":1,\"origin\":\"$origin\",\"mediaOrigins\":[\"https://upload.wikimedia.org\"]," +
            "\"lookup\":{\"path\":\"/w/rest.php/v1/search/page\",\"query\":{$query}},\"maxPages\":1,\"timeoutSeconds\":15," +
            "\"maxResponseBytes\":$maxResponse,\"maxMediaBytes\":1048576,\"imageRoles\":[\"box\"]},\"response\":{$response}}"

    private fun ready(text: String) = (CustomProviders.check("Wikipedia", "", text) as CustomCheck.Ready).source

    @Test fun unsafeOrMalformedDefinitionsAreRefusedBeforeAnyRequest() {
        assertEquals(CustomCheck.Refused(EndpointRefusal.BadOrigin, "origin"),
            CustomProviders.check("Plain", "", definition(origin = "http://en.wikipedia.org")))
        assertEquals(CustomCheck.Refused(EndpointRefusal.CredentialInQuery, "lookup.query"),
            CustomProviders.check("Keyed", "", definition(query = "\"q\":\"{title}\",\"api_key\":\"secret\"")))
        assertEquals(CustomCheck.BadHeader, CustomProviders.check("Header", "X Key:", definition()))
        assertEquals(CustomCheck.BadResponseMap, CustomProviders.check("Map", "", definition(response = "\"results\":\"a..b\"")))
        assertTrue(CustomProviders.check("Wikipedia", "", definition()) is CustomCheck.Ready)
    }

    /**
     * INV-113, INV-382 (the pre-release sweep before Codex release re-audit 13): removing the saved source forgets the
     * key kept for it, found from the saved source itself, even when the page never checked it, and says so only once
     * both are gone. The proof app's own source and vault entry, left as none.
     */
    @Test fun removingTheSavedSourceForgetsItsKey() = runBlocking {
        assumeTrue("the proof app has no custom source of its own", CustomProviders.saved(context) == null)
        val source = (CustomProviders.check("Keyed1081", "X-Api-Key", definition()) as CustomCheck.Ready).source
        assertTrue(CustomProviders.save(context, source))
        val login = CustomProviders.key(context, source)
        try {
            val observed = (login.observe() as CredentialResult.Success).value
            assertTrue(login.save(observed, source.name, "synthetic-key-1081") is CredentialResult.Success)
            assertTrue("a key is kept", (login.observe() as CredentialResult.Success).value.signedIn)
            assertTrue("removed with nothing checked on the page", CustomProviders.removeWithKey(context, null))
            assertNull(CustomProviders.saved(context))
            assertFalse("the key is forgotten", (login.observe() as CredentialResult.Success).value.signedIn)
        } finally {
            CustomProviders.remove(context)
            (login.observe() as? CredentialResult.Success)?.value?.let { if (it.signedIn) login.forget(it) }
        }
    }

    /**
     * INV-113, INV-382: a saved definition that can no longer be read still has its key forgotten by Remove, found by
     * the custom source's own vault entry, before the definition is deleted. The proof app's own source and vault
     * entry, left as none.
     */
    @Test fun removingAnUnreadableSavedSourceStillForgetsItsKey() = runBlocking {
        assumeTrue("the proof app has no custom source of its own", CustomProviders.saved(context) == null)
        val source = (CustomProviders.check("Keyed1081", "X-Api-Key", definition()) as CustomCheck.Ready).source
        assertTrue(CustomProviders.save(context, source))
        val login = CustomProviders.key(context, source)
        try {
            val observed = (login.observe() as CredentialResult.Success).value
            assertTrue(login.save(observed, source.name, "synthetic-key-1081") is CredentialResult.Success)
            // The saved definition becomes unreadable.
            java.io.File(context.filesDir, "custom-provider.json").writeText("not a definition")
            assertNull(CustomProviders.saved(context))
            assertTrue("removed with nothing checked on the page", CustomProviders.removeWithKey(context, null))
            assertFalse(java.io.File(context.filesDir, "custom-provider.json").exists())
            assertFalse("the key is forgotten", (login.observe() as CredentialResult.Success).value.signedIn)
        } finally {
            CustomProviders.remove(context)
            (login.observe() as? CredentialResult.Success)?.value?.let { if (it.signedIn) login.forget(it) }
        }
    }

    /**
     * INV-113, INV-382 (Codex release re-audit 13, finding 13-01): a key left in the custom source's vault entry with
     * no definition saved beside it, as an earlier version's failed Save could leave, is still found and forgotten by
     * Remove on a page that checked nothing, and Remove says "removed" only once it is gone. The proof app's own source
     * and vault entry, left as none.
     */
    @Test fun aKeyLeftWithNoSavedSourceIsStillForgottenByRemove() = runBlocking<Unit> {
        assumeTrue("the proof app has no custom source of its own", CustomProviders.saved(context) == null)
        val source = (CustomProviders.check("Keyed1081", "X-Api-Key", definition()) as CustomCheck.Ready).source
        val login = CustomProviders.key(context, source)
        try {
            val observed = (login.observe() as CredentialResult.Success).value
            assertTrue(login.save(observed, source.name, "synthetic-key-1081") is CredentialResult.Success)
            assertFalse("no definition is saved", java.io.File(context.filesDir, "custom-provider.json").exists())
            assertTrue("removed with nothing saved or checked", CustomProviders.removeWithKey(context, null))
            assertFalse("the key is forgotten", (login.observe() as CredentialResult.Success).value.signedIn)
        } finally {
            CustomProviders.remove(context)
            (login.observe() as? CredentialResult.Success)?.value?.let { if (it.signedIn) login.forget(it) }
        }
    }

    /**
     * INV-113 (13-01): a Save whose definition cannot be written keeps no key: the vault entry is untouched and Save
     * says it was not saved. The definition's write is made to fail by a folder standing where its new file goes. The
     * proof app's own source, vault entry and that folder, left as none.
     */
    @Test fun aSaveWhoseDefinitionCannotBeWrittenKeepsNoKey() = runBlocking<Unit> {
        assumeTrue("the proof app has no custom source of its own", CustomProviders.saved(context) == null)
        val source = (CustomProviders.check("Keyed1081", "X-Api-Key", definition()) as CustomCheck.Ready).source
        val login = CustomProviders.key(context, source)
        val blocker = java.io.File(context.filesDir, "custom-provider.json.new")
        try {
            assumeTrue("no key is kept yet", !(login.observe() as CredentialResult.Success).value.signedIn)
            assertTrue(blocker.mkdirs())
            assertEquals("the failed Save is said", CustomProviders.Saving.NOT_SAVED,
                CustomProviders.saveWithKey(context, source, "synthetic-key-1081"))
            assertFalse("no key was kept", (login.observe() as CredentialResult.Success).value.signedIn)
            assertNull(CustomProviders.saved(context))
            assertTrue(blocker.delete())
            assertEquals("a Save that can write keeps both", CustomProviders.Saving.SAVED,
                CustomProviders.saveWithKey(context, source, "synthetic-key-1081"))
            assertTrue((login.observe() as CredentialResult.Success).value.signedIn)
            assertTrue(CustomProviders.removeWithKey(context, null))
            assertFalse((login.observe() as CredentialResult.Success).value.signedIn)
        } finally {
            blocker.delete()
            CustomProviders.remove(context)
            (login.observe() as? CredentialResult.Success)?.value?.let { if (it.signedIn) login.forget(it) }
        }
    }

    /**
     * INV-113 (Codex release re-audit 14, finding 14-01): a definition whose final rename Android refuses (a folder
     * holding a file at its name) is not saved, and no key is kept for it. The proof app's own source, vault entry and
     * that folder, left as none.
     */
    @Test fun aDefinitionWhoseRenameIsRefusedIsNotSavedAndKeepsNoKey() = runBlocking<Unit> {
        assumeTrue("the proof app has no custom source of its own", CustomProviders.saved(context) == null)
        val source = (CustomProviders.check("Keyed1081", "X-Api-Key", definition()) as CustomCheck.Ready).source
        val login = CustomProviders.key(context, source)
        val blocker = java.io.File(context.filesDir, "custom-provider.json")
        try {
            assumeTrue("no key is kept yet", !(login.observe() as CredentialResult.Success).value.signedIn)
            assertTrue(blocker.mkdirs())
            java.io.File(blocker, "child").writeText("kept")
            assertEquals(CustomProviders.Saving.NOT_SAVED,
                CustomProviders.saveWithKey(context, source, "synthetic-key-1081"))
            assertFalse("no key was kept", (login.observe() as CredentialResult.Success).value.signedIn)
            assertEquals("kept", java.io.File(blocker, "child").readText())
        } finally {
            blocker.deleteRecursively()
            java.io.File(context.filesDir, "custom-provider.json.new").delete()
            CustomProviders.remove(context)
            (login.observe() as? CredentialResult.Success)?.value?.let { if (it.signedIn) login.forget(it) }
        }
    }

    /**
     * INV-113 (Codex release re-audit 15, findings 15-01 and 15-04): a backup's source is restored only when none is
     * saved as the reader finds it, an older AtomicFile's backup of the definition included, even when the restore is
     * the first thing after start; a backup made then holds that source. The proof app's own source, left as none.
     */
    @Test fun aRestoreKeepsASourceTheReaderFindsInItsBackupFile() = runBlocking<Unit> {
        assumeTrue("the proof app has no custom source of its own", CustomProviders.saved(context) == null)
        val existing = (CustomProviders.check("Existing1081", "", definition()) as CustomCheck.Ready).source
        val archive = org.json.JSONObject().put("name", "Archive1081").put("keyHeader", "")
            .put("definition", definition()).toString().toByteArray()
        val base = java.io.File(context.filesDir, "custom-provider.json")
        val legacy = java.io.File(context.filesDir, "custom-provider.json.bak")
        try {
            assertEquals("none saved: applied", CustomProviders.Restoring.APPLIED,
                CustomProviders.restore(context, archive))
            assertEquals("Archive1081", CustomProviders.saved(context)?.first)
            assertEquals("a source saved is kept", CustomProviders.Restoring.KEPT_EXISTING,
                CustomProviders.restore(context, archive))
            assertTrue(CustomProviders.save(context, existing))
            // Only an older AtomicFile's backup holds the existing source now.
            assertTrue(base.renameTo(legacy))
            assertEquals(CustomProviders.Restoring.KEPT_EXISTING, CustomProviders.restore(context, archive))
            assertEquals("Existing1081", org.json.JSONObject(String(CustomProviders.backupBytes(context)!!))
                .getString("name"))
            assertEquals("Existing1081", CustomProviders.saved(context)?.first)
        } finally {
            CustomProviders.remove(context)
            legacy.delete()
        }
    }

    @Test fun testOneGameAsksTheRealSourceAndReadsItsAnswer() = runBlocking {
        val found = CustomProviders.ask(context, BoundedHttps(), ready(definition()), null, game)
        assertTrue("$found", found is CustomTest.Found)
        found as CustomTest.Found
        assertEquals("Tetris", found.game)
        assertEquals("https://en.wikipedia.org/w/rest.php/v1/search/page?q=Tetris&limit=1", found.request)
        assertEquals(200, found.status)
        assertTrue("a title was read from the answer: ${found.title}", !found.title.isNullOrBlank())
    }

    @Test fun anAnswerLargerThanTheDefinitionAllowsIsRefused() = runBlocking {
        assertEquals(CustomTest.TooLarge, CustomProviders.ask(context, BoundedHttps(), ready(definition(maxResponse = 8)), null, game))
    }
}
