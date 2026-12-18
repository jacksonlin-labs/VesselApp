/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */
package io.github.jacksonlin_labs.vessel.server

import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.pm.install.*
import io.github.jacksonlin_labs.vessel.pm.model.VPackage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class PackageUpdateTest {
    @get:Rule val tmp = TemporaryFolder()
    private val pkg = VPackage("com.example.app", 1, "1", null, 31, 36, false, emptyList(), emptyList(), emptySet(), null, false, null)
    private val parser = ApkParser { f -> pkg.copy(versionCode = f.readText().substringBefore(':').toLong(), versionName = f.readText().substringBefore(':')) }
    private val device = DeviceProfile(37, listOf("arm64-v8a"), false, 4)
    private class Crash : Error()
    private fun source(version: Int, signer: String = "a") = tmp.newFile().apply { writeText("$version:$signer") }
    private fun service(table: PackageTable, env: VEnvironment, checkpoint: (String) -> Unit = {}, stop: () -> Unit = {}) =
        PackageUpdate(table, env, parser, device, { stop() }, {}, verify = { fs -> fs.map { it.readText().substringAfter(':') }.toSet() }, checkpoint = checkpoint)
    private fun setup(): Pair<VEnvironment, PackageTable> {
        val env = VEnvironment(tmp.newFolder()); val table = PackageTable(env.systemDir, env.root)
        val creator = InstanceCreation(table, env, parser, device, verify = {})
        val first = creator.install(listOf(source(2))); creator.clone(first.vuid)
        table.list().forEach { r -> File(env.dataDir(r.userId, pkg.packageName), "account").writeText("private-${r.vuid}") }
        return env to table
    }
    @Test fun crash_boundaries_restore_old_code_or_keep_committed_code_and_both_accounts() {
        for (phase in listOf("journaled", "stopped", "staged", "backed-up", "promoted", "published")) {
            val (env, table) = setup(); val input = source(3); val id = UUID.randomUUID().toString()
            val update = service(table, env, { if (it == phase) throw Crash() })
            val token = update.preview(pkg.packageName, listOf(input)).token
            try { update.update(pkg.packageName, listOf(input), id, token); fail() } catch (_: Crash) { }
            val restarted = PackageTable(env.systemDir, env.root)
            service(restarted, env).recover()
            assertEquals(2, restarted.list().size)
            for (r in restarted.list()) {
                assertTrue(r.available)
                assertEquals("private-${r.vuid}", File(env.dataDir(r.userId, pkg.packageName), "account").readText())
                assertEquals(if (phase == "published") "3:a" else "2:a", File(r.apkPath).readText())
            }
            if (phase == "published") {
                input.delete()
                service(restarted, env).update(pkg.packageName, listOf(input), id, token)
                assertEquals("3:a", File(restarted.list().first().apkPath).readText())
            }
        }
    }
    @Test fun signature_downgrade_changed_confirmation_and_stop_failure_leave_code_and_data() {
        val (env, table) = setup(); val update = service(table, env)
        for (input in listOf(source(1), source(3, "other"))) assertTrue(runCatching { update.preview(pkg.packageName, listOf(input)) }.isFailure)
        val input = source(3); val token = update.preview(pkg.packageName, listOf(input)).token
        input.writeText("4:a")
        assertTrue(runCatching { update.update(pkg.packageName, listOf(input), UUID.randomUUID().toString(), token) }.isFailure)
        val failStop = service(table, env, stop = { error("running process") })
        assertTrue(runCatching { failStop.update(pkg.packageName, listOf(input), UUID.randomUUID().toString(), failStop.preview(pkg.packageName, listOf(input)).token) }.isFailure)
        assertTrue(table.list().all { it.available })
        assertEquals("2:a", File(table.list().first().apkPath).readText())
    }
    @Test fun storage_failure_during_staging_restores_old_version_and_retry_preserves_accounts() {
        val (env, table) = setup(); val input = source(3); val id = UUID.randomUUID().toString()
        val failed = service(table, env, { if (it == "staged") throw java.io.IOException("ENOSPC") })
        val token = failed.preview(pkg.packageName, listOf(input)).token
        assertTrue(runCatching { failed.update(pkg.packageName, listOf(input), id, token) }.exceptionOrNull() is java.io.IOException)
        for (r in table.list()) {
            assertTrue(r.available); assertEquals("2:a", File(r.apkPath).readText())
            assertEquals("private-${r.vuid}", File(env.dataDir(r.userId, pkg.packageName), "account").readText())
        }
        service(table, env).update(pkg.packageName, listOf(input), id, token)
        for (r in table.list()) {
            assertTrue(r.available); assertEquals("3:a", File(r.apkPath).readText())
            assertEquals("private-${r.vuid}", File(env.dataDir(r.userId, pkg.packageName), "account").readText())
        }
    }

    @Test fun stale_registration_cannot_restore_old_version_metadata() {
        val (env, table) = setup(); val previous = table.list().first(); val input = source(3); val service = service(table, env)
        service.update(pkg.packageName, listOf(input), UUID.randomUUID().toString(), service.preview(pkg.packageName, listOf(input)).token)
        assertTrue(runCatching { table.put(previous) }.isFailure)
        val updated = table.list().first()
        InstanceRemoval(table) {}.remove(table.list().last().vuid)
        val clone = InstanceCreation(table, env, parser, device, verify = {}).clone(updated.vuid)
        assertEquals(updated.codeRevision, clone.codeRevision)
    }
}
