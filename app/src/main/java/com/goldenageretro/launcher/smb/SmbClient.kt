/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.smb

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom

/** Why a share could not be used, in words the person can act on; never a password or a server's raw text. */
internal enum class SmbProblem { Unreachable, TimedOut, SignInRefused, NoSuchShare, AccessDenied, NotFound, NotAFolder,
    NeedsSmb3Encryption, Tampered, Malformed, Closed, NotLocal }

internal class SmbFailure(val problem: SmbProblem, detail: String? = null, cause: Throwable? = null) :
    IOException(problem.name + (detail?.let { ": $it" } ?: ""), cause)

/** One entry of a folder listing; [name] is a plain name (INV-824). */
internal class SmbEntry(val name: String, val directory: Boolean, val size: Long, val modifiedMillis: Long)

/** What a successful open told us about a file or folder. */
internal class SmbStat(val directory: Boolean, val size: Long, val modifiedMillis: Long)

/**
 * A read-only SMB 3.1.1 client for one share (INV-822): SMB 3.1.1 only, signed in with NTLMv2 (INV-823), and every
 * message after sign-in sealed with AES-128-GCM. There is no SMB1, SMB 2 or SMB 3.0 fallback, no guest or anonymous
 * session, and no unencrypted reply is accepted once signed in. The sign-in's last reply must carry a valid AES-CMAC
 * signature over keys bound to the pre-authentication hash of everything said before it, so a changed dialect, a
 * dropped cipher or a stripped flag on the way is caught. One request is in flight at a time; callers serialize.
 */
internal class SmbClient private constructor(private val socket: Socket, private val host: String) : Closeable {
    private val input = DataInputStream(socket.getInputStream().buffered())
    private val output: OutputStream = socket.getOutputStream().buffered()
    private val random = SecureRandom()
    private var messageId = 0L
    private var credits = 1
    private var sessionId = 0L
    private var treeId = 0L
    private var encryptKey: ByteArray? = null
    private var decryptKey: ByteArray? = null
    private val noncePrefix = ByteArray(4).also(random::nextBytes)
    private var nonceCounter = 0L
    private var maxRead = 65536
    private var largeMtu = false
    @Volatile private var closed = false

    val isOpen: Boolean get() = !closed && !socket.isClosed

    // ---- connection and sign-in ----

    private fun negotiate(): ByteArray {
        val salt = ByteArray(32).also(random::nextBytes)
        val guid = ByteArray(16).also(random::nextBytes)
        val preauth = SmbWriter().u16(1).u16(32).u16(HASH_SHA512).bytes(salt).done()
        val ciphers = SmbWriter().u16(1).u16(CIPHER_AES128_GCM).done()
        val body = SmbWriter().u16(36).u16(1).u16(SIGNING_ENABLED).u16(0).u32(CAP_LARGE_MTU or CAP_ENCRYPTION).bytes(guid)
        val contextOffset = HEADER + 36 + 2 // header, fixed body, one dialect
        val padded = (contextOffset + 7) / 8 * 8
        body.u32(padded.toLong()).u16(2).u16(0).u16(DIALECT_311).zeros(padded - contextOffset)
        body.u16(CONTEXT_PREAUTH).u16(preauth.size).u32(0).bytes(preauth).padTo(8)
        body.u16(CONTEXT_ENCRYPTION).u16(ciphers.size).u32(0).bytes(ciphers)
        val request = header(CMD_NEGOTIATE, 0, 0).bytes(body.done()).done()
        var hash = SmbCrypto.preauth(ByteArray(64), request)
        send(request)
        val reply = receiveRaw()
        val r = SmbReader(reply)
        checkHeader(r, CMD_NEGOTIATE)
        if (r.u32(8) != STATUS_SUCCESS) throw SmbFailure(SmbProblem.NeedsSmb3Encryption, "negotiate refused")
        val b = r.sub(HEADER, r.size - HEADER)
        if (b.u16(0) != 65) throw SmbMalformed("negotiate size")
        if (b.u16(4) != DIALECT_311) throw SmbFailure(SmbProblem.NeedsSmb3Encryption, "dialect ${Integer.toHexString(b.u16(4))}")
        val contexts = b.u16(6)
        val capabilities = b.u32(24)
        largeMtu = capabilities and CAP_LARGE_MTU != 0L
        maxRead = b.bounded(b.u32(32), 8 * 1024 * 1024, "max read").coerceIn(4096, MAX_READ)
        var at = b.bounded(b.u32(60), r.size, "context offset") - HEADER
        var sawPreauth = false
        var cipher = 0
        repeat(b.bounded(contexts.toLong(), 16, "context count")) {
            at = (at + 7) / 8 * 8
            val type = b.u16(at); val length = b.u16(at + 2)
            val data = b.sub(at + 8, length)
            when (type) {
                CONTEXT_PREAUTH -> { if (data.u16(0) != 1 || data.u16(4) != HASH_SHA512) throw SmbMalformed("preauth"); sawPreauth = true }
                CONTEXT_ENCRYPTION -> { if (data.u16(0) != 1) throw SmbMalformed("cipher count"); cipher = data.u16(2) }
            }
            at += 8 + length
        }
        if (!sawPreauth) throw SmbMalformed("no preauth context")
        if (cipher != CIPHER_AES128_GCM) throw SmbFailure(SmbProblem.NeedsSmb3Encryption, "cipher $cipher")
        hash = SmbCrypto.preauth(hash, reply)
        return hash
    }

