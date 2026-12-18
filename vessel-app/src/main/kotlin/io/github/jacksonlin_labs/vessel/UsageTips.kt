/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */
package io.github.jacksonlin_labs.vessel

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/** Local, versioned education state. Acknowledgement, not merely display, consumes a tip. */
internal class TipHistory(private val prefs: SharedPreferences) {
    var enabled: Boolean
        get() = prefs.getBoolean("enabled", true)
        set(value) { prefs.edit().putBoolean("enabled", value).apply() }
    fun seen(id: String) = prefs.getBoolean("v1.$id", false)
    fun complete(ids: List<String>) { prefs.edit().apply { ids.forEach { putBoolean("v1.$it", true) } }.apply() }
    fun reset() { prefs.edit().clear().apply() }
}

/** Anchors belong to the actual view tree, never to translated labels or absolute coordinates. */
internal data class UsageTip(val id: String, val target: String, val title: String, val body: String)
internal fun <T : View> T.tipTarget(name: String): T = apply { tag = "usage-tip:$name" }

/**
 * A short, contextual coach mark. It survives page refreshes and rotation, never executes a
 * destructive action, and restores the underlying page's accessibility after closing.
 */
internal class UsageTips(private val context: Context, private val ui: ProductUi, val history: TipHistory) {
    private var host: FrameLayout? = null
    private var page: View? = null
    private var overlay: CoachMark? = null
    private var pageImportance = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    private var pageFocus = ViewGroup.FOCUS_BEFORE_DESCENDANTS
    private var contextKey = ""
    private var queue = emptyList<String>()
    private var position = 0
    private var manual = false
    private var observer: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var currentTips = emptyList<UsageTip>()
    private var allowed = false
    private var active = false
    fun resume() { active = true; present() }
    fun focusIfShowing(): Boolean { val mark = overlay ?: return false; mark.focusTitle(); return true }
    fun pause() { active = false; detach() }

    fun save(out: Bundle) {
        out.putString("tips.context", contextKey); out.putStringArrayList("tips.queue", ArrayList(queue))
        out.putInt("tips.position", position); out.putBoolean("tips.manual", manual)
    }
    fun restore(state: Bundle?) {
        contextKey = state?.getString("tips.context").orEmpty()
        queue = state?.getStringArrayList("tips.queue").orEmpty(); position = state?.getInt("tips.position") ?: 0
        manual = state?.getBoolean("tips.manual") ?: false
    }
    fun bind(root: FrameLayout, content: View, key: String, tips: List<UsageTip>, canShow: Boolean) {
        detach()
        if (contextKey != key) { contextKey = key; queue = emptyList(); position = 0; manual = false }
        host = root; page = content; currentTips = tips; allowed = canShow
        observer = ViewTreeObserver.OnGlobalLayoutListener { present() }.also { root.viewTreeObserver.addOnGlobalLayoutListener(it) }
    }
    fun replay() {
        hide(); queue = emptyList(); position = 0; manual = true; present()
    }
    /** Outside tap and Back skip this page, without opting out of help on unrelated features. */
    fun dismiss(): Boolean {
        if (overlay == null) return false
        history.complete(currentTips.filter { page?.findViewWithTag<View>("usage-tip:${it.target}") != null }.map { it.id })
        queue = emptyList(); manual = false
        hide(restoreFocus = true)
        return true
    }
    fun detach() {
        observer?.let { host?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(it) }
        observer = null; hide(); host = null; page = null
    }
    @android.annotation.SuppressLint("AccessibilityFocus") // Restore the control hidden by this modal only.
    private fun hide(restoreFocus: Boolean = false) {
        val target = overlay?.anchor
        overlay?.let {
            host?.removeView(it); page?.importantForAccessibility = pageImportance
            (page as? ViewGroup)?.descendantFocusability = pageFocus
        }
        overlay = null
        if (restoreFocus) target?.post {
            if (target.isAttachedToWindow) {
                target.requestFocus()
                if (context.getSystemService(android.view.accessibility.AccessibilityManager::class.java).isTouchExplorationEnabled && target.hasWindowFocus())
                    target.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            }
        }
    }
    private fun anchor(tip: UsageTip): View? = page?.findViewWithTag<View>("usage-tip:${tip.target}")?.takeIf {
        val r = Rect()
        it.isShown && it.width > 0 && it.getGlobalVisibleRect(r) && r.height() >= minOf(it.height, ui.dp(40))
    }
    private fun present() {
        val root = host ?: return
        if (!active || !allowed || !root.isAttachedToWindow || root.width == 0 || root.height == 0 || overlay != null || (!manual && !history.enabled)) return
        if (page?.findFocus() is android.widget.EditText || root.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true) return
        if (queue.isEmpty()) {
            queue = currentTips.filter { (manual || !history.seen(it.id)) && anchor(it) != null }.map { it.id }
            position = 0
        }
        var id = queue.getOrNull(position) ?: return
        var tip = currentTips.firstOrNull { it.id == id }
        // A rotation/filter can remove an anchor. Never spotlight stale coordinates or consume it.
        if (tip == null || anchor(tip) == null) {
            val visible = queue.drop(position).filter { pending -> currentTips.any { it.id == pending && anchor(it) != null } }
            if (visible.isEmpty()) return
            queue = visible; position = 0; id = queue.first()
            tip = currentTips.first { it.id == id }
        }
        val target = anchor(tip) ?: return
        val mark = CoachMark(context, ui, target, tip, position + 1, queue.size,
            close = { dismiss() }, next = {
                history.complete(listOf(id)); hide(restoreFocus = true); position++
                if (position >= queue.size) { queue = emptyList(); manual = false }
                else present()
            })
        overlay = mark
        pageImportance = page?.importantForAccessibility ?: View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        page?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        (page as? ViewGroup)?.let { pageFocus = it.descendantFocusability; it.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS }
        root.addView(mark, FrameLayout.LayoutParams(-1, -1))
        mark.post { if (overlay === mark) mark.focusTitle() }
    }
}

