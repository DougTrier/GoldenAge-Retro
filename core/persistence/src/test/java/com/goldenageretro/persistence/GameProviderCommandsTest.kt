/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import com.goldenageretro.persistence.providers.GameProviderLocator
import com.goldenageretro.persistence.providers.GameProviderLocatorCodec
import com.goldenageretro.persistence.providers.LocalGameLocator
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Freezing provider commands (baseline 294; INV-03/04/26/27/89–96/117/118). Each case builds commands from fixed
 * literal fields and states, independently of the implementation, whether freezing admits them, what the frozen form
 * holds and which commands must or must not share a digest. Pure JVM fixtures; no database or Android.
 */
class GameProviderCommandsTest {
    private val generation = UUID.fromString("11111111-1111-4111-8111-111111111111")
    private val operation = UUID.fromString("22222222-2222-4222-8222-222222222222")
    private val instanceId = UUID.fromString("33333333-3333-4333-8333-333333333333")
    private val gameA = UUID.fromString("44444444-4444-4444-8444-444444444444")
    private val gameB = UUID.fromString("55555555-5555-4555-8555-555555555555")
    private val target1 = UUID.fromString("7fffffff-ffff-4fff-bfff-ffffffffffff")
    private val target2 = UUID.fromString("80000000-0000-4000-8000-000000000000")
    private val target3 = UUID.fromString("0aaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")

    private fun command(action: ProviderAction, epoch: Long = 3, at: Long = 9_000,
        generation: UUID = this.generation, operation: UUID = this.operation) =
        GameProviderCommand(generation, epoch, operation, at, action)

    private fun configure(label: String = "Living room PC", kind: GameProviderKind = GameProviderKind.ANDROID,
        expected: Long = 0, id: UUID = instanceId) =
        ProviderAction.Configure(GameProviderInstance(id, kind, label), expected)

    private fun observation(target: UUID = target1, game: UUID = gameA, link: Long = 2, item: String = "item-1",
        label: String = "Racer", locator: GameProviderLocator = AndroidGameLocator("com.studio.racer",
            "com.studio.racer.Main", 0), expected: Long = 0) =
        ProviderObservation(target, game, link, item, label, locator, expected)

    private fun observe(vararg observations: ProviderObservation, configuration: Long = 5, id: UUID = instanceId) =
        ProviderAction.Observe(id, configuration, observations.toList())

    private fun choose(target: UUID? = target1, game: UUID = gameA, link: Long = 2, expected: Long = 0) =
        ProviderAction.Choose(game, link, target, expected)

    private fun frozen(action: ProviderAction, epoch: Long = 3) =
        requireNotNull(GameProviderCommands.freeze(command(action, epoch))) { "expected an admitted command" }

    private fun digests(actions: List<GameProviderCommand>): Set<String> =
        actions.map { requireNotNull(GameProviderCommands.freeze(it)).digest }.toSet()

    @Test
    fun `configure freezes exactly and its digest binds every envelope and action field`() {
        val base = command(configure())
        val held = requireNotNull(GameProviderCommands.freeze(base))
        val action = held.action as FrozenProviderAction.Configure
        assertEquals(listOf(generation, 3L, operation, 9_000L), listOf(held.generation, held.epoch,
            held.operationId, held.committedAtMillis))
        assertEquals(GameProviderInstance(instanceId, GameProviderKind.ANDROID, "Living room PC"), action.instance)
        assertEquals(0L, action.expectedRevision)
        assertEquals(ProviderActionKind.CONFIGURE, action.kind)
        assertEquals("repeatable", held.digest, GameProviderCommands.freeze(command(configure()))!!.digest)
        assertTrue(held.digest.matches(Regex("[0-9a-f]{64}")))
        val variants = listOf(base, command(configure(), generation = gameB), command(configure(), epoch = 4),
            command(configure(), operation = gameB), command(configure(), at = 9_001),
            command(configure(id = gameB)), command(configure(kind = GameProviderKind.MOONLIGHT)),
            command(configure(label = "Living room PC ")), command(configure(expected = 7)))
        assertEquals("every field changes the digest", variants.size, digests(variants).size)
    }

