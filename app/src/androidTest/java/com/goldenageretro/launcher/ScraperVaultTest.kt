/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.scrape.LoginPayload
import com.goldenageretro.launcher.scrape.ScraperLogin
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.launcher.ScraperLoginFixture.Companion.ok
import com.goldenageretro.security.CredentialResult
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import org.junit.Assert.*
import org.junit.Test

/** Actual consumer/database/Keystore paths; synthetic credentials, no recorded network answers. */
class ScraperVaultTest {
    private suspend fun fixture(action: suspend (ScraperLoginFixture) -> Unit) {
        val f = ScraperLoginFixture()
        try { action(f) } finally { f.finish() }
    }

    /** Bytes and inode identities of one exact synthetic tree, so "kept" means kept, not recreated. */
    private fun tree(root: File): List<String> = root.walkTopDown().map { file ->
        val stat = android.system.Os.lstat(file.path)
        val content = if (file.isFile) java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString("") { "%02x".format(it) } else "directory"
        "${file.relativeTo(root).path}|${stat.st_ino}|${stat.st_mode}|$content"
    }.sorted().toList()

    private fun generations(f: ScraperLoginFixture): List<File> = File(f.root, "credential-vault/v2").listFiles().orEmpty()
        .filter { it.isDirectory && runCatching { java.util.UUID.fromString(it.name) }.isSuccess }

    /** IMP-17.01: a store that cannot be opened is no longer a dead end, and its retained root is kept. */
    @Test fun resetSignInRecoversAnUnopenableStoreAndKeepsTheRetainedRoot() = runBlocking {
        fixture { f ->
            val v1 = File(f.root, "credential-vault/v1")
            android.system.Os.mkdir(v1.parentFile!!.path, 448); android.system.Os.mkdir(v1.path, 448)
            val before = tree(v1)
            val refused = f.login.observe()
            assertTrue("an unopenable store is refused, never treated as signed out", refused is CredentialResult.Failure)
            assertFalse("opening never starts a recovery by itself", File(f.root, "credential-vault/v2").exists())
            val reset = ok(f.login.reset())
            assertNull(reset.problem); assertFalse(reset.signedIn)
            assertEquals(before, tree(v1))
            val state = f.observe()
            assertNull(state.problem)
            ok(f.login.save(state, "reset-user", "reset-password"))
            val entered = f.observe()
            assertTrue(entered.signedIn); assertEquals("reset-password", ok(f.login.use(entered) { it.password }))
        }
    }

    /**
     * After a damaged store is replaced, the login its old vault held cannot be read. Reset signs out of
     * exactly that login, keeps the damaged generation untouched and lets the account be entered again;
     * the retained sign-out still refuses anonymous requests.
     */
    @Test fun resetSignInSignsOutOfALoginOnlyTheDamagedStoreHeld() = runBlocking {
        fixture { f ->
            ok(f.login.save(f.observe(), "before-damage", "before-password"))
            assertTrue(f.observe().signedIn)
            f.closeVault()
            val damaged = generations(f).single()
            android.system.Os.remove(File(damaged, "journal.anchor").path)
            val before = tree(damaged)
            assertTrue(f.login.observe() is CredentialResult.Failure)
            assertEquals("startup leaves the damaged store alone", before, tree(damaged))

            val reset = ok(f.login.reset())
            assertNull("the unreadable login is signed out, not left as a problem", reset.problem)
            assertFalse(reset.signedIn)
            assertEquals("the damaged generation is kept byte for byte", before, tree(damaged))
            assertEquals(2, generations(f).size)
            var calls = 0
            assertEquals(ScraperResult.CredentialsUnavailable, f.login.request<String> { calls++; ScraperResult.Ok("anonymous") })
            assertEquals("a retained sign-out never becomes anonymous use", 0, calls)
            ok(f.login.save(f.observe(), "after-reset", "after-password"))
            val entered = f.observe()
            assertTrue(entered.signedIn); assertEquals("after-reset", entered.user)
        }
    }

