/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.Intent
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.core.process.IsolatedInstances
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Isolated-service instances (docs/10 §6): one declared Service gets a separate `:pN` process per
 * instance, binder-delivered file descriptors survive, and stopped or killed instances bind again.
 *
 *  - Filling the eight-slot pool pins each connected instance; the main process holds one slot.
 *    If other protected slots prevent seven instances from binding, the instances that did bind
 *    stay pinned and the extra bind must still fail inside Vessel, leaving the main process alive.
 *  - These processes share the host UID: the isolated flag is recorded as degraded (docs/10 §13).
 */
@RunWith(AndroidJUnit4::class)
class IsolatedServiceDeviceTest {
    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val pkg = GuestTestSupport.GUEST_PACKAGE
    @Before fun set_up() {
        HiddenApiGate.unseal()
        GuestTestSupport.stopGuests(targetContext)
        VActivityManager.install(targetContext)
    }

    @After fun tear_down() {
        GuestTestSupport.stopGuests(targetContext)
    }

    @Test fun instances_of_one_isolated_service_run_in_separate_processes() = withGuest { guest ->
        guest.ops("bind:a,bind:b")
        val a = guest.connected("a")
        val b = guest.connected("b")
        assertNotEquals("instances have separate processes", a.pid, b.pid)
        assertNotEquals("a runs apart from the guest main process", guest.mainPid, a.pid)
        assertNotEquals("b runs apart from the guest main process", guest.mainPid, b.pid)
        assertEquals("$pkg:iso", a.process)
        assertEquals("$pkg:iso", b.process)
        val slotA = guest.slot("a")
        val slotB = guest.slot("b")
        assertTrue("both instance slots exist: $slotA / $slotB", slotA >= 0 && slotB >= 0)
        assertNotEquals("each instance owns its slot", slotA, slotB)
        Log.i(TAG, "isolated flags: a=${a.isolated}, b=${b.isolated}")
        // Vessel runs these degraded under the host UID, without isolated UID semantics (docs/10 §13).
        assertEquals(0, a.isolated)
        assertEquals(0, b.isolated)
    }

    @Test fun file_descriptors_reach_the_isolated_instance() = withGuest { guest ->
        guest.ops("bind:c")
        assertEquals("fd-c-0,fd-c-1,bundle-c", guest.connected("c").fdText)
    }

    @Test fun an_unbound_instance_ends_and_binds_again() = withGuest { guest ->
        guest.ops("bind:d")
        val first = guest.connected("d")
        guest.unbind("d")
        assertTrue("unbinding ends the process and frees its slot", await(15_000L) {
            !File("/proc/${first.pid}").exists() && guest.slot("d") == -1
        })
        guest.ops("bind:d")
        val second = guest.connected("d", afterPid = first.pid)
        assertNotEquals("rebinding starts a fresh process", first.pid, second.pid)
    }

    @Test fun a_killed_instance_binds_again() = withGuest { guest ->
        guest.ops("bind:e")
        val first = guest.connected("e")
        Process.killProcess(first.pid)
        guest.expect("disconnected", "e")
        val restarted = await(20_000L) { guest.connections("e").any { it.pid != first.pid } }
        if (restarted) {
            Log.i(TAG, "e reconnected through the system restart")
        } else {
            Log.i(TAG, "e requires explicit unbind and rebind")
            guest.unbind("e")
            guest.ops("bind:e")
        }
        assertNotEquals("a new process connects after the kill", first.pid, guest.connected("e", afterPid = first.pid).pid)
    }

    @Test fun with_no_slot_to_grant_the_bind_fails_inside_vessel() = withGuest { guest ->
        for (i in 1..7) {
            val name = "x$i"
            guest.ops("bind:$name")
            if (guest.expect("bindResult", name).fields.single() == "false") break
            guest.connected(name)
            guest.pin(name)
            if ((1..i).count { guest.slot("x$it") >= 0 } == 7) break
        }
        guest.ops("bind:xlast")
        assertEquals("Vessel refuses the bind when it cannot grant a slot", "false", guest.expect("bindResult", "xlast").fields.single())
        assertFalse("a refused bind must never connect", await(5_000L) {
            guest.assertNoErrors()
            guest.connections("xlast").isNotEmpty()
        })
        assertTrue("the guest main process survives exhaustion", File("/proc/${guest.mainPid}").exists())
        val mainSlot = VesselServer.activities { it.slotOf(guest.vuid, pkg) }
        assertTrue("the main process retains its slot", mainSlot >= 0)
        val identity = VesselServer.activities { it.identityOf(mainSlot) }!!
        assertEquals(guest.vuid, identity.getInt("vuid"))
        assertEquals(pkg, identity.getString("process"))
    }

