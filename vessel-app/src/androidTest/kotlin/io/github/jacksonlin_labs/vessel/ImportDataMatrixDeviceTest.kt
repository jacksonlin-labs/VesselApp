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
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.client.app.GuestAppSpec
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import io.github.jacksonlin_labs.vessel.pm.install.ImportStorage
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ImportDataMatrixDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val library by lazy { GuestLibrary(context) }
    private val session by lazy { ImportSession.get(context) }
    private val downloads = mutableListOf<Uri>()
    private val folders = mutableListOf<String>()
    private lateinit var work: File
    private var activity: LibraryActivity? = null
    private fun await(message: String, condition: () -> Boolean) {
        val until = SystemClock.uptimeMillis() + 45_000
        while (SystemClock.uptimeMillis() < until) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        File(context.filesDir, "r05-failure-ui.txt").writeText(nodes().joinToString("\n") { "${it.viewIdResourceName}|${it.text}|${it.contentDescription}" })
        fail(message)
    }
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText() }
    private fun nodes(n: AccessibilityNodeInfo? = inst.uiAutomation.rootInActiveWindow): List<AccessibilityNodeInfo> =
        if (n == null) emptyList() else listOf(n) + (0 until n.childCount).flatMap { nodes(n.getChild(it)) }
    private fun sysClick(text: String, last: Boolean = false) {
        fun matches() = nodes().filter { it.text?.toString() == text || it.contentDescription?.toString() == text }
        await("System control: $text") { matches().isNotEmpty() }
        var n: AccessibilityNodeInfo? = if (last) matches().last() else matches().first()
        while (n != null && !n.isClickable) n = n.parent
        assertTrue("Click $text", n?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
        SystemClock.sleep(300)
    }
    private fun downloadsRoot() {
        sysClick("Show roots"); sysClick("Downloads", last = true)
    }
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun find(text: String): View? {
        var result: View? = null
        inst.runOnMainSync { result = activity?.let { ProductUiDriver.find(it.window.decorView, text) } }
        return result
    }
    private fun click(text: String) {
        await("App control: $text") { find(text)?.let(ProductUiDriver::target)?.isEnabled == true }
        val v = ProductUiDriver.target(find(text)!!)!!; inst.runOnMainSync { v.performClick() }; inst.waitForIdleSync()
    }
    /** The add entry: the empty library's button, or the grid's add tile. */
    private fun add() {
        await("library loaded") { find("添加第一个应用") != null || find("添加应用") != null }
        click(if (find("添加第一个应用") != null) "添加第一个应用" else "添加应用")
    }
    private fun open() {
        activity?.let { inst.runOnMainSync { it.finish() } }
        activity = inst.startActivitySync(Intent(context, LibraryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as LibraryActivity
    }
    private fun fixture(name: String) = File(work, name).apply { inst.context.assets.open(name).use { from -> outputStream().use { from.copyTo(it) } } }
    private fun document(file: File, name: String = "R05-${UUID.randomUUID()}-${file.name}", mime: String = "application/octet-stream", folder: String = ""): Pair<Uri, String> {
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, mime); put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/$folder")
        })!!
        downloads += uri
        file.inputStream().use { input -> context.contentResolver.openOutputStream(uri)!!.use { input.copyTo(it) } }
        return uri to name
    }
    private fun shot(name: String) {
        inst.waitForIdleSync(); SystemClock.sleep(700)
        val bitmap = inst.uiAutomation.takeScreenshot()!!
        File(context.filesDir, "r05-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
    }
    @Before fun setup() {
        assumeTrue(context.packageName.endsWith(".validation"))
        L.setLanguage(context, "zh")
        context.getSharedPreferences("library", 0).edit().putBoolean("introduced", true).commit()
        assertTrue("requires clean isolated library", library.list().isEmpty())
        if (session.snapshot().length() != 0) session.cancel()
        work = File(context.cacheDir, "r05-${UUID.randomUUID()}").apply { mkdirs() }
    }
    @After fun cleanup() {
        activity?.let { inst.runOnMainSync { it.finish() } }
        library.list().forEach { library.uninstall(it) }
        if (!session.running && session.snapshot().length() != 0) session.cancel()
        downloads.forEach { context.contentResolver.delete(it, null, null) }
        folders.forEach { shell("rmdir /sdcard/Download/$it") }
        if (::work.isInitialized) work.deleteRecursively()
    }
    private fun splitFiles(archive: File, name: String) = library.selectedApks(library.expand(listOf(archive), File(work, name)))
    private fun ready(s: ImportSession = session) { await("import stopped") { !s.running } }
    private fun commit(s: ImportSession = session) {
        ready(s); assertEquals(s.snapshot().toString(), "review", s.snapshot().optString("phase")); assertTrue(s.snapshot().getBoolean("allowed"))
        s.commit(); ready(s); assertEquals(s.snapshot().toString(), "success", s.snapshot().optString("phase"))
    }
    private fun frame(g: GuestLibrary.Guest): String {
        val marker = File(work, "frame-${UUID.randomUUID()}")
        if (g.pkg.packageName.endsWith(".split")) {
            VActivityManager.install(context)
            val r = GuestRecord.fromBundle(VesselServer.packages { it.getByVuid(g.vuid.value) }!!)
            val intent = Intent(Intent.ACTION_MAIN).setClassName(g.pkg.packageName, g.pkg.components.first { it.isLauncher }.runnableClassName)
                .putExtra("vessel.test.marker", marker.path).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
            assertTrue(VActivityManager.startActivity(context, intent, g.vuid,
                GuestAppSpec.from(g.pkg, g.apk.path, g.abi, g.splits.map { it.path }).copy(codeRevision = r.codeRevision), r.env, g.userId))
        } else assertNull(library.launch(g, marker.path))
        await("first frame") { marker.exists() && (if (g.pkg.packageName.endsWith(".split")) marker.readText().startsWith("split:") else marker.length() > 0) }
        return marker.readText()
    }

    @Test fun four_file_formats_complete_the_system_picker_review_install_and_launch() {
        val single = fixture("test-guest.apk")
        val archive = fixture("test-guest-split.apks")
        val splits = splitFiles(archive, "expanded")
        val xapk = File(work, "fixture.xapk").apply {
            ZipOutputStream(outputStream()).use { zip -> splits.forEachIndexed { i, file ->
                zip.putNextEntry(ZipEntry("$i.apk")); file.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
            } }
        }
        for ((kind, inputs) in listOf("apk" to listOf(single), "splits" to splits, "apks" to listOf(archive), "xapk" to listOf(xapk))) {
            val folder = "R05-${UUID.randomUUID()}".also { folders += it }
            val docs = inputs.map { document(it, folder = "$folder/") }
            open(); add(); click("从安装包文件添加"); downloadsRoot(); sysClick(folder)
            if (docs.size == 1) sysClick(docs.single().second) else {
                sysClick("More options"); sysClick("Select all")
                await("all split files selected") { nodes().any { it.text?.toString() == "${docs.size} selected" } }
                shot("multi-select")
                await("picker confirmation") { nodes().any { it.text?.toString() in listOf("OPEN", "Open", "打开", "Select", "选择") } }
                sysClick(nodes().first { it.text?.toString() in listOf("OPEN", "Open", "打开", "Select", "选择") }.text.toString())
            }
            await("review $kind") { !session.running && find("添加副本") != null }
            assertEquals(docs.size, session.snapshot().getJSONArray("sources").length())
            shot("input-$kind"); click("添加副本"); ready()
            assertEquals(session.snapshot().toString(), "success", session.snapshot().optString("phase"))
            val g = library.list().single()
            val result = frame(g)
            if (kind != "apk") { assertTrue(result, result.contains("class=feature-code")); assertTrue(result, !result.contains("missing")); assertTrue(g.splits.isNotEmpty()) }
            library.uninstall(g); session.cancel()
            docs.forEach { context.contentResolver.delete(it.first, null, null); downloads.remove(it.first) }
            shell("rmdir /sdcard/Download/$folder")
        }
    }

    @Test fun malformed_missing_required_and_mixed_version_inputs_never_publish() {
        val corrupt = File(work, "broken.apk").apply { writeText("truncated ZIP") }
        val old = splitFiles(fixture("test-guest-split.apks"), "old")
        val next = splitFiles(fixture("test-guest-split-update.apks"), "new")
        val missingBase = old.drop(1)
        for (inputs in listOf(listOf(corrupt), missingBase, listOf(next.first()) + old.drop(1))) {
            session.start(inputs.map { it.path }, false); ready()
            assertEquals(session.snapshot().toString(), "failed", session.snapshot().optString("phase")); assertTrue(library.list().isEmpty())
            assertFalse(File(context.filesDir, "imports/${session.snapshot().getString("id")}").exists())
            session.cancel()
        }
        session.start(listOf(fixture("test-guest-required.apk").path), false); ready()
        assertEquals(session.snapshot().toString(), "review", session.snapshot().optString("phase"))
        assertFalse(session.snapshot().getBoolean("allowed")); assertTrue(session.snapshot().getString("reviewEn").contains("split", true))
        assertTrue(runCatching { session.commit() }.isFailure); assertTrue(library.list().isEmpty()); session.cancel()
        session.start(listOf(fixture("test-guest.apk").path), false); commit(); assertEquals(1, library.list().size)
    }

    @Test fun low_space_during_read_and_expansion_is_retryable_without_filling_the_device() {
        val apk = fixture("test-guest.apk"); val archive = fixture("test-guest-split.apks")
        for (input in listOf(apk, archive)) {
            var calls = 0
            var allow = false
            // For archives allow source copying, then fail while expanding an APK entry.
            val sourceWrites = (input.length() + 65535) / 65536
            val injected = ImportSession(context) { if (allow || (input == archive && ++calls <= sourceWrites)) Long.MAX_VALUE else ImportStorage.RESERVE_BYTES }
            injected.start(listOf(input.path), false); ready(injected)
            assertEquals("failed", injected.snapshot().optString("phase"))
            assertTrue(injected.snapshot().getString("error").contains("storage space"))
            assertTrue(library.list().isEmpty())
            assertFalse(File(context.filesDir, "imports/${injected.snapshot().getString("id")}").exists())
            allow = true; injected.prepare(); commit(injected)
            library.list().forEach { library.uninstall(it) }; injected.cancel()
        }
    }

    @Test fun revoked_document_permission_fails_read_and_recovers_after_reselect() {
        val uri = Uri.parse("content://${GuestTestSupport.GUEST_PACKAGE}.importsource/source.apk")
        fun grant(revoke: Boolean) {
            shell("am start -W -n ${GuestTestSupport.GUEST_PACKAGE}/.GuestMainActivity --es r05.grantTo ${context.packageName} --ez r05.revoke $revoke")
            await("permission grant/revoke") { (context.checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) == android.content.pm.PackageManager.PERMISSION_GRANTED) != revoke }
        }
        grant(false)
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertTrue(context.contentResolver.openInputStream(uri)!!.use { it.read() } >= 0)
        grant(true)
        assertTrue(runCatching { context.contentResolver.openInputStream(uri)!!.close() }.exceptionOrNull() is SecurityException)
        session.start(listOf(uri.toString()), true); ready()
        assertEquals(session.snapshot().toString(), "failed", session.snapshot().optString("phase")); assertTrue(library.list().isEmpty())
        open(); click("添加没有完成")
        await("actionable access error") { find("文件访问或系统授权不足。请重新选择来源，或检查系统设置后重试。") != null }
        shot("source-revoked")
        grant(false)
        context.contentResolver.openInputStream(uri)!!.close()
        val replacement = document(fixture("test-guest.apk"))
        click("重新选择文件"); downloadsRoot(); sysClick(replacement.second)
        await("replacement review") { !session.running && find("添加副本") != null }
        click("添加副本"); ready(); assertEquals("success", session.snapshot().optString("phase")); grant(true)
    }

    private fun sessionProbe(id: Int, seed: String? = null, pick: String? = null): JSONObject {
        val g = library.list().first { it.vuid.value == id }
        library.maintain(g, "stop")
        val marker = File(work, "session-${UUID.randomUUID()}")
        val r = GuestRecord.fromBundle(VesselServer.packages { it.getByVuid(id) }!!)
        val intent = Intent(Intent.ACTION_MAIN).setClassName(g.pkg.packageName, GuestTestSupport.GUEST_ACTIVITY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
            .putExtra("r05.marker", marker.path).putExtra("r05.seed", seed).putExtra("r05.pick", pick != null)
        VActivityManager.install(context)
        assertTrue(VActivityManager.startActivity(context, intent, g.vuid, GuestAppSpec.from(g.pkg, g.apk.path, g.abi, g.splits.map { it.path }).copy(codeRevision = r.codeRevision), VEnvironment(File(context.filesDir, "vessel")), g.userId))
        if (pick != null) { downloadsRoot(); sysClick(pick) }
        await("guest session result") { marker.exists() && marker.length() > 0 }
        val text = marker.readText(); assertFalse(text, text.startsWith("error:"))
        return JSONObject(text)
    }
    private fun assertAccount(result: JSONObject, account: String, version: Int, attachment: String = "") {
        assertEquals(result.toString(), version, result.getInt("version")); assertEquals(version, result.getInt("schema"))
        for (field in listOf("db", "prefs", "private", "external")) assertEquals("$field: $result", account, result.getString(field))
        assertEquals(account, if (result.isNull("local")) "" else result.getString("local"))
        assertEquals(if (account.isEmpty()) "" else "account=$account", result.getString("cookie"))
        assertEquals(attachment, result.getString("attachment"))
        if (version == 2 && account.isNotEmpty()) assertEquals(1, result.getInt("migrated"))
    }
    @Test fun real_webview_accounts_files_and_document_attachment_survive_cache_stop_and_upgrade_then_reset_separately() {
        val first = library.add(listOf(fixture("test-guest.apk")), UUID.randomUUID().toString(), "账号 A")
        val second = library.createInstance(library.list().single())
        val attachmentText = "R05 owned attachment ${UUID.randomUUID()}"
        val doc = document(File(work, "attachment.txt").apply { writeText(attachmentText) }, mime = "text/plain")
        assertAccount(sessionProbe(first.vuid, "account-a", doc.second), "account-a", 1, attachmentText)
        assertAccount(sessionProbe(second.vuid, "account-b"), "account-b", 1)
        library.maintain(library.list().first { it.vuid.value == first.vuid }, "cache")
        assertAccount(sessionProbe(first.vuid), "account-a", 1, attachmentText)
        assertAccount(sessionProbe(second.vuid), "account-b", 1)
        val next = fixture("test-guest-update.apk")
        session.start(listOf(next.path), false, GuestTestSupport.GUEST_PACKAGE); commit(); session.cancel()
        assertAccount(sessionProbe(first.vuid), "account-a", 2, attachmentText)
        assertAccount(sessionProbe(second.vuid), "account-b", 2)
        library.maintain(library.list().first { it.vuid.value == first.vuid }, "reset")
        assertAccount(sessionProbe(first.vuid), "", 2)
        assertAccount(sessionProbe(second.vuid), "account-b", 2)
        library.uninstall(library.list().first { it.vuid.value == first.vuid })
        assertAccount(sessionProbe(second.vuid), "account-b", 2)
    }

    @Test fun split_shared_update_runs_new_code_and_preserves_both_guest_written_accounts() {
        val old = splitFiles(fixture("test-guest-split.apks"), "old")
        library.add(old, UUID.randomUUID().toString(), "拆分 A")
        library.createInstance(library.list().single())
        val ids = library.list().map { it.vuid }
        val accounts = library.list().associate { g ->
            val result = frame(g); assertTrue(result, result.contains("version=1:account="))
            g.vuid to result.substringAfter(":account=")
        }
        assertEquals(2, accounts.values.toSet().size)
        session.start(listOf(fixture("test-guest-split-update.apks").path), false, library.list().first().pkg.packageName); commit(); session.cancel()
        assertEquals(ids.toSet(), library.list().map { it.vuid }.toSet())
        for (g in library.list()) {
            assertEquals(2L, g.pkg.versionCode)
            val value = frame(g); assertTrue(value, value.contains("version=2:account=${accounts.getValue(g.vuid)}")); assertTrue(value, value.contains("class=feature-code-v2:")); assertFalse(value, value.contains("missing"))
        }
    }

    @Test fun diagnostic_save_picker_cancel_and_actual_document_export() {
        open(); click("设置"); click("故障诊断"); click("生成并预览"); click("保存为文件")
        await("save picker") { nodes().any { it.className?.toString() == "android.widget.EditText" } }
        inst.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        await("cancel keeps preview") { inst.uiAutomation.rootInActiveWindow?.packageName?.toString() == context.packageName && nodes().any { it.text?.toString() == "保存为文件" } }; click("保存为文件")
        await("save name") { nodes().any { it.className?.toString() == "android.widget.EditText" } }
        downloadsRoot()
        val filename = "vessel-r05-${UUID.randomUUID()}.json"
        val edit = nodes().first { it.className?.toString() == "android.widget.EditText" }
        assertTrue(edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, filename) }))
        shot("diagnostic-save-picker")
        val save = nodes().first { it.text?.toString() in listOf("SAVE", "Save", "保存") }.text.toString()
        sysClick(save)
        await("export success") { nodes().any { it.text?.toString() == "诊断文件已保存。" } }
        val text = shell("cat /sdcard/Download/$filename")
        try { assertEquals(text, 1, JSONObject(text).getInt("schema")); assertFalse(text.contains(context.filesDir.path)); shot("diagnostic-saved") }
        finally { shell("rm /sdcard/Download/$filename") }
    }
}
