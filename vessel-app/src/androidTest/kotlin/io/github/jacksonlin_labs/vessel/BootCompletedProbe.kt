/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import io.github.jacksonlin_labs.vessel.pm.install.InstallResult
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * `BOOT_COMPLETED` reaching a guest's static receiver across a real device reboot (docs/02 §5) — the
 * one routed broadcast a test cannot trigger. Opt-in, in two phases around a reboot:
 *
 * ```
 * am instrument -w -e bootProbe 1 -e class ...BootCompletedProbe#a_install_the_guest ...
 * adb reboot   (wait for sys.boot_completed)
 * am instrument -w -e bootProbe 1 -e class ...BootCompletedProbe#b_the_guest_received_boot_completed ...
 * ```
 *
 * Skipped by assumption in an ordinary suite run.
 */
@RunWith(AndroidJUnit4::class)
class BootCompletedProbe {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val log get() = File(VEnvironment(File(targetContext.filesDir, "vessel")).dataDir(0, GuestTestSupport.GUEST_PACKAGE), "files/broadcasts.log")

    private fun optedIn() = assumeTrue("opt-in: -e bootProbe 1", InstrumentationRegistry.getArguments().getString("bootProbe") != null)

    @Test fun a_install_the_guest() {
        optedIn()
        HiddenApiGate.unseal()
        val apk = GuestTestSupport.extractGuestApk(targetContext)
        assertTrue(GuestLibrary(targetContext).install(apk) is InstallResult.Installed)
        apk.delete()
        SystemClock.sleep(1_000)
        log.delete()
    }

    @Test fun b_the_guest_received_boot_completed() {
        optedIn()
        HiddenApiGate.unseal()
        try {
            val deadline = SystemClock.uptimeMillis() + 60_000L
            while (!(log.exists() && log.readText().contains("android.intent.action.BOOT_COMPLETED:")) && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(500)
            }
            assertTrue("BOOT_COMPLETED reached the guest: ${if (log.exists()) log.readText() else "(no log)"}", log.exists() && log.readText().contains("android.intent.action.BOOT_COMPLETED:${GuestTestSupport.GUEST_PACKAGE}:"))
        } finally {
            GuestLibrary(targetContext).let { lib -> lib.list().filter { it.pkg.packageName == GuestTestSupport.GUEST_PACKAGE }.forEach(lib::uninstall) }
        }
    }
}
