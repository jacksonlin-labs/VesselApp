/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import io.github.jacksonlin_labs.vessel.core.identity.VuidAllocator
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import java.io.File

/**
 * The server's installed-guest set and vuid allocations (docs/01 §4–§5), persisted under the
 * server's `system/` dir: `packages.tsv` (one [GuestRecord] per line) and `uids.tsv` (allocation
 * key → vuid, which outlives an uninstall so a reinstall keeps its vuid).
 *
 * Migrates the launcher's earlier index, `guests.tsv` (key, vuid, package, abi — written by the UI
 * process before the server owned the set), on first load. Framework-free; JVM-tested.
 */
class PackageTable(
    private val systemDir: File,
    private val defaultEnvRoot: File,
    private val writeTable: (File, List<String>) -> Unit = TableFile::write,
) {

    private val lock = Any()
    private val packagesFile = File(systemDir, "packages.tsv")
    private val uidsFile = File(systemDir, "uids.tsv")
    private val legacyIndex = File(systemDir, "guests.tsv")

    private val records = sortedMapOf<Int, GuestRecord>()
    private var vuids: VuidAllocator

    init {
        val uids = readLines(uidsFile).mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { f -> f[1].toIntOrNull()?.let { f[0] to it } } }.toMap()
        // A record whose APK is gone (its space was deleted) is dropped; its vuid stays allocated.
        readLines(packagesFile).mapNotNull(GuestRecord::fromLine).filter { !it.available || File(it.apkPath).isFile }.forEach { records[it.vuid] = it }
        val legacy = if (!packagesFile.exists()) migrateLegacy() else emptyMap()
        vuids = VuidAllocator(legacy + uids + records.values.associate { it.key to it.vuid })
        if (legacy.isNotEmpty()) persist()
    }

    fun allocatedVuid(key: String): Int? = synchronized(lock) { vuids.peek(key)?.value }

    fun allocateVuid(key: String): Int = synchronized(lock) {
        require(key.isNotBlank() && key.none { it == '\t' || it == '\n' || it == '\r' }) { "invalid allocation key" }
        val next = VuidAllocator(vuids.snapshot())
        val allocated = next.getOrAllocate(key).value
        writeUids(next)
        vuids = next
        allocated
    }

    fun put(record: GuestRecord, finishMaintenance: Boolean = false): Unit = synchronized(lock) {
        // A record's key always maps to its vuid; registering one also reserves the pair.
        val next = VuidAllocator(vuids.snapshot())
        require(next.getOrAllocate(record.key).value == record.vuid) { "vuid ${record.vuid} is not allocated to ${record.key}" }
        val old = records[record.vuid]
        require(old == null || old.codeRevision == record.codeRevision) { "共享版本已更新，请重新读取副本信息。" }
        require(old?.maintenance == null || finishMaintenance ||
            (record.maintenance == old.maintenance && record.maintenanceId == old.maintenanceId)) { "maintenance must finish before registration" }
        require(old?.pendingDeletion != true || record.pendingDeletion) { "instance deletion must finish before registration" }
        require(old == null || (old.packageName == record.packageName && old.userId == record.userId)) {
            "a vuid cannot replace another instance"
        }
        // Reserve the identity before publishing its record. An interruption can leave an unused
        // allocation, but cannot recycle an ID that a previously installed instance used.
        writeUids(next)
        vuids = next
        val proposed = records.toSortedMap().apply { put(record.vuid, record) }
        write(packagesFile, proposed.values.map { it.toLine() })
        records[record.vuid] = record
    }

    /** One durable publication for every instance sharing a code version. Lifecycle lock required. */
    internal fun replaceAll(replacements: List<GuestRecord>) = synchronized(lock) {
        require(replacements.isNotEmpty())
        val next = records.toSortedMap()
        replacements.forEach { r ->
            val old = checkNotNull(records[r.vuid])
            require(old.key == r.key && old.packageName == r.packageName && old.userId == r.userId && old.envRoot == r.envRoot)
            next[r.vuid] = r
        }
        write(packagesFile, next.values.map { it.toLine() })
        records.clear(); records.putAll(next)
    }

    fun byVuid(vuid: Int): GuestRecord? = synchronized(lock) { records[vuid] }

    fun byPackage(packageName: String): List<GuestRecord> = synchronized(lock) { records.values.filter { it.packageName == packageName } }

    fun list(): List<GuestRecord> = synchronized(lock) { records.values.toList() }

    fun remove(vuid: Int): Unit = synchronized(lock) {
        if (vuid !in records) return
        write(packagesFile, records.values.filter { it.vuid != vuid }.map { it.toLine() })
        records.remove(vuid)
    }

    private fun persist() {
        systemDir.mkdirs()
        writeUids(vuids)
        write(packagesFile, records.values.map { it.toLine() })
    }

    private fun writeUids(source: VuidAllocator) = write(uidsFile, source.snapshot().map { (k, v) -> "$k\t$v" })

    /** The UI-process index this table replaces: `key \t vuid \t package \t abi|-`, base.apk under the default root. */
    private fun migrateLegacy(): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        for (line in readLines(legacyIndex)) {
            val f = line.split('\t')
            if (f.size < 3) continue
            val vuid = f[1].toIntOrNull() ?: continue
            val pkg = f[2]
            out[f[0]] = vuid
            val appDir = File(defaultEnvRoot, "app/$pkg")
            val splits = appDir.listFiles { x -> x.name.startsWith("split_") && x.name.endsWith(".apk") }.orEmpty().sortedBy { it.name }
            records[vuid] = GuestRecord(
                vuid = vuid, key = f[0], packageName = pkg, userId = 0, abi = f.getOrNull(3)?.takeIf { it != "-" },
                envRoot = defaultEnvRoot.absolutePath, apkPath = File(appDir, "base.apk").absolutePath,
                splitNames = splits.map { it.name.removePrefix("split_").removeSuffix(".apk") },
                splitPaths = splits.map { it.absolutePath },
            )
        }
        return out
    }

    private fun readLines(f: File): List<String> = TableFile.read(f)

    private fun write(f: File, lines: List<String>) = writeTable(f, lines)
}
