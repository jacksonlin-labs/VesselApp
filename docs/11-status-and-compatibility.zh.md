# 11 — 现状、兼容性与决定

英文版：[11-status-and-compatibility.md](11-status-and-compatibility.md)。

## 1. 当前状态

v0.3.0（2026-11-03）支持 Android 12–17（API 31–37）宿主，包含：

- Vessel 空间：进程内引擎，支持 APK、拆分 APK 和已安装应用的导入、多副本、组件运行及文件路由。
- [系统空间](09-system-space.zh.md)：以 Android 工作资料为后端，真实安装应用。
- [网络隔离](10-network-space.zh.md)：按副本指定网络出口，支持出口应用及自定义 SOCKS5/HTTP CONNECT 地址。

每个 guest 在添加前获得能力结论（[04 §2](04-security-compliance-licensing.zh.md)）：支持（Supported）、部分支持（Partial，列出受限功能）或拒绝（Refused，不能加载）；对已知会检测虚拟环境的应用如实提示。

## 2. 长期决定

| # | 决定 | 理由 |
|---|---|---|
| D1 | **不做 `/proc/self/maps` 或调用栈清洗。**保留 `/proc/self/cmdline` 修正（报告 guest 进程名），因其属于功能性修复。 | 清洗 maps/调用栈的唯一目的是对检测隐藏引擎，与 [04 §2/§6](04-security-compliance-licensing.zh.md) 的不规避原则和合规清单相冲突。 |
| D2 | **minSdk 31**；target 36、compile 37 不变。 | 支持与测试范围是 API 31–37；宿主不应能安装在从未测试过的版本上。 |
| D3 | **测试硬件：**在 x86_64 模拟器上运行（因此 `vessel-native` 需要 x86_64 构建）。原生覆盖还需要真实 arm64 设备：一台 Pixel 8+（纯 64 位，可开启 16 KB 页开发者选项）和一台仍能运行 32 位代码的 arm64 设备。 | x86_64 模拟器镜像无法验证 arm64 原生 hook，也无法验证 32 位 / 纯 64 位路径。 |
| D4 | **语料 APK 永不提交**到公开仓库；它们存放在私有、来源合法的存储中，由语料清单引用。 | 第三方 APK 的再分发问题。 |

## 3. 兼容性矩阵

**测试矩阵（历史基线，所有模拟器版本使用同一构建——提交 `5cc4a4c`，2026-10-21）**

语料由内置测试 guest 加 57 个来自 F-Droid 的 FOSS 应用组成（私有存储，从不提交——D4；应用按 ABI 分包时使用 x86_64 版本）。一个真实应用只有在到达首帧，**并且**显示它发出的通知、扛过配置变更、能切到后台再回来时才算通过（docs/05 §3）。正确的拒绝也算通过（在 16 KB 页镜像上，有三个应用的原生库只有 4 KB 对齐，在安装时被拒绝）。

| 设备 | 完整插桩测试套件 | 应用语料（通过 / 运行） |
|---|---|---|
| API 31 模拟器（`vessel-api31`，Android 12） | 49 OK | 47/57 ¹ |
| API 32 模拟器（`vessel-api32`，Android 12L） | 49 OK | 48/58 |
| API 33 模拟器（`vessel-api33`，Android 13） | 49 OK | 49/58 |
| API 34 模拟器（`vessel-api34`，Android 14） | 49 OK | 47/58 |
| API 35 模拟器（`vessel-api35`，Android 15） | 49 OK | 48/58 |
| API 36 模拟器（`vessel-api36`，Android 16） | 49 OK | 49/58 |
| API 37 模拟器（`vessel-api37`，Android 17，16 KB 页） | 49 OK | 50/58 |
| API 37，链接器处于 `fatal` 16 KB 模式 | 49 OK | 50/58（同一组） |
| Pixel 7（arm64，Android 17，4 KB 页，USB） | 49 OK | 50/59 ² |

¹ 有一个语料 APK 没能拷进该模拟器（adb 偶发故障），所以 57 个应用中跑了 56 个。
² 同一批应用的 arm64 版本，外加只有 arm 版的 KOReader，共 58 个应用。真实的 NFC 硬件发现了一项模拟器测不出的身份检查：OpenKeychain 的安全令牌界面（`INfcAdapter.setReaderMode`）。已修复，它现在通过全部检查。Pixel 的结果基于提交 `520cb5e`（NFC hook）。模拟器各行不受影响：那里没有 NFC 服务，该 hook 不起作用；mirror 与诚实性检查已在 API 31 和 37 上重新运行。

