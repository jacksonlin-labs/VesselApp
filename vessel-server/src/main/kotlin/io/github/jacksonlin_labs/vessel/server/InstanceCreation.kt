/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import io.github.jacksonlin_labs.vessel.core.env.InstanceStorage
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.identity.VuidSource
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import io.github.jacksonlin_labs.vessel.pm.install.*
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID

/**
 * Caller holds the server lifecycle lock, including recovery. No record is visible until code and
 * empty instance roots are ready. A durable journal precedes every filesystem mutation; packages.tsv
 * is the commit point. Recovery rolls back unpublished work and preserves published instances.
 */
internal class InstanceCreation(
    private val table: PackageTable,
    private val env: VEnvironment,
    private val parser: ApkParser,
    private val device: DeviceProfile,
    private val checkpoint: (String) -> Unit = {},
    private val verify: (List<File>) -> Unit = { ApkSignatures.verify(it, device.sdkInt); Unit },
) {
    private val journals = File(env.systemDir, "creations")
    private fun installer(root: VEnvironment, vuid: Int = 10000) =
        PackageInstaller(parser, root, VuidSource { Vuid(vuid) }, device)

    fun add(apks: List<File>, requestId: String, displayName: String): GuestRecord {
        require(UUID.fromString(requestId).toString() == requestId)
        require(displayName.length <= 64 && displayName.none { it.isISOControl() })
        recover()
        // A response can be lost after commit and after the client discards its copied APKs.
        // Resolve the durable request before touching sources on a replay.
        table.list().singleOrNull { it.key.endsWith(":instance:$requestId") }?.let {
            check(it.available && it.envRoot == env.root.path) { "请先完成这个副本的维护操作" }
            return it
        }
        val pkg = installer(env).resolve(apks).pkg.packageName
        val key = "$pkg:instance:$requestId"
        table.allocatedVuid(key)?.let { id ->
            return checkNotNull(table.byVuid(id)?.takeIf { it.available }) {
                "本次添加未完成或已移除，请取消后重新添加。"
            }
        }
        if (table.byPackage(pkg).isNotEmpty()) {
            val source = install(apks) // validates the complete shared APK set before cloning
            return clone(source.vuid, requestId, displayName)
        }
        return install(apks, key, displayName)
    }

    fun install(apks: List<File>, requestKey: String? = null, displayName: String = ""): GuestRecord {
        recover()
        val set = installer(env).resolve(apks)
        val pkg = set.pkg
        val classification = InstallPolicy.classify(pkg, device)
        check(classification.verdict != Verdict.REFUSED) { classification.refusals.joinToString("; ") }
        val existing = table.byPackage(pkg.packageName)
        check(existing.all { it.available }) { "请先完成这个应用的维护操作，再继续添加。" }
        if (existing.isNotEmpty()) {
            val first = existing.first()
            check(first.envRoot == env.root.path) { "App belongs to another storage root" }
            val sources = listOf(set.base.file) + set.splits.map { it.file }
            val targets = listOf(File(first.apkPath)) + first.splitPaths.map(::File)
            check(sources.size == targets.size && sources.zip(targets).all { (a, b) -> sameBytes(a, b) }) {
                "安装包与现有版本不同。请使用相同版本的安装包；请从详情中的“更新共享版本”进入更新流程。"
            }
            return first // idempotent import never overwrites live shared code
        }
        // Never overwrite unknown code left by an old/nontransactional installer.
        check(!Files.exists(env.appDir(pkg.packageName).toPath(), NOFOLLOW_LINKS)) { "Unregistered app files need recovery before importing." }
        val record = identity(pkg.packageName, (classification.abi as? AbiSelection.Chosen)?.abi,
            pkg.installedSplits, set.splits.map { PackageInstaller.splitFileName(it.pkg.splitName!!) },
            requestKey ?: "${pkg.packageName}:instance:${UUID.randomUUID()}").copy(displayName = displayName)
        return transact(record, ownsCode = true) { stage ->
            val result = installer(VEnvironment(stage), record.vuid).installFromApks(apks)
            check(result is InstallResult.Installed) { "APK changed or was refused during staging" }
            // Reparse the copied, immutable APK set; source paths may change during a long copy.
            val copied = checkNotNull(installer(VEnvironment(stage)).installed(pkg.packageName))
            check(copied.pkg == pkg) { "APK metadata changed during staging" }
            verify(listOf(copied.base.file) + copied.splits.map { it.file })
            checkpoint("staged")
            val target = env.appDir(pkg.packageName)
            Files.createDirectories(target.parentFile.toPath())
            Files.move(VEnvironment(stage).appDir(pkg.packageName).toPath(), target.toPath(), ATOMIC_MOVE)
            checkpoint("promoted")
        }
    }

    fun clone(sourceVuid: Int, requestId: String = UUID.randomUUID().toString(), displayName: String = ""): GuestRecord {
        require(UUID.fromString(requestId).toString() == requestId) { "Invalid creation request" }
        recover()
        val source = checkNotNull(table.byVuid(sourceVuid)) { "Instance no longer exists" }
        check(source.envRoot == env.root.path && source.available) { "Instance is unavailable" }
        val key = "${source.packageName}:instance:$requestId"
        table.allocatedVuid(key)?.let { id ->
            val previous = table.byVuid(id)
            check(previous != null && previous.available && previous.envRoot == env.root.path) {
                "本次添加未完成或已移除，请取消后重新添加。"
            }
            return previous
        }
        val siblings = table.byPackage(source.packageName)
        check(siblings.all { it.available } && siblings.size < 2) { "这个应用已有两个副本，或存在未完成的维护操作。" }
        check((listOf(source.apkPath) + source.splitPaths).all { File(it).isFile }) { "Shared app files are missing" }
        val record = identity(source.packageName, source.abi, source.splitNames, source.splitPaths.map { File(it).name }, key).copy(displayName = displayName, codeRevision = source.codeRevision)
        return transact(record, ownsCode = false) { }
    }

    private fun identity(pkg: String, abi: String?, splits: List<String>, splitFiles: List<String>, key: String = "$pkg:instance:${UUID.randomUUID()}"): GuestRecord {
        // A new incarnation receives a new vuid AND data directory. Old intents cannot resolve to it.
        // Existing user-0 records are read unchanged; no data migration or copying is needed.
        val id = table.allocateVuid(key)
        return GuestRecord(id, key, pkg, id, abi, env.root.path, File(env.appDir(pkg), "base.apk").path,
            splits, splitFiles.map { File(env.appDir(pkg), it).path },
            badge = (1..2).first { badge -> table.byPackage(pkg).none { it.badge == badge } })
    }

    private fun transact(record: GuestRecord, ownsCode: Boolean, prepareCode: (File) -> Unit): GuestRecord {
        val journal = File(journals, "${record.vuid}.tsv")
        val stage = File(journals, "stage-${record.vuid}")
        check(InstanceStorage(env, record.userId, record.packageName).dataRoots.none { Files.exists(it.toPath(), NOFOLLOW_LINKS) }) {
            "New instance storage already exists"
        }
        TableFile.write(journal, listOf(if (ownsCode) "code" else "clone", record.toLine()))
        try {
            checkpoint("journaled")
            prepareCode(stage)
            InstanceStorage(env, record.userId, record.packageName).prepare()
            checkpoint("prepared")
            table.put(record)
            checkpoint("published")
        } catch (failure: Exception) {
            // Error is intentionally not caught: tests model abrupt process death with it.
            // Failed rollback retains its journal and blocks the next mutation until recovery works.
            try { recover() } catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
            throw failure
        }
        // Commit succeeded. Cleanup failure must not turn a successful install into a reported failure.
        runCatching { deleteStage(stage); Files.deleteIfExists(journal.toPath()) }
        return record
    }

    fun recover() {
        if (!journals.exists()) return
        check(!Files.isSymbolicLink(journals.toPath())) { "Linked transaction directory" }
        for (journal in checkNotNull(journals.listFiles()).filter { it.name.endsWith(".tsv") }.sortedBy { it.name }) {
            val lines = TableFile.read(journal)
            check(lines.size == 2 && lines[0] in listOf("code", "clone")) { "Invalid creation journal" }
            val record = checkNotNull(GuestRecord.fromLine(lines[1])) { "Invalid creation record" }
            check(record.envRoot == env.root.path && journal.name == "${record.vuid}.tsv" && record.userId == record.vuid) {
                "Creation journal does not belong to this storage"
            }
            val published = table.byVuid(record.vuid)
            check(published == null || published == record) { "Creation record changed before recovery" }
            if (published == null) {
                val storage = InstanceStorage(env, record.userId, record.packageName)
                storage.clearData()
                if (lines[0] == "code") {
                    check(table.byPackage(record.packageName).isEmpty()) { "Cannot roll back shared code in use" }
                    storage.reclaimCode(0)
                }
            }
            deleteStage(File(journals, "stage-${record.vuid}"))
            Files.delete(journal.toPath())
        }
    }

    private fun deleteStage(stage: File) {
        if (!Files.exists(stage.toPath(), NOFOLLOW_LINKS)) return
        Files.walk(stage.toPath()).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach(::deletePath)
        } // walk does not follow links
    }

    /** Linux removes read-only code files directly; Windows test hosts need the attribute cleared first. */
    private fun deletePath(path: java.nio.file.Path) =
        try { Files.delete(path) } catch (_: java.nio.file.AccessDeniedException) { path.toFile().setWritable(true); Files.delete(path) }

    private fun sameBytes(a: File, b: File): Boolean {
        if (!a.isFile || !b.isFile || a.length() != b.length()) return false
        fun digest(f: File): ByteArray {
            val hash = java.security.MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) { val n = input.read(buffer); if (n < 0) break; hash.update(buffer, 0, n) }
            }
            return hash.digest()
        }
        return digest(a).contentEquals(digest(b))
    }
}
