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
 * Exercises the whole install-by-path pipeline end to end on a real device against a real APK
 * (docs/01 §6): the ARSCLib parser, the capability gate, the read-only copy into VEnvironment,
 * and vuid allocation. Uses this app's own APK as the "guest" so no fixture is needed; a
 * dedicated test-guest app follows when the launch path is wired.
 */
@RunWith(AndroidJUnit4::class)
class InstallPipelineTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun deviceProfile() = DeviceProfile(
        sdkInt = Build.VERSION.SDK_INT,
        supportedAbis = Build.SUPPORTED_ABIS.toList(),
        has32BitRuntime = Build.SUPPORTED_32_BIT_ABIS.isNotEmpty(),
        pageSizeKb = (Os.sysconf(OsConstants._SC_PAGESIZE) / 1024).toInt(),
    )

    @Test fun installs_a_real_apk_end_to_end() {
        val apk = File(context.applicationInfo.sourceDir)
        val root = File(context.cacheDir, "vessel-install-${System.nanoTime()}")
        val installer = PackageInstaller(
            parser = ArscApkParser(),
            env = VEnvironment(root),
            vuids = VuidAllocator(),
            device = deviceProfile(),
        )

        val result = installer.installFromApk(apk)

        assertTrue("expected the real APK to install, got $result", result is InstallResult.Installed)
        result as InstallResult.Installed
        assertEquals(context.packageName, result.pkg.packageName)
        assertEquals(31, result.pkg.minSdk)
        assertEquals(10000, result.vuid.value)
        assertTrue(result.baseApk.exists())
        assertFalse("installed base.apk must be read-only", result.baseApk.canWrite())

        root.deleteRecursively()
    }
}
