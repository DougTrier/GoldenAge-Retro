/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Operator diagnostic of received input, never a replacement for normal-app acceptance (baseline791). */
@RunWith(AndroidJUnit4::class)
class InputReceiver791Test {
    @get:Rule val activity791 = ActivityScenarioRule(MainActivity::class.java)

    private class Receiver791(context791: Context) : View(context791) {
        val releases791 = CopyOnWriteArrayList<JSONObject>()
        private val paint791 = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 36f }

        override fun onDraw(canvas791: Canvas) {
            canvas791.drawColor(Color.rgb(15, 28, 48))
            canvas791.drawText("ISOLATED INPUT PROBE791", 28f, 60f, paint791)
            for ((index791, point791) in points791().withIndex()) {
                canvas791.drawCircle(point791.first, point791.second, 45f, paint791)
                canvas791.drawText((index791 + 1).toString() + ": " + point791.first + ", " + point791.second,
                    point791.first - 100f, point791.second + 100f, paint791)
            }
            canvas791.drawText("Received releases: " + releases791.size, 28f, height - 35f, paint791)
        }

        fun points791() = listOf(width * .25f to height * .3f, width * .75f to height * .65f)

        override fun onTouchEvent(event791: MotionEvent): Boolean {
            if (event791.actionMasked == MotionEvent.ACTION_UP) {
                releases791.add(JSONObject().put("x", event791.x).put("y", event791.y)
                    .put("rawX", event791.rawX).put("rawY", event791.rawY)
                    .put("source", event791.source).put("deviceId", event791.deviceId))
                invalidate()
                performClick()
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }
    }

    private fun persist791(file791: File, data791: JSONObject) {
        FileOutputStream(file791).use { stream791 ->
            stream791.write(data791.toString().toByteArray(Charsets.UTF_8))
            stream791.fd.sync()
        }
    }

    private fun await791(message791: String, condition791: () -> Boolean) {
        val end791 = SystemClock.elapsedRealtime() + 45_000L
        while (!condition791()) {
            assertTrue(message791, SystemClock.elapsedRealtime() < end791)
            SystemClock.sleep(50)
        }
    }

    @Test fun measureNativeAndHostInjectionOnTheOwnReceiver() {
        val instrumentation791 = InstrumentationRegistry.getInstrumentation()
        val app791 = instrumentation791.targetContext
        assertEquals("com.goldenageretro.launcher.proof", app791.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("input791-mode"))
        val trace791 = File(app791.filesDir, "input791-trace.json")
        val ready791 = File(app791.filesDir, "input791-ready.json")
        val finished791 = File(app791.filesDir, "input791-host-done")
        assertFalse(trace791.exists() || ready791.exists() || finished791.exists())
        lateinit var receiver791: Receiver791
        activity791.scenario.onActivity { owner791 ->
            assertEquals(app791.packageName, owner791.packageName)
            assertEquals(0, owner791.display?.displayId)
            receiver791 = Receiver791(owner791)
            owner791.setContentView(receiver791)
        }
        await791("own receiver must be laid out and focused791") {
            var valid791 = false
            activity791.scenario.onActivity { valid791 = receiver791.width > 100 &&
                receiver791.height > 100 && receiver791.hasWindowFocus() }
            valid791
        }
        val origin791 = IntArray(2)
        var points791 = emptyList<Pair<Float, Float>>()
        activity791.scenario.onActivity {
            receiver791.getLocationOnScreen(origin791)
            points791 = receiver791.points791()
        }
        val targets791 = JSONArray(points791.map { (x791, y791) ->
            JSONObject().put("localX", x791).put("localY", y791)
                .put("screenX", x791 + origin791[0]).put("screenY", y791 + origin791[1])
        })
        val record791 = JSONObject().put("targets", targets791)
            .put("originX", origin791[0]).put("originY", origin791[1])
        try {
            for (index791 in points791.indices) {
                val target791 = targets791.getJSONObject(index791)
                activity791.scenario.onActivity { assertTrue(receiver791.hasWindowFocus()) }
                val down791 = SystemClock.uptimeMillis()
                for (action791 in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event791 = MotionEvent.obtain(down791, SystemClock.uptimeMillis(), action791,
                        target791.getDouble("screenX").toFloat(), target791.getDouble("screenY").toFloat(), 0)
                    event791.source = InputDevice.SOURCE_TOUCHSCREEN
                    try {
                        assertTrue("native injection admitted791",
                            instrumentation791.uiAutomation.injectInputEvent(event791, true))
                    } finally { event791.recycle() }
                    SystemClock.sleep(100)
                }
                await791("native release must arrive791") { receiver791.releases791.size == index791 + 1 }
            }
            record791.put("phase", "native-received").put("received", JSONArray(receiver791.releases791.toList()))
            persist791(trace791, record791)
            for (index791 in points791.indices) {
                val received791 = receiver791.releases791[index791]
                assertEquals("native local x791", points791[index791].first.toDouble(), received791.getDouble("x"), 2.0)
                assertEquals("native local y791", points791[index791].second.toDouble(), received791.getDouble("y"), 2.0)
            }
            persist791(ready791, record791.put("phase", "host-ready"))
            await791("bounded host probe must finish791") { finished791.isFile }
            assertEquals("host marker791", "done791", finished791.readText())
            assertEquals("two native and two host releases791", 4, receiver791.releases791.size)
            for (index791 in points791.indices) {
                val received791 = receiver791.releases791[index791 + 2]
                assertEquals("host local x791", points791[index791].first.toDouble(), received791.getDouble("x"), 2.0)
                assertEquals("host local y791", points791[index791].second.toDouble(), received791.getDouble("y"), 2.0)
            }
            record791.put("phase", "verified")
        } finally {
            record791.put("received", JSONArray(receiver791.releases791.toList()))
            persist791(trace791, record791)
        }
    }
}
