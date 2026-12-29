# CMS 源处理测试方案与回归夹具（Takanashi）

- 来源：wayfinder 地图 #53 / 决策票 #64「定稿 CMS 源处理测试方案与回归夹具」。
- 决策记录：ADR-0005；主规格 `docs/specs/cms-source-handling.md`（本文补其 §4 测试要求）。术语以 `GLOSSARY.md` 为准。
- 范围：`data/source`、`data/search`、`data/detail` 及直接依赖（`PlaybackUrls`、`DetailController`、`SearchController`、规则变更处缓存失效接线）的 **JVM 单测方案与回归夹具约定**；只定方案，不写测试代码。路径沿用当前 FreeTV 包名/目录（全量改名归 #62）。
- 依据：#55 现状盘点 §6（现有 300+ 测试全为内联 JSON、无 `resources/`、无仓储级真实脏响应夹具）。

## 0. 决策摘要

| 主题 | 决策 |
|---|---|
| 夹具形态 | 混合：新增 `app/src/test/resources/cms/` 收一小批「真实脏响应形状」夹具，表驱动回归；既有内联 JSON 不动，纯函数/合成场景仍内联 |
| 夹具来源 | 全部手写/裁剪的**合成脏响应**，彻底脱敏：不搬运真实采集站响应，不含真实源域名、片源 URL 或片名 |
| 夹具编码 | 资源只存 UTF-8 文本；GBK / BOM 等字节变体由测试助手 `CmsFixtures` 现场生成，git 不放二进制；命名 `<kind>-<quirk>.json`，`kind` ∈ `search` / `detail` |
| 分层矩阵 | 纯函数直测；仓储经 `ScriptedSourceApi`；控制器经假仓储；脏夹具表驱动回归单列 `CmsDirtyFixtureRegressionTest` |
| 时钟与网络 | 全程无真实时钟、不联网：`runTest` 虚拟时间 + `ScriptedSourceApi.delaysMillis`；缓存 TTL 用注入 `nowMillis`；容量淘汰把 `cacheCapacity` 加为构造参数（默认 500） |
| 本地 HTTP 假服务 | 保留 `OkHttpSourceApiTest` 的 OkHttp `Interceptor` 模式，不引 MockWebServer 新依赖；只留解码接线、请求头、非 2xx、取消用例 |
| CI 与约束 | 维持 `./gradlew test`；§3 每个变更点至少一个 JVM 单测；不联网、不加新测试库、不写仪器测试；测试文件跟被测类命名 `XxxTest.kt` |

## 1. 分层矩阵（规格 §3 变更点 → 测试）

### 1.1 纯函数 JVM 单测（直接调用，不经仓储）

| 对象 | 测试文件 | 覆盖点 |
|---|---|---|
| `CmsTextDecoder`（新增） | `data/source/CmsTextDecoderTest.kt`（新） | `charset` 头优先；无 charset 严格 UTF-8 成功；非法 UTF-8 回退 GB18030；去前导 `\uFEFF`；`trim()`；空字节；非法/未知 charset 名回退 UTF-8→GB18030 路径 |
| `CoverUrl` | `data/source/CoverUrlTest.kt`（既有） | 不变：绝对/协议相对/相对/脏值/非 http/双斜杠 |
| `ImageRequestHeaders` | `data/source/ImageRequestHeadersTest.kt`（既有） | 不变 |
| `CmsUrls` | `data/source/CmsUrlsTest.kt`（既有） | 不变（主/旧契约、`build`、`?url=` 内层编码） |
| `SearchRelevance` | `data/search/SearchRelevanceTest.kt`（扩展） | 评分与排序不变；**精确匹配过滤改为「任一源条目规整片名包含规整关键词」**：卡片首标题不匹配但同片其他源标题匹配时保留、多源混合、规整关键词为空全保留、关闭全展示 |
| `SearchAggregation` | `data/search/SearchAggregationTest.kt`（扩展） | `defaultEntry` 只在 `hasDetail` 条目中选集数最多（并列配置序）；整卡无 `hasDetail` 时退回旧规则且保留展示；`openEntry(sourceFilter)` 过滤源无 `hasDetail` 时退回默认源；`openTarget.candidates` 仅 `hasDetail` 条目；`posterCandidates` 随交接；修订（地图 #159 / 票 #162）：§1.7 规整片名两张样例表（必须合并 / 必须不合并）与已知碰撞落成表驱动单测；空规整片名条目丢弃；空规整关键词边界（精确匹配不过滤、疑似不可用源不判定、搜索历史不记录） |
| `parsePlayLines` / `isPlayableUrl` / `isSharePageUrl` / `defaultLineIndex` | `data/detail/PlayUrlParserTest.kt`（扩展） | `集名$地址` 地址须 http(s) 且无空白，相对/无 scheme/`ftp:` 丢弃；裸 URL 分支同规则；`/play/`、`/share/` 均保留为可播地址；集名 trim + 连续空白压单空格、清洗后为空自动 `第N集`（N 按该线路已保留集序号从 1）；线路名 trim、空名/纯分隔符丢；`$$$` 与 `###` 混用；`isSharePageUrl` 路径前缀（忽略大小写、`?`/`#` 前）；`defaultLineIndex` 跳过仅含 `/share/` 的线路、全 `/share/` 或无线路返回 0 |
| `PlaybackUrls.resolve` | `ui/player/PlaybackUrlsTest.kt`（既有） | 不变：`/play/<单段>` 补 `/index.m3u8`、`/share/` 原样、非 http 原样 |

