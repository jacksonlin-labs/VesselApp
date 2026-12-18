/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.env

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.UserManager

/**
 * Which side of the system space this process runs on (docs/09 §3, §4.3). Once the space exists the
 * one APK is installed twice: in the personal user it is the whole product, engine included; in the
 * work profile Vessel itself manages it is only that space's manager and must not start the engine.
 *
 * It lives in `vessel-core` rather than `vessel-profile` so the engine's own system-started entry
 * points (the `:core` broadcast receiver) can short-circuit without depending on the space module.
 * Public APIs only: `UserManager.isManagedProfile` (API 30) and `DevicePolicyManager.isProfileOwnerApp`.
 */
object RuntimeMode {

    enum class Mode {
        /** The personal user (or any non-profile user): the product as it has always been. */
        PERSONAL,

        /** A work profile whose profile owner is this package: the system space's manager side. */
        SPACE_OWNER,

        /** A work profile someone else manages (a company MDM installed Vessel there). */
        SPACE_FOREIGN,
    }

    @Volatile private var cached: Mode? = null

    /** The pure decision, kept apart from the system calls for the JVM test. */
    fun decide(managedProfile: Boolean, profileOwner: Boolean): Mode = when {
        !managedProfile -> Mode.PERSONAL
        profileOwner -> Mode.SPACE_OWNER
        else -> Mode.SPACE_FOREIGN
    }

    /**
     * This process's mode. PERSONAL and SPACE_OWNER cannot change for a process's lifetime and are
     * cached; SPACE_FOREIGN is re-read, since a profile mid-setup gains its owner after creation.
     */
    fun of(context: Context): Mode {
        cached?.let { return it }
        val users = context.getSystemService(UserManager::class.java)
        val managed = users?.isManagedProfile == true
        val owner = managed && context.getSystemService(DevicePolicyManager::class.java)?.isProfileOwnerApp(context.packageName) == true
        return decide(managed, owner).also { if (it != Mode.SPACE_FOREIGN) cached = it }
    }

    /**
     * Whether the in-process engine may start here. Only the space's manager side skips it;
     * SPACE_FOREIGN keeps today's behavior (docs/09 §16 decision 4, default until decided).
     */
    fun runsEngine(context: Context): Boolean = runsEngine(of(context))

    fun runsEngine(mode: Mode): Boolean = mode != Mode.SPACE_OWNER
}
