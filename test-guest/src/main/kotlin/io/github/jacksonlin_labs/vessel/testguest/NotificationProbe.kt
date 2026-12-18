/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.testguest

import android.app.*
import android.content.Intent
import java.io.File
import org.json.JSONObject

internal object NotificationProbe {
    fun run(activity: Activity, marker: String) {
        val out = JSONObject()
        try {
            val nm = activity.getSystemService(NotificationManager::class.java)
            val mode = activity.intent.getStringExtra("mode") ?: "post"
            if (mode == "cancel") nm.cancelAll()
            else if (mode == "delete") nm.deleteNotificationChannel("shared")
            else {
                nm.createNotificationChannelGroup(NotificationChannelGroup("group", "Shared group"))
                nm.createNotificationChannel(NotificationChannel("shared", "Shared channel", NotificationManager.IMPORTANCE_DEFAULT).apply { group = "group" })
                val click = Intent(activity, GuestMainActivity::class.java).putExtra(GuestMainActivity.EXTRA_MARKER, "$marker.click")
                val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                val pi = PendingIntent.getActivity(activity, 18, click, flags)
                val service = PendingIntent.getService(activity, 18, Intent(activity, GuestService::class.java).putExtra(GuestService.EXTRA_MARKER, "$marker.service"), flags)
                val fgs = PendingIntent.getForegroundService(activity, 18, Intent(activity, GuestService::class.java).putExtra(GuestService.EXTRA_FGS_HOLD_MARKER, "$marker.fgs"), flags)
                val broadcast = PendingIntent.getBroadcast(activity, 18, Intent(activity, GuestReceiver::class.java).putExtra(GuestReceiver.EXTRA_MARKER, "$marker.broadcast"), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                nm.notify(66, Notification.Builder(activity, "shared").setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("Instance $marker").setContentIntent(pi)
                    .addAction(Notification.Action.Builder(null, "Service", service).build())
                    .addAction(Notification.Action.Builder(null, "Foreground", fgs).build())
                    .addAction(Notification.Action.Builder(null, "Broadcast", broadcast).build()).build())
            }
            out.put("channels", nm.notificationChannels.map { it.id }.sorted().joinToString(","))
            out.put("channel", nm.getNotificationChannel("shared")?.id)
            out.put("groups", nm.notificationChannelGroups.map { it.id }.joinToString(","))
            out.put("pid", android.os.Process.myPid()).put("data", activity.applicationInfo.dataDir)
            android.os.Handler(activity.mainLooper).postDelayed({
                runCatching { out.put("active", nm.activeNotifications.map { it.id }.joinToString(",")) }
                    .onFailure { out.put("error", it.toString()) }
                File(marker).writeText(out.toString())
            }, 1000)
        } catch (e: Exception) { out.put("error", android.util.Log.getStackTraceString(e)); File(marker).writeText(out.toString()) }
    }
}
