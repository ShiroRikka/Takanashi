# MoonTVPlus 广告过滤与线路测速实现对照调研

- 来源：wayfinder 研究票 #127「MoonTVPlus 广告过滤与线路测速实现对照调研」。
- 对照对象：`mtvpls/MoonTVPlus` 的 `main` 分支，提交 `a9f0879`（2026-12-02）。文中 `路径:行号` 均指该提交下的文件行号；文件均为网页版 Next.js 客户端/服务端代码，未在本仓库引入。
- 范围：只调研两块：(1) 客户端/代理侧 HLS 广告过滤；(2) 播放页与换源面板的线路测速与优选。弹幕/超分/评论/推荐等不涉及。
- 目的：给 Takanashi 规格提供事实与「可抄 / 慎抄 / 不抄」判断，不移植代码。

## 0. 结论摘要（先看这里）

| 主题 | MoonTVPlus 做法 | 一句话判断 |
|---|---|---|
| 广告分片判定 | 7 个关键词（`sponsor`、`/ad/`、`/ads/`、`advert`、`advertisement`、`/adjump`、`redtraffic`）对 `#EXTINF:` 下一行 URI 做小写子串匹配，命中就整对丢弃 | **可抄思路，关键词表不够**（太短、无 CUE、无边界） |
| `#EXT-X-DISCONTINUITY` | **无条件整行删除**，与是否广告无关 | **不抄**：会破坏正常拼接点语义，也不是 CUE 方案 |
| `#EXT-X-CUE-OUT` / `CUE-IN` | **完全没有实现**（全仓库 grep 无命中） | 我们的 CUE 块方案在 MoonTVPlus 无对应实现，需自定 |
| 自定义过滤代码 | 管理员后台配置一段 TS 风格 JS，正则粗暴去类型注解后 `new Function('type','m3u8Content', ...)` 执行，要求函数名 `filterAdsFromM3U8` | **不抄**：任意代码执行 + 正则剥类型，风险/复杂度都高 |
| 挂载点 | 自定义 hls.js loader 子类，只拦 `context.type === 'manifest' \|\| 'level'`，包 `callbacks.onSuccess` 改写 `response.data`；分片请求不动 | **可抄**：挂载点选得对（只改播放列表文本，不碰分片） |
| 双份实现 | 客户端 loader 一份 + 服务端 `/api/proxy-m3u8` 一份，关键词表复制粘贴，注释要求「保持同步」 | **不抄**：重复规则迟早漂移；Takanashi 应单一纯函数实现 |
| 测速 URL 形态 | 不自己解析 m3u8、不用 Range。直接 `hls.loadSource(真实 m3u8)` + `FetchLoader(cache:'no-store')`，由 hls.js 拉 master/媒体列表和首个（批）分片 | **慎抄**：把「解析 master / 选流 / 拉分片」全交给 hls.js，Takanashi 若用 OkHttp 自实现需自己解析 master |
| 读取字节数 | 不固定：累计 `FRAG_LOADED` 主分片字节，要求 **≥ 256KB 且传输耗时 ≥ 1s（或墙钟采样窗 1s 结束）** 才算速度；无上限、无 512KB 截断 | **不抄**：样本大小随分片大小漂移，慢网/小分片要等更久或直到 6s 超时 |
| 超时 | 默认 6s（`localStorage.speedTestTimeout` 可改），播放页写死 6000ms；tvbox 桥接解析另有 15s | **可抄数值**：6s 媒体超时 / 15s 解析超时与我们的 5s 接近，但我们是 Range 固定 512KB 更可控 |
| 并发 | 播放页多源：`max(1, ceil(n/2))`；当前源多线路：2；tvbox 服务端 probe：站点 4 × 线路 2；换源面板：每卡 2、每批 5 卡 | **慎抄**：并发是拍脑袋的启发式，不是固定 3；我们规格的固定 3 更可测 |
| 评分 | 分辨率 0–100 + 速度线性归一（相对最快）+ 延迟线性归一（相对范围），按 `balanced/resolution/speed` 三套权重加权，再直接加 `source.weight`（0–100 量级） | **慎抄**：公式本身简单透明，但「相对归一 + 权重直接加分」会让同批结果互相影响、权重分压过质量分 |
| 不支持/失败/未知 | `unsupported`（直播、需二次解析）不计失败但也不参与评分；`timeout` / `unreachable` 两类错误；tvbox 线路若只拿到元数据没拿到样本（`loadSpeed === '未知'`）按 `timeout` 失败；全部失败回退权重最高源 | **可抄**：三态语义清晰，尤其是「不支持测速 ≠ 故障」和「只拿到元数据不算测通」 |
| 测哪一集 | 多源优选测 `episodes[1]`（第二集）否则 `episodes[0]`；当前源多线路测当前集；换源面板测 `episodes[1]` | **不抄**：不是首片也不是中间片，语义含糊 |

