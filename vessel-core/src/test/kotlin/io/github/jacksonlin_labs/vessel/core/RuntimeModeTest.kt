/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */
package io.github.jacksonlin_labs.vessel.core
import io.github.jacksonlin_labs.vessel.core.env.RuntimeMode
import io.github.jacksonlin_labs.vessel.core.env.RuntimeMode.Mode
import org.junit.Assert.*
import org.junit.Test
class RuntimeModeTest {
    @Test fun only_the_profile_owner_side_of_a_work_profile_skips_the_engine() {
        assertEquals(Mode.PERSONAL, RuntimeMode.decide(managedProfile = false, profileOwner = false))
        // A profile-owner flag without a managed profile cannot happen; the personal side still wins.
        assertEquals(Mode.PERSONAL, RuntimeMode.decide(managedProfile = false, profileOwner = true))
        assertEquals(Mode.SPACE_OWNER, RuntimeMode.decide(managedProfile = true, profileOwner = true))
        assertEquals(Mode.SPACE_FOREIGN, RuntimeMode.decide(managedProfile = true, profileOwner = false))
        assertTrue(RuntimeMode.runsEngine(Mode.PERSONAL))
        assertTrue("another admin's work profile keeps today's behavior", RuntimeMode.runsEngine(Mode.SPACE_FOREIGN))
        assertFalse(RuntimeMode.runsEngine(Mode.SPACE_OWNER))
    }
}
