# 09 — 系统空间（work profile 后端）：技术方案与架构设计

状态：**系统空间已随 v0.2.0 发布。** 2026-10-25 在 Pixel 7（API 37）、Pixel 5（API 34）真机及 API 31/33/34/35/36 模拟器上完成验证；Google 账号登录尚未验证。各验证结论注明设备与版本，详见 §15。英文版：[09-system-space.md](09-system-space.md)。

---

## 1. 目标与非目标

**目标。** 在不改动现有进程内引擎的前提下，给 Vessel 增加第二个运行后端：由 Android 系统提供的 work profile（managed profile），Vessel 作为它的 profile owner。放进去的应用是该 profile 内真正安装的应用，拥有自己的 UID、数据目录、GMS 与 Play 商店实例；Google 登录、FCM 推送、Play 内购、Play Integrity 的应用身份判定均由系统负责。用户在 Vessel 里看到的是"系统空间"，与现有"Vessel 空间"并列在同一张应用库里。

**非目标。**
- 不在系统空间内运行 Vessel 引擎；空间侧的 Vessel 是纯管理端。
- 不隐藏系统的"工作资料"文案与公文包角标；不伪装成厂商式双开。
- 不创建 AOSP clone profile、Private Space 或第二个 work profile（需要 signature 权限或系统不允许）。
- 不替用户管理 Google 账号内容；不同步个人账号进空间。
- 不承诺目标应用的服务条款会因安装方式改变；不做任何反检测。
- 不改变 Vessel 空间的任何既有行为、约束与政策立场（`REQUIRE_SECURE_ENV` 仍在 Vessel 空间拒绝）。

## 2. 术语

| 面向用户的名词 | 技术名词 | 说明 |
| --- | --- | --- |
| Vessel 空间 | 进程内引擎（现有 `vessel-client/server/core/pm/hook/native`） | 副本运行在 Vessel 的进程与 UID 内 |
| 系统空间 | Android managed profile（work profile），Vessel 为 profile owner | 系统称其为"工作资料"；用户界面必须在设置流程中坦白这一对应关系 |
| 副本 | 任一空间中的一个应用实例 | Vessel 空间同包最多 2 个；系统空间同包 1 个 |
| 个人侧 | Vessel 在主用户（user 0）中的进程 | 用户日常打开的 Vessel |
| 空间侧 | 同一 Vessel APK 在 managed profile 中的进程 | 系统在 provisioning 时自动复制安装；只运行管理端代码 |
| 中继 | 个人侧与空间侧之间的跨 profile 通道 | §6 |

用户界面中**只允许**出现"Vessel 空间 / 系统空间 / 副本"三个名词，加上对系统"工作资料"叫法的一次性说明；DPC、profile owner、managed profile、provisioning 不出现在任何用户可见文案中。

## 3. 总体架构

```
主用户（user 0）                             managed profile（user N，由系统创建）
┌──────────────────────────────┐             ┌──────────────────────────────┐
│ Vessel（个人侧）              │             │ Vessel（空间侧 = profile owner）│
│  ├ 应用库 / 添加 / 管理 UI    │             │  ├ SpaceAdminReceiver          │
│  ├ 现有引擎 :core / 副本进程  │   中继      │  ├ provisioning 两个 Activity   │
│  ├ SpaceClient（新）─────────┼─────────────┼─▶ SpaceService（新）           │
│  └ 本地记录：space=SYSTEM 条目│  Binder     │  └ 管理端 UI（极少：账号/状态）  │
└──────────────────────────────┘             │                                │
                                             │ Play 商店 / GMS（系统应用，启用）│
                                             │ 目标应用副本（真实安装）          │
                                             └──────────────────────────────┘
```

要点：
1. **同一 APK、两份安装、两种模式。** 启动时由 `RuntimeMode` 判定：`UserManager.isManagedProfile()` 且 `DevicePolicyManager.isProfileOwnerApp(packageName)` 为真 → 空间侧模式；否则个人侧模式。空间侧模式**不**初始化引擎：不启动 `:core`、不注册 `BinderProvider` 的引擎逻辑、不处理 `BOOT_COMPLETED` 转发、不分配副本进程槽。实现上在 `VesselApplication.attachBaseContext` 最前判定（`RuntimeMode` 放在 `:vessel-core`，引擎自己的入口无需依赖 `:vessel-profile`），并在系统会拉起的引擎入口（`:core` 的 `HostBroadcastReceiver`）、`LibraryActivity`、`ShortcutActivity` 用同一判定短路。**[A 结论，Pixel 7 / API 37]** 系统会在空间里为广播（实测 `MY_PACKAGE_REPLACED`；`BOOT_COMPLETED` 走同一接收器，未重启实测）启动 `:core`；判定能阻止引擎运行，但进程仍会起来。因此空间侧在设置完成与每次 Vessel 更新后，把本包声明在 `:core`/`:pN` 进程的组件（实测 35 个）**在该 profile 内**禁用（`setComponentEnabledSetting`，按进程名选择，不依赖引擎类名），复核时空间里只出现主进程；个人侧组件不受影响。**[S08W，模拟器 API 31/33/34/35/36]** 更新后空间里只有主进程；但设置完成后约 1 s 内，系统会为一个已排队的广播启动 `:core`（`HostBroadcastReceiver`），比"关闭引擎组件"一步早约 0.7 s。该进程里引擎被 `RuntimeMode` 短路、不运行，在 API 31/35/36 上偶尔残留（短则 20 s，长则数分钟，直到更新或被回收），API 33/34 未见；组件禁用后不会再被拉起。处理它要么新增 `KILL_BACKGROUND_PROCESSES` 权限，要么在引擎进程里自杀，属设计取舍，**只记录，未改**。
2. **空间侧的全部能力来自 profile owner 身份**，只用 `DevicePolicyManager`、`PackageManager`、`PackageInstaller`、`AccountManager`、`UserManager` 的公开 API。零 hidden API，零反射，现有两道门禁（反射边界、溯源）照常适用。
3. **个人侧不持有任何特权。** 它只能通过中继请求空间侧执行操作，并把结果记录到本地。
4. **系统空间的真相在系统里。** 空间内有哪些应用、账号是否存在、空间是否暂停，都以空间侧实时查询为准；个人侧本地记录只是缓存与用户给的名称，每次打开应用库时通过中继刷新，失败时显示"上次已知状态"并标注时间。

## 4. 模块 `vessel-profile`

新 Gradle 模块 `:vessel-profile`（Android library），依赖 `:vessel-pm`（复用 `VPackage`、能力判定模型）与 `:vessel-core`（环境与记录表的基础类型）；**不**依赖 `:vessel-client/server/hook/native`。`:vessel-app` 依赖它。

### 4.1 组件

