# 改名、文档基座与许可合规规格（Takanashi）

- 来源：wayfinder 地图 #53 / 决策票 #62「定稿改名、文档基座与许可合规规格」。
- 决策记录：ADR-0006（取代并替代已删除的 ADR-0001）；投屏双模式见 ADR-0002，DLNA 控制点见 ADR-0008（取代并替代已删除的 ADR-0003），CMS 源处理见 ADR-0005。术语以 `GLOSSARY.md` 为准。
- 范围：全量改名映射、持久化与发布标识、GitHub 仓库改名与元数据、ADR 处置、文档基座（GLOSSARY / AGENTS / README / docs/agents）、许可与合规文案。
- 只定规格：本文件落盘于规划阶段；实际改名、删旧 ADR、新建 README / LICENSE 等由地图收口后的**第一张实现票**按本文一次性执行（见 §8）。旧盘点依据见 `docs/research/freetv-inventory.md` @ `research/freetv-inventory`（旧地图 #38 已废弃，盘点事实有效；其中旧 CMS 相关解读作废）。

## 0. 决策摘要

| 主题 | 决策 |
|---|---|
| 改名范围 | 全量改为 Takanashi：仓库名、应用名、`rootProject.name`、包名 / `namespace` / `applicationId`、类名、主题与资源、字符串、CI、文档 |
| 包名 | `com.github.shirorikka.takanashi`（`namespace` 与 `applicationId` 同值）；旧 FreeTV 安装不能覆盖升级，旧本地数据不继承、不迁移 |
| 本地存储 | 新包空间内全部用新名：`takanashi_user`、`takanashi_rules`（#59 已定）；旧 `freetv_config` / `freetv_user` 不读取、不迁移 |
| CI / 发布 | cache key `takanashi-android-debug-keystore-v1`；资产 `Takanashi-debug.apk`；artifact `Takanashi-debug-apk-<run>`；Release 标题「Takanashi 开发版（最新构建）」；滚动 tag `latest-build` 不变 |
| GitHub 仓库 | `ShiroRikka/FreeTV` → `ShiroRikka/Takanashi`（GitHub 自动重定向旧 URL），同步全部文档链接；补 description、topics、license |
| ADR | 删除 0001 与 0004（不归档，git 历史可查）；保留 0002 / 0003 / 0005（0003 后由 ADR-0008 取代并删除）；新增 ADR-0006 承接 0001 的原则并取代之；编号不重排 |
| 文档 | `GLOSSARY.md` 标题改 Takanashi 并清掉残留旧词；`AGENTS.md` 更新为真实状态；新建中文 `README.md`；`docs/agents/*` 仅同步仓库名 |
| 许可 | App 仓库 `GPL-3.0-only`（SPDX 标识，仓库 LICENSE 放 GPL-3.0 全文）；规则仓库 `ShiroRikka/TakanashiRules` 维持 #58 决定的整仓 MIT + 免责声明 |
| 执行时机 | 规格与 ADR-0006 先落盘；全量改名与文档 / 许可落地排在地图收口后的第一张实现票，一次性完成 |

## 1. 全量改名映射

### 1.1 构建与包

| 位置 | 旧值 | 新值 |
|---|---|---|
| `app/build.gradle.kts` `namespace` | `com.github.shirorikka.freetv` | `com.github.shirorikka.takanashi` |
| `app/build.gradle.kts` `applicationId` | `com.github.shirorikka.freetv` | `com.github.shirorikka.takanashi` |
| `settings.gradle.kts` `rootProject.name` | `FreeTV` | `Takanashi` |
| 源码 / 测试 / androidTest 根目录 | `app/src/{main,test,androidTest}/java/com/github/shirorikka/freetv/` | 对应 `.../com/github/shirorikka/takanashi/` |
| 全部 `.kt` 的 `package` / `import` / KDoc 全限定引用 | `com.github.shirorikka.freetv...` | `com.github.shirorikka.takanashi...`（测试里既有 `com.github.shirorikka.freetv.*` 字面量同步替换） |
| `AndroidManifest.xml` | `.FreeTvApplication`、`@style/Theme.FreeTV` ×2 | `.TakanashiApplication`、`@style/Theme.Takanashi` ×2 |
| `res/values/themes.xml`、`res/values-night/themes.xml` | `<style name="Theme.FreeTV">` | `<style name="Theme.Takanashi">`（两处必须同改） |
| `res/values/strings.xml` `app_name` | `FreeTV` | `Takanashi`（177 条字符串中唯一含品牌名的一条） |
| `res/values/strings.xml` 其余含品牌名条目（若有） | FreeTV 字样 | Takanashi |

