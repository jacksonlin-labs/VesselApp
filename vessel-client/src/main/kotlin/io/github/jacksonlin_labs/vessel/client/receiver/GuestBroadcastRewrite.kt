/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.receiver

import android.content.Intent
import io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry
import io.github.jacksonlin_labs.vessel.client.activity.RunningGuest
import io.github.jacksonlin_labs.vessel.client.app.GuestInfoFactory
import io.github.jacksonlin_labs.vessel.client.app.GuestManifests
import io.github.jacksonlin_labs.vessel.client.app.GuestPackages
import io.github.jacksonlin_labs.vessel.client.bootstrap.GuestProcess
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.core.broadcast.GuestBroadcast
import io.github.jacksonlin_labs.vessel.pm.model.ComponentType
import io.github.jacksonlin_labs.vessel.pm.model.VComponent
import io.github.jacksonlin_labs.vessel.pm.model.VPackage

/**
 * The outbound half of guest broadcasts (docs/02 §5), applied in the `IActivityManager` proxy. The
 * real system cannot deliver to a guest's receivers, so a broadcast a guest addresses to a guest —
 * by component (`sendBroadcast(Intent(ctx, MyReceiver::class.java))`), or by package with an action
 * — is rerouted to the target guest's stub receiver ([GuestBroadcast]), waking that guest if needed.
 * A broadcast `PendingIntent` for a guest receiver (alarms, notification actions) is created over
 * the stub intent instead, so the system's later firing reaches the guest too.
 */
object GuestBroadcastRewrite {

    /** `IActivityManager.getIntentSender*` type for a broadcast (`ActivityManager.INTENT_SENDER_BROADCAST`). */
    private const val INTENT_SENDER_BROADCAST = 1

    /** `ActivityManager.BROADCAST_SUCCESS`, returned for a broadcast Vessel delivered itself. */
    const val BROADCAST_SUCCESS = 0

    /**
     * Reroute a `broadcastIntent*` call aimed at a guest. Returns true if Vessel delivered it itself
     * (the call must then not be forwarded); otherwise the intent argument may have been rewritten
     * in place onto a stub receiver and the call proceeds.
     */
    fun rewriteBroadcast(args: Array<Any?>): Boolean {
        if (!VesselCore.attached) return false
        val index = args.indexOfFirst { it is Intent }
        if (index < 0) return false
        val intent = args[index] as Intent
        if (GuestBroadcast.isWrapped(intent)) return false
        val target = targetOf(intent) ?: return false
        val receivers = receiversFor(target, intent)
        if (receivers.isEmpty()) return intent.component != null // aimed at a guest that has no such receiver
        val context = VesselCore.hostContext
        if (receivers.size == 1) {
            args[index] = GuestBroadcast.prepare(context, delivery(target, receivers.single(), intent)) ?: return true
            return false
        }
        receivers.forEach { GuestBroadcast.send(context, delivery(target, it, intent)) }
        return true
    }

    /** Rewrite a broadcast `PendingIntent`'s intents that target guest receivers (`getIntentSender*`). */
    fun rewriteIntentSender(args: Array<Any?>) {
        if (!VesselCore.attached) return
        if ((args.firstOrNull() as? Int) != INTENT_SENDER_BROADCAST) return
        @Suppress("UNCHECKED_CAST")
        val intents = args.firstOrNull { it is Array<*> && it.isArrayOf<Intent>() } as? Array<Intent?> ?: return
        val fallbackSlot = VesselCore.identity.stubSlot ?: 0
        for (i in intents.indices) {
            val intent = intents[i] ?: continue
            if (GuestBroadcast.isWrapped(intent)) continue
            val target = targetOf(intent) ?: continue
            val receiver = receiversFor(target, intent).firstOrNull() ?: continue
            intents[i] = GuestBroadcast.deferred(VesselCore.hostPackageName, delivery(target, receiver, intent), fallbackSlot)
        }
    }

    /** A guest a broadcast is addressed to: its vuid (this clone, when it is the caller itself) and manifest. */
    private class Target(val vuid: Int, val pkg: VPackage)

    private fun targetOf(intent: Intent): Target? {
        val packageName = intent.component?.packageName ?: intent.`package` ?: return null
        if (packageName == VesselCore.hostPackageName) return null
        // The caller's own clone first (a guest broadcasting to itself), then the space's record.
        val running = RunningGuest.find(packageName)?.vuid
            ?: GuestProcess.current?.first?.takeIf { GuestPackages.find(packageName) != null }
        val ref = GuestRegistry.find(packageName)
        val vuid = running ?: ref?.vuid?.value ?: return null
        val appInfo = GuestPackages.find(packageName)
            ?: ref?.let { GuestInfoFactory.applicationInfo(it.spec, it.env, it.userId) }
            ?: return null
        val pkg = GuestManifests.of(appInfo) ?: return null
        return Target(vuid, pkg)
    }

    private fun receiversFor(target: Target, intent: Intent): List<VComponent> {
        val receivers = target.pkg.components.filter { it.type == ComponentType.RECEIVER }
        intent.component?.let { cn -> return receivers.filter { it.className == cn.className } }
        val action = intent.action ?: return emptyList()
        return receivers.filter { r ->
            action in r.intentActions && (if (r.dataSchemes.isEmpty()) intent.data == null else intent.scheme in r.dataSchemes)
        }
    }

    private fun delivery(target: Target, receiver: VComponent, intent: Intent) = GuestBroadcast.Delivery(
        vuid = target.vuid,
        packageName = target.pkg.packageName,
        processName = receiver.processName ?: target.pkg.applicationProcess ?: target.pkg.packageName,
        receiverClass = receiver.className,
        intent = intent,
    )
}