| 组件 | 运行侧 | 职责 |
| --- | --- | --- |
| `SpaceAdminReceiver : DeviceAdminReceiver` | 空间侧 | `onProfileProvisioningComplete`：`setProfileEnabled`、`setProfileName("Vessel 系统空间")`、启用 Play 商店、写入"已就绪"标记、通知个人侧。`onEnabled/onDisabled` 记录日志 |
| `GetProvisioningModeActivity` | 个人侧（系统在 provisioning 过程中调用） | Android 12+ 硬要求：读取 `EXTRA_PROVISIONING_ALLOWED_PROVISIONING_MODES`，返回 `EXTRA_PROVISIONING_MODE = PROVISIONING_MODE_MANAGED_PROFILE`（不在允许集时退而用 `…_ON_PERSONAL_DEVICE`），附带 `EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE`（会话 id）。**[A 结论，Pixel 7 / API 37]** DPC 发起、由角色持有者执行的流程中**未被调用**；保留以备其他版本/流程。**[S08W，模拟器 API 31/33/34/35/36]** 同样未被调用 |
| `AdminPolicyComplianceActivity` | 空间侧（系统在新 profile 中调用） | Android 12+ 硬要求：不设置任何限制策略，立即 `setResult(RESULT_OK)`。收尾（`SpaceOwner.completeSetup`）在此与 `onProfileProvisioningComplete` 都会调用，以先到者为准、只做一次。**[A 结论，Pixel 7 / API 37]** 未被调用，收尾全部在 receiver 中完成；**[S08W，模拟器 API 31/33/34/35/36]** 同样未被调用，收尾全部在 receiver 中完成 |
| `SpaceSetupActivity` | 个人侧 | 三屏引导 → `isProvisioningAllowed` → 发起 `ACTION_PROVISION_MANAGED_PROFILE` → 处理结果 → 收尾页 |
| `SpaceService : Service`（AIDL `ISpaceService`） | 空间侧 | 列应用、放入应用、启动、移除、查询状态、删除空间。Binder 是进程单例；每个调用检查调用方是同一 app（同 app id、同 profile 组），其他应用拿到 Binder 也无法调用 |
| `SpaceRelayActivity`（透明、无 UI，manifest 默认禁用、仅在空间侧启用） | 空间侧 | 中继入口：接收个人侧经跨 profile intent 送来的回调 Binder，把服务 Binder 回传；或执行"启动某应用 / 添加账号 / 打开 Play"后 `finish()`。这些界面类操作不鉴权（与用户在桌面"工作"页能做的相同；`getLaunchedFromUid` 实测为 −1、referrer 可伪造），特权操作只在服务 Binder 上 |
| `SpaceClient` | 个人侧 | 建立并维护中继通道；对 UI 暴露挂起函数；通道断开自动重建；把结果写入本地记录 |
| `SpaceAccountActivity` | 空间侧 | 调用 `AccountManager.addAccount("com.google", …)`；以及跳转空间内"账号"系统设置 |
| `RuntimeMode`（在 `:vessel-core`） | 两侧 | §3 第 1 点的判定；`:vessel-app` 与各引擎入口共用 |
| `SpaceUpdateReceiver` | 空间侧 | `MY_PACKAGE_REPLACED` 后重新注册中继 filter、启用中继、关闭引擎组件（幂等） |
| `SpaceLabActivity`（仅 debug 构建） | 个人侧 | A 阶段实验入口，由 adb 驱动；release 不含 |
| `SpaceSync` / `SpaceStore`（B） | 个人侧 | 系统空间的本地缓存（`system-space.json` + 行表）与全部操作：观察、握手刷新、放入、Play 安装、隐藏、改名、删除空间；界面只调它 |
| `SpaceSetup`（B） | 个人侧 | 构建系统设置 intent（会话 id + 产品语言）并把结果交给状态机；产品引导界面在 `vessel-app` 的应用库里，`SpaceSetupActivity` 只留给 debug 实验页 |
| `SpaceStrings` / `SpaceDiagnostics`（B） | 两侧 | 系统空间全部中英文案；诊断报告的脱敏段 |

### 4.2 Manifest（合并进 `:vessel-app`）

```xml
<receiver android:name=".SpaceAdminReceiver"
    android:exported="true"
    android:permission="android.permission.BIND_DEVICE_ADMIN">
    <meta-data android:name="android.app.device_admin" android:resource="@xml/space_device_admin" />
    <intent-filter>
        <action android:name="android.app.action.DEVICE_ADMIN_ENABLED" />
        <action android:name="android.app.action.PROFILE_PROVISIONING_COMPLETE" />
    </intent-filter>
</receiver>

<activity android:name=".GetProvisioningModeActivity" android:exported="true"
    android:permission="android.permission.BIND_DEVICE_ADMIN">
    <intent-filter>
        <action android:name="android.app.action.GET_PROVISIONING_MODE" />
        <category android:name="android.intent.category.DEFAULT" />
    </intent-filter>
</activity>

<activity android:name=".AdminPolicyComplianceActivity" android:exported="true"
    android:permission="android.permission.BIND_DEVICE_ADMIN">
    <intent-filter>
        <action android:name="android.app.action.ADMIN_POLICY_COMPLIANCE" />
        <category android:name="android.intent.category.DEFAULT" />
    </intent-filter>
</activity>

<activity android:name=".SpaceRelayActivity" android:exported="true"
    android:theme="@android:style/Theme.Translucent.NoTitleBar" android:excludeFromRecents="true">
    <intent-filter>
        <action android:name="${applicationId}.action.SPACE_RELAY" />
        <category android:name="android.intent.category.DEFAULT" />
    </intent-filter>
</activity>

<service android:name=".SpaceService" android:exported="false" />
```

`res/xml/space_device_admin.xml` 只含空的 `<uses-policies />`：Vessel 不申请任何 device-admin 策略项（不禁相机、不设密码策略、不擦除设备）。profile owner 的能力来自身份本身，与此文件无关；保持为空是对用户的可核验承诺（§11）。**[S08W 修正，API 31–33]** API 34 之前，profile owner 调 `wipeData` 必须在 device-admin 策略里声明 `wipe-data`，否则"删除空间"失败（`No active admin … does not hold MASTER_CLEAR permission`，API 33 实测；API 34/35/36 空策略即可）。因此 `res/xml/` 在 API 31–33 声明 `<wipe-data />`，`res/xml-v34/` 保持空；该调用从工作资料里发起，只删除该资料。平台在创建空间时读取策略列表，已存在的旧空间需重建。测试 `SpaceDeviceAdminPolicyTest` 固定两份文件。**[决策]** 这改变了"空策略"的承诺（仅限 API 31–33），是否保留由维护者定；撤销只需删除 `res/xml-v34/` 并把 `res/xml/` 改回空（单独一次提交）。

`SpaceRelayActivity` 的 exported 面：它只接受 §6 定义的私有 action，且只在带有效会话 Binder 的 intent 下工作；任何无 Binder 或 Binder 接口不匹配的调用立即 `finish()`。

不新增运行时权限。`QUERY_ALL_PACKAGES` 不申请；空间侧列应用用现有 launcher 类 `<queries>` 即可（空间侧只需要看到带 `MAIN/LAUNCHER` 的应用）。

### 4.3 运行模式判定

```kotlin
object RuntimeMode {
    enum class Mode { PERSONAL, SPACE_OWNER, SPACE_FOREIGN }
    fun of(context: Context): Mode {
        val um = context.getSystemService(UserManager::class.java)
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        if (!um.isManagedProfile) return Mode.PERSONAL
        return if (dpm.isProfileOwnerApp(context.packageName)) Mode.SPACE_OWNER else Mode.SPACE_FOREIGN
    }
}
```

`SPACE_FOREIGN`：Vessel 被装进了别人管理的 work profile（公司 MDM 的用户把 Vessel 装进了工作资料）。此时 Vessel 应当像普通应用一样运行引擎（它只是一个被管理的应用），但系统空间功能整体隐藏，设置页说明"此 Vessel 运行在由其他应用管理的工作资料中"。 **[待验证]** 引擎在受管 profile 内的行为（文件路径、通知渠道可能受限制策略影响）：A 阶段没有别人管理的 work profile 可测，未验证。**当前实现**：`SPACE_FOREIGN` 照常运行引擎（保持现有行为）。

## 5. 系统空间生命周期与状态机

### 5.1 状态

```
NOT_SET_UP ──(用户开始设置)──▶ SETTING_UP ──(系统向导完成，收到 PROVISIONING_COMPLETE)──▶ READY
    ▲                               │                                                     │
    │                           (取消/失败)                                              (用户暂停)
    │                               ▼                                                     ▼
    └──────────────────────── NOT_SET_UP                                               PAUSED
                                                                                          │
UNAVAILABLE(reason) ◀── isProvisioningAllowed()=false 且无自己的 profile              (恢复) → READY

READY/PAUSED ──(用户删除空间 / 系统或用户在设置中移除工作资料)──▶ NOT_SET_UP
```

`UNAVAILABLE.reason`：`EXISTING_PROFILE`（已有 work profile，可能是公司 MDM / Island / Shelter）、`MANAGED_DEVICE`（设备受管）、`USER_LIMIT`、`FEATURE_MISSING`（`FEATURE_MANAGED_USERS` 缺失）、`UNKNOWN`。`isProvisioningAllowed()` 只返回布尔，原因由个人侧推断：`UserManager.userProfiles.size`、`PackageManager.hasSystemFeature(FEATURE_MANAGED_USERS)`、**[A 结论]** SDK 37 中 `isDeviceManaged` 与 `deviceOwnerComponentOnAnyUser` 都不是公开 API；实现用 `isOrganizationOwnedDeviceWithManagedProfile`（公开）推断 `MANAGED_DEVICE`，用 `UserManager.userProfiles` 中除自己空间以外的 profile 推断 `EXISTING_PROFILE`。`USER_LIMIT` 没有公开信号（用户数需要特权权限），解释不了的拒绝一律 `UNKNOWN`，不猜。自己的空间用 `CrossProfileApps.targetUserProfiles`（API 35+ 再用 `isManagedProfile(user)` 过滤）发现。

