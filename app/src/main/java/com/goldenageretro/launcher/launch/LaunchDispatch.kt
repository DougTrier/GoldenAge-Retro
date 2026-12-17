/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import androidx.core.net.toUri
import com.goldenageretro.launcher.CompanionActivity
import com.goldenageretro.launcher.CompanionEntries
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.launchOptions
import com.goldenageretro.launcher.smb.SmbShares
import com.goldenageretro.launcher.storage.ContentHashWork
import com.goldenageretro.launcher.storage.GameCopies
import com.goldenageretro.launcher.storage.keptCopiesOffered
import com.goldenageretro.persistence.NetworkShares
import com.goldenageretro.persistence.rootReadAccess

/**
 * Starts [intent]. Android refuses a file:// link in an intent from an app built for Android 7 or later; for the routes
 * that need one (an emulator that opens the link's path as a file), that one check is off only for this call and put
 * back at once. No read permission rides on such a link: the emulator reads the path with its own storage access.
 */
internal fun startWithPath(
    context: Context,
    intent: Intent,
    // Test hook only: Android's start on the named screen by default; a test records each request and its screen.
    send: (Intent, Int?) -> Unit = { request, display -> startOnDisplay(context, request, display) },
    // The arrangement's games screen for this game (IMP-05.02), used only while it is still there.
    preferred: Int? = null,
) {
    // Library400: details may own the companion window, but the caller remains the Library Activity. Bind to that
    // live display for a multi-screen handoff, including an emulator task already running on a different display.
    val display = preferred?.takeIf { displayPresent(context, it) } ?: launchDisplay(context)
    //406: a focused companion is a separate task. Launching from it can move that task onto Main's display.
    // This synchronous explicit-Play transition keeps the original Main caller and unchanged external intent;
    // no deferred callback, background focus observation or task-flag rewrite grants launch authority.
    val sourceLaunch = (context as? MainActivity)
        ?.let(CompanionEntries::prepareSourceLaunch)
    fun dispatch() {
        // A game starting never shares its storage with background hashing (INV-541) or queued UI haptics.
        com.goldenageretro.launcher.hop.HopHandoff.beforeGame()
        ContentHashWork.stop()
        com.goldenageretro.launcher.HapticFeedbackEngine.cancelPending()
        try {
            startOnScreenThatRemains(context, intent, display, send)
        } catch (refused: RuntimeException) {
            sourceLaunch?.let {
                it.sourceLaunchPending = false
                it.sourceLaunchDeparted = true
                CompanionActivity.restoreInputFromSource(it)
            }
            throw refused
        }
    }
    if (intent.data?.scheme != "file") return dispatch()
    val policy = android.os.StrictMode.getVmPolicy()
    try {
        android.os.StrictMode.setVmPolicy(android.os.StrictMode.VmPolicy.LAX)
        dispatch()
    } finally {
        android.os.StrictMode.setVmPolicy(policy)
    }
}

/** The live screen of [context] to name for the start while more than one screen is on; null lets Android choose. */
private fun launchDisplay(context: Context): Int? {
    val manager = context.getSystemService(android.hardware.display.DisplayManager::class.java)
    if ((manager?.displays?.count { it.isValid && it.state != android.view.Display.STATE_OFF } ?: 0) < 2) return null
    val display = try { context.display } catch (_: UnsupportedOperationException) { null }
    return display?.takeIf { it.isValid }?.displayId
}

/**
 * Android's start of [intent] through [send], naming the screen [display] (null names none). Shared by the game's start
 * and the companion's return to the Library (baselines 547 and 559); [send] is Android's own start outside tests.
 */
internal fun startOnScreenThatRemains(
    context: Context,
    intent: Intent,
    display: Int?,
    send: (Intent, Int?) -> Unit,
) {
    try {
        send(intent, display)
    } catch (refused: SecurityException) {
        // The screen named for the start left between being chosen and Android's check, and Android refuses a
        // start on a screen that no longer exists; nothing was started (baseline 547, INV-68). The request goes
        // once more with no screen named, to where Android places it: never to the missing screen, never lost.
        // A refusal while the screen is still there stays what it was (the emulator's or the folder's, INV-418).
        if (display == null || displayPresent(context, display)) throw refused
        send(intent, null)
    }
}

