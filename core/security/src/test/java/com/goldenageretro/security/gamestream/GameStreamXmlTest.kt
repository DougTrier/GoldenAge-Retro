/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.gamestream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Baseline 645: the flat reply reader takes exactly the GameStream shape and refuses everything else whole. */
class GameStreamXmlTest {
    private fun read(text: String) = GameStreamXml.read(text.toByteArray())

    @Test fun aHostReplyIsRead() {
        val reply = read("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<root status_code=\"200\" status_message=\"OK\">" +
            "<hostname>Living &amp; Room</hostname><appversion>7.1.431.-1</appversion><paired>1</paired></root>\n")!!
        assertEquals(200, reply.status)
        assertEquals("Living & Room", reply.field("hostname"))
        assertEquals("7.1.431.-1", reply.field("appversion"))
        assertNull(reply.field("plaincert"))
        assertEquals(401, read("<root status_code=\"401\" status_message=\"The client is not authorized\"/>")!!.status)
        assertEquals("é", read("<root status_code=\"200\"><n>&#233;</n></root>")!!.field("n"))
    }

    @Test fun anythingBeyondTheFlatShapeIsRefusedWhole() {
        for (bad in listOf(
            "<!DOCTYPE root [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><root status_code=\"200\"><a>&x;</a></root>",
            "<root status_code=\"200\"><a>&x;</a></root>",
            "<root status_code=\"200\"><a><b>1</b></a></root>",
            "<root status_code=\"200\"><a>1</a><a>2</a></root>",
            "<root status_code=\"200\"><!-- c --><a>1</a></root>",
            "<root status_code=\"200\"><a><![CDATA[1]]></a></root>",
            "<root status_code=\"200\"><?pi x?><a>1</a></root>",
            "<root status_code=\"200\"><a>1</a></root><extra/>",
            "<root><a>1</a></root>",
            "<other status_code=\"200\"></other>",
            "<root status_code=\"200\" status_code=\"500\"></root>",
            "<root status_code=\"200\"><a>&#0;</a></root>",
            "",
        )) assertNull(bad, read(bad))
        assertNull("over its bound", GameStreamXml.read(ByteArray(GameStreamXml.MAX_BYTES + 1) { 'a'.code.toByte() }))
        assertNull("not UTF-8", GameStreamXml.read(byteArrayOf('<'.code.toByte(), 0xC3.toByte(), 0x28)))
    }
}