    @Test
    fun `choose keeps an explicit unset distinct from every target`() {
        val unset = frozen(choose(target = null))
        assertNull((unset.action as FrozenProviderAction.Choose).targetId)
        assertEquals(ProviderActionKind.CHOOSE, unset.action.kind)
        val chosen = frozen(choose(target = target1)).action as FrozenProviderAction.Choose
        assertEquals(listOf(gameA, 2L, target1, 0L), listOf(chosen.gameId, chosen.identityLinkRevision,
            chosen.targetId, chosen.expectedRevision))
        val variants = listOf(command(choose(target = null)), command(choose(target = target1)),
            command(choose(target = target2)), command(choose(game = gameB)), command(choose(link = 3)),
            command(choose(expected = 4)), command(choose(target = null, expected = 4)))
        assertEquals(variants.size, digests(variants).size)
        assertTrue("actions of different kinds never collide",
            frozen(choose()).digest != frozen(configure()).digest)
    }

    @Test
    fun `observe copies, sorts by target UUID text and is independent of input order`() {
        val records = listOf(observation(target = target2, item = "b"), observation(target = target1, item = "a"),
            observation(target = target3, game = gameB, item = "c"))
        val orders = listOf(records, records.reversed(), listOf(records[1], records[2], records[0]))
        val results = orders.map { frozen(observe(*it.toTypedArray())) }
        assertEquals("one digest for every order", 1, results.map { it.digest }.toSet().size)
        for (result in results) {
            val action = result.action as FrozenProviderAction.Observe
            assertEquals(ProviderActionKind.OBSERVE, action.kind)
            assertEquals(listOf(instanceId, 5L), listOf(action.instanceId, action.configurationRevision))
            // Canonical text order puts 0aaa… first and 7fff… before 8000…, unlike signed UUID comparison.
            assertEquals(listOf(target3, target1, target2), action.observations.map { it.targetId })
        }
        val first = (results[0].action as FrozenProviderAction.Observe).observations.first { it.targetId == target1 }
        val expectedBytes = GameProviderLocatorCodec.encode(
            AndroidGameLocator("com.studio.racer", "com.studio.racer.Main", 0))!!
        assertArrayEquals(expectedBytes, first.locatorBytes())
        assertEquals(java.security.MessageDigest.getInstance("SHA-256").digest(expectedBytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }, first.locatorDigest)
        assertEquals(listOf(gameA, 2L, "a", "Racer", 0L), listOf(first.gameId, first.identityLinkRevision,
            first.itemId, first.observedLabel, first.expectedObservationRevision))
    }

    @Test
    fun `observe digest binds every observation field and its exact locator bytes`() {
        val variants = listOf(observe(observation()), observe(observation(target = target2)),
            observe(observation(game = gameB)), observe(observation(link = 3)), observe(observation(item = "item-2")),
            observe(observation(label = "Racer HD")), observe(observation(expected = 6)),
            observe(observation(locator = AndroidGameLocator("com.studio.racer", "com.studio.racer.Alt", 0))),
            observe(observation(locator = AndroidGameLocator("com.studio.racer", "com.studio.racer.Main", 10))),
            observe(observation(locator = LocalGameLocator(gameB))), observe(observation(), configuration = 6),
            observe(observation(), id = gameB), observe(observation(), observation(target = target2, item = "item-2")))
        assertEquals(variants.size, digests(variants.map { command(it) }).size)
    }

    @Test
    fun `nonpositive epochs, links and configurations and negative revisions or times are refused`() {
        val refused = listOf(command(configure(), epoch = 0), command(configure(), epoch = -1),
            command(configure(), at = -1), command(configure(expected = -1)), command(choose(link = 0)),
            command(choose(link = -2)), command(choose(expected = -1)),
            command(observe(observation(), configuration = 0)), command(observe(observation(link = 0))),
            command(observe(observation(expected = -1))))
        for (refusal in refused) assertNull("$refusal", GameProviderCommands.freeze(refusal))
        assertNotNull("zero time and expected revisions are valid", GameProviderCommands.freeze(command(choose(
            target = null, expected = 0), at = 0)))
    }

