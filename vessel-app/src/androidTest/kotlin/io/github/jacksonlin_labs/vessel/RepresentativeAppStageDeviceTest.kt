/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.core.env.InstanceStorage
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Staging for the R07 representative-app driver (a maintainer-side device driver, not part of this repository),
 * which uses the product UI between invocations. Stages (`-e stage`):
 * - `clear`: no instances, no import task, onboarding done, Chinese UI.
 * - `add -e apk <file(s) under files/r07-apks, comma-separated> -e name <instance name>`: the product import pipeline
 *   that follows file selection in the UI (prepare, review, name, commit), then the task is closed.
 * - `second -e pkg <package>`: an empty second instance of an added app.
 * - `intent -e pkg <package> -e cls <activity> -e action <action> [-e data <uri>]`: start that guest Activity with the action.
 * - `net [-e proxy <pkg>] [-e exit <pkg> -e port <n> [-e autostart false]] [-e direct <pkg>] [-e clear true]`: network isolation policy and exit.
 * - `inspect -e pkg <package> [-e needle <text>]`: per instance, where its data lives and which of
 *   its files contain the needle, written to files/r07/inspect.txt (data placement and separation).
 * Third-party APKs stay in the app's private files (never committed, docs/11 §2 D4).
 */
@RunWith(AndroidJUnit4::class)
class RepresentativeAppStageDeviceTest {
    @Test fun stage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName.endsWith(".validation"))
        val args = InstrumentationRegistry.getArguments()
        val stage = args.getString("stage")
        assumeTrue("run with -e stage clear|add|second|inspect", stage != null)
        val library = GuestLibrary(context); val session = ImportSession.get(context)
        val out = File(context.filesDir, "r07").apply { mkdirs() }
        fun records() = VesselServer.packages { it.list() }.map(GuestRecord::fromBundle)
        when (stage) {
            "clear" -> {
                runCatching { session.cancel() }
                library.list().forEach(library::uninstall)
                L.setLanguage(context, "zh")
                context.getSharedPreferences("library", 0).edit().clear().putBoolean("introduced", true).commit()
                assertTrue(library.list().isEmpty())
            }
            "add" -> {
                // A split set (base + config splits) is passed comma-separated.
                val apks = checkNotNull(args.getString("apk")).split(',').map { File(File(context.filesDir, "r07-apks"), it) }
                apks.forEach { assertTrue("missing $it", it.isFile) }
                runCatching { session.cancel() }
                session.start(apks.map { it.path }, false)
                fun await(vararg phases: String): String {
                    val end = SystemClock.uptimeMillis() + 120_000
                    while (session.snapshot().optString("phase") !in phases && SystemClock.uptimeMillis() < end) SystemClock.sleep(200)
                    return session.snapshot().optString("phase")
                }
                val reviewed = await("review", "failed")
                File(out, "add-review.txt").writeText(session.snapshot().toString(2))
                assertEquals(session.snapshot().optString("error"), "review", reviewed)
                if (!session.snapshot().optBoolean("allowed")) fail("refused: " + session.snapshot().optString("reviewEn"))
                session.setName(args.getString("name").orEmpty())
                session.commit()
                assertEquals(session.snapshot().optString("error"), "success", await("success", "commit_failed"))
                session.cancel()
            }
            "intent" -> {
                // Network space N0 (a): start one guest Activity with an action (Clash Meta's
                // ExternalControlActivity + START_CLASH) the way the library launches a guest.
                val guest = library.list().first { it.pkg.packageName == args.getString("pkg") }
                val spec = io.github.jacksonlin_labs.vessel.client.app.GuestAppSpec.from(guest.pkg, guest.apk.absolutePath, guest.abi, guest.splits.map { it.absolutePath })
                val env = io.github.jacksonlin_labs.vessel.core.env.VEnvironment(File(context.filesDir, "vessel"))
                io.github.jacksonlin_labs.vessel.client.activity.VActivityManager.install(context)
                io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry.remember(
                    io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry.Ref(guest.vuid, spec, env, guest.userId))
                val intent = android.content.Intent(args.getString("action"))
                    .setClassName(guest.pkg.packageName, checkNotNull(args.getString("cls")))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                args.getString("data")?.let { intent.data = android.net.Uri.parse(it) }
                assertTrue(io.github.jacksonlin_labs.vessel.client.activity.VActivityManager.startActivity(context, intent, guest.vuid, spec, env, guest.userId))
                // Instrumentation teardown ends the app's processes; keep them while the driver observes.
                SystemClock.sleep(args.getString("wait")?.toLongOrNull() ?: 0L)
            }
            "net" -> {
                // Network isolation (docs/10 §12.4) until its settings page exists: -e proxy <pkg>
                // makes that instance PROXY; -e exit <pkg> -e port <n> makes that instance the exit;
                // -e direct <pkg> resets one; -e clear true removes the exit.
                fun vuidOf(pkg: String) = library.list().first { it.pkg.packageName == pkg }.vuid.value
                args.getString("exit")?.let { pkg ->
                    VesselServer.net { it.setEgress(android.os.Bundle().apply {
                        putString("kind", "app"); putInt("vuid", vuidOf(pkg)); putInt("port", args.getString("port")?.toInt() ?: 7890); putBoolean("autoStart", args.getString("autostart") != "false")
                    }) }
                }
                args.getString("proxy")?.let { pkg -> VesselServer.net { it.setPolicy(vuidOf(pkg), 1) } }
                args.getString("direct")?.let { pkg -> VesselServer.net { it.setPolicy(vuidOf(pkg), 0) } }
                if (args.getString("clear") == "true") VesselServer.net { it.setEgress(null) }
                File(out, "net.txt").writeText(VesselServer.net { it.status() }.keySet().joinToString("\n") { k -> "$k=${VesselServer.net { s -> s.status() }.get(k)}" })
            }
            "second" -> {
                val first = library.list().first { it.pkg.packageName == args.getString("pkg") }
                assertNotNull(VesselServer.packages { it.createInstance(first.vuid.value, UUID.randomUUID().toString()) })
            }
            else -> {
                assertEquals("inspect", stage)
                val needle = args.getString("needle")
                val report = StringBuilder()
                for (r in records().filter { it.packageName == args.getString("pkg") }) {
                    val roots = InstanceStorage(r.env, r.userId, r.packageName).dataRoots
                    report.append("instance vuid=${r.vuid} name=${r.displayName} user=${r.userId}\n")
                    for (root in roots) {
                        val files = root.walkTopDown().filter { it.isFile }.toList()
                        report.append("  ${root.path.removePrefix(context.filesDir.path)}: ${files.size} files, ${files.sumOf { it.length() }} bytes\n")
                        if (needle != null) files.filter { f -> f.length() < 8_000_000 && runCatching { f.readBytes().toString(Charsets.ISO_8859_1).contains(needle) || f.readText().contains(needle) }.getOrDefault(false) }
                            .forEach { report.append("    contains needle: ${it.path.removePrefix(root.path)}\n") }
                    }
                }
                File(out, "inspect.txt").writeText(report.toString())
            }
        }
    }
}
