/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm

import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.identity.VuidAllocator
import io.github.jacksonlin_labs.vessel.pm.install.ApkParseException
import io.github.jacksonlin_labs.vessel.pm.install.ApkParser
import io.github.jacksonlin_labs.vessel.pm.install.DeviceProfile
import io.github.jacksonlin_labs.vessel.pm.install.InstallResult
import io.github.jacksonlin_labs.vessel.pm.install.PackageInstaller
import io.github.jacksonlin_labs.vessel.pm.model.VPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The install-by-path orchestration (docs/01 §6), against a fake parser — framework-free. */
class PackageInstallerTest {

    @get:Rule val tmp = TemporaryFolder()

    private val device = DeviceProfile(37, listOf("arm64-v8a"), has32BitRuntime = false, pageSizeKb = 4)

    private fun pkg(
        name: String = "com.example.app",
        requireSecureEnv: Boolean = false,
        abis: Set<String> = emptySet(),
    ) = VPackage(
        packageName = name, versionCode = 1, versionName = "1.0", sharedUserId = null,
        minSdk = 31, targetSdk = 36, requireSecureEnv = requireSecureEnv,
        requestedPermissions = emptyList(), components = emptyList(), nativeAbis = abis,
        nativeLibs16kAligned = null, isSplit = false, signingCertSha256 = null,
    )

    private fun installer(parser: ApkParser) =
        PackageInstaller(parser, VEnvironment(tmp.newFolder("vessel")), VuidAllocator(), device)

    private fun apkFile(bytes: String = "dummy-apk"): File =
        tmp.newFile("in.apk").apply { writeText(bytes) }

    @Test fun installs_a_supported_app_copying_base_apk_read_only_and_allocating_a_vuid() {
        val result = installer { pkg() }.installFromApk(apkFile("APKCONTENT"))
        assertTrue(result is InstallResult.Installed)
        result as InstallResult.Installed
        assertTrue(result.baseApk.exists())
        assertEquals("APKCONTENT", result.baseApk.readText())
        assertFalse("base.apk must be read-only after install", result.baseApk.canWrite())
        assertTrue(result.baseApk.path.replace('\\', '/').endsWith("app/com.example.app/base.apk"))
        assertEquals(10000, result.vuid.value)
    }

    @Test fun refuses_require_secure_env_without_copying_anything() {
        val env = VEnvironment(tmp.newFolder("vessel"))
        val installer = PackageInstaller({ pkg(requireSecureEnv = true) }, env, VuidAllocator(), device)
        val result = installer.installFromApk(apkFile())
        assertTrue(result is InstallResult.Refused)
        assertTrue((result as InstallResult.Refused).reasons.any { it.contains("REQUIRE_SECURE_ENV") })
        assertFalse("nothing is copied on refusal", env.appDir("com.example.app").exists())
    }

    @Test fun reports_a_parse_failure() {
        val result = installer { throw ApkParseException("bad zip") }.installFromApk(apkFile())
        assertTrue(result is InstallResult.ParseFailed)
        assertEquals("bad zip", (result as InstallResult.ParseFailed).message)
    }

    @Test fun reinstalling_keeps_the_same_vuid() {
        val installer = installer { pkg() }
        val apk = apkFile()
        val first = installer.installFromApk(apk) as InstallResult.Installed
        val second = installer.installFromApk(apk) as InstallResult.Installed
        assertEquals(first.vuid, second.vuid)
    }

    @Test fun extracts_the_chosen_abis_native_libraries_read_only() {
        val apk = tmp.newFile("native.apk")
        java.util.zip.ZipOutputStream(apk.outputStream()).use { z ->
            for ((name, body) in listOf(
                "lib/arm64-v8a/libone.so" to "ONE",
                "lib/arm64-v8a/libtwo.so" to "TWO",
                "lib/armeabi-v7a/libone.so" to "32BIT",
                "lib/arm64-v8a/../evil.so" to "NO",
                "classes.dex" to "DEX",
            )) {
                z.putNextEntry(java.util.zip.ZipEntry(name)); z.write(body.toByteArray()); z.closeEntry()
            }
        }
        val env = VEnvironment(tmp.newFolder("vessel-native"))
        val result = PackageInstaller({ pkg(abis = setOf("arm64-v8a", "armeabi-v7a")) }, env, VuidAllocator(), device)
            .installFromApk(apk) as InstallResult.Installed
        val dir = env.nativeLibDir(result.pkg.packageName, "arm64-v8a")
        assertEquals(setOf("libone.so", "libtwo.so"), dir.list()!!.toSet())
        assertEquals("ONE", File(dir, "libone.so").readText())
        assertFalse(File(dir, "libone.so").canWrite())
        assertFalse("other ABIs are not extracted", env.nativeLibDir(result.pkg.packageName, "armeabi-v7a").exists())
    }
}
