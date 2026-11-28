/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Actual platform decoder/Canvas boundary only; baseline775's isolated operator, never an editor or lifecycle claim. */
@RunWith(AndroidJUnit4::class)
class AnimatedBackground775Test {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val folder = File(context.cacheDir, "animation775-" + UUID.randomUUID())

    @Before fun ownPicturesOnly() {
        assumeTrue("explicit operator775", InstrumentationRegistry.getArguments().getString("appearance775-mode") == "operator")
        check(folder.parentFile == context.cacheDir && folder.name.startsWith("animation775-"))
        check(folder.mkdirs())
        AppearancePictures.testRoot = File(folder, "pictures")
    }

    @After fun releaseOwnPictures() {
        AppearancePictures.testRoot = null
        if (folder.exists()) check(folder.deleteRecursively())
    }

    private fun sample775(name: String) = Base64.decode(encoded.getValue(name), Base64.DEFAULT)
    private fun fingerprint775(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    private fun store775(name: String): String {
        val data = sample775(name)
        val result = AppearancePictures.store(context, data)
        assertNull("generated image accepted775", result.second)
        assertEquals(fingerprint775(data), result.first)
        assertArrayEquals(data, AppearancePictures.original(context, result.first!!))
        return result.first!!
    }

    private fun animation775(hash: String, side: Int = 512): AnimatedImageDrawable =
        checkNotNull(AppearancePictures.animated(context, hash, side)) { "native animated decode must exist775" }

    private fun raster775(drawable: AnimatedImageDrawable): Bitmap {
        val bitmap = Bitmap.createBitmap(drawable.intrinsicWidth, drawable.intrinsicHeight, Bitmap.Config.ARGB_8888)
        instrumentation.runOnMainSync {
            drawable.setBounds(0, 0, bitmap.width, bitmap.height)
            drawable.draw(Canvas(bitmap))
        }
        return bitmap
    }

    private fun first775(name: String) {
        val h = store775(name)
        val drawable = animation775(h)
        assertFalse("decode never starts motion775", drawable.isRunning)
        val bitmap = raster775(drawable)
        assertEquals(512, bitmap.width)
        assertEquals(256, bitmap.height)
        assertEquals(Color.RED, bitmap.getPixel(256, 128))
        assertEquals(0, Color.alpha(bitmap.getPixel(0, 0)))
        bitmap.recycle()
        val still = checkNotNull(AppearancePictures.derived(context, h, 512))
        assertEquals(Color.RED, still.getPixel(256, 128))
        assertEquals(0, Color.alpha(still.getPixel(0, 0)))
        assertArrayEquals(sample775(name), AppearancePictures.original(context, h))
    }

    private fun scaled775(name: String) {
        val h = store775(name)
        for (side in listOf(256, 0, Int.MIN_VALUE)) {
            val drawable = animation775(h, side)
            assertEquals("display bound width775", 256, drawable.intrinsicWidth)
            assertEquals("aspect retained775", 128, drawable.intrinsicHeight)
            assertFalse(drawable.isRunning)
        }
        val still = checkNotNull(AppearancePictures.derived(context, h, 256))
        assertEquals(256, still.width)
        assertEquals(128, still.height)
        assertArrayEquals(sample775(name), AppearancePictures.original(context, h))
    }

    private fun advance775(name: String) {
        val h = store775(name)
        val drawable = animation775(h)
        val handler = Handler(Looper.getMainLooper())
        val callback = object : Drawable.Callback {
            override fun invalidateDrawable(who: Drawable) = Unit
            override fun scheduleDrawable(who: Drawable, what: Runnable, at: Long) { handler.postAtTime(what, at) }
            override fun unscheduleDrawable(who: Drawable, what: Runnable) { handler.removeCallbacks(what) }
        }
        val before = raster775(drawable)
        assertEquals(Color.RED, before.getPixel(256, 128))
        before.recycle()
        try {
            instrumentation.runOnMainSync { drawable.callback = callback; drawable.start() }
            assertTrue("explicit start775", drawable.isRunning)
            val deadline775 = SystemClock.elapsedRealtime() + 3_000
            var sawGreen = false
            while (SystemClock.elapsedRealtime() < deadline775 && !sawGreen) {
                val frame = raster775(drawable)
                sawGreen = frame.getPixel(256, 128) == Color.GREEN
                frame.recycle()
                if (!sawGreen) Thread.sleep(35)
            }
            assertTrue("native second frame reached775", sawGreen)
        } finally {
            instrumentation.runOnMainSync { drawable.stop(); drawable.callback = null; handler.removeCallbacksAndMessages(null) }
        }
        assertFalse("explicit stop775", drawable.isRunning)
        assertArrayEquals(sample775(name), AppearancePictures.original(context, h))
    }

    @Test fun gifHasNativeAnimationTransparentFirstFrameAndExactOriginal() = first775("gif")
    @Test fun webpHasNativeAnimationTransparentFirstFrameAndExactOriginal() = first775("webp")
    @Test fun gifUsesDisplayBoundWithAspectAndStaticFallback() = scaled775("gif")
    @Test fun webpUsesDisplayBoundWithAspectAndStaticFallback() = scaled775("webp")
    @Test fun aSmallAnimationIsNeverUpscaled() {
        val h = store775("small")
        val drawable = animation775(h, Int.MAX_VALUE)
        assertEquals(32, drawable.intrinsicWidth)
        assertEquals(16, drawable.intrinsicHeight)
        assertFalse(drawable.isRunning)
    }
    @Test fun aStillWebpHasStaticFallbackAndNoAnimationClaim() {
        val h = store775("still")
        assertNull(AppearancePictures.animated(context, h, 512))
        val still = checkNotNull(AppearancePictures.derived(context, h, 512))
        assertEquals(Color.RED, still.getPixel(256, 128))
        assertEquals(0, Color.alpha(still.getPixel(0, 0)))
    }
    @Test fun damagedOwnedAnimationRefusesAndPreservesItsValidNeighbor() {
        val broken = store775("gif")
        val neighbor = store775("webp")
        val original = File(File(AppearancePictures.testRoot, "originals"), broken)
        original.writeBytes(sample775("gif").copyOf(1))
        assertNull(AppearancePictures.animated(context, broken, 512))
        assertNull(AppearancePictures.derived(context, broken, 512))
        assertEquals(1L, original.length())
        assertArrayEquals(sample775("webp"), AppearancePictures.original(context, neighbor))
        animation775(neighbor)
    }
    @Test fun aMissingAnimationRefusesWithoutDeletingItsValidNeighbor() {
        val neighbor = store775("webp")
        val absent775 = "0".repeat(64)
        assertNull(AppearancePictures.animated(context, absent775, 512))
        assertNull(AppearancePictures.derived(context, absent775, 512))
        assertArrayEquals(sample775("webp"), AppearancePictures.original(context, neighbor))
        animation775(neighbor)
    }
    @Test fun gifAdvancesNativeFramesOnlyAfterExplicitStartAndStops() = advance775("gif")
    @Test fun webpAdvancesNativeFramesOnlyAfterExplicitStartAndStops() = advance775("webp")

    private val encoded = mapOf(
        "gif" to """
            R0lGODlhAAIAAYcAAAAAAP8AAAD/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQJEgAAACwAAAAAAAIAAQAI/wABCBxIsKDBgwgTKlzIsKHDhxAj
            SpxIsaLFixgzatzIsaPHjyBDihxJsqTJkyhTqlzJsqXLlzBjypxJs6bNmzhz6tzJs6fPn0CDCh1KtKjRo0iTKl3KtKnTp1CjSp1KtarVq1izat3K
            tavXr2DDih1LtqzZs2jTql3Ltq3bt3Djyp1Lt67du3jz6t3Lt6/fv4ADCx5MuLDhw4gTK17MuLHjx5AjS55MubLly5gza97MubPnz6BDix5NurTp
            06hTq17NurXr17Bjy55Nu7bt27hz697Nu7fv38CDCx9OvLjx48iTK1/OvLnz59CjS59Ovbr169iza9/Ovbv37+DDi/8fT768+fPo06tfz769+/fw
            48ufT7++/fv48+vfz7+///8ABiDggAQWaOCBCCao4IIMNujggxBGKOGEFFZo4YABXqjhhhx26OGHIIbIYIYilmjiiSimqGKCJK7o4oswxigjgS3O
            aOONOOYYYY069ujjjzPyCOSQRBbpoZBGJqnkkgsiyeSTUCbpZJRUVpnjlFZmqeWKWG7p5ZcfdgnmmGROKGaZaKbJ4n9qtulmg2e+KeeYcc5pp5Z1
            3qlnlHnu6aeSff4p6JCBDmqojoUeqmiQbC7qKKCNPiopoZFOaimilV6qKaP+beopp/19KuqLiY5qKoSlnqpqk5mu6qqGqb7/KquAsc76aq22ropr
            rqfuyuuovv76abDCbkpssZcei+ykyi77aLPOLgpttIdOS+2g1l77Z7ba7sltt3d+C+6c4o77Zrnmtoluummuy26Z7r5LZ6vyqhpvvV7eiy+e9O4r
            qr7+VglwwHz2S7CmAx/MZMIKQ9ppw/8aDPGzEk8sbcUWV4txxthuzPG2Hn/sbcgih0tyyeSejPK5Kq+sbssutwtzzPDOTPO8D9/ccc46g8xzzyP/
            DLTJQg+dctFGs4x00i8vzbTMTj9dc9RS4xxq1XIyjHWJWm8dYtdeh2lz2FKOTXaRYJ+9YdpqX8h22xW+DbeZZs/do9x2o1p33jji5c03nHv/DSp/
            gvNLdeFoB444qYovzmXjjqfod+QFTk45hpBfznXmmn/NeediHw76jZZrXvrlp1OeeuSrO9764q8jHnvhswte+9+385173rvb3fvcv8MdfNsAFm/8
            8cgnr/zyzDfv/PPQRy/99NRXb/312Gev/fbcd+/99+CHL/745Jdv/vnop6/++uy37/778Mcv//z012///fjnr//+/Pfv//8ADKAAB0jAAhrwgAhM
            oAIXyMAGOvCBEIygBCdIwQpa8IIYzKAGN8jBDnrwgyAMoQhHSMISmvCEKEyhClfIwhYOJyAAIfkECRIAAAAsgABAAAABgACHAAAA/wAAAP8AAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            CP8ABQgcSLCgwYMIEypcyLChw4cQI0qcSLGixYsYM2rcyLGjx48gQ4ocSbKkyZMoU6pcybKly5cwY8qcSbOmzZs4c+rcybOnz59AgwodSrSo0aNI
            kypdyrSp06dQo0qdSrWq1atYs2rdyrWr169gw4odS7as2bNo06pdy7at27dw48qdS7eu3bt48+rdy7ev37+AAwseTLiw4cOIEytezLix48eQI0ue
            TLmy5cuYM2vezLmz58+gQ4seTbq06dOoU6tezbq169ewY8ueTbu27du4c+vezbu379/AgwsfTry48ePIkytfzry58+fQo0ufTr269evYs2vfzr27
            9+/gw4skH0++vPnz6NOrX8++vfv38OPLn0+/vv37+PPr38+/v///gAUEADs=
        """.trimIndent(),
        "webp" to """
            UklGRqgAAABXRUJQVlA4WAoAAAASAAAA/wEA/wAAQU5JTQYAAAAAAAAAAABBTk1GOgAAAAAAAAAAAP8BAP8AALQAAAJWUDhMIgAAAC//wT8QDxDz
            H/MfDDJpm/k3vXNMQSL6PwHh/713/gM+7wdBTk1GOgAAAAAAAAAAAP8BAP8AALQAAAJWUDhMIgAAAC//wT8QDzD/EfMfDDJpm/k3vXNMQSL6PwHh
            /713/gM+7wc=
        """.trimIndent(),
        "small" to """
            R0lGODlhIAAQAIcAAAAAAP8AAAD/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQJEgAAACwAAAAAIAAQAAAIOwABCBxIsKDBgwgTKlzIsKHDhxAD
            SJxIsWKAiBYzSsSo0SLHjhQ/gtz4cGRFkSNRgoTIsqXLlzBjDgwIACH5BAkSAAAALAgABAAQAAgAhwAAAP8AAAD/AAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAgVAAUIHEiwoMGDCBMq
            XMiwocOHCAMCADs=
        """.trimIndent(),
        "still" to """
            UklGRi4AAABXRUJQVlA4TCIAAAAv/8E/EA8Q8x/zHwwyaZv5N71zTEEi+j8B4f+9d/4DPu8H
        """.trimIndent()
    )
}
