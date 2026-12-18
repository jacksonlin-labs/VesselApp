/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import android.app.Notification
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Log
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.compat.mirror.NotificationMirror

/**
 * Makes a guest-built [Notification] renderable by the real SystemUI (docs/02 §9). The guest builds
 * it with its own context, so its icons are `Icon(RESOURCE, pkg=<guest>)` and its builder
 * `ApplicationInfo` extra names the guest — a package the real system has never installed, so
 * SystemUI fails to inflate it and the platform crashes the posting process
 * (`BadForegroundServiceNotificationException` for an FGS notification). Remapped in place before
 * the notification leaves the process:
 *
 *  - a framework resource icon (`0x01……`) is re-addressed to `android`;
 *  - a guest resource icon is rendered from the guest's own resources into a bitmap icon;
 *  - the builder `ApplicationInfo` becomes the host's (the package that actually posts it).
 *
 * `RemoteViews` (custom layouts) still name the guest and are a later slice.
 */
object NotificationRemapper {

    private const val TAG = "VesselNotification"
    private const val FRAMEWORK_PACKAGE_ID = 0x01

    fun remap(n: Notification) {
        runCatching {
            NotificationMirror.mSmallIcon.get(n)?.let(::remapIcon)?.let { NotificationMirror.mSmallIcon.set(n, it) }
            NotificationMirror.mLargeIcon.get(n)?.let(::remapIcon)?.let { NotificationMirror.mLargeIcon.set(n, it) }
            remapBuilderAppInfo(n)
        }.onFailure { Log.w(TAG, "could not remap a guest notification", it) }
    }

    /** A host-loadable replacement for [icon], or null if it does not name a guest package. */
    private fun remapIcon(icon: Icon): Icon? {
        if (icon.type != Icon.TYPE_RESOURCE) return null
        val pkg = icon.resPackage ?: return null
        if (GuestPackages.find(pkg) == null) return null
        val id = icon.resId
        if (id ushr 24 == FRAMEWORK_PACKAGE_ID) return Icon.createWithResource("android", id)
        val resources = VClient.application(pkg)?.resources
            ?: return Icon.createWithResource("android", android.R.drawable.sym_def_app_icon)
        val drawable = resources.getDrawable(id, null)
        val w = drawable.intrinsicWidth.takeIf { it > 0 } ?: DEFAULT_PX
        val h = drawable.intrinsicHeight.takeIf { it > 0 } ?: DEFAULT_PX
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, w, h)
        drawable.draw(Canvas(bitmap))
        return Icon.createWithBitmap(bitmap)
    }

    private fun remapBuilderAppInfo(n: Notification) {
        val extras = n.extras ?: return
        val key = NotificationMirror.extraBuilderApplicationInfo.get() ?: return
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras.getParcelable(key, ApplicationInfo::class.java)
        } else {
            @Suppress("DEPRECATION")
            extras.getParcelable(key)
        } ?: return
        if (GuestPackages.find(info.packageName) == null || !VesselCore.attached) return
        extras.putParcelable(key, VesselCore.hostContext.applicationInfo)
    }

    private const val DEFAULT_PX = 96
}
