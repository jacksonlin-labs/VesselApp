/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.job.GuestJob
import io.github.jacksonlin_labs.vessel.core.job.JobIdRemapper
import java.io.File

/**
 * The server's global job-id table (docs/02 §5): [JobIdRemapper] plus, per global id, the guest
 * `JobService` it runs, persisted to `system/jobs.tsv` (docs/01 §5) because the real scheduler keeps
 * persisted jobs across reboots and fires them by global id. Framework-free; JVM-tested.
 */
class JobTable(systemDir: File) {

    /** A global job's owner and the guest `JobService` class it targets. */
    data class Entry(val vuid: Int, val guestJobId: Int, val packageName: String, val serviceClass: String)

    private val lock = Any()
    private val file = File(systemDir, "jobs.tsv")
    private val targets = HashMap<Int, Entry>()
    private val remapper: JobIdRemapper

    init {
        val restored = TableFile.read(file).mapNotNull { line ->
            val f = line.split('\t')
            if (f.size != 5) return@mapNotNull null
            val global = f[0].toIntOrNull() ?: return@mapNotNull null
            val entry = Entry(f[1].toIntOrNull() ?: return@mapNotNull null, f[2].toIntOrNull() ?: return@mapNotNull null, f[3], f[4])
            global to entry
        }.toMap()
        targets.putAll(restored)
        remapper = JobIdRemapper(restored.mapValues { (_, e) -> GuestJob(Vuid(e.vuid), e.guestJobId) })
    }

    fun toGlobal(vuid: Int, guestJobId: Int, packageName: String, serviceClass: String): Int = synchronized(lock) {
        val global = remapper.toGlobal(Vuid(vuid), guestJobId)
        val entry = Entry(vuid, guestJobId, packageName, serviceClass)
        if (targets.put(global, entry) != entry) persist()
        global
    }

    fun fromGlobal(globalId: Int): Entry? = synchronized(lock) { targets[globalId] }

    fun globalIds(vuid: Int): List<Int> = synchronized(lock) { targets.filterValues { it.vuid == vuid }.keys.toList() }

    fun forget(vuid: Int, guestJobId: Int): Int = synchronized(lock) {
        val global = remapper.forget(Vuid(vuid), guestJobId) ?: return -1
        targets.remove(global)
        persist()
        global
    }

    fun forgetAll(vuid: Int): Unit = synchronized(lock) {
        remapper.forgetAll(Vuid(vuid))
        if (targets.values.removeAll { it.vuid == vuid }) persist()
    }

    private fun persist() {
        TableFile.write(file, targets.entries.sortedBy { it.key }.map { (g, e) -> "$g\t${e.vuid}\t${e.guestJobId}\t${e.packageName}\t${e.serviceClass}" })
    }
}
