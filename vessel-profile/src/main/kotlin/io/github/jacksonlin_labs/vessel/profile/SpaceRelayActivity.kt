/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import io.github.jacksonlin_labs.vessel.core.env.RuntimeMode

/**
 * The relay's space-side entry (docs/09 §6.1): transparent, no UI, finishes at once. The personal
 * side reaches it through the cross-profile filter the space side registered at setup.
 *
 * `connect` hands the service binder to the callback that came in the intent. Every other op only
 * starts something the user could also start from the launcher's work tab; privileged operations
 * exist only on the service binder, which checks its caller.
 */
class SpaceRelayActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val op = intent.getStringExtra(SpaceProtocol.EXTRA_OP) ?: SpaceProtocol.OP_CONNECT
        val from = if (Build.VERSION.SDK_INT >= 34) "launchedFromUid=$launchedFromUid" else ""
        SpaceTrace.event(this, "relay_received", "op=$op referrer=${referrer?.host} $from")
        if (RuntimeMode.of(this) != RuntimeMode.Mode.SPACE_OWNER) return done("not_space_owner")
        val pkg = intent.getStringExtra(SpaceProtocol.EXTRA_PACKAGE)
        when (op) {
            SpaceProtocol.OP_CONNECT -> connect()
            SpaceProtocol.OP_LAUNCH -> start(pkg?.let { SpaceOwner.launchIntentFor(this, it) }, "launch pkg=$pkg")
            SpaceProtocol.OP_ACCOUNT -> start(Intent(this, SpaceAccountActivity::class.java), "account")
            SpaceProtocol.OP_ACCOUNT_SETTINGS -> start(Intent(Settings.ACTION_SYNC_SETTINGS), "account_settings")
            SpaceProtocol.OP_PLAY -> start(
                if (pkg != null) Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")).setPackage(SpaceOwner.PLAY_STORE)
                else packageManager.getLaunchIntentForPackage(SpaceOwner.PLAY_STORE), "play pkg=$pkg")
            SpaceProtocol.OP_NOTIFICATIONS -> start(pkg?.let {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, it)
            }, "notifications pkg=$pkg")
            else -> done("unknown_op")
        }
    }

    private fun connect() {
        val binder = intent.extras?.getBinder(SpaceProtocol.EXTRA_CALLBACK) ?: return done("no_callback")
        val descriptor = runCatching { binder.interfaceDescriptor }.getOrNull()
        if (descriptor != ISpaceCallback.DESCRIPTOR) return done("callback_mismatch")
        val service = SpaceBinder.get(applicationContext)
        // Keep the service component bound from the application context so the binder's process
        // has a live service after this activity finishes.
        keepBound(applicationContext)
        // The client negotiates from our version (docs/09 §5.3); its own range is traced for diagnostics.
        val client = "client=${intent.getIntExtra(SpaceProtocol.EXTRA_PROTOCOL, -1)}/${intent.getIntExtra(SpaceProtocol.EXTRA_PROTOCOL_MIN, -1)}"
        val sent = runCatching { ISpaceCallback.Stub.asInterface(binder).onConnected(service, SpaceProtocol.VERSION) }
        done("connect $client ${sent.fold({ "ok" }, SpaceTrace::failure)}")
    }

    private fun start(target: Intent?, what: String) {
        if (target == null) return done("$what target=absent")
        val sent = runCatching { startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        done("$what ${sent.fold({ "ok" }, SpaceTrace::failure)}")
    }

    private fun done(result: String) {
        SpaceTrace.event(this, "relay_done", result)
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    private companion object {
        @Volatile var bound = false
        fun keepBound(context: Context) {
            if (bound) return
            bound = context.bindService(Intent(context, SpaceService::class.java), object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) = Unit
                override fun onServiceDisconnected(name: ComponentName) { bound = false }
            }, Context.BIND_AUTO_CREATE)
        }
    }
}