### 5.2 Provisioning 序列

1. 个人侧 `SpaceSetupActivity`：三屏引导 → `isProvisioningAllowed(ACTION_PROVISION_MANAGED_PROFILE)`。
2. 构造 intent：`ACTION_PROVISION_MANAGED_PROFILE` + `EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME`（`SpaceAdminReceiver`）+ `EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE`（`PersistableBundle{sessionId}`）。`startActivityForResult`。写入本地状态 `SETTING_UP{sessionId, startedAt}`。
3. 系统（Android 12+ 上通常由 Device Policy Management Role Holder 接管界面）调用个人侧 `GetProvisioningModeActivity` → 返回 managed-profile 模式。
4. 系统创建 profile、复制安装 Vessel、调用空间侧 `AdminPolicyComplianceActivity`（`RESULT_OK`）与 `SpaceAdminReceiver.onProfileProvisioningComplete`。空间侧：`setProfileName`、`enableSystemApp(admin, "com.android.vending")`、注册中继 filter 并启用中继、关闭引擎组件、隐藏自己的桌面入口、最后 `setProfileEnabled`，在空间侧私有存储写 `space-owner.json`。**[A 结论，Pixel 7 / API 37]** 每一步都成功；Play services 默认存在（26.34.36）；系统另给新 profile 加了默认限制 `no_debugging_features`、`no_bluetooth_sharing`、`no_install_unknown_sources`（执行者记为 Vessel 的 admin）。
5. 个人侧 `onActivityResult`：`RESULT_OK` → 状态置"正在完成"，等空间侧握手成功（或 receiver 完成）再置 `READY` 并拉起收尾页；`RESULT_CANCELED` → `NOT_SET_UP`，显示"已取消，Vessel 空间不受影响"。**[A 结论，Pixel 7 / API 37]** `RESULT_OK` 比 `onProfileProvisioningComplete` 早约 1 s（两次实测 1.06 s / 0.73 s）；这段时间 `isProvisioningAllowed` 已为 false、空间对 `CrossProfileApps` 还不可见，若直接重新推断会误显示"不可用"——S12 状态机必须覆盖这一段。**[B 结论，Pixel 7 / API 37，隔离构建 `0be7af48` 前后]** 产品界面全流程：`RESULT_OK`（空间不可见）→ `FINISHING` →（1.05 s 后空间可见）`READY` → v1 握手 1464 ms（空间侧冷启动）；`system-space.json` 中没有出现过 `UNAVAILABLE`。这次同意页 10 s 内出现，没有角色持有者更新重试。设置时个人侧的语言随 admin extras 传入，空间名按语言为"Vessel 系统空间 / Vessel system space"（两次设置分别验证）。
   **[B 结论，Pixel 5 / API 34，产品界面]** 同意页来自 AOSP `managedprovisioning`（"Let's set up your work profile"），之后是三张说明页（需点 "Next"）；回调顺序与 A 阶段相同：`RESULT_OK`（空间不可见）→ +0.35 s `onProfileProvisioningComplete` → +0.66 s `READY` → v1 握手 670 ms。
6. 收尾页：**添加 Google 账号（推荐）**（经中继让空间侧 `SpaceAccountActivity` 调 `AccountManager.addAccount`）/ 现在添加应用。

**[A 结论，Pixel 7 / API 37]** 系统界面由角色持有者 Android Device Policy（`com.google.android.apps.work.clouddpc`）提供：先尝试经 Play 更新角色持有者（测试网络下失败、每分钟重试，2–4 分钟后退回已装版本），再显示"Let's separate your work apps"同意页，确认后约 3 s 完成；第 3 步的 `GET_PROVISIONING_MODE` 与 `ADMIN_POLICY_COMPLIANCE` 均未被调用。**[S08W，模拟器 API 31/33/34/35/36]** 同意页都来自 AOSP `managedprovisioning`（"Let's set up your work profile"，一页，随后两个状态页、点 Next），没有角色持有者流程；两个 Activity 都未被调用；`RESULT_OK` 先到，`onProfileProvisioningComplete` 晚 1–4 s（模拟器并发负载下，真机 0.3–1 s）；"正在完成"覆盖这段，状态文件里没有出现 `UNAVAILABLE`。三星、小米待验（无设备）；Google 账号添加见 §7（未验证）。

### 5.3 恢复与一致性

- **个人侧丢失记录**（清数据、重装）：启动时枚举 `UserManager.userProfiles`，若存在 managed profile 且中继握手成功并返回"我是 Vessel 空间侧"，状态恢复为 `READY`，应用列表从空间侧重建，名称用应用 label。
- **profile 被用户在系统设置中移除**：中继握手失败且 `userProfiles` 中不再有 managed profile → `NOT_SET_UP`，本地 `space=SYSTEM` 记录标记为"空间已删除"，在应用库显示一次性提示后清理。
- **空间被暂停**（系统快捷开关"暂停工作应用"）：`UserManager.isQuietModeEnabled(userHandle)` 为真 → `PAUSED`，应用库中该空间副本变灰并说明"系统空间已暂停"，点击引导到系统开关（首版不自己调用 `requestQuietModeEnabled`；该 API 只允许默认桌面或特权调用方）。**[A 结论，Pixel 7 / API 37]** 暂停时中继 action 仍解析到系统 forwarder，但请求被静默丢弃（无提示、connect 超时），所以每次走中继前必须先查暂停态。
- **[A 结论，Pixel 7 / API 37]** 个人侧清数据后可恢复（握手 61 ms，列表由空间侧重建）；`wipeData` 与用户在设置中删除工作资料两种情况，profile 都在约 1 s 内消失，个人侧立刻无路由、收到 Binder 死亡通知。
- **Vessel 升级**：两侧同时更新（系统按包多用户安装），AIDL 必须向后兼容一个版本：接口方法只增不改，首次握手交换 `protocolVersion`。

## 6. 中继（跨 profile 通道）

### 6.1 主方案：跨 profile intent 携带 Binder

Android 公开 API 只允许 Activity intent 跨 profile 解析（`DevicePolicyManager.addCrossProfileIntentFilter`，"Only activity intents are supported"），但 `Bundle.putBinder` 可以把一个 `IBinder` 放进 intent extras，Binder 对象在用户之间按 IPC 原生传递。于是：

1. 空间侧 provisioning 完成时：`dpm.addCrossProfileIntentFilter(admin, IntentFilter(ACTION_SPACE_RELAY).apply { addCategory(DEFAULT) }, FLAG_MANAGED_CAN_ACCESS_PARENT)`，让个人侧发出的该 action 能解析到空间侧的 `SpaceRelayActivity`。**[A 结论，修正]** 本稿原写 `FLAG_PARENT_CAN_ACCESS_MANAGED`，方向是反的：AOSP `DevicePolicyManagerService.addCrossProfileIntentFilter` 对该标志以 profile 为源、parent 为目标注册（让空间发出的 intent 由个人侧处理）；个人侧进空间要用 `FLAG_MANAGED_CAN_ACCESS_PARENT`（parent 为源）。实现先清除本包自己的 filter 再注册，并在每次 Vessel 更新后重做。action 带 `applicationId`，验证包与正式包互不应答；`SpaceRelayActivity` 在个人侧保持禁用，个人侧的同名 action 只解析到系统 forwarder。
2. 个人侧 `SpaceClient.connect()`：创建 `ISpaceCallback.Stub`，`Intent(ACTION_SPACE_RELAY).putExtras(Bundle().apply { putBinder(EXTRA_CALLBACK, stub) ; putInt(EXTRA_PROTOCOL, 1) })`，`startActivity`（需 `FLAG_ACTIVITY_NEW_TASK`）。
3. 空间侧 `SpaceRelayActivity.onCreate`：取出回调 Binder，`bindService(SpaceService)` 得到 `ISpaceService` Binder，调用 `callback.onConnected(serviceBinder, protocolVersion)`，立即 `finish()`（透明、无动画、不进最近任务）。
4. 之后个人侧直接持有 `ISpaceService` 代理，双向调用；`linkToDeath` 监听空间侧进程死亡，下次需要时重走 1–3。空间侧 `SpaceService` 在无客户端时可被系统回收，这是预期行为。

