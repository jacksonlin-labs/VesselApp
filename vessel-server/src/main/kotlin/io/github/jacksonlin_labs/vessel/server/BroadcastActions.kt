/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import io.github.jacksonlin_labs.vessel.core.identity.Vuid

/**
 * Namespaces guest broadcast actions (docs/02 §5). A guest's static manifest receivers are
 * registered dynamically at runtime under a per-guest namespaced action, so a guest never
 * receives the real system broadcast directly and two guests' registrations never collide.
 * The router synthesizes guest-visible system broadcasts (`BOOT_COMPLETED`, `PACKAGE_ADDED`)
 * by dispatching the namespaced form to the owning guest.
 *
 * The encoding is reversible: `[PREFIX]<vuid>#<action>`. A vuid is digits only and the
 * delimiter `#` cannot appear in it, so the original action (which may itself contain `.`,
 * `:` or even `#`) is recovered by splitting once after the vuid.
 *
 * Framework-free; unit-tested on the JVM.
 */
object BroadcastActions {

    const val PREFIX = "io.github.jacksonlin_labs.vessel.bcast."
    private const val DELIMITER = '#'

    /** The namespaced action a guest's receiver for [action] is registered under. */
    fun namespaced(vuid: Vuid, action: String): String =
        "$PREFIX${vuid.value}$DELIMITER$action"

    /** Reverse [namespaced], or null if [action] is not a Vessel-namespaced action. */
    fun parse(action: String): Pair<Vuid, String>? {
        if (!action.startsWith(PREFIX)) return null
        val body = action.substring(PREFIX.length)
        val delim = body.indexOf(DELIMITER)
        if (delim <= 0) return null
        val vuid = body.substring(0, delim).toIntOrNull() ?: return null
        return Vuid(vuid) to body.substring(delim + 1)
    }
}
