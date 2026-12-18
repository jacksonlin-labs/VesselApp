/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.compat.mirror

/**
 * Every [Mirror] accessor in the module, in one list. The `verifyMirrors` task and the
 * compat-accessor instrumented test both verify exactly this set:
 * `MirrorVerifier.verify(MirrorCatalog.all, sdk, hiddenApi)`.
 *
 * Hand-written reference accessors are listed here explicitly; the KSP generator (rest of
 * P0.3) will contribute its generated accessors through a generated addition to this list.
 */
object MirrorCatalog {
    val all: List<Mirror> = listOf(
        LibcoreMirror,
        ActivityThreadMirror,
        ServiceManagerMirror,
        HandlerMirror,
        LaunchActivityItemMirror,
        ClientTransactionMirror,
        LoadedApkMirror,
        CompatibilityInfoMirror,
        ApplicationInfoMirror,
        ActivityManagerMirror,
        ActivityTaskManagerMirror,
        SingletonMirror,
        NotificationManagerMirror,
        NotificationMirror,
        NotificationChannelMirror,
        NotificationGroupMirror,
        NewIntentItemMirror,
        ContentProviderHolderMirror,
        CreateServiceDataMirror,
        ServiceArgsDataMirror,
        BindServiceDataMirror,
        JobInfoMirror,
        JobParametersMirror,
        ActivityClientMirror,
        ActivityClientControllerSingletonMirror,
        IJobSchedulerMirror,
        IJobSchedulerStubMirror,
        IAppOpsServiceMirror,
        IAppOpsServiceStubMirror,
        IAppWidgetServiceMirror,
        IAppWidgetServiceStubMirror,
        BaseParceledListSliceMirror,
        ISessionManagerMirror,
        ISessionManagerStubMirror,
        BroadcastReceiverMirror,
        ActivityClientRecordMirror,
        ISessionMirror,
        IAlarmManagerMirror,
        IAlarmManagerStubMirror,
        AppBindDataMirror,
        ProcessMirror,
        UriGrantsManagerMirror,
        IPackageInstallerMirror,
        ContentResolverMirror,
        IContentServiceMirror,
        IContentServiceStubMirror,
        IContentObserverMirror,
        IConnectivityManagerMirror,
        IConnectivityManagerStubMirror,
        IVpnManagerMirror,
        IVpnManagerStubMirror,
        INfcAdapterMirror,
        INfcAdapterStubMirror,
        INsdManagerMirror,
        INsdManagerStubMirror,
        IShortcutServiceMirror,
        IShortcutServiceStubMirror,
        IRoleManagerMirror,
        IRoleManagerStubMirror,
        IAccountManagerMirror,
        IAccountManagerStubMirror,
        IClipboardMirror,
        IInputMethodManagerMirror,
        IInputMethodManagerStubMirror,
        InnerReceiverMirror,
        ReceiverDispatcherMirror,
        IClipboardStubMirror,
        IAudioServiceMirror,
        IAudioServiceStubMirror,
        IAutoFillManagerMirror,
        IAutoFillManagerStubMirror,
        IResultReceiverMirror,
        IRestrictionsManagerMirror,
        IRestrictionsManagerStubMirror,
        ILocaleManagerMirror,
        ILocaleManagerStubMirror,
        IServiceConnectionMirror,
        IServiceConnectionStubMirror,
    )
}
