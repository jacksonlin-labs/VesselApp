/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import android.content.Context
import android.os.Process
import io.github.jacksonlin_labs.vessel.core.ipc.IVesselSystem
import io.github.jacksonlin_labs.vessel.core.ipc.ServiceRegistry
import io.github.jacksonlin_labs.vessel.core.process.StubProcessPool
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import java.io.File

/** The "system" V-service: server diagnostics/liveness (docs/01 §4). */
internal class VSystemService : IVesselSystem.Stub() {
    override fun serverPid(): Int = Process.myPid()
}

/**
 * Starts the virtual system services in the `:core` process and registers their binders in
 * [ServiceRegistry], from which [io.github.jacksonlin_labs.vessel.core.ipc.BinderProvider]
 * serves them to clients. Called once from the host `Application` when it finds itself in the
 * server process (docs/01 §2, docs/02 §1).
 *
 * The server owns the state every process must agree on (docs/01 §4): the installed-guest set and
 * vuids ("package"), the `:pN` slot table ("activity") and the global job-id table ("job"),
 * persisted under `<filesDir>/vessel/system` so a server restart is transparent — and the
 * [BroadcastRouter] that delivers system and synthesized broadcasts to guests.
 */
object VServerBootstrap {

    const val SERVICE_SYSTEM = "system"

    /** All eight declared stub slots are active, well under the phantom-process cap of 32. */
    val slotCount: Int = StubProcessPool.DECLARED_SLOTS

    @Volatile
    var started = false
        private set

    fun start(context: Context) {
        if (started) return
        synchronized(this) {
            if (started) return
            val root = File(context.filesDir, "vessel")
            val system = File(root, "system")
            val packages = PackageTable(system, root)
            val lifecycleLock = Any()
            val slots = SlotTable(slotCount)
            val recovery = ProcessRecovery(context, slots, packages)
            val jobs = JobTable(system)
            val creation = InstanceCreation(packages, io.github.jacksonlin_labs.vessel.core.env.VEnvironment(root),
                io.github.jacksonlin_labs.vessel.pm.install.ArscApkParser(),
                io.github.jacksonlin_labs.vessel.pm.install.DeviceProfile(android.os.Build.VERSION.SDK_INT,
                    android.os.Build.SUPPORTED_ABIS.toList(), android.os.Build.SUPPORTED_32_BIT_ABIS.isNotEmpty(),
                    (android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE) / 1024).toInt()))
            creation.recover()
            val runtime = GuestRuntimeRemoval(context, slots, jobs)
            val legacy = LegacyWebViews(context.dataDir, packages, File(system, "legacy-webviews.tsv"),
                io.github.jacksonlin_labs.vessel.pm.install.ArscApkParser())
            val updates = PackageUpdate(packages, io.github.jacksonlin_labs.vessel.core.env.VEnvironment(root),
                io.github.jacksonlin_labs.vessel.pm.install.ArscApkParser(),
                io.github.jacksonlin_labs.vessel.pm.install.DeviceProfile(android.os.Build.VERSION.SDK_INT,
                    android.os.Build.SUPPORTED_ABIS.toList(), android.os.Build.SUPPORTED_32_BIT_ABIS.isNotEmpty(),
                    (android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE) / 1024).toInt()), runtime::stop, legacy::remember)
            updates.recover()
            val maintenance = InstanceMaintenance(packages, File(system, "maintenance.tsv"), runtime::stop, legacy::clear)
            val net = io.github.jacksonlin_labs.vessel.server.net.VNetService(context,
                io.github.jacksonlin_labs.vessel.server.net.NetTable(system)) { vuid -> packages.byVuid(vuid)?.available == true }
            val removal = InstanceRemoval(packages, runtime::ownsRoot) { record -> runtime.stop(record); legacy.clear(record); net.instanceRemoved(record.vuid) }
            ServiceRegistry.register(SERVICE_SYSTEM, VSystemService())
            ServiceRegistry.register(VesselServer.SERVICE_PACKAGE, VPackageService(packages, lifecycleLock, removal, creation, maintenance, context, legacy, updates))
            ServiceRegistry.register(VesselServer.SERVICE_ACTIVITY, VActivityService(slots, packages, lifecycleLock, recovery, OnScreenSlots(context)::current))
            ServiceRegistry.register(VesselServer.SERVICE_JOB, VJobService(jobs, packages, lifecycleLock))
            ServiceRegistry.register(VesselServer.SERVICE_NET, net)
            started = true
            // System broadcasts to guests' static receivers + synthesized package broadcasts (docs/02 §5).
            BroadcastRouter.start(context, packages)
        }
    }
}
