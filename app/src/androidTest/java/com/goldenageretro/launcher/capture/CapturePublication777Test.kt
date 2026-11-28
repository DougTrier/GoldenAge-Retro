/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Actual resolver dispatch at final publication only; no projection, codec, real MediaStore or session simulation. */
@RunWith(AndroidJUnit4::class)
class CapturePublication777Test {
    @Before fun admitPublication777() {
        assumeTrue("explicit publication operator777", InstrumentationRegistry.getArguments().getString("capture777-mode") == "operator")
        assertEquals("com.goldenageretro.launcher.proof", InstrumentationRegistry.getInstrumentation().targetContext.packageName)
    }

    private class Publication777(var count777: Int = 1, val throws777: Boolean = false) {
        val target777 = Uri.parse("content://capture777.invalid/owned/7")
        var calls777 = 0
        private val provider777 = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri): String = error("unexpected type777")
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor = error("unexpected query777")
            override fun insert(uri: Uri, values: ContentValues?): Uri = error("unexpected insert777")
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("unexpected delete777")
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
                assertEquals(target777, uri)
                assertNull(selection); assertNull(selectionArgs)
                assertEquals(1, values?.size())
                assertEquals(0, values?.getAsInteger(MediaStore.Video.Media.IS_PENDING))
                calls777++
                if (throws777) throw IllegalStateException("publication refused777")
                return count777
            }
        }.apply {
            attachInfo(InstrumentationRegistry.getInstrumentation().targetContext,
                ProviderInfo().apply { authority = "capture777.invalid" })
        }
        val resolver777: ContentResolver = ContentResolver.wrap(provider777)
        fun result777(reason777: CaptureEnd = CaptureEnd.Saved) = publishCaptureClip(resolver777, target777, reason777)
        fun refused777() {
            val result777 = result777()
            assertEquals("unacknowledged publication cannot report saved777", CaptureEnd.StorageFailed, result777.end)
            assertNull(result777.clip)
            assertEquals(1, calls777)
        }
    }

    @Test fun zeroAcknowledgmentNeverReportsSaved() = Publication777(0).refused777()
    @Test fun multipleAcknowledgmentNeverReportsSaved() = Publication777(2).refused777()
    @Test fun negativeAcknowledgmentNeverReportsSaved() = Publication777(-1).refused777()
    @Test fun providerExceptionNeverReportsSaved() = Publication777(throws777 = true).refused777()
    @Test fun exactOneAcknowledgmentReturnsOnlyTheOwnedClip() {
        val fixture777 = Publication777()
        assertEquals(CaptureState.Ended(CaptureEnd.Saved, fixture777.target777), fixture777.result777())
        assertEquals(1, fixture777.calls777)
    }
    @Test fun exactOneAcknowledgmentPreservesEveryOriginalEndReason() {
        for (reason777 in CaptureEnd.entries) {
            val fixture777 = Publication777()
            assertEquals(CaptureState.Ended(reason777, fixture777.target777), fixture777.result777(reason777))
            assertEquals(1, fixture777.calls777)
        }
    }
    @Test fun explicitLaterAttemptCanSucceedAfterZeroAcknowledgment() {
        val fixture777 = Publication777(0)
        fixture777.refused777()
        fixture777.count777 = 1
        assertEquals(CaptureState.Ended(CaptureEnd.Saved, fixture777.target777), fixture777.result777())
        assertEquals(2, fixture777.calls777)
    }
}
