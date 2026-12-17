/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.shortcuts

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.Bundle
import android.os.Process
import android.os.UserManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.storage.BoundedRead
import com.goldenageretro.launcher.storage.ListEdit
import com.goldenageretro.launcher.storage.StoredList
import com.goldenageretro.launcher.storage.StoredListFile
import com.goldenageretro.launcher.storage.WholeJson
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** One app's game shortcut kept in Goldenage: the app, its shortcut id, the profile and the label it gave. */
internal data class GameShortcut(val packageName: String, val shortcutId: String, val userSerial: Long, val label: String) {
    /** The same shortcut whatever its app now calls it (INV-592): app, shortcut ID and profile. */
    fun sameAs(other: GameShortcut): Boolean =
        packageName == other.packageName && shortcutId == other.shortcutId && userSerial == other.userSerial
}

/** How starting a shortcut went, said plainly. */
internal enum class ShortcutStart { Sent, NotHome, Gone, Refused }

/**
 * Game shortcuts from other apps (IMP-30.03, IMP-30.04; LAUNCHER-PARITY-DECISIONS.md: "Any app's game shortcut, for
 * example a Moonlight or GameNative shortcut, can be added to the library"). Through Android's documented launcher
 * interface only: an app pins a shortcut to the Home app, or, while Goldenage is the Home app, the game-streaming apps'
 * own shortcuts are listed for the person to add. A shortcut is started exactly as its app defined it, with
 * `LauncherApps.startShortcut`, never with settings or arguments of Goldenage's own; Android allows that only to the
 * Home app, and anything else is said, never guessed.
 */
internal object GameShortcuts {
    /** The apps whose game shortcuts are offered to add: Moonlight, GameNative, Steam Link and the Xbox app. */
    val PROVIDERS = setOf("com.limelight", "com.limelight.root", "app.gamenative", "app.gamenative.gold", "com.valvesoftware.steamlink",
        "com.microsoft.xboxone.smartglass")

    private fun file(context: Context) =
        KeptAtomicFile(File(context.applicationContext.filesDir, "game-shortcuts.json"))

    /** One read-modify-write at a time, so a pin arriving during a removal loses neither (INV-592). */
    private val edits = Any()

    /** The kept shortcuts' file: missing, read, or unreadable, and never written over while unreadable (INV-854). */
    private fun list(context: Context) = StoredListFile(edits, { BoundedRead.atomic(file(context), MAX_BYTES) },
        { BoundedRead.replaceChecked(file(context), it, MAX_BYTES) }, ::decode, ::encode)

    /** What the kept shortcuts' file holds. */
    fun stored(context: Context): StoredList<GameShortcut> = list(context).read()

    /** The kept shortcuts to show; none when the file is missing or cannot be read. */
    fun kept(context: Context): List<GameShortcut> = stored(context).rows

    /** Keeps [shortcut]; [ListEdit.REFUSED] when the list is full, [ListEdit.UNREADABLE] when it cannot be read. */
    fun keep(context: Context, shortcut: GameShortcut): ListEdit = list(context).edit(keeping(shortcut))

    /**
     * Keeps [shortcut] because the person added it here (a shortcut already pinned to Goldenage): one at a time with
     * every approval, so an approval Android refuses never takes back a row the person added in the meantime, and an
     * approval of it left recorded is settled first, so a later settling never takes back the row the person added;
     * while that record cannot be settled the shortcut is not added (Codex release re-audit 18, review after 18-03).
     */
    fun add(context: Context, shortcut: GameShortcut): ListEdit = synchronized(APPROVALS) {
        if (!endRemoval(context, shortcut) || !endApproval(context, shortcut)) return@synchronized ListEdit.NOT_SAVED
        keep(context, shortcut)
    }

    /** The change [keep] applies: the list with [shortcut] kept, or null to decline when the list is full (INV-619). */
    internal fun keeping(shortcut: GameShortcut): (List<GameShortcut>) -> List<GameShortcut>? =
        { current -> withKept(current, shortcut).takeIf { shortcut in it } }

