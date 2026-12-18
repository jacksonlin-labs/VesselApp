/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import android.util.Log
import io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import io.github.jacksonlin_labs.vessel.pm.install.ApkSet
import io.github.jacksonlin_labs.vessel.pm.install.ArscApkParser
import io.github.jacksonlin_labs.vessel.pm.install.ParsedApk
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Bridges the server's package set ([GuestRecord], docs/01 §4) and what a process needs to run a
 * guest ([GuestRegistry.Ref]: vuid, [GuestAppSpec], environment, clone index). A process that did
 * not install or launch a guest itself — a `:pN` woken for a broadcast or a job, a guest's second
 * process — learns how to run it from here.
 */
object GuestRecords {

    private val specs = ConcurrentHashMap<String, GuestAppSpec>() // apkPath → parsed spec

    /** The server record describing [ref]. */
    fun recordOf(ref: GuestRegistry.Ref): GuestRecord = GuestRecord(
        vuid = ref.vuid.value,
        key = Vuid.key(ref.spec.packageName, ref.spec.sharedUserId, ref.userId),
        packageName = ref.spec.packageName,
        userId = ref.userId,
        abi = ref.spec.nativeLibraryAbi,
        envRoot = ref.env.root.absolutePath,
        apkPath = ref.spec.apkPath,
        splitNames = ref.spec.splitNames,
        splitPaths = ref.spec.splitApkPaths,
        codeRevision = ref.spec.codeRevision,
    )

    /** Publish [ref] to the server's package set (best effort: a failure is logged, not thrown). */
    fun publish(ref: GuestRegistry.Ref) {
        if (!VesselServer.isInitialized) return
        runCatching { VesselServer.packages { it.putPackage(recordOf(ref).toBundle()) } }
            .onFailure { Log.w(TAG, "publishing ${ref.spec.packageName} to the server failed", it) }
    }

    /** The server's record for [vuid], or null. */
    fun byVuid(vuid: Int): GuestRecord? = server { packages -> packages.getByVuid(vuid)?.let(GuestRecord::fromBundle) }

    /** The server's first record (clone 0 first) of [packageName], or null. */
    fun byPackage(packageName: String): GuestRecord? =
        server { packages -> packages.getByPackage(packageName).map(GuestRecord::fromBundle).filter { it.available }.minByOrNull { it.userId } }

    /** How to run [record] in this process: its spec (parsed from its installed APKs, cached), env and clone index. */
    fun refOf(record: GuestRecord): GuestRegistry.Ref? {
        if (!record.available) return null
        val cacheKey = record.apkPath + ":" + record.codeRevision
        val spec = specs[cacheKey] ?: runCatching {
            val parser = ArscApkParser()
            val set = ApkSet(
                ParsedApk(File(record.apkPath), parser.parse(File(record.apkPath))),
                record.splitPaths.map { ParsedApk(File(it), parser.parse(File(it))) },
            )
            GuestAppSpec.from(set.pkg, record.apkPath, record.abi, record.splitPaths).copy(codeRevision = record.codeRevision)
        }.onFailure { Log.w(TAG, "cannot read ${record.apkPath}", it) }.getOrNull()?.also { specs[cacheKey] = it }
        spec ?: return null
        return GuestRegistry.Ref(Vuid(record.vuid), spec, VEnvironment(File(record.envRoot)), record.userId)
    }

    private fun <T> server(call: (io.github.jacksonlin_labs.vessel.core.ipc.IVPackageService) -> T?): T? {
        if (!VesselServer.isInitialized) return null
        return runCatching { VesselServer.packages(call) }.onFailure { Log.w(TAG, "server query failed", it) }.getOrNull()
    }

    private const val TAG = "VesselGuestRecords"
}
