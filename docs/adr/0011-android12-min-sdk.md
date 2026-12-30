# 最低支持 Android 12（API 31）与分级支持承诺

> **修订（2026-12-29，地图 #159 / 票 #172）**：`lintDebug` 已接入 CI（`.github/workflows/ci.yml` 的 PR 门禁，以及 `android-release.yml` / `android-official-release.yml` 的构建前门禁），`#119` 修掉两条 `LocalContextGetResourceValueCall` 后「恢复门禁效力」已兑现：今后 33+ API 的 `NewApi` 由 CI 上的 `./gradlew lintDebug` 拦截。下方「当前 lint 门禁不可用」是写 ADR 当时的现状记录，现以本修订为准；lint 当前 0 error、32 warning，warning 不在门禁内。
> **修订（2026-12-30，地图 #182 / 票 #189）**：`compileSdk` 后续为对齐 Compose 1.13 从 **37** 升至 **37.1**；`minSdk = 31` 与 `targetSdk = 37` 的决定不变。下方 Context 段「`compileSdk` 与 `targetSdk` 保持 **37** 不动」是写 ADR 当时的记录，平台基线以 Consequences 段的 `compileSdk = 37.1` 为准。

应用此前的最低支持系统是 Android 15（API 35）：手上只有 Android 12（API 31）机器的用户从 GitHub 正式 Release 下载 APK 后会被系统直接拒绝安装，连首启都不会发生，搜索、**影片详情**、播放、**收藏**、**播放记录** 对这批设备等于不存在。35 这个基线没有技术必要性：依赖元数据核查没有任何依赖要求高于 31，代码里也没有无条件使用 31 以上才有的能力。现在确定：`minSdk` 从 35 下调到 **31**（自动覆盖 Android 12 与 12L / API 32），`compileSdk` 与 `targetSdk` 保持 **37** 不动。`minSdk` 决定「能不能装」，`targetSdk` 决定「装上去按哪一代系统规则跑」，两者职责不同，不联动下调。

同时把「支持」分成两级，避免把没验证过的东西说成保证：

- **一等公民**：**规则** 导入、**搜索结果**（含 **聚合卡片** 与 **封面候选**）、**影片详情**、播放（含 **播放失败** 与 **重试并切换线路**）、**收藏**、**播放记录**、**继续观看**、**搜索历史**、主题与外观设置。这些在 Android 12 上出问题算 bug。
- **尽力而为**：**投屏**（**直投** / **中转投屏**，依赖 jUPnP 的 SSDP 组播与各厂商 Wi-Fi 实现）与 **应用更新**（未知来源授权、拉起系统安装器）。二者在 Android 12 上不保证；**投屏在 Android 12 上未验证**（无真机，模拟器的 SSDP 组播基本不可用），不得在发布说明中表述为已支持。

## Considered Options

- **继续锁 Android 15（API 35）**：被否决——没有技术必要性，只是跟随 `targetSdk` 顺手设的基线，代价是把已做好的核心能力对 Android 12 用户归零。
- **把 `minSdk` 压到 24 / 26 以扩大覆盖**：被否决——那是另一个产品决策；更老系统缺少 Material You 动态取色等能力，兼容与验证成本翻倍，31 是目标机器的下界，往下不压。
- **为老设备下调 `targetSdk`**：被否决——`targetSdk` 是行为契约，降它会丢掉已在用的新行为（新系统会按旧一代规则运行）；不能为了兼容老设备而倒退新设备上的行为。
- **只让 Android 12 「能装」但不作承诺**：被否决——核心流程若不承诺，支持 31 就没有实际意义；分级承诺把验证资源对准核心路径，未验证项单列而不假装保证。

## Consequences

- 平台基线：`minSdk = 31`、`compileSdk = 37.1`、`targetSdk = 37`。`aapt2 dump badging` 为 `minSdkVersion:'31'` / `targetSdkVersion:'37'`；`PendingIntent` 的 `FLAG_IMMUTABLE`、`android:exported`、`enableEdgeToEdge()` 与两份备份规则在 12 上均已就绪，无需额外处理。
- 通知权限按版本申请：33 及以上才请求 `POST_NOTIFICATIONS`；32 及以下不请求（该权限不存在，逐次请求只会被系统静默拒绝）。判定下沉到与投屏权限策略同形的纯函数，调用点只问策略再发起请求。其中 `NEARBY_WIFI_DEVICES`、`ACCESS_LOCAL_NETWORK` 等 33+ 权限在 12 上不会被请求，清单里的 33/34/37 新权限被系统忽略。
- 恒真版本判断清理：主题动态取色处的 `Build.VERSION.SDK_INT >= S`（`S` 即 31）与播放页无障碍推荐超时处的 `>= Q` 去掉；**应用更新** 安装动作策略里的 `sdkInt >= 26` 分支与 `sdkInt` 参数去掉（简化为只吃 `canRequestPackageInstalls` 的纯函数，pre-O 单测删除）；「minSdk 为 35」的注释改成与新基线一致。
- 平台新增回调的保留原则：`Service.onTimeout(startId, fgsType)` 是 API 35 新增、在 31/32 上永不触发的回调，**保留不删**——删掉会让 33/34 设备失去 dataSync 前台服务的 6 小时兜底，且它在 31 上无害。
- 今后使用 33+ API 必须带版本守卫，由 lint 的 `NewApi` 拦截。**当前 lint 门禁不可用**：#119 修掉两条既有 `LocalContextGetResourceValueCall` 错误之前，`lintDebug` 在 31 与 35 下都会非零退出，本期「不得新增 `NewApi`」只能靠 31 vs 35 的差分 lint 报告人工核对（差分结论：仅新增两条守卫内的 `InlinedApi` 常量引用警告，零 `NewApi`）；#119 修好后恢复门禁效力。
- 验证矩阵多一台 API 31 设备（模拟器或真机）：装 debug 包、冷启动、主流程冒烟不崩。**投屏** 与 **应用更新** 留待真机人工验证；**投屏在 Android 12 上未验证** 这一事实不得在发布说明里写成已保证能力，投屏若在 12 上发现问题另开 issue 排障。
- 配套改动（运行环境说明、代码与测试）由相关票据落地；本 ADR 不新增 GLOSSARY 词条，「支持等级」属于产品承诺而非领域语言，只记在这里。
