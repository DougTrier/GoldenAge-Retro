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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** What the decoder thread has learned about the loaded track. */
class VinylTrackInfo(val mime: String, val sampleRate: Int, val sourceChannels: Int, val totalFrames: Long)

/**
 * Cache activity since the track was loaded; read by the test harness and qualification runs.
 *
 * [joinedRuns] counts runs decoded after a seek that matched a cached neighbour; [slidRuns] those of them the
 * decoder had placed wrongly and that were moved; [unjoinedRuns] those that matched nowhere and kept the
 * decoder's placement; [seamsDropped] cached regions discarded because counted audio did not join them.
 */
class VinylCacheStats(val cachedChunks: Int, val slotCount: Int, val chunkCount: Int, val decodedChunks: Long,
    val evictedChunks: Long, val decoderSeeks: Long, val joinedRuns: Long = 0, val slidRuns: Long = 0,
    val unjoinedRuns: Long = 0, val seamsDropped: Long = 0)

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
    private val generation = AtomicLong(0L)
    private val engineLock = Any()
    @Volatile private var closed = false
    @Volatile private var worker: Worker? = null
    private val retireExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "gave-decoder-retire").apply { isDaemon = true }
    }

    /** Stops the current record and loads another. [open] runs on the decoder thread. */
    @Synchronized fun load(open: () -> PcmDecoder) {
        if (closed) return
        unload()
        val gen = generation.incrementAndGet()
        worker = Worker(gen, open).also { it.start() }
    }

    @Synchronized fun unload() {
        generation.incrementAndGet()
        val old = worker
        worker = null
        track = null
        if (old != null) {
            old.signalStop()
            retireExecutor.execute { runCatching { old.join(RETIRE_JOIN_MS) } }
        }
    }

    fun cacheStats(): VinylCacheStats? = worker?.stats()

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        generation.incrementAndGet()
        val old = worker
        worker = null
        track = null
        if (old != null) {
            old.signalStop()
            runCatching { old.join(CLOSE_FAST_JOIN_MS) }
            if (old.isAlive) {
                Thread(
                    {
                        runCatching { old.join(RETIRE_JOIN_MS) }
                        synchronized(engineLock) { engine.close() }
                    },
                    "gave-decoder-close",
                ).apply { isDaemon = true }.start()
                retireExecutor.shutdown()
                return
            }
        }
        synchronized(engineLock) { engine.close() }
        retireExecutor.shutdown()
    }

    private inner class Worker(private val gen: Long, private val open: () -> PcmDecoder) : Thread("gave-decoder") {
        private val running = AtomicBoolean(true)
        private val decoded = AtomicLong()
        private val evicted = AtomicLong()
        private val seeks = AtomicLong()
        private val joined = AtomicLong()
        private val slid = AtomicLong()
        private val unjoined = AtomicLong()
        private val seams = AtomicLong()
        @Volatile private var planner: CacheWindowPlanner? = null
        private val staging = ShortArray(VinylMath.CHUNK_FRAMES * 2)
        private var direction = 1
        // The first and last SNIP_FRAMES of every cached chunk: what newly decoded audio is lined up against.
        private val heads = HashMap<Int, ShortArray>()
        private val tails = HashMap<Int, ShortArray>()
        private var span = ShortArray(0)
        private var endDecoded = false
        private var mustSeek = false
        // Record frame = decoder frame - labelSlide, after a seek whose landing had to be corrected.
        private var labelSlide = 0

        fun signalStop() {
            running.set(false)
            interrupt()
        }

        private fun isActiveGeneration(): Boolean = running.get() && !closed && generation.get() == gen

        fun stats(): VinylCacheStats? = planner?.let {
            synchronized(it) { VinylCacheStats(it.cachedCount, it.slotCount, it.chunkCount, decoded.get(), evicted.get(), seeks.get(),
                joined.get(), slid.get(), unjoined.get(), seams.get()) }
        }

        override fun run() {
            try {
                open().use { decoder -> feed(decoder) }
            } catch (error: IOException) {
                if (isActiveGeneration()) onError?.invoke(error)
            } catch (error: IllegalStateException) {
                // MediaCodec reports a codec that died mid-stream this way.
                if (isActiveGeneration()) onError?.invoke(IOException("The audio decoder failed", error))
            } catch (error: IllegalArgumentException) {
                if (isActiveGeneration()) onError?.invoke(IOException("The audio document is unavailable", error))
            } catch (error: SecurityException) {
                if (isActiveGeneration()) onError?.invoke(IOException("The audio document cannot be read", error))
            } catch (_: InterruptedException) {
                // unload() asked the thread to stop.
            }
        }

        private fun feed(decoder: PcmDecoder) {
            if (!isActiveGeneration()) return
            val stated = decoder.durationFrames
            if (stated <= 0) throw IOException("The file does not state its length")
            // The container's length is an estimate (rounded to a millisecond on some devices, guessed for some
            // formats): leave room past it, keep those chunks in the plan, and correct it at the real end.
            val capacity = stated + decoder.sampleRate * SLACK_SECONDS
            val opened = synchronized(engineLock) {
                if (!isActiveGeneration()) return
                val ok = engine.openTrack(decoder.sampleRate, capacity)
                if (ok) engine.setTotalFrames(stated)
                ok
            }
            if (!opened) throw IOException("The engine refused the track")
            val plan = CacheWindowPlanner(VinylMath.chunkCount(capacity), engine.slotCount)
            planner = plan
            var total = stated
            if (!isActiveGeneration()) return
            track = VinylTrackInfo(decoder.mime, decoder.sampleRate, decoder.sourceChannels, total)
            while (isActiveGeneration()) {
                val state = synchronized(engineLock) {
                    if (!isActiveGeneration()) return
                    engine.state()
                }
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
                if (end < 0 || !isActiveGeneration()) continue
                // The stream ended. Shorter than stated always counts; longer only when frames were decoded up to it.
                if (end != total && (end < total || endDecoded)) {
                    if (end == 0L) throw IOException("The file has no decodable audio")
                    total = end
                    synchronized(engineLock) {
                        if (!isActiveGeneration()) return
                        engine.setTotalFrames(total)
                    }
                    track = VinylTrackInfo(decoder.mime, decoder.sampleRate, decoder.sourceChannels, total)
                }
                synchronized(plan) { plan.trim(VinylMath.chunkCount(total)) }
                heads.keys.removeAll { it >= plan.chunkCount }
                tails.keys.removeAll { it >= plan.chunkCount }
            }
        }

        /**
         * Decodes chunks [first]..[last] and stores them. Returns the real end-of-track frame when the stream
         * ended inside the run, else -1.
         */
        private fun decodeRun(decoder: PcmDecoder, plan: CacheWindowPlanner, first: Int, last: Int, cursor: Int): Long {
            val start = first.toLong() * VinylMath.CHUNK_FRAMES
            val at = decoder.position() - labelSlide
            endDecoded = false
            // Only a decoder that has been counting frames without a break since its last placement continues in place.
            if (mustSeek || decoder.position() < 0 || at > start || start - at > VinylMath.CHUNK_FRAMES) return decodeAfterSeek(decoder, plan, first, last, cursor)
            if (!decoder.skipTo(start + labelSlide)) return streamEnd(decoder, start)
            for (chunk in first..last) {
                if (!running.get()) return -1
                val chunkStart = chunk.toLong() * VinylMath.CHUNK_FRAMES
                var filled = 0
                val lead = (decoder.position() - labelSlide - chunkStart).coerceIn(0, VinylMath.CHUNK_FRAMES.toLong()).toInt()
                // A sync point later than asked leaves a gap the decoder cannot supply; it is silence, never stale data.
                if (lead > 0) { staging.fill(0, 0, lead * 2); filled = lead }
                var ended = false
                while (filled < VinylMath.CHUNK_FRAMES) {
                    val count = decoder.read(staging, filled, VinylMath.CHUNK_FRAMES - filled)
                    if (count < 0) { ended = true; break }
                    filled += count
                }
                store(plan, chunk, filled, cursor)
                if (ended) { endDecoded = true; return chunkStart + filled }
            }
            checkJoin(decoder, plan, last)
            return -1
        }

        /** The stream ended before the run began: the real end when frames were decoded on the way, else [fallback]. */
        private fun streamEnd(decoder: PcmDecoder, fallback: Long): Long {
            val reached = decoder.reachedFrame(-1L)
            endDecoded = reached >= 0
            return if (reached >= 0) reached - labelSlide else fallback
        }

        /**
         * A counted run has reached a chunk that was decoded earlier from some other starting point. If the two do
         * not join sample for sample, the older chunks were placed by a seek the decoder could not report exactly;
         * they are dropped and decoded again from here, so the record never keeps a seam.
         */
        private fun checkJoin(decoder: PcmDecoder, plan: CacheWindowPlanner, last: Int) {
            val head = heads[last + 1] ?: return
            val ahead = ShortArray(SNIP_FRAMES * 2)
            var filled = 0
            while (filled < SNIP_FRAMES) {
                val count = decoder.read(ahead, filled, SNIP_FRAMES - filled)
                if (count < 0) break
                filled += count
            }
            mustSeek = true
            if (filled == SNIP_FRAMES && difference(ahead, 0, head) <= JOIN_TOLERANCE) return
            seams.incrementAndGet()
            synchronized(plan) {
                var chunk = last + 1
                while (plan.isCached(chunk)) {
                    synchronized(engineLock) {
                        if (!isActiveGeneration()) return
                        engine.evictChunk(chunk)
                    }
                    plan.markEvicted(chunk)
                    heads.remove(chunk)
                    tails.remove(chunk)
                    evicted.incrementAndGet()
                    chunk++
                }
            }
        }

        /**
         * Decodes chunks [first]..[last] after a seek. A decoder's idea of where a seek landed can be off (an MP3
         * extractor without a seek table estimates; some round timestamps), so the run is decoded with room on
         * both sides and slid until it joins a cached neighbour exactly. With no cached neighbour there is nothing
         * to disagree with, and the decoder's own position stands.
         */
        private fun decodeAfterSeek(decoder: PcmDecoder, plan: CacheWindowPlanner, first: Int, last: Int, cursor: Int): Long {
            val start = first.toLong() * VinylMath.CHUNK_FRAMES
            val runEnd = (last + 1L) * VinylMath.CHUNK_FRAMES
            val reach = decoder.sampleRate / REACH_DIVISOR
            val from = (start - reach).coerceAtLeast(0)
            decoder.seekTo(from - decoder.sampleRate * PREROLL_MILLIS / 1000)
            seeks.incrementAndGet()
            mustSeek = true
            labelSlide = 0
            if (!decoder.skipTo(from)) return streamEnd(decoder, start)
            val room = (runEnd + reach + SNIP_FRAMES - from).toInt()
            if (span.size < room * 2) span = ShortArray(room * 2)
            // A sync point later than asked leaves a gap the decoder cannot supply; it is silence, never stale data.
            var filled = (decoder.position() - from).coerceIn(0, room.toLong()).toInt()
            span.fill(0, 0, filled * 2)
            var ended = false
            fun readTo(target: Int) {
                while (filled < target && !ended && running.get()) {
                    val count = decoder.read(span, filled, target - filled)
                    if (count < 0) ended = true else filled += count
                }
            }
            // Frame f of the record is at span index f - from + slide.
            val next = heads[last + 1]
            val previous = tails[first - 1]
            val slide: Int
            if (next != null) {
                // Filling in behind cached audio: the far end of the run is what has to join.
                readTo(room)
                slide = slideOnto(next, (runEnd - from).toInt(), filled, reach)
            } else {
                // Running on from cached audio, or nothing nearby at all: place the start, then read just to the
                // end of the run so the decoder can carry straight on into the next one.
                val body = (runEnd - from).toInt()
                if (previous != null) {
                    readTo(minOf(room, (start - from).toInt() + reach + SNIP_FRAMES))
                    slide = slideOnto(previous, (start - SNIP_FRAMES - from).toInt(), filled, reach)
                } else {
                    slide = 0
                }
                readTo(body + slide)
                if (filled == body + slide && !ended) { mustSeek = false; labelSlide = slide }
            }
            if (!running.get()) return -1
            for (chunk in first..last) {
                val index = (chunk.toLong() * VinylMath.CHUNK_FRAMES - from).toInt() + slide
                val skip = (-index).coerceIn(0, VinylMath.CHUNK_FRAMES)
                val frames = (filled - index).coerceIn(0, VinylMath.CHUNK_FRAMES)
                if (frames <= skip) break
                staging.fill(0, 0, skip * 2)
                System.arraycopy(span, (index + skip) * 2, staging, skip * 2, (frames - skip) * 2)
                store(plan, chunk, frames, cursor)
            }
            if (!ended) return -1
            endDecoded = true
            return from + filled - slide
        }

        /**
         * How far the decoded span has to slide for [snippet] to sit at [expected]: the smallest slide within
         * [reach] at which it matches, or 0 when it matches nowhere (then the decoder's own position stands).
         */
        private fun slideOnto(snippet: ShortArray, expected: Int, filled: Int, reach: Int): Int {
            var best = 0
            var bestDifference = Long.MAX_VALUE
            for (distance in 0..reach) {
                for (slide in if (distance == 0) intArrayOf(0) else intArrayOf(distance, -distance)) {
                    val index = expected + slide
                    if (index < 0 || index + SNIP_FRAMES > filled) continue
                    val found = difference(span, index, snippet)
                    if (found < bestDifference) { bestDifference = found; best = slide }
                }
                if (bestDifference == 0L) break
            }
            if (bestDifference > JOIN_TOLERANCE) { unjoined.incrementAndGet(); return 0 }
            joined.incrementAndGet()
            if (best != 0) slid.incrementAndGet()
            return best
        }

        /** Summed absolute difference between [snippet] and the same many frames of [source] from frame [index]. */
        private fun difference(source: ShortArray, index: Int, snippet: ShortArray): Long {
            var sum = 0L
            for (i in snippet.indices) sum += kotlin.math.abs(source[index * 2 + i] - snippet[i])
            return sum
        }

        private fun store(plan: CacheWindowPlanner, chunk: Int, frames: Int, cursor: Int) {
            synchronized(plan) {
                if (!isActiveGeneration() || plan.isCached(chunk) || chunk >= plan.chunkCount) return
                val victim = plan.victim(cursor, direction, chunk)
                val wrote = synchronized(engineLock) {
                    if (!isActiveGeneration()) return
                    engine.writeChunk(chunk, staging, frames, victim)
                }
                if (wrote) {
                    if (victim >= 0) {
                        plan.markEvicted(victim)
                        heads.remove(victim)
                        tails.remove(victim)
                        evicted.incrementAndGet()
                    }
                    plan.markCached(chunk)
                    if (frames >= SNIP_FRAMES) heads[chunk] = staging.copyOfRange(0, SNIP_FRAMES * 2)
                    if (frames == VinylMath.CHUNK_FRAMES) tails[chunk] = staging.copyOfRange((frames - SNIP_FRAMES) * 2, frames * 2)
                    decoded.incrementAndGet()
                }
            }
        }
    }

    private companion object {
        const val IDLE_MILLIS = 15L
        const val CLOSE_FAST_JOIN_MS = 120L
        const val RETIRE_JOIN_MS = 30_000L
        const val FORWARD_RUN = 8
        const val REVERSE_RUN = 4
        const val PREROLL_MILLIS = 200
        const val SLACK_SECONDS = 2
        const val SNIP_FRAMES = 256
        /** A quarter of a second either way: more than any seek was seen to miss by. */
        const val REACH_DIVISOR = 4
        /** Mean difference of 24 per sample: far above a lossy decoder's rounding, far below different audio. */
        const val JOIN_TOLERANCE = SNIP_FRAMES * 2 * 24L
    }
}