这是 Island 公开行为所体现的机制（其源码 Apache-2.0，按 docs/04 §3.1 只可作为设计参考，不得复制）。

**[A 结论，Pixel 7 / API 37]**：(a) `putBinder` 经跨 profile Activity intent 可送达，握手 61–165 ms，冷启动、空间侧进程重建、`onAppsChanged` 回推均成立；(b) 个人侧在前台（含进程冷启动后由前台 Activity 发起）时可用。在空间里启动应用：空间侧 Service 直接 `startActivity` 被 BAL 拦截；空间侧生成 `PendingIntent`、由前台个人侧带 BAL 授权发送可用；个人侧 `LauncherApps.startMainActivity(component, spaceUser)` 可用且不需要中继；经中继 Activity 启动可用（约 77 ms）。从通知启动未测；(c) 冷启动录屏只见 Vessel 自己的启动闪屏，forwarder 与透明 Activity 不可见、无系统提示，可接受。**[S08W]** 模拟器 API 31/33/34/35/36 上握手、应用列表、放入/隐藏、个人侧 `LauncherApps` 启动、个人侧进程冷启动后重连均成立；经中继 Activity 与 `PendingIntent` 的启动未逐版本重做。

**[B 结论，Pixel 7 / API 37]**
- **空间侧进程会被冻结。** 空闲的空间侧进程进入缓存后被系统冻结；对冻结进程的**同步** Binder 调用不会执行，系统直接杀掉它（logcat：`Sync transaction while frozen`），调用方得到 `DeadObjectException`。`SpaceClient` 把它映射为 `gone`，对幂等调用（状态、列表、放入、隐藏、重试 Play）重连一次再执行（实测重连 164–176 ms）。`wipeSpace` 不重试：先用一次可重试的 `protocolVersion()` 唤醒空间侧，再调用删除，并且**只在观察到 profile 消失后**才算成功（实测删除请求到 profile 消失约 0.7 s）。首个实现把删除时的 `gone` 当作成功，实测空间并未删除，已修正。
- **更新后的路由空窗。** 空间侧在 `MY_PACKAGE_REPLACED` 后先 `clearCrossProfileIntentFilters` 再注册，期间个人侧发出的中继 intent 被 forwarder 丢弃（"cannot be forwarded"），表现为 8 s 超时。修正：清除只在设置时做（更新时只重复注册，平台保留一份相同的 filter）；客户端连接超时后再试一次。修正后更新与连接同时发生时握手 295 ms 成功。
- 握手 v1：协议版本 1 双方一致；`linkToDeath` 改为每个 Binder 只注册一次（之前同一 Binder 重复注册，死亡通知记两次）。
- **[B 结论，Pixel 5 / API 34]** 冻结进程上的同步调用被杀、重连重试、删除前唤醒并以观察确认的路径同样出现并通过（删除约 0.8 s 完成）。

### 6.2 备选：`INTERACT_ACROSS_PROFILES`（API 30+）

profile owner 调 `dpm.setCrossProfilePackages(admin, setOf(packageName))`，个人侧用 `CrossProfileApps.canRequestInteractAcrossProfiles()` / `createRequestInteractAcrossProfilesIntent()` 请用户授权一次（系统页"关联的工作应用与个人应用"）。授权后 `CrossProfileApps.startActivity(intent, userHandle)` 可携带 extras 启动自己在另一侧的任意 Activity（不必透明中继），Google 官方 Connected Apps SDK 亦基于此权限做服务级跨 profile 绑定。代价：多一次用户授权、多一个系统页面。若 6.1 的 (b)/(c) 不可接受则切换。 **当前决定**：Pixel 7 与 API 31/33/34/35/36 模拟器均验证 6.1 可用，采用 6.1，无需 Connected Apps SDK。

### 6.3 协议（AIDL，`io.github.jacksonlin_labs.vessel.profile`）

```
interface ISpaceService {
    int protocolVersion();
    SpaceState state();                       // READY / PAUSED、账号数、Play 是否启用、profile 名称
    List<SpaceApp> listApps();                 // 包名、label、版本、是否 Vessel 放入、安装来源(installExisting/play)
    SpaceResult addFromDevice(String pkg);     // installExistingPackage；返回 OK / NOT_INSTALLED_IN_PARENT / BLOCKED / FAILED(msg)
    SpaceResult launch(String pkg);            // 在空间侧 startActivity(getLaunchIntentForPackage)
    SpaceResult remove(String pkg);            // PackageInstaller.uninstall（profile owner 静默）或系统确认
    void requestAddGoogleAccount();            // 拉起 SpaceAccountActivity
    void openAccountSettings();                // 空间内 Settings.ACTION_SYNC_SETTINGS
    void openPlayStore(String pkg);            // 空间内 market://details?id=
    void wipeSpace();                          // dpm.wipeData(0)；调用前个人侧已完成二次确认
}
interface ISpaceCallback {
    void onConnected(IBinder service, int protocolVersion);
    void onAppsChanged();                      // 空间侧监听 PACKAGE_ADDED/REMOVED 后推送
}
```

所有 `SpaceResult` 带机器可读码与可本地化的消息键，不带系统异常文本（诊断里才带）。A 阶段原型用 `Bundle` 返回（`code` + `detail`），并多了实验用的 `launchIntent(pkg): PendingIntent`；`requestAddGoogleAccount` / `openAccountSettings` / `openPlayStore` 由中继 Activity 的 op 实现（它们要前台界面，Service 无法启动）。S14 定稿 v1。

**[B 实现，S14] v1 定稿。** 返回值保留 `Bundle`（`code` + 可选诊断 `detail`），结果加键不必加方法。AIDL 按声明顺序分配事务码，因此 v1 保持 A 阶段 9 个方法的顺序与签名不变（事务码不变），只在末尾追加：

```
ISpaceService v1: protocolVersion, state, listApps, addFromDevice, launch, launchIntent, remove, wipeSpace, addCallback,
                  minProtocolVersion, removeCallback, retryPlay            ← v1 追加；此后只增不改
ISpaceCallback v1: onConnected(IBinder service, int protocolVersion), onAppsChanged
```

- `launch` 保留槽位、固定返回 `unsupported`（Service 启动 Activity 被 BAL 拦截）；启动用个人侧 `LauncherApps.startMainActivity` 或中继 `launch` op。`remove` = 隐藏（§16 第 6 条），不再先试卸载。`state()` 增加 `minProtocol` 与 `restrictions`（空间用户当前生效的用户限制键，用于"关于系统空间"如实列出）。`retryPlay` 对应 §7"Play 启用失败 → 管理页重试"。
- 结果码：`ok / pending / not_installed / not_preinstalled / unsupported / failed`；`SpaceProtocol.messageKey(code)` → `space_result_<code>`，未知码（来自更新的一侧）按 `failed` 显示。
- 版本协商：`SpaceProtocol.VERSION = 1`、`MIN_VERSION = 1`（最多落后一个版本）。个人侧在中继 intent 中带 `protocol` / `protocolMin`；空间侧回 `onConnected(service, VERSION)`；个人侧再取 `minProtocolVersion()`，按 `negotiate(ours, theirs)` 取两边都支持的最高版本，无交集时返回"哪一侧需要更新"。A 阶段原型（版本 0）低于 v1 最小值，判为不兼容。
- 鉴权不变：`callerIsSelf` = 同 app id（uid 对 100000 取模的算术，`sameApp` 有 JVM 测试）且调用方用户在本 profile 组内；不调用隐藏方法。
- 测试：`SpaceProtocolTest`（两个版本号握手的双向一致性、不兼容方向、uid 算术、结果码文本键、**AIDL 方法顺序固定**——改动顺序或删除方法会让测试失败）。

## 7. 空间内操作的实现要点

