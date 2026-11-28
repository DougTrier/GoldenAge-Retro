/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import com.goldenageretro.persistence.ProviderNetworkScope
import com.goldenageretro.security.http.Channel
import com.goldenageretro.security.http.DestinationResult
import com.goldenageretro.security.http.HostResolver
import com.goldenageretro.security.http.HttpsTarget
import com.goldenageretro.security.http.ProviderDestination
import com.goldenageretro.security.http.TlsConnector

/** A stream destination's address, checked before any connection (CAP-13). */
internal class RtmpUrl private constructor(val secure: Boolean, val host: String, val port: Int, val app: String) {
    val tcUrl: String get() = "${if (secure) "rtmps" else "rtmp"}://$host${if (port == (if (secure) 443 else 1935)) "" else ":$port"}/$app"
    override fun toString() = tcUrl

    companion object {
        private val HOST = Regex("[A-Za-z0-9.-]{1,253}")
        private val APP = Regex("[A-Za-z0-9._~/-]{1,256}")

        /**
         * Only rtmps:// with a host, an optional port and an application path; no user information. Plain rtmp:// is
         * refused (decided October 13): it would send the stream key unencrypted, and every guided service offers RTMPS.
         */
        fun parse(text: String): RtmpUrl? {
            val trimmed = text.trim()
            if (trimmed.length > 512 || trimmed.any { it.isISOControl() || it.isWhitespace() }) return null
            if (!trimmed.startsWith("rtmps://", ignoreCase = true)) return null
            val secure = true
            val rest = trimmed.substringAfter("://")
            if ('@' in rest || '?' in rest || '#' in rest) return null
            val authority = rest.substringBefore('/')
            val app = rest.substringAfter('/', "").trimEnd('/')
            val host = authority.substringBefore(':').lowercase()
            val port = authority.substringAfter(':', "").let { if (it.isEmpty()) (if (secure) 443 else 1935) else it.toIntOrNull() ?: return null }
            if (!HOST.matches(host) || port !in 1..65535 || !APP.matches(app) || ".." in app) return null
            return RtmpUrl(secure, host, port, app)
        }
    }
}

/** How a destination is doing, said as it is (CAP-09, CAP-10). */
internal enum class StreamStatus { Connecting, Live, Failed, Refused, Ended }

/**
 * An RTMP or RTMPS publisher built in the project (IMP-24.02; no streaming SDK, CAP-15): the handshake, chunked messages,
 * AMF0 connect, createStream and publish with the person's stream key, then FLV-tagged H.264 and AAC from the shared
 * encoder. RTMPS only, through the reviewed TLS connector to a checked public address (CAP-13, INV-242). Writes go through a bounded queue on their own thread; when it is full, video frames that are not
 * key frames are dropped rather than slowing the game or another destination (CAP-10, CAP-17). The key is held only in
 * memory for the publish command and never logged or shown.
 */
internal class RtmpPublisher(private val url: RtmpUrl, key: String, private val onStatus: (StreamStatus) -> Unit) {
    private var streamKey: String? = key
    private val queue = ArrayBlockingQueue<ByteArray>(QUEUE)
    private val running = AtomicBoolean(true)
    private var channel: Channel? = null
    private var chunks: RtmpChunkWriter? = null
    // Pings are answered and windows acknowledged through the same writer the media uses (baseline 1096).
    private val reader = RtmpChunkReader({ received ->
        send(CS_CONTROL, 3, 0, 0, ByteBuffer.allocate(4).putInt(received.toInt()).array())
    })
    private var streamId = 0
    private var startMs = -1L
    private var writer: Thread? = null
    @Volatile var status = StreamStatus.Connecting
        private set

    fun start() {
        writer = Thread({ run() }, "goldenage-rtmp").apply { isDaemon = true; start() }
    }

    fun stop() {
        running.set(false)
        writer?.interrupt()
        runCatching { channel?.close() }
    }

    /** The codec configuration (SPS and PPS for video, AudioSpecificConfig for audio) and media, as FLV tag bodies. */
    fun videoConfig(sps: ByteArray, pps: ByteArray) = offer(VIDEO, 0, flvAvcConfig(sps, pps), key = true)
    fun audioConfig(asc: ByteArray) = offer(AUDIO, 0, byteArrayOf(0xAF.toByte(), 0) + asc, key = true)

    fun video(annexB: ByteArray, ptsUs: Long, keyFrame: Boolean) {
        val nalus = avcc(annexB)
        if (nalus.isEmpty()) return
        val body = ByteArrayOutputStream(nalus.size + 5)
        body.write(if (keyFrame) 0x17 else 0x27); body.write(1); body.write(0); body.write(0); body.write(0)
        body.write(nalus)
        offer(VIDEO, ptsUs, body.toByteArray(), keyFrame)
    }

