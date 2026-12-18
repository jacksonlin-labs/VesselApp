# 05 — 测试与 CI

引擎的正确性与其说由单元测试定义，不如说由"一大批真实应用在每个目标 Android 版本上是否仍能启动"来定义。测试策略围绕这一点构建，并配合 [03 §7](03-android-compatibility.zh.md) 的逐版本移植 runbook 和 [04 §6](04-security-compliance-licensing.zh.md) 的合规门禁。

---

## 1. 测试层级

| 层级 | 内容 | 运行位置 |
|---|---|---|
| 单元 | `vessel-pm` 解析器、vuid/路径模型、`vessel-compat` accessor 解析 | JVM / Robolectric |
| Compat-accessor | 每个 `@Mirror` accessor 在每个已声明的 API 级别上都能解析 | Instrumented，每个 API 一个模拟器 |
| 子系统集成 | 启动/停止一个合成 guest；演练 Activity/Service/Receiver/Job/Provider 路径 | Instrumented，模拟器 |
| 应用语料库 | 安装并冒烟启动一组固定的真实 APK 语料；断言到达首帧且无崩溃 | 设备农场 + 模拟器 |
| 检测诚实性 | 确认引擎如实报告，不伪造身份 | Instrumented |
| 合规 | [04 §6](04-security-compliance-licensing.zh.md) 的检查清单 | CI 门禁，人工签署 |
| 系统空间 | JVM：在真实二进制清单上验证 Google 依赖信号与空间推荐、状态机、记录、协议协商（固定 AIDL 方法顺序）、用户可见文案禁词扫描、诊断脱敏。设备：脚本辅助的手动协议（系统设置向导与 Google 登录不可 instrumented 驱动；空间用户带 `no_debugging_features`），由维护者保留验证记录（不属于本仓库）（[09 §13](09-system-space.zh.md)） | JVM 进 CI；设备手动 |

## 2. 设备 / 模拟器矩阵

- **API 级别：** 31、32、33、34、35、36、37 — 每个一个 AVD，外加出现时的当前 Android beta。
- **ABI：** arm64-v8a（主要）以及用于 helper APK 的 32 位配置。
- **页大小：** 矩阵中至少包含一个 16 KB 页镜像（模拟器或通过 Pixel 开发者选项启动）；在 Android 17 上以 `fatal` 16 KB 模式运行，以尽早捕获对齐回归。
- **Hidden-API 策略：** 在 CI 设备上，将平台 hidden-API 策略设为 "warn"，使新受限的成员在语料库运行期间以日志警告的形式浮现，而不是日后以线上崩溃的形式出现——这是下一版本移植的早期预警信号。
- **代表性真机：** 至少一台仅 64 位设备（Pixel 7+）以验证对 32 位的拒绝路径，以及一台主流中端设备用于性能测试。

## 3. 应用语料库回归套件

- 一个固定、带版本的真实 APK 语料库，覆盖各个受支持的类别（离线工具、社交、购物、媒体、无反作弊的游戏、带 split 的应用、带原生代码的应用、重度使用 WebView 的应用）。规模参照研究基线：即便是研究级的沙箱，在对 1,079 个应用的扫描中也崩溃了约 8.6%——该语料库的存在就是为了把这个数字降下来并保持住。
- 每个语料库条目断言：能安装、能绑定 Application、能到达首帧、经受得住配置变更、能进入后台和回到前台、能发出通知。失败会按 [03 §4](03-android-compatibility.zh.md) 的故障类别进行分诊。
- 语料库同时充当逐版本移植的验收门禁：当新 Android 版本上的语料库通过率与上一版本持平时，该版本即为"受支持"。
- **诚实，而非规避：** 语料库有意包含"partial"和"known-to-detect"类别的应用（[04 §2](04-security-compliance-licensing.zh.md)），并将*预期*结果记录为"refused"或"detected"——测试断言的是 Vessel 的行为是诚实的（拒绝 `REQUIRE_SECURE_ENV`、展示部分功能不可用的列表），而不是让受保护的应用跑起来。

## 4. 静态与政策门禁（阻止合并）

- **反射隔离 lint：** `vessel-compat` 之外不得有反射 / hidden-API 访问。否则自定义 lint 规则会使构建失败——这正是让逐版本成本保持局部化的手段（[03 §7](03-android-compatibility.zh.md)）。
- **溯源检查：** 每个源文件都有溯源头部；CI 会将新文件与 GPL/专有引擎标识符的拒绝清单（denylist）进行 diff。
- **许可证/NOTICE 生成：** 枚举依赖许可证；验证 LGPL `.so` 可重新链接；遇到未获批准的许可证则构建失败。
- **原生对齐检查：** 所有发布的 `.so` 均验证为 16 KB 对齐。
- **合规检查清单：** [04 §6](04-security-compliance-licensing.zh.md) 的清单作为发布门禁强制执行。

