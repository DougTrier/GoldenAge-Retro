/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import com.goldenageretro.launcher.keys.AccountEntryDraft

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.InsetRow
import com.goldenageretro.launcher.LocalBoundedActionFocus
import com.goldenageretro.launcher.LocalPageFloor
import com.goldenageretro.launcher.LocalPrimary
import com.goldenageretro.launcher.primaryFocus
import com.goldenageretro.launcher.NARROW
import com.goldenageretro.launcher.Pane
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.secretWindowWhileShown
import com.goldenageretro.launcher.SourceGenreControls
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.glass
import com.goldenageretro.launcher.fadeWhenMoreBelow
import com.goldenageretro.launcher.tight
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.security.CredentialResult
import java.text.NumberFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.goldenageretro.launcher.keyboardField
import com.goldenageretro.launcher.keyboardHost
import com.goldenageretro.launcher.rememberKeyboardOnRequest
import com.goldenageretro.launcher.rememberKeyboardShown
import com.goldenageretro.persistence.LibraryBackgroundBusyException
import com.goldenageretro.persistence.LibraryBackgroundWork

/** Where the ScreenScraper page is: signed out, checking, or what the last check said. */
private sealed interface Status {
    data object Idle : Status
    data object Checking : Status
    data object BackgroundBusy : Status
    data class Answer(val result: ScraperResult<ScraperAccount>) : Status
}

/**
 * ScreenScraper in Settings (IMP-09.06): the user's own account on the left, what ScreenScraper says about it on the right
 * (Doug 2026-09-28: "There is room there to the right to have the meta data"). Opening the page with a kept login checks it
 * once, so the details are there without a press. The ordinary two-panel presentation scrolls within each pane;
 * standalone short narrow windows stack bounded panels and can reveal reading text with D-pad focus (baseline738).
 * Optional: nothing else in Goldenage needs it (INV-47). The password is typed into
 * a hidden field and kept only encrypted on this device (INV-199).
 */
@Composable
internal fun ScraperPage(theme: Theme, standalone: Boolean = false) {
    val context = LocalContext.current
    val login = remember { ScraperLogin(context.applicationContext) }
    ScraperPage(theme, login, standalone)
}

/** Page-owned nonsecret state; only the entered password is retained until the checked write. */
private class ScraperPageState(private val login: ScraperLogin, private val scope: CoroutineScope) {
    var observed by mutableStateOf<ScraperLogin.Observed?>(null)
        private set
    private val entryDraft = AccountEntryDraft()
    val storedUser: String get() = entryDraft.storedName(observed?.user)
    var user: String
        get() = entryDraft.user
        set(value) { entryDraft.user = value }
    var password: String
        get() = entryDraft.secret
        set(value) { entryDraft.secret = value }
    var signedIn by mutableStateOf(false)
        private set
    private var revision = 0L
    var status by mutableStateOf<Status>(Status.Idle)
        private set
    val unavailable: Boolean get() = observed == null || (status as? Status.Answer)?.result == ScraperResult.CredentialsUnavailable

    fun check() {
        if (status == Status.Checking) return
        // An unavailable protected store cannot authorize an account request or credential write.
        // Treat an explicit Sign in/Check press as the same read-only Retry, never a silent no-op.
        if (unavailable) { retry(); return }
        val expected = observed ?: return
        if (user.isBlank() || (password.isEmpty() && !signedIn)) return
        status = Status.Checking
        val name = user.trim(); val secret = password
        val request = ++revision
        val entryTicket = entryDraft.captureEntry()
        scope.launch { checked(expected, name, secret, request, entryTicket) }
    }

    private suspend fun checked(expected: ScraperLogin.Observed, name: String, secret: String,
        request: Long, entryTicket: Any) {
        val stored = secret.isEmpty()
        val result = try {
            if (stored) when (val used = login.use(expected) {
                LibraryBackgroundWork.run { ScreenScraperClient.account(it.user, it.password) }
            }) {
                is CredentialResult.Success -> used.value
                else -> ScraperResult.CredentialsUnavailable
            } else LibraryBackgroundWork.run {
                withContext(Dispatchers.IO) { ScreenScraperClient.account(name, secret) }
            }
        } catch (_: LibraryBackgroundBusyException) {
            if (request == revision) status = Status.BackgroundBusy
            return
        }
        if (request != revision) return
        if (!stored && result is ScraperResult.Ok && !keepAccepted(expected, name, secret, request, entryTicket)) return
        status = Status.Answer(result)
    }

