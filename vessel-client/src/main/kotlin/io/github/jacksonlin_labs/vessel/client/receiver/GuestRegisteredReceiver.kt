/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import io.github.jacksonlin_labs.vessel.compat.mirror.BroadcastReceiverMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.InnerReceiverMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ReceiverDispatcherMirror

/**
 * Stands in for a guest's runtime-registered `BroadcastReceiver` in its `LoadedApk` dispatcher. A
 * broadcast the guest addressed to its own package travels addressed to the host (the system knows
 * no other package under the host UID, `VAmIdentityProxy`); natively it would arrive naming the
 * guest, and apps check that — Clash Meta ignores any status broadcast whose package is not its own.
 * So a delivery naming the host is shown to [guest] naming [guestPackage]. Dispatch is otherwise the
 * framework's: [guest] gets this receiver's `PendingResult`, so `goAsync()` and ordered results behave
 * as natively, and the extras unparcel with the guest's classloader.
 */
class GuestRegisteredReceiver private constructor(
    private val guest: BroadcastReceiver,
    private val guestPackage: String,
    private val hostPackage: String,
) : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.`package` == hostPackage) intent.setPackage(guestPackage)
        intent.setExtrasClassLoader(guest.javaClass.classLoader)
        BroadcastReceiverMirror.setPendingResult(guest, BroadcastReceiverMirror.getPendingResult(this))
        try {
            guest.onReceive(context, intent)
        } finally {
            // Taken by goAsync(): the guest finishes it; otherwise the framework does, on return.
            BroadcastReceiverMirror.setPendingResult(this, BroadcastReceiverMirror.getPendingResult(guest))
        }
    }

    companion object {
        /** Put a stand-in into the dispatcher behind [innerReceiver] (an `InnerReceiver`). Idempotent. */
        fun wrap(innerReceiver: Any, guestPackage: String, hostPackage: String) {
            runCatching {
                val dispatcher = InnerReceiverMirror.mDispatcher.get(innerReceiver)?.get() ?: return
                val receiver = ReceiverDispatcherMirror.mReceiver.get(dispatcher) ?: return
                if (receiver is GuestRegisteredReceiver) return
                ReceiverDispatcherMirror.mReceiver.set(dispatcher, GuestRegisteredReceiver(receiver, guestPackage, hostPackage))
            }.onFailure { Log.w(TAG, "guest receiver of $guestPackage left unwrapped", it) }
        }

        private const val TAG = "VesselReceiver"
    }
}
