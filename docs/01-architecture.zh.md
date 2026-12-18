# 01 — 架构

本文档定义 Vessel 的运行时形态：进程模型、模块划分、组件如何互相发现，以及安装与启动的端到端流程。各子系统的内部细节见 [02](02-subsystem-design.zh.md)；贯穿全局的版本适配契约见 [03](03-android-compatibility.zh.md)。

---

## 1. 一段话概述模型

Vessel 把一个宿主 APK 变成一个微型操作系统。在顶层进程中，它会在任何 guest 代码运行之前 hook Android framework。一个专用的 **server 进程** 承载 Vessel 对 guest 所交互的系统服务的自研实现（虚拟 ActivityManager、PackageManager 等）。guest 应用运行在一个由预先声明的 **stub 进程** 组成的池中，这些进程中客户端侧的 binder 代理被改接为调用 Vessel 的 server，而非真正的 `system_server`。guest 认为自己是一个正常安装的应用；真实系统只会看到宿主包及其 stub 组件。

## 2. 进程模型

一个 Vessel 安装最多运行四类进程，全部处于宿主的同一个 Linux UID 之下：

```
┌────────────────────────────────────────────────────────────────────┐
│ Host UID (one Linux uid for everything below)                        │
│                                                                      │
│  ┌───────────────┐      ┌────────────────────────────────────────┐  │
│  │  UI process   │      │  Server process  (:core)                │  │
│  │  (launcher,   │◄────►│  VActivityManager  VPackageManager      │  │
│  │   space mgmt) │ IPC  │  VUserManager      VAppManager          │  │
│  └───────────────┘      │  VJobScheduler     VNotificationManager │  │
│                         │  VAccountManager   VStorage / VAppOps   │  │
│  ┌───────────────┐      │  BroadcastRouter   PendingIntentStore   │  │
│  │ Guest process │◄────►│                                         │  │
│  │  :p0  (vuid A)│ IPC  └────────────────────────────────────────┘  │
│  ├───────────────┤               ▲                                   │
│  │ Guest process │               │ real binder to the REAL system    │
│  │  :p1  (vuid B)│───────────────┼──────────────► system_server      │
│  └───────────────┘   (identity rewritten to host at the boundary)    │
└──────────────────────────────────────────────────────────────────────┘
```

- **UI 进程**（main）：Vessel 自己的 launcher、空间/克隆管理器、安装器 UI、设置。普通应用进程。
- **Server 进程**（`:core`）：即"虚拟 system_server"。单进程，按需启动，承载所有 V-service。客户端通过一次 `ContentProvider.call(...)` 访问它，该调用在 `Bundle` 中返回一个 `IBinder`——这是在不使用 `ServiceManager.addService`（应用不允许调用）的情况下引导出私有 binder 的唯一合法方式。
- **Guest 进程**（`:p0 … :pN`）：在宿主 manifest 中以 `android:process=":pN"` 预先声明。每个进程承载一个 guest 进程身份（某个 guest 包的 `:process`，或同一包作为不同克隆）。一个合成的 **vuid**（虚拟 uid，从 10000 起向上分配，以包名/`sharedUserId` 为键）用于在 Vessel 内部标识 guest；内核 UID 始终是宿主的。
- **子进程**：guest 自己 fork 出的任何东西（例如 WebView 的沙箱 renderer、native helper）。这些计入 Android 12+ 的 phantom-process 上限——见 [03 §6](03-android-compatibility.zh.md)。

**Stub 池大小。** `:pN` 进程的数量是硬性并发上限（现有引擎对每种组件类型固定为 50）。Vessel 将其做成构建常量 `STUB_PROCESS_COUNT`（默认 32，以远离 phantom 上限；可配置）。若同时运行的不同 guest 进程身份数量超过池大小，则需要驱逐空闲者。

## 3. 模块划分

共十个模块。依赖关系向下指向；适配层（`vessel-compat`）是唯一允许引用隐藏 framework 内部实现的模块。

```
          ┌───────────────────────────────────────────────┐
          │  app  (launcher UI, installer UX, settings)    │
          └───────────────────────────────────────────────┘
                              │
   ┌──────────────────────────────────────────────────────────────┐
   │  client (runs inside each guest process)                       │
   │   • Bootstrap/process classifier                               │
   │   • Hook registry  • Activity engine  • App/LoadedApk builder  │
   │   • Service/Receiver/Job multiplexer  • Identity/permissions    │
   └──────────────────────────────────────────────────────────────┘
          │                                   │
   ┌───────────────┐                  ┌──────────────────────────────┐
   │ server        │                  │ pm (package manager)          │
   │  V-services   │                  │  AXML/ARSC parser, installer   │
   └───────────────┘                  └──────────────────────────────┘
          │                                   │
   ┌──────────────────────────────────────────────────────────────┐
   │  core  (IPC plumbing, vuid/vpid, VEnvironment paths, models)   │
   └──────────────────────────────────────────────────────────────┘
          │                        │                      │
   ┌──────────────┐    ┌───────────────────┐    ┌───────────────────┐
   │ compat       │    │ hook              │    │ native (JNI/C++)   │
   │ (adapter     │    │ (bypass + proxy   │    │ (libc redirect,    │
   │  layer: all  │    │  base classes)    │    │  dlopen re-hook,    │
   │  reflection) │    │                   │    │  seccomp backstop)  │
   └──────────────┘    └───────────────────┘    └───────────────────┘
```