    private suspend fun keepAccepted(expected: ScraperLogin.Observed, name: String, secret: String,
        request: Long, entryTicket: Any): Boolean {
        val saved = login.save(expected, name, secret)
        if (request != revision) return false
        if (saved !is CredentialResult.Success) {
            refresh(request)
            if (request == revision) status = Status.Answer(ScraperResult.CredentialsUnavailable)
            return false
        }
        entryDraft.acceptedEntry(entryTicket)
        return refresh(request)
    }

    /** A failed post-write read stays visibly unavailable; remote success cannot conceal it. */
    private suspend fun refresh(request: Long): Boolean {
        val state = login.observe()
        if (request != revision) return false
        if (state !is CredentialResult.Success) {
            status = Status.Answer(ScraperResult.CredentialsUnavailable)
            return false
        }
        observed = state.value; signedIn = state.value.signedIn
        if (state.value.problem != null) {
            status = Status.Answer(ScraperResult.CredentialsUnavailable)
            return false
        }
        return true
    }
    suspend fun load() {
        val request = ++revision
        status = Status.Checking
        val state = login.observe()
        if (request != revision) return
        when (state) {
            is CredentialResult.Success -> {
                observed = state.value
                entryDraft.restoreName(state.value.user.orEmpty())
                signedIn = state.value.signedIn
                status = if (state.value.problem != null) Status.Answer(ScraperResult.CredentialsUnavailable) else Status.Idle
                if (ScreenScraperCredentials.available &&
                    entryDraft.canCheckStored(signedIn)) check()
            }
            else -> status = Status.Answer(ScraperResult.CredentialsUnavailable)
        }
    }

    fun retry() {
        val request = ++revision
        status = Status.Checking
        scope.launch {
            val state = login.observe()
            if (request != revision) return@launch
            if (state is CredentialResult.Success) {
                observed = state.value; signedIn = state.value.signedIn
                if (user.isBlank()) entryDraft.restoreName(state.value.user.orEmpty())
                status = if (state.value.problem == null) Status.Idle else Status.Answer(ScraperResult.CredentialsUnavailable)
            } else status = Status.Answer(ScraperResult.CredentialsUnavailable)
        }
    }

    /** Explicit Reset sign-in: the one way out when the protected store itself cannot be used. */
    fun reset() {
        if (status == Status.Checking) return
        val request = ++revision
        status = Status.Checking
        scope.launch {
            val state = login.reset()
            if (request != revision) return@launch
            // What the person has typed is kept, so Sign in can follow straight away.
            if (state is CredentialResult.Success) {
                observed = state.value; signedIn = state.value.signedIn
                if (user.isBlank()) user = state.value.user.orEmpty()
                status = if (state.value.problem == null) Status.Idle else Status.Answer(ScraperResult.CredentialsUnavailable)
            } else status = Status.Answer(ScraperResult.CredentialsUnavailable)
        }
    }

    fun signOut() {
        val expected = observed ?: return
        val request = ++revision
        status = Status.Checking
        val entryTicket = entryDraft.captureEntry()
        scope.launch {
            val result = login.forget(expected)
            if (request != revision) return@launch
            val refreshed = login.observe()
            if (request != revision) return@launch
            if (refreshed is CredentialResult.Success) {
                observed = refreshed.value; signedIn = refreshed.value.signedIn
            }
            if (result is CredentialResult.Success) {
                entryDraft.forgottenEntry(entryTicket); status = Status.Idle
            } else status = Status.Answer(ScraperResult.CredentialsUnavailable)
        }
    }
}

@Composable
internal fun ScraperPage(theme: Theme, login: ScraperLogin, standalone: Boolean = false) {
    CompositionLocalProvider(LocalBoundedActionFocus provides true) {
        ScraperPageContent(theme, login, standalone)
    }
}

