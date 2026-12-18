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
import io.github.jacksonlin_labs.vessel.core.server.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Invoke commit/recover in separate processes, force-stopping only the validation package between. */
@RunWith(AndroidJUnit4::class)
class UpdateRestartDeviceTest {
    @Test fun committed_update_recovers_a_lost_response_after_real_process_restart() {
        val inst = InstrumentationRegistry.getInstrumentation(); val context = inst.targetContext
        assumeTrue(context.packageName.endsWith(".validation"))
        val stage = InstrumentationRegistry.getArguments().getString("stage")
        assumeTrue("requires commit/recover invocations", stage != null)
        val library = GuestLibrary(context); val session = ImportSession.get(context)
        val pkg = GuestTestSupport.GUEST_PACKAGE; val pid = File(context.filesDir, "update-restart-pid")
        fun records() = VesselServer.packages { it.getByPackage(pkg) }.map(GuestRecord::fromBundle)
        if (stage == "commit") {
            assertTrue(library.list().isEmpty()); assertEquals(0, session.snapshot().length())
            fun fixture(name: String) = File(context.cacheDir, name).apply { inst.context.assets.open(name).use { input -> outputStream().use { input.copyTo(it) } } }
            val first = library.add(listOf(fixture("test-guest.apk")), UUID.randomUUID().toString(), "更新恢复")
            VesselServer.packages { it.createInstance(first.vuid, UUID.randomUUID().toString()) }
            records().forEach { File(it.env.dataDir(it.userId, pkg), "account").writeText("preserve-${it.vuid}") }
            val apks = listOf(fixture("test-guest-update.apk")); val id = UUID.randomUUID().toString()
            val review = library.previewUpdate(pkg, apks)
            val state = JSONObject().put("id", id).put("updatePackage", pkg).put("expected", review.getString("token"))
                .put("allowed", true).put("phase", "installing").put("apks", JSONArray(apks.map { it.path })).put("name", "")
            val file = AtomicFile(File(context.filesDir, "import-session.json")); val out = file.startWrite()
            out.write(state.toString().toByteArray()); file.finishWrite(out)
            library.update(pkg, apks, id, review.getString("token")!!)
            apks.forEach { it.delete() }; pid.writeText(Process.myPid().toString())
        } else {
            assertEquals("recover", stage); assertNotEquals(pid.readText().toInt(), Process.myPid())
            assertEquals("installing", session.snapshot().getString("phase"))
            session.commit()
            val until = SystemClock.uptimeMillis() + 30_000
            while (session.running && SystemClock.uptimeMillis() < until) SystemClock.sleep(100)
            assertFalse(session.running); assertEquals(session.snapshot().toString(), "success", session.snapshot().optString("phase"))
            assertEquals(listOf(2L, 2L), library.list().map { it.pkg.versionCode })
            records().forEach { assertEquals("preserve-${it.vuid}", File(it.env.dataDir(it.userId, pkg), "account").readText()) }
            library.list().forEach(library::uninstall); session.cancel(); pid.delete()
        }
    }
}