    private fun signIn(connectionHash: ByteArray, user: String, domain: String, password: String) {
        val negotiate = Ntlm.negotiate()
        var hash = connectionHash
        val first = sessionSetup(negotiate)
        hash = SmbCrypto.preauth(hash, first)
        var reply = receiveRaw()
        var r = SmbReader(reply)
        checkHeader(r, CMD_SESSION_SETUP)
        when (val status = r.u32(8)) {
            STATUS_MORE_PROCESSING -> Unit
            STATUS_LOGON_FAILURE, STATUS_ACCOUNT_RESTRICTION -> throw SmbFailure(SmbProblem.SignInRefused)
            else -> throw SmbFailure(SmbProblem.SignInRefused, "status ${java.lang.Long.toHexString(status)}")
        }
        sessionId = r.u64(40)
        hash = SmbCrypto.preauth(hash, reply)
        val challenge = Ntlm.challenge(securityBuffer(r))
        val auth = Ntlm.authenticate(negotiate, challenge, user, domain, password, random)
        val sessionKey = auth.sessionKey
        try {
            val second = sessionSetup(auth.message)
            hash = SmbCrypto.preauth(hash, second)
            reply = receiveRaw()
            r = SmbReader(reply)
            checkHeader(r, CMD_SESSION_SETUP)
            when (val status = r.u32(8)) {
                STATUS_SUCCESS -> Unit
                STATUS_LOGON_FAILURE, STATUS_ACCOUNT_RESTRICTION -> throw SmbFailure(SmbProblem.SignInRefused)
                else -> throw SmbFailure(SmbProblem.SignInRefused, "status ${java.lang.Long.toHexString(status)}")
            }
            val flags = r.u16(HEADER + 2)
            // A guest or anonymous session has no key of its own: nothing could be sealed (INV-822).
            if (flags and (SESSION_GUEST or SESSION_NULL) != 0) throw SmbFailure(SmbProblem.SignInRefused, "guest session")
            val signing = SmbCrypto.kdf(sessionKey, "SMBSigningKey\u0000", hash)
            try {
                if (r.u32(16) and FLAG_SIGNED == 0L) throw SmbFailure(SmbProblem.Tampered, "unsigned sign-in reply")
                val signature = r.copy(48, 16)
                val unsigned = reply.copyOf().also { java.util.Arrays.fill(it, 48, 64, 0) }
                if (!java.security.MessageDigest.isEqual(signature, SmbCrypto.aesCmac(signing, unsigned))) {
                    throw SmbFailure(SmbProblem.Tampered, "sign-in signature")
                }
            } finally { signing.fill(0) }
            encryptKey = SmbCrypto.kdf(sessionKey, "SMBC2SCipherKey\u0000", hash)
            decryptKey = SmbCrypto.kdf(sessionKey, "SMBS2CCipherKey\u0000", hash)
        } finally { sessionKey.fill(0) }
    }

    private fun sessionSetup(token: ByteArray): ByteArray {
        val message = header(CMD_SESSION_SETUP, 0, sessionId).u16(25).u8(0).u8(SIGNING_ENABLED).u32(0).u32(0)
            .u16(HEADER + 24).u16(token.size).u64(0).bytes(token).done()
        send(message)
        return message
    }

    private fun securityBuffer(r: SmbReader): ByteArray {
        val offset = r.u16(HEADER + 4); val length = r.u16(HEADER + 6)
        return r.copy(offset, length)
    }

