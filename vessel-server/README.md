# vessel-server — virtual system services

The "virtual system_server" (docs/01 §2): Vessel's own services that every process — the
launcher, each guest's `:pN`, and `:core` itself — must agree on. Runs in the `:core` process,
reached through the `ContentProvider.call → IBinder` bootstrap (docs/01 §4); clients use
`VesselServer` (vessel-core), which reconnects if the server died.

## Services (registered by `VServerBootstrap`)

| Name | Interface | State | Persisted (`files/vessel/system/`) |
|---|---|---|---|
| `package` | `IVPackageService` | the installed-guest set (`GuestRecord` per vuid: APKs, splits, env root, clone index, ABI) and vuid allocation | `packages.tsv`, `uids.tsv` (migrates the launcher's earlier `guests.tsv`) |
| `activity` | `IVActivityService` | the `:pN` slot table (`SlotTable` over `StubProcessPool`); a guest process attaches with a token whose death frees its slot | in memory (processes do not survive the server) |
| `job` | `IVJobService` | the global job-id table (`JobTable` over `JobIdRemapper`): (vuid, guest job id) → one id in the host's real scheduler namespace, with the guest `JobService` | `jobs.tsv` |
| `system` | `IVesselSystem` | diagnostics (server pid) | — |

## Broadcast router

`BroadcastRouter` delivers broadcasts to guests' **static** receivers whether or not the guest runs
(docs/02 §5): system broadcasts its manifest declares (the exempt boot / time / time-zone / locale /
next-alarm ones arrive through the host's own manifest receiver, `HostBroadcastReceiver`, which
starts `:core`; others are registered dynamically while `:core` runs), and the package broadcasts it
synthesizes on guest install/remove (`PACKAGE_ADDED`/`REPLACED`/`REMOVED`/`FULLY_REMOVED` to other
guests, `MY_PACKAGE_REPLACED` to the reinstalled one). Delivery follows the platform's
manifest-receiver rules for the guest's target SDK (`ManifestBroadcastPolicy`, vessel-core) and the
guest's own permissions, and wakes the guest's `:pN` through its stub receiver (`GuestBroadcast`).

The tables (`PackageTable`, `SlotTable`, `JobTable`) and `BroadcastActions` are framework-free and
unit-tested on the JVM (`ServerTablesTest`, `JobAndBroadcastTest`); `ServerStateTest` checks the
agreement across real processes on a device, including a server restart.
