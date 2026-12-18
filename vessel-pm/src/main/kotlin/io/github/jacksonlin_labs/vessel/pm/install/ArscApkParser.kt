/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm.install

import com.reandroid.apk.ApkModule
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.chunk.xml.ResXmlElement
import io.github.jacksonlin_labs.vessel.pm.model.ComponentType
import io.github.jacksonlin_labs.vessel.pm.model.VComponent
import io.github.jacksonlin_labs.vessel.pm.model.VPackage
import com.reandroid.arsc.value.ValueType
import java.io.File

/**
 * The production [ApkParser] (docs/02 §6): parses an APK's binary manifest with ARSCLib
 * (Apache-2.0, pure-Java) — the public-API path, never the hidden `PackageParser`. ARSCLib
 * reads the compiled `AndroidManifest.xml` and the ZIP entries directly, so this works on an
 * uninstalled APK file without the device's `PackageManager`.
 *
 * Native-lib 16 KB alignment is read from each 64-bit library's ELF program headers
 * ([ElfAlignment]). The signing certificate is not yet extracted (it needs signature-block
 * inspection); that field is left null and layered on later.
 */
class ArscApkParser : ApkParser {

    // Concurrent ARSCLib manifest reads reproduced ICU decoder-state failures on Android,
    // including valid installed APKs disappearing from overlapping library refreshes.
    // Use one process-wide boundary, not one lock per short-lived parser instance.
    override fun parse(apk: File): VPackage = synchronized(parseLock) { try { parseLocked(apk) } finally { table = null; tableSource = null } }

    /**
     * The APK's resource table while [parseLocked] runs, for references in string attributes —
     * loaded only when one is met. Every guest process parses its manifest, and a large table
     * expands far beyond its file size: Fennec's 17.8 MB resources.arsc, loaded unconditionally,
     * exhausted the 192 MB Java heap of each Fennec process.
     */
    private var table: com.reandroid.arsc.chunk.TableBlock? = null
    private var tableSource: (() -> com.reandroid.arsc.chunk.TableBlock?)? = null

    private fun parseLocked(apk: File): VPackage {
        val module = try {
            ApkModule.loadApkFile(apk)
        } catch (e: Exception) {
            throw ApkParseException("cannot open APK ${apk.name}", e)
        }
        module.use {
            if (!it.hasAndroidManifest()) throw ApkParseException("no AndroidManifest in ${apk.name}")
            val manifest = it.androidManifest
            tableSource = { runCatching { it.getTableBlock(false) }.getOrNull() }
            val pkg = manifest.packageName
                ?: throw ApkParseException("manifest declares no package name")

            val libs = it.listNativeLibraryFiles()
            val abis = libs.mapNotNull { src -> abiOf(src.alias ?: src.name) }.toSet()
            // 16 KB pages exist only on 64-bit kernels, so the 64-bit libraries are the ones the
            // gate must check (docs/03 §5, P2.4); null when the APK ships none.
            val libs64 = libs.filter { src -> abiOf(src.alias ?: src.name) in DeviceProfile.ABIS_64 }
            val aligned16k = if (libs64.isEmpty()) null else libs64.all { src ->
                src.openStream().use { input -> (ElfAlignment.minLoadAlignment(input) ?: 0L) >= ElfAlignment.PAGE_16K }
            }

            return VPackage(
                packageName = pkg,
                versionCode = ((manifest.manifestElement?.let { intAttr(it, "versionCodeMajor") } ?: 0).toLong() shl 32) or
                    ((manifest.versionCode ?: 0).toLong() and 0xffffffffL),
                versionName = manifest.versionName,
                sharedUserId = manifest.manifestElement?.let { m -> stringAttr(m, "sharedUserId") },
                minSdk = manifest.minSdkVersion ?: 1,
                targetSdk = manifest.targetSdkVersion ?: (manifest.minSdkVersion ?: 1),
                requireSecureEnv = hasRequireSecureEnv(manifest),
                requestedPermissions = manifest.usesPermissions?.toList() ?: emptyList(),
                components = components(manifest, pkg),
                nativeAbis = abis,
                nativeLibs16kAligned = aligned16k,
                isSplit = manifest.split != null,
                signingCertSha256 = null,
                applicationClassName = manifest.applicationElement?.let { app ->
                    AndroidManifestBlock.getAndroidNameValue(app)?.let { qualify(it, pkg) }
                },
                applicationTheme = manifest.applicationElement?.let { refAttr(it, "theme") } ?: 0,
                applicationLabelRes = manifest.applicationElement?.let { refAttr(it, "label") } ?: 0,
                applicationLabel = manifest.applicationElement?.let { app ->
                    if (refAttr(app, "label") == 0) stringAttr(app, "label") else null
                },
                applicationIcon = manifest.applicationElement?.let { refAttr(it, "icon") } ?: 0,
                applicationProcess = manifest.applicationElement?.let { app -> stringAttr(app, "process")?.let { processOf(it, pkg) } },
                applicationMetaData = manifest.applicationElement?.let(::metaData).orEmpty(),
                applicationMetaDataNames = manifest.applicationElement?.let(::metaDataNames).orEmpty(),
                splitName = manifest.split?.takeIf { s -> s.isNotEmpty() },
                isFeatureSplit = manifest.manifestElement?.let { m -> boolAttr(m, "isFeatureSplit") } ?: false,
                splitTypes = manifest.manifestElement?.let { m -> listAttr(m, "splitTypes") }.orEmpty(),
                requiredSplitTypes = manifest.manifestElement?.let { m -> listAttr(m, "requiredSplitTypes") }.orEmpty(),
                isSplitRequired = isSplitRequired(manifest),
            )
        }
    }

