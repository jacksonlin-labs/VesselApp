# 03 — Android 兼容性

Vessel 如何在 Android 12（API 31）到 Android 17（API 37）以及后续版本上保持可运行。本文档统领项目的持续性成本：兼容策略、版本矩阵、hidden API 依赖、hook/bypass 技术栈，以及将这一切局部化的适配层（adapter-layer）契约。

---

## 1. 决定性事实：host 的 target SDK 决定 guest 行为

每个 guest 都运行在 host 进程内，使用 host 的 Linux UID **以及 host 的 `targetSdkVersion`**。因此：

- 每一项 **TARGET 门控（TARGET-gated）** 的平台行为变更，都由 *host* 的 manifest 而非 guest 的 manifest 决定是否生效。若 host 以 API 36 为 target，则所有 guest——即便是很老的 API-28 guest——都会被拖入 Android 14/15/16 的语义（前台服务类型、receiver 导出标志、只读动态代码加载、FGS 超时、edge-to-edge、平板上忽略屏幕方向设置）。
- 每一项 **DEVICE 门控（DEVICE-gated）** 的变更，只要运行在该 OS 版本上就生效，与 target 无关。
- host 只有通过自身不以 N 为 target，才能让 guest 免受仅 target-N 才生效的行为影响。

**Vessel 的 target-SDK 策略。** 由于 Vessel 在 Play 之外分发（[04 §4](04-security-compliance-licensing.zh.md)），不会被 Play 的截止期限强制推向最新 target。它以 **API 36** 为 target，刻意比 37 低一级，以避开三项对引擎最不友好的仅 target-37 生效的行为（禁止反射写入 `static final` 字段；采用无锁 `MessageQueue`，其旧字段恒为 null；要求通过原生方式加载的 `.so` 必须只读）。它仍须处理所有 **DEVICE 门控** 的 Android 17 变更，因为只要引擎运行在 17 设备上，这些变更就会生效。仅当未来需求迫使 target 升至 37 时才会重新审视该策略，届时将开立专门的工作项（尤其是 static-final 字段规则会改变少数单例的处理方式）。

## 2. 版本行为矩阵（host 必须处理的内容）

DEVICE = 在该 OS 版本上对所有应用生效。TARGET = 因 Vessel 的 host manifest 以 API 36 为 target 而生效。

| 版本 | DEVICE 门控（Vessel 运行在该 OS 上） | TARGET 门控（Vessel target ≤36，因此这些生效） |
|---|---|---|
| **17 (API 37)**，2026-06-16 稳定版 | 每进程内存限制（cgroup v2）；SMS 验证码被扣留 3 小时；跨 profile 的 loopback 被阻止；后台音频加固 | *通过 target ≤36 规避：* static-final 字段不可修改；无锁 `MessageQueue`；只读原生 `.so`；同 UID 任务规则；强制的本地网络权限 |
| **16 (API 36)** | **默认启用 intent 重定向加固**（存在 opt-out；直接影响 Activity 引擎，[02 §3](02-subsystem-design.zh.md)）；ART 变更通过 Play 系统更新下发（会在带外破坏 hidden-API bypass — R1）；16 KB 页兼容模式；有序广播优先级仅限同进程；Advanced Protection 模式阻止"安装未知应用" | 严格 intent 匹配（opt-in）；大屏上忽略屏幕方向/可调整大小设置 |
| **15 (API 35)** | force-stop 会取消 host 的所有 PendingIntent（即一次性取消所有 guest 的）；最低可安装 target 为 24；后台网络访问会抛异常 | data-sync/media-processing 类 FGS 的 6 小时/24 小时限制及 `onTimeout`；`BOOT_COMPLETED` 的 FGS 类型限制；受保护的后台 Activity 启动 |
| **14 (API 34)** | 通过 Context 注册的广播在 cached 期间被排队；仅能终止自身应用的后台进程 | **要求声明 FGS 类型**；隐式 intent 只能到达已导出的组件；**要求 receiver 导出标志**；**只读动态代码加载** |
| **13 (API 33)** | `POST_NOTIFICATIONS` 运行时权限（host 必须持有）；`sharedUserId` 被弃用 | 细粒度媒体权限 |
| **12 (API 31)** | 阻止不受信任的触摸（untrusted-touch）；**phantom-process 上限（§6）** | 带 filter 的组件必须声明 `android:exported`；PendingIntent 可变性；后台不可启动 FGS |

来源：android_platform_changes KQ1/KQ4。每一行都对应子系统文档中的具体工作项。

## 3. hidden-API 依赖与 hook/bypass 技术栈

引擎需要一小部分公共 SDK 未暴露的 framework 内部成员。其所触及的大部分成员可通过普通反射访问（平台将其标记为 "unsupported"——可用，但会输出日志警告）。少数被标记为 "blocked"，需要 bypass。

