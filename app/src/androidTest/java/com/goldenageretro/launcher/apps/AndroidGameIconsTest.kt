/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Process
import android.os.UserManager
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.persistence.providers.AndroidGameLocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-502 (baseline 569 slice 3): an Android game card's icon is drawn at the card's size and never above 512 px, cached
 * by app version and size, and any missing app or failure gives no icon (the card shows its title) rather than a crash.
 * The platform cases read Goldenage's own launcher icon through LauncherApps, as a game's would be read.
 */
class AndroidGameIconsTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val own = AndroidGameLocator(context.packageName, MainActivity::class.java.name,
        (context.getSystemService(Context.USER_SERVICE) as UserManager).getSerialNumberForUser(Process.myUserHandle()))

    /** Counts what it is asked for; its version and failure can be changed by the test. */
    private class CountingPort : AndroidGameIconPort {
        var drawn = 0
        var version: Long? = 1
        var fails = false
        override fun icon(locator: AndroidGameLocator): Drawable? {
            if (fails) throw IllegalStateException("icon read refused")
            drawn++
            return ColorDrawable(Color.rgb(46, 111, 216))
        }
        override fun version(locator: AndroidGameLocator): Long? = version
    }

    @Test fun anInstalledAppsIconIsDrawnAtTheCardsSize() {
        val read = AndroidGameIcons(context).icon(own, 300)
        assertNotNull("prerequisite: Goldenage's own launcher icon is readable", read)
        val icon = read!!
        assertEquals(300, icon.width); assertEquals(300, icon.height)
        var painted = false
        for (x in 0 until icon.width step 10) for (y in 0 until icon.height step 10) {
            if (Color.alpha(icon.getPixel(x, y)) != 0) painted = true
        }
        assertTrue("the icon is drawn, not blank", painted)
    }

    @Test fun anOversizedRequestIsDrawnAt512() {
        val icon = AndroidGameIcons(context).icon(own, 4096)
        assertEquals("never above the bound", AndroidGameIcons.MAX_ICON_PX, icon?.width)
    }

    @Test fun theSameIconIsCachedAndANewVersionIsDrawnAgain() {
        val port = CountingPort()
        val icons = AndroidGameIcons(port)
        val first = icons.icon(own, 200)
        assertSame("the cached icon", first, icons.icon(own, 200))
        assertEquals("drawn once", 1, port.drawn)
        port.version = 2
        assertNotSame("an updated app is drawn again", first, icons.icon(own, 200))
        assertEquals(2, port.drawn)
    }

    @Test fun aMissingOrFailingIconGivesNoIcon() {
        val missing = AndroidGameLocator("games.not.installed", "games.not.installed.Main", own.userSerial)
        assertNull("an app that is not installed", AndroidGameIcons(context).icon(missing, 200))
        assertNull("another profile is never read", AndroidGameIcons(context).icon(own.copy(userSerial = own.userSerial + 1), 200))
        val port = CountingPort().apply { fails = true }
        assertNull("a failing read", AndroidGameIcons(port).icon(own, 200))
        assertNull("a size of zero", AndroidGameIcons(CountingPort()).icon(own, 0))
    }
}
