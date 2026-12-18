/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.client.service.StubServicePolicy
import io.github.jacksonlin_labs.vessel.client.service.anchor.FgsAnchorService
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * P2.3 — the cached-app-freezer anchor (docs/01 §8, [FgsAnchorService]). A guest starts background
 * work (a plain started Service) and its Activity finishes; the device goes home. While the guest
 * Service lives, its `:pN` must be held at foreground-service importance by the anchor — so it is
 * never cached, hence never frozen. Stopping the guest Service releases the slot and the anchor.
 */
@RunWith(AndroidJUnit4::class)
class FgsAnchorTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val targetContext get() = instrumentation.targetContext
    private val am get() = targetContext.getSystemService(ActivityManager::class.java)

    @Test fun guest_background_work_holds_its_process_out_of_the_cached_state() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)
        // A runtime permission only from Android 13; below it notifications need no grant.
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(targetContext.packageName, "android.permission.POST_NOTIFICATIONS")

        // From fresh slots: guest work an earlier test left (a bound Service) legitimately holds its slot.
        GuestTestSupport.stopGuests(targetContext)
        val bg = File(targetContext.cacheDir, "bg-${System.nanoTime()}").also { it.delete() }
        var slot = -1
        try {
            val (installed, env) = GuestTestSupport.shared(targetContext)
            val spec = GuestTestSupport.specOf(installed)
            GuestRegistry.register(GuestRegistry.Ref(installed.vuid, spec, env, GuestTestSupport.USER_ID))
            val launch = Intent()
                .setClassName(GuestTestSupport.GUEST_PACKAGE, GuestTestSupport.GUEST_ACTIVITY)
                .putExtra(GuestTestSupport.GUEST_BG_MARKER_EXTRA, bg.absolutePath)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            assertTrue(VActivityManager.startActivity(targetContext, launch, installed.vuid, spec, env, GuestTestSupport.USER_ID))

            assertTrue("guest background Service did not start", await { bg.exists() && bg.length() > 0 })
            val pid = bg.readText().substringAfterLast(':').toInt()
            val proc = processInfo(pid)!!
            slot = proc.processName.substringAfterLast(":p").toInt()

            shell("input keyevent KEYCODE_HOME")
            assertTrue("the anchor must be running while guest work lives", await { anchorRunning() })
            SystemClock.sleep(3_000L)
            val held = processInfo(pid)
            assertTrue(
                "the :p$slot process must be held at foreground-service importance, was ${held?.importance}",
                held != null && held.importance <= RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE,
            )

            // The guest work ends: the slot is released and the anchor stops.
            StubServicePolicy.stubClassNames(slot).forEach { targetContext.stopService(Intent().setClassName(targetContext.packageName, it)) }
            // This slot is released (proven by the importance control below); the anchor itself stops
            // once no guest work is left anywhere — other slots may still hold earlier tests' guests.
            assertTrue(
                "the anchor must stop once no guest work is left",
                await { !anchorRunning() || otherGuestServicesRunning(pid) },
            )
            // Control: unanchored, the same process falls below foreground-service importance (or is
            // gone) — so the held importance above came from the anchor, not from anything else.
            assertTrue(
                "released, :p$slot must no longer be held at foreground-service importance",
                await { processInfo(pid).let { it == null || it.importance > RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE } },
            )
        } finally {
            GuestRegistry.unregister(GuestTestSupport.GUEST_PACKAGE)
            if (slot >= 0) runCatching {
                StubServicePolicy.stubClassNames(slot).forEach { targetContext.stopService(Intent().setClassName(targetContext.packageName, it)) }
            }
            bg.delete()
        }
    }

    private fun processInfo(pid: Int): RunningAppProcessInfo? = am.runningAppProcesses?.firstOrNull { it.pid == pid }

    @Suppress("DEPRECATION") // still reports the caller's own services
    private fun otherGuestServicesRunning(exceptPid: Int): Boolean =
        am.getRunningServices(Int.MAX_VALUE).any {
            it.pid != exceptPid && it.service.className.startsWith("${StubServicePolicy.STUB_PACKAGE}.${StubServicePolicy.STUB_SERVICE}")
        }

    @Suppress("DEPRECATION") // still reports the caller's own services
    private fun anchorRunning(): Boolean =
        am.getRunningServices(Int.MAX_VALUE).any { it.service.className == FgsAnchorService::class.java.name && it.foreground }

    private fun shell(cmd: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(cmd)).use { it.readBytes() }
    }

    private fun await(timeoutMs: Long = 30_000L, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            SystemClock.sleep(200)
        }
        return condition()
    }
}
