/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.hook

import io.github.jacksonlin_labs.vessel.hook.proxy.BinderProxies
import io.github.jacksonlin_labs.vessel.hook.proxy.InvocationStub
import io.github.jacksonlin_labs.vessel.hook.proxy.MethodProxy
import io.github.jacksonlin_labs.vessel.hook.proxy.StringArgRewriteProxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.lang.reflect.Method

/** Dynamic-proxy dispatch and argument rewriting (docs/02 §2), via a plain interface. */
class BinderProxyTest {

    /** Stands in for a system-service IInterface. */
    interface Service {
        fun callerOf(pkg: String): String
        fun add(a: Int, b: Int): Int
        fun boom(): Nothing
    }

    private class RealService : Service {
        override fun callerOf(pkg: String) = "caller=$pkg"
        override fun add(a: Int, b: Int) = a + b
        override fun boom(): Nothing = throw IllegalStateException("real failure")
    }

    private fun proxy(stub: InvocationStub): Service =
        BinderProxies.create(arrayOf(Service::class.java), stub) as Service

    @Test fun a_proxied_method_rewrites_its_string_argument() {
        val stub = InvocationStub(RealService())
            .addProxy(StringArgRewriteProxy("callerOf", mapOf("guest.pkg" to "host.pkg")))
        assertEquals("caller=host.pkg", proxy(stub).callerOf("guest.pkg"))
    }

    @Test fun an_unproxied_method_passes_straight_through() {
        val stub = InvocationStub(RealService())
            .addProxy(StringArgRewriteProxy("callerOf", mapOf("guest.pkg" to "host.pkg")))
        assertEquals(7, proxy(stub).add(3, 4))
    }

    @Test fun a_custom_proxy_can_adjust_the_result() {
        val doubling = object : MethodProxy() {
            override val name = "add"
            override fun invoke(target: Any?, method: Method, args: Array<Any?>) =
                (callThrough(target, method, args) as Int) * 2
        }
        val stub = InvocationStub(RealService()).addProxy(doubling)
        assertEquals(14, proxy(stub).add(3, 4))
    }

    @Test fun a_proxy_returning_null_does_not_also_call_the_real_method() {
        var realCalls = 0
        val real = object : Service by RealService() {
            override fun callerOf(pkg: String): String { realCalls++; return "real" }
        }
        val swallow = object : MethodProxy() {
            override val name = "callerOf"
            override fun invoke(target: Any?, method: Method, args: Array<Any?>): Any? = null
        }
        val result = runCatching { proxy(InvocationStub(real).addProxy(swallow)).callerOf("x") }
        assertEquals("the proxy's null is the answer", 0, realCalls)
        assertTrue("null for a non-null return surfaces as the proxy's result", result.isFailure || result.getOrNull() == null)
    }

    @Test fun the_real_exception_is_rethrown_unwrapped() {
        val service = proxy(InvocationStub(RealService()))
        try {
            service.boom()
            fail("expected the real IllegalStateException to propagate")
        } catch (e: IllegalStateException) {
            assertEquals("real failure", e.message)
        }
    }
}
