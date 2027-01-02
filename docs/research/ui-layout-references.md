# 视频类 App 布局范式与 Material 3 参照调研（#201）

- 来源：wayfinder 研究票 #201「视频类 App 布局范式与 Material 3 参照调研」。
- 归属地图：#199「全应用 UI 布局改版地图：三套布局方向原型与逐屏规格」。
- 抓取日期：**2027-01-03**（以下所有外部页面、仓库与 issue 快照均以该日为准）。
- Takanashi 基线：`main` @ `4bad083`（v1.2.1 / versionCode 14）。本文中的 `路径:行号` 指向仓库内文件；外部仓库指向下表 commit。
- 范围：只调研**手机竖屏布局范式与数值**，服务三套布局方向原型（A 内容优先 / 紧凑流；B 分区卡片；C 编辑式 / 沉浸式）与后续逐屏规格。不涉及配色、动效、播放页控制层重做。

## 0. 来源与引用说明

外部 App 快照（均于 2027-01-03 通过 `gh api` 读取对应 commit 源码）：

| 仓库 | 角色 | 分支 | commit |
|---|---|---|---|
| `Predidit/Kazumi` | Flutter 番剧聚合 App（多源、详情、追番、搜索） | `main` | `cd76b5b8b85ad4069fe746ab3fd53b79d7138aa9` |
| `jay3-yy/BiliPai` | Jetpack Compose Bilibili 客户端 | `main` | `065c40fe3bc63d890569664dc677cba91a918186` |
| `mtvpls/MoonTVPlus` | Next.js 影视聚合 Web App（响应式移动端） | `main` | `053928e83d1b33bb0c3ffd988258131bf8a0d252` |
| `jarnedemeulemeester/findroid` | Jetpack Compose Jellyfin 客户端 | `main` | `8bb21834948056e09228d1309c7463be1e73d3b5` |
| `mihonapp/mihon` | Jetpack Compose 媒体库 / 详情 / 章节（漫画，布局可横向参照） | `main` | `769177b0ccf90730ec37d313165e28c80d1c1fd7` |
| `androidx/androidx` | Compose Material 3 源码与 tokens | `androidx-main` | `d7a195c70c7d0cc41b9fb7859318d9448e0f7058` |

官方文档与抓取限制：

- `developer.android.com` / `developer.android.google.cn` 的 Window size classes、Canonical layouts、Compose Lazy grids、Accessibility 页面可直接抓取，引用为官方一手文档。
- `m3.material.io` 页面为 JavaScript 渲染，本机 `fetch_content` 直接抓取失败（返回 "Page appears to be JavaScript-rendered"）。M3 规范数值的实际核对来源有三类：**(a)** `androidx/androidx` 的 Material 3 token 源码（编译进 Compose 的一手数值）；**(b)** `md3.io` 的 M3 规范镜像页（页面自述逐 token 对照 m3.material.io）；**(c)** 搜索引擎返回的 m3.material.io 官方页面摘要原文。下文会逐条标明实际来源，不把镜像或摘要写成「已直接打开官方页」。
- 未做真机/模拟器运行与截图测量，全部布局判断来自源码阅读与官方数值。表中标注为「本调研推算」的 360dp 数值是按源码公式手算，不是设备实测。

## 1. 结论摘要（先看这里）

| 主题 | 外部事实 | 对 Takanashi 的提示 |
|---|---|---|
| 搜索入口 | M3 搜索条 56dp 高、全圆角、通常放页面顶部；Findroid/Kazumi 用 56dp 搜索条或 56dp 头部圆钮，BiliPai 搜索工具条最小 `max(48, 输入高)+4`；MoonTV 移动端 48px 输入框 | 现四层竖排（标题→输入框→整行按钮→精确匹配开关）可压成一条 56dp 搜索条 + 行内提交/清除 + 尾部筛选入口；继续观看与最近搜索已有，布局可重排但不删 |
| 结果网格 | 360dp 竖屏：2 列（Findroid/Mihon/BiliPai，约 132–158dp 宽）或 3 列（Kazumi/MoonTV，约 104–108dp 宽）都有一手先例；未见 4 列海报；M3 卡片 12dp 圆角，App 海报角 8–20dp；Takanashi 现 3 列 + 28dp 圆角 | 3 列本身有先例，问题更多在 **28dp 圆角相对 ~100dp 卡宽过大**（28%）；两列更接近 Findroid/Mihon/BiliPai 的「海报 + 标题」密度，三列更紧凑 |
| 源过滤 / 状态 | Kazumi 在 AppBar 下固定 48dp 筛选 chip 条 + 逐源状态文案（检索中/无结果/检索失败/需要验证）；BiliPai 用底部 Sheet 筛 + 区分「无结果 / 被过滤」并给「清除筛选」主按钮 | Takanashi 现失败源/过滤条是网格头部，随滚动消失；可固定或收进 Sheet，并保留「重试全部」「清除筛选」；空态文案区分无结果与被过滤 |
| 详情页 Hero / CTA | Findroid Hero 288dp + 顶部全宽播放按钮；Kazumi 展开头约 412dp + 底部 Extended FAB 常驻「开始观看」；Mihon 紧凑头（封面 ≤100dp 与标题同排）+ 底部 FAB；均无「唯一播放入口埋在内容最末」 | Takanashi 现 Hero 340dp + 底部唯一 `播放第 N 集` 按钮；把主 CTA 提到首屏（Hero 下/元信息后）或常驻 FAB 均有先例；「吸底常驻条」在这 5 个样本中未作为主播放 CTA 出现（需原型自验） |
| 我的 / 设置 | Findroid 用 `surfaceContainer` 分组卡片（标题 `titleSmall` + 16dp 行内边距 + 分隔线 + 24dp 页边距）；Kazumi 紧凑「我的」= 周观看统计 + 5 个大 tile（8dp 间距、最小 80dp 高）；M3 列表行高 56/72/88dp | Takanashi 现 Mine 为 2 张 hero/统计卡 + 6 个 28dp 分组卡（共 8 张）同权重竖排；可改为主次分层（1 个主区 + 分组列表/卡片），但全部入口能力保留 |
| M3 / Compose | 宽度断点 compact `<600` / medium `600–839` / expanded `≥840`；紧凑页边距 16dp、≥medium 24dp；间距 8dp 基准（4/8/12/16/24…）；触摸目标 ≥48dp；`LazyVerticalGrid` 用 `Adaptive(minSize)` 或 `Fixed(n)` | Takanashi 宽屏阈值 600 与 M3 一致；3 Tab 符合 M3 导航栏 3–5 目的地；48dp 是硬底线，现 44dp 选集格/线路行与部分外部控件低于该底线，不宜照抄 |

## 2. 搜索入口与首屏结构

### 2.1 Material 3 规范

- 搜索条通常放在页面顶部以保持醒目、易达；搜索可以是页面主任务（主页搜索条），也可以是次要动作（顶部搜索图标）。聚焦后建议/结果出现在搜索条下方；搜索视图是常用来展示结果的**全屏模态**（来源：Material 3 Search Guidelines <https://m3.material.io/components/search/guidelines>，经 2027-01-03 搜索摘要核对；官方页 JS 渲染未直接抓取）。
- Compose Material 3 `SearchBarTokens`：容器高 **56dp**、形状 `CornerFull`（全圆角）、容器色 `surfaceContainerHigh`、阴影 `Elevation.Level3`、图标 24dp、输入/支持文字 `bodyLarge`。`SearchViewTokens`：docked header 高 56dp、全屏 header 高 72dp、全屏 contained bar 高 56dp（来源：androidx `SearchBarTokens.kt` / `SearchViewTokens.kt`，commit `d7a195c`；`md3.io/components/search/specs/` 亦列出 `container.height 56dp`）。
- 顶部搜索 App Bar 的搜索容器高 56dp（来源：androidx `AppBarSmallTokens.kt:41-42`，`SearchContainerHeight = 56.0.dp`）。