## 1. 广告过滤

### 1.1 分片关键词与默认规则

`src/lib/hls-ad-filter.client.ts:6-14`：

```ts
const AD_KEYWORDS = [
  'sponsor', '/ad/', '/ads/', 'advert', 'advertisement', '/adjump', 'redtraffic',
];
```

默认过滤算法 `filterAdsFromM3U8`（`src/lib/hls-ad-filter.client.ts:50-82`）：

- 按 `\n` 切行，逐行扫描（`:52-55`）。
- 遇到含 `#EXT-X-DISCONTINUITY` 的行**直接跳过**（`:58-62`）。
- 遇到含 `#EXTINF:` 的行，检查**下一行**（分片 URI）是否包含任一关键词（小写子串匹配，`:64-76`）；命中则 `i += 2` 把 `#EXTINF` 行和 URI 行一起丢弃。
- 其余行原样保留（`:78-79`）。

事实与局限：

- 只对「`#EXTINF:` 下一行」生效，所以 master playlist 的 `#EXT-X-STREAM-INF` + variant URI 不会被误删（`hls-ad-filter.client.ts:64-76`）。
- 不处理 `#EXT-X-KEY` / `#EXT-X-MAP` / `#EXT-X-BYTERANGE` 与广告分片的关联；删掉分片后可能留下孤立的 `#EXT-X-KEY` 行。
- 关键词极短：`/ad/`、`/ads/`、`advert` 会误伤任何路径里带这些片段的正常分片（例如 `/ads/` 也可能出现在 CDN 路径）；`sponsor` 命中面也宽。
- `#EXT-X-DISCONTINUITY` 无条件删除（`:58-62`），无论前后分片是否广告。这会让正常「广告段插入点/清晰度拼接点」的 discontinuity 标记消失，hls.js 会把不同编码参数的分片当连续流处理，有花屏/时间戳跳变风险。
- **没有 `#EXT-X-CUE-OUT` / `#EXT-X-CUE-IN` 处理**：全仓库 grep `CUE-OUT|CUE-IN|EXT-X-CUE` 在 `hls-ad-filter.client.ts`、`proxy-m3u8/route.ts`、`play/page.tsx` 均无命中。CUE 块过滤是 Takanashi 规格的新增，不能从 MoonTVPlus 找参照。
- 服务端 `/api/proxy-m3u8` 内有一份**逐字复制的同款默认规则** `filterAdsFromM3U8Default`（`src/app/api/proxy-m3u8/route.ts:212-263`，关键词表 `:216-224`、删 DISCONTINUITY `:234-238`、EXTINF 匹配 `:240-255`），注释明确写着「两套逻辑需要保持同步更新」（`:206-211`）。

### 1.2 自定义代码机制

- 管理员在后台配置 `SiteConfig.CustomAdFilterCode`（按站点全局一份，非按源），公开接口 `GET /api/ad-filter` 返回版本号；`?full=true` 返回完整代码（`src/app/api/ad-filter/route.ts:15-34`，读取 `config.SiteConfig?.CustomAdFilterVersion` / `CustomAdFilterCode` 在 `:21`、`:26`）。
- 客户端 `loadCustomAdFilterCode`（`src/lib/hls-ad-filter.client.ts:130-160`）：从 `window.RUNTIME_CONFIG.CUSTOM_AD_FILTER_VERSION` 读版本号；版本 0 清缓存直接返回空串（`:135-143`）；命中 `localStorage` 缓存且版本一致直接返回（`:145-147`）；否则 `fetch('/api/ad-filter?full=true')` 并写缓存（`:149-156`）；异常吞掉返回空串（`:158-160`）。
- 执行方式（`src/lib/hls-ad-filter.client.ts:22-47`）：先用 3 条正则去掉 `string|number|boolean|any|void|never|unknown|object` 类型注解（`:25-37`），再 `new Function('type', 'm3u8Content', jsCode + '\nreturn filterAdsFromM3U8(type, m3u8Content);')`（`:38-42`）执行；异常时 `console.error` 后回退默认规则（`:44-46`）。
- 服务端 `/api/proxy-m3u8` 用同样的正则剥类型 + `new Function` 执行自定义代码（`src/app/api/proxy-m3u8/route.ts:154-171`），调用时 `type` 传的是 `source`（`:166`）。

