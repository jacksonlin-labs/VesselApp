/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm

import io.github.jacksonlin_labs.vessel.pm.install.DeviceProfile
import io.github.jacksonlin_labs.vessel.pm.install.FgsTypePolicy
import io.github.jacksonlin_labs.vessel.pm.install.InstallPolicy
import io.github.jacksonlin_labs.vessel.pm.install.Verdict
import io.github.jacksonlin_labs.vessel.pm.model.ComponentType
import io.github.jacksonlin_labs.vessel.pm.model.VComponent
import io.github.jacksonlin_labs.vessel.pm.model.VPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** FGS-type limitations a guest gets inside Vessel (docs/02 §5, docs/04 §2, P2.3). */
class FgsTypePolicyTest {

    private fun pkg(targetSdk: Int, fgsTypes: Int, bootReceiver: Boolean = false) = VPackage(
        packageName = "com.x", versionCode = 1, versionName = "1", sharedUserId = null,
        minSdk = 24, targetSdk = targetSdk, requireSecureEnv = false, requestedPermissions = emptyList(),
        components = buildList {
            add(VComponent(ComponentType.SERVICE, "com.x.Sync", exported = false, foregroundServiceType = fgsTypes))
            if (bootReceiver) {
                add(VComponent(ComponentType.RECEIVER, "com.x.Boot", exported = true, intentActions = setOf("android.intent.action.BOOT_COMPLETED")))
            }
        },
        nativeAbis = emptySet(), nativeLibs16kAligned = null, isSplit = false, signingCertSha256 = null,
    )

    private fun device(sdk: Int) = DeviceProfile(sdk, listOf("arm64-v8a"), has32BitRuntime = false, pageSizeKb = 4)

    @Test fun a_type_the_host_does_not_offer_is_a_limitation() {
        val l = FgsTypePolicy.limitations(pkg(36, FgsTypePolicy.CAMERA or FgsTypePolicy.MEDIA_PLAYBACK), 36)
        assertEquals(1, l.size)
        assertTrue(l[0], l[0].contains("of type camera are not available"))
    }

    @Test fun a_guests_plain_start_foreground_means_its_own_declared_types() {
        assertEquals(FgsTypePolicy.MEDIA_PLAYBACK, FgsTypePolicy.manifestTypeFor(FgsTypePolicy.MEDIA_PLAYBACK or FgsTypePolicy.CAMERA))
        assertEquals(FgsTypePolicy.DATA_SYNC, FgsTypePolicy.manifestTypeFor(0))
    }

    @Test fun special_use_is_offered_without_falling_back_to_data_sync() {
        assertEquals(FgsTypePolicy.SPECIAL_USE, FgsTypePolicy.HOST_OFFERED_TYPES and FgsTypePolicy.SPECIAL_USE)
        assertEquals(FgsTypePolicy.SPECIAL_USE, FgsTypePolicy.manifestTypeFor(FgsTypePolicy.SPECIAL_USE))
        assertEquals(emptyList<String>(), FgsTypePolicy.limitations(pkg(33, FgsTypePolicy.SPECIAL_USE, bootReceiver = true), 35))
        assertEquals(Verdict.SUPPORTED, InstallPolicy.classify(pkg(33, FgsTypePolicy.SPECIAL_USE), device(35)).verdict)
    }

    @Test fun unavailable_type_messages_include_special_use_in_the_offered_types() {
        val l = FgsTypePolicy.limitations(pkg(36, FgsTypePolicy.CAMERA or FgsTypePolicy.SPECIAL_USE), 36)
        assertEquals(listOf("Foreground services of type camera are not available in Vessel " +
            "(it offers: dataSync, mediaPlayback, location, connectedDevice, microphone, shortService, specialUse)."), l)
    }

    @Test fun an_old_target_guest_is_told_about_the_android15_budget_and_boot_rule() {
        val l = FgsTypePolicy.limitations(pkg(33, FgsTypePolicy.DATA_SYNC, bootReceiver = true), 35)
        assertTrue(l.toString(), l.any { it.contains("6 hours") })
        assertTrue(l.toString(), l.any { it.contains("at boot") })
    }

    @Test fun the_android15_rules_are_not_a_vessel_limitation_for_a_guest_targeting_35_plus() {
        assertEquals(emptyList<String>(), FgsTypePolicy.limitations(pkg(35, FgsTypePolicy.DATA_SYNC, bootReceiver = true), 37))
    }

    @Test fun before_android15_an_old_guest_has_no_budget_limitation() {
        assertEquals(emptyList<String>(), FgsTypePolicy.limitations(pkg(30, FgsTypePolicy.DATA_SYNC, bootReceiver = true), 34))
    }

    @Test fun the_install_classification_surfaces_these_as_partial() {
        val c = InstallPolicy.classify(pkg(30, FgsTypePolicy.DATA_SYNC), device(36))
        assertEquals(Verdict.PARTIAL, c.verdict)
        assertEquals(Verdict.SUPPORTED, InstallPolicy.classify(pkg(36, FgsTypePolicy.DATA_SYNC), device(36)).verdict)
    }
}
