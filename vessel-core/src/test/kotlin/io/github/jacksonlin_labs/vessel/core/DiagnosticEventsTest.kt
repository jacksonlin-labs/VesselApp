/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */
package io.github.jacksonlin_labs.vessel.core
import io.github.jacksonlin_labs.vessel.core.env.DiagnosticEvents
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
class DiagnosticEventsTest {
    @get:Rule val tmp = TemporaryFolder()
    @Test fun persisted_events_are_bounded_and_never_contain_exception_secrets() {
        val dir = tmp.newFolder(); val events = DiagnosticEvents(dir)
        repeat(65) { events.record("update", DiagnosticEvents.failure(IllegalStateException("签名 account@example.com /data/secret token=abc"))) }
        assertEquals(50, DiagnosticEvents(dir).read().size)
        assertTrue(dir.listFiles()!!.none { "secret" in it.readText() || "account" in it.readText() })
        assertTrue(runCatching { events.record("account@example.com", "ok") }.isFailure)
        assertTrue(DiagnosticEvents(dir).read().all { it.result == "signature" })
    }
}
