/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.os.Process
import android.os.SystemClock
import android.util.AtomicFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Run prepare/commit/recover as separate instrumentation invocations, force-stopping validation between them. */
@RunWith(AndroidJUnit4::class)
class ImportRestartDeviceTest {
    @Test fun archive_import_recovers_across_real_host_process_restarts() {
        val inst = InstrumentationRegistry.getInstrumentation(); val context = inst.targetContext
        assumeTrue(context.packageName.endsWith(".validation"))
        val stage = InstrumentationRegistry.getArguments().getString("stage")
        assumeTrue("requires three separate invocations with -e stage prepare/commit/recover", stage != null)
        val session = ImportSession.get(context); val library = GuestLibrary(context)
        fun await(phase: String) {
            val until = SystemClock.uptimeMillis() + 30_000
            while (session.running && SystemClock.uptimeMillis() < until) SystemClock.sleep(100)
            assertFalse(session.running); assertEquals(session.snapshot().toString(), phase, session.snapshot().optString("phase"))
        }
        val pid = File(context.filesDir, "import-restart-pid")
        if (stage == "prepare") {
            assertTrue(library.list().isEmpty()); assertEquals(0, session.snapshot().length())
            val archive = File(context.cacheDir, "restart-fixture.apks")
            inst.context.assets.open("test-guest-split.apks").use { input -> archive.outputStream().use { input.copyTo(it) } }
            session.start(listOf(archive.path), false); await("review")
            assertTrue(session.snapshot().getInt("splits") > 0); assertTrue(session.snapshot().getBoolean("allowed"))
            session.setName("恢复副本"); pid.writeText(Process.myPid().toString())
        } else if (stage == "commit") {
            assertNotEquals(pid.readText().toInt(), Process.myPid()); assertFalse(session.running)
            val s = session.snapshot(); assertEquals("review", s.getString("phase")); assertEquals("恢复副本", s.getString("name"))
            // Fault fixture: persist the exact pre-RPC state, commit in :core, then lose the client
            // before recording success. Remove copied inputs as at the post-commit cleanup boundary.
            s.put("phase", "installing")
            val file = AtomicFile(File(context.filesDir, "import-session.json")); val stream = file.startWrite()
            stream.write(s.toString().toByteArray()); file.finishWrite(stream)
            val apks = s.getJSONArray("apks")
            val record = library.add((0 until apks.length()).map { File(apks.getString(it)) }, s.getString("id"), s.getString("name"))
            File(record.env.dataDir(record.userId, record.packageName), "committed-account").writeText("preserve")
            File(File(context.filesDir, "imports"), s.getString("id")).deleteRecursively()
            pid.writeText(Process.myPid().toString())
        } else {
            assertEquals("recover", stage); assertNotEquals(pid.readText().toInt(), Process.myPid())
            assertEquals("installing", session.snapshot().getString("phase")); assertFalse(session.running)
            val first = library.list().single(); session.commit(); await("success")
            assertEquals(first.vuid.value, session.snapshot().getInt("vuid")); assertEquals(1, library.list().size)
            val record = GuestRecord.fromBundle(VesselServer.packages { it.getByVuid(first.vuid.value) }!!)
            assertEquals("preserve", File(record.env.dataDir(record.userId, record.packageName), "committed-account").readText())
            assertEquals("恢复副本", record.displayName); assertTrue(record.splitPaths.isNotEmpty())
            library.uninstall(first); session.cancel(); File(context.cacheDir, "restart-fixture.apks").delete(); pid.delete()
        }
    }
}
