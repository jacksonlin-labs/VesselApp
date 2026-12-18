/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.TextView

/** Small helpers shared by the host's developer screens (plain framework views, no dependencies). */
internal object Ui {

    fun dp(context: Context, value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    /**
     * Draws the screen under transparent system bars on every API level (API 35+ enforces it anyway;
     * below that the theme's tinted bars would frame the page), with dark icons on the light theme
     * and light icons on the dark one.
     */
    @Suppress("DEPRECATION")
    fun matchSystemBarIcons(activity: Activity) {
        activity.window.setDecorFitsSystemWindows(false)
        activity.window.statusBarColor = android.graphics.Color.TRANSPARENT
        activity.window.navigationBarColor = android.graphics.Color.TRANSPARENT
        activity.window.isNavigationBarContrastEnforced = false
        val night = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        activity.window.insetsController?.setSystemBarsAppearance(if (night) 0 else light, light)
    }

    /**
     * Pad [root] by the system bars and display cutout. The host targets API 36, so the platform
     * draws every window edge-to-edge; without this, content sits under the status bar.
     */
    fun applySystemBarInsets(root: View, extra: Int) {
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            // An edge-to-edge window is not resized for the keyboard: lift the content above it.
            val bottom = maxOf(bars.bottom, insets.getInsets(WindowInsets.Type.ime()).bottom)
            v.setPadding(bars.left + extra, bars.top + extra, bars.right + extra, bottom + extra)
            insets
        }
        root.requestApplyInsets()
    }

    fun title(context: Context, text: String) = TextView(context).apply {
        this.text = text
        textSize = 24f
        setPadding(0, 0, 0, dp(context, 4))
    }

    fun caption(context: Context, text: String) = TextView(context).apply {
        this.text = text
        textSize = 13f
        alpha = 0.75f
        setPadding(0, 0, 0, dp(context, 12))
    }
}
