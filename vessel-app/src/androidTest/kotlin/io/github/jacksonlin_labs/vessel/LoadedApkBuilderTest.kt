/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.app.GuestInfoFactory
import io.github.jacksonlin_labs.vessel.client.app.VClient
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Validates the Application / LoadedApk builder (docs/02 §4) on a real runtime, standalone from
 * the full launch: after installing the test guest, it fabricates the guest `ApplicationInfo` and
 * binds the guest `Application` through [VClient]. Success means the framework built a `LoadedApk`
 * for the guest whose **classloader loads the guest's own Activity class from the guest APK** —
 * the load-bearing fact that makes the restored launch instantiate guest code (docs/02 §3–§4).
 */
@RunWith(AndroidJUnit4::class)
class LoadedApkBuilderTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun binds_a_guest_application_whose_classloader_loads_guest_code() {
        HiddenApiGate.unseal()
        val root = File(targetContext.cacheDir, "vessel-loadedapk-${System.nanoTime()}")
        try {
            val installed = GuestTestSupport.install(targetContext, root)
            val spec = GuestTestSupport.specOf(installed)
            val appInfo = GuestInfoFactory.applicationInfo(spec, VEnvironment(root), GuestTestSupport.USER_ID)

            val app = VClient.bindApplication(appInfo)

            assertEquals(GuestTestSupport.GUEST_PACKAGE, app.packageName)
            assertTrue(VClient.isBound(GuestTestSupport.GUEST_PACKAGE))
            assertSame("bindApplication must be idempotent per package", app, VClient.bindApplication(appInfo))

            val guestActivityClass = app.classLoader.loadClass(GuestTestSupport.GUEST_ACTIVITY)
            assertNotNull("the guest classloader must load the guest Activity from its own APK", guestActivityClass)
            assertEquals(GuestTestSupport.GUEST_ACTIVITY, guestActivityClass.name)
        } finally {
            root.deleteRecursively()
        }
    }
}
