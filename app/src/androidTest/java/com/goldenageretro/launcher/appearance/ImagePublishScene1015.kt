/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.provider.MediaStore
import android.system.Os
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Generated fixture only. Public bytes are independently hashed by the host before acknowledgment. */
internal class ImagePublishScene1015(private val real: Context) {
    val token = UUID.randomUUID().toString().replace("-", "")
    val name = "GAR1015-$token"
    val root = File(real.cacheDir, "image-publish1015-$token")
    val handoff = File(real.filesDir, "image1015-handoff")
    val saved = File(root, "appearance.json")
    val context: Context
    val source: ByteArray
    val sourceHash: String
    private var admitted = false
    private var artifacts = emptyList<ImageJournalArtifact1007>()
    private val store = ImageMediaStore1008(real)
    var cleaned = false
        private set

    init {
        check(real.packageName == "com.goldenageretro.launcher.proof")
        check(root.mkdir() && !handoff.exists() && handoff.mkdir())
        File(root, "canary").writeText(token)
        val cache = File(root, "cache").apply { check(mkdir()) }
        val backup = File(root, "no-backup").apply { check(mkdir()) }
        context = object : ContextWrapper(real) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
            override fun getCacheDir(): File = cache
            override fun getNoBackupFilesDir(): File = backup
        }
        val bitmap = Bitmap.createBitmap(WIDTH1015, HEIGHT1015, Bitmap.Config.ARGB_8888)
        source = try {
            bitmap.eraseColor(0x4088AA22)
            ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
        sourceHash = hashPublish1015(source)
        saved.writeText("""{"schema":1,"revision":0,"look":{"overrides":{},"backdrops":{}},"history":[],"named":[]}""")
        Appearance.load(saved)
        check(AppearancePictures.testRoot == null)
        AppearancePictures.testRoot = File(root, "art")
        assertEquals(sourceHash, AppearancePictures.store(context, source).first)
        val credit = LookCredits897("Synthetic1015", "Protected original1015")
        assertTrue(Appearance.commit(Look(emptyMap(), mapOf(ScreenScope.BOTH to sourceHash), credit,
            mapOf("backdrop.BOTH" to credit))))
    }

    fun freezeExpected() {
        val prepared = checkNotNull(context.cacheDir.listFiles()).filter { it.name.startsWith("image-export-") }
            .single()
        val identity = prepared.name.removePrefix("image-export-")
        check(Regex("[0-9a-f]{32}").matches(identity))
        assertArrayEquals(source, File(prepared, "payload").readBytes())
        val credits = File(prepared, "credits.json").readBytes()
        val metadata = JSONObject(credits.toString(Charsets.UTF_8))
        assertEquals("goldenage-image-credits", metadata.getString("artifactType"))
        assertEquals(1, metadata.getInt("imageCreditsVersion"))
        assertEquals(name, metadata.getString("name"))
        assertEquals("Original", metadata.getString("mode"))
        assertEquals(sourceHash, metadata.getString("imageSha256"))
        assertEquals(sourceHash, metadata.getString("sourceSha256"))
        assertEquals("Synthetic1015", metadata.getJSONObject("attribution").getString("author"))
        assertEquals("Protected original1015\n\nNotes1015",
            metadata.getJSONObject("attribution").getString("credits"))
        artifacts = listOf(
            ImageJournalArtifact1007("$name-$identity.png", "image/png", source.size.toLong(), sourceHash),
            ImageJournalArtifact1007("$name-$identity.credits.json", "application/json", credits.size.toLong(),
                hashPublish1015(credits)))
        assertEquals(ImageJournalMissing1007, ImageJournal1007(context).read())
        artifacts.forEach { assertTrue(store.find(it.name).isEmpty()) }
        admitted = true
        File(handoff, "prepared.json").writeText(manifest1015(null).toString())
    }

