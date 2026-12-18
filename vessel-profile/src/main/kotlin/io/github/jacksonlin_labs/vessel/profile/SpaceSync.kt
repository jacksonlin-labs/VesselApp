/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.UserManager
import io.github.jacksonlin_labs.vessel.profile.SpaceClient.Code
import io.github.jacksonlin_labs.vessel.profile.SpaceClient.Outcome

/**
 * The personal side's picture of the system space and the operations on it (docs/09 §3 point 4,
 * §5.3, §7): the system is the truth, the local files are its cache. The UI reads [Snapshot]s and
 * calls the operations here; each keeps `system-space.json` and the rows in step with what the
 * space answered.
 */
object SpaceSync {

    /**
     * What the UI shows. [live]: [rows] and the details come from the space just now; otherwise
     * they are the last known state, from [SpaceStatus.lastHandshakeAt].
     */
    data class Snapshot(
        val status: SpaceStatus,
        val rows: List<SystemRecord>,
        val live: Boolean,
        val restrictions: List<String> = emptyList(),
        val failure: Code? = null,
    )

    @Volatile var last: Snapshot? = null
        private set

    /** The system's signals only, no relay: cheap and safe from any component. */
    fun observe(context: Context): SpaceStatus {
        val users = context.getSystemService(UserManager::class.java)
        val space = SpaceAvailability.spaceUser(context)
        return SpaceStore(context).apply(SpaceEvent.Observed(
            SpaceAvailability.infer(SpaceAvailability.probe(context)),
            quiet = space?.let { runCatching { users.isQuietModeEnabled(it) }.getOrDefault(false) } ?: false,
            serial = space?.let { runCatching { users.getSerialNumberForUser(it) }.getOrNull() },
        ))
    }

    /** Observes, then — when the space is there and running — asks it for its state and apps. */
    fun refresh(activity: Activity, done: (Snapshot) -> Unit) {
        val store = SpaceStore(activity)
        val status = observe(activity)
        val ask = status.phase in setOf(SpacePhase.READY, SpacePhase.FINISHING) ||
            (status.phase == SpacePhase.UNAVAILABLE && SpaceAvailability.spaceUser(activity) != null)
        if (!ask) return done(Snapshot(status, store.rows(), live = false).also { last = it })
        SpaceClient.call(activity, block = { it.state() to it.listApps() }) { outcome ->
            val serial = currentSerial(activity)
            val snapshot = when (outcome) {
                is Outcome.Ok -> {
                    val (state, apps) = outcome.value
                    val now = System.currentTimeMillis()
                    val next = store.apply(SpaceEvent.HandshakeSucceeded(SpaceClient.negotiated, state.getBoolean("playEnabled"),
                        state.getInt("googleAccounts", -1), serial), now)
                    val rows = store.updateRows { SystemRecords.reconcile(it, apps.map(::app), now) }
                    Snapshot(next, rows, live = true, restrictions = state.getStringArray("restrictions")?.toList().orEmpty())
                }
                is Outcome.Failed -> {
                    val next = store.apply(SpaceEvent.HandshakeFailed(outcome.code.wire, SpaceAvailability.spaceUser(activity) != null, serial))
                    Snapshot(next, store.rows(), live = false, failure = outcome.code)
                }
            }
            last = snapshot
            done(snapshot)
        }
    }

    /** The result of an operation: the space's [SpaceProtocol] code, or why it was not reached. */
    data class Result(val code: String, val failure: Code? = null) {
        val ok: Boolean get() = failure == null && code == SpaceProtocol.OK
        /** The [SpaceStrings] key explaining it. */
        val textKey: String get() = failure?.key ?: SpaceProtocol.messageKey(code)
    }

    /**
     * Puts a phone app into the space (docs/09 §7, §16 decision 6): a preinstalled app is switched
     * on; a user-installed one is refused by the platform, so its Play page opens in the space and
     * the row waits for the install ([SystemRecordState.PENDING_PLAY]).
     */
    fun add(activity: Activity, pkg: String, displayName: String, label: String, done: (Result) -> Unit) {
        SpaceClient.call(activity, block = { it.addFromDevice(pkg) }) { outcome ->
            val result = result(outcome)
            val now = System.currentTimeMillis()
            when {
                result.ok -> record(activity, pkg, displayName, label, SystemSource.PREINSTALLED, SystemRecordState.PRESENT, now)
                result.code == SpaceProtocol.NOT_PREINSTALLED -> {
                    if (SpaceClient.relay(activity, SpaceProtocol.OP_PLAY, pkg) == null) {
                        record(activity, pkg, displayName, label, SystemSource.PLAY, SystemRecordState.PENDING_PLAY, now)
                    }
                }
            }
            done(result)
        }
    }

