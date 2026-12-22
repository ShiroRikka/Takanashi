# media3 拦截 m3u8 与中转代理共享过滤的接入点调研

- 来源：wayfinder 研究票 #128「media3 拦截 m3u8 与中转代理共享过滤的接入点调研」。
- 基准：本仓库 `main` @ `4a05b77`（v1.0.4）；media3 **1.11.1**（本地 Gradle 缓存 `*-sources.jar` 逐行核对）；OkHttp **4.12.0**。
- 范围：本机播放（ExoPlayer/media3）与中转投屏（`LocalRelayProxy`）两条链路如何共用同一份 HLS 广告过滤纯函数，以及 media3 的可行接入点对比。过滤规则本身（关键词表、CUE 语义、输出形态）由规格票 #129 定，本文只给接入事实、推荐路径与风险。
- 目的：给「广告过滤」规格与后续实现票提供事实底座；不改产品代码。

## 0. 结论摘要（先看这里）

1. **本机播放当前不走 OkHttp**：`ExoPlayer.Builder(context).build()` 用默认 `DefaultMediaSourceFactory` → `DefaultDataSource.Factory` → `DefaultHttpDataSource`（`HttpURLConnection`）。`app/build.gradle.kts` 只依赖 `media3-exoplayer`、`media3-exoplayer-hls`、`media3-ui`，**没有** `media3-datasource-okhttp`（`app/build.gradle.kts:91,93-95`；`gradle/libs.versions.toml:11,14,45-47`）。OkHttp 只用于采集站请求、图片与中转代理。所以「OkHttpDataSource.Factory 拦截响应体」不是现成路径：既没有这个类，它也没有响应体钩子，还得新增依赖。
2. **推荐接入点**：自定义 `HlsPlaylistParserFactory`（包装 `DefaultHlsPlaylistParserFactory` / `HlsPlaylistParser`），在 `ParsingLoadable.Parser.parse(uri, inputStream)` 里把整段 m3u8 文本交给共享纯函数 `HlsAdFilter.filter(text, baseUrl, enabled)` 改写，再喂给默认解析器。通过自定义 `MediaSource.Factory` 包装器把 `HlsMediaSource.Factory(dataSourceFactory).setPlaylistParserFactory(...)` 注入 `ExoPlayer.Builder.setMediaSourceFactory(...)`（`PlayerScreen.kt:209` 一行改动）。
   - 只拦播放列表请求（`C.DATA_TYPE_MANIFEST`），分片与密钥请求完全不经过解析器（`HlsChunkSource.java:218,222`）；
   - `ParsingLoadable.load` 传给解析器的 `uri` 是**跟随重定向后的最终 URL**（`ParsingLoadable.java:224-225`；`DefaultHttpDataSource.java:299-302`），正好当相对 URI 的基准，与 `LocalRelayProxy` 的 `finalUrl` 口径一致；
   - 重试/缓存行为不变：网络错误仍由 Loader 重试；解析器抛出的 `ParserException` 在默认策略里**不可重试**（`DefaultLoadErrorHandlingPolicy.java:175`），所以过滤必须 **fail-open**（异常时返回原文）；
   - 不改 `PlayerController`（仍 `setMediaItem`），纯函数无 Android 依赖、JVM 单测可覆盖。
3. **中转投屏共享方式**：`LocalRelayProxy.kt:370` 在 `rewritePlaylist(body.string(), finalUrl)` 之前先调用 `HlsAdFilter.filter(body.string(), finalUrl)`，再走现有代理地址改写与白名单登记。过滤必须在 `allowAndProxy` 之前，广告分片 URL 就不会进白名单。`rewritePlaylist` 继续留在 `RelayServer`（它要改写成代理 URL 并登记白名单）。
4. **重要风险**：删除分片会改变 `#EXT-X-MEDIA-SEQUENCE` 推导的隐式 IV（AES-128 无显式 `IV=` 时 `HlsPlaylistParser.java:1433-1436,1567-1576`），导致后续分片解密失败；`#EXT-X-BYTERANGE` 省略 `@offset` 时删除分片会让后续偏移错位（`HlsPlaylistParser.java:1439-1441,1486-1488`）。v1 遇到「AES-128 无显式 IV」或「无 `@offset` 的 BYTERANGE」应整体跳过过滤（fail-open）。media3 原生支持 `#EXT-X-GAP` 占位（不请求分片、保留时长与序号，`HlsMediaChunk.java:449`），但电视端 HLS 播放器未必认 GAP，规格需权衡（见 §5）。