判断：这是「管理员写一段 JS 覆盖过滤函数」的后门式扩展点。正则剥类型注解只能应付极窄的 TS 子集，`new Function` 在浏览器和 Node 服务端都能执行任意代码；对 Takanashi 来说既无必要也不安全，规则应以数据/声明式配置（关键词 + CUE 开关等）表达。

### 1.3 在 hls.js loader 上的挂载点

`createAdFilteringHlsLoader`（`src/lib/hls-ad-filter.client.ts:91-124`）：

- 继承 `HlsLib.DefaultConfig.loader`（`:96`），在构造函数里包 `this.load`（`:97-121`）。
- 仅当 `context?.type === 'manifest' || context?.type === 'level'` 时拦截（`:101-102`），即**只改播放列表文本**，分片/密钥请求不经过过滤。
- 包装 `callbacks.onSuccess`（`:103-118`）：`response.data` 是字符串时调用 `filterAdsFromM3U8(getSource(), response.data, getCustomCode())` 覆盖（`:110-116`），再交回原 `onSuccess`。
- 闭包传入 `getSource` / `getCustomCode`（`:91-95`），每次请求取最新值。

播放页接线（`src/app/play/page.tsx`）：

- 去广告开关 `blockAdEnabled` 读 `localStorage.enable_blockad`，默认 `true`（`:561-567`），并同步到 ref（`:568-571`）；`shouldUseCustomLoader = blockAdEnabledRef.current`（`:8488-8489`）。
- 创建 loader：`createAdFilteringHlsLoader(Hls, () => currentSourceRef.current, () => customAdFilterCodeRef.current)`（`:8363-8368`）。
- 选择 loader：开启时用 `CustomHlsJsLoader`，否则 `Hls.DefaultConfig.loader`（`:8534-8558`）。
- 自定义代码在挂载时加载一次写入 ref（`:594-606`）。
- 播放器内「去广告」按钮切换后销毁并重建播放器（`:8762-8788`）。
- 另一套开关 `externalPlayerAdBlock`（默认 `false`，`:580-587`）只影响外部播放器/鸿蒙原生 HLS：走 `/api/proxy-m3u8?...` 服务端过滤（`:4946-4950`）或在 URL 上加 `adblock=false` 关闭（`:5126-5128`）；服务端代理里对应 `adBlockEnabled` 分支（`src/app/api/proxy-m3u8/route.ts:149-176`），子 m3u8 链接继续指向 `/api/proxy-m3u8` 并携带 `adblock=false`（`:350-356`）。
- 短剧播放页复用同一 loader（`src/app/duanju/play/page.tsx:508-518`，自定义代码加载在 `:700`）。

## 2. 线路测速

### 2.1 测速函数 `getVideoResolutionFromM3u8`（`src/lib/utils.ts:712-988`）

签名与返回（`:712-721`）：`(m3u8Url, timeoutMs = 6000, signal?) => { quality, loadSpeed, pingTime, bitrate }`。

实现事实：

