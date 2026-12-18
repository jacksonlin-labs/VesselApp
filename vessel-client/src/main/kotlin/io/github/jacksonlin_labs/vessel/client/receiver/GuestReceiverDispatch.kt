/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.receiver

import android.app.AppComponentFactory
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import io.github.jacksonlin_labs.vessel.client.app.GuestInfoFactory
import io.github.jacksonlin_labs.vessel.client.app.GuestProviderRouting
import io.github.jacksonlin_labs.vessel.client.app.GuestRecords
import io.github.jacksonlin_labs.vessel.client.app.VClient
import io.github.jacksonlin_labs.vessel.client.bootstrap.GuestProcess
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.compat.mirror.BroadcastReceiverMirror
import io.github.jacksonlin_labs.vessel.core.broadcast.GuestBroadcast
import io.github.jacksonlin_labs.vessel.core.server.VesselServer

/**
 * Runs a guest `BroadcastReceiver` inside its `:pN` process (docs/02 §5): the inbound half of
 * [GuestBroadcast]. The stub receiver hands over a delivery; this binds the guest's Application if
 * the process is fresh (the broadcast may be what started it), announces the identity to the
 * server's slot table, instantiates the guest receiver from the guest classloader, and runs
 * `onReceive` with the guest's own context — passing the stub's real `PendingResult`, so a guest
 * that calls `goAsync()` finishes the real broadcast when it is done, and one that does not is
 * finished on return, exactly as the framework's own dispatch does.
 */
object GuestReceiverDispatch {

    fun dispatch(stub: BroadcastReceiver, context: Context, intent: Intent) {
        val delivery = GuestBroadcast.unwrap(intent) ?: return
        // A stub intent can arrive in a slot that now runs someone else (a PendingIntent fired after
        // the guest's slot was reassigned): route it on to wherever the guest is now.
        if (!belongsHere(delivery)) {
            GuestBroadcast.send(context.applicationContext ?: context, delivery)
            return
        }
        val record = GuestRecords.byVuid(delivery.vuid) ?: run {
            Log.w(TAG, "broadcast for unknown guest vuid ${delivery.vuid} dropped")
            return
        }
        val ref = GuestRecords.refOf(record) ?: return
        val appInfo = GuestInfoFactory.applicationInfo(ref.spec, ref.env, ref.userId).apply { processName = delivery.processName }
        val app = VClient.application(delivery.packageName) ?: VClient.bindApplication(appInfo, delivery.processName, delivery.vuid)
        GuestProcess.announce(delivery.vuid, delivery.processName)
        // Woken only to install (and publish) its providers for a sibling process.
        if (delivery.receiverClass == GuestProviderRouting.WAKE_RECEIVER) return
        run(stub, app, app.classLoader, delivery.receiverClass, delivery.intent)
    }

    /**
     * Whether this process may run [delivery]'s guest: it already does, or it is fresh and the slot
     * table has this slot for the guest (or for no one, with the guest nowhere else — then the
     * announce adopts it).
     */
    private fun belongsHere(delivery: GuestBroadcast.Delivery): Boolean {
        GuestProcess.current?.let { (vuid, process) -> return vuid == delivery.vuid && process == delivery.processName }
        val mySlot = if (VesselCore.attached) VesselCore.identity.stubSlot else null
        mySlot ?: return false
        return runCatching {
            VesselServer.activities { server ->
                val theirs = server.slotOf(delivery.vuid, delivery.processName)
                theirs == mySlot || (theirs < 0 && server.identityOf(mySlot) == null)
            }
        }.getOrDefault(true)
    }

    /**
     * Instantiate guest receiver [className] from [classLoader] and run it on [intent] with [context],
     * handing it [stub]'s pending result (see the class doc). Used for every guest receiver Vessel
     * dispatches, routed or registered in-process.
     */
    fun run(stub: BroadcastReceiver, context: Context, classLoader: ClassLoader, className: String, intent: Intent) {
        val guest = runCatching { AppComponentFactory().instantiateReceiver(classLoader, className, intent) }
            .onFailure { Log.e(TAG, "cannot instantiate guest receiver $className", it) }
            .getOrNull() ?: return
        intent.setExtrasClassLoader(classLoader)
        val result = stub.goAsync()
        BroadcastReceiverMirror.setPendingResult(guest, result)
        try {
            guest.onReceive(context, intent)
        } finally {
            // The guest kept the result (goAsync) or it is finished here, on return, as natively.
            if (BroadcastReceiverMirror.getPendingResult(guest) != null) result.finish()
        }
    }

    private const val TAG = "VesselReceiverDispatch"
}
