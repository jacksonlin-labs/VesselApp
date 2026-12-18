/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import android.app.Notification
import android.content.ComponentName
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.Intent
import io.github.jacksonlin_labs.vessel.client.receiver.GuestBroadcastRewrite
import io.github.jacksonlin_labs.vessel.client.receiver.GuestRegisteredReceiver
import io.github.jacksonlin_labs.vessel.compat.mirror.InnerReceiverMirror
import io.github.jacksonlin_labs.vessel.client.service.ServiceConnections
import io.github.jacksonlin_labs.vessel.client.service.VServiceManager
import io.github.jacksonlin_labs.vessel.compat.mirror.ContentProviderHolderMirror
import io.github.jacksonlin_labs.vessel.pm.install.FgsTypePolicy
import io.github.jacksonlin_labs.vessel.pm.model.ComponentType
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * Proxies the `IActivityManager` client singleton (docs/02 §2, §8) so a guest's outbound AM calls
 * carry the **host** identity at the system boundary. A guest's `ContextImpl` reports the guest
 * package, so calls such as `getContentProvider` pass the guest as the calling package — which the
 * real system rejects against the host UID. This keeps the guest's visible identity (its contexts
 * still report the guest package) while making the binder calls present the host:
 *
 *  - any guest-package String argument (the calling package) is rewritten to the host,
 *  - a running guest Service's own `ComponentName` (startForeground, stopSelf, …) is rewritten to
 *    the host stub standing in for it, since the system finds the record by that name, and
 *  - the `IContentProvider` returned by `getContentProvider` is wrapped by [VProviderIdentity] so
 *    the guest's subsequent provider operations carry the host `AttributionSource`.
 *
 * Phase 0 rewrote the whole guest context to the host instead; this restores the guest identity and
 * confines the host substitution to the boundary. Installed through the
 * [HookRegistry][io.github.jacksonlin_labs.vessel.client.hook.HookRegistry] as the `"activity"`
 * service hook (seam: `ActivityManager.IActivityManagerSingleton`); this object contributes the
 * dispatching handler.
 */
object VAmIdentityProxy {

    /** The dispatching handler for the `"activity"` hook. */
    fun handler(real: Any, hostPackage: String): InvocationHandler = HostIdentityHandler(real, hostPackage)

