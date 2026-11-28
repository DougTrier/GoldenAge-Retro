/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.content.ContentProviderOperation
import android.content.Context
import android.content.OperationApplicationException
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.system.Os
import androidx.core.net.toUri
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

private data class ProbeFile1189(val item: TransferItem, val bytes: ByteArray) {
    val uri get() = checkNotNull(item.uri).toUri()
}

/** Capability observation only. A completed probe never certifies the application's publication algorithm. */
internal class TransferPublicationProbe1189(
    private val context: Context,
    private val receiver: TransferStore,
    private val path: String,
    private val planFile: (ByteArray, String) -> JSONObject,
    private val made: List<String>,
    private val record: (String, JSONObject) -> Unit,
) {
    private val resolver = context.contentResolver

    fun observe(forceFailure: Boolean) {
        val root = path.substringBeforeLast('/')
        val canary = pending("$root/canary.bin", byteArrayOf(11, 22, 33, 44))
        assertTrue(receiver.publish(canary.item.id))
        val member = pending("$root/game.bin", ByteArray(4096) { 7 })
        val cue = "FILE \"game.bin\" BINARY\n TRACK 01 MODE1/2048\n INDEX 01 00:00:00\n".toByteArray()
        val descriptor = pending("$root/disc.cue", cue)
        resolver.openFileDescriptor(member.uri, "r")!!.use { memberHandle ->
            resolver.openFileDescriptor(descriptor.uri, "r")!!.use { descriptorHandle ->
                execute(member, descriptor, canary, memberHandle, descriptorHandle, forceFailure)
            }
        }
    }

    private fun pending(name: String, bytes: ByteArray): ProbeFile1189 {
        val reply = planFile(bytes, name)
        assertTrue("controlled probe file was admitted: $reply", !reply.isNull("id"))
        val item = checkNotNull(receiver.get(reply.getString("id")))
        check(item.uri in made)
        assertNull(receiver.write(item.id, 0, bytes, bytes.size, TransferStore.sha256(bytes)))
        assertEquals(ItemState.Verified, receiver.get(item.id)!!.state)
        assertEquals(1, snapshot(ProbeFile1189(item, bytes), null).getInt("pending"))
        return ProbeFile1189(item, bytes)
    }

    private fun execute(member: ProbeFile1189, descriptor: ProbeFile1189, canary: ProbeFile1189,
        memberHandle: ParcelFileDescriptor, descriptorHandle: ParcelFileDescriptor, forceFailure: Boolean) {
        val beforeMember = snapshot(member, memberHandle)
        val beforeDescriptor = snapshot(descriptor, descriptorHandle)
        val beforeCanary = snapshot(canary, null)
        val operations = operations(member, descriptor, forceFailure)
        val result = runCatching { resolver.applyBatch("media", operations) }
        val afterMember = snapshot(member, memberHandle)
        val afterDescriptor = snapshot(descriptor, descriptorHandle)
        val afterCanary = snapshot(canary, null)
        val observation = identity().put("kind", "PROVIDER_OBSERVATION_NOT_APP_QUALIFICATION")
            .put("forcedFailure", forceFailure).put("batchError", error(result.exceptionOrNull()))
            .put("operationCount", operations.size).put("resultCount", result.getOrNull()?.size ?: JSONObject.NULL)
            .put("beforeMember", beforeMember).put("beforeDescriptor", beforeDescriptor)
            .put("afterMember", afterMember).put("afterDescriptor", afterDescriptor)
            .put("beforeCanary", beforeCanary).put("afterCanary", afterCanary)
        record(if (forceFailure) "batch-failure" else "batch-control", observation)
        assertCanary(canary, beforeCanary, afterCanary)
        if (forceFailure) {
            assertTrue("the forced name assertion actually fails",
                result.exceptionOrNull() is OperationApplicationException)
        } else assertControl(result.exceptionOrNull(), member, descriptor, afterMember, afterDescriptor)
    }

    private fun operations(member: ProbeFile1189, descriptor: ProbeFile1189, forceFailure: Boolean):
        ArrayList<ContentProviderOperation> {
        val result = arrayListOf(ContentProviderOperation.newUpdate(member.uri)
            .withValue(MediaStore.MediaColumns.IS_PENDING, 0).withExpectedCount(1).build())
        if (forceFailure) result += ContentProviderOperation.newAssertQuery(member.uri)
            .withValue(MediaStore.MediaColumns.DISPLAY_NAME, "this-name-must-not-match.bin")
            .withExpectedCount(1).build()
        result += ContentProviderOperation.newUpdate(descriptor.uri)
            .withValue(MediaStore.MediaColumns.IS_PENDING, 0).withExpectedCount(1).build()
        return result
    }

    private fun snapshot(file: ProbeFile1189, held: ParcelFileDescriptor?): JSONObject {
        check(file.item.uri in made)
        val result = JSONObject().put("requested", file.item.path)
            .put("expectedSha256", TransferStore.sha256(file.bytes))
        runCatching { row(file, result) }.onFailure { result.put("rowError", error(it)) }
        runCatching {
            resolver.openFileDescriptor(file.uri, "r")!!.use { putPath(result, "opened", it) }
            val bytes = resolver.openInputStream(file.uri)!!.use { it.readBytes() }
            result.put("bytes", bytes.size).put("sha256", TransferStore.sha256(bytes))
        }.onFailure { result.put("openError", error(it)) }
        if (held != null) runCatching { putPath(result, "held", held) }
            .onFailure { result.put("heldError", error(it)) }
        return result
    }

    private fun row(file: ProbeFile1189, result: JSONObject) {
        val columns = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.IS_PENDING)
        resolver.query(file.uri, columns, null, null, null)!!.use { cursor ->
            check(cursor.moveToFirst()) { "owned row is missing" }
            result.put("name", cursor.getString(0)).put("folder", cursor.getString(1)).put("pending", cursor.getInt(2))
        }
    }

    private fun putPath(result: JSONObject, key: String, handle: ParcelFileDescriptor) {
        val actual = File(Os.readlink("/proc/self/fd/${handle.fd}"))
        val stat = Os.fstat(handle.fileDescriptor)
        result.put(key + "Name", actual.name).put(key + "Folder", actual.parent)
            .put(key + "Device", stat.st_dev).put(key + "Inode", stat.st_ino).put(key + "Size", stat.st_size)
    }

    private fun identity(): JSONObject {
        val provider = checkNotNull(context.packageManager.resolveContentProvider("media", 0))
        val info = context.packageManager.getPackageInfo(provider.packageName, 0)
        return JSONObject().put("sdk", Build.VERSION.SDK_INT).put("release", Build.VERSION.RELEASE)
            .put("hardware", Build.HARDWARE).put("provider", provider.packageName)
            .put("providerVersion", info.longVersionCode)
            .put("providerVersionName", info.versionName ?: JSONObject.NULL)
    }

    private fun assertCanary(canary: ProbeFile1189, before: JSONObject, after: JSONObject) {
        assertArrayEquals(canary.bytes, resolver.openInputStream(canary.uri)!!.use { it.readBytes() })
        for (key in listOf("name", "folder", "pending", "openedName", "openedFolder", "openedDevice", "openedInode")) {
            assertEquals("the unrelated canary retains $key", before.get(key), after.get(key))
        }
    }

    private fun assertControl(failure: Throwable?, member: ProbeFile1189, descriptor: ProbeFile1189,
        afterMember: JSONObject, afterDescriptor: JSONObject) {
        assertNull("positive batch control succeeds", failure)
        for ((file, observed) in listOf(member to afterMember, descriptor to afterDescriptor)) {
            assertEquals(0, observed.getInt("pending"))
            assertEquals(file.item.path.substringAfterLast('/'), observed.getString("name"))
            assertEquals(observed.getString("name"), observed.getString("openedName"))
            assertEquals(TransferStore.sha256(file.bytes), observed.getString("sha256"))
            assertEquals(observed.getString("openedName"), observed.getString("heldName"))
        }
        assertEquals(afterMember.getString("folder"), afterDescriptor.getString("folder"))
        assertEquals(afterMember.getString("openedFolder"), afterDescriptor.getString("openedFolder"))
    }

    private fun error(failure: Throwable?): Any = failure?.let {
        "${it.javaClass.simpleName}: ${it.message.orEmpty().take(300)}"
    } ?: JSONObject.NULL
}
