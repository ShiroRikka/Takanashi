# 观影增强规格：详情页元数据补全、广告过滤与手动线路测速（Takanashi）

- 来源：wayfinder 地图 [#126 观影增强地图：线路测速、详情元数据补全与广告过滤](https://github.com/ShiroRikka/Takanashi/issues/126)；决策票 [#127 MoonTVPlus 广告过滤与线路测速实现对照调研](https://github.com/ShiroRikka/Takanashi/issues/127)、[#128 media3 拦截 m3u8 与中转代理共享过滤的接入点调研](https://github.com/ShiroRikka/Takanashi/issues/128)、[#129 定稿广告过滤规则、开关入口与中转投屏共存的规格](https://github.com/ShiroRikka/Takanashi/issues/129)、[#130 定稿详情页手动线路测速的探测、评分与展示规格](https://github.com/ShiroRikka/Takanashi/issues/130)、[#131 定稿详情页 CMS 元数据补全规格](https://github.com/ShiroRikka/Takanashi/issues/131)、[#132 收口观影增强规格并修订 ADR 与 GLOSSARY](https://github.com/ShiroRikka/Takanashi/issues/132)。
- 决策记录：修订 [ADR-0002](../adr/0002-dual-cast-modes-direct-and-relay.md)（中转投屏边界）与 [ADR-0005](../adr/0005-cms-source-handling-spec.md)（详情元数据字段、手动测速例外）；术语以 `GLOSSARY.md` 为准。
- 范围：`data/detail`、`data/source`、`data/cast`、`data/user`、`data/hls`（新）、`data/speed`（新）、`ui/detail`、`ui/player`、`ui/cast`、`ui/screens`、`ui/settings`、`ui/navigation`、`res/values/strings.xml` 与相关文档。**只定规格，不写产品代码**；实现另开票。
- 基准代码：`main` @ `4a05b77`（v1.0.4）。文中 `文件:行号` 均指该 commit 的现状文件，供实现票定位。
- 素材依据：`docs/research/moontvplus-ad-speed.md` @ `research/moontvplus-ad-speed`；`docs/research/media3-ad-filter.md` @ `research/media3-ad-filter`。
- 已定立场（地图 Notes）：广告过滤 v1 只做内置规则（分片 URI 关键词 + CUE 区间），全局开关；本机播放与中转投屏共用同一纯函数；直投不经过手机无法过滤；投屏方式不默认选中；线路测速仅详情页手动触发，不自动改默认线路；元数据只补 CMS 标准字段，不接豆瓣/TMDB；冲突 ADR 直接修订、保留编号。

## 0. 决策摘要

| 主题 | 定稿 |
|---|---|
| 详情元数据 | 解析 `vod_director`/`vod_actor`/`vod_area`/`vod_lang`/`vod_pubdate` 5 个 MacCMS 标准字段；`MovieDetail` 追加 5 个可空属性；Hero 胶囊不变，新增默认折叠「详细信息」区；多值按 `[,，、/]` 拆分后 ` / ` 连接；缺失宽容省略 |
| 广告过滤纯函数 | 新增 `data/hls/HlsAdFilter.kt`：`filter(text, baseUrl, enabled)` 与带计数的 `filterWithResult`；无 Android 依赖、无 I/O、fail-open；本机 media3 解析器与中转 `LocalRelayProxy` 共用 |
| 广告判定 | 7 关键词（大小写不敏感、只匹配 `#EXTINF` 后 URI 的路径、`/ad/` `/ads/` 独立分段）+ `#EXT-X-CUE-OUT`…`#EXT-X-CUE-IN` 区间；删 `#EXTINF` + 可选显式 `#EXT-X-BYTERANGE` + URI 分片块；结构标签保留；AES-128 隐式 IV、无 `@offset` BYTERANGE、非法 UTF-8、空结果 fail-open |
| 开关与入口 | `UserData.adFilterEnabled` 默认 `true`（默认值不落 JSON）；进程级 `AdFilterPreference` 单一真源；入口「我的 · 播放」设置页开关 + 播放设置浮层开关；「更多」Popup 出现时追加带选中勾的开关行；本机切换立即重载并恢复位置，中转只影响后续拉取 |
| 投屏方式共存 | `CastUiState.mode` 改可空、默认 `null`（不默认选中）；未选方式点设备不投屏并提示 `cast_mode_unselected_hint`；开启过滤时直投说明追加 `cast_direct_no_filter_note` |
| 用户反馈 | 过滤删 ≥1 片时播放页顶部轻提示胶囊「已过滤 %1$d 个广告分片」（2.5s，每集每次加载/每次中转会话只提示一次）；与停止投屏提示共用单一槽位，新提示顶掉旧提示 |
| 线路测速触发（2026-12-23 修订） | 仅影片详情手动触发；对同片全部候选源的全部可播放线路（跨源平铺）第 0 集测速（先 `PlaybackUrls.resolve`，同 URL 去重）；HLS 两阶段、直链单次 Range；`/share/` 线路折叠不可选不测；不自动切线路；无「选最快」按钮 |
| 两阶段探测 | 预检全线路并发 6、每线路 5s（master 两跳共用 5s）、2MB 上限、master 选最高 `BANDWIDTH`；采样并发按线路 3、首片 + 中段片、`Range` 512KB、每请求 5s；TTFB 为启动耗时，中段吞吐为主 |
| 评分与展示 | 吞吐 0–60 + 启动 0–40；有 `BANDWIDTH` 时吞吐 ×8 < BANDWIDTH 封顶 8 分；线路 Tab 双行徽标、不重排；工具条「测速 / 取消测速 / 重新测速 / 选最快」；最快与选最快在整轮结束且成功 ≥2 时出现；结果仅存本次详情会话 |
| 文档与术语 | 修订 ADR-0002 / ADR-0005 / `cms-source-handling.md` / `player-ui-redesign.md`；GLOSSARY 新增 **广告分片**、**广告过滤**、**线路测速**，修订 **中转投屏**；新增 23 个字符串 key 与 1 个图标矢量（`filter_alt`） |
| 测试 | 全部 JVM 单测：表驱动纯函数 + 脚本化假响应/假客户端 + OkHttp `Interceptor` 假响应；不联网、不写仪器测试、不加新测试依赖、不依赖真实时钟 |

### 0.1 收口澄清（前票未直接定，由本规格明确）

1. **「更多」Popup 的广告过滤行（#132 Q1）**：只要「更多」Popup 出现（`moreVisible`）即在其行序末尾追加「广告过滤」行，不新增 `PlayerOverflow` 布尔；行沿用 `PlayerPopupRow` 的选中样式（开启时 `primaryContainer` 底 + 右侧 `check` 勾 + `selected` 语义），左侧 18dp 装饰图标用新增 `filter_alt`；点击切换开关并关闭 Popup。播放设置浮层（常驻入口）也含该开关行。
2. **开关单一真源（Q2）**：新增进程级 `data/user/AdFilterPreference.kt`，持 `StateFlow<Boolean>`；由 `TakanashiApplication` 创建并在启动时从 `UserDataStore` 读一次，显式注入 `SettingsController`、`PlayerController` 并一次性接好 `LocalRelayProxy` provider；任一处切换立即更新流并落盘，三处消费同步。
3. **轻提示单一槽位（Q3）**：停止投屏提示与广告过滤提示共用同一胶囊与同一时刻唯一可见槽位；新提示出现即清掉旧提示；覆盖层出现或投屏 Sheet 打开立即清空；外观与位置沿用 `player-ui-redesign.md` §1.9。
4. **过滤计数与去重（Q4）**：本机解析器回调携带媒体加载代号（`PlayerController` 每次实际 `setMediaItem` 递增），旧代号/重复代号忽略，每代号最多提示一次；中转 `RelayProxy.proxyUrlFor` 增加可选 `onAdFiltered` 回调，`RelayServer` 在每次投屏会话（`retarget`）内只上报首次 `count > 0`；`CastController` 以 `adFilteredEvents` 转给 `PlayerController`。
5. **`player-ui-redesign.md` 同步修订（Q5）**：最小修订 §1.9/§4 轻提示胶囊、§5.2 设置 Sheet、§5.4「更多」Popup、§5.6 投屏 Sheet、§8 字符串、§10 测试清单，并在 §0.2 记录修订来源。
6. **CMS 夹具（Q6）**：`app/src/test/resources/cms/detail-normal.json` 补 5 字段与 `CmsDirtyFixtureRegressionTest` 断言写入实现票，不在本规格收口提交里改测试资源。
7. **ADR 修订写法（Q7）**：ADR-0002 / ADR-0005 保留编号，标题下加修订块，并同步改写正文中直接冲突的句子；原 `Considered Options` 保留。
8. **取消测速后的按钮（Q8）**：取消后未完成线路回 `Idle`、已完成保留、本轮按结束处理（不显示最快/选最快）；此后只要存在任何已测结果且不在测速中，主按钮统一为「重新测速」（清空全部重跑），不提供续测；无任何结果时显示「测速」。
9. **本机切换开关的重载语义（Q9）**：切换前记录当前位置与是否在播；重建媒体源后在 `READY` 时 seek 回原位置；原在播继续播、原暂停保持暂停；重载期间不把瞬时 0 进度写入播放记录。
10. **显式 `@offset` BYTERANGE 广告分片（Q10）**：分片块 = `#EXTINF` + 可选 `#EXT-X-BYTERANGE`（显式 offset）+ URI；关键词只匹配该分片 URI；删广告分片时连同其 `#EXTINF` 与该 `#EXT-X-BYTERANGE` 一并删除；其它结构标签保留；存在无 `@offset` 的 BYTERANGE 时整体 fail-open。

## 1. 详情页 CMS 元数据补全

### 1.1 字段与数据模型

- 新增解析 5 个 MacCMS 标准字段：`vod_director`、`vod_actor`、`vod_area`、`vod_lang`、`vod_pubdate`（MacCMS10 `application/install/sql/install.sql` 与 `application/api/controller/Provide.php` 已核对：`ac=detail|videolist` 返回 `*` 全字段，`ac=list` 不返回这些字段）。
- `MovieDetail`（`data/detail/DetailRepository.kt:28`）在 `remarks` 之后追加 5 个带默认值的可空属性（全部 `String? = null`，现有构造调用点不受影响）：
  - `director`（导演）、`actor`（主演）、`area`（地区）、`language`（语言）、`pubdate`（上映日期）。
- 只认标准字段名，不做别名兼容（不认 `vod_actors` / `vod_region` 等非标准名）；不接豆瓣 / TMDB。

### 1.2 清洗规则

- 统一口径（纯函数，放在 `DetailRepository.kt` 内部或 `data/detail` 同级纯函数）：`stringOrNull()`（只接受 `JsonPrimitive`，`JsonNull` / 缺失 → null）→ 去 HTML 标签（`<[^>]*>`）→ 解码 `&nbsp;` `&amp;` `&lt;` `&gt;` → 空白压缩 → trim → 空串视为缺失（null）。
- JSON 缺失 / `null` / 空白 / 非字符串 → null，不算失败。
- `vod_pubdate` 原样保留为文本，不解析、不格式化日期（数据库为 `varchar(100)` 自由文本，实际值含 `2024-01-01`、`2024`、`2024-01-01(中国大陆)` 等形态）。
- `vod_actor` / `vod_director` 数据层不拆分，保留清洗后原文；拆分与排版留给展示层纯函数。

### 1.3 展示规格

- Hero 元信息胶囊保留现状（`detailMetadata(year, category, remarks)` 不变）；5 个新字段不进 Hero、不在 Hero 重复。
- 新增可折叠「详细信息」区，`DetailScreen` 的 LazyColumn 顺序：Hero → 播放源切换 → 简介 → **详细信息** → 线路 Tab / 选集 → 播放按钮。
- 默认折叠：折叠态只显示标题「详细信息」+ 展开/收起按钮，整行可点；展开后每行「标签：值」，值自动换行、不截断（不做二级展开）。
- 字段行序固定：导演、主演、地区、语言、上映日期；缺失字段整行省略、不留空位。
- 多值（主演、导演、地区）：按 `[,，、/]` 拆分、去空白、丢空项，再用 ` / ` 连接；保留原序不去重。
- 语言、上映日期原样展示。
- 5 个字段全缺失时整区不渲染。
- 换影片或切源后折叠态重置为折叠（`rememberSaveable` 以详情主键为 key）。
- 无障碍：每行合并为一个语义节点，朗读「标签：值」。
- 展示映射纯函数（如 `DetailPresentation.kt` 的 `detailInfoRows(director, actor, area, language, pubdate): List<DetailInfoRow>`，含 `labelRes` 与格式化后的值）供 UI 与单测共用。

### 1.4 字符串资源

- 新增：`detail_info_title`「详细信息」、`detail_info_director`「导演」、`detail_info_actor`「主演」、`detail_info_area`「地区」、`detail_info_lang`「语言」、`detail_info_pubdate`「上映日期」。
- 展开 / 收起复用现有 `detail_synopsis_expand` / `detail_synopsis_collapse`。

### 1.5 既有数据结构影响

- 确认都不动：`Favorite`、`PlayRecord` 不新增字段（无序列化变更）；`DetailController.detailsBySource` 内存缓存直接持有 `MovieDetail`，自动带新字段；搜索模型不变（`ac=list` 本就不返回这些字段）。

### 1.6 文档修订

- ADR-0005 保留编号、文内标注修订：详情元数据字段扩展为 `year/category/remarks` + `director/actor/area/language/pubdate`，缺失宽容。
- `docs/specs/cms-source-handling.md` §2.1「可选字段缺失宽容」清单补 5 字段及清洗口径；§3.3 文件表标注 `MovieDetail` / `DetailRepository` / `DetailPresentation` / `DetailScreen` 变更。
- `app/src/test/resources/cms/detail-normal.json` 夹具补 5 字段（实现票执行）。
- GLOSSARY 不新增术语、**影片详情** 定义不变（字段清单属规格不属词汇表）。

### 1.7 测试点（JVM 单测，不联网）

- `DetailRepositoryTest`：5 字段解析与 trim、HTML 标签 / 实体清洗、缺失 / 空白 / `null` / 非字符串宽容为 null、`vod_pubdate` 原样保留、`vod_actor` 原文不拆分。
- 新增 `DetailInfoTest` 表驱动：多值拆分（`,` `，` `、` `/`）、空项丢弃、` / ` 连接、行序固定、全缺失返回空、折叠区显隐判定。
- `CmsDirtyFixtureRegressionTest`：断言 `detail-normal.json` 的新字段（与夹具同票补）。
- `DetailMetadataTest` 保持不动（Hero 胶囊行为不变）。

## 2. 广告过滤

### 2.1 纯函数与共用方式

- 新增 `app/src/main/java/com/github/shirorikka/takanashi/data/hls/HlsAdFilter.kt`：
  - `data class FilterResult(val text: String, val removedSegments: Int)`；
  - `fun filterWithResult(text: String, baseUrl: String, enabled: Boolean = true): FilterResult`；
  - `fun filter(text: String, baseUrl: String, enabled: Boolean = true): String = filterWithResult(text, baseUrl, enabled).text`。
  - 无 Android 依赖、无 I/O、不联网、不做代理改写；内部 `try/catch` fail-open 返回原文且 `removedSegments = 0`。
- 本机：按 #128 调研结论走自定义 `HlsPlaylistParserFactory` 包装默认解析器（`AdFilteringParser.parse` 里 `HlsAdFilter.filter(text, uri.toString())`），经自定义 `MediaSource.Factory` 注入 `HlsMediaSource.Factory`，`PlayerScreen.kt:209` 创建 ExoPlayer 处接线；只拦 manifest（`DATA_TYPE_MANIFEST`），分片/密钥不经解析器；`AdFilteringParser` 用 `HlsAdFilter.filterWithResult` 取计数，通过回调上报给 `PlayerController`。
- 中转：`LocalRelayProxy.kt:370` 改为先 `HlsAdFilter.filterWithResult(body.string(), finalUrl, enabled)`，再 `rewritePlaylist(filtered.text, finalUrl)`（先过滤再代理改写，广告分片 URL 不进白名单）；`enabled` 每次请求实时读 `AdFilterPreference`。
- 两处共用同一实现，不做双份；过滤必须在 `allowAndProxy` 之前。

### 2.2 输出形态

- 删除广告分片的 `#EXTINF:` 行与紧随的 URI 行（整对丢弃）；不采用 `#EXT-X-GAP`。本机与中转同一输出。
- 分片块 = `#EXTINF` + 可选 `#EXT-X-BYTERANGE`（显式 `@offset`）+ URI；关键词只匹配该分片 URI（标签行不参与匹配）；删广告分片时连同其 `#EXTINF` 与该 `#EXT-X-BYTERANGE` 一并删除；其它结构标签（`#EXT-X-KEY`、`#EXT-X-MAP`、`#EXT-X-DISCONTINUITY`、`#EXT-X-DISCONTINUITY-SEQUENCE`、`#EXT-X-MEDIA-SEQUENCE`、`#EXT-X-TARGETDURATION`、`#EXT-X-ENDLIST`、`#EXT-X-VERSION` 等）原样保留（`DISCONTINUITY` 不无条件删，落在 CUE 区间内也保留）。
- 序号不重编号；输出保留原 URI 行（相对/绝对都不动），解析基准用传入的最终 URL（重定向后）。
- 保留前导 UTF-8 BOM（若输入有）；行尾换行风格尽量保持原样（输出行数与删除一致即可）。

### 2.3 判定规则

- 关键词（7 个，v1 不加词）：`sponsor`、`/ad/`、`/ads/`、`advert`、`advertisement`、`/adjump`、`redtraffic`。
- 匹配口径：大小写不敏感；只匹配 `#EXTINF:` 的下一行 URI 行（含可选 BYTERANGE 时的分片 URI 行），绝不匹配 `#` 标签行与 master 变体行；URI 按 `baseUrl` 解析后**只匹配路径、不含 query**；`/ad/`、`/ads/` 要求路径里是独立分段（段等于 `ad`/`ads`），其余 5 词做路径小写子串匹配；解析失败保留原行、不匹配。
- CUE 区间：`#EXT-X-CUE-OUT`（含 `CUE-OUT-CONT`）到 `#EXT-X-CUE-IN` 之间的媒体分片整段丢弃；CUE 标记行本身删除；未闭合 `CUE-OUT` 丢弃到结尾；嵌套 `CUE-OUT` 重置区间起点；无 `CUE-OUT` 的 `CUE-IN` 忽略（标记行仍按 CUE 标记删除）。
- master playlist（含 `#EXT-X-STREAM-INF`）原样返回（`removedSegments = 0`）；文本去 BOM/空白后不以 `#EXTM3U` 开头 → 原样返回；非 HLS 直链（mp4、`/share/` 等）不经过过滤、行为不变。

### 2.4 安全守卫（fail-open 整体返回原文、不做任何删除，计数 0）

1. 存在 `METHOD=AES-128` 且该 `#EXT-X-KEY` 无显式 `IV=`（删分片会让后续隐式 IV 错位）。
2. 存在省略 `@offset` 的 `#EXT-X-BYTERANGE`（删分片会让后续偏移错位）。
3. 文本非合法 UTF-8 / 解析异常（本机适配器严格解码失败时把原字节交默认解析器；中转若解码出现替换字符或过滤异常则按原文走原代理改写）。
4. 过滤后没有任何媒体分片（含未闭合 CUE 丢到结尾的情况）。
5. `enabled = false` 时原样返回（计数 0）。

### 2.5 开关持久化与单一真源

- `UserData` 新增 `adFilterEnabled: Boolean = DEFAULT_AD_FILTER_ENABLED`（默认 `true`），沿用 `@EncodeDefault(NEVER)`：默认值不写进 JSON，关闭才落 `"adFilterEnabled":false`；旧 JSON 缺字段读为开启；null/损坏回退默认。
- 新增 `data/user/AdFilterPreference.kt`（进程级单一真源，`TakanashiApplication` 创建并只 `start()` 一次）：
  - 持 `val enabled: StateFlow<Boolean>`（初值 `UserData.DEFAULT_AD_FILTER_ENABLED`）；
  - `start()` 从 `UserDataStore` 读一次并更新流；用户已手动切换过则迟到的旧值不覆盖；
  - `setEnabled(enabled)` 立即更新流并异步 `userDataStore.update { it.copy(adFilterEnabled = enabled) }`，持久化失败不撤销本次会话已生效的开关；
  - 注入 `SettingsController`、`PlayerController` 与 `LocalRelayProxy`（经 provider lambda 实时读 `enabled.value`；由 `TakanashiApplication` 启动时一次性接线，Activity 旋转重建不再重设）。
  - 页面/功能控制器由 `MainActivity` 用本次 Activity 的一个父 `SupervisorJob` 派生后台（`Dispatchers.Default`）与主线程（`Dispatchers.Main.immediate`）作用域显式注入；`onDestroy()` 统一取消父作用域，旧播放控制器收集器与搜索/详情/测速后台任务停止；播放记录最终保存与设置/播放偏好等一次性用户数据写入脱离已取消的父 Job 运行至完成，避免退出瞬间丢失最终落盘。`isFinishing` 时先调用进程级 `CastController.stop()` 取消发现、清除面板/设备列表等瞬态状态、停止中转代理、通知并停止控制点、复位投屏状态，再取消 Activity 父作用域；非 `isFinishing` 重建不停止投屏。

### 2.6 入口与交互

- 「我的」：放在「播放」分组，新增带 Switch 一行：标题 `ad_filter_title`「广告过滤」，副标题 `ad_filter_summary`「过滤 HLS 播放列表中的广告分片（本机播放与中转投屏）」；绑定 `SettingsController.adFilterEnabled` / `setAdFilterEnabled`。
- 播放页快捷入口：
  - 常驻的「播放设置」浮层（顶栏设置键打开）新增开关行，与音量/亮度/自动下一集并列（顺序在自动下一集之后）：左侧两行 `ad_filter_title` 15sp + `ad_filter_summary` 11.5sp，右侧 M3 `Switch`；
  - 「更多」Popup 出现时（`moreVisible`）追加一行「广告过滤」：行序在「设置」之后，`PlayerPopupRow` 带 `leadingIcon = FilterAlt`、`isSelected = adFilterEnabled`（开启时高亮 + 勾 + `selected` 语义），点击 `controller.setAdFilterEnabled(!adFilterEnabled)` 并关闭 Popup（§0.1-1）。
- 开关生效时机：
  - 本机播放中切换立即生效：记录切换前位置与是否在播，重建当前媒体源并恢复播放位置（`loadCurrent(reload = true)` 后在 `READY` 时 seek 回原位置；原在播继续播、原暂停保持暂停；重载期间的瞬时 0 进度不写入播放记录）；
  - 中转投屏中切换只影响下一次电视拉取播放列表或重新投屏，不自动重投。

### 2.7 投屏方式与广告过滤共存

- `CastUiState.mode` 改为可空、默认 `null`：投屏 Sheet 打开时直投/中转两个方式胶囊都不选中；未选方式时点设备不发起投屏并提示 `cast_mode_unselected_hint`「请先选择投屏方式」；选过后本次会话保留。
- 开启过滤时，在直投说明/旁注追加 `cast_direct_no_filter_note`「直投不经过手机，不应用广告过滤」。
- 保留直投/中转两种方式，不默认选中任何一种；不自动改投屏方式。
- 同步更新 `CastLogicTest` / `CastControllerTest` 对默认 `Direct` 的断言。

### 2.8 用户可见反馈

- 过滤确实删掉 ≥1 个分片时，手机播放页顶部显示一次轻提示胶囊 `ad_filter_applied_hint`「已过滤 %1$d 个广告分片」（沿用现有轻提示胶囊形态，2.5s 自动消失，不打断播放；同一集同一次播放列表加载只提示一次，播放列表刷新不重复刷屏）；N=0 不提示。
- 中转投屏时同样在手机播放页提示（过滤在手机代理侧，电视端无 UI）。
- 不新增「过滤后无可用分片」错误覆盖层（由守卫 4 回退原文）。
- 计数上报与去重（§0.1-4）：
  - 本机：`PlayerController` 维护 `mediaLoadGeneration`（`loadCurrent` 每次实际下发 `MediaItem` 时递增）；`AdFilterMediaSourceFactory` 在 `createMediaSource(MediaItem)` 时捕获当前代号并交给解析器；解析器回调 `onAdFiltered(generation, count)`；`PlayerController` 忽略旧代号、重复代号与 `count <= 0`，每个代号最多提示一次。
  - 中转：`RelayProxy.proxyUrlFor(mediaUrl, onAdFiltered: ((Int) -> Unit)? = null)`；`RelayServer` 在每次投屏会话（`retarget` 重置）内只上报首次 `count > 0`；`CastController.castRelay` 把回调经自身 `scope` 发到 `adFilteredEvents: SharedFlow<Int>`；`PlayerController` 收集并触发提示。
- 轻提示单一槽位（§0.1-3）：`PlayerUiState` 保留 `castStopHint` 并新增 `adFilterHint: Int?`；设置广告提示时清空 `castStopHint`，设置停止投屏提示时清空 `adFilterHint`；`dismissPlayerHint()` 清空两者；覆盖层出现或投屏 Sheet 打开立即清空两者；停止投屏提示 3s、广告过滤提示 2.5s；显隐谓词按「有任一提示 && !locked && 无覆盖层」。
- 需在播放器状态/事件层记录过滤计数（本机解析器回调与中转 `RelayServer` 过滤结果都需上报），供 UI 展示。

### 2.9 文档与字符串

- ADR-0002：保留编号、文内标注修订——中转投屏边界从「手机仅转发播放流」扩为「转发播放流，并可对播放列表按内置规则做广告过滤与地址改写；不修改分片内容」；Consequences 补「直投不经过手机、不应用过滤」与「投屏方式不默认选中」。
- GLOSSARY：新增 **广告分片**、**广告过滤**；修订 **中转投屏** 定义加入「可过滤播放列表」；保持无实现细节。
- 字符串资源 key：`ad_filter_title`、`ad_filter_summary`、`ad_filter_applied_hint`、`cast_direct_no_filter_note`、`cast_mode_unselected_hint`。
- `player-ui-redesign.md` 同步修订见 §0.1-5。

### 2.10 测试点（JVM 单测，脚本化输入，不联网）

- `HlsAdFilterTest` 表驱动：关键词命中/不命中、路径独立分段 `/ad/`、大小写、query 不参与匹配、CUE 区间/未闭合/嵌套/孤立 CUE-IN、master 透传、非播放列表透传、相对 URI 解析基准、KEY/MAP/DISCONTINUITY 保留、显式 `@offset` BYTERANGE 随广告分片删除、AES-128 隐式 IV 跳过、无 `@offset` BYTERANGE 跳过、空结果回退、非法 UTF-8/BOM、`enabled=false`、计数（删掉分片数 / fail-open 为 0）。
- `AdFilterPreferenceTest`：默认开启、默认值不落 JSON、关闭落盘、旧 JSON 缺字段读开启、null/损坏回退、切换立即更新流、持久化失败不撤销会话值。
- `CastLogicTest` / `CastControllerTest`：`mode` 默认 `null`、未选方式不投、选后保留、直投提示文案分支、`adFilteredEvents` 上报一次。
- 过滤计数反馈的状态单测：同一代号只提示一次、旧代号忽略、N=0 不提示、刷新不重复、与停止投屏提示互斥槽位、覆盖层/投屏 Sheet 清空。
- 本机重载：切换开关重载后恢复位置/播放状态、重载期间不写 0 进度。
- media3 适配层（解析器/工厂）不做 JVM 单测，按真机/集成验证。

## 3. 详情页手动线路测速与线路形态分组（2026-12-23 修订）

> 修订说明：原「线路测速」只在当前播放源内逐条线路测速，与用户目标（比较同片不同播放源）不符。本次改为：**进入详情即拉取同片全部候选源详情、全部可播放线路平铺展示；测速对页面内全部可播放线路逐条探测并标注徽标**。同时撤掉「云播」称谓，按地址形态区分线路。原 §3.1–§3.8 的探测协议/状态模型/评分公式/徽标格式全部沿用，仅改测速对象、展示与生命周期如下。

### 3.0 线路三形态与可播放性（唯一判定口径，不看线路名）

按 `PlaybackUrls.resolve` 后的地址形态判定（`resolve` 前先看 `/share/`）：

| 形态 | 特征 | 本机播放 | 投屏 | 测速 |
|---|---|---|---|---|
| **M3U8** | 路径以 `.m3u8` / `.m3u` 结尾 | 可 | 可（直投/中转） | HLS 两阶段探测 |
| **PLAY** | `/play/<单段>` → 补全 `/index.m3u8` | 可 | 可 | 同 M3U8（测前 resolve；同址去重） |
| **直链媒体** | 扩展名 `.mp4`/`.flv`/`.mkv`/`.webm`/`.avi`/`.mov`/`.m4v` | 可 | 直投可（MIME 按后缀猜 `video/mp4`）；中转按字节转发 | 单次 Range 512KB 探测 |
| **SHARE** | 路径以 `/share/` 开头（HTML 播放页） | 不可 | 不可 | 不测 |

- **无法播放的线路**：含任一 `/share/` 集的线路（整条线路判定，扫描 60 条《游戏人生》详情无混合线路；极端混合也按整条折叠）。
- **可播放线路**：不含任何 `/share/` 集的线路。
- **默认线路**：`defaultLineIndex` 从第 0 条起第一条可播放线路；全部线路都无法播放时没有默认线路（返回 0 但 UI 不选中播放）。
- 不再使用「云播」一词；PLAY 形态的 `xxyun` 实际是 HLS（如 `jinyingyun`），不得按线路名判不可播。

### 3.1 搜索页与详情入口

- 搜索解析：`SearchMovie` 保留 `hasPlayableLines`（可播放线路 > 0）。`parseMovie` 对 `parsePlayLines` 结果计算可播放线路的集数；有解析到线路但全部为无法播放 → `hasPlayableLines = false`、`episodeCount = 0`，条目保留给来源标注；完全没有合法集（含无法播放线路也没有）→ 丢弃。
- 聚合：聚合卡片、默认源、`openEntry`、`openTarget` 的候选源都只用 `hasPlayableLines` 的条目；源过滤条只列有可播放条目的成功源。
- **无法播放的源**：成功返回了非空影片列表但其中没有任何可播放影片（全部条目 `hasPlayableLines = false`）的源，在搜索页 `SourceResultStatusSummary` 中单独一行标注「无法播放的源：%1$s」（与空结果源、疑似搜索不可用源并列，不隐藏）；全部源都无可用结果时同样显示该摘要。
- 详情加载：`open` 立即对当前影片全部候选源（主源 + 候选）并发拉取详情，并发上限 6；每个源独立状态 `Loading / Loaded(detail) / Failed`；失败的源不出现在平铺线路列表，其播放源 chip 标注「源名（加载失败）」且可点击重试。
- 详情页源 chips 保留（主源在前、候选按配置顺序；当前选中源高亮）；拉取失败的候选源也可作为当前选中源（显示错误与重试入口）并仍保留其余 chip。
- 从收藏/续播等无候选入口打开时只有主源（不自动搜索补候选）。

### 3.2 详情页线路区布局

- 所有已加载源的全部**可播放线路**按「播放源配置顺序 → 源内线路顺序」**平铺**为列表（不重排），每行「源名 · 线路名」+ 测速结果徽标；点击一行 = 切到该源并选中该线路（沿用同名集逻辑：优先同名集，否则第 0 集）。
- 线路区上方工具条只有测速控件：`测速` / `测速中 n/m` + `取消测速` / `重新测速`。**移除「选最快」按钮**与 `retestSpeedTest` 之外的选最快操作；不再显示原横向线路 Tab。
- 选中线路下方显示该线路的选集网格与播放按钮（沿用既有 50 集分段与分集点击）。
- 底部可折叠区「**无法播放的线路（N）**」：列全部已加载源的无法播放线路（「源名 · 线路名」），默认收起；展开后置灰不可点击，不参与测速与最快评选；N=0 不渲染。
- 全部线路都无法播放时才展示「无可播放线路」提示，并保留无法播放折叠区。

### 3.3 线路测速触发与范围

- 仅详情页由用户手动触发；范围 = 当前页面全部**可播放线路**（跨全部已加载候选源）的第 0 集；固定第 0 集，与当前选中集无关。
- 测速前对地址调 `PlaybackUrls.resolve`；按 resolve 后的**完整 URL 字符串**全页面去重：同 URL 只发一次探测，所有映射到该 URL 的行共享同一结果徽标；行本身仍各自展示与可选。
- 测速不影响详情缓存、默认线路、播放记录、收藏与投屏；测速失败/不支持不算「播放失败」。
- 未加载完成的源（详情仍 Loading/Failed）不参与本轮测速；已加载源逐出现后随下一轮测速纳入。

### 3.4 探测协议

- **HLS（M3U8 与 resolve 后的 PLAY）**：完全沿用 §3.2 原两阶段协议（预检并发 6、每线路 5s、master 两跳共用 5s、2MB 上限、`#EXTM3U` 判定；媒体列表首片 + 中段片，线路级并发 3、每请求 5s、`Range` 512KB、首片失败不测中段；请求头 Android Chrome UA + origin Referer + `Accept: */*` 无 Cookie；相对地址按最终 URL 解析；BYTERANGE 起点、直播快照、加密分片不解密等不变）。
- **直链媒体（扩展名形态）**：不做播放列表预检；对第 0 集地址发单次 `Range: bytes=0-524287`（`ByteRange(0, 512KB)`）请求；启动耗时 = TTFB，吞吐 = 读取字节 ÷（读完 − 首字节），读满 512KB 或 EOF 即停（服务端忽略 Range 返回 200 同样流式读满 512KB 即停）；0 字节/非 2xx/网络异常 → 无法访问；5s 超时 → 超时；不重试；不请求密钥。
- **OTHER（非 `/share/`、非直链扩展名）**：仍先做播放列表预检；非 `#EXTM3U` → 不支持测速。
- **SHARE**：不进入测速（UI 上已折叠且不可选）；runner 兜底：`/share/` → 不支持测速，不发请求。
- 取消在途测速时同步取消底层请求；并发与超时常量沿用（预检 6、采样 3、5s）。

### 3.5 评分与最快标记

- 评分公式不变：吞吐分 0–60 + 启动分 0–40；有 master `BANDWIDTH` 时启用「吞吐 ×8 < BANDWIDTH 则吞吐分封顶 8」护栏；直链媒体无 BANDWIDTH 护栏。
- 最快标记：仅整轮结束（全部待测 URL 到终态、非测速中、未取消）且**成功 URL ≥ 2 个**时出现；成功 URL 中总分最高 → 吞吐更高 → 启动更短 → URL 字典序最小 者为最快 URL；所有映射到该 URL 的线路行徽标前加「最快 ·」前缀。**不提供「选最快」按钮**，由用户自行点选线路。
- 失败与不支持不参与评分与最快评选。

### 3.6 展示文案与状态派生

- 徽标文案沿用：测速中「测速中…」；成功「`320ms · 1.2MB/s`」（启动毫秒整数；吞吐 ≥1024KB/s 用 MB/s 一位小数，否则 KB/s 取整）；失败「超时」/「无法访问」；不支持「不支持测速」；最快前缀「最快 ·」。
- 工具条主按钮：无任何测速结果（当前待测 URL 集合内均无终态）且未测速 → 「测速」；测速中 → 「测速中 n/m」（n = 已到终态的唯一 URL 数，m = 唯一 URL 总数）+ 「取消测速」；只要当前待测 URL 内存在任一终态结果且未测速 → 「重新测速」（清空全部结果并重跑）。
- 无障碍：平铺线路行语义朗读「源名，线路名，状态/结果」；无法播放线路行禁用语义。

### 3.7 生命周期与缓存

- 测速结果按 `resolve` 后 URL 存于 `DetailController` 内存（仅本次详情会话）；同 URL 共享。
- `open`（新影片/重开）与 `failOpen`：取消在途测速并清空结果、清空详情缓存与源状态。
- 切源、选线、选集：不取消在途测速、保留已完成结果。
- 单源重试（`retry` / 点击加载失败源）：只重新拉该源详情；已加载的测速结果保留（按 URL 键，旧 URL 不匹配自动不展示）。
- 离开详情路由（含进入播放页）：立即取消在途测速（已完成保留）；返回同一影片仍可见；取消后本轮按结束处理，不显示最快、未完成 URL 回待测，主按钮为「重新测速」。
- 「取消测速」：同离开路由语义。「重新测速」：取消在途 → 清空全部结果 → 重新收集当前全部可播放线路的唯一 URL 重跑。
- 状态模型：`DetailUiState` 含每源加载状态、当前选中源/线路/集、`lineSpeedResults: Map<String, LineSpeedState>`（键为 resolve 后 URL）、`speedTestActive`、`speedTestCanceled`；平铺线路与无法播放线路为派生列表。

### 3.8 文档与测试

- 词表修订见 `GLOSSARY.md`；ADR-0005 修订块同步；新增 ADR-0013。
- 测试点见 `docs/specs/cms-testing.md` 与 §5：覆盖线路形态分类与 `defaultLineIndex`、搜索解析 `hasPlayableLines`、无法播放源标注与聚合排除、多源详情并行加载与单源失败重试、平铺线路选择、无法播放折叠、跨源全线路测速、resolve 后 URL 去重共享结果、直链单次 Range 探测、最快标记与取消/重开/离开生命周期。

## 4. 文件级变更清单

### 4.1 `data/detail` 与元数据

| 文件 | 变更 |
|---|---|
| `data/detail/DetailRepository.kt` | `MovieDetail` 追加 `director`/`actor`/`area`/`language`/`pubdate`（均 `String? = null`）；`parseDetail` 解析 5 个 CMS 字段并做 HTML/实体/空白清洗；`vod_pubdate` 原样保留；`vod_actor`/`vod_director` 不拆分 |
| `ui/detail/DetailPresentation.kt` | `detailMetadata` 不变；新增 `DetailInfoRow` 与 `detailInfoRows(...)` 纯函数（多值拆分、` / ` 连接、固定行序、缺失省略） |
| `ui/screens/DetailScreen.kt` | Hero 胶囊不变；新增可折叠 `DetailInfoSection`（默认折叠、整行可点、每行合并语义）；LazyColumn 在简介与线路 Tab 之间插入「详细信息」item；折叠态按详情主键重置；同时承接 §4.4 测速 UI |
| `app/src/test/resources/cms/detail-normal.json` | 补 5 字段（实现票执行，与 `CmsDirtyFixtureRegressionTest` 断言同票） |

### 4.2 `data/hls`、`data/user`、`ui/player`、`ui/cast`、`data/cast`（广告过滤）

| 文件 | 变更 |
|---|---|
| `data/hls/HlsAdFilter.kt`（新增） | 纯函数 `filter` / `filterWithResult`；关键词、CUE 状态机、分片块删除、结构标签保留、5 条 fail-open 守卫 |
| `data/user/UserData.kt` | 新增 `adFilterEnabled: Boolean = DEFAULT_AD_FILTER_ENABLED`（`true`）、`DEFAULT_AD_FILTER_ENABLED` 常量、`@EncodeDefault(NEVER)` |
| `data/user/AdFilterPreference.kt`（新增） | 进程级单一真源：`enabled: StateFlow<Boolean>`、`start()`、`setEnabled()`；立即更新流并落盘；旧值迟到不覆盖 |
| `ui/settings/SettingsController.kt` | 注入 `AdFilterPreference`；暴露 `adFilterEnabled: StateFlow<Boolean>` 与 `setAdFilterEnabled(Boolean)` |
| `ui/screens/MineScreen.kt` | 「播放」分组新增带 Switch 的「广告过滤」行（`ad_filter_title` + `ad_filter_summary`） |
| `ui/player/AdFilterMediaSourceFactory.kt`（新增） | `AdFilterMediaSourceFactory`、`AdFilteringHlsPlaylistParserFactory`、`AdFilteringParser`；按 `Util.inferContentTypeForUriAndMimeType` 路由 HLS/其它；只拦 manifest；严格 UTF-8 解码失败原字节透传；捕获加载代号并回调计数；转发 `MediaSource.Factory` 全部 setter |
| `ui/player/PlayerLogic.kt` | `PlayerUiState` 新增 `adFilterEnabled`、`adFilterHint: Int?`；新增纯函数 `setAdFilterEnabled`、`showAdFilterHint`、`dismissPlayerHint`（清两提示）；`CastStopHint` 保留 |
| `ui/player/PlayerChromePolicy.kt` | 轻提示显隐谓词扩展为「有任一提示 && !locked && 无覆盖层」（`shouldShowPlayerHint` 或扩展 `shouldShowCastStopHint`） |
| `ui/player/PlayerController.kt` | 注入 `AdFilterPreference` 并观察同步 `adFilterEnabled`；`setAdFilterEnabled` 落盘并在本机已加载时重载当前媒体源、恢复位置/播放状态、重载期间不写 0 进度；维护 `mediaLoadGeneration` 与 `onAdFiltered(generation, count)` 去重；收集 `castController.adFilteredEvents` 触发提示；`dismissPlayerHint` |
| `ui/screens/PlayerScreen.kt` | `ExoPlayer.Builder(context).setMediaSourceFactory(AdFilterMediaSourceFactory(...)).build()`；设置浮层新增开关参数；「更多」Popup 新增广告过滤行；投屏 Sheet 新增未选方式提示/直投过滤旁注；轻提示胶囊展示广告过滤文案与 2.5s 计时；覆盖层/投屏 Sheet 清空两种提示 |
| `ui/screens/player/PlayerPanels.kt` | `PlayerSettingsPanel` 增第 4 行广告过滤 Switch；`PlayerMorePopup` 末尾追加广告过滤行（带选中勾/`selected` 语义/`FilterAlt` 图标）；`PlayerCastSheet` 支持 `mode: CastMode?`（两胶囊均不选中、未选时说明区/横幅显示 `cast_mode_unselected_hint`、直投说明在开启过滤时追加 `cast_direct_no_filter_note`） |
| `ui/screens/player/PlayerOverlays.kt` | 轻提示胶囊内容改为接收当前提示文案（停止投屏两种文案 / `ad_filter_applied_hint` 格式化），外观与动效不变 |
| `ui/cast/CastLogic.kt` | `CastUiState.mode: CastMode? = null`；新增 `modeUnselectedHint: Boolean = false`；`open`/`selectMode` 清提示；未选方式点设备不投屏并置提示；`ActiveCast.mode` 保持非空 |
| `ui/cast/CastController.kt` | `castTo` 在 `mode == null` 时不发起投屏、置提示；`selectMode` 清提示；`castRelay` 向 `proxyUrlFor` 传 `onAdFiltered` 回调并发出 `adFilteredEvents`；进程级实例的 `stop()` 统一停止中转代理、通知并停止控制点、复位投屏状态（退出应用清理入口） |
| `data/cast/RelayProxy.kt` | `proxyUrlFor(mediaUrl: String, onAdFiltered: ((Int) -> Unit)? = null): String?` |
| `data/cast/LocalRelayProxy.kt` | 接收实时 `adFilterEnabled` provider（`TakanashiApplication` 启动时一次性接线）；`proxyToUpstream` 先 `HlsAdFilter.filterWithResult(body.string(), finalUrl, enabled)` 再 `rewritePlaylist(result.text, finalUrl)`；每次会话只上报首次 `count > 0` 给 `onAdFiltered`；`retarget` 重置会话上报状态；退出应用时由进程级 `CastController.stop()` 停止 |
| `TakanashiApplication.kt` | 进程级组合根：持有唯一 `UserDataStore` / `RuleStore`、`AdFilterPreference`（创建并启动一次）、进程级 `CastController`（装配 `JupnpDlnaCastApi.shared` 与 `LocalRelayProxy.shared`）与 `AppUpdateController`；启动时一次性设置 `LocalRelayProxy` 的 provider；进程作用域不随 Activity 销毁取消 |
| `MainActivity.kt` | 从 `TakanashiApplication` 取用进程级 `UserDataStore` / `RuleStore` / `AdFilterPreference` / `CastController` / `AppUpdateController`，不再创建这些实例或重设中转代理 provider，也不保存中转代理字段；用一个父 `SupervisorJob` 派生后台与主线程作用域显式注入创建的页面/功能控制器（`SettingsController`、`PlayerController` 显式注入 `AdFilterPreference`）；`onDestroy()` 统一取消 Activity 父作用域（一次性用户数据最终写入脱离已取消的父 Job 完成），`isFinishing` 时先调用进程级 `CastController.stop()`（取消发现并复位投屏状态与瞬态 UI）再取消，非 `isFinishing` 重建不停止投屏 |
| `ui/player/PlayerIcons.kt` | 新增 `FilterAlt("filter_alt")` 与「更多 Popup 广告过滤行」槽位（18dp 装饰，CD null）；矢量名 23 / 落位 25 |

### 4.3 `ui/screens/player` 与投屏面板（与 §4.2 重叠项见上）

- `PlayerPanels.kt`、`PlayerScreen.kt`、`PlayerOverlays.kt` 的投屏/设置/更多/轻提示改动见 §4.2 表。

### 4.4 `data/speed`、`ui/detail`、`ui/screens/DetailScreen`（线路测速）

> 2026-12-23 修订：`LineSpeedTestRunner` 增加直链媒体单次 Range 探测；`DetailController` 改为 `open` 并发拉取全部候选源详情（每源独立状态、并发上限 6）、平铺派生全部可播放线路与无法播放线路、测速键改为 resolve 后 URL 并去重、移除 `selectFastestLine`；`DetailScreen` 用平铺线路列表 + 底部折叠「无法播放的线路（N）」替换横向线路 Tab 与「选最快」按钮；`SearchRepository`/`SearchAggregation`/`SearchUiState`/`SearchScreen` 增加 `hasPlayableLines` 过滤与「无法播放的源」标注；`PlayLines.kt` 增加 `PlayLine.isUnplayable()` 并收紧 `defaultLineIndex`。

| 文件 | 变更 |
|---|---|
| `data/speed/SpeedProbeClient.kt`（新增） | 测速网络 seam：`fetchPlaylist(url)` → 成功（文本、最终 URL）/ 超时 / 无法访问；`probeSegment(url, range)` → 成功（TTFB、吞吐、读取字节）/ 超时 / 无法访问；纯数据结果类型 |
| `data/speed/OkHttpSpeedProbeClient.kt`（新增） | OkHttp 实现：Android Chrome UA + origin Referer + `Accept: */*`；跟随重定向最多 20；5s 超时；2MB 文本上限；`Range` 512KB；200 忽略 Range 流式读满 512KB/EOF 即停；协程取消取消 Call；不请求密钥不解密；0 字节判无法访问 |
| `data/speed/LineSpeedTest.kt`（新增） | 纯逻辑：`/share/` 与直链扩展名分类、m3u8 解析（master 最高 BANDWIDTH 变体、媒体分片、BYTERANGE 绝对起点/省略 @offset、直播快照、无分片/非 HLS 判定）、首片/中段片选择、状态 sealed、评分与最快并列、徽标格式化、工具条状态派生（进度、是否显示最快/选最快、主按钮文案） |
| `data/speed/LineSpeedTestRunner.kt`（新增） | 编排：阶段一并发 6、每线路 5s（master 两跳共用）；阶段二按线路并发 3、首片后中段、每请求 5s；渐进回调、取消；注入 `SpeedProbeClient` |
| `ui/detail/DetailController.kt` | 注入 `LineSpeedTestRunner`；`DetailUiState` 增 `lineSpeedResults: Map<Int, LineSpeedState>` 与测速轮次/取消态；新增 `startSpeedTest` / `cancelSpeedTest` / `retestSpeedTest` / `selectFastestLine` / `cancelSpeedTestOnLeave`；`open`/`selectSource`/`retry` 取消并清空；`selectLine`/`selectEpisode` 保留 |
| `ui/screens/DetailScreen.kt` | `LineTabs` 双行 56dp + 结果徽标（`labelSmall`，最快前缀）；上方工具条（测速/测速中 n/m + 取消测速/重新测速、选最快）；`DisposableEffect` 离开路由调用 `cancelSpeedTestOnLeave()`；无障碍语义「线路名，状态/结果」；折叠详细信息区见 §4.1 |
| `ui/navigation/TakanashiNavHost.kt` | 详情页与播放页切换保持现有导航；`DetailController` 注入 `LineSpeedTestRunner`（在 `MainActivity` 构造并传入） |

### 4.5 `ui/player/PlaybackUrls.kt` / `data/source/PlayUrlShape.kt`

- 不改逻辑；测速直接复用 `PlaybackUrls.resolve`、`PlayUrlShape.isSharePageUrl`。

### 4.6 字符串与文档

| 文件 | 变更 |
|---|---|
| `app/src/main/res/values/strings.xml` | 新增 23 个 key：元数据 6（`detail_info_title`、`detail_info_director`、`detail_info_actor`、`detail_info_area`、`detail_info_lang`、`detail_info_pubdate`）；广告过滤 5（`ad_filter_title`、`ad_filter_summary`、`ad_filter_applied_hint`、`cast_direct_no_filter_note`、`cast_mode_unselected_hint`）；测速 12（§3.5 列表） |
| `GLOSSARY.md` | 新增 **广告分片**、**广告过滤**、**线路测速**；修订 **中转投屏** 定义加入可过滤播放列表；保持无实现细节 |
| `docs/adr/0002-dual-cast-modes-direct-and-relay.md` | 标题下加修订块；改写「仅转发播放流」为中转可过滤/改写播放列表；Consequences 补直投不过滤、投屏方式不默认选中 |
| `docs/adr/0005-cms-source-handling-spec.md` | 标题下加修订块；补详情元数据字段扩展；补「不做自动预检；详情页可按需手动线路测速，测速失败不计入播放失败」 |
| `docs/specs/cms-source-handling.md` | §2.1 可选字段清单补 5 字段与清洗口径；§2.3 加手动测速例外注记；§3.3 文件表标注 `MovieDetail` / `DetailRepository` / `DetailPresentation` / `DetailScreen` 变更 |
| `docs/specs/player-ui-redesign.md` | §0.2 加修订说明；§1.9/§4 轻提示胶囊扩为广告过滤提示与单一槽位；§5.2 设置 Sheet 第 4 行；§5.4「更多」Popup 广告过滤行；§5.6 投屏 Sheet 可空方式/未选提示/直投不过滤旁注；§8 字符串增补 5 key；§10 测试清单更新 `CastLogicTest`/`CastControllerTest`/`PlayerIconsTest` |
| `docs/specs/viewing-enhancements.md` | 本文件 |

## 5. 测试要求

- 全部 JVM 单测；**不联网、不写仪器测试、不加新测试依赖、不依赖真实时钟**（`runTest` 虚拟时间 + 注入假时钟/假客户端）。
- 纯函数表驱动优先；网络层用 `ScriptedSourceApi` / 脚本化 `SpeedProbeClient` / OkHttp `Interceptor` 假响应；控制器用假仓储/假测速器/假 `RelayProxy`。
- 新增/扩展测试文件：
  - `data/hls/HlsAdFilterTest.kt`（新）
  - `data/user/AdFilterPreferenceTest.kt`（新）
  - `data/speed/LineSpeedTestTest.kt`（新）
  - `data/speed/OkHttpSpeedProbeClientTest.kt`（新）
  - `data/speed/LineSpeedTestRunnerTest.kt`（新）
  - `ui/detail/DetailInfoTest.kt`（新）
  - `ui/detail/DetailControllerSpeedTest.kt`（新）
  - `data/detail/DetailRepositoryTest.kt`（扩展）
  - `data/CmsDirtyFixtureRegressionTest.kt`（扩展，与夹具同票）
  - `ui/cast/CastLogicTest.kt` / `ui/cast/CastControllerTest.kt`（扩展，默认 `null`、未选不投、直投提示、`adFilteredEvents`）
  - `ui/player/PlayerControllerTest.kt`（扩展，开关重载恢复位置、计数去重、提示互斥）
  - `ui/player/PlayerChromePolicyTest.kt`（扩展，提示显隐谓词）
  - `ui/player/PlayerIconsTest.kt`（扩展，23 矢量 / 25 落位）
  - `ui/player/PlayerCastCoexistenceLogicTest.kt`（适配 `RelayProxy` 新签名）
- 每个 §4 变更点至少一个断言；`./gradlew test` 保持通过。

## 6. 遗留问题（不在本规格）

- 实现落地、真机/集成验证与发版（另行开票）。
- 自定义去广告脚本/正则、画面硬编码广告识别、`#EXT-X-DATERANGE` Apple interstitial、LL-HLS 增量更新专门支持、`#EXT-X-GAP` 方案。
- 豆瓣/TMDB/外部元数据源、弹幕、评论、片头片尾跳过、集数标题过滤、数据导出。
- 把「默认线路」改成自动选最快（不自动切）；测速跨播放源、测速自动刷新直播列表。
- 源健康检查/自动体检、`/share/` 页解析与 WebView/外部播放器（沿用既有范围）。
- `player-ui-redesign.md` 中与本次无关的播放页其它遗留项保持原样。