## 1. 现状与约束（file:line）

### 1.1 本机播放链路

- `ui/screens/PlayerScreen.kt:139`：`@OptIn(UnstableApi::class)` 已在 composable 上；`:209`：`val player = remember { ExoPlayer.Builder(context).build() }`；`:213-218` attach/release。
- `ui/player/PlayerController.kt:77-78`：`player: Player?`、`lastMediaUrl: String?`；`:835` `loadCurrent(reload: Boolean = false)`；`:852-856` 构造 `MediaItem.Builder().setUri(url).setMediaId(url)` 并 `target.setMediaItem(item)`；`:216-222` `release()` 时清 `lastMediaUrl`（UI 每次进播放页都新建 ExoPlayer）。
- `ui/player/PlaybackUrls.kt:16-33`：`/play/<单段>` 补成 `/index.m3u8`，所以这类源会被 `Util.inferContentTypeForUriAndMimeType` 识别为 HLS；`/share/<id>` 等非 `.m3u8` 地址按既有行为走 Progressive，不走 HLS 过滤。
- `app/build.gradle.kts:91,93-95` 与 `gradle/libs.versions.toml:11,14,45-47`：OkHttp 4.12.0、media3 1.11.1（`exoplayer` / `exoplayer-hls` / `ui`），无 `media3-datasource-okhttp`。

### 1.2 中转投屏链路（`data/cast/LocalRelayProxy.kt`）

- `:47` `class LocalRelayProxy`；`:171` `private class RelayServer`（会话级端口 + token + 白名单 `allowed`）。
- `:306-315` `proxiedUrl(target)`（`/r/<token>/<base64url(上游)>/<文件名>`，保留扩展名）；`:337-341` `allowAndProxy(url)`（登记白名单 + 换代理地址）。
- `:343-386` `proxyToUpstream(...)`：`:354-361` 请求头浏览器 UA + 以源 origin 为值的 Referer + `Accept: */*` + 透传 Range；`:368` `finalUrl = response.request.url.toString()`；`:369` `isPlaylist(...)`；`:370` `rewritePlaylist(body.string(), finalUrl)`；`:372-381` 以 `application/vnd.apple.mpegurl` + `Cache-Control: no-store` 返回改写后的列表。
- `:388-413` `writeStreamed`（非播放列表流式透传）；`:415-418` `isPlaylist`（Content-Type 含 `mpegurl` 或 URL 路径以 `.m3u8`/`.m3u` 结尾）；`:420-423` `isPlaylistPath`。
- `:430-445` `rewritePlaylist(text, baseUrl)`：`URI="([^"]*)"` 正则改写所有标签行里的 `URI="..."`（含 `#EXT-X-KEY`、`#EXT-X-MAP`、`#EXT-X-MEDIA` 等），非 `#` 行按 URI 行解析并改写为代理地址；`:447-455` `resolve(base, reference)` 用 `okhttp3.HttpUrl.resolve`。
- 注意：`URI="([^"]*)"` 无词边界，也会匹配 `X-ASSET-URI="..."` 这类以 `URI="` 结尾的属性名；对代理改写无害，但**不要**把这个正则复用到广告关键词匹配上。

## 2. media3 1.11.1 可扩展接入点（选项对比）

### 2.1 官方扩展点与证据（media3 1.11.1 sources）

- `HlsMediaSource.Factory`：
  - 构造 `Factory(DataSource.Factory)`（`HlsMediaSource.java:146`）或 `Factory(HlsDataSourceFactory)`（`:167`）；
  - `setPlaylistParserFactory(HlsPlaylistParserFactory)`（`:243`）；
  - `setPlaylistTrackerFactory(HlsPlaylistTracker.Factory)`（`:260`）；
  - `createMediaSource(MediaItem)`（`:410`）；若 `streamKeys` 非空，会用 `FilteringHlsPlaylistParserFactory` 包一层（`:423-427`）；本应用不设 streamKeys，无交互；
  - `getSupportedTypes()`（`:457`）。