- **不用 HTTP Range，不用固定字节数**。内部 `await import('hls.js')`（`:723`），创建隐藏 `<video muted preload="metadata">`（`:728-730`），用 `new Hls({ loader: FetchLoader, fetchSetup: (context, initParams) => new Request(context.url, { ...initParams, cache: 'no-store' }) })`（`:751-756`）直接 `hls.loadSource(m3u8Url)` + `hls.attachMedia(video)`（`:972-973`）。即：由 hls.js 自己拉播放列表（master 或媒体）、选流、拉分片；对 master playlist 的支持是 hls.js 自带的，不是自写解析。
- **延迟 ping**：对 m3u8 URL 发 `fetch(url, { method: 'HEAD', mode: 'no-cors', cache: 'no-store', signal })`（`:732-749`），`pingTime = performance.now() - pingStart`；成功或失败都记录耗时（`:744-749`）。`no-cors` 下拿不到状态码，失败也计一个数；cleanup 时 abort（`:769`）。
- **速度采样**：监听 `Hls.Events.FRAG_LOADED`（`:876-918`）：
  - 只看 `data.frag.type === 'main'` 且非 `initSegment`（`:877-883`）；忽略初始化分片和独立音轨。
  - `size = data.payload.byteLength`，`loadTime = (data.part?.stats || data.frag.stats).loading` 的 `end - start`（`:885-888`）。
  - 累加 `sampledBytes` / `sampledLoadTime`（`:909-910`）；首个分片到达时启动 1 秒墙钟定时器（`:911-916`）。
  - `updateSampledSpeed`（`:855-873`）：仅当 `(samplingWindowElapsed || sampledLoadTime >= 1000)` 且 `sampledBytes >= 256 * 1024` 且 `sampledLoadTime > 0` 时计算 `sampledBytes / 1024 / (sampledLoadTime / 1000)` KB/s，格式化为 `x.x KB/s` 或 `x.x MB/s`，置 `hasSpeedCalculated = true`（`:866-871`）。
  - 用 `PerformanceResourceTiming.transferSize === 0 && decodedBodySize > 0` 判断浏览器缓存命中并跳过（`:895-907`）。
  - 码率估算：`estimatedBitrate = round(size * 8 / fragmentDuration)`（`:890-893`）。
- **画质判定**：`video.onloadedmetadata` 后按 `video.videoWidth` 分档：`>=3840 4K`、`>=2560 2K`、`>=1920 1080p`、`>=1280 720p`、`>=854 480p`、`>0 SD`、否则 `未知`（`:782-796`，在 `resolveCurrentState` 中读取；`:967-970` 触发）。
- **超时**：`setTimeout(timeoutMs)`（`:816-825`）：若已拿到元数据或已算出速度则宽容 `resolveCurrentState()`（`:817-818`），否则 `reject(new SpeedTestError('timeout', 'Timeout loading video metadata'))`（`:821-823`）。
- **错误分类**：`SpeedTestError` 的 `type` 只有 `'timeout' | 'unreachable'`（`:691-705`）。`video.onerror` → `unreachable`（`:828-838`）；hls.js `ERROR` 事件中 `data.fatal` 才处理（`:921-964`），`details` 含 `timeout` 归 `timeout`，其余（网络/404/解析失败）归 `unreachable`（`:954-962`）。
- **415 特例**：若致命错误 `statusCode === 415` 且 URL 含 `/api/proxy-m3u8` 或 `/api/proxy/vod/m3u8`，视为底层二进制媒体流「免测速通过」，直接 `resolve({ quality: '原生画质', loadSpeed: '直连', pingTime: 10, bitrate: '未知' })`（`:934-951`）。
- 完成条件：`hasMetadataLoaded && (hasSpeedCalculated || actualLoadSpeed !== '未知')` 同时满足才 resolve（`:845-853`）；否则靠超时兜底，可能返回 `loadSpeed: '未知'`。

### 2.2 播放页优选（`src/app/play/page.tsx`）

偏好与开关：

- `optimizationEnabled` 读 `localStorage.enableOptimization`，默认 `true`（`:2432-2444`）。
- `preferStrategy`：`'fast' | 'full'`，默认 `'fast'`（`:2460-2468`）。
- `preferMode`：`'balanced' | 'resolution' | 'speed'`，默认 `'balanced'`（`:2470-2479`）。
- 进入播放页时：搜索入口 / `prefer=true` / 未指定线路的 TVBox 单源入口会走优选（`:11174-11180`）；优选前排除 `openlist`、`emby*`、`xiaoya`、`script:*`（`:6141-6164`）。

参与测速的条目与 tvbox 桥接：

