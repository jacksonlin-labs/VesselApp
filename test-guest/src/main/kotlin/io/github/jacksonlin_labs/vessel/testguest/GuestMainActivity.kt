/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.testguest

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.widget.TextView
import java.io.File

/**
 * The trivial guest Activity for the gate-G0 end-to-end test .
 * When Vessel launches it inside a `:pN` stub process, reaching [onResume] is "first frame" —
 * the G0 success condition.
 *
 * Because the guest runs in a different process from the instrumentation, it signals success
 * across the process boundary by writing a marker file whose absolute path the launcher passes
 * in the launch intent. The path points into the host app's own storage (same Linux UID), so it
 * is reachable without depending on filesystem redirection, which Phase 0 does not yet enable.
 */
class GuestMainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.getStringExtra("r05.grantTo")?.let { target ->
            require(target == "io.github.jacksonlin_labs.vessel.validation")
            val source = android.net.Uri.parse("content://$packageName.importsource/source.apk")
            if (intent.getBooleanExtra("r05.revoke", false)) revokeUriPermission(target, source, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            else grantUriPermission(target, source, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            finish(); return
        }
        val finishBeforeResume = File(filesDir, "finish-before-resume")
        if (finishBeforeResume.exists()) { finishBeforeResume.delete(); finish(); return }
        setContentView(TextView(this).apply { text = "Vessel test guest" })
    }

