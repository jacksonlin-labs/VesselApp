/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import android.app.Activity
import android.app.Service
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.client.bootstrap.GuestProcess
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.client.service.VServiceManager
import io.github.jacksonlin_labs.vessel.core.broadcast.GuestBroadcast

/** Stable host endpoints: creating a PendingIntent never allocates a process slot. */
internal object GuestPendingIntents {
    private const val VUID = "vessel.pending.vuid"
    private const val REAL = "vessel.pending.real"
    private const val TYPE = "vessel.pending.type"
    fun rewrite(args: Array<Any?>) {
        val vuid = GuestProcess.current?.first ?: return
        val type = args.firstOrNull() as? Int ?: return
        if (type !in listOf(1, 2, 4, 5)) return
        @Suppress("UNCHECKED_CAST")
        val intents = args.firstOrNull { it is Array<*> && it.isArrayOf<Intent>() } as? Array<Intent?> ?: return
        for (i in intents.indices) {
            val real = intents[i] ?: continue
            val pkg = real.component?.packageName ?: real.`package`
            val record = GuestRecords.byVuid(vuid) ?: continue
            if (pkg != record.packageName) {
                // Even external destinations must not share PendingIntent identity across clones.
                intents[i] = Intent(real).setIdentifier("vessel:$vuid:" + GuestBroadcast.filterKey(real))
                continue
            }
            val endpoint = when (type) { 2 -> PendingActivity::class.java; 4, 5 -> PendingService::class.java; else -> PendingReceiver::class.java }
            intents[i] = Intent(VesselCore.hostContext, endpoint)
                .setAction("vessel.pending.$type")
                .setIdentifier("$vuid/" + GuestBroadcast.filterKey(real))
                .addFlags(real.flags)
                .putExtra(VUID, vuid).putExtra(TYPE, type).putExtra(REAL, Intent(real))
        }
    }
    fun dispatch(context: Context, wrapped: Intent): Boolean {
        VActivityManager.install(context)
        val record = GuestRecords.byVuid(wrapped.getIntExtra(VUID, -1)) ?: return false
        val ref = GuestRecords.refOf(record) ?: return false
        @Suppress("DEPRECATION")
        val real = wrapped.getParcelableExtra<Intent>(REAL)?.let(::Intent) ?: return false
        if ((real.component?.packageName ?: real.`package`) != record.packageName) return false
        // Mutable PendingIntent extras (including remote input) belong to the original guest intent.
        wrapped.extras?.let { Bundle(it).apply { remove(VUID); remove(REAL); remove(TYPE) }.also(real::putExtras) }
        wrapped.clipData?.let { real.clipData = it }
        val type = wrapped.getIntExtra(TYPE, 0)
        return when (type) {
            2 -> VActivityManager.startActivity(context, real.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT), ref.vuid, ref.spec, ref.env, ref.userId)
            4, 5 -> {
                val args = arrayOf<Any?>(real)
                if (!VServiceManager.rewriteDeferred(args, record.vuid)) false
                else { if (type == 5) context.startForegroundService(args[0] as Intent) else context.startService(args[0] as Intent); true }
            }
            1 -> {
                val app = GuestInfoFactory.applicationInfo(ref.spec, ref.env, ref.userId)
                val pkg = GuestManifests.of(app) ?: return false
                val receivers = pkg.components.filter { it.type == io.github.jacksonlin_labs.vessel.pm.model.ComponentType.RECEIVER &&
                    (real.component?.let { cn -> it.className == cn.className } ?: (real.action in it.intentActions)) }
                receivers.forEach { GuestBroadcast.send(context, GuestBroadcast.Delivery(record.vuid, record.packageName,
                    it.processName ?: pkg.applicationProcess ?: record.packageName, it.className, real)) }
                receivers.isNotEmpty()
            }
            else -> false
        }
    }
}

class PendingActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // An Activity endpoint keeps notification launches outside Android's trampoline ban.
        val success = runCatching { GuestPendingIntents.dispatch(this, intent) }.getOrDefault(false)
        if (success) finish() else {
            val english = getSharedPreferences("product", MODE_PRIVATE).getString("language", "zh") == "en"
            android.app.AlertDialog.Builder(this).setMessage(if (english) "This instance is unavailable. Open Vessel to retry or inspect the unfinished operation." else "这个副本暂不可用。请返回 Vessel 重试或查看未完成的操作。")
                .setPositiveButton(if (english) "Open Vessel" else "打开 Vessel") { _, _ -> packageManager.getLaunchIntentForPackage(packageName)?.let(::startActivity); finish() }
                .setOnCancelListener { finish() }.show()
        }
    }
}
class PendingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Thread { try { runCatching { GuestPendingIntents.dispatch(context, intent) } } finally { pending.finish() } }.start()
    }
}
class PendingService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "vessel.pending.5") {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel("vessel.delivery", "Vessel", NotificationManager.IMPORTANCE_LOW))
            startForeground(47022, Notification.Builder(this, "vessel.delivery").setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Vessel").build(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        }
        try { intent?.let { runCatching { GuestPendingIntents.dispatch(this, it) } } }
        finally { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(startId) }
        return START_NOT_STICKY
    }
}
