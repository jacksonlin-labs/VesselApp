/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import io.github.jacksonlin_labs.vessel.profile.SpaceAvailability.Reason

/** The system space's lifecycle as the personal side tracks it (docs/09 §5.1). */
enum class SpacePhase {
    NOT_SET_UP,

    /** The system's own setup is running; Vessel waits for its result. */
    SETTING_UP,

    /**
     * The system reported success but the space is not visible yet (docs/09 §5.2 step 5): for about
     * 0.3–1 s setup is no longer allowed and the space cannot be seen, which must not read as
     * "unavailable". Ends when the space is visible or the relay handshake succeeds.
     */
    FINISHING,
    READY,
    PAUSED,
    UNAVAILABLE,
}

/**
 * The personal side's `files/system-space.json` (docs/09 §9). A cache of what the system says —
 * the truth is in the system (docs/09 §3 point 4) — plus the two one-time notes the UI owes the
 * user: setup was cancelled, or the space was removed outside Vessel.
 */
data class SpaceStatus(
    val phase: SpacePhase = SpacePhase.NOT_SET_UP,
    /** When [phase] was entered (wall clock, ms). */
    val since: Long = 0,
    val sessionId: String? = null,
    /** `UserManager.getSerialNumberForUser` of the space's user, telling one profile from another. */
    val profileUserSerial: Long? = null,
    val protocolVersion: Int = 0,
    val playEnabled: Boolean? = null,
    /** Google accounts in the space: a count, never names; -1 unknown. */
    val accountCount: Int = -1,
    val lastHandshakeAt: Long = 0,
    val unavailableReason: Reason? = null,
    /** The last relay failure's code (SpaceProtocol/SpaceClient codes), for diagnostics. */
    val lastRelayError: String? = null,
    val setupCanceled: Boolean = false,
    val removedNotice: Boolean = false,
) {
    fun toJson(): String = FlatJson.encode(linkedMapOf(
        "state" to phase.name, "since" to since, "sessionId" to sessionId, "profileUserSerial" to profileUserSerial,
        "protocolVersion" to protocolVersion, "playEnabled" to playEnabled, "accountCount" to accountCount,
        "lastHandshakeAt" to lastHandshakeAt, "unavailableReason" to unavailableReason?.name, "lastRelayError" to lastRelayError,
        "setupCanceled" to setupCanceled, "removedNotice" to removedNotice,
    ))

    companion object {
        /**
         * Reads a state file, including stage A's (`state`, `sessionId`, `updatedAt`). Anything
         * unreadable is NOT_SET_UP: the next observation of the system corrects it either way.
         */
        fun fromJson(text: String?): SpaceStatus {
            val m = text?.let(FlatJson::decode) ?: return SpaceStatus()
            fun long(k: String) = m[k] as? Long
            return SpaceStatus(
                phase = SpacePhase.entries.firstOrNull { it.name == m["state"] } ?: SpacePhase.NOT_SET_UP,
                since = long("since") ?: long("updatedAt") ?: 0,
                sessionId = m["sessionId"] as? String,
                profileUserSerial = long("profileUserSerial"),
                protocolVersion = long("protocolVersion")?.toInt() ?: 0,
                playEnabled = m["playEnabled"] as? Boolean,
                accountCount = long("accountCount")?.toInt() ?: -1,
                lastHandshakeAt = long("lastHandshakeAt") ?: 0,
                unavailableReason = Reason.entries.firstOrNull { it.name == m["unavailableReason"] },
                lastRelayError = m["lastRelayError"] as? String,
                setupCanceled = m["setupCanceled"] == true,
                removedNotice = m["removedNotice"] == true,
            )
        }
    }
}

/** What changes the system space's state. */
sealed interface SpaceEvent {
    data class SetupStarted(val sessionId: String) : SpaceEvent

    /** The system setup's activity result: RESULT_OK or not. */
    data class SetupReturned(val ok: Boolean) : SpaceEvent

    /** A look at the system: [SpaceAvailability] plus `isQuietModeEnabled` of the space's user. */
    data class Observed(val availability: SpaceAvailability.Result, val quiet: Boolean, val serial: Long? = null) : SpaceEvent

    data class HandshakeSucceeded(val protocolVersion: Int, val playEnabled: Boolean, val accountCount: Int, val serial: Long? = null) : SpaceEvent

    /** [spacePresent]: a candidate space is visible right now (CrossProfileApps). */
    data class HandshakeFailed(val code: String, val spacePresent: Boolean, val serial: Long? = null) : SpaceEvent

    /** The user deleted the space from Vessel; no "removed elsewhere" note. */
    data object Wiped : SpaceEvent

    data object NoticesShown : SpaceEvent
}

/**
 * The state machine (docs/09 §5.1, with the stage-A corrections): pure, so every transition is
 * JVM-tested. It trusts the system over its own record — except in the two windows where the
 * system's signals are known to mislead: while the system's setup runs, and the short gap after it
 * reports success (docs/09 §5.2 step 5).
 */
object SpaceStateMachine {
    /** A setup with no result for this long is treated as abandoned (stage A: up to 4.5 min with retries). */
    const val SETUP_STALE_MS = 10 * 60_000L

