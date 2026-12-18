/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement

/**
 * The About card's addresses (baseline 1235). Constants compiled into the app: nothing read from the network, a theme or
 * a peer can change where a press goes (INV-388). Support routes are the same as Doug's Trier OS FUNDING.yml.
 */
internal object AboutLinks1235 {
    enum class Glyph { HEART, PEOPLE, CUP, GLOBE, CODE, DISC, MAIL }

    data class Link(@param:StringRes val label: Int, val url: String, val glyph: Glyph) {
        /** The address as people type it: without the scheme or a trailing slash. */
        val shown: String get() = url.removePrefix("https://").removePrefix(MAILTO).removeSuffix("/")
    }

    private const val MAILTO = "mailto:"

    val support = listOf(
        Link(R.string.about1235_sponsors, "https://github.com/sponsors/dougtrier", Glyph.HEART),
        Link(R.string.about1235_open_collective, "https://opencollective.com/trier-os", Glyph.PEOPLE),
        Link(R.string.about1235_coffee, "https://www.buymeacoffee.com/dougtrier", Glyph.CUP),
    )
    val project = listOf(
        Link(R.string.about1235_website, "https://dougtrier.github.io/GoldenAge-Retro-Website/", Glyph.GLOBE),
        Link(R.string.about1235_repository, "https://github.com/DougTrier/GoldenAge-Retro", Glyph.CODE),
        Link(R.string.about1235_dougtrier, "https://dougtrier.com", Glyph.DISC),
    )
    /**
     * The project's own email (Doug, 2026-11-25), for questions; bug reports still go to GitHub. Joined here from its
     * two halves, so the whole address never stands in the public source for address-harvesting robots to read.
     */
    val contact = Link(R.string.about1235_email, MAILTO + listOf("goldenageretro99", "gmail.com").joinToString("@"),
        Glyph.MAIL)

    /** Whether [url] is the email address rather than a web page. */
    fun isEmail(url: String) = url.startsWith(MAILTO)

    /**
     * Opens [url] in the person's browser from their own press: a fresh VIEW intent, browsable only, no extras or grants
     * (INV-394). Many Android TVs and some handhelds have no browser; then this says false and the card keeps the address
     * on screen. No browser pre-check: Android 11 hides browsers from queries, while starting the intent needs none.
     */
    fun open(context: Context, url: String): Boolean = try {
        // The email address opens the person's email app with only that address filled in; a page opens the browser.
        val intent = if (isEmail(url)) Intent(Intent.ACTION_SENDTO, url.toUri())
            else Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

/**
 * About GoldenAge Retro (Doug, 2026-11-25; baseline 1235), the "Marquee" design Doug chose: the app's own gold wordmark,
 * its maker and the installed version and build, then two columns of link tiles (support; the website, source and more)
 * with each address under its name; Close beside the version. One column at narrow widths or large text (INV-44). Every link opens only
 * from its own press; with no browser the card says so and stays open. Drawn entirely from the theme's roles.
 */
@Composable
internal fun AboutCard1235(theme: Theme, onClose: () -> Unit,
    open: (Context, String) -> Boolean = AboutLinks1235::open) {
    val context = LocalContext.current
    var refused by remember { mutableStateOf<String?>(null) }
    val gap = theme.metric(MetricRole.GAP).dp
    val first = remember { FocusRequester() }
    val press: (String) -> Unit = { url -> refused = if (open(context, url)) null else url }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BindSettingsDeckDialog()
        BoxWithConstraints(Modifier.fillMaxWidth().padding(gap), contentAlignment = Alignment.Center) {
            val textWidth = maxWidth / LocalDensity.current.fontScale.coerceAtLeast(1f)
            val twoColumns = textWidth >= TWO_COLUMNS
            val compactHeight = maxHeight <= 620.dp
            val rowGap = if (compactHeight) theme.tight() else gap
            Column(Modifier.widthIn(max = MAX_WIDTH).fillMaxWidth().themedSurface(theme)
                .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.ACCENT).copy(alpha = EDGE),
                    elementShape(theme, theme.element(ThemeElement.PANEL).round))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = theme.metric(MetricRole.PADDING).dp, vertical = rowGap),
                verticalArrangement = Arrangement.spacedBy(rowGap)) {
                // The marquee: the wordmark exactly as the header draws it with its maker, and on the right the
                // version and Close, so Close is always in view without scrolling.
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(gap), itemVerticalAlignment = Alignment.CenterVertically) {
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(gap)) {
                        BrandTitle(stringResource(R.string.brand_wordmark), theme,
                            scale = if (twoColumns) WIDE_BRAND else NARROW_BRAND)
                        Copy(stringResource(R.string.about1235_by), theme, MetricRole.BODY)
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(gap),
                        verticalArrangement = Arrangement.spacedBy(rowGap),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        VersionPill(theme)
                        Action(stringResource(R.string.about1235_close), theme, compact = true) { onClose() }
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(theme.ink(ColorRole.ACCENT).copy(alpha = EDGE)))
                val tight = theme.tight()
                if (twoColumns) {
                    // Paired rows of equal height, so the two columns line up and the D-pad moves as on a grid.
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap * 2)) {
                        SectionHead(theme, R.string.about1235_support_head, Modifier.weight(1f))
                        SectionHead(theme, R.string.about1235_links_head, Modifier.weight(1f))
                    }
                    AboutLinks1235.support.zip(AboutLinks1235.project).forEachIndexed { index, (left, right) ->
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                            horizontalArrangement = Arrangement.spacedBy(gap * 2)) {
                            LinkTile(theme, left, if (index == 0) first else null,
                                Modifier.weight(1f).fillMaxHeight(), press)
                            LinkTile(theme, right, null, Modifier.weight(1f).fillMaxHeight(), press)
                        }
                    }
                } else {
                    SectionHead(theme, R.string.about1235_support_head, Modifier)
                    AboutLinks1235.support.forEachIndexed { index, link ->
                        LinkTile(theme, link, if (index == 0) first else null, Modifier.fillMaxWidth(), press)
                    }
                    Spacer(Modifier.height(tight))
                    SectionHead(theme, R.string.about1235_links_head, Modifier)
                    AboutLinks1235.project.forEach { LinkTile(theme, it, null, Modifier.fillMaxWidth(), press) }
                }
                // Questions by email, across the card's full width under the two columns.
                SectionHead(theme, R.string.about1235_contact_head, Modifier)
                LinkTile(theme, AboutLinks1235.contact, null, Modifier.fillMaxWidth(), press)
                refused?.let { url ->
                    val shown = AboutLinks1235.Link(R.string.about1235_email, url, AboutLinks1235.Glyph.MAIL).shown
                    Copy(stringResource(if (AboutLinks1235.isEmail(url)) R.string.about1235_no_email
                        else R.string.about1235_no_browser, shown), theme, MetricRole.CAPTION, ColorRole.ACCENT)
                }
                Copy(stringResource(R.string.about1235_footer), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
        }
    }
    // A controller starts on the first support tile, as the card is read top to bottom.
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
}

