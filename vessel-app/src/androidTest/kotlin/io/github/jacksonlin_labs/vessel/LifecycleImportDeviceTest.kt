/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.os.SystemClock
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.core.env.InstanceStorage
import io.github.jacksonlin_labs.vessel.core.env.WebViewNamespace
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class LifecycleImportDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val library by lazy { GuestLibrary(context) }
    private lateinit var activity: LibraryActivity
    private fun await(message: String, test: () -> Boolean) {
        val until = SystemClock.uptimeMillis() + 30_000
        while (!test() && SystemClock.uptimeMillis() < until) SystemClock.sleep(100)
        if (!test()) {
            fun nodes(n: AccessibilityNodeInfo): String = "${n.packageName} | ${n.viewIdResourceName} | ${n.text} | ${n.contentDescription}\n" + (0 until n.childCount).mapNotNull { n.getChild(it) }.joinToString("") { nodes(it) }
            File(context.filesDir, "b2-failure-ui.txt").writeText(inst.uiAutomation.rootInActiveWindow?.let { nodes(it) }.orEmpty())
            shot("failure")
        }
        assertTrue(message, test())
    }
    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    private fun find(text: String, partial: Boolean = false): View? {
        var found: View? = null
        val read = { found = ProductUiDriver.find(activity.window.decorView, text, partial) }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) read() else inst.runOnMainSync(read)
        return found
    }
    private fun click(text: String, partial: Boolean = false) {
        await("missing enabled control: $text") { find(text, partial)?.let(ProductUiDriver::target)?.isEnabled == true }
        inst.runOnMainSync { ProductUiDriver.target(find(text, partial)!!)!!.performClick() }; inst.waitForIdleSync()
    }
    private fun systemNodes(n: AccessibilityNodeInfo? = inst.uiAutomation.rootInActiveWindow): List<AccessibilityNodeInfo> =
        if (n == null) emptyList() else listOf(n) + (0 until n.childCount).flatMap { systemNodes(n.getChild(it)) }
    private fun systemClick(text: String, last: Boolean = false) {
        // Package names carry zero-width break points so they wrap at dots; they are not visible text.
        fun matches() = systemNodes().filter { it.text?.toString()?.replace("​", "") == text || it.contentDescription?.toString() == text }
        await("missing system control: $text") { matches().isNotEmpty() }
        var clickable: AccessibilityNodeInfo? = if (last) matches().last() else matches().first()
        while (clickable != null && !clickable.isClickable) clickable = clickable.parent
        assertTrue(clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
    }
    private fun openLibrary() {
        activity = inst.startActivitySync(Intent(context.also { it.getSharedPreferences("library", 0).edit().putBoolean("introduced", true).commit() }, LibraryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as LibraryActivity
    }
    private fun shot(name: String) {
        inst.waitForIdleSync(); SystemClock.sleep(3_600)
        val bitmap = checkNotNull(inst.uiAutomation.takeScreenshot())
        File(context.filesDir, "b2-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
    }
    private fun record(guest: GuestLibrary.Guest) = GuestRecord.fromBundle(VesselServer.packages { it.getByVuid(guest.vuid.value) }!!)
    /** Touch-and-hold the instance in the grid, then Details in its sheet (a tap would open the app). */
    private fun enterDetail(name: String) {
        await("missing library icon $name") { find(name) != null }
        inst.runOnMainSync { assertTrue(ProductUiDriver.target(find(name)!!)!!.performLongClick()) }
        await("missing sheet") { ProductUiDriver.hasNode(inst, "副本详情") }
        assertTrue(ProductUiDriver.clickNode(inst, "副本详情"))
        await("missing detail") { find("副本详情") != null }
    }

    @Test fun document_picker_review_recreation_commit_and_second_import_are_complete() {
        assumeTrue(context.packageName.endsWith(".validation"))
        assertTrue(library.list().isEmpty())
        val session = ImportSession.get(context)
        if (session.snapshot().length() != 0) session.cancel()
        val filename = "Vessel-validation-${UUID.randomUUID()}.apk"
        val resolver = context.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/")
        }))
        inst.context.assets.open("test-guest.apk").use { input -> resolver.openOutputStream(uri)!!.use { input.copyTo(it) } }
        try {
            openLibrary(); click("添加第一个应用"); click("从安装包文件添加")
            systemClick("Show roots"); systemClick("Downloads", last = true)
            systemClick(filename) // actual system DocumentsUI selection
            await("review not ready: ${session.snapshot()}") { find("添加副本") != null }
            shot("import-review")
            inst.runOnMainSync { views(activity.window.decorView).filterIsInstance<EditText>().single().setText("文件导入") }
            // A new Activity sees the same review and selected name, without another copy/commit.
            inst.runOnMainSync { activity.finish() }; openLibrary(); click("等待确认添加", partial = true)
            assertEquals("文件导入", session.snapshot().getString("name"))
            click("添加副本")
            await("commit did not finish: ${session.snapshot()}") { find("「文件导入」已添加") != null }
            shot("import-success")
            val first = library.list().single(); assertEquals("文件导入", first.displayName)
            val id = session.snapshot().getString("id")
            assertEquals(first.vuid.value, library.add(listOf(first.apk), id, "文件导入").vuid)
            click("完成"); enterDetail("文件导入")
            shot("detail-actions")
            val newId = UUID.randomUUID().toString()
            val second = library.add(listOf(first.apk), newId, "第二副本")
            assertEquals(second, library.add(listOf(first.apk), newId, "第二副本"))
            assertEquals(2, library.list().size)
            assertTrue(second.env.dataDir(second.userId, second.packageName).listFiles()!!.isEmpty())
        } finally {
            if (::activity.isInitialized) inst.runOnMainSync { activity.finish() }
            library.list().forEach { library.uninstall(it) }
            if (!session.running && session.snapshot().length() != 0) session.cancel()
            resolver.delete(uri, null, null)
        }
    }

    @Test fun stop_cache_reset_and_pinned_shortcut_target_only_the_selected_instance() {
        assumeTrue(context.packageName.endsWith(".validation"))
        assertTrue(library.list().isEmpty())
        val apk = GuestTestSupport.extractGuestApk(context)
        val firstRecord = library.add(listOf(apk), UUID.randomUUID().toString(), "工作副本")
        library.add(listOf(apk), UUID.randomUUID().toString(), "生活副本")
        val first = library.list().first { it.vuid.value == firstRecord.vuid }
        val second = library.list().first { it.vuid != first.vuid }
        fun account(g: GuestLibrary.Guest) = record(g).let { File(it.env.dataDir(it.userId, it.packageName), "account") }
        fun web(g: GuestLibrary.Guest) = record(g).let { File(context.dataDir, "app_webview_${WebViewNamespace.suffix(it.env.dataDir(it.userId, it.packageName).path, it.packageName)}/session") }.apply { parentFile!!.mkdirs() }
        val webA = web(first); val webB = web(second)
        val storage = InstanceStorage(firstRecord.env, firstRecord.userId, firstRecord.packageName)
        try {
            account(first).writeText("a"); account(second).writeText("b"); webA.writeText("a"); webB.writeText("b")
            storage.cacheRoots.forEach { File(it, "temp").apply { parentFile!!.mkdirs(); writeText("cache") } }
            val marker = File(context.cacheDir, "b2-first-frame-${System.nanoTime()}")
            assertNull(library.launch(first, marker.path))
            await("guest did not launch") { marker.exists() }
            openLibrary(); enterDetail("工作副本"); click("结束运行"); systemClick("结束运行")
            await("stop incomplete") { VesselServer.activities { it.slotOf(first.vuid.value, first.pkg.packageName) } < 0 && library.list().first { it.vuid == first.vuid }.maintenance == null }
            assertEquals("a", account(first).readText()); assertEquals("a", webA.readText()); assertTrue(storage.cacheBytes() > 0)
            click("清理缓存"); systemClick("清理缓存")
            await("cache not cleared") { storage.cacheBytes() == 0L && record(first).available }
            assertEquals("a", account(first).readText()); assertEquals("a", webA.readText()); assertEquals("b", account(second).readText())
            click("重置副本"); shot("reset-confirmation"); systemClick("重置副本")
            await("reset incomplete") { !account(first).exists() && record(first).available }
            assertFalse(webA.exists()); assertEquals("b", webB.readText()); assertEquals("b", account(second).readText())
            assertTrue(first.apk.exists()); assertEquals("工作副本", record(first).displayName)
            val shortcuts = context.getSystemService(ShortcutManager::class.java)
            assertTrue("Pixel launcher should support pinning", shortcuts.isRequestPinShortcutSupported)
            click("添加到桌面")
            fun nodes(n: AccessibilityNodeInfo): List<AccessibilityNodeInfo> = listOf(n) + (0 until n.childCount).mapNotNull { n.getChild(it) }.flatMap { nodes(it) }
            fun confirm(): AccessibilityNodeInfo? = inst.uiAutomation.rootInActiveWindow?.let { nodes(it) }?.firstOrNull {
                it.text?.toString() in listOf("Add to home screen", "添加到主屏幕") || it.viewIdResourceName == "android:id/button1"
            }
            await("launcher confirmation missing") { confirm() != null }
            shot("shortcut-confirmation")
            val button = checkNotNull(confirm())
            var clickable: AccessibilityNodeInfo? = button
            while (clickable != null && !clickable.isClickable) clickable = clickable.parent
            assertTrue(clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
            await("shortcut not pinned") { shortcuts.pinnedShortcuts.any { it.id == InstanceShortcuts.id(first.vuid.value) } }
            library.updateProfile(first, "工作快捷")
            InstanceShortcuts.sync(context, library.list())
            val pinned = shortcuts.pinnedShortcuts.first { it.id == InstanceShortcuts.id(first.vuid.value) }
            assertEquals("工作快捷 · 1", pinned.shortLabel.toString())
            assertEquals(first.vuid.value, InstanceShortcuts.vuid(pinned.intent!!))
            context.startActivity(pinned.intent!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            await("shortcut did not launch selected instance") { VesselServer.activities { it.slotOf(first.vuid.value, first.pkg.packageName) } >= 0 }
            library.uninstall(first)
            assertFalse(shortcuts.pinnedShortcuts.first { it.id == pinned.id }.isEnabled)
            context.startActivity(pinned.intent!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            await("stale shortcut should explain removal") { inst.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("这个副本已移除")?.isNotEmpty() == true }
            assertEquals(-1, VesselServer.activities { it.slotOf(second.vuid.value, second.pkg.packageName) })
            assertEquals("b", account(second).readText())
        } finally {
            if (::activity.isInitialized) inst.runOnMainSync { activity.finish() }
            library.list().forEach { library.uninstall(it) }; apk.delete()
        }
    }

    @Test fun failed_and_cancelled_imports_do_not_publish_instances() {
        assumeTrue(context.packageName.endsWith(".validation"))
        assertTrue(library.list().isEmpty())
        val session = ImportSession.get(context)
        if (session.snapshot().length() != 0) session.cancel()
        val bad = File(context.cacheDir, "invalid-apk").apply { writeText("not an APK") }
        session.start(listOf(bad.path), false)
        await("invalid file did not fail") { !session.running && session.snapshot().optString("phase") == "failed" }
        assertTrue(library.list().isEmpty()); session.cancel()
        val apk = GuestTestSupport.extractGuestApk(context)
        session.start(listOf(apk.path), false); session.cancel()
        await("cancellation unfinished") { !session.running && session.snapshot().length() == 0 }
        assertTrue(library.list().isEmpty()); bad.delete(); apk.delete()
    }

    @Test fun phone_application_picker_search_review_and_cancel() {
        assumeTrue(context.packageName.endsWith(".validation"))
        assertTrue(library.list().isEmpty())
        assertNotNull(context.packageManager.getApplicationInfo(GuestTestSupport.GUEST_PACKAGE, 0))
        val session = ImportSession.get(context)
        assertEquals(0, session.snapshot().length())
        try {
            openLibrary(); click("添加第一个应用")
            // The phone's apps are listed on the add screen itself, searchable by name.
            await("phone app list missing") { find("Vessel Test Guest") != null }
            // A partial query, so the field's own text is not the label the tap below looks for.
            inst.runOnMainSync { views(activity.window.decorView).filterIsInstance<EditText>().single().setText("Test Guest") }
            await("search did not filter") { find("手机上的应用 · 1") != null }
            shot("phone-picker")
            click("Vessel Test Guest")
            await("phone review missing") { find("添加副本") != null && !session.running }
            assertEquals(GuestTestSupport.GUEST_PACKAGE, session.snapshot().getString("package"))
            click("取消")
            await("cancel did not return to library") { find("还没有副本") != null }
            assertEquals(0, session.snapshot().length()); assertTrue(library.list().isEmpty())
        } finally {
            if (::activity.isInitialized) inst.runOnMainSync { activity.finish() }
            if (!session.running && session.snapshot().length() != 0) session.cancel()
        }
    }
}