### 1.2 类名、符号、资源与运行时字符串

| 位置 | 旧值 | 新值 |
|---|---|---|
| `FreeTvApplication.kt` | 文件名 / `class FreeTvApplication` | `TakanashiApplication.kt` / `class TakanashiApplication` |
| `ui/navigation/FreeTvNavHost.kt` | 文件名 / `FreeTvNavHost` | `TakanashiNavHost.kt` / `TakanashiNavHost` |
| `ui/theme/Theme.kt` | `FreeTVTheme`、`FreeTVLightColorScheme`、`FreeTVDarkColorScheme`、`FreeTvShapes` | `TakanashiTheme`、`TakanashiLightColorScheme`、`TakanashiDarkColorScheme`、`TakanashiShapes`（**仅改符号名与注释措辞**） |
| `ui/theme/Theme.kt` 内 `MainActivity` 调用 | `FreeTVTheme(...)`、`FreeTvNavHost(...)` | 对应新符号名 |
| `ui/theme/Color.kt` 注释 | 「FreeTV 品牌主色」 | 「Takanashi 品牌主色」（**色值 `BrandGreen = #22C55E` 是否更换不在本票范围**，由「Takanashi 视觉与导航原型」#63 决定；本票只保证改名不顺手改色） |
| `ThemeTest.kt` | 引用 `FreeTV*` 符号、断言配色契约 | 同步新符号名；断言内容不变 |
| `data/cast/LocalRelayProxy.kt` 线程名 | `"freetv-relay"` | `"takanashi-relay"` |
| `androidTest/.../ExampleInstrumentedTest.kt` | `assertEquals("com.github.shirorikka.freetv", ...)` | `assertEquals("com.github.shirorikka.takanashi", ...)` |
| 其余 KDoc 中的 `com.github.shirorikka.freetv....` 链接与测试里的全限定类型字面量 | 旧包名 | 新包名 |

### 1.3 不改名的项

- 滚动 Release tag `latest-build`（不含品牌名）。
- 依赖坐标、JitPack 仓库配置、Gradle 版本与工具链、`minSdk 35` 等构建参数不变。
- 品牌色色值、导航结构与界面视觉不在本票范围（#63 负责）。
- 现有 `docs/specs/cms-source-handling.md` 等历史规格中「沿用 FreeTV 路径」的旧路径引用属于历史记录，不在改名时重写；实现票按新包名落地后，不要求回填旧规格文本。

## 2. 持久化标识与兼容性

- `applicationId` 变为 `com.github.shirorikka.takanashi`，是**新应用身份**：
  - 已安装的 FreeTV 无法覆盖升级；旧 SharedPreferences 目录随旧包隔离，新包读不到也不尝试读取。
  - 发布说明 / README 中不承诺数据迁移；提示用户卸载旧版后安装新版。
- 新包内 SharedPreferences 文件名全部品牌化：
  - `takanashi_rules`（#59 新增独立 `RuleStore`，取代旧 `ConfigStore`；旧 `freetv_config` 退役，不迁移）。
  - `takanashi_user`（`SharedPrefsUserDataStore` 存储的偏好 / 收藏 / 播放记录 / 搜索历史；JSON key `user_data_json` 不变，字段名不变）。
- 不编写任何从 `freetv_*` 读取或迁移的代码。