| 操作 | API | 要点 |
| --- | --- | --- |
| 启用 Play 商店 | `dpm.enableSystemApp(admin, "com.android.vending")` | provisioning 完成时执行；失败不阻断 `READY`，状态里标记 `playEnabled=false` 并在管理页给"重试" |
| 放入已装应用 | ~~`dpm.installExistingPackage(admin, pkg)`~~ → 预装应用用 `dpm.enableSystemApp(admin, pkg)` | **[A 结论，Pixel 7 / API 37]** `installExistingPackage` 抛 `SecurityException`：AOSP 要求设备所有者或**关联**的 profile owner，个人手机上的 work profile 永远不满足（静默安装 `canSilentlyInstallPackage` 同理）。`enableSystemApp` 只校验 profile owner，对**预装应用**成立（YouTube 实测），对用户自装应用抛 `IllegalArgumentException` → `not_preinstalled`。用户自装应用只能在空间内用 Play 安装（见 §16 第 6 条）。实现仍先试 `installExistingPackage`（将来若出现关联场景）。授权判定 `appLicensingVerdict` 未验证 |
| 在空间内用 Play 安装 | `openPlayStore(pkg)` → 空间内 `market://details?id=` | 需要空间内已登录 Google 账号；安装后由 `PACKAGE_ADDED` 回推 |
| 启动副本 | 空间侧 `startActivity(pm.getLaunchIntentForPackage(pkg))` | 由中继触发；桌面"工作"标签页是等价入口 |
| 移除副本 | 空间侧 `PackageInstaller.uninstall(pkg, statusReceiver)`，被拒时对预装应用 `dpm.setApplicationHidden(admin, pkg, true)` | **[A 结论，Pixel 7 / API 37]** 非关联 profile owner 不能静默卸载：`uninstall` 抛 `SecurityException`（需 `REQUEST_DELETE_PACKAGES` + 用户确认，§16 第 6 条）。隐藏成立：空间内消失、`PACKAGE_REMOVED` 回推，数据留到空间删除；再放入时取消隐藏。只影响空间内这一份，主用户不受影响（实测） |
| 添加 Google 账号 | `AccountManager.addAccount("com.google", null, null, null, activity, cb, null)` | 必须在空间侧 Activity 上下文中调用（经中继 op 拉起）；失败码进入诊断。**[A 结论，Pixel 7 / API 37，未验证登录]** Google 的添加账号界面能在空间内打开，但约 10 s 后报无法连接 Google 服务器；推断原因是这台手机靠个人侧按应用 VPN 访问 Google，空间内应用不在其中。需要测试账号与可达网络补测 |
| 删除空间 | 空间侧 `dpm.wipeData(0)` | 不可逆；个人侧在调用前展示将被删除的应用列表并要求输入确认。**[A 结论，Pixel 7 / API 37]** 约 1 s 完成。**[S08W]** 模拟器 API 31–36 应用内删除约 2.4–2.7 s 收敛（API 31–33 需要 §4.2 的 `wipe-data` 声明）；在系统外删除 ≤0.3 s，一次性提示与确认均成立 |
| 暂停 / 恢复 | 首版：引导到系统快捷开关 | `requestQuietModeEnabled` 留给后续 |

**[B 结论，Pixel 7 / API 37，产品界面]** 预装应用一键放入（YouTube：`installExistingPackage` 拒绝 → `enableSystemApp` 成功）；用户自装应用（Firefox）走"在系统空间的 Play 商店打开"，Play 在用户 12 以未登录状态打开，行记为 `pendingPlay`；从应用库/成功页"打开"经个人侧 `LauncherApps.startMainActivity` 在用户 12 启动；副本详情"系统通知设置"经中继 `notifications` op 打开空间内该应用的通知设置（新增 op，接口不变）；"Google 账号 › 添加"打开空间内 Google 添加账号界面（`PreAddAccountActivity` u12），按决定到此为止，不登录；"从系统空间删除"= 隐藏（用户 12 `hidden=true`，用户 0 不变），再放入时取消隐藏；暂停时应用库与管理页显示暂停态、点按给出系统开关说明，且没有发起中继；删除空间与"在系统外删除"（用 `pm remove-user` 模拟，与在系统设置中删除同一收敛路径）均收敛，后者在应用库显示一次性提示、行标为"已随空间删除"、确认后清空。

## 8. 能力判定扩展与空间推荐

### 8.1 新增静态信号（`:vessel-pm`，manifest 级，确定性）

| 信号 | 来源 | 含义 |
| --- | --- | --- |
| `GMS_VERSION_META` | `<meta-data android:name="com.google.android.gms.version">` | 集成 Play services |
| `FIREBASE` | 组件 `com.google.firebase.provider.FirebaseInitProvider`、服务继承/命名含 `FirebaseMessagingService`、`com.google.firebase.iid.*` | Firebase（含 FCM 推送） |
| `GOOGLE_SIGN_IN` | Activity `com.google.android.gms.auth.api.signin.internal.SignInHubActivity`，或 Credential Manager 相关 `com.google.android.gms.auth.api.identity.*` | 用 Google 登录 |
| `PLAY_BILLING` | 权限 `com.android.vending.BILLING` | Play 内购 |
| `MAPS_KEY` | `<meta-data android:name="com.google.android.geo.API_KEY">` | Maps SDK |
| `GOOGLE_APP` | 包名前缀 `com.google.android.` | Google 自家应用 |

`Classification` 增加 `googleDependencies: List<GoogleDependency>` 与 `recommendedSpace: Space`。签名/包名级信号不需要资源表，沿用现有"仅在属性为资源引用时加载资源表"的策略。

**[B 实现，S10]** `:vessel-pm` 的 `GoogleDependencies.of(VPackage)`，只看清单里声明的名字，确定性：
- `GMS_VERSION_META` 按 **meta-data 名字是否存在**判断。Play services 库声明的是 `android:value="@integer/google_play_services_version"`（资源引用），现有 `applicationMetaData` 只保留平台会类型化的值（引用值不在其中，且它是引擎提供给副本的 `ApplicationInfo.metaData`，不改）；因此 `VPackage` 新增 `applicationMetaDataNames`（全部 `<application>` meta-data 名），引擎行为不变。
- `FIREBASE`：任何 `com.google.firebase.*` 组件（含 `FirebaseInitProvider`、`iid.*`、`ComponentDiscoveryService`），或 Service 名含 `FirebaseMessagingService`，或 Service 的 intent-filter 有 `com.google.firebase.MESSAGING_EVENT`（应用自己的子类名字是应用的，action 是 Firebase 的）。
- `GOOGLE_SIGN_IN`：`SignInHubActivity`、`com.google.android.gms.auth.api.identity.*`，以及 Credential Manager 的 Play services 实现 `androidx.credentials.playservices.*`。
- `MAPS_KEY`：`com.google.android.geo.API_KEY`，以及旧名 `com.google.android.maps.v2.API_KEY`。
- `PLAY_BILLING`、`GOOGLE_APP` 同上表。
- `Classification.recommendedSpace`：把该应用当作"手机已装、系统空间里还没有"时的预选；添加流程用 `SpacePlacement` 结合来源与空间状态细化。两字段都不改变 Vessel 空间的判定（`verdict`）。
- 测试：`GoogleDependenciesTest` 用 ARSCLib 生成真实二进制清单，覆盖每个信号（含引用值的 `gms.version`）、相似名不误判、组合顺序稳定、判定不变。

### 8.2 "已知会检测虚拟环境"数据文件

`vessel-app/src/main/assets/known-detectors.json`：

```json
{ "version": 1, "updated": "2026-10-25",
  "packages": [ { "pkg": "com.example.bank", "reason": "RASP", "source": "首轮实测 2026-11", "sinceVersion": null } ] }
```

由第一轮目标应用实测产出与维护；`GuestLibrary.classify(..., knownToDetect)` 的布尔参数改为由该文件查得。文件为空时行为与现在一致。

**[B 实现，S11]** `:vessel-pm` 的 `KnownDetectors.parse(text)`（用已有依赖 ARSCLib 自带的 JSON 解析，不新增依赖）；`sinceVersion` 为空 = 所有版本，否则版本码 ≥ 该值才算。读不了的文件（格式错误、未知 `version`、缺 `packages`）按空列表处理并在 `error` 中说明原因——与没有这个文件时的行为一致；缺包名或理由的条目跳过并计数。`GuestLibrary` 首次使用时从 asset 读一次，`classify` 与应用库列表都由它查得（`CapabilityActivity` 的测试 extra 仍可强制置位）。随 APK 发布的文件**为空**：条目只来自实测，本阶段没有实测数据，不预填。测试：`KnownDetectorsTest`（发布文件可读且为空、空列表判定不变、样例条目给出提示与系统空间推荐、`sinceVersion`、坏文件）。

### 8.3 推荐规则（确定性，输出一行理由键）

