/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.app.Activity
import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * R06 layout and accessibility audit: walks every product screen and dialog under whatever font
 * scale, density, theme and orientation the device currently has (the driver sets and restores
 * them), and records truncated or clipped text, controls cut off at the edge, small or unlabeled
 * targets, and state lost to redraws, rotation or Back. `-e label <name>` names the report and
 * screenshots under files/r06/; `-e lang en` audits the English UI; `-e rotate true` adds the
 * landscape pass.
 */
class AccessibilityLayoutDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val english = args.getString("lang") == "en"
    private val rotate = args.getString("rotate") == "true"
    private val out = File(context.filesDir, "r06/${args.getString("label") ?: "default"}")
    private val library by lazy { GuestLibrary(context) }
    private val imports by lazy { ImportSession.get(context) }
    private val findings get() = layout.findings
    private val density = context.resources.displayMetrics.density

    private fun t(zh: String, en: String) = if (english) en else zh
    private fun dp(px: Int) = (px / density).toInt()

    private fun await(message: String, timeout: Long = 25_000, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeout
        while (!runCatching(condition).getOrDefault(false) && SystemClock.uptimeMillis() < end) SystemClock.sleep(100)
        assertTrue("$message\nvisible: ${runCatching { texts() }.getOrNull()}", runCatching(condition).getOrDefault(false))
    }
    private fun resumed(): Activity? = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()
    private fun current(): Activity? {
        var activity: Activity? = null
        inst.runOnMainSync { activity = resumed() }
        return activity
    }
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun texts(): List<String> {
        var result = emptyList<String>()
        inst.runOnMainSync { result = resumed()?.let { a -> views(a.window.decorView).filter { it.isShown }.filterIsInstance<TextView>().map { it.text.toString() } }.orEmpty() }
        return result
    }
    private fun has(value: String) = value in texts()
    private fun found(value: String): Boolean { var result = false; inst.runOnMainSync { result = resumed()?.let { ProductUiDriver.find(it.window.decorView, value) } != null }; return result }
    /** Runs [block] on the touch target of the control whose text or spoken label is [value]. */
    private fun onView(value: String, block: (View) -> Unit) {
        await(value) { found(value) }
        inst.runOnMainSync { block(ProductUiDriver.target(ProductUiDriver.find(resumed()!!.window.decorView, value)!!)!!) }
        inst.waitForIdleSync()
    }
    private fun click(value: String) = onView(value) { it.performClick() }
    private fun scroller(): ScrollView? {
        var result: ScrollView? = null
        inst.runOnMainSync { result = resumed()?.let { a -> views(a.window.decorView).filterIsInstance<ScrollView>().firstOrNull() } }
        return result
    }
    private fun scrollY(): Int = scroller()?.scrollY ?: 0

    private fun nodes(n: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (n == null) emptyList() else listOf(n) + (0 until n.childCount).flatMap { nodes(n.getChild(it)) }
    private fun windowNodes() = nodes(inst.uiAutomation.rootInActiveWindow)
    private fun dialogShowing(): Boolean { var focused = true; inst.runOnMainSync { focused = resumed()?.hasWindowFocus() != false }; return !focused }
    /**
     * Windows top-most first (a dialog before the activity behind it, which may have its own "Back"),
     * then the active window: on API 32 the active window sometimes still names the activity.
     */
    private fun clickTargets(): List<AccessibilityNodeInfo> {
        val automation = inst.uiAutomation
        // getWindows() is empty unless the connection asks for interactive windows.
        automation.serviceInfo?.takeIf { it.flags and android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0 }?.let {
            it.flags = it.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = it
        }
        return automation.windows.flatMap { nodes(it.root) } + windowNodes()
    }
    private fun owner(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? { var o = n; while (o != null && !o.isClickable) o = o.parent; return o }
    /** Clicks [value] in the top window (a dialog, sheet or popup), through its clickable owner, and waits for it to close. */
    private fun dialogClick(value: String) {
        // Ignoring case: the AOSP Material dialog theme (emulator images) shows button text in capitals.
        fun target() = owner(clickTargets().firstOrNull { it.text?.toString().equals(value, ignoreCase = true) || it.contentDescription?.toString() == value })
        await("dialog $value") { target() != null }
        assertTrue(target()!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        await("dialog closed after $value") { !dialogShowing() }
    }
    /** Rotates and waits for the activity to be recreated, so later clicks never reach the old instance. */
    private fun rotateTo(rotation: Int) {
        val before = current()
        inst.uiAutomation.setRotation(rotation)
        await("recreated after rotation") { current().let { it != null && it !== before } }
        inst.waitForIdleSync(); SystemClock.sleep(500)
    }
    private fun back() { inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); inst.waitForIdleSync(); SystemClock.sleep(300) }

    /** The per-screen checks, shared with the system-space screens' audit ([LayoutAudit]). */
    private val layout by lazy { LayoutAudit(inst, out) }
    private fun audit(name: String) = layout.audit(name)

    private fun reset() {
        runCatching { imports.cancel() }
        library.list().forEach(library::uninstall)
        // The engine tests keep the same guest under their own root (GuestTestSupport.shared), and the
        // server refuses both importing it here and removing a foreign root: only a fresh install clears it.
        val foreign = VesselServer.packages { it.getByPackage(GuestTestSupport.GUEST_PACKAGE) }
            .map(GuestRecord::fromBundle).map { it.envRoot }.filter { it != File(context.filesDir, "vessel").absolutePath }
        check(foreign.isEmpty()) { "R06 needs a fresh install: an earlier test run holds the test guest under ${foreign.distinct()}" }
        context.getSharedPreferences("library", 0).edit().clear().commit()
        // A fresh device would otherwise cover each screen with the usage tips' overlay; their own
        // layout is audited by UsageTipsDeviceTest.
        context.getSharedPreferences("usage-tips", 0).edit().putBoolean("enabled", false).commit()
        L.setLanguage(context, if (english) "en" else "zh")
    }

    @Test fun every_screen_survives_large_text_narrow_width_dark_theme_rotation_and_back() {
        assertTrue(context.packageName.endsWith(".validation"))
        out.deleteRecursively(); out.mkdirs()
        File(out, "config.txt").writeText(context.resources.configuration.let { c ->
            "fontScale=${c.fontScale} widthDp=${c.screenWidthDp} heightDp=${c.screenHeightDp} densityDpi=${c.densityDpi} night=${c.isNightModeActive} lang=${if (english) "en" else "zh"} rotate=$rotate sdk=${android.os.Build.VERSION.SDK_INT} device=${android.os.Build.MODEL}\n"
        })
        reset()
        val apk = GuestTestSupport.extractGuestApk(context)
        val broken = File(context.cacheDir, "r06-broken.apk").apply { writeText("not an apk") }
        var start: Activity? = null
        try {
            start = inst.startActivitySync(Intent(context, LibraryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            await("welcome") { has(t("欢迎使用 Vessel", "Welcome to Vessel")) }
            audit("welcome")
            click(t("了解使用边界", "Learn the limits")); audit("dialog-limits"); dialogClick(t("知道了", "OK"))
            click(t("开始使用", "Get started"))
            await("empty library") { has(t("还没有副本", "No instances yet")) }
            audit("library-empty")

            click(t("添加第一个应用", "Add your first app"))
            // The phone's apps load on the add screen itself; a device with none eligible gets an explanation.
            await("add screen") { texts().any { it.startsWith(t("手机上的应用", "Apps on this phone")) || it == t("没有找到可添加的手机应用", "No phone apps to add") } }
            audit("add-source")
            imports.start(listOf(broken.path), false, null)
            await("import failure") { imports.snapshot().optString("phase") == "failed" && has(t("重试", "Retry")) }
            audit("import-failed")
            click(t("取消添加", "Cancel import"))
            await("library after cancel") { has(t("还没有副本", "No instances yet")) }
            click(t("添加第一个应用", "Add your first app"))
            imports.start(listOf(apk.path), false, null)
            await("import review") { imports.snapshot().optString("phase") == "review" && has(t("添加副本", "Add instance")) }
            audit("import-review")
            if (rotate) {
                rotateTo(UiAutomation.ROTATION_FREEZE_90)
                await("review after rotation") { has(t("添加副本", "Add instance")) }
                audit("import-review-landscape")
                rotateTo(UiAutomation.ROTATION_FREEZE_0)
                await("review back in portrait") { has(t("添加副本", "Add instance")) }
            }
            click(t("添加副本", "Add instance"))
            await("import success") { has(t("立即打开", "Open now")) }
            // The new instance is read back from the library, so Open now and Add to home screen work at once.
            await("open now enabled") { var enabled = false; inst.runOnMainSync { enabled = ProductUiDriver.find(resumed()!!.window.decorView, t("立即打开", "Open now"))?.let(ProductUiDriver::target)?.isEnabled == true }; enabled }
            audit("import-success")
            click(t("完成", "Done"))

            val first = library.list().single()
            library.updateProfile(first, name = t("工作账号（用于检查换行的较长副本名称）", "Work account with a fairly long instance name"), favorite = true)
            VesselServer.packages { it.createInstance(first.vuid.value, UUID.randomUUID().toString()) }
            val longName = library.list().first { it.favorite }.displayName
            // The second instance was created outside the UI; a fresh library reads it like a relaunch.
            start = inst.startActivitySync(Intent(context, LibraryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            await("library grid") { has(longName) && has(first.label.toString()) }
            audit("library-list")
            if (rotate) { rotateTo(UiAutomation.ROTATION_FREEZE_90); await("library after rotation") { has(longName) }; audit("library-landscape"); rotateTo(UiAutomation.ROTATION_FREEZE_0) }
            click(t("排序：最近使用", "Sort: Recently used")); await("sort menu") { dialogShowing() || clickTargets().any { it.text?.toString() == t("按名称", "By name") } }
            audit("menu-sort"); dialogClick(t("按名称", "By name"))
            await("name sort") { has(t("按名称", "By name")) }
            click(t("搜索副本", "Search instances"))
            await("search field") { var any = false; inst.runOnMainSync { any = views(resumed()!!.window.decorView).any { it is EditText } }; any }
            inst.runOnMainSync { views(resumed()!!.window.decorView).filterIsInstance<EditText>().first().setText("zzzz-no-match") }
            await("no match") { has(t("没有找到匹配的副本", "No matching instances")) }
            audit("library-no-match")
            inst.runOnMainSync { views(resumed()!!.window.decorView).filterIsInstance<EditText>().first().setText("") }
            click(t("退出搜索", "Close search"))

            // Touch and hold: the instance's sheet.
            onView(longName) { it.performLongClick() }
            await("sheet") { dialogShowing() }
            audit("sheet")
            dialogClick(t("副本详情", "Details"))
            await("details") { has(t("打开", "Open")) && has(t("删除副本", "Delete instance")) }
            await("storage figures") { !has(t("正在计算用量…", "Calculating storage…")) }
            await("network policy") { has(t("直连", "Direct")) }
            click(t("网络", "Network")); audit("dialog-network-policy")
            dialogClick(t("网络隔离", "Network isolation"))
            await("network isolation enabled") { VesselServer.net { it.policyOf(first.vuid.value) } == 1 }
            await("network policy redrawn") { has(t("网络隔离", "Network isolation")) }
            audit("detail")
            scroller()?.let { v -> inst.runOnMainSync { v.fullScroll(View.FOCUS_DOWN) } }; inst.waitForIdleSync(); SystemClock.sleep(300)
            audit("detail-bottom")
            val bottom = scrollY()
            // An action redraws the page (here: unpinning, from the switch further up); the position stays.
            click(t("在首页置顶", "Pin to the top"))
            await("unpin saved") { library.list().none { it.favorite } }
            inst.waitForIdleSync(); SystemClock.sleep(1500)
            if (bottom > 0 && scrollY() == 0) findings += "detail: scroll position reset to top after an action redraws the page"
            File(out, "report.txt").appendText("redraw scroll: before=$bottom after=${scrollY()}\n")
            if (rotate) {
                scroller()?.let { v -> inst.runOnMainSync { v.fullScroll(View.FOCUS_DOWN) } }; inst.waitForIdleSync()
                rotateTo(UiAutomation.ROTATION_FREEZE_90)
                await("details after rotation") { has(longName) && has(t("打开", "Open")) }
                SystemClock.sleep(500)
                if (scrollY() == 0) findings += "detail: scroll position lost on rotation"
                File(out, "report.txt").appendText("rotation scroll after=${scrollY()}\n")
                audit("detail-landscape")
                rotateTo(UiAutomation.ROTATION_FREEZE_0)
                await("details back in portrait") { has(t("打开", "Open")) }
            }
            click(t("重命名", "Rename")); audit("dialog-rename"); dialogClick(t("取消", "Cancel"))
            click(t("结束运行", "End run")); audit("dialog-stop"); dialogClick(t("取消", "Cancel"))
            click(t("清理缓存", "Clear cache")); audit("dialog-cache"); dialogClick(t("取消", "Cancel"))
            click(t("重置副本", "Reset instance")); audit("dialog-reset"); dialogClick(t("取消", "Cancel"))
            click(t("删除副本", "Delete instance")); audit("dialog-delete"); dialogClick(t("取消", "Cancel"))
            click(t("可以使用", "Ready to use"))
            await("compatibility result") { has(t("已通过的检查", "Checks passed")) }
            audit("compatibility")
            back()
            await("details after compatibility") { has(t("更新应用", "Update app")) }
            click(t("更新应用", "Update app"))
            await("update source") { has(t("从安装包文件更新", "Update from an APK file")) }
            audit("update-source")
            imports.start(listOf(apk.path), false, first.pkg.packageName)
            await("update review") { imports.snapshot().optString("phase").let { it == "review" || it == "failed" } && !has(t("正在检查安装包", "Checking APKs")) }
            audit("update-${imports.snapshot().optString("phase")}")
            if (rotate) {
                rotateTo(UiAutomation.ROTATION_FREEZE_90)
                await("update after rotation") { has(t("更新应用", "Update app")) }
                audit("update-landscape")
                rotateTo(UiAutomation.ROTATION_FREEZE_0)
            }
            back()
            await("library after back from update") { texts().any { it.startsWith(t("我的副本", "My instances")) } }
            runCatching { imports.cancel() }

            click(t("设置", "Settings")); await("settings") { has(t("已知限制", "Known limitations")) }
            audit("settings")
            if (rotate) { rotateTo(UiAutomation.ROTATION_FREEZE_90); await("settings after rotation") { has(t("已知限制", "Known limitations")) }; audit("settings-landscape"); rotateTo(UiAutomation.ROTATION_FREEZE_0) }
            scroller()?.let { v -> inst.runOnMainSync { v.fullScroll(View.FOCUS_DOWN) } }; audit("settings-bottom")
            click("语言 / Language"); audit("dialog-language"); dialogClick(t("返回", "Back"))
            click(t("已知限制", "Known limitations")); audit("dialog-limitations"); dialogClick(t("知道了", "OK"))
            click(t("常见问题", "Troubleshooting")); audit("dialog-troubleshooting"); dialogClick(t("知道了", "OK"))
            click(t("更新说明", "What's new")); audit("dialog-whats-new"); dialogClick(t("知道了", "OK"))
            click(t("开源许可", "Open source licenses")); await("licenses") { dialogShowing() }; audit("dialog-licenses"); dialogClick(t("知道了", "OK"))
            for (exit in listOf(NetworkSettings.Exit.App(first.vuid.value, 7890, false), NetworkSettings.Exit.Address("http", "127.0.0.1", 8080))) {
                assertTrue("exit Bundle round trip", NetworkSettings.fromBundle(NetworkSettings.toBundle(exit)) == exit)
            }
            assertTrue("no exit Bundle round trip", NetworkSettings.fromBundle(NetworkSettings.toBundle(null)) == null)
            click(t("网络隔离", "Network isolation"))
            await("network settings loaded") { has(t("测试出口", "Test exit")) }
            audit("network")
            assertTrue("isolated instance is listed", has(longName))
            click(t("网络出口", "Network exit")); audit("dialog-network-exit")
            dialogClick(t("自定义出口地址", "Custom exit address"))
            click(t("出口地址类型", "Exit address type")); audit("dialog-network-type"); dialogClick("HTTP")
            inst.runOnMainSync {
                views(resumed()!!.window.decorView).filterIsInstance<EditText>().single { it.hint == t("主机", "Host") }.setText("127.0.0.1")
                views(resumed()!!.window.decorView).filterIsInstance<EditText>().single { it.hint == t("端口（1–65535）", "Port (1–65535)") }.setText("1")
            }
            audit("network-address")
            if (rotate) {
                rotateTo(UiAutomation.ROTATION_FREEZE_90)
                await("network draft after rotation") { has("127.0.0.1") && has("1") && has("HTTP") }
                audit("network-landscape")
                rotateTo(UiAutomation.ROTATION_FREEZE_0)
            }
            click(t("保存", "Save"))
            await("network exit saved") { VesselServer.net { it.egress()?.getInt("port") } == 1 }
            await("saved exit ready to test") {
                var enabled = false
                inst.runOnMainSync { enabled = ProductUiDriver.find(resumed()!!.window.decorView, t("测试出口", "Test exit"))?.isEnabled == true }
                enabled
            }
            click(t("测试出口", "Test exit"))
            await("exit probe finished") { has(t("出口无法连接", "Exit can't be reached")) }
            audit("network-test-result")
            click(t("网络出口", "Network exit")); dialogClick(t("无", "None")); click(t("保存", "Save"))
            await("network exit cleared") { VesselServer.net { it.egress() } == null }
            back(); await("Back from network returns to Settings") { has(t("已知限制", "Known limitations")) }
            click(t("消息提醒检查", "Message alerts check")); await("alerts check") { has(t("发一条测试通知", "Send a test notification")) }
            audit("notify")
            if (rotate) { rotateTo(UiAutomation.ROTATION_FREEZE_90); await("alerts after rotation") { has(t("发一条测试通知", "Send a test notification")) }; audit("notify-landscape"); rotateTo(UiAutomation.ROTATION_FREEZE_0) }
            back(); await("Back from the alerts check returns to Settings") { has(t("已知限制", "Known limitations")) }
            click(t("故障诊断", "Diagnostics"))
            await("diagnostics") { has(t("生成并预览", "Preview")) }
            audit("diagnostics")
            click(t("反馈问题", "Report a problem")); audit("dialog-feedback"); dialogClick(t("取消", "Cancel"))
            click(t("生成并预览", "Preview"))
            await("diagnostic preview") { has(t("保存为文件", "Save as file")) }
            audit("diagnostics-preview")
            if (rotate) {
                rotateTo(UiAutomation.ROTATION_FREEZE_90)
                await("preview after rotation") { has(t("保存为文件", "Save as file")) }
                audit("diagnostics-landscape")
                rotateTo(UiAutomation.ROTATION_FREEZE_0)
                await("preview back in portrait") { has(t("保存为文件", "Save as file")) }
            }
            back(); await("Back from diagnostics returns to Settings") { has(t("已知限制", "Known limitations")) }
            click(t("使用引导", "Getting started")); await("guide again") { has(t("开始使用", "Get started")) }
            back(); await("Back from the reopened guide returns to Settings") { has(t("已知限制", "Known limitations")) }
            back(); await("library from settings") { texts().any { it.startsWith(t("我的副本", "My instances")) } }

            val shortcut = Intent(context, ShortcutActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            inst.startActivitySync(shortcut)
            await("invalid shortcut message") { dialogShowing() }
            audit("shortcut-invalid")
            val close = windowNodes().first { it.viewIdResourceName == "android:id/button2" }
            if (!close.text?.toString().equals(t("关闭", "Close"), ignoreCase = true)) findings += "shortcut-invalid: dismiss button reads \"${close.text}\""
            assertTrue(close.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await("shortcut closed") { current() !is ShortcutActivity }

            val library = current()
            back()
            await("Back on the library leaves the app") { current() !== library }
        } finally {
            if (rotate) { inst.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0); inst.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE) }
            current()?.let { a -> inst.runOnMainSync { a.finish() } }
            start?.let { a -> inst.runOnMainSync { a.finish() } }
            reset(); L.setLanguage(context, "zh"); apk.delete(); broken.delete()
            File(out, "findings.txt").writeText(findings.joinToString("\n", postfix = "\n"))
        }
        assertTrue("R06 findings:\n" + findings.joinToString("\n"), findings.isEmpty())
    }
}