    private class HostIdentityHandler(
        private val target: Any,
        private val hostPackage: String,
    ) : InvocationHandler {
        override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
            val a = args ?: EMPTY
            // A guest provider living in another of the guest's processes.
            if (method.name == "getContentProvider") {
                val routed = GuestProviderRouting.route(a)
                if (routed !== GuestProviderRouting.NOT_ROUTED) return routed?.also(::wrapHolderProvider)
            }
            // Reroute a guest's start/bindService onto a host stub before identity-rewriting the call.
            when (method.name) {
                // A guest Service that could not be placed fails here: as "not found" (null) for a start,
                // as a failed bind (0) — never handed to the system under the guest's own component.
                "startService", "startServiceAsUser" ->
                    if (VServiceManager.rewriteStartService(a) == VServiceManager.Rewrite.REFUSED) return null
                "bindService", "bindServiceInstance", "bindIsolatedService" ->
                    // ...and the guest's connection hears its own component, not the stub's. The
                    // instance-taking forms (API 29+) carry instanceName at index 6.
                    when (VServiceManager.rewriteBindService(a, if (method.name == "bindService") -1 else 6)) {
                        VServiceManager.Rewrite.REWRITTEN -> ServiceConnections.wrapBind(a)
                        VServiceManager.Rewrite.REFUSED -> return 0
                        VServiceManager.Rewrite.NOT_GUEST -> Unit
                    }
                "unbindService" -> ServiceConnections.mapUnbind(a)
                // Gecko re-ranks its child processes with
                // updateServiceGroup(conn, …); the system knows only the stand-in the bind used.
                "updateServiceGroup" -> ServiceConnections.mapUnbind(a)
                "publishService", "unbindFinished" -> VServiceManager.rewriteBindReply(a)
                // A broadcast to a guest's receivers, which the real system cannot deliver (docs/02 §5).
                "broadcastIntent", "broadcastIntentWithFeature" -> {
                    if (GuestBroadcastRewrite.rewriteBroadcast(a)) return GuestBroadcastRewrite.BROADCAST_SUCCESS
                    addressOwnBroadcastToHost(a, method.parameterTypes)
                }
                "getIntentSender", "getIntentSenderWithFeature" -> GuestPendingIntents.rewrite(a)
            }
            // A guest Service's plain startForeground(id, n) means its own manifest's FGS types; the stub
            // it runs as declares the host's whole offered union (docs/02 §5).
            if (method.name == "setServiceForeground") {
                resolveManifestFgsType(a)
                val component = a.firstOrNull() as? ComponentName
                val id = io.github.jacksonlin_labs.vessel.client.bootstrap.GuestProcess.current?.first
                if (id != null && component != null && GuestPackages.find(component.packageName) != null) {
                    if (a[2] != 0) a[2] = GuestNotifications.global(id, a[2] as Int)
                    (a[3] as? Notification)?.let { a[3] = GuestNotifications.notification(id, it) }
                }
            }
            // Android 14 requires an export flag on runtime receivers of apps *targeting* 34+; the
            // check runs against the host's target, so a guest targeting below gets its own default.
            if (method.name == "registerReceiverWithFeature" || method.name == "registerReceiver") {
                defaultReceiverExport(a)
                dropOwnPermissionRequirement(a)
                (a.firstOrNull { it is String && GuestPackages.find(it) != null } as? String)?.let { guest ->
                    a.firstOrNull { it != null && InnerReceiverMirror.type.isInstance(it) }?.let { GuestRegisteredReceiver.wrap(it, guest, hostPackage) }
                }
            }
            // A permission the guest defines for itself and requests: natively it always holds it.
            if (method.name == "checkPermission" && (a.firstOrNull() as? String)?.let(::isGuestOwnPermission) == true) {
                return PackageManager.PERMISSION_GRANTED
            }
            for (i in a.indices) {
                val v = a[i]
                if (v is String && GuestPackages.find(v) != null) a[i] = hostPackage
                // A guest Service naming itself (startForeground/stopSelf/…): the record is the stub's.
                if (v is ComponentName) VServiceManager.stubComponentFor(v)?.let { a[i] = it }
                // setServiceForeground's notification is posted by the system as the host (docs/02 §9).
                if (v is Notification) NotificationRemapper.remap(v)
            }
            val result = try {
                method.invoke(target, *a)
            } catch (e: InvocationTargetException) {
                throw e.cause ?: e
            }
            // A network exit's process starting its foreground service is pinned (docs/10 §12.1 P5).
            if (method.name == "setServiceForeground" && a.getOrNull(3) is Notification) {
                io.github.jacksonlin_labs.vessel.client.bootstrap.GuestProcess.pinIfNetworkExit()
            }
            // The acquired provider must also carry the host AttributionSource on its own calls.
            if (result != null && method.name in PROVIDER_METHODS) {
                wrapHolderProvider(result)
            }
            return result
        }

        /**
         * A guest's own permission (`<guestPkg>.…`, in its own `<uses-permission>`) — e.g. the
         * `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` androidx's `ContextCompat.registerReceiver` uses
         * below API 33. The system has never heard of it, so under the host UID nobody would hold it.
         */
        private fun isGuestOwnPermission(permission: String): Boolean = GuestPackages.all().any { app ->
            permission.startsWith(app.packageName + ".") &&
                GuestManifests.of(app)?.requestedPermissions?.contains(permission) == true
        }