### 2.2 开源视频 / 媒体 App 的首屏与搜索入口

**Findroid（Jellyfin 客户端，Compose）**

- 首页头部是一行 **56dp** 高按钮：左侧服务器胶囊，右侧圆形容器按钮（错误、重试、搜索、用户），每个按钮宽高 `aspectRatio(1f)`（`HomeHeader.kt:52-84`、`:88-152`）。搜索是图标按钮，点击进入 M3 `SearchBar` + `ExpandedFullScreenSearchBar`（`SearchBar.kt:138-148`）。
- 首页 `LazyColumn` 内容顶部留 `safeTop + 88dp`，区块间距 `medium`（Findroid 自己的 16dp）；区块顺序固定为：**推荐轮播 → 继续观看（resumeSection）→ 接下来（nextUpSection）→ 各媒体库最新列表**（`HomeScreen.kt:93`、`:108`、`:110-145`）。`resumeSection` 是横向 `LazyRow`，卡片底部带进度条（`HomeSection.kt:31-44`、`ItemCard.kt:70-72`）。
- 轮播卡 1.77:1（≈16:9）画面 `shapes.large`，底部标题 `titleLarge` 最多 2 行（`HomeCarouselItem.kt:45-80`）。
- 搜索在输入时做长度自适应防抖：`delay(min(50 + 字符数*50, 300)ms)`（`SearchBar.kt:78-84`）。

**Kazumi（番剧聚合，Flutter/M3）**

- 首页 `PopularPage`：`SliverAppBar` 固定工具栏高 **72**，竖屏可展开到 **120**；右侧 actions 是搜索与历史两个 `IconButton`（竖屏显示搜索图标）（`lib/pages/popular/popular_page.dart:164-179`、`:248-263`）。
- 搜索是独立页面：顶部固定 `SysAppBar`，其 `toolbarHeight = top + 56 + 8`（top 在 compact 为 8，short 16，otherwise 24）；中间 `SearchBar` 最小高 **56**、背景 `surfaceContainerHigh`、leading 返回、trailing 清除与以图搜番（`lib/pages/search/search_page.dart:41`、`:198-236`、`:458-474`）。
- 页面左右边距 compact 16 / 否则 24（`search_page.dart:421-424`）。
- 未发起搜索时，搜索条下是「最近搜索」列表：标题行（含「清空」）+ 分隔列表行，每条 `ListTile` 带历史图标与独立删除按钮（`search_page.dart:264-297`、`search_widgets.dart:76-116`）。
- 筛选 chip 行高 **48**，横向滚动，紧贴搜索 AppBar 底部（非 wide 且非 short 时 `pinChips`）（`search_filters.dart:116-150`，`search_page.dart:430-436`、`:484-489`）。

**BiliPai（Compose，B 站客户端）**

- 搜索工具条布局：上下内边距 **4dp**，行最小高 `max(48, inputHeight) + 4`；输入框高度按字号行高算 `max(minHeight, ceil(max(lineHeight, fontSize)+8))`（`SearchScreen.kt:241-257`、`:246-249`）。搜索栏 `heightIn(min = topBarRowMinHeightDp)`（`SearchTopBar.kt:213`）。
- 首屏分三区：热门 / 历史 / 发现，区与区之间 `16dp`，顺序可配置（`SearchLandingUi.kt:293-311`、`:483-510`）。
- 搜索历史固定 **2 列**（`resolveSearchKeywordSectionColumns` 直接 return 2，`SearchLandingUi.kt:148-155`），每行 chips 最小高 **44dp**，删除按钮声明尺寸 **40dp**（`SearchLandingUi.kt:1332-1375`）——两者均低于 48dp 触摸底线，参照时不要照抄尺寸。

**MoonTVPlus（Web，移动端响应式）**

- 移动端头部固定 `h-12`（48px）、左右 `px-4`，左侧是 40×40 圆形搜索按钮；`md:hidden`（`src/components/MobileHeader.tsx:22-35`）。
- 底部导航固定，`minHeight: calc(3.5rem + env(safe-area-inset-bottom))`（≈56px + 安全区），条目 `h-14`（56px）、`text-xs`，横向可滚（`src/components/MobileBottomNav.tsx:166-201`）。
- 搜索页输入框：居中 `max-w-2xl`，输入高 **48px**、`rounded-lg`；页面 `px-4 py-4`（`src/components/SearchPageClient.tsx:1866-1885`）。
- 搜索历史：`flex flex-wrap gap-2` 的圆角胶囊（`px-4 py-2 text-sm rounded-full`）；删除按钮 `w-4 h-4` 且 `opacity-0 group-hover:opacity-100`（`SearchPageClient.tsx:2595-2665`）——桌面 hover 方案，移动端不宜照搬。

### 2.3 Takanashi 现状（基线 `4bad083`）

- 搜索页顶部依次为：`headlineMedium` 裸标题 → `OutlinedTextField` → 整行 `Button`（搜索）→ `ExactMatchToggle`，四层竖排；页面内边距 `20dp`、纵向间距 `12dp`（`SearchScreen.kt:187-241`）。
- 搜索首屏 `SearchHome` 已有：规则配置引导卡 → 「继续观看」横向海报卡（2:3，含片名/线路集/进度/进度文案）→ 「最近搜索」`FlowRow` chips（8dp 间距，标题行带「清空」，chip 独立删除按钮）→ 空提示（`SearchScreen.kt:317-365`、`:572-625`、`:412-495`）。这些能力在布局改版中不得删除。

## 3. 搜索结果：网格密度、卡片与状态区

### 3.1 360dp 竖屏的网格与卡片数值

外部 App 实测/源码规则与 360dp 推算（「本调研推算」按各源码公式手算）：

| 来源 | 手机列数 / 规则 | 360dp 下卡宽（推算） | 封面比例 | 圆角 | 间距 / 边距 |
|---|---|---|---|---|---|
| Kazumi 追番库 | 竖屏固定 **3 列**；minWidth 136dp（宽度 <600dp）（`collect_library_view.dart:455-479`） | compact 页边距 16（`:170-176`）、间距 8 → 卡宽约 104dp | 0.65（≈2:3）（`collect_library_card.dart:254-255`） | 卡宽 <160 用 16dp，否则 20dp（`:238`） | 间距 8（<600dp），竖屏行距 12 |
| Kazumi 搜索结果 | 列表行而非海报网格：`minCardWidth 340`，`columns = max(1, floor((width+8)/(348)))`（`search_widgets.dart:138-141`） | 360dp 下 1 列 | 封面 72×104dp（≈0.69）（`:178`） | 8dp（`:207`） | 行内边距 12dp、行距 8dp；标题 `titleMedium` 2 行 + 原名 1 行 + 评分/年份（`:163-265`） |
| Kazumi 首页热门 | 竖屏固定 **3 列**（宽 >compact 后 5 列、>medium 后 6 列）（`popular_page.dart:124-133`） | 360dp、padding 8、cross 8、main 6 → 卡宽约 109dp | 0.65（`bangumi_card.dart:23-24`） | 用默认 `Card` | padding 8；`mainAxisExtent = width/列数/0.65 + 32sp`（`popular_page.dart:151`） |
| MoonTVPlus 移动搜索 | `grid-cols-3`；`sm` 以上才 auto-fill `minmax(11rem,1fr)`（`SearchPageClient.tsx:2378`） | 容器 `max-w-[95%]`≈342px，gap-x 8px → 约 108px | poster `aspect-[2/3]`（`VideoCard.tsx:1088`、`:1110`） | `rounded-lg` = 8px（`VideoCard.tsx:1034`、`:1083`） | gap-x 8px，gap-y 56px；标题在下方 `mt-2 text-sm truncate` 居中 1 行（`VideoCard.tsx:2140-2169`） |
| Findroid 搜索/库 | `GridCellsAdaptiveWithMinColumns(minSize=160dp, minColumns=2)`（`SearchBar.kt:150`、`LibraryScreen.kt:148`） | 360 − 2×24 = 312；间距 24 → 2 列约 144dp | 竖卡 0.66（≈2:3）（`ItemPoster.kt:52`） | `shapes.small` = 10dp（`Shape.kt:7`；`ItemCard.kt:50`） | contentPadding 24、横纵间距 24（`LibraryScreen.kt:151-152`） |
| Mihon 媒体库 | `GridCells.Adaptive(128.dp)` 或 `Fixed(n)`（`LazyLibraryGrid.kt:22`） | 360 − 2×8 = 344 → 2 列 | 2:3（`MangaCover.kt:21`、`:40`） | 用主题 shape | 内容内边距额外 +8dp（`LazyLibraryGrid.kt:24`） |
| BiliPai 搜索/首页 | `minCardWidth` 默认 **180dp**，`columns = contentWidth / 180`，`contentWidth >= 300` 时至少 2 列，compact 上限 4 列（`HomeFeedGridPolicy.kt:55-77`） | 典型 360dp 屏 → **2 列** | 横封面 16:10（`HomeFeedGridPolicy.kt:85-95`、`VideoCardCoverRatio.kt:10`） | 主题 card | 搜索结果按内容区宽度分列（`SearchResultPageContent.kt:466-495`） |

