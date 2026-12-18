/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Instrumentation
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView

/**
 * Reaches the product UI the way a user does: by visible text or spoken label, pressing the touch
 * target that owns the text (a list row, a grid cell, a sheet action), and inside sheets, dialogs and
 * popup menus, which are windows of their own.
 */
internal object ProductUiDriver {
    fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun labels(v: View) = listOfNotNull((v as? TextView)?.text?.toString(), v.contentDescription?.toString())
    /** A shown view whose text or content description is [label] (or contains it, with [partial]). */
    fun find(root: View, label: String, partial: Boolean = false): View? =
        views(root).firstOrNull { v -> v.isShown && labels(v).any { if (partial) label in it else it == label } }
    /** What a tap on [view] reaches: the view itself or its nearest clickable ancestor. */
    fun target(view: View): View? = generateSequence(view) { it.parent as? View }.firstOrNull { it.isClickable }
    /** The texts of all shown text views, in layout order. */
    fun texts(root: View): List<String> = views(root).filter { it.isShown }.filterIsInstance<TextView>().map { it.text.toString() }

    fun nodes(n: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (n == null) emptyList() else listOf(n) + (0 until n.childCount).flatMap { nodes(n.getChild(it)) }
    /** Every node of every interactive window, top-most first (a sheet, dialog or popup before the page under it). */
    fun windowNodes(inst: Instrumentation): List<AccessibilityNodeInfo> {
        val automation = inst.uiAutomation
        automation.serviceInfo?.takeIf { it.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0 }?.let {
            it.flags = it.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = it
        }
        return automation.windows.flatMap { nodes(it.root) } + nodes(automation.rootInActiveWindow)
    }
    private fun label(n: AccessibilityNodeInfo) = listOfNotNull(n.text?.toString(), n.contentDescription?.toString())
    fun hasNode(inst: Instrumentation, label: String, partial: Boolean = false) =
        windowNodes(inst).any { n -> label(n).any { if (partial) label in it else it == label } }
    /** Clicks the node labelled [label] in any window, through its clickable owner. */
    fun clickNode(inst: Instrumentation, label: String): Boolean {
        var owner = windowNodes(inst).firstOrNull { label in label(it) }
        while (owner != null && !owner.isClickable) owner = owner.parent
        return owner?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }
}
