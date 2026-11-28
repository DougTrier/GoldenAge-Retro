/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import android.content.Context
import android.os.Parcel
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Test
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.persistence.ScreenScraperGenreMap
import com.goldenageretro.security.http.BodyRole

class ScreenScraperBoundaryTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun ordinaryEntryPointsRouteToPrivateServiceWithoutDeveloperCredentials() {
        assumeFalse(ScreenScraperCredentials.available)
        ScreenScraperClient.configure(context)
        assertFalse(ScreenScraperRequests.isHandler)
        val binding = ScreenScraperRequests::class.java.getDeclaredMethod("bind").apply { isAccessible = true }
        binding.invoke(ScreenScraperRequests)
        assertEquals(ScraperResult.NotInThisBuild, ScreenScraperClient.account("fixture-player", "fixture-password"))
        assertEquals(ScraperResult.NotInThisBuild, ScreenScraperClient.infrastructure())
        assertEquals(ScraperResult.NotInThisBuild, ScreenScraperClient.game(null, 61, "fixture.iso", 123, null))
        assertNull(ScreenScraperClient.download("https://api.screenscraper.fr/never-requested"))
    }
    @Test fun privateBinderRejectsMalformedRequestsBeforeNetwork() {
        val ready = java.util.concurrent.CountDownLatch(1)
        var remote: android.os.IBinder? = null
        val connection = object : android.content.ServiceConnection {
            override fun onServiceConnected(name: android.content.ComponentName?,
                service: android.os.IBinder?) { remote = service; ready.countDown() }
            override fun onServiceDisconnected(name: android.content.ComponentName?) { remote = null }
        }
        assertTrue(context.bindService(android.content.Intent(context, ScreenScraperRequestService::class.java),
            connection, Context.BIND_AUTO_CREATE))
        try {
            assertTrue("private service connected", ready.await(15, java.util.concurrent.TimeUnit.SECONDS))
            val input = Parcel.obtain(); val output = Parcel.obtain()
            try {
                input.writeInterfaceToken(ScreenScraperParcel.DESCRIPTOR)
                assertTrue(checkNotNull(remote).transact(ScreenScraperParcel.INFRASTRUCTURE, input, output, 0))
                output.readException()
                assertEquals(ScraperResult.NotInThisBuild, ScreenScraperParcel.result(output) { output.readInt() })
            } finally { input.recycle(); output.recycle() }
            val bad = Parcel.obtain(); val refused = Parcel.obtain()
            try {
                bad.writeInterfaceToken(ScreenScraperParcel.DESCRIPTOR); bad.writeInt(1)
                assertTrue(checkNotNull(remote).transact(ScreenScraperParcel.INFRASTRUCTURE, bad, refused, 0))
                assertThrows(SecurityException::class.java) { refused.readException() }
            } finally { bad.recycle(); refused.recycle() }
        } finally { context.unbindService(connection) }
    }
    @Test fun typedGamePreservesGenresAndReturnsOnlyOpaqueMediaReferences() {
        val parcel = Parcel.obtain()
        try {
            val refs = ScreenScraperMediaReferences { 0L }
            val source = ScrapedGame("42", "Fixture", "Details", "2000", "Publisher",
                mapOf(MediaKind.BOX to ScrapedFile("https://api.screenscraper.fr/media?devpassword=canary", 123, "png")),
                ScreenScraperGenreMap.map(listOf(1, 999999)))
            ScreenScraperParcel.game(parcel, source, refs); parcel.setDataPosition(0)
            val result = ScreenScraperParcel.game(parcel)
            assertEquals(source.copy(media = emptyMap()), result.copy(media = emptyMap()))
            assertEquals(source.media.getValue(MediaKind.BOX).url, refs.open(result.media.getValue(MediaKind.BOX).url))
            assertFalse(result.media.getValue(MediaKind.BOX).url.contains("canary")); assertEquals(0,
                parcel.dataAvail())
        } finally { parcel.recycle() }
    }
    @Test fun descriptorTransfersMoreThanBinderCapacityAndLeavesNoTemporaryFile() {
        val folder = java.io.File(context.cacheDir, "ss-boundary-fixture").apply { mkdirs() }
        val parcel = Parcel.obtain()
        try {
            val bytes = ByteArray(2 * 1024 * 1024) { (it % 251).toByte() }
            ScreenScraperMediaTransfer.write(parcel, bytes, folder)
            assertTrue(parcel.dataSize() < 1024); assertTrue(folder.listFiles().orEmpty().isEmpty())
            parcel.setDataPosition(0); assertArrayEquals(bytes, ScreenScraperMediaTransfer.read(parcel))
        } finally { parcel.recycle(); folder.delete() }
    }
    @Test fun oversizedDescriptorAdvertisementIsRefused() {
        val parcel = Parcel.obtain()
        try {
            ScreenScraperMediaTransfer.write(parcel, byteArrayOf(1), context.cacheDir)
            parcel.setDataPosition(0); parcel.writeInt(BodyRole.Media.successCap + 1); parcel.setDataPosition(0)
            assertThrows(IllegalStateException::class.java) { ScreenScraperMediaTransfer.read(parcel) }
        } finally { parcel.recycle() }
    }
    @Test fun accountInvalidationRefusesAnOldClientReferenceWithoutNetwork() {
        ScreenScraperClient.configure(context)
        ScreenScraperRequests.clear()
        assertNull(ScreenScraperClient.download("stale-epoch:ssref1:invalid"))
    }
}
