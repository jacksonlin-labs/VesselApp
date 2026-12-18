/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.job.stub

import android.app.job.JobParameters
import android.app.job.JobService
import io.github.jacksonlin_labs.vessel.client.job.VJobScheduler

/**
 * The single host-declared stub `JobService` all guest jobs are multiplexed onto (docs/02 §5).
 * A guest's `JobInfo` is rewritten to target this service under a remapped global job id; when the
 * real `JobScheduler` fires the job here, it is dispatched to the guest's own `JobService`.
 */
class StubJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean = VJobScheduler.dispatchStartJob(params)
    override fun onStopJob(params: JobParameters): Boolean = VJobScheduler.dispatchStopJob(params)
}
