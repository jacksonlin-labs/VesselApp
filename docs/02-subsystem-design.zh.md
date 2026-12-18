# 02 — 子系统设计

对每个 Vessel 子系统的工程规格：其目的、设计决策、模块接口，以及按 Android 版本划分的成本集中在哪里。

**层级说明。** 本文档描述设计与职责。确切隐藏 framework 字段、方法及按 API 级别的变体记录在维护者未公开的研究笔记中，并实现于 `vessel-compat`。所有隐藏 API 访问都通过该适配层（[03 §7](03-android-compatibility.zh.md)）。

---

## 0. 子系统目录

| # | 子系统 | 模块 | 主要风险 / 版本敏感度 |
|---|---|---|---|
| 1 | Bootstrap 与进程分类 | `vessel-client` | 低；跨版本稳定 |
| 2 | Binder 代理注册表 | `vessel-hook` + `vessel-compat` | 高；几乎每个版本都会出现新的携带身份的系统服务单例 |
| 3 | Activity 引擎 | `vessel-client` + `vessel-server` | 最高；`ClientTransaction` 布局在 9/15/16 发生过变化 |
| 4 | Application / LoadedApk 构建器 | `vessel-client` | 中；`getPackageInfoNoCheck` 在 14 增加了重载 |
| 5 | Service / Receiver / Job 多路复用器 | `vessel-client` + `vessel-server` | 中高；FGS 类型（14）、receiver export（14）、FGS 超时（15） |
| 6 | 虚拟 PackageManager 与安装器 | `vessel-pm` | 中；因使用公开解析 API 而降低了风险 |
| 7 | 文件系统重定向 | `vessel-native` | 中；工具链（16 KB）、native-DCL 只读（17） |
| 8 | 身份与权限 | `vessel-client` + `vessel-server` | 中；`AttributionSource` 管线（11+） |
| 9 | 通知 / AppOps / 账号 | `vessel-server` | 低中；`POST_NOTIFICATIONS`（13） |
| 10 | GMS 集成（可选） | `vessel-gms` | 外部；依赖 Google |
| 11 | 硬性限制（*不*构建的内容） | — | 结构性 |

---

## 1. Bootstrap 与进程分类

**目的。** 在任何 guest 或 framework 客户端代码运行之前，把每个宿主进程变成合适类型的 Vessel 参与者。

**设计决策。**
- 在宿主 `Application.attachBaseContext` 处 hook，这是进程内最早的时机。按进程名对进程分类（UI / server / guest / child），然后只安装该进程所需的 hook。
- 引擎运行需要 hidden-API 访问，其被封装在单一闸门（`vessel-hook`）中，由一个持续维护的 bypass 库支撑（[03 §3](03-android-compatibility.zh.md)）。应将其视为带有独立 CI 健康检查的外部依赖，因为 Google 在 Android 12+ 上通过 Play 系统更新带外发布 ART 变更，可能随时在任何设备上破坏 bypass——这就是**风险 R1**。
- server 进程是惰性的：第一次有任何客户端解析 V-service 时才启动。

**接口。** `VesselCore.attach(Context)`（由宿主 `Application` 调用）、`ProcessType ProcessClassifier.classify()`、`IServiceFetcher ServiceBootstrap.connect()`（即 [01 §4](01-architecture.zh.md) 中 `ContentProvider.call → Bundle 中的 IBinder` 的 bootstrap）。

**参考。** inprocess_engine_internals §1。

## 2. Binder 代理注册表

**目的。** 使 guest 对系统服务的调用把 *guest 的*身份带给 Vessel 的虚拟服务（或带给被改写为宿主身份的真实系统），而不是泄露宿主身份或崩溃。

**设计决策。**
- framework 把每个系统服务客户端缓存为进程级单例。注册表只在早期一次性地把每个携带身份的单例替换为动态代理，其每方法的 handler 改写包名 / uid / attribution 参数。这是一份已被充分理解、数量有限的清单。
- **该清单按版本索引。** Android 几乎每个版本都会新增一个携带身份的客户端单例（例如：10 上的 activity-task 客户端、12 上的 activity-client controller、11 上的 permission-manager 客户端、11+ 上的 attribution 管线）。每一次新增都是注册表中的一个新条目外加一个 `vessel-compat` 访问器。应把它当作周期性工作来预算，而不是一次性构建。
- 在 Android 12+ 上，部分客户端单例除主实例字段外还有一条 fast-path 缓存；注册表必须**同时**覆盖两者，否则调用会绕过代理。这是移植到新版本时最常见的"先能用、后来悄悄失效"的 bug；它是按版本移植 runbook 中必须检查的条目（[03 §7](03-android-compatibility.zh.md)）。
- 参数改写必须处理 Android 11+ 引入的结构化 `AttributionSource`，而不仅是字符串形式的包名参数。

