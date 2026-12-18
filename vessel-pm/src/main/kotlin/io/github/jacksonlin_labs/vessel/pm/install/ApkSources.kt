/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm.install

import java.io.File
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Turns what the user handed the installer into a flat list of APK files (docs/02 §6): a single
 * APK, several APKs (a base plus its splits), or an archive of APKs — a `bundletool build-apks`
 * `.apks` (APKs under `splits/`, plus `standalones/` for old devices and a `toc.pb`), or an
 * `.xapk`-style zip with the APKs at its root. Detection is by content, not by file name: a zip
 * with an `AndroidManifest.xml` at its root is an APK; a zip holding `.apk` entries is an archive.
 *
 * Archives are expanded into [workDir]. A bundletool archive's `standalones/` are pre-split-era
 * fallbacks for a different install path and are skipped when `splits/` are present. Expansion
 * files (`.obb`) and other non-APK entries are ignored. Framework-free; unit-tested on the JVM.
 */
object ApkSources {

    fun expand(inputs: List<File>, workDir: File, checkCancelled: () -> Unit = {}, beforeWrite: (File, Long) -> Unit = { dir, bytes -> ImportStorage.requireSpace(dir, bytes) }): List<File> {
        val out = ArrayList<File>()
        for (input in inputs) {
            checkCancelled()
            when (kindOf(input)) {
                Kind.APK -> out += input
                Kind.ARCHIVE -> out += extractArchive(input, File(workDir, "x${out.size}-${input.nameWithoutExtension}"), checkCancelled, beforeWrite)
                Kind.OTHER -> throw ApkParseException("${input.name} is neither an APK nor an archive of APKs")
            }
        }
        if (out.isEmpty()) throw ApkParseException("no APK found in the selection")
        return out
    }

    private enum class Kind { APK, ARCHIVE, OTHER }

    private fun kindOf(file: File): Kind = try {
        ZipFile(file).use { zip ->
            when {
                zip.getEntry("AndroidManifest.xml") != null -> Kind.APK
                zip.entries().asSequence().any { isApkEntry(it.name) } -> Kind.ARCHIVE
                else -> Kind.OTHER
            }
        }
    } catch (_: ZipException) {
        Kind.OTHER
    }

    private fun extractArchive(archive: File, dir: File, checkCancelled: () -> Unit, beforeWrite: (File, Long) -> Unit): List<File> {
        dir.mkdirs()
        ZipFile(archive).use { zip ->
            val apks = zip.entries().asSequence().filter { !it.isDirectory && isApkEntry(it.name) }.toList()
            val hasSplits = apks.any { it.name.startsWith("splits/") }
            val chosen = apks.filterNot { hasSplits && it.name.startsWith("standalones/") }
            return chosen.mapIndexed { i, entry ->
                // Flatten, keeping the entry's own name (bundletool names carry the split identity) but
                // never its path: no traversal out of [dir].
                val base = entry.name.substringAfterLast('/').ifEmpty { "apk$i.apk" }
                val target = File(dir, "%03d-%s".format(i, base))
                zip.getInputStream(entry).use { input -> target.outputStream().use { output ->
                    val buffer = ByteArray(65536)
                    while (true) { checkCancelled(); val n = input.read(buffer); if (n < 0) break; beforeWrite(dir, n.toLong()); output.write(buffer, 0, n) }
                    output.fd.sync()
                } }
                target
            }
        }
    }

    private fun isApkEntry(name: String): Boolean = name.endsWith(".apk", ignoreCase = true) && !name.contains("..")
}
