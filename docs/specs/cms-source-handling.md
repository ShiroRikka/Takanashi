# CMS 源处理规格（Takanashi）

- 来源：wayfinder 地图 #53 / 决策票 #60「定稿 CMS 源处理规格（对照 MoonTVPlus 对齐）」。
- 决策记录：ADR-0005（取代 ADR-0004）。术语以 `GLOSSARY.md` 为准。
- 输入模型：`PlaySource(ruleId, name, api)` 由 **已安装规则** 派生（#57）；规则文件只有 `id/name/api/version/author`，**不含** `detail`、`cache_time`、`headers`（#57/#58）。旧 `ConfigStore` / `RecommendedConfig` / `SourceConfigParser` 退役（#57/#59）。
- 范围：`data/source`、`data/search`、`data/detail` 及直接依赖（`PlaybackUrls`、`DetailController`、`SearchController`、详情路由/详情页封面交接、规则变更处的缓存失效接线）。只定规格，不写产品代码。包名/目录全量改名归 #62，本文沿用当前 FreeTV 路径。
- 事实依据：#54《MoonTVPlus 源处理链路调研》、#55《FreeTV CMS 源处理链路现状盘点》（含缺口 G1–G18）。

## 0. 对照 MoonTVPlus 的取舍总表

| 主题 | MoonTVPlus 做法 | Takanashi 决定 | 理由 |
|---|---|---|---|
| 搜索请求 | `?ac=videolist&wd=&pg=`，Chrome UA + `Accept: application/json`，无 Referer | **采用**（同 FreeTV） | 实测协议一致，无需改 |
| 超时 | 搜索/详情单请求 8s/10s；路由级每源 20s race | **采用单请求 8s**；不做路由级 race（无服务端）；主/旧契约、详情两次尝试各自独立 8s | 修 G1：主/旧契约共用 8s 会误报慢源超时 |
| 搜索分页 | `min(pagecount, 5)`，2..N 页并发追加，跨页不去重 | **否决 5 页自动抓取**：首屏保留 ≤3 页、跨页按非空 `vod_id` 去重；2026-12-29 起用户可主动「加载更多」每次追加 2 页、总上限 10 页（§1.4） | ADR-0004：手机端流量/耗时；去重减少重复卡片；主动加载不违背流量立场 |
| 集数解析 | 只认 `.m3u8` 结尾、取集数最多一组、0 集丢弃整条 | **否决严格过滤**：保留全部线路、任意 http(s) 地址；裸 URL/内嵌线路名兜底保留 | 只认 `.m3u8` 会整源滤空 `/play/` 源（如金鹰） |
| 详情请求 | 只用 `ac=videolist&ids=`，不校验 id；`vod_content` 正则抠 m3u8 兜底 | **部分采用**：不读 `detail` 字段（无此字段）、保留一次 `ac=detail` 回退与 `vod_id` 校验；**否决** `vod_content` 正则兜底 | 防 `ac=detail` 忽略 ids 返回最新列表；正则抠简介易误抓且无实测收益 |
| 搜索失败 | 静默 `[]`、403/超时 10 分钟负缓存、无重试/自动禁用 | **否决静默与负缓存**：保留失败源可见 + 单源重试；不引入负缓存/自动禁用/权重体检 | 保留 FreeTV 失败可见性；负缓存掩盖瞬时故障 |
| 并发/限流 | 全源并发、无上限、无退避 | **采用**（同 FreeTV：每源第 1 页并发，后续页每源最多 2 并发） | 28 源规模无需队列/限流 |
| 图片 | `vod_pic` 直连；仅豆瓣/TMDB/Bangumi 走 `/api/image-proxy` | **采用直连** + 现有图片请求头；**否决**应用内图片代理 | 代理需服务端、有 SSRF 面；CMS 封面本就直接加载 |
| 搜索缓存 | `(sourceKey, query, page)`，TTL 10 分钟、1000 条，含负缓存 | **采用键加入规则标识**：`(ruleId, api, 关键词, 页)`、TTL 10 分钟、500 条；仅成功页（含空结果）写入；规则变更时失效 | #57 规则标识为源身份；不缓存失败 |
| `cache_time` / `weight` / `proxyMode` / 自动禁用 | 有 | **不采用** | 规则 schema 无这些字段（#57）；App 不体检，健康检查另待选源策略 |

## 1. 搜索

### 1.1 请求构造、超时与重试