    private fun components(manifest: AndroidManifestBlock, pkg: String): List<VComponent> {
        val tags = listOf(
            "activity" to ComponentType.ACTIVITY,
            "activity-alias" to ComponentType.ACTIVITY,
            "service" to ComponentType.SERVICE,
            "receiver" to ComponentType.RECEIVER,
            "provider" to ComponentType.PROVIDER,
        )
        val out = ArrayList<VComponent>()
        for ((tag, type) in tags) {
            for (element in manifest.listApplicationElementsByTag(tag)) {
                val name = AndroidManifestBlock.getAndroidNameValue(element) ?: continue
                out += VComponent(
                    type = type,
                    className = name,
                    exported = boolAttr(element, "exported"),
                    permission = stringAttr(element, "permission"),
                    intentActions = intentActions(element),
                    authority = if (type == ComponentType.PROVIDER) stringAttr(element, "authorities") else null,
                    foregroundServiceType = if (type == ComponentType.SERVICE) intAttr(element, "foregroundServiceType") else 0,
                    intentCategories = intentCategories(element),
                    targetActivity = if (tag == "activity-alias") stringAttr(element, "targetActivity")?.let { qualify(it, pkg) } else null,
                    theme = if (type == ComponentType.ACTIVITY) refAttr(element, "theme") else 0,
                    metaData = metaData(element),
                    dataSchemes = dataSchemes(element),
                    labelRes = refAttr(element, "label"),
                    grantUriPermissions = type == ComponentType.PROVIDER && boolAttr(element, "grantUriPermissions"),
                    readPermission = if (type == ComponentType.PROVIDER) stringAttr(element, "readPermission") else null,
                    writePermission = if (type == ComponentType.PROVIDER) stringAttr(element, "writePermission") else null,
                    icon = refAttr(element, "icon"),
                    processName = stringAttr(element, "process")?.let { processOf(it, pkg) },
                    isolatedProcess = type == ComponentType.SERVICE && boolAttr(element, "isolatedProcess"),
                    useAppZygote = type == ComponentType.SERVICE && boolAttr(element, "useAppZygote"),
                )
            }
        }
        return out
    }

    private fun intentActions(component: ResXmlElement): Set<String> {
        val actions = LinkedHashSet<String>()
        for (filter in childElements(component, "intent-filter")) {
            for (action in childElements(filter, "action")) {
                AndroidManifestBlock.getAndroidNameValue(action)?.let(actions::add)
            }
        }
        return actions
    }

    private fun dataSchemes(component: ResXmlElement): Set<String> {
        val out = LinkedHashSet<String>()
        for (filter in childElements(component, "intent-filter")) {
            for (data in childElements(filter, "data")) stringAttr(data, "scheme")?.let(out::add)
        }
        return out
    }

    /** `android:process` as the platform resolves it: `:name` is private to the package, anything else global. */
    private fun processOf(value: String, pkg: String): String = if (value.startsWith(":")) pkg + value else value

