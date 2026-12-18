/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import io.github.jacksonlin_labs.vessel.ProductUi.Tone
import io.github.jacksonlin_labs.vessel.pm.install.*
import java.io.File

/** Uses the same complete APK-set and engine checks as the import review. */
class CapabilityActivity : Activity() {
    lateinit var display: CapabilityDisplay
        private set
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ui = ProductUi(this)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, ui.dp(24)) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(ui.background) }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = ui.dp(64); setPadding(ui.dp(8), ui.dp(8), ui.dp(8), 0)
            addView(ui.iconButton(R.drawable.ic_back, L.text("返回", "Back")) { finish() })
            addView(ui.label(L.text("兼容性", "Compatibility"), 18f, ui.ink, 500).apply { isAccessibilityHeading = true }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ui.dp(4) })
        })
        root.addView(ScrollView(this).apply { addView(column) }, LinearLayout.LayoutParams(-1, 0, 1f))
        title = L.text("兼容性", "Compatibility")
        column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(24), ui.dp(24), ui.dp(24), ui.dp(24))
            addView(ui.spinner(20), LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)).apply { marginEnd = ui.dp(12) })
            addView(ui.label(L.text("正在检查完整安装包和运行环境…", "Checking the complete APK set and runtime…"), 15f, ui.muted).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE })
        })
        Ui.applySystemBarInsets(root, 0); setContentView(root); Ui.matchSystemBarIcons(this)
        Thread {
            val paths = intent.getStringArrayListExtra(EXTRA_APK_PATHS)
                ?: arrayListOf(intent.getStringExtra(EXTRA_APK_PATH) ?: applicationInfo.sourceDir)
            val library = GuestLibrary(applicationContext)
            val check = library.classify(paths.map(::File), intent.getBooleanExtra(EXTRA_KNOWN_TO_DETECT, false))
            val classification = check.getOrNull()?.second ?: Classification(Verdict.REFUSED, AbiSelection.None,
                listOf("Could not parse the complete APK set."), emptyList(), false)
            val label = runCatching { library.previewLabel(paths.map(::File)) }.getOrNull()
            display = CapabilityPresentation.present(classification)
            runOnUiThread { if (!isDestroyed) show(ui, column, classification, label, paths.size - 1) }
        }.start()
    }

    private fun show(ui: ProductUi, column: LinearLayout, classification: Classification, label: String?, splits: Int) {
        column.removeAllViews()
        val status = display.status
        val details = display.details
        val tone = when (status) { CapabilityStatus.SUPPORTED -> Tone.SUCCESS; CapabilityStatus.REFUSED -> Tone.DANGER; else -> Tone.WARNING }
        val app = label ?: L.text("这个应用", "this app")
        column.addView(ui.banner(tone, if (tone == Tone.SUCCESS) R.drawable.ic_shield_check else if (tone == Tone.DANGER) R.drawable.ic_ban else R.drawable.ic_shield_alert,
            CapabilityText.title(status, details.size),
            when (status) {
                CapabilityStatus.SUPPORTED -> L.text("Vessel 检查了 $app 的安装包和这台手机，没有发现会限制使用的问题。", "Vessel checked $app's APKs and this phone and found nothing that limits it.")
                CapabilityStatus.REFUSED -> L.text("$app 不能在这台手机的副本里运行，原因见下方。", "$app can't run in an instance on this phone; see why below.")
                else -> L.text("Vessel 检查了 $app 的安装包和这台手机。下面的情况需要你留意，其他功能可以正常尝试。", "Vessel checked $app's APKs and this phone. Note the items below; everything else can be tried.")
            }).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }, inset(ui, top = 8, bottom = 24))
        if (details.isNotEmpty()) {
            column.addView(ui.sectionLabel(when (status) {
                CapabilityStatus.REFUSED -> L.text("无法运行的原因", "Why it can't run")
                CapabilityStatus.KNOWN_TO_DETECT -> L.text("需要注意", "Worth knowing")
                else -> L.text("用不了的功能", "What won't work")
            }))
            column.addView(ui.card().apply {
                details.forEachIndexed { index, line ->
                    if (index > 0) addView(ui.divider())
                    val feature = CapabilityText.feature(line)
                    addView(ui.row(if (feature != null) R.drawable.ic_widget else R.drawable.ic_alert, feature ?: L.text("说明", "Note"), CapabilityText.details(listOf(line)), ui.tint(tone)))
                }
            }, inset(ui, bottom = 24))
        }
        val device = GuestLibrary.deviceProfile()
        val abi = when (val selection = classification.abi) {
            is AbiSelection.Chosen -> selection.abi
            AbiSelection.None -> L.text("不含原生代码", "no native code")
            AbiSelection.Incompatible -> L.text("没有适合的版本", "no matching build")
        }
        val passed = status != CapabilityStatus.REFUSED
        column.addView(ui.sectionLabel(if (passed) L.text("已通过的检查", "Checks passed") else L.text("检查了什么", "What was checked")))
        column.addView(ui.card().apply {
            listOf(
                L.text("安装包 · 主包和 $splits 个拆分包", "APKs · base and $splits splits"),
                L.text("处理器 · ${device.supportedAbis.firstOrNull().orEmpty()}（应用：$abi）", "Processor · ${device.supportedAbis.firstOrNull().orEmpty()} (app: $abi)"),
                L.text("系统版本 · Android ${Build.VERSION.RELEASE}", "System · Android ${Build.VERSION.RELEASE}"),
                L.text("内存页大小 · ${device.pageSizeKb} KB", "Memory page size · ${device.pageSizeKb} KB"),
                L.text("Vessel 运行环境", "Vessel runtime"),
            ).forEachIndexed { index, value ->
                if (index > 0) addView(ui.divider())
                addView(ui.row(if (passed) R.drawable.ic_check_circle else R.drawable.ic_info, value, iconTint = if (passed) ui.success else ui.muted))
            }
        }, inset(ui, bottom = 20))
        column.addView(ui.label(L.text("这是对安装包的静态检查，不能保证每个功能都正常，消息推送也取决于应用自己的推送服务。检查于 ", "This is a static check of the APKs. It can't guarantee every feature works, and push messages also depend on the app's own push service. Checked at ") +
            java.text.DateFormat.getDateTimeInstance().format(java.util.Date()) + L.text("。", "."), 13f, ui.muted).apply { setPadding(ui.dp(32), 0, ui.dp(32), 0) })
    }
    private fun inset(ui: ProductUi, top: Int = 0, bottom: Int = 16) = LinearLayout.LayoutParams(-1, -2).apply { setMargins(ui.dp(16), ui.dp(top), ui.dp(16), ui.dp(bottom)) }

    companion object {
        const val EXTRA_APK_PATH = "vessel.capability.apk_path"
        const val EXTRA_APK_PATHS = "vessel.capability.apk_paths"
        const val EXTRA_KNOWN_TO_DETECT = "vessel.capability.known_to_detect"
    }
}