@Composable
private fun ScraperPageContent(theme: Theme, login: ScraperLogin, standalone: Boolean) {
    val scope = rememberCoroutineScope()
    var artworkKeysOpen by remember { mutableStateOf(false) }
    val state = remember(login, scope) { ScraperPageState(login, scope) }
    val keyboardOpen = rememberKeyboardShown()
    val keyboardViewport = standalone && keyboardOpen
    // Read again when an account arrives from the computer's page (INV-799).
    val arrived by com.goldenageretro.launcher.transfer.AccountArrivals.revision.collectAsState()
    LaunchedEffect(state, arrived) { state.load() }
    val account: @Composable ColumnScope.(Boolean) -> Unit = { whole ->
        // Keep account recovery actions visible while longer optional source controls scroll.
        val scroll = rememberScrollState()
        Column(if (whole) Modifier.fillMaxWidth() else Modifier.weight(1f)
            .fillMaxWidth().focusGroup().verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            ScraperAccountForm(theme, state)
            SourceGenreControls(theme, refreshKey = state.observed, scope = scope)
        }
        // Each action keeps its natural one-line width; when large text makes them wider than the pane, the fixed
        // footer
        // scrolls sideways (and follows focus) instead of wrapping an action into a tall sliver that starves the
        // scrolling account content above it (baseline464; INV-44/51).
        if (ScreenScraperCredentials.available) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
            ScraperActions(theme, state)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val gap = theme.metric(MetricRole.GAP).dp
        // Only the standalone root page owns the shell's reserve. Embedded Manual/settings consumers keep their
        // existing layout and floor authority (baseline738). The compact panes can scroll their headings as well.
        val compact = standalone && maxHeight < 480.dp
        val ordinaryFloor = theme.metric(MetricRole.ACTION).dp
        val needed = ordinaryFloor * 4 +
            (maxOf(theme.metric(MetricRole.BODY), theme.metric(MetricRole.HEAD)) * LocalDensity.current.fontScale * 3).dp + gap * 4
        val report = LocalPageFloor.current
        if (standalone) {
            DisposableEffect(report, ordinaryFloor) { onDispose { report(ordinaryFloor) } }
            SideEffect { report(if (compact || keyboardViewport) needed else ordinaryFloor) }
        }
        val heading = if (compact) MetricRole.CAPTION else MetricRole.BODY
        var headingFocused by remember { mutableStateOf(false) }
        val headingEntry = if (compact) Modifier.primaryFocus(LocalPrimary.current)
            .onFocusChanged { headingFocused = it.isFocused }.focusable().semantics(mergeDescendants = true) { }
            .then(if (headingFocused) Modifier.border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.FOCUS),
                RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)) else Modifier)
            .padding(theme.metric(MetricRole.OUTLINE).dp) else Modifier
        val left = @Composable { slot: Modifier ->
            val modifier = slot.testTag("scraper-account-pane")
            if (standalone) {
                val primary = LocalPrimary.current
                ScraperEntryPane(theme, modifier, compact, keyboardViewport, heading, headingEntry) {
                    CompositionLocalProvider(LocalPrimary provides primary.takeUnless { compact }) {
                        account(compact || keyboardViewport)
                    }
                }
            } else Pane(theme, stringResource(R.string.scraper_title), modifier, scroll = false) {
                account(false)
            }
        }
        val right = @Composable { modifier: Modifier ->
            Pane(theme, stringResource(R.string.scraper_details), modifier,
                fill = !compact, scrollTitle = compact, titleRole = heading) {
                Details(theme, state.status, state.signedIn, state.storedUser, readable = compact)
                Action(stringResource(R.string.keyed1086_title), theme, compact = true) { artworkKeysOpen = true }
                // Artwork for many games at once (baseline 611), beside the account it uses.
                BulkScrapeSection(theme, ScreenScraperCredentials.available && state.signedIn && !state.unavailable)
            }
        }
        // Side by side on a wide pane, and also on any actual finite pane wider than it is tall (a short landscape
        // window): stacking there halves an already short height and can leave the account scroller with no room at
        // all (baseline466; INV-44/51). Tall narrow portrait keeps the stacked equal panes.
        val sideBySide = maxWidth >= NARROW || (constraints.hasBoundedHeight && maxWidth > maxHeight)
        if (standalone && constraints.hasBoundedWidth && constraints.hasBoundedHeight) {
            ScraperPanePair(maxHeight, maxOf(maxHeight, needed), gap, maxWidth < NARROW, compact, sideBySide, left, right)
        } else if (sideBySide) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            left(Modifier.weight(1f).fillMaxSize()); right(Modifier.weight(1f).fillMaxSize())
        } else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
            left(Modifier.weight(1f).fillMaxWidth()); right(Modifier.weight(1f).fillMaxWidth())
        }
    }
    if (artworkKeysOpen) com.goldenageretro.launcher.art.ArtworkKeySettings(theme) { artworkKeysOpen = false }
}

