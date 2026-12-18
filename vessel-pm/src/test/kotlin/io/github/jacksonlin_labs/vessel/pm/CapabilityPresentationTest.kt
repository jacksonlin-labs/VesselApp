/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm

import io.github.jacksonlin_labs.vessel.pm.install.AbiSelection
import io.github.jacksonlin_labs.vessel.pm.install.CapabilityPresentation
import io.github.jacksonlin_labs.vessel.pm.install.CapabilityStatus
import io.github.jacksonlin_labs.vessel.pm.install.Classification
import io.github.jacksonlin_labs.vessel.pm.install.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The capability classification → UI presentation mapping (docs/04 §2), on the JVM. */
class CapabilityPresentationTest {

    private fun classification(
        verdict: Verdict,
        refusals: List<String> = emptyList(),
        limitations: List<String> = emptyList(),
        detection: Boolean = false,
    ) = Classification(verdict, AbiSelection.None, refusals, limitations, detection)

    @Test fun supported_app_shows_supported() {
        val d = CapabilityPresentation.present(classification(Verdict.SUPPORTED))
        assertEquals(CapabilityStatus.SUPPORTED, d.status)
        assertTrue(d.details.isEmpty())
    }

    @Test fun partial_app_shows_its_limitations() {
        val d = CapabilityPresentation.present(
            classification(Verdict.PARTIAL, limitations = listOf("Push may be unreliable")),
        )
        assertEquals(CapabilityStatus.PARTIAL, d.status)
        assertEquals(listOf("Push may be unreliable"), d.details)
    }

    @Test fun refused_app_shows_the_refusal_reasons() {
        val d = CapabilityPresentation.present(
            classification(Verdict.REFUSED, refusals = listOf("Declares REQUIRE_SECURE_ENV")),
        )
        assertEquals(CapabilityStatus.REFUSED, d.status)
        assertEquals(listOf("Declares REQUIRE_SECURE_ENV"), d.details)
    }

    @Test fun detection_warning_wins_over_supported_or_partial() {
        val d = CapabilityPresentation.present(
            classification(Verdict.PARTIAL, limitations = listOf("Billing will not work"), detection = true),
        )
        assertEquals(CapabilityStatus.KNOWN_TO_DETECT, d.status)
        assertTrue("keeps the partial limitation too", d.details.contains("Billing will not work"))
    }

    @Test fun a_refusal_still_wins_over_a_detection_warning() {
        val d = CapabilityPresentation.present(
            classification(Verdict.REFUSED, refusals = listOf("32-bit only on a 64-bit device"), detection = true),
        )
        assertEquals(CapabilityStatus.REFUSED, d.status)
    }
}
