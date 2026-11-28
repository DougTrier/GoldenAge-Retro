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
import android.util.Log
import androidx.core.net.toUri
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

private const val FIDELITY_TRACK_BYTES = 4096
internal val FIDELITY_CUE = "FILE \"game.bin\" BINARY\n TRACK 01 MODE1/2048\n INDEX 01 00:00:00\n".toByteArray()

private data class ProviderPath1189(val name: String, val folder: String)
private data class PublishedObservation1189(
    val item: TransferItem, val pendingName: String, val writeError: String?, val published: Boolean,
    val assigned: ProviderPath1189, val actual: File, val bytes: ByteArray,
)
private data class ReceivedFile1189(val reply: JSONObject, val observed: PublishedObservation1189?)

/** Test-owned observations only; the existing proof-guarded fixture supplies the real plan callback and journal. */
internal class TransferFolderFidelity1189(
    private val context: Context,
    private val receiver: TransferStore,
    private val path: String,
    private val planFile: (ByteArray, String) -> JSONObject,
    private val made: MutableList<String>,
    private val journal: File,
) {
    fun observeProviderBatch(forceFailure: Boolean) {
        try {
            TransferPublicationProbe1189(context, receiver, path, planFile, made, ::record).observe(forceFailure)
        } finally { removeOwnFixtures() }
    }

    fun verifyFreshFolder() {
        try {
            val track = ByteArray(FIDELITY_TRACK_BYTES) { 1 }
            val pair = receivePair(track)
            val member = requireSuccess(pair.first, track)
            val descriptor = requireSuccess(pair.second, FIDELITY_CUE)
            record("normal", JSONObject().put("member", describe(pair.first))
                .put("descriptor", describe(pair.second)))
            assertExactNames(member, descriptor)
        } finally { removeOwnFixtures() }
    }

    fun verifyCollision() {
        try {
            val original = ByteArray(FIDELITY_TRACK_BYTES) { 1 }
            val changed = ByteArray(FIDELITY_TRACK_BYTES) { 2 }
            val canary = requireSuccess(finish(planFile(original, path), original), original)
            val pair = receivePair(changed)
            val kept = read(canary.item.uri!!)
            record("collision", JSONObject().put("member", describe(pair.first))
                .put("descriptor", describe(pair.second)).put("originalSha256", TransferStore.sha256(original))
                .put("keptSha256", TransferStore.sha256(kept)))
            assertArrayEquals("the pre-existing member is preserved", original, kept)
            if (pair.first.reply.isNull("id") || pair.second.reply.isNull("id")) {
                assertExplicitRefusal(pair.first)
                assertExplicitRefusal(pair.second)
                return
            }
            val member = requireSuccess(pair.first, changed)
            val descriptor = requireSuccess(pair.second, FIDELITY_CUE)
            assertNotEquals("changed source has a new identity", canary.item.id, member.item.id)
            assertNotEquals("changed source never aliases the canary", canary.item.uri, member.item.uri)
            assertEquals("changed source starts at zero", 0L, pair.first.reply.getLong("offset"))
            assertExactNames(member, descriptor)
        } finally { removeOwnFixtures() }
    }

    private fun receivePair(track: ByteArray): Pair<ReceivedFile1189, ReceivedFile1189> {
        val member = planFile(track, path)
        val descriptor = planFile(FIDELITY_CUE, "${path.substringBeforeLast('/')}/disc.cue")
        return finish(member, track) to finish(descriptor, FIDELITY_CUE)
    }

    private fun finish(reply: JSONObject, bytes: ByteArray): ReceivedFile1189 {
        if (reply.isNull("id")) return ReceivedFile1189(reply, null)
        val item = receiver.get(reply.getString("id")) ?: throw AssertionError("successful ID has no receiver record")
        val uri = item.uri ?: throw AssertionError("successful ID has no owned URI")
        val pendingName = assignedPath(uri).name
        val error = receiver.write(item.id, 0, bytes, bytes.size, TransferStore.sha256(bytes))
        val published = error == null && receiver.publish(item.id)
        return ReceivedFile1189(reply, PublishedObservation1189(item, pendingName, error, published,
            assignedPath(uri), physicalPath(uri), read(uri)))
    }

    private fun requireSuccess(received: ReceivedFile1189, expected: ByteArray): PublishedObservation1189 {
        assertFalse("controlled file must be admitted: ${received.reply}", received.reply.isNull("id"))
        val observed = received.observed ?: throw AssertionError("successful reply was not observed")
        assertNull("controlled write succeeds", observed.writeError)
        assertTrue("controlled file is published", observed.published)
        assertArrayEquals("published file retains its source bytes", expected, observed.bytes)
        return observed
    }

    private fun assertExplicitRefusal(received: ReceivedFile1189) {
        if (received.reply.isNull("id")) assertFalse("refusal is explicit", received.reply.isNull("refusal"))
    }

    private fun assertExactNames(member: PublishedObservation1189, descriptor: PublishedObservation1189) {
        assertEquals("a successful member keeps its provider name", "game.bin", member.assigned.name)
        assertEquals("descriptor keeps its provider name", "disc.cue", descriptor.assigned.name)
        assertEquals("provider locations retain one directory", descriptor.assigned.folder, member.assigned.folder)
        assertEquals("the actual published target keeps its exact basename", "game.bin", member.actual.name)
        assertEquals("the descriptor keeps its actual basename", "disc.cue", descriptor.actual.name)
        assertEquals("the actual files share one directory", descriptor.actual.parent, member.actual.parent)
    }

    private fun assignedPath(uri: String): ProviderPath1189 =
        context.contentResolver.query(uri.toUri(), arrayOf(MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)?.use { cursor ->
            assertTrue("the owned provider row exists", cursor.moveToFirst())
            ProviderPath1189(cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)),
                cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)))
        } ?: throw AssertionError("the owned provider query returned no cursor")

    private fun physicalPath(uri: String): File {
        check(uri in made)
        return context.contentResolver.openFileDescriptor(uri.toUri(), "r")?.use { descriptor ->
            File(Os.readlink("/proc/self/fd/${descriptor.fd}"))
        } ?: throw AssertionError("the owned provider descriptor did not open")
    }

    private fun read(uri: String): ByteArray =
        context.contentResolver.openInputStream(uri.toUri())!!.use { it.readBytes() }

    private fun describe(received: ReceivedFile1189): JSONObject {
        val result = JSONObject().put("reply", received.reply)
        val value = received.observed ?: return result.put("observed", JSONObject.NULL)
        return result.put("observed", JSONObject().put("pendingName", value.pendingName)
            .put("memberName", value.assigned.name).put("memberFolder", value.assigned.folder)
            .put("actualName", value.actual.name).put("actualFolder", value.actual.parent)
            .put("writeError", value.writeError ?: JSONObject.NULL).put("published", value.published)
            .put("sha256", TransferStore.sha256(value.bytes)).put("bytes", value.bytes.size))
    }

    private fun record(case: String, observation: JSONObject) {
        observation.put("case", case).put("package", context.packageName).put("requested", path).put("schema", 2)
        Log.i("TransferFidelity", observation.toString())
        val nonce = InstrumentationRegistry.getArguments().getString("transfer-fidelity-capture") ?: return
        require(nonce.matches(Regex("[0-9a-f]{32}")))
        require(case in setOf("normal", "collision", "batch-control", "batch-failure"))
        val target = File(context.cacheDir, "qa-transfer-fidelity-$nonce-$case.json")
        check(!target.exists())
        target.writeText(observation.toString())
    }

    private fun removeOwnFixtures() {
        val problems = ArrayList<String>()
        made.forEach { value ->
            runCatching {
                val uri = value.toUri()
                context.contentResolver.delete(uri, null, null)
                context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use {
                    check(!it.moveToFirst()) { "owned row remains" }
                } ?: error("owned cleanup query returned no cursor")
            }.onFailure { problems += it.toString() }
        }
        if (journal.exists() && !journal.delete()) problems += "owned journal remains"
        assertTrue("owned fidelity cleanup: ${problems.joinToString()}", problems.isEmpty())
    }
}
