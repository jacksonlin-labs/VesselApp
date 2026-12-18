/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import io.github.jacksonlin_labs.vessel.core.env.InstanceStorage
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord

/**
 * Resumable deletion. The server must serialize this with package mutations and slot acquisition.
 * A durable intent closes launch admission before runtime teardown. Any failure retains the
 * record as pending, so retry/restart never presents a partially removed instance as launchable.
 */
class InstanceRemoval(
    private val packages: PackageTable,
    /** Whether a record lives in the storage root this server may delete from; others are refused untouched. */
    private val ownsRoot: (GuestRecord) -> Boolean = { true },
    private val stopAndDetach: (GuestRecord) -> Unit,
) {
    fun remove(vuid: Int): GuestRecord? {
        val record = packages.byVuid(vuid) ?: return null
        // Before the durable intent: a refused record must stay launchable, not pending forever.
        check(ownsRoot(record)) { "cannot remove a foreign storage root" }
        val pending = record.copy(pendingDeletion = true)
        packages.put(pending)
        stopAndDetach(pending) // must throw unless every relevant process is confirmed stopped
        val storage = InstanceStorage(pending.env, pending.userId, pending.packageName)
        storage.clearData()
        val otherInstances = packages.byPackage(pending.packageName)
            .count { it.vuid != vuid && it.envRoot == pending.envRoot }
        storage.reclaimCode(otherInstances)
        packages.remove(vuid)
        return pending
    }
}
