/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.identity

/**
 * Allocates and remembers [Vuid]s, one per allocation key ([Vuid.key]). Allocation is
 * stable for the process's lifetime and is persisted by the server (to `uid-list.ini`,
 * docs/01 §5) so a restart is transparent; this class owns only the in-memory mapping and
 * exposes a [snapshot] for persistence. Thread-safe: the server reaches it from binder
 * threads.
 *
 * Framework-independent by design (no `android.*`), so it is unit-tested on the JVM.
 *
 * @param existing a previously persisted key→vuid map to restore on construction.
 */
class VuidAllocator(existing: Map<String, Int> = emptyMap()) : VuidSource {

    private val lock = Any()
    private val byKey = LinkedHashMap<String, Int>()
    private var next = Vuid.FIRST_VUID

    init {
        for ((key, value) in existing.entries.sortedBy { it.value }) {
            require(value >= Vuid.FIRST_VUID) { "restored vuid $value for '$key' is below FIRST_VUID" }
            require(byKey.put(key, value) == null) { "duplicate key '$key' in restored vuid map" }
            if (value >= next) next = value + 1
        }
    }

    /** The vuid for [key], allocating a fresh one on first request. */
    override fun getOrAllocate(key: String): Vuid = synchronized(lock) {
        Vuid(byKey.getOrPut(key) { next++ })
    }

    /** The vuid already assigned to [key], or null if none. */
    fun peek(key: String): Vuid? = synchronized(lock) { byKey[key]?.let(::Vuid) }

    /** A copy of the current key→vuid mapping, for persistence. */
    fun snapshot(): Map<String, Int> = synchronized(lock) { LinkedHashMap(byKey) }
}

/**
 * Where vuids come from: a local [VuidAllocator] (JVM tests, a single process), or the `:core`
 * server's persisted allocator ([io.github.jacksonlin_labs.vessel.core.server.ServerVuids]) so every
 * process agrees on each guest's vuid (docs/01 §4).
 */
fun interface VuidSource {
    /** The vuid for an allocation key ([Vuid.key]), allocating a fresh one on first request. */
    fun getOrAllocate(key: String): Vuid
}

/** Convenience over [VuidSource.getOrAllocate] using the package/sharedUserId rule. */
fun VuidSource.getOrAllocate(packageName: String, sharedUserId: String?): Vuid =
    getOrAllocate(Vuid.key(packageName, sharedUserId))

/** Convenience for one [cloneId] of a package (docs/01 §2): each clone gets a distinct vuid. */
fun VuidSource.getOrAllocate(packageName: String, sharedUserId: String?, cloneId: Int): Vuid =
    getOrAllocate(Vuid.key(packageName, sharedUserId, cloneId))
