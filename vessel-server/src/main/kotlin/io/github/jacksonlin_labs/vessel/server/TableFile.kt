/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * The server tables' on-disk form: one record per line. [write] syncs the contents before atomic
 * replacement; an interrupted process leaves a complete old or new table. Unreadable tables fail
 * closed; malformed individual lines are handled by each reader. This does not promise storage
 * hardware durability across sudden power loss (the directory entry is not separately synced).
 */
internal object TableFile {

    // Missing is an empty table. Unreadable is an error: treating it as empty could destroy the
    // existing installation on the next successful write.
    fun read(f: File): List<String> = if (!f.exists()) emptyList() else f.readLines().filter { it.isNotBlank() }

    /** Temp file, fsync, rename: a crash leaves either the old table or the new one, never a torn or unwritten one. */
    fun write(f: File, lines: List<String>) {
        val parent = checkNotNull(f.absoluteFile.parentFile)
        Files.createDirectories(parent.toPath())
        val tmp = File.createTempFile(".${f.name}.", ".tmp", parent)
        try {
            FileOutputStream(tmp).use { out ->
                out.write(lines.joinToString("\n").toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            // Same-directory atomic replacement, or fail while retaining the previous table.
            // Never delete the old file as a fallback for a failed rename.
            Files.move(tmp.toPath(), f.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            tmp.delete()
        }
    }
}
