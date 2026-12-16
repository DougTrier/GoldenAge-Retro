/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import com.goldenageretro.launcher.smb.SmbReadAheadCache
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Permanent regression & adversarial test suite for The Hop Network Music Libraries:
 * - `INV-HOP-NET-001`: No credentials leave the approved local security boundary.
 * - `INV-HOP-NET-002`: No plaintext credentials in persistent storage or logs.
 * - `INV-HOP-NET-003`: Network operations never block the UI thread.
 * - `INV-HOP-NET-004`: Unavailable sources do not cause permanent library deletion.
 * - `INV-HOP-NET-005`: Audio and artwork caches remain bounded.
 * - `INV-HOP-NET-006`: Network failure cannot corrupt mechanical or playback state.
 * - `INV-HOP-NET-007`: Source music files are never modified or deleted by playback.
 * - `INV-HOP-NET-008`: All configuration entry points share the same connection manager.
 * - `INV-HOP-NET-009`: Unsupported audio capabilities are handled safely.
 * - `INV-HOP-NET-010`: No insecure SMB downgrade or authentication bypass.
 * - `INV-HOP-NET-011`: No unauthorized Local Hub network file access.
 * - `INV-HOP-NET-012`: Existing GoldenAge Retro functionality remains unaffected.
 */
class HopNetworkLibraryTest {

    @Test
    fun invHopNet001And002_profilesAndRootsNeverSerializePasswordsOrSecrets() {
        val profile = HopNetworkProfile(
            id = "prof-a1b2c3d4",
            smbShareId = "12345678",
            displayName = "Studio NAS",
            host = "StudioNAS",
            port = 445,
            boundShare = "",
            domain = "WORKGROUP",
            user = "music_readonly",
            sourceKind = HopSourceKind.NAS,
            enabled = true,
        )
        val pFields = profile.toNonSecretFieldMap()
        assertFalse("INV-HOP-NET-002: Profile must never serialize password key", pFields.keys.any { it.contains("pass", true) || it.contains("secret", true) })
        assertEquals("StudioNAS", pFields["host"])
        assertEquals("music_readonly", pFields["user"])

        val root = HopNetworkFolderRoot(
            id = "root-00112233",
            profileId = profile.id,
            displayName = "StudioNAS · Music",
            share = "Share",
            subfolder = "Music",
            enabled = true,
            recursive = true,
            trackCount = 420,
            albumCount = 45,
        )
        val rFields = root.toNonSecretFieldMap()
        assertFalse("INV-HOP-NET-002: Root must never serialize password key", rFields.keys.any { it.contains("pass", true) || it.contains("secret", true) })
        assertEquals("\\\\StudioNAS\\Share\\Music", root.uncPath(profile.host))
    }

    @Test
    fun invHopNet005_smbReadAheadCacheStaysStrictlyBoundedAcrossSequentialReverseAndScratchReads() {
        val totalSize = 8 * 1024 * 1024L // 8 MiB synthetic audio stream
        var networkFetches = 0
        val cache = SmbReadAheadCache(
            fileSize = totalSize,
            blockSize = 128 * 1024,
            maxBlocks = 16,
        ) { offset, target, len ->
            networkFetches++
            for (i in 0 until len) {
                target[i] = (((offset + i) * 31L) and 0xFFL).toByte()
            }
            len
        }

        // 1. Sequential 4 KiB reads across 512 KiB should only trigger 4 SMB fetches (not 128!)
        val chunk = ByteArray(4096)
        for (step in 0 until 128) {
            val off = step * 4096L
            val n = cache.read(off, chunk.size, chunk)
            assertEquals(4096, n)
            val expected = ByteArray(4096) { i -> (((off + i) * 31L) and 0xFFL).toByte() }
            assertArrayEquals(expected, chunk)
        }
        assertEquals("Read-ahead must batch 128 x 4KiB reads into 4 x 128KiB SMB fetches", 4, networkFetches)

        // 2. Reverse playback & rapid vinyl scratching within the hot window hits cache with ZERO extra SMB reads!
        val beforeScratchFetches = networkFetches
        for (step in 127 downTo 0) {
            val off = step * 4096L
            val n = cache.read(off, chunk.size, chunk)
            assertEquals(4096, n)
        }
        assertEquals("Reverse playback within 2 MiB hot window must require 0 extra SMB reads", beforeScratchFetches, networkFetches)

        // 3. Scanning the entire 8 MiB file must NEVER exceed the 2 MiB hard cache cap!
        for (block in 0 until 64) {
            cache.read(block * 128L * 1024L, 1024, chunk)
            assertTrue(
                "INV-HOP-NET-005: Cache bytes (${cache.currentCachedBytes()}) must stay <= ${cache.maxCachedBytes}",
                cache.currentCachedBytes() <= cache.maxCachedBytes,
            )
        }
        cache.clear()
        assertEquals("INV-HOP-NET-005: Cache must release all memory on close", 0L, cache.currentCachedBytes())
    }

    @Test
    fun adversarialPathParsingRejectsTraversalAndControlCharactersWhileAcceptingValidUncAndIps() {
        // Valid UNC, IPv4, hostname + share + subfolder inputs
        val nas = HopNetworkPaths.parseInput("\\\\StudioNAS\\Share\\Music")
        assertNotNull(nas)
        assertEquals("StudioNAS", nas?.host)
        assertEquals("Share", nas?.share)
        assertEquals("Music", nas?.subfolder)

        val ip = HopNetworkPaths.parseInput("\\\\192.168.1.100\\Share\\Music\\Rock")
        assertNotNull(ip)
        assertEquals("192.168.1.100", ip?.host)
        assertEquals("Share", ip?.share)
        assertEquals("Music/Rock", ip?.subfolder)

        val separate = HopNetworkPaths.parseInput("DESKTOP-PC", "SharedMusic", "Vinyl/1980s")
        assertNotNull(separate)
        assertEquals("DESKTOP-PC", separate?.host)
        assertEquals("SharedMusic", separate?.share)
        assertEquals("Vinyl/1980s", separate?.subfolder)

        // Adversarial traversal, drive injection, NUL & control-char attacks MUST be rejected!
        assertNull(HopNetworkPaths.parseInput("\\\\StudioNAS\\Share\\..\\Windows"))
        assertNull(HopNetworkPaths.parseInput("StudioNAS", "Share", "Music/../../etc/passwd"))
        assertNull(HopNetworkPaths.parseInput("StudioNAS", "Share", listOf("C", "Windows").joinToString(":\\")))
        assertNull(HopNetworkPaths.parseInput("StudioNAS\r\n", "Share", "Music"))
        assertNull(HopNetworkPaths.parseInput("StudioNAS", "Share", "Music\u0000evil"))
        assertNull(HopNetworkPaths.joinRelative("Music", ".."))
        assertNull(HopNetworkPaths.joinRelative("Music", "sub/../../escape"))
        assertNull(HopNetworkPaths.sanitizeSubfolder("a".repeat(600)))
    }

