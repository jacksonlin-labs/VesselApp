/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client

import io.github.jacksonlin_labs.vessel.client.bootstrap.ProcessClassifier
import io.github.jacksonlin_labs.vessel.client.bootstrap.ProcessIdentity
import io.github.jacksonlin_labs.vessel.client.bootstrap.ProcessType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Process classification by name (docs/01 §2, docs/02 §1) — framework-free. */
class ProcessClassifierTest {

    private val pkg = "io.github.jacksonlin_labs.vessel"
    private fun classify(name: String) = ProcessClassifier.classify(name, pkg)

    @Test fun main_process_is_the_ui() {
        assertEquals(ProcessIdentity(ProcessType.UI), classify(pkg))
    }

    @Test fun core_suffix_is_the_server() {
        assertEquals(ProcessIdentity(ProcessType.SERVER), classify("$pkg:core"))
        assertEquals("$pkg:core", ProcessClassifier.serverProcessName(pkg))
    }

    @Test fun pN_suffix_is_a_guest_with_its_slot() {
        assertEquals(ProcessIdentity(ProcessType.GUEST, stubSlot = 0), classify("$pkg:p0"))
        assertEquals(ProcessIdentity(ProcessType.GUEST, stubSlot = 17), classify("$pkg:p17"))
        assertEquals("$pkg:p17", ProcessClassifier.stubProcessName(pkg, 17))
    }

    @Test fun stub_cmdline_keeps_the_host_name_and_appends_the_guest_suffix() {
        assertEquals("$pkg:p4:media", ProcessClassifier.stubCmdline(pkg, 4, "org.mozilla.firefox:media"))
        assertEquals("$pkg:p0:remote:sub", ProcessClassifier.stubCmdline(pkg, 0, "com.other.app:remote:sub"))
        assertNull(ProcessClassifier.stubCmdline(pkg, 4, "org.mozilla.firefox"))
        assertNull(ProcessClassifier.stubCmdline(pkg, 4, "org.mozilla.firefox:"))
    }

    @Test fun an_unknown_private_suffix_is_a_child() {
        assertEquals(ProcessIdentity(ProcessType.CHILD), classify("$pkg:sandboxed_process0"))
    }

    @Test fun a_foreign_process_name_is_a_child() {
        assertEquals(ProcessIdentity(ProcessType.CHILD), classify("com.other.app"))
        assertEquals(ProcessIdentity(ProcessType.CHILD), classify("com.other.app:p0"))
    }
}