- 主契约：`CmsUrls.search(api, keyword, page)` → `?ac=videolist&wd=<encodeQueryValue(关键词)>&pg=<页码>`（第 1 页同样带 `pg=1`）。`?url=` 包装源的内层合并编码由 `CmsUrls.build` 处理（不变）。
- 旧契约回退：`CmsUrls.legacySearch(api, keyword)` → `?wd=<编码关键词>`。
- 请求头：桌面 Chrome UA（`CmsUrls.BROWSER_USER_AGENT`）+ `Accept: application/json`；**无 Referer**、无 Cookie、无自定义头。
- 超时（修 G1）：**每个 HTTP 请求独立 8_000ms** `withTimeout`。
  - 第 1 页主契约请求独占 8s。主契约网络错误 / HTTP 非 2xx / 超时 → 该源直接按对应失败分类，**不回退**旧契约。
  - 仅当主契约返回成功且「不可解析（含根非对象）」或「可解析但 `list` 缺失/null/为空」时，才发旧契约；旧契约另起 8s。
  - 主契约 `list` 非空即采用（即使条目全部被过滤成 0 条），属于成功空结果，不回退、不标失败。
- 重试：**不做自动重试**；仅保留用户触发的单源重试（`querySource`）与失败源「一键全部重试」（对当前失败源逐个走同一单源重试路径，已重试中的源跳过、重复触发不叠加请求），重试路径与搜索完全一致并共享缓存。

### 1.2 并发与限流

- 每个启用播放源一个协程并发查询第 1 页，**无全局并发上限**；任一源第 1 页返回立即发射聚合快照（渐进流式）。
- 第 2..3 页：每源按页码并发抓取，最多 2 个在途请求（`min(pagecount, 3) - 1`）。
- 加载更多批次：每源按页码并发抓取本批页，最多 2 个在途请求（与首屏后续页同一上限）；跨源仍无全局并发上限。
- 不引入按域名限流、请求队列、退避重试或熔断。

### 1.3 响应解码与 JSON 容错

- 响应**按字节读取**后统一解码（新增纯函数，如 `data/source/CmsTextDecoder.kt`）：
  1. `Content-Type` 带有效 `charset` → 按该 charset 解码；
  2. 无 charset → 先用严格 UTF-8 解码（遇到非法字节即失败），失败则按 `GB18030` 解码；
  3. 去掉前导 UTF-8 BOM（`\uFEFF`），再 `trim()` 首尾空白。
  - 覆盖搜索与详情（修 G4）。
- `vod_id`、`pagecount`、`vod_year`、`vod_remarks` 等字段一律按 JSON 原始字符串内容读取（`JsonPrimitive.content`），**不转数值**，大整数 `vod_id` 保持精度。
- 搜索 JSON 语义（`SearchRepository.parsePage`）：
  - 整体不可解析、或根节点不是 JSON 对象 → 视为不可解析（主契约触发旧契约回退；旧契约/后续页按 ParseError/忽略）；
  - 根为对象且 `list` 缺失或为 null/空 → 成功空结果；
  - `list` 存在但不是数组 → ParseError（不再当空结果）；
  - `list` 中非对象元素、缺/空 `vod_name`、0 集条目 → 跳过该条目；
  - `pagecount`：取 `.content` trim 后 `toIntOrNull()`，仅 `>0` 采用，否则 1；
  - **不校验 `code` / `msg` / `total`**。
- 详情 JSON 语义见 §2.1。

### 1.4 多页抓取与去重

- 保留 ADR-0004：`pagecount` 只看第 1 页；旧契约回退页不分页、`pagecount` 视为 1。
- **首屏**：每源自动抓 `1..min(pagecount, 3)` 页（`FIRST_SCREEN_MAX_PAGES = 3`）；第 2..3 页并发抓取，按页码升序合并；任一后续页失败/超时/不可解析只忽略该页，不把整源标记失败、不缓存失败页。
- **加载更多（修订 ⑤，地图 #159 / 票 #164）**：用户主动点击底部通栏「加载更多」按钮时，对全部**非失败**源一起按需抓取下一批 **2 页**（`LOAD_MORE_PAGE_BATCH = 2`），总上限 `min(pagecount, 10)`（`LOAD_MORE_MAX_PAGES = 10`）；首屏 3 页后依次为第 4–5、6–7、8–9、10 页，最多 4 次点击到顶。不自动抓取、不改首屏行为。
  - 加载更多沿用页级缓存与「失败页忽略」策略：已缓存页（含首屏第 2–3 页）不重发请求；本批中某页失败/超时/不可解析只忽略该页、不标源失败、不缓存。
  - 游标：`SourceSearchResult.pageCount`（第 1 页 `pagecount`；旧契约回退与失败源为 1 / 0）与 `loadedPages`（首屏后为 `min(pageCount, 3)`，**不是 1**；每次加载更多推进到本批末页，失败页不重试，要重试只能重新搜索）。每次渐进发射都带上这两个字段。
  - 到底：`loadedPages >= min(pageCount, 10)` 即该源不可再加载；**不做**「整批 0 条即到底」早停（虚报 `pagecount` 的源最多点到 10 页上限）。
  - `sourceFilter` 选中某源时仍对全部非失败源一起加载（保持聚合语义与各源页码对齐）；按钮出现条件：未过滤 → 任一非失败源 `loadedPages < min(pageCount, 10)`；选中过滤 → 只看选中源是否仍可加载。
  - 加载中独立状态 `loadingMore`（不复用 `searching`，避免进度条替换网格）；每源完成即原位更新该源结果（渐进追加），全部完成或取消后复位；新搜索 / 清空取消在途加载并复位游标。
  - 按钮三态：可加载「加载更多」/ 加载中「正在加载…」（禁用）/ 到底后 **footer 移除**（不显示「没有更多了」）。