### 1.2 仓储级端到端单测（`ScriptedSourceApi` 驱动，无网络）

| 对象 | 测试文件 | 覆盖点 |
|---|---|---|
| `SearchRepository` 解析与失败分类 | `data/search/SearchRepositoryTest.kt`、`data/search/SearchMovieParsingTest.kt`（扩展） | 根非对象 → `ParseError`；`list` 缺失/null/空 → 成功空结果并回退旧契约（主契约）；`list` 非数组 → `ParseError`（旧契约不可解析亦 `ParseError`）；条目非对象/缺或空 `vod_name`/0 集 → 跳过；四类失败分类不变 |
| `SearchRepository` 独立超时 | `data/search/SearchRepositoryTimeoutTest.kt`（新） | 主契约网络错误/非 2xx/超时 → 不回退旧契约、只发 1 个请求；主契约不可解析/`list` 缺失 → 回退旧契约且**另起 8s**（虚拟总耗 16s 仍成功）；主契约慢+旧契约慢各自超时；单源慢不拖累他源；协程取消传播 |
| `SearchRepository` 缓存 | `data/search/SearchRepositoryPagingAndCacheTest.kt`（扩展） | 缓存键 `(ruleId, api, keyword, page)`：同 api 不同 ruleId 互不命中；`invalidateRule(ruleId)` 只清该规则（含其全部页）、不伤他规则；TTL 10 分钟边界用假时钟；只缓存成功页（含成功空结果），失败不缓存；容量淘汰注入 `cacheCapacity = 2` 验「先清过期、再淘汰最早过期」；规则启用/禁用/排序不影响缓存 |
| `DetailRepository` | `data/detail/DetailRepositoryTest.kt`（扩展） | 解码走 `CmsTextDecoder`（GBK/BOM 脏夹具）；主 `ac=videolist&ids=` 失败回退一次 `ac=detail&ids=`；`vod_id` 字符串内容 trim 后相等（字符串/数字字面量、大整数不失真）；`vod_name` 空/`list` 空/首条目非对象 → 失败；不校验 `code`；id 空白直接失败不发请求；两次尝试各自独立 8s、最坏 16s；首次失败为 suppressed；`vod_play_url` 缺失/全脏 → 0 线路且详情成功、`playable = false` |
| 规则变更失效接线 | `RuleStore` / 规则控制器测试（随 #59 实现落地） | 安装 / 覆盖更新 / 删除 → 调 `searchRepository.invalidateRule(ruleId)`（用真实 `SearchRepository` + `ScriptedSourceApi` 断言重发请求）；启用/禁用/排序不调用 |

### 1.3 控制器（假仓储/假数据，无网络无 Android 依赖）

