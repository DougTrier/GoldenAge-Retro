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
import com.goldenageretro.persistence.DescriptorMembers
import java.io.File
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/** Synthetic completion cases; the enclosing proof fixture owns all journals, connections and media URIs. */
internal class TransferCompletionProof1200(private val context: Context, private val journal: File,
    private val made: MutableList<String>, private val opened: (TransferStore) -> Unit) {
    private val root = "completion1200-${UUID.randomUUID()}"

    fun nested() {
        val playlist = "$root/all.m3u" to "nested/disc.cue\nnested/other.gdi\n".toByteArray()
        val cue = "$root/nested/disc.cue" to FIDELITY_CUE
        assertNull("one-track GDI is rejected by the existing grammar",
            DescriptorMembers.of("bad.gdi", "1\n1 0 4 2352 \"other.bin\" 0\n".toByteArray()))
        val gdi = "$root/nested/other.gdi" to ("3\n1 0 4 2352 track01.bin 0\n" +
            "2 756 0 2352 track02.raw 0\n3 45000 4 2048 other.bin 0\n").toByteArray()
        assertEquals(listOf(listOf("track01.bin"), listOf("track02.raw"), listOf("other.bin")),
            DescriptorMembers.of(gdi.first, gdi.second))
        val dataTrack = "$root/nested/track01.bin" to "data".toByteArray()
        val audioTrack = "$root/nested/track02.raw" to "audi".toByteArray()
        val bin = "$root/nested/game.bin" to "bin1".toByteArray()
        val other = "$root/nested/other.bin" to "bin2".toByteArray()
        val (first, owner) = start()
        val declared = declare(first, owner, listOf(playlist, cue, gdi, bin, dataTrack, audioTrack, other))
        val held = listOf(playlist, cue, gdi).map { send(first, declared, it) }
        assertFalse(first.publish(held.first().id))
        assertEquals(listOf(cue.first, gdi.first), first.publication.missing(held.first().id) {})
        first.folderIntents.close()

        val (later, next) = start()
        val addition = declare(later, next, listOf(bin, dataTrack, audioTrack, other))
        assertEquals(declared.folder, addition.folder)
        val one = send(later, addition, bin)
        assertTrue(later.publish(one.id))
        assertEquals(ItemState.Published, later.get(held[1].id)?.state)
        assertEquals(ItemState.Verified, later.get(held[0].id)?.state)
        assertEquals(listOf(gdi.first), later.publication.missing(held[0].id) {})
        val data = send(later, addition, dataTrack)
        assertTrue(later.publish(data.id))
        val audio = send(later, addition, audioTrack)
        assertTrue(later.publish(audio.id))
        assertEquals(ItemState.Verified, later.get(held[2].id)?.state)
        val two = send(later, addition, other)
        assertTrue(later.publish(two.id))
        val completed = held + one + data + audio + two
        val sources = listOf(playlist, cue, gdi, bin, dataTrack, audioTrack, other)
        assertEquals("every received member is verified below", sources.size, completed.size)
        completed.zip(sources).forEach { (item, source) -> published(later, item, source.second) }
    }

    fun interruptedCompletion() {
        val cue = "$root/disc.cue" to FIDELITY_CUE
        val bin = "$root/game.bin" to "live".toByteArray()
        val (first, owner) = start()
        val declared = declare(first, owner, listOf(cue, bin))
        val held = send(first, declared, cue)
        assertFalse(first.publish(held.id))
        val member = send(first, declared, bin)
        var stopped = false
        assertTrue(first.publish(member.id) {
            if (first.get(member.id)?.state == ItemState.Published && !stopped) {
                stopped = true
                first.folderIntents.end(owner)
            }
        })
        assertTrue("Stop occurs after member receipt, before dependent work", stopped)
        assertEquals(ItemState.Verified, first.get(held.id)?.state)
        assertEquals("folder_unavailable", first.publication.problem)
        assertFalse("ended receiving cannot publish held work", first.publish(held.id))
        first.folderIntents.close()

        val (later, next) = start()
        assertEquals(declared.folder, declare(later, next, listOf(cue, bin)).folder)
        assertTrue("published member retry recovers durable dependent work", later.publish(member.id))
        published(later, member, bin.second)
        published(later, held, cue.second)
    }

    fun cycle() {
        val one = "$root/one.m3u" to "two.m3u\n".toByteArray()
        val two = "$root/two.m3u" to "one.m3u\n".toByteArray()
        val (receiver, owner) = start()
        val declared = declare(receiver, owner, listOf(one, two))
        val first = send(receiver, declared, one)
        val second = send(receiver, declared, two)
        assertFalse(receiver.publish(first.id))
        assertFalse(receiver.publish(second.id))
        assertEquals(ItemState.Verified, receiver.get(first.id)?.state)
        assertEquals(ItemState.Verified, receiver.get(second.id)?.state)
        assertEquals(listOf(two.first), receiver.publication.missing(first.id) {})
        assertEquals(listOf(one.first), receiver.publication.missing(second.id) {})
        listOf(first, second).forEach { item ->
            context.contentResolver.query(checkNotNull(item.uri).toUri(),
                arrayOf(MediaStore.MediaColumns.IS_PENDING), null, null, null)?.use { cursor ->
                assertTrue(cursor.moveToFirst()); assertEquals(1, cursor.getInt(0))
            } ?: error("owned pending row unavailable")
        }
    }

    private fun start(): Pair<TransferStore, String> {
        val receiver = TransferStore(context, journal).also(opened)
        val owner = UUID.randomUUID().toString().replace("-", "")
        receiver.folderIntents.begin(owner)
        return receiver to owner
    }

    private fun declare(receiver: TransferStore, owner: String,
        files: List<Pair<String, ByteArray>>): DeclaredFolder1200 {
        val nonce = UUID.randomUUID().toString().replace("-", "")
        assertNull(receiver.folderIntents.page(owner, nonce, files.size, 0, files.map { source(it) }) {}.refusal)
        val reply = receiver.folderIntents.seal(owner, nonce, false)
        assertNull(reply.refusal)
        return checkNotNull(reply.declared)
    }

    private fun source(value: Pair<String, ByteArray>) =
        TransferSource1200(value.first, value.second.size.toLong(), 7, TransferStore.sha256(value.second))

    private fun send(receiver: TransferStore, declared: DeclaredFolder1200,
        value: Pair<String, ByteArray>): TransferItem {
        val reply = receiver.planDeclared(declared.intentId, source(value))
        receiver.all().mapNotNull { it.uri }.forEach { if (it !in made) made += it }
        assertNull(reply.second)
        val item = checkNotNull(reply.first)
        assertNull(receiver.write(item.id, 0, value.second, value.second.size, TransferStore.sha256(value.second)))
        return checkNotNull(receiver.get(item.id))
    }

    private fun published(receiver: TransferStore, original: TransferItem, bytes: ByteArray) {
        val item = checkNotNull(receiver.get(original.id))
        assertEquals(ItemState.Published, item.state)
        assertEquals(original.id, item.id)
        assertEquals(original.uri, item.uri)
        val uri = checkNotNull(item.uri).toUri()
        assertArrayEquals(bytes, context.contentResolver.openInputStream(uri)?.use { it.readBytes() })
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.IS_PENDING), null, null, null)?.use {
            assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
        } ?: error("owned published row unavailable")
        context.contentResolver.openFileDescriptor(uri, "r")?.use {
            val actual = Os.readlink("/proc/self/fd/${it.fd}")
            assertTrue(actual.endsWith("/${original.destination}/${original.path}"))
            assertEquals(original.path.substringAfterLast('/'), File(actual).name)
        } ?: error("owned published file unavailable")
    }
}
