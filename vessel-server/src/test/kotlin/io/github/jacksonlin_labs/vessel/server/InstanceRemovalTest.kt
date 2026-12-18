/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import io.github.jacksonlin_labs.vessel.core.env.InstanceStorage
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.process.ProcessKey
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class InstanceRemovalTest {
    @get:Rule val tmp = TemporaryFolder()
    private val pkg = "com.example.guest"

    private fun add(table: PackageTable, root: File, user: Int): GuestRecord {
        val env = VEnvironment(root)
        val apk = File(env.appDir(pkg), "base.apk")
        apk.parentFile.mkdirs(); apk.writeText("shared-code")
        val key = Vuid.key(pkg, null, user)
        val record = GuestRecord(table.allocateVuid(key), key, pkg, user, null, root.path, apk.path)
        table.put(record)
        InstanceStorage(env, user, pkg).prepare()
        File(env.dataDir(user, pkg), "account").writeText("user-$user")
        return record
    }

    @Test fun removes_only_selected_data_and_reclaims_code_after_the_last_reference() {
        val root = tmp.newFolder("vessel")
        val table = PackageTable(File(root, "system"), root)
        val a = add(table, root, 0)
        val b = add(table, root, 1)
        val stopped = mutableListOf<Int>()
        val removal = InstanceRemoval(table) { record ->
            assertTrue(table.byVuid(record.vuid)!!.pendingDeletion)
            assertTrue(record.env.dataDir(record.userId, pkg).exists())
            stopped += record.vuid
        }
        removal.remove(a.vuid)
        assertNull(table.byVuid(a.vuid))
        assertEquals("shared-code", File(b.apkPath).readText())
        assertEquals("user-1", File(b.env.dataDir(1, pkg), "account").readText())
        removal.remove(b.vuid)
        assertFalse(File(b.apkPath).exists())
        assertEquals(listOf(a.vuid, b.vuid), stopped)
        assertNull(removal.remove(b.vuid))
    }

    @Test fun a_foreign_root_is_refused_before_any_deletion_intent() {
        val root = tmp.newFolder("vessel")
        val table = PackageTable(File(root, "system"), root)
        val a = add(table, root, 0)
        var stopped = false
        assertTrue(runCatching { InstanceRemoval(table, ownsRoot = { false }) { stopped = true }.remove(a.vuid) }.isFailure)
        assertFalse(stopped)
        assertFalse("a refused record stays launchable", table.byVuid(a.vuid)!!.pendingDeletion)
        assertEquals("user-0", File(a.env.dataDir(0, pkg), "account").readText())
    }

    @Test fun failed_stop_keeps_data_and_a_durable_retryable_intent() {
        val root = tmp.newFolder("vessel")
        val system = File(root, "system")
        val table = PackageTable(system, root)
        val a = add(table, root, 0)
        assertTrue(runCatching { InstanceRemoval(table) { throw IOException("still running") }.remove(a.vuid) }.isFailure)
        assertEquals("user-0", File(a.env.dataDir(0, pkg), "account").readText())
        val restarted = PackageTable(system, root)
        assertTrue(restarted.byVuid(a.vuid)!!.pendingDeletion)
        assertTrue(runCatching { restarted.put(a) }.isFailure) // a stale publisher cannot revive it
        InstanceRemoval(restarted) {}.remove(a.vuid)
        assertNull(restarted.byVuid(a.vuid))
    }

    @Test fun deletion_survives_restart_even_if_code_cleanup_already_removed_the_apk() {
        val root = tmp.newFolder("vessel")
        val system = File(root, "system")
        val table = PackageTable(system, root)
        val a = add(table, root, 0)
        table.put(a.copy(pendingDeletion = true))
        File(a.apkPath).delete()
        val restarted = PackageTable(system, root)
        assertTrue(restarted.byVuid(a.vuid)!!.pendingDeletion)
        InstanceRemoval(restarted) {}.remove(a.vuid)
        assertNull(PackageTable(system, root).byVuid(a.vuid))
    }

    @Test fun failed_metadata_write_does_not_publish_a_removal_or_lose_the_old_record() {
        val root = tmp.newFolder("vessel")
        val system = File(root, "system")
        var fail = false
        val table = PackageTable(system, root) { file, lines ->
            if (fail && file.name == "packages.tsv") throw IOException("disk full")
            TableFile.write(file, lines)
        }
        val a = add(table, root, 0)
        fail = true
        var stopped = false
        assertTrue(runCatching { InstanceRemoval(table) { stopped = true }.remove(a.vuid) }.isFailure)
        assertFalse(stopped)
        assertEquals(a, table.byVuid(a.vuid))
        assertEquals(a, PackageTable(system, root).byVuid(a.vuid))
        assertTrue(runCatching { table.remove(a.vuid) }.isFailure)
        assertEquals(a, table.byVuid(a.vuid))
    }

    @Test fun failed_uid_write_does_not_consume_or_publish_a_new_identity() {
        val root = tmp.newFolder("vessel")
        val system = File(root, "system")
        var fail = true
        val table = PackageTable(system, root) { file, lines ->
            if (fail) throw IOException("disk full")
            TableFile.write(file, lines)
        }
        assertTrue(runCatching { table.allocateVuid("pkg:com.a") }.isFailure)
        fail = false
        assertEquals(Vuid.FIRST_VUID, table.allocateVuid("pkg:com.b"))
    }

    @Test fun failure_committing_the_final_removal_remains_retryable_after_restart() {
        val root = tmp.newFolder("vessel")
        val system = File(root, "system")
        var failFinalCommit = false
        val table = PackageTable(system, root) { file, lines ->
            if (failFinalCommit && file.name == "packages.tsv" && lines.isEmpty()) throw IOException("disk full")
            TableFile.write(file, lines)
        }
        val a = add(table, root, 0)
        failFinalCommit = true
        assertTrue(runCatching { InstanceRemoval(table) {}.remove(a.vuid) }.isFailure)
        assertTrue(table.byVuid(a.vuid)!!.pendingDeletion)
        assertFalse(File(a.apkPath).exists())
        val restarted = PackageTable(system, root)
        assertTrue(restarted.byVuid(a.vuid)!!.pendingDeletion)
        InstanceRemoval(restarted) {}.remove(a.vuid)
        assertNull(PackageTable(system, root).byVuid(a.vuid))
    }

    @Test fun old_record_formats_keep_the_same_identity_and_unknown_states_fail_closed() {
        val root = tmp.newFolder("vessel")
        val a = add(PackageTable(File(root, "system"), root), root, 0)
        assertEquals(a, GuestRecord.fromLine(a.toLine().split('\t').take(9).joinToString("\t")))
        assertEquals(a, GuestRecord.fromLine(a.toLine().split('\t').take(7).joinToString("\t")))
        assertEquals(a.copy(pendingDeletion = true), GuestRecord.fromLine(a.copy(pendingDeletion = true).toLine()))
        assertNull(GuestRecord.fromLine(a.toLine().removeSuffix("ready") + "future-state"))
        assertTrue(runCatching { a.copy(packageName = "../other") }.isFailure)
        assertTrue(runCatching { a.copy(apkPath = "/path\nnew-record") }.isFailure)
    }

    @Test fun failed_atomic_replacement_does_not_delete_the_previous_destination() {
        val dir = tmp.newFolder("packages.tsv")
        val kept = File(dir, "old").apply { writeText("kept") }
        assertTrue(runCatching { TableFile.write(dir, listOf("replacement")) }.isFailure)
        assertEquals("kept", kept.readText())
        assertTrue(tmp.root.listFiles()!!.none { it.name.endsWith(".tmp") })
        assertTrue(runCatching { TableFile.read(dir) }.isFailure)
    }

    @Test fun removal_forgets_all_target_processes_and_sticky_services_but_not_a_sibling() {
        val slots = SlotTable(4)
        val a = ProcessKey(Vuid(10000), pkg)
        val remote = ProcessKey(Vuid(10000), "$pkg:remote")
        val b = ProcessKey(Vuid(10001), pkg)
        val one = slots.acquire(a).slot
        val two = slots.acquire(remote).slot
        val other = slots.acquire(b).slot
        slots.assignServiceStub(one, a, "Sync")
        slots.assignServiceStub(other, b, "Sync")
        val generation = slots.attach(two, remote)
        slots.processDied(two, generation)
        slots.forgetGuest(10000)
        assertEquals(emptyList<Int>(), slots.slotsOf(10000))
        assertNull(slots.serviceStubOf(one, 0))
        assertEquals(b, slots.identityOf(other))
        assertEquals(b to "Sync", slots.serviceStubOf(other, 0))
        val next = slots.acquire(ProcessKey(Vuid(10002), "com.next"))
        slots.processDied(two, generation)
        assertNotNull(slots.identityOf(next.slot))
    }

    @Test fun stopped_slot_tombstone_covers_late_process_start_but_never_reassigned_or_unknown_owners() {
        val slots = SlotTable(1)
        val a = ProcessKey(Vuid(10000), "com.a")
        val slot = slots.acquire(a).slot
        val generation = slots.attach(slot, a)
        slots.processDied(slot, generation) // Binder death can precede explicit cleanup bookkeeping
        slots.forgetGuest(10000, listOf(slot))
        assertTrue(slots.wasRetired(slot))
        val b = ProcessKey(Vuid(10001), "com.b")
        assertEquals(slot, slots.acquire(b).slot)
        assertFalse(slots.wasRetired(slot)); assertEquals(b, slots.identityOf(slot))
        assertTrue(runCatching { slots.forgetGuest(10000, listOf(slot)) }.isFailure)
        assertFalse(SlotTable(1).wasRetired(slot)) // server restart does not invent ownership
    }
}