    /**
     * Removes [shortcut], then unpins it from Android; an unreadable list is left as it is. A removal written but not
     * read back ([ListEdit.UNCONFIRMED]: Codex release re-audit 17, finding 17-06) is still unpinned, as the person
     * asked; a shortcut that stayed in the list then shows unpinned, and Remove again finishes it.
     */
    fun remove(context: Context, shortcut: GameShortcut): ListEdit = synchronized(APPROVALS) {
        // One at a time with every approval (Codex release re-audit 18, finding 18-03): a removal never lands in the
        // middle of an approval of the same shortcut, so the list and Android's pins end the same way.
        val recorded = removals(context).edit(keeping(shortcut))
        if (recorded != ListEdit.SAVED) return@synchronized recorded
        val result = removeStoredOnly(context, shortcut)
        if (result == ListEdit.UNCONFIRMED) {
            // The rename may have landed. Remove the requested platform pin even while storage refuses readback.
            if (unpin(context, shortcut)) endRemoval(context, shortcut)
        } else settleRemoval(context, shortcut)
        result
    }

    /** Every approval of a pinned shortcut and every removal, one at a time (17-06, 18-03). */
    internal val APPROVALS = Any()

    /** An approval begun and not yet known to be accepted by Android (18-03), and whether it was kept before. */
    internal data class PendingApproval(val shortcut: GameShortcut, val existed: Boolean)

    private fun removals(context: Context): StoredListFile<GameShortcut> {
        val file = KeptAtomicFile(File(context.applicationContext.filesDir, "game-shortcut-removals.json"))
        return StoredListFile(APPROVALS, { BoundedRead.atomic(file, MAX_BYTES) },
            { BoundedRead.replaceChecked(file, it, MAX_BYTES) }, ::decode, ::encode)
    }

    private fun endRemoval(context: Context, shortcut: GameShortcut): Boolean =
        when (removals(context).edit { rows ->
            rows.filterNot { it.sameAs(shortcut) }.takeIf { it.size != rows.size }
        }) {
            ListEdit.SAVED, ListEdit.REFUSED -> true
            else -> false
        }

    /** The durable list decides whether the removal landed, including after a process restart. */
    private fun settleRemoval(context: Context, shortcut: GameShortcut) {
        val kept = stored(context)
        if (kept is StoredList.Unreadable) return
        if (kept.rows.any { it.sameAs(shortcut) } || unpin(context, shortcut)) endRemoval(context, shortcut)
    }

    private val approvalsLock = Any()

    private fun approvals(context: Context): StoredListFile<PendingApproval> {
        val file = KeptAtomicFile(File(context.applicationContext.filesDir, "game-shortcut-approvals.json"))
        return StoredListFile(approvalsLock, { BoundedRead.atomic(file, MAX_BYTES) },
            { BoundedRead.replaceChecked(file, it, MAX_BYTES) },
            { bytes ->
                val rows = decode(bytes)
                val existed = try {
                    val list = WholeJson.array(String(bytes, Charsets.UTF_8))
                    (0 until list.length()).map { list.getJSONObject(it).opt("existed") as? Boolean
                        ?: throw IOException("not an approval") }
                } catch (error: JSONException) {
                    throw IOException("Unreadable approvals", error)
                }
                rows.zip(existed) { shortcut, kept -> PendingApproval(shortcut, kept) }
            },
            { rows ->
                val list = JSONArray(String(encode(rows.map { it.shortcut }), Charsets.UTF_8))
                rows.forEachIndexed { i, row -> list.getJSONObject(i).put("existed", row.existed) }
                list.toString().toByteArray(Charsets.UTF_8)
            })
    }

    /**
     * Records an approval of [shortcut] before its row is kept (18-03); whether it is recorded. One already recorded
     * keeps "kept before" only when both say so, so a row neither approval found kept is never kept by a settling.
     */
    fun beginApproval(context: Context, shortcut: GameShortcut, existed: Boolean): Boolean =
        endRemoval(context, shortcut) && approvals(context).edit { rows ->
            val old = rows.firstOrNull { it.shortcut.sameAs(shortcut) }
            when {
                old == null -> rows + PendingApproval(shortcut, existed)
                old.existed && !existed -> rows.map { if (it === old) PendingApproval(it.shortcut, false) else it }
                else -> rows
            }
        } == ListEdit.SAVED