    private fun treeConnect(share: String, pipe: Boolean = false) {
        val path = utf16("\\\\$host\\$share")
        val reply = call(header(CMD_TREE_CONNECT, 0, sessionId).u16(9).u16(0).u16(HEADER + 8).u16(path.size).bytes(path).done(),
            CMD_TREE_CONNECT)
        when (reply.u32(8)) {
            STATUS_SUCCESS -> Unit
            STATUS_BAD_NETWORK_NAME -> throw SmbFailure(SmbProblem.NoSuchShare)
            STATUS_ACCESS_DENIED -> throw SmbFailure(SmbProblem.AccessDenied)
            else -> throw SmbFailure(SmbProblem.NoSuchShare, "status ${java.lang.Long.toHexString(reply.u32(8))}")
        }
        if (reply.u8(HEADER + 2) != if (pipe) SHARE_PIPE else SHARE_DISK) throw SmbFailure(SmbProblem.NoSuchShare, "not a folder share")
        treeId = reply.u32(36)
    }

    // ---- files ----

    internal class Handle(val id: ByteArray, val stat: SmbStat)

    private fun open(path: String, directory: Boolean?, pipe: Boolean = false): Handle {
        val name = utf16(if (pipe) path else SmbPaths.wire(path))
        val options = when (directory) { true -> FILE_DIRECTORY; false -> FILE_NON_DIRECTORY; null -> 0 }
        // A pipe is read and written: the share list is a request and its reply. Files and folders are only read.
        val access = if (pipe) PIPE_ACCESS else READ_DATA or READ_EA or READ_ATTRIBUTES or READ_CONTROL or SYNCHRONIZE
        val body = SmbWriter().u16(57).u8(0).u8(0).u32(2).u64(0).u64(0)
            .u32(access).u32(0)
            .u32(SHARE_READ or SHARE_WRITE or SHARE_DELETE).u32(FILE_OPEN).u32(options.toLong())
            .u16(HEADER + 56).u16(name.size).u32(0).u32(0)
            .bytes(if (name.isEmpty()) ByteArray(8) else name)
        val reply = call(header(CMD_CREATE, 0, sessionId).bytes(body.done()).done(), CMD_CREATE)
        when (val status = reply.u32(8)) {
            STATUS_SUCCESS -> Unit
            STATUS_NOT_FOUND, STATUS_PATH_NOT_FOUND, STATUS_NO_SUCH_FILE -> throw SmbFailure(SmbProblem.NotFound)
            STATUS_ACCESS_DENIED -> throw SmbFailure(SmbProblem.AccessDenied)
            STATUS_NOT_A_DIRECTORY, STATUS_FILE_IS_A_DIRECTORY -> throw SmbFailure(SmbProblem.NotAFolder)
            else -> throw mapUnexpectedStatus("open", status)
        }
        val b = reply.sub(HEADER, reply.size - HEADER)
        if (b.u16(0) != 89) throw SmbMalformed("create size")
        val written = b.u64(24)
        val size = b.u64(48)
        val attributes = b.u32(56)
        if (size < 0) throw SmbMalformed("negative size")
        return Handle(b.copy(64, 16), SmbStat(attributes and ATTRIBUTE_DIRECTORY != 0L, size, windowsToMillis(written)))
    }

    private fun closeHandle(handle: Handle) {
        try { call(header(CMD_CLOSE, 0, sessionId).u16(24).u16(0).u32(0).bytes(handle.id).done(), CMD_CLOSE) }
        catch (failure: SmbFailure) { if (failure.problem != SmbProblem.Closed) throw failure }
    }

    fun stat(path: String): SmbStat = open(path, null).let { h -> try { h.stat } finally { closeHandle(h) } }

    /** Every entry of the folder at [path], at most [limit] of them; "." and ".." are left out. */
    fun list(path: String, limit: Int = 100_000): List<SmbEntry> {
        val handle = open(path, true)
        try {
            val entries = ArrayList<SmbEntry>()
            val pattern = utf16("*")
            var flags = RESTART_SCANS
            var pages = 0
            var rawEntries = 0
            val maxPages = maxOf(limit, 1024)
            while (true) {
                if (++pages > maxPages) throw SmbFailure(SmbProblem.Malformed, "folder listing exceeded page limit")
                val body = SmbWriter().u16(33).u8(FILE_DIRECTORY_INFORMATION).u8(flags).u32(0).bytes(handle.id)
                    .u16(HEADER + 32).u16(pattern.size).u32(LIST_BUFFER.toLong()).bytes(pattern)
                val reply = call(header(CMD_QUERY_DIRECTORY, 1, sessionId).bytes(body.done()).done(), CMD_QUERY_DIRECTORY)
                val status = reply.u32(8)
                if (status == STATUS_NO_MORE_FILES) break
                if (status != STATUS_SUCCESS) throw mapUnexpectedStatus("list", status)
                flags = 0
                val data = reply.sub(reply.u16(HEADER + 2), reply.bounded(reply.u32(HEADER + 4), LIST_BUFFER, "listing"))
                var at = 0
                while (true) {
                    if (++rawEntries > limit + 16) throw SmbFailure(SmbProblem.Malformed, "folder over $limit entries")
                    val next = data.u32(at)
                    val nameLength = data.bounded(data.u32(at + 60), 2048, "name length")
                    val name = data.utf16(at + 64, nameLength)
                    if (name != "." && name != "..") {
                        val attributes = data.u32(at + 56)
                        entries += SmbEntry(SmbPaths.plainName(name), attributes and ATTRIBUTE_DIRECTORY != 0L,
                            data.u64(at + 40).also { if (it < 0) throw SmbMalformed("negative size") },
                            windowsToMillis(data.u64(at + 24)))
                        if (entries.size > limit) throw SmbFailure(SmbProblem.Malformed, "folder over $limit entries")
                    }
                    if (next == 0L) break
                    // Each entry must move forward and stay aligned: a loop or a jump outside the reply ends it (INV-821).
                    at += validatedNextEntryOffset(next, nameLength, data.size - at)
                    if (at >= data.size) throw SmbMalformed("entry past the reply")
                }
            }
            return entries
        } finally { closeHandle(handle) }
    }

