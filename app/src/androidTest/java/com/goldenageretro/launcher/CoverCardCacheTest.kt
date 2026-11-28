/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.art.CoverCardCache
import com.goldenageretro.launcher.art.CoverMediaRead
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.GameMedia
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.persistence.CoverStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): T29, T30 (INV-29, INV-30).
/** Exercises the exact production cache/fallback boundary with controlled image reads, not a parallel model. */
@RunWith(AndroidJUnit4::class)
class CoverCardCacheTest {
    private val flat = Uri.parse("content://fixture/flat")
    private val box = Uri.parse("content://fixture/box3d")
    private val physical = Uri.parse("content://fixture/physical")
    private fun media(kinds: Map<MediaKind, Uri>) = GameMedia(null, null, null, null, flat, kinds)
    private fun read() = CoverMediaRead(media(mapOf(MediaKind.BOX to flat, MediaKind.BOX3D to box,
        MediaKind.PHYSICAL to physical)), true)

    @Test fun threeStylesAndDifferentSizesNeverReturnAnotherRequestsImage() = runBlocking {
        val decoded = mutableListOf<Pair<Uri, Int>>()
        val images = mapOf(flat to ImageBitmap(1, 1), box to ImageBitmap(2, 1), physical to ImageBitmap(3, 1))
        val cache = CoverCardCache({ read() }) { uri, width -> decoded += uri to width; images[uri] }
        assertSame(images[flat], cache.card("game", 96, CoverStyle.Flat).picture)
        assertSame(images[box], cache.card("game", 96, CoverStyle.Box3d).picture)
        assertSame(images[physical], cache.card("game", 96, CoverStyle.Physical).picture)
        cache.card("game", 144, CoverStyle.Box3d)
        cache.card("game", 96, CoverStyle.Box3d)
        assertEquals(listOf(flat to 96, box to 96, physical to 96, box to 144), decoded)
    }

    @Test fun unreadableRequestedArtFallsBackAndCanRecoverWithoutChangingPreference() = runBlocking {
        var boxReadable = false
        val flatImage = ImageBitmap(1, 1)
        val boxImage = ImageBitmap(2, 1)
        val cache = CoverCardCache({ read() }) { uri, _ ->
            when (uri) { box -> if (boxReadable) boxImage else null; flat -> flatImage; else -> null }
        }
        val fallback = cache.card("game", 96, CoverStyle.Box3d)
        assertSame(flatImage, fallback.picture)
        assertEquals(MediaKind.BOX, fallback.coverKind)
        boxReadable = true
        val recovered = cache.card("game", 96, CoverStyle.Box3d)
        assertSame(boxImage, recovered.picture)
        assertEquals(MediaKind.BOX3D, recovered.coverKind)
    }

    @Test fun absentOptionalRoleUsesTheGamesOwnFlatCover() = runBlocking {
        val image = ImageBitmap(1, 1)
        val cache = CoverCardCache({ CoverMediaRead(media(mapOf(MediaKind.BOX to flat)), true) }) { uri, _ ->
            assertEquals(flat, uri); image
        }
        assertSame(image, cache.card("game", 100, CoverStyle.Physical).picture)
        assertEquals(MediaKind.BOX, cache.card("game", 100, CoverStyle.Physical).coverKind)
    }

    @Test fun localArtWinsWithinEachRoleWithoutBlockingAScrapedMissingRole() = runBlocking {
        val user = media(mapOf(MediaKind.BOX to flat, MediaKind.BOX3D to box))
        val remoteFlat = Uri.parse("content://fixture/remote-flat")
        val remoteBox = Uri.parse("content://fixture/remote-box")
        val remote = media(mapOf(MediaKind.BOX to remoteFlat, MediaKind.BOX3D to remoteBox,
            MediaKind.PHYSICAL to physical))
        val cache = CoverCardCache({ CoverMediaRead(GameArt.merged(user, remote), true) }) { _, _ -> ImageBitmap(1, 1) }
        assertEquals(flat, cache.card("game", 96, CoverStyle.Flat).media?.kinds?.get(MediaKind.BOX))
        assertEquals(box, cache.card("game", 96, CoverStyle.Box3d).media?.kinds?.get(MediaKind.BOX3D))
        assertEquals(MediaKind.PHYSICAL, cache.card("game", 96, CoverStyle.Physical).coverKind)
    }

    @Test fun changedGameRetiresAnInFlightDecodeAndEveryCachedStyle() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var first = true
        var reads = 0
        val cache = CoverCardCache({ reads++; read() }) { _, _ ->
            if (first) { first = false; entered.complete(Unit); finish.await() }
            ImageBitmap(1, 1)
        }
        val old = async { cache.card("game", 96, CoverStyle.Box3d) }
        entered.await()
        cache.changed("game")
        finish.complete(Unit)
        var retired = false
        try { old.await() } catch (_: CancellationException) { retired = true }
        assertTrue(retired)
        cache.card("game", 96, CoverStyle.Box3d)
        cache.card("game", 96, CoverStyle.Flat)
        cache.changed("game")
        cache.card("game", 96, CoverStyle.Box3d)
        cache.card("game", 96, CoverStyle.Flat)
        assertEquals(5, reads)
    }

    @Test fun cancellationCannotCacheAnEmptyOrOldCard() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var delayDecode = true
        var reads = 0
        val cache = CoverCardCache({ reads++; read() }) { _, _ ->
            if (delayDecode) { entered.complete(Unit); finish.await() }
            ImageBitmap(1, 1)
        }
        val old = async { cache.card("game", 96, CoverStyle.Flat) }
        entered.await(); old.cancelAndJoin()
        delayDecode = false
        assertTrue(cache.card("game", 96, CoverStyle.Flat).picture != null)
        assertEquals(2, reads)
    }

    @Test fun allStylesAndSizesShareTheSameSixCardAllowance() = runBlocking {
        var reads = 0
        val widths = mutableListOf<Int>()
        val cache = CoverCardCache({ reads++; read() }) { _, width -> widths += width; ImageBitmap(1, 1) }
        cache.card("first", 0, CoverStyle.Flat)
        repeat(6) { cache.card("other-$it", Int.MAX_VALUE, CoverStyle.Physical) }
        cache.card("first", 0, CoverStyle.Flat)
        assertEquals(8, reads)
        assertEquals(1, widths.first())
        assertTrue(widths.all { it in 1..1600 })
    }

    @Test fun inaccessibleSourcesDoNotEstablishNegativeCacheEvidence() = runBlocking {
        var reads = 0
        val cache = CoverCardCache({ reads++; CoverMediaRead(null, false) }) { _, _ -> ImageBitmap(1, 1) }
        assertFalse(cache.card("game", 96, CoverStyle.Flat).picture != null)
        cache.card("game", 96, CoverStyle.Flat)
        assertEquals(2, reads)
    }
}
