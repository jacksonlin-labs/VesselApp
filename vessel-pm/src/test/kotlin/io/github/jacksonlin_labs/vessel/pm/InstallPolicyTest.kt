/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm

import io.github.jacksonlin_labs.vessel.pm.install.AbiSelection
import io.github.jacksonlin_labs.vessel.pm.install.DeviceProfile
import io.github.jacksonlin_labs.vessel.pm.install.InstallPolicy
import io.github.jacksonlin_labs.vessel.pm.install.Verdict
import io.github.jacksonlin_labs.vessel.pm.model.ComponentType
import io.github.jacksonlin_labs.vessel.pm.model.VComponent
import io.github.jacksonlin_labs.vessel.pm.model.VPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The install gate (docs/01 §6, docs/04 §2) — framework-free, verifiable on the JVM. */
class InstallPolicyTest {

    private fun pkg(
        abis: Set<String> = emptySet(),
        aligned16k: Boolean? = null,
        requireSecureEnv: Boolean = false,
        components: List<VComponent> = emptyList(),
    ) = VPackage(
        packageName = "com.x", versionCode = 1, versionName = "1.0", sharedUserId = null,
        minSdk = 31, targetSdk = 36, requireSecureEnv = requireSecureEnv,
        requestedPermissions = emptyList(), components = components, nativeAbis = abis,
        nativeLibs16kAligned = aligned16k, isSplit = false, signingCertSha256 = null,
    )

    private val pixel8 = DeviceProfile(37, listOf("arm64-v8a"), has32BitRuntime = false, pageSizeKb = 16)
    private val legacyArm =
        DeviceProfile(33, listOf("arm64-v8a", "armeabi-v7a", "armeabi"), has32BitRuntime = true, pageSizeKb = 4)

    @Test fun pure_java_app_is_supported_with_no_abi() {
        val c = InstallPolicy.classify(pkg(), legacyArm)
        assertEquals(Verdict.SUPPORTED, c.verdict)
        assertEquals(AbiSelection.None, c.abi)
    }

    @Test fun require_secure_env_is_refused() {
        val c = InstallPolicy.classify(pkg(requireSecureEnv = true), legacyArm)
        assertEquals(Verdict.REFUSED, c.verdict)
        assertTrue(c.refusals.any { it.contains("REQUIRE_SECURE_ENV") })
    }

    @Test fun arm64_is_chosen_without_the_helper_on_a_64bit_device() {
        val c = InstallPolicy.classify(pkg(abis = setOf("arm64-v8a"), aligned16k = true), pixel8)
        assertEquals(Verdict.SUPPORTED, c.verdict)
        val abi = c.abi as AbiSelection.Chosen
        assertEquals("arm64-v8a", abi.abi)
        assertEquals(false, abi.viaHelper32)
    }

    @Test fun thirtytwo_bit_only_is_refused_on_a_64bit_only_device() {
        val c = InstallPolicy.classify(pkg(abis = setOf("armeabi-v7a"), aligned16k = true), pixel8)
        assertEquals(Verdict.REFUSED, c.verdict)
        assertEquals(AbiSelection.Incompatible, c.abi)
        assertTrue(c.refusals.any { it.contains("64-bit-only") })
    }

    @Test fun thirtytwo_bit_only_runs_via_the_helper_where_a_32bit_runtime_exists() {
        val c = InstallPolicy.classify(pkg(abis = setOf("armeabi-v7a"), aligned16k = true), legacyArm, helper32Available = true)
        assertEquals(Verdict.SUPPORTED, c.verdict)
        assertTrue((c.abi as AbiSelection.Chosen).viaHelper32)
    }

    @Test fun thirtytwo_bit_only_is_refused_while_the_helper_does_not_exist() {
        val c = InstallPolicy.classify(pkg(abis = setOf("armeabi-v7a"), aligned16k = true), legacyArm)
        assertEquals(Verdict.REFUSED, c.verdict)
        assertTrue((c.abi as AbiSelection.Chosen).viaHelper32)
        assertTrue(c.refusals.toString(), c.refusals.any { it.contains("32-bit helper") })
    }

    @Test fun unaligned_native_is_refused_on_a_16kb_device() {
        val c = InstallPolicy.classify(pkg(abis = setOf("arm64-v8a"), aligned16k = false), pixel8)
        assertEquals(Verdict.REFUSED, c.verdict)
        assertTrue(c.refusals.any { it.contains("16 KB-aligned") })
    }

    @Test fun a_server_initiated_binding_makes_the_app_partial() {
        val a11y = VComponent(
            ComponentType.SERVICE, "com.x.A11y", exported = true,
            permission = "android.permission.BIND_ACCESSIBILITY_SERVICE",
        )
        val c = InstallPolicy.classify(pkg(components = listOf(a11y)), legacyArm)
        assertEquals(Verdict.PARTIAL, c.verdict)
        assertTrue(c.limitations.any { it.contains("Accessibility") })
    }

    @Test fun app_widgets_make_the_app_partial() {
        val widget = VComponent(
            ComponentType.RECEIVER, "com.x.Widget", exported = true,
            intentActions = setOf("android.appwidget.action.APPWIDGET_UPDATE"),
        )
        val c = InstallPolicy.classify(pkg(components = listOf(widget)), legacyArm)
        assertEquals(Verdict.PARTIAL, c.verdict)
        assertTrue(c.limitations.any { it.contains("Home-screen widgets") })
    }

    @Test fun detection_advisory_is_orthogonal_to_the_verdict() {
        val c = InstallPolicy.classify(pkg(), legacyArm, knownToDetect = true)
        assertTrue(c.detectionWarning)
        assertEquals(Verdict.SUPPORTED, c.verdict)
    }
}
