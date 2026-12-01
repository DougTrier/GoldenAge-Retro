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

package com.goldenageretro.bbs.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Receipt regressions cover uploads and downloads, including a second file with the same name. */
class TransferFeedbackTest {
    @Test fun anotherAttemptNeverShowsTheEarlierSuccessWhileItIsPreparingOrRunning() {
        val notice = TransferFeedback()
        notice.begin(1)
        assertNull(notice.completed(listOf("same.zip"), active = true))
    }

    @Test fun dispatchWithoutNewSavedAcknowledgementIsNotSuccess() {
        val notice = TransferFeedback()
        notice.begin(1)
        assertNull(notice.completed(listOf("same.zip"), active = false))
        assertEquals("same.zip", notice.completed(listOf("same.zip", "same.zip"), active = false))
    }

    @Test fun aRefusalNeverPresentsAnEarlierSuccessAsThisAttemptsResult() {
        val notice = TransferFeedback()
        assertNull(notice.completed(listOf("old.zip"), active = false, refused = true))
    }

    @Test fun cancellingAPickerRestoresThePreviouslyCompletedFile() {
        val notice = TransferFeedback()
        notice.begin(1)
        notice.cancel()
        assertEquals("old.zip", notice.completed(listOf("old.zip"), active = false))
    }

    @Test fun aDownloadAlsoWaitsForANewSavedAcknowledgement() {
        val notice = TransferFeedback()
        notice.begin(0)
        assertNull(notice.completed(emptyList(), active = false))
        assertNull(notice.completed(listOf("download.zip"), active = true))
        assertEquals("download.zip", notice.completed(listOf("download.zip"), active = false))
    }

    @Test fun progressStaysBoundedWithUnknownTotalsAndLargeFiles() {
        assertEquals(0f, fileProgressFraction(12, 0), 0f)
        assertEquals(0f, fileProgressFraction(-1, 20), 0f)
        assertEquals(.5f, fileProgressFraction(4L shl 30, 8L shl 30), 0f)
        assertEquals(1f, fileProgressFraction(Long.MAX_VALUE, Long.MAX_VALUE), 0f)
        assertEquals(1f, fileProgressFraction(21, 20), 0f)
    }
    @Test fun aNewReceiptStillAppearsWhenTheBoundedHistoryLengthStaysTheSame() {
        val notice = TransferFeedback()
        notice.begin(64)
        val history = List(64) { "same.zip" }
        assertNull(notice.completed(history, active = false, revision = 64))
        assertEquals("same.zip", notice.completed(history, active = false, revision = 65))
    }

    @Test fun anEarlierFailureDoesNotReturnWhileANewAttemptIsRunningOrAfterItSucceeds() {
        val notice = TransferFeedback()
        notice.begin(1, failures = 1)
        org.junit.Assert.assertFalse(notice.failed(1, active = false))
        org.junit.Assert.assertFalse(notice.failed(2, active = true))
        org.junit.Assert.assertTrue(notice.failed(2, active = false))
        notice.begin(1, failures = 2)
        assertEquals("new.zip", notice.completed(listOf("old.zip", "new.zip"), active = false, revision = 2))
        org.junit.Assert.assertFalse(notice.failed(2, active = false))
    }

    @Test fun anEarlierRelayFailureIsNotAttributedToTheNextRequest() {
        val notice = TransferFeedback()
        notice.begin(0, request = "old")
        org.junit.Assert.assertFalse(notice.accepts("old"))
        org.junit.Assert.assertTrue(notice.accepts("new"))
    }

}