- `HlsPlaylistParserFactory`（`HlsPlaylistParserFactory.java:30,43-45`）：两个方法，`createPlaylistParser()` 与 `createPlaylistParser(HlsMultivariantPlaylist, HlsMediaPlaylist?)`，返回 `ParsingLoadable.Parser<HlsPlaylist>`。`DefaultHlsPlaylistParserFactory` 直接 new `HlsPlaylistParser`（`DefaultHlsPlaylistParserFactory.java:24-39`）。
- `DefaultHlsPlaylistTracker`：
  - 初始播放列表：`playlistParserFactory.createPlaylistParser()`（`DefaultHlsPlaylistTracker.java:193`），`ParsingLoadable` 用 `C.DATA_TYPE_MANIFEST`（`:188-196`）；
  - 媒体播放列表（含每次刷新）：`createPlaylistParser(multivariantPlaylist, playlistSnapshot)`（`:1131`），`ParsingLoadable` 同样 `DATA_TYPE_MANIFEST`（`:1148`）；两个 DataSource 都是 `dataSourceFactory.createDataSource(C.DATA_TYPE_MANIFEST)`（`:190,941`）。
  - 直播卡死判定：`DEFAULT_PLAYLIST_STUCK_TARGET_DURATION_COEFFICIENT = 3.5`（`:77,128`），不变则抛 `PlaylistStuckException`（`:1180-1181`）。
- `ParsingLoadable.load()`（`ParsingLoadable.java:218-227`）：先 `dataSource.resetBytesRead()`，再 `dataSource.getUri()` 取**重定向后的最终 URI**（`DefaultHttpDataSource.java:299-302` 返回 `connection.getURL()`；`OkHttpDataSource` 返回 `response.request.url`），然后 `parser.parse(dataSourceUri, inputStream)`（`:224-225`）。
- 分片与密钥不经过解析器：`HlsChunkSource.java:218` 媒体 DataSource（`DATA_TYPE_MEDIA`）、`:222` 密钥 DataSource（`DATA_TYPE_DRM`）；分片 URI 在播放期按 `playlist.baseUri` 解析（`HlsChunkSource.java:593-594`、`HlsMediaChunk.java:115`）。
- `DefaultMediaSourceFactory`：
  - `DefaultMediaSourceFactory(Context)`（`:137-138`）→ `new DefaultDataSource.Factory(context)`；`setDataSourceFactory`（`:333-335`）；
  - `createMediaSource`（`:533-548`）用 `Util.inferContentTypeForUriAndMimeType(uri, mimeType)`（media3-common `Util.java:3129`）选类型；
  - HLS 工厂由私有 `DelegateFactoryLoader`（`:699`）反射 `HlsMediaSource$Factory`（`:881-886`）构造，**没有公开 getter** 能拿到内部 HLS 工厂；
  - `ExoPlayer.Builder.setMediaSourceFactory(MediaSource.Factory)`（`ExoPlayer.java:656`）。
- `ResolvingDataSource`（`ResolvingDataSource.java:45,108`）：只能在 `open` 前改 `DataSpec`（URI/请求头），**拿不到响应体**，不适用。
- `OkHttpDataSource` 在独立 artifact `androidx.media3:media3-datasource-okhttp`（当前未依赖）；其 `Factory` 也没有响应体钩子，只能在 OkHttp `Interceptor` 里缓冲并重写 body，再自己接线 `MediaSource.Factory`。

### 2.2 方案对比