补充：

- M3 的布局网格在 compact 是 **4 列、16px 边距**（`md3.io/core/layout/grids-spacing/`，其引用 m3.material.io；官方页 JS 渲染未直接抓取）。这是**排版对齐网格**，不是「每行放 4 张海报卡」。官方 Compose Feed 示例用 `GridCells.Adaptive(minSize = 180.dp)`，官方 Lazy grids 文档示例用 `GridCells.Adaptive(minSize = 128.dp)` 或 `GridCells.Fixed(2)` + `spacedBy(16.dp)`（<https://developer.android.com/develop/ui/compose/lists#lazy-grids>、<https://developer.android.com/develop/adaptive-apps/guides/canonical-layouts>）。
- 把 4 列当海报列在 360dp 上会得到约 70dp 宽卡（(360−32−3×16)/4 ≈ 70dp，本调研推算），不适合 2:3 海报 + 标题。
- Takanashi 现状：结果网格 `GridCells.Fixed(3)`、页面左右 20dp、列距 10dp、行距 12dp（`SearchScreen.kt:776-783`），360dp 下卡宽约 100dp（(360−40−20)/3，本调研推算）；收藏页 `GridCells.Adaptive(minSize = 104.dp)` + 10/12 间距（`FavoritesScreen.kt:268-274`），360dp 同样落在 3 列；两处卡片都是 **28dp 圆角**（`SearchScreen.kt:423-425`、`:1082-1084`；`FavoritesScreen.kt:299-301`）。28dp 占 100dp 卡宽约 28%，比外部样本（8–20dp，占卡宽约 8–15%）明显更圆。

### 3.2 卡片信息层级

- **MoonTVPlus**：竖版卡只有「海报 + 标题」，信息压在图上：右上角胶囊显示集数/年份（`9px`/`text-[9px]`，`rounded-full`，`bg-black/60`，`VideoCard.tsx:1503-1550`）；右下角圆形 **源数量角标**（`w-6 h-6`/`sm:w-7 h-7` 圆形，显示聚合源数；点击/悬浮弹出源列表，`VideoCard.tsx:1666-1740`、`:1789`）；失效源在海报上盖「已失效」（`:1224-1230`）；标题在卡片下方居中 1 行截断（`:2140-2169`）。触摸目标（24px 角标、悬停删除）偏小，仅作信息层级参照。
- **Kazumi 追番卡**：海报 0.65 占满上半，底部 footer 是标题（1–3 行自适应）+ 评分/年份/状态标签，右上角状态菜单（`collect_library_card.dart:220-268`、`:405-440`）。搜索列表行：封面 72×104、标题 2 行、原名 1 行、底部评分 + 年份（`search_widgets.dart:223-265`）。
- **Findroid `ItemCard`**：竖卡固定宽 150dp；海报右上角叠下载/已看/未看集数徽标；海报下 `bodyMedium` 标题最多 2 行，若有副标题则 1 行 + `bodySmall` 副标题 1 行；横卡（260dp）底部叠进度条（`ItemCard.kt:46-120`、`HomeCarouselItem.kt`、`ItemPoster.kt:49-53`）。
- **Takanashi `AggregatedMovieCard`** 已有 2:3 海报 + 片名/元信息/N 源角标（本次未改）；外部对照：**源数量作为海报右下角圆形角标**在 MoonTVPlus 有直接先例（`VideoCard.tsx:1666-1740`），但尺寸应按 Takanashi 触摸目标放大，而不是照抄 24px。

### 3.3 源过滤条与失败 / 状态区

- **Kazumi 搜索结果页**：
  - 筛选 chip 条固定在 AppBar 下方（高度 48dp，横向滚动，`search_filters.dart:124-150`）；点击 chip 打开底部 facet sheet（`search_page.dart:152-161`、`search_filters.dart:180-226`）。
  - 结果区顶部有「搜索结果」标题行 + 已隐藏数量提示 + 排序菜单（`search_page.dart:271-284`）；网格为空时按状态分流：加载中转圈（compact 48 / wide 64）、超时用专用 `BangumiMirrorErrorWidget(onRetry)`、空结果用 `GeneralEmptyState` 并提供「清除筛选」等动作（`search_page.dart:311-360`）；列表底部固定 72dp 区域放加载中或「加载更多」（`search_page.dart:315-333`）。
  - 多源检索在 `SourceSheet` 里按源分组：每组标题行最小高 48dp、圆角 16，显示状态标签 `检索中… / N 个结果 / 无结果 / 检索失败 / 需要验证`；每组结果行最小高 64dp（padding 16/14）；超过 1 条时用「展开全部 N 个结果」行（最小高 48dp）；源组可折叠（`source_sheet_view.dart:96-106`、`:205-229`、`:310-330`）。
- **BiliPai 搜索结果**：
  - 过滤入口是顶部工具条上的筛选按钮，打开 `AppModalBottomSheet`；内部按发布时间/时长/分区等分组，每组用 `FlowRow` + 8dp 横纵间距（`SearchVideoFilterSheet.kt:103-130`、`:275-380`）。筛选按钮/清除按钮声明 `heightIn(min = 40.dp)`（`:116`、`:123`），低于 48dp，只作结构参照。
  - 状态区分：错误态 `SearchNativeMessageState(title, message, actionLabel="重试")`（`SearchResultPageContent.kt:332-351`）；空态由 `SearchEmptyStateReason` 分 `NO_RESULTS` / `FILTERED_OUT`，文案不同；主操作按原因给「清除筛选条件」或「搜索再次」，并附 `FlowRow(8dp)` 的其他搜索类型 chip（`SearchEmptyStatePolicy.kt:13-83`、`SearchResultPageContent.kt:352-425`）。各区空态垂直留白 `64dp`（`SearchResultPageContent.kt:879` 等）。
