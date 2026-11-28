/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.meet

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.URI
import java.security.MessageDigest

/** Strict bounded protocol parsing; no sockets, identity generation, permissive TLS or application authorization. */
object SyncthingRelayWire {
    private const val MAGIC = -1636189120 // 0x9e79bc40
    private const val MAX_FRAME = 4096
    data class Message(val type: Int, val body: ByteArray)
    data class Invitation(val key: ByteArray, val server: Boolean)
    data class Endpoint(val host: String, val port: Int, val pin: String) {
        val address: ByteArray get() = host.split('.').map(String::toInt).map(Int::toByte).toByteArray()
    }

    fun read(stream: InputStream): Message {
        val input = DataInputStream(stream)
        require(input.readInt() == MAGIC) { "relay magic" }
        val type = input.readInt()
        val size = input.readInt()
        require(type in 0..7 && size in 0..MAX_FRAME) { "relay header bounds" }
        require(type !in setOf(0, 1, 2, 7) || size == 0) { "unexpected relay body" }
        return Message(type, ByteArray(size).also(input::readFully))
    }

    fun write(stream: OutputStream, type: Int, body: ByteArray = byteArrayOf()) {
        require(type in 0..7 && body.size <= MAX_FRAME)
        DataOutputStream(stream).apply { writeInt(MAGIC); writeInt(type); writeInt(body.size); write(body); flush() }
    }

    /** One bounded permanent-control exchange. The socket owner supplies I/O and whole-round deadlines. */
    fun controlRound(input: InputStream, output: OutputStream) {
        write(output, 0)
        repeat(8) {
            when (read(input).type) {
                0 -> write(output, 1)
                1 -> return
                else -> throw IllegalArgumentException("unexpected permanent relay control message")
            }
        }
        throw IllegalArgumentException("permanent relay control ping flood")
    }

    fun vector(bytes: ByteArray): ByteArray = ByteArrayOutputStream().also { output ->
        require(bytes.size <= 32)
        DataOutputStream(output).apply { writeInt(bytes.size); write(bytes); repeat((-bytes.size) and 3) { writeByte(0) } }
    }.toByteArray()

    private fun blob(input: DataInputStream, maximum: Int): ByteArray {
        val size = input.readInt()
        require(size in 0..maximum) { "relay field bounds" }
        val data = ByteArray(size).also(input::readFully)
        repeat((-size) and 3) { require(input.readUnsignedByte() == 0) { "relay field padding" } }
        return data
    }

    fun success(message: Message) {
        require(message.type == 4) { "relay response missing" }
        val input = DataInputStream(ByteArrayInputStream(message.body))
        val code = input.readInt()
        blob(input, 1024)
        require(input.available() == 0) { "relay response trailing=${input.available()}" }
        require(code == 0) { "relay refused code=$code" }
    }

    fun invitation(message: Message, peer: ByteArray, endpoint: Endpoint): Invitation {
        require(message.type == 6 && peer.size == 32)
        val input = DataInputStream(ByteArrayInputStream(message.body))
        val from = blob(input, 32)
        val key = blob(input, 32)
        val address = blob(input, 32)
        val port = input.readInt()
        val server = input.readInt()
        require(input.available() == 0 && from.size == 32 && MessageDigest.isEqual(from, peer)) { "wrong relay peer" }
        require(key.size == 32 && key.any { it != 0.toByte() }) { "relay session key" }
        require(port == endpoint.port && server in 0..1) { "relay invitation port or role" }
        require(address.isEmpty() || address.all { it == 0.toByte() } || address.contentEquals(endpoint.address)) { "relay invitation redirect" }
        return Invitation(key, server == 1)
    }

    /** Public IPv4 literals only: no DNS rebinding, local-service probing, alternate schemes or credentials. */
    fun endpoint(host: String, port: Int, pin: String): Endpoint? {
        if (port !in 1..65535 || pin.length != 64 || pin.any { it !in "0123456789abcdef" }) return null
        val parts = host.split('.')
        if (parts.size != 4 || parts.any { it.isEmpty() || it.length > 3 || (it.length > 1 && it[0] == '0') ||
                it.any { c -> c !in '0'..'9' } || it.toIntOrNull() !in 0..255 }) return null
        val n = parts.map(String::toInt)
        if (n[0] in setOf(0, 10, 127) || n[0] >= 224 || (n[0] == 100 && n[1] in 64..127) ||
            (n[0] == 169 && n[1] == 254) || (n[0] == 172 && n[1] in 16..31) ||
            (n[0] == 192 && (n[1] == 168 || n[1] == 0 || (n[1] == 88 && n[2] == 99))) ||
            (n[0] == 198 && (n[1] in 18..19 || (n[1] == 51 && n[2] == 100))) ||
            (n[0] == 203 && n[1] == 0 && n[2] == 113)) return null
        val address = InetAddress.getByAddress(n.map(Int::toByte).toByteArray())
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) return null
        return Endpoint(host, port, pin)
    }

    fun endpoint(uri: URI): Endpoint? = runCatching {
        require(uri.scheme == "relay" && uri.rawUserInfo == null && uri.rawFragment == null && uri.rawPath in listOf("", "/"))
        val query = uri.rawQuery ?: return null
        val ids = query.split('&').filter { it.startsWith("id=") }
        require(ids.size == 1)
        endpoint(uri.host ?: return null, uri.port, hex(deviceId(ids.single().removePrefix("id="))))
    }.getOrNull()

    fun deviceId(value: String): ByteArray {
        val raw = value.replace("-", "")
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        require(raw.length == 56 && raw.all { it in alphabet })
        val payload = StringBuilder()
        for (start in 0 until 56 step 14) {
            var total = 0
            var factor = 1
            for (index in start until start + 13) {
                val digit = alphabet.indexOf(raw[index]) * factor
                total += digit / 32 + digit % 32
                factor = 3 - factor
                payload.append(raw[index])
            }
            require(raw[start + 13] == alphabet[(32 - total % 32) % 32]) { "relay ID checksum" }
        }
        val output = ByteArrayOutputStream(32)
        var bits = 0
        var accumulator = 0
        for (char in payload.toString()) {
            accumulator = (accumulator shl 5) or alphabet.indexOf(char)
            bits += 5
            if (bits >= 8) { bits -= 8; output.write((accumulator ushr bits) and 255) }
        }
        require(output.size() == 32 && (accumulator and ((1 shl bits) - 1)) == 0)
        return output.toByteArray()
    }

    /** The short API is a random sample; only /endpoint/full may establish independent membership. */
    fun catalog(bytes: ByteArray, full: Boolean = false): List<Endpoint> {
        return PublicRelayDirectory(bytes, full).read()
            .mapNotNull { value -> runCatching { endpoint(URI(value)) }.getOrNull() }.distinct()
            .sortedWith(compareBy<Endpoint> { it.port != 443 }.thenBy { it.host }.thenBy { it.port })
    }

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
    fun unhex(text: String): ByteArray {
        require(text.length == 64 && text.all { it in "0123456789abcdef" })
        return ByteArray(32) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