| 对象 | 测试文件 | 覆盖点 |
|---|---|---|
| `DetailController` | `ui/detail/DetailControllerTest.kt`（扩展） | 内存缓存键 `(ruleId, vodId)`、候选去重与 `matches` 同键；加载/切源成功 `selectedLineIndex = defaultLineIndex(lines)`、集下标取该线第 0 集；`posterCandidates` 打开写入、切源不清、新开重置、收藏/继续观看打开为空候选；有效封面候选 = 详情封面 + 卡片候选去重 |
| `SearchController` | `ui/search/SearchControllerAggregationTest.kt`（扩展） | 打开详情时把卡片 `posterCandidates` 随候选一并交接 |
| `SearchController` 失败源重试 | `ui/search/SearchControllerTest.kt` | 单源重试只请求目标源第 1 页并原位替换；「全部重试」对全部失败源逐个发一次请求、非失败源不重试、重试中重复触发不叠加请求、仍失败保留各自原因、新搜索代次失效迟到结果 |
| 详情页封面回退 | `ui/components/PosterFallbackStateTest.kt`、`ui/detail/DetailScreenStateTest.kt`（扩展） | 详情封面缺失直接用卡片候选；按列表顺序回退、全失败延迟 2s 重试首项一次、仍失败占位 |
| 导航交接 | 随 `ui/navigation/FreeTvNavHost.kt` 的测试（可复用现有导航骨架测试缝） | 路由参数不变、内存交接同址携带 `posterCandidates`；不写仪器测试 |

### 1.4 脏夹具表驱动回归（新增）

`data/source/CmsDirtyFixtureRegressionTest.kt`（新）：逐夹具读取 `cms/` 资源，分别喂进 `SearchRepository`（经 `ScriptedSourceApi` 或 `parseMovies`）与 `DetailRepository` / `parsePlayLines`，用一张表断言「输入夹具 → 期望结果（成功空 / 解析失败 / 具体条数与字段）」，确保每条脏形状都有端到端落点而非只测解析片断。

## 2. 回归夹具

### 2.1 目录与命名

- 目录：`app/src/test/resources/cms/`（Gradle JVM 单测 classpath 直接可读）。
- 命名：`<kind>-<quirk>.json`；`kind` ∈ `search` / `detail`（播放行脏串内嵌在 search/detail 夹具的 `vod_play_from`/`vod_play_url` 中，不单列 `playurl` 种类）。
- 所有夹具为 **UTF-8 文本**、仅含 JSON 响应体；`Content-Type` 由测试按用例指定（夹具不配 sidecar 文件）。

### 2.2 来源与脱敏约定

- **只用手写/裁剪的合成脏响应**：字段名、结构、脏字节形态对齐真实采集站，但数值与文本自拟。
- 域名一律 `*.example.test`（如 `https://api.example.test`、`https://pic.example.test/cover.jpg`、`https://cdn.example.test/vod/index.m3u8`、`https://api.example.test/play/abc123`、`https://api.example.test/share/xyz`）。
- 不出现真实采集站域名、真实 `api.php` 主机、真实播放地址、真实片名/演员/封面 URL。
- 新增夹具需在 PR 说明其对应的规格变更点；评审时检查脱敏。

### 2.3 字节级变体助手

`data/source/CmsFixtures.kt`（测试源码，非资源）：从 classpath 读 `cms/<name>` 返回 `String`；另提供字节变体：

- `gbk(name)`：把 UTF-8 文本按 `Charset.forName("GBK")` 编码为 `ByteArray`；
- `withUtf8Bom(name)`：UTF-8 文本字节前加 `EF BB BF`；
- `detail`/`search` 夹具同名可复用。

测试助手只负责「UTF-8 文本 → 目标字节」，不改变内容；解码断言走 `CmsTextDecoder` / `OkHttpSourceApi`。

### 2.4 首批夹具清单

