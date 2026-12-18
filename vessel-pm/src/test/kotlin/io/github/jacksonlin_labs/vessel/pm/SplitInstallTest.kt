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
import io.github.jacksonlin_labs.vessel.pm.install.ApkSources
import io.github.jacksonlin_labs.vessel.pm.install.DeviceProfile
import io.github.jacksonlin_labs.vessel.pm.install.InstallPolicy
import io.github.jacksonlin_labs.vessel.pm.install.InstallResult
import io.github.jacksonlin_labs.vessel.pm.install.PackageInstaller
import io.github.jacksonlin_labs.vessel.pm.install.Verdict
import io.github.jacksonlin_labs.vessel.pm.model.ComponentType
import io.github.jacksonlin_labs.vessel.pm.model.VComponent
import io.github.jacksonlin_labs.vessel.pm.model.VPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Split APK / App Bundle install (docs/02 §6): archive expansion, set resolution, gating, layout. */
class SplitInstallTest {

    @get:Rule val tmp = TemporaryFolder()

    private val device = DeviceProfile(34, listOf("x86_64", "arm64-v8a"), has32BitRuntime = false, pageSizeKb = 4)

    /** A manifest per file name, so the fake parser stands in for ARSCLib. */
    private val manifests = HashMap<String, VPackage>()

    private fun pkg(
        split: String? = null,
        version: Long = 7,
        minSdk: Int = 31,
        abis: Set<String> = emptySet(),
        feature: Boolean = false,
        splitRequired: Boolean = false,
        requiredTypes: Set<String> = emptySet(),
        types: Set<String> = emptySet(),
        components: List<VComponent> = emptyList(),
        name: String = "com.example.bundle",
    ) = VPackage(
        packageName = name, versionCode = version, versionName = "1", sharedUserId = null,
        minSdk = minSdk, targetSdk = 36, requireSecureEnv = false, requestedPermissions = emptyList(),
        components = components, nativeAbis = abis, nativeLibs16kAligned = null, isSplit = split != null,
        signingCertSha256 = null, splitName = split, isFeatureSplit = feature, splitTypes = types,
        requiredSplitTypes = requiredTypes, isSplitRequired = splitRequired,
    )