/** Adapt placement without moving the focused field between layout parents when the IME resizes the page. */
@Composable
private fun ScraperPanePair(viewport: Dp, compactHeight: Dp, gap: Dp, narrow: Boolean,
    compact: Boolean, sideBySide: Boolean, left: @Composable (Modifier) -> Unit, right: @Composable (Modifier) -> Unit) {
    val scroll = rememberScrollState()
    // Keep the focus groups attached through resize. Only the compact layout scrolls the two panes as a stack.
    val group = if (narrow) Modifier.focusGroup() else Modifier
    val stack = Modifier.fillMaxSize().then(group).then(if (compact) Modifier.verticalScroll(scroll) else Modifier)
    Layout(content = {
        Box(group) { left(Modifier.fillMaxSize()) }
        Box(group) { right(Modifier.fillMaxSize()) }
    }, modifier = stack) { children, bounds ->
        val width = bounds.maxWidth
        val height = viewport.roundToPx()
        val row = sideBySide && !compact
        val spacing = gap.roundToPx().coerceAtMost(if (row) width else height)
        val available = if (row) width - spacing else height - spacing
        val first = (available + 1) / 2
        val second = available - first
        val paneHeight = compactHeight.roundToPx()
        val accountSize = if (row) Constraints.fixed(first, height)
            else Constraints.fixed(width, if (compact) paneHeight else first)
        val detailsSize = if (row) Constraints.fixed(second, height)
            else Constraints.fixed(width, if (compact) paneHeight else second)
        val account = children[0].measure(accountSize)
        val details = children[1].measure(detailsSize)
        val contentHeight = if (compact) account.height + spacing + details.height else height
        layout(width, contentHeight) {
            account.placeRelative(0, 0)
            if (row) details.placeRelative(account.width + spacing, 0)
            else details.placeRelative(0, account.height + spacing)
        }
    }
}

/** Keep the account content at the same site as its viewport changes. */
@Composable
private fun ScraperEntryPane(theme: Theme, modifier: Modifier, compact: Boolean, keyboardOpen: Boolean,
    titleRole: MetricRole, titleModifier: Modifier,
    content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    val padding = Modifier.padding(theme.metric(MetricRole.GAP).dp)
    val scrollViewport = when {
        compact && keyboardOpen -> Modifier.fadeWhenMoreBelow(scroll).verticalScroll(scroll).then(padding)
        compact -> padding.fadeWhenMoreBelow(scroll).verticalScroll(scroll)
        keyboardOpen -> Modifier.verticalScroll(scroll).then(padding)
        else -> padding
    }
    Column(modifier.background(theme.glass(), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
        .then(scrollViewport),
        verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = theme.metric(MetricRole.COMPACT).dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(titleModifier) { Copy(stringResource(R.string.scraper_title), theme, titleRole, ColorRole.ACCENT, weight = 600) }
        }
        Column((if (compact || keyboardOpen) Modifier else Modifier.weight(1f)).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(theme.tight()), content = content)
    }
}