- **MoonTVPlus 搜索结果**：结果标题行显示「可见条数 / 筛选前条数」和「源 completed/total + 转圈」（`SearchPageClient.tsx:2176-2215`）；下方一行是 `SearchResultFilter` 分类过滤 + 「高级」按钮（`:2221-2260`）；空态文案「未找到相关结果」（`:2371-2375`）；错误/重试按钮在结果头（`:2210-2220`）。
- **Findroid**：媒体库网格上方在加载失败时显示 `ErrorCard`（含重试与堆栈详情入口），`LibraryScreen.kt:130-140`、`:196-212`；首页头部错误时出现错误圆钮 + 重试圆钮（`HomeHeader.kt:84-152`）。
- Takanashi 现状：失败源折叠区、源过滤条、状态汇总（空结果/疑似/无法播放）都是 `LazyVerticalGrid` 的整行 span item，随网格一起滚走；重试全部/单源重试、精确匹配空态已有（`SearchScreen.kt:791-824`、`:826-860`）。这些能力保留，位置与固定方式可由 #202 原型决定。

## 4. 详情页：Hero、区块顺序与主 CTA

### 4.1 Hero 与头部尺寸

| 来源 | 头部 / Hero 形态与数值 | 封面 / 海报比例 |
|---|---|---|
| Findroid（电影/剧集） | 顶部通栏 `ItemHeader` **288dp** 高，背景图 + 自透明到页面背景的竖向渐变；标题 `headlineMedium` 最多 3 行压在底部左侧（`ItemHeader.kt:129-152`，`MovieScreen.kt:144-164`） | 底部前景容器不额外放海报；列表卡海报 0.66 |
| Kazumi 详情 | `SliverAppBar.medium` 展开高 **`308 + TabBar 48 + Toolbar 56`（Flutter `kToolbarHeight`）≈ 412dp**（另加状态栏偏移），折叠后保留 TabBar+Toolbar；背景为封面模糊图（sigma 15、白 40% 叠加、底部 48dp 羽化）；其上叠信息卡；下方 TabBar 5 页签（`info_page.dart:47-53`、`:398-425`、`:448-453`；`info_page.dart:498-603` 背景参数） | 网格/关系卡海报 0.65 |
| Mihon 详情 | **紧凑头**：`Row` 左右 16dp，顶部 `appBarPadding + 16`，封面 `sizeIn(maxWidth = 100.dp)` 与标题/作者/状态同排，间距 16dp；**大屏头**：封面居中 `fillMaxWidth(0.65f)`（`MangaInfoHeader.kt:462-500`、`:512-548`） | `MangaCover.Book(2f/3f)`（`MangaCover.kt:21`） |
| MoonTVPlus 详情抽屉 | 桌面为右侧抽屉（`w-full md:w-[25%]`，移动全屏），内容 `p-6`；海报 `w-32 h-48`（128×192）`rounded-lg`，右侧标题 `text-2xl` + 评分/类型/年份时长（`DetailPanel.tsx:166`、`:1722-1835`） | 128×192 = 2:3 |
| Takanashi 现状 | `Hero = 340dp` 高，顶部栏 56dp 在 Hero 内，前景海报宽 108dp，底部 36dp 内边距；背景封面 + 黑色渐变（`DetailScreen.kt:88-91`、`:364-410`、`:505`） | 108×162 = 2:3（`:464-466`） |

### 4.2 区块顺序与容器

- **Findroid（电影 / 剧集 / 单集共用结构）**：`ItemHeader`（图 + 标题）→ 标题/元信息行（年份、时长、分级、评分）→ 可选视频元数据条 → **`ItemButtonsBar`（播放 CTA + 重启 + 收藏/已看/下载等 tonal 图标按钮）** → 简介（`OverviewText` 折叠 3 行，`maxCollapsedLines = 3`）→ 信息（类型/导演/编剧）→ 「接下来」卡 → 「季度」横向 `LazyRow` → 演员横排（`MovieScreen.kt:144-280`，`ShowScreen.kt:142-290`，`ItemButtonsBar.kt:78-190`）。容器是扁平区块，不套大卡片，块间用 Findroid 自己的 `small 8 / medium 16`。
- **Mihon**：`Scaffold` topBar + `LazyColumn` 顺序固定为 `INFO_BOX`（封面/标题）→ `ACTION_ROW`（收藏/追更/追踪/网页等，Row 左右 16dp、上 8dp）→ `DETAILS_CARD`（单行事实卡：`Row` 左右 `MaterialTheme.padding.medium`、上下 `extraSmall`、`clip(shapes.medium)`、`surfaceContainer`、最小高 48dp、内边距 start16/end8，放评分/分级/语言/统计/外链入口）→ 简介 + 标签（含可展开简介）→ 章节头 → 章节/集列表（缩略图高 60dp、行内 start16、上下 4、标题与副标题 6dp 间距）（`MangaScreen.kt:400-490`，`MangaInfoHeader.kt:294-370`，`MangaDetailsCard.kt:90-112`，`MangaChapterListItem.kt:128-160`）。
- **Kazumi**：详情头信息卡 + 5 Tab（概览/吐槽/角色/关联/制作人员）；概览里简介超过 7 行折到固定 **120dp** 高 + 展开按钮；标签 `Wrap` 8dp 间距；关联条目网格按内容宽度 840/560 断点切 3/2/1 列（`info_tabview.dart:77-155`、`:225-252`）。选集与线路通过「开始观看」FAB 打开底部 Sheet：线路选择是 `ListView` 选项行，集数网格用 `SliverGrid`，`maxCrossAxisExtent` 108–136dp（集数多时 136，否则 108），格高公式 `max(52, 14sp*2.5+16)`，横纵间距 8（`episode_selection_panel.dart:438-466`，`episode_road_picker.dart`）。
- **MoonTVPlus**：详情抽屉内顺序：海报+评分/标签/年份时长 → 简介 → 导演/演员横滑 → 两列制作信息（国家/语言/上映/状态）→ 季度网格 `grid-cols-2 sm:grid-cols-3`（`DetailPanel.tsx:1722-2000`）。选集与换源在播放页，不在详情抽屉。

### 4.3 主播放 CTA 的位置

| 来源 | 主 CTA 位置与形态 | 源码依据 |
|---|---|---|
| Findroid | **内容顶部**：Hero/标题/元信息后紧跟 `ItemButtonsBar`；compact 宽度（<600dp）时 `PlayButton` 单独占一行 `weight(1f)` 全宽，右侧可带「从头播放」`FilledTonalIconButton`；≥medium 才把 Play 按钮缩回与图标按钮同一行。无吸底栏 | `ItemButtonsBar.kt:82-145`，`PlayButton.kt:44-58` |
| Mihon | **常驻 FAB**：底部右侧 `SmallExtendedFloatingActionButton`，文案「开始/继续」，仅当有未读章节且非多选时显示；底部 `bottomBar` 只在多选章节时出现动作条（Bookmark/已读/下载等，`surfaceContainerHigh`、顶部大圆角、8dp 横/12dp 竖内边距），不是主播放 CTA | `MangaScreen.kt:342-367`、`:761-790`；`MangaBottomActionMenu.kt:92-122` |
| Kazumi | **常驻 FAB**：`FloatingActionButton.extended` 文案「开始观看」，点击打开「播放来源」底部 Sheet（多源检索后选源/条目），不吸底 | `info_page.dart:488-496`，`source_sheet.dart:88-107` |
| MoonTVPlus | 详情抽屉无主播放按钮；播放入口在播放页，选集/换源面板在播放页侧栏/折叠区 | `DetailPanel.tsx:1722-2000`；`src/app/play/page.tsx:12941-13020` |
| Takanashi 现状 | **内容最末**：Hero → 源切换 → 简介 → 信息 → 测速工具条 → 线路列表 → 选集网格（4 列）→ 无法播放线路折叠 → 底部全宽 `Button("播放第 N 集")`（左右 20dp，上下 8dp）。整页滚完才到 CTA | `DetailScreen.kt:245-348`、`:334-345` |

