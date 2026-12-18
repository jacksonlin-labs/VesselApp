/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.app.job.JobInfo
import android.content.ComponentName
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.client.job.VJobScheduler
import io.github.jacksonlin_labs.vessel.compat.mirror.JobInfoMirror
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * P1.2 job multiplexer (docs/02 §5): a guest `JobInfo` is remapped over [JobIdRemapper] onto the
 * single host stub `JobService` under a global job id, so guests' jobs do not collide in the host's
 * real `JobScheduler` namespace. Tested deterministically at the remap step (no dependence on the
 * real scheduler actually firing the job, which is timing-dependent); the `IJobScheduler` interceptor
 * installed by Vessel calls this same [VJobScheduler.remap] on a guest `schedule`.
 */
@RunWith(AndroidJUnit4::class)
class JobSchedulerTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun schedule_remaps_a_guest_job_onto_the_stub_service() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext) // sets host package + installs the job interceptor

        val guestService = ComponentName(GuestTestSupport.GUEST_PACKAGE, "${GuestTestSupport.GUEST_PACKAGE}.GuestJobService")
        val jobInfo = JobInfo.Builder(7, guestService).setMinimumLatency(60_000).build()

        val global = VJobScheduler.remap(jobInfo)

        // The JobInfo is rewritten onto the host stub JobService under the global id.
        assertEquals(global, JobInfoMirror.jobId.get(jobInfo))
        val rewritten = JobInfoMirror.service.get(jobInfo)
        assertEquals(targetContext.packageName, rewritten.packageName)
        assertEquals(VJobScheduler.STUB_JOB_SERVICE, rewritten.className)

        // The fired global id maps back to the guest's own JobService for dispatch.
        assertEquals(guestService, VJobScheduler.guestServiceFor(global))
    }
}