- 跨页去重：按 `vod_id.trim()` 非空的条目去重，保留首次出现；空 `vod_id` 不去重。第 1 页在前。首屏内由 `mergePages` 完成；跨「已加载 + 加载更多新增」由控制器经纯函数 `mergeLoadedMovies(existing, added)` 合并（同规则：非空 `vod_id` 先到先留、空 `vod_id` 全留）；`loadMore(source, keyword, fromPage, toPage)` 返回本批（批内去重）增量。
- 排序：加载更多的新卡片按现有相关性排序插入（与首屏同一排序语义，`key` 稳定不闪）；不冻结已有卡片位置。

### 1.5 搜索缓存

- 键：`(ruleId, api, keyword, page)`；`keyword` 为 trim 后原文（大小写敏感）。
- TTL 10 分钟、容量上限 500、进程内 `ConcurrentHashMap`、仅成功页（含成功空结果）写入、失败不缓存、不持久化。
- 失效：`SearchRepository` 提供 `invalidateRule(ruleId)`（清除该规则标识的全部缓存页；可另提供全清）。规则**安装 / 覆盖更新 / 删除**时由规则变更入口调用；规则的启用/禁用、排序变化**不**清缓存（只影响聚合与参与源）。
- 单源重试与搜索共享缓存；手动重试失败源时因失败页未缓存会真实重发请求。

### 1.6 条目解析

- `vod_name` trim 后非空，否则跳过；
- `vod_play_from` / `vod_play_url` 交 `parsePlayLines`（§2.2）；`episodeCount` = 各线路最大集数；`episodeCount == 0` 的条目直接丢弃（0 集条目不算可播影片）；
- `vod_id` trim 为字符串（缺失为空串）；`vod_pic` 经 `CoverUrl.normalize(raw, api)`；`vod_year` 仅接受四位数字整串；`vod_remarks` trim 非空保留。

### 1.7 聚合、排序、精确匹配与默认源

- **规整片名（地图 #159 / 票 #162 定稿）**：聚合键、相关性评分、精确匹配过滤与搜索历史去重共用 `SearchAggregation.normalizeTitle`。步骤固定为：
  1. 全角 ASCII（U+FF01..U+FF5E）与全角空格（U+3000）转对应半角字符；
  2. ASCII `A-Z` 转小写（非 ASCII 字符保持原样）；
  3. 删除全部空白（含空格、制表、换行）；
  4. 删除**显式闭集**标点：半角 `. , : ; ! ? - _ ( ) ~` 与中文/全角标点 `· ・ 、 。 「 」 『 』 《 》 〈 〉 【 】 〔 〕 — –`（全角形式先经第 1 步转半角后按半角删除）。
  - 未列入的符号 `/ + & # % * ' " …`、数字与字母一律保留；不按 Unicode 标点类别通杀。
  - **已知可接受碰撞**：`A-1` / `A1` → `a1`；`x_y` / `xy` → `xy`；`1 2` / `12` → `12`。
  - **不做**：季名归一（`第2季` / `Season 2` / `第二季` 各自保留）、繁简转换、去「剧场版 / OVA / SP / 特别篇」后缀、去「国语 / 粤语 / 双语」等音轨后缀。
- **空值边界**：规整片名为空的条目（纯空白/纯标点标题）不参与聚合、直接丢弃；规整关键词为空时精确匹配过滤保留全部卡片、疑似搜索不可用源不判定；`recordSearch` 忽略空规整关键词（不入历史）。
- 聚合规则保持不变：**规整片名** + 年份键、同源同键去重取集数多者、无年份条目并入同规整片名每张有年份卡、卡片展示字段取配置顺序首个非空、`episodeCount` 取最大、封面候选按配置顺序去重、输出按首次出现顺序、源过滤只保留含该源条目的卡片。`AggregatedMovie.title` 仍展示原文 trim，不展示规整结果。
- **默认源修正（G9）**：
  - `defaultEntry` 只在 `hasDetail`（`vodId` 非空白）的源条目中选集数最多者，并列取配置顺序靠前；整卡都没有 `hasDetail` 条目时退回旧规则（集数最多、并列靠前），卡片保留展示但不可打开详情。
  - `openEntry(sourceFilter)`：过滤源条目存在且 `hasDetail` → 用它；否则退回 `defaultEntry`。
  - `openTarget` 的 `candidates` 只包含其余 `hasDetail` 条目；新增携带 `posterCandidates`（卡片封面候选，见 §2.6）。