@Composable
private fun ColumnScope.ScraperAccountForm(theme: Theme, state: ScraperPageState) {
        // INV-ONB-05: Always surface zero-account Free Box Art (Libretro) so users never think art is disabled.
        ScraperReading(theme, stringResource(R.string.scraper_free_art_ready), ColorRole.FOCUS)
        Copy(stringResource(R.string.scraper_message), theme, MetricRole.CAPTION, ColorRole.MUTED)
        if (!ScreenScraperCredentials.available) ScraperReading(theme,
            stringResource(R.string.scraper_not_in_build), ColorRole.ACCENT)
        else {
            SignInField(theme, stringResource(R.string.scraper_user), state.user, secret = false) { state.user = it }
            SignInField(theme, stringResource(R.string.scraper_password), state.password, secret = true) { state.password = it }
            // Video previews and manuals (IMP-26.02): off until turned on here.
            MediaExtrasSwitch(theme)
        }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.ScraperActions(theme: Theme, state: ScraperPageState) {
        if (state.unavailable) {
            Action(stringResource(R.string.try_again), theme) { state.retry() }
            Action(stringResource(R.string.scraper_reset), theme) { state.reset() }
        }
        Action(stringResource(if (state.signedIn) R.string.scraper_check else R.string.scraper_sign_in), theme, primary = true) { state.check() }
        if (state.observed != null) Action(stringResource(R.string.scraper_sign_out), theme) {
            state.signOut()
        }
}

/** The account's details as label and value rows, or what stands in their place. */
@Composable
private fun ColumnScope.Details(theme: Theme, status: Status, signedIn: Boolean, user: String, readable: Boolean = false) {
    val numbers = remember { NumberFormat.getIntegerInstance() }
    fun count(value: Int?) = value?.let { numbers.format(it) }
    when (status) {
        Status.Idle -> {
            val text = stringResource(if (signedIn) R.string.scraper_signed_in else R.string.scraper_details_empty, user)
            val color = if (signedIn) ColorRole.ACCENT else ColorRole.MUTED
            if (readable) ScraperReading(theme, text, color) else Copy(text, theme, color = color)
        }
        Status.Checking -> Copy(stringResource(R.string.scraper_checking), theme, color = ColorRole.MUTED)
        Status.BackgroundBusy -> Copy(stringResource(R.string.background277_busy), theme, color = ColorRole.ACCENT)
        is Status.Answer -> when (val result = status.result) {
            is ScraperResult.Ok -> {
                val account = result.value
                Copy(stringResource(R.string.scraper_connected, account.name), theme, color = ColorRole.ACCENT, weight = 600)
                Detail(theme, R.string.scraper_detail_requests, pair(count(account.requestsToday), count(account.maxRequestsPerDay)))
                Detail(theme, R.string.scraper_detail_failed, pair(count(account.failedToday), count(account.maxFailedPerDay)))
                Detail(theme, R.string.scraper_detail_minute, count(account.maxPerMinute))
                Detail(theme, R.string.scraper_detail_threads, count(account.maxThreads))
                Detail(theme, R.string.scraper_detail_speed, account.maxDownloadKbps?.let { stringResource(R.string.scraper_kbps, numbers.format(it)) })
                Detail(theme, R.string.scraper_detail_level, count(account.level))
                Detail(theme, R.string.scraper_detail_contributions, count(account.contributions))
                Detail(theme, R.string.scraper_detail_region, account.region?.uppercase())
                Detail(theme, R.string.scraper_detail_last_visit, account.lastVisit)
            }
            ScraperResult.WrongLogin -> Copy(stringResource(R.string.scraper_wrong_login), theme, color = ColorRole.ACCENT)
            ScraperResult.NotFound -> Copy(stringResource(R.string.scraper_wrong_login), theme, color = ColorRole.ACCENT)
            is ScraperResult.Refused -> Copy(stringResource(R.string.scraper_refused, result.message.ifBlank { result.code.toString() }),
                theme, color = ColorRole.ACCENT)
            is ScraperResult.Unreachable -> Copy(stringResource(R.string.scraper_unreachable), theme, color = ColorRole.ACCENT)
            is ScraperResult.Paused -> Copy(pausedLine(result), theme, color = ColorRole.ACCENT)
            ScraperResult.NotInThisBuild -> Copy(stringResource(R.string.scraper_not_in_build), theme, color = ColorRole.ACCENT)
            ScraperResult.CredentialsUnavailable -> Copy(stringResource(R.string.scraper_credentials_unavailable), theme,
                color = ColorRole.ACCENT)
        }
    }
}

/** A controller can reveal this information without a click action, sign-in or source change (INV-19/44). */
@Composable
private fun ScraperReading(theme: Theme, text: String, color: ColorRole) {
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.focusable()
        .semantics(mergeDescendants = true) { }
        .then(if (focused) Modifier.border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.FOCUS),
            RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)) else Modifier)
        .padding(theme.tight())) {
        Copy(text, theme, color = color)
    }
}

