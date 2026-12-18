/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.LauncherApps
import android.os.Bundle
import android.os.DeadObjectException
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.os.SystemClock
import android.os.UserHandle
import android.os.UserManager
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The personal side's relay client (docs/09 §4.1, §6.1). One connection per process: a connect
 * started while another is in flight joins it; a dead space process is noticed (`linkToDeath`) and
 * the next call reconnects. Every relay use first checks that the space exists and is not paused —
 * a paused space silently drops relay requests (stage A), which would otherwise look like a slow
 * timeout. Calls run off the main thread; results come back on it.
 *
 * Failures are [Code]s, never system messages, so the UI can explain them and diagnostics can
 * count them.
 */
object SpaceClient {

    /** Why the space could not be reached or a call failed. [key] names its user text, when it has one. */
    enum class Code(val wire: String, val key: String) {
        /** No candidate space profile is visible. */
        NO_SPACE("no_space", "relay_no_space"),
        PAUSED("paused", "option_paused"),
        /** The relay action resolves to nothing: the profile is not Vessel's, or its setup has not finished. */
        NO_ROUTE(SpaceStateMachine.NO_ROUTE, "relay_no_route"),
        TIMEOUT("timeout", "relay_timeout"),
        INCOMPATIBLE("incompatible", "relay_incompatible"),
        /** The other side failed the same-app check. */
        REJECTED("rejected", "space_result_failed"),
        /** The space process died during the call and one reconnect did not help. */
        GONE("gone", "relay_timeout"),
        FAILED("failed", "space_result_failed"),
    }

    sealed interface Outcome<out T> {
        data class Ok<T>(val value: T) : Outcome<T>
        data class Failed(val code: Code) : Outcome<Nothing>
    }

    const val CONNECT_TIMEOUT_MS = 8_000L
    const val CALL_TIMEOUT_MS = 10_000L