| 方案 | API 可行性 | 对分片请求影响 | 重试与缓存 | 每个请求重写 | 相对 URI | 最小改动 | 结论 |
|---|---|---|---|---|---|---|---|
| **A. 自定义 `HlsPlaylistParserFactory` 包装默认解析器**（经自定义 `MediaSource.Factory` 注入 `HlsMediaSource.Factory`） | 官方公开扩展点（`@UnstableApi`，已有 `FilteringHlsPlaylistParserFactory` 先例） | 无：只走 `DATA_TYPE_MANIFEST`，分片/密钥不经解析器 | 解析在 Loader 线程、网络重试之后；`ParserException` 不可重试，需 fail-open | 每个播放列表请求（初始 + 每次刷新）都过一遍 | 解析器拿到重定向后的最终 `uri`，直接作 base | 1 个纯函数 + 1 个 media3 适配文件 + `PlayerScreen.kt:209` 一行 | **推荐** |
| B. `OkHttpDataSource.Factory` + OkHttp Interceptor 改响应体 | 需新增 `media3-datasource-okhttp:1.11.1` 依赖；还要自定义 `MediaSource.Factory` 接线 | 拦截器看得到所有请求，需按 URL/Content-Type 嗅探并只改 m3u8 | 要自己处理重定向、gzip、`Content-Length`、`ResponseBody` 重建 | 每个请求 | 需从 `response.request.url` 取最终 URL | 高（新依赖 + 拦截器 + 工厂接线） | 不推荐 |
| C. 自定义 `DataSource` 包装 + `HlsDataSourceFactory`（按 `DATA_TYPE_MANIFEST` 只包装播放列表） | `HlsMediaSource.Factory(HlsDataSourceFactory)` 可行；仍需自定义 `MediaSource.Factory` | 只包装 manifest 请求 | 要完整实现 `DataSource` 契约（open/read/close/getUri/getResponseHeaders/TransferListener、缓冲、错误清理、统计字节与改写后不一致） | 每个 manifest 请求 | 要自己保留 `getUri()` 最终 URL | 中高 | 不推荐（比 A 多一层契约） |
| D. `ResolvingDataSource` | 只能改 `DataSpec` | — | — | 拿不到响应体 | — | — | 不可行 |
| E. 自定义 `HlsPlaylistTracker` | `setPlaylistTrackerFactory` 存在 | — | — | — | — | 要实现完整 tracker 接口，工作量巨大 | 不推荐 |
| F. 在 `PlayerController` 直接 `HlsMediaSource` + `ExoPlayer.setMediaSource` | 需改 `Player` 抽象（现为 `Player` 接口 + 测试假体）并在控制器里做内容类型判断 | 无 | 同 A | 同 A | 同 A | 高（破坏控制器抽象与现有测试） | 不推荐 |

### 2.3 推荐方案与最小改动路径

```
PlayerScreen.kt:209
  ExoPlayer.Builder(context)
      .setMediaSourceFactory(AdFilterMediaSourceFactory(context, filterEnabled = { ... }))
      .build()
        └─ AdFilterMediaSourceFactory : MediaSource.Factory
             ├─ HLS（Util.inferContentTypeForUriAndMimeType == CONTENT_TYPE_HLS）
             │    → HlsMediaSource.Factory(DefaultDataSource.Factory(context))
             │        .setPlaylistParserFactory(AdFilteringHlsPlaylistParserFactory(DefaultHlsPlaylistParserFactory(), filterEnabled))
             │            └─ AdFilteringParser.parse(uri, inputStream):
             │                 bytes = inputStream.readBytes()
             │                 if (!enabled) → delegate.parse(uri, ByteArrayInputStream(bytes))
             │                 text = UTF-8(bytes); filtered = HlsAdFilter.filter(text, uri.toString())
             │                 delegate.parse(uri, ByteArrayInputStream(filtered.toByteArray(UTF_8)))
             └─ 其它类型 → DefaultMediaSourceFactory(context)
```

- 新文件（实现票）：
  - `app/src/main/java/com/github/shirorikka/takanashi/data/hls/HlsAdFilter.kt`：纯函数 `filter(text: String, baseUrl: String, enabled: Boolean = true): String`，无 Android import；可用 `okhttp3.HttpUrl`（JVM，已在依赖中）或 `java.net.URI` 解析相对 URI；内部 `try/catch` fail-open 返回原文。
  - `app/src/main/java/com/github/shirorikka/takanashi/ui/player/AdFilterMediaSourceFactory.kt`：`AdFilteringHlsPlaylistParserFactory` + `AdFilteringParser` + `AdFilterMediaSourceFactory`；文件级 `@OptIn(UnstableApi::class)`；`MediaSource.Factory` 的 `setDrmSessionManagerProvider` / `setLoadErrorHandlingPolicy` / `setCmcdConfigurationFactory` / `setSubtitleParserFactory` / `setDownloadExecutor` 等 setter 同时转发给两个内部工厂并返回 `this`；`createMediaSource` 按 `Util.inferContentTypeForUriAndMimeType` 路由；`getSupportedTypes` 取并集或委托默认工厂。
