/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */
package io.github.jacksonlin_labs.vessel.server

import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.identity.VuidSource
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import io.github.jacksonlin_labs.vessel.pm.install.*
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID

/** Shared code transaction. Recovery runs before admission; instance data is never rolled back. */
internal class PackageUpdate(private val table: PackageTable, private val env: VEnvironment,
    private val parser: ApkParser, private val device: DeviceProfile, private val stop: (GuestRecord) -> Unit,
    private val rememberLegacy: (GuestRecord) -> Unit,
    private val verify: (List<File>) -> Set<String> = { ApkSignatures.verify(it, device.sdkInt) },
    private val checkpoint: (String) -> Unit = {}) {
    private val work = File(env.systemDir, "update")
    private val journal = File(work, "journal.tsv")
    private val backup = File(work, "backup")
    private val stage = VEnvironment(File(work, "stage"))
    private val receipts = File(env.systemDir, "updates.tsv")
    private fun installer(root: VEnvironment) = PackageInstaller(parser, root, VuidSource { Vuid(10000) }, device)
    private fun files(set: ApkSet) = listOf(set.base.file) + set.splits.map { it.file }
    data class Review(val oldVersion: String, val newVersion: String, val signatures: Set<String>, val token: String, val instances: List<GuestRecord>)

    fun preview(pkg: String, apks: List<File>): Review {
        recover()
        val records = table.byPackage(pkg)
        check(records.isNotEmpty() && records.all { it.available && it.envRoot == env.root.path }) { "请先完成这个应用的维护操作。" }
        val old = checkNotNull(installer(env).installed(pkg)) { "现有安装包无法读取，不能安全更新。" }
        val incoming = installer(env).resolve(apks)
        check(incoming.pkg.packageName == pkg) { "所选安装包不是这个应用。" }
        check(incoming.pkg.versionCode >= old.pkg.versionCode) { "不能降级：旧版本可能无法读取当前数据。请选择相同或更高版本。" }
        val policy = InstallPolicy.classify(incoming.pkg, device)
        check(policy.verdict != Verdict.REFUSED) { policy.refusals.joinToString("；") }
        val signatures = verify(files(incoming))
        check(signatures == verify(files(old))) { "签名不一致，已拒绝更新。本版暂不接受签名密钥轮换。" }
        val token = ApkSignatures.fingerprint(files(old)) + ":" + ApkSignatures.fingerprint(files(incoming)) + ":" + records.joinToString(",") { it.vuid.toString() }
        fun version(set: ApkSet) = "${set.pkg.versionName ?: "未命名"} (${set.pkg.versionCode})"
        return Review(version(old), version(incoming), signatures, token, records)
    }

    fun update(pkg: String, apks: List<File>, request: String, expected: String): GuestRecord {
        require(UUID.fromString(request).toString() == request)
        recover()
        TableFile.read(receipts).firstOrNull { it.substringBefore('\t') == request }?.let {
            check(it.split('\t').drop(1) == listOf(pkg, expected)) { "更新请求标识冲突" }
            return checkNotNull(table.byPackage(pkg).firstOrNull()) { "更新已完成，副本随后已移除。" }
        }
        val review = preview(pkg, apks)
        check(review.token == expected) { "安装包或副本已变化，请取消本次任务并重新确认更新。" }
        review.instances.forEach(rememberLegacy)
        check(!work.exists()) { "更新工作区需要恢复" }
        TableFile.write(journal, listOf(request, pkg, expected) + review.instances.map { it.toLine() })
        try {
            checkpoint("journaled")
            table.replaceAll(review.instances.map { it.copy(maintenance = "update", maintenanceId = request) })
            review.instances.forEach(stop)
            checkpoint("stopped")
            check(installer(stage).installFromApks(apks) is InstallResult.Installed) { "更新暂存失败" }
            val copied = checkNotNull(installer(stage).installed(pkg))
            check(verify(files(copied)) == review.signatures && ApkSignatures.fingerprint(files(copied)) == expected.split(':')[1]) {
                "安装包在复制期间变化，请重新选择。"
            }
            checkpoint("staged")
            Files.move(env.appDir(pkg).toPath(), backup.toPath(), ATOMIC_MOVE)
            checkpoint("backed-up")
            Files.move(stage.appDir(pkg).toPath(), env.appDir(pkg).toPath(), ATOMIC_MOVE)
            checkpoint("promoted")
            val abi = (InstallPolicy.classify(copied.pkg, device).abi as? AbiSelection.Chosen)?.abi
            table.replaceAll(review.instances.map { it.copy(abi = abi, splitNames = copied.pkg.installedSplits,
                splitPaths = copied.splits.map { s -> File(env.appDir(pkg), s.file.name).path }, codeRevision = request) })
            checkpoint("published")
        } catch (failure: Exception) {
            try { recover() } catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
            throw failure
        }
        recover() // persist receipt before deleting backup; replay never reapplies a committed update
        return checkNotNull(table.byPackage(pkg).firstOrNull())
    }

    fun recover() {
        if (!journal.exists()) {
            if (work.exists()) {
                check(work.listFiles().orEmpty().all { it.name.startsWith(".journal.tsv.") && it.name.endsWith(".tmp") }) { "更新记录缺失，已保留文件，请导出诊断。" }
                deleteTree(work)
            }
            return
        }
        check(!Files.isSymbolicLink(work.toPath()) && !Files.isSymbolicLink(journal.toPath()))
        val lines = TableFile.read(journal)
        check(lines.size >= 4)
        val request = lines[0]; require(UUID.fromString(request).toString() == request)
        val pkg = lines[1]; val target = env.appDir(pkg)
        val old = lines.drop(3).map { checkNotNull(GuestRecord.fromLine(it)) }
        check(old.all { it.packageName == pkg && it.envRoot == env.root.path })
        val committed = old.all { table.byVuid(it.vuid)?.codeRevision == request }
        if (committed) {
            val previous = TableFile.read(receipts).filterNot { it.substringBefore('\t') == request }
            TableFile.write(receipts, previous + "$request\t$pkg\t${lines[2]}")
        } else {
            if (backup.exists()) {
                deleteTree(target)
                Files.move(backup.toPath(), target.toPath(), ATOMIC_MOVE)
            }
            check(File(target, "base.apk").isFile) { "旧版本恢复未完成，副本继续暂停。" }
            table.replaceAll(old)
        }
        // Journal is last. A crash during cleanup is always recoverable.
        deleteTree(backup); deleteTree(stage.root)
        work.listFiles().orEmpty().filter { it.name.startsWith(".journal.tsv.") && it.name.endsWith(".tmp") }.forEach { Files.delete(it.toPath()) }
        Files.delete(journal.toPath()); Files.delete(work.toPath())
    }
    private fun deleteTree(file: File) {
        if (!Files.exists(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
        Files.walk(file.toPath()).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(::deletePath) }
    }
    /** Linux removes read-only code files directly; Windows test hosts need the attribute cleared first. */
    private fun deletePath(path: java.nio.file.Path) =
        try { Files.delete(path) } catch (_: java.nio.file.AccessDeniedException) { path.toFile().setWritable(true); Files.delete(path) }
}