    @Volatile var service: ISpaceService? = null
        private set
    /** The protocol version agreed in the last handshake (docs/09 §5.3); 0 before any. */
    @Volatile var negotiated = 0
        private set
    @Volatile var appsChangedCount = 0
        private set
    /** The last failure, for diagnostics (S20). */
    @Volatile var lastFailure: Code? = null
        private set
    @Volatile var lastHandshakeMs = -1L
        private set

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "vessel-space-client").apply { isDaemon = true } }
    private val appsListeners = CopyOnWriteArraySet<() -> Unit>()
    @Volatile private var appContext: Context? = null
    @Volatile private var linkedTo: IBinder? = null

    /** A connect attempt in flight and everyone waiting for it. */
    private class Attempt(val started: Long) {
        val waiters = mutableListOf<(Outcome<ISpaceService>) -> Unit>()
        val settled = AtomicBoolean(false)
    }
    private var attempt: Attempt? = null // main thread only

    private val callback = object : ISpaceCallback.Stub() {
        override fun onConnected(binder: IBinder, protocolVersion: Int) {
            if (appContext?.let(SpaceProtocol::callerIsSelf) != true) {
                SpaceTrace.event(null, "connect_rejected", "uid=${getCallingUid()}")
                main.post { settle(Outcome.Failed(Code.REJECTED)) }
                return
            }
            val connected = ISpaceService.Stub.asInterface(binder)
            // A stage-A peer (version 0) has no minProtocolVersion; it is below our minimum anyway.
            val theirs = SpaceProtocol.Range(protocolVersion,
                if (protocolVersion >= 1) runCatching { connected.minProtocolVersion() }.getOrDefault(protocolVersion) else protocolVersion)
            val agreed = SpaceProtocol.negotiate(SpaceProtocol.OURS, theirs)
            if (agreed !is SpaceProtocol.Negotiation.Agreed) {
                SpaceTrace.event(null, "connect_incompatible", "peer=${theirs.version}/${theirs.min} peerTooOld=${(agreed as SpaceProtocol.Negotiation.Incompatible).peerTooOld}")
                main.post { settle(Outcome.Failed(Code.INCOMPATIBLE)) }
                return
            }
            negotiated = agreed.version
            // The space hands out one binder per process: link to it once.
            val linked = if (linkedTo === binder) Result.success(Unit) else runCatching {
                binder.linkToDeath({
                    if (service?.asBinder() === binder) service = null
                    SpaceTrace.event(null, "space_binder_died")
                }, 0)
                linkedTo = binder
            }
            if (linked.isFailure) { main.post { settle(Outcome.Failed(Code.GONE)) }; return }
            runCatching { connected.addCallback(this) }
            service = connected
            main.post { settle(Outcome.Ok(connected)) }
        }

        override fun onAppsChanged() {
            appsChangedCount++
            SpaceTrace.event(null, "apps_changed_received", "count=$appsChangedCount")
            main.post { appsListeners.forEach { it() } }
        }
    }

    /** Called on the main thread when the space reports an app added or removed. */
    fun addAppsListener(listener: () -> Unit) { appsListeners += listener }
    fun removeAppsListener(listener: () -> Unit) { appsListeners -= listener }

    /** Relay intents resolve only through the system's cross-profile forwarder (docs/09 §6.1). */
    fun routes(context: Context): List<String> =
        context.packageManager.queryIntentActivities(SpaceProtocol.relayIntent(context, SpaceProtocol.OP_CONNECT), 0)
            .map { "${it.activityInfo.packageName}/${it.activityInfo.name.substringAfterLast('.')}" }

    /** The space's user if it exists and is running, else why not. */
    fun reachable(context: Context): Outcome<UserHandle> {
        val user = SpaceAvailability.spaceUser(context) ?: return Outcome.Failed(Code.NO_SPACE)
        val paused = runCatching { context.getSystemService(UserManager::class.java).isQuietModeEnabled(user) }.getOrDefault(false)
        return if (paused) Outcome.Failed(Code.PAUSED) else Outcome.Ok(user)
    }

    /**
     * Connects (or reuses the live connection). The relay starts an activity across profiles, so
     * [activity] must be in the foreground. [done] runs on the main thread.
     */
    fun connect(activity: Activity, timeoutMs: Long = CONNECT_TIMEOUT_MS, done: (Outcome<ISpaceService>) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { connect(activity, timeoutMs, done) }; return }
        service?.takeIf { it.asBinder().isBinderAlive }?.let { return done(Outcome.Ok(it)) }
        (reachable(activity) as? Outcome.Failed)?.let { return fail(it.code, done) }
        attempt?.let { it.waiters += done; return }
        appContext = activity.applicationContext
        val current = Attempt(SystemClock.elapsedRealtime()).also { it.waiters += done; attempt = it }
        val intent = SpaceProtocol.relayIntent(activity, SpaceProtocol.OP_CONNECT).putExtras(Bundle().apply {
            putBinder(SpaceProtocol.EXTRA_CALLBACK, callback)
            putInt(SpaceProtocol.EXTRA_PROTOCOL, SpaceProtocol.VERSION)
            putInt(SpaceProtocol.EXTRA_PROTOCOL_MIN, SpaceProtocol.MIN_VERSION)
        })
        SpaceTrace.event(activity, "connect_start", "routes=${routes(activity).size}")
        val sent = runCatching { activity.startActivity(intent) }
        sent.exceptionOrNull()?.let { return settle(Outcome.Failed(if (it is ActivityNotFoundException) Code.NO_ROUTE else Code.FAILED)) }
        main.postDelayed({ if (attempt === current) settle(Outcome.Failed(Code.TIMEOUT)) }, timeoutMs)
    }

    /**
     * Runs [block] against the space's service, connecting first if needed. A space process that
     * died mid-call is reconnected once and [block] retried when [retry] (all v1 calls but
     * `wipeSpace` are idempotent). [done] runs on the main thread; a call that outlives
     * [timeoutMs] reports TIMEOUT and its late result is dropped.
     */
    fun <T> call(activity: Activity, retry: Boolean = true, timeoutMs: Long = CALL_TIMEOUT_MS, block: (ISpaceService) -> T, done: (Outcome<T>) -> Unit) {
        connectOnceMore(activity) { connected ->
            when (connected) {
                is Outcome.Failed -> done(connected)
                is Outcome.Ok -> run(connected.value, block, timeoutMs) { result ->
                    if (result is Outcome.Failed && result.code == Code.GONE && retry) {
                        service = null
                        connect(activity) { again ->
                            when (again) {
                                is Outcome.Failed -> done(again)
                                is Outcome.Ok -> run(again.value, block, timeoutMs, done)
                            }
                        }
                    } else done(result)
                }
            }
        }
    }

    /**
     * [connect], tried a second time after a timeout: a relay intent sent while the space re-registers
     * its route (right after a Vessel update) is dropped without an error. A paused space never gets
     * here — [reachable] answers PAUSED first.
     */
    private fun connectOnceMore(activity: Activity, done: (Outcome<ISpaceService>) -> Unit) = connect(activity) { first ->
        if (first is Outcome.Failed && first.code == Code.TIMEOUT && !activity.isDestroyed) connect(activity, done = done) else done(first)
    }

    private fun <T> run(target: ISpaceService, block: (ISpaceService) -> T, timeoutMs: Long, done: (Outcome<T>) -> Unit) {
        val settled = AtomicBoolean(false)
        fun finish(outcome: Outcome<T>) {
            if (!settled.compareAndSet(false, true)) return
            if (outcome is Outcome.Failed) { lastFailure = outcome.code; SpaceTrace.event(null, "call_failed", outcome.code.wire) }
            main.post { done(outcome) }
        }
        main.postDelayed({ finish(Outcome.Failed(Code.TIMEOUT)) }, timeoutMs)
        io.execute {
            finish(try {
                Outcome.Ok(block(target))
            } catch (e: DeadObjectException) {
                Outcome.Failed(Code.GONE)
            } catch (e: SecurityException) {
                Outcome.Failed(Code.REJECTED)
            } catch (e: RemoteException) {
                Outcome.Failed(Code.GONE)
            } catch (e: RuntimeException) {
                SpaceTrace.event(null, "call_error", SpaceTrace.failure(e))
                Outcome.Failed(Code.FAILED)
            })
        }
    }

    private fun settle(outcome: Outcome<ISpaceService>) {
        val current = attempt ?: return
        if (!current.settled.compareAndSet(false, true)) return
        attempt = null
        if (outcome is Outcome.Ok) {
            lastHandshakeMs = SystemClock.elapsedRealtime() - current.started
            lastFailure = null
            SpaceTrace.event(null, "connect_done", "ok protocol=$negotiated ms=$lastHandshakeMs")
        } else {
            lastFailure = (outcome as Outcome.Failed).code
            SpaceTrace.event(null, "connect_done", outcome.code.wire)
        }
        current.waiters.forEach { it(outcome) }
    }

    private fun <T> fail(code: Code, done: (Outcome<T>) -> Unit) {
        lastFailure = code
        done(Outcome.Failed(code))
    }

    /**
     * Opens [pkg] in the space. The platform's launcher API starts it directly — no relay, and a
     * paused space gets the system's own "turn on work apps" prompt (docs/09 §6.1 b). The relay's
     * launch op is the fallback when the launcher API lists no entry.
     */
    fun launch(activity: Activity, pkg: String): Code? {
        val user = SpaceAvailability.spaceUser(activity) ?: return Code.NO_SPACE
        val apps = activity.getSystemService(LauncherApps::class.java)
        val component = runCatching { apps.getActivityList(pkg, user).firstOrNull()?.componentName }.getOrNull()
        if (component != null) {
            val started = runCatching { apps.startMainActivity(component, user, null, null) }
            SpaceTrace.event(activity, "launch_launcher_apps", "pkg=$pkg ${started.fold({ "ok" }, SpaceTrace::failure)}")
            if (started.isSuccess) return null
        }
        return relay(activity, SpaceProtocol.OP_LAUNCH, pkg)
    }

    /** Starts a UI op in the space through the relay activity (launch an app, add an account, open Play). Null = sent. */
    fun relay(activity: Activity, op: String, pkg: String? = null): Code? {
        (reachable(activity) as? Outcome.Failed)?.let { lastFailure = it.code; return it.code }
        val intent = SpaceProtocol.relayIntent(activity, op).apply { pkg?.let { putExtra(SpaceProtocol.EXTRA_PACKAGE, it) } }
        val code = runCatching { activity.startActivity(intent) }.fold({ null }, { if (it is ActivityNotFoundException) Code.NO_ROUTE else Code.FAILED })
        SpaceTrace.event(activity, "relay_sent", "op=$op pkg=$pkg ${code?.wire ?: "sent"}")
        if (code != null) lastFailure = code
        return code
    }
}
