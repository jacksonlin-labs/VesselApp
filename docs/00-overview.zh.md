# Vessel — 应用层 Android 虚拟化引擎

**技术架构与方案设计**
状态：设计基线 · 目标平台：Android 12–17（API 31–37）宿主 · 日期：2026-10-15

> "Vessel" 是一个占位用的 clean-room 代号，刻意选得与 VirtualApp（`com.lody.virtual`）和 BlackBox（`top.niunaijun.blackbox`）不同。名称与来源（provenance）为何重要，参见 [04 — 安全、合规与许可](04-security-compliance-licensing.zh.md)。

---

## 1. 这是什么

Vessel 是一个**进程内（in-process）、无需 root 的应用层虚拟化引擎**：用户在原生 Android 手机上安装的一个普通 APK。启动后，它可以在自身*内部*安装并运行其他 Android APK，将每个 guest 的代码加载到归属宿主、使用宿主 Linux UID 的进程中，无需修改 Android 系统、无需 root，也无需任何系统签名权限。

它是 VirtualApp / BlackBox / Parallel Space 架构在 Apache-2.0 下的 clean-room 重建，并设计了按 Android 版本划分的适配层，用于跟进最新版本（撰写本文时为 Android 16/17）。

本文档集是实现规格说明，其依据的市场与可行性研究由维护者保存。

## 2. 目标与非目标

**目标**
- 将用户提供的任意 APK 文件安装、或将已安装的应用克隆到一个私有虚拟空间中。
- 启动并运行 guest 的 Activity、Service、Receiver、Provider、Job 以及 native 代码。
- 同一包名运行多个相互独立的实例（多账号）。
- 以可持续的按版本适配节奏，跟进最新的 Android 宿主（目前为 API 37）。
- 采用 clean-room 方式并使用 Apache-2.0，依赖栈均为宽松许可。
- 遵守 Google Play 设备端容器策略，包括 `REQUIRE_SECURE_ENV` 的退出（opt-out）机制，使项目站得住脚，而不被定位为规避工具。

**非目标**
- 万能的"任意 APK 都能运行"。有一大类、定义明确的应用无法运行，将被预先拒绝或标记——见 §4。
- guest 之间的隔离。进程内模型共享同一个 UID；guest 之间、guest 与宿主之间*没有*沙箱隔离。Vessel 是多实例/兼容性工具，而不是安全沙箱。若目标是每个 guest 的隔离，那是另一种架构（Boxify 风格的 `isolatedProcess` + Broker，记录于 [04](04-security-compliance-licensing.zh.md)）。
- Google Play 分发。动态代码加载策略使 Play 分发不可行；引擎在 Play 之外发布（[04](04-security-compliance-licensing.zh.md)）。
- 绕过反作弊 / DRM / RASP。检测或禁止虚拟环境的应用被视为*不支持*，而不是需要攻克的目标。

## 3. 核心可行性事实（为何 2026 年可以构建）

该架构所依赖的 AOSP hook 面**在 Android 17 / AOSP `main` 上依然存在**：

- `ServiceManager.sCache`、`ActivityThread.sPackageManager`、`ActivityThread.mH`、`Handler.mCallback`，以及最关键的 `LaunchActivityItem.mIntent` / `mInfo`，全部仍可访问（为 `unsupported`，而非 `blocked`）。Google 有意让 `mIntent`/`mInfo` 保持**非 final**，AOSP 注释为 *"We cannot do it now to avoid app compatibility regression"*（`b/170729553`）。
- 存在一套仍在维护、许可宽松的 hook/bypass 栈：AndroidHiddenApiBypass v6.2（Apache-2.0）、ShadowHook v2.0.1 / ByteHook v1.1.2（MIT，已为 Android 17 + 16 KB 页打 tag）、LSPlant（取自 `master`，LGPL-3）、ARSCLib（Apache-2.0）。
- 清单（manifest）解析不再需要隐藏的 `PackageParser`（它在 Android 13 被重写为 `ParsingPackage`，导致所有引擎失效）：`AssetManager.openXmlResourceParser(String)` 是公开 API。