    fun audio(aac: ByteArray, ptsUs: Long) = offer(AUDIO, ptsUs, byteArrayOf(0xAF.toByte(), 1) + aac, key = false)

    private fun offer(type: Int, ptsUs: Long, body: ByteArray, key: Boolean) {
        if (!running.get() || status == StreamStatus.Failed || status == StreamStatus.Refused) return
        val ms = if (ptsUs == 0L) 0L else {
            if (startMs < 0) startMs = ptsUs / 1000
            (ptsUs / 1000 - startMs).coerceAtLeast(0)
        }
        val message = frame(type, ms.toInt(), body)
        if (!queue.offer(message)) {
            if (!key) return // A full queue drops this frame; the game and the other destinations are not held.
            queue.poll(); queue.offer(message)
        }
    }

    private fun frame(type: Int, ms: Int, body: ByteArray): ByteArray =
        ByteBuffer.allocate(9 + body.size).put(type.toByte()).putInt(ms).putInt(body.size).put(body).array()

    private fun run() {
        // Below the game, as capture's own threads are: the game keeps priority over a stream (CAP-17, baseline 1098).
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
        try {
            connect()
            status = StreamStatus.Live; onStatus(status)
            while (running.get()) {
                val next = queue.poll(250, TimeUnit.MILLISECONDS) ?: continue
                val buffer = ByteBuffer.wrap(next)
                val type = buffer.get().toInt(); val ms = buffer.int; val length = buffer.int
                val body = ByteArray(length).also { buffer.get(it) }
                send(if (type == VIDEO) CS_VIDEO else CS_AUDIO, type, ms, streamId, body)
            }
            runCatching { command(CS_COMMAND, streamId, "deleteStream", 0.0, null, streamId.toDouble()) }
            // A failure the reader saw while this loop ended stays a failure (CAP-09, baseline 1096).
            status = endedStatus(status); onStatus(status)
        } catch (_: RefusedException) {
            status = StreamStatus.Refused; onStatus(status)
        } catch (_: Exception) {
            status = if (running.get()) StreamStatus.Failed else endedStatus(status); onStatus(status)
        } catch (_: VirtualMachineError) {
            // Running out of memory or stack on this thread fails this destination, never the launcher (baseline 1096).
            status = StreamStatus.Failed; onStatus(status)
        } finally {
            streamKey = null
            runCatching { channel?.close() }
        }
    }

    private class RefusedException : IOException("refused")

    private fun connect() {
        // Only a public internet address, judged once and connected to directly (INV-112), through the reviewed TLS
        // connector: TLS 1.2 or 1.3 with the host name checked (INV-242). A failure never falls back to plain RTMP.
        val address = (ProviderDestination.authorize(url.host, ProviderNetworkScope.PublicInternet, HostResolver.Platform)
            as? DestinationResult.Allowed)?.addresses?.firstOrNull() ?: throw RefusedException()
        val target = HttpsTarget.parse("https://${url.host}:${url.port}/") ?: throw RefusedException()
        // One overall deadline for connecting, however slowly the server answers (baseline 1096).
        reader.deadline = System.nanoTime() + CONNECT_DEADLINE_NS
        val opened = TlsConnector.open(address, target, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS)
        channel = opened
        val input = BufferedInputStream(opened.input)
        val out = BufferedOutputStream(opened.output)
        chunks = RtmpChunkWriter(out)
        handshake(input, out)
        setChunkSize(4096)
        command(CS_COMMAND, 0, "connect", 1.0, mapOf("app" to url.app, "type" to "nonprivate",
            "flashVer" to "FMLE/3.0 (compatible; GoldenageRetro)", "tcUrl" to url.tcUrl))
        await(input, "_result", 1.0)
        val key = streamKey ?: throw IOException("no key")
        command(CS_COMMAND, 0, "releaseStream", 2.0, null, key)
        command(CS_COMMAND, 0, "FCPublish", 3.0, null, key)
        command(CS_COMMAND, 0, "createStream", 4.0, null)
        streamId = (await(input, "_result", 4.0).getOrNull(3) as? Double)?.toInt() ?: 1
        command(CS_COMMAND, streamId, "publish", 5.0, null, key, "live")
        awaitStatus(input)
        // Live, a quiet server is normal: YouTube sends next to nothing back, and the connecting read timeout ended the
        // stream after 15 s as "Connection lost" (INV-762, the Thor, 2026-11-03). Stop or a server close still ends it.
        opened.readTimeout(LIVE_READ_TIMEOUT_MS)
        reader.deadline = null
        streamKey = null
        Thread({ drainServer(input) }, "goldenage-rtmp-read").apply { isDaemon = true; start() }
    }

