/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.os.Parcel
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.bootstrap.ProcessType
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.client.activity.LaunchRecord
import io.github.jacksonlin_labs.vessel.client.activity.LaunchStash
import io.github.jacksonlin_labs.vessel.client.activity.StubActivityPolicy
import io.github.jacksonlin_labs.vessel.core.ipc.IVesselSystem
import io.github.jacksonlin_labs.vessel.core.ipc.ServiceBootstrap
import io.github.jacksonlin_labs.vessel.pm.install.ArscApkParser
import io.github.jacksonlin_labs.vessel.pm.model.ComponentType
import io.github.jacksonlin_labs.vessel.server.VServerBootstrap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The first on-device validation of the bootstrap foundation (docs/01 §4, docs/02 §1). It
 * confirms, end to end on a real Android runtime, the three things that were compile-only until
 * now: the hidden-API bypass takes effect, the host `Application` bootstrap ran and classified
 * its process, and the `ContentProvider → IBinder` channel reaches the `:core` server process.
 */
@RunWith(AndroidJUnit4::class)
class BootstrapSmokeTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun bootstrap_ran_and_classified_the_main_process_as_ui() {
        assertTrue("VesselCore.attach should have run from VesselApplication", VesselCore.attached)
        assertTrue(VesselCore.identity.type == ProcessType.UI)
    }

    @Test fun hidden_api_access_is_unsealed() {
        assertTrue("a blocked framework member must be reachable after unseal", io.github.jacksonlin_labs.vessel.hook.HiddenApiGate.verify())
    }

    @Test fun contentprovider_to_ibinder_round_trip_reaches_the_server() {
        val fetcher = ServiceBootstrap(context).fetcher() // throws if the server binder is unreachable
        assertNotNull(fetcher)
        assertNull(fetcher.getService("nonexistent-service"))
    }

    @Test fun the_system_service_is_registered_and_runs_in_the_core_process() {
        val binder = ServiceBootstrap(context).service(VServerBootstrap.SERVICE_SYSTEM)
        assertNotNull("the :core server must register the system service", binder)
        val system = IVesselSystem.Stub.asInterface(binder)
        val serverPid = system.serverPid()
        assertTrue(serverPid > 0)
        // The test runs in the UI process; the service answers from :core.
        assertNotEquals(Process.myPid(), serverPid)
    }

    @Test fun arsc_parser_reads_our_own_apk_into_a_vpackage() {
        val apk = File(context.applicationInfo.sourceDir)
        val pkg = ArscApkParser().parse(apk)
        assertEquals(context.packageName, pkg.packageName)
        assertEquals(31, pkg.minSdk)
        assertEquals(36, pkg.targetSdk)
        assertFalse(pkg.requireSecureEnv)
        assertTrue(
            "the merged manifest declares BinderProvider",
            pkg.components.any { it.type == ComponentType.PROVIDER && it.className.endsWith("BinderProvider") },
        )
        assertTrue("the debug APK ships native libs", pkg.nativeAbis.isNotEmpty())
    }

    @Test fun stub_activities_are_declared_in_their_pn_processes() {
        val pm = context.packageManager
        for (slot in 0 until StubActivityPolicy.DECLARED_STUB_PROCESSES) {
            val opaque = android.content.ComponentName(
                context.packageName,
                "io.github.jacksonlin_labs.vessel.client.activity.stub.StubActivity\$P$slot",
            )
            val dialog = android.content.ComponentName(
                context.packageName,
                "io.github.jacksonlin_labs.vessel.client.activity.stub.StubDialogActivity\$P$slot",
            )
            // getActivityInfo throws NameNotFoundException if a component is not declared.
            assertTrue(pm.getActivityInfo(opaque, 0).processName.endsWith(":p$slot"))
            assertTrue(pm.getActivityInfo(dialog, 0).processName.endsWith(":p$slot"))
        }
    }

    @Test fun launch_stash_survives_the_activity_manager_parcel_round_trip() {
        val real = Intent("com.guest.VIEW")
            .setClassName("com.guest", "com.guest.MainActivity")
            .putExtra("k", "v")
        val info = ActivityInfo().apply {
            packageName = "com.guest"
            name = "com.guest.MainActivity"
            applicationInfo = ApplicationInfo().apply { packageName = "com.guest" }
        }
        val stub = Intent().setClassName(
            context.packageName,
            "io.github.jacksonlin_labs.vessel.client.activity.stub.StubActivity\$P0",
        )
        LaunchStash.stash(stub, LaunchRecord(real, info, vuid = 10000))

        // Simulate the parcel the real ActivityManager performs on the launch intent.
        val parcel = Parcel.obtain()
        stub.writeToParcel(parcel, 0)
        parcel.setDataPosition(0)
        val delivered = Intent.CREATOR.createFromParcel(parcel)
        parcel.recycle()

        val record = LaunchStash.restore(delivered)
        assertNotNull("the stash must survive parceling", record)
        assertEquals("com.guest.MainActivity", record!!.realIntent.component?.className)
        assertEquals("v", record.realIntent.getStringExtra("k"))
        assertEquals("com.guest", record.activityInfo.packageName)
        assertEquals(10000, record.vuid)
    }
}