    @Test
    fun `text must be exact, control-free, well formed and within code point and byte bounds`() {
        val v = GameProviderCommands::validText
        assertTrue(v("Racer", 256, 1024))
        assertTrue("surrounding spaces are kept, not trimmed", v("  Racer  ", 256, 1024))
        assertTrue("a paired surrogate is one code point", v("Racer 😀", 256, 1024))
        for (bad in listOf("", "   ", "Two\nlines", "Tab\t", "Del\u007F", "C1\u0085", "lone \uD83D", "lone \uDE00")) {
            assertFalse("'$bad'", v(bad, 256, 1024))
        }
        assertTrue("256 four-byte code points is exactly 1024 bytes", v("😀".repeat(256), 256, 1024))
        assertFalse("257 code points", v("a".repeat(257), 256, 1024))
        assertFalse("1026 bytes within 342 code points", v("€".repeat(342), 1024, 1024))
        assertTrue(v("😀".repeat(1024), 1024, 4096))
        assertFalse(v("😀".repeat(1025), 1024, 4096))
        // Through freezing, each text bound applies to its own field, and the admitted text is kept exactly.
        val kept = frozen(observe(observation(label = "  Racer  ", item = " item 1 ")))
        val o = (kept.action as FrozenProviderAction.Observe).observations.single()
        assertEquals(listOf("  Racer  ", " item 1 "), listOf(o.observedLabel, o.itemId))
        assertNull(GameProviderCommands.freeze(command(observe(observation(label = "x".repeat(257))))))
        assertNull(GameProviderCommands.freeze(command(observe(observation(item = "i".repeat(1025))))))
        assertNull(GameProviderCommands.freeze(command(observe(observation(label = "lone \uD83D")))))
        assertNull(GameProviderCommands.freeze(command(configure(label = "Room\u0000"))))
        // Item IDs also keep the public GameProviderTarget's 1024 UTF-16 unit limit: 512 supplementary code points
        // (1024 units, 2048 bytes) are admitted and 513 (1026 units) refused, though both fit the point/byte bounds.
        assertNotNull(GameProviderCommands.freeze(command(observe(observation(item = "😀".repeat(512))))))
        assertNull(GameProviderCommands.freeze(command(observe(observation(item = "😀".repeat(513))))))
        assertNotNull(GameProviderCommands.freeze(command(observe(observation(item = "i".repeat(1024))))))
        // An observed label is not a target field: 256 supplementary code points (512 units, 1024 bytes) are admitted.
        assertNotNull(GameProviderCommands.freeze(command(observe(observation(label = "😀".repeat(256))))))
        assertNull(GameProviderCommands.freeze(command(observe(observation(label = "😀".repeat(257))))))
        // An instance label keeps its constructor's 256 UTF-16 units and the new point/byte bounds together.
        assertNotNull(GameProviderCommands.freeze(command(configure(label = "😀".repeat(128)))))
    }

    @Test
    fun `duplicate target or item ownership and unsupported locators are refused`() {
        assertNull("one target twice", GameProviderCommands.freeze(command(observe(observation(item = "a"),
            observation(item = "b")))))
        assertNull("one item twice", GameProviderCommands.freeze(command(observe(observation(target = target1),
            observation(target = target2)))))
        val unregistered = object : GameProviderLocator { override val kind = GameProviderKind.ANDROID }
        assertNull("no registered encoding", GameProviderCommands.freeze(command(observe(observation(
            locator = unregistered)))))
    }

    @Test
    fun `observation lists are bounded before they are copied or iterated`() {
        assertNull("empty", GameProviderCommands.freeze(command(ProviderAction.Observe(instanceId, 5, emptyList()))))
        val oversized = object : AbstractList<ProviderObservation>() {
            override val size = 65
            override fun get(index: Int): ProviderObservation = error("an oversized list must not be read")
        }
        assertNull(GameProviderCommands.freeze(command(ProviderAction.Observe(instanceId, 5, oversized))))
        val lying = object : AbstractList<ProviderObservation>() {
            override val size = 1
            override fun get(index: Int): ProviderObservation = observation()
            override fun iterator(): Iterator<ProviderObservation> =
                listOf(observation(), observation(target = target2, item = "item-2")).iterator()
        }
        assertNull("a list yielding more than it reports",
            GameProviderCommands.freeze(command(ProviderAction.Observe(instanceId, 5, lying))))
        val full = (0 until 64).map { observation(target = UUID(0, it.toLong() + 1), item = "item-$it") }
        assertNotNull("exactly 64", GameProviderCommands.freeze(command(observe(*full.toTypedArray()))))
        val over = full + observation(target = UUID(0, 99), item = "item-99")
        assertNull("65", GameProviderCommands.freeze(command(observe(*over.toTypedArray()))))
    }

