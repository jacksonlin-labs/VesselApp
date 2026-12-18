/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import io.github.jacksonlin_labs.vessel.profile.SpaceAvailability.Reason
import io.github.jacksonlin_labs.vessel.profile.SpaceAvailability.Result
import io.github.jacksonlin_labs.vessel.profile.SpaceAvailability.Status
import io.github.jacksonlin_labs.vessel.profile.SpaceEvent.HandshakeFailed
import io.github.jacksonlin_labs.vessel.profile.SpaceEvent.HandshakeSucceeded
import io.github.jacksonlin_labs.vessel.profile.SpaceEvent.Observed
import io.github.jacksonlin_labs.vessel.profile.SpaceEvent.SetupReturned
import io.github.jacksonlin_labs.vessel.profile.SpaceEvent.SetupStarted
import io.github.jacksonlin_labs.vessel.profile.SpaceStateMachine.FINISHING_GRACE_MS
import io.github.jacksonlin_labs.vessel.profile.SpaceStateMachine.SETUP_STALE_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `system-space.json`'s state machine (docs/09 §5), including the stage-A timing findings. */
class SpaceStateMachineTest {

    private val present = Observed(Result(Status.PRESENT), quiet = false, serial = 7)
    private val paused = Observed(Result(Status.PRESENT), quiet = true, serial = 7)
    private val notSetUp = Observed(Result(Status.NOT_SET_UP), quiet = false)
    private fun unavailable(reason: Reason) = Observed(Result(Status.UNAVAILABLE, reason), quiet = false)

    private fun SpaceStatus.on(e: SpaceEvent, now: Long) = SpaceStateMachine.reduce(this, e, now)

    private val settingUp = SpaceStatus().on(SetupStarted("s1"), 1_000)
    private val finishing = settingUp.on(SetupReturned(true), 2_000)
    private val ready = finishing.on(present, 2_500)

    @Test fun setup_runs_not_set_up_to_setting_up_to_finishing_to_ready() {
        assertEquals(SpaceStatus(SpacePhase.SETTING_UP, 1_000, sessionId = "s1"), settingUp)
        assertEquals(SpacePhase.FINISHING, finishing.phase)
        assertEquals(2_000, finishing.since)
        assertEquals(SpacePhase.READY, ready.phase)
        assertEquals(7L, ready.profileUserSerial)
        assertEquals("s1", ready.sessionId)
    }

    @Test fun the_gap_after_result_ok_never_reads_as_unavailable() {
        // Stage A: RESULT_OK arrived 0.3–1.06 s before the space was visible, while setup was already
        // disallowed — the raw signals say UNAVAILABLE or NOT_SET_UP for that moment.
        for (signal in listOf(unavailable(Reason.UNKNOWN), unavailable(Reason.EXISTING_PROFILE), notSetUp)) {
            assertEquals(finishing, finishing.on(signal, 2_000 + 1_060))
            assertEquals(finishing, finishing.on(signal, 2_000 + FINISHING_GRACE_MS - 1))
        }
        // A relay with no route yet (the filter is registered at the end of the space's setup) neither.
        assertEquals(SpacePhase.FINISHING, finishing.on(HandshakeFailed("no_route", spacePresent = true), 2_500).phase)
    }

    @Test fun finishing_ends_by_handshake_or_visibility() {
        val shaken = finishing.on(HandshakeSucceeded(1, playEnabled = true, accountCount = 0, serial = 7), 2_400)
        assertEquals(SpacePhase.READY, shaken.phase)
        assertEquals(1, shaken.protocolVersion)
        assertEquals(true, shaken.playEnabled)
        assertEquals(0, shaken.accountCount)
        assertEquals(2_400, shaken.lastHandshakeAt)
        assertEquals(SpacePhase.READY, finishing.on(present, 2_300).phase)
        assertEquals(SpacePhase.PAUSED, finishing.on(paused, 2_300).phase)
    }

    @Test fun finishing_falls_back_to_the_system_after_its_grace() {
        val late = 2_000 + FINISHING_GRACE_MS
        assertEquals(SpacePhase.NOT_SET_UP, finishing.on(notSetUp, late).phase)
        val u = finishing.on(unavailable(Reason.MANAGED_DEVICE), late)
        assertEquals(SpacePhase.UNAVAILABLE, u.phase)
        assertEquals(Reason.MANAGED_DEVICE, u.unavailableReason)
    }

    @Test fun signals_during_the_systems_setup_are_ignored_until_it_goes_stale() {
        for (signal in listOf(unavailable(Reason.UNKNOWN), notSetUp, present)) {
            assertEquals(settingUp, settingUp.on(signal, 1_000 + SETUP_STALE_MS - 1))
        }
        assertEquals(SpacePhase.NOT_SET_UP, settingUp.on(notSetUp, 1_000 + SETUP_STALE_MS).phase)
        assertEquals(SpacePhase.READY, settingUp.on(present, 1_000 + SETUP_STALE_MS).phase)
        // A stale setup can be started again; a running one cannot.
        assertEquals(settingUp, settingUp.on(SetupStarted("s2"), 2_000))
        assertEquals("s2", settingUp.on(SetupStarted("s2"), 1_000 + SETUP_STALE_MS).sessionId)
    }

