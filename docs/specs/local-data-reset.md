# 清除全部本地数据规格（Takanashi）

- 来源：wayfinder 地图 [#159 Takanashi 下一批改进地图：工程卫生与体验增强](https://github.com/ShiroRikka/Takanashi/issues/159)；决策票 [#166 定稿清除全部本地数据的范围、系统备份策略与清除后行为](https://github.com/ShiroRikka/Takanashi/issues/166)；实现票 [#167 实现清除全部本地数据入口与备份范围](https://github.com/ShiroRikka/Takanashi/issues/167)。
- 决策记录：[ADR-0016](../adr/0016-no-system-backup.md)（不参与系统云备份与换机迁移）。术语以 `GLOSSARY.md` 为准（新增 **本地数据**）。
- 范围：`ui/screens/MineScreen.kt`、`ui/settings/`（入口与状态）、`data/`（本地数据清除逻辑）、`app/src/main/AndroidManifest.xml`、`res/xml/data_extraction_rules.xml`、`res/xml/backup_rules.xml`、`res/values/strings.xml`、README 与规格文档。**只定规格，不写产品代码**；实现由 #167 落地。
- 基准代码：`main` @ `7307dfe`（核对于 2026-12-29）。

## 0. 决策摘要

| 主题 | 定稿 |
|---|---|
| 清除范围（方案 B） | 清空三份 SharedPreferences 整文件：`takanashi_user` / `takanashi_rules` / `takanashi_update`；覆盖用户数据全部字段（含 `exactMatchEnabled`、`enabledBySourceApi`、`sourceOrder`、`onboardingCompleted`）、已安装规则与自定义仓库地址、应用更新偏好与全部下载状态（含 `auto_check_enabled`、`skipped_version`、`download_*` 八项） |
| 不含 | **图片缓存**（保留独立的「清理图片缓存」按钮）、内存搜索缓存、仅驻内存的搜索成功页缓存 |
| 在途 / 已完成更新下载 | 清除前先调用进程级 `castController.stop()`；取消唯一任务 `app_update_download`（`AppUpdateDownloadWorker.UNIQUE_WORK_NAME`）并等待取消完成；清三份 prefs；删除 `cacheDir/app_update/` 整个目录（含 `.part` 与已下载 APK） |
| 失败收敛 | 三步全部 best-effort 跑完；任一步失败**不重启**、留在页面显示失败提示，可重试（幂等）；成功时无额外「已清除」文案，直接重启回引导页即反馈 |
| 清除后刷新 | 显式冷重启：`Intent`（`MainActivity` + `FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_CLEAR_TASK`）起新任务栈，再 `Runtime.getRuntime().exit(0)`；不采用「仅重建 Activity」 |
| 系统备份 | `allowBackup="false"`；两份备份规则 XML 显式排除全部数据域（云备份 + 设备迁移）；README / rename 规格 / GLOSSARY 同步（见 ADR-0016） |
| 入口与确认 | 「我的」页「缓存」分组下方新分组「危险操作」；弹窗逐项列明范围与动态数量（收藏 / 播放记录 / 搜索历史 / 已安装规则 N 条），并提示正在进行的投屏与更新下载会被中断 |
| 测试 | JVM 单测覆盖清除逻辑（顺序、失败归并、幂等、`shouldShowOnboarding(0, false) == true`）；不写仪器测试；真机手测走 Android 12 冒烟路径（#118） |

## 1. 清除范围

**本地数据** = 下面三类持久化状态的全部：

1. `takanashi_user`（`SharedPrefsUserDataStore.PREFS_NAME`，整文件清空）：`user_data_json` 与 `userDataVersion`，覆盖 `UserData` 全部字段——`themeMode`、`playerSpeed`、`exactMatchEnabled`、`enabledBySourceApi`、`sourceOrder`、`autoNextEpisode`、`adFilterEnabled`、`favorites`、`searchHistory`、`playRecords`、`seedPresetId`、`dynamicColor`、`oledOptimized`、`useSystemFont`、`onboardingCompleted`、`userDataVersion`。
2. `takanashi_rules`（`SharedPrefsRuleStore.PREFS_NAME`，整文件清空）：`installed_rules_json`、`custom_repository_url`。
3. `takanashi_update`（`SharedPrefsAppUpdateStore`，整文件清空）：`auto_check_enabled`、`skipped_version`、`download_state`、`download_version`、`download_file_name`、`download_file_path`、`download_sha256`、`download_bytes`、`download_total`、`download_message`。

清空整份文件而不是逐字段列举，避免漏列新增字段；清空后三份存储回到首次安装时的默认状态。**不包含**：Coil 图片内存 / 磁盘缓存（保留「我的 → 清理图片缓存」独立按钮）、内存搜索缓存、仅驻内存 10 分钟的搜索成功页缓存。

清空后引导判据 `shouldShowOnboarding(installedCount = 0, onboardingCompleted = false)` 为真，应用回到首次启动引导页。

## 2. 执行顺序与失败收敛

清除动作按以下顺序 best-effort 执行，任一步失败都继续执行其余步骤以尽量收敛，最后汇总：

1. 调用进程级 `TakanashiApplication.castController.stop()`（按 ADR-0015 退出顺序停止中转代理、通知电视停止、释放 DLNA 控制点、复位投屏状态；无投屏时幂等）。
2. 取消更新下载唯一任务：`AppUpdateDownloadWorker.UNIQUE_WORK_NAME`（`app_update_download`）的 `cancelUniqueWork`，并等待取消完成后再清 `takanashi_update`（避免 worker 收尾把 `failed/cancelled` 状态写回刚清空的 prefs）。前台通知随任务取消自动撤销。
3. 用 `commit()` 清空 `takanashi_user` / `takanashi_rules` / `takanashi_update` 三份 SharedPreferences；`commit()` 返回 `false` 视为失败。
4. 递归删除 `cacheDir/app_update/`（`AppUpdateFiles.DIRECTORY_NAME`），含 `.part` 与已下载 APK；删除时不重建空目录。

**结果收敛（全有或全无）**：

- 全部步骤成功：按 §4 重启进程（无额外成功提示文案，重启回引导页即反馈）。
- 任一步失败：**不重启**，留在「我的」页显示失败提示（error 色，`mine_clear_all_failed`）；操作幂等，用户可重试，重试成功即补齐，不出现不可恢复的半清状态（如三份 prefs 已清但 APK 目录未删干净，重试会再删）。

## 3. 入口与确认弹窗

- 入口：`ui/screens/MineScreen.kt` 在「缓存」分组下方新增独立分组「危险操作」，内有一个按钮「清除全部本地数据」（`mine_clear_all_data`），与「清理图片缓存」分开。
- 点击弹 `AlertDialog`：
  - 标题：`mine_clear_all_confirm_title`「清除全部本地数据？」
  - 正文：`mine_clear_all_confirm_message`（格式串，带动态数量）逐项列明范围——收藏 N 条、播放记录 N 条、搜索历史 N 条、全部设置（外观 / 播放 / 广告过滤 / 搜索精确匹配 / 播放源启用与排序 / 引导完成状态）、已安装的 N 条规则与自定义仓库地址、应用更新偏好与已下载的更新安装包；并注明「正在进行的投屏与更新下载会被中断」。
  - 底部说明：清除后应用将重启并回到首次启动引导页，此操作不可撤销。
  - 按钮：「取消」（`mine_cancel`，不做任何事）与「清除并重启」（`mine_clear_all_confirm_action`，error 色）。
  - 数量取自现有状态：`favoriteCount`、`historyCount`（`MineScreen` 已有）、已安装规则数（`RuleManagementController` / `RuleStore`）。
- 字符串全部进 `strings.xml`，不硬编码中文；`mine_clear_all_done` 不再需要（成功即重启）。

## 4. 清除后刷新：显式冷重启

`AdFilterPreference`（`start()` 只读一次且 `chosenByUser` 已置位）、`CastController`、`appUpdateController`、Coil `ImageLoader` 与 `AutoCheckGate` 都是进程级单例，`SharedPreferences.clear()` 不会刷新内存流；只重建 Activity 会把已清掉的广告过滤开关、更新状态等留在内存里。因此清除成功后**显式冷重启进程**：

1. `startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))`
2. `Runtime.getRuntime().exit(0)`（不用 `Process.killProcess`，让 ART 正常收尾）

重启后 `TakanashiApplication.onCreate` 重新初始化进程级状态，`MainActivity` 按首次启动路径进入引导页。

## 5. 系统备份（ADR-0016）

- `AndroidManifest.xml`：`android:allowBackup="false"`；保留 `dataExtractionRules` / `fullBackupContent` 属性指向下面两份 XML。
- `res/xml/data_extraction_rules.xml`：`<cloud-backup>` 与 `<device-transfer>` 都显式 `<exclude>` 全部域（`root` / `file` / `database` / `sharedpref` / `external` / `device_*`）。
- `res/xml/backup_rules.xml`：显式 `<exclude>` 全部域（`root` / `file` / `database` / `sharedpref` / `external`）。删除模板注释。
- 文档：`README.md` 隐私与免责声明、`docs/specs/rename-docs-license.md` §7.2 改为「不参与 Android 云备份与换机迁移（`allowBackup="false"`），不提供导出 / 导入」；`GLOSSARY.md` 新增 **本地数据**；`docs/adr/0016-no-system-backup.md` 记录并取代 ADR-0011 中「两份备份规则在 12 上均已就绪」一句。

## 6. 实现票验收清单

- [ ] `LocalDataResetter`（`data/` 或 `ui/settings/`）注入三份 `SharedPreferences`、取消更新任务的接缝、`app_update` 目录接缝与 `castController.stop()` 接缝；不注入 `ImageCacheCleaner`；纯逻辑可 JVM 单测（顺序、失败归并、幂等、`shouldShowOnboarding(0, false) == true`）。
- [ ] 「我的」页「缓存」下方新增「危险操作」分组与「清除全部本地数据」按钮；点击弹确认弹窗，逐项列明范围与动态数量（收藏 / 播放记录 / 搜索历史 / 已安装 N 条规则），含「投屏与更新下载会被中断」与不可撤销说明；取消不做任何事。
- [ ] 确认后按 §2 顺序执行：`castController.stop()` → 取消并等待 `app_update_download` 唯一任务 → `commit()` 清三份 prefs → 递归删 `cacheDir/app_update/`；任一步失败不重启、显示失败提示，可重试且幂等；全部成功则按 §4 冷重启回引导页。
- [ ] 系统备份按 §5 与 ADR-0016 落地；`README.md` / `rename-docs-license.md` / `GLOSSARY.md` / ADR-0016 同步。
- [ ] `./gradlew test` 与 `bash scripts/ci/check-style.sh` 全绿。
- [ ] Android 12 真机手测（#118 路径）：装包 → 装规则、加收藏、搜一次、开自动检查并跳过一版、开始一次更新下载 → 我的 → 清除全部本地数据 → 确认 → 应用重启回引导页 → 再检查「我的」页收藏 / 历史为空、规则为 0、广告过滤开关回默认开、更新状态空闲、`cacheDir/app_update` 不存在、图片缓存仍保留且「清理图片缓存」按钮独立可用。
- [ ] 清除后无残留内存状态（如广告过滤仍生效）；正在投屏时清除会先停止投屏并通知电视停止。
