/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.server

import android.os.Bundle
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import java.io.File

/**
 * One installed guest as the server's package set holds it (docs/01 §4, §6 step 9): a package clone
 * identified by its [vuid], with what any process needs to run it — where its APKs and data live
 * ([envRoot], the [VEnvironment] root; [userId], the clone index), its APKs ([apkPath] and the
 * split APKs, parallel lists sorted by split name), and the native ABI it runs as.
 *
 * Crosses the binder as a [Bundle] ([toBundle]/[fromBundle]) and persists as one tab-separated
 * line ([toLine]/[fromLine], framework-free and JVM-tested).
 */
data class GuestRecord(
    val vuid: Int,
    val key: String,
    val packageName: String,
    val userId: Int,
    val abi: String?,
    val envRoot: String,
    val apkPath: String,
    val splitNames: List<String> = emptyList(),
    val splitPaths: List<String> = emptyList(),
    /** Durable deletion intent: a failed/interrupted cleanup stays visible and cannot launch. */
    val pendingDeletion: Boolean = false,
    val badge: Int = if (userId == 0) 1 else 2,
    val displayName: String = "",
    val favorite: Boolean = false,
    val maintenance: String? = null,
    val maintenanceId: String? = null,
    val codeRevision: String? = null,
) {
    init {
        require(maintenance in listOf(null, "stop", "cache", "reset", "update")) { "invalid maintenance operation" }
        require((maintenance == null) == (maintenanceId == null)) { "missing maintenance identity" }
        codeRevision?.let { require(java.util.UUID.fromString(it).toString() == it) }
        maintenanceId?.let { require(java.util.UUID.fromString(it).toString() == it) }
        require(badge in 1..2 && displayName.length <= 64 && displayName.none { it.isISOControl() }) { "invalid instance label" }
        require(splitNames.size == splitPaths.size) { "split names/paths must be parallel" }
        require(vuid >= 10000 && userId >= 0) { "invalid instance identity" }
        require(key.isNotBlank() && File(envRoot).isAbsolute && File(apkPath).isAbsolute) { "invalid record paths or key" }
        env.dataDir(userId, packageName) // validate components before they reach file operations
        require((listOf(key, packageName, abi ?: "", envRoot, apkPath) + splitNames + splitPaths)
            .all { value -> value.none { it == '\t' || it == '\n' || it == '\r' || it == '\u001f' || it == '\u0000' } }) {
            "invalid record delimiter"
        }
    }

    val available: Boolean get() = !pendingDeletion && maintenance == null

    val env: VEnvironment get() = VEnvironment(File(envRoot))

    fun toBundle(): Bundle = Bundle().apply {
        putInt(K_VUID, vuid)
        putString(K_KEY, key)
        putString(K_PACKAGE, packageName)
        putInt(K_USER, userId)
        putString(K_ABI, abi)
        putString(K_ROOT, envRoot)
        putString(K_APK, apkPath)
        putStringArray(K_SPLIT_NAMES, splitNames.toTypedArray())
        putStringArray(K_SPLIT_PATHS, splitPaths.toTypedArray())
        putBoolean(K_DELETING, pendingDeletion)
        putInt("badge", badge)
        putString("displayName", displayName)
        putBoolean("favorite", favorite)
        putString("maintenance", maintenance)
        putString("maintenanceId", maintenanceId)
        putString("codeRevision", codeRevision)
    }

    /** `vuid \t key \t package \t userId \t abi|- \t envRoot \t apk \t splitName␟… \t splitPath␟…` */
    fun toLine(): String = listOf(
        vuid.toString(), key, packageName, userId.toString(), abi ?: "-", envRoot, apkPath,
        splitNames.joinToString(LIST_SEP), splitPaths.joinToString(LIST_SEP),
        if (pendingDeletion) "deleting" else "ready",
        badge.toString(), displayName, favorite.toString(), maintenance ?: "-", maintenanceId ?: "-", codeRevision ?: "-",
    ).joinToString("\t")

    companion object {
        private const val K_VUID = "vuid"
        private const val K_KEY = "key"
        private const val K_PACKAGE = "package"
        private const val K_USER = "user"
        private const val K_ABI = "abi"
        private const val K_ROOT = "root"
        private const val K_APK = "apk"
        private const val K_SPLIT_NAMES = "splitNames"
        private const val K_SPLIT_PATHS = "splitPaths"
        private const val LIST_SEP = "\u001f"
        private const val K_DELETING = "deleting"

        fun fromBundle(b: Bundle): GuestRecord = GuestRecord(
            vuid = b.getInt(K_VUID),
            key = b.getString(K_KEY)!!,
            packageName = b.getString(K_PACKAGE)!!,
            userId = b.getInt(K_USER),
            abi = b.getString(K_ABI),
            envRoot = b.getString(K_ROOT)!!,
            apkPath = b.getString(K_APK)!!,
            splitNames = b.getStringArray(K_SPLIT_NAMES)?.toList().orEmpty(),
            splitPaths = b.getStringArray(K_SPLIT_PATHS)?.toList().orEmpty(),
            pendingDeletion = b.getBoolean(K_DELETING),
            badge = b.getInt("badge", if (b.getInt(K_USER) == 0) 1 else 2),
            displayName = b.getString("displayName").orEmpty(),
            favorite = b.getBoolean("favorite"),
            maintenance = b.getString("maintenance"),
            maintenanceId = b.getString("maintenanceId"),
            codeRevision = b.getString("codeRevision"),
        )

        /** Parse a [toLine] line, or null if it is malformed. */
        fun fromLine(line: String): GuestRecord? = runCatching {
            val f = line.split('\t')
            require(f.getOrNull(9) in listOf(null, "ready", "deleting")) { "unknown lifecycle state" }
            fun list(i: Int) = f.getOrNull(i)?.takeIf { it.isNotEmpty() }?.split(LIST_SEP).orEmpty()
            GuestRecord(
                vuid = f[0].toInt(), key = f[1], packageName = f[2], userId = f[3].toInt(),
                abi = f[4].takeIf { it != "-" }, envRoot = f[5], apkPath = f[6],
                splitNames = list(7), splitPaths = list(8),
                pendingDeletion = f.getOrNull(9) == "deleting",
                badge = f.getOrNull(10)?.toInt() ?: if (f[3] == "0") 1 else 2,
                displayName = f.getOrNull(11).orEmpty(),
                favorite = f.getOrNull(12)?.toBooleanStrict() ?: false,
                maintenance = f.getOrNull(13)?.takeIf { it != "-" },
                maintenanceId = f.getOrNull(14)?.takeIf { it != "-" },
                codeRevision = f.getOrNull(15)?.takeIf { it != "-" },
            )
        }.getOrNull()
    }
}
