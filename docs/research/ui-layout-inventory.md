# 现状 UI 布局与组件盘点（全应用）

- 来源：wayfinder 研究票 [#200「盘点现状 UI 布局与组件（全应用）」](https://github.com/ShiroRikka/Takanashi/issues/200)，地图 [#199「全应用 UI 布局改版地图：三套布局方向原型与逐屏规格」](https://github.com/ShiroRikka/Takanashi/issues/199)。
- 分支：`research/ui-layout-inventory`；基准 `main` @ `4bad083`（v1.2.1 / versionCode 14）；开工 `HEAD` = `4bad08392e3f5932d528ccaf4dbc510685d4b004`。本文所有 `文件:行号` 均指该 commit。
- 路径约定：`ui/…`、`data/…`、`MainActivity.kt` 均指 `app/src/main/java/com/github/shirorikka/takanashi/…`；资源写 `app/src/main/res/…`；测试写 `app/src/test/…`。
- 范围：搜索（首屏 / 结果 / 各状态区）、收藏 / 历史、我的、详情、外观、规则管理 / 规则仓库 / 仓库设置 / 导入、首启引导、更新弹窗、确认弹窗、Snackbar 与空 / 加载 / 错误态、3 Tab 导航与 ≥600dp rail、共享组件与主题令牌、播放页换皮影响清单（不重做控制层）。
- 方法：只读源码盘点，不构建、不改产品代码；本文件只记事实，不做方向决策。

## 0. 摘要（先看这里）

1. **全局壳**：一级页没有 top bar，统一是 `Column.padding(horizontal = 20.dp, vertical = 16.dp)` + 裸 `Text(headlineMedium)`（`ui/screens/SearchScreen.kt:188-198`、`ui/screens/FavoritesScreen.kt:126-136`、`ui/screens/MineScreen.kt:70-83`）；次级页另有 3 套头部实现：`ScreenHeader`（`ui/rules/RuleScreens.kt:52-75`，`headlineSmall` + `TextButton` 返回）、外观页内联同款头部（`ui/screens/AppearanceScreen.kt:51-64`）、详情页 `DetailTopBar`（`ui/screens/DetailScreen.kt:495-534`，56dp 高 + `IconButton` 箭头 + `titleLarge`）。
2. **卡片权重**：「我的」标题后共 8 个卡片块：7 张 `surfaceContainerLow` 28dp 卡片 + 1 张 `primaryContainer` hero 瓦片（`ui/screens/MineScreen.kt:84-242`、`301-399`）。详情页没有任何分区卡片容器，Hero 之后各区块在 `LazyColumn` 中裸平铺（`ui/screens/DetailScreen.kt:237-349`）；仅线路行 / 集格 / 无线路提示各自带底色或圆角。
3. **搜索头部四层**：标题 → `OutlinedTextField` → 通栏 `Button` → `ExactMatchToggle` 竖直堆叠（`ui/screens/SearchScreen.kt:194-237`），按钮占满整行，不与输入框同行。
4. **网格与圆角**：搜索固定 3 列 `GridCells.Fixed(3)`（`ui/screens/SearchScreen.kt:777`），卡片硬编码 28dp 圆角（`ui/screens/SearchScreen.kt:1082-1085`）；收藏 `GridCells.Adaptive(minSize = 104.dp)`（`ui/screens/FavoritesScreen.kt:268`）+ 硬编码 28dp 圆角（`ui/screens/FavoritesScreen.kt:299-302`）。360dp 屏搜索卡宽约 100dp；收藏在 360dp 实际是 2 列、≥372dp 才 3 列（见 §8.4）。
5. **详情页主 CTA 埋在底部**：「播放第 N 集」按钮排在 Hero、源切换、简介、信息、测速工具条、线路列表、集数网格、无法播放线路之后（`ui/screens/DetailScreen.kt:237-345`）。
6. **次级页不统一**：规则三页 + 导入 + 引导共用一份私有 `ScreenHeader`（`ui/rules/RuleScreens.kt:52-75,108,323,555,640`）；外观页自写头部（`ui/screens/AppearanceScreen.kt:51-64`）；收藏页用 M3 默认 `PrimaryTabRow`（`ui/screens/FavoritesScreen.kt:234-254`）；仓库设置与导入页用不滚动的 `Column`（`ui/rules/RuleScreens.kt:551-554,636-639`），仓库 / 管理 / 引导用 `LazyColumn`。
7. **共享 UI 组件库基本没被用**：`ui/components/TakanashiComponents.kt` 的 7 个公开项（`takanashiPressable` / `TakanashiSectionHeader` / `TakanashiTonalCard` / `TakanashiStatusBadge` / `TakanashiEpisodeCell` / `TakanashiRuleCard` / `TakanashiTitleSubtitle`，`ui/components/TakanashiComponents.kt:39-211`）在 `app/src/main` 零调用点；各屏各自重复实现卡片 / 头部 / 集格。
8. **主题能力**：9 套种子色（默认 `#22C55E`）+ 浅 / 深静态派生 + 动态配色 + OLED + 系统字体 + 三档主题模式（`data/user/SeedPreset.kt:12-20`、`ui/theme/Palette.kt:17-167`、`ui/theme/Type.kt:17-52`、`ui/theme/Theme.kt:22-61`）；除播放页外页面字号全部走 `MaterialTheme.typography.*`，无硬编码 `sp`；播放页三文件有约 20 处硬编码 `sp`。
9. **导航壳**：3 Tab（`ui/navigation/Destinations.kt:15-28`）；手机 `Scaffold` + `NavigationBar`（`ui/navigation/TakanashiNavHost.kt:402-427`）；≥600dp 时 `NavigationRail` + 顶部搜索 FAB + 左侧 16dp 圆角内容面板（`ui/navigation/TakanashiNavHost.kt:352-400`、`ui/navigation/Destinations.kt:52-59`）；二级页 / 详情 / 播放页不显示导航。

## 1. 全局主题与令牌现状

### 1.1 形状 / 尺寸 / 动效令牌（`ui/theme/Tokens.kt`）

| 令牌 | 值 | 定义 | 现状用法 |
|---|---|---|---|
| `CORNER_XS/SM/MD/LG` | 8 / 12 / 16 / 20 | `Tokens.kt:11-14` | 仅用于构造 `TakanashiShapes`（`Tokens.kt:67-72`），页面无直接引用 |
| `CARD_CORNER` | 28 | `Tokens.kt:15` | 11 处 app 引用（+ 1 处单测）：搜索空态卡（`ui/screens/SearchScreen.kt:510,545`）、我的（`ui/screens/MineScreen.kt:308,392`）、外观（`ui/screens/AppearanceScreen.kt:159,199`）、规则（`ui/rules/RuleScreens.kt:154,235,434,707`）、组件默认值（`ui/components/TakanashiComponents.kt:94`）；搜索/收藏卡片另行硬编码 28dp（见 §9.3） |
| `ONBOARDING_CARD_CORNER` | 32 | `Tokens.kt:16` | `app/src/main` 无引用，仅单测断言（`app/src/test/java/com/github/shirorikka/takanashi/ui/theme/ThemeTest.kt:90`） |
| `POSTER_CORNER` | 16 | `Tokens.kt:17` | 无引用（Hero 海报走 `MaterialTheme.shapes.medium`，`ui/screens/DetailScreen.kt:466`） |
| `INPUT_CORNER` | 16 | `Tokens.kt:18` | 无引用（输入框全部用 M3 `OutlinedTextField` 默认） |
| `EPISODE_CELL_CORNER` | 14 | `Tokens.kt:19` | 仅共享组件 `TakanashiEpisodeCell`（`ui/components/TakanashiComponents.kt:145`）；详情页私有 `EpisodeCell` 改走 `shapes.small`=12dp（`ui/screens/DetailScreen.kt:966`）；播放页集格硬编码 14dp（`ui/screens/player/PlayerPanels.kt:625`） |
| `HERO_TILE_TOP_CORNER` / `HERO_TILE_BOTTOM_CORNER` | 28 / 62 | `Tokens.kt:20-21` | 仅「我的」规则管理 hero 瓦片（`ui/screens/MineScreen.kt:346-351`） |
| `RULE_CARD_SELECTED_CORNER` | 20 | `Tokens.kt:22` | 仅 `ruleCardCorner()`（`Tokens.kt:39-40`）→ 共享 `TakanashiRuleCard`（`ui/components/TakanashiComponents.kt:174`），无页面调用 |
| `PANEL_TOP_CORNER` | 28 | `Tokens.kt:23` | 无引用；播放页浮层另硬编码 `PANEL_CORNER = 28.dp`（`ui/screens/player/PlayerPanels.kt:95`） |
| `PANEL_MAX_HEIGHT_FRACTION` | 0.8f | `Tokens.kt:24` | 无引用（播放页用独立的 `resolvePanelMaxHeightDp`） |
| `LANDSCAPE_SIDEBAR_WIDTH_DP` | 360 | `Tokens.kt:25` | 无引用（播放页规格常数在 `PlayerPanels`） |
| `WIDE_LAYOUT_MIN_WIDTH_DP` | 600 | `Tokens.kt:26` | 无引用；导航另有同值常量 `SecondaryDestination.WIDE_LAYOUT_MIN_WIDTH_DP = 600f`（`ui/navigation/Destinations.kt:59`） |
| `CONTENT_PANEL_CORNER_DP` | 16 | `Tokens.kt:27` | 无引用；rail 内容面板硬编码 16dp（`ui/navigation/TakanashiNavHost.kt:395`） |
| `PRESS_SCALE` | 0.97f | `Tokens.kt:29` | 仅 `takanashiPressable`（`ui/components/TakanashiComponents.kt:47`），而该 modifier 无页面调用 |
| `PANEL_OPEN/CLOSE_DURATION_MS` | 250 / 200 | `Tokens.kt:30-31` | 仅播放页 `PlayerPanelScaffold` 引用（`ui/screens/player/PlayerPanels.kt:133-134`） |
| `SPRING_SPATIAL` | 380 / 0.8 | `Tokens.kt:34` | 仅 `takanashiPressable`（`ui/components/TakanashiComponents.kt:52-53`） |
| `SPRING_FAST` / `SPRING_EFFECTS` | 800/0.6、1600/1.0 | `Tokens.kt:35-36` | `app/src/main` 无引用，仅单测（`ThemeTest.kt:97-98`） |

- `TakanashiShapes` 映射 M3：`extraSmall=8`、`small=12`、`medium=16`、`large=20`、`extraLarge=28`（`ui/theme/Tokens.kt:66-73`），由 `MaterialTheme(shapes = TakanashiShapes)` 注入（`ui/theme/Theme.kt:57`）。
- `MaterialTheme.shapes.extraLarge` 全应用无调用；页面实际用到 `small`（12dp）/`medium`（16dp）/`large`（20dp）共 15 处（如 `ui/screens/SearchScreen.kt:626,895,1146`，`ui/screens/DetailScreen.kt:466,476,791,869,966,995`，`ui/screens/FavoritesScreen.kt:459`，`ui/screens/player/PlayerPanels.kt:756,858,903,905`）。

### 1.2 字号、字体与减少动画

`TakanashiTypeTokens`（`ui/theme/Tokens.kt:49-64`）→ `TakanashiTypography()` 映射到 M3 `Typography`（`ui/theme/Type.kt:26-52`）：

| M3 role | 字号 / 行高 / 字重 | 令牌来源 |
|---|---|---|
| `displayLarge/Medium/Small` | 28sp / 36 / 800（三者同源） | `displayLarge`（`Type.kt:36-38`） |
| `headlineLarge` | 26 / 32 / 800 | `Type.kt:39` |
| `headlineMedium` | 24 / 30 / 800 | `Type.kt:40`；一级页标题、详情 `DetailStateLayout` 用（`ui/screens/SearchScreen.kt:196`、`FavoritesScreen.kt:134`、`MineScreen.kt:80`） |
| `headlineSmall` | 20 / 26 / 700 | `Type.kt:41`；`ScreenHeader` 与外观头部（`ui/rules/RuleScreens.kt:69`、`ui/screens/AppearanceScreen.kt:61`） |
| `titleLarge` | 17 / 24 / 800 | `Type.kt:42`；详情顶栏标题 / Hero 标题 / 更新弹窗标题（`DetailScreen.kt:405,518`、`AppUpdateDialog.kt:43`） |
| `titleMedium` | 15 / 22 / 700 | `Type.kt:43`；各页分区标题 |
| `titleSmall` | 14 / 20 / 700 | `Type.kt:44`；卡片标题 / 行标题 |
| `bodyLarge` / `bodyMedium` | 均为 13 / 20 / 400 | `Type.kt:45-46`（bodyLarge 与 bodyMedium 同源） |
| `bodySmall` | 11.5 / 16 / 400 | `Type.kt:47` |
| `labelLarge` | 13 / 18 / 500 | `Type.kt:48` |
| `labelMedium` | 11.5 / 16 / 500 | `Type.kt:49` |
| `labelSmall` | 10.5 / 14 / 500 | `Type.kt:50` |

- 字体：内置 `MiSansFontFamily`（Regular + SemiBold，`res/font/misans_regular.ttf`、`misans_semibold.ttf`）与 `SystemFontFamily = FontFamily.Default`（`ui/theme/Type.kt:17-24`）；`letterSpacing = 0.sp`（`Type.kt:33`）；`useSystemFont` 由外观设置传入（`ui/theme/Theme.kt:56`、`MainActivity.kt:161-166`）。
- 非播放页面无硬编码 `sp` / `TextStyle(`（全仓搜索 `ui/` 得仅在播放页 3 文件命中）。
- 主题模式：`ThemeMode { System, Light, Dark }`（`data/user/ThemeMode.kt:7-11`），`useDarkColors` 合成系统深浅（`ui/theme/Type.kt:55-59`）。
- 减少动画：`LocalReduceMotion` 默认 false（`ui/theme/Theme.kt:16`），读取系统 `ANIMATOR_DURATION_SCALE == 0f`（`ui/theme/Theme.kt:50-52`）；仅在 `takanashiPressable`（未用）与播放页 3 文件消费（`ui/screens/player/PlayerChrome.kt:150,518` 等）。

### 1.3 色板派生与外观设置

- 种子：9 套 `SeedPreset`（`data/user/SeedPreset.kt:12-20`）：FreshGreen `#22C55E`（DEFAULT，`:24`）、Teal `#009688`、Blue `#2196F3`、Indigo `#3F51B5`、Violet `#6750A4`、Pink `#E91E63`、Yellow `#FFEB3B`、Orange `#FF9800`、DeepOrange `#FF5722`。
- 浅色派生（`ui/theme/Palette.kt:17-76`）：`primary = seed`、`onPrimary = contrastOn(seed)`（亮度阈值 0.62，`Palette.kt:180-186`）；container/secondary/tertiary/surface 系全部由 `mix(seed, WHITE/BLACK/GRAY_MID/GREEN_ACCENT, t)` 混色（`Palette.kt:21-73`、`170-178`）；背景 = `mix(seed, WHITE, 0.955f)`（`:31`）；`surfaceContainerLow = mix(seed, WHITE, 0.93f)`（`:62`）。
- 深色派生（`Palette.kt:78-137`）：`primary = mix(seed, WHITE, 0.30f)`（`:80`）、背景 `mix(seed, BLACK, 0.92f)`（`:92`），`surfaceContainerLow/High` 见 `:123,125`。
- OLED：深色基础上 `background/surface = Black`、`onSurface = White`、`onPrimary/onSecondary = Black`（`Palette.kt:140-146`）。
- 解析优先级：动态配色（系统 dynamicLight/Dark）优先于种子；深色 + OLED 再派生纯黑（`Palette.kt:153-167`、`ui/theme/Theme.kt:42-49`）。
- 外观设置可用项：主题模式三选（`AppearanceUiState` 见 `ui/settings/SettingsController.kt:25-31`；三档 UI 见 `ui/screens/AppearanceScreen.kt:65-81`）、9 种子（`AppearanceScreen.kt:83-130`）、动态配色 / OLED / 系统字体三开关（`AppearanceScreen.kt:131-152`）、实时预览卡（`AppearanceScreen.kt:153-181`）。
- 持久化默认：`themeMode=System`（`data/user/UserData.kt:12`）、`seedPresetId=SeedPreset.DEFAULT.id`（`:33`）、`dynamicColor=false`、`oledOptimized=false`、`useSystemFont=false`（`:35-39,92-94`）；外观由 `TakanashiTheme` 在 `MainActivity` 根注入（`MainActivity.kt:159-186`）。
- 令牌外硬编码颜色（非播放页）：`FavoriteActiveColor = Color(0xFFFF5A6E)`（`ui/components/FavoriteToggleButton.kt:21`，另 `Color.Black.copy(alpha=0.45f)` 底线 `:43`）；详情 Hero 的纯黑渐变与白色文字 / MetaChip 白 18%（`ui/screens/DetailScreen.kt:375-386,405-406,477-478`）。

## 2. 共享组件与重复实现

### 2.1 `ui/components/` 可复用件与真实调用点

| 组件 | 定义 | 调用点 |
|---|---|---|
| `PosterImage`（2:3、候选回退、2s 重试、占位） | `ui/components/PosterImage.kt:33-79`；策略 `PosterFallback.kt:12-67`；占位 `PosterImage.kt:83-94` | 搜索续看卡 / 聚合卡（`ui/screens/SearchScreen.kt:435,1094`）、收藏卡 / 历史行（`ui/screens/FavoritesScreen.kt:311,462`）、详情 Hero 背景 / 前景（`ui/screens/DetailScreen.kt:441,459`） |
| `FavoriteToggleButton`（暖红实心 / 空心，`onScrim` 34dp 圆底 / 常规 40dp，图标 22dp） | `ui/components/FavoriteToggleButton.kt:30-61` | 仅详情顶栏（`ui/screens/DetailScreen.kt:527`，`inactiveTint = tint`）与收藏卡右上（`ui/screens/FavoritesScreen.kt:312`，`onScrim = true`，`padding(4.dp)` `:318`）。搜索页只在 `:83` 导入，无调用（见 §9.4） |
| `Modifier.takanashiPressable`（按压缩放 0.97 弹簧） | `ui/components/TakanashiComponents.kt:39-69` | 无页面调用 |
| `TakanashiSectionHeader` | `TakanashiComponents.kt:73-87` | 无页面调用 |
| `TakanashiTonalCard`（elevation 0、`surfaceContainerLow`、默认 28dp） | `TakanashiComponents.kt:91-110` | 无页面调用 |
| `TakanashiStatusBadge`（胶囊 `RoundedCornerShape(50)`、`primaryContainer`、8x2 padding、`labelSmall`） | `TakanashiComponents.kt:114-132` | 无页面调用；搜索页另有私有 `SourceCountBadge`（`ui/screens/SearchScreen.kt:1140-1157`） |
| `TakanashiEpisodeCell`（44dp 高、圆角 14、`labelLarge`、选中 `primary`） | `TakanashiComponents.kt:136-164` | 无页面调用；详情私有 `EpisodeCell`（`ui/screens/DetailScreen.kt:957-987`）与播放页 `PanelEpisodeCell`（`ui/screens/player/PlayerPanels.kt:615-640`）各自实现 |
| `TakanashiRuleCard`（选中 28→20、`primaryContainer`） | `TakanashiComponents.kt:168-186` | 无页面调用；规则管理 / 仓库行改用 `Surface` + `CARD_CORNER`（`ui/rules/RuleScreens.kt:231-236,430-435`） |
| `TakanashiTitleSubtitle`（`titleMedium` + `bodySmall`、单行省略） | `TakanashiComponents.kt:190-211` | 无页面调用；各页手写同类文本列 |

### 2.2 重复实现（同一形态多份代码）

| 形态 | 重复实现位置 |
|---|---|
| 28dp 圆角 `surfaceContainerLow` 卡片 | `ui/screens/SearchScreen.kt:420-426`（续看卡）、`:1079-1085`（聚合卡）；`ui/screens/FavoritesScreen.kt:296-302`（收藏卡）、`:442-448`（历史行）；`ui/screens/MineScreen.kt:307-310`（足迹卡）、`:391-394`（分组卡）；`ui/screens/AppearanceScreen.kt:197-200`；`ui/rules/RuleScreens.kt:231-236,430-435` |
| 页面头部 | `ScreenHeader`（`ui/rules/RuleScreens.kt:52-75`）；外观内联（`ui/screens/AppearanceScreen.kt:51-64`）；详情 `DetailTopBar`（`ui/screens/DetailScreen.kt:495-534`）；一级页裸标题（`SearchScreen.kt:194-198`、`FavoritesScreen.kt:132-136`、`MineScreen.kt:78-82`） |
| 空态（居中图标 48dp + `titleMedium` + `bodyMedium`，24dp padding、8dp 间距） | 收藏 `EmptyFavoritesHint`（`FavoritesScreen.kt:351-381`）、历史 `EmptyHistoryHint`（`FavoritesScreen.kt:536-565`）；搜索空态另走卡内文案（`SearchScreen.kt:504-569`）、`EmptySearchHint` 单行（`SearchScreen.kt:1175-1180`） |
| 设置行（标题 + 说明 + 右侧 Switch） | `MineRow`（`ui/screens/MineScreen.kt:401-436`）；外观 `SettingSwitchRow`（`ui/screens/AppearanceScreen.kt:208-229`）；搜索 `ExactMatchToggle`（`ui/screens/SearchScreen.kt:661-694`） |
| 提示横幅（圆角 12 容器 + `bodyMedium` + 12x8 padding） | `MessageBanner`（`ui/rules/RuleScreens.kt:78-90`）；导入错误列表（`RuleScreens.kt:687-702`）；播放投屏 `CastMessageBanner`（`ui/screens/player/PlayerPanels.kt:856-871`） |
| 集数格（44dp 高、`labelLarge`、选中 `primary`） | 共享 `TakanashiEpisodeCell`（14dp，`TakanashiComponents.kt:136-164`）；详情 `EpisodeCell`（12dp，`DetailScreen.kt:957-987`）；播放页 `PanelEpisodeCell`（14dp，`PlayerPanels.kt:615-640`） |
| 进度文案（已看完 / 未开始 / 位置+时长） | 搜索 `continueWatchingProgressText`（`SearchScreen.kt:488-500`）；收藏 `historyProgressText`（`FavoritesScreen.kt:523-533`） |

## 3. 导航壳（3 Tab + ≥600dp rail）

- 一级路由枚举：`Search("search")` / `Favorites("favorites")` / `Mine("mine")`，图标 `Search` / `Favorite` / `Person`，默认起始 Search（`ui/navigation/Destinations.kt:15-28`）。
- 二级路由：`Detail`、`Player`、`RuleManagement`、`RuleRepository`、`RuleRepositorySettings`、`RuleImport`、`Appearance`、`Onboarding`（`ui/navigation/Destinations.kt:31-43,61-70`）；`isFullscreen` 只含 Detail 与 Player（`:56-57`）。
- 宽屏判定：`useNavigationRail(widthDp) = widthDp >= 600f`（`ui/navigation/Destinations.kt:52-59`），由根 `BoxWithConstraints` 的 `maxWidth.value` 传入（`ui/navigation/TakanashiNavHost.kt:352-353`）。
- 显示条件：`showNavigation = isTopLevel && !isFullscreen(currentRoute)`（`NavHost.kt:354`）。
- 手机（或非 rail 分支）：`Scaffold(bottomBar = NavigationBar/NavigationBarItem ×3)`，内容 `Box.fillMaxSize().padding(innerPadding)`（`NavHost.kt:402-427`）；无 top app bar。
- 宽屏 rail：`Row.background(primaryContainer)` → `NavigationRail(containerColor = primaryContainer)`，header 是搜索 `FloatingActionButton`（点击 `searchFocusTick++` 并切回搜索 Tab，`NavHost.kt:356-376`）；3 个 `NavigationRailItem`，`alwaysShowLabel = selected`（`:378-388`）；右侧内容 `Surface(weight(1f))`，`padding(start = 16.dp)` + `RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp)` + `surface` 色（`:390-399`）。
- 二级页（规则 / 外观 / 引导）在手机与宽屏均 `showNavigation=false`：手机无 bottom bar；宽屏落入 `Scaffold` 无 rail、无底部栏，内容占满（`NavHost.kt:354,402-427`）。
- 路由映射：一级三个 `composable` 在 `NavHost.kt:158,199,224`；二级在 `:238,249,256,262,268,274,282,342`。一级 Tab 切换 `navigateToTopLevel` 带 `popUpTo(start, saveState)` + `launchSingleTop` + `restoreState`（`:118-124`）。
- 应用更新弹窗挂在 `TakanashiNavHost` 根部（`BoxWithConstraints` 之外），覆盖任意页面（`NavHost.kt:431-446`）。

## 4. 一级页

### 4.1 搜索页（`ui/screens/SearchScreen.kt`）

- 入口：`SearchScreen(controller, favoritesController, continueWatchingController, onOpenMovie, onResumeContinue, onOpenContinueDetail, hasInstalledRules, hasEnabledRules, ...)`（`SearchScreen.kt:139-153`）。
- 根结构：`Box(fillMaxSize)` 内 `Column(fillMaxSize, padding(horizontal=20.dp, vertical=16.dp), spacedBy(12.dp))`，末尾 `SnackbarHost` 对齐 `BottomCenter`（`SearchScreen.kt:187-193,309-312`）。
- 头部四层（自上而下，均无吸顶，随 Column 固定在上方）：
  1. 标题 `Text(headlineMedium)`「聚合搜索」（`SearchScreen.kt:194-198`，文案 `app/src/main/res/values/strings.xml:9`）。
  2. `OutlinedTextField` 单行、`ImeAction.Search`，有输入或结果时 trailing 为关闭 `IconButton`（回首页并清空，`SearchScreen.kt:200-224`）。
  3. 通栏 `Button(fillMaxWidth)`「搜索」，`enabled = keywordText.isNotBlank() && !state.searching && canSearch`（`SearchScreen.kt:226-232`）。
  4. `ExactMatchToggle`：左标题 `titleSmall` + 状态说明 `bodySmall`（间距 2dp），右 `Switch`（`SearchScreen.kt:234-237,661-694`，行内 spacedBy 12dp `:669`）。
- 首屏（`state.aggregate == null`）：`SearchHome` 占 `weight(1f)` + `verticalScroll`（`SearchScreen.kt:239-245`）；内部 `Column(spacedBy(16.dp))`（`:337-340`）：
  - 未安装规则 → `NoRulesEmptyCard`（`surfaceContainerLow`、28dp、内边距 20dp、间距 10dp、`titleMedium` + `bodyMedium` + 两个按钮，`SearchScreen.kt:341-346,504-539`）；全部禁用 → `AllRulesDisabledCard`（同形，`SearchScreen.kt:346-348,542-569`）。
  - 有继续观看 → `ContinueWatchingSection`：标题 `titleMedium` + `LazyRow`（间距 10dp）（`SearchScreen.kt:349-355,379-411`）；单卡 `Surface(width = 156.dp, 圆角 28dp, surfaceContainerLow)`，2:3 封面 + `padding(8.dp)` / `spacedBy(4.dp)` 文本区（`titleSmall` 2 行 + `bodySmall` 线路/集 + 3dp 进度条 + `bodySmall` 进度文案）（`SearchScreen.kt:414-485`）。
  - 有历史 → `RecentSearchesSection`：标题 `titleMedium` + 「清空」`TextButton`，`FlowRow` 8dp 间距（`SearchScreen.kt:356-363,576-616`）；chip 为 `shapes.small`(12dp) + `surfaceContainerHigh`，关键词 `labelLarge` `widthIn(max=200.dp)` + padding start12/top8/bottom8/end4，右侧移除 `IconButton(36.dp)` + 16dp 图标（`SearchScreen.kt:619-654`）。
  - 无历史且无续看（且有启用规则）→ 一行 `bodyMedium` 提示（`SearchScreen.kt:364-370`）。
- 结果分支（`ColumnScope.SearchBody`，`SearchScreen.kt:698-862`）：
  1. `state.searching` → 通栏 `LinearProgressIndicator` + `search_progress` 文本（`:714-724`）；此分支不保留旧结果网格。
  2. `aggregate.groups.isEmpty()` → `EmptySearchHint(search_no_sources)`（`:726`）。
  3. 全部源失败 → `FailedSourcesSection` + `EmptySearchHint(search_all_failed)`（`:739-750`；该分支直接放在 Column 中，没有外层 scroll / grid 容器，内容为折叠芯片 + 文本）。
  4. 无任何成功源返回影片 → 可选失败区 + `SourceResultStatusSummary` + `EmptySearchHint(search_no_results)`（`:752-771`）。
  5. 有成功结果 → `LazyVerticalGrid(columns = GridCells.Fixed(3), weight(1f), contentPadding bottom=16dp, 间距 10dp/12dp)`（`:776-785`）；通栏项依序：失败区（`:786-795`）、源过滤横滑条（`:796-805`）、空结果 / 疑似不可用 / 无法播放源摘要（`:806-816`）、无卡时 `EmptySearchHint`（`:817-825`）、卡片（`:827-837`）、「加载更多」通栏按钮（`canLoadMore || loadingMore` 才渲染，`:839-856`）。
- 源过滤条：`Row(horizontalScroll)` + `FilterChip`（「全部」+ 各成功源，`SearchScreen.kt:1038-1063`）。
- 失败区：`FilterChip`「失败 N」（error 色）点按展开；展开为 `Surface(shapes.medium 16dp, surfaceContainerLow)` + `padding(12.dp, 6.dp)`，≥2 源时首行右对齐「全部重试」`TextButton`（`SearchScreen.kt:870-933`）。
- 聚合卡：`Surface(fillMaxWidth, RoundedCornerShape(28.dp), surfaceContainerLow)`；2:3 `Box`（背景 `surfaceVariant`）+ `PosterImage` + 右上 `SourceCountBadge(padding 6dp)`；文本区 `padding(8.dp)`、`spacedBy(4.dp)`、`titleSmall` 2 行 + `bodySmall` 元信息 1 行（`SearchScreen.kt:1072-1136`）。`SourceCountBadge` 为 `shapes.small` + `primaryContainer` + `labelSmall` + 6x2 padding（`:1140-1157`）。
- 状态 / 可访问：返回键在结果态先回首页（`SearchScreen.kt:177`）；无已启用规则时搜索禁用（`:168,228`）；续播失败用 `Snackbar`（`:278-286`）。

### 4.2 收藏 / 历史（`ui/screens/FavoritesScreen.kt`）

- 根结构：`Box(fillMaxSize)` → `Column(fillMaxSize, padding(20.dp, 16.dp), spacedBy(12.dp))` → 标题 `headlineMedium`「收藏」（`FavoritesScreen.kt:125-136`）→ `FavoritesSegmentTabs` → 分段内容 `weight(1f)`；`SnackbarHost` 底部居中（`:188-191`）。
- 分段条：M3 默认 `PrimaryTabRow(containerColor = background)` + 2 个 `Tab`（`titleSmall`，选中 `primary` / 未选 `onSurfaceVariant`）（`FavoritesScreen.kt:230-255`）；分段枚举 `Favorites / History`（`:77-80`）。
- 收藏段（`FavoritesSection`，`:258-288`）：空 → `EmptyFavoritesHint(weight(1f))`；非空 → `LazyVerticalGrid(GridCells.Adaptive(minSize = 104.dp), contentPadding bottom=16dp, 间距 10/12dp)`（`:266-275`）。卡片 `Surface(fillMaxWidth, 28dp, surfaceContainerLow)`：2:3 封面 + `PosterImage` + 右上 `FavoriteToggleButton(onScrim=true, padding 4dp)`；文本区 `padding(8.dp)`、`spacedBy(4.dp)`、`titleSmall` 2 行 + `bodySmall` 年份/备注（`:291-347`）。
- 历史段（`HistorySection`，`:388-431`）：空 → `EmptyHistoryHint(weight(1f))`；非空 → 顶部右对齐「清空历史」`TextButton`（`:399-410`）+ `LazyColumn(weight(1f), contentPadding bottom=16dp, spacedBy(10.dp))`（`:411-430`）。
- 历史行（`HistoryRecordRow`，`:435-519`）：`Surface(fillMaxWidth, 28dp, surfaceContainerLow)`；`Row(padding 8dp, spacedBy 12dp)`：左 72dp 宽 2:3 封面（`shapes.small` 裁剪）+ 右文本列（`titleSmall` 2 行、`bodySmall` 线路/集、3dp 进度条、`bodySmall` 进度文案）+ 最右 `IconButton(Delete)`。
- 空态：`EmptyFavoritesHint` / `EmptyHistoryHint` 均为居中 `Column(spacedBy 8dp)`：48dp 图标（`Favorite` / `Refresh`）+ `titleMedium` + `bodyMedium` 居中，外层 `padding(24.dp)`（`FavoritesScreen.kt:351-381,536-565`）。
- 清空历史确认：`ClearHistoryConfirmDialog` 使用 M3 `AlertDialog`（title / text / confirm `TextButton` / dismiss `TextButton`），由 `showClearHistoryDialog` 控制（`FavoritesScreen.kt:194-203,207-226`）。
- 状态：`resumingKey` 进行中禁点并显示「正在打开…」（`:161-172,495-500`）；切到历史段刷新记录（`:120-123`）。

### 4.3 我的（`ui/screens/MineScreen.kt`）

- 根结构：`LazyColumn(fillMaxSize, padding(horizontal = 20.dp), contentPadding vertical=16.dp, spacedBy(14.dp))`（`MineScreen.kt:70-75`）。
- 标题后 8 个卡片块（item 顺序）：
  1. `WatchFootprintCard`：`surfaceContainerLow`、28dp、`padding(16.dp)`、`spacedBy(4.dp)`，`titleMedium` + `bodyMedium`（`MineScreen.kt:84-90,301-335`）。
  2. `RuleManagementHeroTile`：`primaryContainer`，四角 `topStart/topEnd/bottomStart = 28dp`、`bottomEnd = 62dp`（`Tokens.kt:20-21`），`padding(20.dp)`、`spacedBy(6.dp)`，`titleLarge` + `bodyMedium` + `bodySmall`（`MineScreen.kt:91-97,337-378`）。
  3. 外观分组 `MineGroup`：1 个 `MineRow`（副标题拼接 `themeMode.name · seedName · OLED · 动态配色`，`MineScreen.kt:98-108,100-106`）。
  4. 播放分组：`MineRow`「播放设置」（无 onClick）+ `HorizontalDivider` + `MineRow` 广告过滤带 `Switch`（`MineScreen.kt:109-129`）。
  5. 投屏分组：1 个 `MineRow`（无 onClick，`MineScreen.kt:130-137`）。
  6. 缓存分组：内层 `Column(padding 16dp, spacedBy 8dp)` + `Button` 清缓存 + 结果文案（错误色 / `onSurfaceVariant`）（`MineScreen.kt:138-167`）。
  7. 危险操作分组：`Column(padding 16dp, spacedBy 8dp)` + `Button` 清除全部数据 + 失败文案（`MineScreen.kt:168-188`）。
  8. 关于分组：内层 `Column(padding 16dp, spacedBy 4dp)` 应用名 / 描述 / 版本 + `HorizontalDivider` + 手动检查更新 `MineRow`（带 loading 反馈副标题，错误变红）+ `HorizontalDivider` + 自动检查 `MineRow` 带 `Switch`（`MineScreen.kt:189-242`）。
- 容器：`MineGroup` = 分区标题 `titleMedium` + `Surface(fillMaxWidth, CARD_CORNER 28dp, surfaceContainerLow)`，垂直间距 8dp（`MineScreen.kt:380-399`）；`MineRow` = `Row(padding 16dp, SpaceBetween)`，左列 `spacedBy(2.dp)`（`titleSmall` + `bodySmall`），trailing 左侧 12dp 间隔（`MineScreen.kt:401-436`）。
- 确认弹窗：`ClearAllLocalDataConfirmDialog` M3 `AlertDialog`，正文列 4 项数量，确认 `TextButton` 文本染 `error`，取消 `TextButton`（`MineScreen.kt:245-299`）。
- 状态反馈：无 `SnackbarHost`；清缓存 / 清数据结果以内联文本显示（`MineScreen.kt:150-164,179-185`）；检查更新反馈通过 `MineRow` 副标题 + `subtitleColor`（`:221-228`）。

## 5. 次级页与全屏页

### 5.1 详情页（`ui/screens/DetailScreen.kt`）

- 文件常量：`HERO_HEIGHT = 340.dp`、`HERO_POSTER_WIDTH = 108.dp`、`EPISODE_COLUMNS = 4`、`SYNOPSIS_COLLAPSED_LINES = 3`（`DetailScreen.kt:88-97`）。
- 四相位分支（`DetailScreenPhase`）：Error / Content / Loading / Empty（`DetailScreen.kt:155-201`）；Loading/Error/Empty 共用 `DetailStateLayout`：`Column(fillMaxSize, background)` → `DetailTopBar(title, onBack)`（无收藏按钮）→ 可选 `SourceSwitcher` → `Box(weight(1f), padding(24.dp), Center)` 居中内容（`DetailScreen.kt:1061-1084`）；Loading 为 `CircularProgressIndicator` + `bodyMedium`（`:1011-1023`）；Error 为 `titleLarge` 标题 + `bodyMedium` 说明 + `Button` 重试（`:1026-1045`）；Empty 为 `bodyLarge` 提示（`:1048-1055`）。
- Content 根：`LazyColumn(state = listState, fillMaxSize().background(background))`，切源后 `scrollToItem(0)`（`DetailScreen.kt:231-242`）。item 顺序（决定「播放第 N 集」位置）：
  1. `hero`（`DetailHero`，`:243-251`）
  2. `sources`（有候选源时，`modifier padding(top=8.dp)`，`:253-261`）
  3. `synopsis`（`:263-267`）
  4. `detail-info`（`:269-273`）
  5. `speed-toolbar` + `line-list`（有可播线路时，`:282-299`）；否则 `no-lines`（`:277-280,300-304`）
  6. 集数网格（按每 50 集分段，每段独立 item；多段时前置分段标题，`:305-322`）
  7. `unplayable-lines`（默认折叠，`:323-330`）
  8. `play-button`（通栏 `Button(fillMaxWidth, padding(horizontal=20dp, vertical=8dp))`「播放第 N 集」，`:333-345`）
  9. `bottom-space` `Spacer(24.dp)`（`:346-348`）
- Hero：`Box(fillMaxWidth, height(340.dp))` → `HeroBackdrop`（`fillMaxSize`，`surfaceVariant`→`surfaceContainerHigh` 线性渐变占位；`PosterImage` matchParentSize，占位图标 28dp，`:427-450`）→ 黑色竖向渐变叠加（0/0.45、0.6/0.65、0.88/0.55、1.0→`background`，`:370-380`）→ `Column(fillMaxSize)`：`DetailTopBar(tint=White)` → `Spacer(weight(1f))` → 底部 `Row(padding(start=20, end=20, bottom=36), spacedBy(16dp), Bottom 对齐)`：`HeroPoster` 108dp 宽 2:3（`shapes.medium` 16dp 圆角 + `surfaceVariant` 底，占位图标 36dp，`:454-470`）+ 右列 `spacedBy(8dp)`：`titleLarge` 白字 2 行 + `FlowRow(spacedBy(8/6))` 的 `MetaChip`（`shapes.small` 12dp、白 18%、`labelMedium`、8x4 padding，`:474-486`）（`DetailScreen.kt:357-425`）。
- `DetailTopBar`：`Row(fillMaxWidth, height(56.dp), padding(start=4.dp, end=onToggleFavorite!=null?8.dp:16.dp))`；`IconButton(ArrowBack)` + `Text(titleLarge, 1 行省略, weight(1f), start 4dp)` + 可选 `FavoriteToggleButton`（`DetailScreen.kt:495-534`）。
- 源切换（`SourceSwitcher`）：标题 `titleSmall`（`onSurfaceVariant`，start20/end20/bottom4）+ `Row(horizontalScroll, padding(horizontal=20.dp), spacedBy(8dp))` 的 `FilterChip`；失败源标签显示「加载失败」，有集数时「源名 · N 集」（`DetailScreen.kt:652-709`）。
- 简介（`SynopsisSection`）：`Column(padding(horizontal=20.dp).padding(top=4, bottom=8), spacedBy(4.dp))`：`titleMedium` 标题 + `bodyMedium`（`onSurfaceVariant`，默认 3 行，可点切换）+ 复用 `ExpandCollapseButton`（`TextButton` 无内边距 + `labelLarge`，`:576-588`）（`DetailScreen.kt:538-572`）。
- 详细信息（`DetailInfoSection`）：`Column(padding(top=4, bottom=8))`；标题行 `Row(fillMaxWidth, clickable, padding(horizontal=20.dp))`（`titleMedium` + `ExpandCollapseButton`），展开后每行 `Text(bodyMedium, onSurfaceVariant)`，`padding(horizontal=20.dp).padding(top=4.dp)`，`spacedBy(4.dp)`（`DetailScreen.kt:597-648`）。
- 测速工具条：`Row(fillMaxWidth, padding(20dp, 4dp))`：Start → `TextButton`；Testing → `bodyMedium`「测速中 n/m」+ `TextButton` 取消；Retest → `TextButton`（`DetailScreen.kt:711-757`）。
- 可播线路（`PlayableLineList`）：`Column(padding(20dp, 4dp), spacedBy(6.dp))`；每行 `Row(fillMaxWidth, height(52.dp), shapes.small 12dp 裁剪, 选中 primaryContainer / 未选 surfaceContainerLow, padding(horizontal=12.dp), spacedBy(8.dp))`：左 `bodyMedium` 1 行（选中 Bold）+ 右测速徽标 `labelSmall`（`:759-830`）。
- 无法播放线路（`UnplayableLinesSection`）：`Column(padding(20dp, 6dp))`；标题行 `titleSmall` + `ExpandCollapseButton`；展开后每行 `Row(height(44.dp), shapes.small, surfaceContainerLow, padding(horizontal=12.dp))`，文字 `bodyMedium` + `onSurfaceVariant.copy(alpha=0.6f)`，语义 disabled（`DetailScreen.kt:832-889`）。
- 集数网格：分段标题 `titleMedium`（`padding(start20,end20,top16,bottom4)`，仅多段时显示，`:908-916`）；`EpisodeGridPage` 为 `Column(padding(20dp, 8dp), spacedBy(8.dp))`，`episodes.chunked(4)` 手写行，`Row(fillMaxWidth, spacedBy(8.dp))`，每格 `weight(1f)`，末行用 `Spacer(weight(1f))` 补齐 4 列（`:922-954`）；`EpisodeCell` 高 44dp、`shapes.small` 12dp、选中 `primary` / 未选 `surfaceContainerHigh`、`labelLarge` 1 行居中（`:957-987`）。点集格直接 `onPlayEpisode(detail.lines, lineIndex, index)`（`:318,941-945`）。
- 无线路提示：`Surface(fillMaxWidth, padding(20dp,12dp), shapes.large 20dp, surfaceContainerLow)` + 居中 `bodyLarge`（`padding(20dp,24dp)`，`DetailScreen.kt:990-1008`）。

### 5.2 外观（`ui/screens/AppearanceScreen.kt`）

- 根：`Column(fillMaxSize, verticalScroll, spacedBy(14.dp))`，无 contentPadding / 底部留白（`AppearanceScreen.kt:45-49`）。
- 头部：内联 `Row(fillMaxWidth, padding(horizontal=20.dp, vertical=12.dp), spacedBy(8.dp))`：`TextButton`「返回」+ `Text(headlineSmall)`（`AppearanceScreen.kt:51-64`），未复用 `ScreenHeader`。
- 4 个 `AppearanceGroup`（标题 `titleMedium` + `Surface(CARD_CORNER 28dp, surfaceContainerLow)`，水平 20dp、内部间距 8dp，`AppearanceScreen.kt:184-205`）：
  1. 主题模式：`Row(padding 16dp, spacedBy 8dp)` + 3 个 `FilterChip`（`AppearanceScreen.kt:65-81`）。
  2. 种子色：`Column(padding 16dp, spacedBy 8dp)`，`SeedPreset.entries.chunked(3)` 手写三列 `Row(spacedBy 8dp)`；每格 `Surface(weight(1f), 圆角 16dp, 选中 primaryContainer / 未选 surfaceContainerHigh)`，内含 16dp 圆色点 + `labelMedium` 名称，`padding(horizontal=8.dp, vertical=10.dp)`、`spacedBy(6.dp)`（`AppearanceScreen.kt:83-130`）。
  3. 选项：`Column(padding 16dp, spacedBy 8dp)` + 3 个 `SettingSwitchRow`（动态配色 / OLED / 系统字体）（`AppearanceScreen.kt:131-152,208-229`）。
  4. 预览：`Column(padding 16dp, spacedBy 8dp)` 内 `Surface(radius 28dp, primaryContainer)` + `Column(padding 16dp)`：`titleLarge` + `bodyMedium`（`AppearanceScreen.kt:153-181`）。

### 5.3 规则管理（`ui/rules/RuleScreens.kt:94-216`）

- 根：`LazyColumn(fillMaxSize, contentPadding bottom=24dp, spacedBy(10.dp))`（`RuleScreens.kt:102-106`）。
- 头部 item：`ScreenHeader(title, onBack)`，actions 为两个 `TextButton`（规则仓库 / 规则仓库设置）（`RuleScreens.kt:107-112`）；`ScreenHeader` 形态见 `:52-75`。
- 工具区 item：`Column(padding(horizontal=20.dp), spacedBy(8.dp))`（`:113-116`）：`Row(spacedBy 8dp)` 三个按钮（检查更新 `Button` / 全部更新 `TextButton` / 导入 `TextButton`，`:118-126`）；checking 提示 `bodySmall`（`:127-133`）；updateNotice 行（`MessageBanner` + 更新全部 `TextButton`，`:134-143`）；`state.message` / `state.error` 各一行 `MessageBanner`（`:144-145`）。
- 空态 item：`state.loaded && rules.isEmpty()` → `Surface(fillMaxWidth, padding(horizontal=20.dp), CARD_CORNER 28dp, surfaceContainerLow)` + `Column(padding 20dp, spacedBy 10dp)`：`titleMedium` + `bodyMedium` + `Row` 两按钮（`RuleScreens.kt:148-177`）。
- 规则行（`RuleManagementRow`，`:218-289`）：`Surface(fillMaxWidth, padding(horizontal=20.dp), 28dp, surfaceContainerLow)` + `Column(padding 16dp, spacedBy 6.dp)`：首行 `Row`（左列 `titleMedium` 名称 + `bodySmall`「apiHost · v版本」+ 右 `Switch`，`:244-258`）；`updatable` 提示 `labelMedium` primary（`:259-265`）；`deprecated` 提示 `labelMedium` error（`:266-277`）；操作行 `Row(spacedBy 4.dp)` 4 个 `TextButton`（上移 / 下移 / 检查更新 / 删除，`:278-286`），无换行/横滑。
- 删除确认：`AlertDialog`（title / 含 name+id 的 message / 确认「删除」`TextButton` / 取消 `TextButton`）（`RuleScreens.kt:194-214`）。

### 5.4 规则仓库（`ui/rules/RuleScreens.kt:292-479`）

- 入口 `RuleRepositoryScreen` 调 `controller.load()` 后渲染共享 `RuleRepositoryContent`（`RuleScreens.kt:292-305`）。
- `RuleRepositoryContent`（`:308-420`）：`LazyColumn(fillMaxSize, contentPadding bottom=24dp, spacedBy(10.dp))`（`:317-321`）。
  - 头部 item：`ScreenHeader(title = headerTitleRes, onBack)`（onBack 可空）+ 右侧 `TextButton`「仓库设置」（`:322-326`；`headerTitleRes`/`footer` 参数 `:313-314`）。
  - 工具区 item：`Column(padding(horizontal=20.dp), spacedBy(8.dp))`（`:327-331`）：stale `MessageBanner`（`:332`）、errorKind 三类 `MessageBanner(isError=true)`（`:333-342`）、错误时重载 `Button`（`:343-350`）、`state.message`（`:351`）、loading 单行 `bodySmall`（`:352-354`）、搜索 `OutlinedTextField(singleLine, fillMaxWidth)`（`:355-361`）、筛选行 3 个 `FilterChip`（全部 / 已安装 / 可更新，`:362-378`）、排序行 2 个 `FilterChip` + 刷新 / 全部更新 `TextButton`（`:379-394`）——两行均为普通 `Row`，无 `horizontalScroll`/`FlowRow`。
  - 空列表：`Text(bodyMedium, onSurfaceVariant, padding(horizontal=20.dp))`（`:397-405`）。
  - 列表行（`RuleRepositoryRow`，`:423-479`）：`Surface(fillMaxWidth, padding(horizontal=20.dp), 28dp, surfaceContainerLow)` + `Row(padding 16dp, spacedBy(12.dp))`：左列 `titleMedium` 名称 + 可选 `bodySmall` 作者 + `bodySmall` 元信息（apiHost/版本/日期）；右侧按状态切换 `Button`（安装中禁用 / 更新 / 已安装禁用 / 安装，`:471-476`）。
  - 尾部：`footer` 可选 item 追加在 entries 之后（`:416-418`）。

### 5.5 规则仓库设置（`ui/rules/RuleScreens.kt:535-606`）

- 根：`Column(fillMaxSize, spacedBy(12.dp))`，**无 `verticalScroll` / 非 Lazy**（`RuleScreens.kt:551-554`）。
- 头部：`ScreenHeader(title, onBack)`（`:555`）。
- 内容 `Column(padding(horizontal=20.dp), spacedBy(10.dp))`（`:556-559`）：当前地址 `bodyMedium`（`:561-567`）、默认地址 `bodySmall`（`:568-575`）、镜像 `bodySmall`（`:576-583`）、`OutlinedTextField(singleLine, fillMaxWidth)` 自定义地址（placeholder 硬编码 URL，`:584-594`）、`settingsError` `MessageBanner(isError=true)`（`:595`）、`Row(spacedBy 8dp)` 保存 `Button` + 恢复默认 `TextButton`（`:596-603`）。

### 5.6 规则导入（`ui/rules/RuleScreens.kt:609-746`）

- 根：`Column(fillMaxSize, spacedBy(12.dp))`，**无滚动容器**（`RuleScreens.kt:636-639`）。
- 头部：`ScreenHeader(title, onBack)`（`:640`）。
- 内容 `Column(padding(horizontal=20.dp), spacedBy(10.dp))`（`:641-644`）：多行 `OutlinedTextField(minLines=6, heightIn(min=140.dp))`（`:645-658`）；`Row(spacedBy 8dp)` 两 `TextButton`（粘贴剪贴板 / 选文件，`:659-672`）；`Button` 校验（`:674-685`）；错误列表 `Surface(RoundedCornerShape(12.dp), errorContainer)` + `Column(padding 12dp)` 逐行 `bodySmall`（`:687-702`）；预览 `Surface(CARD_CORNER 28dp, surfaceContainerLow)` + `Column(padding 16dp, spacedBy 4.dp)`（`titleMedium` + 4 行 `bodyMedium` + 冲突提示 + 重复 API 警告 `bodySmall` error + `Row` 确认 `Button` / 取消 `TextButton`）（`:704-741`）；`doneMessage` `MessageBanner`（`:744`）。

### 5.7 首启引导（`ui/rules/RuleScreens.kt:482-532`）

- 复用 `RuleRepositoryContent`：`onBack = null`、`headerTitleRes = rules_onboarding_title`（「先挑几个播放源」，`app/src/main/res/values/strings.xml:141`）、`footer` 传底部引导区（`RuleScreens.kt:494-518`）。因此引导页无返回键、同仓库页的搜索/筛选/排序/错误提示全部存在，只是文案标题不同。
- `footer` 是 LazyColumn 最后一个 item（在全部仓库条目之后，`RuleScreens.kt:416-418`）：`Column(padding(horizontal=20.dp, vertical=8.dp), spacedBy(8.dp))`：说明 `bodyMedium` + `Row(spacedBy 8.dp)`「继续」`Button` + 「跳过」`TextButton`（`:500-517`）。
- 未选规则时点继续/跳过 → `AlertDialog` 二次确认（title / message / 继续 `TextButton` / 返回添加 `TextButton`）（`:519-531`，状态机 `ui/rules/OnboardingController.kt:53-68`）。

## 6. 弹窗与瞬态 UI

- **应用更新弹窗**（`ui/update/AppUpdateDialog.kt:32-113`）：M3 `AlertDialog`；标题 `state.title` 用 `titleLarge`（`:40-44`）；正文 `Column(fillMaxWidth, heightIn(max = 420.dp), verticalScroll, spacedBy(6.dp))`（`:47-53`）：版本过渡 `bodyMedium`（`:54-58`）、`HorizontalDivider`（`:60`）+ `ReleaseNotesContent`（标题 `titleMedium`/`titleSmall`、列表与段落 `bodyMedium`、分隔线，`:117-160`）、可用性提示 error 色（`:63-70`）、确定进度 `LinearProgressIndicator` 或取消中不确定进度条（`:71-84`）、下载错误 error 色（`:85-92`）；按钮：confirm 槽 `Row(spacedBy 4.dp)` 内「跳过此版本」`TextButton` + 主 `Button`（label 来自 `UpdatePrimaryAction`，`:96-105`），dismiss 槽「关闭」`TextButton`（`:107-111`）。主按钮标签硬编码在 Kotlin 中（`ui/update/AppUpdatePresentation.kt:30-34`：「下载更新 / 取消 / 安装更新 / 重试」），标题与过渡文案也硬编码（`:55-57,84`；下载摘要 `:99,102`；检查中 `:170`），仅跳过 / 关闭走 strings（`AppUpdateDialog.kt:98,109`）。
- **确认弹窗**（全部为 M3 `AlertDialog` + 两个 `TextButton`）：
  - 清空历史：`ui/screens/FavoritesScreen.kt:207-226`。
  - 清除全部本地数据：`ui/screens/MineScreen.kt:262-299`（确认文字染 `error`，`:285-290`）。
  - 删除规则：`ui/rules/RuleScreens.kt:194-214`。
  - 引导跳过确认：`ui/rules/RuleScreens.kt:519-531`。
- **Snackbar**：仅搜索页（`SearchScreen.kt:164,309-312`）与收藏页（`FavoritesScreen.kt:114,188-191`）声明 `SnackbarHost`，各自 `Box` 内 `BottomCenter`；其余页面用内联文本或 `MessageBanner`。搜索续播失败 Snackbar 可带「去详情」动作（`SearchScreen.kt:278-286`）。
- **空 / 加载 / 错误态清单**：
  - 搜索首屏空态卡（无规则 / 全部禁用，`SearchScreen.kt:504-569`）；搜索无结果 / 全失败 / 无成功源（`:726,739-771`）；搜索中进度条 + 文本（`:714-724`）；加载更多按钮（`:841-856`）。
  - 收藏空态 / 历史空态（`FavoritesScreen.kt:351-381,536-565`）。
  - 我的：清缓存结果 / 清数据失败 / 检查更新反馈以内联文本（`MineScreen.kt:150-164,179-185,221-228`）。
  - 详情：`LoadingHint` / `ErrorHint` / `EmptyHint` / `NoPlayableLines`（`DetailScreen.kt:990-1055`）；`DetailStateLayout` 保留顶栏与可选源切换（`:1061-1084`）。
  - 规则管理 / 仓库：`MessageBanner` 多条 + 空态卡 / 空文本 + loading 文本（`RuleScreens.kt:134-177,332-354,397-405`）。
  - 导入：字段错误列表 + 预览冲突提示（`RuleScreens.kt:687-741`）。

## 7. 播放页换皮影响清单（不重做控制层）

- 规格基线：`docs/specs/player-ui-redesign.md`（715 行，基准 `main` @ `6c8bedd`；控制层布局与交互已定稿，本次只换皮；本清单只列文件与会被 token / 视觉皮影响的共享件，不重述逻辑）。
- 文件清单（行数为当前 `4bad083`）：
  - `ui/screens/PlayerScreen.kt`（1361 行）：组合根；根 `Box(fillMaxSize).background(Color.Black)`（`:745-749`）；不含 `MaterialTheme.colorScheme` / `typography` / `RoundedCornerShape` 引用（0 / 0 / 0），但直接写死黑底。
  - `ui/screens/player/PlayerChrome.kt`（1105 行）：顶 / 底栏、进度条、中央键、锁键、投屏 chip；`MaterialTheme.colorScheme` 8 处、`typography` 0 处、`RoundedCornerShape` 6 处；硬编码白 / 黑与透明度（如 `:133,179-195,272,505,544,581,856-858,968`）；约 10 处硬编码 `sp`（`:269-280,400-401,589,1001,1061`）。
  - `ui/screens/player/PlayerOverlays.kt`（647 行）：错误 / 全部失败 / 结束覆盖层、SeekBubble、手势 HUD、轻提示胶囊；`colorScheme` 10、`typography` 2、`RoundedCornerShape` 5；常量 `:64-75`（遮罩 `0xB8000000`、卡片最大宽 320dp / 边距 24dp / 圆角 28dp / 内边距 20dp / 间距 12dp）；硬编码 `sp`（`:449-463,508,640`）。
  - `ui/screens/player/PlayerPanels.kt`（1181 行）：设置 / 选集换源 / 投屏 Sheet、速率与更多 Popup；`colorScheme` 42、`typography` 13、`RoundedCornerShape` 9；常量 `:95-102`（`PANEL_CORNER = 28.dp`、遮罩 `0x99000000`、标题行 44dp 等）、Popup `:955,959-960`（行高 44dp、外框 20dp / 行 12dp）；硬编码 `sp`（`:233,399,405,423,429,1165`）；集数网格 `GridCells.Fixed(4)`（`:550`）+ `PanelEpisodeCell` 44dp / 14dp（`:624-625`）。
  - `ui/player/PlayerIcons.kt`（270 行）：图标枚举与落位，无 token / 尺寸常量引用。
- 播放页已复用的主题设施：`LocalReduceMotion`（`PlayerChrome.kt:80,150,518`、`PlayerOverlays.kt:60,310,480,547,600`、`PlayerPanels.kt:89,127`）；`TakanashiTokens.PANEL_OPEN_DURATION_MS` / `PANEL_CLOSE_DURATION_MS`（`PlayerPanels.kt:133-134`）；`MaterialTheme.shapes.small/medium`（`PlayerPanels.kt:756,858,903,905`）；`MaterialTheme.colorScheme.*` 与 `typography.*`（数量见上）。播放页文件**不引用** `ui/components/*`。
- 换皮会波及的共享件：`TakanashiTokens`（CARD_CORNER / PANEL_* / PANEL_OPEN/CLOSE，`Tokens.kt:15,23-31`）、`TakanashiShapes`（`Tokens.kt:67-73`，经 `MaterialTheme.shapes`）、`TakanashiTypography`（`Type.kt:26-52`）、`TakanashiColorSchemes`（`Palette.kt:13-167`）、`LocalReduceMotion`（`Theme.kt:16`）。播放页当前有一份平行硬编码色板 / 圆角 / 字号，并未消费 `TakanashiTokens` 的 `PANEL_TOP_CORNER`、`LANDSCAPE_SIDEBAR_WIDTH_DP`、`CARD_CORNER` 等（见 §1.1 与 §9.1）。

## 8. 地图 Notes 中 6 条已确认布局观察 → 证据

| # | 观察（地图 #199 Notes） | 文件:行号证据 | 核实说明 |
|---|---|---|---|
| 1 | 全应用同一套壳：裸文字大标题 `headlineMedium` + 20dp 边距，没有统一 top bar / 页面头部形态 | `ui/screens/SearchScreen.kt:188-198`、`ui/screens/FavoritesScreen.kt:126-136`、`ui/screens/MineScreen.kt:70-83`；对比 `ui/rules/RuleScreens.kt:52-75`、`ui/screens/AppearanceScreen.kt:51-64`、`ui/screens/DetailScreen.kt:495-534` | 成立。一级页无 top bar、内外边距 20/16；次级页 3 套头部并存；`ui/components` 中没有通用页面头部组件 |
| 2 | 卡片堆叠同权重：「我的」页 8 张 28dp 大圆角 `surfaceContainerLow` 卡片同权重竖排像堆砖；详情页反而完全没有卡片分区，简介 / 信息 / 测速 / 线路 / 选集一路裸平铺 | 我的：8 块 items `ui/screens/MineScreen.kt:84-242`，其中 7 块 `surfaceContainerLow` 28dp（`:307-310,391-394`），1 块 hero `primaryContainer` 28/62 圆角（`:346-351`）。详情：`ui/screens/DetailScreen.kt:237-349` 顺序 item，无卡片容器；各节 `SynopsisSection`（`:543-548`）、`DetailInfoSection`（`:604-613`）、`SpeedTestToolbar`（`:717-722`）、`PlayableLineList`（`:767-772`）均直接铺在背景上；线路行仅 `shapes.small` 底色（`:787-795`）、集格直接 `Box`（`:963-971`） | 成立（细节：共 8 个卡片块 = 7 张 28dp `surfaceContainerLow` + 1 张 hero 瓦片；详情「无卡片分区」准确，线路行 / 集格有行内底色） |
| 3 | 搜索页头部过重：标题 → 输入框 → 整行「搜索」按钮 → 精确匹配开关四层竖排，按钮不与输入框同行 | `ui/screens/SearchScreen.kt:194-198`（标题）、`:200-224`（`OutlinedTextField`）、`:226-232`（`Button(fillMaxWidth)`）、`:234-237`（`ExactMatchToggle`）、`:188-193`（`spacedBy(12.dp)` 竖直 Column） | 成立。四层均为 Column 直接子项，按钮 `fillMaxWidth`（`:229`），无 Row 承载输入框 + 按钮 |
| 4 | 网格与圆角比例失衡：搜索页固定 3 列 + 28dp 圆角，360dp 屏每张卡约 100dp 宽；收藏页 `Adaptive(104dp)` 同样 3 列 + 28dp 圆角 | 搜索：`GridCells.Fixed(3)` `ui/screens/SearchScreen.kt:777`；padding 20×2 `:191`、列间距 10×2 `:782`、卡片 28dp `:1082-1085`。收藏：`GridCells.Adaptive(minSize = 104.dp)` `ui/screens/FavoritesScreen.kt:268`；padding 20×2 `:129`、间距 10 `:273`、卡片 28dp `:299-302` | 搜索完全成立：360dp 下 `(360-40-20)/3 = 100dp`。收藏页在 360dp 下自适应实际得 **2 列**（`(320+10)/(104+10)=2`，卡宽 155dp）；393dp 及以上才 3 列（`(353+10)/114=3`，卡宽约 111dp）。两者圆角都是 28dp |
| 5 | 详情页「播放第 N 集」埋在最底：340dp Hero 后一路源切换、简介、信息、测速、线路、4 列选集，要滚完整页才点到主 CTA | Hero `340.dp` `ui/screens/DetailScreen.kt:88,367`；item 顺序 `:243-348`：hero→sources→synopsis→info→speed-toolbar→line-list→episode grids（4 列 `:94,934-951`）→unplayable→`play-button` `:333-345`→bottom 24dp `:346-348` | 成立。补充：集数格点击本身也会直接起播（`:318,941-945`），底部按钮只是播放当前选中集（默认第 1 集，`:335`） |
| 6 | 次级页面不统一：规则 / 外观相关页面各写一份 `ScreenHeader`，集合页用 M3 默认 `PrimaryTabRow`，各页各长各的 | 规则 `ScreenHeader` `ui/rules/RuleScreens.kt:52-75`（用于 `:108,323,555,640`）；外观内联头部 `ui/screens/AppearanceScreen.kt:51-64`；收藏 `PrimaryTabRow` `ui/screens/FavoritesScreen.kt:234-254`；列表滚动形态：管理 / 仓库 / 引导 `LazyColumn`（`RuleScreens.kt:102-106,317-321`）vs 外观 `verticalScroll`（`AppearanceScreen.kt:45-49`）vs 仓库设置 / 导入无滚动 `Column`（`RuleScreens.kt:551-554,636-639`） | 成立。补充：规则页共用私有 `ScreenHeader` 而非各自一份，但外观另写一份，详情另用 `DetailTopBar`；仓库设置 / 导入无滚动容器是新的差异点 |

## 9. 新发现（带证据）

1. **`ui/components/TakanashiComponents.kt` 整体是死代码**：7 个公开项（`TakanashiComponents.kt:39,73,91,114,136,168,190`）在 `app/src/main` 无任何调用点；卡片 / 分区头 / 状态徽标 / 集格 / 规则卡 / 标题副标题全部由各屏重写（见 §2.2）。
2. **共享集格与详情集格圆角不一致**：共享 `TakanashiEpisodeCell` 用 `EPISODE_CELL_CORNER` 14dp（`TakanashiComponents.kt:145`、`Tokens.kt:19`），详情私有 `EpisodeCell` 用 `MaterialTheme.shapes.small` 12dp（`DetailScreen.kt:966`），播放页 `PanelEpisodeCell` 又硬编码 14dp（`PlayerPanels.kt:625`）。
3. **28dp 卡片圆角硬编码与 token 混用**：搜索续看卡 / 聚合卡（`SearchScreen.kt:423-425,1082-1084`）、收藏卡 / 历史行（`FavoritesScreen.kt:299-301,445-447`）直接写 `RoundedCornerShape(28.dp)`；其他页面用 `TakanashiTokens.CARD_CORNER.dp`（如 `MineScreen.kt:308,392`、`AppearanceScreen.kt:199`）。`MaterialTheme.shapes.extraLarge`（=28dp，`Tokens.kt:72`）全应用零调用。
4. **搜索聚合卡的收藏按钮只剩参数与 KDoc，UI 未渲染**：`AggregatedMovieCard` 接受 `isFavorite` / `onToggleFavorite`（`SearchScreen.kt:1075-1076`）但函数体（`:1079-1136`）未读取；`FavoriteToggleButton` 仅在 `SearchScreen.kt:83` 导入、无调用；KDoc 仍称「左下角为收藏切换按钮」（`:1068-1069`）。实际可见调用仅在详情顶栏（`DetailScreen.kt:527`）与收藏卡（`FavoritesScreen.kt:312`）。
5. **私有死代码 `EpisodeCountBadge`**：`SearchScreen.kt:1160-1172` 定义但无调用；卡片集数改为拼进 `meta` 文本（`SearchScreen.kt:1120-1123`）。
6. **仓库设置与规则导入没有滚动容器**：根为 `Column(fillMaxSize)`（`RuleScreens.kt:551-554,636-639`），内容 + 软键盘 / 大字体可能溢出且无法滚动；其余次级列表均为 `LazyColumn`。
7. **引导页 CTA 在仓库列表末尾**：`footer` 作为 `RuleRepositoryContent` 最后一个 LazyColumn item（`RuleScreens.kt:416-418,500-517`），仓库列表长时「继续 / 跳过」需滚到底；且引导页仍带仓库搜索框 / 筛选 / 排序（`:355-394`）。
8. **按钮行无换行 / 横滑保护**：规则管理行 4 个 `TextButton` 同一 `Row`（`RuleScreens.kt:278-286`）；规则仓库筛选 / 排序两行 `Row` 各放 3 个 `FilterChip` / 2 个 `FilterChip` + 2 个 `TextButton`（`RuleScreens.kt:362-394`）；规则管理工具区 3 个按钮同一 `Row`（`:118-126`）——均可能在小屏或大字体下挤压。
9. **弹窗 / 按钮文案硬编码在 Kotlin**：更新弹窗标题、版本过渡、4 个主按钮标签、下载摘要、检查中反馈全部在 `ui/update/AppUpdatePresentation.kt:30-34,55-57,84,99,102,170`，未进 `strings.xml`；而「跳过此版本 / 关闭」走字符串资源（`AppUpdateDialog.kt:98,109`）。
10. **顶层页面无吸顶结构**：搜索头部四层固定占顶（`SearchScreen.kt:188-237`），结果网格只能在其下方 `weight(1f)` 滚动（`:778`）；收藏标题 + Tab 同样固定在列表外（`FavoritesScreen.kt:126-140`）；「加载更多」在网格底部随内容滚动（`SearchScreen.kt:841-856`）。
11. **播放页有一份独立硬编码样式层**：白 / 黑 / 透明度与 scrim 渐变（`PlayerChrome.kt:133,172-196,968`；`PlayerOverlays.kt:64,417-420,572`；`PlayerPanels.kt:96`）、圆角（`PlayerOverlays.kt:69`、`PlayerPanels.kt:95,959-960`）、`sp`（§7）均不来自 `TakanashiTokens`/`MaterialTheme.typography`；仅浮层时长与 `LocalReduceMotion` 消费主题（`PlayerPanels.kt:127,133-134`）。
12. **多处令牌定义后无人消费**：`POSTER_CORNER`、`INPUT_CORNER`、`PANEL_TOP_CORNER`、`PANEL_MAX_HEIGHT_FRACTION`、`LANDSCAPE_SIDEBAR_WIDTH_DP`、`CONTENT_PANEL_CORNER_DP`、`WIDE_LAYOUT_MIN_WIDTH_DP`、`ONBOARDING_CARD_CORNER`（除单测）、`SPRING_FAST`/`SPRING_EFFECTS`（除单测）见 §1.1；`TakanashiTokens` 之外还有重复常量：导航 600f（`Destinations.kt:59`）、播放页面板 28dp（`PlayerPanels.kt:95`）、rail 面板 16dp（`NavHost.kt:395`）。
13. **「我的」页播放设置 / 投屏两行不可点**：对应 `MineRow` 未传 `onClick`（`MineScreen.kt:112-115,132-135`），与同页外观 / 检查更新行（`:100-106,221-228`）交互形态不一致。

## 10. 紧凑汇总表

| 界面 / 文件 | 头部 / 返回 | 容器 / 圆角 | 网格 / 关键尺寸 | 状态与滚动 |
|---|---|---|---|---|
| 导航壳 `ui/navigation/TakanashiNavHost.kt`、`Destinations.kt` | 无 top bar | 手机 `NavigationBar`；≥600dp `NavigationRail` + 16dp 圆角 `surface` 面板（`NavHost.kt:390-399`） | rail 断点 600dp（`Destinations.kt:59`）；内容面板 start 16dp | 一级页才显示导航；Detail / Player 全屏（`NavHost.kt:354`、`Destinations.kt:56-57`） |
| 搜索 `ui/screens/SearchScreen.kt` | 裸 `headlineMedium`（`:194-198`），无返回 | 20/16 边距；28dp 卡片 `surfaceContainerLow` | 固定 3 列（`:777`），间距 10/12；续看卡 156dp 宽 | 首屏 scroll / 进结果 `weight(1f)` grid；搜索中进度条（`:714-724`）；失败 / 空态多分支（`:739-825`）；Snackbar（`:309`） |
| 收藏 / 历史 `ui/screens/FavoritesScreen.kt` | 裸 `headlineMedium`；`PrimaryTabRow` 分段（`:234`） | 20/16 边距；28dp 卡片 `surfaceContainerLow` | 收藏 `Adaptive(104dp)`（`:268`），间距 10/12；历史行封面 72dp 宽 | 空态居中（`:351,536`）；历史 CTA 清空在列顶部（`:399-410`）；Snackbar（`:188`）；清空确认弹窗（`:207`） |
| 我的 `ui/screens/MineScreen.kt` | 裸 `headlineMedium`（`:78-82`） | `LazyColumn` 20dp 侧边距、14dp 间距；7 张 28dp `surfaceContainerLow` + 1 hero（28/62） | padding 16/20dp；行 trailing 12dp | 全列表滚动；内联反馈（无 Snackbar）；清除全部确认弹窗（`:262`） |
| 详情 `ui/screens/DetailScreen.kt` | `DetailTopBar` 56dp + 箭头 + `titleLarge` + 收藏（`:495-534`） | 无分区卡片；Hero 340dp 全宽渐变；线路行 52dp / 12dp；集格 44dp / 12dp；无线路卡 20dp | Hero 海报 108dp 宽；集格 4 列手写 Row（`:934-951`），每 50 集分段 | LazyColumn（`:237`）；Loading/Error/Empty 共用 `DetailStateLayout`（`:1061`）；简介 3 行折叠、信息折叠、无法播放折叠；测速 3 态；主 CTA 在最后（`:333-345`） |
| 外观 `ui/screens/AppearanceScreen.kt` | 内联 `TextButton` 返回 + `headlineSmall`（`:51-64`） | 4 组 28dp `surfaceContainerLow`（`:197-200`）；种子格 16dp | 种子 3 列 `chunked(3)`（`:88`）；色点 16dp；组内 16dp | `verticalScroll`（`:45-49`），无底部 padding；FilterChip 三选一；3 开关；预览卡 |
| 规则管理 `ui/rules/RuleScreens.kt:94` | `ScreenHeader` 返回 + 2 个 `TextButton`（`:52-75,108-111`） | 28dp 卡片 `surfaceContainerLow`；`MessageBanner` 12dp | 卡片 padding 16/20dp；行内 4 个 `TextButton` | `LazyColumn`（`:102`）；空态卡（`:148`）；更新提示 / 错误 banner；删除确认弹窗（`:194`） |
| 规则仓库 / 引导 `RuleScreens.kt:292,482` | `ScreenHeader` 返回（引导 `onBack=null`）+ 设置按钮 | 28dp 行卡 + 12dp banner | 工具区：搜索 + 2 行筛选 / 排序（无横滑）；行 padding 16/20dp | `LazyColumn`（`:317`）；stale/error/loading/空文本；引导 footer 在列表末尾（`:416-418,500-517`） |
| 仓库设置 `RuleScreens.kt:535` | `ScreenHeader` 返回 | 无卡片，裸 `Text` + `OutlinedTextField` + `MessageBanner` 12dp | 20dp 侧边距、10dp 间距 | **非滚动** `Column`（`:551-554`） |
| 规则导入 `RuleScreens.kt:609` | `ScreenHeader` 返回 | 12dp 错误容器；28dp 预览卡 | 输入框 `minLines=6, minHeight 140dp`（`:653,657`） | **非滚动** `Column`（`:636-639`）；错误列表 / 预览 / 成功 banner 条件渲染 |
| 更新弹窗 `ui/update/AppUpdateDialog.kt` | `AlertDialog`，`titleLarge`（`:40-44`） | M3 弹窗默认形状 | 正文 `heightIn(max=420.dp)`（`:50`）；按钮 Row spacedBy 4dp | 正文 `verticalScroll`；进度条（确定 / 不确定）；主按钮 4 态（`ui/update/AppUpdatePresentation.kt:30-34`） |
| 其他确认弹窗 | 均为 M3 `AlertDialog` | — | — | 收藏清空（`FavoritesScreen.kt:207`）、我的清除全部（`MineScreen.kt:262`）、规则删除（`RuleScreens.kt:194`）、引导跳过（`RuleScreens.kt:519`） |
| 播放页（换皮）`PlayerScreen.kt` + `player/*` | 控制层自绘 | 浮层 28dp 圆角；卡片 28dp / 20dp / 12dp；集格 14dp | scrim 140/200dp；集格 4 列（`PlayerPanels.kt:550`）；大量硬编码 `sp` / 颜色 | 控制层逻辑不动；仅消费 `LocalReduceMotion`、`PANEL_*_DURATION_MS`、`shapes.small/medium` 与 `colorScheme` |
