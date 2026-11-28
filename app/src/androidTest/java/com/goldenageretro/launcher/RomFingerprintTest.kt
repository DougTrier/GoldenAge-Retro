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
import com.goldenageretro.launcher.scrape.Fingerprint
import com.goldenageretro.launcher.scrape.FingerprintCache
import com.goldenageretro.launcher.scrape.FingerprintProducer
import com.goldenageretro.launcher.scrape.RomFingerprint
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Hash-first matching (IMP-09.11). The known values come from an independent implementation (Python's hashlib and zlib)
 * over a real No-Intro ROM from Doug's private fixtures, pushed to the test emulator only; its tests are skipped when it
 * is not there. Nothing is written into a game folder.
 */
@RunWith(AndroidJUnit4::class)
class RomFingerprintTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixture = File("/data/local/tmp/goldenage-fixtures/Adventure Island (USA, Europe).gb")
    private val known = Fingerprint(131_072, "64F4FA44", "d67e58bf5f39d5fb073fed85c3d9bede", "4a61945c1e3a37301748314777835c0e122a67e6")

    private fun of(bytes: ByteArray, name: String, maxInner: Long = RomFingerprint.MAX_INNER, cancelAfter: Long = Long.MAX_VALUE,
                   progress: MutableList<Long> = mutableListOf()): Fingerprint? {
        var seen = 0L
        return RomFingerprint.of(ByteArrayInputStream(bytes), name, if (name.endsWith(".zip")) -1 else bytes.size.toLong(),
            { n -> seen = n; progress += n }, { seen >= cancelAfter }, maxInner)
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> for ((name, bytes) in entries) { z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() } }
    }.toByteArray()

    @Test fun aRealRomsFingerprintsAreTheKnownValues() {
        assumeTrue("the private fixture ROM is not on this device", fixture.canRead())
        assertEquals(known, of(fixture.readBytes(), fixture.name))
    }

    @Test fun aZippedRomGivesTheRomsOwnFingerprintsNotTheZips() {
        assumeTrue("the private fixture ROM is not on this device", fixture.canRead())
        val rom = fixture.readBytes()
        val packed = zip("readme.txt" to "Have fun".toByteArray(), "games/${fixture.name}" to rom, "cover.png" to ByteArray(9_000))
        assertEquals(known.copy(innerName = fixture.name), of(packed, "Adventure Island.zip"))
    }

    @Test fun ofSeveralRomsInAZipTheLargestIsTheGame() {
        val small = ByteArray(1_000) { 1 }
        val large = ByteArray(5_000) { 2 }
        val found = of(zip("a.bin" to small, "b.bin" to large), "set.zip")
        assertEquals("b.bin", found?.innerName)
        assertEquals(5_000L, found?.size)
    }

    @Test fun aZipThatInflatesPastItsLimitIsRefused() {
        val bomb = zip("big.bin" to ByteArray(2 * 1024 * 1024))
        assertTrue("it is small on the disk", bomb.size < 10_000)
        assertNull(of(bomb, "bomb.zip", maxInner = 1024 * 1024))
    }

    @Test fun aZipWithNoRomInItHasNoFingerprint() {
        assertNull(of(zip("readme.txt" to "x".toByteArray(), "box.jpg" to ByteArray(10)), "art.zip"))
    }

    @Test fun readingReportsProgressAndStopsWhenCancelled() {
        val bytes = ByteArray(12 * 1024 * 1024) { (it % 251).toByte() }
        val progress = mutableListOf<Long>()
        val done = of(bytes, "big.iso", progress = progress)
        assertEquals(bytes.size.toLong(), done?.size)
        assertTrue("progress along the way: $progress", progress.size >= 3 && progress.last() == bytes.size.toLong())
        assertNull("cancelled part way", of(bytes, "big.iso", cancelAfter = 4L * 1024 * 1024))
    }

    @Test fun aFileThatChangedWhileItWasReadHasNoFingerprint() {
        val bytes = ByteArray(1_000)
        assertNull(RomFingerprint.of(ByteArrayInputStream(bytes), "x.gb", 999, {}, { false }))
    }

    @Test fun arcadeSetsAreMatchedByNameOnly() {
        assertTrue(RomFingerprint.byNameOnly("arcade"))
        assertTrue(RomFingerprint.byNameOnly("fbneo"))
        assertTrue(!RomFingerprint.byNameOnly("gameboy"))
        assertTrue("a Neo Geo CD disc is not an arcade set", !RomFingerprint.byNameOnly("neo-geo-cd"))
    }

    @Test fun theCacheKeepsFingerprintsAcrossRestartsSkipsATornLineAndStaysSmall() {
        val file = File(context.cacheDir, "fingerprint-cache-test").apply { delete() }
        val cache = FingerprintCache(file)
        val key = FingerprintCache.key("tree|doc", 131_072, 1_700_000_000_000)
        cache.put(key, known)
        assertEquals("after a restart", known, FingerprintCache(file).get(key))
        assertNull("a changed file is another key", FingerprintCache(file).get(FingerprintCache.key("tree|doc", 131_072, 1_700_000_000_001)))
        file.appendText("{\"key\":\"torn")
        assertEquals("a torn last line is skipped", known, FingerprintCache(file).get(key))
        val again = FingerprintCache(file)
        repeat(500) { again.put(key, known.copy(size = it.toLong())) }
        assertEquals(499L, FingerprintCache(file).get(key)?.size)
        assertTrue("compacted: ${file.readLines().size} lines", file.readLines().size < 200)
        file.delete()
    }

    /**
     * INV-373 (T373, baseline 522): the same file, unchanged in identity, size and time, under another parser or algorithm
     * version is a cache miss, so the caller reads it again; the recomputed value is kept under the current version and
     * the old row is never relabelled. Rows without versions, or with a version coerced to text, are misses too.
     */
    @Test fun aFingerprintFromAnotherProducerVersionIsAMissAndIsRecomputed() {
        val file = File(context.cacheDir, "fingerprint-cache-373").apply { delete() }
        val key = FingerprintCache.key("tree|doc", 131_072, 1_700_000_000_000)
        val current = RomFingerprint.PRODUCER
        val olderParser = FingerprintProducer(current.algorithm, current.algorithmVersion, current.parser, current.parserVersion + 1)
        val olderAlgorithm = FingerprintProducer(current.algorithm, current.algorithmVersion + 1, current.parser, current.parserVersion)
        FingerprintCache(file, olderParser).put(key, known.copy(producer = olderParser))
        FingerprintCache(file, olderAlgorithm).put(key, known.copy(producer = olderAlgorithm))
        assertNull("another parser's or algorithm's fingerprint is a miss", FingerprintCache(file).get(key))
        val recomputed = known
        FingerprintCache(file).put(key, recomputed)
        assertEquals("the recomputed value is kept under the current version", recomputed, FingerprintCache(file).get(key))
        assertEquals("the older row is never relabelled", known.copy(producer = olderParser),
            FingerprintCache(file, olderParser).get(key))
        file.delete()
        val bare = JSONObject().put("key", key).put("size", known.size).put("crc32", known.crc32)
            .put("md5", known.md5).put("sha1", known.sha1).put("inner", JSONObject.NULL)
        file.writeText(bare.toString() + "\n")
        assertNull("a row from before versions is a miss", FingerprintCache(file).get(key))
        file.writeText(current.stamp(JSONObject(bare.toString())).put("parserVersion", current.parserVersion.toString())
            .toString() + "\n")
        assertNull("a version written as text is a miss", FingerprintCache(file).get(key))
        file.delete()
    }

    /** Skipped metadata must not bypass the same per-entry inflation bound as a ROM candidate. */
    @Test fun skippedZipEntriesCannotBypassTheInflationLimit() {
        val archive = zip("readme.txt" to ByteArray(64 * 1024), "game.bin" to ByteArray(16))
        assertNull("an ignored entry still consumes the inflation budget", of(archive, "skipped.zip", maxInner = 1024))
    }

    /** An archive with no ROM candidates must still consult cancellation before draining ignored data. */
    @Test fun cancellationIsCheckedForAZipContainingOnlySkippedEntries() {
        val archive = zip("readme.txt" to ByteArray(64 * 1024))
        var cancellationChecks = 0
        val found = RomFingerprint.of(ByteArrayInputStream(archive), "cancelled.zip", archive.size.toLong(), {},
            { cancellationChecks++; true }, maxInner = 1024)
        assertNull("a cancelled archive has no fingerprint", found)
        assertTrue("cancellation is checked for skipped entries", cancellationChecks > 0)
    }

}