- 相关性评分与排序保持现状（完全相等 100 / 前缀 80 / 包含 60 / 模糊 20–40 + 年份加分；总分降序 → 年份降序 → 规整标题升序 → 稳定）。
- **精确匹配过滤修正（G8）**：默认开启的「精确匹配」开关仍是「标题包含」过滤（不是字面相等），但判定改为：**卡片上任一来源条目的规整片名包含规整关键词即保留该卡片**；规整关键词为空时全部保留；关闭则展示全部。评分仍用卡片 `title`。

**规整片名样例（`#163` 表驱动单测口径）**

必须合并（同组任一行规整结果相同；同一年份时聚成一张卡片）：

| 组 | 输入（任一行） | 期望规整结果 |
|---|---|---|
| 1 | `进击的巨人·最终季` / `进击的巨人 最终季` / `进击的巨人：最终季` / `进击的巨人最终季` | `进击的巨人最终季` |
| 2 | `「凡人」修仙传` / `（凡人）修仙传` / `《凡人》修仙传` / `凡人修仙传` | `凡人修仙传` |
| 3 | `Spider Man` / `Spider-Man` / `SpiderMan` / `ＳＰＩＤＥＲ－ＭＡＮ` | `spiderman` |
| 4 | `谍影 重启` / `谍影重启` | `谍影重启` |
| 5 | `Re:Zero` / `ReZero` / `Re：Zero` | `rezero` |
| 6 | `Dr. STONE` / `Dr.STONE` / `Ｄｒ．ＳＴＯＮＥ` | `drstone` |
| 7 | `流浪地球 2` / `流浪地球2` | `流浪地球2` |
| 8 | `A & B` / `A&B` | `a&b` |
| 9 | `1／2` / `1/2` | `1/2` |
| 10 | `Movie （２０２４）` | `movie2024`（取代旧断言 `movie (2024)`） |
| 11 | `  ＡＢＣ　１２３  ` | `abc123` |
| 12 | `  电影   名  ` | `电影名` |
| 13 | `Pokémon` | `pokémon`（非 ASCII 拉丁不动） |
| 14 | `第1季` / `第 1 季` | `第1季` |

已知可接受碰撞（不是缺陷，单测可一并锁定）：`A-1` / `A1` → `a1`；`x_y` / `xy` → `xy`；`1 2` / `12` → `12`。

必须不合并（同组两侧规整结果不同；同一年份时不得聚成同一张卡片）：

| 组 | 输入 A → 结果 | 输入 B → 结果 | 守住什么 |
|---|---|---|---|
| 1 | `流浪地球` → `流浪地球` | `流浪地球2` → `流浪地球2` | 数字保留 |
| 2 | `1/2` → `1/2` | `12` → `12` | `/` 保留 |
| 3 | `A&B` → `a&b` | `AB` → `ab` | `&` 保留 |
| 4 | `C#` → `c#` | `C` → `c` | `#` 保留 |
| 5 | `100%` → `100%` | `100` → `100` | `%` 保留 |
| 6 | `x+y` → `x+y` | `xy` → `xy` | `+` 保留 |
| 7 | `Don't` → `don't` | `Dont` → `dont` | `'` 保留 |
| 8 | `进击的巨人` → `进击的巨人` | `进击的巨人最终季` → `进击的巨人最终季` | 不剥季/副标题 |
| 9 | `名侦探柯南` → `名侦探柯南` | `名侦探柯南 剧场版` → `名侦探柯南剧场版` | 不剥「剧场版」后缀 |
| 10 | `第2季` → `第2季` | `Season 2` → `season2`；`第二季` → `第二季` | 季名不归一 |
| 11 | `龙珠` → `龙珠` | `龍珠` → `龍珠` | 不繁简转换 |
| 12 | `某片 国语` → `某片国语` | `某片 粤语` → `某片粤语` | 不剥音轨后缀 |

键级样例（不是片名规整本身，同表落测）：同规整片名 `影片` + 年份 `2024` 与 `影片` + 年份 `2025` → 不同聚合键（年份仍参与键）；纯标点片名 `？！` → 规整为空 → 聚合直接丢弃该条目。