| 条件（按序匹配） | 可选空间 | 预选 | 理由键 |
| --- | --- | --- | --- |
| 来源是 APK 文件 / `.apks` / `.xapk`（非手机已装） | 仅 Vessel | Vessel | `reason_file_source` |
| 声明 `REQUIRE_SECURE_ENV` | 仅系统 | 系统 | `reason_secure_env` |
| 系统空间内该包已存在 | 仅 Vessel | Vessel | `reason_system_has_one` |
| `GOOGLE_APP` | 两者 | 系统 | `reason_google_app` |
| `GOOGLE_SIGN_IN` / `PLAY_BILLING` / `MAPS_KEY` / `FIREBASE` / `GMS_VERSION_META` 任一 | 两者 | 系统 | `reason_needs_google` |
| 已知会检测 | 两者 | 系统 | `reason_detects` |
| 其他 | 两者 | Vessel | `reason_default` |

**[A 结论影响]** 因 §7"放入已装应用"只对预装应用成立，"可选空间"须再加一条：来源是手机已装、但不是预装应用 → 系统空间选项改为"在系统空间的 Play 商店安装"（空间内需已登录 Google）。§16 第 6 条已定为此方案，S10 按此实现。

系统空间处于 `NOT_SET_UP` / `UNAVAILABLE` / `PAUSED` 时，该选项保留但置灰并附状态说明与动作（去设置 / 不可用原因 / 去恢复）。Vessel 空间的既有拒绝（32 位、16 KB、split 不完整）只影响 Vessel 选项；系统空间不受这些限制（它是真实安装）。

**[B 实现，S10]** `:vessel-pm` 的 `SpacePlacement.decide(PlacementInput)`，按上表顺序首条命中，输出 `Placement(options, preselected, reason, systemRoute)`：
- `systemRoute`：已在空间 → `ALREADY_IN_SPACE`；个人侧 `ApplicationInfo.flags` 含 `FLAG_SYSTEM` 或 `FLAG_UPDATED_SYSTEM_APP` → `ENABLE_PREINSTALLED`（一键放入）；否则 `PLAY_IN_SPACE`（在系统空间的 Play 商店安装，需空间内登录 Google）。
- 在"已知会检测"与"其他"之间加一行：Vessel 空间判定为 REFUSED（32 位、16 KB、split 不完整等）→ 两者、预选系统、理由键 `reason_vessel_cannot_run`。这是本节最后一段"拒绝只影响 Vessel 选项"的确定性落地，不改变其他行的顺序。
- `REQUIRE_SECURE_ENV` 行先于"系统空间已有"行（表序）；此时 `systemRoute = ALREADY_IN_SPACE`，界面说明"系统空间里已有这个应用"。
- 置灰与动作由界面根据 `SpaceStatus` 决定，不改变推荐结果。
- 测试：`SpacePlacementTest` 覆盖每一行、行间顺序、预装判定（含更新过的预装应用）与理由键。

## 9. 数据模型

个人侧现有副本记录表（`:vessel-core` 服务端表，按行文本、原子替换）增加一列 `space`（`VESSEL` | `SYSTEM`），旧行默认 `VESSEL`，兼容现有 7/9/10 列读取逻辑。`SYSTEM` 行只含：`space, packageName, displayName, addedAt, source(installExisting|play|external), lastKnownState, lastSeenAt`；没有实例目录、vuid、进程槽。

系统空间自身状态保存在个人侧 `files/system-space.json`：`{state, sessionId, profileUserSerial, protocolVersion, playEnabled, accountCount, lastHandshakeAt, unavailableReason}`。`profileUserSerial` 用 `UserManager.getSerialNumberForUser` 取得，用于区分"我们创建的 profile"与"别的 profile"。

空间侧只保存 `files/space-owner.json`：`{sessionId, readyAt, playEnabledAt}`。

**[B 实现，S12]**
- **`space` 列与系统空间行。** 引擎的记录表由 `:core` 的 `PackageTable`（`:vessel-server`）只按引擎记录整表重写，非引擎行会被丢弃；按 §14 不改引擎，因此 `SYSTEM` 行存放在个人侧自己的 `files/system-space-apps.tsv`（整表原子替换：临时文件 + sync + rename），引擎表不变。行格式以 `space` 列开头：`system \t 包名 \t 用户命名 \t 应用 label \t addedAt \t source \t lastKnownState \t lastSeenAt`。`RecordSpace.of(line)`：首列为 `system` → SYSTEM；其余（引擎写过的 7/9/10/16 列行，首列是数字 vuid）→ VESSEL。系统空间行对引擎的 `GuestRecord.fromLine` 是无效行（不会被误读）。相对上文：多一列 `label`（空间不可达时应用库仍能显示名称）；`source` 取 `preinstalled | play | external`（`installExisting` 在个人设备上不可达，§7）；`lastKnownState` 取 `present | pendingPlay | spaceRemoved`。
- **以空间为准重建。** `SystemRecords.reconcile`：显示 Vessel 放入的、用户在空间里自装的、已有记录的；空间自带的系统应用（Play 商店、设置）不算副本；列表里消失的行删除，正在等 Play 安装的保留；用户命名与添加时间保留。
- **状态机。** `SpaceStatus` / `SpaceStateMachine.reduce`（纯函数）：`NOT_SET_UP → SETTING_UP → FINISHING → READY ⇄ PAUSED`，另有 `UNAVAILABLE(reason)`。`FINISHING` 即"正在完成"：`RESULT_OK` 后进入，**空间可见或握手成功**才到 `READY`；在 2 分钟宽限内，"不可用 / 未设置"信号与 `no_route` 都不改变状态（A 阶段实测这段为 0.3–1.06 s）。`SETTING_UP` 期间忽略系统信号（系统向导说了算），10 分钟无结果视为放弃（A 阶段含重试最长约 4.5 分钟）。可见的 profile 走中继却 `no_route`（宽限外）→ `UNAVAILABLE(EXISTING_PROFILE)`（别人管理的工作资料里装了 Vessel），同一 profile 保持此状态直到握手成功。`READY/PAUSED` 时空间消失 → `NOT_SET_UP/UNAVAILABLE` 并置一次性"空间已删除"提示，系统空间行标为 `spaceRemoved`；用户在 Vessel 里删除空间（`Wiped`）不置提示。取消设置置一次性"已取消"提示。个人侧丢失记录时，空间可见即恢复为 `READY`（暂停中则 `PAUSED`），随后由握手确认。
- **文件。** `system-space.json` 字段：`state, since, sessionId, profileUserSerial, protocolVersion, playEnabled, accountCount, lastHandshakeAt, unavailableReason, lastRelayError, setupCanceled, removedNotice`；读得懂 A 阶段的 `{state, updatedAt, sessionId}`；读不了的按 `NOT_SET_UP`，下一次观察系统即纠正。JSON 编解码是模块内的小型扁平 JSON（平台 `org.json` 在 JVM 测试中是桩），不新增依赖。
- 测试：`SystemRecordsTest`（旧行各宽度仍为 VESSEL 且引擎照常读取、系统行往返、坏行跳过、重建规则）、`SpaceStateMachineTest`（全部转移，含"正在完成"宽限、`UNAVAILABLE` 各原因、暂停/恢复、外部删除、记录丢失恢复、他人 profile、状态文件往返与 A 阶段格式）。

## 10. 界面

屏幕与状态如下。

| 位置 | 改动 |
| --- | --- |
| 添加流程 · 检查结果页（现有 F05） | 新增「放在哪里」卡片：两选项、预选、一行理由、不可用说明与动作；系统空间选项选中时隐藏 Vessel 专属字段（副本颜色角标） |
| 添加流程 · 执行 | 系统空间路径：中继 `addFromDevice` → 等待 `onAppsChanged` 或超时 → 写记录 → 成功页（含"桌面的工作一栏也能找到它"） |
| 应用库 | 角标（V / 公文包）、筛选项"系统空间"、暂停态灰显、空间已删除的一次性提示 |
| 副本详情（系统空间） | 打开 / Google 账号 / 系统通知设置 / 在 Play 中查看 / 删除；无结束运行、清缓存、重置 |
| 管理 | 新增「系统空间」页：状态、账号、应用、暂停（跳系统开关）、删除空间（二次确认 + 列表 + 输入确认） |
| 新增 | `SpaceSetupActivity` 三屏 + 收尾页 + 不可用说明页 |
| 诊断 | 新增段：空间状态、握手结果、最近中继错误、`installExistingPackage` 返回、账号添加错误码；默认脱敏 |
| 字符串 | 中英各约 40 条；禁词检查：DPC / profile owner / managed profile / provisioning 不得出现在 `strings` 中（加一个 JVM 测试扫描）。**[B 实现，S21]** `SpaceStrings`（`:vessel-profile`）按键存放全部系统空间文案，中英各 100 余条；`vessel-app` 经 `L.space(key)`、`vessel-profile` 经 `SpaceText.t(key)` 取用，语言跟随产品设置（`L.init` 把设置传给 `SpaceText`；空间侧名称用设置时由个人侧放进 admin extras 的语言）。`UserTextTest` 扫描 `vessel-app`/`vessel-profile` 全部 `L.text/L.space/SpaceText.t` 调用的字面量、`vessel-pm` 的全部散文字面量（其英文拒绝/限制原文会直接显示）与 `strings.xml`；"工作资料 / work profile"只允许出现在说明系统叫法的几条里。扫描发现并修正了一处既有文案：`InstallPolicy` 的"Device admin / DPC"改为"Device admin"（中文界面不受影响） |

