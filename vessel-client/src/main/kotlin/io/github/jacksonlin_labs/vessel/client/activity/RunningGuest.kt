/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.activity

import android.content.pm.ActivityInfo
import java.util.concurrent.ConcurrentHashMap

/**
 * The guest(s) running in *this* `:pN` process, as the inbound hook last restored them (docs/02 §3).
 * [GuestRegistry] is the launcher's view; a guest process never sees it. When guest code launches
 * one of its **own** Activities (a splash forwarding to its main screen — the commonest launch
 * there is), the outbound interceptor finds the guest here and routes the launch back onto this
 * process's own stub slot, cloning the running Activity's info for the target class.
 */
object RunningGuest {

    data class Entry(val vuid: Int, val template: ActivityInfo, val activityThemes: Map<String, Int>)

    private val byPackage = ConcurrentHashMap<String, Entry>()

    fun record(launch: LaunchRecord) {
        byPackage[launch.activityInfo.packageName] = Entry(launch.vuid, launch.activityInfo, launch.activityThemes)
    }

    fun find(packageName: String): Entry? = byPackage[packageName]

    /** The guest Activity class last resumed in this process: the one that normally starts the next. */
    @Volatile var resumedClass: String? = null

    /** The [ActivityInfo] for [className] in the same running guest: the template, re-pointed and re-themed. */
    fun activityInfoFor(entry: Entry, className: String): ActivityInfo = ActivityInfo(entry.template).apply {
        name = className
        theme = entry.activityThemes[className] ?: 0
        launchMode = ActivityInfo.LAUNCH_MULTIPLE
    }
}