## 3. CI 与发布标识

`.github/workflows/android-release.yml`：

| 项 | 旧 | 新 |
|---|---|---|
| debug keystore 缓存 key（restore / save 两处） | `freetv-android-debug-keystore-v1` | `takanashi-android-debug-keystore-v1`（旧缓存丢弃，重新生成；因 applicationId 已变，覆盖安装不再可能，无签名连续性需求） |
| 发布资产 | `release-assets/FreeTV-debug.apk` | `release-assets/Takanashi-debug.apk` |
| workflow artifact 名 | `FreeTV-debug-apk-${{ github.run_number }}` | `Takanashi-debug-apk-${{ github.run_number }}` |
| Release 标题 | `FreeTV 开发版（最新构建）` | `Takanashi 开发版（最新构建）` |
| Release 正文 | 「FreeTV 开发版自动构建…」「安装包：`FreeTV-debug.apk`」 | 「Takanashi 开发版自动构建…」「安装包：`Takanashi-debug.apk`」 |
| 滚动 tag | `latest-build` | 不变 |

接受旧下载链接失效（`Takanashi-debug.apk` 新名；旧 Release 由滚动机制删除后不再提供旧资产）。

## 4. GitHub 仓库改名与元数据

- 执行阶段将仓库 `ShiroRikka/FreeTV` 改名为 `ShiroRikka/Takanashi`（例如 `gh repo rename` 或网页设置）；GitHub 自动重定向旧 URL，旧链接与克隆地址可继续解析。
- 同步仓库内全部 `ShiroRikka/FreeTV` 引用：`AGENTS.md`、`docs/agents/issue-tracker.md`、`docs/agents/triage-labels.md`、README、文案等；`gh` 命令示例里的 `{owner}/{repo}` 占位符不硬编码仓库名，保持可用。
- 仓库元数据补齐：
  - description：说明 Takanashi 是 Android 影视聚合播放器、规则仓库驱动（中文或中英一句话，例如「Takanashi — Android 影视聚合播放器（规则仓库驱动）」）。
  - topics：至少 `android`、`kotlin`、`jetpack-compose`、`video-player`、`cms`、`rules`。
  - License：仓库识别为 GPL-3.0（随 LICENSE 文件自动识别）。
- 本地工作目录名（如 `FreeTV/`）不要求同步重命名；以 git remote 为准。

## 5. ADR 处置

| ADR | 处置 |
|---|---|
| 0001-no-bundled-sources-hardcoded-recommend-url | **删除**（被 ADR-0006 取代；不留归档副本，git 历史可查） |
| 0002-dual-cast-modes-direct-and-relay | **保留**；仅同步仓库 / 包名引用（若有），决策正文不变 |
| 0003-dlna-control-point-library-upnpcast | 当时**保留**；仅同步仓库 / 包名引用（若有），决策正文不变（后由 ADR-0008 取代并删除，不留归档副本） |
| 0004-search-paging-cache-year-merge-cover-fallback | **删除**（#60 已由 ADR-0005 取代，当前仅剩 Superseded 横幅；不留归档副本） |
| 0005-cms-source-handling-spec | **保留**（内容不变；其「本 ADR 取代 ADR-0004」为历史事实，即使 0004 文件已删也保留该句） |
| 0006-rule-repository-and-in-app-import | **新增**（本票落盘，见 `docs/adr/0006-rule-repository-and-in-app-import.md`）：承接「不内置源内容」原则，改为硬编码规则索引基址 + 镜像链，App 内规则导入页安装规则；取代 ADR-0001 |

- 编号保持 0006，不重排、不复用 0001 / 0004。
- 删除旧 ADR 的理由：避免旧立场（硬编码推荐配置 URL、旧 CMS 搜索方案）继续被 agent 当作现行决策读取；需要追溯时查 git 历史与 ADR-0006 / 0005 的取代说明。

## 6. 文档基座

### 6.1 `GLOSSARY.md`

