/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.smb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.Socket
import java.security.MessageDigest

/**
 * The client against a real, disposable Samba 4.19 (INV-822 to INV-824): SMB 3.1.1 only, encryption desired, read-only
 * share "games" on 127.0.0.1:4445 with a generated test user. Started by local-only/test-workspaces/smb/start-samba.sh;
 * skipped, never passed, where that server or its test login is absent.
 */
class SmbLiveSambaTest {
    private val password: String by lazy { TestSamba.secret() }

    private fun serverUp() = TestSamba.assumeUp()

    private fun connect(pass: String = password) = SmbClient.connect("127.0.0.1", 4445, "games", "gatest", "", pass)

    @Test fun listsReadsAndStatsOverAnEncryptedSession() {
        serverUp()
        connect().use { client ->
            val top = client.list("").map { it.name }.toSet()
            assertEquals(setOf("gb", "snes", "nested", "names"), top)
            val names = client.list("names").map { it.name }.toSet()
            assertTrue("unicode name read whole: $names", "Pokémon – Édition Rouge (France).gb" in names)
            assertTrue("200-character name read whole", names.any { it.length == 204 })
            assertTrue("the share's own top folder is a folder", client.stat("").directory)
            assertTrue("a folder is a folder", client.stat("gb").directory)
            val big = client.stat("nested/one/two/big.bin")
            assertEquals(3_000_000L, big.size)
            client.openFile("nested/one/two/big.bin").use { file ->
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(1024 * 1024)
                var offset = 0L
                while (true) {
                    val n = file.read(offset, buffer, 0, buffer.size)
                    if (n == 0) break
                    digest.update(buffer, 0, n); offset += n
                }
                assertEquals(3_000_000L, offset)
                assertTrue(digest.digest().isNotEmpty())
            }
            client.openFile("names/Pokémon – Édition Rouge (France).gb").use { file ->
                val bytes = ByteArray(16)
                assertEquals(5, file.read(0, bytes, 0, 16))
                assertEquals("hello", String(bytes, 0, 5))
                assertEquals("a read in the middle", 3, file.read(2, bytes, 0, 16))
            }
        }
    }

    @Test fun theProvidersOrderStatThenListWorksOnOneConnection() {
        serverUp()
        connect().use { client ->
            assertTrue(client.stat("").directory)
            assertEquals(4, client.list("").size)
            assertTrue(client.stat("").directory)
            assertEquals(3, client.list("names").size)
        }
    }

    /**
     * INV-830: a server that is not running is said to be unreachable, quickly, not as a missing file or a sign-in
     * problem: Play reads it as a share that is away. Needs no server: the port is one nothing listens on.
     */
    @Test fun aServerThatIsNotRunningIsUnreachableQuickly() {
        val free = java.net.ServerSocket(0).use { it.localPort }
        val started = System.nanoTime()
        val failure = try { SmbClient.connect("127.0.0.1", free, "games", "gatest", "", "unused-test-value").close(); null }
            catch (f: SmbFailure) { f }
        val took = (System.nanoTime() - started) / 1_000_000
        assertEquals("$failure", SmbProblem.Unreachable, failure?.problem)
        assertTrue("refused at once, not after a timeout: $took ms", took < 5_000)
    }

    @Test fun aWrongPasswordIsRefusedAsASignInProblem() {
        serverUp()
        val failure = try { connect("not-the-password").close(); null } catch (f: SmbFailure) { f }
        assertEquals(SmbProblem.SignInRefused, failure?.problem)
    }

    @Test fun aMissingShareOrPathSaysSo() {
        serverUp()
        val share = try { SmbClient.connect("127.0.0.1", 4445, "nope", "gatest", "", password).close(); null } catch (f: SmbFailure) { f }
        assertEquals(SmbProblem.NoSuchShare, share?.problem)
        connect().use { client ->
            val path = try { client.stat("gb/missing.gb"); null } catch (f: SmbFailure) { f }
            assertEquals(SmbProblem.NotFound, path?.problem)
            val escape = try { client.stat("../etc"); null } catch (f: SmbFailure) { f }
            assertEquals("a path that climbs out is refused before it is sent", SmbProblem.NotFound, escape?.problem)
        }
    }
}
