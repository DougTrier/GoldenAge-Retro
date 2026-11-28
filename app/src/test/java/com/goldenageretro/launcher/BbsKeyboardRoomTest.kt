/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-556 (baseline 652): on the BBS with the keyboard open the header steps aside, so the chat and dial fields keep the
 * height the keyboard leaves. Found October 14, 2026 on the Odin: the fields were hidden behind the keyboard. Every other
 * page keeps its header, and the BBS's returns when the keyboard closes.
 */
class BbsKeyboardRoomTest {
    @Test fun theBbsGivesTheHeadersRoomToItsInputWhileTheKeyboardIsOpen() {
        assertFalse("BBS, keyboard open", headerKept(onBbs = true, keyboardOpen = true))
        assertTrue("BBS, keyboard closed", headerKept(onBbs = true, keyboardOpen = false))
    }

    @Test fun everyOtherPageKeepsItsHeader() {
        assertTrue("another page, keyboard open", headerKept(onBbs = false, keyboardOpen = true))
        assertTrue("another page, keyboard closed", headerKept(onBbs = false, keyboardOpen = false))
    }
}