无障碍、200% 字号、窄屏、深色、返回/旋转/进程回收的验收标准沿用 R06。**[B 结论，Pixel 7 / API 37]** R06 在英文 200%/320dp/深色、中文 200%/320dp、中文 200%/深色下检查系统空间全部页面与既有页面（新增 `SystemSpaceUiDeviceTest`，复用抽出的 `LayoutAudit`，并只在本测试启用"窄栏断词"检查）：修正后 0 项。修正内容：「放在哪里」的动作按钮移到选项文字下方；列表行在窄屏（宽度/字号 < 330）时右侧取值改为第二行；应用库筛选为图标按钮、窄屏时与排序另起一行；版本号可在 `.`、`_`、`-` 后换行；诊断预览为横向滚动的代码块；应用名中的不换行空格换成普通空格。生命周期（进程死亡、"不保留活动"）用新驱动检查系统空间引导页、添加检查页的空间选择与名称、系统空间副本详情、管理页，全部恢复。TalkBack：系统空间控件的名称、标题、单选语义通过；这台手机上应用请求的焦点移动不生效（基线同样），焦点位置未作结论。

**[B 实现，S15–S20]** 界面都在 `vessel-app` 的应用库（`LibraryActivity`）里实现，复用产品 UI 组件：
- 添加页新增"手机自带的应用"一栏（以前的列表排除了预装应用，一键放入因此无从选择）；只在这台手机可能有系统空间时显示。检查结果页的「放在哪里」卡片两选项单选（TalkBack 读作单选按钮及状态），预选项带理由，系统空间不可用时置灰并附动作（去设置 / 去恢复 / 原因）；选系统空间时隐藏 Vessel 空间的判定卡、2 个副本上限提示，保留命名；"去设置"走完引导后回到这一页并选好系统空间。系统空间路径不复制安装包：检查时暂存的文件随会话丢弃。
- 应用库：系统空间副本与 Vessel 副本同一网格；图标用 `LauncherApps` 给出的系统角标图标（与系统一致），拿不到时用 Vessel 的公文包角标；"显示：全部 / Vessel 空间 / 系统空间"筛选；暂停态灰显；等待 Play 安装态；空间不可达时注明"上次已知状态"；空间在系统外删除后的一次性提示。
- 设置 →「系统空间」管理页、副本详情、三屏引导 + 正在完成 + 就绪页 + 不可用页、删除空间（列出副本 + 输入"删除 / DELETE"后按钮才可用）。
- 诊断：报告新增 `systemSpace` 段（`SpaceDiagnostics`，只有状态、版本、计数和固定机器码；不含包名、名称、会话或用户 id；任何非机器码的错误文本归为 `other`），诊断页的操作记录增加系统空间各操作及其结果码文本。

## 11. 安全、隐私与政策

- **profile owner 的权力与自我约束。** 作为 profile owner，Vessel 在空间内技术上可以：安装/卸载/隐藏应用、设置用户限制、读取应用列表、擦除 profile。Vessel 承诺只使用 §7 列出的操作，`space_device_admin.xml` 为空策略；不额外设置任何 `UserManager` 限制（系统在创建工作资料时自带的默认限制——实测 `no_debugging_features`、`no_bluetooth_sharing`、`no_install_unknown_sources`，**[B 结论，Pixel 7 / API 37]** 空间用户自己读取到的生效限制另有 `no_wallpaper`；API 34（Pixel 5）上没有 `no_debugging_features`——保持不动，并在"关于系统空间"中按空间侧实时读取的列表如实列出）；不读取、不触碰空间内应用的数据。此承诺写入 docs/04 §1 与设置页"关于系统空间"。**[S08W]** 例外：API 31–33 为让"删除空间"可用，`space_device_admin.xml` 只声明 `wipe-data`（§4.2）；API 34 起仍为空。模拟器上 API 31/33/35 的新空间也没有 `no_debugging_features`，API 36 起有。
- **隔离边界的诚实表述。** 系统空间是 Android 用户级隔离，比 Vessel 空间强得多；但 Vessel 作为管理者对空间内应用有管理权，用户须知。不把系统空间宣传为"保险箱"。
- **Play 政策归类。** 系统空间部分属于 Google 明确排除在"设备端容器"之外的 work profile 应用；Vessel 空间部分仍是容器，`REQUIRE_SECURE_ENV` 的拒绝只在 Vessel 空间执行，系统空间不检查该标志（它不是容器，且用户是在系统里真实安装）。Play 对设备管理类组件的额外审核要求：**[A 结论，公开资料]** Island 于 2023-08 被 Play 下架，维护者说明原因是不允许使用 `REQUEST_INSTALL_PACKAGES`（克隆非 Play 安装的应用所必需），此后 Play 版为功能受限变体、GitHub 版为完整版，另发 Extension Pack 补回受限功能（https://github.com/oasisfeng/island/issues/432 、https://github.com/oasisfeng/island/releases ）。没有找到以设备管理身份本身为由的限制。Vessel 当前不申请该权限；是否申请见 §16 第 6 条。
- **零 hidden API。** 模块内不允许反射与 `vessel-compat` 以外的任何隐藏 API；反射边界门禁对 `:vessel-profile` 启用且期望为零（A 阶段实测零命中）。调用方鉴权用公开的 `Binder.getCallingUserHandle()` 与 uid 的"用户号 × 100000 + app id"布局做算术（SDK 不公开 `UserHandle.getAppId`），不调用隐藏方法。
- **数据。** 个人侧只保存包名、用户命名与状态；不采集账号信息；诊断默认脱敏账号名。
- **clean-room。** Island（Apache-2.0）、Shelter（GPL-3，**不得**作为参考阅读其代码）、AOSP TestDPC（Apache-2.0）可作为行为参考；所有源文件带溯源头；`PROVENANCE.md` 增加本模块条目，说明只参考了 AOSP 文档与 Apache-2.0 项目的公开行为。

## 12. 兼容性

| 维度 | 要求 / 已知 |
| --- | --- |
| Android 版本 | 12–17（API 31–37），与宿主一致；所需 API 最高 30 |
| 系统镜像 | 模拟器必须用 Google APIs（含 Play）镜像；AOSP 镜像无 Play 商店与 GMS，不能验证账号与推送。已用 API 31/33/34/35/36 的 `google_apis_playstore` x86_64 镜像完成模拟器矩阵 |
| Pixel | A 阶段主设备（现有 Pixel 7，Android 17，无现存 work profile 与 device admin）；API 37 的全部结论先在它上面落地 |
| 三星 | Knox：Secure Folder 与 work profile 共存情况、provisioning 中 Knox 属性错误（Island #672）**[待验证]**：A 阶段无设备， |
| 小米 / OPPO / vivo | 厂商"应用双开"自身基于 managed profile，是否占用唯一 work profile 名额 **[待验证]**：A 阶段无设备，；桌面对工作应用的呈现方式 |
| 网络 | **[A 结论，Pixel 7]** 个人侧 VPN（尤其按应用的代理）不覆盖空间内应用；在需要代理才能访问 Google 的网络里，空间内的 Play 与账号登录不可用，除非在空间内也配置代理。设置向导里"更新角色持有者"一步也会因此反复重试 2–4 分钟。需写入 FAQ。**[A 结论，Pixel 5 / API 34]** 已定位：Clash Meta 的 VPN 只覆盖用户 0（`dumpsys connectivity` 中 VPN 网络 `Uids: <{0-99999}>`），工作资料是另一个用户，流量直接走 Wi-Fi；Clash 的混合端口 `7890` 监听所有地址。把 Wi-Fi 手动代理设为 `127.0.0.1:7890` 后，空间内网络可用（未登录账号）。HTTP 代理不覆盖 FCM 直连（5228），完整方案是在空间内也运行一个代理客户端（从空间 Play 安装） |
| 已有 work profile | 公司 MDM、Island、Shelter 用户：`UNAVAILABLE(EXISTING_PROFILE)`，Vessel 空间不受影响 |
| 第三方桌面 | 工作标签页呈现不一；Vessel 中继启动是统一入口 |
| 平板 / 折叠屏 | 与宿主一致，B 阶段纳入版面检查 |

