/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Bundle
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.ScraperLoginFixture.Companion.ok
import com.goldenageretro.launcher.scrape.ScraperGenreScope
import com.goldenageretro.launcher.scrape.ScraperGenreSkip
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.persistence.SourceGameGenres
import com.goldenageretro.persistence.SourceGenreWrite
import com.goldenageretro.security.CredentialFailure
import com.goldenageretro.security.CredentialResult
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline477/INV-159: Root kills a parked real Forget, then joins a genuinely new process to its exact capsule.
 * Preparation never passes: it remains inside a held credential cleanup until killed or its bounded timeout fails.
 * Only synthetic owned storage/keys and public owners are used. No live copy, replay, network or full-service claim.
 */
@RunWith(AndroidJUnit4::class)
class ScraperGenreColdFencePhaseTest {
    @Test fun parkPendingForgetBeforeProcessDeath() = runBlocking {
        selected("park")
        val owned = ScraperGenreSignOutFixture()
        var primary: Throwable? = null
        try { park(owned) } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            // Actual process death bypasses this finally. A timeout never silently leaves a live request behind.
            finish(owned, primary)
        }
    }

    @Test fun recoverPendingForgetInANewProcess() = runBlocking {
        selected("recover")
        val args = InstrumentationRegistry.getArguments()
        val capsule = load(checkNotNull(args.getString("genre477Root")),
            checkNotNull(args.getString("genre477Run")), checkNotNull(args.getString("genre477Sha")))
        distinctProcess(capsule)
        assertEquals(installed(), capsule.getJSONArray("installed").toString())
        val identity = identity(capsule)
        val owned = ScraperGenreSignOutFixture(identity, capsule.getString("alias"))
        // On failure keep the root/journals/keys; do not turn failed recovery into successful cleanup.
        val recovered = withTimeout(BOUND) { owned.login.observe() }
        assertTrue("public pending-Forget recovery succeeds: $recovered", recovered is CredentialResult.Success)
        val state = (recovered as CredentialResult.Success).value
        owned.retainRecovered(state)
        assertFalse(state.signedIn)
        assertFalse(state.snapshot.pending)
        assertNull(state.problem)
        assertTrue(state.snapshot.revision > 0)
        assertEquals(ScraperGenreSignOutFixture.RawSource(0, 0), owned.rawSource())
        assertEquals("exact acknowledged user rows", capsule.getJSONArray("users").toString(), users(owned))
        assertEquals("exact acknowledged choices/revisions", capsule.getJSONArray("views").toString(), views(owned))
        assertEquals("exact receipt chain", capsule.getString("receipts"),
            owned.genres.database().use { receiptChain(it) })
        val source = owned.genres.source.state()
        assertTrue("explicit preference retained", source.enabled)
        assertFalse(source.authorized)
        assertNull(owned.genres.store.read(SourceGameGenres.PROVIDER).record?.reference)
        val importer = owned.productionImporter()
        owned.games.forEach {
            assertEquals(ScraperGenreScope.None(ScraperGenreSkip.DISABLED),
                importer.prepare(it.gameId, it.identityLinkRevision))
        }
        var calls = 0
        assertEquals(ScraperResult.CredentialsUnavailable,
            owned.login.request { calls++; ScraperResult.Ok("unexpected") })
        assertEquals(0, calls)
        report("GENRE477_RECOVER RUN=${capsule.getString("run")} ROOT=${identity.rootName} " +
            "SHA=${args.getString("genre477Sha")} PRIOR_PID=${capsule.getInt("pid")} " +
            "PRIOR_START=${capsule.getLong("start")} PRIOR_TOKEN=${capsule.getString("process")} " +
            "PID=${GenreRestartProcess.pid} START=${GenreRestartProcess.start} " +
            "PROCESS=${GenreRestartProcess.token} SOURCE_ROWS=0 SOURCE_MEMBERS=0 CALLBACKS=0 USER_EXACT=true")
        owned.finish()
        report("GENRE477_CONSUMED RUN=${capsule.getString("run")} ROOT=${identity.rootName}")
    }

    @Test fun missingRootIsRefusedWithoutInitialization() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = "scraper-genre-${UUID.randomUUID()}"
        val before = context.cacheDir.list().orEmpty().toSet()
        assertTrue(runCatching {
            ScraperGenreReopen(root, listOf(UUID.randomUUID()), UUID.randomUUID()).validatedRoot(context)
        }.isFailure)
        assertFalse("missing root must not be initialized", File(context.cacheDir, root).exists())
        assertEquals(before, context.cacheDir.list().orEmpty().toSet())
    }

    @Test fun escapingRootIsRefusedWithoutInitialization() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val before = context.cacheDir.list().orEmpty().toSet()
        assertTrue(runCatching {
            ScraperGenreReopen("../no-backup", listOf(UUID.randomUUID()), UUID.randomUUID()).validatedRoot(context)
        }.isFailure)
        assertEquals(before, context.cacheDir.list().orEmpty().toSet())
    }

    @Test fun sameProcessCapsuleIsRefusedBeforeReopen() {
        val capsule = JSONObject().put("pid", GenreRestartProcess.pid).put("start", GenreRestartProcess.start)
            .put("process", GenreRestartProcess.token.toString())
        assertTrue(runCatching { distinctProcess(capsule) }.isFailure)
    }

    @Test fun missingDatabaseIsRefusedWithoutReseeding() {
        val owned = ScraperGenreSignOutFixture()
        try {
            val saved = owned.genres.reopenIdentity()
            assertTrue(owned.context.filesDir.isDirectory)
            val root = saved.validatedRoot(InstrumentationRegistry.getInstrumentation().targetContext)
            owned.genres.closeStore()
            val database = root.walkTopDown().single { it.name == "database.db" && it.isFile }
            assertTrue(database.delete())
            val before = root.walkTopDown().map { it.relativeTo(root).path }.toSet()
            val attempted = runCatching { ScraperGenreImportFixture(3, saved) }
            attempted.getOrNull()?.closeStore()
            assertTrue("missing database must be refused before an owner initializes it", attempted.isFailure)
            assertFalse("refused reopen must not create the missing database", database.exists())
            assertEquals(before, root.walkTopDown().map { it.relativeTo(root).path }.toSet())
        } finally {
            // No credential owner was opened. Erase only this disposable import root, already closed above.
            owned.genres.close()
        }
    }

    private suspend fun park(owned: ScraperGenreSignOutFixture) {
        ok(owned.login.save(owned.observe(), "synthetic-477-user", "synthetic-477-password"))
        val current = owned.observe()
        assertTrue(current.signedIn)
        assertTrue(owned.enableThroughControl() is SourceGenreWrite.Durable)
        val importer = owned.productionImporter()
        owned.imported(importer, 0, listOf(2884, 2913))
        owned.imported(importer, 1, listOf(2884))
        owned.choose(0, listOf("puzzle"))
        owned.choose(2, listOf("kart-racing"))
        assertEquals(ScraperGenreSignOutFixture.RawSource(2, 3), owned.rawSource())
        val beforeUsers = users(owned)
        val beforeViews = views(owned)
        val beforeReceipts = owned.genres.database().use { receiptChain(it) }
        val entered = CompletableDeferred<Unit>()
        val cleaning = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        supervisorScope {
            val request = async(Dispatchers.IO) {
                owned.login.request<String> {
                    entered.complete(Unit)
                    try { awaitCancellation() } finally {
                        withContext(NonCancellable) { cleaning.complete(Unit); release.await() }
                    }
                }
            }
            try {
                withTimeout(BOUND) { entered.await() }
                assertEquals(CredentialFailure.Busy,
                    (withTimeout(BOUND) { owned.login.forget(current) } as? CredentialResult.Failure)?.reason)
                withTimeout(BOUND) { cleaning.await() }
                assertFalse(request.isCompleted)
                assertEquals(CredentialFailure.Busy,
                    (withTimeout(BOUND) { owned.login.observe() } as? CredentialResult.Failure)?.reason)
                var calls = 0
                assertEquals(ScraperResult.CredentialsUnavailable,
                    owned.login.request { calls++; ScraperResult.Ok("unexpected") })
                assertEquals(0, calls)
                val sealed = seal(owned, beforeUsers, beforeViews, beforeReceipts)
                assertFalse(request.isCompleted)
                report("GENRE477_PARK RUN=${sealed.run} ROOT=${sealed.root} SHA=${sealed.sha} " +
                    "PID=${GenreRestartProcess.pid} START=${GenreRestartProcess.start} " +
                    "PROCESS=${GenreRestartProcess.token} HELD=true BUSY=true SOURCE_ROWS=2 SOURCE_MEMBERS=3")
                withTimeout(120_000) { awaitCancellation() }
            } finally {
                withContext(NonCancellable) {
                    release.complete(Unit)
                    if (request.isActive) request.cancel()
                    withTimeout(BOUND) { request.join() }
                }
            }
        }
    }

    private data class Sealed(val run: String, val root: String, val sha: String)

    /** Seal only nonsecret observations, after the actual fence is held; never copy or close the live owners. */
    private fun seal(owned: ScraperGenreSignOutFixture, users: String, views: String, receipts: String): Sealed {
        val saved = owned.genres.reopenIdentity()
        val run = checkNotNull(InstrumentationRegistry.getArguments().getString("genre477Run"))
        check(UUID.fromString(run).toString() == run)
        val capsule = JSONObject().put("schema", 1).put("run", run).put("root", saved.rootName)
            .put("games", JSONArray(saved.games.map { it.toString() })).put("generation", "${saved.generation}")
            .put("alias", owned.alias).put("pid", GenreRestartProcess.pid).put("start", GenreRestartProcess.start)
            .put("process", "${GenreRestartProcess.token}").put("installed", JSONArray(installed()))
            .put("users", JSONArray(users)).put("views", JSONArray(views)).put("receipts", receipts)
        assertTrue(owned.context.filesDir.isDirectory)
        val root = saved.validatedRoot(InstrumentationRegistry.getInstrumentation().targetContext)
        val file = File(root, CAPSULE)
        check(!file.exists())
        val bytes = capsule.toString().toByteArray(Charsets.UTF_8)
        check(bytes.size <= MAX_BYTES)
        FileOutputStream(file).use { it.write(bytes); it.fd.sync() }
        Os.chmod(file.path, 384)
        return Sealed(run, saved.rootName, sha(bytes))
    }

    /** Preserve the primary failure while making cleanup failures visible; used only when the process survives. */
    private suspend fun finish(owned: ScraperGenreSignOutFixture, primary: Throwable?) {
        try { owned.finish() } catch (cleanup: Throwable) { primary?.addSuppressed(cleanup) ?: throw cleanup }
    }

    private fun load(rootName: String, run: String, expectedSha: String): JSONObject {
        check(Regex("scraper-genre-[0-9a-f-]{36}").matches(rootName))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir.canonicalFile, rootName)
        check(root.isDirectory && root.path == root.canonicalPath)
        val file = File(root, CAPSULE)
        check(file.path == file.canonicalPath && file.isFile && file.length() in 1..MAX_BYTES.toLong())
        val bytes = file.readBytes()
        check(sha(bytes) == expectedSha)
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        check(json.keys().asSequence().toSet() == setOf("schema", "run", "root", "games", "generation", "alias",
            "pid", "start", "process", "installed", "users", "views", "receipts"))
        check(json.getInt("schema") == 1 && json.getString("root") == rootName)
        check(json.getString("run") == run && UUID.fromString(run).toString() == run)
        check(json.getJSONArray("games").length() == 3 && json.getJSONArray("users").length() == 3 &&
            json.getJSONArray("views").length() == 3)
        identity(json).validatedRoot(context)
        return json
    }

    private fun identity(json: JSONObject): ScraperGenreReopen {
        val games = json.getJSONArray("games")
        return ScraperGenreReopen(json.getString("root"), (0 until games.length()).map {
            UUID.fromString(games.getString(it))
        }, UUID.fromString(json.getString("generation")))
    }

    private fun distinctProcess(json: JSONObject) {
        check(json.getInt("pid") != GenreRestartProcess.pid) { "Same process cannot qualify restart" }
        check(json.getString("process") != GenreRestartProcess.token.toString()) { "Same process token" }
        check(GenreRestartProcess.startTicks(json.getInt("pid")) == null) { "Old process not absent" }
    }

    private fun users(owned: ScraperGenreSignOutFixture): String =
        JSONArray(owned.games.indices.map { JSONArray(owned.rawUser(it)) }).toString()

    private suspend fun views(owned: ScraperGenreSignOutFixture): String = JSONArray(owned.games.indices.map {
        val value = owned.view(it)
        JSONArray().put(value.first.name).put(value.second?.let { ids -> JSONArray(ids) } ?: JSONObject.NULL)
            .put(value.third)
    }).toString()

    // The int-flags form still works on every version the app supports, and a test needs no version branch.
    @Suppress("DEPRECATION")
    private fun installed(): String {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        return JSONArray(listOf(instrumentation.targetContext, instrumentation.context).map {
            it.packageManager.getPackageInfo(it.packageName, 0).firstInstallTime
        }).toString()
    }

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun report(message: String) = InstrumentationRegistry.getInstrumentation()
        .sendStatus(0, Bundle().apply { putString("stream", message + "\n") })

    private fun selected(phase: String) = assumeTrue("Root must select the exact joined phase",
        InstrumentationRegistry.getArguments().getString("genre477Phase") == phase)

    private companion object {
        const val CAPSULE = "genre477-phase.json"
        const val MAX_BYTES = 16 * 1024
        const val BOUND = 20_000L
    }
}
