# 04 — 安全、合规与许可

实施前必读。本文档确立安全模型（及其坦诚的局限）、面向用户的能力契约、平台政策义务、clean-room 溯源规则、依赖许可证审计，以及分发计划。clean-room 规则和 `REQUIRE_SECURE_ENV` 义务不是可选项。

---

## 1. 安全模型

**该模型按构造就是"全部共享"。** 所有 guest 与 host 都运行在同一个 Linux UID 之下、同一个文件命名空间之中，host 持有所有 guest 权限的并集。每一项针对该架构的同行评审研究（SIGMETRICS 2019、MobiSys 2019、SACMAT 2020、CCS 2020）都得出同样的结论：一个声明了零权限的 guest 可以行使 host 的全部权限，并可读取或篡改其他 guest 及 host 的数据。这是设计本身的属性，而非实现质量问题。

**直白地陈述其后果：** Vessel 提供的是*多实例与兼容性*，而不是*隔离*。在文档、UI 或营销中，绝不能将其描述为让不可信应用彼此沙箱隔离。唯一由 OS 强制执行的真实边界，是整个 Vessel UID 与设备其余部分之间的边界。

**威胁模型。**
- *范围内：* 保护**设备和其他应用**免受 Vessel 影响是 OS 的职责，且不变——对 OS 而言 Vessel 就是一个普通应用。保护**用户**意味着：只加载用户明确选择的 guest；绝不自动安装；展示每个 guest 所请求的权限；保证引擎本身没有广告 SDK / 数据外传行为（这是该产品类别中真实存在的历史问题）。
- *明确不在范围内：* 在同一空间内将恶意 guest 与良性 guest 隔离。用户若将恶意 APK 安装进 Vessel，则该 Vessel 安装中的其他一切都会暴露。UI 必须明确说明这一点。
- *若隔离确实成为需求时的替代方案：* Boxify 设计（USENIX Security 2015）让每个 guest 运行在 `isolatedProcess` 中，使用临时 UID 且零权限，所有 IPC 和安全关键的系统调用都经由 host 代理。它以约 1–12% 的开销提供真正的逐 guest 隔离——但它恰恰破坏了用户对分身类应用所期望的功能（状态栏通知、前台服务、硬件、GMS），这就是没有任何商业分身产品采用它的原因。**Vessel 不是那种方案；选择进程内模型，就是一次性、有意地选择兼容性而非隔离。** 若未来某个产品需要隔离，那应该是一个独立的引擎，而不是 Vessel 的一个设置项。

**系统空间是另一种边界**（[09 §11](09-system-space.zh.md)）。其中的应用运行在独立的 Android 用户（工作资料）中，是真正的用户级隔离，比 Vessel 空间强得多；但 Vessel 是该 profile 的所有者，可以在其中安装、隐藏、移除应用并删除整个 profile。界面如实说明这一点（"关于系统空间"），Vessel 承诺只使用 docs/09 §7 列出的操作，不额外设置任何限制（device-admin 策略文件为空），不读取空间内应用的数据，也不把它宣传为"保险箱"。

来源：limits_detection_security_legal §3；inprocess_engine_internals §10。

## 2. 诚实的能力契约（面向用户）

Vessel 必须事先、逐应用地如实告诉用户哪些功能可用，而不是莫名其妙地失败。安装流程（[01 §6](01-architecture.zh.md)）会对每个 APK 分类，并显示以下之一：

- **Supported（支持）** — 离线应用和大多数在线应用、社交/购物类第二账号、Java/Kotlin 应用。
- **Partial（部分支持）** — 可安装，但指明的某些功能无法工作：推送可能不可靠；Google Sign-In / Play Billing / Play Integrity / passkeys 会失败；DRM 视频可能无法播放。展示具体列表。
- **Unsupported — refused（不支持——拒绝）** — 应用声明了 `REQUIRE_SECURE_ENV`（§4）；或它是仅 32 位且设备仅支持 64 位；或它需要 Vessel 无法提供的、由服务端发起的绑定（IME、无障碍、VPN、设备管理员等 — [02 §11](02-subsystem-design.zh.md)）。
- **Known to detect virtual environments（已知会检测虚拟环境）** — 银行类 / 反作弊 / 受 RASP 保护的应用。Vessel 声明该应用很可能拒绝运行或可能对账号施加惩罚，并且**不尝试规避**该检测。这既是正确性立场，也是法律立场（§4）。

