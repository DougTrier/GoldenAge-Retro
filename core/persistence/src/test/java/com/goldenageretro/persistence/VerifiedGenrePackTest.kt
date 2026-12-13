/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.ByteArrayInputStream
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VerifiedGenrePackTest {
    private val payload = byteArrayOf(1, 3, 9, 27)
    private val digest = VerifiedGenrePack.digest(payload)
    private val header = "goldenage-verified-genres\t3\t${VerifiedGenrePack.RELEASE}"
    private val row = "nes\tFourth Down (USA)\tines\t20\t$digest\thttps://example.invalid/identity\tamerican-football\thttps://example.invalid/genre\t-"
    private val data = (header + "\n" + row + "\n").encodeToByteArray()

    @Test fun missingAndInterruptedReadsCanBeRetriedWithoutAdmittingInvalidBytes() {
        val expected = VerifiedGenrePack.digest(data)
        val retrying = VerifiedGenrePack.Loader(expected)
        assertNull(retrying.load { throw java.io.FileNotFoundException("synthetic missing asset") })
        assertNull(retrying.load { throw java.io.IOException("synthetic interrupted asset read") })
        val recovered = retrying.load { data }
        assertNotNull(recovered)
        assertEquals(recovered, retrying.load { error("a verified asset should be reused") })

        val invalid = VerifiedGenrePack.Loader(expected)
        assertNull(invalid.load { data.copyOf().also { it[0] = 0 } })
        assertNull(invalid.load { error("an invalid asset remains refused for this APK") })
    }

    @Test fun exactAssetAdmitsOnlyItsOwnPlatformAndTitle() {
        val pack = requireNotNull(VerifiedGenrePack.parse(data, VerifiedGenrePack.digest(data)))
        assertEquals(setOf("american-football"), pack.candidates("nes", "Fourth Down").single().genre.ids)
        assertEquals(emptyList<VerifiedGenrePack.Row>(), pack.candidates("super-nintendo", "Fourth Down"))
        assertEquals(emptyList<VerifiedGenrePack.Row>(), pack.candidates("nes", "Fourth Down 2"))
    }

    @Test fun scannedCartridgeLabelsUseTheSameExactShortlistAsReleaseNames() {
        val snesRow = row.replace("nes\tFourth Down (USA)\tines\t20", "super-nintendo\tFourth Down (USA)\traw\t4")
        val bytes = (header + "\n" + row + "\n" + snesRow + "\n").encodeToByteArray()
        val pack = requireNotNull(VerifiedGenrePack.parse(bytes, VerifiedGenrePack.digest(bytes)))
        val nes = pack.candidates("nes", "Fourth Down (USA)").single()
        val snes = pack.candidates("super-nintendo", "Fourth Down (USA)").single()
        assertEquals(listOf(nes), pack.candidates("nes", "Fourth Down (USA).nes"))
        assertEquals(listOf(nes), pack.candidates("nes", "Fourth Down (USA).NES"))
        assertEquals(listOf(snes), pack.candidates("super-nintendo", "Fourth Down (USA).sfc"))
        assertEquals(emptyList<VerifiedGenrePack.Row>(), pack.candidates("nes", "Fourth Down (USA).sfc"))
        assertEquals(emptyList<VerifiedGenrePack.Row>(), pack.candidates("nes", "Fourth Down (USA).txt"))
        assertEquals(emptyList<VerifiedGenrePack.Row>(), pack.candidates("nes", "Fourth Down 2 (USA).nes"))
    }

    @Test fun integrityAndSchemaRefuseTheEntireSnapshot() {
        assertNotNull(VerifiedGenrePack.parse(data, VerifiedGenrePack.digest(data)))
        assertNull(VerifiedGenrePack.parse(data, "a".repeat(64)))
        for (bad in listOf(header + "\n" + row + "\n" + row + "\n",
            header.replace("\t3\t", "\t2\t") + "\n" + row + "\n",
            header + "\n" + row.replace("american-football", "bogus") + "\n",
            header + "\n" + row.replace("american-football", "sports,sports") + "\n",
            header + "\n" + row.replace("https://example.invalid/identity", "http://example.invalid/identity") + "\n",
            header + "\n" + row.replace("https://example.invalid/genre", "http://example.invalid/genre") + "\n",
            "x".repeat(256 * 1024 + 1))) {
            val bytes = bad.encodeToByteArray()
            assertNull(VerifiedGenrePack.parse(bytes, VerifiedGenrePack.digest(bytes)))
        }
    }

    @Test fun approvedLargerCatalogueHasRoomForTheWholeVerifiedShortlist() {
        fun packBytes(count: Int, fileSize: Int): ByteArray = buildString {
            appendLine(header)
            for (index in 1..count) {
                val identity = index.toString(16).padStart(64, '0')
                appendLine("nintendo-64\tVerified league $index (USA)\traw\t$fileSize\t$identity" +
                    "\thttps://example.invalid/identity\tamerican-football\thttps://example.invalid/genre\t-")
            }
        }.encodeToByteArray()
        val expanded = packBytes(350, 4 * 1024 * 1024)
        val pack = requireNotNull(VerifiedGenrePack.parse(expanded, VerifiedGenrePack.digest(expanded)))
        assertEquals(350, (1..350).sumOf { pack.candidates("nintendo-64", "Verified league $it").size })
        check(VerifiedGenrePack.MAX_VERIFICATION_ATTEMPTS >= 350)

        val largeCartridge = packBytes(1, 32 * 1024 * 1024)
        assertNotNull(VerifiedGenrePack.parse(largeCartridge, VerifiedGenrePack.digest(largeCartridge)))
        val overBudget = packBytes(65, 32 * 1024 * 1024)
        val overRecords = packBytes(513, 1)
        assertNull(VerifiedGenrePack.parse(overRecords, VerifiedGenrePack.digest(overRecords)))
        assertNull(VerifiedGenrePack.parse(overBudget, VerifiedGenrePack.digest(overBudget)))
    }

    @Test fun reviewedAliasShortlistsOnlyItsBoundReleaseAndPreservesTheDigest() {
        val body = (header + "\n" + row.removeSuffix("-") + "Regional Display Name" + "\n").encodeToByteArray()
        val pack = requireNotNull(VerifiedGenrePack.parse(body, VerifiedGenrePack.digest(body)))
        val canonical = pack.candidates("nes", "Fourth Down (USA).nes").single()
        val alternate = pack.candidates("nes", "Regional Display Name.nes").single()
        assertEquals(canonical, alternate)
        assertEquals(digest, alternate.identity.sha256)
        assertEquals(emptyList<VerifiedGenrePack.Row>(), pack.candidates("super-nintendo", "Regional Display Name.sfc"))
        val repeated = (header + "\n" + row.removeSuffix("-") + "Fourth Down" + "\n").encodeToByteArray()
        assertNull(VerifiedGenrePack.parse(repeated, VerifiedGenrePack.digest(repeated)))
    }

    @Test fun exactPayloadAndHeaderAreValidatedInsteadOfUsingLengthOrTitle() = runBlocking {
        val ines = ByteArray(16).apply {
            this[0] = 0x4e
            this[1] = 0x45
            this[2] = 0x53
            this[3] = 0x1a
        }
        suspend fun observed(bytes: ByteArray, format: String, expected: Int) =
            VerifiedGenrePack.observedDigest(ByteArrayInputStream(bytes), format, expected)
        assertEquals(digest, observed(ines + payload, "ines", 20))
        assertNull(observed(ines, "ines", 16))
        assertNull(observed(ByteArray(0), "raw", 0))
        assertEquals(digest, observed(payload, "raw", 4))
        assertNull(observed(ines + payload + 9.toByte(), "ines", 20))
        assertNull(observed(payload.copyOf(3), "raw", 4))
        assertNull(observed(ines.copyOf().apply { this[6] = 4 } + payload, "ines", 20))
        assertNull(observed(ByteArray(16) + payload, "ines", 20))
        val changed = payload.copyOf().apply { this[0] = 8 }
        assertEquals(VerifiedGenrePack.digest(changed), observed(ines + changed, "ines", 20))
        assertNotEquals(digest, observed(ines + changed, "ines", 20))
    }

    @Test fun sequentialBlocksStayBoundedAndShortReadsStillHashEveryByte() = runBlocking {
        val block = 256 * 1024
        val bytes = ByteArray(2 * block + 31) { (it * 7).toByte() }
        val requests = mutableListOf<Int>()
        val full = object : ByteArrayInputStream(bytes) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                requests += length
                return super.read(buffer, offset, length)
            }
        }
        val expected = VerifiedGenrePack.digest(bytes)
        assertEquals(expected, VerifiedGenrePack.observedDigest(full, "raw", bytes.size))
        assertEquals(listOf(block, block, 31), requests)
        val fragmented = object : ByteArrayInputStream(bytes) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                super.read(buffer, offset, minOf(length, 8191))
        }
        assertEquals(expected, VerifiedGenrePack.observedDigest(fragmented, "raw", bytes.size))
        assertNull(VerifiedGenrePack.observedDigest(ByteArrayInputStream(bytes), "raw", bytes.size - 1))
        assertNull(VerifiedGenrePack.observedDigest(ByteArrayInputStream(bytes), "raw", bytes.size + 1))
    }

    @Test fun cancellationDuringAReadStopsBeforeAnotherRequestOrResult() = runBlocking {
        var reads = 0
        var returned = false
        val task = launch {
            val owner = checkNotNull(coroutineContext[Job])
            val bytes = ByteArray(512 * 1024)
            val input = object : ByteArrayInputStream(bytes) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    reads++
                    owner.cancel()
                    return super.read(buffer, offset, length)
                }
            }
            VerifiedGenrePack.observedDigest(input, "raw", bytes.size)
            returned = true
        }
        task.join()
        assertTrue(task.isCancelled)
        assertEquals(1, reads)
        assertFalse(returned)
    }

    @Test fun exactPhantasyStarIdentityDoesNotAuthorizeLibretroActionGenre() {
        val id = "1b73e702-76fe-447f-a2aa-40242bfa1e72"
        val record = "master-system\tPhantasy Star (USA, Europe) (Rev A)\traw\t4\t$digest" +
            "\thttps://example.invalid/libretro-identity\trole-playing\thttps://example.invalid/sega-genre\t-"
        val bytes = (header + "\n" + record + "\n").encodeToByteArray()
        val pack = requireNotNull(VerifiedGenrePack.parse(bytes, VerifiedGenrePack.digest(bytes)))
        val match = pack.candidates("master-system", "Phantasy Star").single()
        assertEquals("https://example.invalid/libretro-identity", match.identity.reference)
        assertEquals(digest, match.identity.sha256)
        assertEquals(listOf("https://example.invalid/sega-genre"), match.genre.references)
        val review = GenreProvenance.SourceGenres(VerifiedGenrePack.SOURCE_ID, 1L, id, 1, match.genre.ids, 1L, 0L)
        val libretro = GenreProvenance.SourceGenres("libretro", 1L, id, 1, setOf("action"), 1L, 0L)
        val access = GenreProvenance.SourceAuthorization(VerifiedGenrePack.SOURCE_ID, 1L)
        val genres = GenreProvenance.resolve(id, null, listOf(libretro, review), listOf(access))
            as GenreProvenance.Resolution.Resolved
        assertEquals(setOf("role-playing"), genres.genreIds)
        assertEquals(GenreProvenance.Resolution.None, GenreProvenance.resolve(id, null, listOf(libretro), emptyList()))
    }

    @Test fun explicitUserChoiceWinsAndAnUnverifiedConflictCannotOverrideTheReviewedGenre() {
        val id = "1b73e702-76fe-447f-a2aa-40242bfa1e72"
        val pack = GenreProvenance.SourceGenres(VerifiedGenrePack.SOURCE_ID, 1L, id, 1,
            setOf("role-playing"), 1L, 0L)
        val conflicting = GenreProvenance.SourceGenres("screenscraper", 1L, id, 1, setOf("action"), 10L, 20L)
        val packAccess = GenreProvenance.SourceAuthorization(VerifiedGenrePack.SOURCE_ID, 1L)
        val sourceAccess = GenreProvenance.SourceAuthorization("screenscraper", 1L)
        fun resolve(user: GenreProvenance.UserGenres?, access: List<GenreProvenance.SourceAuthorization>) =
            GenreProvenance.resolve(id, user, listOf(conflicting, pack), access)
        val sources = listOf(packAccess, sourceAccess)
        assertEquals(setOf("role-playing"), (resolve(null, sources) as GenreProvenance.Resolution.Resolved).genreIds)
        assertEquals(setOf("action"), (resolve(null, listOf(sourceAccess)) as GenreProvenance.Resolution.Resolved).genreIds)
        val empty = GenreProvenance.UserGenres(id, 1, emptySet(), 2L, 1L)
        assertEquals(emptySet<String>(), (resolve(empty, sources) as GenreProvenance.Resolution.Resolved).genreIds)
        val override = empty.copy(genreIds = setOf("strategy"))
        assertEquals(setOf("strategy"), (resolve(override, sources) as GenreProvenance.Resolution.Resolved).genreIds)
        assertEquals(GenreProvenance.Resolution.None, resolve(null, emptyList()))
    }
}
