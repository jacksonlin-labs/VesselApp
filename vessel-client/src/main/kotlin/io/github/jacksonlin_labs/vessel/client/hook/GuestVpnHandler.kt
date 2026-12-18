/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.hook

import io.github.jacksonlin_labs.vessel.client.bootstrap.GuestProcess
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * The guest's `IVpnManager`: each call is decided by [GuestVpnPolicy]. A pass-through call goes to
 * [real] with the guest's own arguments — deliberately not the host-identity rewrite every other
 * system-service hook applies.
 */
internal class GuestVpnHandler(private val real: Any) : InvocationHandler {
    override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
        if (method.declaringClass == Any::class.java || method.name == "asBinder") return forward(method, args)
        return when (val decision = GuestVpnPolicy.decide(method.name)) {
            GuestVpnPolicy.Decision.PassThrough -> forward(method, args)
            is GuestVpnPolicy.Decision.Answer -> decision.value.also { if (method.name in VPN_STARTS) reportRefusal() }
            GuestVpnPolicy.Decision.Refuse -> throw SecurityException("Apps inside Vessel cannot change VPN settings")
        }
    }

    /** Tell :core this instance wanted a system VPN: an exit app in VPN mode then never starts its engine. */
    private fun reportRefusal() {
        val vuid = GuestProcess.current?.first ?: return
        runCatching { VesselServer.net { it.vpnRefused(vuid) } }
    }

    private fun forward(method: Method, args: Array<Any?>?): Any? = try {
        method.invoke(real, *(args ?: emptyArray()))
    } catch (e: InvocationTargetException) {
        throw e.cause ?: e
    }

    private companion object {
        val VPN_STARTS = setOf("prepareVpn", "establishVpn")
    }
}
