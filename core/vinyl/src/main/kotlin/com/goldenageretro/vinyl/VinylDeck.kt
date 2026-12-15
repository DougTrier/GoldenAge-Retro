/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.vinyl

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** What the decoder thread has learned about the loaded track. */
class VinylTrackInfo(val mime: String, val sampleRate: Int, val sourceChannels: Int, val totalFrames: Long)

/** Cache activity since the track was loaded; read by the test harness and qualification runs. */
class VinylCacheStats(val cachedChunks: Int, val slotCount: Int, val chunkCount: Int, val decodedChunks: Long,
    val evictedChunks: Long, val decoderSeeks: Long)

/**
 * One record on the platter: an engine plus the decoder thread that keeps a bounded window of PCM
 * decoded around the stylus, forward and backward.
 *
 * Nothing is decoded on the audio thread and nothing is written to storage; the window follows the
 * cursor in whichever direction the record is moving.
 */
class VinylDeck(cacheBytes: Long = VinylEngine.DEFAULT_CACHE_BYTES) : AutoCloseable {
    val engine = VinylEngine(cacheBytes)
    @Volatile var track: VinylTrackInfo? = null
        private set
    /** Called on the decoder thread when a file cannot be decoded (missing, unsupported or corrupt). */
    @Volatile var onError: ((IOException) -> Unit)? = null
    private var worker: Worker? = null

    /** Stops the current record and loads another. [open] runs on the decoder thread. */
    @Synchronized fun load(open: () -> PcmDecoder) {
        unload()
        worker = Worker(open).also { it.start() }
    }

    @Synchronized fun unload() {
        worker?.shutdown()
        worker = null
        track = null
    }

    fun cacheStats(): VinylCacheStats? = worker?.stats()

    @Synchronized override fun close() {
        unload()
        engine.close()
    }

