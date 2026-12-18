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
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Gate G0: a trivial guest Activity launches and reaches first frame
 * inside Vessel on an API-34 emulator. End to end, this exercises every launch-path piece —
 * install the guest, the outbound rewrite onto a host stub, the real system scheduling the stub
 * into a fresh `:pN` process, that process bootstrapping and installing the inbound hook, the
 * hook binding the guest Application and restoring the real intent/`ActivityInfo`, and finally the
 * guest Activity running its own code to `onResume`.
 *
 * The guest signals first frame across the process boundary by writing a marker file whose path
 * the launcher passes in the launch intent; the test polls for it.
 */
@BetaWatch
@RunWith(AndroidJUnit4::class)
class GuestLaunchTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun guest_activity_reaches_first_frame_inside_vessel() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)

        val marker = File(targetContext.cacheDir, "g0-marker-${System.nanoTime()}").also { it.delete() }
        try {
            val (installed, env) = GuestTestSupport.shared(targetContext)
            GuestRegistry.register(
                GuestRegistry.Ref(installed.vuid, GuestTestSupport.specOf(installed), env, GuestTestSupport.USER_ID),
            )

            val launch = Intent()
                .setClassName(GuestTestSupport.GUEST_PACKAGE, GuestTestSupport.GUEST_ACTIVITY)
                .putExtra(GuestTestSupport.GUEST_MARKER_EXTRA, marker.absolutePath)
                // MULTIPLE_TASK: force a fresh instance so onResume re-fires even if a prior test
                // left a guest activity running in the reused :pN process.
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)

            val started = VActivityManager.startActivity(
                targetContext, launch, installed.vuid, GuestTestSupport.specOf(installed), env, GuestTestSupport.USER_ID,
            )
            assertTrue("the stub pool must yield a slot for the launch", started)

            assertTrue(
                "guest Activity did not reach onResume (no first-frame marker within timeout)",
                awaitMarker(marker),
            )

            // The guest writes "resumed:<its getPackageName()>:<pid>". Identity subsystem (docs/02
            // §4): the guest must see ITS OWN package, not the host, while OS calls carried the host.
            val marked = marker.readText()
            assertTrue(
                "guest should see its own package name, got: $marked",
                marked.contains("resumed:${GuestTestSupport.GUEST_PACKAGE}:"),
            )
            assertFalse(
                "guest must not report the host package name: $marked",
                marked.contains("resumed:${targetContext.packageName}:"),
            )
        } finally {
            GuestRegistry.unregister(GuestTestSupport.GUEST_PACKAGE)
            marker.delete()
        }
    }

    private fun awaitMarker(marker: File, timeoutMs: Long = 45_000L): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (marker.exists() && marker.length() > 0) return true
            SystemClock.sleep(100)
        }
        return marker.exists() && marker.length() > 0
    }
}
