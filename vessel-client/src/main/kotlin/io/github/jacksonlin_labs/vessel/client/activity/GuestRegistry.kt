/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.activity

import io.github.jacksonlin_labs.vessel.client.app.GuestAppSpec
import io.github.jacksonlin_labs.vessel.client.app.GuestRecords
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import java.util.concurrent.ConcurrentHashMap

/**
 * The process-local table of installed guests the activity engine can launch, keyed by guest
 * package name (docs/02 §3). The outbound `startActivity` interceptor consults it to recognize a
 * guest-targeted launch and fetch what it needs to fabricate the guest `ActivityInfo` (the spec,
 * the VEnvironment, the clone's user id, and the guest's vuid).
 *
 * The process-local entries are the ones this process registered; any other installed guest is read
 * from the `:core` server's package set ([GuestRecords]). Thread-safe.
 */
object GuestRegistry {

    /** What the launch path needs about one installed guest. */
    data class Ref(
        val vuid: Vuid,
        val spec: GuestAppSpec,
        val env: VEnvironment,
        val userId: Int,
    )

    private val byPackage = ConcurrentHashMap<String, Ref>()

    /** Register [ref] here and publish it to the server's package set, so every process can run it (docs/01 §4). */
    fun register(ref: Ref) {
        remember(ref)
        GuestRecords.publish(ref)
    }

    /** Cache an already-installed instance without recreating its server record during launch. */
    fun remember(ref: Ref) {
        byPackage[ref.spec.packageName] = ref
    }

    /** A guest registered in this process, else the server's record of it (a guest installed by another process). */
    fun find(packageName: String): Ref? {
        val cached = byPackage[packageName]
        if (cached != null && io.github.jacksonlin_labs.vessel.core.server.VesselServer.isInitialized) {
            return GuestRecords.byVuid(cached.vuid.value)?.let(GuestRecords::refOf)
        }
        return cached ?: GuestRecords.byPackage(packageName)?.let(GuestRecords::refOf)
    }

    fun unregister(packageName: String) {
        byPackage.remove(packageName)
    }
}
