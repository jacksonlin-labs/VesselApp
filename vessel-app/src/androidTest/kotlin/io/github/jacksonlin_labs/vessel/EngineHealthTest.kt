/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.jacksonlin_labs.vessel.client.bootstrap.EngineHealth
import io.github.jacksonlin_labs.vessel.compat.mirror.MirrorDefect
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * P2.5 — the R1 health check ([EngineHealth]) on this device: the bypass reaches a member the
 * hidden-API policy actually blocks, and every catalogued mirror resolves, so the engine reports
 * healthy; an unhealthy report names what is broken.
 */
@BetaWatch
@RunWith(AndroidJUnit4::class)
class EngineHealthTest {

    @Test fun the_engine_is_healthy_on_this_device_build() {
        assertTrue("the bypass must reach a policy-blocked member", HiddenApiGate.verify())
        val report = EngineHealth.check()
        assertEquals(Build.VERSION.SDK_INT, report.sdk)
        assertTrue(report.describe(), report.healthy)
    }

    @Test fun an_unhealthy_report_names_what_is_broken() {
        val report = EngineHealth.Report(
            sdk = 99,
            bypassOk = true,
            defects = listOf(MirrorDefect("android.app.servertransaction.ClientTransaction", "getTransactionItems", 99, "NoSuchMethodException")),
        )
        assertFalse(report.healthy)
        assertTrue(report.describe(), report.describe().contains("getTransactionItems") && report.describe().contains("API 99"))
        assertFalse(EngineHealth.Report(37, bypassOk = false, defects = emptyList()).healthy)
    }
}