    /** How long "finishing" outlasts contrary signals (stage A: 0.3–1.06 s observed). */
    const val FINISHING_GRACE_MS = 2 * 60_000L

    /** The relay found no target: the visible profile does not answer as Vessel's space. */
    const val NO_ROUTE = "no_route"

    fun reduce(s: SpaceStatus, e: SpaceEvent, now: Long): SpaceStatus = when (e) {
        is SpaceEvent.SetupStarted ->
            if (s.phase == SpacePhase.NOT_SET_UP || stale(s, now)) SpaceStatus(SpacePhase.SETTING_UP, now, sessionId = e.sessionId)
            else s

        is SpaceEvent.SetupReturned -> when (s.phase) {
            SpacePhase.SETTING_UP, SpacePhase.NOT_SET_UP, SpacePhase.UNAVAILABLE ->
                if (e.ok) s.enter(SpacePhase.FINISHING, now).copy(unavailableReason = null, setupCanceled = false)
                else if (s.phase == SpacePhase.UNAVAILABLE) s
                else s.enter(SpacePhase.NOT_SET_UP, now).copy(setupCanceled = true)
            // The space is already visible or confirmed; a late result changes nothing.
            else -> s
        }

        is SpaceEvent.Observed -> observed(s, e, now)

        is SpaceEvent.HandshakeSucceeded -> s.enter(SpacePhase.READY, now).copy(
            protocolVersion = e.protocolVersion, playEnabled = e.playEnabled, accountCount = e.accountCount,
            lastHandshakeAt = now, lastRelayError = null, unavailableReason = null,
            profileUserSerial = e.serial ?: s.profileUserSerial,
        )

        is SpaceEvent.HandshakeFailed -> {
            val failed = s.copy(lastRelayError = e.code)
            val protectedWindow = s.phase == SpacePhase.SETTING_UP || (s.phase == SpacePhase.FINISHING && now - s.since < FINISHING_GRACE_MS)
            // A visible profile with no relay is not Vessel's (another app's work profile with Vessel inside).
            if (e.code == NO_ROUTE && e.spacePresent && !protectedWindow) {
                failed.enter(SpacePhase.UNAVAILABLE, now).copy(unavailableReason = Reason.EXISTING_PROFILE, profileUserSerial = e.serial ?: s.profileUserSerial)
            } else failed
        }

        SpaceEvent.Wiped -> SpaceStatus(SpacePhase.NOT_SET_UP, now)

        SpaceEvent.NoticesShown -> s.copy(setupCanceled = false, removedNotice = false)
    }

    private fun observed(s: SpaceStatus, e: SpaceEvent.Observed, now: Long): SpaceStatus {
        val present = e.availability.status == SpaceAvailability.Status.PRESENT
        val live = if (e.quiet) SpacePhase.PAUSED else SpacePhase.READY
        return when (s.phase) {
            // The system's setup is in charge; its result, not these signals, ends this phase.
            SpacePhase.SETTING_UP -> if (stale(s, now)) fromScratch(s, e, now) else s
            SpacePhase.FINISHING -> when {
                present -> s.enter(live, now).copy(profileUserSerial = e.serial ?: s.profileUserSerial)
                now - s.since < FINISHING_GRACE_MS -> s
                else -> fromScratch(s, e, now)
            }
            SpacePhase.READY, SpacePhase.PAUSED ->
                if (present) s.enter(live, now).copy(profileUserSerial = e.serial ?: s.profileUserSerial)
                else fromScratch(s, e, now).copy(removedNotice = true)
            SpacePhase.UNAVAILABLE ->
                // A profile shown not to be Vessel's stays so until a handshake proves otherwise.
                if (present && s.unavailableReason == Reason.EXISTING_PROFILE && (e.serial == null || e.serial == s.profileUserSerial)) s
                else fromScratch(s, e, now)
            SpacePhase.NOT_SET_UP -> fromScratch(s, e, now)
        }
    }

    /** What the system's signals alone say (recovery after lost records included, docs/09 §5.3). */
    private fun fromScratch(s: SpaceStatus, e: SpaceEvent.Observed, now: Long): SpaceStatus = when (e.availability.status) {
        SpaceAvailability.Status.PRESENT ->
            s.enter(if (e.quiet) SpacePhase.PAUSED else SpacePhase.READY, now).copy(unavailableReason = null, profileUserSerial = e.serial ?: s.profileUserSerial)
        SpaceAvailability.Status.NOT_SET_UP -> s.enter(SpacePhase.NOT_SET_UP, now).copy(unavailableReason = null)
        SpaceAvailability.Status.UNAVAILABLE -> s.enter(SpacePhase.UNAVAILABLE, now).copy(unavailableReason = e.availability.reason ?: Reason.UNKNOWN)
    }

    private fun stale(s: SpaceStatus, now: Long) = s.phase == SpacePhase.SETTING_UP && now - s.since >= SETUP_STALE_MS

    private fun SpaceStatus.enter(phase: SpacePhase, now: Long) = if (phase == this.phase) this else copy(phase = phase, since = now)
}
