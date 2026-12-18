/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import android.app.ActivityManager
import android.content.Context
import android.os.Bundle
import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.process.ProcessKey
import io.github.jacksonlin_labs.vessel.core.process.StubProcessPool
import org.json.JSONObject
import java.io.File

/** Persisted ownership is accepted only for the same PID, start ticks and host slot name. */
internal class ProcessRecovery(private val context: Context, private val slots: SlotTable, private val packages: PackageTable) {
    val notificationIds = NotificationIds(File(context.filesDir, "vessel/system/notification-ids.tsv"))
    private val file = File(context.filesDir, "vessel/system/processes.json")
    private val state = read(file)
    private val recentFile = File(context.filesDir, "vessel/system/recent.json")
    private val recent = read(recentFile)

    /**
     * An unreadable file starts empty instead of failing :core at every start. Losing ownership is
     * safe: living guests then count as unknown, and no new process takes their slot (see [unknownSlots]).
     */
    private fun read(source: File): JSONObject =
        if (!source.exists()) JSONObject() else runCatching { JSONObject(source.readText()) }.getOrElse { JSONObject() }
    private val am get() = context.getSystemService(ActivityManager::class.java)
    private fun stamp(pid: Int): String? = runCatching {
        val stat = File("/proc/$pid/stat").readText()
        File("/proc/sys/kernel/random/boot_id").readText().trim() + ":" + stat.substringAfterLast(") ").split(" ")[19]
    }.getOrNull()
    private fun alive(slot: Int, row: JSONObject): Boolean = am.runningAppProcesses.orEmpty().any {
        it.pid == row.optInt("pid") && it.processName == "${context.packageName}:p$slot"
    } && row.optString("start").isNotEmpty() && stamp(row.optInt("pid")) == row.optString("start")
    init {
        for (slot in 0 until slots.size) {
            val row = state.optJSONObject(slot.toString()) ?: continue
            val vuid = row.getInt("vuid")
            if (packages.byVuid(vuid) == null) continue
            val key = ProcessKey(Vuid(vuid), row.getString("process"))
            if (alive(slot, row)) { slots.attach(slot, key); slots.setPinned(key, row.optBoolean("pinned")) }
            // Sticky assignments survive ordinary death, but never overwrite another living owner.
            val services = row.optJSONObject("services") ?: continue
            for (i in 0 until StubProcessPool.SERVICE_STUBS_PER_SLOT) {
                services.optString(i.toString()).takeIf { it.isNotEmpty() }?.let { slots.restoreServiceStub(slot, i, key, it) }
            }
        }
    }
    fun reap() {
        for (slot in 0 until slots.size) {
            val row = state.optJSONObject(slot.toString()) ?: continue
            val key = slots.identityOf(slot) ?: continue
            if (key.vuid.value == row.optInt("vuid") && key.processName == row.optString("process") && row.optInt("pid") > 0 && !alive(slot, row)) {
                slots.release(key)
                state.remove(slot.toString())
            }
        }
    }
    /**
     * Slots holding a living process the table does not own — a guest whose ownership was lost — that
     * a new process must not take over. A cached one is not counted: it runs nothing (typically an
     * empty process the system restarted for a crashed stub's binding), and taking it costs only what
     * the system would reclaim anyway; counting it would close the slot for as long as it lingers.
     */
    fun unknownSlots(): Set<Int> = am.runningAppProcesses.orEmpty().mapNotNullTo(HashSet()) {
        val slot = it.processName.removePrefix("${context.packageName}:p").toIntOrNull()
        slot?.takeIf { s -> it.importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED &&
            slots.identityOf(s) == null && !slots.wasRetired(s) }
    }
    /** The `:pN` slot of host process [pid], or null if it is not a stub process. */
    fun slotOfPid(pid: Int): Int? = am.runningAppProcesses.orEmpty().firstOrNull { it.pid == pid }
        ?.processName?.takeIf { it.startsWith("${context.packageName}:p") }?.removePrefix("${context.packageName}:p")?.toIntOrNull()
    fun reserved(slot: Int) { state.remove(slot.toString()); TableFile.write(file, listOf(state.toString())) }
    fun capture(slot: Int, pid: Int? = null) {
        val key = slots.identityOf(slot) ?: return
        val previous = state.optJSONObject(slot.toString())
        val actualPid = pid ?: previous?.takeIf { it.optInt("vuid") == key.vuid.value && it.optString("process") == key.processName }?.optInt("pid") ?: 0
        val services = JSONObject()
        for (i in 0 until StubProcessPool.SERVICE_STUBS_PER_SLOT) slots.serviceStubOf(slot, i)?.takeIf { it.first == key }?.let { services.put(i.toString(), it.second) }
        val row = JSONObject().put("vuid", key.vuid.value).put("process", key.processName).put("pid", actualPid)
            .put("start", stamp(actualPid).orEmpty()).put("pinned", slots.isPinned(key)).put("services", services)
        state.put(slot.toString(), row)
        TableFile.write(file, listOf(state.toString()))
    }
    fun attached(slot: Int, pid: Int) {
        check(am.runningAppProcesses.orEmpty().any { it.pid == pid && it.processName == "${context.packageName}:p$slot" }) { "process does not own this host slot" }
        check(stamp(pid) != null) { "cannot verify process lifetime" }
    }
    fun resumed(vuid: Int, pid: Int) {
        check(slots.slotsOf(vuid).any { state.optJSONObject(it.toString())?.let { r -> r.optInt("pid") == pid && alive(it, r) } == true })
        recent.put(vuid.toString(), System.currentTimeMillis())
        TableFile.write(recentFile, listOf(recent.toString()))
    }
    fun status(vuid: Int): Bundle {
        reap()
        return Bundle().apply {
            putBoolean("running", slots.slotsOf(vuid).any { slot -> state.optJSONObject(slot.toString())?.let { alive(slot, it) } == true })
            putLong("lastUsed", recent.optLong(vuid.toString()))
        }
    }
}