    private inner class Worker(private val open: () -> PcmDecoder) : Thread("gave-decoder") {
        private val running = AtomicBoolean(true)
        private val decoded = AtomicLong()
        private val evicted = AtomicLong()
        private val seeks = AtomicLong()
        @Volatile private var planner: CacheWindowPlanner? = null
        private val staging = ShortArray(VinylMath.CHUNK_FRAMES * 2)
        private var direction = 1

        fun shutdown() {
            running.set(false)
            interrupt()
            join()
        }

        fun stats(): VinylCacheStats? = planner?.let {
            synchronized(it) { VinylCacheStats(it.cachedCount, it.slotCount, it.chunkCount, decoded.get(), evicted.get(), seeks.get()) }
        }

        override fun run() {
            try {
                open().use { decoder -> feed(decoder) }
            } catch (error: IOException) {
                if (running.get()) onError?.invoke(error)
            } catch (error: IllegalStateException) {
                // MediaCodec reports a codec that died mid-stream this way.
                if (running.get()) onError?.invoke(IOException("The audio decoder failed", error))
            } catch (_: InterruptedException) {
                // unload() asked the thread to stop.
            }
        }

        private fun feed(decoder: PcmDecoder) {
            val stated = decoder.durationFrames
            if (stated <= 0) throw IOException("The file does not state its length")
            // The container's length is an estimate (rounded to a millisecond on some devices, guessed for some
            // formats): leave room past it, keep those chunks in the plan, and correct it at the real end.
            val capacity = stated + decoder.sampleRate * SLACK_SECONDS
            if (!engine.openTrack(decoder.sampleRate, capacity)) throw IOException("The engine refused the track")
            engine.setTotalFrames(stated)
            val plan = CacheWindowPlanner(VinylMath.chunkCount(capacity), engine.slotCount)
            planner = plan
            var total = stated
            track = VinylTrackInfo(decoder.mime, decoder.sampleRate, decoder.sourceChannels, total)
            while (running.get()) {
                val state = engine.state()
                if (state.rate > 0) direction = 1 else if (state.rate < 0) direction = -1
                val cursor = VinylMath.chunkOf(state.position.toLong())
                val wanted = synchronized(plan) { plan.nextWanted(cursor, direction) }
                if (wanted < 0) { sleep(IDLE_MILLIS); continue }
                // One seek, several chunks: extend the run away from the stylus over its undecoded neighbours.
                // Past the stylus the wanted chunk is stored first; behind it the run has to end at the wanted
                // chunk, so that run is kept short.
                var first = wanted
                var last = wanted
                val range = synchronized(plan) { plan.window(cursor, direction) }
                if (if (wanted == cursor) direction > 0 else wanted > cursor) {
                    while (last < range.last && last - wanted < FORWARD_RUN - 1 && !synchronized(plan) { plan.isCached(last + 1) }) last++
                } else {
                    while (first > range.first && wanted - first < REVERSE_RUN - 1 && !synchronized(plan) { plan.isCached(first - 1) }) first--
                }
                val end = decodeRun(decoder, plan, first, last, cursor)
                if (end < 0) continue
                // The stream ended. Shorter than stated always counts; longer only when frames were decoded up to it.
                if (end != total && (end < total || decoder.reachedFrame(-1L) == end)) {
                    if (end == 0L) throw IOException("The file has no decodable audio")
                    total = end
                    engine.setTotalFrames(total)
                    track = VinylTrackInfo(decoder.mime, decoder.sampleRate, decoder.sourceChannels, total)
                }
                synchronized(plan) { plan.trim(VinylMath.chunkCount(total)) }
            }
        }

        /**
         * Decodes chunks [first]..[last] and stores them. Returns the real end-of-track frame when the stream
         * ended inside the run, else -1.
         */
        private fun decodeRun(decoder: PcmDecoder, plan: CacheWindowPlanner, first: Int, last: Int, cursor: Int): Long {
            val start = first.toLong() * VinylMath.CHUNK_FRAMES
            val at = decoder.position()
            // Continue in place when the decoder is already just before the run; otherwise seek with pre-roll so
            // codecs that carry state between packets (MP3 bit reservoir, Vorbis, Opus) have converged by `start`.
            if (at < 0 || at > start || start - at > VinylMath.CHUNK_FRAMES) {
                decoder.seekTo(start - decoder.sampleRate * PREROLL_MILLIS / 1000)
                seeks.incrementAndGet()
            }
            if (!decoder.skipTo(start)) return decoder.reachedFrame(start)
            for (chunk in first..last) {
                if (!running.get()) return -1
                val chunkStart = chunk.toLong() * VinylMath.CHUNK_FRAMES
                var filled = 0
                val lead = (decoder.position() - chunkStart).coerceIn(0, VinylMath.CHUNK_FRAMES.toLong()).toInt()
                // A sync point later than asked leaves a gap the decoder cannot supply; it is silence, never stale data.
                if (lead > 0) { staging.fill(0, 0, lead * 2); filled = lead }
                var ended = false
                while (filled < VinylMath.CHUNK_FRAMES) {
                    val count = decoder.read(staging, filled, VinylMath.CHUNK_FRAMES - filled)
                    if (count < 0) { ended = true; break }
                    filled += count
                }
                store(plan, chunk, filled, cursor)
                if (ended) return chunkStart + filled
            }
            return -1
        }

        private fun store(plan: CacheWindowPlanner, chunk: Int, frames: Int, cursor: Int) {
            synchronized(plan) {
                if (plan.isCached(chunk) || chunk >= plan.chunkCount) return
                val victim = plan.victim(cursor, direction, chunk)
                if (engine.writeChunk(chunk, staging, frames, victim)) {
                    if (victim >= 0) { plan.markEvicted(victim); evicted.incrementAndGet() }
                    plan.markCached(chunk)
                    decoded.incrementAndGet()
                }
            }
        }
    }

    private companion object {
        const val IDLE_MILLIS = 15L
        const val FORWARD_RUN = 8
        const val REVERSE_RUN = 4
        const val PREROLL_MILLIS = 200
        const val SLACK_SECONDS = 2
    }
}
