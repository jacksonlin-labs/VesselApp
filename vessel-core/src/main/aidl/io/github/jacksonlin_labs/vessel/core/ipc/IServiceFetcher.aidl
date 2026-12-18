/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.ipc;

/**
 * The bootstrap binder returned by BinderProvider (docs/01 §4). A client resolves each
 * virtual system service by name through it after obtaining it from ContentProvider.call.
 */
interface IServiceFetcher {
    /** The registered V-service binder for `name` (e.g. "activity", "package"), or null. */
    IBinder getService(String name);
}
