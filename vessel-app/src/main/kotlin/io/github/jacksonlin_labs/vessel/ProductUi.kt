/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView

/** Native tokens and components of the approved product-v2 design; light/dark follow the system. */
internal class ProductUi(private val context: Context) {
    enum class Tone { NEUTRAL, ACCENT, SUCCESS, WARNING, DANGER }
    enum class Kind { FILLED, TONAL, OUTLINED, TEXT, DANGER }

    val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private fun color(light: String, night: String) = Color.parseColor(if (dark) night else light)
    val background = color("#f5f6f8", "#0f1115")
    val surface = color("#ffffff", "#191c22")
    val field = color("#e9ecf0", "#22262e")
    val tonal = color("#eceef2", "#262a33")
    val ink = color("#15181d", "#e7e9ed")
    val muted = color("#5b6370", "#a2a9b5")
    val iconInk = color("#2a303a", "#c3c8d1")
    val faint = color("#8a929e", "#7d8590")
    val accent = color("#2457f5", "#8ea8ff")
    val onAccent = color("#ffffff", "#0b1e5c")
    val accentSoft = color("#e8eeff", "#1e2a4d")
    val onAccentSoft = color("#1d47cc", "#b8c9ff")
    val line = color("#e3e6eb", "#2a2f38")
    val divider = color("#eef0f3", "#252931")
    val outline = color("#c9ced6", "#3a404b")
    val dashed = color("#9aa3b2", "#59616d")
    val success = color("#157a35", "#6fd08c")
    val running = color("#1e9e4a", "#4cc26e")
    val successSoft = color("#e5f5ea", "#17301f")
    val successStrong = color("#0f5a27", "#9be3b1")
    val warning = color("#9a5b00", "#f2b54b")
    val warningSoft = color("#fff3dc", "#33270f")
    val warningStrong = color("#6b3f00", "#f7c978")
    val danger = color("#c5221f", "#ff8a80")
    val dangerSoft = color("#fde8e7", "#3a1a19")
    val dangerStrong = color("#8e1512", "#ffb4ab")
    private val pressed = color("#1f15181d", "#29ffffff")
    fun badgeColor(badge: Int) = if (badge == 2) color("#c2560a", "#b8580f") else color("#2457f5", "#3d66f2")
    fun soft(tone: Tone) = when (tone) { Tone.NEUTRAL -> tonal; Tone.ACCENT -> accentSoft; Tone.SUCCESS -> successSoft; Tone.WARNING -> warningSoft; Tone.DANGER -> dangerSoft }
    fun strong(tone: Tone) = when (tone) { Tone.NEUTRAL -> ink; Tone.ACCENT -> onAccentSoft; Tone.SUCCESS -> successStrong; Tone.WARNING -> warningStrong; Tone.DANGER -> dangerStrong }
    fun tint(tone: Tone) = when (tone) { Tone.NEUTRAL -> muted; Tone.ACCENT -> onAccentSoft; Tone.SUCCESS -> success; Tone.WARNING -> warning; Tone.DANGER -> danger }