@Composable
private fun VersionPill(theme: Theme) {
    val accent = theme.ink(ColorRole.ACCENT)
    Box(Modifier.border(theme.metric(MetricRole.OUTLINE).dp, accent.copy(alpha = PILL_EDGE), RoundedCornerShape(50))
        .padding(horizontal = theme.metric(MetricRole.GAP).dp, vertical = theme.tight())) {
        Copy(stringResource(R.string.about1235_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
            theme, MetricRole.CAPTION, ColorRole.ACCENT)
    }
}

@Composable
private fun SectionHead(theme: Theme, @StringRes head: Int, modifier: Modifier) {
    Box(modifier) { Copy(stringResource(head), theme, MetricRole.BODY, ColorRole.ACCENT, weight = 600) }
}

/** One link: its drawn mark, its name and its address, one press target with the theme's focus ring (INV-23). */
@Composable
private fun LinkTile(theme: Theme, link: AboutLinks1235.Link, focus: FocusRequester?, modifier: Modifier,
    onOpen: (String) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    val edge = if (focused) theme.ink(ColorRole.FOCUS) else theme.ink(ColorRole.MUTED).copy(alpha = TILE_EDGE)
    val mark = if (focused) theme.ink(ColorRole.FOCUS) else theme.ink(ColorRole.ACCENT)
    val gap = theme.metric(MetricRole.GAP).dp
    Row(modifier.defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp)
        .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
        .onFocusChanged { focused = it.isFocused }
        .clickable(interactionSource = null, indication = null, role = Role.Button) { onOpen(link.url) }
        .semantics(mergeDescendants = true) { }
        .background(theme.ink(ColorRole.INSET).copy(alpha = INSET), shape)
        .border(theme.metric(MetricRole.OUTLINE).dp * (if (focused) 2 else 1), edge, shape)
        .padding(horizontal = gap, vertical = theme.tight() / 2),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
        AboutGlyph(link.glyph, mark, Modifier.size(GLYPH))
        Column(Modifier.weight(1f)) {
            Copy(stringResource(link.label), theme, MetricRole.BODY,
                ink = if (focused) theme.color(ColorRole.FOCUS) else null)
            Copy(link.shown, theme, MetricRole.CAPTION, ColorRole.MUTED)
        }
    }
}