- `TVBOX_BRIDGE_MAX_TEST_LINES = 5`、`TVBOX_BRIDGE_MAX_SEARCH_SOURCES = 10`、`TVBOX_BRIDGE_PROBE_BATCH_SIZE = 100`（`src/lib/tvbox-bridge.shared.ts:28-34`）。
- 多源优选时，每个 tvbox 源最多取前 5 条线路、最多 10 个 tvbox 源参与（`src/app/play/page.tsx:3448-3472`）；当前源多线路优选（`scope='current-source-lines'`）不限线路数、不截断（`:3464-3466`）。
- 测速前补详情：对缺线路的 tvbox 源先拉 `/api/source-detail`，并发 4（`:3385-3446`，`Promise.all` 长度 `Math.min(4, ...)` 在 `:3427-3432`）。
- 线路播放地址是 `/api/tvbox-bridge/play?...` 懒解析 URL；批量解析走 `probeTVBoxBridgePlaybackLines`（`:3647-3649`），快速模式下逐条在测速任务里解析并带 15s 超时（`:3716-3720`）。

单条线路测速 `testSingleSource`（`:3657-3786`）：

1. 取剧集：`testEpisodeUrl`（`:3628-3641`）——当前源多线路模式用当前集下标（`resolveEpisodeIndexForLine`）；多源模式 `episodes.length > 1 ? 1 : 0`，即**测第二集**，不是首集/中间集。
2. 媒体类型与代理 URL 形态（`:3698-3706`）：`.m3u` 或非 `.mp4/.flv/.webm/.mkv/.avi/.mov` 视为 m3u8；`directplay` 且域名在代理名单时改写成 `/api/proxy-m3u8?url=...&source=directplay&token=...`；`source.proxyMode` 时改写成 `/api/proxy/vod/m3u8?url=...&source=...`；否则直接用原始 URL。
3. 阶段一（仅 tvbox）：调 `/api/tvbox-bridge/probe`（POST 批量或单条）拿到真实媒体地址 `result.url` 与 `mediaType`；失败区分 `unsupported`（`hasError:false, unsupported:true`）与 `errorType`（`:3709-3733`）。服务端 `probeLine` 对 `play.isLive` 与 `play.needsParse` 返回 `unsupported: true`（原因「直播线路」「需要二次解析」，`src/app/api/tvbox-bridge/probe/route.ts:28-44`）；无请求头且类型为 hls/mp4 直接给原始地址，否则改写为桥接流代理 `/api/stream`（`:51-59`）。
4. 阶段二：`getVideoResolutionFromM3u8(episodeUrl, 6000, signal)`（`:3735-3754`），媒体超时写死 `mediaTimeoutMs = 6000`。
5. 结果判定：tvbox 源若 `loadSpeed === '未知'`（只拿到元数据没样本）→ 记为 `timeout` 失败，原因「未取得下载样本」（`:3765-3768`）；异常时 `errorType = error instanceof SpeedTestError ? error.type : 'unreachable'`（`:3775-3785`）。

并发与调度：

- `maxConcurrency = allCurrentSourceLines ? 2 : Math.max(1, Math.ceil(testEntries.length / 2))`（`:3788-3790`）。
- `preferStrategy === 'full'`、当前源多线路、或源数 `< 5`：全部并发跑完再选（`:3812-3819`）。
- `fast`：只等权重最高的 5 个源；这些优先源全部完成且至少 1 个成功即结算，不等慢源（`:3821-3894`）。
- tvbox probe 服务端并发：站点 4 × 站内线路 2（`src/app/api/tvbox-bridge/probe/route.ts:180-218`），每批最多 100 条（`route.ts:138`、`shared.ts:34`）。

选线评分 `calculateSourceScore`（`:3898-3982`）：