应用对虚拟环境的检测已经成熟并商品化（Talsec、Appdome、Approov、Promon、Play Integrity，以及固有的共享 UID + 引擎 `.so` 出现在 `/proc/self/maps` 中等特征）。Vessel 的立场是**如实报告，而非击败**这些检测。不与检测对抗的工程收益在于，它从维护预算中去除了一场无法取胜的军备竞赛；法律上的收益见 §4。来源：limits_detection_security_legal §1/§2。

## 3. Clean-room 溯源与依赖许可

### 3.1 Clean-room 规则（硬性要求）

此前占主导地位的引擎（VirtualApp）的最后一个开源版本为 GPL-3，现已被其权利人（山东盒一 / 罗盒）宣称为专有软件；该权利人发出的法律威胁，导致领先的开源 fork（BlackBox）删除了其代码，其作者也声明与相关仓库切割。因此：

1. **不得复制** VirtualApp 或任何 GPL-3 / 无许可证的衍生物到 Vessel 中。不得复制代码、资源，也不得逐字复制结构。
2. **仅将** Apache-2.0 的材料（已归档的 BlackBox 2.1.0 tag 和 Apache-2.0 的 fork）以及维护者未公开的研究笔记**作为设计参考**；研究笔记以散文形式描述机制并附 AOSP 引用。须独立重新实现。
3. **记录溯源。** 每个非平凡的源文件都带有声明独立编写的头部；贡献者需证明其未曾复制 GPL/专有引擎的内容。维护一份 `PROVENANCE.md`，记录研究笔记的哪些章节为哪些模块提供了参考。
4. **预期会被联系**：无论实现多么 clean，原权利人都可能来联系；§4 和风险 R2 涵盖了应对姿态。项目的可辩护性建立在以下几点之上：(a) clean-room 溯源，(b) Apache-2.0 依赖的规范性，(c) 遵守 `REQUIRE_SECURE_ENV`，以及 (d) 不被定位为规避/作弊工具。

### 3.2 依赖许可证审计

| 依赖 | 许可证 | 在 Vessel 中的用途 | 义务 |
|---|---|---|---|
| AndroidHiddenApiBypass | Apache-2.0 | hidden-API bypass | 仅需声明 notice |
| ByteHook, ShadowHook | MIT | 原生 hook | 仅需声明 notice |
| ARSCLib | Apache-2.0 | APK/资源解析 | 仅需声明 notice |
| Dobby, epic, And64InlineHook, FreeReflection, whale | 宽松许可（Apache-2.0 / MIT） | 可选的原生/反射辅助 | 仅需声明 notice |
| LSPlant | **LGPL-3** | ART 方法 hook（需要时） | **作为独立链接的 `.so` 发布，保留重新链接（relink）能力并附 LGPL 声明；不得静态链接进 Vessel 的 `.so`** |
| Pine, SandHook | "Anti-996"（非 OSI 认证） | — | **回避**；附加了企业使用者可能拒绝的行为条件 |
| VirtualApp 及 GPL-3 衍生物 | GPL-3 / 无许可证 / 被宣称专有 | — | **完全回避** |

Vessel 自身的许可证：**Apache-2.0**。合并后的分发物为 Apache-2.0 + LGPL-3 的 `.so`（保持可重新链接）+ 宽松许可的 notice。来源：open_source_ecosystem KQ6。

## 4. 平台政策与法律姿态