| 模块 | 职责 | 关键依赖 |
|---|---|---|
| `vessel-app` | 面向最终用户的 UI：空间列表、从 APK 安装 / 克隆已安装应用、多开克隆、设置 | `client` |
| `vessel-client` | 在 guest 进程内运行的一切：bootstrap、hook、Activity/Service/Provider 接线、Instrumentation 代理、身份 | `core`, `hook`, `compat`, `native` |
| `vessel-server` | 虚拟系统服务（AMS/PMS/UMS/Job/Notification/Account/AppOps/Storage）、广播路由器、PendingIntent 存储 | `core`, `pm`, `compat` |
| `vessel-pm` | APK 解析（公开的 `openXmlResourceParser` + ARSCLib）、按路径安装 / 克隆已安装应用、ABI 选择、签名提取 | `core`, `compat` |
| `vessel-core` | IPC bootstrap（`ContentProvider.call`→`IBinder`）、vuid/vpid 分配、`VEnvironment` 路径模型、共享 AIDL/parcelable | `compat` |
| `vessel-compat` | **适配层。** 对隐藏字段/方法的每一次反射访问，每个 API 级别变体一个访问器。其他模块一律不反射。 | `hook` |
| `vessel-hook` | Binder 代理基类（`MethodProxy`、动态代理构建器、fake-IBinder）、hidden-API bypass 集成 | `native` |
| `vessel-native` | JNI：libc PLT/inline 重定向（ByteHook/ShadowHook）、`dlopen` 重新 hook、Java `Os`/`UnixFileSystem` hook、seccomp-`RET_TRAP` 兜底、uid/`getCallingUid` JNI 补丁 | — |
| `vessel-gms`（可选） | 克隆植入 GMS/GSF/Vending、FCM 管线 | `client`, `pm` |
| `vessel-container`（可选，阶段 4） | 基于 redroid 的完整系统 guest 兜底 | 独立（尚未实现） |
| `vessel-profile` | 第二个运行后端：Vessel 作为 profile owner 管理的 work profile；DeviceAdminReceiver、provisioning Activity、跨 profile 中继（AIDL 协议 v1）、空间侧管理服务、个人侧状态机与记录。同一 APK 两侧运行：在工作资料内由 `RuntimeMode` 关闭引擎，并在该 profile 内禁用 `:core`/`:pN` 组件，只运行主进程。零 hidden API，不依赖引擎模块 | `core`（`pm` 仅测试）；见 [09](09-system-space.zh.md) |

### 3.1 适配层规则（不可妥协）

每一次 hidden-API 访问都必须通过 `vessel-compat` 中的具名访问器，并按 `Build.VERSION.SDK_INT` 选择各版本的实现。其他模块不得反射。理由：按版本的维护成本*完全*集中于发生变化的隐藏字段和新增的 binder 接口；把它隔离在一个模块中，使每个 Android 版本发布都只是修改一个包，而不是在整个代码库中大海捞针。这与两个参考引擎都采用的"mirror class"做法一致（VirtualApp 手写约 182 个；BlackBox 用注解处理器生成）。Vessel 使用**编译期注解处理器**（`@Mirror` → 生成带类型的访问器），使某个 API 级别上缺失的字段成为构建/CI 失败，而不是运行时崩溃。参见 [03 §7](03-android-compatibility.zh.md)。

## 4. 组件发现（进程如何找到 server）

1. Guest/UI 进程启动。`vessel-client` 在 `Application.attachBaseContext` 中运行（早于任何 framework 客户端代码或 guest 代码），解封 hidden-API 访问，并对进程分类。
2. 如果它不是 server，则对 Vessel 的 `BinderProvider`（authority 为 `${applicationId}.vessel.core`）调用 `ContentProvider.call()`，传入方法名 `"@"`。该 provider 位于 `:core` server 进程中，因此该调用会迫使那个进程启动；它在结果 `Bundle` 中（通过 `BundleCompat.putBinder`）返回一个 `IServiceFetcher` binder。
3. 客户端缓存该 fetcher，并解析各个 V-service（`fetcher.getService("activity")`、`"package"` 等）。重试/退避机制包裹了 server provider 尚未就绪的竞态。
4. 客户端安装所有 binder 代理（§ [02 §2](02-subsystem-design.zh.md)），使 guest 之后的 `getSystemService(...)` / framework 客户端调用透明地到达 V-service。

Binder 能在 server 死亡后继续存活：客户端会带重试地重新调用 provider。server 把自己的状态（已安装包、uid 列表、job、账号）持久化到 `VEnvironment` 的 `.ini`/proto 文件，使重启对客户端透明。

## 5. 磁盘布局（`VEnvironment`）

一切都位于宿主的私有存储下；不挂载任何东西（应用没有挂载能力——[03 §6](03-android-compatibility.zh.md)）。

