/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm.model

/**
 * Vessel's own parsed model of a guest package (docs/02 §6). Produced by the APK parser
 * from the manifest (via the public `AssetManager.openXmlResourceParser` + ARSCLib, not the
 * hidden `PackageParser`) and served to guests by the virtual PackageManager.
 *
 * This type is framework-independent: it is the boundary between the Android-coupled parser
 * and the framework-free install-policy logic, so the policy is unit-tested on the JVM.
 */
data class VPackage(
    val packageName: String,
    val versionCode: Long,
    val versionName: String?,
    val sharedUserId: String?,
    val minSdk: Int,
    val targetSdk: Int,
    /** docs/01 §6 / docs/04 §4: when the manifest declares this property, install is refused. */
    val requireSecureEnv: Boolean,
    val requestedPermissions: List<String>,
    val components: List<VComponent>,
    /** ABIs for which the APK ships native libraries (empty = pure Java/Kotlin). */
    val nativeAbis: Set<String>,
    /**
     * Whether every shipped `.so` is 16 KB-page-aligned (docs/03 §5). `null` when there are
     * no native libs or alignment was not determined; the policy treats `null` as "no gate".
     */
    val nativeLibs16kAligned: Boolean?,
    /** True if this parsed APK is itself a split (its manifest names a `split`), not a base APK (docs/02 §6). */
    val isSplit: Boolean,
    /** Real guest signing cert (SHA-256), reported for `GET_SIGNING_CERTIFICATES` (docs/02 §6). */
    val signingCertSha256: String?,
    /** The `<application android:name>` class (a custom `Application`), fully qualified; null = default. */
    val applicationClassName: String? = null,
    /** The `<application android:theme>` resource id in the guest's own resources (0 = none). */
    val applicationTheme: Int = 0,
    /** `<application android:label>` as a resource id (0 = none or a literal, see [applicationLabel]). */
    val applicationLabelRes: Int = 0,
    /** `<application android:label>` when written as a literal string. */
    val applicationLabel: String? = null,
    /** `<application android:icon>` resource id (0 = none). */
    val applicationIcon: Int = 0,
    /** The `<application>`'s own `<meta-data>` (typed as [VComponent.metaData]), read by libraries via `ApplicationInfo.metaData`. */
    val applicationMetaData: Map<String, Any> = emptyMap(),
    /**
     * Every `<application>` `<meta-data>` name, whatever its value type. [applicationMetaData] keeps
     * only the values the platform's parser would type, so a name whose value is, say, an unresolved
     * reference is missing there; presence checks (docs/09 §8.1) read this set.
     */
    val applicationMetaDataNames: Set<String> = emptySet(),
    /** `<application android:process>`, resolved; null = the package name (the default process). */
    val applicationProcess: String? = null,
    /** For a split APK: its `split` name (`config.arm64_v8a`, `feature`, …); null for a base APK. */
    val splitName: String? = null,
    /** For a split APK: `android:isFeatureSplit` (a dynamic-feature module with its own code/resources). */
    val isFeatureSplit: Boolean = false,
    /** `android:splitTypes` this APK provides (API 33+ bundles: `base__abi`, `base__density`, …). */
    val splitTypes: Set<String> = emptySet(),
    /**
     * For a base APK: the split types it cannot run without (`android:requiredSplitTypes`), which the
     * installed splits' [splitTypes] must cover — the platform installer's own completeness check.
     */
    val requiredSplitTypes: Set<String> = emptySet(),
    /**
     * For a base APK: `android:isSplitRequired` (or the bundle meta-data `com.android.vending.splits.required`):
     * the base alone is incomplete — its code or resources live in splits (docs/02 §6).
     */
    val isSplitRequired: Boolean = false,
    /** For an installed base: the names of the split APKs installed beside it, sorted (empty = single APK). */
    val installedSplits: List<String> = emptyList(),
)

enum class ComponentType { ACTIVITY, SERVICE, RECEIVER, PROVIDER }

/**
 * One declared component. [permission] is the `android:permission` guarding it, used to
 * recognize server-initiated bindings Vessel cannot virtualize (docs/02 §11) — e.g. a
 * service guarded by `BIND_ACCESSIBILITY_SERVICE` is an accessibility service.
 * [intentActions] carries manifest intent-filter actions, used to spot e.g. app widgets.
 */
data class VComponent(
    val type: ComponentType,
    val className: String,
    val exported: Boolean,
    val permission: String? = null,
    val intentActions: Set<String> = emptySet(),
    /** `android:authorities` for a [ComponentType.PROVIDER]; null for other component types. */
    val authority: String? = null,
    /** `android:foregroundServiceType` flags for a [ComponentType.SERVICE] (0 = none declared). */
    val foregroundServiceType: Int = 0,
    /** Manifest intent-filter categories (e.g. `LAUNCHER`). */
    val intentCategories: Set<String> = emptySet(),
    /** For an `<activity-alias>`, the fully qualified Activity it stands for; null otherwise. */
    val targetActivity: String? = null,
    /** An Activity's `android:theme` resource id in the guest's own resources (0 = inherit the app's). */
    val theme: Int = 0,
    /**
     * The component's `<meta-data>`, typed as the platform's parser types it: `String`, `Boolean`,
     * `Int` (including resource ids, from `android:resource` or a reference value) or `Float`.
     */
    val metaData: Map<String, Any> = emptyMap(),
    /** A provider's `android:grantUriPermissions`, `readPermission`, `writePermission` (FileProvider requires the first). */
    val grantUriPermissions: Boolean = false,
    val readPermission: String? = null,
    val writePermission: String? = null,
    /** The component's `android:label` / `android:icon` resource ids (0 = inherit the application's). */
    val labelRes: Int = 0,
    val icon: Int = 0,
    /** Manifest intent-filter `<data android:scheme>`s (e.g. `package` on a PACKAGE_ADDED receiver). */
    val dataSchemes: Set<String> = emptySet(),
    /**
     * The component's `android:process`, resolved (`:remote` → `<pkg>:remote`); null = the
     * application's default process.
     */
    val processName: String? = null,
    /** A [ComponentType.SERVICE]'s `android:isolatedProcess` and `android:useAppZygote` (docs/10 §6, §13). */
    val isolatedProcess: Boolean = false,
    val useAppZygote: Boolean = false,
) {
    /** True if this is a launcher entry point (`MAIN` + `LAUNCHER`). */
    val isLauncher: Boolean
        get() = type == ComponentType.ACTIVITY && ACTION_MAIN in intentActions && CATEGORY_LAUNCHER in intentCategories

    /** The Activity class that actually runs for this entry (an alias resolves to its target). */
    val runnableClassName: String get() = targetActivity ?: className

    companion object {
        const val ACTION_MAIN = "android.intent.action.MAIN"
        const val CATEGORY_LAUNCHER = "android.intent.category.LAUNCHER"
    }
}