**Google Play 设备端容器政策（自 2023 年 7 月起生效）。** Google 将这类应用明确定义为"设备端 Android 容器（on-device Android container）"，并要求它：检查每个应用 manifest 中的 `REQUIRE_SECURE_ENV` 属性，并**不加载**被标记的应用；**不得**为规避该标记而加载旧版本；**不得**通过代理/拦截使应用对系统其余部分看起来像是已安装。Vessel 将遵守 `REQUIRE_SECURE_ENV` 作为一等的安装门槛（[01 §6](01-architecture.zh.md)、[02 §6](02-subsystem-design.zh.md)）——这既是合乎政策的选择，也是可辩护的选择，无论 Vessel 是否上架 Play。Google 文档规定的写法是 `<application>` 下的 `<property android:name="REQUIRE_SECURE_ENV" android:value="1" />`；解析器按这个字面名称识别，同时接受带命名空间的 `android.content.REQUIRE_SECURE_ENV`（2026-10-25 之前的构建只识别后者，照官方示例声明的应用不会被拒绝——已修正，`:vessel-pm` 的 `RequireSecureEnvTest` 用字面量样本覆盖解析→判定→拒绝全链路）。只有显式的 `0` / `false` 才视为未声明。

**容器条款与工作资料。** Google 的设备端容器规则适用于 Vessel 空间；工作资料类应用被 Google 明确排除在该定义之外，系统空间不是容器。因此 `REQUIRE_SECURE_ENV` 只在 Vessel 空间执行；声明它的应用改为提供系统空间（真实安装，[09 §8.3、§11](09-system-space.zh.md)）。系统空间是否进入 Play 版仍待决定（docs/09 §16 第 3 条）；Island 的 Play 版因 `REQUEST_INSTALL_PACKAGES` 受限，Vessel 不申请该权限。

**为何不上 Play。** Device-and-Network-Abuse 的动态代码加载规则禁止应用从 Play 以外的任何来源加载可执行代码（dex/JAR/`.so`）。加载任意用户提供的 APK 是核心功能，与该规则正面冲突。因此 Vessel **不以 Play 分发为目标**。这也同时绕开了 Play Console 对 hidden-API bypass 库的标记。

**非 Play 分发计划。**
- 从项目网站及成熟的第三方应用目录（F-Droid 风格，必要时将重新签名的密钥登记为附加密钥）发布已签名的 APK。
- **开发者验证：** Google 的验证要求自 2026-09-30 起，仅对巴西、印度尼西亚、新加坡和泰国的、认证设备上的参与商店开始执行；直接旁加载（sideload）和 ADB 目前不受影响，2027 年将扩展到全球。计划：持有一个已验证的开发者账号，并在 2027 年扩展之前登记发布签名密钥；fork 使用各自的包名和密钥。由引擎加载的 guest APK 不经过系统安装器，因此不受验证约束——这是一项能力，也是一个明显的政策暴露面，应予以记录，而非加以利用。
- **Play Protect / Advanced Protection：** 声明敏感权限的 host 在部分地区可能被旁加载欺诈试点项目阻止，而 Android 16 的 Advanced Protection 会完全阻止"安装未知应用"。应将这些记录为 Vessel 无法安装的环境，而不是设法绕过。