/** Whether the screen [displayId] is still there and awake, as Android reports it now. */
private fun displayPresent(context: Context, displayId: Int): Boolean {
    val display = context.getSystemService(android.hardware.display.DisplayManager::class.java)?.getDisplay(displayId)
    return display != null && display.isValid && display.state != android.view.Display.STATE_OFF
}

/** Android's start of [intent], on the screen [displayId] when one is named. */
internal fun startOnDisplay(context: Context, intent: Intent, displayId: Int?) {
    // The launch animation, when on, rides on the start itself (baseline 1085); off, the start is as it was.
    val options = launchOptions(context, displayId)
    if (options == null) context.startActivity(intent) else context.startActivity(intent, options.toBundle())
}

/**
 * Exact game-root access (INV-418), using the Library's shared predicate: a persisted read grant or a live
 * same-UID owned-folder proof. Neither an authority name nor an old scan grants access. Non-tree sources remain
 * outside this check, as before.
 */
internal fun holdsFolderAccess(context: Context, tree: String): Boolean {
    val uri = tree.toUri()
    if (uri.authority == null || !DocumentsContract.isTreeUri(uri)) return true
    return rootReadAccess(context.contentResolver, uri)
}

/**
 * Whether [document] under the folder [tree] still exists (INV-418): true when the provider lists it, false when it
 * answers that the file is missing, and null when that cannot be known (no folder grant, another kind of source, any
 * other failure), so an unknown never blocks a send. Android's external storage provider answers a missing document
 * with an IllegalArgumentException carrying its FileNotFoundException (seen on the Odin, Android 11, 2026-10-10).
 */
internal fun documentPresent(context: Context, tree: String, document: String): Boolean? {
    val treeUri = tree.toUri()
    if (treeUri.authority == null || !DocumentsContract.isTreeUri(treeUri)) return null
    return try {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, document)
        context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
            ?.use { it.count > 0 }
    } catch (missing: IllegalArgumentException) {
        if (missing.message?.contains("FileNotFoundException") == true) false else null
    } catch (_: java.io.FileNotFoundException) {
        false
    } catch (_: Exception) {
        null
    }
}

/**
 * Whether the 3DS file [document] under [tree] is encrypted (INV-742), from its two headers only; null when it is not
 * a 3DS container, cannot be read by position, or anything fails, so an unknown never blocks a send.
 */
internal fun threeDsEncrypted(context: Context, tree: String, document: String): Boolean? {
    val treeUri = tree.toUri()
    if (treeUri.authority == null || !DocumentsContract.isTreeUri(treeUri)) return null
    return try {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, document)
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
        android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).channel.use { channel ->
            ThreeDsCrypto.encrypted { offset, length ->
                val buffer = java.nio.ByteBuffer.allocate(length)
                while (buffer.hasRemaining()) {
                    if (channel.read(buffer, offset + buffer.position()) <= 0) break
                }
                buffer.array().copyOf(buffer.position())
            }
        }
    } catch (_: Exception) {
        null
    }
}

/**
 * Play's kept-copy lookup, the one production uses (baseline 613): none while kept copies are not offered, as in
 * 1.33.0.0 (Doug, November 26, 2026: "Turn it off").
 */
internal fun keptCopyProof(context: Context): (String, String, String, Boolean?) -> Pair<String, String>? =
    { game, tree, doc, present ->
        if (keptCopiesOffered) GameCopies.forLaunch(context, game, tree, doc, present) else null
    }

/** Whether [document] under [tree] is on one of the person's network shares, by its names alone (INV-830). */
internal fun networkShareGame(context: Context, tree: String, document: String): Boolean =
    tree.toUri().authority == context.packageName + ".ownedfolders" &&
        NetworkShares.parse(document) != null

/** Whether the server of [document]'s network share answers now (INV-830); false for any other folder. */
internal fun networkShareAnswers(context: Context, tree: String, document: String): Boolean {
    if (!networkShareGame(context, tree, document)) return false
    val (share, path) = NetworkShares.parse(document) ?: return false
    return SmbShares.get(context).answers(share, path)
}
