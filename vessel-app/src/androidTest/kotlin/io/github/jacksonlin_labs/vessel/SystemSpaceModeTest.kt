/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.bootstrap.ProcessType
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.core.env.RuntimeMode
import io.github.jacksonlin_labs.vessel.profile.SpaceProtocol
import io.github.jacksonlin_labs.vessel.profile.SpaceRelayActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The system space's runtime split (docs/09 §3, §13; S06). The personal-side test runs in every
 * suite and pins that nothing changed there. The space-side test only runs when this instrumentation
 * is started inside the work profile Vessel owns (`am instrument --user <id>`); elsewhere it is skipped.
 */
@RunWith(AndroidJUnit4::class)
class SystemSpaceModeTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun personal_side_runs_the_engine_and_keeps_the_relay_entry_disabled() {
        assumeTrue("personal user only", RuntimeMode.of(context) == RuntimeMode.Mode.PERSONAL)
        assertTrue(VesselCore.attached)
        assertEquals(ProcessType.UI, VesselCore.identity.type)
        // The relay's own component stays disabled here, so the relay action can only resolve to the
        // system's cross-profile forwarder — never to this app's personal copy.
        val relay = ComponentName(context, SpaceRelayActivity::class.java)
        assertTrue(context.packageManager.getComponentEnabledSetting(relay) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
        val own = context.packageManager.queryIntentActivities(SpaceProtocol.relayIntent(context, SpaceProtocol.OP_CONNECT), 0)
            .filter { it.activityInfo.packageName == context.packageName }
        assertTrue("the personal copy must not answer the relay: $own", own.isEmpty())
    }

    @Test fun space_side_starts_no_engine_component() {
        assumeTrue("system space only", RuntimeMode.of(context) == RuntimeMode.Mode.SPACE_OWNER)
        assertFalse("VesselApplication must not attach the engine on the space side", VesselCore.attached)
        val processes = context.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty()
            .filter { it.uid == android.os.Process.myUid() }.map { it.processName }
        assertTrue("no :core or guest process may run on the space side: $processes",
            processes.none { it.endsWith(":core") || it.substringAfterLast(':').matches(Regex("p[0-9]+")) })
        val pm = context.packageManager
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, pm.getComponentEnabledSetting(ComponentName(context, SpaceRelayActivity::class.java)))
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
        assertTrue("the space side hides its own launcher entry", pm.queryIntentActivities(launcher, 0).isEmpty())
    }
}