## 5. 检测诚实性自检

一项专门的 instrumented 测试，对 Vessel 运行已公开的虚拟环境探测，并将结果记录为**真实性的文档**，而不是需要击败的目标：

- 确认引擎**不会**向 guest 的后端伪造 guest 的签名身份、Play Integrity 判定或包身份。
- 确认带有 `REQUIRE_SECURE_ENV` 的应用被拒绝（设备上用 Google 文档的字面写法改写测试 guest；JVM 上 `:vessel-pm` 的 `RequireSecureEnvTest` 用 ARSCLib 生成真实二进制清单，覆盖两种属性名与各种取值形式）。
- 为能力契约（[04 §2](04-security-compliance-licensing.zh.md)）记录哪些检测信号存在，以使 UI 中"known to detect"的分类在各版本间保持准确。

## 6. CI 拓扑

- **合并前（Pre-merge）：** 在 API 34/36/37 模拟器上运行单元 + compat-accessor + lint/溯源/许可证门禁；以及语料库的一个快速子集（约 20 个应用）。
- **每夜（Nightly）：** 覆盖整个 API 矩阵 + 16 KB 镜像的完整语料库；检测诚实性测试；性能冒烟（冷启动时间、每个 guest 的 RSS）。
- **发布前（Pre-release）：** 在设备农场上运行完整矩阵，包括一台仅 64 位设备；完整合规检查清单并人工签署。
- **Beta 监视（Beta-watch）：** 一个定时任务，每当新的 Android beta 镜像发布，就针对其重新运行 compat-accessor 和语料库子集套件，为移植 runbook 提供输入。已实现为 `.github/workflows/beta-watch.yml`（每周一次，也可手动触发，从不作为门禁），在最新稳定版和最新 canary 的 16 KB 镜像上运行带 `@BetaWatch` 注解的测试（compat accessor、引擎健康、guest 启动、语料库）。

## 7. 性能预算（先跟踪，初期不设门禁）

- guest Activity 相对原生安装的冷启动开销（目标：控制在较小的倍数以内）。
- 每个 guest 进程的 RSS。
- 文件系统重定向的系统调用开销（原生 hook 路径，而非 seccomp 兜底）。

这些指标从第一天起就被观测，使回归可见；一旦基线稳定，它们就会成为门禁。

## 8. 本地验证环境

- **工具链：**JDK 17+；Android SDK 含 platform 37、build-tools 37.0.0、NDK `28.2.13676358`、CMake、emulator 和 platform-tools（Gradle 9.8.1 / AGP 9.4.1 / Kotlin 2.4.21 由 wrapper 和版本目录提供）。`local.properties`（`sdk.dir`）因机器而异，不提交。
- **构建：**`./gradlew :vessel-app:assembleDebug :vessel-app:assembleDebugAndroidTest`（JVM 测试：`./gradlew testDebugUnitTest`）。发布：`./gradlew :vessel-app:assembleRelease`（除非仓库外存在签名文件，否则不签名，见 docs/04 §4）。
- **模拟器**（每个版本一个 AVD）：系统镜像 `system-images;android-<31…36>;google_apis;x86_64`、`system-images;android-37.0;google_apis_ps16k;x86_64`（16 KB 页），以及可选的、供 beta-watch 使用的最新 `android-canary-*;google_apis_ps16k`。用 `-no-snapshot` 启动。32 GB 内存同时大约能跑两个模拟器：先停掉 Gradle 守护进程，并且不要强杀 qemu（可能损坏 `/data`；用 `adb emu kill`）。
- **语料：**`corpus/manifest.tsv` 列出全部 115 个 APK 文件（57 个 x86_64 + 58 个 arm64）及其 SHA-256。`scripts/corpus-fetch.sh <私有目录>` 从 F-Droid 下载并校验它们。该目录要放在仓库之外（[D4](11-status-and-compatibility.zh.md#2-长期决定)；`*.apk` 已被 git 忽略）。
- **运行：**`scripts/run-instrumented.sh <serial> [classes]` 安装并运行测试套件。`scripts/corpus-run.sh <serial> <私有目录>` 通过 `run-as` 推送设备 ABI 对应的语料并运行。它读取按 API 的结果文件而不是 logcat，因为手机的日志环形缓冲区会在运行中途被覆盖。
- **Windows/Git Bash 下的坑：**涉及设备路径的 adb 命令要加 `MSYS_NO_PATHCONV=1` 前缀，本地文件要经 `cygpath -w` 转换，脚本已经都做了。`am instrument` 会强制停止应用并丢弃其排队中的广播。可选的重启探测是 `-e bootProbe 1`（`BootCompletedProbe`）。
- **在真机上：**语料会切换夜间模式，并恢复为"关"。它只安装和移除 Vessel 及其自己的测试包。