| 夹具 | 形状 / 脏点 | 主要落点 |
|---|---|---|
| `search-typical.json` | 正常搜索结果：`code/pagecount/list`，2 条带完整 `vod_name`/`vod_id`/`vod_pic`/`vod_year`/`vod_remarks`/`vod_play_from`/`vod_play_url`，`pagecount: 2` | 基线；GBK / BOM 变体源；分页基线 |
| `search-gbk.json` | 中文标题/备注的正常响应（测试现场转 GBK 字节，配 `Content-Type: text/html; charset=gbk` 与无 charset 两路） | `CmsTextDecoder`、`OkHttpSourceApiTest`、`DetailRepositoryTest` 解码接线 |
| `search-utf8-bom.json` | 同一形状（测试现场前置 UTF-8 BOM） | 去 BOM 接线 |
| `search-html-challenge.json` | HTTP 200、反爬 HTML（如 `<html><body>Just a moment...</body></html>`） | 主契约不可解析 → 回退旧契约；旧契约同样不可解析 → `ParseError` |
| `search-closed.json` | HTTP 200、纯文本 `closed`（非 JSON） | 同上一行：不可解析分类 |
| `search-list-missing.json` | 根对象无 `list` 键（`{"code":1,"pagecount":3}`） | 主契约回退旧契约；旧契约下为成功空结果 |
| `search-list-null.json` | `{"code":1,"list":null}` | 同「缺失」 |
| `search-list-not-array.json` | `{"code":1,"list":{"vod_name":"x"}}` | `ParseError`（不再当空结果） |
| `search-big-vod-id.json` | `vod_id` 为 20 位整数（如 `71234567890123456789`）与字符串混排，含 `vod_year` 非四位 | 按原始字符串内容读取，大整数不失真；年份非四位丢弃 |
| `search-zero-episodes.json` | `list` 非空但条目 `vod_play_url` 为空/全脏（0 集） | 条目被过滤 → 成功空结果、不回退旧契约、不标失败 |
| `search-mixed-separators.json` | `vod_play_from` / `vod_play_url` 同时含 `$$$` 多线路、`###` 分隔、线路名内嵌 `线路名$…`、空线路名、裸 URL 分集、空集名、非 http(s) 地址 | `parsePlayLines` 混合分隔、裸 URL 自动 `第N集`、地址校验丢弃、线路丢弃 |
| `search-share-and-play.json` | 线路含 `/play/<单段>`、`/share/<id>`、普通 `.m3u8` 与 `/share/`-only 线路 | `/play/` 补全、`/share/` 保留可播、`defaultLineIndex` 跳过 `/share/`-only |
| `detail-typical.json` | 正常详情：`list` 单条目，`vod_id` 与请求一致，含封面/简介 HTML/年份/分类/备注/多线路 | 详情基线；GBK/BOM 变体源 |
| `detail-id-mismatch.json` | 首条目 `vod_id` 与请求不一致（字符串/数字各一例） | 触发 `ac=detail` 回退或报错 |
| `detail-empty-list.json` | `{"code":1,"list":[]}` / 首条目非对象 | 尝试失败并回退 |
| `detail-dirty-play-lines.json` | `vod_play_url` 含相对地址、`ftp:`、空白、空名、`$$$`/`###` 混用 | 详情成功但线路被裁剪，`playable` 判定 |
| `detail-play-garbage.json` | `vod_play_url` 缺失或全为不可播地址 | 详情成功、0 线路、`playable = false` |

## 3. 无真实时钟 / 不联网的缓存与超时验证

- 超时：`kotlinx-coroutines-test` 的 `runTest` 虚拟时间 + `ScriptedSourceApi(delaysMillis = ...)`；`SearchRepository(timeoutMillis = 8_000)`。用 `testScheduler.currentTime` 断言虚拟耗时（如主契约不可解析 + 旧契约延迟 9s → 源 `Timeout`，虚拟耗 8s + 8s 记账），不依赖墙钟。
- 独立 8s：主契约延迟/异常与旧契约各自 `withTimeout`；主契约失败路径断言 `fetchedUrls` 只有一个 URL（无旧契约回退）；主契约回退路径断言两个 URL 依次发出且旧契约即使耗满 8s 仍成功。
- 缓存 TTL：注入假时钟 `nowMillis = { now }`，在 10 分钟边界前/后绝命中与过期重拉；只缓存成功页（含成功空结果）；失败不缓存。
- 容量淘汰：`SearchRepository(..., cacheCapacity = 2)`（新增构造参数，默认 500）注入小容量，验证超出时先清过期项、再淘汰最早过期项；测试不依赖 500 条真实循环。
- `invalidateRule(ruleId)`：同 api 挂两条不同 ruleId，失效后只重发该 ruleId 的页；规则变更处调用它，启用/禁用/排序不调用（经 `ScriptedSourceApi.fetchedUrls` 断言）。
- 真实取消语义只在 `OkHttpSourceApiTest` 用阻塞 interceptor + `withTimeout(150)` 验证（有界墙钟容差），不在仓储测试里用真实延迟。

