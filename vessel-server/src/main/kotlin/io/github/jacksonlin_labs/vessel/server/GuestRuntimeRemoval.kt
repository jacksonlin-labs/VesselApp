/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import android.app.ActivityManager
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.Context
import android.content.Intent
import io.github.jacksonlin_labs.vessel.core.process.SlotProcesses
import io.github.jacksonlin_labs.vessel.core.env.WebViewStorage
import io.github.jacksonlin_labs.vessel.core.process.StubProcessPool
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import java.io.File

/** Runtime half of deletion, called while the server's lifecycle lock excludes new admissions. */
internal class GuestRuntimeRemoval(private val context: Context, private val slots: SlotTable, private val jobs: JobTable) {
    fun ownsRoot(record: GuestRecord): Boolean = record.env.root.canonicalFile == File(context.filesDir, "vessel").canonicalFile

    fun stop(record: GuestRecord) {
        check(ownsRoot(record)) { "cannot remove a foreign storage root" }
        val am = checkNotNull(context.getSystemService(ActivityManager::class.java))
        // After a :core restart a live guest may not yet have reattached. Do not guess its owner
        // or delete underneath it. Retain the pending operation until that process is known/gone.
        val running = checkNotNull(am.runningAppProcesses) { "cannot inspect guest processes" }
        for (process in running) {
            val slot = process.processName.removePrefix("${context.packageName}:p").toIntOrNull() ?: continue
            if (slots.identityOf(slot) == null && slots.wasRetired(slot)) {
                // Android can finish starting a process after its pending launch was cancelled.
                // No acquisition has reused this confirmed-stopped slot, so it has no live owner.
                check(SlotProcesses.kill(context, slot)) { "迟到的空进程尚未退出，请重试" }
            } else check(slots.identityOf(slot) != null) { "guest process ownership is recovering; retry removal" }
        }
        val ownedSlots = slots.slotsOf(record.vuid)
        am.appTasks.filter { task ->
            task.taskInfo?.baseIntent?.data?.let { it.scheme == "vessel-guest" && it.authority == record.vuid.toString() } == true
        }.forEach { it.finishAndRemoveTask() }

        for (slot in ownedSlots) {
            for (index in 0 until StubProcessPool.SERVICE_STUBS_PER_SLOT) {
                context.stopService(Intent().setClassName(context.packageName,
                    "io.github.jacksonlin_labs.vessel.client.service.stub.StubService\$P${slot}S$index"))
            }
            check(SlotProcesses.kill(context, slot)) { "guest process did not stop; data retained" }
        }
        slots.forgetGuest(record.vuid, ownedSlots)
        val scheduler = checkNotNull(context.getSystemService(JobScheduler::class.java))
        jobs.globalIds(record.vuid).forEach(scheduler::cancel)
        jobs.forgetAll(record.vuid)
        val notifications = checkNotNull(context.getSystemService(NotificationManager::class.java))
        val ids = NotificationIds(File(context.filesDir, "vessel/system/notification-ids.tsv"))
        notifications.activeNotifications.filter { ids.local(record.vuid, it.id) != null || it.tag?.startsWith("vessel.v${record.vuid}:") == true }
            .forEach { notifications.cancel(it.tag, it.id) }
    }

    fun clearWebView(record: GuestRecord) {
        WebViewStorage(context.dataDir, record.env.dataDir(record.userId, record.packageName).absolutePath).clear()
    }
}
