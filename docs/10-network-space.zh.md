# 10 — 网络隔离（内部代号：网络空间）：技术方案

英文版：[10-network-space.md](10-network-space.md)。

状态：**随 v0.3.0 发布（2026-11-03）**。模式 A/B 已实现，隔离服务降级默认开启（§13），模式 C 尚未实现（§12.7）。验证结论见 §8、§11、§14，详细设计见 §12，决定见 §10。

---

## 1. 定位与边界

**定位。** 网络空间是 Vessel 的附加功能，不是核心卖点。它给 Vessel 空间里的应用提供应用层网络隔离：用户可以让这些应用改走自己指定的代理，手机上其他应用和系统的网络环境完全不变，系统中也不出现 VPN、tun 接口或系统代理。

**Vessel 不做代理工具。**
- 不提供节点、订阅、规则或任何代理协议（SS/VMess/Trojan 等）。
- 出口永远是用户自己的代理：可以是用户装进 Vessel 的 Clash Meta，也可以是用户填写的一个 SOCKS5/HTTP 地址。
- Vessel 本体只包含重定向和一个最小的 SOCKS5/HTTP CONNECT 客户端。

**非目标。**
- 不改变 Vessel 外任何应用的网络环境，也不对它们做任何检测或规避（docs/04 §2）。
- 首版不覆盖系统空间（工作资料），那里的应用是真实安装，不经过引擎。
- 不承诺所有 guest 的流量都能被重定向。直接发系统调用的代码（如 Go 运行时）不经过 libc，见 §4.3。
- 对外文案不出现"绕过检测""翻墙"一类表述。

**命名与文案（2026-10-31）。**
- 对外名称是 **"网络隔离"**。"网络空间"和 `network-space` 只作内部代号，用于文档、代码包名和日志标签，不出现在界面上。
- 界面、通知、错误提示、商店描述和发布说明里，不出现"代理""翻墙""科学上网""VPN 替代"一类词。
- 界面用语固定为：网络隔离、网络出口、出口应用、出口地址、直连。协议名（SOCKS5、HTTP）只作为"出口地址"的类型标签出现。
- 唯一例外是引用第三方应用自己的设置项名称（如 Clash 的"Route System Traffic"），因为用户要照着去找。
- 本文档和代码注释可以使用"代理"等技术术语。

## 2. 目标场景与成功标准

**S1：** 用户在 Vessel 空间里装了 Firefox 和 Clash Meta。
- 在 Clash 里导入自己的订阅，关闭"Route System Traffic"，然后启动 Clash。
- 在 Vessel 里给 Firefox 打开"网络隔离"。
- Firefox 打开 google.com，出口 IP 是代理的 IP。
- 同一时间，手机上 Vessel 外的应用：出口 IP 不变，`TRANSPORT_VPN` 为假，网络接口里没有 tun，系统代理为空。

N1 的验收用例（§9）以 S1 为准。Chrome 依赖隔离进程和 app zygote（尚未核实），不在首期范围内。

## 3. 现状与差距

| 对象 | 现状 | 差距 |
|---|---|---|
| Vessel 引擎 | `vessel-native` 已经用 bytehook 对 libc 做文件路由（`bytehook_hook_partial`，按调用方过滤）。`connectivity`、`servicediscovery` 已走 Binder 代理（`GuestClientHooks`）。宿主 `:core` 里有 `specialUse` 前台服务，但 **guest 服务所用的 stub 不声明 `specialUse`**（N0 订正）。 | 没有网络重定向。没有代理 `vpn_management`。不支持 `isolatedProcess` 的多实例（N2 已补，§13）。N0 另发现：guest 跨进程 provider 未路由；`getPackageInfo` 不返回组件列表；`updateServiceGroup` 未映射；只有 4 个进程槽位（见 §12.1）。 |
| Firefox 158.0.2 | 87 个 Gecko 子进程服务，其中 41 个 `isolatedTab*` 为 `isolatedProcess=true`，另有非隔离的 `tab*`、`:socket`、`:gpu` 等。远程实验开关 `isolated_content_processes_enabled` 可以关掉隔离内容进程。正式版没有 `about:config`。 | R07 中同一内核（Fennec）在子进程启动时崩溃。N0 查明是两个引擎缺陷，与隔离进程无关；修复后默认走非隔离 `tab*` 进程，见 §6。 |
| Clash Meta 2.11.32 | `enableVpn=false` 时只启动 `ClashService`（`:background`，`specialUse`），只开本地 mixed/socks 端口（N0：实际监听 `[::]:7890`）。内核 `libclash.so` 是 Go 写的，网络走原始系统调用。 | `TunService`（`BIND_VPN_SERVICE`）、`TileService` 在 Vessel 空间里不可用。用户没关 VPN 开关时，`VpnService.prepare()` 被系统以 `SecurityException`（包名与 UID 不符）拒绝，Clash 界面崩溃，不出现系统授权页（N0 已验证）。 |

## 4. 架构

### 4.1 组件

```
 Vessel 空间（宿主 UID）
 ┌────────────────────────────────────────────────────────────────────┐
 │ guest 进程：Firefox（策略 = 代理）        guest 进程：Clash Meta（出口，豁免）  │
 │  libxul / libjavacore / libcronet ...      libclash.so（Go，原始系统调用）       │
 │      │ connect / getaddrinfo / sendto        ▲ 监听 127.0.0.1:<mixed>           │
 │      ▼                                       │                                  │
 │  NetShim（bytehook，进程启动时安装）            │                                  │
 │      │ 改写目标 → 127.0.0.1:<relay>          │                                  │
 │      │ 登记 源端口→原目标（域名/端口）          │                                  │
 │      ▼                                       │                                  │
 │  :net 进程 —— NetRelay（宿主代码，前台服务）     │                                  │
 │      accept → 查登记 → SOCKS5 CONNECT <域名> ─┘ （模式 B）                        │
 │                     或 → 用户填写的 SOCKS5/HTTP 地址（模式 A）                     │
 │                     或 → VpnBridge 插件（模式 C）                                │
 └────────────────────────────────────────────────────────────────────┘
 Vessel 外的应用：不经过上述任何组件，网络环境不变。
```

- **NetPolicy**（`vessel-server`）：保存每个实例的网络策略（`DIRECT` / `PROXY` / `PROVIDER`），以及当前出口模式与地址；guest 进程启动时把策略下发给它。改动在实例下次启动时生效。首版不做运行中热切换。
- **NetShim**（`vessel-native`，新增 `net_route.cpp`）：在策略为 `PROXY` 的 guest 进程里安装 hook，规则见 §4.3。策略为 `PROVIDER` 或 `DIRECT` 的进程不安装。
- **NetRelay**（宿主新增 `:net` 进程）：
  - 监听 `127.0.0.1` 上的一个随机端口，只接受已登记源端口的连接，其余立即关闭。
  - 按出口模式建立上游连接，然后双向转发。
  - 运行期间挂一个 `specialUse` 前台服务通知："网络隔离运行中"。

### 4.2 出口模式

