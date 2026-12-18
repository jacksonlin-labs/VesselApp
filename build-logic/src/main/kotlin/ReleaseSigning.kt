/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

import org.gradle.api.GradleException
import org.gradle.api.Project
import java.io.File
import java.util.Properties

/**
 * The release signing configuration (P2.7, docs/04 §4), read from a properties file that lives
 * **outside the repository** so no password can be committed: the path in the
 * `VESSEL_SIGNING_PROPERTIES` environment variable, else `~/.vessel/release-signing.properties`.
 *
 * ```
 * storeFile=signing/vessel-release.p12      # relative paths resolve against the project root
 * storePassword=…
 * keyAlias=…
 * keyPassword=…
 * ```
 *
 * The keystore itself (password-protected) may live outside the project, or inside it only under
 * [KEYSTORE_DIR]: the maintainers keep the release key there in their private repository, and the
 * public repository never contains that directory. Absent → null (the release APK is built
 * unsigned). A properties file inside the project directory is refused, as is a keystore anywhere
 * else in the project, or a file missing a key.
 */
internal data class ReleaseSigning(
    val storeFile: File,
    val storePassword: String,
    val keyAlias: String,
    val keyPassword: String,
) {
    override fun toString() = "ReleaseSigning(storeFile=$storeFile, keyAlias=$keyAlias)" // never the passwords

    companion object {
        const val ENV = "VESSEL_SIGNING_PROPERTIES"

        /** The only directory inside the project where a release keystore is accepted. */
        const val KEYSTORE_DIR = "signing"

        fun load(project: Project): ReleaseSigning? {
            val explicit = project.providers.environmentVariable(ENV).orNull
            val file = File(explicit ?: (System.getProperty("user.home") + "/.vessel/release-signing.properties"))
            if (!file.isFile) {
                if (explicit != null) throw GradleException("$ENV names $file, which does not exist")
                return null
            }
            val repo = project.rootProject.projectDir.canonicalFile
            requireOutside(file, repo, "the signing properties file")
            val props = Properties().apply { file.inputStream().use(::load) }
            fun key(name: String) = props.getProperty(name)?.takeIf { it.isNotEmpty() }
                ?: throw GradleException("$file has no '$name'")
            val store = File(key("storeFile")).let { if (it.isAbsolute) it else File(repo, it.path) }
            if (!isUnder(store, File(repo, KEYSTORE_DIR).canonicalFile)) {
                requireOutside(store, repo, "the release keystore (or put it under $KEYSTORE_DIR/)")
            }
            if (!store.isFile) {
                // E.g. the maintainer's properties file while building a clone of the public repository,
                // which has no signing/ directory: build unsigned rather than fail every task.
                project.logger.warn("Vessel: release keystore $store does not exist; the release APK is built unsigned")
                return null
            }
            return ReleaseSigning(store, key("storePassword"), key("keyAlias"), key("keyPassword"))
        }

        private fun isUnder(file: File, dir: File): Boolean {
            var f: File? = file.canonicalFile.parentFile
            while (f != null) {
                if (f == dir) return true
                f = f.parentFile
            }
            return false
        }

        private fun requireOutside(file: File, repo: File, what: String) {
            if (file.canonicalFile == repo || isUnder(file, repo)) {
                throw GradleException("$what ($file) must live outside the repository")
            }
        }
    }
}
