/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.hardware.display.DisplayManager
import android.content.Intent
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.junit4.v2.AndroidComposeTestRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.launcher.launch.startWithPath
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.ArrangementCodec
import com.goldenageretro.hardware.ContentRoles
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.Label
import com.goldenageretro.hardware.PhysicalLayout
import com.goldenageretro.hardware.UsableSurfaces
import com.goldenageretro.persistence.DisplayArrangements
import com.goldenageretro.persistence.DisplayArrangementResult
import kotlinx.coroutines.runBlocking
import java.util.UUID
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-21.
/** Library400: actual owned windows on an emulator overlay, never a second data or launch owner. */
@RunWith(AndroidJUnit4::class)
class CompanionGameDetailsTest {
    // The v2 rule with Main started as Android starts it ([mainStart]): through Home in Android 11's Home pass, and
    // otherwise the same launcher start the class-based factory makes.
    @get:Rule val ui = AndroidComposeTestRule(ActivityScenarioRule<MainActivity>(mainStart())) { rule ->
        var activity: MainActivity? = null
        rule.scenario.onActivity { activity = it }
        checkNotNull(activity)
    }
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var fixture: GenreEditorFixture? = null
    private val mediaDiagnostics = mutableListOf<String>()
    private var mediaDiagnosticCase = "media"

