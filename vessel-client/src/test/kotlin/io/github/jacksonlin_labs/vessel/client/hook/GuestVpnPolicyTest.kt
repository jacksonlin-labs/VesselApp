/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.hook

import io.github.jacksonlin_labs.vessel.client.hook.GuestVpnPolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuestVpnPolicyTest {

    @Test fun prepare_and_establish_are_answered_by_vessel_never_the_system() {
        assertEquals(Decision.Answer(false), GuestVpnPolicy.decide("prepareVpn"))
        assertEquals(Decision.Answer(null), GuestVpnPolicy.decide("establishVpn"))
    }

    @Test fun anything_that_changes_vpn_state_is_refused() {
        for (m in listOf("setVpnPackageAuthorization", "setAlwaysOnVpnPackage", "startVpnProfile", "provisionVpnProfile",
            "deleteVpnProfile", "stopVpnProfile", "startLegacyVpn", "updateLockdownVpn", "factoryReset", "someFutureMethod")) {
            assertEquals(m, Decision.Refuse, GuestVpnPolicy.decide(m))
        }
    }

    @Test fun only_read_only_queries_reach_the_system() {
        for (m in listOf("getVpnConfig", "getLegacyVpnInfo", "isAlwaysOnVpnPackageSupported", "getAlwaysOnVpnPackage")) {
            assertEquals(m, Decision.PassThrough, GuestVpnPolicy.decide(m))
        }
    }

    @Test fun the_consent_screen_is_recognised() {
        assertTrue(GuestVpnPolicy.isConsentScreen("com.android.vpndialogs", "com.android.vpndialogs.ConfirmDialog"))
        assertFalse(GuestVpnPolicy.isConsentScreen("com.android.vpndialogs", "com.android.vpndialogs.ManageDialog"))
        assertFalse(GuestVpnPolicy.isConsentScreen("com.example", "com.example.ConfirmDialog"))
        assertFalse(GuestVpnPolicy.isConsentScreen(null, null))
    }
}