| 模式 | 出口 | Vessel 需要做的 | 用户需要做的 |
|---|---|---|---|
| A 自定义地址 | 用户填写的 SOCKS5 / HTTP CONNECT 地址 | 最小的 SOCKS5/HTTP 客户端（几百行，clean-room） | 填写地址；代理可以在任何地方，比如局域网，或个人侧"仅代理模式"的客户端 |
| B Vessel 内的 Clash Meta（首期重点） | guest Clash 的 mixed 端口 | 等同于模式 A，地址固定为 `127.0.0.1:<端口>`；Clash 实例标为 `PROVIDER`；启动前用 SOCKS5 握手探测端口 | 在 Clash 里关闭"Route System Traffic"；端口默认 7890，可改 |
| C VpnBridge 插件（有条件） | guest 中任意只有 VPN 模式的代理应用 | 虚拟 `VpnService`，见 §5 | 用到时下载插件 |

模式 B 依赖 Clash 关闭 VPN 开关后的仅代理路径，这一点有源码依据。只有当 N0 证明模式 B 不可行，或体验上不能接受（比如用户普遍找不到开关）时，才启动模式 C。

### 4.3 拦截面（NetShim）

**用 bytehook 挂 PLT，覆盖 libc 中的以下符号：**
- `connect`：目标是 IPv4/IPv6 的 TCP 时，按下面的规则重定向。
- `getaddrinfo`、`android_getaddrinfofornet`、`gethostbyname`、`gethostbyname2`、`gethostbyname_r`：返回假 IP。
- `getpeername`：对被重定向的 fd，返回原目标（假 IP 与端口），避免应用看出被转发。
- `sendto`、`sendmsg`：处理 UDP，以及带 `MSG_FASTOPEN` 的 TCP（改为先 `connect`）。
- `libnetd_client.so` 的 `resNetworkQuery`、`resNetworkSend`（2026-11-03 补）：`android_res_nquery`/`nsend` 和 Java 的 `DnsResolver` 经它们直接问 netd，不经过上面的 libc 函数。Firefox 用 `android_res_nquery` 查每个域名的 HTTPS 记录，这些查询原先走本地 DNS，是 Vessel 侧的 DNS 泄漏；现在对需要改写的域名一律返回 `EPERM`。

**DNS 用假 IP（必须）。**
- 被代理的进程不在本地解析域名：国内网络会返回被污染的地址，而且代理侧的规则需要域名。
- 域名统一映射到 `198.18.0.0/15` 中的假 IP，映射表由 NetRelay 持有。
- 连接被重定向时登记的是域名，上游 CONNECT 使用域名（远程解析）。
- 不返回 AAAA 记录。
- `localhost`、本机地址和局域网字面地址不改写。

**重定向规则。**
- 回环地址、局域网私有地址和 Relay 自己的端口直连。
- 其余 TCP 一律改连 `127.0.0.1:<relay>`。
- 连接发起后立即调用 `getsockname` 取得源端口，再通过 Unix 数据报（宿主私有目录下的文件 socket）登记"源端口 → 域名或 IP：端口"。
- Relay 在 accept 后按源端口查表；登记晚到时最多等 1 秒。
- 应用的 fd 始终是真实的 AF_INET TCP socket，非阻塞语义和各种 `setsockopt` 都不受影响。
- 这种做法同时适用于 NSPR/Gecko 的非阻塞连接和 Java 的阻塞连接 **[待验证]**。

**UDP。**
- 被代理的进程默认拒绝非 DNS 的 UDP，`sendto` 返回 `ENETUNREACH`。这样 QUIC 和 HTTP/3 会回落到 TCP，WebRTC 也不会泄露真实出口。
- 以后可以选做 SOCKS5 UDP ASSOCIATE。

**失败时不回退直连（默认）。**
- 出口不可用时，被代理应用的连接直接失败，不回退到直连，避免用户以为在走代理、实际却泄露了真实出口。
- 宿主同时给出可理解的提示。不提供"出口不可用时直连"的选项（§10）。

**覆盖缺口。**
- 直接发系统调用的代码（Go 运行时、个别加固 SDK）绕过 PLT。
- 首版只把这类情况记为限制，在诊断里统计"未经过 Shim 的出站连接"，方法是由 Relay 侧比对 guest 进程是否有无登记的外连 **[待验证可行性]**。
- 以后可以用 seccomp-bpf 的 `SECCOMP_RET_TRAP` 兜底。注意不能装进 `PROVIDER` 进程。

### 4.4 guest 的 `VpnService`

- 新增 `vpn_management`（`IVpnManager`）Binder 代理，拦截 `prepareVpn`、`establishVpn` 等调用。
- 首版行为：拒绝，并弹出 Vessel 自己的提示："Vessel 里的应用不能开启系统 VPN。如果要把它作为网络隔离的出口应用，请在它的设置 → 网络中关闭'Route System Traffic'。"
- 任何情况下都不能以 Vessel 的身份触发系统 VPN 授权页。
- 出口应用在后台被自动启动时（如 Clash 的 `START_CLASH`），被拒后不会打开授权页，Vessel 的提示页也就不会出现。所以拦截同时通过 `IVNetService.vpnRefused` 告诉 `:core`；出口应用 60 秒内被拒过时，"网络出口未就绪"通知改为说明 VPN 模式这一原因（N1 复测后加入）。
- 模式 C 启用后，这里改为交给 VpnBridge（§5）。
- `InstallPolicy` 对带 `BIND_VPN_SERVICE` 的应用，限制说明改为"自带 VPN 不可用，可作为网络隔离的出口应用（需关闭其 VPN 模式）"。

### 4.5 进程与生命周期

- `:net` 进程只在至少一个 `PROXY` 实例运行、且出口已配置时启动；最后一个 `PROXY` 实例结束后停止。
- guest Clash 作为普通 guest 运行，它的 `ClashService` 前台服务通过现有前台服务转发。N0 订正：stub 服务目前不声明 `specialUse`，系统会拒绝；原型临时退化为 `dataSync`，N1 改为在 stub 上声明 `specialUse`（§12.1）。
- 出口实例的启动方式见下面的"出口应用的自动启动"。

**出口应用的自动启动（2026-10-31）。**

场景：模式 B 下，用户打开一个开了网络隔离的应用（如 Firefox），而 Vessel 里的出口应用（Clash）没在运行，或者在运行但内核没启动，出口端口连不上。

交互：
1. 用户在设置里选定出口应用时，就建立"网络隔离 → 出口实例 + 端口"的绑定。之后不用每次手动先开 Clash。
2. 隔离应用启动时，`:net` 探测出口端口。连不上时，在后台启动出口实例的内核，不把它的界面拉到前台。
   - Clash Meta 有外部控制入口（`START_CLASH` 动作，由一个透明 Activity 处理）。它在 guest 里能否无界面完成启动 **[待验证]**，列入 N0 (a)。
3. 出口启动期间，NetRelay 让新连接最多挂起 10 秒等端口就绪，而不是立刻失败。这样首屏加载不会报错。
4. 10 秒内没就绪，或者出口应用没有后台启动入口：连接按 fail-closed 失败（不回退直连），并发一条 Vessel 通知"网络出口未就绪"，按钮"打开出口应用"会把出口实例带到前台。
5. 出口实例由用户管理，Vessel 只负责拉起，不负责停止。隔离应用全部退出后，它照常运行。
6. 设置里有开关"自动启动出口应用"，默认开。关掉后只走第 4 步的通知。

理由：
- 用户心里只有"让 Firefox 走隔离网络"这一个动作，每次先手动开 Clash 是多余的一步。
- 把 Clash 的界面突然弹到前台，体验更差。所以优先在后台启动，做不到时才请用户点一下。

