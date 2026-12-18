/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.pm.install.CapabilityStatus
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * P1.6: the capability classification is surfaced in the UI (docs/01 §6, docs/04 §2).
 * [CapabilityActivity] classifies an APK and renders the Supported / Partial / Refused /
 * Known-to-detect status; the test drives it with the bundled guest APK.
 */
@RunWith(AndroidJUnit4::class)
class CapabilityActivityTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun a_plain_guest_apk_is_shown_as_supported() {
        val apk = GuestTestSupport.extractGuestApk(targetContext)
        try {
            val intent = Intent(targetContext, CapabilityActivity::class.java)
                .putExtra(CapabilityActivity.EXTRA_APK_PATH, apk.absolutePath)
            ActivityScenario.launch<CapabilityActivity>(intent).use { scenario ->
                awaitReady(scenario)
                scenario.onActivity { activity ->
                    assertEquals(CapabilityStatus.SUPPORTED, activity.display.status)
                }
            }
        } finally {
            apk.delete()
        }
    }

    @Test fun an_app_flagged_as_detecting_is_shown_as_known_to_detect() {
        val apk = GuestTestSupport.extractGuestApk(targetContext)
        try {
            val intent = Intent(targetContext, CapabilityActivity::class.java)
                .putExtra(CapabilityActivity.EXTRA_APK_PATH, apk.absolutePath)
                .putExtra(CapabilityActivity.EXTRA_KNOWN_TO_DETECT, true)
            ActivityScenario.launch<CapabilityActivity>(intent).use { scenario ->
                awaitReady(scenario)
                scenario.onActivity { activity ->
                    assertEquals(CapabilityStatus.KNOWN_TO_DETECT, activity.display.status)
                }
            }
        } finally {
            apk.delete()
        }
    }
    private fun awaitReady(scenario: ActivityScenario<CapabilityActivity>) {
        val end = android.os.SystemClock.uptimeMillis() + 20_000
        var ready = false
        while (!ready && android.os.SystemClock.uptimeMillis() < end) {
            scenario.onActivity { ready = runCatching { it.display.status }.isSuccess }
            if (!ready) android.os.SystemClock.sleep(100)
        }
        org.junit.Assert.assertTrue("classification completed", ready)
    }

    @Test fun details_use_the_full_split_set_and_match_import_checks() {
        L.setLanguage(targetContext, "zh")
        val dir = java.io.File(targetContext.cacheDir, "capability-${System.nanoTime()}").apply { mkdirs() }
        try {
            val archive = java.io.File(dir, "fixture.apks")
            InstrumentationRegistry.getInstrumentation().context.assets.open("test-guest-split.apks").use { input -> archive.outputStream().use { input.copyTo(it) } }
            val library = GuestLibrary(targetContext)
            val selected = library.selectedApks(library.expand(listOf(archive), java.io.File(dir, "expanded")))
            org.junit.Assert.assertTrue(selected.size > 1)
            val expected = io.github.jacksonlin_labs.vessel.pm.install.CapabilityPresentation.present(library.classify(selected).getOrThrow().second)
            for (files in listOf(selected, selected.take(1), selected + java.io.File(dir, "missing.apk"))) {
                val intent = Intent(targetContext, CapabilityActivity::class.java)
                    .putStringArrayListExtra(CapabilityActivity.EXTRA_APK_PATHS, ArrayList(files.map { it.path }))
                ActivityScenario.launch<CapabilityActivity>(intent).use { scenario ->
                    awaitReady(scenario)
                    scenario.onActivity {
                        val importStatus = library.classify(files).map { result -> io.github.jacksonlin_labs.vessel.pm.install.CapabilityPresentation.present(result.second).status }.getOrDefault(CapabilityStatus.REFUSED)
                        assertEquals(importStatus, it.display.status)
                        fun texts(v: android.view.View): List<String> = (if (v is android.widget.TextView) listOf(v.text.toString()) else emptyList()) +
                            if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { i -> texts(v.getChildAt(i)) } else emptyList()
                        val screen = texts(it.window.decorView).joinToString("\n")
                        org.junit.Assert.assertTrue(screen, screen.contains("检查于"))
                        org.junit.Assert.assertTrue(screen, screen.contains("${files.size - 1} 个拆分包"))
                    }
                }
            }
        } finally { dir.deleteRecursively() }
    }

}
