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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * P1.4 identity: runtime permissions + AppOps (docs/02 §8–§9). A guest inherits the host's held
 * permissions because it runs under the host UID, so `checkSelfPermission` for a host-declared
 * permission is GRANTED; and the guest's AppOps calls carry the host package (via `VAppOpsProxy`),
 * so an op check for the guest's own package is not rejected (MODE_ERRORED) as it would be against
 * the host UID.
 */
@RunWith(AndroidJUnit4::class)
class PermissionAndAppOpsTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun guest_inherits_host_permissions_and_appops_carry_host_identity() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)

        val marker = File(targetContext.cacheDir, "perm-marker-${System.nanoTime()}").also { it.delete() }
        try {
            val (installed, env) = GuestTestSupport.shared(targetContext)
            GuestRegistry.register(
                GuestRegistry.Ref(installed.vuid, GuestTestSupport.specOf(installed), env, GuestTestSupport.USER_ID),
            )

            val launch = Intent()
                .setClassName(GuestTestSupport.GUEST_PACKAGE, GuestTestSupport.GUEST_ACTIVITY)
                .putExtra(GuestTestSupport.GUEST_PERM_MARKER_EXTRA, marker.absolutePath)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            assertTrue(
                VActivityManager.startActivity(
                    targetContext, launch, installed.vuid, GuestTestSupport.specOf(installed), env, GuestTestSupport.USER_ID,
                ),
            )

            assertTrue("guest did not report permission state (no marker)", awaitMarker(marker))
            // "perm:<checkSelfPermission>:appops:<mode>:<pkg>"
            val parts = marker.readText().split(":")
            assertEquals("guest should see host-held INTERNET as granted: ${marker.readText()}", "0", parts[1])
            assertNotEquals("guest AppOps call should carry host identity, not be MODE_ERRORED", "2", parts[3])
        } finally {
            GuestRegistry.unregister(GuestTestSupport.GUEST_PACKAGE)
            marker.delete()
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
