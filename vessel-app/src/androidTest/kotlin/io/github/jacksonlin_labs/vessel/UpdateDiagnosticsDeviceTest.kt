/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */
package io.github.jacksonlin_labs.vessel

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.core.env.*
import io.github.jacksonlin_labs.vessel.core.server.*
import io.github.jacksonlin_labs.vessel.pm.install.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class UpdateDiagnosticsDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val library by lazy { GuestLibrary(context) }
    private val pkg = GuestTestSupport.GUEST_PACKAGE
    private fun fixture(name: String) = File(context.cacheDir, name).apply {
        inst.context.assets.open(name).use { input -> outputStream().use { input.copyTo(it) } }
    }
    private fun await(message: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 40_000
        while (!condition() && SystemClock.uptimeMillis() < end) SystemClock.sleep(100)
        assertTrue(message, condition())
    }
    private fun records() = VesselServer.packages { it.getByPackage(pkg) }.map(GuestRecord::fromBundle)
    private fun clean() { records().forEach { r -> VesselServer.packages { it.remove(r.vuid) } } }
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun find(a: LibraryActivity, text: String, partial: Boolean = false): View? {
        var found: View? = null
        val read = { found = ProductUiDriver.find(a.window.decorView, text, partial) }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) read() else inst.runOnMainSync(read)
        return found
    }
    private fun click(a: LibraryActivity, text: String, partial: Boolean = false) {
        await(text) { find(a, text, partial)?.let(ProductUiDriver::target)?.isEnabled == true }
        inst.runOnMainSync { ProductUiDriver.target(find(a, text, partial)!!)!!.performClick() }; inst.waitForIdleSync()
    }
    private fun shot(name: String) {
        inst.waitForIdleSync(); SystemClock.sleep(1000)
        val bitmap = checkNotNull(inst.uiAutomation.takeScreenshot())
        File(context.filesDir, "b3-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
    }
    @Test fun shared_update_ui_keeps_both_accounts_and_rejects_wrong_signer_downgrade_and_tampering() {
        assumeTrue(context.packageName.endsWith(".validation"))
        assertTrue(records().isEmpty())
        val old = fixture("test-guest.apk"); val next = fixture("test-guest-update.apk"); val wrong = fixture("test-guest-wrong-signer.apk")
        val session = ImportSession.get(context)
        var activity: LibraryActivity? = null
        try {
            val first = library.add(listOf(old), UUID.randomUUID().toString(), "工作")
            VesselServer.packages { it.createInstance(first.vuid, UUID.randomUUID().toString()) }
            records().forEach { r -> File(r.env.dataDir(r.userId, pkg), "account").writeText("keep-${r.vuid}") }
            val marker = File(context.cacheDir, "before-update-frame-${UUID.randomUUID()}")
            assertNull(library.launch(library.list().first(), marker.path))
            await("old version did not launch") { marker.exists() }
            val signatureError = runCatching { library.previewUpdate(pkg, listOf(wrong)) }.exceptionOrNull()
            assertNotNull(signatureError); assertTrue(signatureError!!.message.orEmpty().contains("签名"))
            val bad = File(context.cacheDir, "corrupt.apk"); next.copyTo(bad, overwrite = true)
            java.io.RandomAccessFile(bad, "rw").use { it.seek(100); it.writeByte(0) }
            assertTrue(runCatching { ApkSignatures.verify(listOf(bad), android.os.Build.VERSION.SDK_INT) }.isFailure)
            if (session.snapshot().length() != 0) session.cancel()
            session.start(listOf(next.path), false, pkg)
            await("review: ${session.snapshot()}") { !session.running }
            assertEquals(session.snapshot().toString(), "review", session.snapshot().optString("phase"))
            assertTrue(session.snapshot().getString("review").contains("工作"))
            activity = inst.startActivitySync(Intent(context.also { it.getSharedPreferences("library", 0).edit().putBoolean("introduced", true).commit() }, LibraryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as LibraryActivity
            // The waiting update is a card on the home screen.
            click(activity, "的更新等待确认", partial = true)
            await("shared update review") { find(activity, "更新 2 个副本") != null }; shot("update-review")
            click(activity, "更新 2 个副本")
            await("update completion") { !session.running }
            assertEquals(session.snapshot().toString(), "success", session.snapshot().optString("phase"))
            await("success UI") { find(activity, "已更新到", partial = true) != null }; shot("update-success")
            val completed = session.snapshot()
            assertEquals(listOf(2L, 2L), library.list().map { it.pkg.versionCode })
            records().forEach { r -> assertEquals("keep-${r.vuid}", File(r.env.dataDir(r.userId, pkg), "account").readText()) }
            // Lost client response: copied sources may be gone, but replay is still successful.
            library.update(pkg, listOf(File("/does-not-exist")), completed.getString("id"), completed.getString("expected"))
            val lower = runCatching { library.previewUpdate(pkg, listOf(old)) }.exceptionOrNull()
            assertTrue(lower?.message.orEmpty().contains("降级"))
            val newMarker = File(context.cacheDir, "after-update-frame-${UUID.randomUUID()}")
            assertNull(library.launch(library.list().first(), newMarker.path))
            await("updated app did not launch") { newMarker.exists() }
            val updated = records().first()
            VesselServer.packages { it.remove(records().last().vuid) }
            val recreated = GuestRecord.fromBundle(VesselServer.packages { it.createInstance(updated.vuid, UUID.randomUUID().toString()) })
            assertEquals(updated.codeRevision, recreated.codeRevision)
            val cloneMarker = File(context.cacheDir, "updated-clone-frame-${UUID.randomUUID()}")
            assertNull(library.launch(library.list().first { it.vuid.value == recreated.vuid }, cloneMarker.path))
            await("new clone after update did not launch") { cloneMarker.exists() }
            session.cancel()
        } finally { activity?.let { inst.runOnMainSync { it.finish() } }; if (!session.running) session.cancel(); clean() }
    }

    @Test fun reset_and_remove_clean_never_rebound_legacy_webviews_but_keep_the_sibling() {
        assumeTrue(context.packageName.endsWith(".validation"))
        assertTrue(records().isEmpty())
        val first = library.add(listOf(fixture("test-guest.apk")), UUID.randomUUID().toString(), "新副本")
        val key = "$pkg:legacy-validation"
        val legacy = GuestRecord(VesselServer.packages { it.allocateVuid(key) }, key, pkg, 0, first.abi, first.envRoot, first.apkPath, badge = 2)
        InstanceStorage(legacy.env, 0, pkg).prepare()
        VesselServer.packages { it.putPackage(legacy.toBundle()) }
        val parsed = ArscApkParser().parse(File(first.apkPath))
        val processes = (listOf(pkg, parsed.applicationProcess ?: pkg) + parsed.components.map { it.processName ?: parsed.applicationProcess ?: pkg }).toSet()
        val sibling = File(context.dataDir, "app_webview_${WebViewNamespace.suffix(first.env.dataDir(first.userId, pkg).path, pkg)}").apply { mkdirs() }
        File(sibling, "cookie").writeText("sibling")
        fun legacyCookies() = processes.map { File(context.dataDir, WebViewStorage.legacyDirectory(it)).apply { mkdirs(); File(this, "cookie").writeText("old-login") } }
        try {
            val old = legacyCookies()
            VesselServer.packages { it.maintainInstance(legacy.vuid, "reset", UUID.randomUUID().toString()) }
            assertTrue(old.none { it.exists() }); assertEquals("sibling", File(sibling, "cookie").readText())
            val again = legacyCookies()
            VesselServer.packages { it.remove(legacy.vuid) }
            assertTrue(again.none { it.exists() }); assertEquals("sibling", File(sibling, "cookie").readText())
        } finally { clean() }
    }

    @Test fun notification_permission_channels_and_redacted_diagnostic_preview_export_work() {
        assumeTrue(context.packageName.endsWith(".validation"))
        fun shell(command: String) { inst.uiAutomation.executeShellCommand(command).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
        // Revoke before instrumentation starts: Android kills an already-running app on revocation.
        assertFalse("Revoke validation POST_NOTIFICATIONS before starting instrumentation", Diagnostics.notificationState(context).getBoolean("permission"))
        assertTrue(runCatching { Diagnostics.sendTest(context) }.isFailure)
        shell("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("validation-blocked", "Validation blocked", NotificationManager.IMPORTANCE_NONE))
        Diagnostics.sendTest(context)
        assertTrue(manager.activeNotifications.any { it.id == Diagnostics.TEST_ID })
        assertTrue(Diagnostics.notificationState(context).getInt("blockedChannels") >= 1)
        Diagnostics.record(context, "check", IllegalStateException("签名 secret-account /data/private token=secret"))
        val report = Diagnostics.report(context)
        assertFalse(report.contains("secret")); assertFalse(report.contains(context.filesDir.path)); assertFalse(report.contains(pkg))
        assertTrue(report.contains("signature"))
        val activity = inst.startActivitySync(Intent(context.also { it.getSharedPreferences("library", 0).edit().putBoolean("introduced", true).commit() }, LibraryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as LibraryActivity
        var exported: android.net.Uri? = null
        try {
            click(activity, "设置"); click(activity, "消息提醒检查"); shot("notification-status")
            inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            click(activity, "故障诊断"); shot("recent-events")
            click(activity, "生成并预览")
            await("export button") { find(activity, "保存为文件") != null }
            // Exercise the real ContentResolver export with an isolated test document destination.
            val values = android.content.ContentValues().apply { put(android.provider.MediaStore.Downloads.DISPLAY_NAME, "vessel-validation-${UUID.randomUUID()}.json"); put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/json") }
            exported = context.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
            inst.runOnMainSync { activity.exportDiagnostic(exported!!) }
            await("saved diagnostic") { runCatching { context.contentResolver.openInputStream(exported!!)!!.use { org.json.JSONObject(String(it.readBytes())).getInt("schema") == 1 } }.getOrDefault(false) }
            val saved = context.contentResolver.openInputStream(exported)!!.bufferedReader().use { it.readText() }
            assertEquals(1, org.json.JSONObject(saved).getInt("schema")); assertFalse(saved.contains("secret"))
        } finally {
            exported?.let { context.contentResolver.delete(it, null, null) }
            manager.cancel("vessel.diagnostics", Diagnostics.TEST_ID); manager.deleteNotificationChannel("validation-blocked")
            inst.runOnMainSync { activity.finish() }
        }
    }
}
