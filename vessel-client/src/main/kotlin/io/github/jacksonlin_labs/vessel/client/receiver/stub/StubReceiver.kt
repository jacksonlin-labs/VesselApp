/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.receiver.stub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.jacksonlin_labs.vessel.client.receiver.GuestReceiverDispatch

/**
 * Host-declared stub receivers, one per `:pN` process (docs/02 §5). Every broadcast meant for a
 * guest receiver — routed system broadcasts, synthesized package broadcasts, a guest's explicit
 * broadcast, a fired `PendingIntent` — arrives here explicitly
 * ([GuestBroadcast][io.github.jacksonlin_labs.vessel.core.broadcast.GuestBroadcast]), which also
 * starts the slot's process when the guest is not running.
 */
open class StubReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = GuestReceiverDispatch.dispatch(this, context, intent)

    class P0 : StubReceiver()
    class P1 : StubReceiver()
    class P2 : StubReceiver()
    class P3 : StubReceiver()
    class P4 : StubReceiver()
    class P5 : StubReceiver()
    class P6 : StubReceiver()
    class P7 : StubReceiver()
}