    /** A read-only open file: [read] fills from any offset, so it can back a seekable descriptor. */
    inner class OpenFile internal constructor(private val handle: Handle) : Closeable {
        val size: Long get() = handle.stat.size
        val modifiedMillis: Long get() = handle.stat.modifiedMillis

        /** Reads up to [length] bytes at [offset] into [target]; returns the count, 0 at the end of the file. */
        fun read(offset: Long, target: ByteArray, targetOffset: Int, length: Int): Int {
            if (offset >= size || length == 0) return 0
            val want = minOf(length.toLong(), size - offset, maxRead.toLong()).toInt()
            val charge = if (largeMtu) (want - 1) / 65536 + 1 else 1
            val body = SmbWriter().u16(49).u8(0x50).u8(0).u32(want).u64(offset).bytes(handle.id).u32(0).u32(0).u32(0)
                .u16(0).u16(0).u8(0)
            val reply = call(header(CMD_READ, charge, sessionId).bytes(body.done()).done(), CMD_READ)
            val status = reply.u32(8)
            if (status == STATUS_END_OF_FILE) return 0
            if (status != STATUS_SUCCESS) throw mapUnexpectedStatus("read", status)
            val count = reply.bounded(reply.u32(HEADER + 4), want, "read length")
            reply.copy(reply.u8(HEADER + 2), count).copyInto(target, targetOffset)
            return count
        }

        override fun close() = closeHandle(handle)
    }

    /**
     * The server's folder shares, read from its srvsvc pipe on an IPC$ connection (INV-825). Samba 4.16 and later start
     * their RPC helper on the first such request and can reset that first pipe (seen on Samba 4.19, status c000020d);
     * a pipe the server refuses is opened once more, after a short pause, before the failure stands.
     */
    fun listShares(): List<String> = try { listSharesOnce() } catch (failure: SmbFailure) {
        if (failure.problem != SmbProblem.NoSuchShare || !isOpen) throw failure
        Thread.sleep(PIPE_RETRY_MS)
        listSharesOnce()
    }

    private fun listSharesOnce(): List<String> {
        val pipe = open("srvsvc", null, pipe = true)
        try {
            SmbShareList.checkBindAck(transceive(pipe, SmbShareList.bind()))
            val out = java.io.ByteArrayOutputStream()
            val firstChunk = transceive(pipe, SmbShareList.request(host))
            out.write(firstChunk)
            val pdus = ArrayList<ByteArray>()
            var at = 0
            var reads = 0
            var bytes = out.toByteArray()
            while (true) {
                if (pdus.size >= MAX_SHARE_PDUS) throw SmbMalformed("too many share list fragments")
                var length = SmbShareList.pduLength(bytes, at)
                while (length == null || bytes.size - at < length) {
                    if (++reads > MAX_SHARE_READS) throw SmbMalformed("too many share list reads")
                    if (out.size() > MAX_SHARE_LIST) throw SmbMalformed("share list too long")
                    val chunk = readPipe(pipe)
                    if (chunk.isEmpty()) throw SmbMalformed("empty share pipe read")
                    out.write(chunk)
                    if (out.size() > MAX_SHARE_LIST) throw SmbMalformed("share list too long")
                    bytes = out.toByteArray()
                    length = SmbShareList.pduLength(bytes, at)
                }
                if (length < 24) throw SmbMalformed("fragment length")
                pdus += bytes.copyOfRange(at, at + length)
                if (SmbShareList.last(bytes, at)) break
                at += length
            }
            return SmbShareList.shares(SmbShareList.stub(pdus))
        } catch (malformed: SmbMalformed) { throw SmbFailure(SmbProblem.Malformed, malformed.message, malformed) }
        finally { closeHandle(pipe) }
    }

