/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Multi-process guests (docs/01 §2): a guest component declaring `android:process` runs in its own
 * guest process — its own `:pN` slot — not the caller's.
 *
 *  - The guest binds its `:remote` Service: the Service runs in a different process, sees its process
 *    name as the guest declared it (`<pkg>:remote`, not the host's `:pN`), and the guest's
 *    `onServiceConnected` hears the guest's own component, not the host stub's (the binder-level
 *    `IServiceConnection` forwarder).
 *  - The guest starts its `:remote2` Activity: it reaches `onResume` in yet another process.
 */
@RunWith(AndroidJUnit4::class)
class MultiProcessTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val pkg = GuestTestSupport.GUEST_PACKAGE

    @Test fun a_guest_service_and_activity_in_their_own_processes_run_in_their_own_slots() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)
        val (installed, env) = GuestTestSupport.shared(targetContext)
        val spec = GuestTestSupport.specOf(installed)
        GuestRegistry.register(GuestRegistry.Ref(installed.vuid, spec, env, GuestTestSupport.USER_ID))
        val bind = File(targetContext.cacheDir, "mp-bind-${System.nanoTime()}").also { it.delete() }
        val activity = File(targetContext.cacheDir, "mp-act-${System.nanoTime()}").also { it.delete() }
        try {
            val launch = Intent()
                .setClassName(pkg, GuestTestSupport.GUEST_ACTIVITY)
                .putExtra(REMOTE_BIND_EXTRA, bind.absolutePath)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            assertTrue(VActivityManager.startActivity(targetContext, launch, installed.vuid, spec, env, GuestTestSupport.USER_ID))
            assertTrue("the :remote service bound", await { bind.length() > 0 })

            // remote-bind|<name>|<remotePid>|<remoteProcess>|<myPid>|<myProcess>
            val (_, name, remotePid, remoteProcess, myPid, myProcess) = bind.readText().split("|").let { Six(it) }
            assertEquals("the connection hears the guest component", "$pkg/.GuestRemoteService", name)
            assertNotEquals("the :remote service runs in its own process", myPid, remotePid)
            assertEquals("the guest sees its declared process name", "$pkg:remote", remoteProcess)
            assertEquals("...and its main process as its package", pkg, myProcess)

            val vuid = installed.vuid.value
            val mainSlot = VesselServer.activities { it.slotOf(vuid, pkg) }
            val remoteSlot = VesselServer.activities { it.slotOf(vuid, "$pkg:remote") }
            assertTrue("each process has its own slot: $mainSlot / $remoteSlot", mainSlot >= 0 && remoteSlot >= 0 && mainSlot != remoteSlot)

            val second = Intent()
                .setClassName(pkg, GuestTestSupport.GUEST_ACTIVITY)
                .putExtra(REMOTE_ACTIVITY_EXTRA, activity.absolutePath)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            assertTrue(VActivityManager.startActivity(targetContext, second, installed.vuid, spec, env, GuestTestSupport.USER_ID))
            assertTrue("the :remote2 activity resumed", await { activity.length() > 0 })
            val a = activity.readText().split("|")
            assertEquals("remote-activity", a[0])
            assertEquals("$pkg:remote2", a[3])
            assertNotEquals("the :remote2 activity runs in its own process", myPid, a[2])
            assertNotEquals("...apart from the :remote service too", remotePid, a[2])
        } finally {
            GuestRegistry.unregister(pkg)
            bind.delete()
            activity.delete()
        }
    }

    private fun await(timeoutMs: Long = 45_000L, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            SystemClock.sleep(200)
        }
        return condition()
    }

    /** The six fields of the remote-bind marker. */
    private class Six(val f: List<String>) {
        init { require(f.size == 6) { "malformed marker: $f" } }
        operator fun component1() = f[0]
        operator fun component2() = f[1]
        operator fun component3() = f[2]
        operator fun component4() = f[3]
        operator fun component5() = f[4]
        operator fun component6() = f[5]
    }

    private companion object {
        const val REMOTE_BIND_EXTRA = "vessel.test.remote_bind_marker"
        const val REMOTE_ACTIVITY_EXTRA = "vessel.test.remote_activity_marker"
    }
}
