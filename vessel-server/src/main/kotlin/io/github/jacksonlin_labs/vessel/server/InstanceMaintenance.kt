/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import io.github.jacksonlin_labs.vessel.core.env.InstanceStorage
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import java.io.File
import java.util.UUID

/** Serialized with creation/deletion and slot admission. A completed request never clears twice. */
internal class InstanceMaintenance(
    private val table: PackageTable,
    private val ledger: File,
    private val stop: (GuestRecord) -> Unit,
    private val clearWebView: (GuestRecord) -> Unit,
    private val checkpoint: (String) -> Unit = {},
) {
    private val completed = TableFile.read(ledger).associate { line ->
        val parts = line.split('\t')
        check(parts.size == 3) { "Invalid maintenance ledger" }
        parts[0] to (parts[1].toInt() to parts[2])
    }.toMutableMap()

    fun perform(vuid: Int, operation: String, requestId: String) {
        require(operation in listOf("stop", "cache", "reset"))
        require(UUID.fromString(requestId).toString() == requestId)
        val record = checkNotNull(table.byVuid(vuid)) { "副本已移除" }
        check(!record.pendingDeletion) { "请先完成删除" }
        completed[requestId]?.let { previous ->
            check(previous == (vuid to operation)) { "Operation identity conflict" }
            if (record.maintenanceId == requestId) finish(record)
            return
        }
        check(record.maintenance == null || (record.maintenance == operation && record.maintenanceId == requestId)) {
            "请先完成上一次操作"
        }
        val pending = record.copy(maintenance = operation, maintenanceId = requestId)
        table.put(pending)
        checkpoint("blocked")
        stop(pending) // throws before touching files if ownership or termination cannot be confirmed
        checkpoint("stopped")
        val storage = InstanceStorage(record.env, record.userId, record.packageName)
        when (operation) {
            "cache" -> storage.clearCache()
            "reset" -> { clearWebView(record); storage.clearData(); storage.prepare() }
        }
        checkpoint("cleaned")
        val next = completed + (requestId to (vuid to operation))
        TableFile.write(ledger, next.map { (key, value) -> "$key\t${value.first}\t${value.second}" })
        completed[requestId] = vuid to operation
        checkpoint("recorded")
        finish(pending)
    }
    private fun finish(record: GuestRecord) = table.put(record.copy(maintenance = null, maintenanceId = null), finishMaintenance = true)
}
