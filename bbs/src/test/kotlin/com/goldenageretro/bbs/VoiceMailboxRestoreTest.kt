/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs

import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.NostrEvent
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Voice-mail restoration admission (baseline 113; INV-212/270/275/369): the whole saved message list is understood before
 * any audio is looked up, so malformed metadata is never hidden behind missing or bad audio, and a duplicate caller never
 * silently replaces a message. Bad audio itself stays the separately counted recovery occurrence it always was.
 */
class VoiceMailboxRestoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val now = 1_800_000_000_000L
    private val clock = { now }
    private val voices = VoiceCheckTest()
    private val asideName = Regex("unreadable-[0-9]+-state-[ab]")

    private val stored = HashMap<String, ByteArray>()
    private val looked = mutableListOf<String>()
    private val reader: (String) -> ByteArray? = { sha -> looked += sha; stored[sha]?.copyOf() }

    private fun hex(bytes: ByteArray) = NostrEvent.hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** Read-only metadata bridge: the app's native tests cannot access BBS Kotlin internals. */
    private fun references(restored: VoiceMailbox.Restored): List<Triple<String, String, Boolean>> {
        fun field(owner: Any, name: String): Any? =
            owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)
        return (field(restored, "references") as List<*>).map { raw ->
            val reference = checkNotNull(raw)
            Triple(field(reference, "reference") as String, field(reference, "sha") as String,
                field(reference, "verified") as Boolean)
        }
    }
    /** Keeps [bytes] where the reader finds them and returns their SHA-256 name. */
    private fun keep(bytes: ByteArray) = hex(bytes).also { stored[it] = bytes }
    private fun fp(n: Int) = "%064x".format(n)
    private val greeting by lazy { keep(voices.voice(200)) }
    private fun message(n: Int, vararg changes: Pair<String, Any?>): Map<String, Any?> = linkedMapOf<String, Any?>(
        "fingerprint" to fp(n), "name" to "Caller $n", "number" to "$n", "at" to now - 1_000L * (30 - n),
        "sha256" to keep(voices.voice(40 + n)),
    ).apply { changes.forEach { (k, v) -> put(k, v) } }
    private fun form(vararg entries: Pair<String, Any?>): Map<String, Any?> =
        linkedMapOf<String, Any?>("on" to true, "greeting" to greeting, "messages" to listOf(message(1), message(2)))
            .apply { entries.forEach { (k, v) -> put(k, v) } }
    /** Through the real durable JSON, as BbsState hands it to [VoiceMailbox.restore]. */
    private fun durable(form: Map<String, Any?>): Map<String, Any?> =
        (Json.parse(Json.write(form)) as Map<*, *>).entries.associate { (k, v) -> k as String to v }
    private fun restore(form: Map<String, Any?>) = VoiceMailbox.restore(clock, durable(form), reader)

    private fun assertRefused(label: String, form: Map<String, Any?>) {
        val saved = durable(form)
        looked.clear()
        assertNull("$label: malformed metadata is refused, never partly restored", VoiceMailbox.restore(clock, saved, reader))
        assertEquals("$label: refused before any audio is looked up", emptyList<String>(), looked)
    }
    /** Refused whatever its audio: valid, missing, or present but not voice. */
    private fun assertRefusedWithAnyAudio(label: String, n: Int, vararg changes: Pair<String, Any?>) {
        val missing = "%064x".format(0xdeadL + n)
        val notVoice = keep("not voice $n".toByteArray())
        for ((kind, sha) in listOf("valid" to message(n)["sha256"], "missing" to missing, "not voice" to notVoice)) {
            assertRefused("$label with $kind audio",
                form("messages" to listOf(message(1), message(n, "sha256" to sha, *changes))))
        }
    }

    @Test fun missingOrWrongKindMessagesAreRefusedWithoutAudioLookups() {
        assertRefused("messages missing", form() - "messages")
        for (bad in listOf(null, "none", 5L, true, mapOf("fingerprint" to fp(1)))) assertRefused("messages=$bad", form("messages" to bad))
    }

    @Test fun moreThanTwentyMessagesAreRefusedBeforeGreetingOrMessageAudio() {
        for (count in listOf(VoiceMailbox.MAX_MESSAGES + 1, 40)) {
            assertRefused("$count messages", form("messages" to (1..count).map { message(it) }))
        }
    }

    @Test fun aDuplicateCallerFingerprintIsRefusedBeforeAudioRatherThanReplacingAMessage() {
        val first = message(1)
        for (second in listOf(message(2, "fingerprint" to fp(1)), message(2, "fingerprint" to fp(1), "name" to "Replacement"), first)) {
            assertRefused("duplicate ${second["name"]}", form("messages" to listOf(first, second)))
        }
    }

    @Test fun missingOrWrongKindNameIsRefusedEvenWhenItsAudioIsMissingOrInvalid() {
        assertRefusedWithAnyAudio("name missing", 3, "name" to null)
        for (bad in listOf(5L, true, listOf("Caller"), mapOf("n" to "Caller"))) assertRefusedWithAnyAudio("name=$bad", 3, "name" to bad)
        assertRefused("name absent", form("messages" to listOf(message(1), message(3) - "name")))
    }

    @Test fun missingOrWrongKindNumberIsRefusedEvenWhenItsAudioIsMissingOrInvalid() {
        assertRefusedWithAnyAudio("number null", 3, "number" to null)
        for (bad in listOf(5L, false, listOf("3"), mapOf("n" to "3"))) assertRefusedWithAnyAudio("number=$bad", 3, "number" to bad)
        assertRefused("number absent", form("messages" to listOf(message(1), message(3) - "number")))
    }

    @Test fun missingOrWrongKindTimestampIsRefusedWithoutNumericCoercion() {
        assertRefusedWithAnyAudio("at null", 3, "at" to null)
        for (bad in listOf("$now", true, listOf(now), mapOf("at" to now))) assertRefusedWithAnyAudio("at=$bad", 3, "at" to bad)
        assertRefused("at absent", form("messages" to listOf(message(1), message(3) - "at")))
    }

    @Test fun wrongKindDigestIsRefusedButADigestStringOfInvalidContentStaysAnAudioIncident() {
        for (bad in listOf(null, 5L, true, listOf(greeting))) {
            assertRefused("sha256=$bad", form("messages" to listOf(message(1), message(3, "sha256" to bad))))
        }
        assertRefused("sha256 absent", form("messages" to listOf(message(1), message(3) - "sha256")))
        for (content in listOf("not-a-digest", greeting.uppercase(), "")) {
            looked.clear()
            val restored = restore(form("messages" to listOf(message(1), message(3, "sha256" to content))))
            assertNotNull("digest '$content' is an audio occurrence, not a malformed state", restored)
            assertEquals(1, restored!!.skipped)
            assertTrue(content in looked)
            assertEquals(Triple("message:${fp(3)}", content, false), references(restored).last())
            assertEquals(listOf(fp(1)), restored.mailbox.messages().map { it.fingerprint })
        }
    }

    @Test fun invalidFingerprintsAndNonMapRecordsAreRefusedBeforeAudio() {
        for (bad in listOf(null, 5L, "", "%064X".format(0xabcL), fp(3).dropLast(1), fp(3) + "0", "g" + fp(3).drop(1))) {
            assertRefused("fingerprint=$bad", form("messages" to listOf(message(1), message(3, "fingerprint" to bad))))
        }
        assertRefused("fingerprint absent", form("messages" to listOf(message(1), message(3) - "fingerprint")))
        for (bad in listOf(fp(3), 5L, true, null, listOf(fp(3)))) assertRefused("record=$bad", form("messages" to listOf(message(1), bad)))
    }

    @Test fun aMalformedLaterRecordIsRefusedBeforeEarlierGreetingOrMessageAudio() {
        val later = listOf(message(3, "name" to 5L), message(3, "at" to "soon"), message(3, "fingerprint" to fp(1)), message(3, "number" to null))
        for (bad in later) assertRefused("later $bad", form("messages" to listOf(message(1), message(2), bad)))
    }

    @Test fun wrongKindOnWithoutAGreetingIsRefusedAndTrueWithoutAGreetingStaysOff() {
        for (greetingForm in listOf<Map<String, Any?>>(form() - "greeting", form("greeting" to null))) {
            for (bad in listOf("true", 1L, 0L, listOf(true), mapOf("on" to true))) {
                assertRefused("on=$bad without greeting", greetingForm + ("on" to bad))
            }
            val restored = restore(greetingForm + ("on" to true))
            assertNotNull(restored)
            assertFalse("on without a greeting stays off (INV-212)", restored!!.mailbox.on)
            assertEquals(0, restored.skipped)
        }
    }

    @Test fun wrongKindOnWithAMissingOrInvalidGreetingIsRefused() {
        val missing = "%064x".format(0xbeefL)
        val notVoice = keep("not a greeting".toByteArray())
        for (sha in listOf(missing, notVoice, "not-a-digest")) {
            for (bad in listOf("true", 1L, listOf(true), mapOf("on" to true))) {
                assertRefused("on=$bad greeting=$sha", form("greeting" to sha, "on" to bad))
            }
        }
    }

    @Test fun legacyAbsentOrNullOnStaysSupportedOnlyWithoutAVerifiedGreetingAndBooleansAreKept() {
        val missing = "%064x".format(0xbeefL)
        for (greetingValue in listOf(null, missing)) for (absent in listOf(true, false)) {
            val base = form("greeting" to greetingValue)
            val restored = restore(if (absent) base - "on" else base + ("on" to null))
            assertNotNull("legacy on ${if (absent) "absent" else "null"} with greeting $greetingValue", restored)
            assertFalse(restored!!.mailbox.on)
            assertEquals(2, restored.mailbox.messages().size)
        }
        assertNull("a verified greeting needs its saved on/off", restore(form() - "on"))
        assertNull("a verified greeting needs its saved on/off", restore(form("on" to null)))
        for (on in listOf(true, false)) assertEquals(on, restore(form("on" to on))!!.mailbox.on)
    }

    @Test fun aValidFormWithExtraFieldsCleanedNamesExactTimesOrderAndExpiryRoundTripsWithoutWrites() {
        val expired = message(4, "at" to now - VoiceMailbox.KEEP_MS)
        val lastMoment = message(5, "at" to now - VoiceMailbox.KEEP_MS + 1, "name" to "  Zoë \u202e🎮  ", "future" to "kept admissible")
        val newest = message(6, "at" to now, "name" to "ポケモン")
        val restored = restore(form("messages" to listOf(message(1), expired, lastMoment, newest), "future" to mapOf("n" to 1L)))
        assertNotNull(restored)
        val box = restored!!.mailbox
        assertTrue(box.on)
        assertEquals(0, restored.skipped)
        assertEquals("newest first; the expired one is gone", listOf(fp(6), fp(5), fp(1)), box.messages().map { it.fingerprint })
        assertEquals(listOf(now, now - VoiceMailbox.KEEP_MS + 1, now - 29_000L), box.messages().map { it.at })
        assertEquals(listOf("ポケモン", CallFrame.cleanName("  Zoë \u202e🎮  "), "Caller 1"), box.messages().map { it.name })
        assertArrayEquals(stored[newest["sha256"]], box.messages().first().audio)

        val dir = temp.newFolder()
        val first = BbsState.open(BbsStateStore(dir, syncFolder = {}), clock)
        first.voice.setGreeting(voices.voice(200)); first.voice.turnOn()
        first.voice.leave(ByteArray(32) { 1 }, "Mike", "1", voices.voice(60))
        first.persist()
        val writer = BbsStateStore(dir, syncFolder = {})
        val loaded = (writer.load() as BbsStateStore.Load.Loaded).state
        val voice = (loaded["voice"] as Map<*, *>).entries.associate { (k, v) -> k as String to v } + ("future" to true)
        writer.save(loaded + ("voice" to voice))
        fun slots() = BbsStateStore.SLOTS.associateWith { File(dir, it).readBytes().toList() }
        val before = slots()
        val state = BbsState.open(BbsStateStore(dir, syncFolder = {}), clock)
        assertTrue(state.notices.isEmpty())
        assertEquals(listOf("Mike"), state.voice.messages().map { it.name })
        assertEquals("opening never rewrites a supported state", before, slots())
        state.persist()
        assertEquals("an unchanged restored state is not written", before, slots())
    }

    @Test fun badMissingOrMismatchedAudioKeepsSkippedCountsAndExactRecoveryReferences() {
        val missing = "%064x".format(0xbeefL)
        val notVoice = keep("valid hash, not voice".toByteArray())
        val mismatched = "%064x".format(0xfeedL).also { stored[it] = voices.voice(70) }
        val good = message(4)
        val restored = restore(form("greeting" to missing, "messages" to listOf(message(1, "sha256" to missing),
            message(2, "sha256" to notVoice), message(3, "sha256" to mismatched), good)))
        assertNotNull(restored)
        assertEquals(4, restored!!.skipped)
        assertFalse(restored.mailbox.on)
        assertEquals(listOf(fp(4)), restored.mailbox.messages().map { it.fingerprint })
        assertEquals(listOf(Triple("greeting", missing, false),
            Triple("message:${fp(1)}", missing, false),
            Triple("message:${fp(2)}", notVoice, false),
            Triple("message:${fp(3)}", mismatched, false),
            Triple("message:${fp(4)}", good["sha256"] as String, true)), references(restored))
    }

    @Test fun anActualAudioReadFailurePropagatesUnchangedWithoutARestoredMailbox() {
        val failure = IOException("test-owned audio read failure")
        for (target in listOf(greeting, message(2)["sha256"] as String)) {
            val saved = durable(form())
            val failing: (String) -> ByteArray? = { sha -> if (sha == target) throw failure else stored[sha] }
            try {
                VoiceMailbox.restore(clock, saved, failing)
                fail("an actual read failure must not yield a restored mailbox")
            } catch (e: IOException) {
                assertSame(failure, e)
            }
        }
    }

    @Test fun aRealMalformedNestedVoiceFormKeepsOriginalsAndPayloadsAndItsNoticeUntilExactDurableAcknowledgment() {
        val dir = temp.newFolder()
        val first = BbsState.open(BbsStateStore(dir, syncFolder = {}), clock)
        first.voice.setGreeting(voices.voice(200)); first.voice.turnOn()
        first.voice.leave(ByteArray(32) { 1 }, "Mike", "1", voices.voice(60))
        first.voice.leave(ByteArray(32) { 2 }, "Ann", "2", voices.voice(61))
        first.persist()
        val writer = BbsStateStore(dir, syncFolder = {})
        val loaded = (writer.load() as BbsStateStore.Load.Loaded).state
        val voice = (loaded["voice"] as Map<*, *>).entries.associate { (k, v) -> k as String to v }
        val messages = voice["messages"] as List<*>
        // Ann's message under Mike's fingerprint: last-value replacement would silently lose Mike's message.
        val impostor = (messages[1] as Map<*, *>).entries.associate { (k, v) -> k as String to v } +
            ("fingerprint" to (messages[0] as Map<*, *>)["fingerprint"])
        writer.save(loaded + ("voice" to voice + ("messages" to listOf(messages[0], impostor))))
        val before = dir.listFiles()!!.filter { it.isFile }.associate { it.name to it.readBytes().toList() }
        val opened = BbsState.open(BbsStateStore(dir, syncFolder = {}), clock)
        assertEquals(2, (opened.notices.single() as BbsState.Notice.Unreadable).keptAside)
        assertTrue(opened.voice.messages().isEmpty())
        val after = dir.listFiles()!!.filter { it.isFile }.associate { it.name to it.readBytes().toList() }
        val aside = after.filterKeys { it.matches(asideName) }
        assertEquals("both checksummed originals kept exactly", BbsStateStore.SLOTS.map { before[it] }.toSet(), aside.values.toSet())
        assertEquals("owned audio untouched and no audio incident recorded", before - BbsStateStore.SLOTS, after - aside.keys)
        opened.name = "Edited after damage"; opened.persist()
        val fresh = BbsState.open(BbsStateStore(dir, syncFolder = {}), clock)
        assertEquals(2, (fresh.notices.single() as BbsState.Notice.Unreadable).keptAside)
        assertEquals("Edited after damage", fresh.name)
        assertFalse("a copied list cannot acknowledge", fresh.acknowledgeUnreadable(fresh.notices.toList()))
        assertTrue(fresh.acknowledgeUnreadable(fresh.notices))
        assertTrue(BbsState.open(BbsStateStore(dir, syncFolder = {}), clock).notices.isEmpty())
        assertEquals("originals never changed", aside, dir.listFiles()!!.filter { it.isFile && it.name.matches(asideName) }
            .associate { it.name to it.readBytes().toList() })
    }
}
