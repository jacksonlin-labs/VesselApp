# 10 — Network isolation (network space): technical design

Chinese original: [10-network-space.zh.md](10-network-space.zh.md).

Status: **shipped with v0.3.0 (2026-11-03)**. Modes A and B are implemented, and isolated-service fallback is enabled by default (§13). Mode C is unimplemented (§12.7). Verification findings are in §8, §11 and §14, detailed design in §12, and decisions in §10.

---

## 1. Positioning and boundaries

**Positioning.** Network space is an auxiliary Vessel feature. It provides application-layer network isolation for apps in the Vessel space: users can direct these apps through a proxy of their choice. The network environment of other apps and the system on the phone remains unchanged, with no system VPN, tun interface or system proxy.

**Vessel is not a proxy tool.**

- It provides no nodes, subscriptions, rules or proxy protocols (SS/VMess/Trojan, etc.).
- The exit always belongs to the user: a Clash Meta instance installed in Vessel, for example, or a SOCKS5/HTTP address the user supplies.
- Vessel contains only redirection and a minimal SOCKS5/HTTP CONNECT client.

**Non-goals.**

- No changes to the network environment of apps outside Vessel, and no detection or evasion of those apps (docs/04 §2).
- The initial implementation does not cover the system space (work profile), whose apps are real installs and do not go through the engine.
- Redirection of all guest traffic is not guaranteed. Code that makes direct syscalls (such as the Go runtime) bypasses libc (§4.3).
- Public-facing text avoids claims about bypassing detection or censorship.

**Naming and wording (2026-10-31).**

- The public name is **"Network isolation"**. "Network space" and `network-space` are technical names used in documents, code package names and log tags, never in the UI.
- UI, notifications, errors, store descriptions and release notes avoid terms such as "proxy", "circumventing censorship" and "VPN replacement".
- User-facing terms are network isolation, network exit, exit app, exit address and direct connection. Protocol names (SOCKS5, HTTP) appear only as types of exit address.
- The exception is quoting a third-party app's own setting (e.g. Clash's "Route System Traffic") so users can find it.
- Technical terms such as "proxy" may be used in this document and code comments.

## 2. Target scenario and success criteria

**S1:** A user installs Firefox and Clash Meta in the Vessel space.

- Import their own subscription in Clash, turn off "Route System Traffic", and start Clash.
- Enable network isolation for Firefox in Vessel.
- Firefox opens google.com and its exit IP is the proxy's IP.
- At the same time, apps on the phone outside Vessel see their original exit IP, `TRANSPORT_VPN` is false, there is no tun in the network interfaces, and the system proxy is empty.

N1 acceptance (§9) is based on S1. Chrome relies on isolated processes and possibly app zygote (unverified) and is outside the initial scope.

## 3. Baseline and gaps

| Subject | Baseline | Gaps |
|---|---|---|
| Vessel engine | `vessel-native` already routes libc file operations through ByteHook (`bytehook_hook_partial`, filtering by caller). `connectivity` and `servicediscovery` already use Binder proxies (`GuestClientHooks`). The host's `:core` has a `specialUse` foreground service, but **stubs used for guest services do not declare `specialUse`** (N0 correction). | No network redirection or `vpn_management` proxy; no multi-instance support for `isolatedProcess` (added in N2, §13). N0 also found that cross-process guest providers were not routed, `getPackageInfo` did not return component lists, `updateServiceGroup` was not mapped, and only four process slots were active (§12.1). |
| Firefox 158.0.2 | 87 Gecko child-process services, 41 of them `isolatedTab*` with `isolatedProcess=true`; non-isolated `tab*`, `:socket`, `:gpu`, etc. The remote experiment flag `isolated_content_processes_enabled` can turn off isolated content processes. Release builds have no `about:config`. | Fennec, using the same engine, crashed at child-process startup in the representative-app regression. N0 found two engine defects unrelated to isolated processes. After their fixes, Firefox uses non-isolated `tab*` processes by default (§6). |
| Clash Meta 2.11.32 | With `enableVpn=false`, only `ClashService` (`:background`, `specialUse`) starts, listening on a local mixed/SOCKS port (observed in N0: `[::]:7890`). The Go-based `libclash.so` core uses raw network syscalls. | `TunService` (`BIND_VPN_SERVICE`) and `TileService` are unavailable in the Vessel space. With VPN enabled, the system rejects `VpnService.prepare()` with `SecurityException` (package and UID mismatch); Clash's UI crashes and the system authorization page never appears (verified in N0). |

## 4. Architecture

### 4.1 Components

```
 Vessel space (host UID)
 ┌────────────────────────────────────────────────────────────────────┐
 │ guest: Firefox (policy = PROXY)      guest: Clash Meta (exit, exempt)│
 │  libxul / libjavacore / libcronet     libclash.so (Go, raw syscalls)   │
 │      │ connect / getaddrinfo / sendto    ▲ listen 127.0.0.1:<mixed> │
 │      ▼                                    │                         │
 │  NetShim (ByteHook, installed on startup) │                         │
 │      │ rewrite to 127.0.0.1:<relay>      │                         │
 │      │ register src port → destination  │                         │
 │      ▼                   (domain/port)   │                         │
 │  :net process — NetRelay (host code, foreground service)            │
 │      accept → look up → SOCKS5 CONNECT <domain> ┘ (mode B)           │
 │                       or → user-supplied SOCKS5/HTTP (mode A)       │
 │                       or → VpnBridge plugin (mode C)                │
 └────────────────────────────────────────────────────────────────────┘
 Apps outside Vessel: network traffic bypasses every component above.
```

