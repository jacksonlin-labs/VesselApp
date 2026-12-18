/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */
package io.github.jacksonlin_labs.vessel.profile
import io.github.jacksonlin_labs.vessel.profile.SpaceAvailability.Probe
import io.github.jacksonlin_labs.vessel.profile.SpaceAvailability.Reason
import io.github.jacksonlin_labs.vessel.profile.SpaceAvailability.Status
import org.junit.Assert.*
import org.junit.Test
class SpaceAvailabilityTest {
    private val clean = Probe(provisioningAllowed = true, featureManagedUsers = true, ownProfileCandidate = false, otherProfiles = 0, organizationOwned = false)

    @Test fun refusals_are_explained_from_public_signals_in_order() {
        assertEquals(SpaceAvailability.Result(Status.NOT_SET_UP), SpaceAvailability.infer(clean))
        assertEquals(Status.PRESENT, SpaceAvailability.infer(clean.copy(provisioningAllowed = false, ownProfileCandidate = true)).status)
        assertEquals(Reason.FEATURE_MISSING, SpaceAvailability.infer(clean.copy(featureManagedUsers = false)).reason)
        assertEquals(Reason.MANAGED_DEVICE, SpaceAvailability.infer(clean.copy(provisioningAllowed = false, organizationOwned = true, otherProfiles = 1)).reason)
        assertEquals(Reason.EXISTING_PROFILE, SpaceAvailability.infer(clean.copy(provisioningAllowed = false, otherProfiles = 1)).reason)
        // No public signal for the user limit: an unexplained refusal stays UNKNOWN, never guessed.
        assertEquals(Reason.UNKNOWN, SpaceAvailability.infer(clean.copy(provisioningAllowed = false)).reason)
        assertNull(SpaceAvailability.infer(clean).reason)
    }
}

class SpaceOwnerProcessTest {
    @Test fun only_the_engines_own_processes_are_switched_off_in_the_space() {
        val pkg = "io.github.jacksonlin_labs.vessel.validation"
        assertTrue(SpaceOwner.isEngineProcess("$pkg:core", pkg))
        assertTrue(SpaceOwner.isEngineProcess("$pkg:p0", pkg))
        assertTrue(SpaceOwner.isEngineProcess("$pkg:p12", pkg))
        assertFalse("the main process hosts the space side itself", SpaceOwner.isEngineProcess(pkg, pkg))
        assertFalse(SpaceOwner.isEngineProcess(null, pkg))
        assertFalse(SpaceOwner.isEngineProcess("$pkg:pX", pkg))
        assertFalse("another package's process name is never ours", SpaceOwner.isEngineProcess("other:core", pkg))
    }
}
