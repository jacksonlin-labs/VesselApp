/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm

import com.reandroid.apk.ApkModule
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.value.ValueType
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.identity.VuidAllocator
import io.github.jacksonlin_labs.vessel.pm.install.ArscApkParser
import io.github.jacksonlin_labs.vessel.pm.install.DeviceProfile
import io.github.jacksonlin_labs.vessel.pm.install.InstallPolicy
import io.github.jacksonlin_labs.vessel.pm.install.InstallResult
import io.github.jacksonlin_labs.vessel.pm.install.ManifestConstants
import io.github.jacksonlin_labs.vessel.pm.install.PackageInstaller
import io.github.jacksonlin_labs.vessel.pm.install.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The Google Play on-device-container opt-out (docs/04 §4, §6 checklist item 1), end to end on a
 * real binary manifest: ARSCLib writes an APK whose `<application>` carries the `<property>`,
 * the production [ArscApkParser] reads it back, [InstallPolicy] refuses, and [PackageInstaller]
 * copies nothing. Framework-free, so it runs on every JVM build.
 *
 * Google's documentation spells the property `android:name="REQUIRE_SECURE_ENV"` with
 * `android:value="1"` (an integer once compiled). Vessel builds before 2026-10-25 compared the
 * name against `android.content.REQUIRE_SECURE_ENV` only, so an app that followed Google's own
 * example was *not* refused — and the device test could not notice, because it generated its
 * sample from the same constant. These samples spell the name out literally.
 */
class RequireSecureEnvTest {

    @get:Rule val tmp = TemporaryFolder()

    private val device = DeviceProfile(37, listOf("arm64-v8a"), has32BitRuntime = false, pageSizeKb = 16)

    private fun classify(apk: File) = InstallPolicy.classify(ArscApkParser().parse(apk), device)

    private fun assertRefused(apk: File) {
        val pkg = ArscApkParser().parse(apk)
        assertTrue("the flag must be read from the manifest of ${apk.name}", pkg.requireSecureEnv)
        val c = InstallPolicy.classify(pkg, device)
        assertEquals(Verdict.REFUSED, c.verdict)
        assertTrue(c.refusals.toString(), c.refusals.any { it.contains("REQUIRE_SECURE_ENV") })

        val env = VEnvironment(tmp.newFolder())
        val result = PackageInstaller(ArscApkParser(), env, VuidAllocator(), device).installFromApk(apk)
        assertTrue("install must be refused: $result", result is InstallResult.Refused)
        assertFalse("nothing is copied on refusal", env.appDir(PKG).exists())
    }

    @Test fun googles_documented_declaration_is_refused() {
        // Verbatim from developer.android.com/training/basics/intents/limit-play-loading:
        // <property android:name="REQUIRE_SECURE_ENV" android:value="1" />
        assertRefused(apk { property("REQUIRE_SECURE_ENV") { setValueType(ValueType.DEC); data = 1 } })
    }

    @Test fun the_documented_name_with_a_boolean_true_is_refused() {
        assertRefused(apk { property("REQUIRE_SECURE_ENV") { setValueAsBoolean(true) } })
    }

    @Test fun the_documented_name_with_a_string_value_is_refused() {
        assertRefused(apk { property("REQUIRE_SECURE_ENV") { setValueAsString("1") } })
    }

    @Test fun the_documented_name_without_a_value_still_declares_the_flag() {
        assertRefused(apk { property("REQUIRE_SECURE_ENV", value = null) })
    }

    @Test fun the_qualified_name_is_still_refused() {
        assertRefused(apk { property("android.content.REQUIRE_SECURE_ENV") { setValueType(ValueType.DEC); data = 1 } })
        assertRefused(apk { property("android.content.REQUIRE_SECURE_ENV") { setValueAsBoolean(true) } })
    }

    @Test fun constants_match_the_literal_spellings() {
        assertEquals("REQUIRE_SECURE_ENV", ManifestConstants.REQUIRE_SECURE_ENV)
        assertEquals(setOf("REQUIRE_SECURE_ENV", "android.content.REQUIRE_SECURE_ENV"), ManifestConstants.REQUIRE_SECURE_ENV_NAMES)
    }

    @Test fun an_explicit_zero_or_false_does_not_declare_the_flag() {
        for (apk in listOf(
            apk { property("REQUIRE_SECURE_ENV") { setValueType(ValueType.DEC); data = 0 } },
            apk { property("REQUIRE_SECURE_ENV") { setValueAsBoolean(false) } },
            apk { property("REQUIRE_SECURE_ENV") { setValueAsString("false") } },
        )) {
            val pkg = ArscApkParser().parse(apk)
            assertFalse(apk.name, pkg.requireSecureEnv)
            assertEquals(Verdict.SUPPORTED, classify(apk).verdict)
        }
    }

    @Test fun an_unrelated_property_or_no_property_is_supported() {
        assertEquals(Verdict.SUPPORTED, classify(apk { property("com.example.OTHER_PROPERTY") { setValueType(ValueType.DEC); data = 1 } }).verdict)
        assertEquals(Verdict.SUPPORTED, classify(apk { }).verdict)
    }

    // ---- sample APKs: a real compiled AndroidManifest.xml, nothing else needed for the gate ----

    private class Manifest(val application: com.reandroid.arsc.chunk.xml.ResXmlElement) {
        /** `<property android:name=[name] android:value=…/>`; [value] configures the typed value, null omits the attribute. */
        fun property(name: String, value: (com.reandroid.arsc.chunk.xml.ResXmlAttribute.() -> Unit)? = { setValueAsBoolean(true) }) {
            val property = application.newElement("property")
            property.createAndroidAttribute("name", AndroidManifestBlock.ID_name).setValueAsString(name)
            if (value != null) property.createAndroidAttribute("value", AndroidManifestBlock.ID_value).value()
        }
    }

    private var counter = 0

    private fun apk(build: Manifest.() -> Unit): File {
        val manifest = AndroidManifestBlock()
        manifest.setPackageName(PKG)
        manifest.setVersionCode(1)
        manifest.setMinSdkVersion(31)
        manifest.setTargetSdkVersion(36)
        Manifest(manifest.getOrCreateApplicationElement()).build()
        manifest.refresh()
        val module = ApkModule()
        module.setManifest(manifest)
        val out = tmp.newFile("sample-${counter++}.apk")
        module.writeApk(out)
        return out
    }

    private companion object {
        const val PKG = "com.example.secureenv"
    }
}
