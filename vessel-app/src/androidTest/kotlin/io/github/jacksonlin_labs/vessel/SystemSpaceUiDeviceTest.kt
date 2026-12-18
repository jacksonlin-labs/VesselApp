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
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.jacksonlin_labs.vessel.profile.SpaceAvailability
import io.github.jacksonlin_labs.vessel.profile.SpaceStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The system-space screens (docs/09 §10) under whatever font scale, width, theme and screen reader
 * the device has — the R06 standard for S16/S19. A work profile cannot be created from a test (the
 * system's setup is its own UI), so the driver prepares the device and names the stage:
 *
 *   `-e stage unset`  no system space: settings entry, manage page, the setup guide, the add list's
 *                     preinstalled section, the "where to put it" card with the system space greyed;
 *   `-e stage ready`  a system space exists and runs: putting a preinstalled app in, the done page,
 *                     the library cell and filter, instance details and its dialogs, the manage page
 *                     and its dialogs. Leaves the instance in the space.
 *
 * `-e lang en` audits English, `-e label <name>` names the report under files/r06/. The TalkBack test
 * runs only while TalkBack's touch exploration is on and the stage is `ready`.
 */
class SystemSpaceUiDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val english = args.getString("lang") == "en"
    private val stage = args.getString("stage")
    private val out = File(context.filesDir, "r06/${args.getString("label") ?: "space-${stage ?: "none"}"}")
    private val imports by lazy { ImportSession.get(context) }

    private fun t(zh: String, en: String) = if (english) en else zh
    private fun s(key: String, vararg a: Any) = SpaceStrings.format(key, english, *a)
    private fun sep() = t("，", ", ")

    private fun await(message: String, timeout: Long = 30_000, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeout
        while (!runCatching(condition).getOrDefault(false) && SystemClock.uptimeMillis() < end) SystemClock.sleep(150)
        assertTrue("$message\nvisible: ${runCatching { texts() }.getOrNull()}", runCatching(condition).getOrDefault(false))
    }
    private fun resumed(): Activity? = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()
    private fun current(): Activity? { var a: Activity? = null; inst.runOnMainSync { a = resumed() }; return a }
    private fun texts(): List<String> { var r = emptyList<String>(); inst.runOnMainSync { r = resumed()?.let { ProductUiDriver.texts(it.window.decorView) }.orEmpty() }; return r }
    private fun find(label: String, partial: Boolean = false): View? { var v: View? = null; inst.runOnMainSync { v = resumed()?.let { ProductUiDriver.find(it.window.decorView, label, partial) } }; return v }
    private fun has(label: String, partial: Boolean = false) = find(label, partial) != null
    private fun click(label: String, partial: Boolean = false, long: Boolean = false) {
        await("control $label") { find(label, partial)?.let(ProductUiDriver::target)?.isEnabled == true }
        inst.runOnMainSync { val v = ProductUiDriver.target(ProductUiDriver.find(resumed()!!.window.decorView, label, partial)!!)!!; assertTrue(if (long) v.performLongClick() else v.performClick()) }
        inst.waitForIdleSync(); SystemClock.sleep(400)
    }
    private fun dialogShowing(): Boolean { var focused = true; inst.runOnMainSync { focused = resumed()?.hasWindowFocus() != false }; return !focused }
    private fun dialogClick(label: String) {
        await("dialog $label") { ProductUiDriver.hasNode(inst, label) }
        assertTrue(ProductUiDriver.clickNode(inst, label))
        await("dialog closed") { !dialogShowing() }
    }
    private fun back() { inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); inst.waitForIdleSync(); SystemClock.sleep(400) }

    /** A preinstalled Google app with a launcher entry, other than [except]: the one-tap path's subject. */
    private fun preinstalled(except: Set<String> = emptySet()): ApplicationInfo = context.packageManager
        .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).map { it.activityInfo.applicationInfo }
        .filter { it.flags and ApplicationInfo.FLAG_SYSTEM != 0 && it.packageName.startsWith("com.google.android.") && it.packageName !in except + "com.android.vending" }
        .sortedBy { if (it.packageName == "com.google.android.youtube") 0 else 1 }.first()

    private fun startLibrary(): Activity {
        context.getSharedPreferences("library", 0).edit().putBoolean("introduced", true).putString("libraryFilter", "all").commit()
        L.setLanguage(context, if (english) "en" else "zh")
        return inst.startActivitySync(Intent(context, LibraryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }
    /** Starts a phone-app add of [app] and waits for its review page with the placement card. */
    private fun review(app: ApplicationInfo) {
        runCatching { imports.cancel() }
        await("library") { has(t("添加第一个应用", "Add your first app")) || has(t("添加应用", "Add app")) }
        if (has(t("添加第一个应用", "Add your first app"))) click(t("添加第一个应用", "Add your first app")) else click(t("添加应用", "Add app"))
        imports.start(GuestLibrary.installedApks(app).map { it.path }, false, null)
        await("review with placement", 180_000) { imports.snapshot().optString("phase") == "review" && has(s("placement_title")) }
    }

    @Test fun system_space_screens_pass_the_layout_audit() {
        assumeTrue(context.packageName.endsWith(".validation"))
        assumeTrue("run with -e stage unset|ready", stage in setOf("unset", "ready"))
        val present = SpaceAvailability.spaceUser(context) != null
        assertEquals("stage $stage does not match the device", stage == "ready", present)
        out.deleteRecursively(); out.mkdirs()
        File(out, "config.txt").writeText(context.resources.configuration.let { c ->
            "stage=$stage fontScale=${c.fontScale} widthDp=${c.screenWidthDp} densityDpi=${c.densityDpi} night=${c.isNightModeActive} lang=${if (english) "en" else "zh"} sdk=${android.os.Build.VERSION.SDK_INT} device=${android.os.Build.MODEL}\n"
        })
        val audit = LayoutAudit(inst, out, narrowColumns = true)
        var activity: Activity? = null
        try {
            activity = startLibrary()
            if (stage == "unset") {
                click(t("设置", "Settings"))
                await("settings entry") { has(s("manage_entry") + sep() + s("status_not_set_up")) }
                audit.audit("settings-entry")
                click(s("manage_entry") + sep() + s("status_not_set_up"))
                await("manage page") { has(s("manage_setup")) }
                audit.audit("space-not-set-up")
                click(s("manage_setup"))
                for ((page, key) in listOf("setup_1_title", "setup_2_title", "setup_3_title").withIndex()) {
                    await("setup page ${page + 1}") { has(s(key)) }
                    audit.audit("setup-${page + 1}")
                    if (page < 2) click(s("setup_next"))
                }
                assertTrue("the last page starts the system's setup", has(s("setup_start")))
                // Cancel returns to the library (the guide was opened from settings without an add to return to).
                click(t("取消", "Cancel"))
                await("library after cancel") { has(t("设置", "Settings")) }
                val app = preinstalled()
                review(app)
                audit.audit("review-system-needs-setup")
                assertTrue("the greyed system option offers setup", has(s("option_go_setup")))
                click(s("vessel_space"), partial = true)
                await("Vessel choice") { has(t("添加副本", "Add instance")) || has(t("选择其他应用", "Choose another app")) }
                audit.audit("review-vessel-choice")
                click(t("取消", "Cancel"))
                await("library after cancelling the add") { has(t("设置", "Settings")) }
                if (has(t("添加第一个应用", "Add your first app"))) click(t("添加第一个应用", "Add your first app")) else click(t("添加应用", "Add app"))
                await("add list with preinstalled apps") { texts().any { it.startsWith(s("add_preinstalled_section", "").substringBefore("·").trim()) } }
                audit.audit("add-preinstalled-section")
            } else {
                // One per configuration: an app the space does not hold yet.
                val app = preinstalled(except = io.github.jacksonlin_labs.vessel.profile.SpaceStore(context).rows().map { it.packageName }.toSet())
                review(app)
                audit.audit("review-system-ready")
                click(s("action_put_in_space"))
                await("done page", 60_000) { texts().any { it.contains(s("work_tab_hint")) && it != s("work_tab_hint") } }
                audit.audit("done-system")
                click(t("完成", "Done"))
                await("library with a system instance") { has(s("badge_system"), partial = true) }
                audit.audit("library-system")
                click(s("filter_label", s("filter_all")))  // the filter icon's spoken label
                await("filter menu") { ProductUiDriver.hasNode(inst, s("system_space")) && dialogShowing() }
                audit.audit("menu-filter")
                back()
                click(s("badge_system"), partial = true, long = true)
                await("instance details") { has(s("detail_remove")) }
                audit.audit("space-detail")
                click(t("重命名", "Rename"))
                await("rename dialog") { dialogShowing() }
                audit.audit("dialog-rename")
                dialogClick(t("取消", "Cancel"))
                click(s("detail_remove"))
                await("remove dialog") { dialogShowing() }
                audit.audit("dialog-remove")
                dialogClick(t("取消", "Cancel"))
                back()
                click(t("设置", "Settings"))
                click(s("manage_entry") + sep() + s("status_ready"))
                await("manage page") { has(s("manage_delete")) }
                audit.audit("space-manage")
                click(s("manage_faq")); await("faq") { dialogShowing() }; audit.audit("dialog-faq"); dialogClick(t("知道了", "OK"))
                click(s("manage_pause") + sep() + s("manage_pause_hint")); await("pause hint") { dialogShowing() }; audit.audit("dialog-pause"); dialogClick(t("知道了", "OK"))
                click(s("manage_delete")); await("delete dialog") { dialogShowing() }; audit.audit("dialog-delete")
                assertTrue("delete stays disabled until the word is typed", ProductUiDriver.windowNodes(inst).filter { it.text?.toString() == s("manage_delete") && it.className == "android.widget.Button" }.none { it.isEnabled })
                dialogClick(t("取消", "Cancel"))
            }
        } finally {
            runCatching { imports.cancel() }
            File(out, "findings.txt").writeText(audit.findings.joinToString("\n", postfix = "\n"))
            current()?.let { a -> inst.runOnMainSync { a.finish() } }
            activity?.let { a -> inst.runOnMainSync { a.finish() } }
        }
        assertTrue("system-space layout findings:\n" + audit.findings.joinToString("\n"), audit.findings.isEmpty())
    }

    @Test fun talkback_reads_the_system_space_controls() {
        assumeTrue(context.packageName.endsWith(".validation"))
        assumeTrue("enable TalkBack first (r06-talkback.py)", context.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled)
        assumeTrue("needs -e stage ready with a system-space instance", stage == "ready")
        val automation = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        fun nodes() = ProductUiDriver.windowNodes(inst)
        fun label(n: AccessibilityNodeInfo?) = n?.let { (it.contentDescription ?: it.text)?.toString() }
        fun focused() = automation.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        val log = StringBuilder()
        var activity: Activity? = null
        try {
            activity = startLibrary()
            // A system-space instance is one control, named with its space.
            await("system-space cell") { nodes().any { label(it)?.contains(sep() + s("badge_system")) == true && it.isClickable } }
            val cell = nodes().first { label(it)?.contains(sep() + s("badge_system")) == true && it.isClickable }
            assertTrue("tap and long-press are both named", cell.actionList.any { it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK && it.label != null })
            val name = label(cell)!!.substringBefore(sep())
            log.append("cell: ${label(cell)}\n")
            assertTrue(cell.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
            // The details page names the instance as its heading. Where the screen reader's focus lands is
            // recorded, not asserted: on this device app-requested focus moves were not honored in the
            // existing R06 pass either (baseline 332528a), so it is an observation here.
            await("detail heading present") { nodes().any { label(it) == name && it.isHeading } }
            SystemClock.sleep(1500)
            log.append("detail: heading present; focus on entry=\"${label(focused())}\" heading=${focused()?.isHeading}\n")
            val remove = nodes().first { label(it) == s("detail_remove") && it.isClickable }
            assertTrue("each action is one labelled control", listOf("detail_open", "detail_notifications", "detail_view_in_play").all { k -> nodes().any { label(it)?.startsWith(s(k)) == true && it.isClickable } })
            assertTrue(remove.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await("remove dialog") { dialogShowing() }
            log.append("remove dialog: focus=\"${label(focused())}\" buttons=${nodes().filter { it.className == "android.widget.Button" }.map { label(it) }}\n")
            assertTrue("the dialog's actions are labelled buttons", nodes().any { label(it) == t("取消", "Cancel") && it.isClickable } && nodes().any { label(it) == s("detail_remove") && it.className == "android.widget.Button" })
            assertTrue(nodes().first { label(it) == t("取消", "Cancel") && it.isClickable }.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await("dialog closed") { !dialogShowing() }
            SystemClock.sleep(1000)
            log.append("after dialog: focus=\"${label(focused())}\"\n")
            back()
            // The "where to put it" card reads as radio buttons with their state.
            val other = preinstalled(except = io.github.jacksonlin_labs.vessel.profile.SpaceStore(context).rows().map { it.packageName }.toSet())
            review(other)
            fun page() = ProductUiDriver.nodes(inst.uiAutomation.rootInActiveWindow)
            val radios = page().filter { it.className == "android.widget.RadioButton" && it.isCheckable }
            log.append("radios: ${radios.map { "${label(it)?.take(30)} checked=${it.isChecked}" }}\n")
            assertEquals("two options", 2, radios.size)
            assertEquals("one is chosen", 1, radios.count { it.isChecked })
            val unchecked = radios.first { !it.isChecked }
            val uncheckedLabel = label(unchecked)
            assertTrue(unchecked.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await("the other option is now chosen") { page().any { it.className == "android.widget.RadioButton" && label(it) == uncheckedLabel && it.isChecked } }
            log.append("after choice: ${page().filter { it.className == "android.widget.RadioButton" }.map { "${label(it)?.take(30)} checked=${it.isChecked}" }}\n")
        } finally {
            runCatching { imports.cancel() }
            out.mkdirs(); File(out, "talkback.txt").writeText(log.toString())
            current()?.let { a -> inst.runOnMainSync { a.finish() } }
            activity?.let { a -> inst.runOnMainSync { a.finish() } }
        }
    }
}