    /** One write and its reply on [pipe] (FSCTL_PIPE_TRANSCEIVE); more of the reply, when there is more, is read after. */
    private fun transceive(pipe: Handle, input: ByteArray): ByteArray {
        val body = SmbWriter().u16(57).u16(0).u32(FSCTL_PIPE_TRANSCEIVE).bytes(pipe.id).u32((HEADER + 56).toLong())
            .u32(input.size.toLong()).u32(0).u32(0).u32(0).u32(PIPE_CHUNK.toLong()).u32(1).u32(0).bytes(input)
        val reply = call(header(CMD_IOCTL, 1, sessionId).bytes(body.done()).done(), CMD_IOCTL)
        val status = reply.u32(8)
        if (status != STATUS_SUCCESS && status != STATUS_BUFFER_OVERFLOW) {
            throw SmbFailure(SmbProblem.NoSuchShare, "share list ${java.lang.Long.toHexString(status)}")
        }
        val count = reply.bounded(reply.u32(HEADER + 36), PIPE_CHUNK, "pipe reply")
        return reply.copy(reply.bounded(reply.u32(HEADER + 32), reply.size, "pipe offset"), count)
    }

    private fun readPipe(pipe: Handle): ByteArray {
        val body = SmbWriter().u16(49).u8(0x50).u8(0).u32(PIPE_CHUNK).u64(0).bytes(pipe.id).u32(0).u32(0).u32(0)
            .u16(0).u16(0).u8(0)
        val reply = call(header(CMD_READ, 1, sessionId).bytes(body.done()).done(), CMD_READ)
        val status = reply.u32(8)
        if (status != STATUS_SUCCESS && status != STATUS_BUFFER_OVERFLOW) {
            throw SmbFailure(SmbProblem.NoSuchShare, "share list ${java.lang.Long.toHexString(status)}")
        }
        val count = reply.bounded(reply.u32(HEADER + 4), PIPE_CHUNK, "pipe read")
        if (count == 0) throw SmbMalformed("empty pipe read")
        return reply.copy(reply.u8(HEADER + 2), count)
    }

    fun openFile(path: String): OpenFile {
        val handle = open(path, false)
        if (handle.stat.directory) { closeHandle(handle); throw SmbFailure(SmbProblem.NotAFolder) }
        return OpenFile(handle)
    }

    // ---- messages ----

    private fun header(command: Int, charge: Int, session: Long): SmbWriter {
        val cost = maxOf(1, charge)
        val id = messageId
        messageId += cost
        return SmbWriter().u8(0xFE).u8('S'.code).u8('M'.code).u8('B'.code).u16(HEADER).u16(if (command == CMD_NEGOTIATE) 0 else cost).u32(0)
            .u16(command).u16(CREDIT_ASK).u32(0).u32(0).u64(id).u32(0).u32(treeId).u64(session).zeros(16)
    }

    private fun checkHeader(r: SmbReader, command: Int) {
        if (r.size < HEADER || r.u32(0) != PROTOCOL_SMB2 || r.u16(4) != HEADER) throw SmbMalformed("header")
        if (r.u16(12) != command) throw SmbMalformed("reply to another command")
        if (r.u32(16) and FLAG_SERVER_TO_REDIR == 0L) throw SmbMalformed("not a reply")
        credits += r.u16(14)
    }

    /** Sends [message] sealed and returns the final reply to it, opened and checked; interim replies are bounded (GA-IND-006). */
    private fun call(message: ByteArray, command: Int): SmbReader {
        if (closed) throw SmbFailure(SmbProblem.Closed)
        val id = SmbReader(message).u64(24)
        // A request whose reply is not read whole leaves the connection out of step: any failure on the way closes it,
        // so a later request can never take an earlier one's reply as its own (INV-821; found 2026-11-05, a refused
        // main-thread send left two replies unread for the next caller).
        var answered = false
        try {
            send(seal(message))
            val reply = awaitFinalReply(
                expectedId = id,
                checkHeader = { checkHeader(it, command) },
                isCancelled = { closed || Thread.currentThread().isInterrupted },
                nowNanos = System::nanoTime,
                readNext = { SmbReader(unseal(receiveRaw())) },
            )
            answered = true
            return reply
        } catch (malformed: SmbMalformed) {
            throw SmbFailure(SmbProblem.Malformed, malformed.message, malformed)
        } finally { if (!answered) close() }
    }