**接口。** `HookRegistry.install(ProcessType)`、`ServiceProxy register(name, proxyFactory)`、针对每个服务接口的声明式逐方法改写表。

**版本敏感度。** 高。维护 runbook 中的条目"将系统服务客户端单例与新的 `android.jar` 做 diff"（[03 §7](03-android-compatibility.zh.md)）正是为这个子系统而设。

**参考。** inprocess_engine_internals §2；android_platform_changes KQ2（各单例的 hidden-API 状态）。

## 3. Activity 引擎

**目的。** 即使真实系统从未听说过 guest 的组件，也让 guest `Activity` 能够启动并运行。

**设计决策。**
- 宿主 manifest 为每个 guest 进程（`:pN`）预先声明一池 stub `Activity` 类，有两种主题（不透明和半透明/对话框），并带有宽泛的 `configChanges` 掩码，使 guest 自身的配置变化不会重启 stub。池大小即 [01 §2](01-architecture.zh.md) 中的并发上限。
- **出站：** guest 的 `startActivity` 在 activity-manager 代理处被拦截；真实 intent 与 `ActivityInfo` 被暂存，启动被改写为指向选定的 stub 组件。虚拟 activity-manager 自行完成 task / `launchMode` / `taskAffinity` 的记账（真实系统只看到 stub task）。
- **入站：** 当 framework 把 stub 调度到目标进程时，主线程消息 handler 上的回调会在 framework 构建 activity 记录之前，在客户端 transaction 内部恢复 guest 的真实 intent 与 `ActivityInfo`。如果该进程中 guest 的 `Application` 尚未绑定，则先绑定，再把消息重新入队。
- **按版本的 transaction 处理是本项目中变动最频繁的代码。** 客户端 transaction 对象的 item 列表形态在各版本间发生了变化：executor 迭代的字段在 Android 15+ 与 ≤14 不同，二者都必须处理。起关键支撑作用的事实是：引擎必须恢复的两个字段（item 的 intent 与 activity-info）因 AOSP 的有意决定，直到 Android 16 仍保持可写（注释 `b/170729553`）。如果未来某个版本将其改为 final，则该子系统需要另一种做法（例如重新构造 item）——已在风险登记中作为观察项（watch-item）跟踪。
- **Android 16 intent 重定向加固：** 引擎"把真实 intent 暂存在 extras 中"的模式，恰恰是 Android 16 默认加固的对象。在验证目标确实在空间内可解析*之后*，对引擎自己重新分发的 intent 应用文档化的平台 opt-out。在 CI 中用平台 `StrictMode` 检测器验证。

**接口。** `VActivityManager.startActivity(...)`、`VActivityStack`（task/launchMode/affinity 模型）、`HCallback`（主线程消息拦截器）、`IStubActivityPolicy chooseStub(theme, process)`。

**版本敏感度。** 最高。具体的 transaction 字段差异见 [03 §1](03-android-compatibility.zh.md) 的按版本表格；字段名与 AOSP 分支验证见 inprocess_engine_internals §3 和 android_platform_changes KQ2。

**参考。** inprocess_engine_internals §3；android_platform_changes KQ1/KQ2/KQ4。

## 4. Application / LoadedApk 构建器

**目的。** 在 guest 进程内构造使该进程*成为* guest 的运行时对象：它的 `ApplicationInfo`、真实的 `LoadedApk`、其 class loader 与资源、被代理的 `Instrumentation`，以及它的 content provider——全部在 `Application.onCreate` 之前完成。

**设计决策。**
- 依据已安装的 `VPackage` 伪造 guest 的 `ApplicationInfo`（source 目录、split 目录、native-lib 目录、数据目录、target SDK、flags、签名信息）。
- 通过 framework 自身的 no-check 工厂方法构建 `LoadedApk`。该方法在 Android 14 增加了一个重载；引擎使用在所有目标版本上都存在且可访问的形式（两参数形式），并通过 `vessel-compat` 路由这一选择。
- 覆写已绑定的 application 记录，使 framework 的"当前包名"报告 guest，而不仅仅是初始 application 字段——否则查询当前包名的库会泄露宿主名称。
- 代理 `Instrumentation`，在创建 activity/application 时固定每个 `Context` 的包身份：operation/base 包保持为**宿主**（使 OS 级权限和 app-ops 检查在宿主 UID 下成功），而公开的 `getPackageName()` 返回**guest**。这种不对称是有意为之，也是让 guest 在借来的 UID 下正常运行的关键。
- 按 framework 的顺序，在 `Application.onCreate` 之前安装 guest 的 content provider（包括 `androidx.startup` 初始化 provider）。
- 为每个 guest 进程设置 WebView 数据目录后缀，使多个使用 WebView 的 guest 进程不会冲突。
- 在 Android 14+ 上，类加载之前将 guest 的 dex/apk 标记为只读（平台要求）；在 Android 17 target 上，对通过 native 方式加载的 `.so` 同样处理。
- 把 guest 的 target SDK 应用到运行时，使 ART 采用 guest 的兼容性行为——但需注意，所有受 TARGET 控制的行为都受*宿主* manifest target 的限制（[03 §1](03-android-compatibility.zh.md)）。