    private fun apk(fileName: String, manifest: VPackage, entries: Map<String, String> = emptyMap()): File {
        val f = File(tmp.root, fileName)
        ZipOutputStream(f.outputStream()).use { z ->
            (mapOf("AndroidManifest.xml" to "m") + entries).forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b.toByteArray()); z.closeEntry() }
        }
        manifests[f.name] = manifest
        return f
    }

    private val parser = io.github.jacksonlin_labs.vessel.pm.install.ApkParser { f ->
        manifests[f.name] ?: manifests[f.name.removePrefix("split_")] ?: manifests.entries.firstOrNull { f.name.endsWith("-" + it.key) }?.value
            ?: throw ApkParseException("unknown ${f.name}")
    }

    private fun installer(env: VEnvironment = VEnvironment(tmp.newFolder())) = PackageInstaller(parser, env, VuidAllocator(), device)

    @Test fun installs_base_and_splits_with_the_split_layout_and_libs_from_the_abi_split() {
        val base = apk("base.apk", pkg(splitRequired = true, requiredTypes = setOf("base__abi")))
        val x86 = apk("config.x86_64.apk", pkg(split = "config.x86_64", abis = setOf("x86_64"), types = setOf("base__abi")), mapOf("lib/x86_64/libgame.so" to "X86"))
        val arm = apk("config.arm64_v8a.apk", pkg(split = "config.arm64_v8a", abis = setOf("arm64-v8a"), types = setOf("base__abi")), mapOf("lib/arm64-v8a/libgame.so" to "ARM"))
        val fr = apk("config.fr.apk", pkg(split = "config.fr"))
        val env = VEnvironment(tmp.newFolder())

        val result = installer(env).installFromApks(listOf(fr, arm, base, x86))

        assertTrue("$result", result is InstallResult.Installed)
        result as InstallResult.Installed
        // x86_64 is this device's first ABI; the arm64 config split is not installed.
        assertEquals(listOf("config.fr", "config.x86_64"), result.pkg.installedSplits)
        assertEquals(
            listOf("split_config.fr.apk", "split_config.x86_64.apk"),
            result.splitApks.map { it.name },
        )
        assertTrue(result.splitApks.all { it.exists() && !it.canWrite() })
        assertEquals("X86", File(env.nativeLibDir(result.pkg.packageName, "x86_64"), "libgame.so").readText())
        // The installed set reads back as the same app.
        assertEquals(listOf("config.fr", "config.x86_64"), installer(env).installed(result.pkg.packageName)!!.pkg.installedSplits)
    }

    @Test fun refuses_a_base_that_requires_splits_when_given_alone() {
        val base = apk("base.apk", pkg(splitRequired = true))
        val result = installer().installFromApk(base)
        assertTrue("$result", result is InstallResult.Refused)
        assertTrue((result as InstallResult.Refused).reasons.single().contains("split APKs"))
    }

    @Test fun refuses_a_set_missing_a_required_split_type() {
        val base = apk("base.apk", pkg(requiredTypes = setOf("base__abi", "base__density")))
        val abi = apk("config.x86_64.apk", pkg(split = "config.x86_64", abis = setOf("x86_64"), types = setOf("base__abi")))
        val c = InstallPolicy.classify(installer().resolve(listOf(base, abi)).pkg, device)
        assertEquals(Verdict.REFUSED, c.verdict)
        assertTrue(c.refusals.single().contains("base__density"))
    }

    @Test fun rejects_mixed_packages_versions_and_missing_base() {
        val base = apk("base.apk", pkg())
        val other = apk("other.apk", pkg(split = "config.fr", name = "com.other"))
        val old = apk("old.apk", pkg(split = "config.de", version = 6))
        val only = apk("only.apk", pkg(split = "config.it"))
        fun parseFailed(vararg f: File) = installer().installFromApks(f.toList()) as? InstallResult.ParseFailed
        assertTrue(parseFailed(base, other)!!.message.contains("different apps"))
        assertTrue(parseFailed(base, old)!!.message.contains("version"))
        assertTrue(parseFailed(only)!!.message.contains("no base APK"))
    }

    @Test fun picks_the_sdk_variant_this_device_satisfies_and_merges_feature_components() {
        val activity = VComponent(ComponentType.ACTIVITY, "com.example.bundle.FeatureActivity", exported = false)
        val b31 = apk("base-master.apk", pkg(minSdk = 31))
        val b35 = apk("base-master_2.apk", pkg(minSdk = 35)) // newer than the API-34 device
        val f31 = apk("feature-master.apk", pkg(split = "feature", feature = true, minSdk = 31, components = listOf(activity)))
        val f33 = apk("feature-master_2.apk", pkg(split = "feature", feature = true, minSdk = 33, components = listOf(activity)))
        val orphan = apk("other.config.fr.apk", pkg(split = "other.config.fr"))

        val set = installer().resolve(listOf(b35, f31, b31, f33, orphan))
        assertEquals(b31, set.base.file)
        assertEquals(listOf(f33), set.splits.map { it.file })
        assertEquals(listOf("feature"), set.pkg.installedSplits)
        assertTrue(set.pkg.components.any { it.className == activity.className })
    }

    @Test fun refuses_an_app_whose_min_sdk_is_above_the_device() {
        val c = InstallPolicy.classify(pkg(minSdk = 35), device)
        assertEquals(Verdict.REFUSED, c.verdict)
        assertTrue(c.refusals.single().contains("API 35"))
    }

    @Test fun expands_bundletool_and_xapk_archives_but_not_standalones_or_obb() {
        val apks = File(tmp.root, "app.apks")
        ZipOutputStream(apks.outputStream()).use { z ->
            for (n in listOf("toc.pb", "splits/base-master.apk", "splits/base-fr.apk", "standalones/standalone-x86_64.apk", "Android/obb/main.obb")) {
                z.putNextEntry(ZipEntry(n)); z.write(if (n.endsWith(".apk")) apkBytes() else byteArrayOf(1)); z.closeEntry()
            }
        }
        val out = ApkSources.expand(listOf(apks), tmp.newFolder("work"))
        assertEquals(listOf("base-master.apk", "base-fr.apk"), out.map { it.name.substringAfter('-') })

        val single = apk("plain.apk", pkg())
        assertEquals(listOf(single), ApkSources.expand(listOf(single), tmp.newFolder("work2")))

        val junk = File(tmp.root, "notes.txt").apply { writeText("hello") }
        assertFalse(runCatching { ApkSources.expand(listOf(junk), tmp.newFolder("work3")) }.isSuccess)
    }

    /** A minimal zip that [ApkSources] recognizes as an APK. */
    private fun apkBytes(): ByteArray {
        val bytes = java.io.ByteArrayOutputStream()
        ZipOutputStream(bytes).use { z -> z.putNextEntry(ZipEntry("AndroidManifest.xml")); z.write(1); z.closeEntry() }
        return bytes.toByteArray()
    }
}
