/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.os.Parcel
import android.service.notification.StatusBarNotification
import io.github.jacksonlin_labs.vessel.compat.mirror.*
import io.github.jacksonlin_labs.vessel.core.server.VesselServer

internal object GuestNotifications {
    fun prefix(vuid: Int) = "vessel.v$vuid:"
    fun channel(vuid: Int, id: String) = prefix(vuid) + id
    fun global(vuid: Int, id: Int) = VesselServer.activities { it.notificationId(vuid, id) }
    fun local(vuid: Int, id: Int) = VesselServer.activities { it.notificationOriginal(vuid, id) }?.getInt("id")
    fun notification(vuid: Int, source: Notification, outward: Boolean = true): Notification = source.clone().also {
        NotificationMirror.channelId.set(it, if (outward) channel(vuid, source.channelId ?: "miscellaneous") else source.channelId?.removePrefix(prefix(vuid)))
        val group = source.group
        NotificationMirror.groupKey.set(it, if (outward) channel(vuid, if (group == null) "default:" else "group:$group")
            else group?.removePrefix(prefix(vuid))?.takeUnless { value -> value == "default:" }?.removePrefix("group:"))
        if (outward) GuestRecords.byVuid(vuid)?.let { record ->
            val english = io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore.hostContext.getSharedPreferences("product", 0).getString("language", "zh") == "en"
            val label = (if (english) "Instance " else "副本 ") + record.badge + record.displayName.takeIf { name -> name.isNotBlank() }?.let { name -> " · $name" }.orEmpty()
            it.extras.putCharSequence(Notification.EXTRA_SUB_TEXT, label)
        }
        if (outward) NotificationRemapper.remap(it)
    }
    fun channel(vuid: Int, source: NotificationChannel, outward: Boolean): NotificationChannel? {
        if (!outward && !source.id.startsWith(prefix(vuid))) return null
        val parcel = Parcel.obtain()
        val copy = try { source.writeToParcel(parcel, 0); parcel.setDataPosition(0); NotificationChannel.CREATOR.createFromParcel(parcel) } finally { parcel.recycle() }
        fun map(id: String) = if (outward) channel(vuid, id) else id.removePrefix(prefix(vuid))
        NotificationChannelMirror.id.set(copy, map(source.id))
        source.group?.let { copy.group = map(it) }
        source.parentChannelId?.let { NotificationChannelMirror.parentId.set(copy, map(it)) }
        return copy
    }
    fun group(vuid: Int, source: NotificationChannelGroup, outward: Boolean): NotificationChannelGroup? {
        if (!outward && !source.id.startsWith(prefix(vuid))) return null
        return source.clone().also { copy ->
            NotificationGroupMirror.id.set(copy, if (outward) channel(vuid, source.id) else source.id.removePrefix(prefix(vuid)))
            if (!outward) {
                val channels = copy.channels.mapNotNull { channel(vuid, it, false) }
                copy.channels.clear(); copy.channels.addAll(channels)
            }
        }
    }
    fun status(vuid: Int, source: StatusBarNotification): StatusBarNotification? {
        val id = local(vuid, source.id) ?: return null
        return StatusBarNotification(source.packageName, source.opPkg, id, source.tag?.removePrefix(prefix(vuid)),
            source.uid, android.os.Process.myPid(), 0, notification(vuid, source.notification, false), source.user, source.postTime)
    }
}