- 修改：
  - `PlayerScreen.kt:209`：创建播放器时注入 `AdFilterMediaSourceFactory`；`filterEnabled` 传 lambda（读全局设置，解析时实时读取；`PlayerScreen` 已有 `@OptIn(UnstableApi::class)`，`:139`）。
  - `LocalRelayProxy.kt:370`：`rewritePlaylist(HlsAdFilter.filter(body.string(), finalUrl), finalUrl)`（先过滤再代理改写；广告分片 URL 不进白名单）。
- 不加依赖：解析器方案与网络栈无关；以后若切到 `OkHttpDataSource`，A 方案不变。
- 开关即时性：已加载的 VOD 播放列表不会因开关变化自动重取；解析时读 lambda，切集/换线/重试/下一集生效。需要立即生效时由控制器调用现有 `loadCurrent(reload = true)`（`PlayerController.kt:835`，目前私有；规格 #129 决定是否暴露 `onAdFilterChanged` 之类入口）。

## 3. `LocalRelayProxy` 可抽取边界

### 3.1 现状结构

- `RelayServer`（`LocalRelayProxy.kt:171`）持有 socket、白名单 `allowed`、`token`、`baseUrl`。
- 播放列表路径：`proxyToUpstream` `:368` 取 `finalUrl` → `:369` `isPlaylist` → `:370` `rewritePlaylist(body.string(), finalUrl)` → `:372-381` 返回。`rewritePlaylist`（`:430-445`）做两件事：解析每个 URI/属性为绝对地址，并通过 `allowAndProxy`（`:337-341`）登记白名单 + 换代理地址。
- 纯字符串工具：`isPlaylist`（`:415-418`）、`isPlaylistPath`（`:420-423`）不依赖 Android；`resolve`（`:447-455`）用 `HttpUrl`，JVM 可用。

### 3.2 共享纯函数边界

```
HlsAdFilter.filter(text: String, baseUrl: String, enabled: Boolean = true): String
```

- 输入：原始 m3u8 文本（UTF-8 解码后）、该播放列表的最终 URL（重定向后）、开关；输出：过滤后的 m3u8 文本。
- 不依赖 Android；不碰网络；不做代理改写；不登记白名单；不做 I/O。
- 内部职责（规则细节由 #129 定）：识别 master（`#EXT-X-STREAM-INF`，`HlsPlaylistParser.java:93,356`）则原样返回；识别 media；按状态机丢弃广告分片与 CUE 区间；保留 `#EXT-X-KEY` / `#EXT-X-MAP` / `#EXT-X-DISCONTINUITY` 等结构标签（不无条件删 `DISCONTINUITY`，见 §4）。
- 两处调用：
  - 本机：`AdFilteringParser.parse` 里 `HlsAdFilter.filter(text, uri.toString())`；
  - 中转：`LocalRelayProxy.kt:370` `rewritePlaylist(HlsAdFilter.filter(body.string(), finalUrl), finalUrl)`。
- 可顺带抽取（可选、非必需）：`isPlaylist` / `isPlaylistPath` 移到 `HlsAdFilter` 或独立 `HlsPlaylistDetection`；`resolve(base, ref)` 若两处都要用可放共享工具，但 `LocalRelayProxy` 的 `resolve` 保持不动也完全可以。
- 不抽取：`rewritePlaylist`（依赖 `allowed`、`proxiedUrl`、`allowAndProxy`，是代理专属）；`proxiedUrl`、`safeFileName`、socket/线程逻辑。

### 3.3 抽取对照

