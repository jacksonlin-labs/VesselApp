/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import io.github.jacksonlin_labs.vessel.pm.install.ApkSources
import io.github.jacksonlin_labs.vessel.pm.install.CapabilityPresentation
import io.github.jacksonlin_labs.vessel.pm.install.CapabilityStatus
import io.github.jacksonlin_labs.vessel.pm.install.AppOrigin
import io.github.jacksonlin_labs.vessel.pm.install.SpacePlacement
import io.github.jacksonlin_labs.vessel.profile.SpaceStore
import io.github.jacksonlin_labs.vessel.profile.SystemRecordState
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors

/** One application-owned import. Disk state survives Activity/process recreation; commit is idempotent. */
internal class ImportSession internal constructor(private val context: Context, private val availableBytes: (File) -> Long = { it.usableSpace }) {
    private val executor = Executors.newSingleThreadExecutor()
    private val stateFile = AtomicFile(File(context.filesDir, "import-session.json"))
    @Volatile private var cancelled = false
    @Volatile var running = false; private set
    @Volatile var revision = 0; private set
    @Volatile private var state: JSONObject = load()
    @Synchronized fun snapshot(): JSONObject = JSONObject(state.toString())
    private fun load(): JSONObject = runCatching {
        if (!stateFile.baseFile.exists()) JSONObject() else stateFile.openRead().bufferedReader().use { JSONObject(it.readText()) }
    }.getOrElse { JSONObject().put("phase", "failed").put("error", L.text("无法恢复上次添加记录，请取消后重新选择安装包。", "Cannot restore the previous import record. Cancel and select the APKs again.")) }
    @Synchronized private fun save(next: JSONObject) {
        val stream = stateFile.startWrite()
        try { stream.write(next.toString().toByteArray()); stateFile.finishWrite(stream) }
        catch (error: Exception) { stateFile.failWrite(stream); throw error }
        state = next; revision++
    }
    private fun update(block: (JSONObject) -> Unit) { synchronized(this) { save(snapshot().also(block)) } }
    private fun work(s: JSONObject = snapshot()) = File(File(context.filesDir, "imports"), s.getString("id").also { UUID.fromString(it) })
    @Synchronized fun start(sources: List<String>, uris: Boolean, updatePackage: String? = null) {
        check(!running && state.length() == 0) { L.text("请先完成或取消当前添加", "Complete or cancel the current import first") }
        require(sources.isNotEmpty())
        val id = UUID.randomUUID().toString()
        save(JSONObject().put("id", id).put("sources", JSONArray(sources)).put("uris", uris).put("phase", "reading").put("name", "").put("updatePackage", updatePackage))
        prepare()
    }
    @Synchronized fun prepare() {
        if (running) return
        running = true; cancelled = false
        executor.execute {
            try {
                update { it.put("phase", "reading").remove("error") }
                val s = snapshot(); val dir = work(s); check(dir.mkdirs() || dir.isDirectory)
                val inputs = (0 until s.getJSONArray("sources").length()).map { i ->
                    checkCancel()
                    val source = s.getJSONArray("sources").getString(i)
                    val file = File(dir, "input-$i")
                    val input = if (s.getBoolean("uris")) context.contentResolver.openInputStream(Uri.parse(source)) else File(source).inputStream()
                    checkNotNull(input) { L.text("无法读取所选文件，请重新选择", "Cannot read the selected file. Select it again.") }.use { from -> file.outputStream().use { to ->
                        val buffer = ByteArray(65536)
                        while (true) { checkCancel(); val n = from.read(buffer); if (n < 0) break; requireSpace(dir, n.toLong()); to.write(buffer, 0, n) }
                        to.fd.sync()
                    } }
                    file
                }
                update { it.put("phase", "checking") }
                val apks = ApkSources.expand(inputs, dir, ::checkCancel, ::requireSpace)
                val library = GuestLibrary(context)
                val (pkg, classification) = library.classify(apks).getOrThrow()
                val display = CapabilityPresentation.present(classification)
                val updatePackage = s.optString("updatePackage").takeIf { it.isNotEmpty() }
                val updateReview = updatePackage?.let { library.previewUpdate(it, apks) }
                if (updatePackage == null) io.github.jacksonlin_labs.vessel.pm.install.ApkSignatures.verify(
                    library.selectedApks(apks), android.os.Build.VERSION.SDK_INT)
                val count = library.list().count { it.pkg.packageName == pkg.packageName }
                val label = library.previewLabel(apks)
                val placement = if (updatePackage == null) placement(s, pkg, classification) else null
                checkCancel()
                val reviewZh = L.inLanguage(false) { if (updateReview != null) L.text("共享版本：${updateReview.getString("old")} → ${updateReview.getString("new")}\n受影响副本：${instanceNames(updateReview)}\n签名验证通过（SHA-256）：\n${updateReview.getString("signatures")}\n将结束所有副本的运行，保留各自的数据。新版运行后，不承诺回退数据。", "Shared version: ${updateReview.getString("old")} → ${updateReview.getString("new")}\nAffected instances: ${instanceNames(updateReview)}\nSignature verified (SHA-256):\n${updateReview.getString("signatures")}\nAll instances will stop and retain their separate data. Data rollback is not guaranteed after running the new version.") else CapabilityText.headline(display.status) + "\n" + CapabilityText.details(display.details) +
                        if (count >= 2) L.text("\n此应用已有两个副本。请先移除一个。", "\nThis app already has two instances. Remove one first.") else if (count == 1) L.text("\n将创建第二个空白副本；安装包必须与现有版本一致。", "\nA second empty instance will be created. APKs must match the installed version.") else "" }
                val reviewEn = L.inLanguage(true) { if (updateReview != null) L.text("共享版本：${updateReview.getString("old")} → ${updateReview.getString("new")}\n受影响副本：${instanceNames(updateReview)}\n签名验证通过（SHA-256）：\n${updateReview.getString("signatures")}\n将结束所有副本的运行，保留各自的数据。新版运行后，不承诺回退数据。", "Shared version: ${updateReview.getString("old")} → ${updateReview.getString("new")}\nAffected instances: ${instanceNames(updateReview)}\nSignature verified (SHA-256):\n${updateReview.getString("signatures")}\nAll instances will stop and retain their separate data. Data rollback is not guaranteed after running the new version.") else CapabilityText.headline(display.status) + "\n" + CapabilityText.details(display.details) +
                        if (count >= 2) L.text("\n此应用已有两个副本。请先移除一个。", "\nThis app already has two instances. Remove one first.") else if (count == 1) L.text("\n将创建第二个空白副本；安装包必须与现有版本一致。", "\nA second empty instance will be created. APKs must match the installed version.") else "" }
                update { it.put("label", label).put("phase", "review").put("apks", JSONArray(apks.map { f -> f.path }))
                    .put("package", pkg.packageName).put("version", pkg.versionName ?: pkg.versionCode.toString())
                    .put("splits", pkg.installedSplits.size).put("count", count)
                    .put("allowed", display.status != CapabilityStatus.REFUSED && (updateReview != null || count < 2))
                    .put("review", reviewZh).put("reviewZh", reviewZh).put("reviewEn", reviewEn)
                    // Structured copies of the same review, for the confirmation page's cards.
                    .put("status", display.status.name).put("details", JSONArray(display.details))
                    // Where it can go (docs/09 §8.3): the add page's "where to put it" card.
                    placement?.let { p -> it.put("placement", p) }
                    if (updateReview != null) it.put("expected", updateReview.getString("token"))
                        .put("oldVersion", updateReview.getString("old")).put("newVersion", updateReview.getString("new"))
                        .put("names", JSONArray(updateReview.getStringArrayList("names").orEmpty()))
                        .put("badges", JSONArray(updateReview.getIntArray("badges")?.toList().orEmpty()))
                }
            } catch (_: CancellationException) { discard() }
            catch (e: Exception) { runCatching { work().deleteRecursively() }; Diagnostics.record(context, "check", e); update { it.put("phase", "failed").put("error", e.message ?: L.text("无法读取安装包", "Cannot read APKs")) } }
            finally { synchronized(this) { if (cancelled) discard(); running = false; revision++ } }
        }
    }
    /**
     * The space recommendation for this add. A phone app is preinstalled when the personal side's
     * own flags say so (`FLAG_SYSTEM` / `FLAG_UPDATED_SYSTEM_APP`, docs/09 §8.3); the system space
     * "has one" when its last known rows list the package.
     */
    private fun placement(s: JSONObject, pkg: io.github.jacksonlin_labs.vessel.pm.model.VPackage, classification: io.github.jacksonlin_labs.vessel.pm.install.Classification): JSONObject {
        val origin = if (s.getBoolean("uris")) AppOrigin.FILE else AppOrigin.DEVICE
        val flags = if (origin == AppOrigin.DEVICE) runCatching { context.packageManager.getApplicationInfo(pkg.packageName, 0).flags }.getOrNull() else null
        val inSpace = SpaceStore(context).rows().any { it.packageName == pkg.packageName && it.state != SystemRecordState.SPACE_REMOVED }
        val placement = SpacePlacement.decide(SpacePlacement.input(classification, pkg.requireSecureEnv, origin, flags?.let(SpacePlacement::isPreinstalled) ?: false, inSpace))
        return JSONObject().put("options", JSONArray(placement.options.map { it.name })).put("preselected", placement.preselected.name)
            .put("reason", placement.reason.key).put("route", placement.systemRoute?.name)
            .put("google", JSONArray(classification.googleDependencies.map { it.name }))
    }
    private fun instanceNames(review: android.os.Bundle): String = review.getStringArrayList("names")?.mapIndexed { index, name ->
        name.ifBlank { L.text("副本", "Instance") } + " " + review.getIntArray("badges")!![index]
    }?.joinToString(", ") ?: review.getString("instances").orEmpty()
    private fun requireSpace(dir: File, bytes: Long) = io.github.jacksonlin_labs.vessel.pm.install.ImportStorage.requireSpace(dir, bytes, availableBytes)
    private fun checkCancel() { if (cancelled) throw CancellationException() }
    @Synchronized fun setName(name: String) { if (state.optString("phase") == "review") update { it.put("name", name) } }
    @Synchronized fun commit() {
        if (running) return
        check(state.optString("phase") in listOf("review", "installing", "commit_failed"))
        check(state.optBoolean("allowed"))
        val name = state.optString("name").trim()
        require(name.length <= 64 && name.none { it.isISOControl() }) { L.text("名称不能包含控制字符", "Names cannot contain control characters") }
        update { it.put("phase", "installing").remove("error") }
        running = true
        executor.execute {
            try {
                val s = snapshot(); val apks = s.getJSONArray("apks")
                val files = (0 until apks.length()).map { File(apks.getString(it)) }
                val library = GuestLibrary(context)
                val record = if (s.optString("updatePackage").isNotEmpty()) library.update(s.getString("updatePackage"), files, s.getString("id"), s.getString("expected"))
                    else library.add(files, s.getString("id"), name)
                Diagnostics.record(context, if (s.optString("updatePackage").isNotEmpty()) "update" else "add", null)
                runCatching { work().deleteRecursively(); releaseSources(snapshot()) }
                update { it.put("phase", "success").put("vuid", record.vuid) }
            } catch (e: Exception) { Diagnostics.record(context, if (snapshot().optString("updatePackage").isNotEmpty()) "update" else "add", e); update { it.put("phase", "commit_failed").put("error", e.message ?: L.text("添加未完成", "Import incomplete")) } }
            finally { synchronized(this) { if (cancelled) discard(); running = false; revision++ } }
        }
    }
    @Synchronized fun cancel() {
        check(state.optString("phase") != "installing") { L.text("正在提交，请等待结果", "Committing. Please wait for the result") }
        if (running) { cancelled = true; update { it.put("phase", "cancelling") } } else discard()
    }
    private fun releaseSources(s: JSONObject) {
        if (!s.optBoolean("uris")) return
        val sources = s.optJSONArray("sources") ?: return
        for (i in 0 until sources.length()) runCatching {
            context.contentResolver.releasePersistableUriPermission(Uri.parse(sources.getString(i)), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
    @Synchronized private fun discard() {
        releaseSources(state)
        if (state.has("id")) work().deleteRecursively()
        save(JSONObject())
    }
    companion object {
        @Volatile private var instance: ImportSession? = null
        fun get(context: Context): ImportSession = instance ?: synchronized(this) {
            instance ?: ImportSession(context.applicationContext).also { instance = it }
        }
    }
}
