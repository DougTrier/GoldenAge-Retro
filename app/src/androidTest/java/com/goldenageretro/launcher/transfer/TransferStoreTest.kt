/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.core.net.toUri
import com.goldenageretro.persistence.DescriptorMembers
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-16.07 (baseline 650), with a test-owned journal; the files it receives are its own new entries under
 * Download/Goldenage/Received and are removed afterwards. T98 (INV-98) a bad path creates nothing and an existing file is
 * never replaced; T99 (INV-99) only verified bytes advance the offset, a resume starts there and a published file is
 * never sent again; T101 (INV-101) only a whole verified file is published, and a torn journal line is skipped; T103
 * (INV-103) the journal outlives the store that wrote it.
 */
@RunWith(AndroidJUnit4::class)
class TransferStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val journal = File(context.cacheDir, "transfer-journal-${UUID.randomUUID()}.jsonl")
    private val made = ArrayList<String>()
    private val folderReceivers1200 = ArrayList<TransferStore>()
    private var fidelityIntent1200: String? = null
    private val folderOwner1200 = UUID.randomUUID().toString().replace("-", "")

    @Before fun requireProof834() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
    }

    @Test fun capacityLossBeforeAppendPreservesBytesJournalAndVerifiedResume() {
        var capacity = TransferStore.HEADROOM + 8
        val receiver = TransferStore(context, journal) {
            if (capacity < 0) throw java.io.IOException("owned capacity unavailable")
            capacity
        }
        val bytes = byteArrayOf(1, 2, 3, 4)
        val hash = TransferStore.sha256(bytes)
        val item = receiver.plan(name(), 4, 7, hash).first!!
        made += item.uri!!
        val prefix = bytes.copyOf(2)
        assertNull(receiver.write(item.id, 0, prefix, 2, TransferStore.sha256(prefix)))
        val before = receiver.get(item.id)!!
        val durable = journal.readBytes()
        val tail = bytes.copyOfRange(2, 4)
        capacity = TransferStore.HEADROOM + 1
        assertEquals("no_room", receiver.write(item.id, 2, tail, 2, TransferStore.sha256(tail)))
        capacity = -1
        assertEquals("no_room", receiver.write(item.id, 2, tail, 2, TransferStore.sha256(tail)))
        val response = chunk841(receiver, item.id, tail)
        assertEquals(422, response.first)
        assertEquals("no_room", response.second.getString("error"))
        assertEquals(2L, response.second.getLong("offset"))
        assertEquals(before, receiver.get(item.id))
        assertArrayEquals(durable, journal.readBytes())
        assertArrayEquals(prefix, context.contentResolver.openInputStream(item.uri.toUri())!!.use { it.readBytes() })
        capacity = TransferStore.HEADROOM + 8
        assertEquals(item.id, receiver.plan(item.path, 4, 7, hash).first!!.id)
        assertNull(receiver.write(item.id, 2, tail, 2, TransferStore.sha256(tail)))
        assertTrue(receiver.publish(item.id))
        assertArrayEquals(bytes, context.contentResolver.openInputStream(item.uri.toUri())!!.use { it.readBytes() })
    }

    /** Actual chunk response mapping, without listener, TLS setup, authentication or live-session bypass. */
    private fun chunk841(receiver: TransferStore, id: String, bytes: ByteArray): Pair<Int, JSONObject> {
        val server = TransferServer(context, InetAddress.getLoopbackAddress(), receiver) {}
        try {
            val method = TransferServer::class.java.getDeclaredMethod("chunk", Request::class.java)
            method.isAccessible = true
            val request = Request("PUT", "/chunk", "id=$id&offset=2",
                mapOf("x-chunk-sha256" to TransferStore.sha256(bytes)), bytes)
            val response = method.invoke(server, request) as Response
            val output = ByteArrayOutputStream()
            response.write(output)
            val wire = output.toString("UTF-8")
            return wire.substringBefore("\r\n").split(' ')[1].toInt() to JSONObject(wire.substringAfter("\r\n\r\n"))
        } finally { server.stop() }
    }

    @Test fun browserGroupsChunkCapacityFailureAndRequiresExplicitRetry() {
        val result = recovery836("chunkspace")
        assertTrue(result.getBoolean("present"))
        assertTrue(result.getString("initialReasons").contains("No room: 1"))
        assertEquals("capacity failure never automatically retries", 1, result.getInt("initialChunks"))
        assertEquals(2, result.getJSONObject("plans").getInt("retry.bin"))
        assertEquals(2, result.getJSONArray("offsets").length())
        assertEquals(1, result.getInt("publishes"))
        assertEquals("Done 1, skipped 0, failed 0 of 1.", result.getString("summary"))
        assertEquals(4, result.getInt("value"))
    }

    /** Declared sizes only: these pending rows never allocate or receive their advertised payload. */
    @Test fun pendingCapacitySurvivesReloadAndIsReleasedOnlyByRecordedFailureOrDiscard() {
        val receiver = store()
        val available = receiver.free() - TransferStore.HEADROOM
        assertTrue("fixture needs ample actual free space", available > 3 * TransferStore.HEADROOM)
        val size = available / 4 * 3
        assertTrue("fixture stays within the per-file limit", size <= TransferStore.MAX_FILE)
        val first = receiver.plan(name(), size, 7, "1".repeat(64)).first!!
        made += first.uri!!
        assertEquals(first.id, receiver.plan(first.path, size, 7, "1".repeat(64)).first!!.id)
        val nextName = name()
        val rejected = receiver.plan(nextName, size, 7, "2".repeat(64))
        rejected.first?.uri?.let { made += it }
        assertEquals("the same capacity cannot be promised twice", ItemRefusal.NoRoom, rejected.second)
        assertNull(rejected.first)
        val recovered = store()
        assertEquals(first.id, recovered.plan(first.path, size, 7, "1".repeat(64)).first!!.id)
        assertEquals(ItemRefusal.NoRoom, recovered.plan(nextName, size, 7, "2".repeat(64)).second)
        val durable = journal.readBytes()
        assertTrue(journal.delete())
        assertTrue(journal.mkdir())
        try {
            recovered.fail(first.id, "unrecordable fixture rejection")
            assertEquals(ItemState.Pending, recovered.get(first.id)!!.state)
            assertEquals(ItemRefusal.NoRoom, recovered.plan(nextName, size, 7, "2".repeat(64)).second)
        } finally {
            assertTrue(journal.delete())
            journal.writeBytes(durable)
        }
        recovered.fail(first.id, "owned fixture rejection")
        assertEquals(ItemState.Failed, recovered.get(first.id)!!.state)
        val accepted = recovered.plan(nextName, size, 7, "2".repeat(64)).first!!
        made += accepted.uri!!
        assertEquals(2, recovered.discardUnfinished())
        val empty = store()
        assertTrue(empty.all().isEmpty())
        val afterDiscard = empty.plan(name(), size, 7, "3".repeat(64)).first!!
        made += afterDiscard.uri!!
    }

    /** Actual plan mapping/response, without starting a listener, creating keys or bypassing a live session. */
    private fun wire834(receiver: TransferStore, bytes: ByteArray, path: String, identity: Boolean = true,
        intent: String? = null): JSONObject {
        val file = JSONObject().put("path", path).put("size", bytes.size).put("modified", 7)
        if (identity) file.put("sha256", TransferStore.sha256(bytes))
        val body = JSONObject().put("files", JSONArray().put(file)).apply {
            if (intent != null) put("intent", intent)
        }.toString().toByteArray()
        val server = TransferServer(context, InetAddress.getLoopbackAddress(), receiver) {}
        try {
            val method = TransferServer::class.java.getDeclaredMethod("plan", Request::class.java)
            method.isAccessible = true
            val response = method.invoke(server, Request("POST", "/plan", "", emptyMap(), body)) as Response
            val output = ByteArrayOutputStream()
            response.write(output)
            receiver.all().mapNotNull { it.uri }.forEach { if (it !in made) made += it }
            return JSONObject(output.toString("UTF-8").substringAfter("\r\n\r\n"))
                .getJSONArray("files").getJSONObject(0)
        } finally { server.stop() }
    }

    @Test fun newFolderRetainsDescriptorAndMemberNames() {
        folderFidelity1189().verifyFreshFolder()
    }

    @Test fun nestedPlaylistCueAndGdiCompleteFromLaterMembersInTheSameGeneration() {
        TransferCompletionProof1200(context, journal, made) { folderReceivers1200 += it }.nested()
    }

    @Test fun stopAfterMemberPublicationRetainsDependentWorkForTheNextReceivingSession() {
        TransferCompletionProof1200(context, journal, made) { folderReceivers1200 += it }.interruptedCompletion()
    }

    @Test fun cyclicDescriptorsRemainPendingAndCompletionTerminates() {
        TransferCompletionProof1200(context, journal, made) { folderReceivers1200 += it }.cycle()
    }

    @Test fun rootlessDeclaredMemberCompletesRetainedDescriptorAcrossReconnect() {
        TransferMemberArrival1200(context, journal, made) { folderReceivers1200 += it }.verify(relativeRoot = "")
    }

    @Test fun laterMemberPublicationCompletesTheRetainedDescriptorWithoutNewIdentity() {
        TransferMemberArrival1200(context, journal, made) { folderReceivers1200 += it }.verify()
    }

    @Test fun folderMemberCollisionCannotSilentlyRenameAReferenceTarget() {
        folderFidelity1189().verifyCollision()
    }

    @Test fun normalProviderBatchPublicationHasObservableFinalNames() {
        folderFidelity1189().observeProviderBatch(false)
    }

    @Test fun failedProviderBatchPublicationRecordsItsRollbackBoundary() {
        folderFidelity1189().observeProviderBatch(true)
    }

    private fun folderFidelity1189(): TransferFolderFidelity1189 {
        val receiver = store()
        return TransferFolderFidelity1189(context, receiver, name(),
            { bytes, path -> declaredWire1200(receiver, bytes, path) }, made, journal)
    }

    /** Transport setup only for the four unchanged final-name/provider oracles. */
    private fun declaredWire1200(receiver: TransferStore, bytes: ByteArray, path: String): JSONObject {
        if (receiver !in folderReceivers1200) folderReceivers1200 += receiver
        receiver.folderIntents.begin(folderOwner1200)
        if (!DescriptorMembers.handles(path)) {
            val nonce = UUID.randomUUID().toString().replace("-", "")
            val member = TransferSource1200(path, bytes.size.toLong(), 7, TransferStore.sha256(bytes))
            val descriptor = TransferSource1200("${path.substringBeforeLast('/')}/disc.cue",
                FIDELITY_CUE.size.toLong(), 7, TransferStore.sha256(FIDELITY_CUE))
            assertNull(receiver.folderIntents.page(folderOwner1200, nonce, 2, 0, listOf(member, descriptor)) {}.refusal)
            val reply = receiver.folderIntents.seal(folderOwner1200, nonce, false)
            assertNull(reply.refusal)
            fidelityIntent1200 = checkNotNull(reply.declared).intentId
        }
        return wire834(receiver, bytes, path, intent = checkNotNull(fidelityIntent1200))
    }

    @Test fun aDifferentSourceWithTheSameMetadataStartsANewFile() {
        val receiver = store()
        val path = name()
        val original = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val first = wire834(receiver, original, path)
        val id = first.getString("id")
        assertNull(receiver.write(id, 0, original.copyOf(4), 4, TransferStore.sha256(original.copyOf(4))))
        val changed = original.copyOf().also { it[0] = 99 }
        val retry = wire834(store(), changed, path)
        assertNotEquals(id, retry.getString("id"))
        assertEquals(0L, retry.getLong("offset"))
        assertEquals(4L, receiver.get(id)!!.offset)
    }

    @Test fun aCorruptRetainedPrefixNeverBecomesTheResumeOffset() {
        val receiver = store()
        val bytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val path = name()
        val id = wire834(receiver, bytes, path).getString("id")
        assertNull(receiver.write(id, 0, bytes.copyOf(4), 4, TransferStore.sha256(bytes.copyOf(4))))
        val uri = receiver.get(id)!!.uri!!.toUri()
        context.contentResolver.openOutputStream(uri, "rwt")!!.use { it.write(byteArrayOf(9, 9, 9, 9)) }
        val retry = wire834(store(), bytes, path)
        assertNotEquals(id, retry.getString("id"))
        assertEquals(0L, retry.getLong("offset"))
        val recovered = store()
        val replacement = retry.getString("id")
        assertNull(recovered.write(replacement, 0, bytes, bytes.size, TransferStore.sha256(bytes)))
        assertTrue(recovered.publish(replacement))
        val published = recovered.get(replacement)!!.uri!!.toUri()
        val edited = bytes.copyOf().also { it[0] = 77 }
        context.contentResolver.openOutputStream(published, "rwt")!!.use { it.write(edited) }
        val afterEdit = wire834(store(), bytes, path)
        assertNotEquals(replacement, afterEdit.getString("id"))
        assertEquals(0L, afterEdit.getLong("offset"))
        assertArrayEquals(edited, context.contentResolver.openInputStream(published)!!.use { it.readBytes() })
    }

    @Test fun validChunkChecksumsCannotPublishTheWrongWholeFile() {
        val receiver = store()
        val original = byteArrayOf(1, 2, 3, 4)
        val id = wire834(receiver, original, name()).getString("id")
        val wrong = byteArrayOf(9, 8, 7, 6)
        assertNull(receiver.write(id, 0, wrong, wrong.size, TransferStore.sha256(wrong)))
        assertFalse(receiver.publish(id))
        val uri = receiver.get(id)!!.uri!!.toUri()
        context.contentResolver.query(uri, arrayOf("is_pending"), null, null, null)!!.use {
            assertTrue(it.moveToFirst())
            assertEquals(1, it.getInt(0))
        }
    }

    @Test fun missingSourceIdentityRefusesBeforeCreatingAFile() {
        val receiver = store()
        val refusal = wire834(receiver, byteArrayOf(1, 2), name(), identity = false)
        assertTrue(refusal.isNull("id"))
        assertTrue(receiver.all().isEmpty())
    }

    @Test fun anUnverifiableLegacyCheckpointRestartsWithoutAppending() {
        val receiver = store()
        val bytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val path = name()
        val id = wire834(receiver, bytes, path).getString("id")
        assertNull(receiver.write(id, 0, bytes.copyOf(4), 4, TransferStore.sha256(bytes.copyOf(4))))
        val legacy = journal.readLines().filter { it.isNotBlank() }.joinToString("\n", postfix = "\n") {
            JSONObject(it).apply { remove("sourceSha256"); remove("prefixSha256") }.toString()
        }
        journal.writeText(legacy)
        val retry = wire834(store(), bytes, path)
        assertNotEquals(id, retry.getString("id"))
        assertEquals(0L, retry.getLong("offset"))
    }

    @Test fun inspectionDoesNotWaitForAnInFlightPrefixRead() {
        val receiver = store()
        val bytes = ByteArray(96 * 1024) { (it % 251).toByte() }
        val source = TransferStore.sha256(bytes)
        val item = receiver.plan(name(), bytes.size.toLong(), 7, source).first!!
        made += item.uri!!
        val prefix = bytes.copyOf(64 * 1024)
        assertNull(receiver.write(item.id, 0, prefix, prefix.size, TransferStore.sha256(prefix)))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        val reader = Executors.newSingleThreadExecutor()
        try {
            val pending = worker.submit<Pair<TransferItem?, ItemRefusal?>> {
                receiver.plan(item.path, item.size, item.modified, source) {
                    entered.countDown()
                    assertTrue(release.await(10, TimeUnit.SECONDS))
                }
            }
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            try {
                val inspected = reader.submit<Long> {
                    assertEquals(1, receiver.all().size)
                    receiver.get(item.id)!!.offset
                }
                assertEquals(prefix.size.toLong(), inspected.get(2, TimeUnit.SECONDS))
            } finally { release.countDown() }
            assertEquals(item.id, pending.get(10, TimeUnit.SECONDS).first!!.id)
        } finally {
            release.countDown()
            worker.shutdownNow()
            reader.shutdownNow()
        }
    }

    class BrowserReceipt834(private val latch: CountDownLatch) {
        val value = AtomicReference<String?>()
        @JavascriptInterface fun complete(value: String) {
            if (this.value.compareAndSet(null, value)) latch.countDown()
        }
    }

    private fun browser834(action: String): JSONObject {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val done = CountDownLatch(1)
        val receipt = BrowserReceipt834(done)
        lateinit var view: WebView
        val setup = """
window.onerror=function(e){Proof834.complete(JSON.stringify({error:String(e)}));};
window.onunhandledrejection=function(e){Proof834.complete(JSON.stringify({error:String(e.reason)}));};
window.proofProgress834=0;
window.fetch=function(path,request){
 if(path==='/progress')window.proofProgress834++;
 if(path==='/intent')return Promise.resolve({ok:true, json:function(){return Promise.resolve({
  sealed:true, intent:'owned1200', destination:'Download/Goldenage/Received/owned1200'});}});
 if(path==='/plan')Proof834.complete(JSON.stringify({request:JSON.parse(request.body)}));
 var result=path==='/state'?{paired:true,csrf:'synthetic834'}:{files:[{id:null,refusal:'NoRoom'}]};
 return Promise.resolve({ok:true,json:function(){return Promise.resolve(result);}});
};
"""
        val script = TransferPage.SCRIPT.replace("})();", """
window.ProofApi834={send:send,fallback:fallback,fileHash:typeof fileHash==='function'?fileHash:null,
 State:typeof SHA256State==='function'?SHA256State:null};})();
""")
        val html = TransferPage.HTML.replace("<link rel=\"stylesheet\" href=\"/app.css\">", "")
            .replace("<script src=\"/app.js\"></script>", "<script>" + setup + script + action + "</script>")
        instrument.runOnMainSync {
            view = WebView(context)
            view.settings.javaScriptEnabled = true
            view.settings.blockNetworkLoads = true
            view.addJavascriptInterface(receipt, "Proof834")
            view.loadDataWithBaseURL("https://goldenage.invalid/", html, "text/html", "UTF-8", null)
        }
        try {
            assertTrue("owned browser did not finish", done.await(40, TimeUnit.SECONDS))
            val result = JSONObject(receipt.value.get()!!)
            assertFalse(result.optString("error"), result.has("error"))
            return result
        } finally { instrument.runOnMainSync { view.destroy() } }
    }

    @Test fun theBundledBrowserSendsWholeIdentityBeforePlanning() {
        val result = browser834("""
ProofApi834.send([new File([new Uint8Array([1,2,3,4])],'proof.bin',{lastModified:7})]);
""")
        val file = result.getJSONObject("request").getJSONArray("files").getJSONObject(0)
        assertEquals(TransferStore.sha256(byteArrayOf(1, 2, 3, 4)), file.optString("sha256"))
        assertEquals(4L, file.getLong("size"))
        assertEquals("proof.bin", file.getString("path"))
    }

    @Test fun theStreamingBrowserHashMatchesIndependentJavaAcrossChunkBoundaries() {
        val result = browser834("""
var size=8*1024*1024+17,clock=0;Date.now=function(){return clock;};
var generated={size:size,slice:function(start,end){return {arrayBuffer:function(){
 clock+=31000;
 var bytes=new Uint8Array(end-start);for(var i=0;i<bytes.length;i++)bytes[i]=(start+i)%251;
 return Promise.resolve(bytes.buffer);}};}};
ProofApi834.fileHash(generated,function(){}).then(function(hash){
 var vectors={};[0,55,56,63,64,65,129].forEach(function(size){
  var state=new ProofApi834.State(),bytes=new Uint8Array(size);
  for(var i=0;i<size;i++)bytes[i]=i%251;
  for(i=0;i<size;i+=7)state.update(bytes.subarray(i,Math.min(i+7,size)));
  vectors[size]=Array.from(state.finish()).map(function(x){return ('0'+x.toString(16)).slice(-2);}).join('');
 });
 Proof834.complete(JSON.stringify({hash:hash,vectors:vectors,progress:window.proofProgress834}));
});
""")
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var offset = 0
        val size = 8 * 1024 * 1024 + 17
        while (offset < size) {
            val count = minOf(buffer.size, size - offset)
            for (index in 0 until count) buffer[index] = ((offset + index) % 251).toByte()
            digest.update(buffer, 0, count)
            offset += count
        }
        assertEquals(digest.digest().joinToString("") { "%02x".format(it) }, result.getString("hash"))
        val vectors = result.getJSONObject("vectors")
        for (length in listOf(0, 55, 56, 63, 64, 65, 129)) {
            val expected = TransferStore.sha256(ByteArray(length) { (it % 251).toByte() })
            assertEquals(expected, vectors.getString(length.toString()))
        }
        assertTrue("long checking retains only the active receiving session", result.getInt("progress") > 0)
    }

    private fun recovery836(mode: String) = browser834(RECOVERY836.replace("MODE836", JSONObject.quote(mode)))

    @Test fun retryUnfinishedReplansOnlyFailuresAndKeepsAccurateProgress() {
        val result = recovery836("resume")
        assertTrue("the page needs an explicit Retry unfinished control", result.getBoolean("present"))
        assertEquals(1, result.getJSONObject("plans").getInt("finished.bin"))
        assertEquals(2, result.getJSONObject("plans").getInt("retry.bin"))
        assertEquals("[\"2\",\"2\"]", result.getJSONArray("offsets").toString())
        assertEquals("[[3,4],[3,4]]", result.getJSONArray("payloads").toString())
        assertEquals(1, result.getInt("publishes"))
        assertEquals("Done 1, skipped 1, failed 0 of 2.", result.getString("summary"))
        assertEquals(8, result.getInt("value"))
        assertEquals(8, result.getInt("maximum"))
    }

    @Test fun explicitRetryRetainsNoRoomFileAndSameFileCanBeSelectedAgain() {
        val result = recovery836("space")
        assertTrue(result.getBoolean("present"))
        assertTrue("input reset permits choosing the same file again", result.getBoolean("cleared"))
        assertTrue(result.getString("initialReasons").contains("No room: 1"))
        assertEquals(3, result.getJSONObject("plans").getInt("retry.bin"))
        assertEquals(1, result.getJSONArray("offsets").length())
        assertEquals(1, result.getInt("publishes"))
        assertEquals("Done 1, skipped 1, failed 0 of 2.", result.getString("summary"))
        assertEquals(8, result.getInt("value"))
        assertEquals(8, result.getInt("maximum"))
    }

    @Test fun nonAdvancingConflictStopsUntilExplicitRetryReplans() {
        val result = recovery836("offset")
        assertTrue(result.getBoolean("present"))
        assertEquals("no busy loop on a repeated cursor", 1, result.getInt("initialChunks"))
        assertEquals(2, result.getJSONObject("plans").getInt("retry.bin"))
        assertEquals(2, result.getJSONArray("offsets").length())
        assertEquals(1, result.getInt("publishes"))
        assertEquals("Done 1, skipped 0, failed 0 of 1.", result.getString("summary"))
        assertEquals(4, result.getInt("value"))
    }

    @Test fun uncertainPublicationRetryChecksTheReceiverWithoutSendingAgain() {
        val result = recovery836("publication")
        assertTrue(result.getBoolean("present"))
        assertEquals(2, result.getJSONObject("plans").getInt("retry.bin"))
        assertEquals(1, result.getJSONArray("offsets").length())
        assertEquals("lost response never blindly repeats publish", 1, result.getInt("publishes"))
        assertEquals("Done 0, skipped 1, failed 0 of 1.", result.getString("summary"))
        assertEquals(4, result.getInt("value"))
    }

    companion object {
        private const val RECOVERY836 = """
(async function(){
 var mode=MODE836,retry=document.getElementById('retry');
 if(!retry){Proof834.complete(JSON.stringify({present:false}));return;}
 var plans={},offsets=[],payloads=[],publishes=0,phase=0,received=false,cleared=false;
 function response(value,status){return Promise.resolve({ok:!status||status===200,status:status||200,
  json:function(){return Promise.resolve(value);}});}
 window.fetch=function(path,request){
  if(path==='/state')return response({paired:true,csrf:'synthetic836'});
  if(path==='/progress')return response({});
  if(path==='/intent')return response({sealed:true, intent:'owned1200',
   destination:'Download/Goldenage/Received/owned1200'});
  if(path==='/plan'){
   var f=JSON.parse(request.body).files[0];plans[f.path]=(plans[f.path]||0)+1;
   if(mode==='space'&&phase===0)return response({files:[{id:null,refusal:'NoRoom'}]});
   var published=f.path==='finished.bin'||received;
   return response({files:[{path:f.path,id:'own836',state:published?'Published':'Receiving',
    offset:published?4:mode==='resume'?2:0}]});
  }
  if(path.indexOf('/chunk?')===0){
   offsets.push(path.split('&offset=')[1]);payloads.push(Array.from(new Uint8Array(request.body)));
   if(offsets.length>8)return new Promise(function(){});
   if(mode==='chunkspace'&&phase===0)return response({error:'no_room',offset:0},422);
   if(mode==='resume'&&phase===0)return response({error:'unwritable',offset:2},422);
   if(mode==='offset'&&phase===0)return response({error:'offset',offset:0},409);
   return response({offset:4});
  }
  if(path==='/publish'){
   publishes++;received=true;
   if(mode==='publication'&&phase===0)return Promise.reject(new Error('owned lost response'));
   return response({published:true});
  }
  return Promise.reject(new Error('unexpected owned request '+path));
 };
 function until(check){var end=Date.now()+8000;return new Promise(function(resolve,reject){
  function poll(){if(check())resolve();else if(Date.now()>end)reject(new Error('owned retry did not settle'));
   else setTimeout(poll,10);}poll();});}
 var file=new File([new Uint8Array([1,2,3,4])],'retry.bin',{lastModified:7});
 function select(){var input=document.getElementById('files'),data=new DataTransfer();
  data.items.add(file);input.files=data.files;input.dispatchEvent(new Event('change'));cleared=input.value==='';}
 if(mode==='space')select();
 else ProofApi834.send(mode==='resume'?[new File([new Uint8Array([5,6,7,8])],
  'finished.bin',{lastModified:7}),file]:[file]);
 await until(function(){return !retry.hidden&&!retry.disabled;});
 var initialChunks=offsets.length,initialReasons=(document.getElementById('failures')||{}).textContent||'';
 phase=1;retry.click();retry.click();
 var settled=mode==='resume'?'Done 1, skipped 1, failed 0 of 2.':
  mode==='publication'?'Done 0, skipped 1, failed 0 of 1.':'Done 1, skipped 0, failed 0 of 1.';
 await until(function(){return document.getElementById('summary').textContent===settled;});
 if(mode==='space'){
  phase=2;select();
  await until(function(){return plans['retry.bin']===3&&
   document.getElementById('summary').textContent==='Done 1, skipped 1, failed 0 of 2.';});
 }
 Proof834.complete(JSON.stringify({present:true,plans:plans,offsets:offsets,payloads:payloads,publishes:publishes,
  summary:document.getElementById('summary').textContent,value:document.getElementById('bar').value,
  maximum:document.getElementById('bar').max,cleared:cleared,initialChunks:initialChunks,initialReasons:initialReasons}));
})().catch(function(error){Proof834.complete(JSON.stringify({error:String(error)}));});
"""
    }

    @After fun cleanUp() {
        folderReceivers1200.forEach { it.folderIntents.close() }
        listOf("", "-wal", "-shm", "-journal").forEach { suffix ->
            val own = File(journal.path + ".folders.db" + suffix)
            assertTrue("owned folder history cleanup", !own.exists() || own.delete())
        }
        made.forEach { uri -> runCatching { context.contentResolver.delete(uri.toUri(), null, null) } }
        journal.delete()
    }

    private fun store() = TransferStore(context, journal)
    private fun name() = "goldenage-test-${UUID.randomUUID()}/game.bin"

    @Test fun planningRefusesAnUnrecordableJournal() {
        assertTrue(journal.mkdir())
        val receiver = store()
        val (item, refusal) = receiver.plan(name(), 8, 7, TransferStore.sha256(ByteArray(8)))
        item?.uri?.let { made += it }
        assertEquals(ItemRefusal.Unwritable, refusal)
        assertNull(item)
        assertTrue(receiver.all().isEmpty())
    }

    @Test fun aChunkRefusesAnUnrecordableCheckpointAndCanBeRetried() {
        val receiver = store()
        val item = receiver.plan(name(), 8, 7, TransferStore.sha256(byteArrayOf(1, 2, 3, 4, 0, 0, 0, 0))).first!!
        made += item.uri!!
        val original = journal.readBytes()
        assertTrue(journal.delete())
        assertTrue(journal.mkdir())
        val bytes = byteArrayOf(1, 2, 3, 4)
        try {
            assertEquals("unwritable", receiver.write(item.id, 0, bytes, bytes.size, TransferStore.sha256(bytes)))
            assertEquals(0L, receiver.get(item.id)!!.offset)
        } finally {
            assertTrue(journal.delete())
            journal.writeBytes(original)
        }
        assertEquals(0L, store().get(item.id)!!.offset)
        assertNull(receiver.write(item.id, 0, bytes, bytes.size, TransferStore.sha256(bytes)))
        assertEquals(4L, store().get(item.id)!!.offset)
        assertEquals(item.id, receiver.plan(item.path, 8, 7, item.sourceSha256).first!!.id)
    }

    @Test fun publicationRefusesAnUnrecordableReceiptWithoutLosingTheCompletedFile() {
        val receiver = store()
        val bytes = byteArrayOf(9, 8, 7, 6)
        val item = receiver.plan(name(), bytes.size.toLong(), 7, TransferStore.sha256(bytes)).first!!
        made += item.uri!!
        assertNull(receiver.write(item.id, 0, bytes, bytes.size, TransferStore.sha256(bytes)))
        val original = journal.readBytes()
        assertTrue(journal.delete())
        assertTrue(journal.mkdir())
        try {
            assertFalse(receiver.publish(item.id))
            assertEquals(ItemState.Verified, receiver.get(item.id)!!.state)
            assertEquals("a visible completed file is not unfinished", 0, receiver.discardUnfinished())
            assertEquals(ItemState.Verified, receiver.get(item.id)!!.state)
        } finally {
            assertTrue(journal.delete())
            journal.writeBytes(original)
        }
        val recovered = store()
        assertEquals(ItemState.Verified, recovered.get(item.id)!!.state)
        assertTrue(recovered.publish(item.id))
        assertEquals(ItemState.Published, store().get(item.id)!!.state)
        val kept = context.contentResolver.openInputStream(item.uri.toUri())!!.use { it.readBytes() }
        assertArrayEquals(bytes, kept)
        assertEquals(item.id, recovered.plan(item.path, item.size, item.modified, item.sourceSha256).first!!.id)
    }

    @Test fun aRecordAfterATornTailSurvivesAnotherStore() {
        val first = store()
        val bytes = byteArrayOf(2, 4, 6, 8)
        val item = first.plan(name(), 4, 7, TransferStore.sha256(bytes)).first!!
        made += item.uri!!
        assertNull(first.write(item.id, 0, bytes.copyOf(2), 2, TransferStore.sha256(bytes.copyOf(2))))
        journal.appendText("{\"id\": \"torn")
        val resumed = store()
        val tail = bytes.copyOfRange(2, 4)
        assertNull(resumed.write(item.id, 2, tail, tail.size, TransferStore.sha256(tail)))
        val recovered = store().get(item.id)!!
        assertEquals(4L, recovered.offset)
        assertEquals(ItemState.Verified, recovered.state)
    }

    @Test fun onlyVerifiedBytesAdvanceAndOnlyAWholeFileIsPublishedOnce() {
        val store = store()
        val bytes = ByteArray(10) { it.toByte() }
        val (item, refusal) = store.plan(name(), 10, 1_000, TransferStore.sha256(bytes))
        assertNull(refusal)
        made += item!!.uri!!
        assertEquals("integrity", store.write(item.id, 0, bytes, 4, "0".repeat(64)))
        assertEquals("offset", store.write(item.id, 2, bytes, 4, TransferStore.sha256(bytes.copyOf(4))))
        assertEquals("length", store.write(item.id, 0, ByteArray(11), 11, TransferStore.sha256(ByteArray(11))))
        assertEquals(0L, store.get(item.id)!!.offset)
        assertFalse("a partial file is never published", store.publish(item.id))
        assertNull(store.write(item.id, 0, bytes.copyOf(4), 4, TransferStore.sha256(bytes.copyOf(4))))
        assertNull(store.write(item.id, 4, bytes.copyOfRange(4, 10), 6, TransferStore.sha256(bytes.copyOfRange(4, 10))))
        assertEquals(ItemState.Verified, store.get(item.id)!!.state)
        assertTrue(store.publish(item.id))
        val written = context.contentResolver.openInputStream(item.uri.toUri())!!.use { it.readBytes() }
        assertArrayEquals(bytes, written)
        val again = store.plan(item.path, 10, 1_000, TransferStore.sha256(bytes)).first!!
        assertEquals("a published file is never sent again", item.id, again.id)
        assertEquals(ItemState.Published, again.state)
    }

    @Test fun aResumeStartsAtTheVerifiedOffsetAndATornLineIsSkipped() {
        val first = store()
        val bytes = ByteArray(8) { (it * 3).toByte() }
        val item = first.plan(name(), 8, 7, TransferStore.sha256(bytes)).first!!
        made += item.uri!!
        assertNull(first.write(item.id, 0, bytes.copyOf(5), 5, TransferStore.sha256(bytes.copyOf(5))))
        journal.appendText("{\"id\": \"torn")
        val second = store()
        assertEquals("the journal outlives its store", 5L, second.get(item.id)!!.offset)
        assertEquals(ItemState.Receiving, second.get(item.id)!!.state)
        assertEquals("the same file resumes, never restarts", item.id,
            second.plan(item.path, 8, 7, TransferStore.sha256(bytes)).first!!.id)
        val tail = bytes.copyOfRange(5, 8)
        assertNull(second.write(item.id, 5, tail, tail.size, TransferStore.sha256(tail)))
        assertTrue(second.publish(item.id))
        assertArrayEquals(bytes, context.contentResolver.openInputStream(item.uri.toUri())!!.use { it.readBytes() })
    }

    @Test fun aBadPathCreatesNothingAndDiscardingRemovesOnlyUnfinishedWork() {
        val store = store()
        assertEquals(ItemRefusal.BadName, store.plan("../outside.bin", 1, 1).second)
        assertEquals(ItemRefusal.TooLarge, store.plan(name(), -1, 1).second)
        assertTrue("nothing was planned for a refused path", store.all().isEmpty())
        val done = store.plan(name(), 0, 1, TransferStore.sha256(byteArrayOf())).first!!
        made += done.uri!!
        assertTrue("an empty file is whole at once", store.publish(done.id))
        val pending = store.plan(name(), 4, 1, TransferStore.sha256(ByteArray(4))).first!!
        made += pending.uri!!
        assertEquals(1, store.discardUnfinished())
        assertEquals(listOf(done.id), store.all().map { it.id })
    }
}
