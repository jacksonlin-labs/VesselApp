/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm

import io.github.jacksonlin_labs.vessel.pm.install.CapabilityPresentation
import io.github.jacksonlin_labs.vessel.pm.install.CapabilityStatus
import io.github.jacksonlin_labs.vessel.pm.install.DeviceProfile
import io.github.jacksonlin_labs.vessel.pm.install.InstallPolicy
import io.github.jacksonlin_labs.vessel.pm.install.KnownDetector
import io.github.jacksonlin_labs.vessel.pm.install.KnownDetectors
import io.github.jacksonlin_labs.vessel.pm.install.Space
import io.github.jacksonlin_labs.vessel.pm.model.VPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The maintained detector list (docs/09 §8.2) and what it changes in the classification. */
class KnownDetectorsTest {

    private val device = DeviceProfile(37, listOf("arm64-v8a"), has32BitRuntime = false, pageSizeKb = 16)

    private fun pkg(name: String, versionCode: Long = 1) = VPackage(
        packageName = name, versionCode = versionCode, versionName = "1", sharedUserId = null, minSdk = 31, targetSdk = 36,
        requireSecureEnv = false, requestedPermissions = emptyList(), components = emptyList(), nativeAbis = emptySet(),
        nativeLibs16kAligned = null, isSplit = false, signingCertSha256 = null,
    )

    private fun classify(p: VPackage, list: KnownDetectors) =
        InstallPolicy.classify(p, device, knownToDetect = list.knownToDetect(p.packageName, p.versionCode))

    private val sample = """
        { "version": 1, "updated": "2026-10-25",
          "packages": [ { "pkg": "com.example.bank", "reason": "RASP", "source": "sample", "sinceVersion": null },
                        { "pkg": "com.example.game", "reason": "anti-cheat", "source": "sample", "sinceVersion": 300 } ] }
    """.trimIndent()

    @Test fun the_shipped_file_is_readable_and_empty() {
        // The asset Vessel ships (vessel-app); entries come only from real testing (docs/09 §8.2).
        val asset = File("../vessel-app/src/main/assets/${KnownDetectors.ASSET}")
        assertTrue("shipped list at ${asset.absolutePath}", asset.isFile)
        val shipped = KnownDetectors.parse(asset.readText())
        assertNull(shipped.error)
        assertEquals(KnownDetectors.FORMAT_VERSION, shipped.version)
        assertEquals(0, shipped.size)
    }

    @Test fun an_empty_list_changes_nothing() {
        val empty = KnownDetectors.parse("""{ "version": 1, "updated": "2026-10-25", "packages": [] }""")
        for (name in listOf("com.example.bank", "com.example.plain")) {
            val before = InstallPolicy.classify(pkg(name), device)
            assertEquals(before, classify(pkg(name), empty))
            assertFalse(classify(pkg(name), empty).detectionWarning)
        }
    }

    @Test fun a_listed_app_gets_the_advisory_and_the_system_space_recommendation() {
        val list = KnownDetectors.parse(sample)
        assertNull(list.error)
        assertEquals(2, list.size)
        assertEquals(KnownDetector("com.example.bank", "RASP", "sample", null), list.lookup("com.example.bank", 1))
        val c = classify(pkg("com.example.bank"), list)
        assertTrue(c.detectionWarning)
        assertEquals(CapabilityStatus.KNOWN_TO_DETECT, CapabilityPresentation.present(c).status)
        assertEquals(Space.SYSTEM, c.recommendedSpace)
        assertFalse("unlisted apps are untouched", classify(pkg("com.example.plain"), list).detectionWarning)
    }

    @Test fun since_version_limits_an_entry_to_the_versions_observed() {
        val list = KnownDetectors.parse(sample)
        assertFalse(list.knownToDetect("com.example.game", 299))
        assertTrue(list.knownToDetect("com.example.game", 300))
        assertTrue(list.knownToDetect("com.example.game", 301))
    }

    @Test fun an_unreadable_file_acts_as_an_empty_list_and_says_why() {
        for ((text, why) in listOf(
            "not json" to "malformed",
            """{ "version": 2, "packages": [ { "pkg": "com.example.bank", "reason": "RASP" } ] }""" to "unsupported version 2",
            """{ "version": 1 }""" to "no packages array",
        )) {
            val list = KnownDetectors.parse(text)
            assertEquals(why, list.error)
            assertEquals(0, list.size)
            assertFalse(list.knownToDetect("com.example.bank", 1))
        }
    }

    @Test fun incomplete_entries_are_skipped_and_counted() {
        val list = KnownDetectors.parse("""
            { "version": 1, "packages": [ { "pkg": "com.example.bank", "reason": "RASP" }, { "pkg": "com.example.noreason" },
              { "pkg": "not a package", "reason": "x" }, 7, { "reason": "no package" } ] }
        """.trimIndent())
        assertNull(list.error)
        assertEquals(1, list.size)
        assertEquals(4, list.skipped)
        assertNotNull(list.lookup("com.example.bank", 1))
        assertEquals("", list.lookup("com.example.bank", 1)!!.source)
    }
}
