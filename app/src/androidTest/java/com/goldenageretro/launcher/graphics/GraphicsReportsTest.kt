/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.graphics

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-04.05 (baseline 649): My results keeps every report as said (T62, INV-62: a later "works" never erases an earlier
 * black screen), and the bundled catalog is read strictly, so a malformed one leaves Play usable (T61 and T64, INV-61,
 * INV-64). On Android, because `AtomicFile` and `org.json` are the platform's own. Each case uses its own file.
 */
@RunWith(AndroidJUnit4::class)
class GraphicsReportsTest {
    private val folder = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "graphics-${UUID.randomUUID()}")
    private val reports = GraphicsReports(File(folder, "reports.json"))

    @After fun cleanUp() { folder.deleteRecursively() }

    private fun report(result: GraphicsResult, at: Long) = GraphicsReport("org.ppsspp.ppsspp", 117, "Mali-G57 MC2", result, at)

    @Test fun aLaterWorksNeverErasesAnEarlierBlackScreen() {
        assertTrue(reports.add(report(GraphicsResult.BlackScreen, 1)))
        assertTrue(reports.add(report(GraphicsResult.Works, 2)))
        assertEquals(listOf(GraphicsResult.BlackScreen, GraphicsResult.Works), reports.read().map { it.result })
    }

    @Test fun theNewest500AreKeptOldestFirstOut() {
        repeat(505) { reports.add(report(GraphicsResult.Slower, it.toLong())) }
        val kept = reports.read()
        assertEquals(500, kept.size)
        assertEquals(5L, kept.first().reportedAt)
        assertEquals(504L, kept.last().reportedAt)
    }

    @Test fun aDamagedFileReadsAsNoReportsAndANewReportStillSaves() {
        folder.mkdirs()
        File(folder, "reports.json").writeText("{not json")
        assertEquals(emptyList<GraphicsReport>(), reports.read())
        assertTrue(reports.add(report(GraphicsResult.Crashed, 9)))
        assertEquals(listOf(GraphicsResult.Crashed), reports.read().map { it.result })
    }

    @Test fun theCatalogIsReadStrictly() {
        val good = """{"schema":1,"revision":3,"observations":[{"route":"r","package":"p","versionCodeFrom":1,
            "versionCodeTo":2,"renderer":"Mali-G57 MC2","summary":"s","pausesPlay":true,"source":"x"}]}"""
        assertEquals(1, (GraphicsCatalog.parse(good) as GraphicsCatalogRead.Read).observations.size)
        for (bad in listOf(good.replace("\"schema\":1", "\"schema\":2"), good.replace("\"pausesPlay\":true,", ""),
            "[]", "", "{\"schema\":1,\"revision\":1}")) {
            assertEquals(bad, GraphicsCatalogRead.Unreadable, GraphicsCatalog.parse(bad))
        }
        val many = """{"schema":1,"revision":1,"observations":[""" + List(2001) { """{"route":"r","package":"p",
            "versionCodeFrom":1,"versionCodeTo":2,"renderer":"g","summary":"s","pausesPlay":false,"source":"x"}""" }
            .joinToString(",") + "]}"
        assertEquals("over its bound", GraphicsCatalogRead.Unreadable, GraphicsCatalog.parse(many))
    }
}