**Bypass。** 一个持续维护的纯 Java hidden-API bypass（AndroidHiddenApiBypass，Apache-2.0，目前覆盖 Android 1.0–17）是唯一持久可行的选项。有两个事实使其成为可管理的风险，而非根基：

1. Google 通过 Play 系统更新，在带外向所有 Android 12+ 设备下发 ART 变更，因此即便设备的 OS 版本从未改变，bypass 也可能失效。它此前曾失效过一次（2025 年初）并已修复。**这就是风险 R1，也是 Vessel 固定（pin）一个经过测试的 bypass 版本并尽量减少对 ART 结构体布局依赖的原因。**
2. Google 在 Android 16 发行说明中以 Maven 坐标点名了该 bypass 库，Play Console 也会标记捆绑它的应用——这对非 Play 分发不是问题，但对任何 Play 上架的设想都是硬性阻碍，进一步强化了非 Play 分发的决定。

**hook 技术栈**（均为宽松许可；许可证审计见 [04 §3](04-security-compliance-licensing.zh.md)）：

| 需求 | 库 | 许可证 | 状态 |
|---|---|---|---|
| Hidden-API bypass | AndroidHiddenApiBypass v6.2 | Apache-2.0 | 覆盖至 Android 17 |
| 原生 PLT hook | ByteHook v1.1.2 | MIT | Android 4.1–17，16 KB |
| 原生 inline hook | ShadowHook v2.0.1 | MIT | Android 4.1–17 QPR1，16 KB |
| ART 方法 hook（仅在字段写入不够用时） | LSPlant（取自 `master`） | LGPL-3 | master 上覆盖 5.0–17；作为独立 `.so` 发布 |
| APK/资源解析 | ARSCLib v1.4.0 | Apache-2.0 | 活跃维护，纯 Java |

有意回避的：Pine/SandHook（非 OSI 的 "Anti-996" 许可证；且落后一个版本）、GPL 的 VirtualApp 谱系，以及已被弃置的 inline-hook 引擎。理由见 [04 §3](04-security-compliance-licensing.zh.md)。来源：open_source_ecosystem KQ3/KQ6。

## 4. 新版本发布时会坏什么（持续性工作）

研究记录（唯一连续的记录是闭源商业引擎的 changelog，并与各开源项目的 issue tracker 交叉对照）表明，每个大版本都会在相同的几类地方出问题：

1. **Activity transaction 布局** — 客户端 transaction 对象与 activity-record 字段（[02 §3](02-subsystem-design.zh.md)）。变动最频繁。
2. **新增/重命名的系统服务客户端单例** — 需要代理一个新的携带身份信息的服务（[02 §2](02-subsystem-design.zh.md)）。
3. **包解析内部实现** — 因使用公共解析 API 而基本被中和（[02 §6](02-subsystem-design.zh.md)），这正是该选择的重要性所在。
4. **用于方法 hook 的 ART 内部实现** — 通过保持 hook 库为最新来跟进。
5. **原生工具链** — 16 KB 对齐、只读原生 `.so`（17）、seccomp。

**工作量形态**（来自商业记录）：对于已拥有完整引擎的团队，首轮"在新版本上启动并运行"大约需要数周；而让约 40 个被代理的服务和反篡改面持续可用，则是一个贯穿大版本发布年份、约 30–50 次修复的永久节奏。来源：open_source_ecosystem KQ5。

## 5. 64 位与页大小的硬件现实

- **仅 64 位设备**（Pixel 7+，2022 年起）完全不运行 32 位代码。仅含 32 位原生库的 guest 无法在其上运行；Vessel 在此类设备上拒绝它，在其他设备上则通过**独立的 32 位 helper APK** 运行（一个 host 进程只对应一种 ABI；这就是每个引擎都发布两个包的原因）。
- **16 KB 页设备**（自 Android 15 起已在部分 Pixel 上出货；Play 要求自 2027-02-01 起更新的应用必须使用 16 KB 对齐的原生代码）要求 guest 的原生库也是 16 KB 对齐。Vessel 自身的原生代码按 16 KB 对齐构建；其 `.so` 仅 4 KB 对齐的 guest，可能被拒绝或按设备标记为兼容模式。

来源：android_platform_changes KQ3；full_system_container_internals §3。