目前没有任何*开源*引擎被证实能在 Android 15/16 上运行 guest；唯一持续适配的引擎都是闭源且存在法律负担的（VirtualApp 商业版、SpaceCore）。这一空白就是机会所在，也是本项目选择从零构建而非 fork 的原因。

## 4. "任意 APK"无法覆盖的范围（必须在设计中内置、写入文档并向用户呈现）

这些是**结构性**限制，而不是以后修复的 bug：

| 类别 | 失败原因 | Vessel 的行为 |
|---|---|---|
| 绑定身份的 Google 服务：Play Integrity、Play licensing、Google Sign-In、passkey/Credential Manager、硬件 Key Attestation | 判定结果/密钥绑定到*调用方 UID* = 宿主包名 + 证书；guest 身份永远到不了 Google | 将 guest 标记为这些流程不受支持；不伪造 |
| 由服务端发起的组件绑定：IME、无障碍服务、VPN always-on、设备管理员/DPC、tile service、通知监听器、autofill、桌面小部件、App Links 验证 | 系统会按（包名, 类名）在*真实* PackageManager 中查找并绑定组件；guest 组件不在真实 PMS 中 | 不向 guest 提供；仅限宿主层面 |
| 声明了 `REQUIRE_SECURE_ENV` 的应用 | Google Play 容器策略；设计上予以遵守 | 拒绝加载并显示原因 |
| 反作弊 / 银行 / RASP 类应用（Talsec、Appdome、Approov、Promon 等） | 通过共享 UID + `/proc/self/maps` 中的引擎 `.so`，几乎 100% 可靠地检测 | 标记为不支持；不规避 |
| 64 位 only 设备（Pixel 7+）上的纯 32 位 native 应用 | `ro.zygote=zygote64` 下不存在 32 位运行时 | 在此类设备上拒绝；否则使用 32 位 helper APK |
| 在 16 KB 页设备上仅含 4 KB 对齐 `.so` 的应用 | ELF load segment 未对齐 | 按设备拒绝/打兼容标记 |

## 5. 架构选择

1. **核心产品是进程内引擎。** Clean-room、Apache-2.0、按版本划分的适配层。
2. **持续适配 Android 版本。** 商业产品的历史记录显示，每个大版本年约需 30–50 个修复。
3. **可选的基于 redroid 的完整系统容器兜底（未实现）。** 面向进程内引擎无法承载的少数应用。完整系统产品通常落后宿主 4–9 年，并且会撞上 Android 12+ 的 phantom-process 上限 32。
4. **在 Play 之外分发。**

## 6. 文档地图

| 文档 | 内容 |
|---|---|
| [01 — 架构](01-architecture.zh.md) | 进程模型、模块划分、组件图、数据流、并发模型 |
| [02 — 子系统设计](02-subsystem-design.zh.md) | 逐子系统的工程规格，含真实的类/字段/方法名及版本差异 |
| [03 — Android 兼容性](03-android-compatibility.zh.md) | 12→17 版本矩阵、hidden API 状态表、hook/bypass 栈、适配层设计 |
| [04 — 安全、合规与许可](04-security-compliance-licensing.zh.md) | 威胁/安全模型、诚实边界契约、Play 策略、clean-room 与依赖许可、分发 |
| [05 — 测试与 CI](05-testing-ci.zh.md) | 设备/模拟器矩阵、回归语料库、检测自测、发布闸门 |
| [09 — 系统空间](09-system-space.zh.md) | 工作资料后端，与真实安装、平台隔离及 Google 身份相关的设计与验证 |
| [10 — 网络隔离](10-network-space.zh.md) | 按副本指定网络出口的设计与验证 |
| [11 — 现状、兼容性与决定](11-status-and-compatibility.zh.md) | 当前功能、长期决定、兼容性矩阵、限制与工程待办 |

## 7. 实现者如何阅读本文档集

先读 [01](01-architecture.zh.md) 了解整体形态，再读 [03](03-android-compatibility.zh.md) 理解适配层契约（它统领一切），然后读 [02](02-subsystem-design.zh.md) 获取你将实际编码的各子系统细节。动手写第一行代码之前，[04](04-security-compliance-licensing.zh.md) 是必读：clean-room 来源规则和 `REQUIRE_SECURE_ENV` 义务都不是可选项。
