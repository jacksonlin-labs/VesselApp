/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import io.github.jacksonlin_labs.vessel.compat.mirror.LibcoreMirror
import io.github.jacksonlin_labs.vessel.core.env.InstanceStorage
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import io.github.jacksonlin_labs.vessel.nativebridge.NativeBridge
import java.io.File

/** Installed before providers, Application constructors or guest JNI libraries can touch files. */
internal object GuestFileAccess {
    private var identity: Int? = null
    @Synchronized fun install(record: GuestRecord) {
        identity?.let { check(it == record.vuid) { "file routing identity cannot change" }; return }
        val env = record.env
        InstanceStorage(env, record.userId, record.packageName).prepare()
        for (leaf in listOf("files", "cache")) {
            check(File(env.externalDir(record.userId, record.packageName), leaf).let { it.mkdirs() || it.isDirectory })
        }
        val rules = env.redirectRules(record.userId, record.packageName)
        NativeBridge.installRedirects(rules.map { it.guestPrefix }.toTypedArray(), rules.map { it.hostDir.path }.toTypedArray())
        LibcoreMirror.redirectPaths { path -> env.redirect(path, rules)?.path ?: path }
        identity = record.vuid
    }
}