**发布产物（P2.7，已实现）。**
- `./gradlew :vessel-app:assembleRelease` 构建发布版 APK：R8 对依赖做缩减和优化，但不混淆，引擎自身的类保持原样（mirror/hook 层按名称访问；可读的调用栈也便于分诊）。版本号取自 `gradle.properties` 中的 `vessel.versionName`/`vessel.versionCode`。
- **可复现：**不含依赖元数据块（它由一把不属于本项目的密钥签名）；zip 条目确定，版本来自源码而非时钟；原生库不含构建路径。关闭构建缓存后从头重建，产物逐字节一致（已在一台机器上验证；跨机器验证归入发布 CI）。`META-INF/version-control-info.textproto` 记录源码提交。
- **签名：** 发布密钥（PKCS12、RSA 4096）受密码保护，保存在维护者的私有仓库中，绝不进入本仓库；密码保存在所有仓库之外。构建从仓库外的 properties 文件读取配置（`VESSEL_SIGNING_PROPERTIES`，否则为 `~/.vessel/release-signing.properties`，键为 `storeFile`、`storePassword`、`keyAlias`、`keyPassword`）。相对 `storeFile` 以项目根目录为基准解析；项目内的密钥库只允许位于 `signing/` 下。无配置时生成未签名的发布 APK。发布签名证书 SHA-256：`95:4A:A7:AD:D5:69:9B:4E:F5:47:31:06:E9:D6:E7:79:D2:A7:87:0D:10:28:DE:3C:73:9E:7F:8E:B9:A0:11:4F`。开发历史中截至 v0.3.0 的版本均使用 Debug 签名；首个公开版本使用该发布密钥签名，因此必须先卸载旧的 Debug 签名安装（会删除其中空间的应用与数据）。
- **用户可以核验什么：**用 `apksigner verify --print-certs vessel-release.apk` 对照每次发布旁公布的证书 SHA-256；APK 内的 `assets/NOTICE` 列出每个第三方组件及其许可证。
- **应用目录：**F-Droid 式的目录从源码构建；由于构建可复现，目录可以在确认自己的构建与上游一致后，直接发布上游签名的 APK（reproducible-builds 流程），而不必重新签名。
- 插桩测试套件也会针对缩减后的构建运行（`-Pvessel.testRelease`，仅为测试使用 debug 签名）。

**法律暴露面（风险 R2）。** 除原权利人的 IP 主张之外：应用服务条款通常禁止分身/非官方客户端；游戏发行商会封禁多开；同样的引擎原语曾被银行木马武器化，因此银行将任何虚拟空间视为敌对环境；并且如果引擎被用于破解 DRM 或技术保护措施，还会涉及反规避法（DMCA §1201 及欧盟的对应规定）。缓解措施在于姿态：clean-room 溯源、遵守 `REQUIRE_SECURE_ENV`、拒绝构建规避功能，并将项目定位为面向允许此类用法的应用的多账号/兼容性工具——而不是作弊、DRM 或反作弊绕过工具。Vessel 不发布唯一目的是破解其他应用保护措施的功能。

来源：limits_detection_security_legal §4；android_platform_changes KQ7。

## 5. 隐私与数据处理

- 所有 guest 数据都保留在设备上，位于 host 的私有存储下；Vessel 没有服务端组件，也不收集 guest 数据。
- 引擎本身不带广告 SDK、不带读取 guest 数据的分析组件，除用户主动选择启用、且排除 guest 内容的崩溃报告之外，不带任何遥测。（商业分身类产品声誉不佳，很大程度上源于广告泛滥、收割数据的实现；可信的开源项目恰恰要在这一点上做出区分。）
- 崩溃报告默认会清除 guest 的包名和路径。

## 6. 合规检查清单（每次发布的门禁）

- [ ] 已遵守 `REQUIRE_SECURE_ENV`；拒绝路径已针对一个被标记的测试应用测试过。
- [ ] 不含 GPL/专有引擎代码；溯源头部齐备；`PROVENANCE.md` 为最新。
- [ ] LGPL `.so` 可重新链接且附有声明；已生成完整的依赖 NOTICE 文件。
- [ ] 不含唯一目的为击败反作弊 / DRM / RASP 的功能。
- [ ] 检测自检确认引擎如实报告（不会向 guest 的后端伪造 Play Integrity / 签名身份）— [05 §3](05-testing-ci.zh.md)。
- [ ] 对每个已安装的应用都展示了 UI 能力契约（§2）。
- [ ] 已在区域性截止日期之前，为开发者验证登记发布签名密钥。

兼容性验证与当前状态见 [11](11-status-and-compatibility.zh.md)，验证方法见 [05](05-testing-ci.zh.md)。
