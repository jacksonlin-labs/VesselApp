/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.client.app.PhoneAppVisibility
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Compile here; the maintainer runs the two fresh-process phases on a device. */
@RunWith(AndroidJUnit4::class)
class PhoneAppVisibilityDeviceTest {
    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs get() = targetContext.getSharedPreferences("product", 0)
    private var previousShow: Boolean? = null
    private var registered = false
    private val markers = mutableListOf<File>()

    @Before fun remember_preference() {
        previousShow = if (prefs.contains(PhoneAppVisibility.PREF_KEY))
            prefs.getBoolean(PhoneAppVisibility.PREF_KEY, false) else null
    }

    @After fun restore_preference_and_stop_guests() {
        try {
            GuestTestSupport.stopGuests(targetContext)
        } finally {
            if (registered) GuestRegistry.unregister(GuestTestSupport.GUEST_PACKAGE)
            val edit = prefs.edit()
            previousShow?.let { edit.putBoolean(PhoneAppVisibility.PREF_KEY, it) }
                ?: edit.remove(PhoneAppVisibility.PREF_KEY)
            assertTrue("restore the original preference", edit.commit())
            markers.forEach { it.delete() }
        }
    }

    @Test fun phone_apps_are_hidden_by_default_and_visible_after_opt_in_and_restart() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)
        GuestTestSupport.stopGuests(targetContext)

        // Select from the host's unfiltered view, without naming any particular phone app.
        val webView = WebView.getCurrentWebViewPackage()?.packageName
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val target = targetContext.packageManager.queryIntentActivities(launcher, 0)
            .mapNotNull { it.activityInfo?.applicationInfo }
            .firstOrNull {
                it.packageName != targetContext.packageName && it.packageName != GuestTestSupport.GUEST_PACKAGE &&
                    it.packageName != webView &&
                    (it.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0
            }?.packageName
        assumeTrue("requires a non-system launcher app in the host's view", target != null)
        val targetPackage = requireNotNull(target)
        val (installed, env) = GuestTestSupport.shared(targetContext)
        val spec = GuestTestSupport.specOf(installed)
        GuestRegistry.register(GuestRegistry.Ref(installed.vuid, spec, env, GuestTestSupport.USER_ID))
        registered = true

        fun probe(show: Boolean): String {
            assertTrue("save visibility before starting the guest",
                prefs.edit().putBoolean(PhoneAppVisibility.PREF_KEY, show).commit())
            val marker = File(targetContext.cacheDir, "visibility-${System.nanoTime()}").also { markers += it }
            val launch = Intent().setClassName(GuestTestSupport.GUEST_PACKAGE, GuestTestSupport.GUEST_ACTIVITY)
                .putExtra("vessel.test.visibility_marker", marker.absolutePath)
                .putExtra("vessel.test.visibility_target", targetPackage)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            assertTrue(VActivityManager.startActivity(targetContext, launch, installed.vuid, spec, env, GuestTestSupport.USER_ID))
            assertTrue("guest did not report five visibility fields", await { marker.length() >= 9 })
            return marker.readText()
        }

        // installedHasTarget|getInfoFound|launcherHasTarget|hostVisible|systemVisible
        assertEquals("hidden by default; Vessel and system packages stay visible", "0|0|0|1|1", probe(false))
        GuestTestSupport.stopGuests(targetContext)
        assertEquals("a new guest process sees the saved opt-in", "1|1|1|1|1", probe(true))
    }

    private fun await(timeoutMs: Long = 45_000L, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            SystemClock.sleep(200)
        }
        return condition()
    }
}