## 13. 测试与验收

- **JVM（`:vessel-pm`、`:vessel-profile`、`:vessel-app`）**：Google 依赖识别（用 ARSCLib 生成含上述 meta-data / 组件 / 权限的二进制清单，沿用 `RequireSecureEnvTest` 的样本构造方式）；推荐规则全表；记录表 `space` 列的读写与旧行兼容；`system-space.json` 状态机转移；字符串禁词扫描。
- **设备（手动协议，脚本辅助，维护者保留验证记录（不属于本仓库））**：provisioning 全流程计时与截图；Play 启用；`installExistingPackage` 一个用 Google 登录的应用；账号添加（**不在报告中记录账号名**）；登录成功、收到一条推送；中继启动、`onAppsChanged`；卸载；暂停与恢复；`wipeData`；Vessel 清数据后恢复；profile 被系统设置删除后的收敛。每一步记录 Android 版本、机型、结果、耗时、失败日志。
- **不自动化的部分**：系统 provisioning 向导与 Google 登录界面不可用 instrumented 自动化驱动；用脚本记录 `adb shell pm list users`、`dumpsys device_policy`、`dumpsys account` 的脱敏输出作为证据。**[A 结论]** 平台给新空间默认 `no_debugging_features`，shell 不能访问空间用户（`pm --user`、`am instrument --user` 被拒），空间侧 instrumented 断言跑不起来；用 `run-as <appId> --user <n>`、`dumpsys package`、`dumpsys activity processes` 代替。**[B 结论，Pixel 5 / API 34]** API 34 的新空间**没有** `no_debugging_features`（生效限制只有 `no_bluetooth_sharing`、`no_install_unknown_sources`、`no_wallpaper`），shell 可以访问空间用户：`pm install-existing --user <n>` 安装测试包后 `am instrument --user <n>` 运行空间侧断言，`SystemSpaceModeTest` 的空间侧用例通过。**[S08W 结论]** API 31、33、34、35 的新空间都没有 `no_debugging_features`，shell 可访问空间用户，空间侧 `SystemSpaceModeTest` 在这四个版本上通过（`OK (2 tests)`）；**API 36 起默认加上**（与 API 37 真机一致），API 36/37 上空间侧 instrumented 不可运行。是否在 debug 构建中由空间侧解除该限制以便测试，见 §16 第 7 条。
- **回归**：Vessel 空间的全部既有套件必须在个人侧继续通过；空间侧模式下引擎组件不启动（新增一个空间侧 instrumented 断言：`:core` 未运行、无副本进程槽被占）。
- **验收门槛**：见实施计划的 S 任务表。

## 14. 工程约束

- 每个源文件带溯源头；`PROVENANCE.md` 新增模块条目。
- 不改动 `vessel-client/server/hook/native` 的行为；`RuntimeMode` 短路是唯一允许触碰引擎入口的改动，且必须有测试证明个人侧行为不变。
- 不新增依赖；若 6.2 备选需要 Google Connected Apps SDK，须先过 docs/04 §3.2 的许可审计并 **[决策]**。
- Kotlin / Gradle / AGP 版本以仓库锁定为准。

## 15. A 阶段必须回答的问题（全部 [待验证] 项的清单）

结论以 Pixel 7 / Android 17（API 37）真机为准，2026-10-25；逐项验证记录由维护者保留（不属于本仓库）。

1. API 31–37 + Pixel 7 上 provisioning 全流程是否可完成；`RESULT_OK`、`ADMIN_POLICY_COMPLIANCE`、`onProfileProvisioningComplete` 的顺序与时序。→ **Pixel 7（API 37）：可完成**（两次）；`RESULT_OK` 先到，`onProfileProvisioningComplete` 晚约 1 s，`ADMIN_POLICY_COMPLIANCE` 与 `GET_PROVISIONING_MODE` 未调用。**Pixel 5（API 34）：可完成**，全程 23 s（有代理，无角色持有者重试），顺序相同（晚 0.34 s），两个 Activity 同样未调用，收尾各步成功。**模拟器 API 31/33/34/35/36（S08W）：均可完成**，同意页来自 AOSP `managedprovisioning`，顺序相同（`RESULT_OK` 先到，`onProfileProvisioningComplete` 晚 1–4 s），两个 Activity 都未被调用，收尾各步成功。
2. `enableSystemApp(vending)` 后 Play 商店是否可用；GMS 在空间内是否默认存在。→ **Pixel 7：是**（Play 打开到登录页；Play services 默认存在）。登录后可用性随第 3 条。
3. `installExistingPackage` 对一个用 Google 登录的应用是否成功；该副本能否完成 Google 登录；能否收到一条推送；`appLicensingVerdict` 实际为何。→ **`installExistingPackage` 不可用**（非关联 profile owner）；预装应用经 `enableSystemApp` 可放入。登录、推送、授权判定**未验证**：缺测试账号；网络原因已在 Pixel 5 上定位并解决（§12 网络行）。需要使用测试账号补充验证。
4. 跨 profile intent 携带 Binder 的中继在各版本是否可用；从前台 / 从快捷方式冷启动两种情形；透明 Activity 的视觉代价。→ **Pixel 7：可用**（修正 filter 方向后），前台与冷启动均成立，视觉代价可接受。**模拟器 API 31/33/34/35/36（S08W）：可用**（握手、冷启动后重连、更新后首次连接均成立，见 §6.1 [S08W]）。
5. `wipeData(0)` 后个人侧收敛；用户在系统设置中删除工作资料后个人侧收敛。→ **Pixel 7：两者均约 1 s 收敛**；个人侧清数据后也能恢复。
6. 三星（含 Secure Folder 开启时）、小米或 OPPO 各一台：`isProvisioningAllowed`、provisioning、Google 账号添加。→ **未验证**：无设备。
7. Island Play 受限版与 GitHub 完整版的功能差异与原因（公开发布说明）。→ **已查**：Play 版因不允许 `REQUEST_INSTALL_PACKAGES` 而受限（无法克隆非 Play 安装的应用），见 §11。
8. 空间侧模式下，引擎的哪些组件仍被系统拉起，短路是否完整。→ **Pixel 7**：`:core` 的广播接收器会被系统拉起；加上空间侧组件禁用后，空间里只剩主进程。`BOOT_COMPLETED` 未重启实测。**模拟器 API 31–36（S08W）**：更新后空间里只有主进程；设置完成后偶有一个 `:core` 残留（见 §3 第 1 点）。

## 16. 当前决定与开放事项

1. 对外术语为 Vessel 空间、系统空间、副本。
2. 使用 §6.1 的跨 profile intent + Binder 中继。
3. 当前在 Play 之外发布（[04 §4](04-security-compliance-licensing.zh.md)）；是否提供受限的 Play 版本尚待评估。
4. `SPACE_FOREIGN` 模式照常运行引擎，隐藏系统空间功能。
5. 空间侧隐藏自己的桌面入口；通过个人侧中继管理应用，添加账号使用空间侧系统界面。实测系统未补出图标。
6. 预装应用一键放入（`enableSystemApp`），其他应用引导到空间内 Play 安装；移除用隐藏；不申请 `REQUEST_INSTALL_PACKAGES` 或 `REQUEST_DELETE_PACKAGES`。侧载版是否支持系统确认安装与卸载仍待评估；安装需解除空间默认的 `no_install_unknown_sources` 限制。
7. 空间侧 instrumented 测试在 API 35 及以下可直接运行，API 36、37 需要解除默认 `no_debugging_features` 限制。是否在 Debug 构建中解除仍待评估。
