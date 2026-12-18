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
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * R06 TalkBack pass. Runs only while a real screen reader has touch exploration on (the driver
 * enables TalkBack and restores the previous services). Focus moves through accessibility actions,
 * the same path TalkBack's own gestures use, so TalkBack draws and speaks the real focus; the
 * screenshots in files/r06/talkback/ show its focus frame. Data comes from LifecycleStateDeviceTest seed.
 */
class TalkBackFocusDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val automation: UiAutomation = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).apply {
        serviceInfo = serviceInfo.apply { flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
    }
    private val context = inst.targetContext
    private val out = File(context.filesDir, "r06/talkback").apply { deleteRecursively(); mkdirs() }
    private val log = StringBuilder()

    private fun await(message: String, timeout: Long = 15_000, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeout
        while (!runCatching(condition).getOrDefault(false) && SystemClock.uptimeMillis() < end) SystemClock.sleep(150)
        assertTrue("$message\nfocus=${runCatching { label(focused()) }.getOrNull()}\nvisible=${runCatching { all().mapNotNull(::label) }.getOrNull()}\n$log", runCatching(condition).getOrDefault(false))
    }
    private fun nodes(n: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (n == null) emptyList() else listOf(n) + (0 until n.childCount).flatMap { nodes(n.getChild(it)) }
    private fun all() = automation.windows.flatMap { nodes(it.root) }
    private fun label(n: AccessibilityNodeInfo?) = n?.let { (it.contentDescription ?: it.text)?.toString() }
    private fun focused() = automation.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
    private fun node(value: String) = all().first { label(it) == value }
    private fun current(): Activity? { var a: Activity? = null; inst.runOnMainSync { a = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull() }; return a }
    private fun step(name: String) {
        SystemClock.sleep(900)
        val f = focused()
        log.append("$name: focus=\"${label(f)}\" heading=${f?.isHeading} class=${f?.className}\n")
        automation.takeScreenshot()?.let { b -> File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; b.recycle() }
    }

    @Test fun talkback_focus_follows_screens_survives_redraws_and_reads_controls() {
        assumeTrue(context.packageName.endsWith(".validation"))
        assumeTrue("enable TalkBack first (r06-talkback.py)", context.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled)
        L.setLanguage(context, "zh")
        var activity: Activity? = null
        try {
            activity = inst.startActivitySync(Intent(context, LibraryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            // Each grid icon is one control, spoken with its name, app and instance number.
            await("library icons") { all().count { label(it)?.contains(" · 副本 ") == true } == 2 }
            // On entry TalkBack itself starts at the first heading (the app title); either heading is right.
            await("a heading focused on entry, not the whole screen") { focused()?.isHeading == true && label(focused()).let { it == "Vessel" || it?.startsWith("我的副本") == true } }
            step("01-library-heading")

            // Headings, the icon buttons' spoken labels and the search field's spoken label.
            val headings = all().filter { it.isHeading }.mapNotNull(::label)
            log.append("headings: $headings\n")
            assertTrue(headings.contains("Vessel") && headings.any { it.startsWith("我的副本") })
            assertTrue("settings is a labelled button", all().any { label(it) == "设置" && it.isClickable })
            assertTrue(node("搜索副本").performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await("search field") { all().any { it.className == "android.widget.EditText" } }
            val search = all().first { it.className == "android.widget.EditText" }
            assertNull("a text field must not hide what was typed behind a description", search.contentDescription)
            assertEquals("搜索副本名称或应用", search.hintText?.toString())
            assertTrue(search.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "生命") }))
            await("typed text exposed") { all().first { it.className == "android.widget.EditText" }.text?.toString() == "生命" }
            step("02-search-typed")
            assertTrue(node("退出搜索").performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await("search closed") { all().none { it.className == "android.widget.EditText" } && all().count { label(it)?.contains(" · 副本 ") == true } == 2 }

            // A same-screen redraw (library reload on resume) keeps TalkBack where the user was.
            val icon = all().first { label(it)?.contains(" · 副本 2") == true }
            val iconLabel = label(icon)
            assertTrue("tap and long-press are both named", icon.actionList.any { it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK && it.label != null })
            assertTrue(icon.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS))
            await("focus on second icon") { label(focused()) == iconLabel }
            inst.runOnMainSync { inst.callActivityOnPause(activity); inst.callActivityOnResume(activity) }
            SystemClock.sleep(2500)
            assertEquals("focus kept across the redraw", iconLabel, label(focused()))
            step("03-redraw-keeps-focus")

            // The long-press sheet (TalkBack: double-tap and hold), then a new screen moves focus to its title.
            assertTrue(all().first { label(it)?.startsWith("生命周期 A，") == true }.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
            await("sheet shown") { all().any { label(it) == "副本详情" && it.isClickable } }
            step("04-sheet")
            assertTrue(all().first { label(it) == "副本详情" && it.isClickable }.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await("detail heading focused") { label(focused()) == "生命周期 A" && focused()!!.isHeading }
            step("05-detail-heading")
            val clear = all().first { label(it)?.startsWith("清理缓存，") == true }
            val clearLabel = label(clear)
            clear.performAction(AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
            assertTrue(clear.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS))
            await("focus on clear cache") { label(focused()) == clearLabel }
            // Storage figures arrive asynchronously and redraw the page; reload once more to be sure.
            val detail = current()
            inst.runOnMainSync { inst.callActivityOnPause(detail); inst.callActivityOnResume(detail) }
            SystemClock.sleep(2500)
            assertEquals("focus kept across the detail redraw", clearLabel, label(focused()))
            step("06-detail-redraw-keeps-focus")

            // Dialogs take focus, and closing them returns to the page.
            assertTrue(all().first { label(it)?.startsWith("重置副本，") == true }.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await("dialog focused") { focused()?.window?.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && current()?.hasWindowFocus() == false && label(focused())?.startsWith("重置副本，") != true }
            step("07-reset-dialog")
            assertTrue(all().first { label(it) == "取消" && it.isClickable }.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await("dialog closed") { current()?.hasWindowFocus() == true }
            await("focus back where it was before the dialog") { label(focused()) == clearLabel }
            step("08-after-dialog")

            // Back (the key TalkBack's back gesture sends) returns to the home title.
            inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            await("home heading after Back") { label(focused()) == "Vessel" }
            step("09-back-to-library")
        } catch (e: Throwable) {
            step("zz-failure"); throw e
        } finally {
            File(out, "talkback.txt").writeText(log.toString())
            current()?.let { a -> inst.runOnMainSync { a.finish() } }
            activity?.let { a -> inst.runOnMainSync { a.finish() } }
        }
    }
}