    private var sessionProbe: SessionProbe? = null
    @Deprecated("Test fixture activity result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        sessionProbe?.onResult(requestCode, resultCode, data)
    }
    override fun onDestroy() { sessionProbe?.close(); super.onDestroy() }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        intent.getStringExtra(EXTRA_ISOLATED_MARKER)?.let { marker ->
            try {
                intent.getStringExtra(EXTRA_ISOLATED_OPS).orEmpty().split(',').filter { it.isNotEmpty() }.forEach { op ->
                    val name = op.substringAfter(':')
                    when (op.substringBefore(':')) {
                        "bind" -> IsolatedDriver.bind(this, name, marker)
                        "unbind" -> IsolatedDriver.unbind(this, name, marker)
                        else -> error("unknown isolated op: $op")
                    }
                }
            } finally {
                intent.removeExtra(EXTRA_ISOLATED_MARKER)
                intent.removeExtra(EXTRA_ISOLATED_OPS)
            }
        }
        if (intent.hasExtra("vessel.test.net_probe")) {
            NetProbe.run(this, intent)
            intent.removeExtra("vessel.test.net_probe")
        }
        if (intent.hasExtra("r05.marker") && sessionProbe == null) {
            sessionProbe = SessionProbe(this).also { it.run(intent) }
        }
        intent.getStringExtra("notificationProbe")?.let { NotificationProbe.run(this, it) }
        intent?.getStringExtra("vessel.test.storage_marker")?.let { marker ->
            File(marker).writeText(StorageProbe.run(this, intent.getStringExtra("vessel.test.storage_value")!!))
        }
        intent?.getStringExtra(EXTRA_MARKER)?.let { marker ->
            // "resumed:<pkg>:<pid>:<dataDir>" — pid and dataDir let a multi-clone test prove that two
            // instances of one package run in distinct processes with distinct private storage.
            runCatching { File(marker).writeText("resumed:$packageName:${Process.myPid()}:${applicationInfo.dataDir}") }
                .onFailure { android.util.Log.e("VesselTestGuest", "marker write failed", it) }
        }
        // P1.2: a guest starting its own Service exercises the service multiplexer end to end.
        intent?.getStringExtra(GuestService.EXTRA_MARKER)?.let { svcMarker ->
            startService(
                Intent(this, GuestService::class.java).putExtra(GuestService.EXTRA_MARKER, svcMarker),
            )
        }
        // P1.2: a guest promoting its Service to the foreground exercises FGS-type support.
        intent?.getStringExtra(GuestService.EXTRA_FGS_MARKER)?.let { fgsMarker ->
            startService(
                Intent(this, GuestService::class.java).putExtra(GuestService.EXTRA_FGS_MARKER, fgsMarker),
            )
        }
        // P2.3: a guest holding a dataSync FGS past its Android 15 budget, never handling onTimeout.
        intent?.getStringExtra(GuestService.EXTRA_FGS_HOLD_MARKER)?.let { holdMarker ->
            startForegroundService(
                Intent(this, GuestService::class.java)
                    .putExtra(GuestService.EXTRA_FGS_HOLD_MARKER, holdMarker)
                    .putExtra(GuestService.EXTRA_DESTROY_MARKER, intent.getStringExtra(GuestService.EXTRA_DESTROY_MARKER)),
            )
        }
        // P2.3: background work that outlives this Activity (the freezer-anchor case).
        intent?.getStringExtra(GuestService.EXTRA_BG_MARKER)?.let { bgMarker ->
            startService(Intent(this, GuestService::class.java).putExtra(GuestService.EXTRA_BG_MARKER, bgMarker))
            finish()
        }
        // P2.6: the detection-honesty probes — what a guest (or a detection SDK inside it) observes.
        intent?.getStringExtra(EXTRA_DETECT_MARKER)?.let { detectMarker ->
            runCatching { File(detectMarker).writeText(DetectionProbes.collect(this).entries.joinToString("\n") { "${it.key}=${it.value}" }) }
                .onFailure { android.util.Log.e("VesselTestGuest", "detect marker write failed", it) }
        }
        intent.getStringExtra(EXTRA_VISIBILITY_MARKER)?.let { marker ->
            runCatching {
                val target = requireNotNull(intent.getStringExtra(EXTRA_VISIBILITY_TARGET))
                val pm = packageManager
                fun found(pkg: String): Boolean = try {
                    pm.getPackageInfo(pkg, 0)
                    true
                } catch (_: PackageManager.NameNotFoundException) {
                    false
                }
                // The UID query retains Vessel alongside the guest (docs/02 §6).
                val host = pm.getPackagesForUid(Process.myUid()).orEmpty().firstOrNull { it != packageName }
                val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val fields = listOf(
                    pm.getInstalledPackages(0).any { it.packageName == target },
                    found(target),
                    pm.queryIntentActivities(launcher, 0).any { it.activityInfo?.packageName == target },
                    host?.let(::found) == true,
                    found("com.android.settings") || found("android"),
                )
                File(marker).writeText(fields.joinToString("|") { if (it) "1" else "0" })
            }.onFailure { android.util.Log.e("VesselTestGuest", "visibility marker write failed", it) }
            intent.removeExtra(EXTRA_VISIBILITY_MARKER)
            intent.removeExtra(EXTRA_VISIBILITY_TARGET)
        }
        // P1.3: the guest's content providers must have been installed + run their onCreate before
        // this Application/Activity (same process).
        intent?.getStringExtra(EXTRA_PROVIDER_MARKER)?.let { providerMarker ->
            runCatching { File(providerMarker).writeText("provider:${GuestProvider.created}:$packageName") }
        }
        // P1.4: the guest inherits the host's held permissions (shared UID), and its AppOps calls
        // carry the host identity. checkSelfPermission(INTERNET) should be GRANTED (0); an AppOps
        // check for the guest's own package should not be MODE_ERRORED (2).
        intent?.getStringExtra(EXTRA_PERM_MARKER)?.let { permMarker ->
            val perm = checkSelfPermission(android.Manifest.permission.INTERNET)
            val appops = runCatching {
                // "android:vibrate" is the op's string name (the public OPSTR_* constant is hidden).
                getSystemService(android.app.AppOpsManager::class.java)
                    .unsafeCheckOpNoThrow("android:vibrate", Process.myUid(), packageName)
            }.getOrDefault(Int.MIN_VALUE)
            runCatching { File(permMarker).writeText("perm:$perm:appops:$appops:$packageName") }
        }
        // docs/02 §5: a guest's explicit broadcast to its own receiver, and a broadcast PendingIntent
        // for it fired by the system — neither reaches a guest receiver unless Vessel reroutes it.
        intent?.getStringExtra(EXTRA_EXPLICIT_BROADCAST_MARKER)?.let { m ->
            sendBroadcast(Intent(this, GuestReceiver::class.java).putExtra(GuestReceiver.EXTRA_MARKER, m))
        }
        intent?.getStringExtra(EXTRA_PENDING_BROADCAST_MARKER)?.let { m ->
            val target = Intent(this, GuestReceiver::class.java).putExtra(GuestReceiver.EXTRA_MARKER, m)
            android.app.PendingIntent.getBroadcast(this, 7, target, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT).send()
        }
        // docs/01 §2: a Service and an Activity in the guest's other processes. The bind reports what
        // the guest's connection heard (the component name) and what the remote binder answered.
        intent?.getStringExtra(EXTRA_REMOTE_BIND_MARKER)?.let { m ->
            bindService(Intent(this, GuestRemoteService::class.java), object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    val data = android.os.Parcel.obtain()
                    val reply = android.os.Parcel.obtain()
                    try {
                        service?.transact(GuestRemoteService.WHO, data, reply, 0)
                        // '|'-separated: component and process names contain ':'.
                        val line = "remote-bind|${name?.flattenToShortString()}|${reply.readInt()}|${reply.readString()}|" +
                            "${Process.myPid()}|${android.app.Application.getProcessName()}"
                        File(m).writeText(line)
                    } finally {
                        data.recycle(); reply.recycle()
                    }
                }
                override fun onServiceDisconnected(name: ComponentName?) {}
            }, Context.BIND_AUTO_CREATE)
        }
        intent?.getStringExtra(EXTRA_REMOTE_ACTIVITY_MARKER)?.let { m ->
            startActivity(Intent(this, GuestRemoteActivity::class.java).putExtra(EXTRA_MARKER, m))
        }
        // P1.2: a guest binding its own Service exercises the bound-service path; the Service's
        // onBind (which writes the marker) runs inside Vessel from the guest classloader.
        intent?.getStringExtra(GuestService.EXTRA_BIND_MARKER)?.let { bindMarker ->
            bindService(
                Intent(this, GuestService::class.java).putExtra(GuestService.EXTRA_BIND_MARKER, bindMarker),
                connection,
                Context.BIND_AUTO_CREATE,
            )
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {}
        override fun onServiceDisconnected(name: ComponentName?) {}
    }

    companion object {
        /** Launch-intent extra carrying the absolute path of the first-frame marker file. */
        const val EXTRA_MARKER = "vessel.test.marker"

        /** Launch-intent extra: the Activity reports whether the guest's providers installed + ran. */
        const val EXTRA_PROVIDER_MARKER = "vessel.test.provider_marker"

        /** Launch-intent extra: the Activity writes the detection-honesty probe results here. */
        const val EXTRA_DETECT_MARKER = "vessel.test.detect_marker"

        /** Launch-intent extras: report phone-app query visibility for the supplied target. */
        const val EXTRA_VISIBILITY_MARKER = "vessel.test.visibility_marker"
        const val EXTRA_VISIBILITY_TARGET = "vessel.test.visibility_target"

        /** Launch-intent extra: the Activity reports its permission + AppOps check results. */
        const val EXTRA_PERM_MARKER = "vessel.test.perm_marker"

        /** Launch-intent extras: send an explicit broadcast / fire a broadcast PendingIntent to [GuestReceiver]. */
        const val EXTRA_EXPLICIT_BROADCAST_MARKER = "vessel.test.explicit_bcast_marker"
        const val EXTRA_PENDING_BROADCAST_MARKER = "vessel.test.pending_bcast_marker"

        /** Launch-intent extras: bind the `:remote` Service / start the `:remote2` Activity. */
        const val EXTRA_REMOTE_BIND_MARKER = "vessel.test.remote_bind_marker"
        const val EXTRA_REMOTE_ACTIVITY_MARKER = "vessel.test.remote_activity_marker"

        /** Launch-intent extras: perform isolated-service operations and append their events. */
        const val EXTRA_ISOLATED_MARKER = "vessel.test.isolated_marker"
        const val EXTRA_ISOLATED_OPS = "vessel.test.isolated_ops"
    }
}
