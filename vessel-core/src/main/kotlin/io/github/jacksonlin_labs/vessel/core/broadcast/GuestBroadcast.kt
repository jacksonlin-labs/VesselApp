/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.broadcast

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import io.github.jacksonlin_labs.vessel.core.process.SlotProcesses
import io.github.jacksonlin_labs.vessel.core.server.VesselServer

/**
 * How a broadcast reaches one guest receiver (docs/02 §5). The real system has never heard of a
 * guest's receivers, so a broadcast meant for one is sent **explicitly** to the host stub receiver
 * of the guest's `:pN` slot (`StubReceiver$P<n>`, declared in that process), carrying the guest
 * target and the real intent; the stub binds the guest if the process is fresh and runs the guest
 * receiver there. An explicit broadcast starts the slot's process, so this is also how a guest that
 * is not running is woken for a broadcast — by the broadcast router, by another guest, or by a
 * `PendingIntent` the system fires later.
 *
 * The wrapped intent keeps the real intent's filter identity ([Intent.filterEquals]: action, data,
 * type, categories, package, component, identifier) in its identifier, so `PendingIntent`s for
 * different guest targets stay distinct and ones for the same target still match, as natively.
 */
object GuestBroadcast {

    const val STUB_PACKAGE = "io.github.jacksonlin_labs.vessel.client.receiver.stub"
    const val STUB_RECEIVER = "StubReceiver"

    private const val ACTION = "io.github.jacksonlin_labs.vessel.action.GUEST_BROADCAST"
    private const val EXTRA_VUID = "vessel.bcast.vuid"
    private const val EXTRA_PACKAGE = "vessel.bcast.package"
    private const val EXTRA_PROCESS = "vessel.bcast.process"
    private const val EXTRA_RECEIVER = "vessel.bcast.receiver"
    private const val EXTRA_REAL = "vessel.bcast.real"
    private val STASH_KEYS = setOf(EXTRA_VUID, EXTRA_PACKAGE, EXTRA_PROCESS, EXTRA_RECEIVER, EXTRA_REAL)

    fun stubClassName(slot: Int): String = "$STUB_PACKAGE.$STUB_RECEIVER\$P$slot"

    /** One guest receiver a broadcast is for: the guest identity (vuid, package, process), the receiver class and the real intent. */
    data class Delivery(val vuid: Int, val packageName: String, val processName: String, val receiverClass: String, val intent: Intent)

    /** The explicit stub intent for [delivery] in [slot] of [hostPackage]. */
    fun wrap(hostPackage: String, slot: Int, delivery: Delivery): Intent {
        val real = Intent(delivery.intent).setComponent(ComponentName(delivery.packageName, delivery.receiverClass))
        return Intent(ACTION)
            .setClassName(hostPackage, stubClassName(slot))
            .setIdentifier("${delivery.vuid}/${delivery.receiverClass}/${filterKey(delivery.intent)}")
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtra(EXTRA_VUID, delivery.vuid)
            .putExtra(EXTRA_PACKAGE, delivery.packageName)
            .putExtra(EXTRA_PROCESS, delivery.processName)
            .putExtra(EXTRA_RECEIVER, delivery.receiverClass)
            .putExtra(EXTRA_REAL, real)
    }

    fun isWrapped(intent: Intent): Boolean = intent.action == ACTION && intent.hasExtra(EXTRA_REAL)

    /**
     * The delivery a stub intent carries, or null. Extras added to the stub on the way — a
     * `PendingIntent`'s fill-in (an alarm's count, a notification action's remote input) — are
     * merged into the real intent, which is where the guest reads them.
     */
    fun unwrap(stub: Intent): Delivery? {
        if (!isWrapped(stub)) return null
        stub.setExtrasClassLoader(GuestBroadcast::class.java.classLoader)
        val real = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            stub.getParcelableExtra(EXTRA_REAL, Intent::class.java)
        } else {
            @Suppress("DEPRECATION") stub.getParcelableExtra(EXTRA_REAL)
        } ?: return null
        stub.extras?.let { extras ->
            STASH_KEYS.forEach(extras::remove)
            if (!extras.isEmpty) real.putExtras(extras)
        }
        return Delivery(
            vuid = stub.getIntExtra(EXTRA_VUID, 0),
            packageName = stub.getStringExtra(EXTRA_PACKAGE) ?: return null,
            processName = stub.getStringExtra(EXTRA_PROCESS) ?: return null,
            receiverClass = stub.getStringExtra(EXTRA_RECEIVER) ?: return null,
            intent = real,
        )
    }

    /**
     * Send [delivery] to its guest, from any Vessel process: acquire the guest's slot from the server
     * (starting it if needed — a process left in a newly granted slot belongs to someone else and is
     * killed first) and send the stub intent. Returns false when no slot can be had.
     */
    fun send(context: Context, delivery: Delivery): Boolean {
        val stub = prepare(context, delivery) ?: return false
        context.sendBroadcast(stub)
        return true
    }

    /** [send] without the sending: the stub intent for [delivery], its slot acquired, or null. */
    fun prepare(context: Context, delivery: Delivery): Intent? {
        val grant = runCatching { VesselServer.activities { it.acquireSlot(delivery.vuid, delivery.processName) } }
            .onFailure { Log.w(TAG, "slot for ${delivery.processName} unavailable", it) }
            .getOrNull() ?: return null
        val slot = grant[0]
        if (slot < 0) return null
        if (grant[1] == 1 && !SlotProcesses.kill(context, slot)) {
            VesselServer.activities { it.releaseSlot(delivery.vuid, delivery.processName) }
            return null
        }
        return wrap(context.packageName, slot, delivery)
    }

    /**
     * The stub intent for a delivery that happens *later* (a `PendingIntent`): addressed to the
     * guest's current slot if it runs, else to [fallbackSlot], without acquiring one now — creating
     * a `PendingIntent` must not start or evict anything. The receiving stub re-routes it if the
     * slot no longer runs the guest when it fires.
     */
    fun deferred(hostPackage: String, delivery: Delivery, fallbackSlot: Int): Intent {
        val slot = runCatching { VesselServer.activities { it.slotOf(delivery.vuid, delivery.processName) } }.getOrDefault(-1)
        return wrap(hostPackage, if (slot >= 0) slot else fallbackSlot, delivery)
    }

    /** The parts of an intent [Intent.filterEquals] compares, as one string. */
    fun filterKey(intent: Intent): String = listOf(
        intent.action, intent.dataString, intent.type, intent.identifier, intent.`package`,
        intent.component?.flattenToString(), intent.categories?.sorted()?.joinToString(","),
    ).joinToString("") { if (it == null) "-1:" else "${it.length}:$it" }

    private const val TAG = "VesselGuestBroadcast"
}
