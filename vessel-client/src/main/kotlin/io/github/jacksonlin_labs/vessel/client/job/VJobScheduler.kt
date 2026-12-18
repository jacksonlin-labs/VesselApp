/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.job

import android.app.AppComponentFactory
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.ComponentName
import android.os.Binder
import android.os.IInterface
import io.github.jacksonlin_labs.vessel.client.activity.RunningGuest
import io.github.jacksonlin_labs.vessel.client.app.VClient
import io.github.jacksonlin_labs.vessel.client.bootstrap.GuestProcess
import io.github.jacksonlin_labs.vessel.compat.mirror.IJobSchedulerMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IJobSchedulerStubMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.JobInfoMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.JobParametersMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ServiceManagerMirror
import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.job.JobIdRemapper
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap

/**
 * The job half of the component multiplexer (docs/02 §5). Guest jobs, which the real system cannot
 * run against the guest's own `JobService`, are routed through one host stub `JobService` under a
 * global job-id table ([JobIdRemapper]):
 *
 *  - **Outbound:** the `IJobScheduler` client is proxied (via `ServiceManager.sCache` — a different
 *    seam than the AM/ATM singletons, since `IJobScheduler` has no process-wide singleton) so a
 *    guest `schedule` remaps the job id to a global one and rewrites `JobInfo.service` onto the
 *    stub `JobService` before forwarding to the real scheduler.
 *  - **Inbound:** when the real scheduler fires the job on the stub service, the global id is mapped
 *    back to the guest job and dispatched to the guest's own `JobService`.
 *
 * The global table is the `:core` server's, keyed by each guest's own vuid (docs/01 §4). The full
 * `JobService` lifecycle (binding, `jobFinished`, reschedule) is the dispatch's remaining work.
 */
object VJobScheduler {

    /** The stub JobService all guest jobs are rewritten onto (kept in lockstep with the manifest). */
    const val STUB_JOB_SERVICE = "io.github.jacksonlin_labs.vessel.client.job.stub.StubJobService"

    private const val IJOBSCHEDULER = "android.app.job.IJobScheduler"
    private val SCHEDULE_METHODS = setOf("schedule", "enqueue", "scheduleAsPackage")

    private val remapper = JobIdRemapper()
    private val targets = ConcurrentHashMap<Int, ComponentName>() // global id -> guest JobService

    @Volatile private var installed = false
    private lateinit var hostPackage: String

    /** Install the `IJobScheduler` interceptor via the ServiceManager binder cache. Idempotent. */
    fun install(hostPackage: String) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            val realBinder = ServiceManagerMirror.getService("jobscheduler") ?: return
            val realScheduler = IJobSchedulerStubMirror.asInterface(realBinder) ?: return
            val ifaceClass = IJobSchedulerMirror.type
            val proxyScheduler = Proxy.newProxyInstance(
                ifaceClass.classLoader,
                arrayOf(ifaceClass),
                ScheduleHandler(realScheduler),
            )
            // A Binder whose queryLocalInterface returns our proxy: IJobScheduler.Stub.asInterface
            // then hands our proxy to every JobScheduler manager created in this process.
            val fakeBinder = object : Binder() {}
            fakeBinder.attachInterface(proxyScheduler as IInterface, IJOBSCHEDULER)
            ServiceManagerMirror.sCache.get()["jobscheduler"] = fakeBinder

            this.hostPackage = hostPackage
            installed = true
        }
    }

    /**
     * Remap a guest [jobInfo] in place: allocate a global id for its job id, record its guest
     * `JobService`, and rewrite the `JobInfo` onto the stub service under the global id. Returns the
     * global id. (The vuid is the process's single guest — Phase-1 scope.)
     */
    fun remap(jobInfo: Any): Int {
        val guestService = JobInfoMirror.service.get(jobInfo)
        val guestJobId = JobInfoMirror.jobId.get(jobInfo)
        // The guest's own vuid (this :pN's running guest), so two guests' job ids never collide.
        val vuid = RunningGuest.find(guestService.packageName)?.vuid
            ?: GuestProcess.current?.first
            ?: Vuid.FIRST_VUID
        val global = globalId(vuid, guestJobId, guestService)
        targets[global] = guestService
        JobInfoMirror.jobId.set(jobInfo, global)
        JobInfoMirror.service.set(jobInfo, ComponentName(hostPackage, STUB_JOB_SERVICE))
        return global
    }

    /**
     * The global id from the `:core` server's persisted table (docs/02 §5), so the id is unique across
     * every guest and process in the host's single real scheduler namespace; a process-local table
     * only when the server is unreachable (it then cannot be routed after a restart).
     */
    private fun globalId(vuid: Int, guestJobId: Int, guestService: ComponentName): Int =
        if (VesselServer.isInitialized) {
            runCatching { VesselServer.jobs { it.toGlobal(vuid, guestJobId, guestService.packageName, guestService.className) } }
                .getOrElse { remapper.toGlobal(Vuid(vuid), guestJobId) }
        } else {
            remapper.toGlobal(Vuid(vuid), guestJobId)
        }

    /** The guest `JobService` a fired global job belongs to, or null. */
    fun guestServiceFor(globalId: Int): ComponentName? = targets[globalId]

    /** Dispatch a fired stub job to the guest's own `JobService`, with its id mapped back (best-effort). */
    fun dispatchStartJob(params: JobParameters): Boolean {
        val global = params.jobId
        val entry = serverEntry(global)
        val guestService = targets[global] ?: entry?.let { ComponentName(it.getString("package")!!, it.getString("service")!!) } ?: return false
        (entry?.getInt("jobId") ?: remapper.fromGlobal(global)?.guestJobId)?.let { guestId ->
            runCatching { JobParametersMirror.jobId.set(params, guestId) }
        }
        val classLoader = VClient.application(guestService.packageName)?.classLoader ?: return false
        return runCatching {
            // The framework's own public instantiation path (default AppComponentFactory).
            val job = AppComponentFactory().instantiateService(classLoader, guestService.className, null) as JobService
            job.onStartJob(params)
        }.getOrDefault(false)
    }

    fun dispatchStopJob(params: JobParameters): Boolean = false

    private fun serverEntry(global: Int): android.os.Bundle? =
        if (VesselServer.isInitialized) runCatching { VesselServer.jobs { it.fromGlobal(global) } }.getOrNull() else null

    /** Rewrites a guest `schedule`/`enqueue`'s `JobInfo` argument, then forwards to the real scheduler. */
    private class ScheduleHandler(private val target: Any) : InvocationHandler {
        override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
            val a = args ?: EMPTY
            if (method.name in SCHEDULE_METHODS) {
                a.firstOrNull { it != null && JobInfoMirror.type.isInstance(it) }?.let { remap(it) }
            }
            return try {
                method.invoke(target, *a)
            } catch (e: InvocationTargetException) {
                throw e.cause ?: e
            }
        }

        private companion object {
            val EMPTY = emptyArray<Any?>()
        }
    }
}
