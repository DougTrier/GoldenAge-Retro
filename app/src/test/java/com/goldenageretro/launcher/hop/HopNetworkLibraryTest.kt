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
        override fun deleteStaging(stagingId: String) {
            stagingStreams.remove(stagingId)
            deletedIds.add(stagingId)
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

        // 2. Duplicate file must NOT be silently overwritten!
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
        assertTrue("Duplicate must return AlreadyExists", dup is HopCopyOutcome.AlreadyExists)
        assertArrayEquals("Existing file must remain untouched", origBytes, dupTarget.files["01 - Track.flac"])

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
        assertEquals(HopCopyOutcome.Cancelled, cancelRes)
        assertTrue(cancelTarget.files.isEmpty())
        assertEquals(1, cancelTarget.deletedIds.size)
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
        val links = mapOf("prof-1|music/acdc/01.flac" to localDownloaded.uri)

        // Unified view: deduplicates 01.flac into ONE local-preferred item marked Available Offline even when NAS is offline!
        val unified = HopUnifiedLibraryMerger.mergeUnifiedItems(
            localItems = listOf(localDownloaded),
            networkItems = listOf(nasOfflineSameTrack, nasOtherTrack),
            localUriOf = { it.uri },
            networkKeyOf = { it.netKey },
            fingerprintOf = { it.fp },
            copyLinks = links,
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
            fingerprintOf = { it.fp },
            copyLinks = links,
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
            override fun deleteStaging(stagingId: String) = Unit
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
}