    /** Stops recording [shortcut]'s approval: Android accepted it, or it is settled; whether none is recorded now. */
    fun endApproval(context: Context, shortcut: GameShortcut): Boolean =
        when (approvals(context).edit { rows ->
            rows.filterNot { it.shortcut.sameAs(shortcut) }.takeIf { it.size != rows.size }
        }) {
            ListEdit.SAVED, ListEdit.REFUSED -> true
            ListEdit.NOT_SAVED, ListEdit.UNCONFIRMED, ListEdit.UNREADABLE -> false
        }

    /**
     * Settles approvals a stopped process or a refused acceptance left (18-03): one Android accepted (its shortcut is
     * pinned to Goldenage) stops being recorded; one it never accepted has the row it added taken back, so the list
     * never shows a shortcut the person was not given. Only as the Home app, which alone sees its pins; otherwise left
     * for later. Blocking; call it off the main thread.
     */
    fun reconcileApprovals(context: Context) = synchronized(APPROVALS) {
        for (shortcut in removals(context).read().rows) settleRemoval(context, shortcut)
        val waiting = approvals(context).read().rows
        if (waiting.isEmpty() || !isHost(context)) return@synchronized
        for (approval in waiting) {
            val pinned = pinned(context, approval.shortcut) ?: continue
            if (pinned || approval.existed || removeStoredOnly(context, approval.shortcut) == ListEdit.SAVED) {
                endApproval(context, approval.shortcut)
            }
        }
    }

    /** Whether [shortcut] is pinned to Goldenage now; null when that cannot be read. */
    private fun pinned(context: Context, shortcut: GameShortcut): Boolean? {
        val apps = launcher(context) ?: return null
        val user = context.getSystemService(UserManager::class.java)?.getUserForSerialNumber(shortcut.userSerial)
            ?: return null
        return runCatching {
            val query = LauncherApps.ShortcutQuery().setPackage(shortcut.packageName)
                .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
            apps.getShortcuts(query, user)?.any { it.id == shortcut.shortcutId && it.isPinned }
        }.getOrNull()
    }

    /** Removes [shortcut] from Goldenage storage only (used for rollback when Android refuses an unaccepted pin). */
    internal fun removeStoredOnly(context: Context, shortcut: GameShortcut): ListEdit =
        list(context).edit { current -> without(current, shortcut) }

    /** Every row decoded, or [IOException]: a dropped row would be lost on the next save (INV-854). */
    internal fun decode(bytes: ByteArray): List<GameShortcut> = try {
        val list = WholeJson.array(String(bytes, Charsets.UTF_8))
        if (list.length() > MAX) throw IOException("More than $MAX game shortcuts")
        (0 until list.length()).map { i ->
            val o = list.getJSONObject(i)
            GameShortcut(o.getString("package"), o.getString("id"), o.getLong("user"), o.getString("label"))
        }
    } catch (error: JSONException) {
        throw IOException("Unreadable game shortcuts", error)
    }

    private fun encode(list: List<GameShortcut>): ByteArray = JSONArray().apply {
        list.forEach { put(JSONObject().put("package", it.packageName).put("id", it.shortcutId).put("user",
            it.userSerial).put("label", it.label)) }
    }.toString().toByteArray(Charsets.UTF_8)

    /**
     * The pinned IDs [shortcut]'s app keeps for this launcher once it is removed (INV-746): `pinShortcuts` replaces the
     * whole set, so every other pinned ID stays and only this one goes.
     */
    internal fun pinsAfterRemoving(pinned: List<String>, shortcut: GameShortcut): List<String> =
        pinned.filterNot { it == shortcut.shortcutId }

    /**
     * Unpins [shortcut] from Android too, so a removed shortcut does not stay pinned to Goldenage unseen (INV-746; the
     * Thor, 2026-11-03). Only as the Home app, which Android requires; otherwise, or on any failure, the pin stays and
     * the next Remove as the Home app clears it.
     */
    private fun unpin(context: Context, shortcut: GameShortcut): Boolean {
        val apps = launcher(context) ?: return false
        if (!isHost(context)) return false
        val user = context.getSystemService(UserManager::class.java)?.getUserForSerialNumber(shortcut.userSerial)
            ?: return false
        return runCatching {
            val query = LauncherApps.ShortcutQuery().setPackage(shortcut.packageName)
                .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
            val pinned = apps.getShortcuts(query, user)?.filter { it.isPinned }?.map { it.id } ?: return false
            if (shortcut.shortcutId in pinned) {
                apps.pinShortcuts(shortcut.packageName, pinsAfterRemoving(pinned, shortcut), user)
                pinned(context, shortcut) == false
            } else true
        }.getOrDefault(false)
    }