**接口。** `VClient.bindApplication(VPackage, processName)`、`AppInstrumentation`（`Instrumentation` 代理）、`ContextFixer.fix(Context)`、`ProviderInstaller.install(...)`。

**参考。** inprocess_engine_internals §4；android_platform_changes KQ2（`getPackageInfoNoCheck` 重载）、KQ3（只读 DCL）。

## 5. Service / Receiver / Job 多路复用器

**目的。** 通过宿主声明的 stub 组件做多路复用，运行 guest 的 Service、静态 Receiver 和计划 Job，这些组件真实系统都不知道。

**设计决策。**
- **Service：** 每个进程预先声明的 stub Service 委托给一个 dispatcher，由其实例化并驱动真实的 guest Service。Service-connection 对象被包装，使一个 guest 绑定另一个 guest 的 service 能跨虚拟进程工作。
- **前台服务（Android 14+）：** 引擎想要向 guest 提供的每种 FGS 类型，都必须在 stub service 上声明，且宿主持有对应的 `FOREGROUND_SERVICE_*` 权限；guest 请求的类型通过 foreground-service 代理转发。宿主未声明的 guest FGS 类型不可用。在 Android 15 上，遵守 data-sync / media-processing 的时间预算以及 `BOOT_COMPLETED` 类型限制。
- **Receiver：** 静态 manifest receiver 在运行时以带命名空间的 action 动态注册，并在每次注册上设置 Android 14+ 的 exported/not-exported 标志。系统广播被映射为带命名空间的等价广播；`BOOT_COMPLETED` / `PACKAGE_ADDED` 由引擎在 guest 启动/安装时合成。
- **Job：** guest 的 job 被重映射到单个 stub job service，并使用全局 job-id 表，使多个 guest 的 job id 不冲突。
- **Alarm / PendingIntent：** guest 的 alarm 与通知 PendingIntent 被改写为宿主 stub 目标，真实目标作为 extras 携带。注意 Android 15 的规则：对宿主的一次 force-stop 会一次性取消*所有* guest 的 PendingIntent——应将其记录为已知限制。

**接口。** `VService` dispatcher + stub 池、`BroadcastRouter`、`VJobScheduler`、`PendingIntentStore`。

**版本敏感度。** 中高，集中于 FGS 类型映射（14）和 FGS 超时处理（15）。参考引擎早于 FGS 类型强制执行，因此这是全新设计——见 android_platform_changes KQ4。

**参考。** inprocess_engine_internals §5；android_platform_changes KQ1/KQ4。

## 6. 虚拟 PackageManager 与安装器

**目的。** 解析、存储并提供 guest 的包元数据；从 APK 文件安装或通过克隆已安装应用来安装；以 Vessel 自身的包集合回答 guest 的 PackageManager 查询。

**设计决策。**
- **使用公开 API 解析。** 使用 `AssetManager.openXmlResourceParser(String)`（公开）加上 Apache-2.0 的 ARSCLib 处理资源，而不是隐藏的 `PackageParser`。这是整个引擎中最重要的降风险选择：隐藏的解析器在 Android 13 被重写（改为 `ParsingPackage`），使所有反射它的引擎失效。只有为未安装 APK 构造 `Resources` 仍需一次隐藏调用，并被隔离在 `vessel-compat` 中。
- **两种安装模式：** 按路径安装（把用户提供的 APK 复制进空间——自包含）与克隆已安装应用（引用已安装应用的 base.apk——不复制，但与宿主已安装版本绑定）。
- **Split APK / App Bundle：** 支持多个 split APK 与 split class loader。相对于 Apache-2.0 参考谱系（它没有实现多 APK 安装）这是全新内容，并作为独立工作项界定范围。
- **ABI 选择**依据宿主进程的位数；为纯 32 位 guest 提供**独立的 32 位 helper APK**，并在不存在 32 位运行时的纯 64 位设备上拒绝它们（[03 §8](03-android-compatibility.zh.md)）。
- 签名查询**报告 guest 真实的签名证书**，使读取 guest 证书的 license/签名检查看到真实证书。
- **包可见性：** 保留 guest 包查询的回答，并在 guest 进程中按下述手机应用可见性设置过滤真实系统的查询结果。