- 先过滤成功项：`!hasError && !unsupported`（`:3496-3499`）；若一个都没成功，回退权重最高源（`:3535-3549`）。
- 速度/延迟归一基准：`maxSpeed = 本批有效速度最大值`（无则 1024）、`minPing/maxPing = 本批有效延迟最小/最大`（无则 50/1000）（`:3551-3573`）。
- 维度权重（`:3913-3922`）：`resolution {quality 0.6, speed 0.25, ping 0.15}`、`speed {quality 0.15, speed 0.55, ping 0.3}`、`balanced {quality 0.4, speed 0.4, ping 0.2}`。
- 分辨率分（`:3925-3943`）：4K=100、2K=85、1080p=75、720p=60、480p=40、SD=20、其他（含「未知」「原生画质」）=0。
- 速度分（`:3946-3962`）：`speedKBps / maxSpeed * 100`，夹到 0–100；`未知`/`测量中...`/格式不匹配给 30。
- 延迟分（`:3965-3976`）：`(maxPing - ping) / (maxPing - minPing) * 100`；`ping <= 0` 给 0；所有延迟相同给 100。
- 权重加分：`score += weight`（`source.weight`，直接加在 0–100 总分上，`:3978-3981`），结果四舍五入两位（`:3981`）。
- 按总分降序取第一（`:3585-3603`）；若命中 tvbox 某条线路，回写 `activeLine` 与该线路的 `episodes`（`:3613-3624`）。测速结果同时写入 `precomputedVideoInfo`（`:3486-3494`），供换源面板复用。

### 2.3 换源面板测速（`src/components/EpisodeSelector.tsx`）

- 超时：`speedTestTimeout` 读 `localStorage.speedTestTimeout`，默认 6000（`:641-650`）；桥接解析独立上限 `BRIDGE_PARSE_TIMEOUT = 15000`（`:652-653`）。
- 测速地址解析 `resolveSpeedTestUrl`（`:805-831`）：tvbox 懒解析 URL 先调 `/api/tvbox-bridge/probe`；`unsupported` 单独返回，失败返回 `failed`。
- `probeStream`（`:838-874`）：普通 URL 直接 `getVideoResolutionFromM3u8(episodeUrl, speedTestTimeout)`（`:842-844`）；tvbox 先解析（与 15s 超时 race，超时抛 `SpeedTestError('timeout', '解析播放地址超时')`，`:846-863`）；`unsupported` 抛 `UnsupportedLineError`（`:864-866`）；`failed` 抛 `unreachable`（`:867-869`）；解析成功再测媒体 URL（`:871`）。
- 选哪一集：`episodes.length > 1 ? episodes[1] : episodes[0]`（`:904-905`）。
- 状态写入（`:877-955`）：无剧集 → `hasError + unreachable + reason:'无剧集'`（`:890-903`）；tvbox 且 `loadSpeed === '未知'` → 按 `timeout` 失败（`:923-926`）；`UnsupportedLineError` → `{ unsupported: true, reason }` 且不置 `hasError`（`:930-943`）；其他异常按 `SpeedTestError.type` 写 `hasError`（`:944-947`）。
- 并发：每张卡内线路限 2 并发（`:1073-1098`）；「重测全部」每批最多 5 个源（`:1145-1151`）。
- 结果使用：换源列表在初始测速完成后按速度降序排序，当前源始终置顶；失败/不支持按 0、未测按 -1（`:1765-1796`）；`parseSpeedToKBps` 把 `MB/s` 乘 1024 转 KB/s，无效返回 -1（`:1357-1373`）；卡片徽标显示「不支持测速」「超时」「无法访问」或「分辨率 · 速度 · 延迟」（`:1862-1884`），线路按钮 tooltip 显示 `分辨率 · 速度 · 延迟ms`（`:1963-1975`）。

### 2.4 结果状态语义汇总

类型定义 `SourceVideoInfo`（`src/lib/types.ts:6-16`）：`quality/loadSpeed/pingTime/bitrate` + 可选 `hasError`、`errorType: 'timeout' | 'unreachable'`、`unsupported`、`reason`。