### 1.8 失败与三类非成功源

- 保留 ADR-0004 与现有词汇：
  - 失败源：首请求 `Timeout` / `HttpError`（非 2xx）/ `ParseError`（含 `list` 非数组、旧契约不可解析）/ `NetworkError`；可见、可单源重试、不可作为过滤源；失败源 ≥ 2 时展开区顶部提供「全部重试」（任一项重试中禁用并显示「正在重试…」，仍失败则保留各自原因）；
  - 空结果源：成功但无任何可播影片（含 `list` 缺失/null/空、条目全被过滤）；不算失败、不提供重试、单独标注；
  - 疑似搜索不可用源：成功返回非空列表但整页 0 条影片规整片名包含规整关键词；只提示、不删结果、不算失败；规整关键词为空时不判定。
- 不引入 MoonTVPlus 式静默、负缓存、自动禁用、源权重或健康分。

## 2. 详情与选集

### 2.1 详情请求与校验

- 请求序列（同 `GLOSSARY.md`「影片详情」）：`ac=videolist&ids=<encodeQueryValue(id)>` → 失败回退一次 `ac=detail&ids=<encodeQueryValue(id)>`；URL 统一经 `CmsUrls.build`（`?url=` 包装源兼容）。
- `id` 只要求 trim 后非空白（否则直接 `DetailFetchException`，不发请求），不做正则限制，统一 URL 编码。
- 每次尝试独立 8s `withTimeout`（最坏 16s）；协程取消向上传播。
- 校验（任一条不满足即该次尝试失败并回退/报错）：
  - 响应解码按 §1.3（含 BOM / GB18030 / trim）；
  - 整体不可解析、根不是对象、`list` 非数组或为空、首条目非对象 → 失败；
  - 首条目 `vod_id`（原始字符串内容）trim 后必须等于请求 id（区分字符串/数字字面量，不做数值转换）；
  - `vod_name` trim 后非空；
  - **不校验 `code`**。
- 可选字段缺失宽容：`vod_pic` → `CoverUrl.normalize(raw, api)`；`vod_content` → 现有 `stripHtml`；`vod_year` / `type_name` / `vod_remarks` trim 非空保留；`vod_director` / `vod_actor` / `vod_area` / `vod_lang` / `vod_pubdate` 经去 HTML 标签、解码 `&nbsp;` `&amp;` `&lt;` `&gt;`、空白压缩、trim 后非空保留，缺失 / `null` / 空白 / 非字符串为 null（修订：观影增强 #126 / #131；`vod_pubdate` 原样保留为文本，`vod_actor`/`vod_director` 不拆分，见 `docs/specs/viewing-enhancements.md` §1）。
- 两次尝试都失败 → 抛 `DetailFetchException`（保留首次失败为 suppressed），UI 报错供重试。
- 无仓库级缓存；沿用 `DetailController` 内存缓存，键改为 `(规则标识, vodId)`（#57 身份），候选去重与 `matches` 同样按 `(规则标识, vodId)`。

### 2.2 线路与集解析（`parsePlayLines`）

- 结构保持现状：
  - 线路体按 `$$$` 切分；整串无 `$$$` 时按 `###` 切分；集按 `#` 切分；`集名$地址` 以首个 `$` 为界；
  - `vod_play_from` 按 `$$$` 切线路名并与线路体按位置配对（空名/纯分隔符名丢弃；无名对应的体忽略，无体的名丢弃）；
  - 线路名内嵌形态 `线路名$…` 保留；整串无 `$` 且含地址时按裸 URL 分集保留；
  - 无 `$` 的裸地址分集自动 `第N集`；无名线路自动 `线路N`；单线路无名用「正片」；
  - 结果中每条线路至少含 1 个 **可播地址**（§2.3），否则整条线路丢弃。
- 收紧两处（修 G7）：
  - **地址校验**：`集名$地址` 分支的地址 trim 后必须满足 **可播地址** 规则（`http://` 或 `https://` 开头、忽略大小写、不含空白）；相对路径、无 scheme、非 http(s) 地址一律丢弃（裸 URL 分支同规则）；
  - **集名/线路名清洗**：集名 trim 并把内部连续空白压成单个空格，其余文字保留原文；集名清洗后为空 → 自动命名 `第N集`（N 为「该线路内已保留集的序号」，从 1 开始）；线路名 trim（空名规则同上）。
- 不按扩展名/域名判定可播：`.m3u8`、`.mp4`、`/play/<id>`、`/share/<id>` 等 http(s) 地址均作为集地址保留。

### 2.3 可播判定与无可用集过滤