**接口。** `VPackageManager`（镜像 framework 的查询 API）、`PackageInstaller.install(source, mode, userId)`、`VPackage` 模型、`ApkParser`（基于公开 API）。

**参考。** inprocess_engine_internals §6；open_source_ecosystem KQ4（公开解析 API）；android_platform_changes KQ3/KQ5。

### 6.1 手机应用可见性

默认情况下，guest 的 PackageManager 查询隐藏手机上安装的其他非系统应用。所有手机应用适用同一规则，不针对任何应用或类别（[04 §2](04-security-compliance-licensing.zh.md)）。Vessel 自身及其引擎保持可见；已登记的 guest（Vessel 内的其他副本）、当前 WebView 提供程序、`android` 包以及带有 `FLAG_SYSTEM` 或 `FLAG_UPDATED_SYSTEM_APP` 的应用也保持可见。宿主进程保留正常视图，包括“从手机添加”。

设置 → 隐私 →“让副本看到手机上的应用”可关闭过滤。宿主 `product` 偏好设置中的布尔值 `show_phone_apps` 默认为 false，每个 guest 进程延迟读取一次。改动对之后打开的副本生效，正在运行的副本结束运行后重新打开即可。

过滤覆盖包及应用信息、已安装应用列表、组件查询、Intent 查询及解析结果；它是查询层的隐私功能，**不是安全边界**。应用若已知包名，仍可通过显式 Intent 启动它。其他 UID 的 `getPackagesForUid` 查询以及按已知 authority 访问内容提供程序不受过滤。

## 7. 文件系统重定向

**目的。** 使 guest 的规范数据路径（`/data/data/<pkg>`、`/data/user/0/<pkg>`、外部存储）解析到 Vessel 私有的、按 guest 划分的目录树中（[01 §5](01-architecture.zh.md)），对 guest 的 Java 与 native 代码透明。

**设计决策。**
- 在两层做重定向：Java I/O 层（framework 的 OS 调用包装器以及 Java 文件系统 native 方法），以及通过 PLT/inline hook 的 native libc 路径函数。native hook 使用持续维护的 MIT 许可 hook 库（ByteHook/ShadowHook），而不是已废弃的 inline-hook 引擎。
- 当 guest `dlopen` 新库时，重新应用 native hook。
- 保留基于 seccomp 的 syscall-trap，**仅作为完整性兜底**——它能捕获静态链接的 native 代码发出、PLT/inline hook 漏掉的裸 syscall，但速度远低于作为主重定向器所需的水平，范围也据此限定。（设计理由以及已被排除的、经测量的替代方案——ptrace/PRoot 太慢，arm64 Android 上不可用 Syscall User Dispatch——完整记录在 full_system_container_internals §3 和 inprocess_engine_internals §7。）
- 工具链：所有 `vessel-native` 库按 16 KB 页对齐、arm64 优先构建，并为 helper APK 提供 32 位构建（[03 §8](03-android-compatibility.zh.md)）。

**接口。** `NativeBridge.enableRedirect(rules)`、`IORule(from, to, mode)`、`NativeBridge.onSoLoaded(name, handle)`。

**版本敏感度。** 中，集中于工具链（16 KB 对齐，Android 15+；17 上为 `fatal` 模式）以及 Android 17 target-37 的 native `.so` 只读规则。

**参考。** inprocess_engine_internals §7；full_system_container_internals §3（机制可行性）；android_platform_changes KQ3。

## 8. 身份与权限

**目的。** 向 guest 代码呈现一致的 guest 身份（包名、uid、app-info uid），并在宿主已授予的权限下满足 guest 的运行时权限请求。

**设计决策。**
- 宿主静态声明任何 guest 可能需要的权限的**并集**。guest 的运行时权限请求被拦截并对照宿主所持有的权限来解析（宿主持有则自动授予，或路由到 stub 同意流程）。这意味着宿主自身的 Play/审核立场要依据这一宽泛的权限集来评估——这既是技术约束，也是分发约束（[04](04-security-compliance-licensing.zh.md)）。
- 在 framework 暴露 uid 与 calling-uid 的地方，向 guest 呈现为 guest 的合成 vuid；内核 uid 仍是宿主的（模型所固有）。
- app-ops 与权限检查调用被改写包名，使其在宿主身份下成功。

