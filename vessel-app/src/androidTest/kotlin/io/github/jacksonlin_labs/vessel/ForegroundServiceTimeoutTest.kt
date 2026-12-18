/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * P2.3 — the Android 15 `dataSync` FGS time budget (docs/02 §5, [FgsTimeoutGuard][io.github.jacksonlin_labs.vessel.client.service.FgsTimeoutGuard]).
 * A guest Service holds a typed FGS and, like a pre-Android-15 app, never handles `onTimeout`. The
 * platform budget is shortened from 6 h to a few seconds through its own `device_config` knob, so
 * the real system fires the timeout. Expected: the engine stops the guest within the platform's
 * crash window — the guest's `onDestroy` runs in the **same** `:pN` process, which survives (without
 * the guard the platform crashes that whole process).
 */
@RunWith(AndroidJUnit4::class)
class ForegroundServiceTimeoutTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val targetContext get() = instrumentation.targetContext

    @Test fun a_guest_ignoring_its_fgs_timeout_is_stopped_without_crashing_its_process() {
        assumeTrue("FGS type time budgets are Android 15+", Build.VERSION.SDK_INT >= 35)
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(targetContext.packageName, "android.permission.POST_NOTIFICATIONS")

        val held = File(targetContext.cacheDir, "fgs-held-${System.nanoTime()}").also { it.delete() }
        val destroyed = File(targetContext.cacheDir, "fgs-destroyed-${System.nanoTime()}").also { it.delete() }
        shell("device_config put activity_manager $TIMEOUT_KEY $TIMEOUT_MS")
        try {
            // AMS applies device_config asynchronously (slowly right after a cold boot): wait until
            // it reports the shortened budget, or the FGS would be started under the 6 h one.
            val deadline = SystemClock.uptimeMillis() + 30_000L
            while (!shell("dumpsys activity settings").contains("$TIMEOUT_KEY=$TIMEOUT_MS") &&
                SystemClock.uptimeMillis() < deadline
            ) SystemClock.sleep(250)

            val (installed, env) = GuestTestSupport.shared(targetContext)
            val spec = GuestTestSupport.specOf(installed)
            GuestRegistry.register(GuestRegistry.Ref(installed.vuid, spec, env, GuestTestSupport.USER_ID))

            val launch = Intent()
                .setClassName(GuestTestSupport.GUEST_PACKAGE, GuestTestSupport.GUEST_ACTIVITY)
                .putExtra(GuestTestSupport.GUEST_FGS_HOLD_MARKER_EXTRA, held.absolutePath)
                .putExtra(GuestTestSupport.GUEST_DESTROY_MARKER_EXTRA, destroyed.absolutePath)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            assertTrue(VActivityManager.startActivity(targetContext, launch, installed.vuid, spec, env, GuestTestSupport.USER_ID))

            assertTrue("guest did not reach a held dataSync FGS", awaitMarker(held, 45_000L))
            assertTrue(
                "the system must hold the guest as a dataSync FGS: ${held.readText()}",
                held.readText().startsWith("held:type=${android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC}:"),
            )
            val heldPid = held.readText().substringAfterLast(':')
            // The budget accrues while the app is not in the foreground: send the device home.
            shell("input keyevent KEYCODE_HOME")

            // Budget (TIMEOUT_MS) + the engine's grace, well inside the platform's 10 s crash window.
            assertTrue("the engine did not stop the guest after its FGS timeout", awaitMarker(destroyed, 30_000L))
            val destroyedPid = destroyed.readText().substringAfterLast(':')
            assertEquals("the guest must be stopped in its own, still-live process", heldPid, destroyedPid)

            // Past both platform deadlines (10 s timeout crash window; 30 s startForeground window)
            // the :pN process must still be alive.
            SystemClock.sleep(32_000L)
            assertTrue("the :pN process must survive the timeout (pid $heldPid)", File("/proc/$heldPid").exists())
        } finally {
            shell("device_config delete activity_manager $TIMEOUT_KEY")
            GuestRegistry.unregister(GuestTestSupport.GUEST_PACKAGE)
            held.delete()
            destroyed.delete()
        }
    }

    private fun shell(cmd: String): String {
        val pfd: ParcelFileDescriptor = instrumentation.uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { String(it.readBytes()) }
    }

    private fun awaitMarker(marker: File, timeoutMs: Long): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (marker.exists() && marker.length() > 0) return true
            SystemClock.sleep(200)
        }
        return marker.exists() && marker.length() > 0
    }

    private companion object {
        const val TIMEOUT_KEY = "data_sync_fgs_timeout_duration"
        const val TIMEOUT_MS = 5_000L
    }
}