测试套件的假设跳过：可选的重启探测（`BootCompletedProbe`）的两部分在所有版本上都跳过；FGS 超时测试（Android 15+ 的行为）在 API 31–34 上跳过。`BootCompletedProbe` 另行通过真实重启运行过。测试套件还针对缩减后的**发布**构建在 API 33 上通过（50 OK，`-Pvessel.testRelease`）。

**剩余语料失败是什么**（按 docs/03 §4 分诊；没有一项被掩盖）：

| 应用 | 出现的版本 | 原因 |
|---|---|---|
| Termux | 31–36（在 37 上因 16 KB 对齐被拒绝） | 它的 `PendingIntent` 可变性是按**宿主**的 target SDK 36 检查的——这是 guest 无法退出的、按 target 门控的行为（docs/03 §1）。已知限制。 |
| Minetest、AnyMemo | 全部 | `getExternalFilesDir` 为 null：guest 外部存储需要原生文件系统重定向层（当时仍是空壳）。 |
| DuckDuckGo | 34 | 它自己的一个原生库没有 x86_64 版本（属于应用/ABI 问题，不是引擎问题）。 |
| Anki | 全部 | 超时内没有首帧，也没有崩溃报告（首次运行的大规模迁移；尚未诊断）。 |
| Nextcloud | 全部 | 一次 content provider 查询返回 null `Cursor`，应用没有检查。 |
| K-9 Mail | 全部 | 没有配置变更回调，按 HOME 后也不会停止。 |
| Dolphin | 全部 | 配置变更时进程死亡。 |
| Shattered Pixel Dungeon | 全部 | 前后台切换时在它自己的 `DeviceCompat.isDebug` 中发生 NPE。 |
| Fossify Messages | 31、33–36、Pixel 7 | 按 HOME 后不停止。 |
| Fossify Music Player | 31、32 | 没有配置变更回调，按 HOME 后也不停止（仅 Android 12/12L）。 |
| Fennec | 32、37 | 前后台切换时进程死亡（在 37 上配置变更时也会）。 |
| Fossify Keyboard | 35 | 配置变更时进程死亡（两次 API 35 运行都如此）。 |
| NewPipe | 34 | 配置变更时进程死亡；其他每个版本都通过。 |

后续验证已实现文件系统重定向；代表应用检查中 AnyMemo、AnkiDroid、Dolphin、NewPipe、Shattered Pixel Dungeon 已通过，Nextcloud 和 K-9 Mail 仅验证到登录或账号设置界面，Fossify Messages 因默认短信角色被拒绝而按预期退出。Fennec 在 API 31–37 模拟器的隔离内容进程模式下每级 4/4 通过，在 API 36/37 的代表应用回归中全部 7 步通过（见 [10 §13](10-network-space.zh.md)）。这些检查与上表的完整语料测试范围不同。

## 4. 已知限制

- 依赖 GMS 的功能在 Vessel 空间中属于部分支持（[04 §2](04-security-compliance-licensing.zh.md)）；系统空间中的 Google 登录、推送及授权判定尚未验证（[09 §15](09-system-space.zh.md)）。
- 出口应用按自己的 DNS 设置解析域名；若使用国内解析器，DNS 泄漏检测仍可能显示泄漏，需要调整出口应用本身的设置（[10 §14](10-network-space.zh.md)）。
- 经部分出口节点访问 Google 时，手机浏览器可能被重定向到 google.cn；出口侧直接请求亦复现该现象（[10 §14](10-network-space.zh.md)）。
- 只有 VPN 模式的出口应用不受支持，模式 C 尚未实现（[10 §12.7](10-network-space.zh.md)）。
- 非 Pixel 机型的厂商省电层尚未验证。v0.3.0 真机验证使用同源码的独立验证包（`.validation`）；正式包未在真机安装运行，且本次发布未覆盖所有 Android 版本的全面回归。

## 5. 开放工程事项

- Mirror 仍为手写，没有 KSP 生成器和按 API 版本的 `verifyMirrors` 任务；目前通过各设备上的 `CompatAccessorTest` 检查。
- 发布 APK 的可复现性仅在单机上验证过，跨机器验证仍待完成（[04 §4](04-security-compliance-licensing.zh.md)）。
- 继续复核 §3 的历史语料失败（包括 Anki 的首帧超时与其余未完整复测的项目）。后续代表应用检查已解决或缩小部分问题的范围，但尚无同范围的完整语料矩阵更新。使用 `scripts/corpus-run.sh` 复现。Termux 的宿主 target SDK 检查仍是已知限制。
- 32 位辅助 APK 尚未构建（[03 §5.1](03-android-compatibility.zh.md)）。
- 性能冒烟指标（冷启动、RSS 和文件重定向开销）持续跟踪，暂不作为门禁（[05 §7](05-testing-ci.zh.md)）。
