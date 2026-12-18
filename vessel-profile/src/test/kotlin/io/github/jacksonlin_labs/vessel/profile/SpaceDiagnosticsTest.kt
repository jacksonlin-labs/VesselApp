/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The diagnostic report's system-space section is redacted by construction (docs/09 §10, S20). */
class SpaceDiagnosticsTest {

    private val status = SpaceStatus(SpacePhase.READY, since = 1, sessionId = "3f2a9c1e-session", profileUserSerial = 987654,
        protocolVersion = 1, playEnabled = true, accountCount = 1, lastHandshakeAt = 1_761_400_000_000, lastRelayError = "timeout")
    private val rows = listOf(
        SystemRecord("com.example.privatechat", displayName = "alice@example.com", label = "Private Chat", addedAt = 1,
            source = SystemSource.PREINSTALLED, state = SystemRecordState.PRESENT, lastSeenAt = 2),
        SystemRecord("com.example.bank", displayName = "Work account", label = "Bank", addedAt = 1,
            source = SystemSource.PLAY, state = SystemRecordState.PENDING_PLAY, lastSeenAt = 2),
    )
    private val client = SpaceDiagnostics.Client(negotiated = 1, lastFailure = "paused", lastHandshakeMs = 88, appsChangedReceived = 3)

    @Test fun the_section_holds_no_names_ids_or_free_text() {
        val text = SpaceDiagnostics.section(status, rows, listOf("no_debugging_features", "no_bluetooth_sharing"), client).toString()
        for (secret in listOf("alice", "@", "example", "Private Chat", "Work account", "privatechat", "bank", "3f2a9c1e", "987654")) {
            assertFalse("$secret leaked: $text", text.contains(secret, ignoreCase = true))
        }
    }

    @Test fun it_counts_and_keeps_machine_words() {
        val section = SpaceDiagnostics.section(status, rows, listOf("no_install_unknown_sources", "Weird Value!"), client)
        assertEquals("READY", section["phase"])
        assertEquals(1, section["googleAccounts"])
        assertEquals(2, section["instances"])
        assertEquals(mapOf("present" to 1, "pendingPlay" to 1, "spaceRemoved" to 0), section["instanceStates"])
        assertEquals(mapOf("preinstalled" to 1, "play" to 1, "external" to 0), section["instanceSources"])
        assertEquals(listOf("no_install_unknown_sources"), section["restrictions"])
        assertEquals("timeout", section["lastRelayError"])
        assertEquals("paused", section["lastClientFailure"])
        assertEquals(88L, section["lastHandshakeMs"])
    }

    @Test fun free_text_errors_are_reduced_to_other() {
        val section = SpaceDiagnostics.section(status.copy(lastRelayError = "java.lang.SecurityException: user alice@example.com"), emptyList(), emptyList(), client.copy(lastFailure = null))
        assertEquals("other", section["lastRelayError"])
        assertEquals(null, section["lastClientFailure"])
    }
}
