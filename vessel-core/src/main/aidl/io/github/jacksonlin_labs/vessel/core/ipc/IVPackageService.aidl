/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.ipc;

/**
 * The server-owned set of installed guests (docs/01 §4, §6 step 9), resolved by clients as
 * "package". Each record is a GuestRecord bundle (vessel-core server/GuestRecord.kt), keyed by its
 * vuid: one per installed package clone. Every process — launcher, guests, the broadcast router —
 * reads the same set from here, so they agree on what is installed and on each guest's vuid.
 */
interface IVPackageService {
    /** The vuid for an allocation key (Vuid.key), allocating and persisting one on first request. */
    void migrateLegacyWebView(int vuid, String processName);
    Bundle previewUpdate(String packageName, in List<String> apkPaths);
    Bundle updatePackage(String packageName, in List<String> apkPaths, String requestId, String expected);

    int allocateVuid(String key);

    /** Idempotent first/second import, named atomically with the instance. */
    Bundle addInstance(in List<String> apkPaths, String requestId, String displayName);
    /** Transactional first import; identical existing code returns its existing instance. */
    Bundle installPackage(in List<String> apkPaths);

    /** Empty second instance sharing installed code; enforces the two-instance limit atomically. */
    Bundle createInstance(int sourceVuid, String requestId);

    /** stop/cache/reset; durable, scoped, resumable and idempotent for requestId. */
    void maintainInstance(int vuid, String operation, String requestId);
    /** Logical bytes for selected data/cache, separately reporting WebView. */
    Bundle instanceStorage(int vuid);

    /** Rename/favorite one existing instance without changing its identity or data. */
    void updateProfile(int vuid, String displayName, boolean favorite);

    /** Add or replace the record for its vuid, and persist the set (a registration: no broadcasts). */
    void putPackage(in Bundle record);

    /**
     * A guest was installed (or reinstalled over the same vuid): record it, and send the package
     * broadcasts a native install would (PACKAGE_ADDED to other guests, MY_PACKAGE_REPLACED to it).
     */
    void packageInstalled(in Bundle record);

    /** The record for a vuid, or null. */
    Bundle getByVuid(int vuid);

    /** Every record (clone) of a package, lowest vuid first. */
    List<Bundle> getByPackage(String packageName);

    /** Every installed record, lowest vuid first. */
    List<Bundle> list();

    /**
     * Remove one instance from the host's primary storage: persist deletion intent, stop its
     * processes, remove its data and reclaim code only after the last reference. Failures retain
     * a pending-deletion record for retry; its vuid allocation survives a completed removal.
     * This is destructive lifecycle work, not a metadata-only unregister operation.
     */
    void remove(int vuid);
}