观察：5 个样本里没有「唯一播放入口放在含简介/元信息/选集的长页最末」的；首屏 CTA（Findroid）或常驻 FAB（Mihon/Kazumi）有直接先例。**「吸底常驻全宽条」在样本中未作为主播放 CTA 出现**（Mihon 底栏只用于多选）——不能从本调研声称它是常见做法，若在 #202 原型中采用需原型自验。

### 4.4 选集网格的尺寸与触摸目标

- Takanashi `EPISODE_COLUMNS = 4`（`DetailScreen.kt:94`），网格左右 20dp、行列间距 8dp；`EpisodeCell` 与不可播放线路行高度都是 **44dp**（`DetailScreen.kt:868`、`:965`）。Android 官方触摸目标下限 48dp（见 §5.4），这两个 44dp 控件低于下限。
- Kazumi 集数格最小高 52dp、间距 8、最大列宽 108–136dp；线路选项是列表行（`episode_selection_panel.dart:438-466`）；源/结果行最小高 64dp（`source_sheet_view.dart:374-390`）。
- Mihon 章节行是列表（缩略图 60dp 高），不是数字格；MoonTV 季度选择是 2 列卡片（`DetailPanel.tsx:1982-1995`）。

## 5. 我的 / 设置类页面：分组容器、层级与密度

### 5.1 Material 3 基准

- M3 列表行高由最大元素决定，基线为 **56dp / 72dp / 88dp**（单行/带支持文本/多行等）（来源：Material 3 Lists 官方页摘要 <https://m3.material.io/components/lists/overview>，经 2027-01-03 搜索摘要核对，官方页 JS 渲染未直接抓取）。
- M3 卡片：**12dp 圆角**、左右内边距 **16dp**、卡片之间最大 **8dp**（来源：<https://m3.material.io/components/cards/specs> 搜索摘要；androidx `FilledCardTokens.kt:28-29` 确认 `ContainerShape = CornerMedium = 12dp`；Compose `ShapeTokens.kt:40` 确认 `CornerMedium = 12dp`）。
- M3 间距基准 `space100 = 8dp`，常用 `space50 4 / space100 8 / space150 12 / space200 16 / space300 24 / space400 32 / space600 48`（`md3.io/core/layout/grids-spacing/`；androidx `MeasurementTokens.kt` 同值，另有 2/6/10/14/20/36/40/56/64/72）。
- M3 页面边距：compact 16px、medium/expanded 24px、large/xl 24px（`md3.io/core/layout/grids-spacing/`；官方页 JS 渲染未直接抓取，数值与 Compose tokens 的 16/24 尺度一致）。

### 5.2 开源 App 的分组形态

- **Findroid 设置页（分区卡片组）**：`Scaffold` + 固定 `TopAppBar`；`LazyColumn` 内容内边距 `all = 24dp`、组间距 `16dp`、水平居中，每组 `widthIn(max = 640.dp)`（`SettingsScreen.kt:144`、`:169-180`）。`SettingsGroupCard`：可选组标题 `titleSmall`（左 16dp）+ `Card(colors = surfaceContainer)` 包裹所有行，行与行之间 `HorizontalDivider(color = DividerDefaults.color.copy(alpha = 0.2f))`（`SettingsGroupCard.kt:36-60`、`:127-129`）；分类入口行是 `Row` 内边距 `medium 16dp`，图标 + `titleMedium` 标题 + 可选 `bodyMedium` 描述，间隔 4dp（`SettingsCategoryCard.kt:39-62`）。整体是**一张卡片容纳一组同类行**，不是每行一张卡。
- **Kazumi 「我的」紧凑页（大统计 + 大 tile 网格）**：顶部近 7 天观看统计（`displayLarge` 88sp 数字 + 7 天柱状图），下方 3 行瓷砖：第 1 行 1 个全宽（历史记录，带统计 caption），第 2 行 2 个（下载 + 规则），第 3 行 2 个（外观 + 同步）；间距 8dp、页面内边距左右 16 / 下 16、区块间距 24dp；tile 最小高 `max(80, 64*textScale)`；tile 造型 Stadium（按压态 16dp 圆角）、左右 24dp 内边距、图标 28dp、标题 `titleMedium` + 可选 caption `bodyMedium`（`my_compact_view.dart:8-11`、`:41-89`、`:235-300`）。
- **BiliPai 个人页快捷面板**：快捷快捷入口整行横排，`padding(horizontal = 16.dp, vertical = 8.dp)`，组间距 12dp，块间距 8dp，每个快捷 tile `heightIn(min = 74.dp)`（`ProfileScreen.kt:2911-2930`）；顶部个人栏高 56dp（`ProfileScreen.kt:2499-2504`）。其余是按模块显隐的 dashboard/feed，模块可定制（`ProfileScreen.kt:2863-2917`）。
- **Takanashi 现状**：`MineScreen` 是 `LazyColumn`，页内左右 20dp、块间距 14dp；顶部标题 `headlineMedium` → `WatchFootprintCard` → `RuleManagementHeroTile`（`primaryContainer`、不对称大圆角 28/62）→ 6 个 `MineGroup`（`titleMedium` 小标题 + 28dp 圆角 `surfaceContainerLow` 卡，卡片内 `MineRow` 统一 `padding(16dp)`，标题 `titleSmall` + 副标题 `bodySmall`）（`MineScreen.kt:70-75`、`:301-330`、`:337-378`、`:380-440`；`MineGroup` 调用在 `:99/:110/:131/:139/:169/:190`）。2 张 hero/统计卡 + 6 个分组卡共 8 张同权重竖排；#199 票面把它概括为「8 张 28dp 大圆角卡片同权重堆叠」。外部对照：Findroid 把设置项收进「组卡片 + 分隔行」，Kazumi 把个人页做成「1 个主统计 + 少量大 tile」。

## 6. Material 3 / Compose 手机布局事实

### 6.1 断点（Window size classes）

官方文档表（<https://developer.android.com/develop/adaptive-apps/guides/use-window-size-classes>，2027-01-03 抓取）：

| 宽度类 | 断点 | 典型设备 |
|---|---|---|
| Compact | `width < 600dp` | 竖屏手机 99.96% |
| Medium | `600dp ≤ width < 840dp` | 竖屏平板等 |
| Expanded | `840dp ≤ width < 1200dp` | 横屏平板等 |
| Large | `1200dp ≤ width < 1600dp` | 大平板 |
| Extra-large | `width ≥ 1600dp` | 桌面 |

高度类：Compact `<480dp`、Medium `480–899dp`、Expanded `≥900dp`（同上）。文档明确：窗口大小类按应用可用窗口计算，不是按设备是否平板判断；同一 App 运行期间窗口类会变（分屏/旋转/折叠）。

- Takanashi `WIDE_LAYOUT_MIN_WIDTH_DP = 600`（`Tokens.kt:26`、`Destinations.kt:53-59`）正好落在 M3 compact/medium 分界；宽屏仅跟随、不重做的约束与 M3 一致。

### 6.2 导航与顶部栏

- M3 导航栏：用于 compact 宽度（`<600dp`）竖屏手机；包含 **3–5 个**同等重要目的地，位置固定在窗口底部（来源：<https://m3.material.io/components/navigation-bar> / `.../guidelines`，经 2027-01-03 搜索摘要核对）。Takanashi 3 Tab（搜索 / 收藏 / 我的，`Destinations.kt:13-22`）符合规范。
- 导航栏高度：M3 规范同时给出基线 **80dp** 与 flexible **64dp**；androidx 当前 `NavigationBarTokens.kt:53-67`：`ContainerHeight = 64.dp`、`TallContainerHeight = 80.dp`、图标 24dp；当前 `NavigationBarVerticalItemTokens.kt:29-39`：活动指示器 56×32dp、图标标签间距 4dp；`md3.io/components/navigation-bar/specs/` 列 `active-indicator.width 64dp`、`height 32dp`（基线）。版本间有 56/64 宽度差异，但壳不改，无需据此动 Tab 栏。
- 顶部 App Bar 高度（androidx `AppBarSmallTokens.kt:38-42`、`AppBarMediumTokens.kt:29-30`、`AppBarLargeTokens.kt:29-30`）：small / search **64dp**（搜索容器 56dp）、medium **112dp**、large **152dp**。
- 搜索结果页搜索条：56dp（见 §2.1）。

