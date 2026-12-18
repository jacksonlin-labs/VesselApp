/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import java.util.concurrent.Executors

/** Stable vuid lookup only: stale shortcuts cannot launch a replacement with the same package. */
class ShortcutActivity : Activity() {
    private var dialog: AlertDialog? = null
    override fun onDestroy() { dialog?.dismiss(); super.onDestroy() }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!io.github.jacksonlin_labs.vessel.core.env.RuntimeMode.runsEngine(this)) return finish() // no instances on the space side
        val ui = ProductUi(this)
        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER; setBackgroundColor(ui.background)
            addView(ui.spinner(32))
            addView(ui.label(L.text("正在打开副本…", "Opening instance…"), 15f, ui.muted).apply { setPadding(0, ui.dp(16), 0, 0); accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE })
        }
        Ui.applySystemBarInsets(root, ui.dp(24)); setContentView(root); Ui.matchSystemBarIcons(this)
        val executor = Executors.newSingleThreadExecutor()
        executor.execute {
            val result = runCatching {
                val id = checkNotNull(InstanceShortcuts.vuid(intent)) { L.text("无效的快捷方式", "Invalid shortcut") }
                val library = GuestLibrary(applicationContext)
                val guest = checkNotNull(library.list().firstOrNull { it.vuid.value == id }) { L.text("这个副本已移除，请从应用库添加新的快捷方式。", "This instance was removed. Add a new shortcut from the library.") }
                library.launch(guest)
            }.getOrElse { it.message ?: L.text("暂时无法打开", "Cannot open right now") }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    if (result == null) finish() else dialog = AlertDialog.Builder(this).setMessage(result)
                        .setPositiveButton(L.text("打开应用库", "Open library")) { _, _ -> startActivity(Intent(this, LibraryActivity::class.java)); finish() }
                        .setNegativeButton(L.text("关闭", "Close")) { _, _ -> finish() }.setOnCancelListener { finish() }.show()
                }
            }
            executor.shutdown()
        }
    }
}