    private fun seal(message: ByteArray): ByteArray {
        val key = encryptKey ?: throw SmbFailure(SmbProblem.Closed, "not signed in")
        val nonce = ByteArray(16)
        putU64(nonce, 0, ++nonceCounter)
        noncePrefix.copyInto(nonce, 8)
        val transform = ByteArray(52)
        putU32(transform, 0, PROTOCOL_TRANSFORM)
        nonce.copyInto(transform, 20)
        putU32(transform, 36, message.size.toLong())
        putU16(transform, 42, 1)
        putU64(transform, 44, sessionId)
        val sealed = SmbCrypto.gcmSeal(key, nonce.copyOf(12), transform.copyOfRange(20, 52), message)
        sealed.copyInto(transform, 4, sealed.size - 16, sealed.size)
        return transform + sealed.copyOf(sealed.size - 16)
    }

    /** Opens one sealed reply; an unsealed one, another session's or a bad tag is refused, never read (INV-822). */
    private fun unseal(raw: ByteArray): ByteArray {
        val key = decryptKey ?: throw SmbFailure(SmbProblem.Closed, "not signed in")
        val r = SmbReader(raw)
        if (r.size < 52 || r.u32(0) != PROTOCOL_TRANSFORM) throw SmbFailure(SmbProblem.Tampered, "unencrypted reply")
        if (r.u16(42) != 1 || r.u64(44) != sessionId) throw SmbFailure(SmbProblem.Tampered, "transform header")
        val length = r.bounded(r.u32(36), raw.size - 52, "sealed length")
        if (length != raw.size - 52) throw SmbMalformed("sealed length")
        return try {
            SmbCrypto.gcmOpen(key, r.copy(20, 12), r.copy(20, 32), r.copy(52, length) + r.copy(4, 16))
        } catch (bad: javax.crypto.AEADBadTagException) { throw SmbFailure(SmbProblem.Tampered, "reply tag", bad) }
    }

    private fun send(message: ByteArray) {
        try {
            output.write(byteArrayOf(0, (message.size ushr 16).toByte(), (message.size ushr 8).toByte(), message.size.toByte()))
            output.write(message)
            output.flush()
        } catch (failure: IOException) { close(); throw SmbFailure(SmbProblem.Unreachable, cause = failure) }
    }

    private fun receiveRaw(): ByteArray = try {
        val prefix = input.readInt()
        if (prefix ushr 24 != 0) throw SmbMalformed("transport frame")
        val length = prefix and 0xffffff
        if (length < HEADER || length > maxRead + 4096) throw SmbMalformed("frame length $length")
        ByteArray(length).also(input::readFully)
    } catch (timeout: SocketTimeoutException) { close(); throw SmbFailure(SmbProblem.TimedOut, cause = timeout) }
    catch (malformed: SmbMalformed) { close(); throw SmbFailure(SmbProblem.Malformed, malformed.message, malformed) }
    catch (failure: IOException) { close(); throw SmbFailure(SmbProblem.Unreachable, cause = failure) }

    override fun close() {
        if (closed) return
        closed = true
        encryptKey?.fill(0); decryptKey?.fill(0)
        try { socket.close() } catch (_: IOException) { }
    }

