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
 * P1.2 bound services (docs/02 §5): a guest that binds its **own** Service connects to it inside
 * Vessel. The guest Activity launches, binds `GuestService`; the `IActivityManager` proxy reroutes
 * the bind onto the host stub Service; the framework then instantiates the guest Service
 * (`CREATE_SERVICE` substitution) and calls its `onBind` from the guest classloader, seeing the
 * guest's own package. (The client-side `onServiceConnected` callback and rewriting the reported
 * `ComponentName` to the guest's — which needs a binder-level `IServiceConnection` wrapper — are
 * later refinements; this asserts the service-side bind path.)
 */
@RunWith(AndroidJUnit4::class)
class BoundServiceTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun guest_binds_its_own_service_and_onbind_runs_inside_vessel() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)

        val bindMarker = File(targetContext.cacheDir, "bind-marker-${System.nanoTime()}").also { it.delete() }
        try {
            val (installed, env) = GuestTestSupport.shared(targetContext)
            GuestRegistry.register(
                GuestRegistry.Ref(installed.vuid, GuestTestSupport.specOf(installed), env, GuestTestSupport.USER_ID),
            )

            val launch = Intent()
                .setClassName(GuestTestSupport.GUEST_PACKAGE, GuestTestSupport.GUEST_ACTIVITY)
                .putExtra(GuestTestSupport.GUEST_BIND_MARKER_EXTRA, bindMarker.absolutePath)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            assertTrue(
                VActivityManager.startActivity(
                    targetContext, launch, installed.vuid, GuestTestSupport.specOf(installed), env, GuestTestSupport.USER_ID,
                ),
            )

            assertTrue(
                "guest Service.onBind did not run (no marker within timeout)",
                awaitMarker(bindMarker),
            )
            assertTrue(
                "onBind should run inside the guest, seeing its own package: ${bindMarker.readText()}",
                bindMarker.readText().contains("bound:${GuestTestSupport.GUEST_PACKAGE}:"),
            )
        } finally {
            GuestRegistry.unregister(GuestTestSupport.GUEST_PACKAGE)
            bindMarker.delete()
        }
    }

    private fun awaitMarker(marker: File, timeoutMs: Long = 45_000L): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (marker.exists() && marker.length() > 0) return true
            SystemClock.sleep(300)
        }
        return marker.exists() && marker.length() > 0
    }
}
