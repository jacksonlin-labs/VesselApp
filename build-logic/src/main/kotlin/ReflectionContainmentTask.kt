/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SkipWhenEmpty
import org.gradle.api.tasks.TaskAction

/**
 * The reflection-containment gate (docs/03 §7, docs/05 §4): no module but `vessel-compat` (the
 * adapter layer) and `vessel-hook` (the bypass seam it resolves through) may reach framework
 * internals reflectively. Every hidden member goes through a `@Mirror` accessor in `MirrorCatalog`,
 * which the compat-accessor test verifies per API level — reflection anywhere else would escape
 * that check. Fails the build listing each offending line.
 *
 * Dynamic `Proxy` construction and `Method.invoke` on a proxied interface's own methods are not
 * hidden-API access and are allowed.
 */
@CacheableTask
abstract class ReflectionContainmentTask : DefaultTask() {

    @get:InputFiles
    @get:SkipWhenEmpty
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    /** Empty marker so the task is up to date when sources are unchanged. */
    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val offenders = ArrayList<String>()
        for (file in sources.files.filter { it.isFile && (it.extension == "kt" || it.extension == "java") }) {
            file.readLines().forEachIndexed { i, line ->
                if (FORBIDDEN.any { it.containsMatchIn(line) }) offenders += "${file.path}:${i + 1}: ${line.trim()}"
            }
        }
        report.get().asFile.writeText(offenders.joinToString("\n"))
        if (offenders.isNotEmpty()) {
            throw GradleException(
                "Reflection outside vessel-compat (docs/03 §7) — add a @Mirror accessor instead:\n" +
                    offenders.joinToString("\n"),
            )
        }
    }

    private companion object {
        val FORBIDDEN = listOf(
            Regex("""\.getDeclared(Method|Field|Constructor)s?\("""),
            Regex("""\.get(Method|Field|Constructor)\("""),
            Regex("""\bClass\.forName\("""),
            Regex("""\bisAccessible\s*=\s*true"""),
            Regex("""\.setAccessible\("""),
            Regex("""\bHiddenApis\.current\b"""),
            Regex("""\bHiddenApiBypass\b"""),
        )
    }
}