    private fun withGuest(test: (Guest) -> Unit) {
        val (installed, env) = GuestTestSupport.shared(targetContext)
        val spec = GuestTestSupport.specOf(installed)
        GuestRegistry.register(GuestRegistry.Ref(installed.vuid, spec, env, GuestTestSupport.USER_ID))
        val marker = File(targetContext.cacheDir, "isolated-${System.nanoTime()}")
        val mainMarker = File(targetContext.cacheDir, "isolated-main-${System.nanoTime()}")
        val launch: (String) -> Unit = { ops ->
            val intent = Intent()
                .setClassName(pkg, GuestTestSupport.GUEST_ACTIVITY)
                .putExtra(ISOLATED_MARKER_EXTRA, marker.absolutePath)
                .putExtra(ISOLATED_OPS_EXTRA, ops)
                .putExtra(GuestTestSupport.GUEST_MARKER_EXTRA, mainMarker.absolutePath)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            assertTrue("deliver isolated-service ops: $ops", VActivityManager.startActivity(
                targetContext, intent, installed.vuid, spec, env, GuestTestSupport.USER_ID,
            ))
        }
        val guest = Guest(installed.vuid.value, marker, mainMarker, launch)
        try {
            guest.ops("")
            assertTrue("the guest main activity resumed", await { mainMarker.length() > 0 })
            assertTrue("the guest main pid is valid", guest.mainPid > 0)
            test(guest)
        } finally {
            try {
                guest.close()
            } finally {
                GuestRegistry.unregister(pkg)
                marker.delete()
                mainMarker.delete()
            }
        }
    }

    private inner class Guest(
        val vuid: Int,
        private val marker: File,
        private val mainMarker: File,
        private val launch: (String) -> Unit,
    ) {
        private val bound = linkedSetOf<String>()
        private val pinned = linkedSetOf<String>()
        val mainPid by lazy { mainMarker.readText().split(':', limit = 4)[2].toInt() }

        fun ops(ops: String) {
            ops.split(',').filter { it.startsWith("bind:") }.forEach { bound += it.substringAfter(':') }
            launch(ops)
        }

        fun slot(name: String) = VesselServer.activities { it.slotOf(vuid, key(name)) }

        fun pin(name: String) {
            pinned += name
            VesselServer.activities { it.setPinned(vuid, key(name), true) }
        }

        // Ignore an unfinished final line while the guest is appending and flushing its next event.
        private fun events(): List<Event> {
            val text = if (marker.exists()) marker.readText() else ""
            return text.substringBeforeLast('\n', "").lineSequence().filter { it.isNotEmpty() }.map { line ->
                val fields = line.split('|')
                require(fields.size >= 2) { "malformed isolated marker: $line" }
                Event(fields[0], fields[1], fields.drop(2))
            }.toList()
        }

        fun assertNoErrors() {
            val errors = events().filter { it.type == "error" }
            assertTrue("guest isolated-service errors: $errors", errors.isEmpty())
        }

        fun expect(type: String, name: String): Event {
            assertTrue("expected $type|$name; marker=${events()}", await {
                assertNoErrors()
                events().any { it.type == type && it.name == name }
            })
            return events().first { it.type == type && it.name == name }
        }

        fun connections(name: String) = events().filter { it.type == "connected" && it.name == name }

        fun connected(name: String, afterPid: Int? = null): Event {
            assertTrue("expected a connection for $name after pid $afterPid; marker=${events()}", await {
                assertNoErrors()
                connections(name).any { it.pid != afterPid }
            })
            assertEquals("true", expect("bindResult", name).fields.single())
            return connections(name).first { it.pid != afterPid }
        }

        fun unbind(name: String) {
            val before = events().count { it.type == "unbound" && it.name == name }
            ops("unbind:$name")
            assertTrue("unbound $name", await {
                assertNoErrors()
                events().count { it.type == "unbound" && it.name == name } > before
            })
            bound -= name
        }

        fun close() {
            val failures = mutableListOf<Throwable>()
            pinned.forEach { name ->
                runCatching { VesselServer.activities { it.setPinned(vuid, key(name), false) } }
                    .onFailure { failures += it }
            }
            // Send every unbind even if a previous operation failed; old error events must not
            // interrupt cleanup. Include false-result binds, whose connections the framework tracks.
            if (bound.isNotEmpty()) runCatching {
                val before = bound.associateWith { name -> events().count { it.type == "unbound" && it.name == name } }
                ops(bound.joinToString(",") { "unbind:$it" })
                assertTrue("all attempted instances unbound; marker=${events()}", await {
                    val events = events()
                    before.all { (name, count) -> events.count { it.type == "unbound" && it.name == name } > count }
                })
                bound.clear()
            }.onFailure { failures += it }
            failures.firstOrNull()?.let { failure ->
                failures.drop(1).forEach { failure.addSuppressed(it) }
                throw failure
            }
        }
    }

    private data class Event(val type: String, val name: String, val fields: List<String>) {
        val pid get() = fields[0].toInt()
        val process get() = fields[1]
        val isolated get() = fields[2].toInt()
        val fdText get() = fields[3]
    }

    private fun key(name: String) = IsolatedInstances.key("$pkg:iso", name)

    private fun await(timeoutMs: Long = 45_000L, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            SystemClock.sleep(200)
        }
        return condition()
    }

    private companion object {
        const val TAG = "IsolatedServiceTest"
        const val ISOLATED_MARKER_EXTRA = "vessel.test.isolated_marker"
        const val ISOLATED_OPS_EXTRA = "vessel.test.isolated_ops"
    }
}
