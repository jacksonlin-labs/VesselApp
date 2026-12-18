/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File

/**
 * The R06 per-screen layout and accessibility checks (truncated or clipped text, controls cut off,
 * small or unlabeled targets, dialog buttons out of view), for whatever configuration the device
 * has. Each [audit] saves a screenshot and appends to `report.txt` in [out]; problems collect in
 * [findings]. Used by [AccessibilityLayoutDeviceTest] and [SystemSpaceUiDeviceTest].
 */
class LayoutAudit(private val inst: Instrumentation, private val out: File, private val narrowColumns: Boolean = false) {
    private val context = inst.targetContext
    private val density = context.resources.displayMetrics.density
    val findings = mutableListOf<String>()
    private var step = 0

    private fun dp(px: Int) = (px / density).toInt()
    private fun resumed(): Activity? = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun nodes(n: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (n == null) emptyList() else listOf(n) + (0 until n.childCount).flatMap { nodes(n.getChild(it)) }
    private fun windowNodes() = nodes(inst.uiAutomation.rootInActiveWindow)
    private fun dialogShowing(): Boolean { var focused = true; inst.runOnMainSync { focused = resumed()?.hasWindowFocus() != false }; return !focused }

    /** Audits the focused window (the activity or the dialog over it), saves a screenshot and the findings. */
    fun audit(name: String) {
        inst.waitForIdleSync(); SystemClock.sleep(700)
        val id = "%02d-%s".format(++step, name)
        val problems = mutableListOf<String>()
        val dialog = dialogShowing()
        if (!dialog) inst.runOnMainSync { problems += auditViews(resumed()!!) }
        problems += auditNodes(windowNodes(), dialog)
        inst.uiAutomation.takeScreenshot()?.let { bitmap ->
            File(out, "$id.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
        }
        findings += problems.map { "$id: $it" }
        File(out, "report.txt").appendText("$id ${if (problems.isEmpty()) "OK" else "${problems.size} issue(s)"}\n" + problems.joinToString("") { "  - $it\n" })
    }

    private fun auditViews(activity: Activity): List<String> {
        val problems = mutableListOf<String>()
        val window = Rect().also { activity.window.decorView.getWindowVisibleDisplayFrame(it) }
        for (v in views(activity.window.decorView).filter { it.isShown && it.width > 0 && it.height > 0 }) {
            val where = (v as? TextView)?.text?.toString()?.take(40)?.replace("\n", " ") ?: v.contentDescription ?: v.javaClass.simpleName
            if (v is EditText && v.text.isEmpty() && !v.hint.isNullOrEmpty() && v.layout != null) {
                // The hint is the field's spoken and visible label: it must fit in the field, wrapped if needed.
                val room = v.width - v.totalPaddingLeft - v.totalPaddingRight
                val hint = v.hint.toString()
                val wrapped = android.text.StaticLayout.Builder.obtain(hint, 0, hint.length, v.paint, room).setLineSpacing(v.lineSpacingExtra, v.lineSpacingMultiplier).build()
                val fits = if (v.isHorizontallyScrollable) v.paint.measureText(hint) <= room + 1 else wrapped.height <= v.height - v.compoundPaddingTop - v.compoundPaddingBottom + 2
                if (!fits) problems += "hint cut off (${wrapped.lineCount} lines, ${wrapped.height}px in ${v.height - v.compoundPaddingTop - v.compoundPaddingBottom}px, room ${room}px, scrolls=${v.isHorizontallyScrollable}): \"${hint.take(40)}\""
            }
            if (v is EditText && !v.contentDescription.isNullOrEmpty()) problems += "text field has a content description, so TalkBack reads it instead of the typed text: \"${v.contentDescription}\""
            if (v is ScrollView && v.height < window.height() * 0.4) problems += "scrolling area is only ${100 * v.height / window.height()}% of the window (${dp(v.height)}dp)"
            if (v is TextView && v !is EditText) v.layout?.let { layout ->
                if ((0 until layout.lineCount).any { layout.getEllipsisCount(it) > 0 }) problems += "text truncated with ellipsis: \"$where\""
                if (layout.height > v.height - v.compoundPaddingTop - v.compoundPaddingBottom + 2) problems += "text clipped vertically (${dp(layout.height)}dp in ${dp(v.height)}dp): \"$where\""
                val text = v.text
                for (line in 0 until layout.lineCount - 1) {
                    val end = layout.getLineEnd(line)
                    fun wordChar(c: Char) = c.isLetterOrDigit() && c.code < 0x2E80
                    if (end !in 1 until text.length || !wordChar(text[end - 1]) || !wordChar(text[end])) continue
                    var from = end - 1; while (from > 0 && wordChar(text[from - 1])) from--
                    var to = end; while (to < text.length && wordChar(text[to])) to++
                    // A word wider than the line (a hash, an identifier) has to break; one that fits must not.
                    if (v.paint.measureText(text, from, to) <= layout.width)
                        problems +="word split across lines at \"${text.substring(maxOf(0, end - 6), minOf(text.length, end + 6)).replace("\n", " ")}\": \"$where\""
                    // With [narrowColumns]: an ordinary word broken because something beside it squeezed its column.
                    else if (narrowColumns && layout.width < window.width() * 0.4)
                        problems += "word broken in a narrow column (${dp(layout.width)}dp) at \"${text.substring(maxOf(0, end - 6), minOf(text.length, end + 6)).replace("\n", " ")}\": \"$where\""
                }
            }
            val visible = Rect()
            if (v.getGlobalVisibleRect(visible) && generateSequence(v.parent) { it.parent }.none { it is HorizontalScrollView }) {
                if (visible.width() < v.width - 2 || visible.right > window.right + 2) problems += "cut off horizontally (${dp(visible.width())}dp of ${dp(v.width)}dp): \"$where\""
            }
            if (v.isClickable && (v.width < 48 * density - 1 || v.height < 48 * density - 1)) problems += "touch target ${dp(v.width)}x${dp(v.height)}dp: \"$where\""
            if (v.isClickable && v.contentDescription.isNullOrBlank() && (v as? EditText)?.hint.isNullOrBlank() && views(v).filterIsInstance<TextView>().all { it.text.isNullOrBlank() }) problems += "unlabeled control: ${v.javaClass.simpleName}"
        }
        return problems
    }

    private fun auditNodes(all: List<AccessibilityNodeInfo>, dialog: Boolean): List<String> {
        val problems = mutableListOf<String>()
        // The whole display: on API 33 and lower displayMetrics excludes the navigation bar, so a dialog
        // button drawn above the gesture handle but below that line would be reported as cut off.
        val screen = Rect(context.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds)
        for (n in all) {
            val bounds = Rect().also(n::getBoundsInScreen)
            val label = (n.text ?: n.contentDescription)?.toString()?.take(40)?.replace("\n", " ")
            // Node bounds are clipped to the visible area; the activity's own views are measured unclipped above.
            val clippedByScroller = generateSequence(n.parent) { it.parent }.firstOrNull { it.isScrollable }?.let { p -> Rect().also(p::getBoundsInScreen).let { pb -> bounds.top <= pb.top + 1 || bounds.bottom >= pb.bottom - 1 } } == true
            if (dialog && !clippedByScroller && n.isClickable && n.isVisibleToUser && (bounds.width() < 48 * density - 1 || bounds.height() < 48 * density - 1))
                problems += "node touch target ${dp(bounds.width())}x${dp(bounds.height())}dp: \"$label\""
            if ((n.isClickable || n.isFocusable) && label.isNullOrBlank() && nodes(n).drop(1).all { (it.text ?: it.contentDescription).isNullOrBlank() } && n.className != "android.widget.ScrollView")
                problems += "node without spoken label: ${n.className}"
            // An unused dialog button (no text, not shown) is in the tree on some versions; it is not a control.
            val unusedButton = label.isNullOrBlank() && !n.isVisibleToUser
            if (dialog && !unusedButton && n.viewIdResourceName?.startsWith("android:id/button") == true && (!n.isVisibleToUser || !screen.contains(bounds)))
                problems += "dialog button not fully visible: \"$label\""
            if (dialog && !label.isNullOrBlank() && !n.isVisibleToUser && generateSequence(n.parent) { it.parent }.none { it.isScrollable })
                problems += "dialog text hidden without a way to scroll: \"$label\""
        }
        return problems
    }

}