- **NetPolicy** (`vessel-server`) stores the network policy (`DIRECT` / `PROXY` / `PROVIDER`) for each instance and the current exit mode and address. It supplies the policy to guest processes at startup. Changes take effect at the instance's next start; the initial implementation has no live switching.
- **NetShim** (`vessel-native`, `net_route.cpp`) installs hooks in guest processes with policy `PROXY` according to §4.3. `PROVIDER` and `DIRECT` processes have no such hooks.
- **NetRelay** (the host's `:net` process):
  - Listens on a random port on `127.0.0.1`. Accepts only connections with registered source ports and immediately closes others.
  - Establishes the upstream connection for the selected exit mode, then forwards in both directions.
  - Runs a `specialUse` foreground service with the notification "Network isolation is running".

### 4.2 Exit modes

| Mode | Exit | What Vessel needs | What the user does |
|---|---|---|---|
| A Custom address | User-supplied SOCKS5 / HTTP CONNECT address | Minimal clean-room SOCKS5/HTTP client (a few hundred lines) | Enter the address; the proxy may be anywhere, including the LAN or a personal-side client in proxy-only mode |
| B Clash Meta inside Vessel (initial focus) | The guest Clash mixed port | Same as A, with address fixed at `127.0.0.1:<port>`; mark the Clash instance `PROVIDER` and probe the port with a SOCKS5 handshake before use | Turn off "Route System Traffic" in Clash; default port 7890, configurable |
| C VpnBridge plugin (conditional) | Any guest proxy app that only has VPN mode | Virtual `VpnService` (§5) | Download the plugin when needed |

Mode B depends on Clash's proxy-only path when VPN is disabled, which is supported by its source. Mode C would be needed only if mode B were infeasible or its UX unacceptable (e.g. users generally cannot find the setting).

### 4.3 Interception surface (NetShim)

**Hook the following libc symbols through the PLT with ByteHook.**

- `connect` — redirect IPv4/IPv6 TCP according to the rules below.
- `getaddrinfo`, `android_getaddrinfofornet`, `gethostbyname`, `gethostbyname2`, `gethostbyname_r` — return fake IPs.
- `getpeername` — return the original destination (fake IP and port) for a redirected fd, preserving its peer-address contract.
- `sendto`, `sendmsg` — handle UDP and TCP with `MSG_FASTOPEN` (connect first).
- `libnetd_client.so`'s `resNetworkQuery` and `resNetworkSend` (added 2026-11-03) — `android_res_nquery`/`nsend` and Java's `DnsResolver` use these to query netd directly, bypassing the libc functions above. Firefox queries HTTPS records for each domain through `android_res_nquery`. These queries previously used local DNS, leaking DNS on the Vessel side. They now return `EPERM` for all domains requiring rewriting.

**Fake-IP DNS (required).**

- Proxied processes do not resolve domains locally. Local networks may return tampered addresses, and proxy-side rules need domain names.
- Domains map to fake IPs in `198.18.0.0/15` in the original design, with the table held by NetRelay (revised in §12.3).
- The redirected connection registers the domain and upstream CONNECT uses the domain (remote resolution).
- No AAAA records are returned.
- `localhost`, local addresses and literal LAN addresses are left as they are.

**Redirection rules.**

- Loopback, private LAN addresses and Relay's own port connect directly.
- All other TCP is redirected to `127.0.0.1:<relay>`.
- Immediately after initiating a connection, call `getsockname` to get the source port, then register "source port → domain or IP:port" through a Unix datagram socket (a filesystem socket in the host's private directory).
- After accept, Relay looks up the source port, waiting at most one second if the registration is late.
- The app's fd remains a real AF_INET TCP socket, with nonblocking semantics and `setsockopt` behavior preserved.
- This design covers both NSPR/Gecko nonblocking and Java blocking connections **[to verify]**.

**UDP.**

- Proxied processes reject non-DNS UDP by default: `sendto` returns `ENETUNREACH`. QUIC and HTTP/3 consequently fall back to TCP, and WebRTC does not leak the actual exit.
- SOCKS5 UDP ASSOCIATE is an optional future addition.

**Fail closed (default).**

- If the exit is unavailable, connections from proxied apps fail instead of falling back to a direct connection, which could leak the real exit without the user's knowledge.
- The host provides an understandable notice. No direct-fallback option is offered (§10).

**Coverage gaps.**

- Direct syscalls (the Go runtime and some hardening SDKs) bypass the PLT.
- Initially this is a documented limitation. Counting "outbound connections bypassing Shim" in diagnostics by checking unregistered outbound connections from guest processes at Relay is **[feasibility to verify]**.
- A later backstop could use seccomp-bpf `SECCOMP_RET_TRAP`. It must stay out of `PROVIDER` processes.

### 4.4 Guest `VpnService`

- A `vpn_management` (`IVpnManager`) Binder proxy intercepts calls including `prepareVpn` and `establishVpn`.
- Initial behavior: refuse and show Vessel's own notice, "Apps inside Vessel cannot enable a system VPN. To use this app as a network isolation exit, turn off 'Route System Traffic' in its Settings → Network."
- A system VPN authorization page must never be triggered in Vessel's identity.
- When an exit app is auto-started in the background (e.g. Clash's `START_CLASH`), neither the system authorization page nor Vessel's notice appears. The interceptor also informs `:core` through `IVNetService.vpnRefused`. If the exit app was refused within 60 seconds, the "Network exit not ready" notification explains that VPN mode is the cause (added after N1 retesting).
- When mode C is available, this can be handed to VpnBridge (§5).
- `InstallPolicy` describes the limitation for apps declaring `BIND_VPN_SERVICE` as "Built-in VPN is unavailable; the app can serve as a network isolation exit if its VPN mode is turned off."

### 4.5 Process and lifecycle

- `:net` starts only when at least one `PROXY` instance is running and an exit is configured; it stops after the last `PROXY` instance ends.
- Guest Clash runs as an ordinary guest and its `ClashService` foreground service uses existing foreground-service forwarding. N0 correction: the stubs did not declare `specialUse`, so the system refused it. The prototype fell back to `dataSync`, then N1 declared `specialUse` on stubs (§12.1).
- Exit instance startup follows the automatic exit-app startup sequence below.

**Automatic exit-app startup (2026-10-31).**

In mode B, the user opens an isolated app (e.g. Firefox) while the exit app in Vessel (Clash) is not running, or its core is stopped and the exit port unreachable.

Interaction:

1. Choosing an exit app in Settings binds network isolation to that instance and port. No separate manual startup of Clash is required each time.
2. When the isolated app starts, `:net` probes the exit port. If unreachable, start the exit instance's core in the background, without bringing its UI to the foreground.
   - Clash Meta exposes an external-control entry point (`START_CLASH`, handled by a translucent Activity). Whether this can start without UI in a guest was a verification item for N0 (a).
3. During exit startup, NetRelay holds new connections for up to 10 seconds until the port is ready, preventing immediate first-page errors.
4. If the exit is not ready within 10 seconds or lacks a background entry point, fail closed and post a Vessel notification "Network exit not ready" with "Open exit app" to bring the exit instance to the foreground.
5. The user manages the exit instance. Vessel starts it and leaves it running after all isolated apps exit.
6. The "Automatically start exit app" setting is on by default. Turning it off uses the notification path in step 4.

Rationale:

- The user's action is simply to give Firefox an isolated network. Starting Clash manually each time is an extra step.
- Bringing Clash abruptly to the foreground also degrades the experience. Prefer background startup and request a user action only when necessary.

### 4.6 UI (an auxiliary feature with restrained entry points)

- Instance details gain "Network: Direct / Network isolation".
- Settings gains a "Network isolation" page to choose the network exit (an exit app in Vessel and its port, or a custom exit address), toggle "Automatically start exit app" (§4.5), and "Test exit". When the exit is available, query and display its public IP and region through the exit itself (`ExitInfo`: `ipinfo.io/json` first, then `one.one.one.one/cdn-cgi/trace` on failure). Requests occur only on user-initiated tests.
- Follow the naming and wording rules in §1.
- No promotional entry on the library home page.

## 5. VpnBridge plugin (mode C, conditional)

**Constraints.**

- Download on demand, separately from the Vessel APK.
- Bridge only, without the full Clash Meta codebase.

**Mechanism.**

- When the guest proxy app enables VPN mode, `establishVpn` returns one end of a `socketpair` as a fake tun.
- The plugin runs a userspace TCP/IP stack on the other end. For each proxied connection accepted by NetRelay, the stack acts as the client and writes IP packets into the fake tun. The guest proxy app reads and forwards these using its own rules.
- When the guest calls `protect(fd)` (corresponding to `NetworkUtilsInternal.protectFromVpn`, which needs a hook), add that fd to the exemption table.
- DNS: the fake tun's `VpnService.Builder` configuration includes DNS server addresses. The plugin packs UDP port 53 requests destined for them into the fake tun.

**Effect.**

- Clash could work with "Route System Traffic" on, and apps with only or default VPN mode (v2rayNG, NekoBox, etc.) could serve as exits.
- The system would still have no VPN.

**Delivery form (2026-10-31): a native-library package, not a system-installed app.**

- A zip containing:
  - `libvessel_netbridge.so` for each ABI (arm64-v8a, x86_64; armeabi-v7a depending on Vessel's ABIs).
  - `manifest.json` — version, ABI, each `.so`'s SHA-256, minimum Vessel version and plugin C ABI version.
  - `manifest.sig` — Ed25519 signature of the manifest.
  - `NOTICE` — license notices for lwIP and other dependencies.
- The user initiates download from Network isolation settings, with the download entry appearing only when the selected exit app needs VPN mode. The source is Vessel's release page.
- Verify `manifest.sig` with Vessel's embedded Ed25519 public key, then each `.so`'s SHA-256. Delete the package if any check fails.
- Store it in Vessel's private `files/plugins/netbridge/<version>/` directory, loaded only by `:net` through `System.load`. Vessel already loads guest native libraries from private directories.
- Boundary:
  - Kotlin-side `IVpnManager` interception, fake tun fd handling and `protect` exemptions stay in Vessel. They form the isolation pipeline, and the interception is already needed for N1's refusal of `prepare()`.
  - The plugin provides only the lwIP stack and connection-to-packet conversion, communicating with `:net` through versioned C functions (`vnb_abi_version()`, `vnb_start(tun_fd, …)`, etc.).
  - The plugin contains no proxy protocols.
- Reasons for the native-library package:
  - An installed APK is visible to other apps through package queries, adding an enumerable characteristic.
  - A separate APK adds a launcher icon or an "install unknown apps" authorization step.
  - `createPackageContext` requires the plugin to be installed.
  - A `.so` package can be kept out of the host APK and downloaded on demand with minimal user interaction.

**Dependencies.**

- The candidate stack is lwIP (BSD-3-Clause). Keep copyright notices in the plugin NOTICE and Vessel's open-source license page.
- If mode C is implemented, complete the license audit and registry in docs/04 §3.2 first.
- GPL code is excluded (mihomo, sing-box, tun2socks are GPL-3).

Mode C is unimplemented (§12.7).

## 6. Firefox: isolated-process fallback

**Engine-level approach (preferred, general).**

- Run a guest service declaring `isolatedProcess=true` in an ordinary stub process. An isolated process restricts permissions; guest code generally works in a regular process too.
- Support `bindIsolatedService` multi-instance binding with `instanceName`, assigning distinct stub processes for different names of the same declared service.
- Pass through `ParcelFileDescriptor` in Gecko's child-process startup Bundle.

**Actual cause of the representative-app crash (identified in N0).** The three initial hypotheses were wrong. Two engine defects both manifested as `MOZ_CRASH(JNI exception)`.

- `getPackageInfo(GET_SERVICES)` returned null `services`, causing an NPE when Gecko's `ServiceAllocator$DefaultContentPolicy` counted services.
- `updateServiceGroup(conn, …)` received the guest's connection; the system knew only Vessel's replacement connection used to bind.

After the fixes, Firefox 158.0.2 uses ordinary `tab*` content processes by default and browses normally in Vessel. Isolated-service fallback is still needed because Nimbus can enable isolated content processes and Chrome relies on them. N2 found a way to trigger the path and completed the implementation (§13).

**App-level alternative.**

- Let Gecko use its existing non-isolated `tab*` path (when `isolated_content_processes_enabled` is off).
- Per-app compatibility adjustments are allowed (§10). Firefox no longer needs this adjustment with the general isolated-service fallback (§13).

**Network.**

- Gecko handles networking in the parent process. N0 verified that there was no `:socket` process and all connections and DNS were in Firefox's main process.
- Gecko reads the device proxy (e.g. Wi-Fi proxy) via `ConnectivityManager.getDefaultProxy()`. Redirected processes must not see it because traffic would first go to the LAN proxy, whose address connects directly under the routing rules (reproduced in N0, §12.1).
- Shim is installed in every process belonging to a `PROXY` instance.
- If Firefox has DoH (TRR) enabled, its TCP connection goes through the proxy too.

Chrome's render processes also depend on isolated processes and may use app zygote (unverified). Chrome remains to be evaluated.

## 7. Detection surface (recorded honestly)

For apps outside Vessel:

- No VPN network, tun interface or system proxy.
- The observable items are Vessel's installation and two TCP ports on loopback: Relay's random port, plus Clash's mixed port in mode B (default 7890, a common port scanned by detectors; the UI suggests changing it to a random port).
- Relay immediately closes unregistered connections, though the port itself can still be probed.
- Since Android 10, ordinary apps cannot read `/proc/net/tcp` and can only probe actively.
- These are inherent characteristics of the design, documented in the FAQ without concealment (docs/04 §2).

Proxied guests inside Vessel see an ordinary direct network with no VPN.

## 8. Implementation and verification scope

| Scope | Findings |
|---|---|
| N0 feasibility (2026-10-31) | Pixel 5 / API 34: Clash started its core, fetched subscriptions and listened in proxy-only mode. VPN authorization and Firefox crash causes were identified; the blocking-connection redirection prototype opened Google via Clash. Mode B is feasible (§11). |
| N1 network isolation (2026-11-01) | NetPolicy, NetShim, NetRelay, VPN interception, UI, diagnostics and tests are implemented. Each API 31–37 emulator passed 21/21 engine checks and 5/5 network-isolation checks. API 35/36/37 each passed the long run (1805/1806/1803 s), with 16 KB pages on API 37. All seven §9 checks passed on Pixel 5. |
| N2 Firefox isolated services (2026-11-01) | Isolated-service fallback enabled by default. Firefox/Fennec isolated mode passed 4/4 on each API 31–37 emulator (`45bd589`), Pixel 5 and Pixel 7. Real-device retesting found no regression; all seven S1 checks passed on both phones (§13). |
| N3 VpnBridge | Mode C is unimplemented. If VPN-only exit apps need support, reevaluate §5; acceptance would require S1 to pass with Clash (VPN enabled) and v2rayNG as exits. |

## 9. Acceptance (N1, based on S1)

1. Firefox (`PROXY`) opens google.com and x.com successfully; its exit IP matches the proxy's.
2. At the same time a test app installed outside Vessel reads `TRANSPORT_VPN=false`, no tun/ppp/wg in `NetworkInterface`, no `httpProxy` in `allNetworks`, and the local network's exit IP.
3. A `DIRECT` guest has the local network's exit IP.
4. After Clash stops, Firefox connections fail with a Vessel notice, without falling back to direct.
5. When the guest calls `VpnService.prepare()`, no system authorization page appears.
6. Fake IPs do not leak outside Vessel: DNS results for external apps are unaffected.
7. Behavior remains consistent after restarting instances, ending runs and switching policies.

## 10. Decisions (settled 2026-10-31)

| Decision | Conclusion |
|---|---|
| Route private LAN addresses through the exit? | Direct (RFC 1918, link-local, `127.0.0.0/8`, `::1`; loopback is already direct). |
| Allow direct connections when the exit is unavailable? | No, fail closed. |
| Automatically start the exit instance? | Yes: background startup of its core, with connections waiting up to 10 seconds; on failure, notify with one-tap opening of the exit app. Configurable in Settings (§4.5). |
| Accept per-app compatibility adjustments? | Yes, e.g. disabling Firefox's isolated content processes. Record package name, reason and removal condition in the compatibility layer for each adjustment. |
| Plugin delivery | Native-library package (zip of per-ABI `.so` files and signed manifest), downloaded and loaded from private storage. Audit lwIP's license if N3 starts (§5). |
| Public naming and wording | "Network isolation"; no proxy terminology in UI or public materials. Entry points are instance details and Settings, without library home or store-description promotion (§1). |
| Default process slots (added 2026-10-31) | Eight, matching the declared grid. N0 observed seven Firefox processes plus one exit. N1 set `StubProcessPool.DEFAULT_ACTIVE_SLOTS` to 8 and removed `slot_count`; the N0 prototype default was still four (§12.1 P5). |
| Guest FGS `specialUse` (added 2026-10-31) | Adopt §12.1 P4: stubs declare `specialUse` with `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` ("Runs the foreground work of an app the user runs inside Vessel"). If distributed through Play, submit the specialUse declaration using the wording in §12.1, without proxy terminology. |
| System VPN confirmation (added 2026-10-31) | Adopt §12.6: `prepareVpn` returns false for guests. Starting `com.android.vpndialogs/.ConfirmDialog` opens Vessel's dialog-style notice (§4.4), then returns `RESULT_CANCELED` when acknowledged. The system confirmation page must never appear. |

## 11. Verification items (N0 results, 2026-10-31, Pixel 5 / API 34)

1. Can guest Clash's `ClashService` run stably in Vessel (Go signal handling alongside ByteHook, foreground-service forwarding), and can the external-control entry `START_CLASH` start the core in the background without UI (§4.5)?
   - **Result: yes, with three engine fixes** — cross-process provider routing, `specialUse` FGS type, and exit-process pinning. The core starts, subscriptions work and `[::]:7890` listens; the FGS was forwarded as `dataSync` in the prototype. No crashes were seen in repeated Go/ByteHook coexistence experiments.
   - `START_CLASH`: **starts**, with the port ready 3.9 s after cold start. `ExternalControlActivity` uses `Theme.NoDisplay`, however, and Vessel chose an opaque stub, flashing a blank screen for about 1–2 s with a Toast. This did not yet count as UI-free. N1's transparent stub fixes it (§12.5).
2. What actually happens when the guest calls `VpnService.prepare()` / `establish()` without a `vpn_management` proxy?
   - **Result:** `prepareVpn` goes straight to the system with the guest package, and `Vpn.verifyCallingUidAndPackage` throws `SecurityException`, crashing Clash's UI. **No system VPN authorization page appears**, `establish()` is never reached, and there is no system VPN. The interceptor must preserve the guest package rather than rewrite it to the host (§12.6).
3. The cause of Fennec's representative-app crash, and whether Firefox can open pages after isolated-service fallback.
   - **Result:** two engine defects unrelated to isolated processes (§6). After fixes, Firefox opened baidu.com and then Google through the redirection prototype. The isolated-service fallback prototype was complete, but Firefox's default path did not exercise it on the real device; N2 covered it.
4. Is the nonblocking `connect` plus source-port registration approach reliable under NSPR (Gecko), OkHttp and Cronet?
   - **Partial verification:** the N0 prototype completed SOCKS handshakes synchronously in the hook (temporarily making nonblocking fds blocking). All 56 Gecko/NSPR connections succeeded. Relay-based source-port registration, OkHttp and Cronet were unverified at this point and became N1 device-test items (§12.2).
5. Does Gecko on Android use a `:socket` network process, and does all Firefox DNS go through `getaddrinfo`?
   - **Result:** no `:socket` process; all requests in the main process. During this observation all DNS used `getaddrinfo` (30 calls), with zero calls to `android_getaddrinfofornet`. No separate DoH connection was seen (it would also be redirected TCP).
6. Can Relay keep working under Android 15+ background-network limits as a `specialUse` FGS?
   - **Result (2026-11-01, x86_64 emulators API 35/36/37, API 37 with 16 KB pages): yes.** The `NetworkIsolationDeviceTest` long run left the guest in the background, turned off the screen and forced Doze for 30 minutes. The same `:net` process was still an FGS, the guest process was unchanged and new connections still went through the exit. Each emulator passed 1/1.
   - **Real device (2026-11-02, Pixel 7 / Android 17): one pass**, with Clash inside Vessel as exit, 1803 s. At the end `:net` remained running and the app standby bucket was ACTIVE. The phone was powered via USB, the screen was turned on during the run, and there is only one sample. Non-Pixel OEM power-management layers are unverified.

## 12. N1 detailed design (based on N0 findings, 2026-10-31)

This section records the N0 findings and the key technical points of the N1 implementation. See §4 for the overall architecture; details follow this section. The prototype debug flags have been removed.

### 12.1 Engine prerequisites from N0 (before NetShim)

N0 proved mode B feasible subject to six engine capabilities becoming defaults. Each must pass the representative-app and engine regressions.

| # | Capability | N0 prototype flag | N1 implementation |
|---|---|---|---|
| P1 | `getPackageInfo` returns the four kinds of guest components | `guest_component_lists` | Enabled by default; populate only when requested by flags, including each component's `android:process` |
| P2 | Map `updateServiceGroup` to the binding substitute | `service_group_mapping` | Enabled by default |
| P3 | Route cross-process guest providers | `guest_provider_routing` | Enabled by default. The provider process publishes its binder to `:core` (`IVActivityService.publishProvider`); sibling processes wake it on demand and wait up to 10 s. Device test: a guest's UI process queries a provider in `:remote` while the host also has the real app of the same package installed |
| P4 | FGS type `specialUse` | `fgs_type_fallback` (fall back to `dataSync`) | Add `specialUse` to stub services' `foregroundServiceType`, with `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` on each stub; update `FgsTypePolicy.HOST_OFFERED_TYPES`. The specialUse store declaration describes forwarding foreground work of apps the user runs in Vessel. `dataSync` is limited to six hours per 24 hours from Android 15. Play Console declaration: "Vessel runs apps the user adds to it in its own processes. When such an app starts a foreground service, Vessel runs it as a foreground service of its own so the work the user started continues; the notification names the app." |
| P5 | Process slots | `slot_count`, `pin_guest_processes` | Keep eight declared slots (`0332098`), enable all eight by default (seven Firefox processes plus one exit), well below the phantom-process cap of 32. Processes running an FGS in `PROVIDER` instances are pinned automatically, without hardcoding package names. Default count is eight (§10) |
| P6 | Redirected processes do not see the device proxy | Part of `net_redirect` | When NetShim is installed, `IConnectivityManager.getProxyForNetwork/getGlobalProxy` returns null, `ProxySelector` returns `NO_PROXY`, and `http(s).proxy*` properties are cleared. Also intercept `ActivityThread.updateHttpProxy` to prevent proxy-change broadcasts restoring the settings |

Two further UX issues were addressed in N1:

- Framework transparent themes such as `Theme.NoDisplay` / `Theme.Translucent*` choose a translucent stub (`StubActivityPolicy`); otherwise `START_CLASH` flashes a blank screen.
- Clash's displayed running state was inaccurate (the core was running but the UI said Stopped), initially a compatibility item outside N1's acceptance gate. **On 2026-11-03 this was identified as an engine defect and fixed:** Clash's start, stop and status broadcasts use `setPackage(<its own package>)` and a self-defined permission `<package>.permission.RECEIVE_BROADCASTS`. The engine removed the permission on the receiving side only, leaving the original package and permission on the sending side. The system knew neither and delivered the broadcast to nobody, so the state stuck at Running or Stopped and stopping failed. Now a guest's broadcasts to itself are sent to the host package without the guest's own permission (`VAmIdentityProxy`); runtime-registered receivers are dispatched by `GuestRegisteredReceiver`, which restores the guest package (Clash discards status broadcasts with another package). On Pixel 7, Running ↔ Stopped transitions work and port 7890 opens and closes accordingly.

### 12.2 NetShim ↔ NetRelay registration protocol

The N0 prototype completed SOCKS handshakes synchronously inside the hook. It proved the interception surface and exit feasible, but blocked the calling thread (Gecko's socket thread) and could not wait ten seconds for an exit (§4.5). N1 uses Relay instead.

**Connection flow (inside the guest process, `connect` hook).**

1. Check that the connection is TCP and the destination nonlocal (local rules as in §10); otherwise call the original function.
2. Rewrite the destination to `127.0.0.1:<relayPort>` and call the original `connect`, **preserving the caller's blocking/nonblocking semantics**. Nonblocking calls return `EINPROGRESS` as usual.
3. For loopback connections, the kernel assigns a source port before `connect()` returns. Immediately obtain it with `getsockname`, send the registration message below, and return.
4. If sending fails, terminate the connection with `shutdown(SHUT_RDWR)` on the fd so the app sees a failure (fail closed).

**Registration channel.**

- The `:net` process binds a Unix datagram socket in the host's private directory, `files/vessel/net/relay.sock` (filesystem socket outside the abstract namespace, so other apps cannot probe it).
- Each guest process opens a `SOCK_DGRAM` and connects to it on first registration, then reuses it.
- `:net` uses `SO_PASSCRED` to check every message has the host UID, dropping mismatches.

**Message (little endian, fixed header + variable address, max 300 bytes).**

| Field | Length | Meaning |
|---|---|---|
| `magic` | 2 | `0x564E` ("VN") |
| `version` | 1 | 1 |
| `type` | 1 | 1 = REGISTER, 2 = CANCEL (app closed the fd before connection) |
| `srcPort` | 2 | Source port (host byte order) |
| `dstPort` | 2 | Original destination port |
| `vuid` | 4 | Instance |
| `pid` | 4 | Diagnostics |
| `addrType` | 1 | 1 = IPv4, 4 = IPv6, 3 = domain |
| `addrLen` | 1 | Address or domain length (domain ≤ 253) |
| `addr` | n | Raw IPv4/IPv6 bytes or domain (from this process's fake-IP table) |

**Relay side.**

- On `accept`, get the peer port and look up its registration. Wait up to one second for a missing registration, then immediately close the connection (RST) if still absent.
- On a match, establish the upstream connection according to exit mode. Modes A/B send SOCKS5 CONNECT (prefer the domain); if the exit is unready, wait as in §12.5.
- Entry lifetime: remove any entry that has not been accepted within ten seconds of registration; remove it immediately after accept (Relay owns the connection itself). Key by `srcPort`, using the latest registration when ports are reused.
- Count forwarded, failed, exit-not-ready and unregistered connections per instance for diagnostics.

**Rejected alternatives.**

- N0's synchronous in-hook handshake: simple, but it blocks app threads and cannot wait for exit availability.
- `SO_ORIGINAL_DST`: needs iptables transparent proxying, requiring root.

### 12.3 Fake-IP DNS table

In N0, Gecko's DNS and connect occurred in the same process, and the §12.2 registration message carries the domain directly. Thus **the fake-IP table lives in the guest process rather than NetRelay** (revising §4.3's initial design).

- Use `198.19.0.0/16` (65,534 addresses), avoiding Clash's own default `198.18.0.1/16` and confusion in logs.
- Mapping: lowercase the domain and remove its trailing dot to form the key. Stable within a process.
- Capacity and eviction: at most 65,534 entries; evict by recency when full, except entries allocated within the last ten minutes. Connecting to an evicted fake IP cannot resolve the domain and returns `EHOSTUNREACH` (fail closed).
- Lifetime: per process, no persistence. After an instance restarts the table is rebuilt; app DNS caches may retain the old fake IPs for a few minutes, during which `connect` cannot look them up. Set Java's `networkaddress.cache.ttl` to 60 s when installing Shim. Gecko's DNS cache clears on process restart.
- Cross-process fake IPs (e.g. resolved in one process and sent through IPC for another to connect) fail closed on a miss. N0 did not observe this, so it is a known limitation.
- Return no AAAA records; literal addresses, `localhost` and `*.local` are left alone.
- Reject all UDP to nonlocal addresses from proxied processes (`connect`/`sendto`/`sendmsg`/`sendmmsg` return `ENETUNREACH`), **including app-originated DNS**, to make apps fall back to `getaddrinfo` without local domain resolution. The libc resolver's own UDP bypasses hooks and works normally.

### 12.4 NetPolicy data model and persistence

- Server-side storage: `system/net.tsv`, atomically written with the existing `TableFile`. Separate from `packages.tsv`, which needs no migration. First line `#net\t1`, then one entry per line:
  - `policy\t<vuid>\t<DIRECT|PROXY|PROVIDER>` — defaults to `DIRECT`.
  - `egress\t<APP|ADDRESS>\t<vuid or scheme>\t<host>\t<port>\t<autoStart 0|1>` — at most one; for `APP`, host is `127.0.0.1` and vuid is the exit instance.
- Constraints:
  - The chosen exit instance automatically becomes `PROVIDER`; changing the exit restores it to `DIRECT`.
  - Removing an instance removes its policy. If it is the exit, also clear egress; all `PROXY` instances see "exit not configured" on their next start (fail closed, with notice).
- Interface: new V-service `"net"` (`IVNetService`).

| Method | Meaning |
|---|---|
| `int policyOf(int vuid)` | Called by guest process at `bindApplication` to determine whether to install NetShim |
| `void setPolicy(int vuid, int policy)` | UI call, effective on next instance start (§4.1) |
| `Bundle egress()` / `void setEgress(Bundle)` | Exit configuration |
| `Bundle relayEndpoint()` | `{port, socketPath}`; server starts `:net` if needed and returns the endpoint |
| `Bundle status()` | State-machine state and counters for diagnostics |

- Version: `#net\t1` is the schema version. Unknown versions are read-only and reported as errors in diagnostics.

### 12.5 `:net` process and automatic exit startup state machine

`:net` is a host process with a `specialUse` FGS, "Network isolation is running".

| State | Entry condition | Behavior | Exit |
|---|---|---|---|
| `STOPPED` | No running `PROXY` instance | No process | First `PROXY` process calls `relayEndpoint()` → `STARTING` |
| `STARTING` | — | Start FGS, listen on random port and registration socket | Complete → `PROBING` |
| `PROBING` | — | Probe exit with SOCKS5 handshake (`APP` first probes `127.0.0.1:<port>`) | Success → `READY`; failure, exit = `APP` and auto-start enabled → `LAUNCHING_EXIT`; otherwise → `EXIT_DOWN` |
| `LAUNCHING_EXIT` | — | Background launch using exit app profile (Clash: `START_CLASH` through transparent stub, measured N0 cold-start readiness 3.9 s). Probe every 250 ms; hold new connections up to ten seconds | Ready → `READY`; timeout → `EXIT_DOWN` |
| `READY` | — | Forward; probe exit once per upstream failure | Probe failure → `PROBING` (auto-start only once) |
| `EXIT_DOWN` | — | New connections fail immediately (fail closed); Vessel notification "Network exit not ready" with "Open exit app" action | User taps notification or next `relayEndpoint()` → `PROBING` |
| `STOPPING` | All processes of last `PROXY` instance end (server slot table) | Close listeners, stop FGS; `:core` drops endpoint concurrently, then `:net` exits (N1 retest: a cached `:net` process would otherwise leave `:core` holding a closed port) | → `STOPPED` |

Additional notes:

- Exit app profile (N1 includes only Clash Meta): package name, background-start method (`START_CLASH` action and component), default port 7890, and wording for the notice to disable VPN mode.
- Starting the exit requires a visible Vessel window (BAL), satisfied when the user has just opened an isolated app. N0 startup from Vessel's own process gave `BAL_ALLOW_PERMISSION`. On refusal, enter `EXIT_DOWN` and use the notification path.
- Vessel only starts the exit; the user stops it (§4.5 item 5).
- Clash's mixed port listens on `[::]` (measured in N0), so apps outside Vessel can also connect. Exit settings advise disabling "Allow LAN" in Clash and choosing a random port, without proxy terminology (§1).

### 12.6 `vpn_management` proxy interface

N0 confirmed that without the proxy, guest `prepareVpn` goes straight to the system with the guest package, is rejected with `SecurityException`, and shows no authorization page. N1 requires **neither a system authorization page nor a guest crash**.

| `IVpnManager` method | Guest handling |
|---|---|
| `prepareVpn(old, new, userId)` | Return `false` (unauthorized), no system call |
| `establishVpn(config)` | Return `null`, no system call |
| `setVpnPackageAuthorization`, `setAlwaysOnVpnPackage`, `startVpnProfile`, `provisionVpnProfile`, `deleteVpnProfile`, `startLegacyVpn` | Throw `SecurityException` (matching system behavior without permission), no system call |
| Read-only methods, e.g. `getVpnConfig`, `getLegacyVpnInfo`, `isAlwaysOnVpnPackageSupported`, `getAlwaysOnVpnPackage` | Pass through (read-only, no state change) |
| All other methods | Throw `SecurityException` (default deny; only listed read-only methods pass through, so future system methods are denied too) |

Additionally:

- After `prepareVpn` returns `false`, `VpnService.prepare()` hands the guest an Intent for the system confirmation page (`com.android.vpndialogs/.ConfirmDialog`), which the guest will then start. Activity-start interception must recognize this component, show Vessel's own notice (§4.4) instead, and return `RESULT_CANCELED`. **This step must be intercepted or the system would authorize a VPN in Vessel's identity.**
- The proxy must never use the generic `HostIdentityHandler`, which rewrites the guest package to the host and would let the system authorize Vessel. A JVM test pins the absence of both package rewriting and system calls.
- Guest-service `BIND_VPN_SERVICE` binding (`TunService`) remains unsupported; `InstallPolicy` uses the wording in §4.4.

### 12.7 Mode C

N0 concluded mode B is feasible, so N1 did not need mode C and the plugin's C ABI is unspecified. Reevaluate only when VPN-only exit apps need support (§5).

### 12.8 N1 components and acceptance

| Component | Content | Acceptance |
|---|---|---|
| W1 Engine prerequisites | §12.1 P1–P5: defaults without experiment flags, `specialUse` stubs, eight active slots, automatic pinning of FGS processes in `PROVIDER` instances (with W3) | JVM tests, gates, engine group 21/21 |
| W2 NetShim | §12.2, §12.3: connect redirection to Relay and registration, per-process fake-IP table (198.19.0.0/16), `getpeername`, UDP (`connect`/`sendto`/`sendmsg`), device-proxy suppression (P6) | Native unit and device tests |
| W3 NetPolicy | §12.4: `net.tsv`, `IVNetService` | JVM tests |
| W4 NetRelay | §12.2 Relay side, §12.5 state machine, exit probing and automatic startup, FGS and notifications | JVM tests (local loopback servers) and device tests |
| W5 VPN interception | §12.6 | JVM tests for no package rewriting and no system calls; device test with Clash VPN enabled shows only Vessel's notice |
| W6 UI | §4.6: Network in instance details, Network isolation in Settings, test exit | Layout review |
| W7 Acceptance | Seven §9 items on Pixel 5 (API 34); §11 item 6 on Android 15+ emulators | §8 findings |

Two additional engine fixes were verified: slot eviction could select the requesting process itself (`7de0ee0`), and Activities with transparent themes previously used opaque stubs (`bda55e0`). On 2026-11-01 all seven §9 items passed on Pixel 5 and §11 item 6 passed on API 35–37 emulators. The API 31–37 matrix is in §8.

## 13. N2: isolated-service fallback (2026-11-01)

This section records the design choices, trigger conditions and verification findings for isolated-service fallback.

### 13.1 How Firefox enters isolated-content-process mode

- Firefox 158.0.2's Fenix layer uses `Settings.isIsolatedProcessEnabled` to select the content-process type and passes the result to `GeckoRuntimeSettings.Builder.isolatedProcessEnabled`.
  - It reads `pref_key_enable_isolated_process` from `fenix_preferences.xml`.
  - If missing, it defaults to the Nimbus feature `isolated-content-processes`'s `enabled` value (release default false).
- The toggle is "Secret Settings → Enable Isolated Content Process", visible only in Nightly/debug builds (`ReleaseChannel.isNightlyOrDebug`). Releases can enable it only through Nimbus or that preference.
- Once enabled, Gecko calls `bindIsolatedService(isolatedTab0, instance name = random UUID)` for every content process: one process per instance name of the single declared service (`:isolatedTab_disable_art_image_0`, `isolatedProcess=true`), capped at 40 (`MAX_NUM_ISOLATED_CONTENT_SERVICES`).
- There is also an app zygote variant, `pref_key_enable_app_zygote_process`, likewise visible only in Nightly/debug. Enabling it binds `zygoteTab` (`useAppZygote=true`, `zygotePreloadName=org.mozilla.gecko.process.ZygotePreload`), again with distinct UUID instance names.
- The experiment set the preference in the Firefox instance's `fenix_preferences.xml` inside Vessel (equivalent to activation through Nimbus), with no APK modification.

### 13.2 Trade-offs

| Question | Conclusion | Rationale |
|---|---|---|
| Default or per-app enablement | **Enabled by default in the engine, for all apps.** Initially behind `isolated_service_fallback`; the flag was removed after engine, isolated-service and network-isolation device tests, and Firefox's representative-app steps (4/4), passed on Pixel 5 and emulators. The full representative-app regression on API 36/37 emulators moved Fennec from unsupported to passing (all seven steps OK); the other 14 apps matched baseline (`45bd589`) | This path applies only to named-instance binding of guest services declared `isolatedProcess`. Without fallback, the system invariably rejects the call (`ActiveServices.retrieveServiceLocked`) and Gecko hits `MOZ_CRASH`, so there is no useful off behavior. Mozilla remotely chooses the Firefox path through Nimbus, which per-package enablement cannot keep up with; Chrome-family apps need this too. The Firefox-specific adjustment in §10 is therefore unnecessary |
| Security surface | Accept fallback: the instance runs in an ordinary `:pN`, with the same permissions as other processes of this guest (Vessel's UID, docs/04 §1) | Vessel cannot allocate a separate isolated UID for guests. Fallback weakens only the guest's own sandbox, with no increase in permissions outside Vessel. `Process.isIsolated()` is false, so Gecko uses the non-isolated branch (e.g. can get `getExternalFilesDir`), with no harm observed |
| Instance identity | Slot key is `<declared process name>#<instance name>` (`IsolatedInstances`); the guest still sees the declared process name (`ServiceInfo.processName`, `Application.getProcessName()`, cmdline suffix `<host>:pN:isolatedTab_disable_art_image_0`), consistent with native behavior | N0 appended the UUID to the process name, exceeding cmdline capacity and changing the name seen by the guest. Declared process names contain no `#`, so splitting at the first `#` is unambiguous |
| Limited to isolated services | Allocate per-instance processes only for services declaring `isolatedProcess=true` in the manifest (parsed into `VComponent.isolatedProcess`). Pass non-isolated services with instance names through to the system, where they fail as on native Android | Preserves the platform contract |
| Slot pressure | **Keep eight slots.** One per instance, no merging; on overflow, evict by LRU, excluding visible tasks, the requester and pinned processes | Observed Firefox isolated mode: main, `:crashhelper`, `:gpu`, on-demand `:utility`/`:media`, two to four content instances, and the exit's pinned Clash `:background` exceed eight slots, triggering eviction (`:crashhelper` was evicted for `:utility`). Each process uses about 250 MB resident (`VmRSS`), so more slots increase memory pressure. Gecko handles a lost content process with a reloadable crashed-tab page. Each Gecko child is one whole libxul instance; two cannot share a process. Eviction counts are tracked in regression and may guide reevaluation |
| PFDs in Gecko launch parameters | **No engine change needed** | Gecko passes fds through `IChildProcess.start(…, Bundle, …, ParcelFileDescriptor[])` on its own child-process binder. The system supplies this binder directly to the guest in `onServiceConnected`, and Vessel does not proxy it. Bind Intents cannot carry fds (rejected by the platform), so `ServiceStash` never encounters them. Device tests cover fd arrays and fds in Bundles |
| Reclaim after unbind | After the instance's last guest service stops (`STOP_SERVICE`), the process exits. `:core` releases the slot on attach-token death. Instance processes install no guest content providers | Matches the platform's isolated-process lifecycle. Gecko uses one-shot UUIDs; otherwise used instances would occupy cached slots until evicted by LRU |
| Reclaim after process death | Killing or crashing releases the slot on attach-token death. Guest receives `onServiceDisconnected` and can rebind with the same instance name | Device tests cover rebind after kill. Gecko itself chooses a new UUID |
| Slot exhaustion | If no slot can be allocated (others are visible, requesting or pinned), binding fails within Vessel: `bindIsolatedService` returns false without calling the system | Follows N1's rule: guest services that cannot be placed must not be handed to the system in their own component names |
| App zygote (`useAppZygote`) | **Evaluated only, unimplemented** | Firefox's zygote variant works with fallback (observed browsing google.com.hk): instances start in regular stubs, without `ZygotePreload`, losing the preload startup speedup only. Vessel cannot create a guest app zygote: the system creates it from the host manifest's `zygotePreloadName` and runs host code, which cannot be replaced with guest code. Chrome rendering also uses app zygote; revisit when Chrome enters scope |

## 14. Real-device verification findings (2026-11-03, Pixel 7 / Android 17)

| # | Issue | Finding | Resolution |
|---|---|---|---|
| 1 | Test exit address remains in Settings when a long run is interrupted | Test defect: exit restored only in `@AfterClass`, which is never called if the process is killed (USB disconnect or the next `am instrument` force-stopping the package). The next run then saves the leftover address as the "original exit" | Tests borrow the exit (`setEgress` with `restoreOnDeath`). Previous exit is written to `system/net-loan.tsv` (`NetTable.lend`); `:core` restores immediately on test-process death, or on next start if `:core` is also killed. Both kill modes restored the original exit on Pixel 7 |
| 2 | Tapping browser address bar does not show keyboard | Engine defect affecting **all guests** (including Clash's input fields): `EditorInfo.packageName` contains the guest name, rejected by the input method service when checking calling UID ("reported an invalid package name") | The `input_method` client proxy (`GuestInputMethod`) rewrites the guest package to the host before calling the system |
| 3 | Clash state stuck; start and stop ineffective | Engine defect, see §12.1 | Fixed as in §12.1 |
| 4 | Firefox connections frequently interrupted | `ip.net.coffee`'s "connection was reset" was reproduced through Clash port 7890 directly, bypassing Vessel. Clash logs showed the connection was handed to the node. No interruption was reproduced on Relay's side | Relay logs closed connections (tag `VesselRelay`, first 500: unregistered, unreachable exit, exit refusal, etc.). After `:core` restarts, `:net` reports the endpoint again when restarted. See the outstanding item below |
| 5 | DNS leak test reports leaks | Two sources: (a) Vessel-side Firefox HTTPS record queries went through local DNS (§4.3), now blocked; (b) exit-side Clash uses configured domestic DNS (`doh.pub`, `dns.alidns.com`, etc.) to resolve domains needed for IP-based rules. The test sees these resolvers. (b) is outside Vessel and can only be changed in Clash | After the fix Firefox's `dns_queries_blocked` counter increases. Remaining leak-test results came entirely from Clash's domestic upstreams. Configure Clash DNS so rule-matching resolution goes through the proxy (e.g. nameserver using DoH via a proxy group, or enable `respect-rules`) |

Outstanding (issue 4): during use, Firefox child processes (`:tab`, `:gpu`, `:crashhelper`) died in batches while visible (`ActivityManager: … has died: fg BTOP`, `exit-info` = `SIGNALED`), then Firefox reloaded pages. Whether this is slot eviction or Gecko ending its own processes is undiagnosed.

**Root cause of issue 4 (second investigation on 2026-11-03, Pixel 7).** Manual verification found google.com and x.com consistently unreachable due to a Vessel defect.

- When Firefox's main process (which handles all networking) started while Vessel had neither a foreground window nor FGS (e.g. system restart after screen lock or restart after force-stop), Android 17 denied `:core`'s `startForegroundService` for `:net` (`Background started FGS: Disallowed … NetRelayService`).
- NetShim fetched the Relay endpoint only at process startup; if none was available, it targeted a nonexistent endpoint and never updated. Returning Firefox to the foreground allowed `:net` to start, but all connections in that process still failed (observed `tcp_redirected=0 tcp_failed=208`) until Firefox restarted. The same happened on an intervening `:net` restart (port change).
- Fix: NetShim's endpoint can be replaced while running (`vessel_net_update`). `:core` pushes the endpoint (or "no Relay") to each PROXY process when Relay reports or dies (one-way transaction 1 on the process token). A foreground process without an endpoint asks `:core` again every second, when FGS startup is allowed. On Pixel 7, after killing `:net` all Firefox processes switched to the new endpoint within 200 ms. After killing both `:net` and Clash while Vessel was in the background, Firefox recovered networking on return to the foreground.

Two exit-side observations from the same investigation:

- Through the tested Singapore node, Google returned 302 for mobile browsers to `http://www.google.cn/m` (desktop UA went to google.com.hk). The Clash rules used for testing connected `.cn` directly, producing the Google China 404 page. A curl request with Firefox's UA directly through Clash port 7890 reproduced the result.
- x.com also timed out directly through Clash, recovering a few minutes later. After the fix, Firefox opened x.com normally through Vessel.
