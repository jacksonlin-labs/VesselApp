/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import io.github.jacksonlin_labs.vessel.profile.SpaceProtocol.Negotiation.Agreed
import io.github.jacksonlin_labs.vessel.profile.SpaceProtocol.Negotiation.Incompatible
import io.github.jacksonlin_labs.vessel.profile.SpaceProtocol.Range
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The relay protocol v1 (docs/09 §6.3): version negotiation, caller identity, the frozen interface. */
class SpaceProtocolTest {

    private fun both(a: Range, b: Range) = SpaceProtocol.negotiate(a, b) to SpaceProtocol.negotiate(b, a)

    @Test fun equal_versions_agree() {
        assertEquals(Agreed(1) to Agreed(1), both(Range(1, 1), Range(1, 1)))
        assertEquals(Range(SpaceProtocol.VERSION, SpaceProtocol.MIN_VERSION), SpaceProtocol.OURS)
    }

    @Test fun the_newer_side_steps_down_within_its_minimum() {
        // An update reaches the two users' processes at slightly different moments (docs/09 §5.3).
        assertEquals(Agreed(1) to Agreed(1), both(Range(2, 1), Range(1, 1)))
        assertEquals(Agreed(2) to Agreed(2), both(Range(3, 2), Range(2, 1)))
    }

    @Test fun no_common_version_names_the_side_to_update() {
        assertEquals(Incompatible(peerTooOld = true) to Incompatible(peerTooOld = false), both(Range(3, 3), Range(2, 1)))
        // The stage-A prototype (0) is below v1's minimum.
        assertEquals(Incompatible(peerTooOld = true), SpaceProtocol.negotiate(SpaceProtocol.OURS, Range(0, 0)))
    }

    @Test fun the_minimum_is_at_most_one_version_behind() {
        assertTrue(SpaceProtocol.MIN_VERSION <= SpaceProtocol.VERSION)
        assertTrue(SpaceProtocol.VERSION - SpaceProtocol.MIN_VERSION <= 1)
    }

    @Test fun only_this_app_in_another_user_is_the_same_app() {
        val me = 10_123                   // user 0, app id 10123
        assertTrue(SpaceProtocol.sameApp(me, me))
        assertTrue("the same app in work profile user 10", SpaceProtocol.sameApp(10 * 100_000 + 10_123, me))
        assertTrue("and in user 11 after a re-setup", SpaceProtocol.sameApp(11 * 100_000 + 10_123, me))
        assertFalse("another app", SpaceProtocol.sameApp(10_124, me))
        assertFalse("another app in the profile", SpaceProtocol.sameApp(10 * 100_000 + 10_124, me))
        assertFalse(SpaceProtocol.sameApp(-1, me))
    }

    @Test fun every_result_code_has_a_message_key_and_unknown_codes_read_as_failed() {
        assertEquals(SpaceProtocol.CODES.size, SpaceProtocol.CODES.toSet().size)
        for (code in SpaceProtocol.CODES) assertEquals("space_result_$code", SpaceProtocol.messageKey(code))
        assertEquals("space_result_failed", SpaceProtocol.messageKey("a_newer_peers_code"))
        assertEquals("space_result_failed", SpaceProtocol.messageKey(null))
    }

    @Test fun the_service_interface_only_grows() {
        // Transaction codes follow declaration order: v1's methods keep these positions forever.
        assertEquals(listOf(
            "protocolVersion", "state", "listApps", "addFromDevice", "launch", "launchIntent", "remove", "wipeSpace", "addCallback",
            "minProtocolVersion", "removeCallback", "retryPlay",
        ), methods("ISpaceService"))
    }

    @Test fun the_callback_interface_only_grows() {
        assertEquals(listOf("onConnected", "onAppsChanged"), methods("ISpaceCallback"))
    }

    /** Method names in declaration order, from the AIDL source (comments stripped). */
    private fun methods(name: String): List<String> {
        val file = File("src/main/aidl/io/github/jacksonlin_labs/vessel/profile/$name.aidl")
        assertTrue(file.absolutePath, file.isFile)
        val body = file.readText().replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("//[^\n]*"), "")
            .substringAfter("interface $name").substringAfter('{').substringBeforeLast('}')
        return Regex("""([A-Za-z_][A-Za-z0-9_]*)\s*\(""").findAll(body).map { it.groupValues[1] }.toList()
    }
}