### 4.6 界面（附加功能，入口要克制）

- 实例详情页加一项"网络：直连 / 网络隔离"。
- 设置里加"网络隔离"页：选择网络出口（Vessel 里的某个出口应用及其端口 / 自定义出口地址），开关"自动启动出口应用"（§4.5），并提供"测试出口"按钮。出口可用时，经出口（不直连）查询出口的公网 IP 与地区并显示（`ExitInfo`：先 `ipinfo.io/json`，失败再 `one.one.one.one/cdn-cgi/trace`；只在用户点测试时发出）。
- 用语遵守 §1 的命名与文案规则。
- 应用库首页不加任何宣传位。

## 5. VpnBridge 插件（模式 C，有条件启动）

**约束：**
- 不打进 Vessel APK，用到时下载。
- 不引入整套 Clash Meta 代码，只做中间桥接。

**原理：**
- guest 代理应用开启 VPN 模式时，`establishVpn` 返回一个 `socketpair` 的一端，作为假 tun 交给它。
- 插件在另一端运行一个用户态 TCP/IP 协议栈。NetRelay 收到的每条被代理连接，由协议栈作为客户端，打包成 IP 报文写进假 tun；guest 代理应用读出这些报文，按自己的规则转发出去。
- guest 调用 `protect(fd)` 时（对应 `NetworkUtilsInternal.protectFromVpn`，需要 hook），只把这个 fd 记入豁免表。
- DNS：假 tun 的 `VpnService.Builder` 配置里有 DNS 服务器地址，插件把发给它的 UDP 53 请求打包写进假 tun。

**效果：**
- Clash 开着"Route System Traffic"也能用，v2rayNG、NekoBox 等只有 VPN 模式或默认 VPN 模式的应用也能作为出口。
- 系统中依然没有 VPN。

**形态（2026-10-31）：单个原生库包，不安装成系统应用。**
- 插件包是一个 zip，内容为：
  - 各 ABI 的 `libvessel_netbridge.so`（arm64-v8a、x86_64；armeabi-v7a 视 Vessel 本体的 ABI 而定）
  - `manifest.json`：版本、ABI、每个 `.so` 的 SHA-256、最低 Vessel 版本、插件 C ABI 版本号
  - `manifest.sig`：对 manifest 的 Ed25519 签名
  - `NOTICE`：lwIP 等依赖的许可声明
- 下载由用户在"网络隔离"设置里触发：只有选中的出口应用需要 VPN 模式时才出现下载入口。来源是 Vessel 的发布页。
- 校验：用 Vessel 内置的 Ed25519 公钥验 `manifest.sig`，再逐个核对 `.so` 的 SHA-256。任一项不符就删除整个包。
- 存放在 Vessel 私有目录 `files/plugins/netbridge/<version>/`，只由 `:net` 进程用 `System.load` 加载。Vessel 本来就从私有目录加载 guest 的原生库，这条路已经验证过。
- 边界：
  - Kotlin 侧的 `IVpnManager` 拦截、假 tun 的 fd 交接、`protect` 豁免都留在 Vessel 本体。它们是隔离管道，N1 拒绝 `prepare()` 时本来就要做。
  - 插件只提供 lwIP 协议栈和"连接 ↔ 报文"转换，通过一组带版本号的 C 函数（`vnb_abi_version()`、`vnb_start(tun_fd, …)` 等）与 `:net` 交互。
  - 插件不含任何代理协议。
- 不用独立 APK 的原因：
  - 装上的 APK 对所有应用可见（包查询），本身就多一个可被枚举的特征。
  - 还多一个桌面图标或"安装未知应用"授权步骤。
  - `createPackageContext` 要求插件已安装。
  - 单个 `.so` 包满足"不打进 APK、用到再下载"，用户感知最小。

**依赖：**
- 协议栈候选 lwIP（BSD-3-Clause）。分发时要在插件包的 `NOTICE` 和 Vessel 的开源许可页中保留版权声明。
- N3 启动时，先按 docs/04 §3.2 完成许可审计并登记，再写代码。
- 不引入 GPL 代码（mihomo、sing-box、tun2socks 都是 GPL-3）。

模式 C 尚未实现（§12.7）。

## 6. Firefox：隔离进程降级运行

**引擎层（首选，通用）：**
- guest 声明 `isolatedProcess=true` 的服务，改在普通 stub 进程里运行。隔离进程只是收紧权限，放到普通进程里运行，guest 代码通常不受影响。
- 同时支持 `bindIsolatedService` 的 `instanceName` 多实例：同一个声明的服务按实例名分配不同的 stub 进程。
- 透传 Gecko 子进程启动时 Bundle 里的 `ParcelFileDescriptor`。

**R07 崩溃的真实原因（N0 已查明）。** 三种猜测都不对。真实原因是两个引擎缺陷，都表现为 `MOZ_CRASH(JNI exception)`：
- `getPackageInfo(GET_SERVICES)` 的 `services` 为 null，Gecko 的 `ServiceAllocator$DefaultContentPolicy` 统计服务数时空指针；
- `updateServiceGroup(conn, …)` 传入的是 guest 自己的连接，系统只认识 Vessel 绑定时用的替身。

修复后，Firefox 158.0.2 默认走非隔离 `tab*` 内容进程，在 Vessel 里正常浏览。下面的隔离服务降级仍要做（Nimbus 可能打开隔离内容进程，Chrome 依赖它）。N2 找到了触发方法，并把原型改成了正式实现，见 §13。

**应用层（备选）：**
- 让 Gecko 走它自带的非隔离 `tab*` 内容进程（`isolated_content_processes_enabled` 关闭时的路径）。
- 允许按应用调整（§10）；通用隔离服务降级已实现，因此 Firefox 无需此调整（§13）。

**网络：**
- Gecko 在父进程里完成网络。N0 已验证：没有 `:socket` 进程，全部连接和 DNS 都在 Firefox 主进程。
- Gecko 通过 `ConnectivityManager.getDefaultProxy()` 读取设备代理（如 Wi-Fi 代理）。被重定向的进程必须看不到设备代理，否则流量会先去局域网代理，而局域网地址按规则直连（N0 已复现，§12.1）。
- 不管在哪个进程，只要该进程属于策略为 `PROXY` 的实例，Shim 都会安装。
- Firefox 若启用了 DoH（TRR），DoH 本身就是 TCP 连接，会被代理，不影响效果。

Chrome 的渲染进程同样依赖隔离进程，还可能用 app zygote（未核实）。等 Firefox 跑通后再评估。

## 7. 检测面（如实记录）

对 Vessel 外的应用：
- 没有 VPN 网络、tun 接口或系统代理。
- 能观察到的只有两项：
  - 已安装 Vessel；
  - 回环地址上的两个 TCP 端口：Relay 的随机端口，以及模式 B 下 Clash 的 mixed 端口（默认 7890，属于检测器会扫的常见端口，界面上建议用户改成随机端口）。
- Relay 端口对未登记的连接立即关闭，但端口本身仍可被探测。
- Android 10 起普通应用读不到 `/proc/net/tcp`，只能主动探测。
- 这是方案的固有残留，写进 FAQ，不做任何隐藏处理（docs/04 §2）。

对 Vessel 内被代理的 guest：看不到 VPN，看到的是正常的直连网络。

## 8. 实现与验证范围