    private fun handshake(input: InputStream, out: OutputStream) {
        val c1 = ByteArray(HANDSHAKE).also { SecureRandom().nextBytes(it); for (i in 0 until 8) it[i] = 0 }
        out.write(3); out.write(c1); out.flush()
        if (reader.read(input) != 3) throw IOException("version")
        val s1 = reader.readFully(input, HANDSHAKE)
        reader.readFully(input, HANDSHAKE)
        out.write(s1); out.flush()
    }

    private fun setChunkSize(size: Int) {
        send(CS_CONTROL, 1, 0, 0, ByteBuffer.allocate(4).putInt(size).array())
        chunks?.chunkSize = size
    }

    private fun command(cs: Int, stream: Int, name: String, txn: Double, obj: Map<String, Any>?, vararg args: Any) {
        val body = ByteArrayOutputStream()
        Amf0.write(body, name); Amf0.write(body, txn)
        if (obj != null) Amf0.write(body, obj) else Amf0.writeNull(body)
        args.forEach { Amf0.write(body, it) }
        send(cs, 20, 0, stream, body.toByteArray())
    }

    /** One whole message, through the one writer the media and the reader's answers share (baseline 1096). */
    private fun send(cs: Int, type: Int, ms: Int, stream: Int, body: ByteArray) =
        (chunks ?: throw IOException("closed")).send(cs, type, ms, stream, body)

    /** Reads server messages until the AMF0 command [name] with [txn] arrives; an _error or close refuses (CAP-09). */
    private fun await(input: InputStream, name: String, txn: Double): List<Any?> {
        repeat(MAX_MESSAGES) {
            val (type, body) = readMessage(input)
            if (type == 20) {
                val values = Amf0.readAll(body)
                if (values.getOrNull(0) == "_error") throw RefusedException()
                if (values.getOrNull(0) == name && values.getOrNull(1) == txn) return values
            }
        }
        throw IOException("no answer")
    }

    private fun awaitStatus(input: InputStream) {
        repeat(MAX_MESSAGES) {
            val (type, body) = readMessage(input)
            if (type == 20) {
                val values = Amf0.readAll(body)
                val info = values.getOrNull(3) as? Map<*, *>
                val code = info?.get("code") as? String
                if (values.getOrNull(0) == "onStatus" && code != null) {
                    if (code == "NetStream.Publish.Start") return
                    if (code.contains("Rejected") || code.contains("Failed") || code.contains("BadName")) throw RefusedException()
                }
            }
        }
        throw IOException("no publish answer")
    }

    /** After publishing: answers pings and acknowledgements until the stream ends; a closed server fails the stream. */
    private fun drainServer(input: InputStream) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
        try {
            while (running.get()) {
                val (type, body) = readMessage(input)
                if (type == 4 && body.size >= 6 && body[1].toInt() == 6) {
                    send(CS_CONTROL, 4, 0, 0, byteArrayOf(0, 7) + body.copyOfRange(2, 6))
                }
            }
        } catch (_: Exception) {
            if (running.get()) { status = StreamStatus.Failed; onStatus(status); running.set(false) }
        } catch (_: VirtualMachineError) {
            if (running.get()) { status = StreamStatus.Failed; onStatus(status); running.set(false) }
        }
    }

    /** One whole message from the server, within the reader's bounds (baseline 1096). */
    private fun readMessage(input: InputStream): Pair<Int, ByteArray> = reader.next(input)

    private companion object {
        const val HANDSHAKE = 1536
        const val VIDEO = 9
        const val AUDIO = 8
        const val CS_CONTROL = 2
        const val CS_COMMAND = 3
        const val CS_AUDIO = 4
        const val CS_VIDEO = 6
        /** About three seconds of a 6 Mbit/s stream in frames; beyond it, frames are dropped, never waited for. */
        const val QUEUE = 240
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 15_000
        /** No read limit once live (INV-762). */
        const val LIVE_READ_TIMEOUT_MS = 0
        const val MAX_MESSAGES = 64
        /** Connecting, from the socket to the server's answer to publish, however slowly it trickles in. */
        const val CONNECT_DEADLINE_NS = 30_000_000_000L

        /** The FLV AVC sequence header: an AVCDecoderConfigurationRecord from the encoder's SPS and PPS. */
        fun flvAvcConfig(spsAnnexB: ByteArray, ppsAnnexB: ByteArray): ByteArray {
            val sps = stripStart(spsAnnexB); val pps = stripStart(ppsAnnexB)
            val out = ByteArrayOutputStream()
            out.write(0x17); out.write(0); out.write(0); out.write(0); out.write(0)
            out.write(1); out.write(sps[1].toInt()); out.write(sps[2].toInt()); out.write(sps[3].toInt()); out.write(0xFF)
            out.write(0xE1); out.write(sps.size shr 8); out.write(sps.size); out.write(sps)
            out.write(1); out.write(pps.size shr 8); out.write(pps.size); out.write(pps)
            return out.toByteArray()
        }

        private fun stripStart(nal: ByteArray): ByteArray = when {
            nal.size > 4 && nal[0].toInt() == 0 && nal[1].toInt() == 0 && nal[2].toInt() == 0 && nal[3].toInt() == 1 -> nal.copyOfRange(4, nal.size)
            nal.size > 3 && nal[0].toInt() == 0 && nal[1].toInt() == 0 && nal[2].toInt() == 1 -> nal.copyOfRange(3, nal.size)
            else -> nal
        }

        /** Annex-B NAL units as AVCC: each one length-prefixed, parameter sets left out (they travel in the header). */
        fun avcc(annexB: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(annexB.size + 16)
            val starts = ArrayList<Int>()
            var i = 0
            while (i + 3 <= annexB.size) {
                if (annexB[i].toInt() == 0 && annexB[i + 1].toInt() == 0 &&
                    (annexB[i + 2].toInt() == 1 || (i + 4 <= annexB.size && annexB[i + 2].toInt() == 0 && annexB[i + 3].toInt() == 1))) {
                    val skip = if (annexB[i + 2].toInt() == 1) 3 else 4
                    starts += i + skip; i += skip
                } else i++
            }
            if (starts.isEmpty()) starts += 0
            for ((n, start) in starts.withIndex()) {
                var end = if (n + 1 < starts.size) starts[n + 1] else annexB.size
                if (n + 1 < starts.size) { end -= 3; if (end > start && annexB[end - 1].toInt() == 0) end-- }
                if (end <= start) continue
                val type = annexB[start].toInt() and 0x1F
                if (type == 7 || type == 8) continue
                val len = end - start
                out.write(len shr 24); out.write(len shr 16); out.write(len shr 8); out.write(len)
                out.write(annexB, start, len)
            }
            return out.toByteArray()
        }
    }
}