    @Test
    fun overlapDetectionAndCanonicalFileKeysPreventDuplicateIndexingAcrossOverlappingRoots() {
        assertTrue(HopNetworkPaths.pathsOverlap("Share/Music", "Share/Music/Rock"))
        assertTrue(HopNetworkPaths.pathsOverlap("Share/Music/Rock", "Share/Music"))
        assertTrue(HopNetworkPaths.pathsOverlap("share/music", "SHARE/MUSIC"))
        assertFalse(HopNetworkPaths.pathsOverlap("Share/Music", "Share/Music2"))
        assertFalse(HopNetworkPaths.pathsOverlap("Share/Music", "Share/Podcasts"))

        val keyA = HopNetworkPaths.canonicalFileKey("StudioNAS", 445, "Share", "Music/Rock/01 Song.flac")
        val keyB = HopNetworkPaths.canonicalFileKey("studionas", 445, "share", "music\\rock\\01 song.flac")
        assertEquals("Canonical keys must normalize case and slashes for duplicate suppression", keyA, keyB)

        // End-to-end deduplication across overlapping parent & child roots on the same server profile!
        val prof = HopNetworkProfile("prof-1", "s1", "StudioNAS", "StudioNAS", 445, "", "", "ro", HopSourceKind.NAS, true)
        val rootParent = HopNetworkFolderRoot("root-parent", "prof-1", "All Music", "Share", "Music", true, true)
        val rootChild = HopNetworkFolderRoot("root-child", "prof-1", "Rock", "Share", "Music/Rock", true, true)
        val deduped = HopNetworkPaths.deduplicateByCanonicalPath(
            listOf(
                rootParent to listOf("Music/Rock/01 Song.flac" to "from-parent", "Music/Jazz/02 Tune.flac" to "from-parent-jazz"),
                rootChild to listOf("Music/Rock/01 Song.flac" to "from-child"),
            ),
            mapOf(prof.id to prof),
        )
        assertEquals("Overlapping roots must produce 2 unique tracks, not 3", 2, deduped.size)
        assertTrue("More specific folder root wins deterministically", "from-child" in deduped)
        assertTrue("Non-overlapping track from parent root stays intact", "from-parent-jazz" in deduped)
    }

    @Test
    fun scannerMetadataInferenceHandlesRealNasDiscographiesUnicodeAndRejectsPlaylists() {
        val meta1 = HopNetworkScanner.parseAudioFileMetadata(
            fileName = "06 - Back in Black.mp3",
            folderAlbum = "1980 Back in Black",
            folderArtist = "AC/DC",
            folderYear = "1980",
            relPath = "Music/AcDc - Complete Discography Mp3 320Kbps/1980 Back in Black/06 - Back in Black.mp3",
        )
        assertEquals(6, meta1.trackNumber)
        assertEquals("Back in Black", meta1.title)
        assertEquals("AC/DC", meta1.artist)
        assertEquals("1980", meta1.year)
        assertEquals(1, meta1.discNumber)

        val meta2 = HopNetworkScanner.parseAudioFileMetadata(
            fileName = "02 - Jóga ⭐️.flac",
            folderAlbum = "Homogenic",
            folderArtist = "Björk",
            folderYear = "1997",
            relPath = "Music/Björk/Homogenic/CD2/02 - Jóga ⭐️.flac",
        )
        assertEquals(2, meta2.trackNumber)
        assertEquals(2, meta2.discNumber)
        assertEquals("Jóga ⭐️", meta2.title)
        assertEquals("Björk", meta2.artist)

        // Playlists and CUE sheets MUST NEVER be indexed as playable audio tracks!
        assertFalse(HopCrate.isAudio("00 - Album.m3u", null))
        assertFalse(HopCrate.isAudio("Album.cue", null))
        assertFalse(HopCrate.isAudio("playlist.pls", null))
        assertTrue(HopCrate.isAudio("01 - Track.flac", null))
        assertTrue(HopCrate.isAudio("01 - Track.mp3", null))
        assertTrue(HopCrate.isAudio("01 - Track.wav", null))
    }

    @Test
    fun invHopNet009_explicitMediumPreferenceOverridesReleaseYearAcrossLocalAndNetworkSources() {
        // Year alone (1995) MUST NOT arbitrarily force CD without an explicit tag or saved preference!
        assertEquals(
            HopDeckMode.VINYL,
            HopCrate.resolveDeckModeFromMetadata("content://net/Share/Music/Album (1995)/01.flac", "Album (1995)", "01.flac", year = "1995"),
        )
        // Explicit saved user preference (Cassette or CD or Vinyl) ALWAYS wins regardless of storage location or year!
        assertEquals(
            HopDeckMode.TAPE,
            HopCrate.resolveDeckModeFromMetadata(
                uriPath = "content://net/Share/Music/1995/01.flac",
                album = "Album (1995)",
                fileName = "01.flac",
                year = "1995",
                explicitPreference = HopDeckMode.TAPE,
            ),
        )
        assertEquals(
            HopDeckMode.CD,
            HopCrate.resolveDeckModeFromMetadata(
                uriPath = "content://net/Share/Music/1973_DarkSide/01.flac",
                album = "Dark Side of the Moon",
                fileName = "01.flac",
                year = "1973",
                explicitPreference = HopDeckMode.CD,
            ),
        )
    }

    @Test
    fun adversarialShareValidationBlocksIpcTraversalAndWhitespaceBypass() {
        assertEquals("Share", HopNetworkPaths.sanitizeShareName("Share"))
        assertEquals("SharedMusic", HopNetworkPaths.sanitizeShareName(" SharedMusic "))
        assertNull("IPC$ admin share must be rejected", HopNetworkPaths.sanitizeShareName("IPC$"))
        assertNull("Case-insensitive ipc$ must be rejected", HopNetworkPaths.sanitizeShareName("ipc$"))
        assertNull("Slash traversal in share must be rejected", HopNetworkPaths.sanitizeShareName("Share/../../secret"))
        assertNull("Backslash in share must be rejected", HopNetworkPaths.sanitizeShareName("Share\\Music"))
        assertNull("Colon in share must be rejected", HopNetworkPaths.sanitizeShareName("C:"))
        assertNull("Dot-dot share must be rejected", HopNetworkPaths.sanitizeShareName(".."))
        assertNull("NUL in share must be rejected", HopNetworkPaths.sanitizeShareName("Share\u0000"))
        assertNull("Oversized share must be rejected", HopNetworkPaths.sanitizeShareName("a".repeat(256)))

        // Whitespace-padded traversal and control chars in subfolder / joinRelative must also be rejected!
        assertNull(HopNetworkPaths.sanitizeSubfolder("Music/ .. /secret"))
        assertNull(HopNetworkPaths.joinRelative("Music", "bad\u0000name"))
        assertNull(HopNetworkPaths.joinRelative("Music", "bad:name"))
        assertNull(HopNetworkPaths.joinRelative("Music", "a".repeat(256)))
    }