    /**
     * [shortcut] kept once, its newest label replacing any earlier one. With [MAX] others kept the list is unchanged and
     * the new one is not in it, so [keep] refuses it: it was appended and cut off again while "added" was shown (INV-619).
     */
    internal fun withKept(list: List<GameShortcut>, shortcut: GameShortcut): List<GameShortcut> {
        val others = list.filterNot { it.sameAs(shortcut) }
        return if (others.size >= MAX) list.take(MAX) else others + shortcut
    }

    /** Every entry for [shortcut]'s app, ID and profile removed, however its label has changed since. */
    internal fun without(list: List<GameShortcut>, shortcut: GameShortcut): List<GameShortcut> =
        list.filterNot { it.sameAs(shortcut) }

    private fun launcher(context: Context) = context.getSystemService(LauncherApps::class.java)

    /** Whether Android lets Goldenage list and start other apps' shortcuts: only while it is the Home app. */
    fun isHost(context: Context): Boolean = runCatching { launcher(context)?.hasShortcutHostPermission() == true }.getOrDefault(false)

    /** The providers' own shortcuts that could be added, while Goldenage is the Home app; none otherwise. */
    fun offered(context: Context): List<GameShortcut> {
        val apps = launcher(context) ?: return emptyList()
        if (!isHost(context)) return emptyList()
        val user = Process.myUserHandle()
        val serial = context.getSystemService(UserManager::class.java)?.getSerialNumberForUser(user) ?: return emptyList()
        return PROVIDERS.flatMap { pkg ->
            val query = LauncherApps.ShortcutQuery().setPackage(pkg).setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
            runCatching { apps.getShortcuts(query, user) }.getOrNull().orEmpty()
                .filter { it.isEnabled }.map { GameShortcut(pkg, it.id, serial, label(it)) }
        }.take(MAX)
    }

    /**
     * Whether Android still has [shortcut], enabled, in its profile, whichever app made it (INV-627). False when it is
     * gone, disabled, Goldenage is not the Home app, or Android cannot say.
     */
    fun exists(context: Context, shortcut: GameShortcut): Boolean {
        val apps = launcher(context) ?: return false
        if (!isHost(context)) return false
        val user = context.getSystemService(UserManager::class.java)?.getUserForSerialNumber(shortcut.userSerial) ?: return false
        val query = LauncherApps.ShortcutQuery().setPackage(shortcut.packageName).setShortcutIds(listOf(shortcut.shortcutId))
            .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
        return runCatching { apps.getShortcuts(query, user) }.getOrNull().orEmpty().any { it.id == shortcut.shortcutId && it.isEnabled }
    }

    /** Starts [shortcut] exactly as its app defined it; refused truthfully when Android does not allow it. */
    fun start(context: Context, shortcut: GameShortcut): ShortcutStart {
        val apps = launcher(context) ?: return ShortcutStart.Refused
        if (!isHost(context)) return ShortcutStart.NotHome
        val user = context.getSystemService(UserManager::class.java)?.getUserForSerialNumber(shortcut.userSerial) ?: return ShortcutStart.Gone
        return try {
            apps.startShortcut(shortcut.packageName, shortcut.shortcutId, null, null, user)
            ShortcutStart.Sent
        } catch (_: ActivityNotFoundException) { ShortcutStart.Gone } catch (_: IllegalStateException) { ShortcutStart.Gone }
            catch (_: SecurityException) { ShortcutStart.Refused }
    }

    fun label(info: ShortcutInfo): String = (info.longLabel ?: info.shortLabel)?.toString()?.take(120) ?: info.id.take(60)

    internal const val MAX = 500

    /** 500 shortcuts at their longest labels fit well inside this; a larger file is unreadable, never truncated. */
    private const val MAX_BYTES = 512 * 1024
}

/** One pending third-party shortcut pin awaiting explicit user approval (GA-IND-001). */
internal data class PendingPinShortcut(
    val shortcut: GameShortcut,
    val appLabel: String,
    val knownProvider: Boolean,
)

