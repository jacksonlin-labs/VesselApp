/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Bundle
import android.os.UserManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.jacksonlin_labs.vessel.core.env.RuntimeMode

/**
 * Stage-A lab (debug builds only): runs one relay experiment per op, from a button or from adb:
 *
 *   adb shell am start -n <appId>/io.github.jacksonlin_labs.vessel.profile.SpaceLabActivity --es op connect
 *   ... --es op add --es pkg <package>      (status, setup, connect, state, apps, add, launchService,
 *                                            launchPending, launchLauncher, launchRelay, launch, remove,
 *                                            account, accountSettings, play, refresh, wipe --es confirm wipe)
 *
 * Every result goes to the screen and to SpaceTrace (`adb logcat -s VesselSpace`).
 */
class SpaceLabActivity : Activity() {

    private lateinit var out: TextView
    private lateinit var pkgField: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        out = TextView(this).apply { textSize = 13f; setTextIsSelectable(true) }
        pkgField = EditText(this).apply { hint = "package"; setSingleLine() }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 96, 32, 32) }
        column.addView(pkgField)
        val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (op in OPS) row.addView(Button(this).apply { text = op; isAllCaps = false; setOnClickListener { run(op, pkgField.text.toString().ifBlank { null }, null) } })
        column.addView(row); column.addView(out)
        setContentView(ScrollView(this).apply { addView(column) })
        if (savedInstanceState == null) handle(intent) // a recreated lab must not replay its launch op
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handle(intent) }

    private fun handle(intent: Intent) {
        val op = intent.getStringExtra("op") ?: return
        val pkg = intent.getStringExtra(SpaceProtocol.EXTRA_PACKAGE)
        pkg?.let { pkgField.setText(it) }
        run(op, pkg, intent.getStringExtra("confirm"))
    }

    private fun report(op: String, text: String) {
        SpaceTrace.event(this, "lab", "op=$op $text")
        out.append("[$op] $text\n")
    }

    private fun run(op: String, pkg: String?, confirm: String?) {
        when (op) {
            "status" -> {
                val probe = SpaceAvailability.probe(this)
                val users = getSystemService(UserManager::class.java)
                val space = SpaceAvailability.spaceUser(this)
                report(op, "mode=${RuntimeMode.of(this)} probe=$probe infer=${SpaceAvailability.infer(probe)} profiles=${users.userProfiles} " +
                    "space=$space quiet=${space?.let { users.isQuietModeEnabled(it) }} routes=${SpaceClient.routes(this)} connected=${SpaceClient.service != null} " +
                    "appsChanged=${SpaceClient.appsChangedCount} status=${SpaceStore(this).status().phase} lastFailure=${SpaceClient.lastFailure?.wire}")
            }
            "setup" -> startActivity(Intent(this, SpaceSetupActivity::class.java)).also { report(op, "opened") }
            "launchRelay" -> report(op, SpaceClient.relay(this, SpaceProtocol.OP_LAUNCH, pkg)?.wire ?: "sent")
            "account" -> report(op, SpaceClient.relay(this, SpaceProtocol.OP_ACCOUNT)?.wire ?: "sent")
            "accountSettings" -> report(op, SpaceClient.relay(this, SpaceProtocol.OP_ACCOUNT_SETTINGS)?.wire ?: "sent")
            "play" -> report(op, SpaceClient.relay(this, SpaceProtocol.OP_PLAY, pkg)?.wire ?: "sent")
            "launch" -> report(op, SpaceClient.launch(this, requireNotNull(pkg))?.wire ?: "sent")
            "refresh" -> SpaceSync.refresh(this) { snap ->
                report(op, "phase=${snap.status.phase} live=${snap.live} failure=${snap.failure?.wire} rows=${snap.rows.map { "${it.packageName}:${it.state.column}" }} " +
                    "restrictions=${snap.restrictions} accounts=${snap.status.accountCount} play=${snap.status.playEnabled} protocol=${snap.status.protocolVersion}")
            }
            "launchLauncher" -> report(op, runCatching {
                val user = SpaceAvailability.spaceUser(this) ?: return report(op, "no_space")
                val apps = getSystemService(LauncherApps::class.java)
                val component = apps.getActivityList(pkg, user).firstOrNull()?.componentName ?: return report(op, "not_listed")
                apps.startMainActivity(component, user, null, null); "sent $component"
            }.getOrElse(SpaceTrace::failure))
            else -> SpaceClient.connect(this) { outcome ->
                val service = when (outcome) {
                    is SpaceClient.Outcome.Failed -> return@connect report(op, "connect=${outcome.code.wire}")
                    is SpaceClient.Outcome.Ok -> outcome.value
                }
                if (op == "connect") return@connect report(op, "ok protocol=${SpaceClient.negotiated} ms=${SpaceClient.lastHandshakeMs}")
                report(op, runCatching { call(service, op, pkg, confirm) }.getOrElse(SpaceTrace::failure))
            }
        }
    }

    private fun call(service: ISpaceService, op: String, pkg: String?, confirm: String?): String = when (op) {
        "state" -> service.state().let { b -> b.keySet().sorted().joinToString(" ") { "$it=${@Suppress("DEPRECATION") b.get(it)}" } }
        "apps" -> service.listApps().joinToString("\n") { "${it.getString("pkg")} system=${it.getBoolean("system")} vessel=${it.getBoolean("addedByVessel")}" }
        "add" -> service.addFromDevice(requireNotNull(pkg)).summary()
        "launchService" -> service.launch(requireNotNull(pkg)).summary()
        "remove" -> service.remove(requireNotNull(pkg)).summary()
        "launchPending" -> {
            val intent = service.launchIntent(requireNotNull(pkg)) ?: return "not_installed"
            val options = ActivityOptions.makeBasic().apply {
                @Suppress("DEPRECATION")
                if (Build.VERSION.SDK_INT >= 34) setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            }
            intent.send(this, 0, null, null, null, null, options.toBundle()); "sent"
        }
        "wipe" -> if (confirm == "wipe") { service.wipeSpace(); "wipe_sent" } else "refused: pass --es confirm wipe"
        else -> "unknown op"
    }

    private fun Bundle.summary() = "${getString(SpaceProtocol.CODE)} ${getString(SpaceProtocol.DETAIL).orEmpty()}".trim()

    private companion object {
        val OPS = listOf("status", "setup", "connect", "state", "apps", "add", "launchService", "launchPending",
            "launchLauncher", "launchRelay", "launch", "remove", "account", "accountSettings", "play", "refresh")
    }
}
