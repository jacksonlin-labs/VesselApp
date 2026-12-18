/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client

import io.github.jacksonlin_labs.vessel.client.activity.GuestLaunchRouter
import io.github.jacksonlin_labs.vessel.client.activity.StubActivityPolicy
import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.process.ProcessKey
import io.github.jacksonlin_labs.vessel.core.process.StubProcessPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guest-launch routing: pool acquisition + stub selection (docs/02 §3). */
class GuestLaunchRouterTest {

    private val pkg = "io.github.jacksonlin_labs.vessel"
    private fun router(size: Int) =
        GuestLaunchRouter(StubProcessPool(size), StubActivityPolicy(pkg, processCount = size))

    private val a = Vuid(10000)
    private val b = Vuid(10001)

    @Test fun routes_a_guest_to_a_stub_on_its_acquired_slot() {
        val routing = router(4).route(a, "com.guest", translucent = false)!!
        assertTrue(routing.grant.started)
        assertEquals("$pkg:p${routing.stub.processSlot}", routing.stub.processName)
        assertTrue(routing.stub.activityClassName.endsWith("StubActivity\$P${routing.stub.processSlot}"))
    }

    @Test fun a_translucent_launch_routes_to_a_dialog_stub() {
        val routing = router(4).route(a, "com.guest", translucent = true)!!
        assertTrue(routing.stub.activityClassName.contains("StubDialogActivity\$P"))
    }

    @Test fun relaunching_the_same_identity_reuses_its_slot() {
        val router = router(4)
        val first = router.route(a, "com.guest", false)!!
        val again = router.route(a, "com.guest", false)!!
        assertTrue(!again.grant.started)
        assertEquals(first.stub.processSlot, again.stub.processSlot)
    }

    @Test fun a_fully_pinned_pool_fails_the_route() {
        val pool = StubProcessPool(1)
        val router = GuestLaunchRouter(pool, StubActivityPolicy(pkg, processCount = 1))
        router.route(a, "com.guest", false)
        pool.setPinned(ProcessKey(a, "com.guest"), true)
        assertNull(router.route(b, "com.other", false))
    }
}