@Composable
private fun pair(used: String?, most: String?): String? = when {
    used != null && most != null -> stringResource(R.string.scraper_of, used, most)
    else -> used ?: most
}

/** One detail row; a value ScreenScraper left out says so rather than showing a made-up zero. */
@Composable
private fun Detail(theme: Theme, label: Int, value: String?) = InsetRow(theme) {
    Box(Modifier.weight(1f)) { Copy(stringResource(label), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 1) }
    Copy(value ?: stringResource(R.string.scraper_not_given), theme, MetricRole.CAPTION,
        if (value != null) ColorRole.TEXT else ColorRole.MUTED, weight = 600, maxLines = 1)
}

/** One sign-in field, its label inside while empty; shared by the ScreenScraper, RetroAchievements and Steam pages. */
@Composable
internal fun SignInField(theme: Theme, label: String, value: String, secret: Boolean, onValue: (String) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(theme.tight())
    // The label sits inside the empty field, as in the search box, so the sign-in fits its panel (Doug 2026-09-28: "the log in
    // side needs tightning"); screen readers still hear it.
    // The keyboard opens only when asked: A or a touch on the field, never focus alone (INV-307).
    val entry = rememberKeyboardOnRequest()
    // The password field keeps its window out of screenshots, recordings and recents while it is shown (IMP-17.03);
    // where the system refuses that, the field says so plainly (INV-570).
    val secured = if (secret) secretWindowWhileShown() else true
    // A hidden entry can be shown on request, so the person can check what they typed; it is hidden again each time the
    // field is shown (Doug, 2026-11-03, typing a stream key on the Thor: "how can I tell what I typed"; INV-760).
    var revealed by remember { mutableStateOf(false) }
    // Show or Hide sits beside the field where both fit, and under it where the pane is narrow, so the field itself never
    // drops below readable width (INV-810; AccountViewport802's short Manual slot: the key field was squeezed under 300 dp).
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
    val besideField = !secret || maxWidth >= SIGN_IN_FIELD_MIN + SECRET_TOGGLE_ROOM
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(theme.tight()),
            verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).heightIn(min = theme.metric(MetricRole.ACTION).dp).background(theme.ink(ColorRole.INSET), shape)
            .onFocusChanged { if (it.isFocused) focused = true else if (!entry.typing) focused = false }.keyboardHost(entry)
            .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(if (focused) ColorRole.FOCUS else ColorRole.INSET), shape)
            .padding(horizontal = 14.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Copy(label, theme, color = ColorRole.MUTED, maxLines = 1)
                BasicTextField(value, onValue, Modifier.fillMaxWidth().keyboardField(entry).onFocusChanged { focused = it.isFocused }
                    .semantics { contentDescription = label }, singleLine = true,
                    textStyle = TextStyle(color = theme.ink(ColorRole.TEXT), fontSize = theme.metric(MetricRole.BODY).sp),
                    cursorBrush = SolidColor(theme.ink(ColorRole.FOCUS)),
                    visualTransformation = if (secret && !revealed) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text,
                        autoCorrectEnabled = false))
        }
        if (secret && besideField) Action(stringResource(if (revealed) R.string.secret_hide else R.string.secret_show), theme, compact = true) {
            revealed = !revealed
        }
        }
        if (secret && !besideField) Action(stringResource(if (revealed) R.string.secret_hide else R.string.secret_show), theme, compact = true) {
            revealed = !revealed
        }
        if (!secured) Copy(stringResource(R.string.secret_window_refused), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    }
    }
}

/** The narrowest a sign-in field is drawn, the readable width AccountViewport802 holds it to (INV-810). */
internal val SIGN_IN_FIELD_MIN = 300.dp
/** Room the compact Show or Hide button takes beside a field, with its gap. */
private val SECRET_TOGGLE_ROOM = 120.dp