/** Outcome of a single-use pin confirmation session. */
internal enum class PinDecisionOutcome {
    Added, NotAdded, Declined, AlreadyDecided,

    /** The shortcut was written but could not be read back: not pinned, and whether it is listed is not known. */
    Unconfirmed,
}

/**
 * Single-use consent controller for `CONFIRM_PIN_SHORTCUT`. Never mutates shortcut storage or calls
 * `PinItemRequest.accept()` until [approve] is explicitly invoked by the user, and guarantees at most one decision.
 */
internal class PinShortcutSession(
    val pending: PendingPinShortcut,
    private val isValid: () -> Boolean,
    private val alreadyKept: () -> Boolean,
    private val keep: (GameShortcut) -> ListEdit,
    private val rollback: (GameShortcut) -> Unit,
    private val accept: () -> Boolean,
    private val begin: (GameShortcut, Boolean) -> Boolean = { _, _ -> true },
    private val end: (GameShortcut) -> Unit = {},
    private val prepare: () -> Unit = {},
) {
    private val decided = AtomicBoolean(false)

    fun isDecided(): Boolean = decided.get()

    /** Explicitly refuses the pin without touching storage or calling `accept()`. */
    fun decline(): PinDecisionOutcome =
        if (decided.compareAndSet(false, true)) PinDecisionOutcome.Declined else PinDecisionOutcome.AlreadyDecided

    /**
     * Runs off the main thread after explicit user approval; rolls back a newly stored entry if Android rejects
     * accept(). Approvals run one at a time (Codex release re-audit 17, finding 17-06), so one refused by Android never
     * rolls back the entry another approval of the same shortcut kept and Android accepted, and removals wait too
     * (18-03). A keep written but not read back is never accepted: it is taken back when it was new, and said as
     * unconfirmed. Each approval is recorded ([begin]) before its row is kept and ends ([end]) once Android accepts or
     * nothing was written; one a stopped process or a refused acceptance left is settled the next time shortcuts are
     * shown (GameShortcuts.reconcileApprovals), and first of all here ([prepare]), before whether it was kept is read.
     */
    fun approve(): PinDecisionOutcome {
        if (!decided.compareAndSet(false, true)) return PinDecisionOutcome.AlreadyDecided
        return synchronized(GameShortcuts.APPROVALS) {
            runCatching { prepare() }
            if (!isValid()) return@synchronized PinDecisionOutcome.NotAdded
            val existed = alreadyKept()
            if (!begin(pending.shortcut, existed)) return@synchronized PinDecisionOutcome.NotAdded
            when (keep(pending.shortcut)) {
                ListEdit.SAVED -> Unit
                ListEdit.UNCONFIRMED -> {
                    if (!existed) runCatching { rollback(pending.shortcut) }
                    return@synchronized PinDecisionOutcome.Unconfirmed
                }
                ListEdit.REFUSED, ListEdit.NOT_SAVED, ListEdit.UNREADABLE -> {
                    end(pending.shortcut)
                    return@synchronized PinDecisionOutcome.NotAdded
                }
            }
            val accepted = runCatching { accept() }.getOrDefault(false)
            if (!accepted) {
                if (!existed) runCatching { rollback(pending.shortcut) }
                return@synchronized PinDecisionOutcome.NotAdded
            }
            end(pending.shortcut)
            PinDecisionOutcome.Added
        }
    }
}

private enum class PinPromptStep { Ask, Saving }

