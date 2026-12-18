/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */
package io.github.jacksonlin_labs.vessel

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import io.github.jacksonlin_labs.vessel.client.bootstrap.EngineHealth
import io.github.jacksonlin_labs.vessel.core.env.DiagnosticEvents
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import io.github.jacksonlin_labs.vessel.profile.SpaceClient
import io.github.jacksonlin_labs.vessel.profile.SpaceDiagnostics
import io.github.jacksonlin_labs.vessel.profile.SpaceProtocol
import io.github.jacksonlin_labs.vessel.profile.SpaceStore
import io.github.jacksonlin_labs.vessel.profile.SpaceSync
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal object Diagnostics {
    const val CHANNEL = "vessel.diagnostics"
    const val TEST_ID = 47021
    private fun events(context: Context) = DiagnosticEvents(File(context.filesDir, "diagnostic-events"))
    fun record(context: Context, operation: String, error: Throwable?) {
        runCatching { events(context).record(operation, error?.let(DiagnosticEvents::failure) ?: "ok") }
    }
    /**
     * A system-space operation's outcome: null = ok, else a relay or result code (docs/09 §10
     * diagnostics). Codes are fixed machine words, never system messages or account details.
     */
    fun recordSpace(context: Context, operation: String, code: String?) {
        runCatching { events(context).record(operation, code?.takeIf { it.matches(SPACE_CODE) }?.let { "space_$it" } ?: if (code == null) "ok" else "space_failed") }
    }
    private val SPACE_CODE = Regex("[a-z_]{1,32}")
    /** One recorded operation as the diagnostics page lists it, newest first. */
    class Entry(val time: Long, val operation: String, val result: String, val ok: Boolean)
    fun entries(context: Context): List<Entry> = events(context).read().map {
        val op = mapOf("add" to L.text("添加副本", "Add instance"), "update" to L.text("更新应用", "Update app"), "check" to L.text("检查安装包", "Check APKs"), "stop" to L.text("结束运行", "End run"),
            "cache" to L.text("清理缓存", "Clear cache"), "reset" to L.text("重置副本", "Reset instance"), "remove" to L.text("删除副本", "Delete instance"), "launch" to L.text("打开副本", "Open instance"),
            "profile" to L.text("修改副本", "Edit instance"), "notification" to L.text("测试通知", "Test notification"), "host_crash" to L.text("界面进程异常", "UI process exception"), "guest_crash" to L.text("副本进程异常", "Instance process exception"), "server_crash" to L.text("服务进程异常", "Core service exception"),
            "spaceSetup" to L.space("manage_setup"), "spaceAdd" to L.space("action_put_in_space"), "spaceRemove" to L.space("detail_remove"), "spaceLaunch" to L.space("detail_open") + " · " + L.space("system_space"),
            "spaceRelay" to L.space("system_space"), "spaceWipe" to L.space("manage_delete"), "spacePlay" to L.space("manage_play_retry"))[it.operation] ?: it.operation
        val result = mapOf("ok" to L.text("已完成", "Completed"), "signature" to L.text("签名校验未通过；请更换可信安装包", "Signature check failed; choose trusted APKs"), "downgrade" to L.text("已阻止降级；请选择更新版本", "Downgrade blocked; choose a newer version"),
            "legacy" to L.text("旧 WebView 归属冲突；数据已保留", "Legacy WebView ownership conflict; data retained"), "storage" to L.text("读写失败；请检查空间并重试", "Read/write failed; check free space and retry"), "engine" to L.text("运行环境不兼容", "Runtime incompatible"),
            "permission" to L.text("系统授权不足；请检查设置", "System permission missing; check settings"), "other" to L.text("未完成；可重试并查看原任务提示", "Incomplete; retry and review the original task"), "java_crash" to L.text("Java 进程异常退出；可导出诊断", "Java process exited unexpectedly; export diagnostics"))[it.result] ?: it.result
        Entry(it.time, op, spaceResult(it.result) ?: result, it.result == "ok")
    }
    /** A recorded system-space code as its text (relay codes first, then the space's own result codes). */
    private fun spaceResult(result: String): String? {
        val code = result.removePrefix("space_").takeIf { it != result } ?: return null
        val key = SpaceClient.Code.entries.firstOrNull { it.wire == code }?.key ?: SpaceProtocol.messageKey(code)
        return L.space(key)
    }
    /** The system-space section (docs/09 §10): counts and codes only, see [SpaceDiagnostics]. */
    fun spaceSection(context: Context): JSONObject {
        val store = SpaceStore(context)
        val last = SpaceSync.last
        return JSONObject(SpaceDiagnostics.section(last?.status ?: store.status(), last?.rows ?: store.rows(), last?.restrictions.orEmpty(),
            SpaceDiagnostics.Client(SpaceClient.negotiated, SpaceClient.lastFailure?.wire, SpaceClient.lastHandshakeMs, SpaceClient.appsChangedCount)))
    }
    fun notificationState(context: Context): JSONObject {
        val manager = context.getSystemService(NotificationManager::class.java)
        val permission = Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val channels = manager.notificationChannels
        return JSONObject().put("permission", permission).put("enabled", manager.areNotificationsEnabled())
            .put("blockedChannels", channels.count { it.importance == NotificationManager.IMPORTANCE_NONE })
            .put("channelCount", channels.size)
            .put("testChannelBlocked", manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE)
            .put("backgroundRestricted", context.getSystemService(ActivityManager::class.java).isBackgroundRestricted)
            .put("batteryExempt", context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName))
    }
    fun sendTest(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, L.text("Vessel 通知测试", "Vessel notification test"), NotificationManager.IMPORTANCE_DEFAULT))
        val state = notificationState(context)
        check(state.getBoolean("permission") && state.getBoolean("enabled")) { L.text("通知未获允许，请先在系统中开启通知。", "Notifications are not allowed. Enable them in system settings first.") }
        check(!state.getBoolean("testChannelBlocked")) { L.text("通知测试渠道已关闭，请在系统通知设置中开启。", "The test channel is disabled. Enable it in system notification settings.") }
        manager.notify("vessel.diagnostics", TEST_ID, Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(L.text("Vessel 通知测试", "Vessel notification test"))
            .setContentText(L.text("宿主通知已送达。副本推送仍取决于应用服务和后台限制。", "Host notification delivered. Instance push still depends on app services and background limits.")).setAutoCancel(true).build())
    }
    /** Preview and export use exactly the same string; no aliases, package names, paths, IDs or logs. */
    fun report(context: Context): String {
        val health = runCatching { EngineHealth.check() }
        val records = runCatching { VesselServer.packages { it.list() }.map(GuestRecord::fromBundle) }
        val eventList = JSONArray()
        events(context).read().forEach { eventList.put(JSONObject().put("time", it.time).put("operation", it.operation).put("result", it.result)) }
        return JSONObject().put("schema", 1).put("createdAt", System.currentTimeMillis())
            .put("vesselVersion", context.packageManager.getPackageInfo(context.packageName, 0).versionName)
            .put("androidApi", Build.VERSION.SDK_INT).put("abis", JSONArray(Build.SUPPORTED_ABIS.toList()))
            .put("pageSize", android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE))
            .put("engineHealthy", health.getOrNull()?.healthy ?: JSONObject.NULL)
            .put("engineDefectCount", health.getOrNull()?.defectCount ?: JSONObject.NULL)
            .put("serverReadable", records.isSuccess).put("instances", records.getOrNull()?.size ?: JSONObject.NULL)
            .put("pendingOperations", records.getOrNull()?.count { !it.available } ?: JSONObject.NULL)
            .put("notifications", notificationState(context)).put("recentEvents", eventList)
            .put("systemSpace", runCatching { spaceSection(context) }.getOrElse { JSONObject().put("readable", false) })
            .put("coverage", "Operation outcomes and captured Java exceptions only; no native crash/ANR capture or third-party push verification. The system-space section holds counts and codes only.")
            .toString(2)
    }
}
