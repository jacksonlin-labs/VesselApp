/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */
package io.github.jacksonlin_labs.vessel.server

import io.github.jacksonlin_labs.vessel.core.env.WebViewStorage
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import io.github.jacksonlin_labs.vessel.pm.install.ApkParser
import java.io.File

/** Remember old manifest processes before an update removes them. Never infer ownership by prefix. */
internal class LegacyWebViews(private val hostData: File, private val table: PackageTable,
    private val ledger: File, private val parser: ApkParser) {
    private fun inventory(): Map<Int, Set<String>> {
        val old = TableFile.read(ledger).groupBy({ it.substringBefore('\t').toInt() }, { it.substringAfter('\t') })
        val next = old.mapValues { it.value.toSet() }.toMutableMap()
        for (r in table.list().filter { it.userId == 0 }) {
            val processes = (listOf(r.apkPath) + r.splitPaths).flatMap { path ->
                if (!File(path).isFile && next[r.vuid]?.isNotEmpty() == true) return@flatMap emptyList<String>()
                val p = parser.parse(File(path))
                listOf(p.packageName, p.applicationProcess ?: p.packageName) + p.components.map { it.processName ?: p.applicationProcess ?: p.packageName }
            }.toSet()
            check(processes.all { it.isNotBlank() && it.none { c -> c.isISOControl() } })
            next[r.vuid] = next[r.vuid].orEmpty() + processes
        }
        TableFile.write(ledger, next.flatMap { (id, names) -> names.sorted().map { "$id\t$it" } })
        return next
    }
    fun owned(record: GuestRecord): Set<String> {
        if (record.userId != 0) return emptySet()
        val inventory = inventory()
        val mine = inventory[record.vuid].orEmpty()
        for (process in mine) {
            val name = WebViewStorage.legacyDirectory(process)
            if (!File(hostData, name).exists()) continue
            check(inventory.filterKeys { it != record.vuid }.values.flatten().none { WebViewStorage.legacyDirectory(it) == name }) {
                "旧版 WebView 目录归属有冲突，已保留数据。请导出故障诊断后处理。"
            }
        }
        return mine
    }
    fun remember(record: GuestRecord) { owned(record) }
    fun clear(record: GuestRecord) {
        val processes = owned(record) // finish all ownership checks before deleting any directory
        WebViewStorage(hostData, record.env.dataDir(record.userId, record.packageName).path).clear(processes)
    }
    fun migrate(record: GuestRecord, process: String) {
        if (record.userId != 0) return
        check(process in owned(record)) { "无法确认旧版 WebView 进程归属" }
        WebViewStorage(hostData, record.env.dataDir(record.userId, record.packageName).path)
            .migrateLegacy(record.packageName, process, record.userId)
    }
}
