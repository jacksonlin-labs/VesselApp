/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm

import io.github.jacksonlin_labs.vessel.pm.install.AbiSelection
import io.github.jacksonlin_labs.vessel.pm.install.AppOrigin
import io.github.jacksonlin_labs.vessel.pm.install.Classification
import io.github.jacksonlin_labs.vessel.pm.install.GoogleDependency
import io.github.jacksonlin_labs.vessel.pm.install.Placement
import io.github.jacksonlin_labs.vessel.pm.install.PlacementInput
import io.github.jacksonlin_labs.vessel.pm.install.PlacementReason
import io.github.jacksonlin_labs.vessel.pm.install.Space
import io.github.jacksonlin_labs.vessel.pm.install.SpacePlacement
import io.github.jacksonlin_labs.vessel.pm.install.SystemRoute
import io.github.jacksonlin_labs.vessel.pm.install.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The space recommendation (docs/09 §8.3), every row and the order between them. */
class SpacePlacementTest {

    private val plain = PlacementInput(
        origin = AppOrigin.DEVICE, preinstalled = false, requireSecureEnv = false, googleDependencies = emptyList(),
        knownToDetect = false, systemHasPackage = false, vesselRefused = false,
    )
    private val both = listOf(Space.VESSEL, Space.SYSTEM)

    private fun decide(input: PlacementInput) = SpacePlacement.decide(input)

    @Test fun a_file_source_offers_only_the_vessel_space() {
        // First row: it wins over everything else, a Google app or a secure-env app included.
        for (input in listOf(
            plain.copy(origin = AppOrigin.FILE),
            plain.copy(origin = AppOrigin.FILE, requireSecureEnv = true, googleDependencies = listOf(GoogleDependency.GOOGLE_APP)),
            plain.copy(origin = AppOrigin.FILE, preinstalled = true, knownToDetect = true, systemHasPackage = true),
        )) {
            assertEquals(Placement(listOf(Space.VESSEL), Space.VESSEL, PlacementReason.FILE_SOURCE, null), decide(input))
        }
    }

    @Test fun require_secure_env_offers_only_the_system_space() {
        assertEquals(Placement(listOf(Space.SYSTEM), Space.SYSTEM, PlacementReason.SECURE_ENV, SystemRoute.PLAY_IN_SPACE),
            decide(plain.copy(requireSecureEnv = true, vesselRefused = true)))
        assertEquals(SystemRoute.ENABLE_PREINSTALLED, decide(plain.copy(requireSecureEnv = true, preinstalled = true)).systemRoute)
        // Ahead of the "system space already has it" row: the card says it is already there.
        val present = decide(plain.copy(requireSecureEnv = true, systemHasPackage = true))
        assertEquals(listOf(Space.SYSTEM), present.options)
        assertEquals(SystemRoute.ALREADY_IN_SPACE, present.systemRoute)
    }

    @Test fun an_app_already_in_the_system_space_offers_only_the_vessel_space() {
        assertEquals(Placement(listOf(Space.VESSEL), Space.VESSEL, PlacementReason.SYSTEM_HAS_ONE, null),
            decide(plain.copy(systemHasPackage = true, googleDependencies = listOf(GoogleDependency.FIREBASE), knownToDetect = true)))
    }

    @Test fun googles_own_app_prefers_the_system_space() {
        assertEquals(Placement(both, Space.SYSTEM, PlacementReason.GOOGLE_APP, SystemRoute.ENABLE_PREINSTALLED),
            decide(plain.copy(preinstalled = true, googleDependencies = listOf(GoogleDependency.GMS_VERSION_META, GoogleDependency.GOOGLE_APP))))
    }

    @Test fun every_other_google_signal_prefers_the_system_space() {
        for (signal in GoogleDependency.entries - GoogleDependency.GOOGLE_APP) {
            assertEquals(signal.name, Placement(both, Space.SYSTEM, PlacementReason.NEEDS_GOOGLE, SystemRoute.PLAY_IN_SPACE),
                decide(plain.copy(googleDependencies = listOf(signal))))
        }
    }

    @Test fun an_app_known_to_detect_prefers_the_system_space() {
        assertEquals(Placement(both, Space.SYSTEM, PlacementReason.DETECTS, SystemRoute.PLAY_IN_SPACE), decide(plain.copy(knownToDetect = true)))
        assertEquals(PlacementReason.NEEDS_GOOGLE, decide(plain.copy(knownToDetect = true, googleDependencies = listOf(GoogleDependency.FIREBASE))).reason)
    }

    @Test fun a_vessel_space_refusal_moves_the_preselection_only() {
        // 32-bit, 16 KB or split refusals concern the Vessel space; the system space installs for real.
        assertEquals(Placement(both, Space.SYSTEM, PlacementReason.VESSEL_CANNOT_RUN, SystemRoute.PLAY_IN_SPACE), decide(plain.copy(vesselRefused = true)))
    }

    @Test fun everything_else_stays_in_the_vessel_space() {
        assertEquals(Placement(both, Space.VESSEL, PlacementReason.DEFAULT, SystemRoute.PLAY_IN_SPACE), decide(plain))
        assertEquals(SystemRoute.ENABLE_PREINSTALLED, decide(plain.copy(preinstalled = true)).systemRoute)
    }

    @Test fun preinstalled_means_the_personal_sides_system_flags() {
        assertTrue(SpacePlacement.isPreinstalled(SpacePlacement.FLAG_SYSTEM))
        assertTrue("an updated preinstalled app is still preinstalled", SpacePlacement.isPreinstalled(SpacePlacement.FLAG_SYSTEM or SpacePlacement.FLAG_UPDATED_SYSTEM_APP))
        assertTrue(SpacePlacement.isPreinstalled(SpacePlacement.FLAG_UPDATED_SYSTEM_APP))
        assertFalse(SpacePlacement.isPreinstalled(0))
        assertFalse("other flags (debuggable, large heap…) are not", SpacePlacement.isPreinstalled((1 shl 1) or (1 shl 20)))
        // The values are the SDK's own (android.content.pm.ApplicationInfo).
        assertEquals(0x1, SpacePlacement.FLAG_SYSTEM)
        assertEquals(0x80, SpacePlacement.FLAG_UPDATED_SYSTEM_APP)
    }

    @Test fun the_input_follows_the_classification() {
        val refused = Classification(Verdict.REFUSED, AbiSelection.Incompatible, listOf("x"), emptyList(), detectionWarning = true,
            googleDependencies = listOf(GoogleDependency.PLAY_BILLING))
        val input = SpacePlacement.input(refused, requireSecureEnv = false, origin = AppOrigin.DEVICE, preinstalled = true, systemHasPackage = false)
        assertEquals(plain.copy(preinstalled = true, googleDependencies = listOf(GoogleDependency.PLAY_BILLING), knownToDetect = true, vesselRefused = true), input)
    }

    @Test fun reason_keys_are_the_documented_ones() {
        assertEquals(
            listOf("reason_file_source", "reason_secure_env", "reason_system_has_one", "reason_google_app", "reason_needs_google",
                "reason_detects", "reason_vessel_cannot_run", "reason_default"),
            PlacementReason.entries.map { it.key },
        )
    }
}