### 6.3 页面边距、间距、触摸目标、密度

- 布局网格：compact 4 列 / 16px 边距；medium、expanded 8 列 / 24px 边距；large、xl 12 列 / 24px 边距（`md3.io/core/layout/grids-spacing/`，引用 M3）。
- 间距：M3 以 8dp 为基准的尺度，常用 4/8/12/16/24/32/48；Compose `MeasurementTokens` 同值（§0、§5.1）。
- 触摸目标：Android 官方要求可交互元素焦点区至少 **48dp × 48dp**（<https://developer.android.com/guide/topics/ui/accessibility/apps>，2027-01-03 抓取）；Compose 文档补充：小于 48dp 的可点击组件会**向外扩展**触摸区；可用 `minimumInteractiveComponentSize()` 在布局中保留 ≥48dp 空间并居中内容，避免与其他目标重叠（<https://developer.android.com/develop/ui/compose/accessibility/api-defaults#minimum-target-sizes>）。Material 2 无障碍页同时建议目标之间至少 **8dp** 间隔（<https://m2.material.io/design/usability/accessibility/>，搜索摘要）。
- 密度：M3 密度默认 0，可选 −1/−2/−3，每级通常给组件高度或纵向内边距减 4px，文字大小不变；**任何密度下触摸目标保持 ≥48×48**；密度必须由用户显式开启，不随断点或方向自动切换（`md3.io/core/layout/grids-spacing/`，引用 M3 density 规范）。
- 圆角尺度（Compose `ShapeTokens.kt:28-51`）：4 / 8 / 12 / 16 / 20 / 28 / 32 / 48dp；卡片 12dp（`Card` 用 `CornerMedium`）；Takanashi 现有 `CORNER_XS 8 / SM 12 / MD 16 / LG 20 / CARD_CORNER 28`（`Tokens.kt:10-15`、`:75-81`）。28dp 是 M3 的 `CornerExtraLarge`（大容器/面板级），不是标准卡片级。

### 6.4 列表、网格与 canonical 布局

- Compose `LazyVerticalGrid` 参数：`columns = GridCells.Adaptive(minSize = 128.dp)` 自动按可用宽度算列数；`GridCells.Fixed(n)` 固定列数；网格同时接受 `verticalArrangement` / `horizontalArrangement`；文档示例 `GridCells.Fixed(2)` + `spacedBy(16.dp)`；`contentPadding` 区分内容内边距与组件外部修饰；`items(key = ...)` 稳定 key（<https://developer.android.com/develop/ui/compose/lists>，2027-01-03 抓取）。
- Canonical Feed 布局：`LazyVerticalGrid(columns = GridCells.Adaptive(minSize = 180.dp))`，全宽区块用 `maxLineSpan`；compact 宽度不足两列时网格退化成单列滚动（<https://developer.android.com/develop/adaptive-apps/guides/canonical-layouts>，2027-01-03 抓取）。
- Canonical List-detail：compact/medium 宽度只显示列表或详情单 pane，expanded 才并排（同上）。Supporting pane：compact 宽度把辅助内容放在主内容下方或底部 Sheet；expanded 约 70/30 分栏（同上）。
- Material 3 脚手架/bar 规则：导航栏在 compact 宽度使用，3–5 目的地（<https://m3.material.io/components/navigation-bar> 搜索摘要）。

## 7. 对 Takanashi 的适用性

约束复述（来自 #199，2027-01-03）：手机竖屏优先；3 Tab 一级导航与 ≥600dp NavigationRail 骨架不动；保留所有现有功能与入口、不改控制器/数据/持久化契约；三套布局原型视觉皮**沿用现有 tokens**（默认绿 `#22C55E`、Mi Sans、28dp 卡片圆角）；宽屏只跟随；播放页只换皮。因此下面把「布局事实」和「涉及视觉 token 的结论」分开，后者只记入后续视觉票，不在 #202 原型里偷改。

### 7.1 适合直接引用 / 可落进布局方向的事实