/** Small outline marks drawn here (no icon library): heart, people, cup, globe, code, a record and a letter. */
@Composable
private fun AboutGlyph(glyph: AboutLinks1235.Glyph, color: Color, modifier: Modifier) {
    Canvas(modifier.focusable(false)) {
        val line = Stroke(width = size.minDimension * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun p(x: Float, y: Float) = Offset(size.width * x, size.height * y)
        fun path(build: Path.() -> Unit) = drawPath(Path().apply(build), color, style = line)
        when (glyph) {
            AboutLinks1235.Glyph.HEART -> path {
                moveTo(p(.5f, .84f)); cubicTo(p(.16f, .6f), p(.06f, .42f), p(.13f, .27f))
                cubicTo(p(.21f, .11f), p(.42f, .12f), p(.5f, .3f))
                cubicTo(p(.58f, .12f), p(.79f, .11f), p(.87f, .27f))
                cubicTo(p(.94f, .42f), p(.84f, .6f), p(.5f, .84f)); close()
            }
            AboutLinks1235.Glyph.PEOPLE -> {
                circle(color, p(.38f, .32f), .14f, line)
                path { moveTo(p(.12f, .84f)); cubicTo(p(.12f, .56f), p(.64f, .56f), p(.64f, .84f)) }
                circle(color, p(.7f, .36f), .1f, line)
                path { moveTo(p(.66f, .6f)); cubicTo(p(.8f, .57f), p(.9f, .68f), p(.9f, .82f)) }
            }
            AboutLinks1235.Glyph.CUP -> {
                path { moveTo(p(.16f, .42f)); lineTo(p(.7f, .42f)); lineTo(p(.64f, .84f)); lineTo(p(.22f, .84f)); close() }
                path { moveTo(p(.7f, .5f)); cubicTo(p(.9f, .5f), p(.9f, .72f), p(.67f, .72f)) }
                path { moveTo(p(.34f, .12f)); cubicTo(p(.28f, .2f), p(.4f, .24f), p(.34f, .32f)) }
                path { moveTo(p(.5f, .12f)); cubicTo(p(.44f, .2f), p(.56f, .24f), p(.5f, .32f)) }
            }
            AboutLinks1235.Glyph.GLOBE -> {
                circle(color, p(.5f, .5f), .38f, line)
                drawOval(color, topLeft = p(.33f, .12f), size = Size(size.width * .34f, size.height * .76f), style = line)
                path { moveTo(p(.12f, .5f)); lineTo(p(.88f, .5f)) }
            }
            AboutLinks1235.Glyph.CODE -> {
                path { moveTo(p(.32f, .28f)); lineTo(p(.12f, .5f)); lineTo(p(.32f, .72f)) }
                path { moveTo(p(.68f, .28f)); lineTo(p(.88f, .5f)); lineTo(p(.68f, .72f)) }
                path { moveTo(p(.57f, .2f)); lineTo(p(.43f, .8f)) }
            }
            AboutLinks1235.Glyph.DISC -> {
                circle(color, p(.5f, .5f), .38f, line)
                circle(color, p(.5f, .5f), .1f, line)
                path { moveTo(p(.5f, .24f)); cubicTo(p(.62f, .24f), p(.72f, .3f), p(.76f, .42f)) }
            }
            AboutLinks1235.Glyph.MAIL -> {
                path {
                    moveTo(p(.12f, .26f)); lineTo(p(.88f, .26f)); lineTo(p(.88f, .76f)); lineTo(p(.12f, .76f)); close()
                }
                path { moveTo(p(.12f, .28f)); lineTo(p(.5f, .56f)); lineTo(p(.88f, .28f)) }
            }
        }
    }
}

private fun DrawScope.circle(color: Color, center: Offset, radius: Float, line: Stroke) =
    drawCircle(color, radius = size.minDimension * radius, center = center, style = line)

private fun Path.moveTo(o: Offset) = moveTo(o.x, o.y)
private fun Path.lineTo(o: Offset) = lineTo(o.x, o.y)
private fun Path.cubicTo(a: Offset, b: Offset, c: Offset) = cubicTo(a.x, a.y, b.x, b.y, c.x, c.y)

private val MAX_WIDTH = 880.dp
private val TWO_COLUMNS = 620.dp
private val GLYPH = 26.dp
private const val WIDE_BRAND = 0.52f
private const val NARROW_BRAND = 0.45f
private const val EDGE = 0.45f
private const val PILL_EDGE = 0.7f
private const val TILE_EDGE = 0.35f
private const val INSET = 0.6f