        /**
         * A broadcast a guest addresses to itself — `setPackage(<guest>)`, often guarded by a permission
         * of its own (Clash Meta's start, stop and status broadcasts) — reached no one: the system
         * knows neither the package nor the permission. It goes to the host package instead, without
         * the guest's own permissions (the guest's receivers are same-UID only, see
         * [dropOwnPermissionRequirement]); [GuestRegisteredReceiver] shows the receiving guest its own
         * package again. With such a permission dropped from an unaddressed broadcast, it is confined
         * to the host package, so nothing outside Vessel receives it.
         */
        private fun addressOwnBroadcastToHost(a: Array<Any?>, types: Array<Class<*>>) {
            val index = a.indexOfFirst { it is Intent }
            if (index < 0) return
            val original = a[index] as Intent
            val toItself = original.`package`?.let { GuestPackages.find(it) != null } == true
            val required = types.indexOfFirst { it == Array<String>::class.java }
            val permissions = a.getOrNull(required) as? Array<*>
            val kept = permissions?.filterNot { it is String && isGuestOwnPermission(it) }
            val dropped = permissions != null && kept!!.size != permissions.size
            if (!toItself && !dropped) return
            if (dropped) a[required] = if (kept!!.isEmpty()) null else kept.map { it as String? }.toTypedArray()
            // A copy: the guest may reuse its Intent and must not find the host package in it.
            val intent = Intent(original).also { a[index] = it }
            if (toItself || (intent.`package` == null && intent.component == null)) intent.setPackage(hostPackage)
        }

        /** A receiver guarded by the guest's own permission: no sender could hold it here; same-UID only instead. */
        private fun dropOwnPermissionRequirement(a: Array<Any?>) {
            val i = a.indexOfFirst { it is String && isGuestOwnPermission(it) }
            if (i < 0) return
            a[i] = null
            val last = a.lastIndex
            (a.getOrNull(last) as? Int)?.let { a[last] = it or RECEIVER_NOT_EXPORTED }
        }

        /**
         * `registerReceiver*(…, callerPackage, …, flags)`: a guest targeting below 34 that names neither
         * `RECEIVER_EXPORTED` nor `RECEIVER_NOT_EXPORTED` gets the pre-Android-14 behaviour, exported.
         */
        private fun defaultReceiverExport(a: Array<Any?>) {
            val last = a.lastIndex
            val flags = a.getOrNull(last) as? Int ?: return
            if (flags and (RECEIVER_EXPORTED or RECEIVER_NOT_EXPORTED) != 0) return
            val guest = a.firstOrNull { it is String && GuestPackages.find(it) != null } as? String ?: return
            if (GuestPackages.find(guest)!!.targetSdkVersion >= 34) return
            a[last] = flags or RECEIVER_EXPORTED
        }

        /** `setServiceForeground(name, token, id, notification, flags, type)`: type `-1` = "the manifest's". */
        private fun resolveManifestFgsType(a: Array<Any?>) {
            val last = a.lastIndex
            if (last < 0 || a[last] != ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST) return
            val guest = a.firstOrNull { it is ComponentName } as? ComponentName ?: return
            val appInfo = GuestPackages.find(guest.packageName) ?: return
            val declared = GuestManifests.of(appInfo)?.components
                ?.firstOrNull { it.type == ComponentType.SERVICE && it.className == guest.className }?.foregroundServiceType ?: 0
            a[last] = FgsTypePolicy.manifestTypeFor(declared)
        }

        private fun wrapHolderProvider(holder: Any) {
            val provider = ContentProviderHolderMirror.provider.get(holder) ?: return
            ContentProviderHolderMirror.provider.set(holder, VProviderIdentity.wrap(provider, hostPackage))
        }

        private companion object {
            val EMPTY = emptyArray<Any?>()
            val PROVIDER_METHODS = setOf("getContentProvider", "getContentProviderExternal")
            const val RECEIVER_EXPORTED = 0x2 // Context.RECEIVER_EXPORTED
            const val RECEIVER_NOT_EXPORTED = 0x4 // Context.RECEIVER_NOT_EXPORTED
        }
    }
}
