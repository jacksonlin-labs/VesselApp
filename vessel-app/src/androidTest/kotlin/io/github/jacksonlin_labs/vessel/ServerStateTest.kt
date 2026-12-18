/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.app.ActivityManager
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The `:core` server owns the state every process must agree on (docs/01 §4): the installed set,
 * the `:pN` slot table and the job-id table. Verified across real processes — the launcher (this
 * instrumentation), a guest's `:pN`, and `:core` itself — including a server restart.
 */
@RunWith(AndroidJUnit4::class)
class ServerStateTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val am get() = targetContext.getSystemService(ActivityManager::class.java)

    @Test fun the_guest_process_reports_its_slot_and_its_death_frees_it() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)
        val (installed, env) = GuestTestSupport.shared(targetContext)
        val spec = GuestTestSupport.specOf(installed)
        GuestRegistry.register(GuestRegistry.Ref(installed.vuid, spec, env, GuestTestSupport.USER_ID))
        val vuid = installed.vuid.value
        val marker = File(targetContext.cacheDir, "server-ff-${System.nanoTime()}").also { it.delete() }
        try {
            val launch = Intent()
                .setClassName(GuestTestSupport.GUEST_PACKAGE, GuestTestSupport.GUEST_ACTIVITY)
                .putExtra(GuestTestSupport.GUEST_MARKER_EXTRA, marker.absolutePath)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            assertTrue(VActivityManager.startActivity(targetContext, launch, installed.vuid, spec, env, GuestTestSupport.USER_ID))
            assertTrue("first frame", await { marker.exists() && marker.length() > 0 })
            val guestPid = marker.readText().split(":")[2].toInt()

            // The guest's own process announced itself: the server knows what runs in which slot.
            val slot = VesselServer.activities { it.slotOf(vuid, GuestTestSupport.GUEST_PACKAGE) }
            assertTrue("slot of the guest: $slot", slot >= 0)
            val process = am.runningAppProcesses.single { it.pid == guestPid }.processName
            assertEquals("${targetContext.packageName}:p$slot", process)
            val holder = VesselServer.activities { it.identityOf(slot) }!!
            assertEquals(vuid, holder.getInt("vuid"))

            // The registered guest is in the server's set, readable from any process.
            val record = VesselServer.packages { it.getByVuid(vuid) }?.let(GuestRecord::fromBundle)
            assertEquals(GuestTestSupport.GUEST_PACKAGE, record?.packageName)

            // Its process dies → the server frees the slot (death of the attach token).
            removeStubTasks()
            Process.killProcess(guestPid)
            assertTrue("slot freed after the guest process died", await { VesselServer.activities { it.slotOf(vuid, GuestTestSupport.GUEST_PACKAGE) } < 0 })
        } finally {
            GuestRegistry.unregister(GuestTestSupport.GUEST_PACKAGE)
            marker.delete()
        }
    }

    @Test fun the_server_state_survives_a_server_restart() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)
        val (installed, env) = GuestTestSupport.shared(targetContext)
        GuestRegistry.register(GuestRegistry.Ref(installed.vuid, GuestTestSupport.specOf(installed), env, GuestTestSupport.USER_ID))
        val vuid = installed.vuid.value
        val global = VesselServer.jobs { it.toGlobal(vuid, 42, GuestTestSupport.GUEST_PACKAGE, "x.GuestJob") }
        val otherVuid = io.github.jacksonlin_labs.vessel.core.identity.Vuid(
            VesselServer.packages { it.allocateVuid(io.github.jacksonlin_labs.vessel.core.identity.Vuid.key(GuestTestSupport.GUEST_PACKAGE, null, 1)) },
        )
        GuestRegistry.register(GuestRegistry.Ref(otherVuid, GuestTestSupport.specOf(installed), env, 1))
        val otherGuest = VesselServer.jobs { it.toGlobal(otherVuid.value, 42, GuestTestSupport.GUEST_PACKAGE, "x.OtherJob") }
        assertNotEquals("two guests' job 42 get distinct global ids", global, otherGuest)

        val corePid = VesselServer.packages { it.allocateVuid("probe") }.let {
            am.runningAppProcesses.single { p -> p.processName == "${targetContext.packageName}:core" }.pid
        }
        Process.killProcess(corePid)
        assertTrue("server gone", await { am.runningAppProcesses.none { it.pid == corePid } })

        // The next call restarts :core, which re-reads its persisted tables.
        val after = VesselServer.packages { it.getByVuid(vuid) }?.let(GuestRecord::fromBundle)
        assertEquals(GuestTestSupport.GUEST_PACKAGE, after?.packageName)
        assertEquals(vuid, VesselServer.packages { it.allocateVuid(io.github.jacksonlin_labs.vessel.core.identity.Vuid.key(GuestTestSupport.GUEST_PACKAGE, null)) })
        assertEquals(42, VesselServer.jobs { it.fromGlobal(global) }?.getInt("jobId"))
        VesselServer.jobs { it.forget(vuid, 42); it.forget(otherVuid.value, 42) }
    }

    private fun removeStubTasks() {
        am.appTasks.filter { it.taskInfo?.baseIntent?.component?.className?.contains(".stub.Stub") == true }
            .forEach { runCatching { it.finishAndRemoveTask() } }
    }

    private fun await(timeoutMs: Long = 30_000L, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (runCatching(condition).getOrDefault(false)) return true
            SystemClock.sleep(200)
        }
        return runCatching(condition).getOrDefault(false)
    }
}
