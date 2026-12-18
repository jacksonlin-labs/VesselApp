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
import io.github.jacksonlin_labs.vessel.client.app.GuestInfoFactory
import io.github.jacksonlin_labs.vessel.client.app.VClient
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * P1.2 receiver multiplexer (docs/02 §5): a guest's static manifest `BroadcastReceiver`, which the
 * real system never registered, receives a broadcast inside Vessel. Binding the guest registers its
 * declared receivers dynamically; a broadcast of the receiver's action is then delivered to the
 * guest `BroadcastReceiver`, instantiated from the guest classloader and handed the guest context.
 *
 * Driven in the (always-active) instrumentation process rather than through a `:pN` guest process,
 * so delivery is deterministic — the modern broadcast queue otherwise defers broadcasts to a
 * backgrounded `:pN`. The parse → register → deliver → guest-dispatch path is the same code.
 */
@RunWith(AndroidJUnit4::class)
class ReceiverLaunchTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun guest_static_receiver_receives_a_broadcast() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext) // installs the client proxy roster in this process

        val (installed, env) = GuestTestSupport.shared(targetContext)
        // Binding the guest registers its static receivers dynamically (docs/02 §5).
        val appInfo = GuestInfoFactory.applicationInfo(GuestTestSupport.specOf(installed), env, GuestTestSupport.USER_ID)
        VClient.bindApplication(appInfo)

        val marker = File(targetContext.cacheDir, "rcv-marker-${System.nanoTime()}").also { it.delete() }
        try {
            val broadcast = Intent("io.github.jacksonlin_labs.vessel.testguest.PING")
                .putExtra(GuestTestSupport.GUEST_RECEIVER_MARKER_EXTRA, marker.absolutePath)
            // Re-send while polling: harmless (the receiver just rewrites the marker) and robust to a
            // dropped delivery under load.
            assertTrue(
                "guest static receiver did not run onReceive (no marker within timeout)",
                awaitMarker(marker) { targetContext.sendBroadcast(broadcast) },
            )
            assertTrue(
                "the guest receiver should see its own package name: ${marker.readText()}",
                marker.readText().contains("received:${GuestTestSupport.GUEST_PACKAGE}:"),
            )
        } finally {
            marker.delete()
        }
    }

    private fun awaitMarker(marker: File, timeoutMs: Long = 20_000L, onPoll: () -> Unit = {}): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (marker.exists() && marker.length() > 0) return true
            onPoll()
            SystemClock.sleep(300)
        }
        return marker.exists() && marker.length() > 0
    }
}
