/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.env

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** No-follow traversal inside an explicitly owned storage boundary. */
internal class StorageTree(private val boundary: File) {
    fun bytes(file: File): Long {
        val path = checked(file)
        if (!Files.exists(path, NOFOLLOW_LINKS)) return 0
        var bytes = 0L
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile) bytes += attrs.size()
                return FileVisitResult.CONTINUE
            }
        })
        return bytes
    }

    fun deleteTree(file: File) {
        val path = checked(file)
        if (!Files.exists(path, NOFOLLOW_LINKS)) return
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                // Linux removes read-only code files directly; Windows test hosts need the attribute cleared first.
                try { Files.delete(file) } catch (_: java.nio.file.AccessDeniedException) { file.toFile().setWritable(true); Files.delete(file) }
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
                if (error != null) throw error
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    fun checked(file: File): Path {
        val root = boundary.toPath().toAbsolutePath().normalize()
        val path = file.toPath().toAbsolutePath().normalize()
        require(path.startsWith(root) && path != root) { "path outside instance storage" }
        // A link at the selected leaf can be safely unlinked. A linked ancestor could redirect
        // the traversal into another instance (or outside Vessel), so fail before touching it.
        var ancestor = path.parent
        while (ancestor != null && ancestor.startsWith(root)) {
            check(!Files.isSymbolicLink(ancestor)) { "linked storage ancestor: $ancestor" }
            ancestor = ancestor.parent
        }
        return path
    }
}