- **可播地址**：`http(s)://` 开头且不含空白的地址（GLOSSARY）。可播集 = 绑定可播地址的集。
- 搜索：没有任何可播集的条目直接过滤（§1.6）；详情：`vod_play_url` 缺失/脏 → 0 条线路，详情仍成功、`playable = false`（UI 显示无可播放线路），不算详情失败。
- 不对地址做网络可用性预检；「地址可访问」不在解析期判断。
- 修订（观影增强 #126 / #130）：本条规定的是**解析期不做自动预检**；**影片详情** 页可由用户手动触发 **线路测速**（见 `docs/specs/viewing-enhancements.md` §3），测速失败 / 不支持不计入 **播放失败**，不自动改变 **默认线路**。

### 2.4 播放页地址

- `/play/<单段>`：保留 `PlaybackUrls.resolve` 经验兜底——仅 http/https、路径为 `/play/<单段>`（可带尾斜杠）时，补成 `<原路径>/index.m3u8`，保留原 query/fragment；其它形态原样返回。
- `/share/<id>`：**不解析**其 HTML/JS 内的 m3u8；自 2026-12-23（见 `viewing-enhancements.md` §3 修订与 ADR-0013）起不算 **可播地址**：含任一 `/share/` 集的线路整条为 **无法播放的线路**，详情页默认折叠置灰不可选；只有无法播放线路的源条目为 **无法播放的源**，不进入聚合卡片/默认源/候选源，搜索页单独标注。
- v1 **不做**：播放页 HTML 嗅探、WebView、外部播放器转交、代理抓取播放页。

### 2.5 默认线路

- 新增纯函数 `defaultLineIndex(lines)`：返回第 0 条起第一条 **可播放线路**（不含任何 `/share/` 集的线路）的下标；全部线路都是 **无法播放的线路** 或没有线路时返回 0（无默认线路，UI 不选中播放）。
- `/share/` 形态判定：http(s) URL 的路径部分（`?`/`#` 之前）以 `/share/` 开头（忽略大小写）。
- `DetailController` 在详情加载成功、切换源成功时把默认选中线路从固定 0 改为 `defaultLineIndex(detail.lines)`；`selectedEpisodeIndex` 取该线路第 0 集（有集即 0，无集为 null）；`selectLine` 的同名集保持逻辑不变。
- 可播放线路在主列表平铺展示可选；含 `/share/` 的线路整条折入「无法播放的线路」折叠区、置灰不可选（不再可播）。

### 2.6 封面与详情页封面候选

- 不引入应用内图片代理、不改写封面 URL。保留：
  - 封面加载统一带浏览器 UA 与图片 `Accept`（`ImageRequestHeaders`），仅 `*.doubanio.com` 追加豆瓣 Referer；其余图床不加 Referer；
  - `CoverUrl.normalize` 规整规则（搜索与详情共用）；
  - 卡片封面候选 `PosterFallbackState`：按候选顺序回退，全部失败延迟 2s 重试首项一次，再失败显示占位图。
- 补齐：从 **聚合卡片** 打开详情时把卡片 `posterCandidates` 一并交接（详情路由参数不变，随现有内存交接结构携带，不塞进 URL）。
  - `DetailUiState` 增加 `posterCandidates`（打开时写入卡片候选；切源不清；新开影片重置；从收藏/继续观看打开时为「仅详情封面」空候选）。
  - 详情页有效封面候选 = `[detail.posterUrl（非空）] + 卡片 posterCandidates`，按顺序去重；主海报与背景图都按此列表回退（同一套 `PosterFallbackState` 逻辑）；详情封面缺失时可直接用卡片候选。

## 3. 文件级变更清单

### 3.1 `data/source`

| 文件 | 变更 |
|---|---|
| `CmsTextDecoder.kt`（新增） | 纯函数：`decode(bytes, contentTypeCharset)` → charset 优先 → 严格 UTF-8 失败回退 GB18030 → 去前导 BOM → trim |
| `OkHttpSourceApi.kt` | 读 `body.bytes()` 交 `CmsTextDecoder` 解码（不再直接 `body.string()`）；请求头（UA + `Accept: application/json`）、非 2xx 抛 `HttpStatusException`、取消传播不变 |
| `CmsUrls.kt` | 无逻辑变化（主/旧契约、`build`、`encodeQueryValue` 保留） |
| `CoverUrl.kt` | 不变 |
| `ImageRequestHeaders.kt` | 不变（UA、图片 Accept、`*.doubanio.com` Referer） |
| `SourceApi.kt` / `HttpStatusException.kt` / `ScriptedSourceApi.kt` | 接口不变；`ScriptedSourceApi` 继续作为网络假体 |

### 3.2 `data/search`

