/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.app.ActivityManager
import android.content.Intent
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.server.ServerVuids
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import io.github.jacksonlin_labs.vessel.pm.install.ArscApkParser
import io.github.jacksonlin_labs.vessel.pm.install.CapabilityPresentation
import io.github.jacksonlin_labs.vessel.pm.install.CapabilityStatus
import io.github.jacksonlin_labs.vessel.pm.install.InstallPolicy
import io.github.jacksonlin_labs.vessel.pm.install.InstallResult
import io.github.jacksonlin_labs.vessel.pm.install.PackageInstaller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The app-corpus regression smoke suite (docs/05 §3), driven by [AppCorpus].
 * For every corpus app: the install pipeline accepts it, it classifies honestly, and — unless it is
 * refused — its launcher Activity reaches first frame inside Vessel, then (a real app) posts a
 * notification, survives a configuration change, and goes to the background and back ([deeperChecks]). The bundled guest signals first
 * frame itself; a real app's first frame (or crash) is reported by the engine
 * ([FirstFrameProbe][io.github.jacksonlin_labs.vessel.client.activity.FirstFrameProbe]).
 *
 * Every outcome is written to `vessel-corpus-results-API<sdk>.txt` under the host's external files
 * dir — the per-API pass rate a port is accepted on (a release is supported when its pass rate
 * matches the previous one's, docs/05 §3). The bundled entry must pass; for the discovered set the
 * run asserts the optional `-e corpusMinPass <n>` floor.
 */
@BetaWatch
@RunWith(AndroidJUnit4::class)
class CorpusSmokeTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val targetContext get() = instrumentation.targetContext
    private val vuids = ServerVuids

    /** One app's result; [passed] means it behaved as the capability contract says it should. */
    private data class Outcome(val name: String, val status: CapabilityStatus?, val result: String, val passed: Boolean)

    @Test fun corpus_apps_install_classify_and_launchable_ones_reach_first_frame() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)
        // The notification check posts from each guest; a runtime permission from Android 13.
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(targetContext.packageName, "android.permission.POST_NOTIFICATIONS")
        GuestTestSupport.stopGuests(targetContext)
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")

        val entries = AppCorpus.all(targetContext)
        assertTrue("corpus must have at least the committed entry", entries.isNotEmpty())

        val runRoot = File(targetContext.filesDir, "vessel-corpus-run").also { it.deleteRecursively() }
        val outcomes = ArrayList<Outcome>()
        try {
            for (entry in entries) {
                val outcome = runCatching { if (entry.bundled) smokeBundled(entry) else smokeDiscovered(entry, runRoot) }
                    .getOrElse { Outcome(entry.name, null, "error: ${it.message}", passed = false) }
                Log.i(TAG, "corpus ${outcome.name}: ${outcome.status} ${outcome.result} pass=${outcome.passed}")
                outcomes += outcome
            }
        } finally {
            killGuestProcesses()
            runRoot.deleteRecursively()
        }
        writeReport(outcomes)

        outcomes.filter { o -> entries.first { it.name == o.name }.bundled }.forEach {
            assertTrue("bundled corpus entry failed: $it", it.passed)
        }
        val discovered = outcomes.filterNot { o -> entries.first { it.name == o.name }.bundled }
        val floor = InstrumentationRegistry.getArguments().getString("corpusMinPass")?.toIntOrNull()
        if (floor != null) {
            val passed = discovered.count { it.passed }
            assertTrue("corpus pass count $passed/${discovered.size} is below the floor $floor: $discovered", passed >= floor)
        }
    }

    private fun smokeBundled(entry: AppCorpus.Entry): Outcome {
        val apk = entry.apkFile(targetContext)
        val root = File(targetContext.cacheDir, "corpus-${entry.name}-${System.nanoTime()}")
        try {
            val installed = installer(root).installFromApk(apk)
            assertTrue("did not install: $installed", installed is InstallResult.Installed)
            installed as InstallResult.Installed
            val status = statusOf(installed)
            assertEquals("unexpected capability", entry.expected, status)
            val (shared, env) = GuestTestSupport.shared(targetContext)
            val marker = File(targetContext.cacheDir, "corpus-ff-${System.nanoTime()}").also { it.delete() }
            GuestRegistry.register(GuestRegistry.Ref(shared.vuid, GuestTestSupport.specOf(shared), env, GuestTestSupport.USER_ID))
            try {
                val launch = Intent()
                    .setClassName(entry.name, entry.launcherActivity!!)
                    .putExtra(GuestTestSupport.GUEST_MARKER_EXTRA, marker.absolutePath)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                VActivityManager.startActivity(targetContext, launch, shared.vuid, GuestTestSupport.specOf(shared), env, GuestTestSupport.USER_ID)
                val ok = await(45_000L) { marker.exists() && marker.length() > 0 }
                return Outcome(entry.name, status, if (ok) "first-frame" else "no first frame", ok)
            } finally {
                GuestRegistry.unregister(entry.name)
                marker.delete()
            }
        } finally {
            apk.delete()
            root.deleteRecursively()
        }
    }

    private fun smokeDiscovered(entry: AppCorpus.Entry, runRoot: File): Outcome {
        val root = File(runRoot, entry.name)
        val env = VEnvironment(root)
        val installed = installer(root).installFromApk(entry.apkFile(targetContext))
        if (installed !is InstallResult.Installed) {
            // A refusal at install is honest behaviour, not a failure.
            val refused = installed is InstallResult.Refused
            return Outcome(entry.name, if (refused) CapabilityStatus.REFUSED else null, "install: $installed", refused)
        }
        val status = statusOf(installed)
        if (status == CapabilityStatus.REFUSED) return Outcome(entry.name, status, "refused at classification", true)

        val launcher = installed.pkg.components.firstOrNull { it.isLauncher }?.runnableClassName
            ?: return Outcome(entry.name, status, "no launcher activity (install-only)", true)
        val spec = GuestTestSupport.specOf(installed)
        val report = File(targetContext.cacheDir, "corpus-ff-${entry.name}-${System.nanoTime()}").also { it.delete() }
        GuestRegistry.register(GuestRegistry.Ref(installed.vuid, spec, env, GuestTestSupport.USER_ID))
        try {
            val launch = Intent()
                .setClassName(installed.pkg.packageName, launcher)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            val started = VActivityManager.startActivity(
                targetContext, launch, installed.vuid, spec, env, GuestTestSupport.USER_ID, firstFrameReport = report.absolutePath,
            )
            if (!started) return Outcome(entry.name, status, "no stub slot", false)
            await(45_000L) { report.exists() && report.length() > 0 }
            val text = if (report.exists()) report.readText() else "timeout (no first frame, no crash report)"
            val why = InstallPolicy.classify(installed.pkg, GuestTestSupport.deviceProfile()).limitations
            val partial = if (why.isEmpty()) "" else " | partial: " + why.joinToString(" / ")
            if (!text.startsWith("resumed:")) return Outcome(entry.name, status, text + partial, false)
            val checks = deeperChecks(File("${report.path}.log"), text.split(":")[2].toInt())
            val failed = checks.filterValues { it != "ok" }
            val summary = " | checks: " + checks.entries.joinToString(" ") { (k, v) -> "$k=$v" }
            return Outcome(entry.name, status, text + summary + partial, failed.isEmpty())
        } finally {
            GuestRegistry.unregister(installed.pkg.packageName)
            report.delete()
            File("${report.path}.log").delete()
            // Each app from clean slots: its tasks would otherwise be restored into a slot the next
            // app is given, and the two collide (timeouts that are the harness's, not the app's).
            GuestTestSupport.stopGuests(targetContext)
        }
    }

    /**
     * The per-app steps beyond first frame (docs/05 §3), read from the engine probe's journal
     * (`FirstFrameProbe`): the guest posted a notification from its own context; it survives a
     * configuration change (night mode — applies whatever orientation the app locks); it goes to the
     * background and comes back to the foreground. Each is `ok` or what went wrong.
     */
    private fun deeperChecks(journal: File, pid: Int): Map<String, String> {
        fun lines() = if (journal.exists()) journal.readLines() else emptyList()
        fun alive() = am.runningAppProcesses?.any { it.pid == pid } == true
        fun crash() = lines().firstOrNull { it.startsWith("crash ") }
        fun after(mark: Int, prefix: String) = lines().drop(mark).any { it.startsWith(prefix) }
        val out = LinkedHashMap<String, String>()

        await(10_000L) { lines().any { it.startsWith("notify ") } }
        out["notify"] = lines().firstOrNull { it.startsWith("notify ") }?.removePrefix("notify ")?.replace(' ', '_') ?: "no-report"

        var mark = lines().size
        shell("cmd uimode night yes")
        val night = await(15_000L) { after(mark, "config night=yes") || crash() != null || !alive() }
        mark = lines().size
        shell("cmd uimode night no")
        val day = await(15_000L) { after(mark, "config night=no") || crash() != null || !alive() }
        out["config"] = when {
            crash() != null -> "crash"
            !alive() -> "died"
            !(night && day) -> "no-callback"
            else -> "ok"
        }

        mark = lines().size
        shell("input keyevent KEYCODE_HOME")
        val stopped = await(10_000L) { after(mark, "stop ") }
        mark = lines().size
        val task = am.appTasks.firstOrNull { it.taskInfo?.baseIntent?.component?.className?.startsWith(STUB_PREFIX) == true }
        runCatching { task?.moveToFront() }
        val resumed = await(15_000L) { after(mark, "resume ") }
        out["bgfg"] = when {
            crash() != null -> "crash"
            !alive() -> "died"
            !stopped -> "no-stop"
            !resumed -> "no-resume"
            else -> "ok"
        }
        return out
    }

    private val am get() = targetContext.getSystemService(ActivityManager::class.java)

    private fun shell(command: String) {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    }

    private fun installer(root: File) = PackageInstaller(
        parser = ArscApkParser(),
        env = VEnvironment(root),
        vuids = vuids,
        device = GuestTestSupport.deviceProfile(),
    )

    private fun statusOf(installed: InstallResult.Installed): CapabilityStatus =
        CapabilityPresentation.present(InstallPolicy.classify(installed.pkg, GuestTestSupport.deviceProfile())).status

    private fun writeReport(outcomes: List<Outcome>) {
        val dir = targetContext.getExternalFilesDir(null) ?: return
        val passed = outcomes.count { it.passed }
        val lines = listOf("API ${Build.VERSION.SDK_INT} ${Build.FINGERPRINT}", "pass $passed/${outcomes.size}") +
            outcomes.map { "${if (it.passed) "PASS" else "FAIL"}\t${it.name}\t${it.status}\t${it.result}" }
        File(dir, "vessel-corpus-results-API${Build.VERSION.SDK_INT}.txt").writeText(lines.joinToString("\n"))
    }

    /**
     * End every guest the run started: remove their stub tasks first (a killed process with a live
     * top Activity is restarted by the system, replaying a launch whose APK this run deletes), then
     * kill the host's `:pN` processes (same UID), so later tests start from fresh slots.
     */
    private fun killGuestProcesses() {
        val am = targetContext.getSystemService(ActivityManager::class.java)
        am.appTasks.filter { it.taskInfo?.baseIntent?.component?.className?.startsWith(STUB_PREFIX) == true }
            .forEach { runCatching { it.finishAndRemoveTask() } }
        am.runningAppProcesses?.filter { it.processName.startsWith("${targetContext.packageName}:p") }
            ?.forEach { Process.killProcess(it.pid) }
    }

    private fun await(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            SystemClock.sleep(300)
        }
        return condition()
    }

    private companion object {
        const val TAG = "VesselCorpus"
        const val STUB_PREFIX = "io.github.jacksonlin_labs.vessel.client.activity.stub."
    }
}
