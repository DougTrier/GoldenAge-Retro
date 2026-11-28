/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.smb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.Socket

/**
 * A server's shares and typed paths (INV-825): the share list against the disposable Samba, hostile NetrShareEnum
 * replies refused before any count or length is believed (libsmb2 CVE-2026-115505), and what a person types read as
 * a computer would.
 */
class SmbShareListTest {

    @Test fun theServersFolderSharesAreListedAndItsSpecialSharesAreNot() {
        TestSamba.assumeUp()
        val password = TestSamba.secret()
        SmbClient.connectServer("127.0.0.1", 4445, "gatest", "", password).use { client ->
            assertEquals(listOf("games", "roms"), client.listShares())
        }
    }

    /** A level 1 stub with [entries] (name, type), and its counts overridden where given. */
    private fun stub(entries: List<Pair<String, Long>>, count: Long = entries.size.toLong(), arraySize: Long = count,
        lie: ((SmbWriter, String) -> Unit)? = null): ByteArray {
        val w = SmbWriter().u32(1).u32(1).u32(0x00020000).u32(count).u32(0x00020004).u32(arraySize)
        entries.forEachIndexed { i, (_, type) -> w.u32(0x00020008L + i * 8).u32(type).u32(0) }
        for ((name, _) in entries) {
            if (lie != null) { lie(w, name); continue }
            val chars = name.length + 1
            w.u32(chars.toLong()).u32(0).u32(chars.toLong()).bytes(utf16(name)).u16(0).padTo(4)
        }
        return w.u32(entries.size.toLong()).u32(0).u32(0).done()
    }

    private fun refused(bytes: ByteArray): Boolean = try { SmbShareList.shares(bytes); false } catch (_: SmbMalformed) { true }

    @Test fun anHonestListKeepsFolderSharesOnly() {
        assertEquals(listOf("Games", "Share"), SmbShareList.shares(stub(listOf("Share" to 0L, "IPC$" to 0x80000003L,
            "C$" to 0x80000000L, "printer" to 1L, "Games" to 0L))))
    }

    @Test fun wrappingAndLyingCountsAreRefused() {
        assertEquals("a count that wraps", true, refused(stub(listOf("a" to 0L), count = 0xFFFFFFFFL)))
        assertEquals("more entries than bytes", true, refused(stub(listOf("a" to 0L), count = 1000, arraySize = 1000)))
        assertEquals("array size not the count", true, refused(stub(listOf("a" to 0L), arraySize = 2)))
        assertEquals("a string longer than its maximum", true, refused(stub(listOf("a" to 0L)) { w, _ ->
            w.u32(2).u32(0).u32(0xFFFFFFF0L).bytes(utf16("a")).u16(0) }))
        assertEquals("a string past the end", true, refused(stub(listOf("a" to 0L)) { w, _ -> w.u32(500).u32(0).u32(500) }))
        assertEquals("a share named with a slash", true, refused(stub(listOf("a/b" to 0L))))
        assertEquals("truncated", true, refused(stub(listOf("Games" to 0L)).copyOf(30)))
    }

    @Test fun typedServersSharesAndPathsAreReadAsAComputerWould() {
        val bs = '\\'
        fun t(host: String, share: String) = SmbShares.target(host, share)?.let { listOf(it.host, it.port.toString(), it.share, it.folder) }
        assertEquals(listOf("192.168.1.50", "445", "Share", ""), t("192.168.1.50", "Share"))
        assertEquals(listOf("192.168.1.50", "445", "", ""), t("192.168.1.50", ""))
        assertEquals(listOf("192.168.1.50", "445", "Share", "Games Share/GoldenAge Retro Test"),
            t("192.168.1.50", "Share/Games Share/GoldenAge Retro Test"))
        assertEquals(listOf("192.168.1.50", "445", "Share", "Games Share"),
            t("$bs$bs" + "192.168.1.50$bs" + "Share$bs" + "Games Share", ""))
        assertEquals(listOf("nas", "4445", "Games", "snes"), t("smb://nas:4445/Games/snes", ""))
        assertEquals(listOf("192.168.1.50", "445", "Share", ""), t("192.168.1.50", "${bs}Share$bs"))
        assertNull("a climbing path", t("192.168.1.50", "Share/../etc"))
        assertNull("no server", t("", "Share"))
        assertNull("a bad port", t("nas:99999", "Share"))
    }
}