    @Test
    fun invHopNet005_smbReadAheadCacheClampsOutBufferAndDoesNotCacheShortReads() {
        var callCount = 0
        val cache = SmbReadAheadCache(
            fileSize = 256 * 1024L,
            blockSize = 128 * 1024,
            maxBlocks = 4,
        ) { _, target, len ->
            callCount++
            // First fetch returns a transient truncated short read; second fetch succeeds in full.
            if (callCount == 1) {
                target[0] = 0x42
                1
            } else if (callCount == 2) {
                0 // simulate transient EOF mid-block
            } else {
                for (i in 0 until len) target[i] = 0x55
                len
            }
        }
        val smallOut = ByteArray(16)
        // Passing length > smallOut.size must clamp cleanly without throwing ArrayIndexOutOfBoundsException!
        val firstRead = cache.read(0L, 4096, smallOut)
        assertEquals(1, firstRead)
        assertEquals(0x42.toByte(), smallOut[0])
        assertEquals("Truncated short read must NEVER be cached in LRU", 0L, cache.currentCachedBytes())

        // Subsequent read refetches cleanly and caches the full 128 KiB block!
        val secondRead = cache.read(0L, 4096, smallOut)
        assertEquals("Read length must clamp cleanly to out.size (16)", 16, secondRead)
        assertEquals(0x55.toByte(), smallOut[15])
        assertEquals(128L * 1024L, cache.currentCachedBytes())
    }

    @Test
    fun warpInspiredNasScannerPrunesOsAndNasMetadataDirectories() {
        assertTrue("@eadir" in HopNetworkScanner.PRUNED_OS_AND_NAS_DIRS)
        assertTrue("#recycle" in HopNetworkScanner.PRUNED_OS_AND_NAS_DIRS)
        assertTrue("\$recycle.bin" in HopNetworkScanner.PRUNED_OS_AND_NAS_DIRS)
        assertTrue(".thumbs" in HopNetworkScanner.PRUNED_OS_AND_NAS_DIRS)
        assertFalse("music" in HopNetworkScanner.PRUNED_OS_AND_NAS_DIRS)
    }

    @Test
    fun invHopDl_unsafeRemoteFilenamesAndMetadataAreSanitizedAndNonAudioRejected() {
        assertEquals("01 - Back in Black.flac", HopDownloadPaths.sanitizeAudioFileName("01 - Back in Black.flac"))
        assertEquals("evil.mp3", HopDownloadPaths.sanitizeAudioFileName("../../etc/evil.mp3"))
        assertEquals("_CON.mp3", HopDownloadPaths.sanitizeAudioFileName("CON.mp3"))
        assertEquals("_NUL.wav", HopDownloadPaths.sanitizeAudioFileName("NUL.wav"))
        assertEquals("Bad Name.flac", HopDownloadPaths.sanitizeAudioFileName("Bad:*?\"<>|Name.flac"))
        assertNull("Executable extension must be rejected", HopDownloadPaths.sanitizeAudioFileName("malware.exe"))
        assertNull("Playlist extension must be rejected", HopDownloadPaths.sanitizeAudioFileName("album.m3u"))
        assertNull("NUL byte in filename must be rejected", HopDownloadPaths.sanitizeAudioFileName("track\u0000.mp3"))

        assertEquals("Unknown Artist", HopDownloadPaths.sanitizeFolderSegment("../../..", "Unknown Artist"))
        assertEquals("_AUX", HopDownloadPaths.sanitizeFolderSegment("AUX", "Unknown Album"))
        assertEquals("AC DC Live", HopDownloadPaths.sanitizeFolderSegment("AC/DC: Live..", "Unknown Album"))

        // Partial staging files must NEVER be treated as playable audio tracks!
        val staging = HopDownloadPaths.stagingFileName("01 - Track.flac")
        assertTrue(staging.startsWith("."))
        assertTrue(staging.endsWith(".hoppart"))
        assertFalse("Staging .hoppart file must NEVER pass HopCrate.isAudio", HopCrate.isAudio(staging, "audio/flac"))
    }

    private class FakeCopyTarget(
        var freeBytes: Long = 512L * 1024L * 1024L,
        val files: LinkedHashMap<String, ByteArray> = LinkedHashMap(),
    ) : HopVerifiedCopyEngine.TargetAdapter {
        private val stagingStreams = HashMap<String, ByteArrayOutputStream>()
        val deletedIds = ArrayList<String>()

        override fun availableBytes(): Long = freeBytes
        override fun findExisting(fileName: String): String? = if (fileName in files) fileName else null
        override fun createStaging(stagingName: String): String {
            stagingStreams[stagingName] = ByteArrayOutputStream()
            return stagingName
        }
        override fun openStagingOutput(stagingId: String): OutputStream? = stagingStreams[stagingId]
        override fun renameStaging(stagingId: String, finalName: String): String? {
            val bytes = stagingStreams.remove(stagingId)?.toByteArray() ?: return null
            files[finalName] = bytes
            return finalName
        }
        override fun deleteStaging(stagingId: String): Boolean {
            stagingStreams.remove(stagingId)
            deletedIds.add(stagingId)
            return true
        }
        fun activeStagingCount(): Int = stagingStreams.size
    }

    @Test
    fun invHopDl_verifiedCopyHandlesSuccessInsufficientStorageDuplicatesDisconnectCancelAndPlayback() = runBlocking {
        val payload = ByteArray(150_000) { i -> (i * 17 and 0xFF).toByte() }

        // 1. Successful verified copy preserves exact bytes with zero staging leftovers while playback is active!
        val okTarget = FakeCopyTarget()
        val ok = HopVerifiedCopyEngine.copyVerified(
            safeFileName = "01 - Track.flac",
            expectedBytes = payload.size.toLong(),
            openSource = { ByteArrayInputStream(payload) },
            target = okTarget,
            isCancelled = { false },
            isPlaybackActive = { true },
        )
        assertTrue("Expected Completed, got $ok", ok is HopCopyOutcome.Completed)
        assertArrayEquals(payload, okTarget.files["01 - Track.flac"])
        assertEquals(0, okTarget.activeStagingCount())

        // 2. Unrelated existing file at same filename must NOT be overwritten OR falsely linked (Astra R03)!
        val origBytes = byteArrayOf(1, 2, 3, 4)
        val dupTarget = FakeCopyTarget(files = linkedMapOf("01 - Track.flac" to origBytes))
        val dup = HopVerifiedCopyEngine.copyVerified(
            safeFileName = "01 - Track.flac",
            expectedBytes = payload.size.toLong(),
            openSource = { ByteArrayInputStream(payload) },
            target = dupTarget,
            isCancelled = { false },
            isPlaybackActive = { false },
        )
        assertTrue("Occupied filename must disambiguate into a new Completed file, got $dup", dup is HopCopyOutcome.Completed)
        val dupDone = dup as HopCopyOutcome.Completed
        assertEquals("01 - Track (2).flac", dupDone.finalId)
        assertEquals("01 - Track (2).flac", dupDone.finalFileName)
        assertEquals(64, dupDone.sha256.length)
        assertArrayEquals("Unrelated existing file must remain untouched", origBytes, dupTarget.files["01 - Track.flac"])
        assertArrayEquals("New recording must be written to disambiguated file", payload, dupTarget.files["01 - Track (2).flac"])

        // 3. Insufficient storage must fail BEFORE creating any staging file!
        val fullTarget = FakeCopyTarget(freeBytes = 10L * 1024L * 1024L)
        val noRoom = HopVerifiedCopyEngine.copyVerified(
            safeFileName = "02 - Big.flac",
            expectedBytes = 40L * 1024L * 1024L,
            openSource = { ByteArrayInputStream(payload) },
            target = fullTarget,
            isCancelled = { false },
            isPlaybackActive = { false },
        )
        assertTrue("Expected InsufficientStorage", noRoom is HopCopyOutcome.InsufficientStorage)
        assertTrue("No file created on insufficient storage", fullTarget.files.isEmpty())
        assertEquals(0, fullTarget.activeStagingCount())

        // 4. Mid-transfer network disconnect deletes partial staging file and leaves ZERO playable track!
        val dropTarget = FakeCopyTarget()
        val dropped = HopVerifiedCopyEngine.copyVerified(
            safeFileName = "03 - Drop.flac",
            expectedBytes = payload.size.toLong(),
            openSource = {
                object : InputStream() {
                    private var readOnce = false
                    override fun read(): Int = -1
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (!readOnce) {
                            readOnce = true
                            b[off] = 0x11
                            return 1
                        }
                        throw IOException("SMB session reset mid-transfer")
                    }
                }
            },
            target = dropTarget,
            isCancelled = { false },
            isPlaybackActive = { false },
        )
        assertTrue("Disconnect must fail cleanly", dropped is HopCopyOutcome.Failed)
        assertTrue("Partial file must NEVER become playable", dropTarget.files.isEmpty())
        assertEquals(0, dropTarget.activeStagingCount())
        assertEquals("Staging file must be deleted on disconnect", 1, dropTarget.deletedIds.size)