| 事实 / 模式 | 来源 | 对 Takanashi 的用法 |
|---|---|---|
| 3 Tab 导航与 600dp 分界符合 M3（3–5 目的地；compact <600dp，medium ≥600dp） | M3 nav 规范摘要；Android Window size classes | 壳不动，原型只改页面内骨架 |
| 搜索条 56dp、全圆角、通常置顶；搜索输入行可含前置图标/后置清除/提交 | M3 `SearchBarTokens`；Kazumi `search_page.dart:41,458-474`；BiliPai `SearchScreen.kt:241-257` | A/B/C 均可把现「标题→输入→整行按钮→精确匹配」四层压成一条 56dp 搜索条；提交/清除/精确匹配改为条内 trailing 图标或紧随的紧凑筛选行。A 可加简单页头，C 可让搜索条悬浮于内容上 |
| 首页顶部搜索入口可用 56dp 头部圆钮打开独立搜索页；也可用顶部搜索条 | Findroid `HomeHeader.kt:52-152` + `SearchBar.kt`；Kazumi `popular_page.dart:248-263` | Takanashi 的搜索 Tab 本身就是首页：用「56dp 搜索条 + 顶栏标题」替代整页裸标题 + 大表单；不需要改成 Findroid 的全屏搜索模态（会牺牲现搜索首屏的继续观看/历史/规则引导） |
| 继续观看放首页横向卡片行，带进度条/文案 | Findroid `HomeScreen.kt:114-137` + `ItemCard.kt:70-72`；Takanashi 已有 `ContinueWatchingSection` | 已有能力；在 A 中可压为更紧凑的单行横向卡（保留封面、片名、线路集、进度），B 中可放进独立分区卡片，C 中用大图/沉浸卡；不删续播失败提示与「去详情」动作 |
| 最近搜索：2 列 chip 网格（BiliPai）、流式 chip（MoonTV/Takanashi）、列表行（Kazumi） | BiliPai `SearchLandingUi.kt:148-155,1332-1375`；MoonTV `SearchPageClient.tsx:2595-2665`；Kazumi `search_page.dart:264-297`；Takanashi `SearchScreen.kt:572-625` | Takanashi 已有 FlowRow chips + 清空 + 独立删除，layout 上可保留 FlowRow；注意外部 40dp/16px 删除目标低于 48dp，应保留 Takanashi 现有足够触摸尺寸，不照抄缩小 |
| 360dp 结果网格 2 列（约 132–158dp/卡）或 3 列（约 104–108dp/卡）都有先例 | Findroid `SearchBar.kt:150`/`LibraryScreen.kt:148`；BiliPai `HomeFeedGridPolicy.kt:55-77`；Mihon `LazyLibraryGrid.kt:22`；Kazumi `collect_library_view.dart:455-479`；MoonTV `SearchPageClient.tsx:2378` + `VideoCard.tsx:1088-1110` | A（内容优先/紧凑流）：可保留 3 列但用 8–10dp 间隙、压缩卡片文字；B（分区卡片）：2 列、16dp 左右边距/12dp 间隙，卡片宽约 158dp，配标题 2 行 + 次级元信息 1 行（Findroid ItemCard 模式）；C（编辑式）：2 列大图或 3 列海报 + 编辑式标题排法；不要做 4 列海报 |
| M3 4 列是排版网格，不是 4 张海报列 | Android canonical feed `Adaptive(minSize=180.dp)`；M3 grids 规范 | 只用其 16dp 边距/4 列对齐来摆页头或通栏区，不把它当卡片列数 |
| 卡片信息层级：2:3 海报为主；标题 1–2 行；次级信息可叠在封面或放 footer；源数量可用角标表达 | MoonTV `VideoCard.tsx:1503-1550,1666-1740,2140-2169`；Kazumi `collect_library_card.dart:220-268`；Findroid `ItemCard.kt:46-120` | Takanashi 现有海报 + 片名 + 年份/备注 + N 源角标已是常见组合；A 可把年份/集数压成封面小徽标（保留文字可读性，字号≥现有 `labelSmall` 10.5sp，不抄 MoonTV 9px）；B 放卡内 footer 两行；C 放大海报、减少文字堆叠 |
| 筛选条固定 48dp 高度或收进底部 Sheet；错误/空态给明确动作；区分「没有结果」和「被过滤」；逐源状态文案可折叠 | Kazumi `search_filters.dart:116-150`、`search_page.dart:311-360`、`source_sheet_view.dart:205-229,310-390`；BiliPai `SearchVideoFilterSheet.kt:275-380`、`SearchEmptyStatePolicy.kt:13-83`、`SearchResultPageContent.kt:332-425`；MoonTV `SearchPageClient.tsx:2180-2260` | Takanashi 已有 `FailedSourcesSection`、`SourceFilterRow`、`SourceResultStatusSummary`、`NoRulesEmptyCard` 等能力，但都在网格 span 里滚动消失。A 可把源过滤条做成搜索条下 48dp 的横向 chip 条（Kazumi 模式），失败汇总保留折叠但可固定/置顶；B 可把过滤与失败源放进可展开分区卡或底部 Sheet（BiliPai 模式）；C 可减少常驻 chrome，用状态 chip 汇入标题行。空态建议保留「清除筛选/清除精确匹配/重试全部」动作，并区分无结果与被过滤 |
| 详情 Hero：288dp 背景头（Findroid）居中；紧凑头（Mihon 封面 ≤100dp 与标题同排）更省纵向空间；Takanashi 340dp | Findroid `ItemHeader.kt:129-152`；Mihon `MangaInfoHeader.kt:462-548`；Takanashi `DetailScreen.kt:88-91` | A 可改紧凑头（108dp 海报 + 标题/元信息并排，Mihon 模式），让源切换/主 CTA 首屏可见；若仍保留背景 Hero，Findroid 288dp 是可直接引用的数值（比 Takanashi 现 340dp 少 52dp）；220–260dp 是推导区间而非来源事实，需原型自验。B 可保留 288–340dp 但把下方内容收进分区卡片；C 可保留 340dp 或更高并加沉浸式渐变，但需保证主 CTA 首屏可达。保留 2:3 海报 108dp 与封面失效占位 |
| 详情主 CTA：Hero/元信息后全宽按钮（Findroid）或常驻 Extended FAB（Mihon/Kazumi） | Findroid `ItemButtonsBar.kt:82-145`；Mihon `MangaScreen.kt:342-367`；Kazumi `info_page.dart:488-496` | Takanashi 现 CTA 在整页最末（`DetailScreen.kt:334-345`）。A 可把全宽「播放第 N 集」上移到源切换后/元信息后（Findroid 布局）；B 可 Hero 下放主 CTA 卡 + 内容分区；C 可用 Extended FAB 常驻右下，滚动时始终可达。**吸底常驻条无样本先例**，若采用请在 #202 原型里标注为待验证假设 |
| 详情区块容器：单行事实卡（`surfaceContainer`、中圆角、最小高 48dp、左右 16dp）与可折叠简介（3 行 / 120dp 固定高） | Mihon `MangaDetailsCard.kt:90-112`；Findroid `MovieScreen.kt:254`；Kazumi `info_tabview.dart:92-126` | Takanashi 现详情是裸平铺 + 28dp 卡片式缺失；B 方向可把简介、元信息、测速、线路、选集分别装进 28dp 卡（保持现 token），A 用紧凑事实条 + 3 行简介折叠，C 用编辑式大标题 + 通栏图片 + 段落。线路测速工具条与无法播放线路折叠必须保留 |
| 选集网格：4 列很密；Kazumi 集数格最小高 52dp、间距 8、列宽上限 108–136dp；Takanashi 现 44dp 高 | Kazumi `episode_selection_panel.dart:438-466`；Takanashi `DetailScreen.kt:94,934-965` | A 可保留 4 列但把格高提到 ≥48dp（触摸底线）；B 可用 4 列卡片化格（仍 ≥48dp）；C 可用更宽的 3 列大格或选集底部 Sheet。长剧集分段标题（现每 50 集）保留；不要照抄 44dp 高 |
| 我的 / 设置：分组卡片（`surfaceContainer` 卡 + 组标题 + 分隔行 + 统一 16dp 行内边距）或「主统计 + 少量大 tile」 | Findroid `SettingsScreen.kt:144,169-180`、`SettingsGroupCard.kt:36-60,127-129`、`SettingsCategoryCard.kt:39-62`；Kazumi `my_compact_view.dart:8-11,41-89,235-300`；BiliPai `ProfileScreen.kt:2911-2930` | Takanashi Mine 已有 2 张 hero/统计卡 + 6 个 28dp 分组卡（共 8 张）；B 可沿 Findroid 模式：主区（观看足迹/规则）保留为 1–2 个主卡，其余按「外观 / 播放 / 投屏 / 缓存 / 危险操作 / 关于」组成 4–6 张分组卡，组内多行用分隔线、统一行高，去掉同权重砖块感；A 可改紧凑列表分组（组标题 + 行），C 可借 Kazumi/BiliPai「大统计 + 大 tile」做少量主入口 + 列表。所有现有入口（规则管理、外观、播放设置、投屏、清理缓存、清空数据、更新检查、关于等）不删；M3 行高 56/72/88 可作行高参考 |
| Compose 落地 canonical：`LazyVerticalGrid` Adaptive/Fixed、contentPadding、keys；feed 全宽 item 用 `maxLineSpan`；compact 单 pane | Android Lazy grids / canonical layouts 文档 | 结果网格若改 2 列，用 `GridCells.Adaptive(minSize = ...)` + `Fixed` 兜底或按宽度算列（BiliPai/Kazumi 都有宽度公式先例）；筛选/失败/状态/分段头用 `item(span = { GridItemSpan(maxLineSpan) })` 保持通栏；列表用稳定 key |
| 触摸目标 48dp 硬底线；M3 密度步进不缩目标 | Android Accessibility；Compose 文档；M3 density 镜像 | Takanashi 现 44dp 选集格/线路行、若照搬 BiliPai 40dp 删除或 MoonTV 24px 角标都会低于底线。原型与规格中所有可点目标按 ≥48dp（或 `minimumInteractiveComponentSize()`）校验 |

### 7.2 不适合照搬 / 需要谨慎的地方