## 4. 本地 HTTP 假服务（保留 interceptor 模式）

- 不引入 MockWebServer 等新测试依赖；沿用 `OkHttpSourceApiTest` 的 OkHttp `Interceptor` 假响应。
- 现有三条保留：请求头（桌面 Chrome UA + `Accept: application/json`）、非 2xx → `HttpStatusException`、超时取消在途请求。
- 新增接线用例（各一条，解码逻辑主测在 `CmsTextDecoderTest`）：
  - 响应体为 GBK 字节 + `Content-Type: text/html; charset=gbk` → 正确解码；
  - 无 charset 的 GBK 字节 → 严格 UTF-8 失败后按 GB18030 解码；
  - UTF-8 带 BOM 字节 → 去 BOM。
- 断言 `OkHttpSourceApi` 以 `body.bytes()` 交 `CmsTextDecoder`，不直接 `body.string()`。

## 5. CI 约束与命名约定

- CI 维持既有工作流 `./gradlew test`（JVM 单测），不新增联网步骤、不加新测试库、不写 `androidTest` 仪器测试（本规格范围）。
- **硬约束**：`docs/specs/cms-source-handling.md` §3 的每个变更点至少有一个对应 JVM 单测；纯函数直测优先，仓储行为经 `ScriptedSourceApi`，不 mock 协程调度。
- 测试文件跟被测类命名 `XxxTest.kt`；仓储既有拆分延续（`SearchRepositoryTest` / `SearchRepositoryPagingAndCacheTest`），独立超时新开 `SearchRepositoryTimeoutTest.kt`，新增 `CmsTextDecoderTest.kt`、`CmsDirtyFixtureRegressionTest.kt`；测试助手不成 `*Test`（`CmsFixtures.kt`）。
- 夹具命名与脱敏约定见 §2；夹具不参与生产包，不进 APK。
- 生产代码的唯一测试缝变化：`SearchRepository` 新增构造参数 `cacheCapacity: Int = 500`（与既有 `timeoutMillis` / `cacheTtlMillis` / `nowMillis` / `maxPages` 一致）。


## 2026-12-23 修订：线路形态分类、无法播放源/线路、全源平铺与线路测速

- `PlayLines.kt`：`PlayLine.isUnplayable()`（含任一 `/share/` 集即整条无法播放）；`defaultLineIndex` 返回第一条可播放线路，无则 0。
- `SearchMovie.hasPlayableLines`；`SearchRepository.parseMovie` 有线路但全部为 `/share/` 时保留条目、`episodeCount=0`、`hasPlayableLines=false`；聚合与 `openEntry`/`openTarget` 排除不可播放条目；`SearchUiState.unplayableSources` 与 `SearchScreen` 标注「无法播放的源」。
- `LineSpeedTestRunner`：直链媒体（mp4/flv/…）走单次 `Range` 512KB 探测，不再判不支持测速；`/share/` 仍不支持且不发请求；OTHER 走预检。评分与徽标格式不变。
- `DetailController`：`open` 并发加载全部候选源详情（每源 `Loading/Loaded/Failed`，并发上限 6，单源失败可重试）；平铺线路列表与无法播放线路折叠派生；测速按 resolve 后 URL 去重并共享结果；切源/选线/选集保留测速；移除 `selectFastestLine`。
- 测试文件同步：`LineSpeedTestTest`、`LineSpeedTestRunnerTest`、`DetailControllerTest`、`DetailControllerSpeedTest`、`DetailScreenStateTest`、`SearchMovieParsingTest`、`SearchController*Test`、`PlayUrlParserTest`、`DetailRepositoryTest`。