| 范围 | 结果 |
|---|---|
| N0 可行性验证（2026-10-31） | Pixel 5 / API 34：Clash 仅代理模式启动内核、下载订阅、监听端口成功；定位 VPN 授权和 Firefox 崩溃原因；阻塞连接重定向原型通过 Clash 打开 Google。模式 B 成立（§11）。 |
| N1 网络隔离（2026-11-01） | NetPolicy、NetShim、NetRelay、VPN 拦截、界面、诊断及测试已实现。API 31–37 模拟器各引擎组 21/21、网络隔离 5/5；API 35/36/37 长跑各 1/1（1805/1806/1803 s），API 37 为 16 KB 页。Pixel 5 上 §9 七条通过。 |
| N2 Firefox 隔离服务（2026-11-01） | 默认开启隔离服务降级。API 31–37 模拟器（`45bd589`）、Pixel 5、Pixel 7 上 Firefox/Fennec 隔离模式各 4/4。设备复核无退步，S1 七条在两台真机均通过（§13）。 |
| N3 VpnBridge | 模式 C 未实现；如需支持只有 VPN 模式的出口应用，按 §5 重新评估，验收要求为 Clash（VPN 开启）与 v2rayNG 作为出口通过 S1。 |

## 9. 验收（N1，基于 S1）

1. Firefox（策略为 `PROXY`）打开 google.com、x.com 成功，出口 IP 等于代理出口。
2. 同一时间，宿主侧有一个检测用 App（Vessel 外安装）读到：`TRANSPORT_VPN` 为假，`NetworkInterface` 中没有 tun/ppp/wg，`allNetworks` 的 `httpProxy` 为空，出口 IP 为本地网络。
3. 策略为 `DIRECT` 的 guest 的出口 IP 为本地网络。
4. Clash 停止后，Firefox 的连接失败并显示 Vessel 提示，不回退直连。
5. guest 调用 `VpnService.prepare()` 时不弹出系统授权页。
6. 假 IP 不泄露到 Vessel 外：Vessel 外应用的解析结果不受影响。
7. 重启实例、结束运行、切换策略后，行为与上面一致。

## 10. 决策项（2026-10-31 已定）

| 决策项 | 结论 |
|---|---|
| 局域网私有地址是否走出口 | 不走，直连（RFC 1918、链路本地、`127.0.0.0/8`、`::1`；其中回环本来就不经过出口）。 |
| 出口不可用时是否允许直连 | 不允许，fail-closed。 |
| 是否自动拉起出口应用实例 | 是：后台启动出口内核，连接最多挂起 10 秒等出口就绪；失败时发通知，一键打开出口应用。设置里可关闭。见 §4.5。 |
| 是否接受按应用的兼容调整 | 接受，例如为 Firefox 关闭隔离内容进程。每条调整都要在兼容层登记包名、原因和移除条件。 |
| 插件的交付形态 | 单个原生库包（zip：各 ABI 的 `.so` + 签名 manifest），下载到私有目录加载，不安装成系统应用。lwIP 在 N3 启动时做许可审计。见 §5。 |
| 对外名称与文案 | 对外叫"网络隔离"，界面和对外材料不出现"代理"类表述；只在实例详情和设置里出现，不进应用库首页和商店描述。见 §1。 |
| 默认启用的进程槽位数（2026-10-31 补充） | 8 个，等于声明网格。依据 N0：Firefox 一个实例 7 个进程，加出口 1 个。N1 开始时把 `StubProcessPool.DEFAULT_ACTIVE_SLOTS` 改为 8 并删除 `slot_count` 开关；N0 原型阶段代码默认仍是 4。见 §12.1 P5。 |
| guest 前台服务的 `specialUse` 类型（2026-10-31 补充） | 采纳 §12.1 P4：stub 服务声明 `specialUse`，每个都带 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`（"Runs the foreground work of an app the user runs inside Vessel"）。如经 Play 分发，需提交 `specialUse` 声明，说明文字见 §12.1，不出现"代理"类词。 |
| 系统 VPN 确认页（2026-10-31 补充） | 采纳 §12.6：`prepareVpn` 对 guest 返回 `false`；guest 启动系统确认页（`com.android.vpndialogs/.ConfirmDialog`）时，改为启动 Vessel 自己的对话框式提示页，显示 §4.4 的文案，用户点"知道了"后以 `RESULT_CANCELED` 返回给 guest。任何情况下都不让系统确认页出现。 |

## 11. 待验证清单（N0 结果，2026-10-31，Pixel 5 / API 34）

1. guest Clash 的 `ClashService` 在 Vessel 中能否稳定运行（Go 运行时信号处理与 bytehook 共存、前台服务转发）；Clash 的 `START_CLASH` 外部控制入口能否在后台无界面启动内核（§4.5）。
   - **结果：能运行，但需要 3 项引擎修复**（跨进程 provider 路由、`specialUse` 前台服务类型、出口进程固定）。修复后内核启动、订阅生效、`[::]:7890` 监听；前台服务以 `dataSync`（原型）转发；Go 运行时与 bytehook 共存，多轮实验中未见崩溃。
   - `START_CLASH`：**能启动**（冷启动 3.9 s 后端口就绪）。但 `ExternalControlActivity` 的主题是 `Theme.NoDisplay`，Vessel 选了不透明 stub，会闪约 1–2 s 空白并弹 Toast，**目前不算"无界面"**；N1 选透明 stub 后可以做到（§12.5）。
2. guest 调用 `VpnService.prepare()` / `establish()` 在未代理 `vpn_management` 时的实际行为。
   - **结果：** `prepareVpn` 带着 guest 包名直达系统，`Vpn.verifyCallingUidAndPackage` 抛 `SecurityException`，Clash 界面崩溃；**系统 VPN 授权页没有出现**，`establish()` 没有走到，系统里没有 VPN。N1 必须拦截，并且绝不能把这条调用的包名改写成宿主（§12.6）。
3. R07 中 Fennec 崩溃的真实原因，以及隔离服务降级后 Firefox 能否打开网页。
   - **结果：** 真实原因是两个引擎缺陷，与隔离进程无关（§6）。修复后 Firefox 打开了 baidu.com，并在 (c) 中打开了 Google。隔离服务降级原型已完成，但 Firefox 默认不走隔离路径，**未在真机上触发**，转入 N2。
4. 非阻塞 `connect` + 源端口登记的方案在 NSPR（Gecko）、OkHttp、Cronet 下是否可靠。
   - **部分验证：** N0 原型在 hook 内同步完成 SOCKS 握手（把非阻塞 fd 临时切成阻塞），Gecko/NSPR 下 56 条连接全部成功。源端口登记的 Relay 方案、OkHttp 和 Cronet **未验证**，移到 N1 的设备测试（§12.2）。
5. Gecko 在 Android 上是否启用 `:socket` 网络进程；Firefox 的 DNS 是否全部经过 `getaddrinfo`。
   - **结果：** 没有 `:socket` 进程，全部网络请求在主进程。DNS 在本次观察中全部经过 `getaddrinfo`（30 次），`android_getaddrinfofornet` 为 0；没有看到独立的 DoH 连接（即使有也是 TCP，会被重定向）。
6. Relay 在 Android 15+ 后台网络限制下，作为 `specialUse` 前台服务能否持续工作。
   - **结果（2026-11-01，模拟器 API 35/36/37，x86_64，API 37 为 16 KB 页）：能持续工作。** `NetworkIsolationDeviceTest` 的长跑用例让 guest 留在后台、熄屏并强制 Doze 30 分钟，之后同一个 `:net` 进程仍是前台服务、guest 进程未换，新连接仍经出口转发；三台各 1/1 通过。
   - **真机（2026-11-02，Pixel 7 / Android 17）：通过一次**，出口为 Vessel 里的 Clash，1803 s，结束时 `:net` 仍在、应用待机分桶为 ACTIVE。手机在 USB 供电，中途屏幕被点亮过，样本只有一次；非 Pixel 机型的厂商省电层未覆盖。

## 12. N1 详细设计（基于 N0 结论，2026-10-31）

本节记录 N0 验证结论及 N1 实现的关键技术点，整体架构见 §4，细节以本节为准。原型调试开关已删除。

### 12.1 N0 带来的前提项（先于 NetShim）

N0 证明模式 B 成立，但前提是下面 6 项引擎能力从开关转为默认实现，每项都要通过 R07 语料与引擎组回归：

| # | 能力 | N0 原型开关 | N1 正式做法 |
|---|---|---|---|
| P1 | `getPackageInfo` 返回 guest 的四类组件 | `guest_component_lists` | 默认开启；只在标志位要求时填充，带各组件的 `android:process` |
| P2 | `updateServiceGroup` 映射到绑定替身 | `service_group_mapping` | 默认开启 |
| P3 | guest 跨进程 provider 路由 | `guest_provider_routing` | 默认开启。provider 进程把 binder 发布到 `:core`（`IVActivityService.publishProvider`），兄弟进程按需唤醒并等待（上限 10 s）。补设备测试：一个 guest 的 UI 进程读 `:remote` 进程的 provider，宿主同时装有同包名真实应用 |
| P4 | 前台服务类型 `specialUse` | `fgs_type_fallback`（退化为 `dataSync`） | stub 服务的 `foregroundServiceType` 加入 `specialUse`，每个 stub 带 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`；`FgsTypePolicy.HOST_OFFERED_TYPES` 同步；商店的 `specialUse` 声明说明"转发用户在 Vessel 里运行的应用的前台任务"。不用 `dataSync`：Android 15 起每 24 小时限 6 小时。Play Console 声明草稿："Vessel runs apps the user adds to it in its own processes. When such an app starts a foreground service, Vessel runs it as a foreground service of its own so the work the user started continues; the notification names the app." |
| P5 | 进程槽位 | `slot_count`、`pin_guest_processes` | 声明网格保持 8 个（`0332098`），默认启用 8 个（Firefox 7 个进程 + 出口 1 个）；仍远低于幻影进程上限 32。`PROVIDER` 实例中跑前台服务的进程自动固定（不按包名写死）。默认槽位数为 8（§10） |
| P6 | 被重定向进程看不到设备代理 | 含在 `net_redirect` 内 | NetShim 安装时：`IConnectivityManager.getProxyForNetwork/getGlobalProxy` 返回 null，`ProxySelector` 返回 `NO_PROXY`，清空 `http(s).proxy*` 属性；另外拦截 `ActivityThread.updateHttpProxy`，防止代理变更广播恢复这些设置 |

