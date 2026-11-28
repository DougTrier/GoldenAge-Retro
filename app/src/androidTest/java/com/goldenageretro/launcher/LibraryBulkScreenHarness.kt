/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryCaptureCommand
import com.goldenageretro.persistence.LibraryCaptureCursor
import com.goldenageretro.persistence.LibraryCaptureHistoryCursor
import com.goldenageretro.persistence.LibraryCaptureHistoryRead
import com.goldenageretro.persistence.LibraryCaptureMode
import com.goldenageretro.persistence.LibraryCaptureResult
import com.goldenageretro.persistence.LibraryCaptureState
import com.goldenageretro.persistence.LibraryCaptureUse
import com.goldenageretro.persistence.LibraryCapturedSnapshot
import com.goldenageretro.persistence.LibraryChangeRead
import com.goldenageretro.persistence.LibraryFavoriteJobsRead
import com.goldenageretro.persistence.LibraryFavoriteResult
import com.goldenageretro.persistence.LibraryFavoriteSnapshot
import com.goldenageretro.persistence.LibraryFavoriteStart
import com.goldenageretro.persistence.LibraryFavoriteState
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryGameQuery
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibrarySearchInput
import com.goldenageretro.persistence.LibrarySelectionContext
import com.goldenageretro.persistence.LibrarySelectionCursor
import com.goldenageretro.persistence.LibrarySelectionSnapshot
import com.goldenageretro.persistence.LibraryShelf
import java.text.NumberFormat
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * The Library's Select mode, Favorite jobs and Capture history screens (IMP-07.06; baselines 266, 274, 276, 277) over a
 * real library: ScanFixtureProvider's generated games, granted through the system picker and scanned as a user does,
 * as LibraryBrowserTest does. Every number on screen is compared with this process's own store, which the screen also
 * reads, never with a constant. Drafts, jobs and captures are durable, so each test starts from a known state reached
 * through the app's own controls and leaves its own work forgotten. The All view's selection context is the one the
 * page freezes for it (LibraryBrowser's selectionQuery with no words, platform or collection); the first tick of each
 * test proves it is that context, since the store's draft for it must count the tick.
 */
internal class LibraryBulkScreenHarness(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context: Context = instrumentation.targetContext
    private val picker = FixturePicker(instrumentation)
    private val numbers: NumberFormat = NumberFormat.getIntegerInstance()
    private val shelf: LibraryShelf = LibraryShelf.open(context)
    private val inWindow: SemanticsMatcher = hasAnyAncestor(isDialog())
    private val onThePage: SemanticsMatcher = !inWindow
    private val card: SemanticsMatcher =
        hasContentDescription(context.getString(R.string.browser_open_game, ""), substring = true) and onThePage
    /** The Library change watch's published checkpoint, read to know its catch-up after the scan has settled. */
    private var proof: FilterVerificationProbe.Lease? = null

    /** The exact query Select mode freezes for the All view, in the page's own locale. */
    val query: LibraryGameQuery by lazy {
        LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null,
            ui.activity.resources.configuration.locales[0].toLanguageTag(), LibraryGameQuery.Order.Title).forUnified()
    }

    /** That query's durable context, derived as LibrarySelectionOwner derives it. */
    val selectionContext: LibrarySelectionContext by lazy {
        query.context(UUID.nameUUIDFromBytes(query.specification.toByteArray(Charsets.UTF_8)))
    }

    // ---- Words, from the app's own resources -------------------------------------------------------------------------

    fun text(id: Int, vararg args: Any): String = context.getString(id, *args)
    fun format(count: Long): String = numbers.format(count)
    fun selectedLine(count: Long): String = context.resources.getQuantityString(R.plurals.batch_selected,
        count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), numbers.format(count))
    private fun pickedLine(count: Long): String =
        context.resources.getQuantityString(R.plurals.batch_picked_games, Math.toIntExact(count), numbers.format(count))
    private fun shownLine(total: Long): String = text(R.string.browser_shown, "", numbers.format(total)).trim()
    private fun jobLabel(id: UUID): String = text(R.string.favorite266_job, id.toString())
    private fun captureLabel(id: UUID): String = text(R.string.capture276_capture, id.toString())
    fun processedLine(job: LibraryFavoriteSnapshot): String =
        text(R.string.favorite266_processed, numbers.format(job.counts.processed), numbers.format(job.expectedCount))
    private fun countsLine(job: LibraryFavoriteSnapshot): String = job.counts.let { c ->
        text(R.string.favorite266_counts, numbers.format(c.processed), numbers.format(job.expectedCount),
            numbers.format(c.added), numbers.format(c.alreadyFavorite), numbers.format(c.missing),
            numbers.format(c.conflict), numbers.format(job.expectedCount - c.processed))
    }
    private fun undoLine(job: LibraryFavoriteSnapshot): String = job.counts.let { c ->
        text(R.string.favorite266_undo_counts, numbers.format(c.undoProcessed), numbers.format(c.undone),
            numbers.format(c.undoMissing), numbers.format(c.undoConflict))
    }
    private fun captureCounts(capture: LibraryCapturedSnapshot): String = text(R.string.capture276_counts,
        numbers.format(capture.capturedCount), numbers.format(capture.expectedCount), numbers.format(capture.visitedCount))

    // ---- What the screen shows ----------------------------------------------------------------------------------------

    private fun count(matcher: SemanticsMatcher): Int = ui.onAllNodes(matcher).fetchSemanticsNodes().size
    fun onPage(label: String): Boolean = count(hasText(label) and onThePage) > 0
    /** [label] anywhere in the window in front, scrolled into its lazy list when it is an item not yet composed. */
    fun inPanel(label: String): Boolean {
        val node = hasText(label) and inWindow
        if (count(node) == 0) reveal(node)
        return count(node) > 0
    }
    fun selecting(): Boolean = onPage(text(R.string.favorite266_jobs))
    fun pageInFront(): Boolean = ui.activity.window.decorView.hasWindowFocus()

    /** A dialog window (options, a panel or the scrape chooser) owns input, so its owned controls can act. */
    private fun windowInFront(): Boolean = ui.runOnUiThread {
        WindowInspector.getGlobalWindowViews().any { it.isShown && it.hasWindowFocus() && holdsDialog(it) }
    }

    private fun holdsDialog(view: View): Boolean = view.javaClass.simpleName == "DialogLayout" ||
        view is ViewGroup && (0 until view.childCount).any { holdsDialog(view.getChildAt(it)) }

    /** [label] as a line of the selected job's or capture's details (not one of the list's rows), scrolled into view. */
    private fun detail(label: String): Boolean {
        val line = hasText(label) and !hasClickAction() and inWindow
        if (count(line) == 0) reveal(line)
        return count(line) > 0
    }

    private fun focusedInWindow(label: String): Boolean = count(hasText(label) and isFocused() and inWindow) > 0

    /** True when the open panel's list holds the row keyed [id], now scrolled into view; both panels key rows by ID. */
    fun inList(id: UUID): Boolean =
        runCatching { ui.onNode(hasScrollToKeyAction() and inWindow).performScrollToKey(id) }.isSuccess

    /** Waits for [condition]; on a timeout the failure names what the screen showed, so it can be diagnosed from the log. */
    fun waitFor(what: String, millis: Long = STEP_MILLIS, condition: () -> Boolean) {
        try { ui.waitUntil(millis, condition) } catch (e: ComposeTimeoutException) {
            throw AssertionError("$what never appeared; the screen showed: ${screenTexts()}", e)
        }
    }

    private fun screenTexts(): List<String> = ui.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes()
        .mapNotNull { it.config.getOrElseNullable(SemanticsProperties.Text) { null }?.joinToString(" ") }
        .filter { it.length > 1 }

    // ---- Presses ------------------------------------------------------------------------------------------------------

    private fun press(label: String) {
        ui.onAllNodes(hasText(label) and hasClickAction()).onFirst().performClick()
        ui.waitForIdle()
    }

    /** A control on the Library page itself, once the page's window owns input again. */
    fun pressOnPage(label: String) {
        val control = hasText(label) and hasClickAction() and onThePage
        waitFor("$label on the page") { pageInFront() && count(control) > 0 }
        ui.onAllNodes(control).onFirst().performClick()
        ui.waitForIdle()
    }

    /** A control in the dialog window in front, scrolled into its list when it is a list item. */
    fun pressInWindow(label: String) = pressInWindow(hasText(label), label)

    private fun pressInWindow(target: SemanticsMatcher, name: String) {
        val control = target and hasClickAction() and inWindow
        reveal(control)
        waitFor("$name in the window in front") { windowInFront() && count(control) > 0 }
        ui.onAllNodes(control).onFirst().performClick()
        ui.waitForIdle()
    }

    /** Scrolls the open panel's lazy list to [target]; a control pinned outside the list needs no scroll. */
    private fun reveal(target: SemanticsMatcher) {
        val lists = ui.onAllNodes(hasScrollToKeyAction() and inWindow)
        if (lists.fetchSemanticsNodes().size == 1) runCatching { lists.onFirst().performScrollToNode(target) }
    }

    // ---- The real library ---------------------------------------------------------------------------------------------

    /** LibraryBrowserTest's real library: the fixture folder granted through the system picker and scanned as a user does. */
    fun scanTheFixture() {
        proof = FilterVerificationProbe.open()
        removeFixtureFolders()
        // Startup reaches a frame before store preparation; wait for the actual Settings entry, not a blank recovery frame.
        ui.waitUntil(STARTUP_MILLIS) { count(hasText(text(R.string.settings)) and hasClickAction()) > 0 }
        ui.waitUntil(FOCUS_MILLIS) { pageInFront() }
        openGameFolders(ui)
        waitFor("Add folder") { count(hasText(text(R.string.add_folder)) and hasClickAction()) > 0 }
        picker.chooseFixtureFolder { press(text(R.string.add_folder)) }
        ui.waitUntil(STEP_MILLIS) { count(hasText(text(R.string.scan_games)) and hasClickAction()) > 0 }
        val before = ScanSession.finished.value?.sequence ?: 0L
        press(text(R.string.scan_games))
        if (Build.VERSION.SDK_INT >= 33) picker.declineIfAsked()
        ui.waitUntil(SCAN_MILLIS) { (ScanSession.finished.value?.sequence ?: 0L) > before && !ScanSession.running.value }
        // As LibraryBrowserTest found: right after a fresh install the first press can land while adding the folder is
        // still finishing, and the scan answers Busy; a person presses Scan again, and so does this.
        if (ScanSession.finished.value?.status == LibraryScanStatus.Busy) {
            val again = ScanSession.finished.value?.sequence ?: 0L
            SystemClock.sleep(BUSY_RETRY_MILLIS)
            press(text(R.string.scan_games))
            ui.waitUntil(SCAN_MILLIS) { (ScanSession.finished.value?.sequence ?: 0L) > again && !ScanSession.running.value }
        }
        assertTrue("${ScanSession.finished.value?.status}", ScanSession.finished.value?.status is LibraryScanStatus.Published)
        // Scan completion starts the content-hash pass, whose proof clock resets the page as a library change (862);
        // on a first scan that reset ended Select mode seconds after it began (baseline 1093). Wait for a still library.
        runBlocking {
            try {
                kotlinx.coroutines.withTimeout(SCAN_MILLIS) {
                    com.goldenageretro.launcher.storage.ContentHashWork.awaitCurrentPass()
                }
            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                throw AssertionError("fixture precondition: content-hash pass did not finish", timeout)
            }
            assertTrue("fixture precondition: no pending content-hash nominations",
                com.goldenageretro.persistence.GameContentHashes.open(context).nominated(null).isEmpty())
        }
        press(text(R.string.library))
        ui.waitUntil(FOCUS_MILLIS) { pageInFront() }
        // The Library's first look after the scan catches up in two re-reads: to the scan's own checkpoint, then to the
        // hash pass's proof clock, and the second closes whatever was opened between them, a game view included. Act
        // only once the change watch holds the store's current stamp, so no catch-up re-read is left (INV-712,
        // INV-872).
        val read = runBlocking { shelf.changeStamp() }
        assertTrue("fixture precondition: the library's change stamp is readable", read is LibraryChangeRead.Current)
        val stamp = (read as LibraryChangeRead.Current).stamp
        waitFor("the Library's change watch caught up with the store") {
            proof?.checkpoint?.stamp == stamp && proof?.checkpoint?.pendingWrite == null
        }
        ui.waitForIdle()
    }

    fun cleanUp() {
        try {
            ui.waitUntil(SCAN_MILLIS) { !ScanSession.running.value }
            removeFixtureFolders()
        } finally {
            proof?.close()
        }
    }

    private fun removeFixtureFolders() = runBlocking {
        val folders = LibraryFolderSelection.open(context)
        folders.folders().filter { it.name == ScanFixtureProvider.TITLE }.forEach { folders.remove(it.id) }
    }

    // ---- The store's own reads ----------------------------------------------------------------------------------------

    /** Every shown game, as the store counts the All view (the grid's total in LibraryBrowserTest). */
    fun total(): Long = runBlocking { shelf.platforms().first }
    fun shownIds(): Set<UUID> =
        runBlocking { LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null) }.map { it.gameId }.toSet()
    fun favoriteIds(): Set<UUID> =
        runBlocking { LibraryShelf.every(context, LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, null) }.map { it.gameId }.toSet()
    fun draft(): LibrarySelectionSnapshot = runBlocking { shelf.selections().read(selectionContext) }

    fun selectedIds(): Set<UUID> = runBlocking {
        val drafts = shelf.selections()
        val snapshot = drafts.read(selectionContext)
        val ids = mutableSetOf<UUID>()
        var after: LibrarySelectionCursor? = null
        do {
            val page = drafts.page(snapshot, after)
            page.games.mapTo(ids) { it.gameId }
            after = page.next
        } while (after != null)
        ids
    }

    /** Every retained Favorite job, all pages of one unchanged inventory. */
    fun jobs(): List<LibraryFavoriteSnapshot> {
        repeat(READ_TRIES) {
            val all = mutableListOf<LibraryFavoriteSnapshot>()
            var page: LibraryFavoriteJobsRead = runBlocking { shelf.bulkFavorites().jobs() }
            while (page is LibraryFavoriteJobsRead.Ready) {
                all += page.jobs
                val next = page.next ?: return all
                page = runBlocking { shelf.bulkFavorites().jobs(next) }
            }
            if (page == LibraryFavoriteJobsRead.Unknown) throw AssertionError("the store could not read its Favorite jobs")
        }
        throw AssertionError("the Favorite jobs kept changing while they were read")
    }

    fun jobIds(): Set<UUID> = jobs().map { it.jobId }.toSet()

    /** The store's exact job, or null once its history is forgotten. */
    fun job(id: UUID): LibraryFavoriteSnapshot? = runBlocking {
        when (val read = shelf.bulkFavorites().inspect(id)) {
            is LibraryFavoriteResult.Recorded -> read.snapshot
            is LibraryFavoriteResult.Retired -> null
            else -> throw AssertionError("job $id could not be inspected: $read")
        }
    }

    fun historyPage(after: LibraryCaptureHistoryCursor? = null): LibraryCaptureHistoryRead.Ready = runBlocking {
        when (val page = shelf.bulkCapture().history(selectionContext, after)) {
            is LibraryCaptureHistoryRead.Ready -> page
            else -> throw AssertionError("the store could not read this query's capture history: $page")
        }
    }

    /** Every capture of this query, all pages of one unchanged history. */
    fun captures(): List<LibraryCapturedSnapshot> {
        repeat(READ_TRIES) {
            val all = mutableListOf<LibraryCapturedSnapshot>()
            var page: LibraryCaptureHistoryRead = runBlocking { shelf.bulkCapture().history(selectionContext) }
            while (page is LibraryCaptureHistoryRead.Ready) {
                all += page.captures
                val next = page.next ?: return all
                page = runBlocking { shelf.bulkCapture().history(selectionContext, next) }
            }
            if (page == LibraryCaptureHistoryRead.Unknown) throw AssertionError("the store could not read the capture history")
        }
        throw AssertionError("the capture history kept changing while it was read")
    }

    fun captureIds(): Set<UUID> = captures().map { it.operationId }.toSet()

    /** The sealed games of [capture], from its own immutable target pages. */
    fun targets(capture: LibraryCapturedSnapshot): Set<UUID> = runBlocking {
        val ids = mutableSetOf<UUID>()
        var after: LibraryCaptureCursor? = null
        do {
            val page = shelf.bulkCapture().page(capture, after)
            page.targets.mapTo(ids) { it.gameId }
            after = page.next
        } while (after != null)
        ids
    }

    /** Waits for the one job a press started (never two) to reach what [done] accepts, by the store's reads alone. */
    fun awaitNewJob(known: Set<UUID>, millis: Long = JOB_MILLIS, done: (LibraryFavoriteSnapshot) -> Boolean): LibraryFavoriteSnapshot {
        var found: LibraryFavoriteSnapshot? = null
        waitFor("the new Favorite job", millis) {
            val fresh = jobs().filter { it.jobId !in known }
            check(fresh.size <= 1) { "one press started ${fresh.size} Favorite jobs" }
            found = fresh.singleOrNull()?.takeIf(done)
            found != null
        }
        return checkNotNull(found)
    }

    /** A finished addition counted every sealed target once, as the store's own Favorite sets say it should. */
    fun assertAdded(job: LibraryFavoriteSnapshot, targets: Set<UUID>, before: Set<UUID>) {
        assertEquals("the sealed targets", targets.size.toLong(), job.expectedCount)
        assertEquals("every sealed target processed", job.expectedCount, job.counts.processed)
        assertEquals("added: the targets that were not Favorites", (targets - before).size.toLong(), job.counts.added)
        assertEquals("already Favorite: the targets that were", (targets intersect before).size.toLong(),
            job.counts.alreadyFavorite)
    }

    // ---- Select mode --------------------------------------------------------------------------------------------------

    /**
     * Brings this query's durable state to a known start through the app's own controls: the whole library in the All
     * view, Select mode, an empty draft, and no Favorite job or capture that may be forgotten. Protected recovery (an Undo
     * still owed or conflicted, and a capture it references) is never abandoned (baseline 274); each test names its own
     * jobs and captures by the IDs it makes, so such a leftover is never mistaken for them.
     */
    fun startClean() {
        waitFor("no Favorite run left in this process", JOB_MILLIS) { favoriteWorkIdle() }
        val total = total()
        waitFor("the whole library, as the store counts it") {
            pageInFront() && count(hasText(shownLine(total), substring = true)) > 0
        }
        enterSelect()
        clearSelection()
        retireLeftoverJobs()
        forgetLeftoverCaptures()
    }

    /** Select from a card's long-press options (baseline 399); the bar then shows the store's draft. */
    fun enterSelect() {
        waitFor("the Library's cards") { pageInFront() && count(card) > 0 }
        // The first card, scrolled into view: after a tick further down, card 1 can be composed above the screen. A long
        // press made while the page resets after its own change can be lost (root, API 37, 2026-10-10), so it is made
        // again while no options window opened; opening options changes nothing.
        repeat(SELECT_TRIES) {
            if (count(hasText(text(R.string.batch_select)) and inWindow) > 0) return@repeat
            waitFor("the page in front") { pageInFront() }
            cardAt(0).performTouchInput { longClick() }
            runCatching { waitFor("the game's options", SELECT_MILLIS) { count(hasText(text(R.string.batch_select)) and inWindow) > 0 } }
        }
        pressInWindow(text(R.string.batch_select))
        waitFor("the selection bar with the store's draft") {
            pageInFront() && selecting() && onPage(selectedLine(draft().selectedCount))
        }
    }

    fun leaveSelect() {
        pressOnPage(text(R.string.batch_done))
        waitFor("normal browsing again") { pageInFront() && !selecting() }
    }

    fun clearSelection() {
        if (draft().selectedCount > 0L) pressOnPage(text(R.string.selection266_clear))
        waitFor("an empty selection, in the store and on the bar") {
            draft().selectedCount == 0L && onPage(selectedLine(0))
        }
    }

    /**
     * The card numbered [index] + 1 on the page, scrolled into view first: on a phone-width screen only the first card may
     * be composed (root, API 37, 2026-10-10: the second card did not exist until scrolled to).
     */
    private fun cardAt(index: Int): androidx.compose.ui.test.SemanticsNodeInteraction {
        val numbered = hasContentDescription(context.getString(R.string.browser_open_game, "${index + 1}. "), substring = true) and
            onThePage
        // Always scrolled to: a composed card can still lie outside the screen, where a touch cannot reach it.
        val grids = ui.onAllNodes(hasScrollToKeyAction() and onThePage)
        for (n in grids.fetchSemanticsNodes().indices) {
            if (runCatching { grids[n].performScrollToNode(numbered) }.isSuccess) break
        }
        ui.waitForIdle()
        return ui.onAllNodes(numbered).onFirst()
    }

    /**
     * Ticks the card at [index] with a touch, as a person does. A card's tick is admitted only once the page has read
     * which shown cards the draft holds, so an early touch can be refused; it is pressed again only while the store's
     * draft is provably unchanged.
     */
    fun tick(index: Int) {
        val before = draft().selectedCount
        repeat(TICK_TRIES) {
            waitFor("the bar's count of $before") { pageInFront() && onPage(selectedLine(before)) }
            cardAt(index).performClick()
            ui.waitForIdle()
            val deadline = SystemClock.uptimeMillis() + TICK_MILLIS
            while (SystemClock.uptimeMillis() < deadline) {
                val now = draft().selectedCount
                if (now == before + 1) {
                    waitFor("the bar's count of $now") { onPage(selectedLine(now)) }
                    return
                }
                assertEquals("only this tick changes the draft", before, now)
                SystemClock.sleep(POLL_MILLIS)
            }
        }
        throw AssertionError("card $index was never ticked")
    }

    /**
     * Seals the ticked games through the signed-out Free box art action, the Select bar's own capture without Favorites, and closes the scrape
     * chooser with Cancel, so nothing is fetched. The chooser names the store's count of the capture it offers.
     */
    fun captureByScrapeTitles(): LibraryCapturedSnapshot {
        val known = captureIds()
        val count = draft().selectedCount
        pressOnPage(text(R.string.freeart_selected))
        var made: LibraryCapturedSnapshot? = null
        waitFor("the sealed capture of the $count ticked games") {
            made = captures().singleOrNull { it.operationId !in known && it.state == LibraryCaptureState.Ready }
            made != null
        }
        val sealed = checkNotNull(made)
        assertEquals("the capture holds exactly the draft's games", count, sealed.capturedCount)
        waitFor("the chooser for the capture's ${sealed.expectedCount} games") {
            windowInFront() && inPanel(pickedLine(sealed.expectedCount))
        }
        pressInWindow(text(R.string.scrape_cancel))
        waitFor("the page after the chooser") { pageInFront() && selecting() }
        return sealed
    }

    /**
     * The Select bar's capture command (LibraryBrowser.captureSelection: the exact draft, the page's query, its fresh
     * same-read unified page proof and the draft's count) sent to the real store directly, for history large enough to page. Draft
     * and Favorites are untouched; the result must be a sealed Ready capture.
     */
    fun captureSelectedThroughStore(): LibraryCapturedSnapshot = runBlocking {
        val draft = shelf.selections().read(selectionContext)
        val catalog = com.goldenageretro.persistence.UnifiedLibraryCatalog.open(context,
            ui.activity.resources.configuration.locales[0].toLanguageTag())
        val displayed = try {
            (catalog.first(collection = query.collection) as? com.goldenageretro.persistence.UnifiedLibraryView.Page)?.summary
                ?: throw AssertionError("the unified page read the Select bar uses was unavailable")
        } finally { catalog.close() }
        val result = shelf.bulkCapture().capture(LibraryCaptureCommand(UUID.randomUUID(), draft, query,
            LibraryCaptureMode.Selected, displayed, draft.selectedCount))
        val sealed = (result as? LibraryCaptureResult.Recorded)?.snapshot
        if (sealed == null || sealed.state != LibraryCaptureState.Ready) throw AssertionError("the store refused the capture: $result")
        sealed
    }

    /**
     * Records [capture]'s Start exactly as the app's Add records it first (LibraryFavoriteWork.start), without the
     * in-process initial Resume that follows it there: the durable state a process death between the two leaves, which
     * baseline 266 requires to stay paused and inspection-only until an explicit Resume.
     */
    fun recordStartWithoutResume(capture: LibraryCapturedSnapshot): LibraryFavoriteSnapshot = runBlocking {
        val started = shelf.bulkFavorites().start(LibraryFavoriteStart(UUID.randomUUID(), capture.generation,
            capture.epoch, capture))
        (started as? LibraryFavoriteResult.Recorded)?.takeIf { !it.superseded }?.snapshot
            ?: throw AssertionError("the store refused the Start: $started")
    }

    /** The per-capture use lease a running draft copy or captured scrape holds for its whole operation (baseline 276). */
    fun useCapture(capture: LibraryCapturedSnapshot): LibraryCaptureUse =
        runBlocking { shelf.bulkCapture().use(capture) } ?: throw AssertionError("capture ${capture.operationId} could not be used")

    /** A real activity recreation: Select mode and open panels are UI state; drafts, jobs and captures are durable. */
    fun recreate() {
        val original = ui.activity
        ui.activityRule.scenario.recreate()
        waitFor("the recreated Library", STARTUP_MILLIS) { ui.activity !== original && pageInFront() && count(card) > 0 }
    }

    fun favoriteWorkIdle(): Boolean = ui.runOnUiThread { LibraryFavoriteWork.active == null }

    /**
     * Puts back, through the store's own revision-checked Favorite writer, any Favorite a failed test left changed; a
     * passing test has already undone its additions through the app, so this finds nothing to do.
     */
    fun restoreFavorites(before: Set<UUID>) {
        val now = favoriteIds()
        if (now == before) return
        val games = runBlocking { LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null) }
        runBlocking {
            games.filter { it.gameId in now && it.gameId !in before }.forEach { shelf.favorite(it, false) }
            games.filter { it.gameId in before && it.gameId !in now }.forEach { shelf.favorite(it, true) }
        }
    }

    // ---- The Favorite jobs panel --------------------------------------------------------------------------------------

    fun openJobs() {
        pressOnPage(text(R.string.favorite266_jobs))
        waitFor("the Favorite jobs panel, read") {
            windowInFront() && inPanel(text(R.string.favorite266_inspection)) && !inPanel(text(R.string.favorite266_loading))
        }
    }

    fun closeJobs() {
        pressInWindow(text(R.string.favorite266_close))
        waitFor("the page again") { pageInFront() && count(isDialog()) == 0 }
    }

    /**
     * Selects job [id]'s row. A press on a row the panel has just re-read is ignored as stale (owned input), and after a
     * large job the panel re-reads on each library change for a while (root, API 37, 2026-10-10), so the press is repeated
     * until the details show; selecting writes nothing, so a repeat cannot change the store.
     */
    fun selectJob(id: UUID) = selectRow(jobLabel(id)) { inList(id) }

    private fun selectRow(label: String, show: () -> Unit) {
        repeat(SELECT_TRIES) {
            show()
            pressInWindow(hasText(label), label)
            if (runCatching { waitFor("$label's details", SELECT_MILLIS) { detail(label) } }.isSuccess) return
        }
        waitFor("$label's details") { detail(label) }
    }

    /**
     * Waits until job [id] is in the store as [check] accepts and the panel shows that very snapshot: [status], its
     * counts and its Undo counts.
     */
    fun jobShows(id: UUID, status: Int, millis: Long = STEP_MILLIS,
        check: (LibraryFavoriteSnapshot) -> Boolean): LibraryFavoriteSnapshot {
        var seen: LibraryFavoriteSnapshot? = null
        waitFor("job $id as '${text(status)}' with the store's counts", millis) {
            val now = job(id)?.takeIf(check)
            seen = now
            now != null && detail(text(status)) && detail(countsLine(now)) && detail(undoLine(now))
        }
        return checkNotNull(seen)
    }

    /** Forget job history asks first, with Keep history as the focused safe default (baseline 274). */
    private fun askToForgetJob(id: UUID) {
        pressInWindow(text(R.string.favorite274_forget_history))
        waitFor("job $id's forget question, with Keep history focused") {
            inPanel(text(R.string.favorite274_confirm_prompt)) && focusedInWindow(text(R.string.favorite274_cancel_confirm))
        }
    }

    /** Forgets job [id]'s history through the panel; [keepFirst] answers Keep history once and proves the job stays. */
    fun forgetJob(id: UUID, keepFirst: Boolean) {
        selectJob(id)
        if (keepFirst) {
            askToForgetJob(id)
            pressInWindow(text(R.string.favorite274_cancel_confirm))
            waitFor("job $id kept, its question gone") {
                !inPanel(text(R.string.favorite274_confirm_prompt)) && job(id) != null
            }
        }
        askToForgetJob(id)
        pressInWindow(text(R.string.favorite274_confirm_forget))
        waitFor("job $id forgotten") { job(id) == null }
    }

    private fun retireLeftoverJobs() {
        val leftovers = jobs()
        val pending = ui.runOnUiThread { LibraryFavoriteWork.pending }
        if (leftovers.isEmpty() && !pending) return
        openJobs()
        if (pending) {
            pressInWindow(text(R.string.favorite266_resolve))
            waitFor("the uncertain Favorite request resolved") { !ui.runOnUiThread { LibraryFavoriteWork.pending } }
        }
        for (left in leftovers) {
            if (left.state == LibraryFavoriteState.UndoPaused || left.state == LibraryFavoriteState.UndoConflict) continue
            selectJob(left.jobId)
            if (left.state == LibraryFavoriteState.Paused) {
                pressInWindow(text(R.string.favorite266_cancel))
                waitFor("leftover job ${left.jobId} cancelled") { job(left.jobId)?.state == LibraryFavoriteState.Cancelled }
            }
            forgetJob(left.jobId, keepFirst = false)
        }
        closeJobs()
    }

    // ---- The Capture history panel ------------------------------------------------------------------------------------

    fun openHistory() {
        // Capture history is on the Select bar; a cleanup after a finished job may start from normal browsing.
        if (!selecting()) enterSelect()
        pressOnPage(text(R.string.capture276_history))
        waitFor("the Capture history panel, read") {
            windowInFront() && inPanel(text(R.string.capture276_inspection)) && !inPanel(text(R.string.capture276_loading))
        }
    }

    fun closeHistory() {
        pressInWindow(text(R.string.capture276_close))
        waitFor("the page again") { pageInFront() && count(isDialog()) == 0 }
    }

    /** Selects capture [id]'s row, pressed again while a re-read made the press stale (as [selectJob]). */
    fun selectCapture(id: UUID) = selectRow(captureLabel(id)) { inList(id) }

    /** The selected Ready capture's details: its state and the store's counts. */
    fun captureShows(capture: LibraryCapturedSnapshot) = waitFor("capture ${capture.operationId} with the store's counts") {
        detail(captureLabel(capture.operationId)) && detail(text(R.string.capture276_ready)) && detail(captureCounts(capture))
    }

    /** The row of [capture] in the open page of the list, with the store's counts. */
    fun captureRowShown(capture: LibraryCapturedSnapshot): Boolean = inList(capture.operationId) &&
        count(hasText(captureLabel(capture.operationId)) and hasText(captureCounts(capture)) and hasClickAction() and inWindow) > 0

    /** Forget captured selection asks first, with Keep history as the focused safe default (baseline 276). */
    fun askToForgetCapture(id: UUID) {
        pressInWindow(text(R.string.capture276_forget))
        waitFor("capture $id's forget question, with Keep history focused") {
            inPanel(text(R.string.capture276_confirm_prompt)) && focusedInWindow(text(R.string.capture276_cancel_confirm))
        }
    }

    fun confirmForgetCapture(id: UUID) {
        askToForgetCapture(id)
        pressInWindow(text(R.string.capture276_confirm_forget))
    }

    /**
     * Forgets each of [ids] through the panel, each answered Capture history forgotten and gone from the store. They go in
     * the store's own order, as the panel's first page lists them, so each is on the page shown when its turn comes.
     */
    fun forgetCaptures(ids: Collection<UUID>) {
        val ordered = captures().map { it.operationId }.filter { it in ids }
        assertEquals("every capture to forget is in the store", ids.toSet(), ordered.toSet())
        openHistory()
        for (id in ordered) {
            selectCapture(id)
            confirmForgetCapture(id)
            waitFor("capture $id forgotten") { id !in captureIds() && inPanel(text(R.string.capture276_retired)) }
        }
        closeHistory()
    }

    private fun forgetLeftoverCaptures() {
        val leftovers = captures()
        val pending = ui.runOnUiThread { LibraryCaptureHistoryWork.pending }
        if (leftovers.isEmpty() && !pending) return
        openHistory()
        if (pending) {
            pressInWindow(text(R.string.capture276_resolve))
            waitFor("the uncertain Forget resolved") { !ui.runOnUiThread { LibraryCaptureHistoryWork.pending } }
        }
        for (left in leftovers) {
            selectCapture(left.operationId)
            confirmForgetCapture(left.operationId)
            // Forgotten, or honestly refused while a protected Favorite recovery still references it.
            waitFor("leftover capture ${left.operationId} forgotten or refused") {
                left.operationId !in captureIds() || inPanel(text(R.string.capture276_referenced))
            }
        }
        closeHistory()
    }

    internal companion object {
        const val STEP_MILLIS = 20_000L
        const val JOB_MILLIS = 120_000L
        const val BULK_MILLIS = 300_000L
    }
}