| 文件 | 变更 |
|---|---|
| `SearchRepository.kt` | ① 第 1 页超时拆分：主契约独立 8s，旧契约回退另起 8s（G1）；② `parsePage` 按 §1.3：根非对象抛 `SourceParseException`，`list` 缺失/null → 空成功，`list` 非数组 → `SourceParseException`；③ 缓存键加 `ruleId`，新增 `invalidateRule(ruleId)`；④ 其余（并发、渐进快照、跨页去重、缓存 TTL/容量、失败分类、单源重试、`querySource`）保留；⑤ 修订（地图 #159 / 票 #164）：`DEFAULT_MAX_PAGES = 3` 拆为 `FIRST_SCREEN_MAX_PAGES = 3` / `LOAD_MORE_PAGE_BATCH = 2` / `LOAD_MORE_MAX_PAGES = 10`，新增 `loadMore(source, keyword, fromPage, toPage): List<SearchMovie>`（沿用页级缓存与失败忽略，返回批内去重增量）；`querySourceProgressive` 每次发射带 `pageCount` / `loadedPages` |
| `SearchModels.kt` | 修订（地图 #159 / 票 #164）：`SourceSearchResult` 增 `pageCount: Int = 1`、`loadedPages: Int = 1`（默认值使既有构造点不可再加载；失败源 `0 / 0`、旧契约回退 `1 / 1`）；`SearchAggregate` 增 `canLoadMore(sourceFilter)` 派生（未过滤：任一非失败组 `loadedPages < min(pageCount, 10)`；过滤：仅看选中源）；新增纯函数 `mergeLoadedMovies(existing, added)`（非空 `vod_id` 先到先留、空 `vod_id` 全留） |
| `ui/screens/SearchScreen.kt` | 修订（地图 #159 / 票 #164）：`LazyVerticalGrid` 末尾增 `GridItemSpan(maxLineSpan)` footer item（「加载更多」按钮 / 「正在加载…」指示 / 到底移除三态）；`searching` 或 `loadingMore` 时禁用；字符串 `search_load_more` / `search_loading_more`；修订（地图 #159 / 票 #171）：`FailedSourcesSection` 展开区顶部在失败源 ≥ 2 时增「全部重试」（任一项重试中禁用并显示「正在重试…」），字符串 `search_retry_all` / `search_retry_all_in_progress` |
| `SearchAggregation.kt` | `defaultEntry` 仅在 `hasDetail` 条目中选集数最大（整卡无则退回旧规则）；`openEntry` 过滤源条目无 `hasDetail` 时退回默认源；`openTarget.candidates` 仅 `hasDetail` 条目，并新增 `posterCandidates`；修订（地图 #159 / 票 #162）：`normalizeTitle` 删除全部空白与显式标点闭集，规则与样例见 §1.7 |
| `SearchRelevance.kt` | `sortAndFilter` 的 `exactMatch` 过滤改为「任一源条目规整片名包含规整关键词」；评分与排序不变；规整增强随 §1.7 同步生效 |
| `ui/search/SearchController.kt` | 打开详情时把卡片 `posterCandidates` 随候选一并交接；修订（地图 #159 / 票 #164）：新增 `loadMore()`（捕获当前代次 token，并发对每个可加载非失败源调 `loadMore`，每源完成即原位替换 `SourceSearchResult`（`movies = 旧 + 增量`，`loadedPages` 推进到本批末页），失败只保留原状态；新搜索 / 清空取消在途加载并复位）；`SearchUiState` 增 `loadingMore: Boolean` 与 `canLoadMore` 派生；修订（地图 #159 / 票 #171）：新增 `retryAllFailed()`（对当前 `failedGroups` 中未在 `retryingSources` 的源逐个走 `retrySource` 同一路径：同一代次 token、同一 `applyRetryResult` 合流、一源一 Job 不叠加；`searching` / 无快照 / 无失败源时忽略） |

关联：`data/user/SearchHistory.kt` 的 `normalizeSearchKeyword` 继续复用 `SearchAggregation.normalizeTitle`，规整增强后搜索历史去重键同步变强（`a b` 与 `ab` 视为同一关键词，实际关键词纯标点时规整为空、不入历史）；KDoc 同步更新。

### 3.3 `data/detail`

