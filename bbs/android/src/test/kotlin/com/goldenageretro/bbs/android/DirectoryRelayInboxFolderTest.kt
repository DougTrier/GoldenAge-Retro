/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android

import com.goldenageretro.bbs.DirectoryFolder
import com.goldenageretro.bbs.InboxFolder
import com.goldenageretro.bbs.RelayPublicationFolder
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Pure JVM unit tests for [DirectoryRelayInboxFolder] lazy resolution and sticky revocation invariants. */
class DirectoryRelayInboxFolderTest {
    @Test fun resolvesBackendOnceAndStickilyRevokesWhenUnauthorized() {
        val dir = Files.createTempDirectory("bbs-relay-inbox-test").toFile()
        try {
            var resolutions = 0
            var allowed = true
            val folder = DirectoryRelayInboxFolder(
                resolve = { resolutions++; DirectoryFolder(dir) },
                authorized = { allowed },
            )

            assertEquals(emptySet<String>(), folder.names())
            assertEquals(1, resolutions)
            assertTrue(folder.freeBytes() >= 0L)
            assertEquals("backend must resolve at most once", 1, resolutions)

            val partial = checkNotNull(folder.createPartial("hello.txt"))
            partial.output().use { it.write("hi".toByteArray()) }
            assertNotNull(folder.relayPartialPresence(partial))

            // Revoke authority: even if allowed becomes true later, revocation is sticky.
            allowed = false
            assertEquals(RelayPublicationFolder.Result.Refused, folder.publishRelay(partial, "hello.txt"))
            allowed = true
            try {
                folder.names()
                fail("expected sticky IOException after revocation")
            } catch (_: IOException) {
                // Expected sticky revocation refusal.
            }
            assertEquals(RelayPublicationFolder.Result.Refused, folder.publishRelay(partial, "hello.txt"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun unresolvedFolderRefusesPublicationAndReportsUnknownPresence() {
        val dir = Files.createTempDirectory("bbs-relay-unresolved").toFile()
        try {
            val otherBackend = DirectoryFolder(dir)
            val foreignPartial: InboxFolder.Partial = checkNotNull(otherBackend.createPartial("other.bin"))
            foreignPartial.output().use { it.write(byteArrayOf(1, 2, 3)) }

            val unresolved = DirectoryRelayInboxFolder(resolve = { null }, authorized = { true })
            assertEquals(
                RelayPublicationFolder.PartialPresence.UNKNOWN,
                unresolved.relayPartialPresence(foreignPartial),
            )
            assertEquals(
                RelayPublicationFolder.Result.Refused,
                unresolved.publishRelay(foreignPartial, "other.bin"),
            )
            try {
                unresolved.names()
                fail("expected IOException when target cannot be resolved")
            } catch (_: IOException) {
                // Expected unavailable backend refusal.
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
