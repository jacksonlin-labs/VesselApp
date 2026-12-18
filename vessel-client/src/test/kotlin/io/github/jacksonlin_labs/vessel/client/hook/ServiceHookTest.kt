/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.hook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.InvocationHandler

/**
 * The install mechanics of a [ServiceHook] (docs/02 §2), exercised on the JVM with a fake seam and
 * a plain interface — no framework needed. The real singletons are covered end to end by the
 * on-device activity-launch and identity tests that now route through the registry.
 */
class ServiceHookTest {

    private interface Echo {
        fun echo(s: String): String
    }

    /** A [ClientSeam] over an in-memory slot, recording what the hook writes back. */
    private class FakeSeam(var value: Any?) : ClientSeam {
        var replacements = 0
        override fun current(): Any? = value
        override fun replace(proxy: Any) {
            replacements++
            value = proxy
        }
    }

    @Test fun a_hook_whose_seam_is_not_ready_is_not_installed() {
        val hook = ServiceHook("x", FakeSeam(null)) { InvocationHandler { _, _, _ -> null } }
        assertFalse("install should fail while the seam is null", hook.install())
        assertFalse(hook.installed)
    }

    @Test fun install_replaces_the_client_with_a_dispatching_proxy() {
        val real = object : Echo {
            override fun echo(s: String) = "real:$s"
        }
        val seam = FakeSeam(real)
        val hook = ServiceHook("x", seam) { target ->
            InvocationHandler { _, method, args -> "proxy:" + method.invoke(target, *(args ?: emptyArray())) }
        }

        assertTrue(hook.install())
        assertTrue(hook.installed)
        val proxy = seam.value as Echo
        assertEquals("proxy:real:hi", proxy.echo("hi"))
    }

    @Test fun install_is_idempotent() {
        val real = object : Echo {
            override fun echo(s: String) = s
        }
        val seam = FakeSeam(real)
        val hook = ServiceHook("x", seam) { target ->
            InvocationHandler { _, method, args -> method.invoke(target, *(args ?: emptyArray())) }
        }

        assertTrue(hook.install())
        assertTrue(hook.install()) // second call is a no-op
        assertEquals("the client must be replaced exactly once", 1, seam.replacements)
    }

    @Test fun install_reasserts_when_the_framework_puts_a_fresh_client_back() {
        // A fast-path cache filled after our install (docs/02 §2) must not slip past the proxy.
        val first = object : Echo {
            override fun echo(s: String) = "first:$s"
        }
        val second = object : Echo {
            override fun echo(s: String) = "second:$s"
        }
        val seam = FakeSeam(first)
        val hook = ServiceHook("x", seam) { target ->
            InvocationHandler { _, method, args -> "proxy:" + method.invoke(target, *(args ?: emptyArray())) }
        }

        assertTrue(hook.install())
        seam.value = second // the framework overwrote the seam with a new real client
        assertTrue(hook.install())
        assertEquals(2, seam.replacements)
        assertEquals("proxy:second:hi", (seam.value as Echo).echo("hi"))
    }
}
