/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import android.app.Notification
import io.github.jacksonlin_labs.vessel.compat.mirror.ServiceManagerMirror
import android.os.IInterface
import android.os.Binder
import android.content.Context
import io.github.jacksonlin_labs.vessel.client.bootstrap.GuestProcess
import io.github.jacksonlin_labs.vessel.compat.mirror.BaseParceledListSliceMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.NotificationManagerMirror
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * Proxies the `INotificationManager` client (`NotificationManager.sService`, docs/02 §5, §9) so a
 * guest's notification calls carry the **host** package at the system boundary. A guest's
 * `NotificationManager` passes the guest package (e.g. `createNotificationChannels`,
 * `enqueueNotificationWithTag`), which the real system rejects against the host UID — this blocks a
 * guest foreground service, whose `startForeground` needs a notification.
 *
 * `sService` is created lazily on first use, so [install] forces it before wrapping (a static-field
 * `ServiceHook` could run before it exists). Phase-1 scope: rewrite the calling package to the host;
 * per-clone channel/id namespacing is the fuller notification subsystem (docs/02 §9).
 */
object VNotificationManagerProxy {

    private const val NOTIFICATION_DESCRIPTOR = "android.app.INotificationManager"

    @Volatile
    private var installed = false

    fun install(hostPackage: String) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            // Force NotificationManager.sService to be created, then wrap it.
            runCatching { NotificationManagerMirror.getService() }
            val real = NotificationManagerMirror.sService.get() ?: return
            val proxy = Proxy.newProxyInstance(
                real.javaClass.classLoader,
                real.javaClass.interfaces,
                HostIdentityHandler(real, hostPackage),
            )
            NotificationManagerMirror.sService.set(proxy)
            // Other clients of the same service keep their own static (Toast.sService, created from
            // ServiceManager.getService on first show): the binder cache hands them this proxy too.
            val cached = object : Binder() {}
            cached.attachInterface(proxy as IInterface, NOTIFICATION_DESCRIPTOR)
            ServiceManagerMirror.sCache.get()[Context.NOTIFICATION_SERVICE] = cached
            installed = true
        }
    }

    private class HostIdentityHandler(
        private val target: Any,
        private val hostPackage: String,
    ) : InvocationHandler {
        override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
            val a = args ?: EMPTY
            val packageIndex = when (method.name) { "getNotificationChannels" -> 1; "getNotificationChannel", "getConversationNotificationChannel" -> 2; else -> 0 }
            val guestCall = (a.getOrNull(packageIndex) as? String)?.let { GuestPackages.find(it) != null } == true
            val vuid = GuestProcess.current?.first?.takeIf { guestCall }
            if (vuid != null) {
                when (method.name) {
                    "enqueueNotificationWithTag", "cancelNotificationWithTag" -> {
                        (a[2] as? String)?.let { a[2] = GuestNotifications.channel(vuid, it) }
                        a[3] = GuestNotifications.global(vuid, a[3] as Int)
                    }
                    "deleteNotificationChannel", "deleteNotificationChannelGroup", "getNotificationChannelGroup" ->
                        a[1] = GuestNotifications.channel(vuid, a[1] as String)
                    "getNotificationChannel", "getConversationNotificationChannel" ->
                        a[3] = GuestNotifications.channel(vuid, a[3] as String)
                    "cancelAllNotifications" -> {
                        val manager = io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore.hostContext.getSystemService(android.app.NotificationManager::class.java)
                        manager.activeNotifications.filter { GuestNotifications.local(vuid, it.id) != null }.forEach { manager.cancel(it.tag, it.id) }
                        return null
                    }
                    "createNotificationChannels", "createNotificationChannelGroups" -> {
                        val slice = checkNotNull(a[1])
                        val values = BaseParceledListSliceMirror.mList.get(slice).orEmpty().map { value -> when (value) {
                            is android.app.NotificationChannel -> GuestNotifications.channel(vuid, value, true)!!
                            is android.app.NotificationChannelGroup -> GuestNotifications.group(vuid, value, true)!!
                            else -> value
                        } }
                        BaseParceledListSliceMirror.mList.set(slice, ArrayList(values))
                    }
                }
            }
            for (i in a.indices) {
                val value = a[i]
                if (value is String && GuestPackages.find(value) != null) a[i] = hostPackage
                if (value is Notification) a[i] = if (vuid != null) GuestNotifications.notification(vuid, value) else value
            }
            val result = try { method.invoke(target, *a) } catch (e: InvocationTargetException) { throw e.cause ?: e }
            if (vuid == null || result == null) return result
            fun inward(value: Any?): Any? = when (value) {
                is android.app.NotificationChannel -> GuestNotifications.channel(vuid, value, false)
                is android.app.NotificationChannelGroup -> GuestNotifications.group(vuid, value, false)
                is android.service.notification.StatusBarNotification -> GuestNotifications.status(vuid, value)
                else -> value
            }
            if (method.name in setOf("getNotificationChannels", "getNotificationChannelGroups", "getNotificationChannelGroupsWithoutChannels", "getAppActiveNotifications")) {
                val values = BaseParceledListSliceMirror.mList.get(result).orEmpty().mapNotNull(::inward)
                BaseParceledListSliceMirror.mList.set(result, ArrayList(values))
            }
            return inward(result)
        }

        private companion object {
            const val HOST_CHANNEL_PREFIX = "vessel."
            val EMPTY = emptyArray<Any?>()
            const val TAG_INDEX = 2
            val TAG_METHODS = setOf("enqueueNotificationWithTag", "cancelNotificationWithTag")
        }
    }
}
