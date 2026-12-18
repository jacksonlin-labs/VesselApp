/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import io.github.jacksonlin_labs.vessel.core.env.InstanceStorage
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.UUID

class InstanceMaintenanceTest {
    @get:Rule val tmp = TemporaryFolder()
    private val pkg = "com.example.app"
    private fun add(table: PackageTable, env: VEnvironment): GuestRecord {
        val key = UUID.randomUUID().toString(); val id = table.allocateVuid(key)
        val apk = File(env.appDir(pkg), "base.apk").apply { parentFile.mkdirs(); writeText("code") }
        val record = GuestRecord(id, key, pkg, id, null, env.root.path, apk.path, displayName = "工作", favorite = true)
        table.put(record); InstanceStorage(env, id, pkg).prepare()
        return record
    }
    private fun file(record: GuestRecord, name: String) = File(record.env.dataDir(record.userId, pkg), name).apply { parentFile.mkdirs() }
    @Test fun stop_cache_and_reset_have_distinct_scopes_and_preserve_siblings() {
        val env = VEnvironment(tmp.newFolder()); val table = PackageTable(env.systemDir, env.root)
        val a = add(table, env); val b = add(table, env)
        file(a, "account").writeText("a"); file(a, "cache/temp").writeText("cache"); file(b, "account").writeText("b")
        val web = tmp.newFile().apply { writeText("session") }
        var stops = 0
        val service = InstanceMaintenance(table, File(env.systemDir, "maintenance.tsv"), {
            assertFalse(table.byVuid(it.vuid)!!.available); stops++
        }, { web.delete() })
        service.perform(a.vuid, "stop", UUID.randomUUID().toString())
        assertTrue(file(a, "cache/temp").exists()); assertTrue(web.exists())
        service.perform(a.vuid, "cache", UUID.randomUUID().toString())
        assertFalse(file(a, "cache/temp").exists()); assertEquals("a", file(a, "account").readText()); assertTrue(web.exists())
        service.perform(a.vuid, "reset", UUID.randomUUID().toString())
        assertFalse(file(a, "account").exists()); assertFalse(web.exists())
        assertEquals("b", file(b, "account").readText()); assertTrue(File(a.apkPath).exists())
        assertEquals(a, table.byVuid(a.vuid)); assertEquals(3, stops)
    }
    @Test fun failed_stop_blocks_admission_durably_and_retries_without_losing_account() {
        val env = VEnvironment(tmp.newFolder()); val table = PackageTable(env.systemDir, env.root)
        val a = add(table, env); file(a, "account").writeText("keep")
        val id = UUID.randomUUID().toString(); val ledger = File(env.systemDir, "maintenance.tsv")
        assertTrue(runCatching { InstanceMaintenance(table, ledger, { throw IOException("still running") }, {}).perform(a.vuid, "reset", id) }.isFailure)
        val restarted = PackageTable(env.systemDir, env.root)
        assertFalse(restarted.byVuid(a.vuid)!!.available)
        assertEquals("keep", file(a, "account").readText())
        assertTrue(runCatching { restarted.put(a) }.isFailure)
        assertTrue(runCatching { InstanceMaintenance(restarted, ledger, {}, {}).perform(a.vuid, "cache", UUID.randomUUID().toString()) }.isFailure)
        InstanceMaintenance(restarted, ledger, {}, {}).perform(a.vuid, "reset", id)
        assertTrue(restarted.byVuid(a.vuid)!!.available); assertFalse(file(a, "account").exists())
    }
    @Test fun restart_after_each_checkpoint_recovers_and_completed_requests_never_reset_twice() {
        for (phase in listOf("blocked", "stopped", "cleaned", "recorded")) {
            val env = VEnvironment(tmp.newFolder()); val table = PackageTable(env.systemDir, env.root)
            val a = add(table, env); val id = UUID.randomUUID().toString(); val ledger = File(env.systemDir, "maintenance.tsv")
            file(a, "account").writeText("old")
            try { InstanceMaintenance(table, ledger, {}, {}, { if (it == phase) throw AssertionError("crash") }).perform(a.vuid, "reset", id); fail() }
            catch (_: AssertionError) { }
            val restarted = PackageTable(env.systemDir, env.root)
            val service = InstanceMaintenance(restarted, ledger, {}, {})
            service.perform(a.vuid, "reset", id)
            file(a, "account").writeText("new")
            service.perform(a.vuid, "reset", id)
            assertEquals("new", file(a, "account").readText())
            assertEquals(a, restarted.byVuid(a.vuid))
        }
    }
    @Test fun failed_final_publish_uses_completed_ledger_without_repeating_deletion() {
        val env = VEnvironment(tmp.newFolder()); var fail = false
        val table = PackageTable(env.systemDir, env.root) { file, lines ->
            if (fail && file.name == "packages.tsv" && lines.any { GuestRecord.fromLine(it)?.available == true }) throw IOException("disk full")
            TableFile.write(file, lines)
        }
        val a = add(table, env); val id = UUID.randomUUID().toString(); val ledger = File(env.systemDir, "maintenance.tsv")
        fail = true
        assertTrue(runCatching { InstanceMaintenance(table, ledger, {}, {}).perform(a.vuid, "reset", id) }.isFailure)
        file(a, "account").writeText("do not repeat")
        val restarted = PackageTable(env.systemDir, env.root)
        InstanceMaintenance(restarted, ledger, { error("must not stop again") }, {}).perform(a.vuid, "reset", id)
        assertEquals("do not repeat", file(a, "account").readText()); assertTrue(restarted.byVuid(a.vuid)!!.available)
    }
}
