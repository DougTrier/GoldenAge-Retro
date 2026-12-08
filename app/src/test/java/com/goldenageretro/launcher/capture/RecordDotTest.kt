/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import com.goldenageretro.launcher.SourceRule
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-559 (baseline 656): the header's record dot records through Android's own consent and stops a recording that is
 * starting or running. Doug: "the record button can be a red dot to the left of the BBS text in the header".
 */
class RecordDotTest {
    /** Baseline 658: Doug, "Record or Stream would be cool on one button press". */
    @Test fun aPressOffersRecordOrGoLiveWhenIdleAndStopsWhileBusy() {
        assertEquals(DotPress.CHOOSE, dotPress(busy = false))
        assertEquals(DotPress.STOP, dotPress(busy = true))
    }

    @Test fun goLiveStartsOnlyWithAServiceAndOtherwiseOpensRecordings() {
        assertEquals(LiveChoice.START, liveChoice(serviceReady = true))
        assertEquals(LiveChoice.SET_UP, liveChoice(serviceReady = false))
    }

    @Test fun theDotSitsLeftOfTheBbsTabAndOnlyOpensAndroidsConsent() {
        val main = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/MainActivity.kt",
            until = "phase 4: MainActivity's state holder (Q09)")
        val dot = main.indexOf("RecordDot(theme)")
        val bbs = main.indexOf("HeaderTab(stringResource(R.string.bbs_tab)")
        assertTrue("the dot is in the header", dot > 0)
        assertTrue("left of the BBS tab", dot < bbs)
        val body = main.substring(main.indexOf("private fun RecordDot("), main.indexOf("private fun ManualWorkspace("))
        assertTrue("it opens Android's consent", body.contains("CaptureConsentActivity"))
        assertTrue("it never starts capture itself", !body.contains("Capture.start("))
    }

    /** Baseline 658: the menu, as a row item, wrapped the header's tabs onto a second line on the Odin. */
    @Test fun theMenuOpensInsideTheDotNeverAsAHeaderItem() {
        val main = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/MainActivity.kt",
            until = "phase 4: MainActivity's state holder (Q09)")
        val body = main.substring(main.indexOf("private fun RecordDot("), main.indexOf("private fun ManualWorkspace("))
        val dot = body.indexOf("Box(Modifier.onFocusChanged")
        val menu = body.indexOf("Popup(")
        assertTrue("the dot is drawn", dot > 0)
        assertTrue("the menu is attached inside the dot", menu > dot)
    }
}