另外两项属于体验问题，N1 一并做：
- `Theme.NoDisplay` / `Theme.Translucent*` 等框架透明主题选透明 stub（`StubActivityPolicy`），否则 `START_CLASH` 会闪一下空白。
- Clash 界面的运行状态不准（内核在跑却显示 Stopped），登记为兼容性条目，不阻塞 N1。**2026-11-03 查明是引擎缺陷并已修复**：Clash 的启动、停止和状态广播都是 `setPackage(<自己的包名>)` 加自己定义的权限 `<包名>.permission.RECEIVE_BROADCASTS`；引擎只在接收侧去掉了这个权限，发送侧原样交给系统，系统既不认识这个包名也不认识这个权限，广播谁也收不到，所以状态卡在 Running 或 Stopped、点了也停不下来。现在 guest 发给自己的广播改为发给宿主包名并去掉 guest 自己的权限（`VAmIdentityProxy`）；guest 运行时注册的接收器由 `GuestRegisteredReceiver` 代为分发，把包名还原成 guest 自己的（Clash 会丢弃包名不是自己的状态广播）。Pixel 7 上 Running ↔ Stopped 往返正常，7890 端口随之开关。

### 12.2 NetShim ↔ NetRelay 登记协议

N0 原型在 hook 内同步完成 SOCKS 握手，它证明了拦截面和出口可行，但会阻塞调用线程（Gecko 的 socket 线程），也做不到 §4.5 的"挂起 10 秒等出口"。N1 改为 Relay 方案：

**连接流程（guest 进程内，`connect` hook）：**
1. 判定：TCP、非本地目标（本地规则同 §10），否则直接调用原函数。
2. 把目标改写成 `127.0.0.1:<relayPort>`，调用原 `connect`，**保留调用方的阻塞/非阻塞语义**：非阻塞时照常返回 `EINPROGRESS`。
3. 对回环连接，内核在 `connect()` 返回前就分配好源端口，所以立刻 `getsockname` 取得源端口，发送登记报文（见下）后再返回。
4. 登记发送失败时，关闭这条连接的意图：把 fd `shutdown(SHUT_RDWR)`，按 fail-closed 让应用看到连接失败。

**登记通道：**
- `:net` 进程在宿主私有目录下绑定一个 Unix 数据报 socket：`files/vessel/net/relay.sock`（文件 socket，不用 abstract namespace，避免其他应用探测）。
- 每个 guest 进程第一次登记时打开一个 `SOCK_DGRAM` 并 `connect` 到它，之后复用。
- `:net` 用 `SO_PASSCRED` 校验每个报文的 UID 必须等于宿主 UID，不符就丢弃。

**报文（小端，定长头 + 变长地址，最大 300 字节）：**

| 字段 | 长度 | 说明 |
|---|---|---|
| `magic` | 2 | `0x564E`（"VN"） |
| `version` | 1 | 1 |
| `type` | 1 | 1 = REGISTER，2 = CANCEL（应用在连上前关闭了 fd） |
| `srcPort` | 2 | 源端口（主机序） |
| `dstPort` | 2 | 原目标端口 |
| `vuid` | 4 | 实例 |
| `pid` | 4 | 便于诊断 |
| `addrType` | 1 | 1 = IPv4，4 = IPv6，3 = 域名 |
| `addrLen` | 1 | 地址或域名长度（域名 ≤ 253） |
| `addr` | n | IPv4/IPv6 原始字节，或域名（来自本进程的假 IP 表） |

**Relay 侧：**
- `accept` 后取对端端口，查表；查不到时最多等 1 s 让登记报文到达，仍查不到就立即关闭连接（RST）。
- 查到后按出口模式发起上游连接：模式 A/B 发 SOCKS5 CONNECT（域名优先）。出口未就绪时进入 §12.5 的等待。
- 表项生存期：从登记起 10 s 内没有被 `accept` 就清掉；被 `accept` 后立即从表中删除（连接本身由 Relay 持有）。按 `(srcPort)` 作键；端口复用时以最新的登记为准。
- 统计：每个实例的已转发、失败、出口未就绪、未登记连接的计数，供诊断页使用。

