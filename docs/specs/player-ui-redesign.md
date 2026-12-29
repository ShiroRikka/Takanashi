# 播放页 UI 重做规格（Takanashi）

- 来源：wayfinder 地图 [#77 播放页 UI 重做地图：Kazumi 气质 × BiliPai 控制层](https://github.com/ShiroRikka/Takanashi/issues/77)；决策票 [BiliPai 播放页控制层参照数据落盘](https://github.com/ShiroRikka/Takanashi/issues/78)、[播放页控制层视觉原型（竖屏内嵌 / 横屏全屏 / 锁定态）](https://github.com/ShiroRikka/Takanashi/issues/79)、[定稿全屏 / 方向 / 锁定 / 自动隐藏状态机](https://github.com/ShiroRikka/Takanashi/issues/80)、[定稿播放页全部浮层与图标清单](https://github.com/ShiroRikka/Takanashi/issues/81)、[定稿投屏状态条与新控制层的避让与显隐](https://github.com/ShiroRikka/Takanashi/issues/83)、[定稿既有手势与新控制层的冲突规则与 HUD 样式](https://github.com/ShiroRikka/Takanashi/issues/84)、[收口播放页 UI 重做规格文档](https://github.com/ShiroRikka/Takanashi/issues/82)。
- 决策记录：`docs/adr/0012-fullscreen-orientation-phone-only.md`。术语以 `GLOSSARY.md`「播放页」一节为准。
- 范围：播放页（`ui/screens/PlayerScreen.kt` 及其拆分文件）、`ui/player/` 播放页纯逻辑与控制器、播放页/投屏字符串（`app/src/main/res/values/strings.xml`）、图标依赖（`gradle/libs.versions.toml` + `app/build.gradle.kts`）。**只定规格，不写产品代码**；实现另开票。
- 基准代码：`main` @ `6c8bedd`。文中 `文件:行号` 均指该 commit 的现状文件，供实现票定位。
- 素材依据：`docs/research/bilipai-player-ui.md` @ `research/bilipai-player-ui`（`01f8e8f`，BiliPai @ `e99326dd` 参照数据与「直接抄 / 慎抄 / 忽略」分级）、`prototype/player-ui-prototype.html` @ `prototype/player-ui`（`9419a2c`，视觉原型）。

## 0. 决策摘要

| 主题 | 定稿 |
|---|---|
| 控制层 | 图标化顶栏/底栏 + 中央播放键（仅暂停显示）+ 自绘三段进度条 + 侧边锁键；34dp 圆键 / 20dp 白图标；渐变 scrim 顶 140dp / 底 200dp（竖屏全屏 360dp） |
| 全屏与方向 | 删 `isFullscreen` 布尔与独立旋转键，改 5 相位 reducer；**不变式：配置横屏 ⇔ `Fullscreen`**（仅手机单窗口）；只有点全屏键进入横屏全屏（`SENSOR_LANDSCAPE`，系统在横屏正向/横屏反向间翻转）；进页、退出全屏、返回都请求竖屏并停在 `Inline`；无回正自动退出、无应用传感器监听；不处理多窗口/分屏/平板 |
| 锁定 | 仅全屏有入口（侧边锁键，34dp 圆角方 r8 / 15dp 图标）；锁定后只剩画面 + 唤出的锁键（2s 隐去）；错误/全部失败/结束自动解锁；返回键只唤出锁键 |
| 自动隐藏 | 4s + 无障碍推荐超时；暂停不隐藏（**投屏中 `castActive` 等价播放中**）、拖动/HUD 停留/浮层/焦点/读屏/失焦不隐藏、缓冲不延长；淡入 200ms / 淡出 300ms；减少动画 0ms |
| 进度条 | 全场景统一 空闲 3.5dp / scrub 5dp；未播白 24% / 缓冲白 42% / 已播主色；拇指 14dp；拖动气泡只向上溢出；控制层隐藏时 2dp 常驻条（投屏中/锁定/覆盖层不画） |
| 浮层 | 设置 / 选集换源 / 投屏三件套统一「竖屏底部 Sheet ≤70% 高 + 横屏右侧栏 `min(屏宽/2, 360dp)` 不遮罩」；倍速与「更多」走锚定 Popup；错误 / 全部失败 / 结束统一「黑 72% + 居中卡片」 |
| 投屏 | 四行状态条收成单行**投屏状态 chip**（顶栏下左对齐、高 28dp、黑 60%）；投屏中隐藏中央键/底栏播放键/2dp 常驻条；停止投屏弹**轻提示胶囊**（3s、不可点） |
| 手势 | 单层手势层 + 锁存归类；v1 无双击/长按；投屏中及任意浮层/覆盖层/锁定时全禁（投屏保留单击）；亮度/音量 HUD 为居中胶囊，seek 与进度条拖拽共用 `SeekBubble` |
| 图标 | `com.composables:icons-material-symbols-rounded-filled-cmp:2.2.1`（Material Symbols Rounded · Filled，25 个矢量名 / 27 落位）；唯一出口 `ui/player/PlayerIcons.kt` |
| 字符串 | 删 9、增 2（`player_retry_current` / `player_more`）、启用 1（`player_progress_desc`）；观影增强另增 5、相邻集键另增 2（见 §0.2） |
| 测试 | 纯逻辑下沉 JVM 单测；UI 只列 Compose 验证点 + 手测验收清单（不引新测试依赖、不写仪器测试） |

### 0.1 与 BiliPai 的有意偏差（不声称照抄）

| 项 | BiliPai @ `e99326dd` | Takanashi 定稿 | 原因 |
|---|---|---|---|
| 进度条轨道高 | 常规底栏恒定 3.5dp；竖屏全屏 2→5dp 两套 | **全场景 3.5→5dp（仅 scrub 加粗）** | 只有一套 chrome，合并两套分支（#79 D7） |
| `Inline + ExitFullscreen` | `AwaitingPortrait / Portrait` | **`Inline / None`（原地幂等）** | 不变式「配置竖屏 ⇔ `Inline`」，不存在非方向驱动的全屏请求（#80 §4） |
| 内嵌↔全屏过渡 | 有 `Collapsing` 折叠动画 | **无过渡动画**，`Collapsing` 同 handler 立即补发 `CollapseFinished` | 减少状态与动画面（#80 §1） |
| 进页方向 | 跟随系统 | **请求竖屏并停在 `Inline`** | 只有点全屏键才进横屏（用户定稿） |
| scrim 分档 | 按宽度 4 档 + compact | **只取手机档 140/200**（竖屏全屏底 360） | 手机-only（#78 §1.3） |
| 浮层遮罩 | 玻璃/多形态 | 竖屏 `0x99000000` 遮罩，**横屏右侧栏不遮罩** | 右侧栏只占 360dp，画面仍可见（#81 §8） |
| 多窗 / 大屏 | 多套阈值与 Tabletop | **不做适配**：不检测 `isInMultiWindowMode`、不提供竖屏全屏兜底；平板/分屏/多窗口不在范围 | 手机专用（用户定稿） |
| 玻璃/三渲染栈/三皮肤/弹幕/音轨/画质/互动/预告/缩略图 | 有 | **全部丢弃** | 地图 #77 Out of scope |

### 0.2 对已关闭票的增补与本规格的收口澄清

**并入的前序增补**

- #83 对 #81/#80 的增补：术语 `CastStatusBar` → **投屏状态 chip**、`CastStopHintPill` → **轻提示胶囊**；图标 23 → **24 落位**（`close` 停止键，矢量名仍 22）；删 `cast_local_paused`；自动隐藏谓词「播放中」改 `isPlaying || castActive`；中央键与底栏播放键追加 `!castActive`；2dp 常驻条加 `!castActive`；轻提示胶囊规格；层叠顺序唯一表；测试契约 8 组。
- #84 对层叠顺序的替换行：`浮层与侧栏 ≈ 手势 HUD（互斥）`；删 `player_gesture_seek`；`gesturesAllowed` 加 `!castActive`。
- #83 §0 对 #81 投屏 Sheet 的补充：Sheet 不增内容，`cast_stale_hint` 不再在 Sheet 呈现（由 chip 的 `cast_recast` 徽标承担）。

**收口澄清（前票未直接定，由本规格明确）**

1. **缓冲指示双形态**：中央键可见（暂停）时挂 20dp 角标；中央键隐藏（播放中）时画面中央出 32dp 白色 `CircularProgressIndicator`；两者门控 `shouldShowBuffering`（含首帧门控）。
2. **「更多」溢出断点**：`resolveOverflow(screenWidthDp)` 以**屏宽**为入参（栏内边距已吸收进常数）：底栏 `倍速` 与 `选集` **同进同出**，共用 `< 411`（相邻集键修订取代原 `< 350` / `< 330` 两段式）；顶栏 `< 300` 迁投屏、`< 270` 再迁设置。
3. **字符串删除集合 = 9**（4 张票明确 + 5 个因重做而零引用），新增 2，启用 `player_progress_desc`。清单见 §8。
4. **测试策略**：可自动化项全部下沉纯函数 JVM 单测；UI 层不新增 instrumented 依赖，规格给 Compose 验证点与手测验收清单。
5. **文件拆分**：`ui/screens/player/`（`PlayerChrome.kt` / `PlayerPanels.kt` / `PlayerOverlays.kt`）+ `ui/player/PlayerIcons.kt` 图标出口，`PlayerScreen.kt` 只留编排与本地 UI 状态。
6. **浮层外壳自建**：单个 `PlayerPanelScaffold`（底部 Sheet / 右侧栏双形态），不用 M3 `ModalBottomSheet`（无侧栏形态、不便底栏让位）。
7. **亮度「未调过」用 `Float.NaN` 哨兵**（不用布尔），`volume: Float = 1f`。
8. **不设传感器监听与 hold**：应用不再注册 `OrientationEventListener`；横屏正向/横屏反向由系统 `SCREEN_ORIENTATION_SENSOR_LANDSCAPE` 负责；无回正自动退出、无 `manualPortraitHold`。
9. **不处理多窗口/分屏/平板**：删除 `isInMultiWindowMode` 判定与多窗收敛分支，所有场景正常下发方向请求；竖屏全屏兜底形态删除；Android 16+ 大屏忽略方向请求的情况不在适配范围。
10. **2dp 常驻条条件**：`!controlsVisible && !castActive && !locked && 无覆盖层`（锁定只剩画面 + 锁键；覆盖层压在其上）。
11. **`toggleControls` 暂停不隐藏**：隐藏条件为 `controlsVisible && (isPlaying || castActive)`；不满足时单击保持可见（#80 §7 单击语义；`castActive` 按 #83 等价播放中）。
12. **「无覆盖层」** = `!showError && !allLinesFailed && !playbackEnded`（下文同名派生量同义）。

**观影增强修订（2026-12-22，地图 #126 / 收口票 #132，详见 `docs/specs/viewing-enhancements.md`）**

- §1.9 / §4 轻提示胶囊：除停止投屏两种文案外，增加 `ad_filter_applied_hint`「已过滤 %1$d 个广告分片」（2.5s）；停止投屏提示与广告过滤提示共用同一时刻唯一可见的槽位，新提示顶掉旧提示；覆盖层出现或投屏 Sheet 打开立即清空两者。
- §5.2 设置 Sheet：内容行从三行变四行，在自动下一集之后新增「广告过滤」开关行（`ad_filter_title` 15sp + `ad_filter_summary` 11.5sp + 右侧 M3 `Switch`）。
- §5.4 「更多」Popup：出现时在行序末尾追加「广告过滤」行（`filter_alt` 18dp 装饰图标 + `ad_filter_title`，`isSelected = adFilterEnabled`，开启时高亮 + 勾 + `selected` 语义），点击切换并关闭 Popup；不新增 `PlayerOverflow` 布尔。
- §5.6 投屏 Sheet：`CastUiState.mode` 改为可空、默认 `null`（两胶囊均不选中）；未选方式时点设备不投屏并提示 `cast_mode_unselected_hint`；开启广告过滤时直投说明追加 `cast_direct_no_filter_note`。
- §2.2 图标：新增矢量 `filter_alt`（`FilterAlt`，更多 Popup 广告过滤行，18dp 装饰 CD null）——矢量名 23 / 落位 25。
- §8 字符串：除原有新增 2 外，观影增强新增 5 个 key（`ad_filter_title`、`ad_filter_summary`、`ad_filter_applied_hint`、`cast_direct_no_filter_note`、`cast_mode_unselected_hint`）；元数据 6 个与测速 12 个属详情页，不列在本表。
- §10 测试：`CastLogicTest` / `CastControllerTest` 默认 `Direct` 断言改为 `null` 并补未选方式不投、直投提示、`adFilteredEvents`；`PlayerIconsTest` 断言 23 矢量 / 25 落位；`PlayerChromePolicyTest` 补提示显隐谓词。

**相邻集键修订（2026-12-29，票 #160）**

- §1.4 底栏左组：播放/暂停键两侧各增一枚**相邻集键** —— `[上一集] [播放/暂停] [下一集] [时间]`（取代原「左组 = 播放/暂停键 + 时间文本」）。时间文本改为按钮行唯一的弹性项（`weight(1f)` + 单行省略），窄屏先压缩它；按钮组永不压缩、永不消失。
- §1.4 / §0.2-2 溢出断点：底栏 `倍速` 与 `选集` **同进同出**，共用一个断点 `< 411`（取代原 `< 350` 迁倍速、`< 330` 再迁选集的两段式——只迁一项是零和：「更多」键自己也是 48dp）；顶栏 `< 300` / `< 270` 不变。相邻集键与全屏键同级，**永不迁出**（`PlayerOverflow` 仍 4 字段，不新增布尔）。
- §1.4 相邻集键可见性：**不随 `castActive` 隐藏**（与底栏播放键 `!castActive` 才存在不同，投屏中两键仍保留）；首集「上一集」、末集「下一集」**禁用置灰**（保留 48dp 占位，图标白 38%，`clickable(enabled = false)`），不隐藏，三键位置恒定。
- §2.2 图标：新增矢量 `skip_previous` / `skip_next`（底栏左，20dp，纯图标键）；表头与计数对齐为 **25 矢量 / 27 落位**，并补上原表缺失的 `filter_alt` 行。
- §4 派生量：新增「相邻集键」行。
- §5.4 「更多」Popup：行序不变；底栏两项同进同出。
- §8 字符串：新增 `player_prev_episode` / `player_next_episode`。
- §9.1 / §10：`PlayerUiState.hasPreviousEpisode`、`PlayerLogic.previousEpisode/nextEpisode`（越界原样返回）、`PlayerController.previousEpisode/nextEpisode`、`PlayerRoundIconButton(enabled)`；断点与测试断言同步。

## 1. 形态与布局数值

### 1.1 chrome 形态判定

| 形态 | 条件 | 系统栏 | 顶/底 scrim | 中央键 | 侧边锁键 |
|---|---|---|---|---|---|
| 内嵌竖屏 | `phase == Inline` | 显示 | 顶 140（中段带）/ 底 200 | 56dp | 无 |
| 横屏全屏 | `phase != Inline`（`Awaiting* / Fullscreen / Collapsing`） | 隐藏 | 顶 140 / 底 200 | 72dp | 有 |
| 锁定态 | `locked && phase == Fullscreen` | 随相位 | 无 chrome / 无 scrim | 无 | 仅唤出的锁键（2s） |

`chromeMode(phase)`：`Inline → InlinePortrait`；其余 → `FullscreenLandscape`。只有两种形态：竖屏内嵌与横屏全屏；`Collapsing` 不在组合中停留（同 handler 立即 `CollapseFinished`），其形态不影响渲染。

### 1.2 全局 token（播放页专用）

| token | 值 |
|---|---|
| 圆键视觉尺寸 | 34dp（图标 20dp）；锁键 34dp 圆角方 r8（图标 15dp）；浮层关闭键 34dp 圆键（18dp） |
| 命中共区 | 一律 ≥48×48dp（视觉 34dp 居中）；底栏借「行高 34 + 上下各 7 留白」吃满；**不得侵入进度条槽** |
| 顶栏 | 竖内边距 12dp、水平 4dp；标题 集名 15sp/700 + 线路名 11.5sp/白 72%，单行省略 |
| 底栏 | 按钮行高 34dp、水平内边距 10dp；进度槽 14dp + 槽/行间距 7dp |
| 进度条 | 空闲 3.5dp / scrub 5dp；圆角 = 轨道高/2；每段最小宽 = 轨道高；拇指 14dp 恒定；未播白 24% / 缓冲白 42% / 已播 `primary` |
| 常驻 2dp 条 | 高 2dp；轨道白 30%；进度 `primary` |
| 中央键 | 内嵌 56dp / 全屏 72dp；底黑 38% + 1dp 白 18% 描边；字形 = 直径 × 0.48；缓冲角标 20dp 偏移 (+6, −6)；播放中缓冲圈 32dp 白 |
| 顶 scrim | 高 140dp；内嵌「透明 → 20% 处黑 52% → 透明」中段带；全屏「黑 75% → 55% 黑 10% → 透明」 |
| 底 scrim | 高 200dp（竖屏全屏 360dp）；「透明 → 48% 黑 10% → 黑 90%」 |
| 侧边锁键 | 左侧中部，`start = 4dp`（+左右 cutout 安全区）；底 `0x45000000`；34dp 圆角方 r8 |
| 面板/卡片圆角 | 面板 28dp（Sheet 顶角 / 右侧栏左角）；Popup 20dp；分集格 14dp；空白容器圆底 40dp |
| 面板表面 | `surfaceContainerHigh` / `surfaceContainerHighest`；elevation 0（`tonalElevation = 0`、`shadowElevation = 0`） |
| 深色遮罩 | `0x99000000`（面板竖屏遮罩 / chip / 轻提示 / 手势 HUD）；`0xE6000000`（`SeekBubble`）；`0xB8000000` = 黑 72%（覆盖层） |
| 文字色 | 控制层一律白；次要文字白 72%；chip / 轻提示 / HUD 12sp 白 |

### 1.3 顶栏（所有 chrome 形态一致）

`返回(arrow_back, 34dp 圆键 / 20dp)` · `标题块(weight 1f)` · `投屏(cast 或 cast_connected，仅 state.canPlay 时存在)` · `设置(settings)` · 溢出时 `投屏 / 设置` 迁入「更多」。

- 标题集名空时用 `player_no_episode`；线路名 nil 时只显示集名。
- 顶栏内容带左右 cutout 安全区（见 §3.6）。
- 顶部按钮操作：返回 → 返回链（§3.10）；投屏 → 关闭其他浮层后 `castController.open()`（补 `dismissCastStopHint()`）；设置 → 关闭投屏/倍速/更多/选集，切换设置面板。

### 1.4 底栏

```
[进度条槽 14dp]
[上一集] [播放/暂停 34dp 圆键] [下一集] [12:34 / 45:00 tabular-nums]   ...右组...[倍速 chip][选集][更多?][全屏]
```

- 左组：**相邻集键**（`skip_previous` / `skip_next`，20dp，CD `player_prev_episode` / `player_next_episode`，48dp 命中区；**永不迁出**；**投屏中保留**）+ 播放/暂停键（20dp 图标，`play_arrow`/`pause`，`!castActive` 才存在，图标 200ms 透明度交叉切换）+ 时间文本（12sp、tabular-nums；投屏中保留本地位置）。
- **相邻集键可用性**：`hasPreviousEpisode` / `hasNextEpisode` 为假时**禁用置灰**（仍占 48dp 命中区，图标 `Color.White.copy(alpha = 0.38f)`，`clickable(enabled = false)`，contentDescription 保留），**不隐藏**；`hasPreviousEpisode` = 当前线路当前集下标 > 0。首末集位置不变，三键不横移。
- 右组常驻：**倍速 chip**（无图标，文字 `speedLabel` 如 `1X`，13sp/500，高 30dp、圆角 15dp、水平 padding 10dp、底白 16%、最小 48dp 触控，CD `player_speed` 格式化 `倍速 %1$s`）→ **选集/换源**（`playlist_play`，CD `player_episode_panel`）→ **全屏**（`fullscreen` / `fullscreen_exit`，CD `player_fullscreen_enter` / `player_fullscreen_exit`，**永不迁出**）。
- 溢出：「更多」（`more_vert`，CD `player_more`）**仅在有内容迁入时出现**。底栏 `倍速` 与 `选集` **同进同出**（共用断点 `< 411`，净省 48dp）；顶栏 `设置 → 投屏` 两段式不变。断点见 §0.2-2 与 §10 `resolveOverflow`。
- 时间文本是按钮行**唯一的弹性项**（`Modifier.weight(1f)` + 单行省略）：宽度不足时先压缩它，按钮组永不压缩、永不消失（避免 `Spacer(weight 1f)` 之外的全屏键被挤成 0 宽）。
- 进度条槽：自绘三段（§1.2）；槽内触摸由进度条自身接管（§6.4），槽高 14dp 是命中带，气泡向上溢出不改按钮行位置。

### 1.5 2dp 常驻条

控制层隐藏时贴底绘制（`shouldShowPersistentProgressBar`：`!controlsVisible && !castActive && !locked && 无覆盖层`）。进度用 `primary`；投屏中不画（#83 §4：本地位置冻结，画出来是撒谎）。

### 1.6 中央播放键与缓冲

- 显示条件（唯一真源）：`!isPlaying && !castActive && !locked && gestureHud == null && 无覆盖层`。内嵌 56dp / 全屏（含竖屏兜底）72dp。字形恒为 `play_arrow`（仅暂停时显示，**不需要 `pause` 字形**）；`contentDescription = player_play`。
- **v1 不做播放↔暂停形变图标**（200ms 透明度交叉切换）；若将来改回中央键常驻再议。
- 缓冲（`shouldShowBuffering(buffering, hasRenderedFirstFrame, locked, castActive, hasOverlay)`）：
  - 中央键可见 → 右上角 (+6, −6) 挂 20dp 白色不填充环形指示（圆环描边 2dp，白 25% 轨 + 白 100% 弧）；
  - 中央键不可见（播放中，或暂停但 HUD 占用等）→ 画面正中 32dp 白色 `CircularProgressIndicator`；
  - **首帧未渲染前不显示**：`hasRenderedFirstFrame` 由 `Player.Listener.onRenderedFirstFrame` 置 true，换集/换线/重试/重播/自动下一集（`resetPlaybackProgress`）清零。
  - 注意（实现票必测）：media3 的 `onRenderedFirstFrame` 语义是「自设置 surface 或 renderer 重新启用后的首帧」；换集换线重建解码器通常会再次回调，但实现票须手测确认换集后缓冲指示仍能出现；若不回调，退化方案 = 只在本次播放页首次加载时门控（首帧前不显示），换集后不门控。缓冲不延长自动隐藏计时。

### 1.7 侧边锁键

- 仅 `phase == Fullscreen`（横屏全屏）存在；`Inline` 不提供锁定。
- 未锁：随 chrome 显隐（200ms 淡入淡出）；点按 → 锁定。
- 已锁：随「唤出」显示 **2s 后自动隐去**（不常驻）；图标换 `lock`；CD `player_unlock`（未锁 CD `player_lock`）。

### 1.8 投屏状态 chip

四行卡片（`PlayerScreen.kt:1547-1640`）整体删除，替换为单行 chip：

```
[6dp 主色点] 正在投屏到 客厅电视  [直投] [×]
```

- 落位：顶栏正下方，`top = 顶栏底 + 8dp`，`start = 16dp`，左对齐；四种 chrome 形态同一套；顶 inset 规则同顶栏（`Inline` 状态栏 inset / 全屏 cutout）。
- 形态：高 28dp、圆角 50、内边距水平 10dp、元素间距 6dp、底 `0x99000000`、无描边无 elevation、`maxWidth = 屏宽 − 32dp − 尾键宽`。
- 内容：指示点 6dp `primary`；文案 `cast_status`（12sp/500 白、单行省略）；方式徽标 `cast_mode_direct`/`cast_mode_relay`（10sp/700、`primaryContainer`/`onPrimaryContainer`、圆角 50、内边距 6×2dp、`contentDescription = null`）；尾键 24dp 圆键 `close` 16dp 白（命中区 48dp，CD 复用 `cast_stop`，不进文案区）。
- 交互：整条点击默认 `castController.open()`；`needsRecast` 时徽标文案换 `cast_recast`、徽标底换 `primary`/`onPrimary`、整条点击 = `castController.castTo(active.device)` 直接重投（不开 Sheet）。尾键 → `castController.stop()`。
- 显隐（`shouldShowCastChip`）：`castConnected && !locked && !castSheetVisible && 无覆盖层`，且**随 chrome 4s 同显隐**（控制层隐藏即隐、唤出即出）。设置/选集/倍速/更多浮层与横屏右侧栏展开时保留；缓冲保留。

### 1.9 轻提示胶囊（原 `CastStopHintPill`）

- 落位：顶部居中，`top = 顶栏底 + 12dp`，`start/end = 16dp`。
- 形态：底 `0x99000000`、圆角 50、12sp 白、水平 16dp / 垂直 8dp；**不可点、不可关**。
- 时长：3_000ms；淡入 200ms / 淡出 300ms；减少动画 0ms。
- 文案：`cast_stopped_resumed` / `cast_stopped_can_resume`；观影增强修订追加 `ad_filter_applied_hint`「已过滤 %1$d 个广告分片」（2_500ms）。不区分主动停止与连接断开（有意简化）。
- 清空：覆盖层出现立即清空；`castController.open()` 调用点补 `dismissCastStopHint()`；`castStopHint` 三态与 `adFilterHint: Int?` 归 `PlayerUiState`；两者共用同一时刻唯一可见槽位，新提示顶掉旧提示（观影增强修订）；锁定时不显示。

### 1.10 手势 HUD

- **`SeekBubble`（唯一时间气泡组件，进度条拖拽与整屏手势 seek 共用）**：底 `0xE6000000`、圆角 12dp、内边距 6×10dp；主行目标时间（14sp/700/tabular-nums 白）；次行 ±差值（11sp `primary`，差值为 0 隐藏；符号代码拼，**不显示总时长**）。
  - 进度条拖拽：气泡贴拇指中心、夹在轨道内、**只向上溢出**；松手即消。
  - 手势 seek：气泡挂在画面中央；松手后停留 **600ms**（`GESTURE_HUD_LINGER_MILLIS`）再消失。
- **亮度 / 音量胶囊**：居中、底 `0x99000000`、圆角 50、12sp 白、水平 16dp / 垂直 8dp、无图标；文案 `player_gesture_brightness` / `player_gesture_volume`；淡入 200ms / 淡出 300ms；松手停留 600ms。
- HUD 可见（含 600ms 停留）期间中央播放键暂隐（200ms 淡入淡出）。

### 1.11 动效与减少动画

| 对象 | 时长 |
|---|---|
| scrim + 顶/底栏容器 + 投屏状态 chip | 淡入 300ms / 淡出 300ms |
| 控件（顶/底栏按钮、中央键、锁键、轻提示、HUD、覆盖层内含） | 淡入 200ms / 淡出 300ms（或 200ms，见各节） |
| 播放↔暂停底栏图标 | 200ms 透明度交叉切换 |
| 浮层进出 | 沿用 `TakanashiTokens.PANEL_OPEN_DURATION_MS`（250ms）/ `PANEL_CLOSE_DURATION_MS`（200ms） |
| 减少动画 | 读 `LocalReduceMotion`（`ui/theme/Theme.kt` 已有）：为 true 时以上全部 0ms 直接切换；删除 BiliPai 的 continuity 曲线名，用标准 `tween` + 默认 easing |

## 2. 图标与依赖

### 2.1 依赖坐标与许可

- 库：`com.composables:icons-material-symbols-rounded-filled-cmp:2.2.1`（Maven Central，2025-12-18 发布；库 MIT + Material Symbols 图标 Apache-2.0）。**锁版本 2.2.1**。
- `gradle/libs.versions.toml`：`[versions] materialSymbols = "2.2.1"`；`[libraries] icons-material-symbols-rounded-filled-cmp = { group = "com.composables", name = "icons-material-symbols-rounded-filled-cmp", version.ref = "materialSymbols" }`。`app/build.gradle.kts` 加 `implementation(libs.icons.material.symbols.rounded.filled.cmp)`。
- 实测 POM 传递依赖差异（实现票注意）：
  - `-cmp` → `com.composables:icons-material-symbols-cmp:2.2.1` + `org.jetbrains.compose.foundation:foundation:1.9.3`（Compose Multiplatform 坐标）+ `kotlin-stdlib:2.2.21`；
  - `-android` → `androidx.compose.foundation:foundation:1.9.3` + `kotlin-stdlib:2.2.21`（无 CMP 坐标，XML 矢量 `R.drawable.*`）。
  - 决策：先用 `-cmp`；若与 `composeBom 2026.02.01` 出现坐标冲突或 debug 构建明显变慢，**平换** `com.composables:icons-material-symbols-rounded-filled-android:2.2.1`（用法改 `painterResource(R.drawable.*)`）。因所有业务只经 `PlayerIcons.kt` 引用，切换只改一个文件。
- 不引入 `material-icons-extended`，不自建本地图标模块，不抄 BiliPai 的 296+309 图标方案。
- 25 个矢量名已在 `2.2.1` 源码包逐一核对存在，CMP 属性名列于 §2.2（`MaterialSymbols.RoundedFilled.<Name>`，如 `Arrow_back`、`Brightness_6`、`Playlist_play`、`Volume_off`、`Cast_connected`、`Speed`、`More_vert`、`Fullscreen_exit`、`Lock_open`）。

### 2.2 图标落位表（27 落位 / 25 个矢量名）

| # | 位置 | 槽位 | 图标（`MaterialSymbols.RoundedFilled.*`） | 尺寸 | contentDescription |
|---|---|---|---|---|---|
| 1 | 顶栏 | 返回（退出播放页） | `arrow_back` → `Arrow_back` | 20dp | `player_back` |
| 2 | 顶栏 | 投屏（未投屏） | `cast` → `Cast` | 20dp | `cast_title` |
| 3 | 顶栏 | 投屏（投屏中） | `cast_connected` → `Cast_connected` | 20dp | `cast_status`（无线程名用 `cast_title`） |
| 4 | 顶栏 | 设置 | `settings` → `Settings` | 20dp | `player_settings_title` |
| 5 | 底栏左 | 上一集（相邻集键） | `skip_previous` → `Skip_previous` | 20dp | `player_prev_episode`（新增） |
| 6 | 底栏左 | 播放 / 暂停 | `play_arrow` / `pause` → `Play_arrow` / `Pause` | 20dp | `player_play` / `player_pause` |
| 7 | 底栏左 | 下一集（相邻集键） | `skip_next` → `Skip_next` | 20dp | `player_next_episode`（新增） |
| 8 | 底栏右 | 选集 / 换源 | `playlist_play` → `Playlist_play` | 20dp | `player_episode_panel` |
| 9 | 底栏右 | 更多（溢出） | `more_vert` → `More_vert` | 20dp | `player_more`（新增） |
| 10 | 底栏右 | 全屏 / 退出全屏 | `fullscreen` / `fullscreen_exit` → `Fullscreen` / `Fullscreen_exit` | 20dp | `player_fullscreen_enter` / `player_fullscreen_exit` |
| 11 | 侧边 | 锁定 / 解锁 | `lock_open` / `lock` → `Lock_open` / `Lock` | 15dp | `player_lock` / `player_unlock` |
| 12 | 中央 | 中央播放键 | `play_arrow` → `Play_arrow` | 0.48 × 直径 | `player_play` |
| 13 | 浮层 | 关闭（全部 Sheet / 侧栏标题行） | `close` → `Close` | 18dp | `player_panel_close`（投屏 Sheet 用 `cast_close`） |
| 14 | 设置 | 音量滑杆前缀 | `volume_up` / `volume_off` → `Volume_up` / `Volume_off` | 18dp | 装饰（`null`），滑杆语义用 `player_volume` |
| 15 | 设置 | 亮度滑杆前缀 | `brightness_6` → `Brightness_6` | 18dp | 装饰（`null`），滑杆语义用 `player_brightness` |
| 16 | 更多 Popup | 倍速项 | `speed` → `Speed` | 18dp | 装饰（`null`） |
| 17 | 更多 Popup | 选集项 | `playlist_play` → `Playlist_play` | 18dp | 装饰（`null`） |
| 18 | 更多 Popup | 投屏项 | `cast` → `Cast` | 18dp | 装饰（`null`） |
| 19 | 更多 Popup | 设置项 | `settings` → `Settings` | 18dp | 装饰（`null`） |
| 20 | 更多 Popup | 广告过滤项 | `filter_alt` → `Filter_alt` | 18dp | 装饰（`null`） |
| 21 | 倍速 Popup | 选中项勾 | `check` → `Check` | 18dp | 装饰（`null`，选中态由 `selected` 语义承担） |
| 22 | 投屏 Sheet | 设备行 | `tv` → `Tv` | 20dp | 装饰（`null`） |
| 23 | 覆盖层 | 错误徽标（圆形 `errorContainer` 底 40dp） | `error` → `Error` | 26dp | 装饰（`null`） |
| 24 | 覆盖层 | 重试按钮（重试并切换线路 / 重试当前集） | `refresh` → `Refresh` | 18dp | 装饰（`null`） |
| 25 | 覆盖层 | 重播按钮 | `replay` → `Replay` | 18dp | 装饰（`null`） |
| 26 | 覆盖层 | 结束徽标（圆形 `primaryContainer` 底 40dp） | `replay` → `Replay` | 26dp | 装饰（`null`） |
| 27 | 投屏状态 chip | 停止键 | `close` → `Close` | 16dp | `cast_stop` |

（注：去重后矢量名 25 个，多行复用同一矢量：`play_arrow` / `pause` / `playlist_play` / `cast` / `settings` / `close` / `refresh` / `replay` / `lock` / `lock_open` / `fullscreen` / `fullscreen_exit` / `volume_up` / `volume_off`。纯文字槽位（时间文本、倍速 chip）不带图标，规格见 §1.4。相邻集键修订补齐了原表缺失的 `filter_alt` 行，并新增 `skip_previous` / `skip_next`。）

**使用规则**

- 纯图标键**必须**有 `contentDescription`；带文字的按钮/行内装饰图标一律 `null`（读屏读文字，不重复读图标）。
- 中央键永远只画 `play_arrow`；锁键两态 `lock_open`/`lock`；投屏两态 `cast`/`cast_connected`；全屏两态 `fullscreen`/`fullscreen_exit`。
- 唯一出口：`ui/player/PlayerIcons.kt`（提供 `@Composable fun PlayerIcon(kind, size, tint, contentDescription)` 与枚举/常量表），业务文件不直接 import 库类型。
- 图标尺寸与 #79 一致：顶/底栏 20dp、锁键 15dp、浮层项 18dp、设备行 20dp、覆盖层徽标 26dp、按钮 18dp。

## 3. 全屏 / 方向 / 锁定 / 自动隐藏状态机

### 3.1 状态形状与落点

- **删除** `PlayerUiState.isFullscreen`（`PlayerLogic.kt:52`）、`PlayerLogic.toggleFullscreen`（`:410`）、`PlayerController.toggleFullscreen`（`:447`）、顶栏/底栏旋转按钮（`PlayerScreen.kt:584-590,906-913`）及其字符串。
- **新增纯逻辑** `ui/player/PlayerPresentationLogic.kt`（JVM 可单测，不依赖 Android/Compose）：

```kotlin
enum class PlayerPhase { Inline, AwaitingLandscape, Fullscreen, AwaitingPortrait, Collapsing }
enum class OrientationRequest { None, Landscape, Portrait }
enum class ChromeMode { InlinePortrait, FullscreenLandscape }
enum class BackAction { CloseCastSheet, CloseFloatingPanel, CloseEpisodePanel, ShowUnlockHint, ExitFullscreen, LeaveScreen }

sealed interface PlayerPresentationEvent {
    data object Toggle : PlayerPresentationEvent
    data object ExitFullscreen : PlayerPresentationEvent
    data object CollapseFinished : PlayerPresentationEvent
    data class OrientationChanged(val isLandscape: Boolean) : PlayerPresentationEvent
}

data class PresentationDecision(val phase: PlayerPhase, val request: OrientationRequest)

fun reduce(phase: PlayerPhase, event: PlayerPresentationEvent): PresentationDecision
fun barsHidden(phase: PlayerPhase): Boolean            // phase != Inline
fun chromeMode(phase: PlayerPhase): ChromeMode
fun resolveBackAction(locked: Boolean, castSheetVisible: Boolean, floatingPanelVisible: Boolean,
                      episodePanelVisible: Boolean, phase: PlayerPhase): BackAction
```

- `PlayerUiState` 新增 `phase: PlayerPhase = Inline`；不设 `manualPortraitHold`。旧 `isUprightPortrait` / `UPRIGHT_SNAP_DEGREES` 与 500ms 防抖一并删除。
- `Collapsing` **没有折叠动画**：收到 `OrientationChanged(false)` 后在同一 handler 内立即补发 `CollapseFinished`，两跳落到 `Inline`。Takanashi 不做内嵌↔全屏过渡动画，`Collapsing` 只表示「已请求竖屏、等配置到达」。

### 3.2 不变式

- **配置横屏 ⇔ `Fullscreen`；配置竖屏 ⇔ `Inline`。** `Awaiting*` 只是「已请求、配置还没到」的过渡，不新增真源。进页请求竖屏后，手机单窗口下该等价关系恒成立。
- **只有全屏键能把画面变成横屏**：`Inline → AwaitingLandscape` 是唯一进入全屏的入口；`Inline` 下收到 `OrientationChanged(true)`（进页首帧/系统过渡帧）保持 `Inline`，不自动进全屏。
- 相位**只**被三类事件改变：全屏键、返回键、配置方向变化。**设备旋转不自动进/出全屏**。
- **换集 / 换线 / 重试 / 面板与浮层展开 / 投屏开始或停止 / 错误覆盖层 / 播放结束覆盖层都不改变相位**，也不自动退全屏、不自动锁定。
- 不再有应用传感器监听、回正自动退出与 hold；不处理多窗口/分屏/平板。

### 3.3 转移表（定稿）

| 当前相位 ↓ / 事件 → | `Toggle` | `ExitFullscreen` | `CollapseFinished` | `OrientationChanged(true)` | `OrientationChanged(false)` |
|---|---|---|---|---|---|
| `Inline` | `AwaitingLandscape` / Landscape | **`Inline` / None（原地幂等）** | `Inline` / None | **`Inline` / None** | `Inline` / None |
| `AwaitingLandscape` | `AwaitingPortrait` / Portrait | `AwaitingPortrait` / Portrait | `AwaitingLandscape` / None | `Fullscreen` / None | `Collapsing` / None |
| `Fullscreen` | `AwaitingPortrait` / Portrait | `AwaitingPortrait` / Portrait | `Fullscreen` / None | `Fullscreen` / None | `Collapsing` / None |
| `AwaitingPortrait` | `AwaitingPortrait` / Portrait（不抖动） | `AwaitingPortrait` / Portrait | `AwaitingPortrait` / None | `AwaitingPortrait` / None | `Collapsing` / None |
| `Collapsing` | `AwaitingLandscape` / Landscape（可立刻重进） | `Collapsing` / None（幂等） | `Inline` / None | `Fullscreen` / None | `Collapsing` / None |

**事件触发点**

- `Toggle` ← 全屏键（唯一入口）：`Inline → AwaitingLandscape` 请求 `Landscape`；`Fullscreen → AwaitingPortrait` 请求 `Portrait`。
- `ExitFullscreen` ← 返回键/手势返回走到「退出全屏」一级（§3.10）：`Fullscreen → AwaitingPortrait` 请求 `Portrait`；`Inline` 原地幂等。
- `OrientationChanged` ← `LocalConfiguration.orientation` 变化；**进页首个组合帧也发一次**，仅用于确认等待中的方向，不主动进全屏（`Inline` 下恒保持 `Inline`）。
- `CollapseFinished` ← 收到 `OrientationChanged(false)` 后同 handler 补发。
- **进页初始方向**：`phase = Inline`；进入播放页即请求 `SCREEN_ORIENTATION_PORTRAIT`——**竖屏进页停在 `Inline`，横屏进页也请求竖屏并停在 `Inline`**（只有点全屏键才进横屏）；系统栏可见，改掉今天默认沉浸。进页首帧的 `OrientationChanged` 仅用于确认等待中的方向（`Inline` 下恒保持 `Inline`）。

### 3.4 方向请求

- `PresentationDecision.request` → `requestedOrientation` 映射（Screen 层执行）：`Landscape → SCREEN_ORIENTATION_SENSOR_LANDSCAPE`；`Portrait → SCREEN_ORIENTATION_PORTRAIT`；`None → 不动`。
- **进页**：进入播放页即请求 `PORTRAIT`（`Inline` 竖屏内嵌）。
- **进入全屏**：点全屏键请求 `SENSOR_LANDSCAPE`，系统按方向传感器在 **横屏正向** / **横屏反向** 间翻转，不读系统自动旋转开关。
- **退出全屏**：点全屏键或返回键请求 `PORTRAIT`，并保持竖屏直到离开播放页或再次点全屏键；不再有传感器回正释放，也不恢复系统自动旋转。
- **离开播放页**：`requestedOrientation = UNSPECIFIED`（沿用现有 `DisposableEffect`，`PlayerScreen.kt:225-230`）。
- **已知副作用**：横握手机点退出全屏，屏幕先锁竖屏（画面侧躺）直到转回竖屏或离开播放页——有意保留，换取退出全屏后不被系统姿态抢回横屏。
- **不处理多窗口/分屏/平板**：不检测 `isInMultiWindowMode`，不做跳过请求或兜底呈现；Android 16+ 大屏忽略方向请求的情况不在适配范围。

### 3.5 横屏正向 / 横屏反向（系统传感器规则）

- 全屏态下由系统 `SCREEN_ORIENTATION_SENSOR_LANDSCAPE` 负责两种横屏朝向的翻转；应用不注册 `OrientationEventListener`、不自建夹角判定、不设防抖。
- 无「回正自动退出」，无「回正自动退出」设置项；不读系统自动旋转开关（方向由 app 自己请求）。

### 3.6 系统栏与 cutout 安全区

- 全屏：状态栏 + 导航栏全隐，`BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`（沿用 `WindowInsetsControllerCompat` 写法，`PlayerScreen.kt:188-206`）。
- `Inline`：两栏都显（显式 `show`，改掉今天只按全局偏好隐状态栏）。
- 浮层 / Sheet 展开**不恢复**系统栏。
- 刘海：横屏全屏左右各取 `max(left, right)` cutout 对称避让；内嵌用常规状态栏 inset（在 `Inline` 系统栏可见，不用 cutout 替代）。

### 3.7 多窗口 / 大屏

- **不做适配**：不检测 `Activity.isInMultiWindowMode`，不提供竖屏全屏兜底；多窗口/分屏/平板不在本规格范围，系统行为如何即如何，不加分支。
- 不引入宽度阈值或大屏判定。

### 3.8 自动隐藏

- 基准超时 **4s**（`CONTROLS_AUTO_HIDE_MILLIS` 3_500L → 4_000L，`PlayerScreen.kt:1782`）。任何触摸、状态变化都重置计时。
- 谓词（`ui/player/PlayerPresentationLogic.kt`，纯函数可测）：

```kotlin
data class AutoHideInputs(
    val controlsVisible: Boolean,
    val isPlaying: Boolean,
    val castActive: Boolean,
    val locked: Boolean,
    val scrubbing: Boolean,          // seekingPositionMs != null
    val gestureHudVisible: Boolean,  // gestureHud != null（含 600ms 停留）
    val anyPanelOpen: Boolean,       // 设置/选集/倍速/更多/投屏 Sheet
    val focused: Boolean,
    val touchExploration: Boolean,
    val windowFocused: Boolean,
    val resumed: Boolean,
    val overlayVisible: Boolean,     // showError || allLinesFailed || playbackEnded
)
fun shouldAutoHide(inputs: AutoHideInputs): Boolean
```

| 条件 | 是否隐藏 |
|---|---|
| 播放中或投屏中（`isPlaying \|\| castActive`） | 是（到点隐藏） |
| 暂停且未投屏 | 否 |
| 拖动进度 / scrub / 拖动手势进行中（`seekingPositionMs != null`） | 否 |
| 手势 HUD 可见（含松手 600ms 停留） | 否 |
| 任一浮层/面板打开（设置、倍速、更多、选集换源、投屏 Sheet） | 否 |
| 控件获焦（`focusGroup` + `onFocusChanged`） | 否 |
| 读屏开启 / 触摸探索开启 | 否 |
| 窗口失焦或 Activity 低于 `RESUMED` | 否 |
| 错误 / 全部线路失败 / 播放结束覆盖层 | 否（永不自动隐藏） |
| 缓冲中 | **是**（照常 4s；缓冲不延长） |
| 锁定态 | 不适用（走锁键 2s） |

- 到点后二次确认（同 BiliPai `canHide`）：`focused/touchExploration/windowFocused/resumed` 任一不满足则不隐藏。
- 无障碍：`AccessibilityManager.calculateRecommendedTimeoutMillis(4000, containsIcons = true, containsText = true, containsControls = true).coerceAtLeast(4000)`。
- 动画：淡入 200ms / 淡出 300ms；减少动画（`LocalReduceMotion`）0ms。
- **单击语义**：控制层隐藏时单击 = 显示；显示时单击 = 隐藏，**仅当 `isPlaying || castActive`**；暂停时不隐藏。单击不触发播放/暂停。

### 3.9 锁定态

- **入口**：仅 `Fullscreen` 显示侧边锁键；`Inline` 不提供。
- **锁定后**：顶/底栏、中央键、全部浮层/弹层、手势全部禁用或隐藏；只剩画面 + 锁键。
- **锁键显隐**：随唤出显示，**2s 无操作自动隐去**；锁定时单击画面 = 唤出锁键（2s），不是唤出 chrome。
- **解锁**：点锁键即解锁，chrome 恢复可见并重新计 4s。
- **返回键**：唤出锁键 + 无障碍友好提示（Snackbar/Toast 形态），**不退出全屏、不离开页面**。
- **自动解锁**：`showError` / `allLinesFailed` / `playbackEnded` 任一出现 → 自动解锁并显示对应覆盖层（否则用户被锁在黑屏里无法恢复）。
- **保持锁定**：换集、换线、重试。**清锁**：退出全屏（`phase` 离开 `Fullscreen`）、离开播放页。
- 投屏状态 chip 与轻提示胶囊锁定时隐藏；2dp 常驻条不绘制（§1.5）。

### 3.10 返回链（唯一顺序）

`resolveBackAction`：

1. 投屏 Sheet 展开 → `CloseCastSheet`
2. 设置 / 倍速 / 更多 浮层展开 → `CloseFloatingPanel`
3. 选集换源面板展开 → `CloseEpisodePanel`
4. 锁定态 → `ShowUnlockHint`（**到此为止**，不穿透）
5. `phase != Inline` → `ExitFullscreen`（`reduce(ExitFullscreen)` → 请求竖屏）
6. 其余 → `LeaveScreen`

系统返回与手势返回同一条链；`BackHandler` 统一接管。**v1 不开预测性返回**（manifest 无 `enableOnBackInvokedCallback`），全屏时返回手势按「退出全屏」处理，不做自定义返回动画。

## 4. 派生量（唯一真源）

| 派生量 | 规则 | 落点 |
|---|---|---|
| 系统栏 | `phase == Inline` 显示；其余隐藏 | `barsHidden(phase)` |
| chrome 形态 | §1.1 `chromeMode` | `PlayerPresentationLogic` |
| 顶栏 | chrome 可见（未锁、无覆盖层）即显示 | Screen |
| 底栏 | 同上；底栏播放键 **`!castActive`**；时间文本始终在 | Screen |
| 相邻集键 | 底栏左组；`hasPreviousEpisode` / `hasNextEpisode` 为假时禁用置灰（不隐藏）；**不随 `castActive` 隐藏**；永不迁出 | `PlayerUiState.hasPreviousEpisode` / `hasNextEpisode` |
| 中央播放键 | `!isPlaying && !castActive && !locked && gestureHud == null && 无覆盖层` | `shouldShowCentralPlayKey` |
| 锁定入口 | `phase == Fullscreen`（横屏全屏） | `phase == PlayerPhase.Fullscreen` |
| 2dp 常驻条 | `!controlsVisible && !castActive && !locked && 无覆盖层` | `shouldShowPersistentProgressBar` |
| 投屏状态 chip | `castConnected && !locked && !castSheetVisible && 无覆盖层`，且随 chrome 显隐 | `shouldShowCastChip` |
| 轻提示胶囊 | 有任一提示（`castStopHint != None` 或 `adFilterHint != null`）&& `!locked` && 无覆盖层 | `shouldShowCastStopHint`（观影增强修订扩展） |
| 缓冲指示 | `buffering && hasRenderedFirstFrame && !locked && !castActive && 无覆盖层` | `shouldShowBuffering` |
| 手势 HUD | `gestureHud != null`（与任何浮层互斥） | Screen 本地状态 |
| 自动隐藏 | `shouldAutoHide(AutoHideInputs)` | `shouldAutoHide` |
| 手势层挂载 | `PlayerGestureLogic.gesturesAllowed(state)`（含 `!castActive`）且 `gestureHud == null` 时无任何浮层（设置/倍速/更多/选集/投屏 Sheet） | Screen |

## 5. 浮层与覆盖层

### 5.1 统一外壳 `PlayerPanelScaffold`

设置 / 选集换源 / 投屏三件套共用一套外壳（自建 composable，不用 `ModalBottomSheet`）：

| 项 | 竖屏内嵌 | 横屏全屏 |
|---|---|---|
| 形态 | 底部 Sheet，顶圆角 28dp，拖把 32×4dp | 右侧栏，宽 `min(屏宽/2, 360dp)`，左圆角 28dp，满高 |
| 高度/宽度 | 高 ≤70%（`resolvePanelMaxHeightDp`），宽 ≤400dp（`resolvePanelWidthDp`），内容超出内部滚动 | 满高；宽同上 |
| 遮罩 | `0x99000000` 全屏遮罩，点遮罩关闭 | **不遮罩**，点画面关闭 |
| 底栏让位 | — | 底栏右 inset += 栏宽（≈360dp），避免盖住按钮；chip 不动 |
| 标题行 | 标题 15sp/600 + 右侧 `close` 34dp 圆键（18dp 图标），行高 44dp | 同 |
| 表面 | `surfaceContainerHigh` / `surfaceContainerHighest`，elevation 0，内 padding 16dp | 同 |
| 进出动画 | 250ms / 200ms（减少动画 0ms） | 同 |

- 面板展开期间：控制层保持可见、自动隐藏计时暂停、手势层卸载并清 HUD、系统栏不恢复。
- `anyPanelOpen`、`floatingPanelVisible` 等布尔由 Screen 汇总给 `AutoHideInputs` 与返回链。
- 关闭键 CD：设置/选集用 `player_panel_close`（关闭）；投屏 Sheet 用 `cast_close`（收起）。
- 三个现有私有 composable（`SettingsPanel` `:977`、`EpisodeLinePanel` `:1147`、`CastPanel` `:1331`）保留内容体，外壳改由 `PlayerPanelScaffold` 承载并移到 `PlayerPanels.kt`。

### 5.2 设置 Sheet

标题 `player_settings_title`（播放设置）。内容四行（观影增强修订：原三行 + 广告过滤），顺序固定，行间距 12dp：

| 行 | 结构 | 行为 |
|---|---|---|
| 音量 | `volume_up`/`volume_off` 18dp + M3 `Slider`（0..1） | 写 `PlayerUiState.volume`；生效到 `player.volume` |
| 亮度 | `brightness_6` 18dp + M3 `Slider`（`MIN_BRIGHTNESS`..1） | 写 `PlayerUiState.brightness`（NaN → 非 NaN）；生效到 `window.attributes.screenBrightness`，离开页面恢复原值（`PlayerScreen.kt:246-261`） |
| 自动下一集 | 左侧两行文字 `player_auto_next` 15sp + `player_auto_next_hint` 11.5sp/白 72%；右侧 M3 `Switch` | 立即落盘 `autoNextEpisode` |
| 广告过滤（观影增强修订） | 左侧两行文字 `ad_filter_title` 15sp + `ad_filter_summary` 11.5sp/白 72%；右侧 M3 `Switch` | 写 `AdFilterPreference` 并落盘 `adFilterEnabled`；本机播放中切换立即重载并恢复位置 |

- 滑杆用 **M3 原生 `Slider`**，不自绘细轨。
- **没有倍速记忆区块**（倍速只有底栏 chip 一个入口）。
- 状态归属：`volume` / `brightness` 从 `PlayerScreen` 的局部 `mutableFloatStateOf` 上提到 `PlayerUiState`，成为手势 HUD 与滑杆唯一真源；Android 副作用（`player.volume`、`screenBrightness` 写入与恢复）仍在 Screen 层。`brightness = Float.NaN` 表示「未手动调过、跟随系统」；`effectiveBrightness(brightness, originalBrightness) = if (brightness.isNaN()) initialBrightness(originalBrightness) else brightness`（放 `PlayerGestureLogic`）。

### 5.3 倍速 Popup

- 锚定底栏倍速 chip 的 `Popup`：锚点上方右对齐；放不下翻下方；四周 4dp 视口边距；宽 132–280dp。
- **无标题行**；7 项，项高 44dp、水平 padding 12dp、左文字 `speedLabel` 裸值（`0.5X`/`0.75X`/`1X`/`1.25X`/`1.5X`/`1.75X`/`2X`，13sp）+ 右 `check` 18dp（选中行）；选中行 `primaryContainer` 底 + `onPrimaryContainer` 字，其余 `onSurface`；选中行 `selected` 语义，`check` 图标 CD `null`。
- 点任一项：`controller.setSpeed(speed)` → 立即生效 + 落盘 `playerSpeed` + 关 Popup（「选了就记住」）。**7 档全留**（`UserData.PLAYER_SPEED_OPTIONS` 原样）。

### 5.4 「更多」Popup

- 与倍速 Popup 同一几何规则（锚点上方右对齐 / 翻下方 / 4dp / 132–280dp）；行 = 18dp 图标 + 文字 13sp + 可选选中勾；项高 44dp。
- 行序固定：`倍速（倍速 1X）` → `选集/换源` → `投屏` → `设置`；只列**实际迁入**的项。行点击关闭 Popup 并执行对应入口（同底栏/顶栏对应按钮）。底栏两项**同进同出**（Popup 里要么两行都在，要么都不在）；相邻集键不进「更多」。
- 观影增强修订：Popup 出现时在行序末尾追加「广告过滤」行（`filter_alt` 18dp 装饰图标 + `ad_filter_title`，`isSelected = adFilterEnabled`，开启时 `primaryContainer` 高亮 + `check` 勾 + `selected` 语义），点击切换开关并关闭 Popup；不新增 `PlayerOverflow` 布尔。
- 「更多」按钮仅 `resolveOverflow(screenWidthDp).moreVisible` 时出现。

### 5.5 选集 / 换源面板

- 合并为一个面板，标题 `player_panel_title`（线路与选集）。
- **线路胶囊行**：横向滚动、间距 8dp；胶囊 = 水平 14dp / 垂直 8dp padding、圆角 50、`labelLarge`；选中 `primary`/`onPrimary` + Bold，其余白 12% 底。**禁用条件只有「该线路无可播集」**（`episodes.isEmpty()`）；已失败线路不禁用。
- **分集格**：4 列 `LazyVerticalGrid`、格高 44dp、圆角 14dp、间距 8dp；选中 `primary`/`onPrimary` + Bold，其余白 12%；集名 `labelLarge` 单行省略居中；**不加任何角标**。
- **打开时滚动落位**：`scrollToItem(当前集所在行)`，**无动画**、不居中。
- 空线路：`player_panel_no_episodes`。
- **换集 / 换线一律从头播**：两者 `resetPlaybackProgress()`。换线目标集：同名集优先，找不到退回第 0 集（`PlayerLogic.selectLine` 现状）。
- 横屏全屏改右侧栏（§5.1）；打开时底栏右 inset 让位。

### 5.6 投屏 Sheet

- **单层**，不分「设备列表」与「投屏中」两级。标题 `cast_sheet_title`（选择投屏设备）+ `cast_close`。**标题在投屏中不变**。
- 投屏中：顶部多一行状态——`cast_status` + 方式徽标 `cast_mode_*`；底部动作区 `cast_recast`（`filled`，仅 `needsRecast` 时出现）+ `cast_stop`（`tonal`）；设备列表照常可直接点换目标。不再显示 `cast_stale_hint` 文案（已删）。
- 未投屏：方式胶囊行（`cast_mode_title` + `FilterChip` `cast_mode_direct`/`cast_mode_relay`）→ 方式说明（`cast_direct_note` / `cast_relay_note`）→ 设备行（`tv` 20dp + 名称 + IP）。观影增强修订：`CastUiState.mode` 可空、默认 `null`，两胶囊均不选中；未选方式时说明区显示 `cast_mode_unselected_hint`，点设备不发起投屏并提示；开启广告过滤时直投说明追加 `cast_direct_no_filter_note`。
- 三态：搜索中 `cast_discovering`（spinner）；无设备 `cast_no_devices_title` + `_hint` + `cast_retry_discovery`；失败 banner `cast_failed_hint` / `cast_relay_unavailable_hint`。
- 中转中追加 `cast_relay_active_note`。
- 顶栏 cast 键在投屏中换 `cast_connected`（§2.2 #3）；Sheet 展开时 chip 隐藏（§1.8）。

### 5.7 三态覆盖层（错误 / 全部线路失败 / 播放结束）

**统一形态**：黑 72%（`0xB8000000`）全屏遮罩 + 居中卡片（圆角 28dp、`surfaceContainerHigh`、elevation 0、内 padding 20dp、行间距 12dp、宽 `min(屏宽 − 48dp, 320dp)`），替换现状三套容器。覆盖层出现时清空 HUD、清空轻提示胶囊、自动隐藏不启动、锁定态自动解锁。

| 态 | 徽标 | 标题 / 说明 | 动作（顺序固定） |
|---|---|---|---|
| 单线路播放失败 | `error` 26dp（`errorContainer` 圆底 40dp） | `player_error_title` / `player_error_hint` | 重试并切换线路（`filled` + `refresh` 18dp，`player_retry_switch_line`）、重试当前集（`tonal` + `refresh`，**`player_retry_current` 新增**）、返回（`text`，`player_back`） |
| 全部线路失败 | `error` 26dp（同上） | `player_all_lines_failed_title` / `_hint` | 返回（`filled`，唯一动作，`player_back`） |
| 播放结束 | `replay` 26dp（`primaryContainer` 圆底 40dp） | `player_ended_title` 或 `player_ended_last_title`；hint 三态：最后一集 `player_ended_last_hint` / 自动下一集关闭 `player_ended_auto_next_off_hint` / 其余 `player_ended_hint`（`resolveEndedCopy`） | 重播（`filled` + `replay` 18dp，`player_replay`）、返回（`tonal`，`player_back`） |

- 结束覆盖层触发条件不变：`autoNextEpisode` 开启且还有下一集时控制器静默推进（不弹覆盖层）；只在最后一集或关闭自动下一集时出现。
- **v1 不做片尾下一集倒计时卡**。

## 6. 手势规则

### 6.1 结构、命中顺序与归类

- **保留单层手势层**（视频之上、控制层之下）：控制层按钮、滑杆、进度条槽、浮层、侧栏、覆盖层先命中并消费落在自身的触摸，不穿透；未消费的触摸落到手势层。
- 越过 `touchSlop` 后由 `PlayerGestureLogic.classifyDrag`（现状）归类：`hypot(dx, dy) > touchSlop` 后 `|dx| >= |dy|` → `SEEK`，否则按落点 `startX < width/2` → `BRIGHTNESS` / `VOLUME`；**越过阈值即锁存归类**（新增纯辅助 `PlayerGestureDragTracker`，`classify(dx, dy, startX, width, touchSlop)` 首次非 null 后锁定，`reset()`），整个拖动不中途改类。
- **单击**：未越阈值松手 = 切换 chrome（隐藏→显示；显示且 `isPlaying || castActive` → 隐藏；暂停保持），不触发播放/暂停；无等待超时。
- **v1 不做双击与长按**；不做手势三皮肤。

### 6.2 禁用条件（`gesturesAllowed` 全集）

`PlayerGestureLogic.gesturesAllowed(state)` 扩为：`!locked && !showError && !allLinesFailed && !panelVisible && !playbackEnded && !castActive`；Screen 层再叠加「无任何浮层/侧栏展开」（设置、选集、投屏 Sheet、倍速 Popup、更多 Popup）。任一不满足 → 手势层卸载并清 HUD（`pointerInput` 的 `finally`）。覆盖层出现同样卸载。

锁定态的「单击唤出锁键 2s」由**专用全屏 tap 层**承担：只在 `locked` 时挂载，只识别未消费点击，不识别拖动、不显示 chrome；锁键点击 = 解锁；返回键按 §3.9 只唤出锁键 + 提示。

### 6.3 投屏中（`castActive`）

- 三种拖动**全禁**（本地播放器恒暂停，横滑 seek 改的是不在播的本地播放器，与电视进度矛盾；音量无意义；亮度改走设置滑杆）。
- **单击保留**：仍可唤出/隐藏 chrome 与投屏状态 chip。
- 不保留半开状态。

### 6.4 进度条自身交互

- 进度条槽（14dp 槽）由进度条自己的 `pointerInput` 接管：**槽内按下即归进度条**，不穿透给手势层，也不触发 chrome 单击显隐。
- 槽内**点按 = 直达该位置 seek**（点按不出气泡）；**拖动 = scrub**。
- scrub 期间指针捕获：越出轨道继续 scrub，进度按横向位置夹在 `0..1`（`resolveScrubFraction(pointerX, trackWidth)`，纯函数），直到抬手结束。
- `durationMs <= 0` 时进度条不可交互，槽内触摸也不穿透给手势层。
- 轨道 3.5 → 5dp 加粗**只在 scrub 时**；整屏横滑 seek 不加粗。scrub 期间时间文本与进度条跟 `seekingPositionMs` 预览，松手 `controller.seekTo(...)` 后清除预览。

### 6.5 seek 跨度、未知时长与同步

- 水平拖动整屏宽度 = ±120s（`SEEK_SPAN_MS`），内嵌竖屏与横屏全屏一致。
- `durationMs <= 0` 时横滑**不成为 seek**：无气泡、不 `seekTo`，但该次拖动**仍被消费**（松手不误判为单击）。纯函数 `PlayerGestureLogic.shouldSeekOnHorizontalDrag(durationMs: Long): Boolean = durationMs > 0L`。竖直亮度/音量不受影响。
- `seekTargetMs` 逻辑照用（有总时长收敛到 `0..durationMs`，未知时长只保非负）。
- 整屏手势 seek：拖动期间只更新气泡，**不调用 `seekTo`**；松手一次 `controller.seekTo(target)`；`controller.seekTo` 同帧把 `state.positionMs` 更新为目标 → 进度条与时间文本立即跳到目标位置；后续 500ms 轮询以播放器实际进度为准。
- `controller.seekTo` 为 0 次调用断言；未知时长拖动后 `positionMs` 不变（除非亮度/音量）。

### 6.6 亮度 / 音量边界与真源

- 亮度约束 `[MIN_BRIGHTNESS = 0.05, 1]`；未手动调过时 UI 用 `effectiveBrightness(NaN, originalBrightness) = initialBrightness(originalBrightness)`（`BRIGHTNESS_OVERRIDE_NONE`/非法 → 从 1.0 起算，不把 −1 写回窗口）；离开播放页恢复进入前 `screenBrightness`。
- 音量手势只写**应用内** `player.volume`，真源 `PlayerUiState.volume`（与设置滑杆同一真源）；**v1 不接系统媒体音量**。

### 6.7 与 chrome 显隐的耦合

- 控制层隐藏时手势层**仍接收拖动**；拖动**不强制显示** chrome（只出 HUD）。
- 拖动中与 600ms HUD 停留期间算「保持可见」（`seekingPositionMs != null || gestureHud != null`）。
- 停留结束：若 chrome 之前隐藏则保持隐藏并重新计 4s；之前可见则按「任何触摸重置 4s」重新计时。手势 seek 松手不改变 `controlsVisible`。
- HUD 可见期间中央键暂隐（§1.6）。

## 7. 层叠顺序（唯一一份）

```
覆盖层（错误 / 全部失败 / 结束）
  > 轻提示胶囊
  > 浮层与侧栏（Sheet / 右侧栏 / 锚定 Popup） ≈ 手势 HUD（互斥，永不同屏）
  > 中央播放键（与侧边锁键同级）
  > 顶栏 / 底栏
  > 投屏状态 chip
  > 顶/底 scrim
  > 2dp 常驻条
  > 画面
```

- 浮层一开即卸载手势层并清 HUD；覆盖层出现即清 HUD 与轻提示胶囊。
- 锁定态下以上 chrome 全隐，只剩画面 + 唤出的锁键（与中央键同级）。

## 8. 字符串变更（`app/src/main/res/values/strings.xml`）

**新增 2**（观影增强修订另新增 5：`ad_filter_title`、`ad_filter_summary`、`ad_filter_applied_hint`、`cast_direct_no_filter_note`、`cast_mode_unselected_hint`，详见 `docs/specs/viewing-enhancements.md` §4.6；相邻集键修订另新增 2：`player_prev_episode`、`player_next_episode`）

| key | 中文 | 用途 |
|---|---|---|
| `player_retry_current` | 重试当前集 | 替掉 `PlayerScreen.kt:1702` 硬编码 literal |
| `player_more` | 更多 | 「更多」按钮 contentDescription |
| `player_prev_episode` | 上一集 | 相邻集键「上一集」contentDescription（相邻集键修订） |
| `player_next_episode` | 下一集 | 相邻集键「下一集」contentDescription（相邻集键修订） |

**删除 9**

| key | 位置 | 原因 |
|---|---|---|
| `player_rotate_landscape` | `:132` | 旋转按钮删除（#80） |
| `player_rotate_portrait` | `:133` | 同上 |
| `player_gesture_seek` | `:139` | 旧「目标 / 总时长」文案删除（#84）；差值符号代码拼 |
| `cast_local_paused` | `:179` | 投屏卡片删除（#83） |
| `player_settings` | `:136` | 顶栏设置键改纯图标，CD 复用 `player_settings_title` |
| `player_speed_memory` | `:148` | 倍速记忆区块删除（#81 §0） |
| `player_speed_memory_hint` | `:149` | 同上 |
| `cast_stale_hint` | `:167` | 由 chip 的 `cast_recast` 徽标 + Sheet 的「重新投屏」按钮承担（#83） |
| `cast_relay_status` | `:176` | chip 统一 `cast_status` + 方式徽标；`CastMode.statusRes()` 随之删除 |

**启用 1**：`player_progress_desc`（`:138`，现有但从未被引用）——用于进度条语义/`contentDescription`。

**复用映射（无需新 key）**

| 场景 | 复用 |
|---|---|
| 设置 Sheet 标题 / 关闭键 | `player_settings_title` / `player_panel_close` |
| 设置四行 | `player_volume` / `player_brightness` / `player_auto_next` + `player_auto_next_hint` / `ad_filter_title` + `ad_filter_summary` |
| 选集标题 / 关闭 / 空态 | `player_panel_title` / `player_panel_close` / `player_panel_no_episodes` |
| 投屏 Sheet 标题 / 关闭 | `cast_sheet_title` / `cast_close` |
| 投屏 方式 / 说明 / 三态 / 设备行 | `cast_mode_*` / `cast_direct_note`+`cast_relay_note`+`cast_direct_no_filter_note`+`cast_mode_unselected_hint` / `cast_discovering`+`cast_no_devices_*`+`cast_retry_discovery`+`cast_failed_hint`+`cast_relay_unavailable_hint` / `cast_casting_to`+`cast_cast_to`+`tv` |
| 投屏中状态 / 徽标 / 动作 | `cast_status` / `cast_mode_*` / `cast_recast`+`cast_stop`、`cast_relay_active_note` |
| chip 尾键 CD | `cast_stop` |
| 三态覆盖层 | `player_error_title`+`player_error_hint`、`player_all_lines_failed_title`+`_hint`、`player_ended_title`/`player_ended_last_title`+三条 `*_hint`、`player_retry_switch_line`+`player_retry_current`、`player_replay`、`player_back` |
| 顶栏返回 / 标题空态 / 投屏 | `player_back` / `player_no_episode` / `cast_title` |
| 倍速 chip / Popup 项 | `player_speed`（格式化成 `倍速 1X`）+ `PlayerLogic.speedLabel` |
| 锁键 / 播放键 / 全屏键 | `player_lock` / `player_unlock` / `player_play` / `player_pause` / `player_fullscreen_enter` / `player_fullscreen_exit` / `player_episode_panel` |
| 手势 HUD | `player_gesture_brightness` / `player_gesture_volume` |

## 9. 代码改动边界

### 9.1 纯逻辑与 `PlayerUiState`

- `PlayerUiState`（`PlayerLogic.kt:35`）：**删** `isFullscreen`；**增** `phase: PlayerPhase = Inline`、`volume: Float = 1f`、`brightness: Float = Float.NaN`、`hasRenderedFirstFrame: Boolean = false`。不设 `manualPortraitHold`。`resetPlaybackProgress` 增 `hasRenderedFirstFrame = false`。`PlayerUiState.from()` 改为默认构造（不再造 `isFullscreen = true`）。
- `PlayerLogic`：删 `toggleFullscreen`；`toggleControls` 改为「暂停且未投屏不隐藏」；`hideControls` 的「拒绝隐藏」简化为 `locked || panelVisible`（锁定屏蔽 chrome 由 `locked` 派生量承担）；`setVolume(state, value)` / `setBrightness(state, value)` 新纯函数（写 `PlayerUiState` 字段）；`speedLabel` / `normalizeSpeed` / `selectLine` / `resetPlaybackProgress` / 结束与投屏逻辑不变。
- `PlayerController`：删 `toggleFullscreen`；新增入口（全部收口到 reducer，供 Screen 调用）：

```kotlin
fun onFullscreenKey()                                // Toggle
fun exitFullscreen()                                 // ExitFullscreen（返回键同路）
fun onOrientationChanged(isLandscape: Boolean)
fun onCollapseFinished()
fun onFirstFrameRendered()
fun setVolume(volume: Float)
fun setBrightness(brightness: Float)
```

  `start()` 重置 `phase = Inline`、`locked = false`、`controlsVisible = true`、`hasRenderedFirstFrame = false`、`volume = 1f`、`brightness = Float.NaN`（保留 `speed` / `autoNextEpisode` / 投屏字段既有规则）。`PlayerController` 不记录方向/多窗口状态；`release()` 无需清 hold。`Player.Listener` 增 `onRenderedFirstFrame() → onFirstFrameRendered()`。
- **相邻集键（票 #160）**：`PlayerUiState` 增 `hasPreviousEpisode`（当前线路当前集下标 > 0，对称于 `hasNextEpisode`）；`PlayerLogic.previousEpisode(state)` / `nextEpisode(state)` 纯函数（内部 `selectEpisode(state, index ± 1)`，越界 / 无当前线路**原样返回**）；`PlayerController.previousEpisode()` / `nextEpisode()` 与 `selectEpisode` 同链路（`clearPendingResume` / `resetProgressRecord` / `notifyCastMedia` / `loadCurrent(reload = true)`；投屏中 `playWhenReady = false` 只准备不播）；`PlayerRoundIconButton` 增 `enabled: Boolean = true`（禁用时图标白 38%，`clickable(enabled = false)`，CD 保留）。
- `PlayerGestureLogic`：`gesturesAllowed` 加 `!castActive`；新增 `shouldSeekOnHorizontalDrag(durationMs)`、`resolveScrubFraction(pointerX, trackWidth)`、`effectiveBrightness(brightness, originalBrightness)`、`PlayerGestureDragTracker`（锁存归类）。`classifyDrag` / `seekTargetMs` / `adjustBrightness` / `adjustVolume` / `*Percent` / `initialBrightness` 照用不改。
- `ui/player/PlayerChromePolicy.kt`（新增）：`resolveOverflow(screenWidthDp)`（`PlayerOverflow(speedInMore, episodesInMore, castInMore, settingsInMore)` + `moreVisible`；断点：底栏 `倍速` 与 `选集` 共用 `< 411`（同进同出），顶栏 `< 300` / `< 270`，严格小于）、`resolvePanelMaxHeightDp(availableHeightDp)`（≈70%，`roundToInt`）、`resolvePanelWidthDp(screenWidthDp, isLandscape)`（横 `min(屏宽/2, 360)`；竖 `min(屏宽, 400)`）、`shouldShowCentralPlayKey(...)`、`shouldShowBottomPlayKey(castActive)`、`shouldShowBuffering(...)`、`shouldShowPersistentProgressBar(...)`、`shouldShowCastChip(...)`、`shouldShowCastStopHint(...)`、`resolveEndedCopy(isLastEpisode, autoNextEpisode)`（`resolveBackAction` 与 `shouldAutoHide` 归 `PlayerPresentationLogic.kt`）。

### 9.2 文件级变更清单

| 文件 | 变更 |
|---|---|
| `ui/player/PlayerLogic.kt` | §9.1 状态与纯函数 |
| `ui/player/PlayerController.kt` | §9.1 新入口；删 `toggleFullscreen`；`Player.Listener.onRenderedFirstFrame`；`start()` 初始化；`dismissCastStopHint` 调用点补在 `castController.open()` 一侧 |
| `ui/player/PlayerGestureLogic.kt` | `gesturesAllowed` 加 `!castActive`；新增 4 个纯函数/类 |
| `ui/player/PlayerPresentationLogic.kt`（新增） | reducer / 相位 / `OrientationRequest` / `ChromeMode`（2 形态）/ `BackAction` / `barsHidden` / `chromeMode` / `resolveBackAction` / `shouldAutoHide` |
| `ui/player/PlayerChromePolicy.kt`（新增） | §9.1 所列派生谓词与几何纯函数 |
| `ui/player/PlayerIcons.kt`（新增） | 唯一图标出口：库导入 + `PlayerIcon` composable/枚举 |
| `ui/screens/PlayerScreen.kt` | 只留编排与本地 UI 状态：新 `LocalConfiguration` 首帧事件、进页请求竖屏、`requestedOrientation` 执行、系统栏/insets 按 `barsHidden`、cutout 安全区、返回链 `BackHandler`、自动隐藏（无障碍超时 + 焦点/key 监听 + 减少动画）、`volume`/`brightness` 副作用、首帧回调、投屏/浮层/锁定的本地状态汇总；**删除** `OrientationEventListener`、hold、`isInMultiWindowMode` 判定；删除原 `PlayerTopBar`/`PlayerBottomBar`/`PlayerGestureHudPill`/`LockedControls`/`SettingsPanel`/`EpisodeLinePanel`/`CastPanel`/`CastStatusBar`/`CastStopHintPill`/`PlaybackErrorOverlay`/`AllLinesFailedOverlay`/`PlaybackEndedOverlay`/`AdjusterPanel`（约 `:759-1770`）迁出 |
| `ui/screens/player/PlayerChrome.kt`（新增） | 顶栏、底栏（含相邻集键：`PlayerRoundIconButton(enabled)` 禁用置灰、时间文本 `weight(1f)` 弹性项）、自绘进度条（三段 + 拇指 + 拖动气泡 + 点按/scrub `pointerInput`）、2dp 常驻条、中央键 + 缓冲指示、侧边锁键、投屏状态 chip |
| `ui/screens/player/PlayerPanels.kt`（新增） | `PlayerPanelScaffold` + 设置内容体、选集/换源内容体（线路胶囊 + 4 列格 + `scrollToItem`）、投屏内容体（单层）、倍速 Popup、更多 Popup |
| `ui/screens/player/PlayerOverlays.kt`（新增） | 三态覆盖层、`SeekBubble`、亮度/音量居中胶囊、轻提示胶囊、锁定态 tap 层 |
| `app/src/main/res/values/strings.xml` | §8（含相邻集键 `player_prev_episode` / `player_next_episode`） |
| `gradle/libs.versions.toml` + `app/build.gradle.kts` | §2.1 图标依赖 |
| `GLOSSARY.md` | 「### 播放页」原有 9 个术语 + 新增 全屏 / 内嵌 / 横屏正向 / 横屏反向 4 个，共 13 个；相邻集键修订再增 **相邻集键** 1 个，共 14 个 |
| `docs/adr/0012-fullscreen-orientation-phone-only.md` | 全屏 = 横屏、竖屏 = 内嵌；去掉回正自动退出、hold、应用传感器监听与多窗口/平板兜底（取代并删除旧 ADR 0007） |

## 10. 测试清单

### 10.1 JVM 单测（新增/扩展，全部不联网、无真实时钟、无 Android 依赖）

| 测试文件 | 覆盖点 |
|---|---|
| `ui/player/PlayerIconsTest.kt`（改） | 矢量 25 / 落位 27（两方法改名 `kindTableCoversAll25VectorNames` / `slotTableHas27Slots`）；新增 `SkipPrevious` / `SkipNext` 与两个底栏落位（20dp、`decorative = false`）；`filter_alt` 仍在清单内 |
| `ui/player/PlayerPresentationLogicTest.kt`（新） | ① reducer 转移表 **5 相位 × 4 事件全 20 格**；幂等断言（`Collapsing + ExitFullscreen`、`AwaitingPortrait + Toggle`、`Fullscreen + OrientationChanged(true)`、`Inline + ExitFullscreen`、`Inline + OrientationChanged(true)` 保持 `Inline`）；`PresentationDecision.request` 每格断言；② `barsHidden`：`Inline=false`，其余 true；③ `chromeMode`：`Inline → InlinePortrait`、其余 → `FullscreenLandscape`；④ `resolveBackAction` 6 级顺序各一例，锁定级不穿透到 `ExitFullscreen`（锁定 + 全屏 → `ShowUnlockHint`）；⑤ `shouldAutoHide`：§3.8 表每行一例（含 `castActive && !isPlaying` 到点隐藏、缓冲不延长、`scrubbing`/`gestureHudVisible`/`anyPanelOpen`/`focused`/`touchExploration`/`!windowFocused`/`!resumed`/`overlayVisible` 各不隐藏） |
| `ui/player/PlayerChromePolicyTest.kt`（新） | ① `resolveOverflow`：320 / 360 / 411 / 480 四例（320 与 360 → speed+episodes 一起迁入、cast+settings 不迁；411 / 480 全不迁）+ 边界 410/411、299/300、269/270（严格小于）+ 全屏 / 返回 / 相邻集键永不迁出（`PlayerOverflow` 无相邻集键字段）；② `resolvePanelMaxHeightDp`（400→280、1000→700、非整除四舍五入）；`resolvePanelWidthDp`（横 800→360、横 600→300、竖 390→390、竖 480→400）；③ `shouldShowCentralPlayKey`：暂停显示 / 播放隐藏 / `castActive` 隐藏 / 锁定隐藏 / `gestureHud` 隐藏 / 覆盖层隐藏；④ `shouldShowBottomPlayKey`：`castActive=true` 不存在、停止后存在；⑤ `shouldShowBuffering`：首帧门控、`locked`、`castActive`、覆盖层；⑥ `shouldShowPersistentProgressBar`：隐藏且未投屏画、`castActive` 不画、停止后恢复、`locked` 不画、覆盖层不画；⑦ `shouldShowCastChip`：正常显示 + 锁定 / 三态覆盖层 / 投屏 Sheet / 设置浮层（保留）/ 右侧栏（保留）/ 缓冲（保留）六例；⑧ `shouldShowCastStopHint`：Resumed/CanResume 显示、`None`、锁定隐藏、覆盖层隐藏；⑨ `resolveEndedCopy`：最后一集 / 自动下一集关闭 / 普通三 hint 分支 |
| `ui/player/PlayerControlLogicTest.kt`（改） | 删 `fullscreenToggleIsIndependentAndDefaultsOn`；新增：`PlayerUiState.from()` 的 `phase == Inline`；`toggleControls` 暂停不隐藏、播放中可隐藏、`castActive` 可隐藏；`hideControls` 锁定时被拒；锁定时 `openPanel` 被拒（沿用）；`setVolume`/`setBrightness` 写字段；`brightness` 默认 `isNaN()` 且 `effectiveBrightness` 走 `initialBrightness(originalBrightness)`，写入后直接使用；`speedLabel` 7 档全断言（含 `1.75X`）与 `PLAYER_SPEED_OPTIONS.size` 相等（沿用） |
| `ui/player/PlayerControllerTest.kt`（改） | 删 `toggleFullscreenFlipsFullscreenState`；新增：`start()` 重置 phase/brightness/volume/首帧；`onFullscreenKey` 竖→横、横→竖；`onOrientationChanged` 走转移表并落 `phase`（`Inline` 下横屏配置保持 `Inline`）；`exitFullscreen` 与返回同路；`onFirstFrameRendered` 置位；`setVolume/setBrightness` 更新状态；`setSpeed/setAutoNext` 沿用；相邻集键：`previousEpisode()` / `nextEpisode()` 切集后 `notifyCastMedia` 使投屏 chip 进 `needsRecast`、投屏中只准备不播（`playWhenReady = false`） |
| `ui/player/PlayerGestureLogicTest.kt`（改） | 保留现有 `classifyDrag` 全部用例；新增：`gesturesAllowed` 在 `castActive=true` → false；`shouldSeekOnHorizontalDrag(0) == false`、`(1) == true`；`resolveScrubFraction` 越界夹到 0/1、正常比例；`PlayerGestureDragTracker` 归类锁存（一次拖动后段转向不改 mode，`reset` 后可重新归类）；`effectiveBrightness(NaN, -1f) == 1f`、`(NaN, 0.4f) == 0.4f`、`(0.3f, -1f) == 0.3f` |
| `ui/player/PlayerCastCoexistenceLogicTest.kt`（改） | 沿用；新增：投屏中 `isPlaying=false, castActive=true` 时 `shouldAutoHide` 为 true（对照普通暂停为 false）；chip 主点击 `needsRecast=true → castTo(active.device)`、`false → open()`（经 `CastController`/纯映射断言）；`open()` 清空 `castStopHint`；停止投屏后 `castActive=false` |
| `ui/player/PlayerLogicTest.kt`（改） | 沿用；新增：换线取同名集 / 找不到回第 0 集（已有，确认仍绿）；换集换线 `resetPlaybackProgress` 后 `hasRenderedFirstFrame == false`；相邻集键：`hasPreviousEpisode` 首集 false / 中间集与末集 true、`hasNextEpisode` 末集 false；`previousEpisode` / `nextEpisode` 中间集推进 1、首集 / 末集越界原样返回、无当前线路原样返回 |
| `ui/cast/CastControllerTest.kt`（改） | 观影增强修订：`mode` 默认 `null`；未选方式点设备不投屏并置提示；`selectMode` 清提示；选后本次会话保留；`adFilteredEvents` 每次中转会话只发一次；其余沿用 |

要求：列表中的每个纯函数/谓词至少 1 个 JVM 断言；不新增测试库；维持 `./gradlew test`。

### 10.2 Compose UI 验证点（实现票交付时以 `androidTest` 或手测核对，本规格不新增依赖）

1. 顶/底栏 27 落位：纯图标键 `contentDescription` 非空、装饰图标为 `null`；按钮命中区 ≥48dp 且不侵入进度条槽；相邻集键首末集禁用置灰（仍占 48dp、CD 保留、点击无效果）。
2. 进度条槽按下不触发 chrome 单击；点按直达 seek；scrub 时轨道 5dp、越界夹取、松手气泡消失并显示目标时间。
3. 手势 `SeekBubble` 与亮度/音量胶囊形态、位置、200/300ms 淡入淡出、600ms 停留、HUD 期间中央键隐藏。
4. 锁定态只剩画面 + 唤出锁键（2s 隐去）；返回键只唤出锁键；错误覆盖层出现自动解锁。
5. 竖屏 Sheet / 横屏全屏右侧栏同一内容体；横屏右侧栏不遮罩、底栏右 inset 让位；竖屏遮罩可点关闭。
6. 投屏状态 chip 在四种 chrome 形态的落位与六种显隐状态；`needsRecast` 徽标样式与点击语义。
7. 层叠顺序 §7 逐层（临时叠一个覆盖层/hud/浮层核对）。
8. 减少动画（`LocalReduceMotion = true`）下所有淡入淡出 0ms。
9. 换集后缓冲指示仍可出现（§1.6 注意项）。

### 10.3 手测验收清单

1. 竖屏进页：系统栏可见（不再默认沉浸）；播「暂停」显示中央键 56dp；点中央键播放后隐藏、底栏键显示 pause。
2. 点全屏键：转横屏、隐系统栏、中央键 72dp；再点回竖屏、显系统栏。
3. 横屏全屏下翻转手机（横屏正向 ↔ 横屏反向）：画面随系统传感器翻转；物理回正/竖握不自动退出全屏。
4. 横握手机点退出全屏：屏幕锁竖屏（画面侧躺）直到转回竖屏或离开播放页；期间再点全屏键可立刻回横屏。
5. 进页时手机横拿：仍请求竖屏、停在竖屏内嵌（只有点全屏键才横屏）。
6. 多窗口/分屏/平板：不在验收范围，不加特殊处理。
7. 10s 不操作（播放中）：chrome + 投屏 chip 4s 后一起消失、2dp 常驻条出现；单击唤出；暂停不隐藏；投屏中（本地暂停、`castActive`）同样 4s 隐藏。
8. 锁定：全屏侧边锁键出现 → 点锁锁定 → 点画面唤出锁键 2s 隐去；返回键只唤出锁键；播到结束/出错自动解锁。
9. 进度条：拖动变粗 5dp、气泡贴拇指向上溢出、松手消失；整屏横滑只出居中气泡、松手跳转且底栏时间同步；未知时长横滑不 seek 也不算单击；投屏中/浮层展开/锁定时拖动手势无效。
10. 设置 Sheet：音量/亮度滑杆与手势 HUD 双向同步；亮度未拖动时跟随系统、离开页面恢复；自动下一集开关持久化；无倍速记忆区块。
11. 倍速 chip：显示 `1X` 等裸值；Popup 7 档、上方右对齐、选中主色容器 + 勾；选中即生效且重进页面保留。
12. 选集换源：打开当前集在首行；换线取同名集、找不到回第 1 集；换集/换线从头播；失败线路仍可手动选择；无角标。
13. 投屏：投屏中顶栏 cast 换 `cast_connected`、chip 显示设备名+方式徽标、中央键与底栏播放键消失、2dp 条不画；换线后 chip 徽标变「重新投屏」且点整条直接重投；点 × 停止投屏弹 3s 轻提示胶囊（不可点）；停止后 2dp 条恢复。
14. 三态覆盖层：统一黑 72% + 居中卡片；单线路失败三键（含新增「重试当前集」）、全失败仅返回、结束按最后一集/自动下一集关/普通三 hint 分支；状态栏/系统栏保持隐藏。
15. 返回链：投屏 Sheet → 设置/倍速/更多 → 选集 → 锁定（提示）→ 退出全屏 → 离开页面，逐级生效。
16. 图标：25 个矢量名逐个编译通过（含 5 个先验风险名 `playlist_play` / `cast_connected` / `speed` / `brightness_6` / `volume_off`）；若 `-cmp` 坐标冲突切 `-android` 只改 `PlayerIcons.kt`。
17. 相邻集键：首集「上一集」置灰不可点、末集「下一集」置灰不可点、中间集两键可用；点「下一集」立即切到下一集从头播；投屏中两键仍可见、点击后 chip 徽标变「重新投屏」且不自动重投；360dp 屏倍速与选集都进「更多」、411dp 屏全在底栏；320dp 屏时间文本省略而全屏键仍在。

## 11. 术语与 ADR

- `GLOSSARY.md` 「### 播放页」一节在原有 9 个术语（**控制层**、**浮层**、**覆盖层**、**锁定态**、**投屏状态 chip**、**轻提示胶囊**、**手势 HUD**、**SeekBubble**、**scrub**）之外新增 4 个：**全屏**、**内嵌**、**横屏正向**、**横屏反向**（只写概念，不写 dp/颜色等实现细节）；2026-12-29 相邻集键修订再增 1 个：**相邻集键**（共 14 个）。
- `docs/adr/0012-fullscreen-orientation-phone-only.md`：全屏 = 横屏、竖屏 = 内嵌；去掉回正自动退出、hold、应用传感器监听与多窗口/平板兜底；取代并删除旧 ADR 0007。图标库选型不写 ADR（好换）。

## 12. 有意简化与遗留（不在本规格）

- 全屏与旋转合并后的「横握退出先侧躺」副作用（§3.4）——有意，勿"修"；退出后竖屏锁定到离开播放页或重进全屏，不做传感器释放。
- `Collapsing` 无过渡动画；不读系统自动旋转开关；无「回正自动退出」设置项；多窗口/分屏/平板不适配。
- 不区分「主动停止投屏」与「连接断开」；不做 chip 的「重新投屏」独立按钮；chip 不做自动隐藏例外。
- v1 不做播放↔暂停形变图标、不做片尾倒计时卡、不做双击/长按、不做手势三皮肤、不做缩略图预览。
- 投屏中手势全禁（只留单击）。
- 实现落地本身：按本规格改代码、验收、发版——另行开票。
- 播放页以外页面的 UI/图标统一；播放引擎/CMS 源/规则仓库/投屏协议/播放记录数据模型改动；BiliPai 的毛玻璃/三渲染栈/Miuix/haze、弹幕/音轨/画质/DASH/互动栏/预告/平板折叠屏/PiP/小窗；`material-icons-extended`、Lucide、自建本地图标模块。
