/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.vinyl

/** The JNI surface of `libvinylJni.so`. Every handle comes from [create] and is released by [destroy]. */
internal object VinylNative {
    init { System.loadLibrary("vinylJni") }

    external fun create(cacheBytes: Long): Long
    external fun destroy(handle: Long)
    external fun slotCount(handle: Long): Int
    external fun openTrack(handle: Long, sampleRate: Int, capacityFrames: Long): Boolean
    external fun setTotalFrames(handle: Long, frames: Long)
    external fun writeChunk(handle: Long, chunk: Int, stereo: ShortArray, frames: Int, evictChunk: Int): Boolean
    external fun evictChunk(handle: Long, chunk: Int)
    external fun loadSfx(handle: Long, slot: Int, pcm: ShortArray, channels: Int, sampleRate: Int): Boolean
    external fun post(handle: Long, type: Int, a: Double, b: Double): Boolean
    external fun snapshot(handle: Long, out: DoubleArray)
    external fun renderOffline(handle: Long, out: FloatArray, frames: Int, outputRate: Int): Boolean
    external fun startStream(handle: Long): Int
    external fun stopStream(handle: Long)
    external fun streamInfo(handle: Long, out: IntArray)
}
