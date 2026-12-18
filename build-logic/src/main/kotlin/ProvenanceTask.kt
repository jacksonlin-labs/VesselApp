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
 * The provenance gate (docs/04 §3.1, docs/05 §4, compliance checklist docs/04 §6): every source file
 * carries the clean-room provenance header, and no source names an identifier of the GPL /
 * proprietary-claimed engines Vessel must never copy (VirtualApp's and BlackBox's package roots).
 * Fails the build listing each offending file.
 */
@CacheableTask
abstract class ProvenanceTask : DefaultTask() {

    @get:InputFiles
    @get:SkipWhenEmpty
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val problems = ArrayList<String>()
        for (file in sources.files.filter { it.isFile }) {
            val text = file.readText()
            if (HEADER !in text) problems += "${file.path}: missing the provenance header (PROVENANCE.md)"
            DENYLIST.filter { it in text }.forEach { problems += "${file.path}: names denylisted engine identifier '$it'" }
        }
        report.get().asFile.writeText(problems.joinToString("\n"))
        if (problems.isNotEmpty()) throw GradleException("Provenance gate failed (docs/04 §3.1):\n" + problems.joinToString("\n"))
    }

    private companion object {
        const val HEADER = "Provenance: independently authored for Vessel"
        // Assembled from parts so this file does not match its own list.
        val DENYLIST = listOf("com.lody" + ".virtual", "top.niun" + "aijun", "com/lody" + "/virtual", "top/niun" + "aijun")
    }
}