/** The AMF0 values RTMP's commands use: numbers, booleans, strings, null and objects. */
internal object Amf0 {
    fun write(out: ByteArrayOutputStream, value: Any?) {
        when (value) {
            null -> writeNull(out)
            is Double -> { out.write(0); out.write(ByteBuffer.allocate(8).putDouble(value).array()) }
            is Int -> write(out, value.toDouble())
            is Boolean -> { out.write(1); out.write(if (value) 1 else 0) }
            is String -> { out.write(2); val b = value.toByteArray(Charsets.UTF_8); out.write(b.size shr 8); out.write(b.size); out.write(b) }
            is Map<*, *> -> {
                out.write(3)
                for ((k, v) in value) { val b = k.toString().toByteArray(Charsets.UTF_8); out.write(b.size shr 8); out.write(b.size); out.write(b); write(out, v) }
                out.write(0); out.write(0); out.write(9)
            }
            else -> throw IllegalArgumentException("AMF0 type")
        }
    }

    fun writeNull(out: ByteArrayOutputStream) = out.write(5)

    /** Every value in [body]; parsing stops at anything it does not know, never past the body. */
    fun readAll(body: ByteArray): List<Any?> {
        val buffer = ByteBuffer.wrap(body)
        val values = ArrayList<Any?>()
        while (buffer.hasRemaining() && values.size < 16) values += read(buffer, 0) ?: break
        return values
    }

    private fun read(buffer: ByteBuffer, depth: Int): Any? {
        if (!buffer.hasRemaining() || depth > 8) return null
        val marker = buffer.get().toInt()
        return when (marker) {
            0 -> if (buffer.remaining() >= 8) buffer.double else null
            1 -> if (buffer.hasRemaining()) buffer.get().toInt() != 0 else null
            2 -> string(buffer)
            3, 8 -> {
                // An ECMA array carries a count first; its entries end the same way an object's do.
                if (marker == 8) { if (buffer.remaining() < 4) return null; buffer.int }
                val map = LinkedHashMap<String, Any?>()
                while (buffer.remaining() >= 3) {
                    val key = string(buffer) ?: return map
                    if (key.isEmpty() && buffer.hasRemaining()) { buffer.get(); return map }
                    map[key] = read(buffer, depth + 1)
                    if (map.size > 64) return map
                }
                map
            }
            5, 6 -> Unit
            else -> null
        }
    }

    private fun string(buffer: ByteBuffer): String? {
        if (buffer.remaining() < 2) return null
        val n = buffer.short.toInt() and 0xFFFF
        if (buffer.remaining() < n) return null
        return ByteArray(n).also { buffer.get(it) }.toString(Charsets.UTF_8)
    }
}