    fun dp(value: Int) = Ui.dp(context, value)
    fun shape(color: Int, radius: Int = 16, stroke: Int? = null, dash: Boolean = false) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        stroke?.let { if (dash) setStroke(dp(1) + dp(1) / 2, it, dp(4).toFloat(), dp(3).toFloat()) else setStroke(dp(1), it) }
    }
    fun oval(color: Int, stroke: Int? = null) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL; setColor(color); stroke?.let { setStroke(dp(2), it) }
    }
    /** A press ripple over [color] (none: transparent), bounded by the same rounded shape. */
    fun pressable(view: View, color: Int?, radius: Int, round: Boolean = false) {
        val mask = if (round) oval(Color.WHITE) else shape(Color.WHITE, radius)
        view.background = RippleDrawable(ColorStateList.valueOf(pressed), color?.let { if (round) oval(it) else shape(it, radius) }, mask)
    }
    /**
     * TalkBack announces a clickable group as a button, as it does a [Button], and names what a tap
     * ([click]) and a long press ([longClick]) do: "double-tap to open, double-tap and hold for more actions".
     */
    fun asButton(view: View, click: String? = null, longClick: String? = null) {
        view.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info); info.className = Button::class.java.name
                click?.let { info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, it)) }
                longClick?.let { info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, it)) }
            }
        }
    }
    private fun face(weight: Int) = Typeface.create(Typeface.DEFAULT, weight, false)

    fun label(value: CharSequence, size: Float = 16f, color: Int = ink, weight: Int = 400) = TextView(context).apply {
        text = value; textSize = size; setTextColor(color)
        if (weight != 400) typeface = face(weight)
        setLineSpacing(dp(2).toFloat(), 1f)
    }
    fun icon(res: Int, tint: Int = iconInk, size: Int = 24) = ImageView(context).apply {
        setImageResource(res); imageTintList = ColorStateList.valueOf(tint)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }
    fun iconButton(res: Int, description: String, tint: Int = iconInk, action: () -> Unit) = ImageButton(context).apply {
        setImageResource(res); imageTintList = ColorStateList.valueOf(tint); contentDescription = description
        scaleType = ImageView.ScaleType.CENTER; setPadding(0, 0, 0, 0)
        pressable(this, null, 24, round = true)
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
    }

    fun button(value: String, kind: Kind = Kind.TONAL, icon: Int? = null, action: () -> Unit) = Button(context).apply {
        text = value; textSize = 16f; isAllCaps = false; typeface = face(500)
        val height = if (kind == Kind.TEXT) 48 else 52
        minHeight = dp(height); minimumHeight = dp(height); minWidth = 0; minimumWidth = 0
        stateListAnimator = null; elevation = 0f
        setPadding(dp(20), dp(10), dp(20), dp(10))
        val (fill, fg) = when (kind) {
            Kind.FILLED -> accent to onAccent
            Kind.TONAL -> accentSoft to onAccentSoft
            Kind.OUTLINED -> surface to onAccentSoft
            Kind.TEXT -> null to onAccentSoft
            Kind.DANGER -> dangerSoft to danger
        }
        // Disabled buttons keep their shape but read as unavailable, not only to TalkBack.
        val states = arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf())
        setTextColor(ColorStateList(states, intArrayOf(Color.argb(115, Color.red(fg), Color.green(fg), Color.blue(fg)), fg)))
        val content = fill?.let { GradientDrawable().apply {
            setColor(ColorStateList(states, intArrayOf(if (kind == Kind.FILLED) tonal else it, it))); cornerRadius = dp(26).toFloat()
            if (kind == Kind.OUTLINED) setStroke(dp(1) + dp(1) / 2, outline)
        } }
        background = RippleDrawable(ColorStateList.valueOf(pressed), content, shape(Color.WHITE, 26))
        icon?.let { res ->
            val drawable = context.getDrawable(res)!!.mutate().apply { setBounds(0, 0, dp(20), dp(20)); setTintList(textColors) }
            setCompoundDrawablesRelative(drawable, null, null, null); compoundDrawablePadding = dp(8)
            centerIcon(this)
        }
        setOnClickListener { action() }
    }
    /** Keeps a start icon beside its centered label: pads both sides equally around icon + text. */
    private fun centerIcon(button: Button) = button.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
        val b = v as Button
        val icon = b.compoundDrawablesRelative[0] ?: return@addOnLayoutChangeListener
        val textWidth = b.text.split('\n').maxOf { b.paint.measureText(it) }
        val pad = ((b.width - icon.bounds.width() - b.compoundDrawablePadding - textWidth - dp(2)) / 2).toInt().coerceAtLeast(dp(16))
        if (b.paddingStart != pad) b.post { b.setPaddingRelative(pad, b.paddingTop, pad, b.paddingBottom) }
    }

    fun card(color: Int = surface) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; background = shape(color, 20); clipToOutline = true
    }
    fun divider(start: Int = 60) = View(context).apply {
        setBackgroundColor(this@ProductUi.divider)
        layoutParams = LinearLayout.LayoutParams(-1, maxOf(1, dp(1))).apply { marginStart = dp(start) }
    }
    fun sectionLabel(value: String) = label(value, 14f, muted, 500).apply {
        isAccessibilityHeading = true; setPadding(dp(32), dp(4), dp(32), dp(8))
    }

    /**
     * One list row: icon, title, optional subtitle, then a trailing control, a chevron (opens a page)
     * or an external-link mark. With [action] the whole row is the touch target.
     */
    fun row(iconRes: Int?, title: CharSequence, subtitle: CharSequence? = null, iconTint: Int = iconInk, titleColor: Int = ink,
            subtitleColor: Int = muted, trailing: View? = null, chevron: Boolean = false, external: Boolean = false,
            action: (() -> Unit)? = null): LinearLayout {
        // Narrow for its text size (the library's own measure): a trailing value ("Follows system",
        // "English") reads as the second line, or it would squeeze the title into a sliver. Under a
        // subtitle (a diagnostics result and its time) it is the third line, kept in its own style.
        val narrow = context.resources.configuration.let { it.screenWidthDp / maxOf(1f, it.fontScale) < 330 }
        val value = trailing as? TextView
        if (narrow && value != null && value !is Button && value.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO)
            return if (subtitle == null) row(iconRes, title, value.text, iconTint, titleColor, subtitleColor, null, chevron, external, action)
            else rowLaidOut(iconRes, title, subtitle, iconTint, titleColor, subtitleColor, null, chevron, external, action, below = value)
        return rowLaidOut(iconRes, title, subtitle, iconTint, titleColor, subtitleColor, trailing, chevron, external, action)
    }
    private fun rowLaidOut(iconRes: Int?, title: CharSequence, subtitle: CharSequence?, iconTint: Int, titleColor: Int,
            subtitleColor: Int, trailing: View?, chevron: Boolean, external: Boolean,
            action: (() -> Unit)?, below: TextView? = null) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(if (subtitle == null) 56 else 68)
        setPaddingRelative(dp(20), dp(10), dp(if (trailing is Button) 12 else 16), dp(10))
        iconRes?.let { addView(icon(it, iconTint), LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(16) }) }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(title, 16f, titleColor))
            subtitle?.let { addView(label(it, 14f, subtitleColor)) }
            below?.let { addView(it) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        trailing?.let { addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) }) }
        if (chevron) addView(icon(R.drawable.ic_chevron_right, faint, 20), LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(8) })
        if (external) addView(icon(R.drawable.ic_external, faint, 18), LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(8) })
        action?.let { run ->
            isClickable = true; isFocusable = true; pressable(this, null, 0); asButton(this); setOnClickListener { run() }
            // One spoken label for the whole row; it also lets a redraw find the same row again for TalkBack.
            contentDescription = listOfNotNull(title, subtitle, below?.text, (trailing as? TextView)?.takeIf { it !is Button && it.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO }?.text).joinToString(L.text("，", ", "))
        }
    }
    /** A toggle row: the switch carries the label, so TalkBack reads one control with its state. */
    fun toggle(iconRes: Int, title: String, checked: Boolean, onChange: (Boolean) -> Unit) = Switch(context).apply {
        text = title; textSize = 16f; setTextColor(ink); isChecked = checked
        minHeight = dp(56); setPaddingRelative(dp(20), dp(8), dp(16), dp(8))
        setCompoundDrawablesRelative(context.getDrawable(iconRes)!!.mutate().apply { setBounds(0, 0, dp(24), dp(24)); setTint(iconInk) }, null, null, null)
        compoundDrawablePadding = dp(16)
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        // Explicit for both switch generations (the classic thumb-over-track and the Material You pill).
        thumbTintList = ColorStateList(states, intArrayOf(accent, if (dark) iconInk else surface))
        trackTintList = ColorStateList(states, intArrayOf(Color.argb(128, Color.red(accent), Color.green(accent), Color.blue(accent)), outline))
        pressable(this, null, 0)
        setOnCheckedChangeListener { _, value -> onChange(value) }
    }
    fun statusChip(value: String, tone: Tone, withDot: Boolean = false) = label(value, 13f, strong(tone), 500).apply {
        background = shape(soft(tone), 14); setPadding(dp(10), dp(3), dp(12), dp(3)); gravity = Gravity.CENTER_VERTICAL
        if (withDot) { setCompoundDrawablesRelative(dot(if (tone == Tone.SUCCESS) running else tint(tone)), null, null, null); compoundDrawablePadding = dp(6) }
    }
    fun dot(color: Int, size: Int = 7) = oval(color).apply { setBounds(0, 0, dp(size), dp(size)) }

    /** A tinted message block: icon, title, optional body, then its actions aligned to the end. */
    fun banner(tone: Tone, iconRes: Int, title: String, body: String? = null, actions: List<Button> = emptyList(), onClick: (() -> Unit)? = null) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; background = shape(soft(tone), 18)
        setPadding(dp(16), dp(14), dp(12), dp(if (actions.isEmpty()) 14 else 6))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(icon(iconRes, tint(tone), 22), LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(12); topMargin = dp(1) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(label(title, 15f, strong(tone), 500))
                body?.let { addView(label(it, 14f, strong(tone)).apply { alpha = 0.92f; setPadding(0, dp(2), 0, 0) }) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (onClick != null) addView(icon(R.drawable.ic_chevron_right, strong(tone), 20), LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(8); gravity = Gravity.CENTER_VERTICAL })
        })
        if (actions.isNotEmpty()) addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END
            actions.forEach { addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) }) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        onClick?.let { run -> isClickable = true; isFocusable = true; pressable(this, soft(tone), 18); asButton(this); setOnClickListener { run() } }
    }

    /**
     * An app's icon at [size] dp with the instance [badge] (1 blue, 2 orange) at the bottom corner and
     * an optional problem [mark] at the top. The frame leaves room for both to overhang the icon.
     */
    fun appIcon(icon: Drawable?, name: CharSequence, size: Int, badge: Int? = null, border: Int = background,
                mark: Tone? = null, dim: Boolean = false, spinner: Boolean = false, badgeIcon: Int? = null) = FrameLayout(context).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        val inset = dp(6)
        val art: View = if (icon != null) ImageView(context).apply {
            setImageDrawable(icon.constantState?.newDrawable(context.resources)?.mutate() ?: icon); scaleType = ImageView.ScaleType.FIT_CENTER
        } else TextView(context).apply {
            text = name.trim().firstOrNull()?.uppercase() ?: "?"; gravity = Gravity.CENTER; setTextColor(onAccentSoft)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, size * 0.42f); typeface = face(700); background = shape(accentSoft, size * 3 / 10)
        }
        art.alpha = if (dim) 0.45f else 1f
        addView(art, FrameLayout.LayoutParams(dp(size), dp(size)).apply { setMargins(inset, inset, inset, inset) })
        if (spinner) addView(ProgressBar(context).apply { isIndeterminate = true; indeterminateTintList = ColorStateList.valueOf(accent) },
            FrameLayout.LayoutParams(dp(size / 2), dp(size / 2), Gravity.CENTER))
        val large = size >= 64
        val side = dp(if (large) 26 else 22)
        // Drawn over the icon's corner: on a round launcher icon the frame's own corner would float free.
        val inward = dp(size / 16)
        badge?.let { addView(badgeView(it.toString(), badgeColor(it), border, large), FrameLayout.LayoutParams(side, side, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, inward, inward) }) }
        // A system-space instance whose icon came without the system's own badge (docs/09 §10).
        badgeIcon?.let { res -> addView(FrameLayout(context).apply {
            background = oval(iconInk, border)
            addView(icon(res, surface, if (large) 16 else 13), FrameLayout.LayoutParams(dp(if (large) 16 else 13), dp(if (large) 16 else 13), Gravity.CENTER))
        }, FrameLayout.LayoutParams(side, side, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, inward, inward) }) }
        mark?.let { addView(badgeView("!", tint(it), border, large), FrameLayout.LayoutParams(side, side, Gravity.TOP or Gravity.END).apply { setMargins(0, inward, inward, 0) }) }
    }
    /** Badge numerals are drawn at a fixed size: the same fact is in the spoken label. */
    private fun badgeView(value: String, fill: Int, border: Int, large: Boolean) = TextView(context).apply {
        text = value; gravity = Gravity.CENTER; setTextColor(if (dark && fill == tint(Tone.WARNING)) Color.BLACK else Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, if (large) 13f else 11f); typeface = face(700)
        background = oval(fill, border); includeFontPadding = false
    }

    fun progress(indeterminate: Boolean = true) = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        isIndeterminate = indeterminate
        indeterminateTintList = ColorStateList.valueOf(accent); progressTintList = ColorStateList.valueOf(accent)
        progressBackgroundTintList = ColorStateList.valueOf(line)
    }
    fun spinner(size: Int) = ProgressBar(context).apply {
        isIndeterminate = true; indeterminateTintList = ColorStateList.valueOf(accent)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    /** A one-line input whose hint (its spoken label) wraps instead of being cut off at large font sizes. */
    fun input(hint: String, value: String, filled: Boolean = false) = EditText(context).apply {
        this.hint = hint; setText(value); textSize = 16f; setTextColor(ink); setHintTextColor(muted)
        inputType = android.text.InputType.TYPE_CLASS_TEXT; setHorizontallyScrolling(false); maxLines = 4
        minHeight = dp(52); background = if (filled) shape(field, 26) else shape(surface, 14, outline)
        setPaddingRelative(dp(if (filled) 18 else 16), dp(12), dp(16), dp(12))
    }

    /**
     * Shrinks a short label (a tab) only when one of its words cannot fit its width, so large font
     * sizes never split a word across lines. Other text keeps the user's size and wraps.
     */
    fun fitWords(view: TextView) = view.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
        val label = v as TextView
        val room = label.width - label.totalPaddingLeft - label.totalPaddingRight
        val widest = label.text.split(' ', '\n').maxOfOrNull { label.paint.measureText(it) } ?: 0f
        if (room > 0 && widest > room) label.post { label.setTextSize(TypedValue.COMPLEX_UNIT_PX, label.textSize * room / widest * 0.98f) }
    }

    companion object {
        /** Launcher shortcuts are drawn once, outside the app's theme: the light badge colors. */
        fun shortcutBadge(badge: Int) = Color.parseColor(if (badge == 2) "#c2560a" else "#2457f5")
    }
}