    private fun observeMediaWindow(label: String) {
        val windows = ui.runOnUiThread { WindowInspector.getGlobalWindowViews().joinToString("\n") {
            "${it.javaClass.simpleName} display=${it.display?.displayId} focus=${it.hasWindowFocus()}" +
                " visible=${it.visibility} dialog=${containsDialog(it)}"
        } }
        val input = instrumentation.uiAutomation.executeShellCommand("dumpsys input").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
        }.lineSequence().filter { "FocusedDisplayId:" in it || "FocusedWindow" in it }.take(8).joinToString("\n")
        mediaDiagnostics.add("${android.os.SystemClock.uptimeMillis()} $label\n$windows\n$input")
    }

    @After fun releaseOwnedWindows() {
        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
        OverlayScreens.remove()
        fixture?.close()
        if (mediaDiagnostics.isNotEmpty()) {
            val name = InstrumentationRegistry.getArguments().getString("goldenage413DiagnosticName")
            if (name != null && Regex("home-companion413-[a-z0-9-]+\\.txt").matches(name)) {
                val directory = java.io.File(instrumentation.targetContext.cacheDir, "native-qualification413")
                check(directory.isDirectory || directory.mkdirs())
                val file = java.io.File(directory, name.removeSuffix(".txt") + "-$mediaDiagnosticCase.txt")
                check(file.createNewFile()) { "Never overwrite an earlier media-window observation" }
                file.writeText(mediaDiagnostics.joinToString("\n"))
            }
        }
    }

    internal fun otherDisplay(dimensions: String = "1280x720/213"): Int {
        instrumentation.uiAutomation.executeShellCommand("settings put global overlay_display_devices $dimensions").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
        }
        val displays = ui.activity.getSystemService(DisplayManager::class.java)
        ui.waitUntil(15_000) { displays.displays.size == 2 }
        //406: wait for the owned secondary Home to draw, not to steal global input from a foreground Main.
        // The app's noninteractive resting Presentation may legitimately leave input on Main throughout.
        val other = displays.displays.single { it.displayId != ui.activity.display!!.displayId }.displayId
        waitForSecondaryHomeDrawn(other)
        // Overlay creation can move Android's focused display. Return explicitly to the tested Library Activity;
        // background display appearance alone must never authorize a new game window.
        instrumentation.uiAutomation.executeShellCommand("am start --display ${ui.activity.display!!.displayId} -n " +
            "${ui.activity.packageName}/${MainActivity::class.java.name}").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
        }
        ui.waitUntil(15_000) { ui.activity.window.decorView.hasWindowFocus() }
        return displays.displays.single { it.displayId != ui.activity.display!!.displayId }.displayId
    }

    /** Native drawing, also on reconnect, precedes the explicit foreground return request. */
    private fun waitForSecondaryHomeDrawn(other: Int) {
        // Android starts a secondary Home on a new overlay screen in the API 37 image and none in the API 30 image. Wait
        // for one once it exists, until it has drawn; a Home that starts and never draws still fails, and a screen
        // that gets none within the wait has nothing to wait for (INV-510; baseline 572).
        var started = false
        val drawn = try {
            ui.waitUntil(15_000) {
                val activities = instrumentation.uiAutomation.executeShellCommand("dumpsys activity activities").use {
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
                }
                val section = ActivityDump.section(activities, other)
                started = started || section.contains("SecondaryDisplayLauncher")
                started && section.contains("reportedDrawn=true")
            }
            true
        } catch (_: androidx.compose.ui.test.ComposeTimeoutException) { false }
        assertTrue("the secondary Home started on screen $other but never drew", drawn || !started)
    }

    /** Settings resumed in [dump], in either Android spelling (ActivityDump; INV-510). */
    private fun settingsResumed(dump: String): Boolean = ActivityDump.resumed(dump, "com\\.android\\.settings/")

    private fun dialogDisplays(): Set<Int> = WindowInspector.getGlobalWindowViews()
        .filter { it.visibility == View.VISIBLE && containsDialog(it) }
        .mapNotNull { it.display?.displayId }.toSet()

    private fun containsDialog(view: View): Boolean = view.javaClass.simpleName == "DialogLayout" ||
        view is android.view.ViewGroup && (0 until view.childCount).any { containsDialog(view.getChildAt(it)) }

    internal fun show(owned: GenreEditorFixture = GenreEditorFixture(), includeChooser: Boolean = false,
        launchStatus: String? = null, rootOverlay: @Composable () -> Unit = {}, onLaunch: (View) -> Unit = {}) {
        fixture = owned
        val showing = mutableStateOf(true)
        val chooser = mutableStateOf(false)
        val sheet = LibraryPlayWithSheet(owned.games[0], "nes", PlayWithAuthority(Any(), "", false,
            LocalSearchScope.GAMES, null, 0, null, 0), PlayWithOrigin.DETAILS).apply { begin(LibraryPlayWithState.Unavailable) }
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        instrumentation.uiAutomation.executeShellCommand("am start --display ${ui.activity.display!!.displayId} -n " +
            "${ui.activity.packageName}/${MainActivity::class.java.name}").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
        }
        ui.waitUntil(15_000) { ui.activity.window.decorView.hasWindowFocus() }
        ui.waitForIdle()
        //413 diagnostics: replacing the fixture composition must not hide an unfinished native transition.
        val transitionTrace = mutableListOf<String>()
        fun observeTransition(label: String) {
            if (transitionTrace.size == 72) transitionTrace.removeAt(0)
            val monitor = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
            val native = listOf(androidx.test.runner.lifecycle.Stage.RESUMED, androidx.test.runner.lifecycle.Stage.STARTED,
                androidx.test.runner.lifecycle.Stage.PAUSED, androidx.test.runner.lifecycle.Stage.STOPPED)
                .flatMap { monitor.getActivitiesInStage(it) }.filterIsInstance<CompanionActivity>().distinct()
            val companions = native.joinToString { activity ->
                val entry = CompanionEntries.find(activity.intent.getStringExtra("goldenage.companion.rendering-lease"))
                "task=${activity.taskId},display=${activity.display?.displayId},finishing=${activity.isFinishing}," +
                    "entry=${entry != null},interactive=${entry?.interactive},rendered=${entry?.rendered}," +
                    "returnRequested=${entry?.restingReturnRequested},refused=${entry?.refused}"
            }
            transitionTrace.add("${android.os.SystemClock.uptimeMillis()} $label Main=${ui.activity.display?.displayId}," +
                "focus=${ui.activity.hasWindowFocus()},companions=[$companions]")
        }
        val nativeFocus = android.view.ViewTreeObserver.OnWindowFocusChangeListener { observeTransition("focus=$it") }
        ui.runOnUiThread {
            observeTransition("before fixture composition")
            ui.activity.window.decorView.viewTreeObserver.addOnWindowFocusChangeListener(nativeFocus)
        }
        ui.runOnUiThread { ui.activity.setContent {
            CompositionLocalProvider(LocalContext provides owned.context) {
                val surface = rememberCompanionSurface()
                CompositionLocalProvider(LocalCompanionSurface provides surface) {
                    CompanionRestingScreen(theme, surface)
                    if (showing.value) GameView(theme, owned.games[0], GameArt(owned.context), onPlay = {}, onFavorite = {},
                        onClose = { showing.value = false }, onLaunch = onLaunch, launchStatus = launchStatus,
                        onPlayWith = if (includeChooser) ({ chooser.value = true }) else null, playWithOpen = chooser.value)
                    if (chooser.value) CompanionGameDetails {
                        LibraryPlayWithDialog(theme, sheet, owned.games[0].title!!,
                            onPick = { _, _ -> }, onConfirm = {}, onScope = { _, _ -> }, onAsk = {},
                            onRetryRead = {}, onInputLost = {},
                            onClose = { rendered -> if (sheet.inFront() && sheet.admit(rendered)) chooser.value = false })
                    }
                    rootOverlay()
                }
            }
        } }
        try {
            ui.waitUntil(30_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view_play)) and
                hasAnyAncestor(isDialog())).fetchSemanticsNodes().size == 1 }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            //413: observe the unchanged render timeout; native dumps never grant focus or waive the assertion.
            val name = InstrumentationRegistry.getArguments().getString("goldenage413DiagnosticName")
            if (name != null && Regex("home-companion413-[a-z0-9-]+\\.txt").matches(name)) try {
                val directory = java.io.File(instrumentation.targetContext.cacheDir, "native-qualification413")
                check(directory.isDirectory || directory.mkdirs())
                val file = java.io.File(directory, name.removeSuffix(".txt") + "-show.txt")
                check(file.createNewFile()) { "Never overwrite an earlier native render failure" }
                val windows = ui.runOnUiThread { WindowInspector.getGlobalWindowViews().joinToString("\n") {
                    "${it.javaClass.simpleName} display=${it.display?.displayId} attached=${it.isAttachedToWindow}" +
                        " focus=${it.hasWindowFocus()} dialog=${containsDialog(it)}"
                } }
                val activities = instrumentation.uiAutomation.executeShellCommand("dumpsys activity activities").use {
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
                }
                val input = instrumentation.uiAutomation.executeShellCommand("dumpsys input").use {
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
                }
                file.writeText(transitionTrace.joinToString("\n") + "\n" + windows + "\n" + activities + "\n" + input)
            } catch (diagnosticFailure: Exception) { failure.addSuppressed(diagnosticFailure) }
            throw failure
        } finally {
            ui.runOnUiThread {
                val observer = ui.activity.window.decorView.viewTreeObserver
                if (observer.isAlive) observer.removeOnWindowFocusChangeListener(nativeFocus)
            }
        }
        // Rendering precedes native focus admission; wait for the actual dialog window, never bypass its guard.
        ui.waitUntil(15_000) { WindowInspector.getGlobalWindowViews().any {
            it.visibility == View.VISIBLE && containsDialog(it) && it.hasWindowFocus()
        } }
    }

    @Test fun selectedGameDetailsUseTheOtherUsableDisplay() {
        val other = otherDisplay()
        show()
        ui.runOnIdle { assertEquals("the game dialog belongs to the other real window/display", setOf(other), dialogDisplays()) }
    }

    @Test fun singleScreenKeepsItsExistingLocalGameDialog() {
        OverlayScreens.remove()
        show()
        ui.runOnIdle { assertEquals(setOf(ui.activity.display!!.displayId), dialogDisplays()) }
    }

    @Test fun losingTheOtherDisplayKeepsTheSameGameUsableLocally() {
        mediaDiagnosticCase = "display-loss"
        otherDisplay()
        var activatedDisplay: Int? = null
        show { activatedDisplay = it.display?.displayId }
        OverlayScreens.remove()
        ui.waitUntil(15_000) { dialogDisplays() == setOf(ui.activity.display!!.displayId) }
        observeMediaWindow("local dialog rendered after display loss, before native input readiness")
        // A semantics node can appear before Android gives its replacement dialog input authority.
        ui.waitUntil(15_000) { WindowInspector.getGlobalWindowViews().any {
            it.display?.displayId == ui.activity.display!!.displayId && containsDialog(it) && it.hasWindowFocus()
        } }
        assertTrue(ui.onAllNodes(hasText(fixture!!.games[0].title!!)).fetchSemanticsNodes().isNotEmpty())
        ui.onNode(hasText(ui.activity.getString(R.string.view_play)) and hasAnyAncestor(isDialog())).performClick()
        ui.runOnIdle { assertEquals(ui.activity.display!!.displayId, activatedDisplay) }
    }

    /** Thor402: a local modal owns foreground while the temporarily lost companion returns. */
    @Test fun returningCompanionRestoresTheSameGameAndVideoTabFromTheOwnedLocalModal() {
        mediaDiagnosticCase = "display-reconnect"
        otherDisplay("1240x1080/369")
        val owned = mediaFixture(listOf(com.goldenageretro.launcher.art.MediaKind.BOX, com.goldenageretro.launcher.art.MediaKind.VIDEO))
        var launches = 0
        show(owned) { launches++ }
        // Artwork arrives off-main; a visible Play button does not establish that the Video tab is ready.
        ui.waitUntil(15_000) { ui.onAllNodes(androidx.compose.ui.test.hasTestTag(PICTURES_DROPDOWN) and
            hasAnyAncestor(isDialog()), useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        pickPicture(R.string.view_tab_video)
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view401_video_unreadable))).fetchSemanticsNodes().size == 1 }
        OverlayScreens.remove()
        val primary = ui.activity.display!!.displayId
        ui.waitUntil(15_000) { dialogDisplays() == setOf(primary) }
        fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
        }
        shell("settings put global overlay_display_devices 1240x1080/369")
        val manager = ui.activity.getSystemService(DisplayManager::class.java)
        ui.waitUntil(15_000) { manager.displays.size == 2 }
        val returned = manager.displays.single { it.displayId != primary }.displayId
        waitForSecondaryHomeDrawn(returned)
        // Explicitly resume the source app; reconnect while some unrelated window owns input may not launch it.
        shell("am start --display $primary -n ${ui.activity.packageName}/${MainActivity::class.java.name}")
        observeMediaWindow("reconnect source requested, before observing native owned dialog")
        try {
            ui.waitUntil(15_000) { WindowInspector.getGlobalWindowViews().any {
                // A legitimate transfer can finish before this observer samples the intermediate primary focus.
                it.display?.displayId in setOf(primary, returned) && containsDialog(it) && it.hasWindowFocus()
            } }
        } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            println("Reconnect native prerequisite: primary=$primary returned=$returned dialogs=${dialogDisplays()}")
            WindowInspector.getGlobalWindowViews().forEach {
                println("Native window display=${it.display?.displayId} visible=${it.visibility} dialog=${containsDialog(it)} focus=${it.hasWindowFocus()}")
            }
            instrumentation.uiAutomation.executeShellCommand("dumpsys activity activities").use {
                println(android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText())
            }
            throw timeout
        }
        ui.waitUntil(15_000) { dialogDisplays() == setOf(returned) }
        ui.waitUntil(15_000) { WindowInspector.getGlobalWindowViews().any {
            it.display?.displayId == returned && containsDialog(it) && it.hasWindowFocus()
        } }
        assertEquals(0, launches)
        assertEquals(1, ui.onAllNodes(hasText("Full screen fixture")).fetchSemanticsNodes().size)
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view401_video_unreadable))).fetchSemanticsNodes().size == 1 }
        ui.onNode(hasText(ui.activity.getString(R.string.view_close)) and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(15_000) { dialogDisplays().isEmpty() && ui.activity.window.decorView.hasWindowFocus() }
        assertEquals(0, launches)
    }

    /**402: recreating the native windows must not put the covered game above its retained reader. */
    @Test fun returningCompanionKeepsExpandedVideoAndItsBackControlOwnsInput() {
        otherDisplay("1240x1080/369")
        var launches = 0
        show(mediaFixture(listOf(com.goldenageretro.launcher.art.MediaKind.VIDEO))) { launches++ }
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view401_video_unreadable))).fetchSemanticsNodes().size == 1 }
        ui.onNode(hasText(ui.activity.getString(R.string.view401_full_screen))).performClick()
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view_back_to_game))).fetchSemanticsNodes().size == 1 }
        OverlayScreens.remove()
        val primary = ui.activity.display!!.displayId
        ui.waitUntil(15_000) { dialogDisplays() == setOf(primary) }
        fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
        }
        shell("settings put global overlay_display_devices 1240x1080/369")
        val manager = ui.activity.getSystemService(DisplayManager::class.java)
        ui.waitUntil(15_000) { manager.displays.size == 2 }
        val returned = manager.displays.single { it.displayId != primary }.displayId
        waitForSecondaryHomeDrawn(returned)
        shell("am start --display $primary -n ${ui.activity.packageName}/${MainActivity::class.java.name}")
        try {
            ui.waitUntil(15_000) { dialogDisplays() == setOf(returned) }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            println("402 reader recovery: primary=$primary returned=$returned lifecycle=${ui.activity.lifecycle.currentState}")
            println(ui.runOnUiThread { WindowInspector.getGlobalWindowViews().map {
                "display=${it.display?.displayId} visible=${it.visibility} focus=${it.hasWindowFocus()} dialog=${containsDialog(it)}"
            } })
            throw failure
        }
        ui.waitUntil(15_000) { WindowInspector.getGlobalWindowViews().any {
            it.display?.displayId == returned && containsDialog(it) && it.hasWindowFocus()
        } }
        // Reconnected native windows precede the asynchronous card/media read; wait for the real reader.
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view_back_to_game))).fetchSemanticsNodes().size == 1 }
        assertEquals(1, ui.onAllNodes(hasText(ui.activity.getString(R.string.view_back_to_game))).fetchSemanticsNodes().size)
        ui.onNode(hasText(ui.activity.getString(R.string.view_back_to_game))).performClick()
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view_back_to_game))).fetchSemanticsNodes().isEmpty() }
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view401_video_unreadable))).fetchSemanticsNodes().size == 1 }
        assertEquals(1, ui.onAllNodes(hasText("Full screen fixture")).fetchSemanticsNodes().size)
        assertEquals(0, launches)
    }

    @Test fun closeReturnsToTheRestingLogoAndTheLibraryOwnsFocus() {
        val other = otherDisplay()
        show()
        ui.onNode(hasText(ui.activity.getString(R.string.view_close)) and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(15_000) { dialogDisplays().isEmpty() }
        ui.waitUntil(15_000) { dialogDisplays().isEmpty() && ui.activity.window.decorView.hasWindowFocus() }
        // Since baseline 1045 the resting logo is CompanionActivity on every screen; it returns once that activity starts.
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.brand_wordmark))).fetchSemanticsNodes().isNotEmpty() }
        // Its first transition holds native focus briefly and returns it to the Library.
        ui.waitUntil(15_000) { ui.activity.window.decorView.hasWindowFocus() }
        // Companion Activity finish is asynchronous; inspect the sole resting window only after disposal completes.
        ui.waitUntil(15_000) { WindowInspector.getGlobalWindowViews().count { it.display?.displayId == other } == 1 }
        ui.runOnIdle {
            val window = WindowInspector.getGlobalWindowViews().single { it.display?.displayId == other }
            val flags = (window.layoutParams as WindowManager.LayoutParams).flags
            assertTrue(flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE == 0)
            assertTrue(flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        }
    }

    @Test fun playFromTheCompanionMovesTheActualExternalActivityToTheLibraryDisplay() {
        val other = otherDisplay()
        fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
        }
        val primary = ui.activity.display!!.displayId
        shell("am start --display $other -a android.settings.SETTINGS")
        shell("am start --display $primary -n ${ui.activity.packageName}/${MainActivity::class.java.name}")
        ui.waitUntil(15_000) { ui.activity.window.decorView.hasWindowFocus() }
        var activatedDisplay: Int? = null
        show { window ->
            activatedDisplay = window.display?.displayId
            startWithPath(ui.activity, Intent(Settings.ACTION_SETTINGS))
        }
        ui.onNode(hasText(ui.activity.getString(R.string.view_play)) and hasAnyAncestor(isDialog())).performClick()
        ui.runOnIdle { assertEquals("Play must be admitted from the selected companion window", other, activatedDisplay) }
        ui.waitUntil(15_000) {
            val dump = shell("dumpsys activity activities")
            val section = ActivityDump.section(dump, primary)
            settingsResumed(section)
        }
        assertEquals(other, activatedDisplay)
        shell("am start --display $primary -n ${ui.activity.packageName}/${MainActivity::class.java.name}")
    }

    @Test fun aRememberedSingleScreenChoiceIsRespectedAndNeverRewritten() {
        otherDisplay()
        val owned = GenreEditorFixture()
        fixture = owned
        val surfaces = UsableSurfaces.usable(AndroidCapabilityObserver(owned.context).observe())
        val labels = mapOf(Label.One to DisplaySignature.of(surfaces.single { it.sessionId == ui.activity.display!!.displayId }),
            Label.Two to DisplaySignature.of(surfaces.single { it.sessionId != ui.activity.display!!.displayId }))
        val arrangement = Arrangement(labels, PhysicalLayout.Single(Label.One), ContentRoles(Label.One, Label.One))
        val digest = DisplayArrangements.configurationDigest(arrangement.configurationKey)
        val before = runBlocking {
            val store = DisplayArrangements.open(owned.context)
            assertTrue(store.confirm(digest, ArrangementCodec.encode(arrangement), null, 0, UUID.randomUUID())
                is DisplayArrangementResult.Recorded)
            store.read(digest)
        }
        show(owned)
        val currentSurfaces = UsableSurfaces.usable(AndroidCapabilityObserver(owned.context).observe())
        val currentDigest = DisplayArrangements.configurationDigest(
            Arrangement.configurationKey(currentSurfaces.map(DisplaySignature::of)))
        assertEquals("Opening the companion must not change the saved screen configuration", digest, currentDigest)
        assertEquals(before, runBlocking { DisplayArrangements.open(owned.context).read(currentDigest) })
        ui.runOnIdle { assertEquals(setOf(ui.activity.display!!.displayId), dialogDisplays()) }
        assertEquals(before, runBlocking { DisplayArrangements.open(owned.context).read(digest) })
    }

    @Test fun anIntentWithoutTheLiveRenderingLeaseCannotReopenGameDetails() {
        val other = otherDisplay()
        ui.runOnUiThread {
            ui.activity.setContent { }
            ui.activity.startActivity(Intent(ui.activity, CompanionActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
                android.app.ActivityOptions.makeBasic().setLaunchDisplayId(other).toBundle())
        }
        ui.waitUntil(15_000) {
            WindowInspector.getGlobalWindowViews().none { it.visibility == View.VISIBLE && it.display?.displayId == other }
        }
        ui.runOnIdle { assertTrue("missing lease never renders a selectable game", dialogDisplays().isEmpty()) }
    }

    @Test fun closingTheRealChooserReturnsInputToTheSameOtherScreenGame() {
        val other = otherDisplay()
        var activated: Int? = null
        show(includeChooser = true) { activated = it.display?.displayId }
        ui.onNode(hasText(ui.activity.getString(R.string.card_play_with)) and hasAnyAncestor(isDialog())).performClick()
        val title = ui.activity.getString(R.string.play_with_title, fixture!!.games[0].title!!)
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle {
            assertEquals(setOf(other), dialogDisplays())
            assertEquals(2, WindowInspector.getGlobalWindowViews().count { it.visibility == View.VISIBLE && containsDialog(it) })
        }
        ui.onNode(hasText(ui.activity.getString(R.string.view_play)) and hasAnyAncestor(isDialog())).performClick()
        assertEquals("covered game cannot act through the chooser", null, activated)
        ui.onNode(hasText(ui.activity.getString(R.string.view_close)) and
            hasAnyAncestor(isDialog() and hasAnyDescendant(hasText(title)))).performClick()
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(title)).fetchSemanticsNodes().isEmpty() }
        // Chooser semantics disappear before Android completes native dialog disposal/focus restoration.
        ui.waitUntil(15_000) {
            val dialogs = WindowInspector.getGlobalWindowViews().filter { it.visibility == View.VISIBLE && containsDialog(it) }
            dialogs.size == 1 && dialogs.single().display?.displayId == other && dialogs.single().hasWindowFocus()
        }
        ui.onNode(hasText(ui.activity.getString(R.string.view_play)) and hasAnyAncestor(isDialog())).performClick()
        ui.runOnIdle { assertEquals(other, activated) }
    }

    @Test fun displayLossWhileAnExternalAppIsInFrontCannotBringLibraryForward() {
        otherDisplay()
        var launches = 0
        show { launches++ }
        ui.runOnUiThread { startWithPath(ui.activity, Intent(Settings.ACTION_SETTINGS)) }
        fun settingsInFront(): Boolean {
            val dump = instrumentation.uiAutomation.executeShellCommand("dumpsys activity activities").use {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
            }
            return settingsResumed(dump)
        }
        ui.waitUntil(15_000) { settingsInFront() }
        OverlayScreens.remove()
        ui.waitForIdle()
        assertTrue("display loss must not take external foreground", settingsInFront())
        assertEquals("display change never activates Play", 0, launches)
        instrumentation.uiAutomation.executeShellCommand("am start --display ${ui.activity.display!!.displayId} -n " +
            "${ui.activity.packageName}/${MainActivity::class.java.name}").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
        }
        ui.waitUntil(15_000) { dialogDisplays() == setOf(ui.activity.display!!.displayId) }
    }

    /** Real Thor401 failure: all media plus long details must not push the three main actions off screen. */
    @Test fun allMediaAndLongDetailsKeepTheThreeActionsWholeOnTheSmallCompanion() {
        val other = otherDisplay("1240x1080/369")
        val owned = GenreEditorFixture()
        fixture = owned
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        val bytes = java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        val description = "An extensive description of this fictional game, its characters, rules and history. ".repeat(30)
        com.goldenageretro.launcher.scrape.ScrapedMedia(owned.context).save(owned.games[0].gameId.toString(),
            com.goldenageretro.launcher.scrape.ScrapedGame(null, "Companion layout fixture", description, "1985", "Fixture studio", emptyMap()),
            com.goldenageretro.launcher.art.MediaKind.entries.associateWith { bytes })
        show(owned, includeChooser = true, launchStatus = "Saved 8 files and the details from ScreenScraper.")
        ui.waitUntil(15_000) { ui.onAllNodes(hasText("Companion layout fixture")).fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle { assertEquals(setOf(other), dialogDisplays()) }
        for (resource in listOf(R.string.view_play, R.string.browser_favorite, R.string.view_close, R.string.view_keys)) {
            val label = ui.activity.getString(resource)
            val node = ui.onNode(hasText(label) and hasAnyAncestor(isDialog()), useUnmergedTree = true).fetchSemanticsNode()
            val bounds = node.boundsInRoot
            assertTrue("$label has its entire rendered height in the viewport: $bounds / ${node.size}",
                node.size.height > 0 && bounds.height >= node.size.height - 1f && bounds.top >= 0f)
        }
    }

    /**
     * INV-812, INV-813, INV-814 (Doug, 2026-11-04: "clean up the buttons"): on the Thor's bottom-screen size the title and
     * system line are drawn whole, the extra actions are one Settings window with all of them in view, and Full screen is
     * the solid chip. Before the fix the title was a sliver above a ragged wall of buttons, and the chip's name was drawn
     * over the art.
     */
    @Test fun theTitleIsWholeAndTheSettingsAreOneWindowOnTheSmallCompanion1133() {
        val other = otherDisplay("1240x1080/369")
        val owned = GenreEditorFixture()
        fixture = owned
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        val bytes = java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        com.goldenageretro.launcher.scrape.ScrapedMedia(owned.context).save(owned.games[0].gameId.toString(),
            com.goldenageretro.launcher.scrape.ScrapedGame(null, "Even buttons fixture", "A description. ".repeat(40), "1985",
                "Fixture studio", emptyMap()),
            mapOf(com.goldenageretro.launcher.art.MediaKind.BOX to bytes))
        show(owned, includeChooser = true)
        ui.waitUntil(15_000) { ui.onAllNodes(hasText("Even buttons fixture")).fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle { assertEquals(setOf(other), dialogDisplays()) }
        val heading = ui.onNode(androidx.compose.ui.test.hasTestTag(GAME_HEADING) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .fetchSemanticsNode()
        assertTrue("the heading is drawn whole: ${heading.boundsInRoot} / ${heading.size}",
            heading.size.height > 0 && heading.boundsInRoot.height >= heading.size.height - 1f && heading.boundsInRoot.top >= 0f)
        val title = ui.onNode(hasText("Even buttons fixture") and hasAnyAncestor(isDialog()), useUnmergedTree = true).fetchSemanticsNode()
        assertTrue("the title is drawn whole: ${title.boundsInRoot} / ${title.size}",
            title.boundsInRoot.height >= title.size.height - 1f && title.boundsInRoot.top >= 0f)
        ui.onNode(androidx.compose.ui.test.hasTestTag(SOLID_CHIP_TAG) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .assertExists("Full screen is the solid chip over the picture")
        // The extra actions are no longer a wall of buttons: one Settings button opens them, all of them in view.
        for (resource in listOf(R.string.view_scrape, R.string.freeart_get, R.string.keyed1086_title, R.string.collections_title)) {
            assertTrue("${ui.activity.getString(resource)} is not a button on the view",
                ui.onAllNodes(hasText(ui.activity.getString(resource)) and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isEmpty())
        }
        ui.onNode(hasText(ui.activity.getString(R.string.view1133_more)) and hasAnyAncestor(isDialog())).performClick()
        // This fixture has no assigned system or signed-in artwork provider.
        val settings = listOf(R.string.collections_title, R.string.edit1073_open, R.string.ra_game_get, R.string.report1118_open)
        ui.waitUntil(5_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view1133_more_title, "Even buttons fixture")))
            .fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText(ui.activity.getString(R.string.view_scrape))).assertDoesNotExist()
        ui.onNode(hasText(ui.activity.getString(R.string.freeart_get))).assertDoesNotExist()
        for (source in com.goldenageretro.launcher.art.KeyedArt.ALL) {
            val action = ui.activity.getString(R.string.keyed1086_find, ui.activity.getString(source.name))
            ui.onNode(hasText(action)).assertDoesNotExist()
        }
        for (resource in settings) {
            val row = ui.onNode(hasText(ui.activity.getString(resource))).fetchSemanticsNode()
            assertTrue("${ui.activity.getString(resource)} is in view in the Settings window: ${row.boundsInRoot} / ${row.size}",
                row.boundsInRoot.height >= row.size.height - 1f && row.boundsInRoot.top >= 0f)
        }
        // A choice acts once the window has closed: Launch report opens its own dialog.
        ui.onNode(hasText(ui.activity.getString(R.string.report1118_open))).performClick()
        ui.waitUntil(5_000) { ui.onAllNodes(androidx.compose.ui.test.hasTestTag(GAME_SETTINGS)).fetchSemanticsNodes().isEmpty() }
        ui.waitUntil(5_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.report1118_open))).fetchSemanticsNodes().isNotEmpty() }
    }

    /**
     * INV-205, INV-816 (Mario Kart 8 Deluxe on the Thor, November 4, 2026): six kinds of media on the small companion
     * are one Pictures dropdown; its list opens under it, clear of the picture, and a choice is shown at once.
     */
    @Test fun sixKindsOfMediaAreOneDropdownBesideThePictureOnTheSmallCompanion1133() {
        val other = otherDisplay("1240x1080/369")
        val kinds = com.goldenageretro.launcher.art.MediaKind.entries.filter { it.name in setOf("BOX", "BOX3D", "PHYSICAL",
            "SCREENSHOT", "FANART", "LOGO") }
        val owned = mediaFixture(kinds)
        show(owned)
        ui.waitUntil(15_000) { ui.onAllNodes(hasText("Full screen fixture")).fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle { assertEquals(setOf(other), dialogDisplays()) }
        val labels = listOf(R.string.view_tab_box, R.string.view_tab_box3d_283, R.string.view_tab_cartridge,
            R.string.view_tab_screenshot, R.string.view_tab_fanart, R.string.view_tab_logo)
        val button = ui.onNode(androidx.compose.ui.test.hasTestTag(PICTURES_DROPDOWN) and hasAnyAncestor(isDialog()),
            useUnmergedTree = true).fetchSemanticsNode()
        val picture = ui.onNode(hasText(ui.activity.getString(R.string.view401_full_screen)) and hasAnyAncestor(isDialog()))
            .fetchSemanticsNode()
        ui.onNode(androidx.compose.ui.test.hasTestTag(PICTURES_DROPDOWN) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .performClick()
        val inList = androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag(PICTURES_LIST))
        ui.waitUntil(5_000) { ui.onAllNodes(androidx.compose.ui.test.hasTestTag(PICTURES_LIST)).fetchSemanticsNodes().isNotEmpty() }
        val list = ui.onNode(androidx.compose.ui.test.hasTestTag(PICTURES_LIST)).fetchSemanticsNode()
        // Dialog-window and popup-window coordinates differ only by the windows' own offsets: compare on the screen.
        val buttonOnScreen = button.positionOnScreen
        val listOnScreen = list.positionOnScreen
        val pictureRight = picture.positionOnScreen.x + picture.size.width
        assertTrue("the list opens under its button: button $buttonOnScreen, list $listOnScreen",
            listOnScreen.y >= buttonOnScreen.y + button.size.height - 2f && kotlin.math.abs(listOnScreen.x - buttonOnScreen.x) <= 2f)
        assertTrue("the list never covers the picture: list x ${listOnScreen.x}, picture right $pictureRight",
            listOnScreen.x >= pictureRight)
        // Every kind is in the list with its whole label (INV-205): never squeezed or cut at the side.
        val paint = android.graphics.Paint().apply { textSize = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, 12f, ui.activity.resources.displayMetrics) }
        for (resource in labels) {
            val label = ui.activity.getString(resource)
            val node = ui.onAllNodes(hasText(label) and inList, useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
            assertTrue("$label is in the list", node != null)
            assertTrue("$label keeps its whole width: ${node!!.size.width} < ${paint.measureText(label)}",
                node.size.width >= paint.measureText(label))
        }
        ui.onNode(hasText(ui.activity.getString(R.string.view_tab_logo)) and inList).performScrollTo().performClick()
        ui.waitUntil(5_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.look872_dropdown,
            ui.activity.getString(R.string.view_tab_logo))) and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty() }
    }

    /**
     * AV-02 for the game view's two new controls (baseline 1133): ten quick taps on Settings open one window, and ten on
     * the Pictures dropdown open one list; neither stacks a second over the first.
     */
    @Test fun av02_mashingSettingsOrPicturesOpensOneOfEach1133() {
        otherDisplay("1240x1080/369")
        val owned = mediaFixture(com.goldenageretro.launcher.art.MediaKind.entries.filter { it.name in setOf("BOX", "SCREENSHOT", "LOGO") })
        show(owned)
        ui.waitUntil(15_000) { ui.onAllNodes(hasText("Full screen fixture")).fetchSemanticsNodes().isNotEmpty() }
        val settings = ui.onNode(hasText(ui.activity.getString(R.string.view1133_more)) and hasAnyAncestor(isDialog()))
        repeat(10) { runCatching { settings.performTouchInput { click(center) } } }
        ui.waitUntil(5_000) { ui.onAllNodes(androidx.compose.ui.test.hasTestTag(GAME_SETTINGS)).fetchSemanticsNodes().isNotEmpty() }
        ui.waitForIdle()
        assertEquals("one settings window after ten taps", 1,
            ui.onAllNodes(androidx.compose.ui.test.hasTestTag(GAME_SETTINGS)).fetchSemanticsNodes().size)
        ui.onNode(hasText(ui.activity.getString(R.string.view_close)) and
            hasAnyAncestor(androidx.compose.ui.test.hasTestTag(GAME_SETTINGS))).performClick()
        ui.waitUntil(5_000) { ui.onAllNodes(androidx.compose.ui.test.hasTestTag(GAME_SETTINGS)).fetchSemanticsNodes().isEmpty() }
        val pictures = ui.onNode(androidx.compose.ui.test.hasTestTag(PICTURES_DROPDOWN) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
        ui.waitUntil(5_000) { runCatching { pictures.fetchSemanticsNode() }.isSuccess }
        repeat(10) { runCatching { pictures.performTouchInput { click(center) } } }
        ui.waitUntil(5_000) { ui.onAllNodes(androidx.compose.ui.test.hasTestTag(PICTURES_LIST)).fetchSemanticsNodes().isNotEmpty() }
        ui.waitForIdle()
        assertEquals("one Pictures list after ten taps", 1,
            ui.onAllNodes(androidx.compose.ui.test.hasTestTag(PICTURES_LIST)).fetchSemanticsNodes().size)
    }

    /** Opens the game view's Pictures dropdown and chooses [resource]'s kind (baseline 1133; it replaced the tabs). */
    private fun pickPicture(resource: Int) {
        ui.onNode(androidx.compose.ui.test.hasTestTag(PICTURES_DROPDOWN) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .performClick()
        val inList = androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag(PICTURES_LIST))
        ui.waitUntil(5_000) { ui.onAllNodes(hasText(ui.activity.getString(resource)) and inList).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText(ui.activity.getString(resource)) and inList).performScrollTo().performClick()
        ui.waitUntil(5_000) { ui.onAllNodes(androidx.compose.ui.test.hasTestTag(PICTURES_LIST)).fetchSemanticsNodes().isEmpty() }
    }

    private fun mediaFixture(kinds: Collection<com.goldenageretro.launcher.art.MediaKind>): GenreEditorFixture {
        val owned = GenreEditorFixture()
        fixture = owned
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        val bytes = java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        com.goldenageretro.launcher.scrape.ScrapedMedia(owned.context).save(owned.games[0].gameId.toString(),
            com.goldenageretro.launcher.scrape.ScrapedGame(null, "Full screen fixture", null, null, null, emptyMap()),
            kinds.associateWith { bytes })
        return owned
    }

    @Test fun everyPictureExpandsOnTheSameCompanionAndBackKeepsTheSameGame() {
        val other = otherDisplay("1240x1080/369")
        val owned = mediaFixture(com.goldenageretro.launcher.art.MediaKind.entries)
        var launches = 0
        show(owned) { launches++ }
        val labels = listOf(R.string.view_tab_picture, R.string.view_tab_box, R.string.view_tab_box3d_283,
            R.string.view_tab_cartridge, R.string.view_tab_screenshot, R.string.view_tab_fanart, R.string.view_tab_logo)
        ui.waitUntil(15_000) { ui.onAllNodes(hasText("Full screen fixture")).fetchSemanticsNodes().isNotEmpty() }
        for (resource in labels) {
            pickPicture(resource)
            ui.onNode(hasText(ui.activity.getString(R.string.view401_full_screen)) and hasAnyAncestor(isDialog())).performClick()
            ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view_back_to_game))).fetchSemanticsNodes().size == 1 }
            ui.runOnIdle { assertEquals(setOf(other), dialogDisplays()) }
            val reader = ui.onNodeWithTag("media401-fullscreen").fetchSemanticsNode().boundsInRoot
            assertTrue("expanded media uses the actual small-screen viewport: $reader", reader.width >= 1200f && reader.height >= 880f)
            // The covered game cannot dispatch through the reader.
            ui.onNode(hasText(ui.activity.getString(R.string.view_play)) and hasAnyAncestor(isDialog())).performClick()
            assertEquals(0, launches)
            ui.onNode(hasText(ui.activity.getString(R.string.view_back_to_game))).performClick()
            ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view_back_to_game))).fetchSemanticsNodes().isEmpty() }
            assertEquals(0, launches)
            assertEquals(1, ui.onAllNodes(hasText("Full screen fixture")).fetchSemanticsNodes().size)
        }
    }

    @Test fun unreadableVideoIsTruthfulAndExpansionKeepsOnlyOneTextureView() {
        val other = otherDisplay("1240x1080/369")
        // Deliberately invalid video bytes: this is decoder-refusal/window ownership proof, not successful playback.
        val owned = mediaFixture(listOf(com.goldenageretro.launcher.art.MediaKind.VIDEO))
        show(owned)
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view401_video_unreadable))).fetchSemanticsNodes().size == 1 }
        ui.onNode(hasText(ui.activity.getString(R.string.view401_full_screen))).performClick()
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view_back_to_game))).fetchSemanticsNodes().size == 1 }
        fun count(view: View, type: Class<*>): Int = (if (type.isInstance(view)) 1 else 0) +
            if (view is android.view.ViewGroup) (0 until view.childCount).sumOf { count(view.getChildAt(it), type) } else 0
        ui.waitUntil(15_000) { WindowInspector.getGlobalWindowViews().sumOf { count(it, android.view.TextureView::class.java) } == 1 }
        ui.runOnIdle {
            assertEquals(setOf(other), dialogDisplays())
            assertEquals(0, WindowInspector.getGlobalWindowViews().sumOf { count(it, android.view.SurfaceView::class.java) })
        }
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view401_video_unreadable))).fetchSemanticsNodes().size == 1 }
        observeMediaWindow("before invalid-video Back semantic click")
        ui.onNode(hasText(ui.activity.getString(R.string.view_back_to_game))).performClick()
        observeMediaWindow("after invalid-video Back semantic click")
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view_back_to_game))).fetchSemanticsNodes().isEmpty() }
        ui.waitUntil(15_000) { WindowInspector.getGlobalWindowViews().sumOf { count(it, android.view.TextureView::class.java) } == 1 }
    }

    /** A first-party changing-color clip; no ROM, network, vendor media or player mock. */
    private fun playableVideoFixture(): GenreEditorFixture {
        val owned = GenreEditorFixture()
        fixture = owned
        val file = java.io.File(owned.context.cacheDir, "companion401-valid.mp4")
        val encoder = android.media.MediaCodec.createEncoderByType("video/avc")
        val muxer = android.media.MediaMuxer(file.absolutePath, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxing = false
        try {
            val format = android.media.MediaFormat.createVideoFormat("video/avc", 160, 120).apply {
                setInteger(android.media.MediaFormat.KEY_COLOR_FORMAT, android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(android.media.MediaFormat.KEY_BIT_RATE, 100_000)
                setInteger(android.media.MediaFormat.KEY_FRAME_RATE, 10)
                setInteger(android.media.MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            encoder.configure(format, null, null, android.media.MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            val info = android.media.MediaCodec.BufferInfo()
            var track = -1
            var frame = 0
            var ended = false
            val deadline = android.os.SystemClock.elapsedRealtime() + 30_000
            while (!ended && android.os.SystemClock.elapsedRealtime() < deadline) {
                if (frame <= 30) {
                    val input = encoder.dequeueInputBuffer(10_000)
                    if (input >= 0) {
                        if (frame == 30) encoder.queueInputBuffer(input, 0, 0, frame * 100_000L, android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        else {
                            val bytes = ByteArray(160 * 120 * 3 / 2) { index ->
                                if (index < 160 * 120) (if ((frame / 5) % 2 == 0) 70 else 190).toByte() else 128.toByte()
                            }
                            encoder.getInputBuffer(input)!!.apply { clear(); put(bytes) }
                            encoder.queueInputBuffer(input, 0, bytes.size, frame * 100_000L, 0)
                        }
                        frame++
                    }
                }
                val output = encoder.dequeueOutputBuffer(info, 10_000)
                if (output == android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(encoder.outputFormat); muxer.start(); muxing = true
                } else if (output >= 0) {
                    if (info.size > 0 && info.flags and android.media.MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        check(muxing)
                        muxer.writeSampleData(track, encoder.getOutputBuffer(output)!!, info)
                    }
                    ended = info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    encoder.releaseOutputBuffer(output, false)
                }
            }
            check(ended) { "Owned video fixture encoder did not complete" }
        } finally {
            encoder.release()
            if (muxing) muxer.stop()
            muxer.release()
        }
        try {
            com.goldenageretro.launcher.scrape.ScrapedMedia(owned.context).save(owned.games[0].gameId.toString(),
                com.goldenageretro.launcher.scrape.ScrapedGame(null, "Playable companion fixture", null, null, null, emptyMap()),
                mapOf(com.goldenageretro.launcher.art.MediaKind.VIDEO to file.readBytes()))
        } finally { check(file.delete()) }
        return owned
    }

    @Test fun validVideoPlaysAfterDelayedReaderFocusAndBackRestartsInlinePlayback() {
        val other = otherDisplay("1240x1080/369")
        show(playableVideoFixture())
        fun textures(view: View): List<android.view.TextureView> = (if (view is android.view.TextureView) listOf(view) else emptyList()) +
            if (view is android.view.ViewGroup) (0 until view.childCount).flatMap { textures(view.getChildAt(it)) } else emptyList()
        fun picture(): Int? = ui.runOnUiThread {
            WindowInspector.getGlobalWindowViews().flatMap(::textures).singleOrNull()?.getBitmap(8, 8)?.let {
                val color = it.getPixel(4, 4); it.recycle(); color
            }
        }
        fun changingFrames() {
            var first: Int? = null
            ui.waitUntil(20_000) {
                val color = picture()
                if (first == null && color != null && android.graphics.Color.red(color) > 20) first = color
                color != null && first != null && kotlin.math.abs(android.graphics.Color.red(color) - android.graphics.Color.red(first)) > 40
            }
            assertTrue(ui.onAllNodes(hasText(ui.activity.getString(R.string.view401_video_unreadable))).fetchSemanticsNodes().isEmpty())
        }
        changingFrames()
        ui.onNode(hasText(ui.activity.getString(R.string.view401_full_screen))).performClick()
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view_back_to_game))).fetchSemanticsNodes().size == 1 }
        val reader = WindowInspector.getGlobalWindowViews().last { it.visibility == View.VISIBLE && containsDialog(it) }
        fun provider(view: View): androidx.compose.ui.window.DialogWindowProvider? =
            view as? androidx.compose.ui.window.DialogWindowProvider ?: if (view is android.view.ViewGroup)
                (0 until view.childCount).firstNotNullOfOrNull { provider(view.getChildAt(it)) } else null
        val provider = checkNotNull(provider(reader))
        ui.runOnUiThread { provider.window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) }
        ui.waitUntil(15_000) { !reader.hasWindowFocus() }
        // Hold genuine native focus loss across asynchronous prepare; it may not pause a never-started player.
        val heldUntil = android.os.SystemClock.elapsedRealtime() + 1_500
        ui.waitUntil(5_000) { android.os.SystemClock.elapsedRealtime() >= heldUntil }
        ui.runOnUiThread { provider.window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) }
        ui.waitUntil(15_000) { reader.hasWindowFocus() }
        assertEquals(setOf(other), dialogDisplays())
        changingFrames()
        // Android 11 (API 30): after this test's own focusable toggle the reader has window focus on [other] while the
        // input dispatcher keeps display 0 as its focused display, where Main has none, so an unaddressed Back waited 5 s
        // and ended the run (Oct 25: "MainActivity does not have a focused window", identical before and after 1045).
        // Back is addressed to the reader's own screen, as a press there would be.
        instrumentation.uiAutomation.executeShellCommand("input -d $other keyevent KEYCODE_BACK").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
        }
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view_back_to_game))).fetchSemanticsNodes().isEmpty() }
        changingFrames()
        assertEquals(1, ui.onAllNodes(hasText("Playable companion fixture")).fetchSemanticsNodes().size)
    }

    @Test fun singleScreenPictureExpansionAndBackKeepTheLocalGame() {
        OverlayScreens.remove()
        val owned = mediaFixture(listOf(com.goldenageretro.launcher.art.MediaKind.BOX))
        show(owned)
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view401_full_screen))).fetchSemanticsNodes().size == 1 }
        ui.onNode(hasText(ui.activity.getString(R.string.view401_full_screen))).performClick()
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view_back_to_game))).fetchSemanticsNodes().size == 1 }
        ui.runOnIdle { assertEquals(setOf(ui.activity.display!!.displayId), dialogDisplays()) }
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view_back_to_game))).fetchSemanticsNodes().isEmpty() }
        assertEquals(1, ui.onAllNodes(hasText("Full screen fixture")).fetchSemanticsNodes().size)
    }

    /**406: Android's default display may be the smaller companion, not the Library's current surface. */
    @Test fun largerLibraryUsesDefaultScreenDetailsAndKeepsExternalLaunchOnMain() {
        fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
        }
        ui.waitUntil(20_000) {
            ui.onAllNodes(hasText(ui.activity.getString(R.string.library))).fetchSemanticsNodes().isNotEmpty()
        }
        shell("settings put global overlay_display_devices 2400x1800/369")
        val manager = ui.activity.getSystemService(DisplayManager::class.java)
        ui.waitUntil(15_000) { manager.displays.size == 2 }
        val primary = manager.displays.single { it.displayId != android.view.Display.DEFAULT_DISPLAY }.displayId
        // The DisplayManager entry precedes Android's asynchronous secondary Home startup. Complete that
        // owned-fixture transition before explicitly moving Main, so a late Home cannot cover the test; a screen
        // that gets no Home within the wait (the API 30 image) has none to wait for (INV-510).
        var homeStarted = false
        val homeResumed = try {
            ui.waitUntil(15_000) {
                val section = ActivityDump.section(shell("dumpsys activity activities"), primary)
                homeStarted = homeStarted || section.contains("type=home")
                homeStarted && section.contains("state=RESUMED")
            }
            true
        } catch (_: androidx.compose.ui.test.ComposeTimeoutException) { false }
        assertTrue("the secondary Home started on screen $primary but never resumed", homeResumed || !homeStarted)
        shell("am start --display $primary -n ${ui.activity.packageName}/${MainActivity::class.java.name}")
        ui.waitUntil(15_000) { ui.activity.display?.displayId == primary && ui.activity.window.decorView.hasWindowFocus() }
        var activated: Int? = null
        var launches = 0
        show { window ->
            activated = window.display?.displayId
            launches++
            startWithPath(ui.activity, Intent(Settings.ACTION_SETTINGS))
        }
        assertEquals(setOf(android.view.Display.DEFAULT_DISPLAY), dialogDisplays())
        ui.onNode(hasText(ui.activity.getString(R.string.view_play)) and hasAnyAncestor(isDialog())).performClick()
        assertEquals(android.view.Display.DEFAULT_DISPLAY, activated)
        ui.waitUntil(15_000) {
            val section = ActivityDump.section(shell("dumpsys activity activities"), primary)
            settingsResumed(section) &&
                instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == "com.android.settings"
        }
        shell("am start --display $primary -n ${ui.activity.packageName}/${MainActivity::class.java.name}")
        ui.waitUntil(15_000) {
            dialogDisplays() == setOf(android.view.Display.DEFAULT_DISPLAY) &&
                ui.onAllNodes(hasText(ui.activity.getString(R.string.view_close)) and
                    hasAnyAncestor(isDialog())).fetchSemanticsNodes().size == 1 &&
                WindowInspector.getGlobalWindowViews().any {
                    it.visibility == View.VISIBLE && containsDialog(it) && it.hasWindowFocus()
                }
        }
        ui.onNode(hasText(ui.activity.getString(R.string.view_close)) and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(15_000) { dialogDisplays().isEmpty() && ui.activity.window.decorView.hasWindowFocus() }
        assertEquals(primary, ui.activity.display!!.displayId)
        assertEquals(1, launches)
    }

    /**403: a real surface tap, not the separate Full screen button, must work on every reopening. */
    @Test fun videoSurfaceTapExpandsTwiceWithoutLaunchingOrLosingTheGame() {
        val other = otherDisplay("1240x1080/369")
        var launches = 0
        show(playableVideoFixture()) { launches++ }
        fun textures(view: View): List<android.view.TextureView> = (if (view is android.view.TextureView) listOf(view) else emptyList()) +
            if (view is android.view.ViewGroup) (0 until view.childCount).flatMap { textures(view.getChildAt(it)) } else emptyList()
        fun moving() {
            var first: Int? = null
            ui.waitUntil(20_000) {
                val color = ui.runOnUiThread {
                    WindowInspector.getGlobalWindowViews().flatMap(::textures).singleOrNull()?.getBitmap(8, 8)?.let {
                        val value = it.getPixel(4, 4); it.recycle(); value
                    }
                }
                if (first == null && color != null && android.graphics.Color.red(color) > 20) first = color
                color != null && first != null && kotlin.math.abs(android.graphics.Color.red(color) - android.graphics.Color.red(first)) > 40
            }
        }
        repeat(2) {
            moving()
            ui.onNodeWithTag("media403-video-surface").performTouchInput { click(center) }
            ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view_back_to_game))).fetchSemanticsNodes().size == 1 }
            assertEquals(setOf(other), dialogDisplays())
            moving()
            // A Compose touch never moves Android's focused display; Back is addressed to the reader's screen (see the
            // delayed-focus test above for the API 30 timeout an unaddressed Back caused).
            instrumentation.uiAutomation.executeShellCommand("input -d $other keyevent KEYCODE_BACK").use {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
            }
            ui.waitUntil(15_000) { ui.onAllNodes(hasText(ui.activity.getString(R.string.view_back_to_game))).fetchSemanticsNodes().isEmpty() }
            assertEquals(1, ui.onAllNodes(hasText("Playable companion fixture")).fetchSemanticsNodes().size)
            assertEquals(0, launches)
        }
        moving()
    }
}
