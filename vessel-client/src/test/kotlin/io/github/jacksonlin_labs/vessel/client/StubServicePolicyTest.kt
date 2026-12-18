/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client

import io.github.jacksonlin_labs.vessel.client.service.StubServicePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The stub Service grid's names (docs/02 §5), in lockstep with vessel-client's manifest. */
class StubServicePolicyTest {

    @Test fun names_round_trip() {
        val name = StubServicePolicy.stubClassName(2, 3)
        assertEquals("io.github.jacksonlin_labs.vessel.client.service.stub.StubService\$P2S3", name)
        assertEquals(2 to 3, StubServicePolicy.parse(name))
        assertEquals(StubServicePolicy.STUBS_PER_SLOT, StubServicePolicy.stubClassNames(1).size)
    }

    @Test fun other_classes_are_not_stubs() {
        assertNull(StubServicePolicy.parse("io.github.jacksonlin_labs.vessel.client.service.anchor.FgsAnchorService"))
        assertNull(StubServicePolicy.parse("com.example.StubService\$P0S0"))
    }
}
