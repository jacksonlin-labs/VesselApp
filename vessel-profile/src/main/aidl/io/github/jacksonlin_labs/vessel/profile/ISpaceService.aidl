/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile;

import android.app.PendingIntent;
import io.github.jacksonlin_labs.vessel.profile.ISpaceCallback;

/**
 * The space side's service, reached from the personal side through the relay (docs/09 §6.3).
 * Protocol v1 (SpaceProtocol.VERSION). Results are Bundles with a machine-readable "code" and an
 * optional diagnostic "detail" (SpaceProtocol), so a result can gain keys without a new call.
 * Every call checks that the caller is this same app in another user of this profile group.
 *
 * APPEND ONLY. Transaction codes follow declaration order and the two sides of an update may briefly
 * run different builds: never reorder, remove or change a method; add new ones at the end and raise
 * SpaceProtocol.VERSION. SpaceProtocolTest pins this order.
 */
interface ISpaceService {
    /** The space side's SpaceProtocol.VERSION. */
    int protocolVersion();
    /**
     * "protocol", "minProtocol", "playEnabled", "gmsVersion", "playVersion", "googleAccounts" (a count,
     * never names; -1 unknown), "readyAt", "setupBy", "restrictions" (String[] of the space user's
     * active user restrictions — the platform's defaults; Vessel sets none).
     */
    Bundle state();
    /** One Bundle per launchable app in the space: "pkg", "label", "system", "addedByVessel". */
    List<Bundle> listApps();
    /**
     * Puts a package into the space: un-hide, else installExistingPackage, else enableSystemApp.
     * "ok" (detail: unhidden / install_existing / enable_system_app), "not_preinstalled", "failed".
     */
    Bundle addFromDevice(String pkg);
    /**
     * Kept for the stage-A slot; v1 always answers "unsupported": a background service may not start
     * an activity (BAL). Launch with LauncherApps.startMainActivity from the personal side, or the
     * relay's launch op.
     */
    Bundle launch(String pkg);
    /** The app's launch as a PendingIntent the foreground personal side may send; null if absent. */
    PendingIntent launchIntent(String pkg);
    /** Removes the app from the space only, by hiding it (docs/09 §7): "ok" (detail hidden), "failed". */
    Bundle remove(String pkg);
    /** Removes the whole space and every app in it. The personal side confirms first. */
    void wipeSpace();
    void addCallback(ISpaceCallback callback);

    // ---- v1 additions ----

    /** The oldest protocol version the space side still serves (SpaceProtocol.MIN_VERSION). */
    int minProtocolVersion();
    void removeCallback(ISpaceCallback callback);
    /** Switches the space's Play Store on again (docs/09 §7): "ok" or "failed". */
    Bundle retryPlay();
}
