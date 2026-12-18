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
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import io.github.jacksonlin_labs.vessel.pm.install.CapabilityStatus
import io.github.jacksonlin_labs.vessel.pm.install.InstallResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The launcher's flow, as a user drives it from [LibraryActivity] ([GuestLibrary]): install an APK,
 * see it listed with its own label and verdict, launch it to first frame, and remove it — with the
 * installed set surviving a fresh [GuestLibrary] (a restart of the UI process).
 */
@RunWith(AndroidJUnit4::class)
class LibraryFlowTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun install_list_launch_and_remove_a_guest() {
        HiddenApiGate.unseal()
        val apk = GuestTestSupport.extractGuestApk(targetContext)
        val report = File(targetContext.cacheDir, "library-ff-${System.nanoTime()}").also { it.delete() }
        var installedPackage: String? = null
        try {
            val result = GuestLibrary(targetContext).install(apk)
            assertTrue("install: $result", result is InstallResult.Installed)
            installedPackage = (result as InstallResult.Installed).pkg.packageName

            // A fresh library (as after a restart) reads the persisted set and the same vuid.
            val guest = GuestLibrary(targetContext).list().single { it.pkg.packageName == installedPackage }
            assertEquals(result.vuid, guest.vuid)
            assertEquals(CapabilityStatus.SUPPORTED, guest.display.status)
            assertTrue("the guest's own label: ${guest.label}", guest.label.isNotBlank() && guest.label.toString() != installedPackage)

            assertNull(GuestLibrary(targetContext).launch(guest, firstFrameReport = report.absolutePath))
            val deadline = SystemClock.uptimeMillis() + 45_000L
            while (!(report.exists() && report.length() > 0) && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(200)
            assertTrue("no first frame: ${if (report.exists()) report.readText() else "-"}", report.exists() && report.readText().startsWith("resumed:"))

            GuestLibrary(targetContext).uninstall(guest)
            assertTrue(GuestLibrary(targetContext).list().none { it.pkg.packageName == installedPackage })
            installedPackage = null
        } finally {
            installedPackage?.let { pkg -> GuestLibrary(targetContext).list().firstOrNull { it.pkg.packageName == pkg }?.let { GuestLibrary(targetContext).uninstall(it) } }
            apk.delete()
            report.delete()
        }
    }
}
