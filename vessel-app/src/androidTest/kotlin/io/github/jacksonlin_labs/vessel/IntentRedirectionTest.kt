/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Parcel
import android.os.StrictMode
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry
import io.github.jacksonlin_labs.vessel.client.activity.LaunchStash
import io.github.jacksonlin_labs.vessel.client.activity.RedispatchGuard
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * P2.2 — Android 16 intent-redirection hardening, validated with the platform StrictMode detector
 * (docs/02 §3). Two halves of the contract:
 *
 *  - The engine never itself *launches* an intent unparceled from another intent's extras: with
 *    `detectUnsafeIntentLaunch` on, a full guest launch — whose real intent is deliberately such a
 *    nested intent — reports no violation, because what the engine hands the system is always a
 *    freshly built stub. A positive control proves the detector is live on this device.
 *  - A stashed payload is re-dispatched only after it validates as in-space
 *    ([RedispatchGuard]); a tampered one is refused.
 */
@RunWith(AndroidJUnit4::class)
class IntentRedirectionTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun the_engine_never_launches_an_unparceled_intent_itself() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)
        val violations = CopyOnWriteArrayList<String>()
        val previous = StrictMode.getVmPolicy()
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder().detectUnsafeIntentLaunch()
                .penaltyListener({ it.run() }) { violations += it.toString() }
                .build(),
        )
        val marker = File(targetContext.cacheDir, "p22-marker-${System.nanoTime()}").also { it.delete() }
        try {
            // Positive control: launching a nested (unparceled) intent directly IS flagged here.
            try {
                targetContext.startActivity(unparceledNested(Intent().setClassName("com.vessel.absent", "com.vessel.absent.X")))
            } catch (_: ActivityNotFoundException) {
            }
            assertTrue("StrictMode detectUnsafeIntentLaunch must be live (control)", awaitNonEmpty(violations))
            violations.clear()

            // The engine path: the guest's real intent is itself unparceled from extras (worst case).
            val (installed, env) = GuestTestSupport.shared(targetContext)
            val spec = GuestTestSupport.specOf(installed)
            GuestRegistry.register(GuestRegistry.Ref(installed.vuid, spec, env, GuestTestSupport.USER_ID))
            val real = unparceledNested(
                Intent()
                    .setClassName(GuestTestSupport.GUEST_PACKAGE, GuestTestSupport.GUEST_ACTIVITY)
                    .putExtra(GuestTestSupport.GUEST_MARKER_EXTRA, marker.absolutePath)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
            )
            assertTrue(
                VActivityManager.startActivity(targetContext, real, installed.vuid, spec, env, GuestTestSupport.USER_ID),
            )
            assertTrue("guest Activity did not reach onResume", awaitMarker(marker))
            SystemClock.sleep(300) // let any listener callback land
            assertEquals("the engine must not launch an unparceled intent: $violations", 0, violations.size)
        } finally {
            StrictMode.setVmPolicy(previous)
            GuestRegistry.unregister(GuestTestSupport.GUEST_PACKAGE)
            marker.delete()
        }
    }

    @Test fun only_a_stash_that_resolves_in_space_is_redispatched() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)
        val (installed, env) = GuestTestSupport.shared(targetContext)
        val real = Intent().setClassName(GuestTestSupport.GUEST_PACKAGE, GuestTestSupport.GUEST_ACTIVITY)
        val stub = VActivityManager.buildLaunch(real, installed.vuid, GuestTestSupport.specOf(installed), env, GuestTestSupport.USER_ID)!!
        val host = targetContext.packageName
        val dataDir = targetContext.dataDir.path

        val record = LaunchStash.restore(roundTrip(stub))!!
        assertTrue("a genuine guest launch is in-space", RedispatchGuard.admitActivity(record.realIntent, record.activityInfo, host, dataDir))

        val outside = LaunchStash.restore(roundTrip(stub))!!
        outside.activityInfo.applicationInfo.sourceDir = "/system/framework/framework-res.apk"
        assertFalse("code outside the space is refused", RedispatchGuard.admitActivity(outside.realIntent, outside.activityInfo, host, dataDir))

        val redirected = LaunchStash.restore(roundTrip(stub))!!
        redirected.realIntent.setClassName("com.android.settings", "com.android.settings.Settings")
        assertFalse("a target outside the space is refused", RedispatchGuard.admitActivity(redirected.realIntent, redirected.activityInfo, host, dataDir))
    }

    /** [inner] as the platform sees a nested intent: unparceled from another intent's extras. */
    private fun unparceledNested(inner: Intent): Intent {
        val outer = roundTrip(Intent().putExtra("nested", inner.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)))
        outer.setExtrasClassLoader(javaClass.classLoader)
        @Suppress("DEPRECATION")
        return outer.getParcelableExtra<Intent>("nested")!!
    }

    private fun roundTrip(intent: Intent): Intent {
        val p = Parcel.obtain()
        try {
            intent.writeToParcel(p, 0)
            p.setDataPosition(0)
            return Intent.CREATOR.createFromParcel(p)
        } finally {
            p.recycle()
        }
    }

    private fun awaitNonEmpty(list: List<*>, timeoutMs: Long = 3_000L): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (list.isEmpty() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50)
        return list.isNotEmpty()
    }

    private fun awaitMarker(marker: File, timeoutMs: Long = 45_000L): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (marker.exists() && marker.length() > 0) return true
            SystemClock.sleep(100)
        }
        return marker.exists() && marker.length() > 0
    }
}