    /** Opens [pkg]'s Play page in the space and remembers it is wanted there. */
    fun installFromPlay(activity: Activity, pkg: String, displayName: String, label: String): Code? =
        SpaceClient.relay(activity, SpaceProtocol.OP_PLAY, pkg).also { failure ->
            if (failure == null) record(activity, pkg, displayName, label, SystemSource.PLAY, SystemRecordState.PENDING_PLAY, System.currentTimeMillis())
        }

    /** Removes [pkg] from the space only (hidden there; the phone's own app is untouched). */
    fun remove(activity: Activity, pkg: String, done: (Result) -> Unit) {
        SpaceClient.call(activity, block = { it.remove(pkg) }) { outcome ->
            val result = result(outcome)
            if (result.ok) SpaceStore(activity).updateRows { SystemRecords.remove(it, pkg) }
            done(result)
        }
    }

    /** A pending Play install the user no longer wants: only the local row goes. */
    fun forget(context: Context, pkg: String) { SpaceStore(context).updateRows { SystemRecords.remove(it, pkg) } }

    fun rename(context: Context, pkg: String, displayName: String) {
        SpaceStore(context).updateRows { rows -> rows.map { if (it.packageName == pkg) it.copy(displayName = displayName) else it } }
    }

    fun retryPlay(activity: Activity, done: (Result) -> Unit) =
        SpaceClient.call(activity, block = { it.retryPlay() }) { done(result(it)) }

    /**
     * Deletes the whole space. Irreversible; the caller has confirmed with the list of apps and the
     * typed word (docs/09 §7). An idle space process is frozen by the system, and a synchronous call
     * into a frozen process kills it instead of running (stage B, Pixel 7 / API 37), so the space is
     * woken with a harmless, retried call first. The wipe itself is not retried; it counts as done
     * only once the profile is seen to disappear.
     */
    fun wipe(activity: Activity, done: (Result) -> Unit) {
        SpaceClient.call(activity, block = { it.protocolVersion() }) { awake ->
            if (awake is Outcome.Failed) return@call done(Result(SpaceProtocol.FAILED, awake.code))
            SpaceClient.call(activity, retry = false, block = { it.wipeSpace() }) { outcome ->
                // The space's process ends with the profile, so the reply may never come: watch the system.
                awaitRemoval(activity, WIPE_CONFIRM_MS) { removed ->
                    val result = when {
                        removed -> Result(SpaceProtocol.OK)
                        outcome is Outcome.Failed -> Result(SpaceProtocol.FAILED, outcome.code)
                        else -> Result(SpaceProtocol.FAILED)
                    }
                    if (result.ok) SpaceStore(activity).apply(SpaceEvent.Wiped)
                    done(result)
                }
            }
        }
    }

    private const val WIPE_CONFIRM_MS = 8_000L

    private fun awaitRemoval(activity: Activity, timeoutMs: Long, done: (Boolean) -> Unit) {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val end = android.os.SystemClock.elapsedRealtime() + timeoutMs
        fun check() {
            val gone = SpaceAvailability.spaceUser(activity) == null
            if (gone || android.os.SystemClock.elapsedRealtime() >= end) done(gone) else handler.postDelayed(::check, 250)
        }
        check()
    }

    /** Clears the one-time notes (setup cancelled, space removed) once the user has seen them. */
    fun noticesShown(context: Context) = SpaceStore(context).apply(SpaceEvent.NoticesShown)

    private fun record(context: Context, pkg: String, displayName: String, label: String, source: SystemSource, state: SystemRecordState, now: Long) {
        SpaceStore(context).updateRows { rows ->
            val old = rows.firstOrNull { it.packageName == pkg }
            fun clean(text: String, max: Int) = text.filterNot { it.isISOControl() }.take(max)
            SystemRecords.upsert(rows, SystemRecord(pkg, clean(displayName, 64), clean(label, 256), old?.addedAt ?: now, source, state, now))
        }
    }

    private fun result(outcome: Outcome<Bundle>): Result = when (outcome) {
        is Outcome.Ok -> Result(outcome.value.getString(SpaceProtocol.CODE) ?: SpaceProtocol.FAILED)
        is Outcome.Failed -> Result(SpaceProtocol.FAILED, outcome.code)
    }

    private fun app(b: Bundle) = SpaceApp(b.getString("pkg").orEmpty(), b.getString("label").orEmpty(), b.getBoolean("system"), b.getBoolean("addedByVessel"))

    private fun currentSerial(context: Context): Long? = SpaceAvailability.spaceUser(context)?.let { user ->
        runCatching { context.getSystemService(UserManager::class.java).getSerialNumberForUser(user) }.getOrNull()
    }
}
