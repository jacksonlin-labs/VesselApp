/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Writes the distributable NOTICE: the project's own notice followed by every external
 * module on the variant's runtime classpath, as recorded in `licenses/dependencies.tsv`.
 *
 * Fails the build if a dependency is not in the registry or its license is not in
 * `licenses/allowed.txt`, so no dependency ships without a reviewed license.
 */
@CacheableTask
abstract class GenerateNoticeTask : DefaultTask() {

    /** `group:module:version` of every external module, sorted. */
    @get:Input
    abstract val components: ListProperty<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val registry: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val allowedLicenses: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val projectNotice: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    private class Entry(val group: String, val module: String, val license: String, val url: String, val copyright: String) {
        val pattern get() = "$group:$module"
        fun matches(group: String, module: String) =
            this.group == group && (this.module == "*" || this.module == module)
    }

    @TaskAction
    fun generate() {
        val allowed = dataLines(allowedLicenses.get().asFile.readText()).toSet()
        val entries = dataLines(registry.get().asFile.readText()).map { line ->
            val fields = line.split('\t')
            if (fields.size != 4) throw GradleException("dependencies.tsv: expected 4 tab-separated fields: $line")
            val (coordinate, license, url, copyright) = fields
            val (group, module) = coordinate.split(':', limit = 2)
            Entry(group, module, license, url, copyright)
        }

        val used = linkedMapOf<Entry, MutableList<String>>()
        val unknown = mutableListOf<String>()
        for (component in components.get()) {
            val (group, module) = component.split(':')
            val entry = entries.firstOrNull { it.matches(group, module) }
            if (entry == null) unknown += component else used.getOrPut(entry) { mutableListOf() } += component
        }
        val disallowed = used.keys.filter { it.license !in allowed }

        if (unknown.isNotEmpty() || disallowed.isNotEmpty()) {
            throw GradleException(
                buildString {
                    if (unknown.isNotEmpty()) {
                        appendLine("Dependencies missing from licenses/dependencies.tsv:")
                        unknown.forEach { appendLine("  $it") }
                    }
                    if (disallowed.isNotEmpty()) {
                        appendLine("Dependencies with a license not in licenses/allowed.txt:")
                        disallowed.forEach { appendLine("  ${it.pattern} (${it.license})") }
                    }
                    append("See CONTRIBUTING.md, \"Adding a dependency\".")
                },
            )
        }

        val notice = buildString {
            append(projectNotice.get().asFile.readText().trimEnd())
            appendLine()
            appendLine()
            appendLine("Third-party components")
            appendLine("======================")
            for ((entry, coordinates) in used.entries.sortedBy { it.key.pattern }) {
                appendLine()
                appendLine("${entry.pattern} — ${entry.license}")
                appendLine(entry.url)
                appendLine(entry.copyright)
                coordinates.forEach { appendLine("  $it") }
            }
        }
        outputDirectory.get().asFile.resolve("NOTICE").apply {
            parentFile.mkdirs()
            writeText(notice)
        }
    }

    private fun dataLines(text: String) =
        text.lineSequence().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
}

/** Every external module reachable from [root], as sorted `group:module:version`. */
internal fun externalModules(root: ResolvedComponentResult): List<String> {
    val seen = mutableSetOf<ResolvedComponentResult>()
    val queue = ArrayDeque(listOf(root))
    val modules = sortedSetOf<String>()
    while (queue.isNotEmpty()) {
        val component = queue.removeFirst()
        if (!seen.add(component)) continue
        (component.id as? ModuleComponentIdentifier)?.let { modules += "${it.group}:${it.module}:${it.version}" }
        component.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach { queue += it.selected }
    }
    return modules.toList()
}
