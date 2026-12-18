/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm

import com.reandroid.apk.ApkModule
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.chunk.xml.ResXmlElement
import com.reandroid.arsc.value.ValueType
import io.github.jacksonlin_labs.vessel.pm.install.ArscApkParser
import io.github.jacksonlin_labs.vessel.pm.install.DeviceProfile
import io.github.jacksonlin_labs.vessel.pm.install.GoogleDependencies
import io.github.jacksonlin_labs.vessel.pm.install.GoogleDependency
import io.github.jacksonlin_labs.vessel.pm.install.GoogleDependency.*
import io.github.jacksonlin_labs.vessel.pm.install.InstallPolicy
import io.github.jacksonlin_labs.vessel.pm.install.Space
import io.github.jacksonlin_labs.vessel.pm.install.Verdict
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * docs/09 §8.1, end to end on real binary manifests: ARSCLib writes an APK declaring one signal,
 * the production [ArscApkParser] reads it, [GoogleDependencies] recognizes it, and [InstallPolicy]
 * reports it without changing the Vessel-space verdict. Sample shapes follow what the Play services
 * and Firebase libraries merge into an app's manifest.
 */
class GoogleDependenciesTest {

    @get:Rule val tmp = TemporaryFolder()

    private val device = DeviceProfile(37, listOf("arm64-v8a"), has32BitRuntime = false, pageSizeKb = 16)

    private fun deps(apk: File): List<GoogleDependency> = GoogleDependencies.of(ArscApkParser().parse(apk))

    @Test fun play_services_version_meta_data_is_recognized_as_libraries_declare_it() {
        // play-services-basement: android:value="@integer/google_play_services_version", a reference.
        assertEquals(listOf(GMS_VERSION_META), deps(apk { meta(GoogleDependencies.GMS_VERSION) { setValueType(ValueType.REFERENCE); data = 0x7f0b0001 } }))
        assertEquals(listOf(GMS_VERSION_META), deps(apk { meta(GoogleDependencies.GMS_VERSION) { setValueType(ValueType.DEC); data = 12451000 } }))
    }

    @Test fun firebase_is_recognized_by_its_components_or_the_messaging_action() {
        assertEquals(listOf(FIREBASE), deps(apk { component("provider", "com.google.firebase.provider.FirebaseInitProvider") }))
        assertEquals(listOf(FIREBASE), deps(apk { component("receiver", "com.google.firebase.iid.FirebaseInstanceIdReceiver") }))
        // The app's own subclass: the name is the app's, the intent action is Firebase's.
        assertEquals(listOf(FIREBASE), deps(apk { component("service", "com.example.push.Inbox", action = GoogleDependencies.FIREBASE_MESSAGING_EVENT) }))
        assertEquals(listOf(FIREBASE), deps(apk { component("service", "com.example.MyFirebaseMessagingService") }))
    }

    @Test fun google_sign_in_is_recognized_by_the_hub_activity_or_identity_components() {
        assertEquals(listOf(GOOGLE_SIGN_IN), deps(apk { component("activity", GoogleDependencies.SIGN_IN_HUB) }))
        assertEquals(listOf(GOOGLE_SIGN_IN), deps(apk { component("activity", "com.google.android.gms.auth.api.identity.SignInActivity") }))
        assertEquals(listOf(GOOGLE_SIGN_IN), deps(apk { component("activity", "androidx.credentials.playservices.HiddenActivity") }))
    }

    @Test fun play_billing_is_recognized_by_its_permission() {
        assertEquals(listOf(PLAY_BILLING), deps(apk(permissions = listOf(GoogleDependencies.BILLING)) { }))
    }

    @Test fun the_maps_key_is_recognized_under_either_name() {
        assertEquals(listOf(MAPS_KEY), deps(apk { meta(GoogleDependencies.MAPS_API_KEY) { setValueAsString("AIza-sample") } }))
        assertEquals(listOf(MAPS_KEY), deps(apk { meta(GoogleDependencies.MAPS_API_KEY_V2) { setValueAsString("AIza-sample") } }))
    }

    @Test fun googles_own_apps_are_recognized_by_package_name() {
        assertEquals(listOf(GOOGLE_APP), deps(apk(pkg = "com.google.android.keep") { }))
        assertEquals("the prefix is the whole com.google.android. segment", emptyList<GoogleDependency>(), deps(apk(pkg = "com.google.androidx.sample") { }))
    }

    @Test fun lookalike_names_are_not_signals() {
        val apk = apk(permissions = listOf("com.example.BILLING")) {
            meta("com.example.gms.version") { setValueType(ValueType.DEC); data = 1 }
            component("activity", "com.example.SignInHubActivity")
            component("receiver", "com.example.MyFirebaseMessagingService") // not a service
        }
        assertEquals(emptyList<GoogleDependency>(), deps(apk))
    }

    @Test fun signals_combine_in_a_stable_order_and_leave_the_verdict_alone() {
        val apk = apk(permissions = listOf(GoogleDependencies.BILLING)) {
            component("activity", GoogleDependencies.SIGN_IN_HUB)
            meta(GoogleDependencies.GMS_VERSION) { setValueType(ValueType.REFERENCE); data = 0x7f0b0001 }
            component("provider", "com.google.firebase.provider.FirebaseInitProvider")
        }
        val c = InstallPolicy.classify(ArscApkParser().parse(apk), device)
        assertEquals(listOf(GMS_VERSION_META, FIREBASE, GOOGLE_SIGN_IN, PLAY_BILLING), c.googleDependencies)
        assertEquals(Verdict.SUPPORTED, c.verdict)
        assertEquals(Space.SYSTEM, c.recommendedSpace)
    }

    @Test fun an_app_without_signals_is_recommended_for_the_vessel_space() {
        val c = InstallPolicy.classify(ArscApkParser().parse(apk { component("activity", "com.example.Main") }), device)
        assertEquals(emptyList<GoogleDependency>(), c.googleDependencies)
        assertEquals(Space.VESSEL, c.recommendedSpace)
    }

    // ---- sample APKs: a real compiled AndroidManifest.xml ----

    private class Manifest(val application: ResXmlElement) {
        fun meta(name: String, value: com.reandroid.arsc.chunk.xml.ResXmlAttribute.() -> Unit) {
            val meta = application.newElement("meta-data")
            meta.createAndroidAttribute("name", AndroidManifestBlock.ID_name).setValueAsString(name)
            meta.createAndroidAttribute("value", AndroidManifestBlock.ID_value).value()
        }

        fun component(tag: String, name: String, action: String? = null) {
            val element = application.newElement(tag)
            element.createAndroidAttribute("name", AndroidManifestBlock.ID_name).setValueAsString(name)
            if (action != null) {
                element.newElement("intent-filter").newElement("action")
                    .createAndroidAttribute("name", AndroidManifestBlock.ID_name).setValueAsString(action)
            }
        }
    }

    private var counter = 0

    private fun apk(pkg: String = "com.example.google", permissions: List<String> = emptyList(), build: Manifest.() -> Unit): File {
        val manifest = AndroidManifestBlock()
        manifest.setPackageName(pkg)
        manifest.setVersionCode(1)
        manifest.setMinSdkVersion(31)
        manifest.setTargetSdkVersion(36)
        permissions.forEach { manifest.addUsesPermission(it) }
        Manifest(manifest.getOrCreateApplicationElement()).build()
        manifest.refresh()
        val module = ApkModule()
        module.setManifest(manifest)
        val out = tmp.newFile("google-${counter++}.apk")
        module.writeApk(out)
        return out
    }
}
