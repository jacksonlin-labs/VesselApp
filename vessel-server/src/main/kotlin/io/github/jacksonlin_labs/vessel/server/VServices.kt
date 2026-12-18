/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import android.os.Bundle
import android.os.IBinder
import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.ipc.IVActivityService
import io.github.jacksonlin_labs.vessel.core.ipc.IVJobService
import io.github.jacksonlin_labs.vessel.core.ipc.IVPackageService
import io.github.jacksonlin_labs.vessel.core.process.ProcessKey
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord

/** The "package" V-service over [PackageTable] (docs/01 §4). */
internal class VPackageService(
    private val table: PackageTable,
    private val lifecycleLock: Any,
    private val removal: InstanceRemoval,
    private val creation: InstanceCreation,
    private val maintenance: InstanceMaintenance,
    private val context: android.content.Context,
    private val legacy: LegacyWebViews,
    private val updates: PackageUpdate,
) : IVPackageService.Stub() {
    override fun migrateLegacyWebView(vuid: Int, processName: String): Unit = synchronized(lifecycleLock) {
        val r = checkNotNull(table.byVuid(vuid)); check(r.available)
        legacy.migrate(r, processName)
    }
    override fun previewUpdate(packageName: String, apkPaths: List<String>): Bundle = synchronized(lifecycleLock) {
        creation.recover()
        val review = updates.preview(packageName, apkPaths.map(::javaFile))
        Bundle().apply {
            putString("old", review.oldVersion); putString("new", review.newVersion)
            putString("signatures", review.signatures.sorted().joinToString("\n")); putString("token", review.token)
            putStringArrayList("names", ArrayList(review.instances.map { it.displayName }))
            putIntArray("badges", review.instances.map { it.badge }.toIntArray())
            putString("instances", review.instances.joinToString("、") { (it.displayName.ifBlank { "副本" }) + " ${it.badge}" })
        }
    }
    override fun updatePackage(packageName: String, apkPaths: List<String>, requestId: String, expected: String): Bundle = synchronized(lifecycleLock) {
        creation.recover()
        val record = updates.update(packageName, apkPaths.map(::javaFile), requestId, expected)
        if (BroadcastRouter.started) BroadcastRouter.refresh()
        record.toBundle()
    }
    private fun javaFile(path: String) = java.io.File(path)
    override fun allocateVuid(key: String): Int = table.allocateVuid(key)
    override fun installPackage(apkPaths: List<String>): Bundle = synchronized(lifecycleLock) {
        updates.recover()
        val previous = table.list().map { it.vuid }.toSet()
        val record = creation.install(apkPaths.map { java.io.File(it) })
        if (BroadcastRouter.started) BroadcastRouter.packageInstalled(record, record.vuid in previous)
        record.toBundle()
    }
    override fun addInstance(apkPaths: List<String>, requestId: String, displayName: String): Bundle = synchronized(lifecycleLock) {
        updates.recover()
        val record = creation.add(apkPaths.map { java.io.File(it) }, requestId, displayName.trim())
        if (BroadcastRouter.started) BroadcastRouter.refresh()
        record.toBundle()
    }
    override fun createInstance(sourceVuid: Int, requestId: String): Bundle = synchronized(lifecycleLock) {
        updates.recover()
        val record = creation.clone(sourceVuid, requestId)
        if (BroadcastRouter.started) BroadcastRouter.refresh()
        record.toBundle()
    }
    override fun maintainInstance(vuid: Int, operation: String, requestId: String): Unit = synchronized(lifecycleLock) {
        updates.recover()
        creation.recover()
        maintenance.perform(vuid, operation, requestId)
    }
    override fun instanceStorage(vuid: Int): Bundle = synchronized(lifecycleLock) {
        val record = checkNotNull(table.byVuid(vuid)) { "副本已移除" }
        val storage = io.github.jacksonlin_labs.vessel.core.env.InstanceStorage(record.env, record.userId, record.packageName)
        Bundle().apply {
            putLong("data", storage.dataBytes()); putLong("cache", storage.cacheBytes())
            putLong("webview", io.github.jacksonlin_labs.vessel.core.env.WebViewStorage(context.dataDir,
                record.env.dataDir(record.userId, record.packageName).path).bytes())
        }
    }
    override fun updateProfile(vuid: Int, displayName: String, favorite: Boolean): Unit = synchronized(lifecycleLock) {
        updates.recover()
        creation.recover()
        val record = checkNotNull(table.byVuid(vuid)) { "Instance no longer exists" }
        check(record.available) { "Instance is being removed" }
        table.put(record.copy(displayName = displayName.trim(), favorite = favorite))
    }
    override fun putPackage(record: Bundle): Unit = synchronized(lifecycleLock) {
        updates.recover()
        creation.recover()
        val r = GuestRecord.fromBundle(record)
        val changed = table.byVuid(r.vuid) != r
        table.put(r)
        if (changed && BroadcastRouter.started) BroadcastRouter.refresh()
    }

    override fun packageInstalled(record: Bundle): Unit = synchronized(lifecycleLock) {
        updates.recover()
        creation.recover()
        val r = GuestRecord.fromBundle(record)
        val replacing = table.byVuid(r.vuid) != null
        table.put(r)
        if (BroadcastRouter.started) BroadcastRouter.packageInstalled(r, replacing)
    }
    override fun getByVuid(vuid: Int): Bundle? = synchronized(lifecycleLock) { table.byVuid(vuid)?.toBundle() }
    override fun getByPackage(packageName: String): List<Bundle> = synchronized(lifecycleLock) { table.byPackage(packageName).map { it.toBundle() } }
    override fun list(): List<Bundle> = synchronized(lifecycleLock) { table.list().map { it.toBundle() } }
    override fun remove(vuid: Int): Unit = synchronized(lifecycleLock) {
        updates.recover()
        creation.recover()
        val gone = removal.remove(vuid) ?: return

        runCatching { context.getSystemService(android.content.pm.ShortcutManager::class.java)
            .disableShortcuts(listOf("vessel.instance.${gone.vuid}"), "这个副本已移除") }
        // The shortcut router also resolves the durable vuid on every tap, including after a crash.
        if (BroadcastRouter.started) BroadcastRouter.packageRemoved(gone)
    }
}