**被否决的方案：**
- 保留 N0 的"hook 内同步握手"：实现简单，但会阻塞应用线程，也做不到出口等待，否决。
- 用 `SO_ORIGINAL_DST`：那需要 iptables 透明代理，非 root 做不到。

### 12.3 假 IP DNS 表

N0 中 Gecko 的 DNS 和 connect 发生在同一个进程，而 §12.2 的登记报文直接带域名，所以 **假 IP 表放在 guest 进程内，不放在 NetRelay**（改变了 §4.3 的原定做法）：
- 地址段改用 `198.19.0.0/16`（65534 个），避开 Clash 自己默认的 `198.18.0.1/16`，日志里不会混淆。
- 映射：域名转小写、去掉末尾的点后作为键；同一进程内稳定。
- 容量与淘汰：最多 65534 项，满了以后按最近使用淘汰，但从分配起 10 分钟内的项不淘汰。被淘汰的假 IP 再被 `connect` 时查不到域名，按 fail-closed 返回 `EHOSTUNREACH`。
- 生命周期：随进程，不持久化。实例重启后表重新建立，应用的 DNS 缓存最多保留旧假 IP 几分钟；这期间 `connect` 会查不到，所以安装时把 Java 的 `networkaddress.cache.ttl` 设为 60 s。Gecko 的 DNS 缓存随进程重启一并清空。
- 跨进程传递假 IP（例如一个进程解析、通过 IPC 交给另一个进程去连）：查不到就 fail-closed。N0 没有观察到这种情况，登记为已知限制。
- 不返回 AAAA；字面量地址、`localhost`、`*.local` 不改写。
- 被代理进程发往非本地地址的 UDP 一律拒绝（`connect`/`sendto`/`sendmsg`/`sendmmsg` 返回 `ENETUNREACH`），**包括应用自己发的 DNS**，让它回落到 `getaddrinfo`，保证域名不在本地解析。libc 解析器自身的 UDP 不经 hook，照常工作。

### 12.4 NetPolicy 数据模型与持久化

- 存储：服务端 `system/net.tsv`，用现有的 `TableFile` 原子写。不放进 `packages.tsv`，所以无需迁移它。首行 `#net\t1`，后续每行一条：
  - `policy\t<vuid>\t<DIRECT|PROXY|PROVIDER>`：缺省视为 `DIRECT`。
  - `egress\t<APP|ADDRESS>\t<vuid 或 scheme>\t<host>\t<port>\t<autoStart 0|1>`：最多一条。`APP` 时 host 固定为 `127.0.0.1`、vuid 为出口实例。
- 约束：
  - 被选为出口的实例自动设为 `PROVIDER`；换出口时恢复为 `DIRECT`。
  - 删除实例时清掉它的 policy 行；如果它是出口，egress 一并清空，所有 `PROXY` 实例在下次启动时按"出口未配置"处理（fail-closed，并给出提示）。
- 接口：新增 V-service `"net"`（`IVNetService`）：

| 方法 | 说明 |
|---|---|
| `int policyOf(int vuid)` | guest 进程在 `bindApplication` 时调用，决定是否装 NetShim |
| `void setPolicy(int vuid, int policy)` | 界面调用，下次启动实例时生效（§4.1） |
| `Bundle egress()` / `void setEgress(Bundle)` | 出口配置 |
| `Bundle relayEndpoint()` | `{port, socketPath}`；`:net` 未运行时由服务端拉起，再返回 |
| `Bundle status()` | 状态机状态与计数，供诊断页使用 |

- 版本：`#net\t1` 是 schema 版本。读到未知版本时只读不写，并在诊断里报错。

### 12.5 `:net` 进程与出口自动启动的状态机

`:net` 是宿主新进程，挂 `specialUse` 前台服务"网络隔离运行中"。状态：

| 状态 | 进入条件 | 行为 | 离开 |
|---|---|---|---|
| `STOPPED` | 没有运行中的 `PROXY` 实例 | 无进程 | 第一个 `PROXY` 进程调用 `relayEndpoint()` → `STARTING` |
| `STARTING` | — | 启动前台服务，监听随机端口和登记 socket | 完成 → `PROBING` |
| `PROBING` | — | 对出口做 SOCKS5 握手探测（`APP` 模式先探 `127.0.0.1:<port>`） | 成功 → `READY`；失败且出口是 `APP`、开了自动启动 → `LAUNCHING_EXIT`；否则 → `EXIT_DOWN` |
| `LAUNCHING_EXIT` | — | 按出口应用档案在后台拉起（Clash：`START_CLASH` 走透明 stub，N0 冷启动实测 3.9 s 就绪），每 250 ms 探测一次；新连接挂起，最多等 10 s | 就绪 → `READY`；超时 → `EXIT_DOWN` |
| `READY` | — | 转发；每条上游连接失败时探测一次出口 | 出口探测失败 → `PROBING`（只自动拉起一次） |
| `EXIT_DOWN` | — | 新连接立即失败（fail-closed）；发 Vessel 通知"网络出口未就绪"，按钮"打开出口应用" | 用户点通知或下一次 `relayEndpoint()` → `PROBING` |
| `STOPPING` | 最后一个 `PROXY` 实例的进程全部结束（服务端按槽位表判断） | 关闭监听，停止前台服务；`:core` 同时丢弃端点，`:net` 进程随后退出（N1 复测：缓存的 `:net` 会让 `:core` 一直持有已关闭的端口） | → `STOPPED` |

补充：
- 出口应用档案（N1 只内置 Clash Meta）：包名、后台启动方式（`START_CLASH` 的 action 和组件）、默认端口 7890、"需要关闭 VPN 开关"的提示文案。
- 拉起出口需要 Vessel 有可见窗口（BAL）。用户刚打开一个隔离应用时满足这个条件；N0 的启动来自 Vessel 自身进程，结果为 `BAL_ALLOW_PERMISSION`。如果被拒，直接进入 `EXIT_DOWN`，走通知路径。
- Vessel 只拉起出口，不负责停止（§4.5 第 5 条）。
- Clash 的 mixed 端口监听在 `[::]`（N0 实测），Vessel 外的应用也能连上。出口设置页提示用户在 Clash 里关闭"允许局域网"、把端口改成随机端口；这个提示不出现"代理"类词（§1）。

### 12.6 `vpn_management` 代理的接口面

N0 已确认：没有代理时，guest 的 `prepareVpn` 带着 guest 包名直达系统，系统以 `SecurityException` 拒绝，不弹授权页。N1 的要求是**不弹系统授权页，也不让 guest 崩溃**：

| `IVpnManager` 方法 | 对 guest 的处理 |
|---|---|
| `prepareVpn(old, new, userId)` | 返回 `false`（未授权），不调用系统 |
| `establishVpn(config)` | 返回 `null`，不调用系统 |
| `setVpnPackageAuthorization`、`setAlwaysOnVpnPackage`、`startVpnProfile`、`provisionVpnProfile`、`deleteVpnProfile`、`startLegacyVpn` | 抛 `SecurityException`（与无权限时的系统行为一致），不调用系统 |
| `getVpnConfig`、`getLegacyVpnInfo`、`isAlwaysOnVpnPackageSupported`、`getAlwaysOnVpnPackage` 等只读方法 | 透传（只读，不改状态） |
| 其余方法 | 抛 `SecurityException`（实现采用默认拒绝：只有上一行列出的只读方法透传，系统将来新增的方法也拒绝） |