@Composable
internal fun PinShortcutScreen(
    theme: Theme,
    pending: PendingPinShortcut,
    onApprove: suspend () -> PinDecisionOutcome,
    onDecline: () -> Unit,
    onCompleted: (PinDecisionOutcome) -> Unit,
) {
    var step by remember { mutableStateOf(PinPromptStep.Ask) }
    BackHandler(enabled = step == PinPromptStep.Ask) { onDecline() }
    if (step == PinPromptStep.Saving) LaunchedEffect(pending) {
        onCompleted(withContext(Dispatchers.IO) { onApprove() })
    }
    Box(
        Modifier.fillMaxSize().background(Color(theme.color(ColorRole.BACKGROUND)).copy(alpha = 0.88f)).padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState())) {
            Panel(theme) {
                Copy(stringResource(R.string.shortcuts_pin_title), theme, MetricRole.HEAD, ColorRole.ACCENT)
                Copy(stringResource(R.string.shortcuts_pin_message, pending.appLabel, pending.shortcut.label), theme)
                if (!pending.knownProvider || pending.appLabel != pending.shortcut.packageName) {
                    Copy(stringResource(R.string.shortcuts_pin_source, pending.shortcut.packageName), theme,
                        MetricRole.CAPTION, ColorRole.MUTED)
                }
                when (step) {
                    PinPromptStep.Ask -> Row(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp)) {
                        Action(stringResource(R.string.shortcuts_pin_allow), theme, primary = true) {
                            step = PinPromptStep.Saving
                        }
                        Action(stringResource(R.string.shortcuts_pin_decline), theme, action = onDecline)
                    }
                    PinPromptStep.Saving -> Copy(stringResource(R.string.shortcuts_pin_saving), theme,
                        MetricRole.CAPTION, ColorRole.MUTED)
                }
            }
        }
    }
}

/**
 * An app's request to pin a game shortcut to the Home app (Android's documented CONFIRM_PIN_SHORTCUT). Only a genuine
 * request Android hands over is shown through `LauncherApps.getPinItemRequest`, and nothing is kept or accepted until
 * the person explicitly approves it in the themed prompt (GA-IND-001). Process recreation or dismissal refuses without
 * mutating storage. Nothing else of the Intent is read.
 */
internal class PinShortcutActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) { finish(); return }
        val request = runCatching { getSystemService(LauncherApps::class.java)?.getPinItemRequest(intent) }.getOrNull()
        val info = request?.takeIf { it.isValid && it.requestType == LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT }?.shortcutInfo
        if (info == null) { finish(); return }
        val serial = getSystemService(UserManager::class.java)?.getSerialNumberForUser(info.userHandle) ?: -1L
        if (serial < 0L) { finish(); return }
        val pkg = info.`package`
        val label = GameShortcuts.label(info)
        val appLabel = resolveAppLabel(pkg, info.userHandle)
        val shortcut = GameShortcut(pkg, info.id, serial, label)
        val pending = PendingPinShortcut(shortcut, appLabel, pkg in GameShortcuts.PROVIDERS)
        val appContext = applicationContext
        val session = PinShortcutSession(
            pending = pending,
            isValid = { runCatching { request.isValid }.getOrDefault(false) },
            alreadyKept = { GameShortcuts.kept(appContext).any { it.sameAs(shortcut) } },
            keep = { GameShortcuts.keep(appContext, it) },
            rollback = { GameShortcuts.removeStoredOnly(appContext, it) },
            accept = { request.accept() },
            begin = { kept, existed -> GameShortcuts.beginApproval(appContext, kept, existed) },
            end = { GameShortcuts.endApproval(appContext, it) },
            prepare = { GameShortcuts.reconcileApprovals(appContext) },
        )
        val base = ThemeResolver.bundled().resolve(emptyMap()).theme
        setContent {
            val look by Appearance.shown.collectAsState()
            val theme = remember(look) { Appearance.theme(base, look) }
            PinShortcutScreen(
                theme = theme,
                pending = pending,
                onApprove = { session.approve() },
                onDecline = {
                    session.decline()
                    finish()
                },
                onCompleted = { outcome ->
                    val words = when (outcome) {
                        PinDecisionOutcome.Added -> R.string.shortcuts_added
                        PinDecisionOutcome.NotAdded -> R.string.shortcuts_not_added
                        PinDecisionOutcome.Unconfirmed -> R.string.shortcuts_add_unconfirmed
                        PinDecisionOutcome.Declined, PinDecisionOutcome.AlreadyDecided -> null
                    }
                    if (words != null) Toast.makeText(appContext, getString(words, label), Toast.LENGTH_LONG).show()
                    finish()
                },
            )
        }
    }

    private fun resolveAppLabel(packageName: String, user: android.os.UserHandle): String = runCatching {
        val appInfo = getSystemService(LauncherApps::class.java)?.getApplicationInfo(packageName, 0, user)
            ?: packageManager.getApplicationInfo(packageName, 0)
        packageManager.getApplicationLabel(appInfo).toString()
            .trim().take(120).ifEmpty { packageName }
    }.getOrDefault(packageName)
}
