/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import android.accounts.AccountManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import org.json.JSONObject
import java.io.File

/**
 * The space side's operations, run as the work profile's owner (docs/09 §5.2 step 4, §7). Only
 * the operations listed in docs/09 §7; no policy, restriction, or app-data access.
 */
object SpaceOwner {
    const val PLAY_STORE = "com.android.vending"
    const val PLAY_SERVICES = "com.google.android.gms"
    const val GOOGLE_ACCOUNT_TYPE = "com.google"
    private const val STATE_FILE = "space-owner.json"
    private const val PREFS = "space-owner"
    private const val ADDED = "added"

    fun admin(context: Context) = ComponentName(context, SpaceAdminReceiver::class.java)

    private fun dpm(context: Context) = context.getSystemService(DevicePolicyManager::class.java)

    /**
     * Finishes the new profile once, whichever setup callback reaches it first (the compliance
     * activity or the provisioning-complete broadcast; their order is a stage-A question). Every
     * step is traced and a failing step does not stop the others: a space without the Play Store
     * is still a space, retried from the manager page later.
     */
    @Synchronized
    fun completeSetup(context: Context, by: String, sessionId: String?, english: Boolean? = null) {
        val stateFile = File(context.filesDir, STATE_FILE)
        if (stateFile.exists()) return SpaceTrace.event(context, "setup_already", "by=$by")
        SpaceTrace.event(context, "setup_begin", "by=$by session=$sessionId")
        val dpm = dpm(context)
        val admin = admin(context)
        step(context, "profile_name") { dpm.setProfileName(admin, english?.let(SpaceText::profileName) ?: SpaceText.profileName()) }
        step(context, "enable_play") { dpm.enableSystemApp(admin, PLAY_STORE) }
        ensureRelay(context, "setup")
        // The space side has no library of its own (docs/09 §16 decision 5, default): hide its launcher entries.
        step(context, "hide_launcher") {
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
            for (info in context.packageManager.queryIntentActivities(launcher, 0)) {
                context.packageManager.setComponentEnabledSetting(ComponentName(context.packageName, info.activityInfo.name),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
            }
        }
        step(context, "profile_enable") { dpm.setProfileEnabled(admin) }
        val play = playEnabled(context)
        stateFile.writeText(JSONObject().put("sessionId", sessionId ?: "").put("readyAt", System.currentTimeMillis())
            .put("setupBy", by).put("playEnabledAt", if (play) System.currentTimeMillis() else 0L).toString())
        SpaceTrace.event(context, "setup_done", "by=$by play=$play gms=${versionOf(context, PLAY_SERVICES)}")
    }

    /**
     * The relay's two halves on the space side: the cross-profile filter in the parent and the
     * enabled relay activity. Idempotent (the platform keeps one copy of an identical filter), so it
     * also runs after every Vessel update in case anything replaced the space's filters.
     */
    fun ensureRelay(context: Context, by: String) {
        val dpm = dpm(context)
        step(context, "relay_filter[$by]") {
            // Vessel owns no other cross-profile filter; clearing first also drops a filter an earlier
            // build registered in the wrong direction. Only at setup: after an update, a clear would open
            // a gap in which the personal side's relay intent cannot be forwarded and is dropped
            // (stage B, Pixel 7 / API 37); re-adding an identical filter keeps one copy.
            if (by == "setup") dpm.clearCrossProfileIntentFilters(admin(context))
            val filter = IntentFilter(SpaceProtocol.relayAction(context)).apply { addCategory(Intent.CATEGORY_DEFAULT) }
            // Despite its name, this is the flag for intents sent from the parent (personal side)
            // that activities in this profile may answer: the platform registers it with the parent
            // as the source user (AOSP DevicePolicyManagerService.addCrossProfileIntentFilter).
            dpm.addCrossProfileIntentFilter(admin(context), filter, DevicePolicyManager.FLAG_MANAGED_CAN_ACCESS_PARENT)
        }
        step(context, "relay_enable[$by]") {
            context.packageManager.setComponentEnabledSetting(ComponentName(context, SpaceRelayActivity::class.java),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        }
        step(context, "engine_off[$by]") { disableEngineComponents(context) }
    }

    /**
     * Disables, in this profile only, every component of this package that the engine runs in its
     * own processes (`:core`, `:pN`), so the system never starts them here — not even for boot or
     * update broadcasts, where RuntimeMode would only stop the engine after the process exists.
     * Selected by declared process name, so it needs no engine class names. Per-user state: the
     * personal side's components are untouched.
     */
    private fun disableEngineComponents(context: Context) {
        val pm = context.packageManager
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or
            PackageManager.GET_PROVIDERS or PackageManager.MATCH_DISABLED_COMPONENTS
        @Suppress("DEPRECATION") val info = pm.getPackageInfo(context.packageName, flags) // the flags overload is API 33+
        val engine = listOfNotNull(info.activities, info.services, info.receivers, info.providers).flatMap { it.asList() }
            .filter { isEngineProcess(it.processName, context.packageName) }
        for (component in engine) {
            pm.setComponentEnabledSetting(ComponentName(context.packageName, component.name),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        }
        SpaceTrace.event(context, "engine_components_disabled", "count=${engine.size}")
    }

    /** `<pkg>:core` and the guest slots `<pkg>:p0…` are the engine's processes (docs/01 §2). */
    internal fun isEngineProcess(processName: String?, packageName: String): Boolean {
        val suffix = processName?.removePrefix("$packageName:")?.takeIf { it != processName } ?: return false
        return suffix == "core" || suffix.matches(Regex("p[0-9]+"))
    }

    private inline fun step(context: Context, name: String, block: () -> Unit) {
        val result = runCatching(block).fold({ "ok" }, SpaceTrace::failure)
        SpaceTrace.event(context, "setup_step", "$name=$result")
    }

    fun playEnabled(context: Context): Boolean =
        runCatching { context.packageManager.getApplicationInfo(PLAY_STORE, 0).enabled }.getOrDefault(false)

    fun versionOf(context: Context, pkg: String): String =
        runCatching { context.packageManager.getPackageInfo(pkg, 0).versionName ?: "?" }.getOrDefault("absent")

    fun state(context: Context) = android.os.Bundle().apply {
        putInt("protocol", SpaceProtocol.VERSION)
        putInt("minProtocol", SpaceProtocol.MIN_VERSION)
        // What the platform set on the new space (stage A: no_debugging_features, no_bluetooth_sharing,
        // no_install_unknown_sources); Vessel sets none and shows them as they are (docs/09 §11).
        putStringArray("restrictions", runCatching {
            val active = context.getSystemService(android.os.UserManager::class.java).userRestrictions
            active.keySet().filter { active.getBoolean(it) }.sorted().toTypedArray()
        }.getOrDefault(emptyArray()))
        putBoolean("playEnabled", playEnabled(context))
        putString("gmsVersion", versionOf(context, PLAY_SERVICES))
        putString("playVersion", versionOf(context, PLAY_STORE))
        // A count only; names never leave AccountManager. -1: the platform refused the query.
        putInt("googleAccounts", runCatching { AccountManager.get(context).getAccountsByType(GOOGLE_ACCOUNT_TYPE).size }.getOrDefault(-1))
        runCatching { JSONObject(File(context.filesDir, STATE_FILE).readText()) }.getOrNull()?.let {
            putLong("readyAt", it.optLong("readyAt")); putString("setupBy", it.optString("setupBy"))
        }
    }

    fun listApps(context: Context): List<android.os.Bundle> {
        val pm = context.packageManager
        val added = addedPackages(context)
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0).map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }.filter { it.packageName != context.packageName }
            .map { info ->
                android.os.Bundle().apply {
                    putString("pkg", info.packageName)
                    putString("label", pm.getApplicationLabel(info).toString())
                    putBoolean("system", info.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0)
                    putBoolean("addedByVessel", info.packageName in added)
                }
            }.sortedBy { it.getString("pkg") }
    }

    /**
     * Puts a package the personal user has into the space. `installExistingPackage` is reserved to
     * a device owner or an *affiliated* profile owner (AOSP DevicePolicyManagerService), which a
     * work profile on a personal phone never is, so a refused call falls back to `enableSystemApp`,
     * which a profile owner may use for any preinstalled app. A user-installed app can then only
     * come from the space's own Play Store (stage-A finding, docs/09 §7).
     */
    fun addFromDevice(context: Context, pkg: String): android.os.Bundle {
        val dpm = dpm(context)
        // A preinstalled app removed earlier is only hidden (see [hide]); showing it again is the add.
        if (runCatching { dpm.isApplicationHidden(admin(context), pkg) }.getOrDefault(false)) {
            val shown = runCatching { dpm.setApplicationHidden(admin(context), pkg, false) }
            SpaceTrace.event(context, "add_unhide", "pkg=$pkg result=${shown.fold({ it.toString() }, SpaceTrace::failure)}")
            if (shown.getOrNull() == true) { markAdded(context, pkg, true); return SpaceProtocol.result(SpaceProtocol.OK, "unhidden") }
        }
        val existing = runCatching { dpm.installExistingPackage(admin(context), pkg) }
        SpaceTrace.event(context, "add_existing", "pkg=$pkg result=${existing.fold({ it.toString() }, SpaceTrace::failure)}")
        if (existing.getOrNull() == true) { markAdded(context, pkg, true); return SpaceProtocol.result(SpaceProtocol.OK, "install_existing") }
        val system = runCatching { dpm.enableSystemApp(admin(context), pkg) }
        val present = runCatching { context.packageManager.getApplicationInfo(pkg, 0); true }.getOrDefault(false)
        SpaceTrace.event(context, "add_system", "pkg=$pkg result=${system.fold({ "ok" }, SpaceTrace::failure)} present=$present")
        return when {
            present -> { markAdded(context, pkg, true); SpaceProtocol.result(SpaceProtocol.OK, "enable_system_app") }
            system.exceptionOrNull() is IllegalArgumentException -> SpaceProtocol.result(SpaceProtocol.NOT_PREINSTALLED)
            else -> SpaceProtocol.result(SpaceProtocol.FAILED, existing.exceptionOrNull()?.let(SpaceTrace::failure) ?: "returned_false")
        }
    }

    /**
     * Removing from the space without an uninstall permission: a non-affiliated profile owner may
     * not uninstall silently and needs REQUEST_DELETE_PACKAGES plus the user's confirmation
     * (AOSP PackageInstallerService.uninstall). A preinstalled app is hidden instead — gone from the
     * space's launcher, data kept until the space is deleted (stage-A finding, docs/09 §7).
     */
    fun hide(context: Context, pkg: String): android.os.Bundle {
        val hidden = runCatching { dpm(context).setApplicationHidden(admin(context), pkg, true) }
        SpaceTrace.event(context, "remove_hide", "pkg=$pkg result=${hidden.fold({ it.toString() }, SpaceTrace::failure)}")
        return if (hidden.getOrNull() == true) { markAdded(context, pkg, false); SpaceProtocol.result(SpaceProtocol.OK, "hidden") }
        else SpaceProtocol.result(SpaceProtocol.FAILED, hidden.exceptionOrNull()?.let(SpaceTrace::failure) ?: "returned_false")
    }

    /** Switches the space's Play Store on again after a failed setup step (docs/09 §7). */
    fun retryPlay(context: Context): android.os.Bundle {
        val enabled = runCatching { dpm(context).enableSystemApp(admin(context), PLAY_STORE) }
        SpaceTrace.event(context, "retry_play", enabled.fold({ "ok" }, SpaceTrace::failure))
        return if (playEnabled(context)) SpaceProtocol.result(SpaceProtocol.OK)
        else SpaceProtocol.result(SpaceProtocol.FAILED, enabled.exceptionOrNull()?.let(SpaceTrace::failure) ?: "still_disabled")
    }

    fun launchIntentFor(context: Context, pkg: String): Intent? =
        context.packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun markAdded(context: Context, pkg: String, added: Boolean) {
        val set = addedPackages(context).toMutableSet().apply { if (added) add(pkg) else remove(pkg) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putStringSet(ADDED, set).apply()
    }

    private fun addedPackages(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(ADDED, emptySet()).orEmpty()

    /** Removes this profile and everything in it (docs/09 §7). Irreversible; the personal side confirmed. */
    fun wipe(context: Context) {
        SpaceTrace.event(context, "wipe_requested")
        // A refusal used to reach the personal side only as "rejected"; keep its reason in the space trace.
        runCatching { dpm(context).wipeData(0) }
            .onFailure { SpaceTrace.event(context, "wipe_failed", SpaceTrace.failure(it)) }
            .getOrThrow()
    }
}