- 一级标题 `# FreeTV` → `# Takanashi`。
- 术语条目沿用 #57–#60 已定稿的规则模型；本票只做残留清理：
  - 「**线路**」定义中「由不同采集源提供」含被 Avoid 的旧词「采集源」，改为不依赖该词的表述（如「一部影片同一集可有多条 **线路**，用不同线路名标识」）。
- 除上述两项外不新增、不删减术语；不引入实现细节。

### 6.2 `AGENTS.md`

- 开头改名为 Takanashi；删除过时的「currently at the generated-project scaffold stage」，改为真实状态描述：Android 应用（Kotlin、Jetpack Compose、单 `:app` 模块、包名 `com.github.shirorikka.takanashi`），已具备规则驱动的影视搜索 / 详情 / 播放 / 投屏 / 收藏与记录；规则内容来自独立仓库 `ShiroRikka/TakanashiRules`。
- 保留并同步既有小节：Issue tracker（`ShiroRikka/Takanashi`）、Triage labels、Domain docs（`GLOSSARY.md` + `docs/adr/`）。
- 约定小节保留：`./gradlew test`、`local.properties` 与凭据不入库、沿用现有包 / 模块布局。

### 6.3 `README.md`（新建，中文）

按以下纲要（顺序固定，具体措辞实现时打磨，但每节必须存在）：

1. **简介**：Takanashi 是什么——Android 影视聚合播放器，通过用户导入的**规则**获得**播放源**；应用不内置规则内容。
2. **功能**：多源聚合搜索（多页合并、失败源可见可单源重试）、详情与选集、多线路播放、收藏 / 播放记录 / 继续观看、投屏（直投 + 中转投屏）、主题设置。
3. **截图**：占位小节（明确写「待补」，可留占位说明，不放假图）。
4. **安装**：从 GitHub Releases 的滚动预发布 `latest-build` 下载 `Takanashi-debug.apk`；说明为 debug 签名开发构建；旧版 FreeTV 需卸载后安装（包名已变更、数据不继承）。
5. **首次使用与规则仓库**：首启进入规则导入 / 仓库页，从 `ShiroRikka/TakanashiRules` 一键安装规则；可改自定义仓库地址；只接受与仓库单条规则同 schema 的单对象 JSON（细节指向 App 内行为，不写成实现规格）。
6. **隐私与免责声明**：见 §7.2。
7. **致谢**：见 §7.3。
8. **许可**：GPL-3.0-only（链接 `LICENSE`）；规则仓库 `ShiroRikka/TakanashiRules` 为 MIT。
9. **开发**：依赖 JDK / Android SDK，`./gradlew test`、`./gradlew assembleDebug`；`local.properties` 不入库。

### 6.4 `docs/agents/*`

- `issue-tracker.md`、`triage-labels.md` 等中的 `ShiroRikka/FreeTV` 链接改为 `ShiroRikka/Takanashi`。
- `issue-tracker.md` 的「Network quirks (this machine)」保留（本机网络性质，与品牌无关）。
- 其余流程说明不变。

## 7. 许可与合规

### 7.1 许可选择

- **App 仓库（Takanashi）**：`GPL-3.0-only`。
  - 根目录新增 `LICENSE`（GNU General Public License v3.0 全文，仅此版本）。
  - 理由：与 Kazumi 同侧 copyleft，防止闭源重打包；未复制 Kazumi 任何代码，许可选择基于项目立场而非传染义务。
  - README 与 `app/build.gradle.kts`（可选）声明 SPDX `GPL-3.0-only`。
- **规则仓库（`ShiroRikka/TakanashiRules`）**：维持 #58 决定的整仓 **MIT** + 免责声明；两份仓库许可分工为「App 强 copyleft + 规则事实数据宽松」。
- README / TakanashiRules README 互相链接并说明许可差异。

### 7.2 README 隐私与免责声明（必须覆盖的条款）

