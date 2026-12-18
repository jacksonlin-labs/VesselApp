/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.app.ActivityManager
import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.core.env.InstanceStorage
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.identity.getOrAllocate
import io.github.jacksonlin_labs.vessel.core.server.ServerVuids
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Destructive lifecycle regression: only runs in the opt-in, separately installed validation app. */
@RunWith(AndroidJUnit4::class)
class InstanceRemovalDeviceTest {
    @Test fun deleting_a_running_clone_preserves_the_other_clone_and_shared_code() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue("requires -Pvessel.isolatedDebug", context.packageName.endsWith(".validation"))
        HiddenApiGate.unseal()
        VesselServer.init(context)
        val pkg = GuestTestSupport.GUEST_PACKAGE
        assertTrue("fixture must not replace an existing instance", VesselServer.packages { it.getByPackage(pkg) }.isEmpty())
        val root = File(context.filesDir, "vessel")
        val env = VEnvironment(root)
        val installed = GuestTestSupport.install(context, root)
        val spec = GuestTestSupport.specOf(installed)
        val first = installed.vuid
        val second = ServerVuids.getOrAllocate(pkg, null, 1)
        GuestRegistry.register(GuestRegistry.Ref(second, spec, env, 1))
        VActivityManager.install(context)
        for (user in 0..1) {
            InstanceStorage(env, user, pkg).prepare()
            File(env.dataDir(user, pkg), "account").writeText("instance-$user")
            File(env.externalDir(user, pkg), "attachment").writeText("external-$user")
        }
        fun launch(vuid: Vuid, user: Int): Int {
            val marker = File(context.cacheDir, "removal-$user-${System.nanoTime()}")
            val intent = Intent(Intent.ACTION_MAIN).setClassName(pkg, GuestTestSupport.GUEST_ACTIVITY)
                .putExtra(GuestTestSupport.GUEST_MARKER_EXTRA, marker.path)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
            assertTrue(VActivityManager.startActivity(context, intent, vuid, spec, env, user))
            val deadline = SystemClock.uptimeMillis() + 30_000
            while ((!marker.exists() || marker.length() == 0L) && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
            assertTrue("instance $user did not reach onResume", marker.exists() && marker.length() > 0)
            return marker.readText().split(':')[2].toInt().also { marker.delete() }
        }
        try {
            val firstPid = launch(first, 0)
            val secondPid = launch(second, 1)
            assertNotEquals(firstPid, secondPid)
            VesselServer.packages { it.remove(first.value) }
            assertNull(VesselServer.packages { it.getByVuid(first.value) })
            assertFalse(env.dataDir(0, pkg).exists())
            assertFalse(env.externalDir(0, pkg).exists())
            assertEquals("instance-1", File(env.dataDir(1, pkg), "account").readText())
            assertEquals("external-1", File(env.externalDir(1, pkg), "attachment").readText())
            assertTrue(installed.baseApk.isFile)
            val processes = context.getSystemService(ActivityManager::class.java).runningAppProcesses
            assertTrue("other clone must remain alive", processes.any { it.pid == secondPid })
            assertFalse("removed clone must be stopped", processes.any { it.pid == firstPid })
            assertEquals(-1, VesselServer.activities { it.acquireSlot(first.value, pkg) }[0])
            VesselServer.packages { it.remove(second.value) }
            assertFalse(env.appDir(pkg).exists())
            assertFalse(env.dataDir(1, pkg).exists())
        } finally {
            // These are the two fixture identities created above, in the isolated validation UID.
            for (vuid in listOf(first, second)) runCatching { VesselServer.packages { it.remove(vuid.value) } }
            GuestRegistry.unregister(pkg)
        }
    }
}
