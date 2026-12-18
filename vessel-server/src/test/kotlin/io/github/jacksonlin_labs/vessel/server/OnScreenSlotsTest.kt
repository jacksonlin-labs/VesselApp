/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OnScreenSlotsTest {

    private val stub = "io.github.jacksonlin_labs.vessel.client.activity.stub"

    @Test fun both_stub_flavours_name_their_slot() {
        assertEquals(0, OnScreenSlots.slotOfStubActivity("$stub.StubActivity\$P0"))
        assertEquals(7, OnScreenSlots.slotOfStubActivity("$stub.StubDialogActivity\$P7"))
    }

    @Test fun host_screens_and_other_classes_have_no_slot() {
        assertNull(OnScreenSlots.slotOfStubActivity("io.github.jacksonlin_labs.vessel.LibraryActivity"))
        assertNull(OnScreenSlots.slotOfStubActivity("$stub.StubActivity"))
        assertNull(OnScreenSlots.slotOfStubActivity("$stub.StubActivity\$P0x"))
        assertNull(OnScreenSlots.slotOfStubActivity("org.mozilla.fenix.HomeActivity"))
    }
}
