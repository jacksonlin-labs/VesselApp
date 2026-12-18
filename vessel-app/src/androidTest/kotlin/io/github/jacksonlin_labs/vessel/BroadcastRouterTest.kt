/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.Manifest
import android.app.AlarmManager
import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import io.github.jacksonlin_labs.vessel.pm.install.InstallResult
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.TimeZone

/**
 * Broadcasts to guest receivers (docs/02 §5), which the real system cannot deliver because it has
 * never heard of them:
 *
 *  - a guest's explicit broadcast to its own receiver, and a broadcast `PendingIntent` for it that
 *    the system fires — both rerouted to the guest's stub receiver;
 *  - a real system broadcast (`TIMEZONE_CHANGED`) reaching a guest's **static** receiver while the
 *    guest is not running — the router in `:core` wakes the guest's `:pN` for it;
 *  - `MY_PACKAGE_REPLACED`, synthesized when a guest is reinstalled.
 *
 * The guest's system receiver logs each delivery to `broadcasts.log` in its own files dir.
 */
@RunWith(AndroidJUnit4::class)
class BroadcastRouterTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val targetContext get() = instrumentation.targetContext
    private val pkg = GuestTestSupport.GUEST_PACKAGE

    @Test fun a_guests_explicit_broadcast_and_broadcast_pending_intent_reach_its_own_receiver() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)
        val (installed, env) = GuestTestSupport.shared(targetContext)
        val spec = GuestTestSupport.specOf(installed)
        GuestRegistry.register(GuestRegistry.Ref(installed.vuid, spec, env, GuestTestSupport.USER_ID))
        val explicit = File(targetContext.cacheDir, "bcast-explicit-${System.nanoTime()}").also { it.delete() }
        val pending = File(targetContext.cacheDir, "bcast-pending-${System.nanoTime()}").also { it.delete() }
        try {
            val launch = Intent()
                .setClassName(pkg, GuestTestSupport.GUEST_ACTIVITY)
                .putExtra(EXPLICIT_EXTRA, explicit.absolutePath)
                .putExtra(PENDING_EXTRA, pending.absolutePath)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            assertTrue(VActivityManager.startActivity(targetContext, launch, installed.vuid, spec, env, GuestTestSupport.USER_ID))
            assertTrue("explicit broadcast to the guest's receiver", await { explicit.length() > 0 })
            assertTrue("the guest receiver sees its own package: ${explicit.readText()}", explicit.readText().startsWith("received:$pkg:"))
            assertTrue("broadcast PendingIntent fired by the system", await { pending.length() > 0 })
            assertTrue(pending.readText().startsWith("received:$pkg:"))
        } finally {
            GuestRegistry.unregister(pkg)
            explicit.delete()
            pending.delete()
        }
    }

    @Test fun a_system_broadcast_wakes_a_guest_that_is_not_running() {
        HiddenApiGate.unseal()
        val (installed, env) = GuestTestSupport.shared(targetContext)
        // Registering publishes the guest to the server's set, whose router then routes for its receivers.
        GuestRegistry.register(GuestRegistry.Ref(installed.vuid, GuestTestSupport.specOf(installed), env, GuestTestSupport.USER_ID))
        val log = logOf(env)
        val original = TimeZone.getDefault().id
        try {
            stopGuests()
            log.delete()
            val other = if (original == "America/New_York") "Asia/Tokyo" else "America/New_York"
            setTimeZone(other)
            // API 33 and lower dispatch background broadcasts through the serial legacy queue: on a busy
            // device TIMEZONE_CHANGED waited 22 s before it reached its ~33 manifest receivers.
            val timeout = if (android.os.Build.VERSION.SDK_INT <= 33) 90_000L else 45_000L
            assertTrue("TIMEZONE_CHANGED reached the guest's static receiver: ${readLog(log)}", await(timeout) { readLog(log).contains("$TIMEZONE_CHANGED:$pkg:") })
            val line = readLog(log).lines().first { it.startsWith("$TIMEZONE_CHANGED:") }
            // <action>:<pkg>:<pid>:<process> — a woken guest process (not this one), which sees its own
            // process name: its package (Application.getProcessName, docs/02 §4).
            val pid = line.removePrefix("$TIMEZONE_CHANGED:$pkg:").substringBefore(':').toInt()
            assertTrue("it ran in a woken guest process, not the instrumentation: $line", pid != android.os.Process.myPid())
            assertTrue("the guest sees its own process name: $line", line.endsWith(":$pkg"))
            val process = targetContext.getSystemService(android.app.ActivityManager::class.java).runningAppProcesses
                ?.firstOrNull { it.pid == pid }?.processName
            assertTrue("...while the OS runs it in a host :pN: $process", process == null || process.startsWith("${targetContext.packageName}:p"))
        } finally {
            setTimeZone(original)
            GuestRegistry.unregister(pkg)
        }
    }

    @Test fun a_reinstalled_guest_gets_my_package_replaced() {
        HiddenApiGate.unseal()
        val (installed, env) = GuestTestSupport.shared(targetContext)
        GuestRegistry.register(GuestRegistry.Ref(installed.vuid, GuestTestSupport.specOf(installed), env, GuestTestSupport.USER_ID))
        val server = io.github.jacksonlin_labs.vessel.core.server.VesselServer
        val record = checkNotNull(server.packages { it.getByVuid(installed.vuid.value) })
        val log = logOf(env)
        try {
            stopGuests()
            SystemClock.sleep(1_000)
            log.delete()
            // Exercise replacement delivery for the same registered instance. Moving this fixture
            // into the production root would now violate transactional storage ownership.
            server.packages { it.packageInstalled(record) }
            assertTrue("MY_PACKAGE_REPLACED synthesized: ${readLog(log)}", await(45_000L) { readLog(log).contains("$MY_PACKAGE_REPLACED:$pkg:") })
        } finally {
            GuestRegistry.unregister(pkg)
        }
    }

    private fun logOf(env: VEnvironment) = File(env.dataDir(GuestTestSupport.USER_ID, pkg), "files/broadcasts.log")

    private fun readLog(log: File) = if (log.exists()) log.readText() else ""

    private fun setTimeZone(id: String) {
        instrumentation.uiAutomation.adoptShellPermissionIdentity(Manifest.permission.SET_TIME_ZONE)
        try {
            targetContext.getSystemService(AlarmManager::class.java).setTimeZone(id)
        } finally {
            instrumentation.uiAutomation.dropShellPermissionIdentity()
        }
    }

    private fun stopGuests() = GuestTestSupport.stopGuests(targetContext)

    private fun await(timeoutMs: Long = 30_000L, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            SystemClock.sleep(200)
        }
        return condition()
    }

    private companion object {
        const val EXPLICIT_EXTRA = "vessel.test.explicit_bcast_marker"
        const val PENDING_EXTRA = "vessel.test.pending_bcast_marker"
        const val TIMEZONE_CHANGED = "android.intent.action.TIMEZONE_CHANGED"
        const val MY_PACKAGE_REPLACED = "android.intent.action.MY_PACKAGE_REPLACED"
    }
}
