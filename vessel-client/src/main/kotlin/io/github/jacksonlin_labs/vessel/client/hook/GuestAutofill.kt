/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.hook

import io.github.jacksonlin_labs.vessel.client.app.HostIdentityHandler
import io.github.jacksonlin_labs.vessel.client.bootstrap.ProcessType
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.compat.mirror.IResultReceiverMirror
import java.lang.reflect.InvocationHandler

/**
 * Autofill is not offered to guests (the capability verdict says so). The service resolves every
 * session's Activity component as an installed package; a guest's is not one, so `startSession`
 * failed in the system and the guest's main thread waited out the 5 s result timeout each time a
 * text field gained focus — ANRs in any app with an input field (Fossify Notes, AnkiDroid's dialogs)
 * on devices with an autofill service enabled. A guest's `addClient` is answered here as "autofill
 * disabled", so the client never starts a session; anything else runs under the host identity.
 * Routing sessions as Vessel instead would let a password manager fill Vessel's own entries.
 */
object GuestAutofill {

    fun handler(real: Any, hostPackage: String, guestProcess: () -> Boolean = {
        VesselCore.identity.type == ProcessType.GUEST
    }): InvocationHandler {
        val identity = HostIdentityHandler(real, hostPackage)
        return InvocationHandler { proxy, method, args ->
            // Vessel's own screens keep ordinary autofill.
            if (method.name == "addClient" && guestProcess()) {
                // The result receiver is the last argument on every supported level; flags 0 = disabled.
                val receiver = args?.lastOrNull { it != null && IResultReceiverMirror.type.isInstance(it) }
                if (receiver != null) {
                    IResultReceiverMirror.send(receiver, 0)
                    return@InvocationHandler null
                }
            }
            identity.invoke(proxy, method, args)
        }
    }
}
