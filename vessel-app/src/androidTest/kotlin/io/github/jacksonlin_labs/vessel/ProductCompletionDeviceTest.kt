/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.app.*
import android.content.Intent
import android.os.*
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.client.app.GuestRecords
import io.github.jacksonlin_labs.vessel.core.server.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class ProductCompletionDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val library by lazy { GuestLibrary(context) }
    private fun await(message: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 35_000
        while (!runCatching(condition).getOrDefault(false) && SystemClock.uptimeMillis() < end) SystemClock.sleep(100)
        assertTrue(message, condition())
    }
    private fun fixture() = GuestTestSupport.extractGuestApk(context)
    private fun clean() { library.list().forEach(library::uninstall) }
    private fun launch(record: GuestRecord, marker: File, mode: String = "post") {
        val ref = GuestRecords.refOf(record)!!
        VActivityManager.install(context)
        assertTrue(VActivityManager.startActivity(context, Intent().setClassName(record.packageName, GuestTestSupport.GUEST_ACTIVITY)
            .putExtra("notificationProbe", marker.path).putExtra("mode", mode)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK), ref.vuid, ref.spec, ref.env, ref.userId))
        await("probe ${marker.name}") { marker.exists() && marker.length() > 0 }
        assertFalse(marker.readText(), JSONObject(marker.readText()).has("error"))
    }
    private fun owner(notification: android.service.notification.StatusBarNotification, vuid: Int) =
        VesselServer.activities { it.notificationOriginal(vuid, notification.id) } != null
    @Test fun living_processes_notifications_and_delayed_actions_keep_their_instance_after_core_restart() {
        assertTrue(context.packageName.endsWith(".validation")); assertTrue(library.list().isEmpty())
        val nm = context.getSystemService(NotificationManager::class.java)
        val am = context.getSystemService(ActivityManager::class.java)
        val apk = fixture()
        try {
            val first = library.add(listOf(apk), UUID.randomUUID().toString(), "A")
            val second = GuestRecord.fromBundle(VesselServer.packages { it.createInstance(first.vuid, UUID.randomUUID().toString()) })
            val a = File(context.cacheDir, "identity-a-${System.nanoTime()}")
            val b = File(context.cacheDir, "identity-b-${System.nanoTime()}")
            launch(first, a); launch(second, b)
            assertEquals("shared", JSONObject(a.readText()).getString("channels"))
            assertEquals("group", JSONObject(b.readText()).getString("groups"))
            assertEquals("66", JSONObject(a.readText()).getString("active"))
            await("two separate notifications") { nm.activeNotifications.count { owner(it, first.vuid) || owner(it, second.vuid) } == 2 }
            val na = nm.activeNotifications.single { owner(it, first.vuid) }
            val nb = nm.activeNotifications.single { owner(it, second.vuid) }
            assertNotEquals(na.id, nb.id); assertNotEquals(na.notification.channelId, nb.notification.channelId)
            assertNotEquals(na.notification.contentIntent, nb.notification.contentIntent)
            val slotA = VesselServer.activities { it.slotOf(first.vuid, first.packageName) }
            val slotB = VesselServer.activities { it.slotOf(second.vuid, second.packageName) }
            val corePid = am.runningAppProcesses.single { it.processName == "${context.packageName}:core" }.pid
            Process.killProcess(corePid)
            await("core death") { am.runningAppProcesses.none { it.pid == corePid } }
            assertEquals(first.vuid, VesselServer.activities { it.identityOf(slotA) }!!.getInt("vuid"))
            assertEquals(second.vuid, VesselServer.activities { it.identityOf(slotB) }!!.getInt("vuid"))
            assertTrue(VesselServer.activities { it.runtimeState(first.vuid) }.getBoolean("running"))
            for ((record, marker, notification) in listOf(Triple(first, a, na), Triple(second, b, nb))) {
                inst.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                fun nodes(n: android.view.accessibility.AccessibilityNodeInfo?): List<android.view.accessibility.AccessibilityNodeInfo> = if (n == null) emptyList() else listOf(n) + (0 until n.childCount).flatMap { nodes(n.getChild(it)) }
                var target: android.view.accessibility.AccessibilityNodeInfo? = null
                await("notification shade row") { target = nodes(inst.uiAutomation.rootInActiveWindow).firstOrNull { it.text?.toString()?.contains(marker.name) == true }; target != null }
                var clickable = target
                while (clickable != null && !clickable.isClickable) clickable = clickable.parent
                assertTrue("tap notification", clickable?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true)
                await("notification click to original instance") { File("${marker.path}.click").exists() }
                assertTrue(File("${marker.path}.click").readText().endsWith(record.env.dataDir(record.userId, record.packageName).path))
                notification.notification.actions[0].actionIntent.send()
                await("service pending intent") { File("${marker.path}.service").exists() }
                notification.notification.actions[1].actionIntent.send()
                await("FGS pending intent") { File("${marker.path}.fgs").exists() }
                notification.notification.actions[2].actionIntent.send()
                await("broadcast pending intent") { File("${marker.path}.broadcast").exists() }
            }
            await("both foreground notifications coexist") { nm.activeNotifications.also { values -> File(context.filesDir, "r03-active.txt").writeText(values.joinToString("\n") { "${it.id} ${it.tag} ${it.notification.channelId} flags=${it.notification.flags}" }) }.count { it.notification.channelId.endsWith("vessel.test.fgs") && (owner(it, first.vuid) || owner(it, second.vuid)) } == 2 }
            val foregroundCore = am.runningAppProcesses.single { it.processName == "${context.packageName}:core" }.pid
            Process.killProcess(foregroundCore)
            await("core death with running services") { am.runningAppProcesses.none { it.pid == foregroundCore } }
            assertEquals(first.vuid, VesselServer.activities { it.serviceStubOf(slotA, 0) }!!.getInt("vuid"))
            assertEquals(second.vuid, VesselServer.activities { it.serviceStubOf(slotB, 0) }!!.getInt("vuid"))
            val delete = File(context.cacheDir, "identity-delete-${System.nanoTime()}")
            launch(first, delete, "delete")
            assertNull(nm.getNotificationChannel("vessel.v${first.vuid}:shared"))
            assertNotNull(nm.getNotificationChannel("vessel.v${second.vuid}:shared"))
            val cancel = File(context.cacheDir, "identity-cancel-${System.nanoTime()}")
            launch(first, cancel, "cancel")
            await("sibling notification survives cancelAll") { nm.activeNotifications.any { it.id == nb.id } && nm.activeNotifications.none { it.id == na.id } }
            library.maintain(library.list().single { it.vuid.value == first.vuid }, "stop")
            assertFalse(VesselServer.activities { it.runtimeState(first.vuid) }.getBoolean("running"))
            assertTrue(VesselServer.activities { it.runtimeState(second.vuid) }.getBoolean("running"))
            library.uninstall(library.list().single { it.vuid.value == first.vuid })
            File("${a.path}.click").delete(); na.notification.contentIntent.send(); SystemClock.sleep(1000)
            assertFalse("removed identity must not launch sibling", File("${a.path}.click").exists())
        } finally { clean(); apk.delete() }
    }

    @Test fun onboarding_language_and_settings_use_the_approved_native_ui() {
        assertTrue(context.packageName.endsWith(".validation"))
        context.getSharedPreferences("library", 0).edit().clear().commit()
        L.setLanguage(context, "zh")
        var activity = inst.startActivitySync(Intent(context, LibraryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as LibraryActivity
        fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
        fun find(value: String): View? { var result: View? = null; inst.runOnMainSync { result = ProductUiDriver.find(activity.window.decorView, value) }; return result }
        fun click(value: String) { await(value) { find(value) != null }; inst.runOnMainSync { findOnMain(activity, value).performClick() } }
        fun shot(name: String) { inst.waitForIdleSync(); SystemClock.sleep(700); val bitmap = inst.uiAutomation.takeScreenshot()!!; File(context.filesDir, "r04-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle() }
        try {
            await("welcome") { find("欢迎使用 Vessel") != null }; shot("welcome-zh"); click("开始使用")
            click("设置"); await("language") { find("语言 / Language") != null }; shot("settings-zh")
            inst.runOnMainSync { activity.finish() }; L.setLanguage(context, "en")
            activity = inst.startActivitySync(Intent(context, LibraryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as LibraryActivity
            click("Settings"); await("English settings") { find("Known limitations") != null }; shot("settings-en")
            assertNull(find("已知限制")); click("Diagnostics")
            await("feedback") { find("Report a problem") != null }; shot("diagnostics-en")
        } finally { inst.runOnMainSync { activity.finish() }; L.setLanguage(context, "zh") }
    }
    @Test fun recent_sort_actual_process_state_and_capacity_failure_are_visible() {
        assertTrue(context.packageName.endsWith(".validation")); assertTrue(library.list().isEmpty())
        L.setLanguage(context, "zh")
        context.getSharedPreferences("library", 0).edit().putBoolean("introduced", true).putBoolean("sortName", false).commit()
        val apk = fixture()
        var activity: LibraryActivity? = null
        try {
            val first = library.add(listOf(apk), UUID.randomUUID().toString(), "A-name")
            val second = GuestRecord.fromBundle(VesselServer.packages { it.createInstance(first.vuid, UUID.randomUUID().toString()) })
            library.updateProfile(library.list().single { it.vuid.value == second.vuid }, "Z-name")
            val unused = VesselServer.activities { it.runtimeState(second.vuid) }
            assertFalse(unused.getBoolean("running")); assertEquals(0L, unused.getLong("lastUsed"))
            assertNull(library.launch(library.list().single { it.vuid.value == second.vuid }))
            await("actual resumed state") { VesselServer.activities { it.runtimeState(second.vuid) }.let { it.getBoolean("running") && it.getLong("lastUsed") > 0 } }
            library.maintain(library.list().single { it.vuid.value == second.vuid }, "stop")
            assertFalse(VesselServer.activities { it.runtimeState(second.vuid) }.getBoolean("running"))
            activity = inst.startActivitySync(Intent(context, LibraryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as LibraryActivity
            fun texts(): List<String> {
                var result = emptyList<String>()
                fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
                inst.runOnMainSync { result = views(activity!!.window.decorView).filterIsInstance<TextView>().map { it.text.toString() } }
                return result
            }
            await("recent ordering") { texts().let { "Z-name" in it && it.indexOf("Z-name") < it.indexOf("A-name") } }
            inst.runOnMainSync { findOnMain(activity!!, "排序：最近使用").performClick() }
            await("sort menu") { ProductUiDriver.hasNode(inst, "按名称") }
            assertTrue(ProductUiDriver.clickNode(inst, "按名称"))
            await("name ordering") { texts().let { it.indexOf("A-name") < it.indexOf("Z-name") } }
            // Occupied reservations are not proof of a live process, and pinned capacity must fail clearly.
            for (n in 0..3) VesselServer.activities { service ->
                assertTrue(service.acquireSlot(first.vuid, "${first.packageName}:capacity$n")[0] >= 0)
                service.setPinned(first.vuid, "${first.packageName}:capacity$n", true)
            }
            assertFalse(VesselServer.activities { it.runtimeState(first.vuid) }.getBoolean("running"))
            // A tap on the grid opens the instance; with every slot pinned it fails, and says how to fix it.
            inst.runOnMainSync { findOnMain(activity!!, "A-name").performClick() }
            await("capacity guidance") { ProductUiDriver.hasNode(inst, "同时打开的副本太多了", partial = true) }
            await("failure marked on the icon") { "打开失败" in texts() }
            for (n in 0..3) VesselServer.activities { it.releaseSlot(first.vuid, "${first.packageName}:capacity$n") }
            assertTrue(ProductUiDriver.clickNode(inst, "再试一次"))
            await("retry really resumed") { VesselServer.activities { it.runtimeState(first.vuid) }.getLong("lastUsed") > 0 }
        } finally { activity?.let { a -> inst.runOnMainSync { a.finish() } }; clean(); apk.delete() }
    }

    @Test fun launch_without_resumed_activity_times_out_then_retry_succeeds() {
        assertTrue(context.packageName.endsWith(".validation")); assertTrue(library.list().isEmpty())
        L.setLanguage(context, "zh")
        context.getSharedPreferences("library", 0).edit().putBoolean("introduced", true).commit()
        val apk = fixture()
        var activity: LibraryActivity? = null
        try {
            val record = library.add(listOf(apk), UUID.randomUUID().toString(), "Timeout test")
            File(record.env.dataDir(record.userId, record.packageName), "files/finish-before-resume").apply { parentFile!!.mkdirs(); writeText("once") }
            activity = inst.startActivitySync(Intent(context, LibraryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as LibraryActivity
            fun has(value: String): Boolean { var result = false; inst.runOnMainSync { result = runCatching { findOnMain(activity!!, value) }.isSuccess }; return result }
            await("instance in the grid") { has("Timeout test") }
            inst.runOnMainSync { findOnMain(activity!!, "Timeout test").performClick() }
            await("timeout marked on the icon") { has("打开失败") }
            assertEquals(0L, VesselServer.activities { it.runtimeState(record.vuid) }.getLong("lastUsed"))
            // Tapping a failed instance explains the failure and offers the retry.
            inst.runOnMainSync { findOnMain(activity!!, "Timeout test").performClick() }
            await("failure sheet") { ProductUiDriver.hasNode(inst, "再试一次") }
            assertTrue(ProductUiDriver.clickNode(inst, "再试一次"))
            await("retry resumes an actual Activity") { VesselServer.activities { it.runtimeState(record.vuid) }.getLong("lastUsed") > 0 }
        } finally { activity?.let { a -> inst.runOnMainSync { a.finish() } }; clean(); apk.delete() }
    }

    /** The touch target for the control labelled [value] (its text or spoken label). */
    private fun findOnMain(activity: Activity, value: String): View =
        checkNotNull(ProductUiDriver.find(activity.window.decorView, value)?.let(ProductUiDriver::target)) { "no control: $value" }
}