| 状态 | 触发条件 | 是否算成功 | 证据 |
|---|---|---|---|
| 成功 | 拿到元数据且算出速度（或 415 免测特例） | 是，参与评分 | `utils.ts:845-873`、`:934-951` |
| `unsupported` 不支持测速 | tvbox 线路为直播流或需网页二次解析；或换源面板 probe 返回 unsupported | 否，但**不算故障**，不参与评分，排序按 0 | `probe/route.ts:28-44`、`EpisodeSelector.tsx:930-943`、`play/page.tsx:3721-3724` |
| `timeout` | 超时窗口内无元数据/无速度；HLS 致命错误 details 含 timeout；tvbox 解析 15s 超时；tvbox 只拿到元数据 `loadSpeed==='未知'` | 否，排除出评分 | `utils.ts:816-825`、`:954-962`、`play/page.tsx:3765-3768`、`EpisodeSelector.tsx:861-863`、`:923-926` |
| `unreachable` | `video.onerror`；HLS 非超时致命错误（网络/CORS/404/解析失败）；桥接解析失败；非 SpeedTestError 异常 | 否，排除出评分 | `utils.ts:828-838`、`:954-962`、`play/page.tsx:3781-3784`、`EpisodeSelector.tsx:867-869`、`:944-947` |
| `未知` | 超时兜底时已有元数据但未算出速度；`quality` 在 `videoWidth` 为 0 时也是「未知」 | 普通源可能仍算成功（速度分 30）；tvbox 源按 timeout 失败 | `utils.ts:758-759`、`:794-796`、`:816-818`；`play/page.tsx:3765-3768` |
| 未开始 / 未完成 | 快速策略提前结算时被截断的条目 | 否，不参与评分 | `play/page.tsx:3521-3523`、`:3848-3858` |
| 全部失败 | 无任何成功项 | 回退权重最高源（或保留原线路） | `play/page.tsx:3535-3549` |

## 3. 可抄 / 慎抄 / 不抄

### 可抄

1. **loader 只拦播放列表、不碰分片**：在 `context.type === 'manifest' || 'level'` 的 `onSuccess` 里改 `response.data` 文本（`hls-ad-filter.client.ts:101-118`）。Takanashi 的 HLS 过滤也应只作用于 m3u8 文本，分片字节流不改写。
2. **三态语义**：`unsupported`（不支持测速，不算故障）/ `timeout` / `unreachable` 分开，UI 文案区分「不支持测速」「超时」「无法访问」（`types.ts:6-16`、`EpisodeSelector.tsx:1862-1884`）。
3. **「只拿到元数据不算测通」**：tvbox 线路 `loadSpeed === '未知'` 按失败处理（`play/page.tsx:3765-3768`、`EpisodeSelector.tsx:923-926`）。Takanashi 两阶段测速里，m3u8 预检通过但样本读取失败/0 字节同样不应算成功。
4. **超时数值量级**：媒体测速 6s、桥接解析 15s（`play/page.tsx:3736`、`EpisodeSelector.tsx:653`）。与 Takanashi 规格的 5s 单请求超时同量级，可作参考；解析阶段单独给更长超时是合理设计。
5. **测速前批量解析 + 结果缓存复用**：tvbox 先 probe 批量拿真实地址并缓存 15s（`tvbox-bridge.client.ts:81-180`），播放页测速结果写入 `precomputedVideoInfo` 供换源面板复用（`play/page.tsx:3486-3494`、`EpisodeSelector.tsx:1158-1174`）。Takanashi 若「测速后点进播放」，复用结果避免重复探测。
6. **全部失败回退**：没有测通线路时回退权重最高源/保留原线路，而不是报错（`play/page.tsx:3535-3549`）。

### 慎抄

1. **关键词过滤**：思路（按分片 URI 关键词丢弃 `#EXTINF` + URI 对）可参考，但 7 个关键词表（`hls-ad-filter.client.ts:6-14`）过短、`/ad/` 等易误伤；Takanashi 应做更严格的匹配（路径段边界、可配置关键词表、大小写归一）并在规格里列默认表。
2. **评分公式**：分辨率档位分 + 速度/延迟相对归一 + 权重系数这套结构透明可参考（`play/page.tsx:3898-3982`），但有三处要改：
   - 速度分相对本批 `maxSpeed` 归一，结果依赖同批其他线路，单独测一条时恒为 100 分；
   - 延迟分相对 `minPing/maxPing` 归一，只有一条线路或延迟全相同时直接给 100；
   - `source.weight` 直接加到 0–100 总分上（`:3978-3981`），权重稍大就压过质量分；Takanashi 应使用绝对阈值或明确的分档，而非相对归一 + 直接加分。
