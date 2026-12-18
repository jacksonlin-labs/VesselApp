/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Seeds and clears data for the R06 process-death driver (a maintainer-side device driver, not part of this repository),
 * which drives the real UI with adb between invocations: instrumentation force-stops the app and
 * finishes its task, so the kill-and-restore steps themselves cannot run inside a test.
 */
@RunWith(AndroidJUnit4::class)
class LifecycleStateDeviceTest {
    @Test fun seed_or_clear_lifecycle_state() {
        val inst = InstrumentationRegistry.getInstrumentation(); val context = inst.targetContext
        assumeTrue(context.packageName.endsWith(".validation"))
        val stage = InstrumentationRegistry.getArguments().getString("stage")
        assumeTrue("run with -e stage seed|review|clear", stage != null)
        val library = GuestLibrary(context); val session = ImportSession.get(context)
        val apk = File(context.cacheDir, "r06-lifecycle.apk")
        when (stage) {
            "seed" -> {
                assertTrue(library.list().isEmpty())
                L.setLanguage(context, "zh")
                context.getSharedPreferences("library", 0).edit().clear().putBoolean("introduced", true).commit()
                GuestTestSupport.extractGuestApk(context).copyTo(apk, overwrite = true)
                val first = library.add(listOf(apk), UUID.randomUUID().toString(), "生命周期 A")
                val second = VesselServer.packages { it.createInstance(first.vuid, UUID.randomUUID().toString()) }
                assertNotNull(second); assertEquals(2, library.list().size)
            }
            "review" -> {
                // An add task waiting at review, as left by a user who typed a name and switched away.
                library.list().forEach(library::uninstall)
                GuestTestSupport.extractGuestApk(context).copyTo(apk, overwrite = true)
                session.start(listOf(apk.path), false)
                val until = android.os.SystemClock.uptimeMillis() + 30_000
                while (session.snapshot().optString("phase") != "review" && android.os.SystemClock.uptimeMillis() < until) android.os.SystemClock.sleep(100)
                assertEquals("review", session.snapshot().optString("phase"))
            }
            else -> {
                assertEquals("clear", stage)
                runCatching { session.cancel() }
                library.list().forEach(library::uninstall)
                apk.delete()
                context.getSharedPreferences("library", 0).edit().clear().commit()
                assertTrue(library.list().isEmpty())
            }
        }
    }
}