另外：
- `prepareVpn` 返回 `false` 后，`VpnService.prepare()` 会把系统确认页（`com.android.vpndialogs/.ConfirmDialog`）的 Intent 交给 guest，guest 随后会启动它。必须在 Activity 启动拦截里识别这个组件：不启动它，改为弹 Vessel 自己的提示（§4.4 的文案），并给 guest 回 `RESULT_CANCELED`。**这是必须拦住的一步：否则系统会以 Vessel 的身份弹出 VPN 授权。**
- 这个代理**不能**套用通用的 `HostIdentityHandler`（它会把 guest 包名改写成宿主包名，系统就会按 Vessel 授权）。加一个 JVM 测试锁住"包名不改写、不调用系统"。
- guest 服务的 `BIND_VPN_SERVICE` 绑定（`TunService`）照旧不支持；`InstallPolicy` 的说明改成 §4.4 的文案。

### 12.7 模式 C

N0 结论：模式 B 成立，N1 不需要模式 C，所以本节不写插件的 C ABI。只有在要支持"只有 VPN 模式"的出口应用时才重新评估（§5）。

### 12.8 N1 组件与验收

| 组件 | 内容 | 验收 |
|---|---|---|
| W1 前提项转正 | §12.1 P1–P5：删除对应实验开关，改为默认行为；stub 声明 `specialUse`；默认 8 槽；`PROVIDER` 实例的前台服务进程自动固定（随 W3 接入） | JVM 测试、门禁、引擎组 21/21 |
| W2 NetShim | §12.2、§12.3：connect 改连 Relay + 登记报文、进程内假 IP 表（198.19.0.0/16）、`getpeername`、UDP（`connect`/`sendto`/`sendmsg`）、隐藏设备代理（P6） | 原生单元测试 + 设备测试 |
| W3 NetPolicy | §12.4：`net.tsv`、`IVNetService` | JVM 测试 |
| W4 NetRelay | §12.2 Relay 侧、§12.5 状态机、出口探测与自动启动、前台服务与通知 | JVM 测试（本地回环服务器）+ 设备测试 |
| W5 VPN 拦截 | §12.6 | JVM 测试锁住"包名不改写、不调用系统"；设备测试：Clash 开着 VPN 开关时只出现 Vessel 提示 |
| W6 界面 | §4.6：实例详情"网络"、设置"网络隔离"页、测试出口 | R06 版面审查 |
| W7 验收 | §9 七条，Pixel 5（API 34）；Android 15+ 在模拟器上补 §11 第 6 条 | §8 验证结果 |

验证结论：另修复两项引擎缺陷：槽位淘汰会选中请求方自身进程（`7de0ee0`），透明主题的 Activity 使用了不透明 stub（`bda55e0`）。2026-11-01，§9 七条在 Pixel 5 上通过，§11 第 6 条在 API 35–37 模拟器上通过；API 31–37 的兼容矩阵见 §8。

## 13. N2：隔离服务降级运行（2026-11-01）

本节记录隔离服务降级的设计取舍、触发方式与验证结论。

### 13.1 Firefox 怎样进入隔离内容进程模式

- Firefox 158.0.2 的 Fenix 层用 `Settings.isIsolatedProcessEnabled` 决定内容进程类型，结果传给 `GeckoRuntimeSettings.Builder.isolatedProcessEnabled`。
  - 它读 `fenix_preferences.xml` 里的 `pref_key_enable_isolated_process`；
  - 没有这一项时，默认值取 Nimbus 特性 `isolated-content-processes` 的 `enabled`（发布默认 false）。
- 界面开关在"Secret Settings → Enable Isolated Content Process"，但只在 Nightly/debug 版显示（`ReleaseChannel.isNightlyOrDebug`）。正式版只能靠 Nimbus 实验或这一项偏好打开。
- 打开后，Gecko 对每个内容进程都调用 `bindIsolatedService(isolatedTab0, 实例名 = 随机 UUID)`。也就是同一个声明的服务（`:isolatedTab_disable_art_image_0`，`isolatedProcess=true`），每个实例名一个进程，上限 40 个（`MAX_NUM_ISOLATED_CONTENT_SERVICES`）。
- 另有 app zygote 变体：`pref_key_enable_app_zygote_process`，同样只在 Nightly/debug 显示。开启后改绑 `zygoteTab`（`useAppZygote=true`，`zygotePreloadName=org.mozilla.gecko.process.ZygotePreload`），同样按 UUID 实例名多开。
- 实验做法：不改安装包，在 Vessel 内 Firefox 副本的 `fenix_preferences.xml` 中写入该项（与 Nimbus 打开它的效果相同）。

### 13.2 取舍

| 问题 | 结论 | 理由 |
|---|---|---|
| 默认开启还是按应用开启 | **引擎层默认开启，不按应用**。先放在 `isolated_service_fallback` 开关后；Pixel 5 与模拟器上的引擎组、隔离服务与网络隔离设备测试、R07 Firefox 步骤 4/4 通过后，删除开关、改为默认。R07 全量语料在 API 36/37 模拟器 上复核：Fennec 由"不支持"变为通过（7 步全部 ok），其余 14 个应用与基线相同，没有退步（`45bd589`） | 这条路径只在 guest 对声明为 `isolatedProcess` 的服务带实例名绑定时才走到。没有它，这个调用一定被系统拒绝（`ActiveServices.retrieveServiceLocked`），Gecko 随即 `MOZ_CRASH`，所以不存在可保留的"关闭"行为。Firefox 是否走这条路由 Mozilla 远程决定（Nimbus），按包名开启赶不上；Chrome 系应用同样依赖它。§10 允许的按应用调整（为 Firefox 关隔离内容进程）因此不需要 |
| 安全面 | 接受降级：实例在普通 `:pN` 里运行，权限等于该 guest 的其他进程（都是 Vessel 的 UID，docs/04 §1） | Vessel 不能给 guest 分配独立的隔离 UID。降级只削弱 guest 自己对自己的沙箱，不扩大 guest 对 Vessel 外的权限。`Process.isIsolated()` 在实例里为 false，Gecko 因此走非隔离分支（如可以取 `getExternalFilesDir`），实测无害 |
| 实例的身份 | 槽位表的键是 `<声明的进程名>#<实例名>`（`IsolatedInstances`）；guest 看到的仍是声明的进程名（`ServiceInfo.processName`、`Application.getProcessName()`、cmdline 后缀 `<host>:pN:isolatedTab_disable_art_image_0`），与原生一致 | N0 原型把 UUID 接进进程名，cmdline 放不下，guest 看到的进程名也与原生不同。声明的进程名不含 `#`，按第一个 `#` 拆分不会有歧义 |
| 只对隔离服务生效 | 只有清单声明 `isolatedProcess=true` 的服务才按实例分进程（解析进 `VComponent.isolatedProcess`）。非隔离服务带实例名时原样交给系统，和原生一样失败 | 与平台契约一致，不悄悄放宽 |
| 槽位压力 | **保持 8 个槽位，不加**；每个实例占一个槽位，不合并；超出时照常按 LRU 淘汰（不淘汰可见任务、请求方和固定进程） | 实测 Firefox 隔离模式：主进程、`:crashhelper`、`:gpu`、按需的 `:utility`/`:media`，加 2–4 个内容实例，再加出口 Clash 的 `:background`（固定），已超过 8 个，会触发淘汰（曾淘汰 `:crashhelper` 给 `:utility` 让位）。每个进程常驻约 250 MB（`VmRSS`），加槽位换来的是内存压力；Gecko 能处理内容进程消失（标签页显示崩溃页、可重载）。一个 Gecko 子进程就是一整个 libxul 实例，两个实例不可能共用一个进程。回归中统计淘汰次数，数据不支持时再议 |
| Gecko 启动参数里的 PFD | **不需要引擎改动** | Gecko 把 fd 放在 `IChildProcess.start(…, Bundle, …, ParcelFileDescriptor[])` 里，经子进程自己的 binder 传递。这个 binder 由系统在 `onServiceConnected` 直接交给 guest，Vessel 不代理它。bind 用的 Intent 不能带 fd（平台本身拒绝），所以 `ServiceStash` 也不会遇到 fd。设备测试覆盖 fd 数组和 Bundle 里的 fd 两种情况 |
| unbind 后的回收 | 实例的最后一个 guest 服务停止（`STOP_SERVICE`）后，该进程自行结束；attach 令牌死亡后，`:core` 释放槽位。实例进程不安装 guest 的 content provider | 平台对隔离进程也是这样做的（服务没了就结束进程）。Gecko 的实例名是一次性 UUID，若不结束，用完的实例会作为缓存进程占着槽位，直到被 LRU 挤掉 |
| 进程死亡后的回收 | 被杀或崩溃时，槽位随 attach 令牌死亡释放；guest 收到 `onServiceDisconnected`，可以用同一实例名重新绑定 | 设备测试覆盖"被杀后重新绑定"；Gecko 自己会换一个新的 UUID |
| 槽位耗尽 | 没有可给的槽位时（其余都可见、是请求方或已固定），绑定在 Vessel 内失败：`bindIsolatedService` 返回 false，调用不交给系统 | 沿用 N1 的规则（无法安置的 guest 服务调用不以 guest 自己的组件名交给系统） |
| app zygote（`useAppZygote`） | **只评估，不实现** | Firefox 的 zygote 变体在降级路径下照常工作（实测打开 google.com.hk）：实例在普通 stub 里启动，`ZygotePreload` 不运行，只少了预加载带来的启动加速。Vessel 无法为 guest 创建 app zygote：zygote 由系统按宿主清单的 `zygotePreloadName` 创建，运行宿主代码，不能换成 guest 代码。Chrome 的渲染进程也走 app zygote，等 Chrome 进入范围时再评估 |