| 逻辑 | 去向 | 理由 |
|---|---|---|
| 广告分片 / CUE 判定与丢弃 | `HlsAdFilter.filter`（新，纯函数） | 两处共用、可 JVM 单测 |
| 相对 URI 解析基准 | `filter` 内部用 `baseUrl` 解析；输出保留原 URI 行（相对/绝对都不动） | 本机 media3 按 `playlist.baseUri` 解析（`HlsChunkSource.java:593-594`），中转 `rewritePlaylist` 会再解析并改代理地址 |
| `isPlaylist` / `isPlaylistPath` | 可移入 `HlsAdFilter` 或保留 | 纯字符串，无副作用 |
| 代理地址改写 + 白名单 | 留在 `RelayServer.rewritePlaylist` / `allowAndProxy` | 依赖会话 token、`baseUrl`、`allowed` |
| `resolve` | 可共享；保留也可 | 都用 `HttpUrl.resolve` 语义 |

## 4. 风险清单（规格 #129 必须逐条落规则）

1. **结构标签不能丢**：`HlsPlaylistParser` 要求首行 `#EXTM3U`（`HlsPlaylistParser.java:348,385-402`，BOM 容忍在 `:387`）；媒体列表类型识别依赖 `TARGETDURATION` / `MEDIA-SEQUENCE` / `EXTINF` / `KEY` / `BYTERANGE` / `DISCONTINUITY` / `DISCONTINUITY-SEQUENCE` / `ENDLIST` 任一出现（`:356-366`），全丢会抛 "could not identify any tags"（`:382`）。过滤只删分片对（`#EXTINF` + URI）与 CUE 标记，绝不动 `#EXT-X-TARGETDURATION`、`#EXT-X-ENDLIST`、`#EXT-X-MEDIA-SEQUENCE`、`#EXT-X-VERSION` 等。
2. **空分片列表**：过滤后 `segments.isEmpty()` 时 media3 不崩：`HlsMediaSource.java:660-670` 把起始位置置 0，`HlsChunkSource.java:310,556` 视作 end-of-stream。但用户体验是瞬间结束；需要应用层错误态（规格 #129 定）。直播刷新后若窗口内全是广告、过滤后仍是空列表且 `mediaSequence` 不变，会被判 stuck（`DefaultHlsPlaylistTracker.java:77,1180-1181`）。CMS 采集站以 VOD 为主，影响小。
3. **`#EXT-X-DISCONTINUITY` 不能无条件删**（MoonTVPlus 的做法不抄）：它驱动 `relativeDiscontinuitySequence`（`HlsPlaylistParser.java:1094`）与时间戳重置（`HlsMediaChunk.java:163-164,213`）。CUE 区间内是否连 `DISCONTINUITY` 一起丢、区间边界残留的 `DISCONTINUITY` 是否保留，由 #129 定；`#EXT-X-DISCONTINUITY-SEQUENCE`（`:1091-1093`）必须保留。
4. **`#EXT-X-KEY` URI 不能当分片匹配/删除**：关键词匹配只作用于分片 URI 行（`#EXTINF` 后一行），不要匹配 `#` 标签行；`#EXT-X-KEY` 必须原样保留，中转里继续由 `rewritePlaylist` 把 `URI="..."` 改写成代理地址（`LocalRelayProxy.kt:432-441`）。
5. **AES-128 隐式 IV 风险**：`#EXT-X-KEY:METHOD=AES-128` 且无显式 `IV=` 时，media3 用 `Long.toHexString(segmentMediaSequence)` 当 IV（`HlsPlaylistParser.java:1433-1436,1567-1576`），`segmentMediaSequence` 按解析到的 URI 行递增；删掉一个广告分片会让后续分片的隐式 IV 全部错位 → 解密失败。建议：检测到 AES-128 且无 `IV=` 时**跳过删除**（fail-open 返回原文）。显式固定 `IV=`、`METHOD=NONE`、DRM 不受此影响（DRM 仍可能受序列变化影响密钥切换，但无隐式 IV）。
6. **`#EXT-X-BYTERANGE` 隐式偏移**：省略 `@offset` 时偏移接续上一分片（`HlsPlaylistParser.java:1439-1441,1486-1488`），删除分片会让后续 byte range 错位。建议：存在 `#EXT-X-BYTERANGE` 且无 `@offset` 时跳过删除，或按 #129 规则调整。
7. **`#EXT-X-MAP` 不能丢**：fMP4 初始化分片对后续分片生效（`HlsPlaylistParser.java:937-967`）；广告块自带 MAP 时删除 MAP 可能破坏后续内容，建议所有 MAP 行保留。
8. **CUE 区间**：media3 不识别 `#EXT-X-CUE-OUT` / `#EXT-X-CUE-IN`（parser 无相关常量，未知 `#EXT` 标签只进 `tags`，`HlsPlaylistParser.java:908-912`）；`#EXT-X-DATERANGE` 的 Apple interstitial（`com.apple.hls.interstitial`、`CUE=` 属性，`:312,1217-1220`）是另一套机制，v1 不处理。未闭合的 `CUE-OUT`（无 `CUE-IN`，直播或截断）若一路丢到结尾会清空整个列表，必须守卫：过滤后无任何分片则返回原文（fail-open）或按 #129 约定。嵌套/重复 CUE、无 `CUE-OUT` 的 `CUE-IN` 状态机需容错。
9. **master vs media**：含 `#EXT-X-STREAM-INF` 视为 master，原样返回；不要按关键词丢变体 URI。master 的媒体变体由 media3 tracker 通过同一 parser factory 加载（`DefaultHlsPlaylistTracker.java:1131`），同样会被过滤；中转侧 master 由 `rewritePlaylist` 改写变体地址，变体列表再经 `proxyToUpstream` 被过滤。
10. **相对 URI**：过滤用最终 URL 解析后做关键词匹配，输出可保留原样（相对/绝对）；media3 按 `playlist.baseUri`（即解析器收到的最终 `uri`）解析，中转 `rewritePlaylist` 按 `finalUrl` 解析。解析失败时保留原行、不匹配关键词。
11. **LL-HLS / 高级标签**：`#EXT-X-PART` / `#EXT-X-PRELOAD-HINT` / `#EXT-X-RENDITION-REPORT` 的 `URI="..."` 属性不被关键词匹配；`#EXT-X-SKIP` 增量更新基于 `previousMediaPlaylist.segments` 下标（`HlsPlaylistParser.java:1012-1038`），过滤删过分片后可能触发 `DeltaUpdateException`，tracker 会回退全量刷新（`DefaultHlsPlaylistTracker.java:1064-1075`），可接受；v1 不专门支持 LL-HLS。
12. **`#EXT-X-GAP` 替代删除（备选，不默认）**：media3 支持 GAP（`HlsPlaylistParser.java:1102-1103`，`HlsMediaChunk.java:449` 跳过 `loadMedia`），保留时长/序号/隐式 IV，避免删分片的 IV 与 BYTERANGE 问题；但电视端 HLS 播放器未必支持 GAP，可能仍去请求 URI。共享纯函数若输出 GAP，需规格权衡本机与中转是否允许不同输出形态（#129 决定）。
13. **fail-open**：过滤/解析包装层任何异常（非法 UTF-8、解析失败、意外结构）都应回退原字节给默认解析器，不能把可播流变成不可重试的 `ParserException`（`DefaultLoadErrorHandlingPolicy.java:175`）。
14. **字符集与 BOM**：HLS 规范为 UTF-8；`HlsPlaylistParser` 的 `InputStreamReader` 用平台默认字符集（`HlsPlaylistParser.java:343`，Android 上 UTF-8）。过滤按 UTF-8 解码/编码，保留 BOM（`checkPlaylistHeader` 容忍，`:387`）；若字节不是合法 UTF-8，fail-open。
15. **测试边界**：纯函数 `HlsAdFilter` 可在 JVM 单测（不联网、表驱动）；`HlsPlaylistParser` 依赖 `android.net.Uri`，本仓 `unitTests.isReturnDefaultValues = true` 下不可靠，media3 适配层不做 JVM 单测，按真机/集成验证。
16. **R8/ProGuard**：现有 `DefaultMediaSourceFactory` 已通过反射加载 `HlsMediaSource$Factory` 且 release 正常；推荐方案直接 new `HlsMediaSource.Factory`，无新增反射，安全。
17. **路由一致性**：`AdFilterMediaSourceFactory` 必须用与 `DefaultMediaSourceFactory` 相同的 `Util.inferContentTypeForUriAndMimeType`（`DefaultMediaSourceFactory.java:548`；`Util.java:3129`）判断 HLS，否则会把原本走 Progressive 的地址误当 HLS（或反之）。非 HLS 一律委托 `DefaultMediaSourceFactory`，保留本地文件/字幕/SSAI 等既有分支（当前 `MediaItem` 只用 uri+mediaId，`:852-856`）。
18. **开关切换**：解析时读 lambda；已加载 VOD 不重取，切集/换线/重试生效；立即生效需 `loadCurrent(reload = true)`（`PlayerController.kt:835`）或重建播放器，由 #129 定。

