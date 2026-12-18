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
 * P1.3 content-provider install (docs/02 §4): the guest's declared content providers are installed
 * in the guest process and run their `onCreate` before the guest `Application`/`Activity`. The guest
 * Activity reports the static flag set by its custom provider.
 *
 * (androidx.startup's `InitializationProvider` installs by the same path but additionally needs the
 * PM proxy to answer `getProviderInfo(GET_META_DATA)` to discover its initializers — a follow-up.
 * Read-only DEX, the other half of P1.3, is already satisfied: the installer copies `base.apk`
 * read-only — asserted by `InstallPipelineTest`.)
 */
@RunWith(AndroidJUnit4::class)
class ProviderInstallTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun guest_content_providers_install_and_run_oncreate() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)

        val marker = File(targetContext.cacheDir, "provider-marker-${System.nanoTime()}").also { it.delete() }
        try {
            val (installed, env) = GuestTestSupport.shared(targetContext)
            GuestRegistry.register(
                GuestRegistry.Ref(installed.vuid, GuestTestSupport.specOf(installed), env, GuestTestSupport.USER_ID),
            )

            val launch = Intent()
                .setClassName(GuestTestSupport.GUEST_PACKAGE, GuestTestSupport.GUEST_ACTIVITY)
                .putExtra(GuestTestSupport.GUEST_PROVIDER_MARKER_EXTRA, marker.absolutePath)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            assertTrue(
                VActivityManager.startActivity(
                    targetContext, launch, installed.vuid, GuestTestSupport.specOf(installed), env, GuestTestSupport.USER_ID,
                ),
            )

            assertTrue("guest did not report provider state (no marker)", awaitMarker(marker))
            val marked = marker.readText()
            // "provider:<GuestProvider.created>:<pkg>"
            assertTrue("guest content provider onCreate should have run: $marked", marked.contains("provider:true:"))
            assertTrue("provider ran in the guest, seeing its own package: $marked", marked.endsWith(":${GuestTestSupport.GUEST_PACKAGE}"))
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