    @Test fun cancelling_returns_to_not_set_up_with_a_one_time_note() {
        val canceled = settingUp.on(SetupReturned(false), 3_000)
        assertEquals(SpacePhase.NOT_SET_UP, canceled.phase)
        assertTrue(canceled.setupCanceled)
        assertFalse(canceled.on(SpaceEvent.NoticesShown, 3_100).setupCanceled)
        assertFalse("a new attempt clears it", canceled.on(SetupStarted("s3"), 3_200).setupCanceled)
        // A late result once the space is visible changes nothing.
        assertEquals(ready, ready.on(SetupReturned(false), 4_000))
    }

    @Test fun every_unavailable_reason_is_kept_from_the_observation() {
        for (reason in Reason.entries) {
            val s = SpaceStatus().on(unavailable(reason), 10)
            assertEquals(SpacePhase.UNAVAILABLE, s.phase)
            assertEquals(reason, s.unavailableReason)
            assertEquals("setup cannot start while unavailable", s, s.on(SetupStarted("x"), 11))
        }
        assertEquals(Reason.UNKNOWN, SpaceStatus().on(Observed(Result(Status.UNAVAILABLE), quiet = false), 10).unavailableReason)
        // The condition can clear (the other work profile was removed).
        val cleared = SpaceStatus().on(unavailable(Reason.EXISTING_PROFILE), 10).on(notSetUp, 20)
        assertEquals(SpacePhase.NOT_SET_UP, cleared.phase)
        assertNull(cleared.unavailableReason)
    }

    @Test fun pause_and_resume_follow_quiet_mode() {
        val p = ready.on(paused, 5_000)
        assertEquals(SpacePhase.PAUSED, p.phase)
        assertEquals(5_000, p.since)
        assertEquals(SpacePhase.READY, p.on(present, 6_000).phase)
        // A paused space drops relay requests silently: the timeout leaves it paused.
        assertEquals(SpacePhase.PAUSED, p.on(HandshakeFailed("timeout", spacePresent = true), 5_500).phase)
        assertEquals("timeout", p.on(HandshakeFailed("timeout", spacePresent = true), 5_500).lastRelayError)
    }

    @Test fun removal_outside_vessel_leaves_a_one_time_note_and_wipe_does_not() {
        for (from in listOf(ready, ready.on(paused, 5_000))) {
            val gone = from.on(notSetUp, 9_000)
            assertEquals(SpacePhase.NOT_SET_UP, gone.phase)
            assertTrue(gone.removedNotice)
            assertFalse(gone.on(SpaceEvent.NoticesShown, 9_100).removedNotice)
        }
        val wiped = ready.on(SpaceEvent.Wiped, 9_000)
        assertEquals(SpaceStatus(SpacePhase.NOT_SET_UP, 9_000), wiped)
    }

    @Test fun lost_records_recover_from_the_system() {
        // Personal data cleared (stage A A8): the space is visible again → READY; the handshake confirms.
        val recovered = SpaceStatus().on(present, 100)
        assertEquals(SpacePhase.READY, recovered.phase)
        assertEquals(SpacePhase.PAUSED, SpaceStatus().on(paused, 100).phase)
    }

    @Test fun a_visible_profile_without_vessels_relay_is_someone_elses() {
        val foreign = SpaceStatus().on(present, 100).on(HandshakeFailed("no_route", spacePresent = true, serial = 7), 200)
        assertEquals(SpacePhase.UNAVAILABLE, foreign.phase)
        assertEquals(Reason.EXISTING_PROFILE, foreign.unavailableReason)
        assertEquals("it stays so while the same profile is visible", foreign, foreign.on(present, 300))
        assertEquals("a handshake proves otherwise", SpacePhase.READY, foreign.on(HandshakeSucceeded(1, true, 0, 7), 400).phase)
        assertEquals("a different profile is looked at afresh", SpacePhase.READY, foreign.on(present.copy(serial = 8), 500).phase)
        // No route with no space visible is just the removal, which the observation reports.
        assertEquals(SpacePhase.READY, ready.on(HandshakeFailed("no_route", spacePresent = false), 9_000).phase)
    }

    @Test fun the_state_file_round_trips_and_reads_stage_a_files() {
        val s = ready.on(HandshakeSucceeded(1, playEnabled = false, accountCount = 2), 3_000).copy(lastRelayError = "timeout \"x\"\n")
        assertEquals(s, SpaceStatus.fromJson(s.toJson()))
        val u = SpaceStatus().on(unavailable(Reason.FEATURE_MISSING), 10)
        assertEquals(u, SpaceStatus.fromJson(u.toJson()))
        // Stage A wrote {state, updatedAt, sessionId}.
        val a = SpaceStatus.fromJson("""{"state":"SETTING_UP","updatedAt":1761400000000,"sessionId":"abc"}""")
        assertEquals(SpaceStatus(SpacePhase.SETTING_UP, 1761400000000, sessionId = "abc"), a)
        for (bad in listOf(null, "", "not json", """{"state":"LOST"}""", """{"state":["READY"]}""")) {
            assertEquals(bad.toString(), SpacePhase.NOT_SET_UP, SpaceStatus.fromJson(bad).phase)
        }
    }
}