3. **并发数**：`max(1, ceil(n/2))`、当前源 2、每卡 2、每批 5 源都是启发式（`play/page.tsx:3788-3790`、`EpisodeSelector.tsx:1096-1098`、`:1145-1151`），不是固定值。Takanashi 规格固定并发 3 更可测，不必照搬。
4. **测速选集**：多源/换源面板测第二集 `episodes[1]`（`play/page.tsx:3637-3639`、`EpisodeSelector.tsx:904-905`），当前源多线路测当前集（`play/page.tsx:3632-3636`）。Takanashi 规格「首片 + 中间片」比它更明确，不必抄这个选集逻辑。
5. **HEAD ping**：`mode:'no-cors'` 的 HEAD 只测到响应（或失败）耗时，拿不到状态码，CORS 失败也会给一个「延迟」值（`utils.ts:738-749`）。Takanashi 若用 OkHttp 可以拿到真实 TTFB/状态码，不必抄 `no-cors` 的粗糙做法。
6. **两阶段结构**：MoonTVPlus 只对 tvbox 源有「先解析 URL 再测媒体」两阶段，普通源直接 hls.js 拉流（`play/page.tsx:3709-3754`）；它不是「先 m3u8 预检全部线路，再抽首/中片测速」。Takanashi 的两阶段规格是更清晰的设计，不要被 MoonTVPlus 的 tvbox 专用逻辑带偏。

### 不抄

1. **无条件删除 `#EXT-X-DISCONTINUITY`**（`hls-ad-filter.client.ts:58-62`、`proxy-m3u8/route.ts:234-238`）：与广告无关，会破坏正常拼接点语义；Takanashi 应按 CUE 块或明确规则成组删除，而不是见 DISCONTINUITY 就删。
2. **CUE 标签缺失**：MoonTVPlus 完全没有 `#EXT-X-CUE-OUT` / `CUE-IN` 处理（grep 无命中），无法作为 CUE 方案参照，Takanashi 需自定 CUE 块内所有分片（含 `#EXT-X-DISCONTINUITY`）成组丢弃与未闭合 CUE 的处理。
3. **`new Function` 执行管理员自定义代码 + 正则剥 TS 类型**（`hls-ad-filter.client.ts:22-47`、`proxy-m3u8/route.ts:154-171`）：任意代码执行、难调试、正则只覆盖极窄子集；Takanashi 应以声明式规则配置替代。
4. **客户端/服务端两份重复过滤实现**（`hls-ad-filter.client.ts` 与 `proxy-m3u8/route.ts:212-263` 复制粘贴，注释要求同步）：Takanashi 应只保留一个纯函数实现（Kotlin 侧本地过滤），避免双份漂移。
5. **不解析 master playlist、依赖 hls.js 自动选流**（`utils.ts:751-756`、`:972-973`）：MoonTVPlus 的测速「解析 master」是 hls.js 顺带做的，Takanashi 若用 OkHttp 手工测速必须自己解析 master 并选 variant，不能假设 m3u8 一定是媒体列表。
6. **用整片下载累计字节代替 Range 固定采样**（`utils.ts:876-918`，≥256KB 且 ≥1s 才算速度，无上限）：样本大小和耗时随分片大小/网速漂移，慢分片要等到 6s 超时，且无法在服务端/移动端统一实现；Takanashi 的 Range 512KB 固定样本更可控、更可测。
7. **把 `source.weight` 直接加到 0–100 评分上**（`play/page.tsx:3978-3981`）：权重分与质量分不同量纲，容易压过测速结果；Takanashi 规格不应照搬。

## 4. 对 Takanashi 规格的直接启示

- **广告过滤**：保留 MoonTVPlus 的「只改 m3u8 文本、不动分片」挂载点思想，但规则换成「URI 关键词（带路径边界）+ CUE-OUT/CUE-IN 块成组丢弃 + 不无条件删 DISCONTINUITY」，并作为单一纯函数实现（可单测）。不引入自定义代码执行。
- **线路测速**：Takanashi 规格的「两阶段：m3u8 预检全部线路 → 首/中片 Range 512KB、5s 超时、并发 3」比 MoonTVPlus 更明确可控；可借鉴其状态语义（unsupported/timeout/unreachable/未知）、「只拿到元数据不算测通」、「全部失败回退」和「测速结果缓存复用」，不要照搬其相对归一评分、`weight` 直接加分、整片累计采样与选第二集的做法。