/**
 * Four real holders of the process's shared optional-work budget (baseline 277's coroutine Semaphore of four in
 * LibraryBackgroundWork), as four running scans or scrapes would hold it. While they hold it, an admitted Favorite run
 * waits before its next bounded batch, so the screen can be read while the run is admitted and nothing is written yet.
 * Cancel and Undo revocation do not use this budget (baseline 277), so they still reach that run. Closing releases all
 * four, and the waiting run then meets whatever its job became.
 */
internal class BudgetHolders : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val release = CompletableDeferred<Unit>()
    private val held = CountDownLatch(BUDGET_SLOTS)
    private val holders = List(BUDGET_SLOTS) {
        scope.launch { LibraryBackgroundWork.run { held.countDown(); release.await() } }
    }

    init {
        if (!held.await(HOLD_SECONDS, TimeUnit.SECONDS)) {
            close()
            throw AssertionError("the four shared background slots never came free")
        }
    }

    override fun close() {
        release.complete(Unit)
        runBlocking { withTimeout(RELEASE_MILLIS) { holders.joinAll() } }
        scope.cancel()
    }
}

private const val STARTUP_MILLIS = 30_000L
private const val FOCUS_MILLIS = 15_000L
private const val SCAN_MILLIS = 240_000L
private const val BUSY_RETRY_MILLIS = 2_000L
private const val TICK_MILLIS = 5_000L
private const val POLL_MILLIS = 100L
private const val TICK_TRIES = 3
private const val SELECT_TRIES = 6
private const val SELECT_MILLIS = 5_000L
private const val READ_TRIES = 5
private const val BUDGET_SLOTS = 4
private const val HOLD_SECONDS = 60L
private const val RELEASE_MILLIS = 30_000L
