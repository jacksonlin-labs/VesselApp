/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.service

import io.github.jacksonlin_labs.vessel.core.process.StubProcessPool

/**
 * Names the host-declared stub Services (docs/02 §5): [STUBS_PER_SLOT] per `:pN` slot,
 * `StubService$P<slot>S<index>`, kept in lockstep with the `<service>` grid in vessel-client's
 * manifest. Which stub runs which guest Service is the server's table (`IVActivityService.assignServiceStub`).
 */
object StubServicePolicy {
    const val STUB_PACKAGE = "io.github.jacksonlin_labs.vessel.client.service.stub"
    const val STUB_SERVICE = "StubService"
    const val STUBS_PER_SLOT = StubProcessPool.SERVICE_STUBS_PER_SLOT

    private val NAME = Regex(Regex.escape("$STUB_PACKAGE.$STUB_SERVICE") + "\\\$P(\\d+)S(\\d+)")

    fun stubClassName(slot: Int, index: Int): String = "$STUB_PACKAGE.$STUB_SERVICE\$P${slot}S$index"

    /** Every stub Service class of [slot]. */
    fun stubClassNames(slot: Int): List<String> = (0 until STUBS_PER_SLOT).map { stubClassName(slot, it) }

    /** (slot, index) of a stub Service class name, or null if it is not one. */
    fun parse(className: String): Pair<Int, Int>? =
        NAME.matchEntire(className)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
}