## 5. 对规格票 #129 的输入

- 共享纯函数签名与位置：`data/hls/HlsAdFilter.kt` 的 `filter(text, baseUrl, enabled)`；本机与中转同一实现，不做双份。
- 输出形态二选一（#129 定）：**删除 `#EXTINF`+URI 对**（通用，电视端兼容好；需对 AES-128 隐式 IV 与无 `@offset` BYTERANGE 做跳过守卫）或 **保留分片行加 `#EXT-X-GAP`**（本机 media3 友好，电视端未知）。若选删除，建议在规格里写明「隐式 IV / BYTERANGE 场景 fail-open」。
- 关键词匹配只针对解析后的分片 URI（大小写不敏感、建议匹配路径），不匹配标签行；CUE 状态机与未闭合守卫；`DISCONTINUITY` 处理规则。
- 开关数据流与两处入口、投屏面板提示、空列表/全过滤错误态、`isPlaylist` 复用与测试点。
- ADR-0002 修订：中转投屏边界从「仅转发」扩展为「可改写/过滤播放列表」。

## 6. 证据来源

- 本仓库（`main` @ `4a05b77`）：`ui/screens/PlayerScreen.kt:139,209-218`；`ui/player/PlayerController.kt:77-78,216-222,835-859`；`ui/player/PlaybackUrls.kt:16-33`；`data/cast/LocalRelayProxy.kt:47,171,306-315,337-341,343-386,388-413,415-423,430-455,457-462,527`；`app/build.gradle.kts:91,93-95`；`gradle/libs.versions.toml:11,14,45-47`。
- media3 1.11.1 sources（本地 Gradle 缓存 `androidx.media3:*:1.11.1` `*-sources.jar`）：
  - `HlsMediaSource.java:146,167,243,260,410,423-427,457`；
  - `HlsPlaylistParserFactory.java:30,43-45`；`DefaultHlsPlaylistParserFactory.java:24-39`；`FilteringHlsPlaylistParserFactory.java:24-40`；
  - `DefaultHlsPlaylistTracker.java:77,128,188-196,193,941,1019-1025,1064-1075,1131,1148,1180-1181`；
  - `ParsingLoadable.java:218-227`；
  - `HlsChunkSource.java:218,222,310,556,593-594`；`HlsMediaChunk.java:115,163-164,211-213,449`；
  - `HlsPlaylistParser.java:93,95-116,208,343,348,356-366,382,385-402,463,908-912,937-967,1012-1038,1049-1082,1091-1094,1102-1103,1217-1220,1433-1441,1486-1488,1567-1576`；
  - `DefaultMediaSourceFactory.java:137-138,152-153,333-335,533-548,699,881-886`；
  - `DefaultHttpDataSource.java:299-302`；`DefaultLoadErrorHandlingPolicy.java:121,165-180`；`ExoPlayer.java:656`；`ResolvingDataSource.java:45,108`；
  - `androidx/media3/common/util/Util.java:3129`（`inferContentTypeForUriAndMimeType`）。
- 官方文档：`https://developer.android.com/reference/androidx/media3/exoplayer/hls/HlsMediaSource.Factory`、`https://developer.android.com/reference/androidx/media3/exoplayer/hls/playlist/HlsPlaylistParserFactory`、`https://developer.android.com/reference/androidx/media3/exoplayer/source/DefaultMediaSourceFactory`、`https://developer.android.com/reference/androidx/media3/datasource/okhttp/OkHttpDataSource.Factory`。