        // 5. Truncated short read (mismatch vs expectedBytes) discards partial file!
        val shortTarget = FakeCopyTarget()
        val shortRes = HopVerifiedCopyEngine.copyVerified(
            safeFileName = "04 - Short.flac",
            expectedBytes = payload.size.toLong(),
            openSource = { ByteArrayInputStream(payload.copyOf(1024)) },
            target = shortTarget,
            isCancelled = { false },
            isPlaybackActive = { false },
        )
        assertTrue("Truncated stream must fail completeness check", shortRes is HopCopyOutcome.Failed)
        assertTrue(shortTarget.files.isEmpty())
        assertEquals(1, shortTarget.deletedIds.size)

        // 6. Mid-transfer cancellation deletes staging file immediately!
        val cancelTarget = FakeCopyTarget()
        var chunks = 0
        val cancelRes = HopVerifiedCopyEngine.copyVerified(
            safeFileName = "05 - Cancel.flac",
            expectedBytes = payload.size.toLong(),
            openSource = { ByteArrayInputStream(payload) },
            target = cancelTarget,
            isCancelled = { chunks >= 1 },
            isPlaybackActive = { false },
            onProgress = { _, _ -> chunks++ },
        )
        assertEquals(HopCopyOutcome.Cancelled(cleanupSucceeded = true), cancelRes)
        assertTrue(cancelTarget.files.isEmpty())
        assertEquals(1, cancelTarget.deletedIds.size)
    }

    @Test
    fun r03_offlineIdentityRequiresVerifiedLinkAndNeverDeletesUnownedStaging() = runBlocking {
        // 1. Equal-size unrelated local file with identical sanitized name must NEVER hijack offline identity!
        val unrelatedBytes = ByteArray(64) { 0x11 }
        val remoteBytes = ByteArray(64) { 0x77 }
        val target = FakeCopyTarget(files = linkedMapOf("Track.flac" to unrelatedBytes))
        var sourceOpens = 0
        val res = HopVerifiedCopyEngine.copyVerified(
            safeFileName = "Track.flac",
            expectedBytes = remoteBytes.size.toLong(),
            openSource = { sourceOpens++; ByteArrayInputStream(remoteBytes) },
            target = target,
            isCancelled = { false },
            isPlaybackActive = { false },
        )
        assertEquals("Must open remote source rather than reusing unverified filename", 1, sourceOpens)
        val completed = res as HopCopyOutcome.Completed
        assertEquals("Track (2).flac", completed.finalId)
        assertArrayEquals("Unrelated file preserved byte-for-byte", unrelatedBytes, target.files["Track.flac"])
        assertArrayEquals("Remote song written to disambiguated target", remoteBytes, target.files["Track (2).flac"])

        // 2. Unified merger NEVER grants an offline badge by filename alone when copyLinks has no verified entry!
        data class MiniTrack(val uri: String, val key: String, val fp: String, val offline: Boolean = false)
        val unrelatedLocal = MiniTrack("content://local/Track.flac", "", "artist|album|track.flac")
        val downloadedLocal = MiniTrack("content://local/Track (2).flac", "", "artist|album|track (2).flac")
        val remoteTrack = MiniTrack("content://nas/Track.flac", "prof|Track.flac", "artist|album|track.flac")
        val noLinkMerged = HopUnifiedLibraryMerger.mergeUnifiedItems(
            localItems = listOf(unrelatedLocal),
            networkItems = listOf(remoteTrack),
            localUriOf = { it.uri },
            networkKeyOf = { it.key },
            copyRecords = emptyMap(),
            preferLocalInUnified = true,
            markLocalWithNetworkLink = { loc, _ -> loc.copy(offline = true) },
            markNetworkHasOfflineCopy = { net -> net.copy(offline = true) },
        )
        assertEquals("Unrelated local and remote track must stay distinct without verified link", 2, noLinkMerged.size)
        assertFalse("Unrelated local file must NOT receive offline badge", noLinkMerged[0].offline)

        // With verified link to Track (2).flac, ONLY Track (2).flac receives the offline badge and is played!
        val verifiedRec = HopLocalCopyRecord(
            localUri = downloadedLocal.uri,
            byteSize = remoteBytes.size.toLong(),
            sha256 = completed.sha256,
        )
        val linkedMerged = HopUnifiedLibraryMerger.mergeUnifiedItems(
            localItems = listOf(unrelatedLocal, downloadedLocal),
            networkItems = listOf(remoteTrack),
            localUriOf = { it.uri },
            networkKeyOf = { it.key },
            copyRecords = mapOf("prof|Track.flac" to verifiedRec),
            preferLocalInUnified = true,
            markLocalWithNetworkLink = { loc, _ -> loc.copy(offline = true) },
            markNetworkHasOfflineCopy = { net -> net.copy(offline = true) },
        )
        assertEquals(2, linkedMerged.size)
        assertFalse("Unrelated Track.flac stays unlinked", linkedMerged[0].offline)
        assertTrue("Verified Track (2).flac carries offline badge", linkedMerged[1].offline)
        assertEquals(downloadedLocal.uri, linkedMerged[1].uri)

        // 3. Pre-existing staging-looking hidden files (.hoppart and .hoppart.bin) must NEVER be deleted!
        val preStageTarget = FakeCopyTarget(
            files = linkedMapOf(
                ".Track.flac.hoppart" to byteArrayOf(9, 9),
                ".Track.flac.hoppart.bin" to byteArrayOf(8, 8),
            ),
        )
        val preStageRes = HopVerifiedCopyEngine.copyVerified(
            safeFileName = "Track.flac",
            expectedBytes = remoteBytes.size.toLong(),
            openSource = { ByteArrayInputStream(remoteBytes.copyOf(10)) }, // short read -> triggers cleanup
            target = preStageTarget,
            isCancelled = { false },
            isPlaybackActive = { false },
        )
        assertTrue(preStageRes is HopCopyOutcome.Failed)
        assertTrue("Pre-existing .hoppart must NOT be deleted", ".Track.flac.hoppart" in preStageTarget.files)
        assertTrue("Pre-existing .hoppart.bin must NOT be deleted", ".Track.flac.hoppart.bin" in preStageTarget.files)
        assertFalse("Unowned .hoppart must not appear in deletedIds", ".Track.flac.hoppart" in preStageTarget.deletedIds)
        assertFalse("Unowned .hoppart.bin must not appear in deletedIds", ".Track.flac.hoppart.bin" in preStageTarget.deletedIds)
        assertEquals("Only this operation's unique nonce staging ID is deleted", 1, preStageTarget.deletedIds.size)

        // 4. Late-arriving file during transfer (rename race) must disambiguate cleanly without overwriting!
        val raceBytes = byteArrayOf(4, 5, 6)
        val raceTarget = FakeCopyTarget()
        val raceRes = HopVerifiedCopyEngine.copyVerified(
            safeFileName = "Race.flac",
            expectedBytes = remoteBytes.size.toLong(),
            openSource = {
                // Another writer creates Race.flac while we are mid-stream!
                raceTarget.files["Race.flac"] = raceBytes
                ByteArrayInputStream(remoteBytes)
            },
            target = raceTarget,
            isCancelled = { false },
            isPlaybackActive = { false },
        )
        val raceDone = raceRes as HopCopyOutcome.Completed
        assertEquals("Race (2).flac", raceDone.finalId)
        assertArrayEquals("Late-arriving Race.flac must NOT be overwritten", raceBytes, raceTarget.files["Race.flac"])
        assertArrayEquals(remoteBytes, raceTarget.files["Race (2).flac"])

        // 5. Name exhaustion (all 64 slots occupied) fails safely with StorageError, touching ZERO files!
        val fullFiles = LinkedHashMap<String, ByteArray>()
        fullFiles["Busy.flac"] = byteArrayOf(1)
        for (i in 2..HopVerifiedCopyEngine.MAX_COLLISION_ATTEMPTS) {
            fullFiles[HopDownloadPaths.disambiguateAudioFileName("Busy.flac", i)] = byteArrayOf(i.toByte())
        }
        val exhaustedTarget = FakeCopyTarget(files = fullFiles)
        val exhaustedRes = HopVerifiedCopyEngine.copyVerified(
            safeFileName = "Busy.flac",
            expectedBytes = remoteBytes.size.toLong(),
            openSource = { ByteArrayInputStream(remoteBytes) },
            target = exhaustedTarget,
            isCancelled = { false },
            isPlaybackActive = { false },
        )
        assertTrue("Name exhaustion must return StorageError, got $exhaustedRes", exhaustedRes is HopCopyOutcome.StorageError)
        assertEquals(HopVerifiedCopyEngine.MAX_COLLISION_ATTEMPTS, exhaustedTarget.files.size)
        assertTrue("No deletions on name exhaustion", exhaustedTarget.deletedIds.isEmpty())
    }

    @Test
    fun invHopDl_unifiedMergerPrefersVerifiedLocalCopyWhenOfflineAndDeduplicates() {
        data class StubTrack(
            val uri: String,
            val netKey: String,
            val fp: String,
            val isNetwork: Boolean,
            val available: Boolean,
            val hasOffline: Boolean = false,
            val linkedSource: String = "",
        )
        val localDownloaded = StubTrack(
            uri = "content://local/Music/ACDC/BackInBlack/01.flac",
            netKey = "",
            fp = "acdc|back in black|01.flac",
            isNetwork = false,
            available = true,
        )
        val nasOfflineSameTrack = StubTrack(
            uri = "content://owned/net/01.flac",
            netKey = "prof-1|music/acdc/01.flac",
            fp = "acdc|back in black|01.flac",
            isNetwork = true,
            available = false, // NAS is offline!
        )
        val nasOtherTrack = StubTrack(
            uri = "content://owned/net/02.flac",
            netKey = "prof-1|music/acdc/02.flac",
            fp = "acdc|back in black|02.flac",
            isNetwork = true,
            available = false,
        )
        val verifiedHash = "a".repeat(64)
        val links = mapOf(
            "prof-1|music/acdc/01.flac" to HopLocalCopyRecord(
                localUri = localDownloaded.uri,
                byteSize = 4096L,
                sha256 = verifiedHash,
            ),
        )

        // Unified view: deduplicates 01.flac into ONE local-preferred item marked Available Offline even when NAS is offline!
        val unified = HopUnifiedLibraryMerger.mergeUnifiedItems(
            localItems = listOf(localDownloaded),
            networkItems = listOf(nasOfflineSameTrack, nasOtherTrack),
            localUriOf = { it.uri },
            networkKeyOf = { it.netKey },
            copyRecords = links,
            preferLocalInUnified = true,
            markLocalWithNetworkLink = { loc, _ -> loc.copy(hasOffline = true, available = true, linkedSource = "Studio NAS") },
            markNetworkHasOfflineCopy = { net -> net.copy(hasOffline = true) },
        )
        assertEquals("Unified view must deduplicate local + network copies (2 tracks, not 3)", 2, unified.size)
        val first = unified[0]
        assertFalse("Unified view must prefer local copy over offline NAS", first.isNetwork)
        assertTrue("Local copy must stay playable when NAS is offline", first.available)
        assertTrue("Unified copy must carry Available Offline flag", first.hasOffline)
        assertEquals("Studio NAS", first.linkedSource)

        // Explicit network filter view: honors explicit network source while still tagging Available Offline!
        val explicitNet = HopUnifiedLibraryMerger.mergeUnifiedItems(
            localItems = listOf(localDownloaded),
            networkItems = listOf(nasOfflineSameTrack, nasOtherTrack),
            localUriOf = { it.uri },
            networkKeyOf = { it.netKey },
            copyRecords = links,
            preferLocalInUnified = false,
            markLocalWithNetworkLink = { loc, _ -> loc },
            markNetworkHasOfflineCopy = { net -> net.copy(hasOffline = true) },
        )
        assertEquals(2, explicitNet.size)
        assertTrue(explicitNet[0].isNetwork)
        assertTrue("Network view must still tag Available Offline", explicitNet[0].hasOffline)
        assertFalse(explicitNet[1].hasOffline)
    }

    @Test
    fun invHopDl_dottedReservedNamesStorageOverflowAndPartialAlbumBadgeAccuracy() = runBlocking {
        // 1. Dotted Windows/FAT reserved device names must be neutralized (P3-9).
        assertEquals("_CON.backup.mp3", HopDownloadPaths.sanitizeAudioFileName("CON.backup.mp3"))
        assertEquals("_AUX.1", HopDownloadPaths.sanitizeFolderSegment("AUX.1", "Fallback"))
        assertEquals("_NUL.tar.gz.flac", HopDownloadPaths.sanitizeAudioFileName("NUL.tar.gz.flac"))

        // 2. Adversarial Long.MAX_VALUE remote file size must NEVER wrap Long arithmetic (P1-3).
        assertFalse(
            "Long.MAX_VALUE expected bytes must never overflow into false positive storage check",
            HopDownloadPaths.hasSufficientStorage(
                availableBytes = 10L * 1024L * 1024L * 1024L,
                expectedFileBytes = Long.MAX_VALUE,
            ),
        )
        assertFalse(
            "Near-MAX_VALUE expected bytes must never overflow",
            HopDownloadPaths.hasSufficientStorage(
                availableBytes = Long.MAX_VALUE,
                expectedFileBytes = Long.MAX_VALUE - 1024L,
            ),
        )
        val overflowTarget = object : HopVerifiedCopyEngine.TargetAdapter {
            override fun availableBytes(): Long = 2L * 1024L * 1024L * 1024L
            override fun findExisting(fileName: String): String? = null
            override fun createStaging(stagingName: String): String? = "never"
            override fun openStagingOutput(stagingId: String): OutputStream? = null
            override fun renameStaging(stagingId: String, finalName: String): String? = null
            override fun deleteStaging(stagingId: String): Boolean = true
        }
        val overflowRes = HopVerifiedCopyEngine.copyVerified(
            safeFileName = "01 - Giant.flac",
            expectedBytes = Long.MAX_VALUE,
            openSource = { ByteArrayInputStream(byteArrayOf(1, 2, 3)) },
            target = overflowTarget,
            isCancelled = { false },
            isPlaybackActive = { false },
        )
        assertTrue(overflowRes is HopCopyOutcome.InsufficientStorage)
        assertEquals(Long.MAX_VALUE, (overflowRes as HopCopyOutcome.InsufficientStorage).requiredBytes)

        // 3. Album badge accuracy: partial download MUST NOT claim whole album is Available Offline (P4-17).
        val offlineBadge = HopSourceBadgeInfo(HopSourceBadgeKind.AVAILABLE_OFFLINE, "Available Offline", "Studio NAS")
        val nasBadge = HopSourceBadgeInfo(HopSourceBadgeKind.NAS, "NAS", "Studio NAS")
        val unavailBadge = HopSourceBadgeInfo(HopSourceBadgeKind.NETWORK_UNAVAILABLE, "Network Unavailable", "Studio NAS")
        val localBadge = HopSourceBadgeInfo(HopSourceBadgeKind.LOCAL, "Local Music")

        val partialOnline = HopAlbum.resolveAlbumBadge(
            entries = listOf(
                Triple(false, true, offlineBadge),
                Triple(true, true, nasBadge),
            ),
            fallback = offlineBadge,
        )
        assertEquals("Partial download must stay NAS, not Available Offline", HopSourceBadgeKind.NAS, partialOnline.kind)

        val partialOffline = HopAlbum.resolveAlbumBadge(
            entries = listOf(
                Triple(false, true, offlineBadge),
                Triple(true, false, unavailBadge),
            ),
            fallback = offlineBadge,
        )
        assertEquals(
            "Partial download with unreachable NAS must show Network Unavailable",
            HopSourceBadgeKind.NETWORK_UNAVAILABLE,
            partialOffline.kind,
        )

        val allDownloaded = HopAlbum.resolveAlbumBadge(
            entries = listOf(
                Triple(false, true, offlineBadge),
                Triple(false, true, offlineBadge),
            ),
            fallback = offlineBadge,
        )
        assertEquals(
            "Fully downloaded album must show Available Offline",
            HopSourceBadgeKind.AVAILABLE_OFFLINE,
            allDownloaded.kind,
        )

        val pureLocal = HopAlbum.resolveAlbumBadge(
            entries = listOf(Triple(false, true, localBadge)),
            fallback = localBadge,
        )
        assertEquals(HopSourceBadgeKind.LOCAL, pureLocal.kind)
    }

    @Test
    fun invHopDl_jobGatePreservesOwnerIdentityAcrossWithContextAndSuperseding() = runBlocking {
        val gate = HopDownloadJobGate()
        val observed = java.util.Collections.synchronizedList(ArrayList<String>())
        val firstEntered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releaseFirst = kotlinx.coroutines.CompletableDeferred<Unit>()

        // 1. Owner identity must remain true inside nested withContext(Dispatchers.IO) (regression test for P1-1).
        val firstJob = gate.launchReplacing(this) { ownerJob, _ ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                if (gate.isCurrent(ownerJob)) observed.add("first-active")
                firstEntered.complete(Unit)
                try {
                    releaseFirst.await()
                } finally {
                    if (gate.isCurrent(ownerJob)) observed.add("first-stale-write")
                    gate.releaseIfCurrent(ownerJob)
                }
            }
        }
        firstEntered.await()
        assertTrue("First batch must observe itself as current inside withContext", "first-active" in observed)

        // 2. Superseding batch must cancel previous, prevent previous from publishing stale status, and run as current!
        val secondJob = gate.launchReplacing(this) { ownerJob, prevJob ->
            prevJob?.join()
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                if (gate.isCurrent(ownerJob)) observed.add("second-active")
                gate.releaseIfCurrent(ownerJob)
            }
        }
        secondJob.join()
        assertTrue("First job must be cancelled when superseded", firstJob.isCancelled)
        assertFalse("Cancelled first job must NEVER publish stale status", "first-stale-write" in observed)
        assertTrue("Second job must observe itself as current inside withContext", "second-active" in observed)

        // 3. Explicit cancelActive() must immediately revoke current ownership and cancel active job.
        val thirdEntered = kotlinx.coroutines.CompletableDeferred<Unit>()
        var sawCancelled = false
        val thirdJob = gate.launchReplacing(this) { ownerJob, _ ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                thirdEntered.complete(Unit)
                try {
                    kotlinx.coroutines.delay(60_000L)
                } finally {
                    sawCancelled = !gate.isCurrent(ownerJob) && !ownerJob.isActive
                    gate.releaseIfCurrent(ownerJob)
                }
            }
        }
        thirdEntered.await()
        gate.cancelActive()
        thirdJob.join()
        assertTrue("cancelActive() must cancel job and revoke ownership", sawCancelled)
    }

    @Test
    fun r04_indexDbSchemaAndCertifiedGenerationPredicatesPreventStaleCarryForward() {
        val dbSource = com.goldenageretro.launcher.SourceRule.wiring(
            "src/main/java/com/goldenageretro/launcher/hop/HopNetworkIndexDb.kt",
            until = "HopNetworkIndexDb SQLite schema and certified-generation predicates run under Android instrumentation",
        )
        assertTrue("Schema must track completed_gen column", dbSource.contains("completed_gen INTEGER NOT NULL DEFAULT 0"))
        assertTrue(
            "loadFolderCache must filter strictly by certified completed scan_gen",
            dbSource.contains("SELECT folder_path, mtime_ms, has_subdirs, track_count FROM net_folders WHERE root_id = ? AND scan_gen = ?"),
        )
        assertTrue(
            "carryForwardFolders must advance only certified-generation tracks",
            dbSource.contains("UPDATE net_tracks SET scan_gen = ? WHERE root_id = ? AND folder_path = ? AND scan_gen = ?"),
        )
        assertTrue(
            "carryForwardFolders must advance only certified-generation folders",
            dbSource.contains("UPDATE net_folders SET scan_gen = ? WHERE root_id = ? AND folder_path = ? AND scan_gen = ?"),
        )
        assertTrue(
            "beginScanGeneration must capture prior completed and completed_gen before overwriting checkpoint",
            dbSource.contains("SELECT completed, completed_gen FROM net_scan_checkpoints WHERE root_id = ?"),
        )
    }

    @Test
    fun r05_multiLaneCancellerCancelsAllConcurrentLanesIndependently() = runBlocking {
        val canceller = HopMultiLaneCanceller()
        val laneCount = 3
        val entered = java.util.concurrent.CountDownLatch(laneCount)
        val unblocked = java.util.concurrent.CountDownLatch(laneCount)
        val canceledFlags = Array(laneCount) { java.util.concurrent.atomic.AtomicBoolean(false) }

        val workers = (0 until laneCount).map { lane ->
            launch(kotlinx.coroutines.Dispatchers.IO) {
                val gate = java.util.concurrent.CountDownLatch(1)
                val release = canceller.register {
                    canceledFlags[lane].set(true)
                    gate.countDown()
                }
                try {
                    entered.countDown()
                    gate.await(4, java.util.concurrent.TimeUnit.SECONDS)
                    if (canceledFlags[lane].get()) unblocked.countDown()
                } finally {
                    release()
                }
            }
        }
        assertTrue("All 3 SMB lanes must enter blocking state", entered.await(3, java.util.concurrent.TimeUnit.SECONDS))
        canceller.cancelAll()
        assertTrue("All 3 lanes must cancel immediately (<300ms)", unblocked.await(300, java.util.concurrent.TimeUnit.MILLISECONDS))
        workers.forEach { it.join() }
        for (lane in 0 until laneCount) {
            assertTrue("Lane $lane must observe independent cancellation", canceledFlags[lane].get())
        }
        // Late registration after cancelAll fires immediately.
        var lateFired = false
        canceller.register { lateFired = true }()
        assertTrue("Post-cancel registration must fire immediately", lateFired)
    }

    @Test
    fun r06_folderBudgetTruncationReturnsPartialAndPreservesLastCompleteMetadata() {
        // Synthetic 3-folder scan with maxFolders=2 triggers truncation -> MUST return Partial, never Success.
        val partial = HopScanBudgetPolicy.evaluateCompletion(
            truncated = true,
            trackCount = 42,
            albumCount = 4,
            foldersVisited = 2,
            maxFolders = 2,
        )
        assertTrue("Truncated scan must return Partial, got $partial", partial is HopNetworkScanResult.Partial)
        val p = partial as HopNetworkScanResult.Partial
        assertEquals(42, p.trackCount)
        assertEquals(2, p.foldersVisited)
        assertEquals(2, p.maxFolders)
        assertTrue("Reason must advise narrower subfolders", p.reason.contains("narrower subfolders", ignoreCase = true))

        // Non-truncated scan returns ordinary Success.
        val ok = HopScanBudgetPolicy.evaluateCompletion(false, 42, 4, 2, 10)
        assertTrue(ok is HopNetworkScanResult.Success)

        // Root metadata preserves lastScanEpochMs of the previous complete scan alongside truncated state.
        val root = HopNetworkFolderRoot(
            id = "r1",
            profileId = "p1",
            displayName = "Huge Music",
            share = "Music",
            lastScanEpochMs = 1_700_000_000_000L,
            trackCount = 42,
            albumCount = 4,
            lastScanTruncated = true,
            lastScanTruncatedReason = p.reason,
        )
        val fields = root.toNonSecretFieldMap()
        assertEquals(1_700_000_000_000L, fields["lastScanEpochMs"])
        assertEquals(true, fields["lastScanTruncated"])
        assertEquals(p.reason, fields["lastScanTruncatedReason"])
    }

    @Test
    fun r07_accessibleDeckControlsExposeIndividualActionsStatesAndInterlocks() {
        // 1. CD Player accessible controls: 7 distinct controls in logical order with live HOLD / Lid / Pause interlocks.
        val cd = HopCdMachine()
        cd.bindSeatedAlbum("alb-cd")
        val cdReady = HopDeckAccessibilitySpecs.cdControls(cd, livePlaying = false)
        assertEquals(
            listOf(
                HopDeckAccessibilitySpecs.CD_PLAY,
                HopDeckAccessibilitySpecs.CD_PAUSE,
                HopDeckAccessibilitySpecs.CD_STOP,
                HopDeckAccessibilitySpecs.CD_PREV,
                HopDeckAccessibilitySpecs.CD_NEXT,
                HopDeckAccessibilitySpecs.CD_EJECT,
                HopDeckAccessibilitySpecs.CD_HOLD,
            ),
            cdReady.map { it.id },
        )
        assertTrue("CD Play enabled when closed & seated", cdReady.first { it.id == HopDeckAccessibilitySpecs.CD_PLAY }.enabled)
        assertFalse("CD Pause disabled when stopped at 00:00", cdReady.first { it.id == HopDeckAccessibilitySpecs.CD_PAUSE }.enabled)
        assertEquals("Hold Off", cdReady.first { it.id == HopDeckAccessibilitySpecs.CD_HOLD }.stateText)

        // Playing enables Pause; engaging HOLD locks all transport & lid buttons while keeping Hold Switch enabled!
        val cdPlaying = HopDeckAccessibilitySpecs.cdControls(cd, livePlaying = true)
        assertTrue("CD Pause enabled while playing", cdPlaying.first { it.id == HopDeckAccessibilitySpecs.CD_PAUSE }.enabled)
        assertEquals("Playing", cdPlaying.first { it.id == HopDeckAccessibilitySpecs.CD_PLAY }.stateText)

        cd.toggleHold()
        val cdHeld = HopDeckAccessibilitySpecs.cdControls(cd, livePlaying = true)
        assertFalse("HOLD locks Play", cdHeld.first { it.id == HopDeckAccessibilitySpecs.CD_PLAY }.enabled)
        assertFalse("HOLD locks Eject", cdHeld.first { it.id == HopDeckAccessibilitySpecs.CD_EJECT }.enabled)
        assertTrue("Hold Switch remains enabled so user can unlock", cdHeld.first { it.id == HopDeckAccessibilitySpecs.CD_HOLD }.enabled)
        assertEquals("Hold On", cdHeld.first { it.id == HopDeckAccessibilitySpecs.CD_HOLD }.stateText)
        cd.toggleHold()

        // Opening lid interlocks Play/Prev/Next and flips Eject label to "Close CD Lid".
        cd.requestEjectOrToggleLid(audioCurrentlyPlaying = false)
        repeat(20) { cd.step(0.05f, enginePlaying = false, enginePaused = false, trackProgress = 0f) }
        val cdOpen = HopDeckAccessibilitySpecs.cdControls(cd, livePlaying = false)
        assertFalse("Open lid interlocks CD Play", cdOpen.first { it.id == HopDeckAccessibilitySpecs.CD_PLAY }.enabled)
        assertEquals("Close CD Lid", cdOpen.first { it.id == HopDeckAccessibilitySpecs.CD_EJECT }.label)
        assertEquals("Lid Open", cdOpen.first { it.id == HopDeckAccessibilitySpecs.CD_EJECT }.stateText)

        // 2. Cassette Deck accessible controls: 8 distinct controls with door/flip/counter semantics.
        val tape = HopTapeMachine()
        tape.bindSeatedAlbum("alb-tape", sideB = false)
        val tapeClosed = HopDeckAccessibilitySpecs.tapeControls(tape, livePlaying = false)
        assertEquals(8, tapeClosed.size)
        assertTrue("Tape Play enabled when closed & seated", tapeClosed.first { it.id == HopDeckAccessibilitySpecs.TAPE_PLAY }.enabled)
        assertFalse("Flip disabled while door is closed", tapeClosed.first { it.id == HopDeckAccessibilitySpecs.TAPE_FLIP }.enabled)
        assertEquals("Counter 000", tapeClosed.first { it.id == HopDeckAccessibilitySpecs.TAPE_COUNTER_RESET }.stateText)

        // Opening tape door disables transports and enables Flip Cassette Side!
        tape.requestEjectOrToggleDoor(audioCurrentlyPlaying = false)
        repeat(20) { tape.step(0.05f, enginePlaying = false, engineSideProgress = 0f, sideTotalSeconds = 180.0) }
        val tapeOpen = HopDeckAccessibilitySpecs.tapeControls(tape, livePlaying = false)
        assertFalse("Open door interlocks Tape Play", tapeOpen.first { it.id == HopDeckAccessibilitySpecs.TAPE_PLAY }.enabled)
        assertTrue("Open door enables Flip Cassette Side", tapeOpen.first { it.id == HopDeckAccessibilitySpecs.TAPE_FLIP }.enabled)
        assertEquals("Close Cassette Door", tapeOpen.first { it.id == HopDeckAccessibilitySpecs.TAPE_EJECT }.label)
    }

    @Test
    fun r08_sharedCredentialOwnershipGuardBlocksUnreadableInUseAndConcurrentSaves() = runBlocking {
        val mutex = kotlinx.coroutines.sync.Mutex()
        val profInUse = HopNetworkProfile(id = "p1", smbShareId = "share-nas-1", displayName = "Studio NAS", host = "nas.local")
        val profOther = HopNetworkProfile(id = "p2", smbShareId = "share-other", displayName = "PC Music", host = "pc.local")

        // 1. Unreadable profile store MUST block removal (never treated as empty!).
        var forgotCalled = false
        val unreadable = HopShareOwnershipGuard.guardRemoval(
            smbShareId = "share-nas-1",
            writeMutex = mutex,
            readProfilesStrict = { HopStoreRead.Unreadable },
            onAllowed = { forgotCalled = true; "FORGOTTEN" },
        )
        assertTrue("Unreadable store must block removal", unreadable is HopShareOwnershipGateResult.BlockedUnreadable)
        assertFalse("onAllowed must NEVER execute when profile store is unreadable", forgotCalled)

        // 2. Missing store (fresh install, no Hop profiles file) allows removal.
        val missing = HopShareOwnershipGuard.guardRemoval(
            smbShareId = "share-nas-1",
            writeMutex = mutex,
            readProfilesStrict = { HopStoreRead.Missing },
            onAllowed = { forgotCalled = true; "FORGOTTEN" },
        )
        assertEquals(HopShareOwnershipGateResult.Allowed("FORGOTTEN"), missing)
        assertTrue(forgotCalled)

        // 3. In-use share is blocked and names the owning Hop profile.
        forgotCalled = false
        val inUse = HopShareOwnershipGuard.guardRemoval(
            smbShareId = "share-nas-1",
            writeMutex = mutex,
            readProfilesStrict = { HopStoreRead.Ready(listOf(profInUse, profOther)) },
            onAllowed = { forgotCalled = true; "FORGOTTEN" },
        )
        assertTrue(inUse is HopShareOwnershipGateResult.BlockedInUse)
        assertEquals(listOf("Studio NAS"), (inUse as HopShareOwnershipGateResult.BlockedInUse).profileNames)
        assertFalse(forgotCalled)

        // 4. Genuinely unused share (other profiles exist, none referencing share-unused) is allowed.
        val unused = HopShareOwnershipGuard.guardRemoval(
            smbShareId = "share-unused",
            writeMutex = mutex,
            readProfilesStrict = { HopStoreRead.Ready(listOf(profInUse, profOther)) },
            onAllowed = { forgotCalled = true; "FORGOTTEN" },
        )
        assertEquals(HopShareOwnershipGateResult.Allowed("FORGOTTEN"), unused)
        assertTrue(forgotCalled)

        // 5. Concurrent profile add serialized on writeMutex blocks a simultaneous Forget!
        val mutableStore = ArrayList<HopNetworkProfile>()
        val writerEntered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val writerJob = launch(kotlinx.coroutines.Dispatchers.Default) {
            mutex.lock()
            try {
                writerEntered.complete(Unit)
                kotlinx.coroutines.delay(30L)
                mutableStore.add(profInUse)
            } finally {
                mutex.unlock()
            }
        }
        writerEntered.await()
        forgotCalled = false
        val racedForget = HopShareOwnershipGuard.guardRemoval(
            smbShareId = "share-nas-1",
            writeMutex = mutex,
            readProfilesStrict = { HopStoreRead.Ready(mutableStore.toList()) },
            onAllowed = { forgotCalled = true; "FORGOTTEN" },
        )
        writerJob.join()
        assertTrue("Serialized Forget must observe newly added profile and block", racedForget is HopShareOwnershipGateResult.BlockedInUse)
        assertFalse(forgotCalled)
    }

    @Test
    fun r09_localHubSaveResponseBranchesOnRootAndManualIncludesHopGuidance() {
        // 1. Server-only save (rootId == null) MUST NOT promise a scan; directs user to + Add Folder.
        val serverOnly = com.goldenageretro.launcher.transfer.TransferHopLibraries.buildSaveProfileSummary(
            profileId = "prof-1",
            rootId = null,
            scanStarted = false,
        )
        assertTrue(serverOnly.ok)
        assertNull(serverOnly.rootId)
        assertFalse(serverOnly.scanStarted)
        assertFalse(
            "Server-only save must not promise an active scan: ${serverOnly.message}",
            serverOnly.message.contains("Scanning network music folder", ignoreCase = true),
        )
        assertTrue(
            "Server-only save must direct user to add a folder: ${serverOnly.message}",
            serverOnly.message.contains("Add Folder", ignoreCase = true),
        )

        // 2. Save with initial root started scanning confirms scanning cleanly.
        val withRoot = com.goldenageretro.launcher.transfer.TransferHopLibraries.buildSaveProfileSummary(
            profileId = "prof-1",
            rootId = "root-1",
            scanStarted = true,
        )
        assertEquals("root-1", withRoot.rootId)
        assertTrue(withRoot.scanStarted)
        assertTrue(withRoot.message.contains("Scanning", ignoreCase = true))

        // 3. Player-facing Manual includes The Hop topic with key guidance strings.
        assertTrue(
            "ManualFeatureTopics must include manual.the_hop",
            com.goldenageretro.launcher.ManualFeatureTopics.ALL.any { it.id == "manual.the_hop" },
        )
        val hopXml = com.goldenageretro.launcher.SourceRule.structural(
            "src/main/res/values/resources-hop.xml",
            rule = "R09: bundled offline manual must document The Hop setup, folder limits, and offline copies",
        )
        assertTrue(hopXml.contains("name=\"hop_manual_body\""))
        assertTrue(hopXml.contains("Add Folder"))
        assertTrue(hopXml.contains("50,000-folder"))
        assertTrue(hopXml.contains("Offline copies"))
    }
}
