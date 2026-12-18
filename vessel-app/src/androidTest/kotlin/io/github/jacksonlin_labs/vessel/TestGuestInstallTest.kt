/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.os.Build
import android.system.Os
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.identity.VuidAllocator
import io.github.jacksonlin_labs.vessel.pm.install.ArscApkParser
import io.github.jacksonlin_labs.vessel.pm.install.DeviceProfile
import io.github.jacksonlin_labs.vessel.pm.install.InstallResult
import io.github.jacksonlin_labs.vessel.pm.install.PackageInstaller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Validates the first guest-launch slice's foundation: the `:test-guest` APK
 * really is bundled into the androidTest assets, and the existing install pipeline accepts it as
 * a distinct guest package (not the host). The launch path that follows builds on this install.
 */
@RunWith(AndroidJUnit4::class)
class TestGuestInstallTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** The bundled guest APK lives in the androidTest APK, so read it from the instrumentation context. */
    private fun extractGuestApk(): File {
        val instrContext = InstrumentationRegistry.getInstrumentation().context
        val out = File(targetContext.cacheDir, "test-guest-${System.nanoTime()}.apk")
        instrContext.assets.open(GUEST_APK_ASSET).use { input ->
            out.outputStream().use { input.copyTo(it) }
        }
        return out
    }

    @Test fun test_guest_apk_is_bundled_and_installs_as_a_distinct_package() {
        val apk = extractGuestApk()
        assertTrue("bundled guest APK should be non-empty", apk.length() > 0)

        val root = File(targetContext.cacheDir, "vessel-guest-install-${System.nanoTime()}")
        val installer = PackageInstaller(
            parser = ArscApkParser(),
            env = VEnvironment(root),
            vuids = VuidAllocator(),
            device = DeviceProfile(
                sdkInt = Build.VERSION.SDK_INT,
                supportedAbis = Build.SUPPORTED_ABIS.toList(),
                has32BitRuntime = Build.SUPPORTED_32_BIT_ABIS.isNotEmpty(),
                pageSizeKb = (Os.sysconf(OsConstants._SC_PAGESIZE) / 1024).toInt(),
            ),
        )

        val result = installer.installFromApk(apk)

        assertTrue("expected the guest APK to install, got $result", result is InstallResult.Installed)
        result as InstallResult.Installed
        assertEquals(GUEST_PACKAGE, result.pkg.packageName)
        assertNotEqualsHost(result.pkg.packageName)
        assertTrue(result.baseApk.exists())
        assertFalse("installed base.apk must be read-only", result.baseApk.canWrite())
        // P2.3: the parser reads a service's compiled foregroundServiceType flags (dataSync = 0x1).
        val service = result.pkg.components.first { it.className.endsWith(".GuestService") }
        assertEquals(0x1, service.foregroundServiceType)

        apk.delete()
        root.deleteRecursively()
    }

    private fun assertNotEqualsHost(guestPackage: String) =
        assertTrue(
            "the guest must be a different package from the host",
            guestPackage != targetContext.packageName,
        )

    companion object {
        const val GUEST_APK_ASSET = "test-guest.apk"
        const val GUEST_PACKAGE = "io.github.jacksonlin_labs.vessel.testguest"
    }
}
