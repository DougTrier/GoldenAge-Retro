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
import android.text.BoringLayout
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.NumberFormat
import kotlin.math.roundToInt
import kotlin.math.ceil
import kotlin.math.floor
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.TypeRole

/** Native secondary setup content; measured number space cannot consume readable text or confirmation controls. */
internal class IdentifyPanel884(private val context: Context, private val theme: Theme,
    onKeep: () -> Unit, onUndo: () -> Unit) {
    val view = ScrollView(context)
    private val title: TextView
    private val number: TextView
    private val detail: TextView
    private val hint: TextView
    private val keep: Button
    private val undo: Button
    private val actions: LinearLayout

    init {
        view.isFillViewport = true
        view.isVerticalScrollBarEnabled = false
        view.setBackgroundColor(theme.color(ColorRole.BACKGROUND).toInt())
        title = label(theme.metric(MetricRole.TITLE), ColorRole.ACCENT, TypeRole.TITLE)
        number = label(theme.metric(MetricRole.BODY), ColorRole.TEXT, TypeRole.TITLE).apply {
            maxLines = 1
            setHorizontallyScrolling(false)
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitNumber() }
        }
        detail = label(theme.metric(MetricRole.BODY) * DETAIL_SCALE, ColorRole.ACCENT, TypeRole.BODY)
        hint = label(theme.metric(MetricRole.BODY), ColorRole.MUTED, TypeRole.BODY)
        keep = action(R.string.arrange_keep, onKeep)
        undo = action(R.string.arrange_undo, onUndo)
        actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(keep, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = pixels(MetricRole.GAP) / 2
            })
            addView(undo, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = pixels(MetricRole.GAP) / 2
            })
        }
        val inset = pixels(MetricRole.GAP)
        view.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(inset, inset, inset, inset)
            addView(title)
            addView(number, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, pixels(MetricRole.ACTION), 1f))
            addView(detail)
            addView(hint)
            addView(actions, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = inset
            })
        }, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun pixels(role: MetricRole) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP,
        theme.metric(role), context.resources.displayMetrics).roundToInt()

    private fun label(sizeSp: Float, role: ColorRole, type: TypeRole) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(theme.color(role).toInt())
        gravity = Gravity.CENTER
        typeface = viewTypeface(context.resources, theme.typography(type))
    }

    private fun action(text: Int, onClick: () -> Unit) = Button(context).apply {
        setText(text)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.metric(MetricRole.BODY))
        setTextColor(theme.color(ColorRole.TEXT).toInt())
        typeface = viewTypeface(context.resources, theme.typography(TypeRole.BODY))
        isAllCaps = false
        minimumHeight = pixels(MetricRole.ACTION)
        setBackgroundColor(theme.color(ColorRole.SURFACE).toInt())
        setOnClickListener { onClick() }
    }

    /** Fit the actual platform line box; native autosize may admit a line one pixel taller on API33. */
    private fun fitNumber() {
        val width = number.width - number.compoundPaddingLeft - number.compoundPaddingRight
        val padding = number.compoundPaddingTop + number.compoundPaddingBottom
        val height = number.height - padding
        if (width <= 0 || height <= 0 || number.text.isEmpty()) return
        val metrics = context.resources.displayMetrics
        val minimum = ceil(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
            theme.metric(MetricRole.BODY), metrics)).toInt().coerceAtLeast(1)
        val maximum = floor(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
            theme.metric(MetricRole.TITLE) * NUMBER_SCALE, metrics)).toInt().coerceAtLeast(minimum)
        val floorHeight = maxOf(pixels(MetricRole.ACTION), numberLayout(minimum, width).height + padding)
        val params = number.layoutParams
        if (params.height != floorHeight) {
            params.height = floorHeight; number.layoutParams = params
            return
        }
        var low = minimum
        var high = maximum
        var best = minimum
        while (low <= high) {
            val middle = low + (high - low) / 2
            val layout = numberLayout(middle, width)
            val complete = layout.lineCount == 1 && layout.getLineEnd(0) == number.text.length
            val contained = layout.height <= height && layout.getLineWidth(0) <= width
            if (complete && contained) { best = middle; low = middle + 1 } else high = middle - 1
        }
        if (number.textSize != best.toFloat()) number.setTextSize(TypedValue.COMPLEX_UNIT_PX, best.toFloat())
    }

    private fun numberLayout(size: Int, width: Int): Layout {
        val paint = TextPaint(number.paint).apply { textSize = size.toFloat() }
        val direction = if (number.layoutDirection == View.LAYOUT_DIRECTION_RTL)
            TextDirectionHeuristics.FIRSTSTRONG_RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR
        val boring = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            BoringLayout.isBoring(number.text, paint, direction, number.isFallbackLineSpacing, null)
            else BoringLayout.isBoring(number.text, paint)
        if (boring != null) {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                BoringLayout.make(number.text, paint, width, Layout.Alignment.ALIGN_NORMAL,
                    boring, number.includeFontPadding, null, width, number.isFallbackLineSpacing)
            else BoringLayout.make(number.text, paint, width, Layout.Alignment.ALIGN_NORMAL,
                number.lineSpacingMultiplier, number.lineSpacingExtra, boring, number.includeFontPadding)
        }
        return StaticLayout.Builder.obtain(number.text, 0, number.text.length, paint, width)
            .setIncludePad(number.includeFontPadding).setMaxLines(1)
            .setLineSpacing(number.lineSpacingExtra, number.lineSpacingMultiplier)
            .setUseLineSpacingFromFallbacks(number.isFallbackLineSpacing).setTextDirection(direction).build()
    }

    /** AS-01b: "Screen setup" · the number · "This is screen N" · "Answer on the screen showing the question." */
    fun showIdentify(screen: Int) {
        title.setText(R.string.arrange_screen_setup)
        number.text = NumberFormat.getIntegerInstance().format(screen)
        detail.text = context.getString(R.string.arrange_this_is, screen)
        hint.setText(R.string.arrange_answer_there)
        keep.visibility = View.GONE; undo.visibility = View.GONE; actions.visibility = View.GONE
        fitNumber()
    }

    /** AS-03 on this screen: "Keep this layout?" · countdown · roles · Keep / Undo. */
    fun showPreview(seconds: Int, roles: String) {
        title.setText(R.string.arrange_keep_question)
        number.text = NumberFormat.getIntegerInstance().format(seconds)
        detail.text = roles
        hint.text = context.resources.getQuantityString(R.plurals.arrange_countdown, seconds, seconds)
        keep.visibility = View.VISIBLE; undo.visibility = View.VISIBLE; actions.visibility = View.VISIBLE
        fitNumber()
    }

    /** Original emphasis limits; body text never participates in number autosizing. */
    private companion object {
        const val NUMBER_SCALE = 8f
        const val DETAIL_SCALE = 1.4f
    }
}
