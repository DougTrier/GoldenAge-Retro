/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.shortcuts.GameShortcut
import com.goldenageretro.launcher.shortcuts.GameShortcuts
import com.goldenageretro.launcher.storage.CopySwap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Regressions for the Oct 27 review of the fixes since the 10-24 audit (baseline 1047); each names its finding and row. */
class SanityAudit1047Test {
    /** A copies folder whose documents are names; every operation is logged. */
    private class Folder(vararg names: String) : CopySwap.Docs<String> {
        val files = linkedSetOf(*names)
        val log = mutableListOf<String>()
        override fun exists(doc: String): String? = doc.takeIf { it in files }
        override fun rename(doc: String, name: String): String? {
            log += "rename $doc>$name"
            if (doc !in files || name in files) return null
            files -= doc; files += name; return name
        }
        override fun delete(doc: String): Boolean { log += "delete $doc"; return files.remove(doc) }
    }

    /** A-30, INV-617: a file received into a folder picked with Android's picker is synced before it is published. */
    @Test fun aPickedFolderSyncsEachReceivedFileAndNoBackendSkipsIt() {
        val inbox = SourceRule.structural("../bbs/src/main/kotlin/com/goldenageretro/bbs/FileInbox.kt",
            rule = "every inbox backend writes its own sync")
        assertTrue("sync has no empty default", Regex("\\n\\s*fun sync\\(\\)\\s*\\r?\\n").containsMatchIn(inbox))
        val picked = SourceRule.wiring(
            "../bbs/android/src/main/kotlin/com/goldenageretro/bbs/android/DocumentFolder.kt",
            until = "a device test of receiving into a picked folder (Q16)",
        )
        val part = picked.substring(picked.indexOf("private inner class Part("), picked.indexOf("private class Child("))
        assertTrue("the picked folder's file is synced", part.contains("override fun sync()"))
        assertTrue("opened read-write, never truncated", part.contains("openFileDescriptor(uri, \"rw\")"))
        assertTrue("through the descriptor", part.contains("fileDescriptor.sync()"))
    }

    /** A-31, INV-618: a file set aside by a replacement that stopped part-way is put back when its name is free. */
    @Test fun aSetAsideCopyIsPutBackWhenNothingReplacedIt() {
        val folder = Folder("Game.iso.previous", "Game.srm")
        assertTrue(CopySwap.settle(folder, "Game.iso.previous", "Game.iso", folder.exists("Game.iso")))
        assertEquals(setOf("Game.srm", "Game.iso"), folder.files)
    }

    /** A-31, INV-618: and removed when a newer copy already holds the name, so no stale copy fills the device. */
    @Test fun aSetAsideCopyIsRemovedOnceANewerOneHoldsItsName() {
        val folder = Folder("Game.iso.previous", "Game.iso", "Game.srm")
        assertTrue(CopySwap.settle(folder, "Game.iso.previous", "Game.iso", folder.exists("Game.iso")))
        assertEquals(setOf("Game.iso", "Game.srm"), folder.files)
        assertFalse("the newer copy is never renamed", folder.log.any { it.startsWith("rename") })
    }

    /**
     * A-31, INV-618: copying settles leftovers before writing. What settling and Remove do with journaled and
     * unjournaled files is a behaviour test since baseline 1175 (`GameCopyRecord881Test`, INV-883); this keeps only the
     * order inside the copy run.
     */
    @Test fun copyingSettlesLeftoversBeforeWriting() {
        val source = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/storage/GameCopies.kt",
            until = "the copy's set-aside steps behind CopyIo, as verifiedCopy is")
        val copy = source.substring(source.indexOf("    private suspend fun copy("), source.indexOf("    private suspend fun copyOne("))
        val settled = copy.indexOf("settleStaged(")
        assertTrue("settled", settled > 0)
        assertTrue("before the part is created", settled < copy.indexOf("DocumentsContract.createDocument(resolver, parent"))
    }

    /** A-32, INV-619: at the limit a new shortcut is refused, never appended and cut off while "added" shows. */
    @Test fun aShortcutBeyondTheLimitIsRefusedNotDropped() {
        val full = (0 until GameShortcuts.MAX).map { GameShortcut("com.limelight", "host/$it", 0, "Game $it") }
        val fresh = GameShortcut("app.gamenative", "42", 0, "Portal")
        val kept = GameShortcuts.withKept(full, fresh)
        assertFalse("not kept, so keep() refuses it", fresh in kept)
        assertEquals("nothing already kept is lost", full, kept)
        val renamed = full[7].copy(label = "Game 7: Remastered")
        assertTrue("an already kept one is still relabelled at the limit", renamed in GameShortcuts.withKept(full, renamed))
        // keep() applies exactly this change: at the limit it declines, so nothing is written and keep() reports
        // REFUSED (StoredListFileTest.aDeclinedChangeWritesNothing proves a declined change writes nothing).
        assertNull("keep() reports only what it kept", GameShortcuts.keeping(fresh)(full))
        assertTrue("a relabelled one at the limit is kept", renamed in GameShortcuts.keeping(renamed)(full).orEmpty())
    }
}