## 14. 真机验证结果（2026-11-03，Pixel 7 / Android 17）

| # | 问题 | 结论 | 处理 |
|---|---|---|---|
| 1 | 长跑测试中途断开后，测试用的出口地址留在设置里 | 测试缺陷：出口只在 `@AfterClass` 里恢复；进程被杀（USB 掉线、下一次 `am instrument` 先强停整个包）时不会执行，下一次运行还会把残留地址当成"原出口"存下 | 测试改为"借用"出口（`setEgress` 带 `restoreOnDeath`）。借用前的出口写在 `system/net-loan.tsv`（`NetTable.lend`）：测试进程死亡时 `:core` 立即恢复；`:core` 一起被杀时，下次启动恢复。Pixel 7 上两种杀法都恢复成原出口 |
| 2 | 浏览器地址栏点了不出输入法 | 引擎缺陷，**所有 guest 都有**（Clash 的输入框同样）：`EditorInfo.packageName` 是 guest 包名，输入法服务按调用 UID 校验后拒绝（"reported an invalid package name"） | 新增 `input_method` 客户端代理（`GuestInputMethod`），把 guest 包名换成宿主后再交给系统 |
| 3 | Clash 状态卡住、点了不能启动或停止 | 引擎缺陷，不是设计限制（见 §12.1） | 见 §12.1 |
| 4 | Firefox 经常连接中断 | 实测 `ip.net.coffee` 的 "connection was reset" 在 Clash 侧：绕过 Vessel 直连 Clash 的 7890 也失败，Clash 日志显示该连接已交给节点。没有在 Relay 侧复现中断 | Relay 对每条被关闭的连接记日志（标签 `VesselRelay`，前 500 条：未登记、出口不可达、出口拒绝等原因）；`:core` 重启后 `:net` 在再次被启动时重新上报端点。另见下面"待查" |
| 5 | DNS 泄漏检测显示泄漏 | 两个来源：(a) Vessel 侧：Firefox 的 HTTPS 记录查询走本地 DNS（§4.3），已堵上；(b) 出口侧：Clash 的规则需要 IP 时，用配置里的国内 DNS（`doh.pub`、`dns.alidns.com` 等）先解析域名，检测站看到的就是这些解析器。(b) 不经过 Vessel，只能在 Clash 里改 | 修复后 Firefox 进程的 `dns_queries_blocked` 计数在增加；检测结果仍显示泄漏，全部来自 Clash 的国内上游。需要在 Clash 的 DNS 设置里让规则匹配用的解析走代理（例如 nameserver 用经代理组的 DoH，或开启 `respect-rules`） |

待查（问题 4）：使用期间，Firefox 的子进程（`:tab`、`:gpu`、`:crashhelper`）在可见时被成批结束（`ActivityManager: … has died: fg BTOP`，`exit-info` 为 `SIGNALED`），随后 Firefox 重新加载页面；是槽位淘汰还是 Gecko 自己结束的，还没有查明。

**问题 4 的根因（2026-11-03 第二次排查，Pixel 7）。** 手工验证时 google.com、x.com 一直打不开，是 Vessel 的缺陷：
- Firefox 主进程（全部联网都在这个进程）在 Vessel 不在前台、也没有前台服务时启动（例如锁屏后被系统重启、或整包被强停后重启），`:core` 用 `startForegroundService` 拉 `:net` 被 Android 17 拒绝（`Background started FGS: Disallowed … NetRelayService`）。
- NetShim 在进程启动时只取一次 Relay 端点，拿不到就指向一个不存在的端点，之后再也不更新。用户把 Firefox 切到前台后 `:net` 能启动了，但这个进程的每条连接仍然失败（实测 `tcp_redirected=0 tcp_failed=208`），直到 Firefox 被重启。`:net` 中途重启（端口变化）也是同样的结果。
- 修复：NetShim 的端点可在运行中替换（`vessel_net_update`）；`:core` 在 Relay 上报和死亡时把端点（或"没有 Relay"）推给每个 PROXY 进程（进程令牌上的单向事务 1）；没有端点的进程在自己处于前台时每秒向 `:core` 再要一次（此时允许启动前台服务）。Pixel 7 上：杀掉 `:net` 后 200 ms 内所有 Firefox 进程切到新端点；Vessel 在后台、`:net` 与 Clash 都被杀后，Firefox 回到前台即恢复联网。

同次排查中的两个出口侧现象（不是 Vessel 的问题）：
- 经测试节点（新加坡），Google 对手机浏览器一律 302 到 `http://www.google.cn/m`（桌面 UA 会到 google.com.hk），而测试所用 Clash 规则把 `.cn` 直连，于是看到 Google 中国的 404 页。绕开 Vessel、用 curl 加 Firefox 的 UA 直接经 Clash 7890 请求结果相同。
- x.com 曾经经 Clash 直接请求也超时，几分钟后恢复；修复后 Firefox 经 Vessel 打开 x.com 正常。