    companion object {
        const val PORT = 445
        private const val HEADER = 64
        private const val PROTOCOL_SMB2 = 0x424D53FEL
        private const val PROTOCOL_TRANSFORM = 0x424D53FDL
        internal const val MAX_INTERIM_REPLIES = 16
        internal const val CALL_DEADLINE_NANOS = 30_000_000_000L

        /**
         * Bounded interim-reply loop for SMB2/3 calls (GA-IND-006): enforces a hard cap on consecutive `STATUS_PENDING`
         * and unsolicited break-notice (`messageId == -1L`) frames, a monotonic wall-clock call deadline, and
         * cooperative cancellation/close checks before each frame.
         */
        internal fun awaitFinalReply(
            expectedId: Long,
            checkHeader: (SmbReader) -> Unit,
            isCancelled: () -> Boolean,
            nowNanos: () -> Long,
            readNext: () -> SmbReader,
            maxInterimReplies: Int = MAX_INTERIM_REPLIES,
            deadlineNanos: Long = CALL_DEADLINE_NANOS,
        ): SmbReader {
            val started = nowNanos()
            var interim = 0
            while (true) {
                if (isCancelled()) throw SmbFailure(SmbProblem.Closed)
                if (nowNanos() - started >= deadlineNanos) throw SmbFailure(SmbProblem.TimedOut, "SMB call deadline exceeded")
                val reply = readNext()
                checkHeader(reply)
                if (reply.u64(24) != expectedId) {
                    if (reply.u64(24) == -1L) {
                        if (++interim > maxInterimReplies) throw SmbMalformed("too many unsolicited SMB break notices")
                        continue
                    }
                    throw SmbMalformed("reply to another request")
                }
                if (reply.u32(8) == STATUS_PENDING && reply.u32(16) and FLAG_ASYNC != 0L) {
                    if (++interim > maxInterimReplies) throw SmbMalformed("too many STATUS_PENDING SMB replies")
                    continue
                }
                return reply
            }
        }

        /** Validates SMB2 directory NextEntryOffset against alignment and remaining buffer bounds (INV-821). */
        internal fun validatedNextEntryOffset(next: Long, nameLength: Int, remaining: Int): Int {
            if (next < 64L + nameLength || next % 8 != 0L || next > remaining.toLong()) {
                throw SmbMalformed("entry offset")
            }
            return next.toInt()
        }

        private const val DIALECT_311 = 0x0311
        private const val SIGNING_ENABLED = 1
        private const val CAP_LARGE_MTU = 0x4L
        private const val CAP_ENCRYPTION = 0x40L
        private const val HASH_SHA512 = 1
        private const val CIPHER_AES128_GCM = 2
        private const val CONTEXT_PREAUTH = 1
        private const val CONTEXT_ENCRYPTION = 2
        private const val CMD_NEGOTIATE = 0
        private const val CMD_SESSION_SETUP = 1
        private const val CMD_TREE_CONNECT = 3
        private const val CMD_CREATE = 5
        private const val CMD_CLOSE = 6
        private const val CMD_READ = 8
        private const val CMD_QUERY_DIRECTORY = 0x0E
        private const val FLAG_SERVER_TO_REDIR = 0x1L
        private const val FLAG_ASYNC = 0x2L
        private const val FLAG_SIGNED = 0x8L
        private const val SESSION_GUEST = 0x1
        private const val SESSION_NULL = 0x2
        private const val SHARE_DISK = 1
        private const val SHARE_PIPE = 2
        private const val CMD_IOCTL = 0x0B
        private const val FSCTL_PIPE_TRANSCEIVE = 0x0011C017L
        private const val STATUS_BUFFER_OVERFLOW = 0x80000005L
        private const val PIPE_ACCESS = 0x0012019FL
        private const val PIPE_CHUNK = 65536
        private const val PIPE_RETRY_MS = 500L
        private const val MAX_SHARE_LIST = 4 * 1024 * 1024
        private const val CREDIT_ASK = 64
        private const val STATUS_SUCCESS = 0L
        private const val STATUS_PENDING = 0x00000103L
        private const val STATUS_NO_MORE_FILES = 0x80000006L
        private const val STATUS_MORE_PROCESSING = 0xC0000016L
        private const val STATUS_END_OF_FILE = 0xC0000011L
        private const val STATUS_INVALID_HANDLE = 0xC0000008L
        private const val STATUS_NO_SUCH_FILE = 0xC000000FL
        private const val STATUS_ACCESS_DENIED = 0xC0000022L
        private const val STATUS_NOT_FOUND = 0xC0000034L
        private const val STATUS_PATH_NOT_FOUND = 0xC000003AL
        private const val STATUS_LOGON_FAILURE = 0xC000006DL
        private const val STATUS_ACCOUNT_RESTRICTION = 0xC000006EL
        private const val STATUS_FILE_IS_A_DIRECTORY = 0xC00000BAL
        private const val STATUS_NETWORK_NAME_DELETED = 0xC00000C9L
        private const val STATUS_BAD_NETWORK_NAME = 0xC00000CCL
        private const val STATUS_NOT_A_DIRECTORY = 0xC0000103L
        private const val STATUS_FILE_CLOSED = 0xC0000128L
        private const val STATUS_USER_SESSION_DELETED = 0xC0000203L
        private const val STATUS_NETWORK_SESSION_EXPIRED = 0xC000035CL

        /** Maps SMB session/tree invalidations to `Closed` (reconnect once) and unknown errors to `Unreachable` (never `NotFound`). */
        internal fun mapUnexpectedStatus(op: String, status: Long): SmbFailure = when (status) {
            STATUS_INVALID_HANDLE,
            STATUS_NETWORK_NAME_DELETED,
            STATUS_FILE_CLOSED,
            STATUS_USER_SESSION_DELETED,
            STATUS_NETWORK_SESSION_EXPIRED,
            -> SmbFailure(SmbProblem.Closed, "$op ${java.lang.Long.toHexString(status)}")
            STATUS_ACCESS_DENIED -> SmbFailure(SmbProblem.AccessDenied, "$op ${java.lang.Long.toHexString(status)}")
            else -> SmbFailure(SmbProblem.Unreachable, "$op ${java.lang.Long.toHexString(status)}")
        }
        private const val READ_DATA = 0x1L
        private const val READ_EA = 0x8L
        private const val READ_ATTRIBUTES = 0x80L
        private const val READ_CONTROL = 0x20000L
        private const val SYNCHRONIZE = 0x100000L
        private const val SHARE_READ = 0x1L
        private const val SHARE_WRITE = 0x2L
        private const val SHARE_DELETE = 0x4L
        private const val FILE_OPEN = 1L
        private const val FILE_DIRECTORY = 0x1
        private const val FILE_NON_DIRECTORY = 0x40
        private const val ATTRIBUTE_DIRECTORY = 0x10L
        private const val FILE_DIRECTORY_INFORMATION = 0x01
        private const val RESTART_SCANS = 0x01
        private const val LIST_BUFFER = 65536
        private const val MAX_READ = 1024 * 1024
        private const val CONNECT_MS = 5_000
        private const val READ_MS = 20_000

        /**
         * [host] looked up once, and only when it is on the person's own network: a private IPv4 range, an IPv6 unique
         * local or link-local address, or this device (INV-822, INV-394). The address checked is the one connected to, so
         * a name cannot point elsewhere between the check and the connection; a share on the internet is refused.
         */
        fun localAddress(host: String): java.net.InetAddress {
            val address = try { java.net.InetAddress.getByName(host) }
                catch (failure: java.net.UnknownHostException) { throw SmbFailure(SmbProblem.Unreachable, "unknown server", failure) }
            if (!isLocal(address)) throw SmbFailure(SmbProblem.NotLocal)
            return address
        }

        fun isLocal(address: java.net.InetAddress): Boolean = address.isLoopbackAddress || address.isSiteLocalAddress ||
            address.isLinkLocalAddress || (address is java.net.Inet6Address && (address.address[0].toInt() and 0xfe) == 0xfc)

        private const val MAX_SHARE_PDUS = 256
        private const val MAX_SHARE_READS = 256
        private fun windowsToMillis(filetime: Long): Long = if (filetime <= 0) 0 else filetime / 10_000L - 11_644_473_600_000L

        /**
         * Connects, negotiates SMB 3.1.1 with AES-128-GCM, signs in and connects to [share]. Nothing is kept on a
         * failure; the password is used only here and never stored by the client.
         */
        /** Signs in to the server itself (its IPC$), to list its shares. */
        fun connectServer(host: String, port: Int, user: String, domain: String, password: String): SmbClient =
            connect(host, port, "IPC$", user, domain, password, pipe = true)

        fun connect(host: String, port: Int, share: String, user: String, domain: String, password: String,
            pipe: Boolean = false): SmbClient {
            val address = localAddress(host)
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(address, port), CONNECT_MS)
                socket.soTimeout = READ_MS
                socket.tcpNoDelay = true
            } catch (timeout: SocketTimeoutException) { socket.close(); throw SmbFailure(SmbProblem.TimedOut, cause = timeout) }
            catch (failure: IOException) { socket.close(); throw SmbFailure(SmbProblem.Unreachable, cause = failure) }
            val client = SmbClient(socket, host)
            try {
                val hash = client.negotiate()
                client.signIn(hash, user, domain, password)
                client.treeConnect(share, pipe)
                return client
            } catch (failure: SmbMalformed) { client.close(); throw SmbFailure(SmbProblem.Malformed, failure.message, failure) }
            catch (failure: Exception) { client.close(); throw failure }
        }
    }
}

/** Share paths: "/"-separated, relative to the share's root, plain names only (INV-824). */
internal object SmbPaths {
    /** [name] as a server sent it, refused unless it is one plain name. */
    fun plainName(name: String): String {
        if (name.isEmpty() || name.length > 1024 || name == "." || name == ".." ||
            name.any { it == '/' || it == '\\' || it == ':' || it.code < 0x20 || Character.getType(it) == Character.FORMAT.toInt() }) {
            throw SmbMalformed("not a plain name")
        }
        return name
    }

    /** A relative path checked name by name, joined with backslashes for the wire; "" is the share's root. */
    fun wire(path: String): String {
        if (path.isEmpty()) return ""
        if (path.length > 4096) throw SmbFailure(SmbProblem.NotFound, "path too long")
        return path.split('/').joinToString("\\") { part ->
            try { plainName(part) } catch (_: SmbMalformed) { throw SmbFailure(SmbProblem.NotFound, "not a plain path") }
        }
    }
}
