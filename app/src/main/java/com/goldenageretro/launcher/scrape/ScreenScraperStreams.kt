/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** A response body longer than its limit. It carries nothing of the body, the request URL or its credentials. */
internal class ResponseTooLargeException : IOException("Response is larger than its limit")

/**
 * Bounded reading of ScreenScraper responses (baseline 121; INV-09, INV-48): neither a stream's available() nor an
 * advertised Content-Length is trusted, and nothing is read whole before it is checked.
 */
internal object ScreenScraperStreams {
    private const val CHUNK = 64 * 1024

    /**
     * All of [input], when it ends within [cap] bytes. Each read asks only for the remaining allowance plus one
     * sentinel byte, so at most cap + 1 bytes are taken and at most [cap] kept; one more than the cap throws
     * [ResponseTooLargeException]. A bulk read that returns no bytes is followed by a single-byte read, so a stream
     * that keeps answering zero still makes progress or ends. The caller owns and closes [input].
     */
    fun readCapped(input: InputStream, cap: Int): ByteArray {
        require(cap in 1 until Int.MAX_VALUE) { "A response limit is positive" }
        val out = ByteArrayOutputStream(minOf(cap, CHUNK))
        val buffer = ByteArray(minOf(cap + 1, CHUNK))
        while (true) {
            val allowance = cap - out.size()
            val read = input.read(buffer, 0, minOf(buffer.size, allowance + 1))
            when {
                read < 0 -> return out.toByteArray()
                read == 0 -> {
                    val one = input.read()
                    if (one < 0) return out.toByteArray()
                    if (allowance == 0) throw ResponseTooLargeException()
                    out.write(one)
                }
                read > allowance -> throw ResponseTooLargeException()
                else -> out.write(buffer, 0, read)
            }
        }
    }
}
