/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.app.UiModeManager
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Exercises the visible home grid, long-press sheet and detail controls against actual persisted instances. */
@RunWith(AndroidJUnit4::class)
class ProductLibraryDeviceTest {
    @Test fun library_search_pin_and_create_second_instance_use_real_records() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        assumeTrue(context.packageName.endsWith(".validation"))
        val library = GuestLibrary(context)
        assertTrue("requires clean validation fixture", library.list().isEmpty())
        val mode = context.getSystemService(UiModeManager::class.java)
        mode.setApplicationNightMode(UiModeManager.MODE_NIGHT_NO)
        var activity = inst.startActivitySync(Intent(context.also { it.getSharedPreferences("library", 0).edit().putBoolean("introduced", true).commit() }, LibraryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as LibraryActivity
        fun views(view: View) = ProductUiDriver.views(view)
        fun find(text: String): View? {
            var result: View? = null
            val read = { result = ProductUiDriver.find(activity.window.decorView, text) }
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) read() else inst.runOnMainSync(read)
            return result
        }
        fun await(test: () -> Boolean) {
            val until = SystemClock.uptimeMillis() + 15_000
            while (!test() && SystemClock.uptimeMillis() < until) SystemClock.sleep(100)
            assertTrue("UI condition timed out", test())
        }
        fun click(text: String) { await { find(text)?.let(ProductUiDriver::target)?.isEnabled == true }; inst.runOnMainSync { assertTrue(ProductUiDriver.target(find(text)!!)!!.performClick()) }; inst.waitForIdleSync() }
        /** Touch-and-hold an instance in the grid, then pick [action] in its sheet. */
        fun sheet(name: String, action: String) {
            await { find(name) != null }
            inst.runOnMainSync { assertTrue(ProductUiDriver.target(find(name)!!)!!.performLongClick()) }
            await { ProductUiDriver.hasNode(inst, action) }
            assertTrue(ProductUiDriver.clickNode(inst, action)); inst.waitForIdleSync()
        }
        fun screenshot(name: String) {
            inst.waitForIdleSync(); SystemClock.sleep(300)
            val bitmap = checkNotNull(inst.uiAutomation.takeScreenshot())
            File(context.filesDir, "ui-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        fun restart() {
            inst.runOnMainSync { activity.finish() }
            activity = inst.startActivitySync(Intent(context.also { it.getSharedPreferences("library", 0).edit().putBoolean("introduced", true).commit() }, LibraryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as LibraryActivity
        }
        try {
            await { find("还没有副本") != null }; screenshot("empty")
            inst.runOnMainSync { activity.finish() }
            val apk = GuestTestSupport.extractGuestApk(context)
            assertTrue(library.install(apk) is io.github.jacksonlin_labs.vessel.pm.install.InstallResult.Installed)
            apk.delete()
            val first = library.list().single()
            library.updateProfile(first, "工作账号")
            restart()
            sheet("工作账号", "置顶")
            await { library.list().single().favorite }
            sheet("工作账号", "再创建一个副本")
            await { ProductUiDriver.hasNode(inst, "创建") }
            assertTrue(ProductUiDriver.clickNode(inst, "创建"))
            await { library.list().size == 2 }
            val second = library.list().first { it.vuid != first.vuid }
            library.updateProfile(second, "个人账号")
            // By name, 个人账号 sorts first; the pinned instance still leads the grid.
            context.getSharedPreferences("library", 0).edit().putBoolean("sortName", true).commit()
            restart()
            await { find("个人账号") != null }; screenshot("library")
            inst.runOnMainSync { ProductUiDriver.texts(activity.window.decorView).let { assertTrue(it.toString(), it.indexOf("工作账号") in 0 until it.indexOf("个人账号")) } }
            click("搜索副本")
            await { views(activity.window.decorView).filterIsInstance<EditText>().isNotEmpty() }
            inst.runOnMainSync { views(activity.window.decorView).filterIsInstance<EditText>().single().setText("个人") }
            assertNull(find("工作账号")); assertNotNull(find("个人账号"))
            click("退出搜索")
            await { find("工作账号") != null && views(activity.window.decorView).none { it is EditText } }
            sheet("工作账号", "副本详情")
            await { find("副本详情") != null }; screenshot("detail")
            mode.setApplicationNightMode(UiModeManager.MODE_NIGHT_YES)
            restart()
            await { find("个人账号") != null }; screenshot("dark")
            assertEquals("工作账号", library.list().first { it.vuid == first.vuid }.displayName)
        } finally {
            inst.runOnMainSync { activity.finish() }
            mode.setApplicationNightMode(UiModeManager.MODE_NIGHT_AUTO)
            context.getSharedPreferences("library", 0).edit().putBoolean("sortName", false).commit()
            library.list().forEach { library.uninstall(it) }
        }
    }
}