**接口。** `VPermissionManager`、`IdentityFixer`、activity-manager 代理中的运行时权限拦截。

**版本敏感度。** 中：`AttributionSource`（11+）、细粒度媒体权限（13）、宿主必须持有的 Android 13 `POST_NOTIFICATIONS` 运行时权限。

**参考。** inprocess_engine_internals §8；android_platform_changes KQ5。

## 9. 通知 / AppOps / 账号

**目的。** 让 guest 能发出通知、记录 app-ops、管理账号，而不在各克隆之间冲突。

**设计决策。**
- **通知：** 为每个 guest 的通知 id、tag 和 channel 加命名空间，使两个克隆不会互相覆盖；重映射图标/`RemoteViews` 资源，使其针对 guest 的资源解析；以宿主包名重新发出（宿主在 13+ 上持有 `POST_NOTIFICATIONS`）。
- **AppOps：** 将 note/check 调用改写包名为宿主。
- **账号：** 虚拟账号服务解析 guest 的 authenticator 元数据，按克隆存储账号，并通过 stub 路由添加账号的 UI。

**接口。** `VNotificationManager`、`VAppOps`、`VAccountManager`。

**参考。** inprocess_engine_internals §8。

## 10. GMS 集成（可选，`vessel-gms`）

**目的。** 为需要的 guest 提供尽力而为的 Google Play services。

**设计决策。**
- 把 GMS / GSF / Vending 作为 guest 克隆*进*空间（参考做法），而不是代理到设备自带的 GMS。
- 预期结果是**部分**可用：若克隆的 GMS 保持存活，FCM 可以工作，但 Google Sign-In、Play Billing 和 Play Integrity 绑定的是*宿主的*身份，不会携带 guest 的身份——它们属于"无法覆盖"的集合（§11，[04 §2](04-security-compliance-licensing.zh.md)）。不要宣传它们可用。

**状态。** 可选，阶段 3+。脆弱且依赖 Google；应隔离，使 GMS 故障不会使核心失稳。

**参考。** inprocess_engine_internals §8（GMS 处理）；android_platform_changes KQ8（Play Integrity 判定语义）。

## 10a. 系统空间（`vessel-profile`）

**目的。** 给进程内引擎无法如实服务的应用一个第二后端——需要 Google 身份（登录、FCM、内购、Play Integrity 应用判定）或已知会检测虚拟环境的应用。Vessel 创建 Android 工作资料（"系统空间"）并成为其 profile owner，把应用以真实安装放进去，Google 服务由系统照常提供。

**设计决定。** 只用 `DevicePolicyManager` / `PackageManager` / `UserManager` / `CrossProfileApps` / `LauncherApps` 的公开 API。预装应用在空间内启用（`enableSystemApp`）；其他应用从空间内的 Play 商店安装（非关联 profile owner 不能复制应用、不能静默卸载）；移除即隐藏。个人侧经跨 profile Activity intent 携带 Binder 进入空间（协议 v1，版本协商，按 uid 算术校验同一应用）。添加流程按清单信号推荐空间（§10 的 GMS 流程正是系统空间所服务的）；应用库在同一列表中显示两种空间的副本。引擎不变：在空间内由 `RuntimeMode` 停止并禁用其组件。

**参考。** [09](09-system-space.zh.md)（设计与验证结论）。

## 11. 硬性限制——刻意*不*构建的内容

列在此处是为了避免有人不小心将它们纳入范围。分界线是：**客户端侧**服务（guest 向外调用）是可虚拟化的；**由服务端发起**的绑定（系统调用进按真实包名查找到的 guest 注册组件）则不可，因为注册信息存放在真实 PackageManager 中，以真实包名为键。

无法在进程内虚拟化，且至多只作为宿主层面功能提供：输入法、无障碍服务、always-on VPN、设备管理员 / DPC、快速设置 tile、通知监听器、autofill 服务、guest 身份下的桌面小部件、guest 域名的 App Links / Digital Asset Links 验证、Telecom connection service、NFC HCE。

仅部分支持，并如实记录：FCM 推送、Google Sign-In、Play Billing、Play Integrity、passkey / Credential Manager、硬件 Key Attestation、Widevine L1、带有 isolated renderer 的多进程应用。

预先拒绝：声明了 `REQUIRE_SECURE_ENV` 的应用；纯 64 位设备上的纯 32 位应用；（取决于设备）16 KB 页设备上 4 KB 对齐的 native 应用。

**参考。** inprocess_engine_internals §9；limits_detection_security_legal KQ1；面向用户的契约见 [04 §2](04-security-compliance-licensing.zh.md)。
