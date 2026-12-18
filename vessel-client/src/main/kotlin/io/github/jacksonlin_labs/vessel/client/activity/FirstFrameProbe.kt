/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.activity

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentCallbacks
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.Process
import java.io.File

/**
 * Engine-side observability for the app corpus (docs/05 §3, P2.8): reports how an arbitrary guest —
 * one that cannot be instrumented — behaves inside Vessel. A launcher asks for it by putting a report
 * path on the **stub** intent ([LaunchStash.EXTRA_FIRST_FRAME_REPORT]), never on the guest's intent;
 * the inbound hook then calls [watch].
 *
 *  - The report file is `resumed:<pkg>:<pid>:<activity>` on the app's first Activity `onResume` (the
 *    launched one or the one it forwarded to), or `crashed:<exception>` if the guest's main thread
 *    dies first — so failures arrive with a reason for triage.
 *  - `<report>.log` is a journal of what follows, one event per line — `resume <activity>`,
 *    `pause …`, `stop …`, `config night=<yes|no>`, `crash <exception>` — for the corpus's deeper
 *    checks: surviving a configuration change, going to the background and coming back.
 *  - Right after first frame, the probe posts one notification **from the guest's own context**
 *    (its channel, its own app icon), the path a guest's notifications take through the engine
 *    (identity, per-clone tag, icon remapping), and journals `notify ok` or `notify fail <reason>`.
 */
object FirstFrameProbe {

    private const val CHANNEL = "vessel.probe"
    private const val NOTIFICATION_ID = 0x7e55e1

    fun watch(application: Application, report: String) {
        val file = File(report)
        val journal = File("$report.log")
        fun log(line: String) = runCatching { journal.appendText("$line\n") }

        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            val reason = "${e.javaClass.name}: ${e.message}".take(500)
            if (!file.exists()) runCatching { file.writeText("crashed:$reason") }
            log("crash $reason")
            previous?.uncaughtException(t, e)
        }
        application.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                val night = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
                log("config night=${if (night) "yes" else "no"}")
            }

            @Deprecated("ComponentCallbacks") override fun onLowMemory() {}
        })
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private var first = true

            override fun onActivityResumed(activity: Activity) {
                log("resume ${activity.javaClass.name}")
                if (!first) return
                first = false
                // The app's first frame: the launched Activity, or whichever it forwarded to (a splash
                // that finishes in onCreate never resumes itself).
                runCatching { file.writeText("resumed:${activity.packageName}:${Process.myPid()}:${activity.javaClass.name}") }
                postNotification(application, ::log)
            }

            override fun onActivityPaused(activity: Activity) {
                log("pause ${activity.javaClass.name}")
            }

            override fun onActivityStopped(activity: Activity) {
                log("stop ${activity.javaClass.name}")
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /**
     * Post (and withdraw) one notification as the guest; journal `notify ok` once the system shows it.
     * Posting is asynchronous in the notification service, so it is looked for over a few seconds.
     */
    private fun postNotification(app: Application, log: (String) -> Unit) {
        val nm = app.getSystemService(NotificationManager::class.java)
        runCatching {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Vessel probe", NotificationManager.IMPORTANCE_LOW))
            val icon = app.applicationInfo.icon.takeIf { it != 0 }?.let { Icon.createWithResource(app.packageName, it) }
                ?: Icon.createWithResource(app, android.R.drawable.ic_dialog_info)
            nm.notify(NOTIFICATION_ID, Notification.Builder(app, CHANNEL).setSmallIcon(icon).setContentTitle("Vessel probe").build())
        }.onFailure { log("notify fail ${it.javaClass.simpleName}: ${it.message}".take(300)); return }
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        var tries = 0
        lateinit var check: Runnable
        check = Runnable {
            val shown = runCatching { nm.activeNotifications.any { it.id == NOTIFICATION_ID } }.getOrDefault(false)
            when {
                shown -> { log("notify ok"); runCatching { nm.cancel(NOTIFICATION_ID) } }
                ++tries >= 20 -> { log("notify fail not shown"); runCatching { nm.cancel(NOTIFICATION_ID) } }
                else -> main.postDelayed(check, 250)
            }
        }
        main.post(check)
    }
}