    /**
     * `<meta-data>` as the platform's parser reads it: `android:resource` → the resource id; a
     * boolean, integer or float `android:value` → that type; else the string, a reference resolved.
     * (Typed values matter: AppCompat unboxes a Boolean it expects here.)
     */
    private fun metaData(component: ResXmlElement): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        for (meta in childElements(component, "meta-data")) {
            val name = AndroidManifestBlock.getAndroidNameValue(meta) ?: continue
            meta.searchAttributeByName("resource")?.let { attr ->
                runCatching { attr.data }.getOrNull()?.let { out[name] = it }
                continue
            }
            val attr = meta.searchAttributeByName("value") ?: continue
            val value: Any? = runCatching {
                when (attr.valueType) {
                    ValueType.BOOLEAN -> attr.valueAsBoolean
                    ValueType.DEC, ValueType.HEX -> attr.data
                    ValueType.FLOAT -> java.lang.Float.intBitsToFloat(attr.data)
                    // The platform reads <meta-data> through a TypedArray, which resolves a reference
                    // (androidx.startup's @string/androidx_startup → "androidx.startup").
                    else -> attr.valueString
                }
            }.getOrNull()
            if (value != null) out[name] = value
        }
        return out
    }

    private fun metaDataNames(component: ResXmlElement): Set<String> {
        val out = LinkedHashSet<String>()
        for (meta in childElements(component, "meta-data")) AndroidManifestBlock.getAndroidNameValue(meta)?.let(out::add)
        return out
    }

    private fun intentCategories(component: ResXmlElement): Set<String> {
        val out = LinkedHashSet<String>()
        for (filter in childElements(component, "intent-filter")) {
            for (category in childElements(filter, "category")) {
                AndroidManifestBlock.getAndroidNameValue(category)?.let(out::add)
            }
        }
        return out
    }

    /** A manifest class name as written (`.Main`, `Main`, or fully qualified) → fully qualified. */
    private fun qualify(name: String, pkg: String): String = when {
        name.startsWith(".") -> pkg + name
        '.' !in name -> "$pkg.$name"
        else -> name
    }

    /**
     * `REQUIRE_SECURE_ENV` under `<application>`, by either accepted name (docs/04 §4). Google's
     * example sets `android:value="1"`, which aapt compiles to a typed integer, not a string; a
     * boolean `true` or a plain string also count. Only an explicit `0` / `false` clears the flag,
     * and a property with no value at all still declares it.
     */
    private fun hasRequireSecureEnv(manifest: AndroidManifestBlock): Boolean =
        manifest.listApplicationElementsByTag("property").any { property ->
            AndroidManifestBlock.getAndroidNameValue(property) in ManifestConstants.REQUIRE_SECURE_ENV_NAMES &&
                flagValue(property)
        }

    private fun flagValue(property: ResXmlElement): Boolean {
        val attr = property.searchAttributeByName("value") ?: return true
        return runCatching {
            when (attr.valueType) {
                ValueType.BOOLEAN, ValueType.DEC, ValueType.HEX -> attr.data != 0
                ValueType.STRING -> attr.valueAsString?.trim()?.lowercase()?.let { it != "false" && it != "0" } ?: true
                else -> true
            }
        }.getOrDefault(true)
    }

    /**
     * The base cannot run alone: `android:isSplitRequired` on `<manifest>`, or the bundle tool's
     * `com.android.vending.splits.required` application meta-data (older bundles).
     */
    private fun isSplitRequired(manifest: AndroidManifestBlock): Boolean {
        if (manifest.manifestElement?.let { boolAttr(it, "isSplitRequired") } == true) return true
        val app = manifest.applicationElement ?: return false
        for (meta in childElements(app, "meta-data")) {
            if (AndroidManifestBlock.getAndroidNameValue(meta) == SPLITS_REQUIRED_META) return boolAttr(meta, "value")
        }
        return false
    }

    /** A comma-separated string attribute (`splitTypes`, `requiredSplitTypes`) → its non-blank items. */
    private fun listAttr(element: ResXmlElement, name: String): Set<String> =
        stringAttr(element, name)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet().orEmpty()

    @Suppress("UNCHECKED_CAST")
    private fun childElements(element: ResXmlElement, tag: String): Iterator<ResXmlElement> =
        element.getElements(tag) as Iterator<ResXmlElement>

    /**
     * A string attribute as the platform reads it: a `@string/…` reference resolves to its default
     * value. Unresolved, such a provider authority was null and the provider never installed
     * (Nextcloud's own FileContentProvider: every query returned a null Cursor).
     */
    private fun stringAttr(element: ResXmlElement, name: String): String? {
        val attr = element.searchAttributeByName(name) ?: return null
        val ref = refAttr(element, name)
        if (ref != 0) resolveString(ref)?.let { return it }
        return attr.valueString?.takeIf { it.isNotEmpty() }
    }

    private fun resolveString(id: Int): String? = runCatching {
        val loaded = table ?: tableSource?.invoke().also { table = it; tableSource = null }
        val entries = loaded?.resolveReference(id).orEmpty()
        (entries.firstOrNull { it.isDefault } ?: entries.firstOrNull())?.resValue?.valueAsString?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun boolAttr(element: ResXmlElement, name: String): Boolean {
        val attr = element.searchAttributeByName(name) ?: return false
        // A compiled boolean is a typed value, not a string, so valueString is null; read the
        // typed boolean and fall back to the string forms only if that is unavailable.
        return runCatching { attr.valueAsBoolean }.getOrElse {
            attr.valueString?.let { it == "true" || it == "-1" || it == "0xffffffff" } ?: false
        }
    }

    /** A compiled integer/flags attribute (e.g. `foregroundServiceType`), or 0 when absent. */
    private fun intAttr(element: ResXmlElement, name: String): Int {
        val attr = element.searchAttributeByName(name) ?: return 0
        return runCatching { attr.data }.getOrDefault(0)
    }

    /** A resource-reference attribute (`@style/…`, `@string/…`) → its id, or 0 if absent or not a reference. */
    private fun refAttr(element: ResXmlElement, name: String): Int {
        val attr = element.searchAttributeByName(name) ?: return 0
        return runCatching {
            if (attr.valueType == ValueType.REFERENCE || attr.valueType == ValueType.DYNAMIC_REFERENCE) attr.data else 0
        }.getOrDefault(0)
    }

    private fun abiOf(libPath: String): String? = LIB_ABI.find(libPath)?.groupValues?.get(1)

    private companion object {
        val parseLock = Any()
        val LIB_ABI = Regex("""(?:^|/)lib/([^/]+)/""")
        const val SPLITS_REQUIRED_META = "com.android.vending.splits.required"
    }
}