    @Test
    fun `later changes to the caller's list or a returned buffer cannot alter the frozen command`() {
        val records = mutableListOf(observation(target = target1, item = "a"),
            observation(target = target2, item = "b"))
        val held = requireNotNull(GameProviderCommands.freeze(command(ProviderAction.Observe(instanceId, 5, records))))
        val expected = frozen(observe(observation(target = target1, item = "a"), observation(target = target2,
            item = "b"))).digest
        records.clear()
        records += observation(target = target3, item = "c")
        val action = held.action as FrozenProviderAction.Observe
        assertEquals(listOf(target1, target2), action.observations.map { it.targetId })
        assertEquals(expected, held.digest)
        val buffer = action.observations.first().locatorBytes()
        buffer.fill(0)
        assertArrayEquals(GameProviderLocatorCodec.encode(
            AndroidGameLocator("com.studio.racer", "com.studio.racer.Main", 0)), action.observations.first().locatorBytes())
    }

    @Test
    fun `canonical UUID text and SHA-256 helpers are exact`() {
        assertTrue(GameProviderCommands.canonicalUuid("80000000-0000-4000-8000-000000000000"))
        for (bad in listOf("80000000-0000-4000-8000-00000000000A", "{80000000-0000-4000-8000-000000000000}",
            "80000000000040008000000000000000", "8-0-4-8-0", "")) {
            assertFalse(bad, GameProviderCommands.canonicalUuid(bad))
        }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            GameProviderCommands.sha256("abc".toByteArray(Charsets.US_ASCII)))
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            GameProviderCommands.sha256(ByteArray(0)))
    }

    // ADMIT (baseline 296): canonical provider birth or presence-only reaffirmation of one exact source group.

    private fun birthTarget(target: UUID = target1, item: String = "item-1", label: String = "Racer",
        locator: GameProviderLocator = AndroidGameLocator("com.studio.racer", "com.studio.racer.Main", 0),
        expected: Long = 0) = ProviderBirthTarget(target, item, label, locator, expected)

    private fun admit(vararg targets: ProviderBirthTarget, id: UUID = instanceId, configuration: Long = 5,
        game: UUID = gameA, group: String = "com.studio.racer@0", binding: Long = 0, link: Long = 0) =
        ProviderAction.Admit(id, configuration, game, group, binding, link, targets.toList())

    @Test
    fun `admit freezes a birth with every target owned by the enclosing game and link`() {
        val held = frozen(admit(birthTarget(target = target2, item = "b"), birthTarget(target = target1, item = "a",
            locator = AndroidGameLocator("com.studio.racer", "com.studio.racer.Alt", 0))))
        val action = held.action as FrozenProviderAction.Admit
        assertEquals(ProviderActionKind.ADMIT, action.kind)
        assertEquals(listOf(instanceId, 5L, gameA, "com.studio.racer@0", 0L, 0L), listOf(action.instanceId,
            action.configurationRevision, action.gameId, action.gameItemId, action.expectedBindingRevision,
            action.identityLinkRevision))
        assertEquals("sorted by canonical target text", listOf(target1, target2),
            action.observations.map { it.targetId })
        for (o in action.observations) {
            assertEquals("every target belongs to the enclosing game", gameA, o.gameId)
            assertEquals("and to its link revision", 0L, o.identityLinkRevision)
            assertEquals(0L, o.expectedObservationRevision)
            assertEquals(GameProviderCommands.sha256(o.locatorBytes()), o.locatorDigest)
        }
        assertArrayEquals(GameProviderLocatorCodec.encode(AndroidGameLocator("com.studio.racer",
            "com.studio.racer.Alt", 0)), action.observations.first().locatorBytes())
        val reaffirmed = frozen(admit(birthTarget(expected = 9), binding = 7, link = 6)).action as
            FrozenProviderAction.Admit
        assertEquals(listOf(7L, 6L), listOf(reaffirmed.expectedBindingRevision, reaffirmed.identityLinkRevision))
        assertEquals(listOf(6L, 9L), reaffirmed.observations.single().let {
            listOf(it.identityLinkRevision, it.expectedObservationRevision) })
    }

    @Test
    fun `admit digest binds every envelope, ownership, revision and target field`() {
        val variants = listOf(
            command(admit(birthTarget())), command(admit(birthTarget()), epoch = 4),
            command(admit(birthTarget()), at = 9_001), command(admit(birthTarget()), operation = gameB),
            command(admit(birthTarget()), generation = gameB), command(admit(birthTarget(), id = gameB)),
            command(admit(birthTarget(), configuration = 6)), command(admit(birthTarget(), game = gameB)),
            command(admit(birthTarget(), group = "com.studio.racer@10")),
            command(admit(birthTarget(), binding = 3, link = 2)), command(admit(birthTarget(), binding = 4, link = 2)),
            command(admit(birthTarget(), binding = 3, link = 5)), command(admit(birthTarget(target = target2))),
            command(admit(birthTarget(item = "item-2"))), command(admit(birthTarget(label = "Racer HD"))),
            command(admit(birthTarget(expected = 1))),
            command(admit(birthTarget(locator = AndroidGameLocator("com.studio.racer", "com.studio.racer.Main", 10)))),
            command(admit(birthTarget(), birthTarget(target = target2, item = "item-2"))))
        assertEquals("every field changes the digest", variants.size, digests(variants).size)
        assertTrue("ADMIT never shares a digest with the equivalent Observe",
            frozen(admit(birthTarget(), binding = 3, link = 2)).digest !=
                frozen(observe(observation(link = 2))).digest)
    }

    @Test
    fun `admit accepts only a new birth at zero or an existing binding at exact positive revisions`() {
        assertNotNull("new birth", GameProviderCommands.freeze(command(admit(birthTarget()))))
        assertNotNull("existing binding", GameProviderCommands.freeze(command(admit(birthTarget(), binding = 2,
            link = 3))))
        val refused = listOf(admit(birthTarget(), binding = 0, link = 1), admit(birthTarget(), binding = 1, link = 0),
            admit(birthTarget(), binding = -1, link = -1), admit(birthTarget(), binding = 2, link = -1),
            admit(birthTarget(), configuration = 0), admit(birthTarget(), configuration = -5),
            admit(birthTarget(expected = -1)))
        for (action in refused) assertNull("$action", GameProviderCommands.freeze(command(action)))
        assertNull("the envelope rules apply to ADMIT", GameProviderCommands.freeze(command(admit(birthTarget()),
            epoch = 0)))
    }

    @Test
    fun `admit target order does not change its digest but a changed target set does`() {
        val one = birthTarget(target = target2, item = "b")
        val two = birthTarget(target = target1, item = "a")
        val three = birthTarget(target = target3, item = "c")
        val orders = listOf(listOf(one, two, three), listOf(three, two, one), listOf(two, three, one))
        assertEquals(1, orders.map { frozen(admit(*it.toTypedArray())).digest }.toSet().size)
        assertEquals(listOf(target3, target1, target2),
            (frozen(admit(one, two, three)).action as FrozenProviderAction.Admit).observations.map { it.targetId })
        val sets = listOf(listOf(one, two, three), listOf(one, two), listOf(one, two, three.copy(observedLabel = "Changed")))
        assertEquals(sets.size, sets.map { frozen(admit(*it.toTypedArray())).digest }.toSet().size)
    }

    @Test
    fun `admit text, locator, duplicate ownership and size bounds are refused before admission`() {
        fun refused(action: ProviderAction.Admit) =
            // Formatting the entire action would enumerate the deliberately hostile oversized list.
            assertNull("admit refusal", GameProviderCommands.freeze(command(action)))
        for (group in listOf("", "  ", "group\n1", "lone \uD83D", "😀".repeat(513), "g".repeat(1025))) {
            refused(admit(birthTarget(), group = group))
        }
        assertNotNull(GameProviderCommands.freeze(command(admit(birthTarget(), group = "😀".repeat(512)))))
        assertNotNull(GameProviderCommands.freeze(command(admit(birthTarget(), group = "g".repeat(1024)))))
        assertNotNull("surrounding spaces kept", GameProviderCommands.freeze(command(admit(birthTarget(),
            group = " group "))))
        refused(admit(birthTarget(item = "😀".repeat(513))))
        refused(admit(birthTarget(item = "Tab\t")))
        refused(admit(birthTarget(label = "x".repeat(257))))
        refused(admit(birthTarget(label = "C1\u0085")))
        assertNotNull(GameProviderCommands.freeze(command(admit(birthTarget(label = "😀".repeat(256))))))
        refused(admit(birthTarget(locator = object : GameProviderLocator {
            override val kind = GameProviderKind.ANDROID
        })))
        refused(admit(birthTarget(item = "a"), birthTarget(item = "b")))
        refused(admit(birthTarget(target = target1), birthTarget(target = target2)))
        refused(ProviderAction.Admit(instanceId, 5, gameA, "g", 0, 0, emptyList()))
        val oversized = object : AbstractList<ProviderBirthTarget>() {
            override val size = 65
            override fun get(index: Int): ProviderBirthTarget = error("an oversized list must not be read")
        }
        refused(ProviderAction.Admit(instanceId, 5, gameA, "g", 0, 0, oversized))
        val lying = object : AbstractList<ProviderBirthTarget>() {
            override val size = 1
            override fun get(index: Int): ProviderBirthTarget = birthTarget()
            override fun iterator(): Iterator<ProviderBirthTarget> =
                listOf(birthTarget(), birthTarget(target = target2, item = "item-2")).iterator()
        }
        refused(ProviderAction.Admit(instanceId, 5, gameA, "g", 0, 0, lying))
        val full = (0 until 64).map { birthTarget(target = UUID(0, it.toLong() + 1), item = "item-$it") }
        assertNotNull("exactly 64", GameProviderCommands.freeze(command(admit(*full.toTypedArray()))))
        refused(admit(*(full + birthTarget(target = UUID(0, 99), item = "item-99")).toTypedArray()))
    }

    @Test
    fun `admit copies the caller's target list`() {
        val targets = mutableListOf(birthTarget(target = target1, item = "a"), birthTarget(target = target2,
            item = "b"))
        val held = requireNotNull(GameProviderCommands.freeze(command(ProviderAction.Admit(instanceId, 5, gameA,
            "g", 0, 0, targets))))
        val expected = frozen(ProviderAction.Admit(instanceId, 5, gameA, "g", 0, 0,
            listOf(birthTarget(target = target1, item = "a"), birthTarget(target = target2, item = "b")))).digest
        targets.clear()
        targets += birthTarget(target = target3, item = "c")
        assertEquals(listOf(target1, target2), (held.action as FrozenProviderAction.Admit).observations.map {
            it.targetId })
        assertEquals(expected, held.digest)
    }

    /**
     * The original three actions keep their exact 294 digest encoding: an independent encoder written from that
     * contract reproduces each digest byte for byte.
     */
    @Test
    fun `configure, observe and choose keep their original digest bytes`() {
        fun reference(body: java.io.DataOutputStream.(text: (String) -> Unit) -> Unit, kind: String): String {
            val bytes = java.io.ByteArrayOutputStream()
            java.io.DataOutputStream(bytes).use { out ->
                val text: (String) -> Unit = { value ->
                    value.toByteArray(Charsets.UTF_8).let { out.writeInt(it.size); out.write(it) }
                }
                out.writeInt(1)
                text("GoldenageRetro/game-provider/command1")
                text(generation.toString()); out.writeLong(3); text(operation.toString()); out.writeLong(9_000)
                text(kind)
                out.body(text)
            }
            return java.security.MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 255) }
        }
        val configureDigest = reference({ text ->
            text(instanceId.toString()); text("android-game"); text("Living room PC"); writeLong(0)
        }, "configure")
        assertEquals(configureDigest, frozen(configure()).digest)
        val chooseDigest = reference({ text ->
            text(gameA.toString()); writeLong(2); writeByte(0); writeLong(0)
        }, "choose")
        assertEquals(chooseDigest, frozen(choose(target = null)).digest)
        val locator = GameProviderLocatorCodec.encode(AndroidGameLocator("com.studio.racer",
            "com.studio.racer.Main", 0))!!
        val observeDigest = reference({ text ->
            text(instanceId.toString()); writeLong(5); writeInt(1)
            text(target1.toString()); text(gameA.toString()); writeLong(2); text("item-1"); text("Racer")
            writeInt(locator.size); write(locator); writeLong(0)
        }, "observe")
        assertEquals(observeDigest, frozen(observe(observation())).digest)
    }
}