    @Test fun symbolicLegacyArtifactsNeverReadOrDeleteTheirTargets() = runBlocking {
        for (name in listOf("screenscraper.login", "screenscraper.login.next")) {
            fixture { f ->
                f.observe()
                val cipher = f.legacy(checkNotNull(LoginPayload.encode("link-user", "link-password")))
                val target = File(f.root, "synthetic-link-target").apply { writeBytes(cipher) }
                check(f.file.delete())
                val link = File(f.root, name)
                android.system.Os.symlink(target.path, link.path)
                val state = f.observe()
                assertNotNull(state.problem)
                assertTrue(f.login.forget(state) is CredentialResult.Failure)
                assertArrayEquals(cipher, target.readBytes())
                assertTrue(android.system.OsConstants.S_ISLNK(android.system.Os.lstat(link.path).st_mode))
                assertTrue(f.keys().containsAlias(f.alias))
                android.system.Os.remove(link.path) // Exact synthetic link only; never its target.
                assertFalse(f.observe().signedIn)
                assertFalse(f.keys().containsAlias(f.alias))
                assertArrayEquals(cipher, target.readBytes())
            }
        }
    }

    @Test fun aNamedPipeIsRefusedBeforeBlockingAndItsInputRemainsIntact() = runBlocking {
        fixture { f ->
            f.observe() // Qualify the fixture's actual stores before measuring special-file admission.
            android.system.Os.mkfifo(f.file.path, android.system.OsConstants.S_IRUSR or android.system.OsConstants.S_IWUSR)
            val reader = async(kotlinx.coroutines.Dispatchers.IO) { f.login.observe() }
            try {
                val result = kotlinx.coroutines.withTimeout(2_000) { reader.await() }
                assertNotNull(ok(result).problem)
                assertTrue(android.system.OsConstants.S_ISFIFO(android.system.Os.lstat(f.file.path).st_mode))
            } finally {
                // A deliberately broken blocking opener is released even when the assertion times out.
                val release = android.system.Os.open(f.file.path,
                    android.system.OsConstants.O_RDWR or android.system.OsConstants.O_NONBLOCK, 0)
                try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { reader.join() }
                } finally { android.system.Os.close(release) }
            }
        }
    }

    @Test fun legacyMigratesOnlyAfterLeaseVerificationAndNewVaultWinsOverRetainedCiphertext() = runBlocking {
        fixture { f ->
            val cipher = f.legacy(checkNotNull(LoginPayload.encode("synthetic-user", "test-canary-password")))
            val state = f.observe()
            assertTrue(state.signedIn); assertEquals("synthetic-user", state.user)
            assertFalse(f.file.exists()); assertFalse(f.keys().containsAlias(f.alias))
            assertEquals("test-canary-password", ok(f.login.use(state) { it.password }))
            f.file.writeBytes(cipher) // Restored ciphertext with its old key absent cannot become authority.
            val again = f.observe()
            assertTrue(again.signedIn)
            assertEquals("test-canary-password", ok(f.login.use(again) { it.password }))
            assertFalse(f.file.exists())
        }
    }

    @Test fun missingLegacyKeyRetainsCiphertextAndExplicitSignOutStillBlocksAnonymousRequests() = runBlocking {
        fixture { f ->
            val cipher = f.legacy(checkNotNull(LoginPayload.encode("synthetic", "synthetic-password")))
            f.keys().deleteEntry(f.alias)
            val state = f.observe()
            assertNotNull(state.problem); assertFalse(state.signedIn)
            assertArrayEquals(cipher, f.file.readBytes()); assertFalse(f.keys().containsAlias(f.alias))
            var calls = 0
            assertEquals(ScraperResult.CredentialsUnavailable, f.login.request<String> { calls++; ScraperResult.Ok("unexpected") })
            assertEquals(0, calls)
            ok(f.login.forget(state)); assertFalse(f.file.exists())
            val absent = f.observe()
            assertNull(absent.problem); assertFalse(absent.signedIn)
            assertEquals(ScraperResult.CredentialsUnavailable, f.login.request { saved ->
                calls++; assertNull(saved); ScraperResult.Ok("anonymous")
            })
            assertEquals(0, calls)
        }
    }

    @Test fun malformedOversizedAndIncompleteLegacyInputNeverBecomesSignedOut() = runBlocking {
        fixture { f ->
            for (input in listOf(byteArrayOf(1, 2), ByteArray(LoginPayload.MAX + 29))) {
                f.file.writeBytes(input)
                val state = f.observe()
                assertNotNull(state.problem); assertArrayEquals(input, f.file.readBytes())
            }
            f.file.delete()
            val next = File(f.root, "screenscraper.login.next").apply { writeBytes(byteArrayOf(1)) }
            assertNotNull(f.observe().problem); assertTrue(next.exists())
            ok(f.login.forget(f.observe())); assertFalse(next.exists())
        }
    }

    @Test fun authenticatedButMalformedUtf8OrDelimiterIsRefusedWithoutDeletingSource() = runBlocking {
        fixture { f ->
            for (plain in listOf(byteArrayOf(0xC3.toByte(), 0x28, 0, 0x70), "user\u0000pass\u0000extra".toByteArray())) {
                val cipher = f.legacy(plain)
                assertNotNull(f.observe().problem); assertArrayEquals(cipher, f.file.readBytes())
                assertTrue(f.keys().containsAlias(f.alias))
            }
        }
    }

    @Test fun staleAcceptedLoginCannotOverwriteNewerSignOutAndDeliberateReentryWorks() = runBlocking {
        fixture { f ->
            val stale = f.observe()
            ok(f.login.forget(stale))
            assertTrue(f.login.save(stale, "late", "late-password") is CredentialResult.Failure)
            val current = f.observe(); assertFalse(current.signedIn)
            ok(f.login.save(current, "current", "current-password"))
            val entered = f.observe()
            assertTrue(entered.signedIn); assertEquals("current", entered.user)
            assertEquals("current-password", ok(f.login.use(entered) { it.password }))
            assertFalse(entered.toString().contains("current-password"))
            assertFalse(ScraperLogin.Saved("current", "current-password").toString().contains("current"))
        }
    }

    @Test fun failedLegacyCleanupRemainsVisibleAndDurableHistoryPreventsReAdoption() = runBlocking {
        fixture { f ->
            val state = f.observe()
            val unexpected = File(f.root, "screenscraper.login.next").apply { check(mkdir()) }
            assertTrue(f.login.forget(state) is CredentialResult.Failure)
            f.legacy(checkNotNull(LoginPayload.encode("old", "old-password")))
            assertNotNull(f.observe().problem)
            assertTrue(unexpected.exists())
            check(unexpected.delete())
            val recovered = f.observe()
            assertFalse(recovered.signedIn); assertNull(recovered.problem)
            assertFalse(f.file.exists()); assertFalse(f.keys().containsAlias(f.alias))
        }
    }

    @Test fun interruptedMigrationPreservesSourceAndUsesQualifiedResumeOrFreshReentry() = runBlocking {
        for (boundary in listOf("OperationReserved", "GenerationKeyCreated", "StageCommitted", "BeforeActivationCommit")) {
            fixture { f ->
                val cipher = f.legacy(checkNotNull(LoginPayload.encode("migration-user", "migration-password")))
                f.cutAt(boundary)
                try {
                    val failed = f.observe()
                    assertNotNull("Expected cut at $boundary", failed.problem)
                    assertArrayEquals(cipher, f.file.readBytes())
                    assertTrue(f.keys().containsAlias(f.alias))
                } finally { f.cutAt(null) }
                var resumed = f.observe()
                if (boundary == "OperationReserved") {
                    assertEquals(com.goldenageretro.security.CredentialFailure.ReauthenticationRequired, resumed.problem)
                    assertArrayEquals(cipher, f.file.readBytes())
                    assertTrue(f.keys().containsAlias(f.alias))
                    ok(f.login.save(resumed, "migration-user", "migration-password"))
                    resumed = f.observe()
                }
                assertTrue("Resume $boundary failed: ${resumed.problem}", resumed.signedIn); assertNull(resumed.problem)
                assertEquals("migration-password", ok(f.login.use(resumed) { it.password }))
                assertFalse(f.file.exists()); assertFalse(f.keys().containsAlias(f.alias))
            }
        }
    }
}
