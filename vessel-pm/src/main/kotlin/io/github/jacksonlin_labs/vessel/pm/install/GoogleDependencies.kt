/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm.install

import io.github.jacksonlin_labs.vessel.pm.model.ComponentType
import io.github.jacksonlin_labs.vessel.pm.model.VPackage

/** A Google service an app's manifest shows it depends on (docs/09 §8.1). */
enum class GoogleDependency {
    /** `<meta-data android:name="com.google.android.gms.version">`: built against Play services. */
    GMS_VERSION_META,

    /** Firebase components (init provider, messaging service, instance-id receiver). */
    FIREBASE,

    /** Google Sign-In's hub activity, or the Play-services Identity / Credential Manager components. */
    GOOGLE_SIGN_IN,

    /** `com.android.vending.BILLING`: Play in-app billing. */
    PLAY_BILLING,

    /** The Maps SDK's API-key meta-data. */
    MAPS_KEY,

    /** Google's own app (`com.google.android.*`). */
    GOOGLE_APP,
}

/**
 * Static, deterministic recognition of Google dependencies from the manifest alone (docs/09 §8.1).
 * Nothing is inferred from code or guessed: each signal is a name the manifest declares. The result
 * feeds the space recommendation ([SpacePlacement]); it never changes the Vessel-space verdict.
 */
object GoogleDependencies {
    const val GMS_VERSION = "com.google.android.gms.version"
    const val MAPS_API_KEY = "com.google.android.geo.API_KEY"
    /** The Maps v2 key name older apps still declare. */
    const val MAPS_API_KEY_V2 = "com.google.android.maps.v2.API_KEY"
    const val BILLING = "com.android.vending.BILLING"
    const val SIGN_IN_HUB = "com.google.android.gms.auth.api.signin.internal.SignInHubActivity"
    const val FIREBASE_MESSAGING_EVENT = "com.google.firebase.MESSAGING_EVENT"
    private const val FIREBASE_PREFIX = "com.google.firebase."
    private const val IDENTITY_PREFIX = "com.google.android.gms.auth.api.identity."
    private const val CREDENTIALS_PLAY_PREFIX = "androidx.credentials.playservices."
    private const val GOOGLE_APP_PREFIX = "com.google.android."

    fun of(pkg: VPackage): List<GoogleDependency> {
        val found = mutableSetOf<GoogleDependency>()
        val meta = pkg.applicationMetaDataNames + pkg.applicationMetaData.keys
        if (GMS_VERSION in meta) found += GoogleDependency.GMS_VERSION_META
        if (MAPS_API_KEY in meta || MAPS_API_KEY_V2 in meta) found += GoogleDependency.MAPS_KEY
        if (BILLING in pkg.requestedPermissions) found += GoogleDependency.PLAY_BILLING
        if (pkg.packageName.startsWith(GOOGLE_APP_PREFIX)) found += GoogleDependency.GOOGLE_APP
        for (component in pkg.components) {
            val name = component.className
            // A messaging service is the app's own subclass, so its name is the app's; the action it
            // answers is Firebase's.
            if (name.startsWith(FIREBASE_PREFIX) || (component.type == ComponentType.SERVICE &&
                    ("FirebaseMessagingService" in name || FIREBASE_MESSAGING_EVENT in component.intentActions))) {
                found += GoogleDependency.FIREBASE
            }
            if (name == SIGN_IN_HUB || name.startsWith(IDENTITY_PREFIX) || name.startsWith(CREDENTIALS_PLAY_PREFIX)) {
                found += GoogleDependency.GOOGLE_SIGN_IN
            }
        }
        return GoogleDependency.entries.filter { it in found }
    }
}