- 应用**不内置任何规则 / 播放源内容**；所有影片数据、封面与播放流均来自用户导入规则所指向的第三方采集站，应用不托管、不存储、不分发任何影视内容。
- **无遥测、不收集任何用户数据**、无账号体系、无广告 SDK；不向开发者或第三方上报搜索词、观看记录或设备信息。
- 本地数据仅存于设备：规则列表（`takanashi_rules`）、偏好 / 收藏 / 播放记录 / 搜索历史（`takanashi_user`）、应用更新偏好与下载状态（`takanashi_update`）及已下载的更新安装包（`app_update/`）；搜索成功页缓存仅驻内存、10 分钟过期、不落盘。应用不参与 Android 云备份与换机迁移（`allowBackup="false"`），也不提供导出 / 导入；可在「我的 → 清除全部本地数据」整体清除本地数据（图片缓存不包含在内）。
- 版权归各内容提供方所有；如认为应用或关联仓库侵犯权益，请通过 GitHub Issues 联系处理。
- 仅限个人合法用途；使用者应遵守所在地法律法规。

### 7.3 致谢与来源标注

| 对象 | 措辞要点 |
|---|---|
| `Predidit/Kazumi`（GPL-3.0） | 视觉 / 组件语言与信息架构的**设计启发**；**未移植其代码** |
| `Predidit/KazumiRules` | 规则仓库与规则治理的**范式参考**；未复制其内容 |
| `mtvpls/MoonTVPlus` | CMS 源处理链路的**对照参考**；未移植其代码 |
| `hafrey1/LunaTV-config`（`jin18.json`） | **仅参考源 URL 事实**，未复制其配置文件或其编排；遵循 #56 合规结论与 #61 独立清单决定 |

- 以上致谢写入 App 的 `README.md`；TakanashiRules 的 README 按 #58 治理决议同步相应来源说明。

### 7.4 仓库元数据

- 见 §4：仓库 license 识别为 GPL-3.0，description / topics 补齐。

## 8. 执行时机与实现步骤（由第一张实现票执行）

1. **规格先行（本票落盘）**：本文件 + ADR-0006 已提交；不改代码、不删 ADR、不建 README / LICENSE、不改仓库名。
2. **地图收口后的第一张实现票一次性执行**：
   1. 按 §1 移动目录并批量替换包名 / import / R 引用 / KDoc / 测试字面量；同步类名、主题、资源、字符串与线程名。
   2. 按 §2 改 prefs 文件名；按 §3 改 CI 工作流。
   3. 执行 `gh repo rename`（`ShiroRikka/Takanashi`）；同步文档内仓库链接；补 description / topics / license 元数据。
   4. 删除 `docs/adr/0001-*.md` 与 `docs/adr/0004-*.md`；保留 0002 / 0003 / 0005 / 0006（0003 后由 ADR-0008 取代并删除）。
   5. 按 §6 更新 `GLOSSARY.md`、`AGENTS.md`、`docs/agents/*`，新建 `README.md`；按 §7 新增 `LICENSE` 并写入免责 / 致谢文案。
   6. 验证：`git grep -i freetv` 在**非历史规格文档**中无命中（允许保留于 `docs/research/*`、`docs/specs/*` 的历史引用与 ADR-0006 对旧名的追溯说明）；`./gradlew test` 全绿；推送 `main` 触发 CI 后，滚动 Release 标题 / 资产 / artifact 为新名。

## 9. 范围外

- 品牌色色值与界面视觉改造（#63「Takanashi 视觉与导航原型」）。
- 代码模型改造、规则仓库实际创建与 28 条规则入库（其余实现票 / 独立仓库）。
- 清理未使用的 `room-runtime` / `room-ktx` 等死依赖、脚手架测试（属实现清理，不属本规格的改名 / 文档 / 许可范围）。
- 旧研究分支（`research/kazumi-rule-engine`、`research/kazumi-player-and-userdata` 等）的删除。
- 旧 FreeTV 用户数据迁移（已明确不迁移）。
