/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.content.Context
import android.provider.MediaStore
import android.system.Os
import androidx.core.net.toUri
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/** One real-provider lifecycle join; the existing guarded fixture owns every journal, connection and URI. */
internal class TransferMemberArrival1200(private val context: Context, private val journal: File,
    private val made: MutableList<String>, private val opened: (TransferStore) -> Unit) {
    fun verify(relativeRoot: String = "later1200-${key()}") {
        val prefix = if (relativeRoot.isEmpty()) "" else "$relativeRoot/"
        val before = "old1".toByteArray()
        val after = "new2".toByteArray()
        val track = source("${prefix}game.bin", before)
        val changed = source(track.path, after)
        val cue = source("${prefix}disc.cue", FIDELITY_CUE)
        val receiver = open()
        val owner = key()
        receiver.folderIntents.begin(owner)
        val first = declare(receiver, owner, listOf(track, cue))
        val originalTrack = plan(receiver, first, track)
        writeAndPublish(receiver, originalTrack, before)
        val originalCue = plan(receiver, first, cue)
        writeAndPublish(receiver, originalCue, FIDELITY_CUE)

        val second = declare(receiver, owner, listOf(changed, cue))
        assertNotEquals("changed source gets an intact generation", first.folder, second.folder)
        val held = plan(receiver, second, cue)
        assertEquals("verified completed CUE needs no second upload", cue.size, held.offset)
        assertArrayEquals(FIDELITY_CUE, read(held))
        val pending = publication(receiver, held.id)
        assertFalse("missing member keeps descriptor unpublished", pending.getBoolean("published"))
        assertEquals("members_pending", pending.getString("error"))
        val missing = pending.optJSONArray("missing")
        val names = if (missing == null) emptyList() else (0 until missing.length()).map { missing.getString(it) }
        receiver.folderIntents.end(owner)
        receiver.folderIntents.close()

        val resumed = open()
        val next = key()
        resumed.folderIntents.begin(next)
        val addition = declare(resumed, next, listOf(changed))
        assertEquals("later member retains the destination", second.folder, addition.folder)
        val member = plan(resumed, addition, changed)
        assertEquals(0L, member.offset)
        writeAndPublish(resumed, member, after)
        assertArrayEquals("old member remains intact", before, read(originalTrack))
        assertArrayEquals("old descriptor remains intact", FIDELITY_CUE, read(originalCue))
        val completed = checkNotNull(resumed.get(held.id))
        assertEquals("later member publication must complete the retained descriptor",
            ItemState.Published, completed.state)
        assertEquals(held.id, completed.id)
        assertEquals(held.uri, completed.uri)
        assertArrayEquals(FIDELITY_CUE, read(completed))
        assertEquals("incomplete transfer names the missing member", listOf(changed.path), names)
        finalNames(completed, checkNotNull(resumed.get(member.id)))
    }

    private fun open(): TransferStore = TransferStore(context, journal).also(opened)

    private fun source(path: String, bytes: ByteArray) =
        TransferSource1200(path, bytes.size.toLong(), SOURCE_MODIFIED, TransferStore.sha256(bytes))

    private fun declare(receiver: TransferStore, owner: String, files: List<TransferSource1200>): DeclaredFolder1200 {
        val nonce = key()
        assertNull(receiver.folderIntents.page(owner, nonce, files.size, 0, files) {}.refusal)
        val reply = receiver.folderIntents.seal(owner, nonce, false)
        assertNull(reply.refusal)
        return checkNotNull(reply.declared)
    }

    private fun plan(receiver: TransferStore, declared: DeclaredFolder1200, source: TransferSource1200): TransferItem {
        val reply = receiver.planDeclared(declared.intentId, source)
        receiver.all().mapNotNull { it.uri }.forEach { if (it !in made) made += it }
        assertNull("controlled member is admitted", reply.second)
        return checkNotNull(reply.first)
    }

    private fun writeAndPublish(receiver: TransferStore, item: TransferItem, bytes: ByteArray) {
        assertNull(receiver.write(item.id, 0, bytes, bytes.size, TransferStore.sha256(bytes)))
        assertTrue("controlled whole member publishes", receiver.publish(item.id))
    }

    private fun publication(receiver: TransferStore, id: String): JSONObject {
        val server = TransferServer(context, InetAddress.getLoopbackAddress(), receiver) {}
        try {
            val method = TransferServer::class.java.getDeclaredMethod("publish", Request::class.java)
            method.isAccessible = true
            val request = Request("POST", "/publish", "", emptyMap(),
                JSONObject().put("id", id).toString().toByteArray())
            val response = method.invoke(server, request) as Response
            val wire = ByteArrayOutputStream()
            response.write(wire)
            return JSONObject(wire.toString("UTF-8").substringAfter("\r\n\r\n"))
        } finally { server.stop() }
    }

    private fun read(item: TransferItem): ByteArray =
        checkNotNull(context.contentResolver.openInputStream(checkNotNull(item.uri).toUri())).use { it.readBytes() }

    private fun finalNames(cue: TransferItem, member: TransferItem) {
        val cuePath = path(cue)
        val memberPath = path(member)
        assertEquals("disc.cue", cuePath.first)
        assertEquals("game.bin", memberPath.first)
        assertEquals(cuePath.second, memberPath.second)
        val actualCue = physical(cue)
        val actualMember = physical(member)
        assertEquals("disc.cue", actualCue.name)
        assertEquals("game.bin", actualMember.name)
        assertEquals(actualCue.parent, actualMember.parent)
    }

    private fun path(item: TransferItem): Pair<String, String> = checkNotNull(context.contentResolver.query(
        checkNotNull(item.uri).toUri(), arrayOf(MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.IS_PENDING),
        null, null, null)).use { cursor ->
        assertTrue(cursor.moveToFirst())
        assertEquals(0, cursor.getInt(PENDING_COLUMN))
        cursor.getString(0) to cursor.getString(1)
    }

    private fun physical(item: TransferItem): File = checkNotNull(context.contentResolver.openFileDescriptor(
        checkNotNull(item.uri).toUri(), "r")).use { descriptor -> File(Os.readlink("/proc/self/fd/${descriptor.fd}")) }

    companion object {
        private const val SOURCE_MODIFIED = 7L
        private const val PENDING_COLUMN = 2
    }
}

private fun key(): String = UUID.randomUUID().toString().replace("-", "")