```
<hostDataDir>/vessel/
  data/
    user/<userId>/<guestPkg>/           # guest's /data/data/<pkg> (files, databases, shared_prefs, cache)
    user_de/<userId>/<guestPkg>/        # device-encrypted equivalent
  app/<guestPkg>/
    base.apk  split_*.apk               # guest code (marked read-only before classloading — Android 14+)
    lib/<abi>/                          # extracted native libs
    oat/<abi>/                          # dex2oat output
  opt/                                  # dalvik-cache for guests
  external/<userId>/<guestPkg>/         # maps to guest /sdcard/Android/data/<pkg>
  system/
    packages.proto  uid-list.ini  jobs.proto  accounts.ini  device-info.ini
```

`userId` 是 Vessel 自己的多用户索引（克隆序号），与操作系统的多用户无关。路径重定向（[02 §7](02-subsystem-design.zh.md)）把 guest 的规范路径（`/data/data/<pkg>`、`/data/user/0/<pkg>`、`/sdcard/Android/data/<pkg>`）映射到这棵树上。

## 6. 端到端流程：安装

```
User picks APK file  (or "clone installed app X")
        │
        ▼
vessel-pm.install(path | installedPkg, userId)
  1. Parse manifest via AssetManager.openXmlResourceParser("AndroidManifest.xml")
     + ARSCLib for resources  → VPackage model
  2. Policy gate: read REQUIRE_SECURE_ENV → if set, REFUSE (show reason)       ← [04]
  3. ABI select: pick arm64 if host is 64-bit & apk has arm64; else 32-bit
     → on zygote64 device with 32-bit-only apk: REFUSE                         ← [03 §8]
  4. 16 KB gate: if device is 16 KB-page and apk .so are 4 KB-aligned: warn/refuse
  5. Copy base.apk (+splits) into VEnvironment/app/<pkg>/, chmod read-only
  6. Extract native libs for chosen ABI into .../lib/<abi>/
  7. Record real signing certificate (for GET_SIGNING_CERTIFICATES)
  8. Allocate vuid (keyed by package / sharedUserId)
  9. Persist VPackage to server; broadcast synthetic PACKAGE_ADDED to guests
```

## 7. 端到端流程：启动 Activity

```
Guest (or launcher) calls startActivity(realIntent)
        │  intercepted by the ActivityManager binder proxy (client side)
        ▼
VActivityManager.startActivity (server)
  1. Resolve realIntent against VPackageManager.queryIntentActivities
  2. Task/launchMode/affinity bookkeeping in VActivityStack
  3. Choose a stub process :pN and a stub Activity class by theme
     (opaque StubActivity$CN vs translucent StubDialog$CN)
  4. Rewrite the launch to (hostPkg, stubClass); stash realIntent+ActivityInfo in extras
        │  real binder to REAL ActivityManager, identity = host
        ▼
REAL system_server schedules the stub Activity into process :pN
        │  EXECUTE_TRANSACTION delivered to ActivityThread.mH
        ▼
vessel-client HCallback (Handler.Callback on mH)
  5. If guest Application not yet bound in :pN → bind it, re-queue message
  6. Locate the LaunchActivityItem in the transaction's item list
     (getTransactionItems() on 15+, else mActivityCallbacks on ≤14)
  7. Swap mIntent/mInfo back to the guest's real values (still writable through 16)
  8. On 16+: removeLaunchSecurityProtection() on the extracted nested intent
        ▼
Framework builds ActivityClientRecord from the (now real) item → guest Activity runs
```

这种双向欺骗（出站改写、入站还原）以及按版本的 transaction 处理，在 [02 §3](02-subsystem-design.zh.md) 中有完整规格。

## 8. 并发与生命周期

- **Server 在 binder 之后按服务单线程**；V-service 采用与其 AOSP 对应实现相同的加锁纪律（每服务一把粗粒度锁，临界区尽量短）。
- **进程复用**：`VActivityManager` 维护一张 `vpid → (vuid, processName)` 表；启动 guest 组件时，查找一个正在运行的匹配进程，或分配一个空闲的 stub 槽位。空闲的 stub 进程在内存压力下可被驱逐。
- **前台服务锚点**：由于 Android 14+ 的 cached-app freezer 一旦宿主被缓存就会冻结整个 UID 的 cgroup（杀死后台 guest），Vessel 在任何 guest 执行后台工作期间持有一个前台服务，并遵守 Android 15 的 FGS 超时（[03 §4](03-android-compatibility.zh.md)）。
- **崩溃隔离**：guest 崩溃只会带走其所在的 `:pN` 进程（以及共享该进程的任何 guest）。server 与 UI 不受影响。server 崩溃通过客户端重新 bootstrap 来恢复。

## 9. 信任边界（直白陈述）

guest 之间、或 guest 与宿主之间**不存在信任边界**——全部共享同一个 UID 和同一个文件命名空间，且宿主预先持有所有 guest 权限的并集。这是进程内模型固有的，也是 [04 §1](04-security-compliance-licensing.zh.md) 的主题。唯一真实的边界在整个 Vessel UID 与设备其余部分之间，由操作系统像对待任何应用一样强制执行。