/** The "activity" V-service over [SlotTable] (docs/01 §2, §8). */
internal class VActivityService(
    private val slots: SlotTable,
    private val packages: PackageTable,
    private val lifecycleLock: Any,
    private val recovery: ProcessRecovery,
    private val onScreenSlots: () -> Set<Int> = { emptySet() },
) : IVActivityService.Stub() {

    override fun notificationId(vuid: Int, id: Int): Int = synchronized(lifecycleLock) {
        check(packages.byVuid(vuid)?.available == true)
        recovery.notificationIds.global(vuid, id)
    }
    override fun notificationOriginal(vuid: Int, globalId: Int): Bundle? = synchronized(lifecycleLock) {
        recovery.notificationIds.local(vuid, globalId)?.let { Bundle().apply { putInt("id", it) } }
    }
    override fun runtimeState(vuid: Int): Bundle = synchronized(lifecycleLock) { recovery.status(vuid) }
    override fun activityResumed(vuid: Int): Unit = synchronized(lifecycleLock) { recovery.resumed(vuid, android.os.Binder.getCallingPid()) }

    override fun acquireSlot(vuid: Int, processName: String): IntArray = synchronized(lifecycleLock) {
        if (packages.byVuid(vuid)?.available != true) return intArrayOf(-1, 0, 0)
        recovery.reap()
        // Never evicted to make room: the requesting guest process (for its own child process) and
        // any process whose activities are on screen. Never taken: a slot whose living process has
        // an owner the table cannot vouch for.
        val protectedSlots = onScreenSlots() + listOfNotNull(recovery.slotOfPid(android.os.Binder.getCallingPid()))
        val unknown = recovery.unknownSlots()
        val grant = slots.acquire(ProcessKey(Vuid(vuid), processName), protectedSlots, unknown)
        when {
            grant.slot < 0 -> android.util.Log.w(SLOT_TAG, "no slot for $vuid/$processName: protected $protectedSlots, unknown $unknown, rest pinned")
            grant.evicted != null -> android.util.Log.i(SLOT_TAG, "slot ${grant.slot}: ${grant.evicted.vuid.value}/${grant.evicted.processName} evicted for $vuid/$processName (protected $protectedSlots)")
        }
        if (grant.started) recovery.reserved(grant.slot)
        return intArrayOf(grant.slot, if (grant.started) 1 else 0, grant.evicted?.vuid?.value ?: 0)
    }

    override fun slotOf(vuid: Int, processName: String): Int = slots.slotOf(ProcessKey(Vuid(vuid), processName))

    private companion object {
        const val SLOT_TAG = "VesselSlots"
    }

    override fun identityOf(slot: Int): Bundle? = synchronized(lifecycleLock) {
        recovery.reap()
        slots.identityOf(slot)?.let { key -> Bundle().apply { putInt("vuid", key.vuid.value); putString("process", key.processName) } }
    }

    /**
     * The attach tokens, held strongly: a death recipient lives only as long as its `BinderProxy`,
     * which the GC would otherwise collect — and the slot would never be freed.
     */
    private val tokens = java.util.concurrent.ConcurrentHashMap<Int, Pair<IBinder, IBinder.DeathRecipient>>()

    override fun attachProcess(slot: Int, vuid: Int, processName: String, token: IBinder): Unit = synchronized(lifecycleLock) {
        check(packages.byVuid(vuid)?.available == true) { "instance is unavailable or being removed" }
        val pid = android.os.Binder.getCallingPid()
        recovery.attached(slot, pid)
        val owner = slots.identityOf(slot)
        check(owner == null || owner == ProcessKey(Vuid(vuid), processName)) { "stale launch into a reassigned slot" }
        val generation = slots.attach(slot, ProcessKey(Vuid(vuid), processName))
        recovery.capture(slot, pid)
        val recipient = IBinder.DeathRecipient {
            slots.processDied(slot, generation)
            tokens.computeIfPresent(slot) { _, held -> if (held.first == token) null else held }
        }
        tokens.put(slot, token to recipient)?.let { (old, r) -> runCatching { old.unlinkToDeath(r, 0) } }
        runCatching { token.linkToDeath(recipient, 0) }
            .onFailure { recipient.binderDied() } // already dead
    }

    override fun setPinned(vuid: Int, processName: String, pinned: Boolean): Unit = synchronized(lifecycleLock) {
        val key = ProcessKey(Vuid(vuid), processName)
        slots.setPinned(key, pinned)
        slots.slotOf(key).takeIf { it >= 0 }?.let(recovery::capture)
    }

    override fun releaseSlot(vuid: Int, processName: String) = slots.release(ProcessKey(Vuid(vuid), processName))

    override fun assignServiceStub(slot: Int, vuid: Int, processName: String, serviceClass: String): Int = synchronized(lifecycleLock) {
        if (packages.byVuid(vuid)?.available != true) return -1
        val key = ProcessKey(Vuid(vuid), processName)
        if (slots.identityOf(slot) != key) return -1
        slots.assignServiceStub(slot, key, serviceClass).also { recovery.capture(slot) }
    }

    override fun serviceStubOf(slot: Int, index: Int): Bundle? = synchronized(lifecycleLock) {
        slots.serviceStubOf(slot, index)?.let { (key, service) ->
            if (packages.byVuid(key.vuid.value)?.available != true) return null
            Bundle().apply { putInt("vuid", key.vuid.value); putString("process", key.processName); putString("service", service) }
        }
    }

    /** Guest provider binders by "vuid/authority" (experiment: cross-process guest providers). */
    private val providers = java.util.concurrent.ConcurrentHashMap<String, IBinder>()

    override fun publishProvider(vuid: Int, authority: String, provider: IBinder) {
        check(packages.byVuid(vuid)?.available == true) { "instance is unavailable or being removed" }
        val key = "$vuid/$authority"
        providers[key] = provider
        runCatching { provider.linkToDeath({ providers.remove(key, provider) }, 0) }.onFailure { providers.remove(key, provider) }
    }

    override fun providerOf(vuid: Int, authority: String): IBinder? =
        providers["$vuid/$authority"]?.takeIf { it.isBinderAlive && packages.byVuid(vuid)?.available == true }
}

/** The "job" V-service over [JobTable] (docs/02 §5). */
internal class VJobService(private val jobs: JobTable, private val packages: PackageTable, private val lifecycleLock: Any) : IVJobService.Stub() {
    override fun toGlobal(vuid: Int, guestJobId: Int, guestPackage: String, serviceClass: String): Int = synchronized(lifecycleLock) {
        val record = packages.byVuid(vuid)
        check(record != null && record.available && record.packageName == guestPackage) { "instance is unavailable" }
        jobs.toGlobal(vuid, guestJobId, guestPackage, serviceClass)
    }

    override fun fromGlobal(globalId: Int): Bundle? = jobs.fromGlobal(globalId)?.let { e ->
        if (packages.byVuid(e.vuid)?.available != true) return null
        Bundle().apply { putInt("vuid", e.vuid); putInt("jobId", e.guestJobId); putString("package", e.packageName); putString("service", e.serviceClass) }
    }

    override fun forget(vuid: Int, guestJobId: Int): Int = jobs.forget(vuid, guestJobId)
    override fun forgetAll(vuid: Int) = jobs.forgetAll(vuid)
}
