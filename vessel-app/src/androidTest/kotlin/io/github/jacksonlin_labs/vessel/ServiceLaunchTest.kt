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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * P1.2 service multiplexer (docs/02 §5): a guest that starts its **own** Service reaches that
 * Service's `onStartCommand` inside Vessel. Exercises the whole started-service path — the guest
 * Activity launches (G0), calls `startService`, the `IActivityManager` proxy reroutes it onto a
 * host stub Service, the real system schedules it into the guest's `:pN`, and the inbound hooks
 * substitute the guest `ServiceInfo` (`CREATE_SERVICE`) and restore the real intent (`SERVICE_ARGS`)
 * so the framework runs the guest Service from the guest classloader.
 *
 * The guest Service signals success by writing a marker; the test polls for it and confirms the
 * Service also sees the guest's own package name.
 */
@RunWith(AndroidJUnit4::class)
class ServiceLaunchTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun guest_started_service_reaches_on_start_command() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)

        val serviceMarker = File(targetContext.cacheDir, "svc-marker-${System.nanoTime()}").also { it.delete() }
        try {
            val (installed, env) = GuestTestSupport.shared(targetContext)
            GuestRegistry.register(
                GuestRegistry.Ref(installed.vuid, GuestTestSupport.specOf(installed), env, GuestTestSupport.USER_ID),
            )

            val launch = Intent()
                .setClassName(GuestTestSupport.GUEST_PACKAGE, GuestTestSupport.GUEST_ACTIVITY)
                // The Activity forwards this to startService(GuestService) once it is running.
                .putExtra(GuestTestSupport.GUEST_SERVICE_MARKER_EXTRA, serviceMarker.absolutePath)
                // MULTIPLE_TASK: fresh instance so onResume re-fires in a reused :pN process.
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)

            assertTrue(
                "launch must route to a stub slot",
                VActivityManager.startActivity(
                    targetContext, launch, installed.vuid, GuestTestSupport.specOf(installed), env, GuestTestSupport.USER_ID,
                ),
            )

            assertTrue(
                "guest Service did not reach onStartCommand (no marker within timeout)",
                awaitMarker(serviceMarker),
            )
            assertTrue(
                "the guest Service should see its own package name: ${serviceMarker.readText()}",
                serviceMarker.readText().contains("started:${GuestTestSupport.GUEST_PACKAGE}:"),
            )
        } finally {
            GuestRegistry.unregister(GuestTestSupport.GUEST_PACKAGE)
            serviceMarker.delete()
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
