/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core

import io.github.jacksonlin_labs.vessel.core.broadcast.ManifestBroadcastPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Vessel delivers to a guest's manifest receivers what the platform would, and no more (docs/02 §5). */
class ManifestBroadcastPolicyTest {

    @Test fun exempt_broadcasts_reach_a_modern_guest_others_do_not() {
        assertTrue(ManifestBroadcastPolicy.deliverable(ManifestBroadcastPolicy.BOOT_COMPLETED, 36))
        assertTrue(ManifestBroadcastPolicy.deliverable(ManifestBroadcastPolicy.TIMEZONE_CHANGED, 36))
        assertTrue(ManifestBroadcastPolicy.deliverable(ManifestBroadcastPolicy.PACKAGE_FULLY_REMOVED, 36))
        assertFalse(ManifestBroadcastPolicy.deliverable(ManifestBroadcastPolicy.PACKAGE_ADDED, 36))
        assertFalse(ManifestBroadcastPolicy.deliverable("android.intent.action.ACTION_POWER_CONNECTED", 26))
    }

    @Test fun a_pre_oreo_guest_gets_implicit_broadcasts_but_never_dynamic_only_ones() {
        assertTrue(ManifestBroadcastPolicy.deliverable(ManifestBroadcastPolicy.PACKAGE_ADDED, 25))
        assertTrue(ManifestBroadcastPolicy.deliverable("android.intent.action.ACTION_POWER_CONNECTED", 25))
        assertFalse(ManifestBroadcastPolicy.deliverable("android.net.conn.CONNECTIVITY_CHANGE", 24))
        assertTrue(ManifestBroadcastPolicy.deliverable("android.net.conn.CONNECTIVITY_CHANGE", 23))
        assertFalse(ManifestBroadcastPolicy.deliverable("android.intent.action.SCREEN_ON", 21))
    }

    @Test fun system_actions_are_the_android_namespace() {
        assertTrue(ManifestBroadcastPolicy.isSystemAction("android.intent.action.BOOT_COMPLETED"))
        assertFalse(ManifestBroadcastPolicy.isSystemAction("io.github.jacksonlin_labs.vessel.testguest.PING"))
    }
}
