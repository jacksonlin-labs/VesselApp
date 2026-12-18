/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.LaunchStash
import io.github.jacksonlin_labs.vessel.client.activity.StubActivityPolicy
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.client.hook.HookRegistry
import io.github.jacksonlin_labs.vessel.compat.mirror.ActivityClientControllerSingletonMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ActivityClientMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ActivityThreadMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.SingletonMirror
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.lang.reflect.Proxy

/**
 * Validates the outbound half of the activity engine (docs/02 §3), independent of the inbound
 * restore: installing the interceptor swaps the process `IActivityTaskManager` for a Vessel proxy,
 * and the outbound rewrite turns a guest-component launch into a host stub launch that carries the
 * guest's real intent + `ActivityInfo` in its stash (which survives into the inbound hook).
 */
@RunWith(AndroidJUnit4::class)
class ActivityInterceptionTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun install_swaps_the_activity_task_manager_singleton_for_a_proxy() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)
        val service = VActivityManager.interceptedService()
        assertNotNull(service)
        assertTrue(
            "IActivityTaskManager singleton must be a Vessel dynamic proxy after install",
            Proxy.isProxyClass(service!!.javaClass),
        )
    }

    /**
     * P2.1 (docs/02 §2): the Android 11/12+ client singletons are covered, including the
     * `ActivityClient` fast-path cache — a proxy on `mInstance` alone is bypassed once
     * `mKnownInstance` is set, so both must hold the Vessel proxy.
     */
    @Test fun fast_path_and_permission_manager_clients_are_proxied() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)

        assertTrue("activity_client hook must install", HookRegistry.isInstalled("activity_client"))
        val singleton = ActivityClientMirror.interfaceSingleton.get()!!
        assertTrue("ActivityClient mInstance must be a proxy", Proxy.isProxyClass(SingletonMirror.mInstance.get(singleton)!!.javaClass))
        assertTrue(
            "ActivityClient mKnownInstance fast path must be a proxy",
            Proxy.isProxyClass(ActivityClientControllerSingletonMirror.mKnownInstance.get(singleton)!!.javaClass),
        )

        assertTrue("permissionmgr hook must install", HookRegistry.isInstalled("permissionmgr"))
        assertTrue(
            "sPermissionManager must be a proxy",
            Proxy.isProxyClass(ActivityThreadMirror.sPermissionManager.get()!!.javaClass),
        )
    }

    @Test fun outbound_rewrite_targets_a_host_stub_and_stashes_the_real_launch() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)
        val root = File(targetContext.cacheDir, "vessel-outbound-${System.nanoTime()}")
        try {
            val installed = GuestTestSupport.install(targetContext, root)
            val spec = GuestTestSupport.specOf(installed)
            val realIntent = Intent()
                .setClassName(GuestTestSupport.GUEST_PACKAGE, GuestTestSupport.GUEST_ACTIVITY)
                .putExtra("probe", "value")

            val stub = VActivityManager.buildLaunch(
                realIntent, installed.vuid, spec, VEnvironment(root), GuestTestSupport.USER_ID,
            )
            assertNotNull("pool must yield a stub slot", stub)
            stub!!

            // Outbound: the launch now targets a host-declared stub Activity.
            assertEquals(targetContext.packageName, stub.component?.packageName)
            assertTrue(
                "stub class must be one of the declared StubActivity pool",
                stub.component?.className?.startsWith("${StubActivityPolicy.STUB_PACKAGE}.${StubActivityPolicy.STUB_ACTIVITY}\$P") == true,
            )

            // Stash: the guest's real launch is recoverable for inbound restoration.
            val record = LaunchStash.restore(stub)
            assertNotNull("the real launch must be stashed", record)
            assertEquals(GuestTestSupport.GUEST_ACTIVITY, record!!.realIntent.component?.className)
            assertEquals("value", record.realIntent.getStringExtra("probe"))
            assertEquals(GuestTestSupport.GUEST_PACKAGE, record.activityInfo.packageName)
            assertEquals(installed.baseApk.absolutePath, record.activityInfo.applicationInfo.sourceDir)
            assertEquals(installed.vuid.value, record.vuid)
        } finally {
            root.deleteRecursively()
        }
    }
}