/** Spotlight and adaptive rich tooltip, laid out inside the app's system-bar-safe bounds. */
@android.annotation.SuppressLint("ViewConstructor") // Programmatic only; requires a real anchor and tip.
private class CoachMark(
    context: Context, private val ui: ProductUi, val anchor: View, tip: UsageTip,
    step: Int, total: Int, private val close: () -> Unit, next: () -> Unit,
) : FrameLayout(context) {
    private val hole = RectF()
    private val visible = Rect()
    private val location = IntArray(2)
    private val mask = Path()
    private val arrow = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val card: ScrollView
    private val title: View
    private var arrowX = 0f
    private var arrowY = 0f
    private var arrowDirection = 0
    init {
        tag = "usage-tip-overlay"
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        setWillNotDraw(false); isClickable = true; setOnClickListener { close() }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(12))
        }
        body.addView(ui.label(L.text("操作提示", "QUICK TIP") + "  ·  $step / $total", 12f, ui.onAccentSoft, 700))
        title = ui.label(tip.title, 20f, ui.ink, 700).apply {
            isAccessibilityHeading = true; isFocusable = true; setPadding(0, ui.dp(8), 0, 0)
        }
        body.addView(title)
        body.addView(ui.label(tip.body, 15f, ui.muted).apply { setPadding(0, ui.dp(8), 0, ui.dp(12)) })
        body.addView(LinearLayout(context).apply {
            orientation = if (resources.configuration.fontScale > 1.3f) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            val skip = ui.button(L.text("跳过本页", "Skip page"), ProductUi.Kind.TEXT) { close() }
            val advance = ui.button(if (step < total) L.text("下一步", "Next") else L.text("知道了", "Got it"), ProductUi.Kind.FILLED) { next() }
            if (orientation == LinearLayout.VERTICAL) {
                addView(advance, LinearLayout.LayoutParams(-1, -2)); addView(skip, LinearLayout.LayoutParams(-1, -2))
            } else {
                addView(skip, LinearLayout.LayoutParams(0, -2, 1f))
                addView(advance, LinearLayout.LayoutParams(-2, -2))
            }
        })
        card = ScrollView(context).apply {
            background = ui.shape(ui.surface, 24); elevation = ui.dp(8).toFloat(); clipToOutline = true
            isFillViewport = true; isClickable = true; addView(body)
            accessibilityPaneTitle = L.text("操作提示", "Quick tip")
        }
        addView(card)
    }
    @android.annotation.SuppressLint("AccessibilityFocus") // Focus enters this modal, whose background is hidden.
    fun focusTitle() {
        title.requestFocus()
        if (context.getSystemService(android.view.accessibility.AccessibilityManager::class.java).isTouchExplorationEnabled && hasWindowFocus())
            title.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec); val h = MeasureSpec.getSize(heightSpec)
        setMeasuredDimension(w, h)
        card.measure(MeasureSpec.makeMeasureSpec(minOf(ui.dp(360), (w - ui.dp(32)).coerceAtLeast(1)), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec((h - ui.dp(32)).coerceAtLeast(1), MeasureSpec.AT_MOST))
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        getLocationInWindow(location)
        // getGlobalVisibleRect is relative to the window root, including in split-screen/dialogs.
        anchor.getGlobalVisibleRect(visible)
        hole.set(visible); hole.offset(-location[0].toFloat(), -location[1].toFloat()); hole.inset(-ui.dp(4).toFloat(), -ui.dp(4).toFloat())
        val margin = ui.dp(16); val gap = ui.dp(14)
        val cw = card.measuredWidth; val ch = card.measuredHeight
        val x = (hole.centerX().toInt() - cw / 2).coerceIn(margin, maxOf(margin, width - margin - cw))
        val below = hole.bottom.toInt() + gap
        val above = hole.top.toInt() - gap - ch
        val y = when {
            below >= margin && below + ch <= height - margin -> { arrowDirection = -1; below }
            above >= margin && above + ch <= height - margin -> { arrowDirection = 1; above }
            else -> { arrowDirection = 0; (height - ch) / 2 } // Landscape / large text: scrollable centered card.
        }
        card.layout(x, y, x + cw, y + ch)
        arrowX = hole.centerX().coerceIn(x + ui.dp(24).toFloat(), x + cw - ui.dp(24).toFloat())
        arrowY = (if (arrowDirection == -1) y else y + ch).toFloat()
        invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        mask.apply {
            reset(); fillType = Path.FillType.EVEN_ODD
            addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
            addRoundRect(hole, ui.dp(18).toFloat(), ui.dp(18).toFloat(), Path.Direction.CW)
        }
        paint.color = Color.argb(105, 0, 0, 0); paint.style = Paint.Style.FILL; canvas.drawPath(mask, paint)
        paint.color = ui.accent; paint.strokeWidth = ui.dp(2).toFloat(); paint.style = Paint.Style.STROKE
        canvas.drawRoundRect(hole, ui.dp(18).toFloat(), ui.dp(18).toFloat(), paint)
        paint.style = Paint.Style.FILL; paint.color = ui.surface
        if (arrowDirection != 0) canvas.drawPath(arrow.apply {
            reset(); moveTo(arrowX - ui.dp(10), arrowY); lineTo(arrowX, arrowY + arrowDirection * ui.dp(10)); lineTo(arrowX + ui.dp(10), arrowY); close()
        }, paint)
    }
    // Touching the highlighted control dismisses education; a second tap performs the real action.
    // This avoids accidental installs or other operations beneath a disappearing overlay.
}
