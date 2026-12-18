/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.env

import java.io.File
import java.nio.file.Files

/**
 * Files belonging to one instance. Destructive operations require the caller to stop its guest
 * processes and serialize package mutations first. Never follows a guest-created symbolic link.
 * Shared APKs/libraries are deliberately outside this class's data and cache operations.
 * This prevents accidental cross-instance cleanup; it is not a same-UID security boundary.
 */
class InstanceStorage(private val env: VEnvironment, userId: Int, private val pkg: String) {
    private val tree = StorageTree(env.root)

    val dataRoots: List<File> = listOf(
        env.dataDir(userId, pkg), env.deDataDir(userId, pkg), env.externalDir(userId, pkg),
        env.mediaDir(userId, pkg), env.obbDir(userId, pkg),
    )
    val cacheRoots: List<File> = listOf(
        File(dataRoots[0], "cache"), File(dataRoots[0], "code_cache"),
        File(dataRoots[1], "cache"), File(dataRoots[1], "code_cache"),
        File(dataRoots[2], "cache"),
    )

    fun prepare() {
        for (dir in dataRoots) {
            tree.checked(dir)
            check(!Files.isSymbolicLink(dir.toPath())) { "linked instance directory: $dir" }
            Files.createDirectories(dir.toPath())
        }
    }

    /** Logical file bytes (not allocated disk blocks); links are neither followed nor counted. */
    fun dataBytes(): Long = dataRoots.sumOf(tree::bytes)
    fun cacheBytes(): Long = cacheRoots.sumOf(tree::bytes)

    /** Removes only documented cache directories; preferences, databases and files stay intact. */
    fun clearCache() = cacheRoots.forEach(tree::deleteTree)

    /** Idempotent after an interrupted cleanup; includes external files, media and OBB data. */
    fun clearData() = dataRoots.forEach(tree::deleteTree)

    /** Caller holds the package mutation lock and supplies the remaining registered instances. */
    fun reclaimCode(remainingInstances: Int) {
        require(remainingInstances >= 0)
        if (remainingInstances == 0) tree.deleteTree(env.appDir(pkg))
    }

}
