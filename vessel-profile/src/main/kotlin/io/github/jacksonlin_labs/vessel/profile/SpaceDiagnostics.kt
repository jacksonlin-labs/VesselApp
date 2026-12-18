/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

/**
 * The system-space section of the diagnostic report (docs/09 §10): state, handshake, the last relay
 * error and result codes, counted — redacted by construction. It never carries an app's package
 * name, label or the user's names for instances, a session or user id, or anything about accounts
 * but their number; free text is dropped unless it is one of the fixed machine words.
 */
object SpaceDiagnostics {

    /** What the client knows beyond the state file. */
    data class Client(val negotiated: Int, val lastFailure: String?, val lastHandshakeMs: Long, val appsChangedReceived: Int)

    private val WORD = Regex("[a-z][a-z_]{0,40}")

    fun section(status: SpaceStatus, rows: List<SystemRecord>, restrictions: List<String>, client: Client): Map<String, Any?> = linkedMapOf(
        "phase" to status.phase.name,
        "unavailableReason" to status.unavailableReason?.name,
        "protocolVersion" to status.protocolVersion,
        "negotiatedVersion" to client.negotiated,
        "playEnabled" to status.playEnabled,
        "googleAccounts" to status.accountCount,
        "lastHandshakeAt" to status.lastHandshakeAt.takeIf { it > 0 },
        "lastHandshakeMs" to client.lastHandshakeMs.takeIf { it >= 0 },
        "lastRelayError" to word(status.lastRelayError),
        "lastClientFailure" to word(client.lastFailure),
        "appsChangedReceived" to client.appsChangedReceived,
        "instances" to rows.size,
        "instanceStates" to SystemRecordState.entries.associate { s -> s.column to rows.count { it.state == s } },
        "instanceSources" to SystemSource.entries.associate { s -> s.column to rows.count { it.source == s } },
        "restrictions" to restrictions.filter { WORD.matches(it) }.sorted(),
    )

    private fun word(value: String?): String? = value?.takeIf { WORD.matches(it) } ?: value?.let { "other" }
}