**实测（P2.4，API 37 16 KB 页模拟器）。**在 Vessel 进程里加载一个 4 KB 对齐的 `.so` 时，`dlopen` 失败（"program alignment (4096) cannot be smaller than system page size (16384)"）。原因是平台的 4 KB 兼容模式是在启动时按*应用*、依据宿主 APK 决定的，guest 的库永远拿不到它。链接器处于 `fatal` 模式（`bionic.linker.16kb.app_compat.enabled=fatal`）时，同样的加载会**直接中止整个进程**。因此安装闸门会读取每个 64 位 guest 库的 ELF `PT_LOAD` 对齐，在 16 KB 设备上拒绝未对齐的库。Vessel 自身的 `libvessel.so` 按 16 KB 对齐，完整测试套件在 `fatal` 模式下通过。

### 5.1 32 位辅助 APK——范围（P2.4）

- **为什么必须是单独的 APK。**一个进程只有一种 ABI，由 fork 它的 zygote 决定；宿主的 64 位进程无法加载 32 位代码。只有主 ABI 为 32 位的 APK（`android:use32bitAbi="true"`，`abiFilters` 只含 32 位）才会得到 32 位进程。
- **它能存在的前提。**只有带 32 位运行时的设备（`Build.SUPPORTED_32_BIT_ABIS` 非空）才行。Pixel 7 及以后的机型，以及当前的 Android 模拟器镜像（包括 x86_64 API 34–37，其 ABI 列表为 `x86_64,arm64-v8a`）都没有 32 位运行时，所以在这些设备上走拒绝路径；该路径已实现，并在 Pixel 7 上测试过。
- **形态。**`vessel-helper32`：同一套 `vessel-client`/`vessel-core`/`vessel-hook` 模块，为 `armeabi-v7a`/`x86` 构建，声明自己的 `:pN` stub 网格。它以**自己的 UID** 运行（不用 `sharedUserId`：该机制已废弃，也无法补加到已安装的宿主上），在自己的私有存储里保存 32 位 guest 的代码和数据，并通过受**签名级权限**保护的 binder 接收宿主的启动/安装命令。宿主的 `:core` 仍是包列表的权威来源；能力分级器把只有 32 位代码的 guest 路由给它（`AbiSelection.Chosen(viaHelper32 = true)`）。
- **状态。**尚未构建。在它可用之前，分级器会以"需要 Vessel 32 位辅助 APK，目前尚不可用"为理由**拒绝**这类 guest，而不是标为"支持"。构建它需要一台带 32 位运行时的测试设备（docs/11 §2 D3）。

## 6. phantom-process 上限

Android 12+ 会终止超出全局上限 32（跨所有应用）的、由应用 fork 出来的子进程，并基于 CPU 使用率进行终止；而 Android 14+ 的 cached-app freezer 会在 host 进入 cached 状态后冻结整个 UID cgroup。对于**进程内引擎**，这大体无害：guest 的 Activity/Service 运行在 Vessel 自己的 `:pN` 进程中，它们是普通应用进程，而非 phantom 进程。只有当 guest 自己 fork 原生子进程时才会受影响（以及对 Phase-4 容器而言，这是首要问题）。缓解措施：保持 `STUB_PROCESS_COUNT` 适度，在 guest 做后台工作时持有前台服务，并提供（但绝不强制）由用户主导的 ADB-over-Wireless-Debugging helper 来解除上限。来源：full_system_container_internals §3(h)；android_platform_changes KQ3。

## 7. 适配层契约（`vessel-compat`）

这是使持续性成本保持有界且可审计的机制。

- **每个 API 级别变体、每个 hidden 成员对应一个 accessor。** 编译期注解处理器根据对该成员及其所存在的 API 级别的声明生成类型化 accessor。在某个已声明级别上缺失的成员会导致**构建失败**，在编译期暴露，而不是在线上以运行时崩溃的形式出现。
- **`vessel-compat` 之外禁止反射。** 由 lint/CI 规则强制执行（`[05 §4](05-testing-ci.zh.md)`）。任何需要 hidden 成员的子系统都应新增一个 accessor，绝不内联反射。
- **每个版本的移植 runbook** 与该模块放在一起。移植到新版本的步骤是：(a) 在新版本的 beta 上运行引擎，并将 hidden-API 策略设为 "warn"，以暴露新受限的成员；(b) 将系统服务客户端单例与新的 `android.jar` 做 diff；(c) 检查 activity-transaction 的字段布局；(d) 重新运行检测自检和 Play-Integrity 诚实性检查（[05](05-testing-ci.zh.md)）；(e) 使用新 NDK 重新构建原生代码以保证对齐。每一步都对应上文的一个子系统。
- **按版本门控注册。** hook 注册表和服务 roster 在 `SDK_INT` 门控之后注册条目，因此单个构建即可覆盖 API 31–37，新版本的启用由数据驱动。

结果：一个新的 Android 版本只需集中在 `vessel-compat` 中的修改加上少量注册表条目，而不是全代码库的搜寻——这正是能在这场"跑步机"上存活的项目与在一个版本后就停滞的项目之间的区别。
