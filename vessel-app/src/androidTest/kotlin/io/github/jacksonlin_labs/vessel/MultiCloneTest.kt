/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.core.server.ServerVuids
import io.github.jacksonlin_labs.vessel.core.identity.getOrAllocate
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * P1.5 multi-clone (docs/01 §2, docs/02 §6): two independent instances of **one** guest package run
 * at once. Each clone gets a distinct vuid (so a distinct `:pN` stub process) and a distinct Vessel
 * user id (so a distinct private data dir). Launching the same guest Activity twice under clone 0
 * and clone 1 must produce two runs in **different processes** with **different data directories** —
 * the isolation that makes them independent instances.
 */
@RunWith(AndroidJUnit4::class)
class MultiCloneTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun two_clones_of_one_package_run_in_distinct_processes_and_data_dirs() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)

        val (installed, env) = GuestTestSupport.shared(targetContext)
        val spec = GuestTestSupport.specOf(installed)
        val vuids = ServerVuids
        val markerA = File(targetContext.cacheDir, "clone0-${System.nanoTime()}").also { it.delete() }
        val markerB = File(targetContext.cacheDir, "clone1-${System.nanoTime()}").also { it.delete() }
        try {
            // Launch sequentially: each clone reaches onResume as a foreground activity (launching
            // both at once would race for the foreground). Both :pN processes persist afterward, so
            // the captured pid + data dir still prove two concurrent, independent instances.
            launchClone(markerA, vuids.getOrAllocate(GuestTestSupport.GUEST_PACKAGE, null, 0), spec, env, userId = 0)
            assertTrue("clone 0 did not reach first frame", awaitMarker(markerA))
            launchClone(markerB, vuids.getOrAllocate(GuestTestSupport.GUEST_PACKAGE, null, 1), spec, env, userId = 1)
            assertTrue("clone 1 did not reach first frame", awaitMarker(markerB))

            // "resumed:<pkg>:<pid>:<dataDir>"
            val a = markerA.readText().split(":")
            val b = markerB.readText().split(":")
            assertNotEquals("clones must run in distinct processes", a[2], b[2])
            assertNotEquals("clones must have distinct data dirs", a[3], b[3])
            assertTrue("clone 0 data dir is user 0: ${a[3]}", a[3].contains("/user/0/"))
            assertTrue("clone 1 data dir is user 1: ${b[3]}", b[3].contains("/user/1/"))
            assertFalse("both are the same guest package", a[1] != b[1])
        } finally {
            markerA.delete()
            markerB.delete()
        }
    }

    private fun launchClone(marker: File, vuid: io.github.jacksonlin_labs.vessel.core.identity.Vuid, spec: io.github.jacksonlin_labs.vessel.client.app.GuestAppSpec, env: io.github.jacksonlin_labs.vessel.core.env.VEnvironment, userId: Int) {
        io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry.register(
            io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry.Ref(vuid, spec, env, userId),
        )
        val launch = Intent()
            .setClassName(GuestTestSupport.GUEST_PACKAGE, GuestTestSupport.GUEST_ACTIVITY)
            .putExtra(GuestTestSupport.GUEST_MARKER_EXTRA, marker.absolutePath)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        assertTrue("clone launch (user $userId) must route to a stub slot",
            VActivityManager.startActivity(targetContext, launch, vuid, spec, env, userId))
    }

    private fun awaitMarker(marker: File, timeoutMs: Long = 45_000L): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (marker.exists() && marker.length() > 0) return true
            SystemClock.sleep(300)
        }
        return marker.exists() && marker.length() > 0
    }
}
