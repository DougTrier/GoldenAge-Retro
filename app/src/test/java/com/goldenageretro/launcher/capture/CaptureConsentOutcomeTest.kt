/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.app.Activity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Positive and negative regression tests for TASK-013 (U-014 / GA-IND-009 / Claude N7):
 * CaptureConsentActivity reports process-death expiration via R.string.capture_request_expired
 * instead of failing silently, without showing a spurious toast on cancel.
 */
class CaptureConsentOutcomeTest {
    @Test fun livePendingRequestWithApprovedResultStartsCapture() {
        val memory = CaptureConsentMemory()
        val pending = CaptureOutput(record = true)
        assertTrue(memory.offer("owner", pending))
        val taken = memory.take("owner")
        assertEquals(CaptureConsentOutcome.START, captureConsentOutcome(Activity.RESULT_OK, hasData = true, output = taken))
    }

    @Test fun processDeathNullPendingRequestWithApprovedResultReportsExpired() {
        val freshAfterProcessDeath = CaptureConsentMemory()
        val taken = freshAfterProcessDeath.take("owner")
        assertNull(taken)
        assertEquals(CaptureConsentOutcome.EXPIRED, captureConsentOutcome(Activity.RESULT_OK, hasData = true, output = taken))
    }

    @Test fun cancelledOrMissingDataNeverShowsExpiredToast() {
        assertEquals(CaptureConsentOutcome.CANCELLED, captureConsentOutcome(Activity.RESULT_CANCELED, hasData = false, output = null))
        assertEquals(CaptureConsentOutcome.CANCELLED, captureConsentOutcome(Activity.RESULT_CANCELED, hasData = true, output = null))
        assertEquals(CaptureConsentOutcome.CANCELLED, captureConsentOutcome(Activity.RESULT_CANCELED, hasData = true, output = CaptureOutput(record = true)))
        assertEquals(CaptureConsentOutcome.CANCELLED, captureConsentOutcome(Activity.RESULT_OK, hasData = false, output = null))
        assertEquals(CaptureConsentOutcome.CANCELLED, captureConsentOutcome(Activity.RESULT_OK, hasData = false, output = CaptureOutput(record = true)))
    }
}
