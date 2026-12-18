/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.activity

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle

/**
 * Gives a guest's tasks the guest's own label and icon in Recents (docs/02 §3). The system names a
 * task after its Activity's manifest entry — here the host stub, i.e. "Vessel" — so, as each guest
 * Activity is created, the engine sets the guest application's label and icon as the task
 * description. A guest's own later `setTaskDescription` keeps whatever it sets, with the guest label
 * and icon filled in where it leaves them unset ([fill]).
 */
object GuestTaskDescription {

    @Volatile private var guestLabel: String? = null
    @Volatile private var guestIcon: Bitmap? = null

    /**
     * A guest's own `setTaskDescription` (often just a colour) would drop the label and icon again;
     * the activity-client proxy passes it through here, which fills in what the guest left unset.
     */
    @Suppress("DEPRECATION")
    fun fill(description: ActivityManager.TaskDescription): ActivityManager.TaskDescription {
        val label = guestLabel ?: return description
        if (description.label != null) return description
        return ActivityManager.TaskDescription(label, guestIcon, description.primaryColor)
    }

    fun install(application: Application) {
        val info = application.applicationInfo
        val label = runCatching {
            info.nonLocalizedLabel?.toString() ?: application.resources.getString(info.labelRes)
        }.getOrDefault(info.packageName)
        // The guest's own resources (its LoadedApk), not a PackageManager lookup of a package the system lacks.
        val icon = runCatching { application.resources.getDrawable(info.icon, application.theme) }.getOrNull()?.let { d ->
            val size = (48 * application.resources.displayMetrics.density).toInt()
            Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { bmp ->
                d.setBounds(0, 0, size, size)
                d.draw(Canvas(bmp))
            }
        }
        // The Builder takes only a resource id for the icon, which would resolve against the host's
        // resources; the (label, Bitmap) form carries the guest's own icon.
        @Suppress("DEPRECATION")
        val description = ActivityManager.TaskDescription(label, icon)
        guestLabel = label
        guestIcon = icon
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                runCatching { activity.setTaskDescription(description) }
            }

            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}
