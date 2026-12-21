# 全屏即横屏、竖屏仅内嵌；去掉回正自动退出与平板适配

播放页全屏与方向原先有三条额外规则：应用自建 `OrientationEventListener` 在物理回正时**自动退出全屏**、退出全屏后置 `manualPortraitHold` 锁竖屏直到传感器回正 0°±25°、以及多窗口下只切系统栏不转屏并按竖屏全屏兜底呈现（旧 ADR 0007）。实际使用中，模拟器把设备姿态强制横屏而虚拟方向传感器停在 0°，一进全屏就被回正判定弹回竖屏；退出全屏后 hold 又被立刻释放回 `UNSPECIFIED`，产生残留横屏。用户明确不要回正自动退出，并且**只在手机上使用**：全屏就是横屏（只有横屏正向 / 横屏反向两种，由系统的 `SCREEN_ORIENTATION_SENSOR_LANDSCAPE` 负责翻转），竖屏只对应内嵌；多窗口、分屏与平板（含 Android 16+ 大屏忽略方向请求的情况）不做适配。现改为：**全屏态仍由「配置横屏 ⇔ `Fullscreen`」决定，但进入横屏的唯一入口是点全屏键；进页、退出全屏与返回都请求竖屏并停在 `Inline`；删除传感器监听、回正自动退出、`manualPortraitHold` 与多窗口分支。**

## Considered Options

- 保留「物理回正自动退出」+ `manualPortraitHold`（旧 ADR 0007 方案）：被否决——用户明确不要回正自动退出；模拟器/传感器停在 0° 时一进全屏就被弹回。
- 应用自建 `OrientationEventListener` 显式切换 `LANDSCAPE` / `REVERSE_LANDSCAPE`：被否决——系统的 `SENSOR_LANDSCAPE` 本就按方向传感器在横屏正向/反向间翻转并忽略系统自动旋转开关；自建还要维护死区、防抖和生命周期。
- 全屏态与设备方向解耦、显式全屏 + 横屏内嵌 / 竖屏全屏兜底以兼顾平板：被否决——用户认为平板逻辑过乱，明确不做平板适配；保留「配置横屏 ⇔ 全屏」的单一不变式更简单。
- 进页跟随系统（横屏进页直接全屏）：被否决——用户要求只有点全屏键才让画面横屏。

## Consequences

- 相位仍为 5 相位（`Inline / AwaitingLandscape / Fullscreen / AwaitingPortrait / Collapsing`），但事件只有 `Toggle`、`ExitFullscreen`、`OrientationChanged`、`CollapseFinished`；`Inline + OrientationChanged(true)` 保持 `Inline`（不再自动进全屏）。
- 删除 `manualPortraitHold`、`onSensorUpright`、`isUprightPortrait`、`UPRIGHT_SNAP_DEGREES`、`OrientationEventListener` 与 500ms 防抖；横屏正向 ↔ 横屏反向交给系统 `SENSOR_LANDSCAPE`。
- 进页即请求竖屏（横握进页也停在竖屏内嵌）；退出全屏（全屏键或返回键）请求竖屏并保持锁定，直到离开播放页或再次进入全屏；离开播放页恢复 `UNSPECIFIED`。横握退出先侧躺的副作用仍在，但不再靠传感器回正解除。
- 删除 `isInMultiWindowMode` 判定、多窗相位收敛分支与「竖屏全屏兜底」形态；`ChromeMode` 只剩 `InlinePortrait` 与 `FullscreenLandscape`。不检测大屏/宽度阈值，Android 16+ 大屏忽略方向请求的情况不在适配范围。
- 规格与实现细节见 `docs/specs/player-ui-redesign.md` §3。