    fun completed(): ImageJournalRecord1007 {
        val record = (ImageJournal1007(context).read() as ImageJournalLoaded1007).record
        assertEquals(ImageJournalPhase1007.Completed, record.phase)
        assertEquals(artifacts[0], record.plan.image)
        assertEquals(artifacts[1], record.plan.credits)
        for ((artifact, uri) in artifacts.zip(listOf(record.imageUri, record.creditsUri))) {
            val row = checkNotNull(store.row(checkNotNull(uri)))
            assertTrue(imageOwned1008(row, artifact, real.packageName))
            assertTrue(!row.pending)
        }
        val ready = File(handoff, "ready.new")
        ready.writeText(manifest1015(record).toString())
        check(!File(handoff, "ready.json").exists() && ready.renameTo(File(handoff, "ready.json")))
        return record
    }

    private fun manifest1015(record: ImageJournalRecord1007?): JSONObject {
        val uris = listOf(record?.imageUri, record?.creditsUri)
        val items = JSONArray()
        artifacts.forEachIndexed { index, artifact -> items.put(JSONObject().put("name", artifact.name)
            .put("mime", artifact.mime).put("bytes", artifact.bytes).put("sha256", artifact.sha256)
            .put("uri", uris[index] ?: JSONObject.NULL)) }
        return JSONObject().put("version", 1).put("token", token).put("folder", IMAGE_FOLDER1008)
            .put("artifacts", items)
    }

    fun acknowledged(): Boolean = File(handoff, "ack").let {
        it.isFile && it.length() == token.length.toLong() && it.readText() == token
    }

    fun removeGeneratedImage(record: ImageJournalRecord1007) {
        val uri = checkNotNull(record.imageUri)
        deleteOwned1015(uri, artifacts.first())
        assertEquals(null, store.row(uri))
    }

    /** Returns false only for an occupied lane; other refusal is terminal and retains authority. */
    fun cleanupAttempt(): Boolean {
        val journal = ImageJournal1007(context)
        val outcome = ImagePublicationLane1008.run(journal) {
            check(root.canonicalFile.parentFile == real.cacheDir.canonicalFile)
            check(root.name == "image-publish1015-$token" && Os.lstat(root.path).st_uid == Process.myUid())
            check(File(root, "canary").readText() == token)
            if (admitted) for (artifact in artifacts) {
                val rows = store.find(artifact.name)
                check(rows.size <= 1)
                rows.singleOrNull()?.let { deleteOwned1015(it.uri, artifact) }
                check(store.find(artifact.name).isEmpty())
            }
            assertArrayEquals(source, AppearancePictures.original(context, sourceHash))
            check(root.deleteRecursively())
            cleaned = true
            ImagePending1008(ImageJournalMissing1007)
        }
        if (outcome == ImageBusy1008) return false
        File(handoff, "cleanup.json").writeText(JSONObject().put("token", token).put("cleaned", cleaned).toString())
        return true
    }

    private fun deleteOwned1015(uri: String, artifact: ImageJournalArtifact1007) {
        val row = checkNotNull(store.row(uri))
        check(admitted && artifact in artifacts && artifact.name.startsWith("$name-"))
        check(imageOwned1008(row, artifact, real.packageName))
        // The existing production verifier rechecks row identity around its bounded read.
        if (!row.pending) check(store.verified(uri, artifact))
        val options = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                MediaStore.Downloads.OWNER_PACKAGE_NAME + " = ? AND " + MediaStore.Downloads.DISPLAY_NAME +
                    " = ? AND " + MediaStore.Downloads.MIME_TYPE + " = ? AND " +
                    MediaStore.Downloads.RELATIVE_PATH + " = ? AND " + MediaStore.Downloads.IS_PENDING + " = ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf(real.packageName, artifact.name, artifact.mime, IMAGE_FOLDER1008,
                    if (row.pending) "1" else "0"))
        }
        check(real.contentResolver.delete(Uri.parse(uri), options) == 1)
        check(store.row(uri) == null)
    }

    companion object {
        private const val WIDTH1015 = 8
        private const val HEIGHT1015 = 4
    }
}

private fun hashPublish1015(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(it) }
