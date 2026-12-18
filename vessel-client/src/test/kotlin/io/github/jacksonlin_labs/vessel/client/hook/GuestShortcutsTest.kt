/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.hook

import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class GuestShortcutsTest {
    interface Shortcuts { fun requestPinShortcut(pkg: String): Boolean; fun disableShortcuts(pkg: String) }
    class Real : Shortcuts {
        var calls = 0
        override fun requestPinShortcut(pkg: String): Boolean { calls++; return false }
        override fun disableShortcuts(pkg: String) { calls++ }
    }
    @Test fun host_shortcuts_reach_android_after_launch_routing_installs_the_roster() {
        val real = Real()
        val proxy = Proxy.newProxyInstance(Shortcuts::class.java.classLoader, arrayOf(Shortcuts::class.java), GuestShortcuts.handler(real, "host") { false }) as Shortcuts
        assertFalse(proxy.requestPinShortcut("host")); proxy.disableShortcuts("host")
        assertEquals(2, real.calls)
    }
    @Test fun guest_publication_remains_suppressed() {
        val real = Real()
        val proxy = Proxy.newProxyInstance(Shortcuts::class.java.classLoader, arrayOf(Shortcuts::class.java), GuestShortcuts.handler(real, "host") { true }) as Shortcuts
        assertTrue(proxy.requestPinShortcut("guest")); proxy.disableShortcuts("guest")
        assertEquals(0, real.calls)
    }
}
