/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.SearchLibraryRead
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A device-only research probe for INV-178 (not part of any suite): sends one game to one emulator in one form, from
 * Goldenage's own process so its folder grant applies, then keeps a screenshot and the front activity for review.
 * Arguments (instrumentation `-e`): `package`, `activity`, `system`, `game` (title substring), `form` (tree | document |
 * path), `extra` (name, or `data` for the intent's data), `action`, `category`, `flags` (hex, added to NEW_TASK and the
 * read grant), `name` (the screenshot's name). Emulators are never force-stopped; the operator closes them afterwards.
 */
@RunWith(AndroidJUnit4::class)
class OdinLaunchProbe {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val args = InstrumentationRegistry.getArguments()

    private fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).let { fd ->
        ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes().decodeToString() }
    }

    @Test fun probe() {
        val pkg = args.getString("package"); assumeTrue("needs a package", pkg != null)
        val library = runBlocking { SearchLibrary.read(context) } as? SearchLibraryRead.Ready
        assumeTrue("needs a library", library != null)
        val system = args.getString("system")!!
        val query = args.getString("game").orEmpty().lowercase()
        val game = library!!.games.filter { SearchLibrary.canonicalSystem(it.platformId) == system && query in it.title.lowercase() }
            .minByOrNull { it.title.lowercase() }
        assumeTrue("needs a $system game matching '$query'", game != null)
        val source = runBlocking { GameLaunches.open(context).source(game!!.gameId) } as LaunchSource.Ready
        val tree = source.treeUri.toUri()
        val treeDocument: Uri = DocumentsContract.buildDocumentUriUsingTree(tree, source.documentId)
        val plainDocument: Uri = DocumentsContract.buildDocumentUri(tree.authority, source.documentId)
        val form = args.getString("form") ?: "tree"
        val named = when (form) {
            "document" -> plainDocument.toString()
            "path" -> requireNotNull(EmulatorRoutes.devicePath(tree, source.documentId))
            else -> treeDocument.toString()
        }
        val link = if (form == "document") plainDocument else treeDocument
        val intent = Intent().setClassName(pkg!!, requireNotNull(args.getString("activity")))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK or (args.getString("flags")?.toInt(16) ?: 0))
        args.getString("action")?.let(intent::setAction)
        args.getString("category")?.let(intent::addCategory)
        when (val extra = args.getString("extra") ?: "data") {
            "data" -> if (form == "path") intent.data = Uri.fromFile(java.io.File(named)) else intent.setDataAndType(link, "application/octet-stream")
            else -> { intent.putExtra(extra, named); if (form != "path") intent.clipData = ClipData.newRawUri("", link) }
        }
        // Research only: Android refuses file:// in an intent from an app built for Android 7 or later unless this check is off.
        if (form == "path" && (args.getString("extra") ?: "data") == "data") android.os.StrictMode.setVmPolicy(android.os.StrictMode.VmPolicy.Builder().build())
        context.startActivity(intent)
        Thread.sleep(12_000)
        val name = args.getString("name") ?: "probe"
        shell("screencap -p /data/local/tmp/goldenage-probe-$name.png")
        val front = shell("dumpsys activity activities").lines().firstOrNull { "mResumedActivity" in it }.orEmpty().trim()
        Log.i("GoldenageProbe", "$name: game='${game!!.title}' form=$form sent=$named front=$front")
    }
}