1. **M3 4 列网格 ≠ 4 列海报**：M3 compact 4 列是排版网格（16px 边距），海报列数由内容最小宽决定（§3.1、§6.4）。在 360dp 放 4 张 2:3 海报卡会把卡压到 ~70dp，文字和圆角都会失衡。
2. **Findroid 的全屏搜索模态**：它没有「搜索落地页」概念。Takanashi 搜索首屏已有继续观看 + 最近搜索 + 规则配置引导（`SearchScreen.kt:317-365`），改成纯全屏搜索会丢这些首屏内容或把它们塞进搜索态；不宜照搬，保留搜索落地页。
3. **Kazumi 的「FAB → 底部 Sheet 选源」流程**：Kazumi 详情页不内联源切换与线路测速，全部收进「播放来源」Sheet（`info_page.dart:479-496`、`source_sheet.dart:88-107`）。Takanashi 现详情页内联源切换 + 测速工具条 + 线路列表 + 不可播放折叠；若改 Sheet 会改变信息架构和交互路径，而且 #199 要求不删能力、不改控制器契约。可作为「C 方向可选次级方案」，不能作为默认照搬。
4. **Kazumi 展开头 ~412dp 与 88sp 大数字**：Kazumi 头含 5 个 Tab 和模糊背景信息卡，Takanashi 详情无 Tab 体系；直接套 412dp 会把首屏全给头图。Kazumi 我的页 88sp 数字依赖其周统计模型，Takanashi 若没有对应数据不需要造大数字。C 可借「编辑式层级」，但不照抄尺寸。
5. **MoonTVPlus 的 Web 像素与 hover 交互**：48px 输入框、56px 底栏是 CSS px；`sm/md/lg` 是 Tailwind 断点，不是 M3 窗口类；历史删除按钮 `w-14` 悬浮出现、源角标 24px、徽标 9px 字号都是桌面/hover 权宜，不适合作为手机触摸规格。
6. **BiliPai 40dp 控件**：历史删除声明 40dp、筛选/清除 `heightIn(min=40dp)`（`SearchLandingUi.kt:1363`、`SearchVideoFilterSheet.kt:116-123`），低于 48dp 官方下限；只借其 2 列 chip、底部 Sheet、空态分类，不借其尺寸。
7. **Mihon 65% 居中封面头**：Mihon 没有背景 Hero 图，用大封面当主视觉；Takanashi 有封面背景 + 2:3 前景海报的 Hero 语言（`DetailScreen.kt:364-466`）。可借紧凑头（100dp 封面 + 标题同排）和事实卡，但不必取消背景 Hero。
8. **Findroid 的 24dp 全页默认间距**：它在 360dp 上左右各 24dp（内容 312dp），比 M3 compact 16dp 更松；Takanashi 现 20dp。2 列方案在 Findroid 的 24dp 下卡宽约 144dp，在 16dp 下约 158dp。采用哪个是布局密度选择，不是对错；但别把 24dp 当成 M3 compact 规范。
9. **M3 Expressive 新 Flexible Navigation Bar / 64dp 导航栏**：Takanashi 一级导航壳不动（#199 范围外）；Compose 当前 token 的 64/80dp 并存只作知识记录，不据此改 `NavigationBar` 尺寸。
10. **无法核实的项**：
    - m3.material.io 的搜索/卡片/导航栏/网格规范页无法直接抓取，部分原文表述来自搜索摘要，数值已尽量用 md3.io 镜像与 androidx token 交叉验证；个别数值有版本差异（导航指示器宽度 56 vs 64dp）。
    - 未做运行时测量与截图对比；所有「360dp 下卡宽」为本调研按源码公式推算。
    - 「吸底常驻主播放 CTA」在本调研 5 个开源 App 中未观察到先例（Mihon 底栏仅多选态），因此不能引用为「常见范式」；若 #202 设计它，应在原型中作为待验证假设，不要写成调研结论。
    - 未调研闭源商业 App（YouTube / Netflix / 爱奇艺 / 腾讯视频 / B 站官方客户端）的布局，不对其做任何事实断言。
    - 「海报卡宽高比/圆角比例标准」不是 M3 规范项；文中的 2:3、0.65/0.66、8–20dp 都是各 App 源码里的实际取值（应用惯例），不是强制标准。

### 7.3 留给后续票的开放点

- 卡片圆角 28dp 是否在「定稿视觉皮调整」票改为 M3 卡片级 12–16dp：外部证据支持更小圆角，但本票受「现有 tokens 先不动」约束，只记录证据，不在 #202 原型中修改 token。
- 源过滤条固定（Kazumi）还是收进底部 Sheet（BiliPai）：两者都有先例，取决于 A/B/C 方向对「内容优先 vs 分区」的取舍。
- 详情主 CTA 的吸底常驻条：缺少样本先例，需原型自验触摸区、与系统手势/底部安全区的冲突及滚动遮挡。
- 2 列 vs 3 列、H2/Hero 高度、我的页分组数量：具体数值在逐屏规格票里定；本文给出的是可引用的范围与先例。

## 8. 外部源码索引（快速核对）

- Material 3 / Compose 官方：
  - Window size classes: <https://developer.android.com/develop/adaptive-apps/guides/use-window-size-classes>
  - Canonical layouts: <https://developer.android.com/develop/adaptive-apps/guides/canonical-layouts>
  - Compose Lazy grids: <https://developer.android.com/develop/ui/compose/lists#lazy-grids>
  - Compose accessibility defaults: <https://developer.android.com/develop/ui/compose/accessibility/api-defaults#minimum-target-sizes>
  - Android accessibility: <https://developer.android.com/guide/topics/ui/accessibility/apps>
  - Material 3 Search guidelines/specs（搜索摘要 + `md3.io/components/search/specs/`）: <https://m3.material.io/components/search/guidelines>、<https://m3.material.io/components/search/specs>
  - Material 3 Cards specs（搜索摘要）: <https://m3.material.io/components/cards/specs>
  - Material 3 Lists overview（搜索摘要）: <https://m3.material.io/components/lists/overview>
  - Material 3 Navigation bar（搜索摘要 + `md3.io/components/navigation-bar/specs/`）: <https://m3.material.io/components/navigation-bar>
  - M3 grids & spacing 镜像: <https://md3.io/core/layout/grids-spacing/>
  - androidx tokens (`d7a195c`): `NavigationBarTokens.kt`、`NavigationBarVerticalItemTokens.kt`、`SearchBarTokens.kt`、`SearchViewTokens.kt`、`AppBarSmallTokens.kt`、`AppBarMediumTokens.kt`、`AppBarLargeTokens.kt`、`FilledCardTokens.kt`、`ShapeTokens.kt`、`MeasurementTokens.kt`（均在 `compose/material3/material3/src/commonMain/kotlin/androidx/compose/material3/tokens/`）
- 开源 App（commit 见 §0）：
  - Kazumi：`lib/pages/search/*`、`lib/pages/info/*`、`lib/pages/collect/*`、`lib/pages/popular/popular_page.dart`、`lib/pages/my/my_compact_view.dart`、`lib/pages/history/history_list_view.dart`、`lib/pages/video/episode_selection_panel.dart`、`lib/bean/card/bangumi_card.dart`
  - BiliPai：`feature/home/HomeFeedGridPolicy.kt`、`feature/home/components/cards/VideoCard.kt`（相关策略）、`feature/search/SearchScreen.kt`、`feature/search/SearchLandingUi.kt`、`feature/search/SearchVideoFilterSheet.kt`、`feature/search/SearchResultPageContent.kt`、`feature/search/SearchEmptyStatePolicy.kt`、`feature/profile/ProfileScreen.kt`
  - MoonTVPlus：`src/components/MobileHeader.tsx`、`MobileBottomNav.tsx`、`SearchPageClient.tsx`、`VideoCard.tsx`、`DetailPanel.tsx`、`src/app/play/page.tsx`
  - Findroid：`app/phone/src/main/java/dev/jdtech/jellyfin/presentation/film/*`、`.../film/components/*`、`.../presentation/settings/*`、`core/src/main/java/dev/jdtech/jellyfin/core/presentation/theme/Spacings.kt`
  - Mihon：`app/src/main/java/eu/kanade/presentation/manga/MangaScreen.kt`、`.../manga/components/MangaInfoHeader.kt`、`MangaDetailsCard.kt`、`MangaChapterListItem.kt`、`MangaBottomActionMenu.kt`、`MangaCover.kt`、`.../library/components/LazyLibraryGrid.kt`