| 文件 | 变更 |
|---|---|
| `DetailRepository.kt` | 解码走 `CmsTextDecoder`；`parseDetail` 校验保持（根对象、list 数组、首条目对象、`vod_id` 相等、`vod_name` 非空、忽略 `code`）；每次尝试独立 8s 不变；不做 `vod_content` 正则兜底。修订（观影增强 #126 / #131）：`MovieDetail` 追加 `director`/`actor`/`area`/`language`/`pubdate` 5 个可空属性，`parseDetail` 解析 `vod_director`/`vod_actor`/`vod_area`/`vod_lang`/`vod_pubdate` 并清洗 |
| `PlayLines.kt` | ① `isPlayableUrl` 收紧为 http(s)（忽略大小写、不含空白），`集名$地址` 分支同样校验；② 集名 trim + 空白压缩、空名自动 `第N集`；线路名 trim；③ 新增 `isSharePageUrl(url)` 与 `defaultLineIndex(lines)` 纯函数 |
| `ui/detail/DetailController.kt` | 缓存键 `(ruleId, vodId)`；`DetailSourceOption.matches` 按 `(ruleId, vodId)`；加载/切源成功时 `selectedLineIndex = defaultLineIndex(detail.lines)`、集下标取该线第 0 集；`open` 增加 `posterCandidates` 入状态；`DetailUiState` 增加 `posterCandidates` |
| `ui/player/PlaybackUrls.kt` | 逻辑不变（`/play/<单段>` 补 `/index.m3u8`）；确认仅 http/https 且 `/share/` 原样返回 |
| `ui/screens/DetailScreen.kt` | 主海报与背景图按「详情封面 + 卡片封面候选」列表回退（复用 `PosterFallbackState`）；修订（观影增强 #126 / #131 / #130）：新增默认折叠的「详细信息」区（导演/主演/地区/语言/上映日期，全缺失不渲染），`LineTabs` 双行徽标 + 工具条（手动测速/取消/重新测速/选最快） |
| `ui/detail/DetailPresentation.kt` | 修订（观影增强 #126 / #131）：新增 `DetailInfoRow` 与 `detailInfoRows(...)` 纯函数（多值按 `[,，、/]` 拆分后 ` / ` 连接、固定行序、缺失省略）；`detailMetadata` 不变 |
| `ui/navigation/FreeTvNavHost.kt` | 详情内存交接（`candidatesByTarget`）同址携带 `posterCandidates` 并在 `detailController.open(...)` 传入；路由参数不变 |
| 规则变更入口（#59 落地的 `RuleStore`/规则控制器） | 规则安装、覆盖更新、删除后调用 `searchRepository.invalidateRule(ruleId)`；启用/禁用/排序不调用 |

## 4. 测试要求

- 测试方案、分层矩阵与回归夹具约定见 `docs/specs/cms-testing.md`（决策票 #64）。
- **硬约束**：§3 的每个变更点至少配一个 JVM 单测（纯函数直测 + `ScriptedSourceApi`；不联网、不写仪器测试、不加新测试依赖、无真实时钟）。至少覆盖：解码（UTF-8 / 带 BOM / GBK / 无 charset）、`list` 缺失 vs 非数组、主契约空结果回退旧契约的独立超时、缓存键含规则标识与 `invalidateRule`、`hasDetail` 筛选后的默认源选择、**§1.7 规整片名两张样例表（必须合并 / 必须不合并）与已知碰撞、空规整片名丢弃与空规整关键词边界**、精确匹配跨源标题、详情回退与校验、`集名$url` 非 http(s) 丢弃、集名清洗与自动命名、`/share/` 可播地址保留、`defaultLineIndex`、详情封面候选回退顺序。
- 真实脏响应夹具放 `app/src/test/resources/cms/`（全合成、脱敏、UTF-8 文本），表驱动回归见 `CmsDirtyFixtureRegressionTest`。
- 加载更多（地图 #159 / 票 #164）：`SearchRepositoryPagingAndCacheTest` 扩展——首屏 `loadedPages = min(pageCount, 3)`、`loadMore` 只请求未加载页且缓存命中不重发（计数假体）、批内失败页忽略、批内去重、总上限 10 页截断、旧契约源不可加载；`SearchModels` 纯函数 `mergeLoadedMovies` 表驱动（非空 `vod_id` 先到先留、空 `vod_id` 全留）；`SearchController*Test` 覆盖每源渐进更新、`sourceFilter` 下按钮条件、代次失效、新搜索 / 清空复位。

## 5. 遗留问题（不在本规格）

- G6 续播只校验线路/集下标、不比对名称 → 属播放器/用户数据层，另票处理。
- G11 `searching` 状态直到后续页才置 false → 搜索进度状态，不在 CMS 源处理语义内。
- G16 聚合键不含类型（同名同年不同片合并）→ 另行评估。
- `ac=videolist` 之外的源协议、源健康检查/自动体检（fog 等 #61 选源策略）、`/share/` 页解析与 WebView/外部播放器（范围外）。
- G2/G3/G13/G14 随 #57/#59 规则模型与 `RuleStore` 落地自然消失（无配置 URL、无 `cache_time`、无 `PlaySource.detail`、身份键改规则标识）。
