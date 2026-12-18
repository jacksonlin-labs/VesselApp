/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.client.service.StubServicePolicy
import io.github.jacksonlin_labs.vessel.core.process.StubProcessPool
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import io.github.jacksonlin_labs.vessel.pm.install.FgsTypePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * P1.2 foreground services with FGS types (Android 14, docs/02 §5). A guest Service promotes itself
 * to the foreground with a typed `startForeground`. Because the guest Service runs as the host stub
 * Service — which declares `foregroundServiceType` and whose host holds the matching
 * `FOREGROUND_SERVICE_*` permissions — the typed promotion succeeds under the host identity. The
 * guest writes a marker only if `startForeground` did not throw.
 */
@RunWith(AndroidJUnit4::class)
class ForegroundServiceTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun every_stub_offers_special_use_with_a_guest_foreground_work_subtype() {
        val pm = targetContext.packageManager
        for (slot in 0 until StubProcessPool.DECLARED_SLOTS) {
            for (className in StubServicePolicy.stubClassNames(slot)) {
                val component = ComponentName(targetContext, className)
                assertEquals(className, FgsTypePolicy.HOST_OFFERED_TYPES, pm.getServiceInfo(component, 0).foregroundServiceType)
                val subtype = pm.getProperty("android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE", component)
                assertEquals(className, "Runs the foreground work of an app the user runs inside Vessel", subtype.string)
            }
        }
    }

    @Test fun guest_service_promotes_to_a_typed_foreground_service() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)
        // startForeground needs POST_NOTIFICATIONS (Android 13+) granted to the host.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(targetContext.packageName, "android.permission.POST_NOTIFICATIONS")
        }

        val fgsMarker = File(targetContext.cacheDir, "fgs-marker-${System.nanoTime()}").also { it.delete() }
        try {
            val (installed, env) = GuestTestSupport.shared(targetContext)
            GuestRegistry.register(
                GuestRegistry.Ref(installed.vuid, GuestTestSupport.specOf(installed), env, GuestTestSupport.USER_ID),
            )

            val launch = Intent()
                .setClassName(GuestTestSupport.GUEST_PACKAGE, GuestTestSupport.GUEST_ACTIVITY)
                .putExtra(GuestTestSupport.GUEST_FGS_MARKER_EXTRA, fgsMarker.absolutePath)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            assertTrue(
                VActivityManager.startActivity(
                    targetContext, launch, installed.vuid, GuestTestSupport.specOf(installed), env, GuestTestSupport.USER_ID,
                ),
            )

            assertTrue(
                "guest startForeground did not succeed (no marker within timeout)",
                awaitMarker(fgsMarker),
            )
            assertTrue(
                "the foregrounded guest Service should see its own package: ${fgsMarker.readText()}",
                fgsMarker.readText().contains("foreground:${GuestTestSupport.GUEST_PACKAGE}:"),
            )
            // The system must actually hold it as a typed FGS (dataSync = 1), not silently drop the call.
            assertTrue(
                "the system must report the guest Service as a dataSync FGS: ${fgsMarker.readText()}",
                fgsMarker.readText().endsWith(":type=${android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC}"),
            )
        } finally {
            GuestRegistry.unregister(GuestTestSupport.GUEST_PACKAGE)
            fgsMarker.delete()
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
