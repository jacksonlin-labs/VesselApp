# Vessel

[English](README.md) · **简体中文**

[![许可证：Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)
![Android 12–17](https://img.shields.io/badge/Android-12%E2%80%9317%20(API%2031%E2%80%9337)-3ddc84.svg)
![ABIs](https://img.shields.io/badge/ABI-arm64--v8a%20%7C%20x86__64-lightgrey.svg)

Vessel 是一个采用 clean-room 方式独立编写、无需 root 的 Android 应用虚拟化引擎，以及基于该引擎构建的应用。一个普通 APK 就能把其他 APK 安装到自己的私有空间中，并在自身进程内运行它们，例如创建同一应用的第二个副本、使用不想直接安装在手机上的应用，或让某个应用使用与手机其他应用不同的网络出口。Vessel 不修改系统，无需 root 或系统签名，采用 Apache-2.0 许可证。

Vessel 从零编写，不含 VirtualApp 或其 GPL 衍生项目的任何代码。每个源文件都有溯源头部，构建时会拒绝缺少该头部的文件。见 [PROVENANCE.md](PROVENANCE.md)。

> **当前状态：** v0.3.0（versionCode 300）。支持 Android 12–17（API 31–37）的 64 位设备。各 API 级别的测试矩阵、已知局限和待解决的工程问题见 [docs/11](docs/11-status-and-compatibility.zh.md)。

## 目录

- [主要功能](#主要功能)
- [功能边界](#功能边界)
- [安装](#安装)
- [使用方法](#使用方法)
- [兼容性](#兼容性)
- [从源码构建](#从源码构建)
- [测试](#测试)
- [项目结构](#项目结构)
- [文档](#文档)
- [贡献](#贡献)
- [许可证](#许可证)

## 主要功能

Vessel 提供两种空间，统一显示在同一个应用库中，并提供可选的按副本网络设置。

**Vessel 空间（进程内引擎）。** 应用在 Vessel 自身的进程中运行，共用其 Linux UID。Vessel 接管应用与系统服务的交互（Activity、Service、广播接收器、内容提供者、Job、通知和原生文件访问），使应用能像已安装到系统中一样运行。
- 支持从单个 `.apk` 文件、基础 APK 及其拆分 APK，或 App Bundle 归档文件（bundletool 的 `.apks`、`.xapk`）安装，也支持**复制**已安装的应用，包括应用商店安装的拆分 APK。
- 同一应用最多可运行两个独立副本（例如分别登录两个账号），各自拥有独立的数据、WebView 存储和通知。每个副本在独立的任务中运行，并在最近任务列表中单独显示。
- 支持通过新版 APK 更新副本，只接受经验证的签名者完全一致的 APK。
- 支持为每个副本创建桌面快捷方式，并导出已脱敏的诊断文件（不含应用数据），用于报告问题。

**系统空间（工作资料）。** 对于需要进程内引擎无法提供的功能（如 Google 登录、FCM 推送、Play 内购、Play Integrity 或 `REQUIRE_SECURE_ENV`）的应用，Vessel 可以创建 Android 工作资料，并担任其资料所有者（profile owner）。这里的应用真正安装在工作资料中，拥有独立的 UID 和工作资料内独立的 Google Play 服务，系统会为这些应用加上工作资料的公文包标记。Vessel 根据每个应用的清单推荐合适的空间，并说明理由。技术设计见 [docs/09](docs/09-system-space.zh.md)。

**网络隔离（可选）。** Vessel 空间内的每个副本可以使用自己的网络出口，可以是运行在 Vessel 内的出口应用（例如 Clash Meta），也可以是你填写的 SOCKS5/HTTP 类型的出口地址。手机其余部分不受影响，系统中不会出现 VPN 或 tun 接口，也无需全局网络设置。如果出口不可用，连接会失败，不会自动回退到直连。**测试出口**显示出口的公网 IP 地址和地区。Vessel 不提供服务器、订阅或规则，网络出口始终由你自行提供。技术设计和局限见 [docs/10](docs/10-network-space.zh.md)。

**如实展示能力判定。** 在安装前，Vessel 会展示对应用的判定结果：
- *可以添加*。
- *可以添加，N 项功能用不了*，列出具体无法使用的功能（桌面小组件、输入法、部分前台服务类型、Google 登录或 Integrity 等）。
- *这个应用无法添加*，并说明原因，例如声明了 `REQUIRE_SECURE_ENV`、应用仅含 32 位原生代码而设备仅支持 64 位，或应用的原生代码按 4 KB 对齐而设备内存页大小为 16 KB。被拒绝的应用无法安装到 Vessel 空间。

应用界面支持英文和简体中文，跟随系统的浅色或深色主题，并提供可选的使用提示。

## 功能边界

- **不提供安全沙箱。** Vessel 空间内的应用与 Vessel 自身及其他副本共用同一个 Linux UID。请将其用于多账号和兼容性需求。它无法隔离不可信的应用。见 [docs/04 §1](docs/04-security-compliance-licensing.zh.md)。
- **不隐藏虚拟环境。** Vessel 不尝试向检测虚拟环境的应用（如银行应用、带反作弊机制的应用或采用 RASP 保护的应用）隐藏自身，不清除 `/proc` 或调用栈中的相关痕迹，并遵守 `REQUIRE_SECURE_ENV`。内置自检会确认虚拟环境仍可被检测到。
- **权限共享。** Vessel 代表其内部的应用持有一组常见的运行时权限（相机、麦克风、位置、通讯录、日历、媒体、蓝牙等）。授予 Vessel 的权限也会授予其空间内的所有应用。Vessel 不申请短信、通话记录、后台位置、所有文件访问、悬浮窗或安装应用包的权限。如果应用请求这些权限，能力判定会明确列出。
- **不通过 Google Play 分发。** 加载用户提供的代码与 Play 的动态代码加载政策冲突，因此 Vessel 以签名 APK 的形式分发。见 [docs/04 §4](docs/04-security-compliance-licensing.zh.md)。

## 安装

1. 从 [Releases](https://github.com/jacksonlin-labs/VesselApp/releases) 下载 `vessel-app-<version>.apk`。
2. 如有需要，可以核验签名证书：

   ```bash
   apksigner verify --print-certs vessel-app-0.3.0.apk
   ```

   证书的 SHA-256 摘要应为：

   ```
   95:4A:A7:AD:D5:69:9B:4E:F5:47:31:06:E9:D6:E7:79:D2:A7:87:0D:10:28:DE:3C:73:9E:7F:8E:B9:A0:11:4F
   ```

3. 安装 APK，例如运行 `adb install vessel-app-0.3.0.apk`，或在手机上打开该文件。

设备要求为 Android 12 或更新版本的 64 位设备（arm64-v8a 或 x86_64）。使用系统空间还要求设备允许创建工作资料，部分由公司管理的手机及部分 ROM 不支持此功能。

> 未使用上述发布密钥签名的版本（例如自行构建的 debug 版本）无法直接更新为使用上述发布密钥签名的版本，需要先卸载。卸载 Vessel 会删除 Vessel 空间内的所有应用及其数据。

## 使用方法

1. 打开 **Vessel**。应用库会显示两个空间中的副本。首次启动时会有简短的引导，介绍两种空间。
2. 点击**添加应用**，选择手机上已安装的应用，或选择**从安装包文件添加**，通过系统文件选择器选取 `.apk` 文件、一组拆分 APK 或 `.apks`/`.xapk` 归档文件。
3. 查看能力判定，选择空间（Vessel 会推荐合适的空间并说明理由），然后确认。**再创建一个副本**可在 Vessel 空间中添加第二个独立副本。
4. 点击副本即可打开。**副本详情**会再次展示能力判定，可将副本添加到桌面，也可以通过**删除副本**移除其代码和数据。
5. 要使用系统空间，选择**设置系统空间**（约需 2 分钟）。Android 会显示系统的工作资料设置界面。通过**放入系统空间**添加的应用会真正安装到工作资料中，并带有公文包标记。
6. 要使用网络隔离，先在**设置 → 网络隔离**中添加网络出口，可以选择 Vessel 空间中的出口应用，或填写 SOCKS5/HTTP 类型的出口地址。点击**测试出口**进行检查，然后在副本详情的**网络**中选择**网络隔离**。设置在下次打开副本时生效。
7. 如果遇到问题，可以通过**设置 → 故障诊断**保存已脱敏的报告（不含应用数据），并将报告附在 issue 中。

初次使用时，可以先尝试 F-Droid 上的小型开源应用，例如 Fossify Calculator、Notes 或 Clock。这些应用在所有受支持的 API 级别上均可运行。

## 兼容性

| | |
|---|---|
| 宿主 Android 版本 | 12、12L、13、14、15、16、17（API 31–37） |
| ABI | arm64-v8a、x86_64（仅 64 位） |
| 内存页大小 | 4 KB 和 16 KB（也在链接器的 16 KB `fatal` 模式下测试过） |
| 插桩测试套件 | 在 API 31–37 各级别的模拟器上均通过测试，也在 Pixel 7（Android 17、arm64）真机上通过测试 |
| 应用语料库 | 来自 F-Droid 的 57 个自由开源应用。模拟器上各级别有 47–50 个通过，Pixel 7 上 59 个应用中有 50 个通过（首帧、通知、配置变化、切换前后台） |

语料库中尚未通过的应用均在 [docs/11 §3](docs/11-status-and-compatibility.zh.md) 中按原因分类排查，所有失败均如实记录。真机测试覆盖 Pixel 手机，其他品牌厂商的电源管理机制尚未验证。

## 从源码构建

构建需要 JDK 17+（可使用 Android Studio 自带的 JBR）、Android SDK（platform 37、build-tools 37.0.0、NDK `28.2.13676358` 和 CMake）。Gradle、AGP 和 Kotlin 的版本由 wrapper 和版本目录（version catalog）确定。在 `local.properties` 中设置 `sdk.dir`，或设置 `ANDROID_HOME`。

```bash
./gradlew :vessel-app:assembleDebug        # debug build
./gradlew :vessel-app:installDebug         # build and install on the connected device
./gradlew :vessel-app:assembleRelease      # R8-shrunk (not obfuscated), reproducible release build
```

只有**仓库之外**存在签名属性文件时，才会对发布版构建产物签名。文件路径由 `VESSEL_SIGNING_PROPERTIES` 指定，默认为 `~/.vessel/release-signing.properties`：

```properties
storeFile=/path/to/your-release.p12
storePassword=…
keyAlias=…
keyPassword=…
```

没有此文件时，构建产物为未签名的发布版 APK，可在别处用 `apksigner` 签名。Fork 项目应使用自己的包名（`gradle.properties` 中的 `vessel.namespace`）和签名密钥。版本号由 `gradle.properties` 中的 `vessel.versionName` / `vessel.versionCode` 指定。发布版构建的 `assets/` 中包含第三方依赖的 `NOTICE`。见 [docs/04 §4](docs/04-security-compliance-licensing.zh.md)。

## 测试

```bash
./gradlew test                                   # JVM unit tests and the build gates
./gradlew :vessel-app:connectedDebugAndroidTest  # instrumented suite on the connected device(s)
./gradlew :vessel-app:connectedDebugAndroidTest -Pvessel.testRelease   # the same suite against the minified release build
```

每次构建都强制执行两项门禁：
- **反射约束：** 只允许在 `vessel-compat` 内反射访问隐藏 API。
- **溯源：** 每个源文件都必须带有溯源头部，并且任何位置都不得出现 VirtualApp 或 BlackBox 的标识符。

插桩测试套件覆盖以下内容：
- 兼容层访问器检查（所有隐藏 API 的 mirror 均能在该设备的 Android framework 中解析）；
- Activity、Service、Receiver、Job 和 Provider 的调用路径；
- 多进程与多副本运行；
- 网络隔离；
- 检测诚实性自检；
- 应用语料库冒烟测试。

**应用语料库。** 第三方 APK 不提交到仓库。`corpus/manifest.tsv` 列出了每个语料库 APK 及其 SHA-256，脚本会从 F-Droid 下载并验证这些 APK，存放在私有目录中：

```bash
scripts/corpus-fetch.sh ~/vessel-corpus x86_64 arm64-v8a
scripts/run-instrumented.sh <serial> "" -e notClass io.github.jacksonlin_labs.vessel.CorpusSmokeTest
scripts/corpus-run.sh <serial> ~/vessel-corpus
```

语料库对每个应用检查首帧、应用内部发出的通知、配置变化和前后台切换。各 API 级别的通过率会写入 `vessel-corpus-results-API<n>.txt`。模拟器镜像及已知注意事项见 [docs/05 §8](docs/05-testing-ci.zh.md)。

## 项目结构

| 模块 | 职责 |
|---|---|
| `vessel-app` | 宿主应用：应用库界面、导入与能力判定、系统空间和网络隔离界面、插桩测试套件 |
| `vessel-client` | guest 进程内的引擎：Activity、Service、Receiver 和 Job 的调用路径、Binder hook 注册表、身份转换、网络适配层 |
| `vessel-server` | `:core` 进程中的服务端状态：已安装应用集合、进程槽位、Job ID、广播命名空间、网络策略 |
| `vessel-core` | IPC 引导初始化、虚拟 UID、环境目录结构、Stub 池、运行模式 |
| `vessel-pm` | 包解析与安装策略：能力判定、`REQUIRE_SECURE_ENV`、前台服务类型、16 KB ELF 对齐检查、空间推荐 |
| `vessel-profile` | 系统空间：工作资料设置、跨资料中继和空间内操作 |
| `vessel-compat` | 按 API 级别提供 framework 内部接口的 `@Mirror` 适配器，唯一允许反射访问隐藏 API 的模块 |
| `vessel-hook` | 隐藏 API 访问门禁与 Binder 转发基础设施 |
| `vessel-native` | 通过 ByteHook 实现 libc 层的文件路径路由和网络重定向（16 KB 对齐） |
| `test-guest`、`test-guest-split` | Vessel 自己的测试 guest 应用，包括拆分 APK 和更新测试样本 |
| `build-logic` | Gradle 约定插件：根据许可证登记表生成 NOTICE、反射约束与溯源门禁、发布签名 |

## 文档

| | |
|---|---|
| [00 — 概览](docs/00-overview.zh.md) | 目标、非目标与文档之间的关系 |
| [01 — 架构](docs/01-architecture.zh.md) | 进程、Binder 层和 Stub 模型 |
| [02 — 子系统设计](docs/02-subsystem-design.zh.md) | Hook、组件、包管理器、原生层 |
| [03 — Android 兼容性](docs/03-android-compatibility.zh.md) | 各版本的变化与适配策略 |
| [04 — 安全、合规与许可](docs/04-security-compliance-licensing.zh.md) | 安全模型、能力契约、溯源、平台政策、发布签名 |
| [05 — 测试与 CI](docs/05-testing-ci.zh.md) | 测试层级、语料库、门禁、本地环境 |
| [09 — 系统空间](docs/09-system-space.zh.md) | 工作资料后端 |
| [10 — 网络隔离](docs/10-network-space.zh.md) | 按副本设置网络出口 |
| [11 — 状态与兼容性](docs/11-status-and-compatibility.zh.md) | 测试矩阵、已知局限、已定决策、待解决问题 |

各文档都有英文版（去掉 `.zh` 的同名文件）。

## 贡献

欢迎提交 issue 和 pull request，尤其是应用兼容性报告。请使用 issue 模板，并附上通过**设置 → 故障诊断**导出且经你检查的诊断文件。

Vessel 是一个 clean-room 项目。贡献代码前，请阅读 [CONTRIBUTING.md](CONTRIBUTING.md)、[PROVENANCE.md](PROVENANCE.md) 和 [docs/04](docs/04-security-compliance-licensing.zh.md)。特别注意，不得打开或复制 VirtualApp 或其任何采用 GPL 许可、无许可证或专有的衍生项目。添加规避应用或平台保护机制的功能的 pull request 不会被接受。

## 许可证

版权所有 © 2026 The Vessel Authors。采用 [Apache License, Version 2.0](LICENSE) 许可。

Vessel 使用 ByteHook 和 ShadowHook（MIT，ByteDance），以及 ARSCLib、AndroidHiddenApiBypass、apksig 和 Kotlin 标准库（Apache-2.0），均直接使用其已发布的构件。相关声明见 [NOTICE](NOTICE) 和 [licenses/](licenses/)。在 Vessel 内运行的应用仍适用各自的许可证和服务条款。
