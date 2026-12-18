/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import android.content.pm.ApplicationInfo
import android.webkit.WebView
import io.github.jacksonlin_labs.vessel.client.bootstrap.GuestProcess
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore

/** Query-level privacy for phone apps; Vessel and its engine remain visible (docs/04 §2). */
object PhoneAppVisibility {
    const val PREF_KEY = "show_phone_apps"

    // Only accessed after VesselCore attaches. A running guest keeps its process's snapshot.
    internal val showPhoneApps: Boolean by lazy {
        VesselCore.hostContext.getSharedPreferences("product", 0).getBoolean(PREF_KEY, false)
    }

    private val webViewPackage: String? by lazy {
        runCatching { WebView.getCurrentWebViewPackage()?.packageName }.getOrNull()
    }

    fun hides(
        pkg: String,
        appFlags: Int,
        show: Boolean,
        inGuestProcess: Boolean,
        hostPackage: String,
        isGuest: Boolean,
        webViewPackage: String?,
    ): Boolean = !show && inGuestProcess && pkg != hostPackage && !isGuest &&
        pkg != webViewPackage && pkg != "android" &&
        (appFlags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0

    fun hidden(info: ApplicationInfo?): Boolean {
        if (info == null || !VesselCore.attached || GuestProcess.current == null) return false
        return hides(info.packageName, info.flags, showPhoneApps, true, VesselCore.hostPackageName,
            GuestPackages.find(info.packageName) != null, webViewPackage)
    }
}
