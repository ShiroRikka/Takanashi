package com.github.shirorikka.takanashi.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.github.shirorikka.takanashi.ui.cast.CastController
import com.github.shirorikka.takanashi.ui.cast.CastMode
import com.github.shirorikka.takanashi.ui.player.CastStopHint
import com.github.shirorikka.takanashi.ui.player.PlayerController
import com.github.shirorikka.takanashi.ui.player.PlayerGestureHud
import com.github.shirorikka.takanashi.ui.player.PlayerGestureLogic
import com.github.shirorikka.takanashi.ui.player.PlayerGestureMode
import com.github.shirorikka.takanashi.ui.screens.player.AllLinesFailedOverlay
import com.github.shirorikka.takanashi.ui.screens.player.CastPanel
import com.github.shirorikka.takanashi.ui.screens.player.CastStatusBar
import com.github.shirorikka.takanashi.ui.screens.player.CastStopHintPill
import com.github.shirorikka.takanashi.ui.screens.player.EpisodeLinePanel
import com.github.shirorikka.takanashi.ui.screens.player.LockedControls
import com.github.shirorikka.takanashi.ui.screens.player.PlaybackEndedOverlay
import com.github.shirorikka.takanashi.ui.screens.player.PlaybackErrorOverlay
import com.github.shirorikka.takanashi.ui.screens.player.PlayerBottomBar
import com.github.shirorikka.takanashi.ui.screens.player.PlayerGestureHudPill
import com.github.shirorikka.takanashi.ui.screens.player.PlayerTopBar
import com.github.shirorikka.takanashi.ui.screens.player.SettingsPanel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 播放页：全屏沉浸式 ExoPlayer 画面 + 自绘 Compose 控制层。
 *
 * - ExoPlayer 只作为渲染表面（[PlayerView.useController] = false），所有控制由
 *   自绘控制层完成：播放/暂停、进度条拖动、倍速菜单（0.5X–2X，偏好持久化）、
 *   锁定/解锁、沉浸式全屏开关（隐藏/显示系统栏，与横竖屏方向切换相互独立）、
 *   横竖屏方向切换、投屏与设置入口；
 * - 单击画面显隐控制层，播放中 3.5 秒无操作自动隐藏；播放期间屏幕常亮；
 * - 画面手势：水平拖动预览目标时间、松手 seek；左半屏垂直拖动调亮度、
 *   右半屏垂直拖动调音量，拖动时居中显示手势提示（HUD）；手势层位于控制层
 *   之下，不与按钮/进度条抢触摸；锁定或失败覆盖层激活时全部手势禁用；
 * - 播放失败（403/超时/解码错误）时显示错误 + 一键"重试并切换线路"，
 *   全部线路失败时显示明确失败提示并提供返回按钮，行为与既有逻辑一致；
 * - 顶栏"投屏"打开投屏面板（[CastPanel] / [CastStatusBar]），流程与既有投屏一致；
 *   投屏期间本地播放器暂停，换集/换线沿用"投屏 stale / 重新投屏"语义；停止投屏后
 *   按投屏前状态恢复本地播放，或保持暂停并提示可继续播放（issue #35）；
 * - 底栏"选集/换源"打开底部面板（[EpisodeLinePanel]）：横向线路列表 + 当前线路
 *   的分集网格；面板展开时控制层保持可见、自动隐藏计时暂停，系统返回键先收起面板；
 * - 顶栏"设置"打开播放设置面板（[SettingsPanel]）：音量/亮度滑杆、"自动下一集"开关
 *   （默认开，经 UserDataStore 持久化）与"倍速记忆"（展示当前倍速并选择默认倍速）；
 * - 播放结束：自动下一集开启且有下一集时由控制器自动切集；最后一集或关闭自动下一集时
 *   显示结束覆盖层（[PlaybackEndedOverlay]），提供"重播"与"返回"，不自动循环；
 * - 锁定状态只保留解锁与必要返回，系统返回键仍可离开播放页。
 */
@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    controller: PlayerController,
    castController: CastController,
    onBack: () -> Unit,
) {
    val state by controller.state.collectAsState()
    val cast by castController.state.collectAsState()
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    // 中转投屏的前台服务通知在 Android 13+ 需要通知权限；拒绝只影响通知可见性
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* 拒绝通知权限不影响中转投屏本身 */ }
    val player = remember { ExoPlayer.Builder(context).build() }

    // 播放器只在组合存续期间存在：离开页面解绑并释放，避免后台占用解码器
    DisposableEffect(player) {
        controller.attach(player)
        onDispose {
            // 只解绑不重置状态：状态由下次 start() 覆盖，避免退出瞬间闪空
            controller.release()
            player.release()
        }
    }

    // 投屏共存（issue #35）：投屏成功或进入已投屏的播放页时暂停本地播放器，
    // 停止投屏后由控制器按投屏前状态恢复播放或给出"可继续播放"提示
    LaunchedEffect(cast.castConnected) {
        controller.onCastActiveChanged(cast.castConnected)
    }

    // 进度刷新：控制层显示当前播放位置与总时长
    LaunchedEffect(player) {
        while (isActive) {
            controller.refreshProgress()
            delay(PROGRESS_REFRESH_MILLIS)
        }
    }

    // 停止投屏后的提示短暂展示后自动消失（控制器不依赖 UI 计时，便于测试）
    LaunchedEffect(state.castStopHint) {
        if (state.castStopHint != CastStopHint.None) {
            delay(CAST_STOP_HINT_MILLIS)
            controller.dismissCastStopHint()
        }
    }

    val activity = context.findActivity()

    // 沉浸式全屏：跟随 state.isFullscreen 隐藏/显示系统栏；离开播放页始终恢复系统栏
    val isFullscreen = state.isFullscreen
    DisposableEffect(activity, isFullscreen) {
        val window = activity?.window
        val insetsController = window?.let { w ->
            WindowCompat.getInsetsController(w, w.decorView).also { insets ->
                insets.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (isFullscreen) {
                    insets.hide(WindowInsetsCompat.Type.systemBars())
                } else {
                    insets.show(WindowInsetsCompat.Type.systemBars())
                }
            }
        }
        onDispose {
            insetsController?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // 播放期间屏幕常亮；暂停/离开播放页时清除标记，避免耗电
    val isPlaying = state.isPlaying
    DisposableEffect(activity, isPlaying) {
        val window = activity?.window
        if (window != null) {
            if (isPlaying) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        onDispose {
            if (isPlaying) {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    // 离开播放页恢复系统默认方向策略（Activity 处理配置变化不重建，旋转不打断播放）
    DisposableEffect(activity) {
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // 音量/亮度：沿用原有自绘滑杆；亮度只在用户拖动后写窗口
    var volume by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(volume) { player.volume = volume }

    // 进入时记住原有亮度覆盖值。BRIGHTNESS_OVERRIDE_NONE (-1f) 表示"跟随系统"，
    // 此时滑杆从系统默认值起算，不能把它当作亮度 0 写回窗口（否则一进播放页就黑屏）。
    val originalBrightness = remember(activity) {
        activity?.window?.attributes?.screenBrightness
            ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    }
    var brightness by remember(activity) {
        mutableFloatStateOf(PlayerGestureLogic.initialBrightness(originalBrightness))
    }
    // 只在用户真正拖动过滑杆/手势后才写窗口，避免进入页面就改动屏幕亮度
    var brightnessTouched by remember(activity) { mutableStateOf(false) }
    LaunchedEffect(brightness, brightnessTouched) {
        if (!brightnessTouched) return@LaunchedEffect
        val window = activity?.window ?: return@LaunchedEffect
        val attributes = window.attributes
        attributes.screenBrightness = brightness.coerceIn(
            PlayerGestureLogic.MIN_BRIGHTNESS,
            PlayerGestureLogic.MAX_BRIGHTNESS,
        )
        window.attributes = attributes
    }
    // 离开播放页恢复进入前的亮度设置（可能是"跟随系统"）
    DisposableEffect(activity) {
        onDispose {
            activity?.window?.let { window ->
                val attributes = window.attributes
                attributes.screenBrightness = originalBrightness
                window.attributes = attributes
            }
        }
    }

    // 控制层局部 UI 状态
    var speedMenuOpen by remember { mutableStateOf(false) }
    var settingsVisible by remember { mutableStateOf(false) }
    var seekingPositionMs by remember { mutableStateOf<Long?>(null) }
    // 手势 HUD：拖动期间显示；松手后短暂停留再消失（换新交互时以 token 作废旧计时）
    var gestureHud by remember { mutableStateOf<PlayerGestureHud?>(null) }
    var gestureHudToken by remember { mutableIntStateOf(0) }
    val gestureScope = rememberCoroutineScope()
    // 每次交互递增：重置自动隐藏计时并显示控制层
    var interactionTick by remember { mutableIntStateOf(0) }
    val touch: () -> Unit = {
        interactionTick++
        controller.onUserInteraction()
    }
    // 面板展开时系统返回键先收起面板，避免直接退出播放页
    BackHandler(enabled = state.panelVisible) {
        controller.closePanel()
    }
    BackHandler(enabled = cast.sheetVisible) {
        castController.close()
    }

    // 进入播放结束态：收起菜单/设置面板/拖动状态，保证重播与返回覆盖层不被遮挡
    LaunchedEffect(state.playbackEnded) {
        if (state.playbackEnded) {
            speedMenuOpen = false
            settingsVisible = false
            seekingPositionMs = null
        }
    }

    // 手势层仅在允许手势且无面板遮挡时挂载；锁定/出错/全部线路失败/选集面板
    // 展开时整层移除，保证仅解锁按钮、返回与覆盖层/面板按钮可点。
    val gesturesEnabled = PlayerGestureLogic.gesturesAllowed(state) &&
        !settingsVisible &&
        !speedMenuOpen &&
        !(cast.visible && cast.sheetVisible)

    // 3.5 秒无操作自动隐藏（仅播放中且未暂停、未出错、未锁定、未播完、选集面板未展开、
    // 菜单未展开时）；面板展开期间计时暂停，面板收起后重新计时
    LaunchedEffect(
        state.controlsVisible,
        state.isPlaying,
        state.locked,
        state.showError,
        state.allLinesFailed,
        state.playbackEnded,
        state.panelVisible,
        cast.sheetVisible,
        speedMenuOpen,
        settingsVisible,
        interactionTick,
        gestureHud,
    ) {
        val shouldAutoHide = state.controlsVisible &&
            state.isPlaying &&
            !state.locked &&
            !state.showError &&
            !state.allLinesFailed &&
            !state.playbackEnded &&
            !state.panelVisible &&
            !cast.sheetVisible &&
            !speedMenuOpen &&
            !settingsVisible &&
            gestureHud == null
        if (!shouldAutoHide) return@LaunchedEffect
        delay(CONTROLS_AUTO_HIDE_MILLIS)
        speedMenuOpen = false
        seekingPositionMs = null
        controller.hideControls()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // 视频渲染表面：禁用 PlayerView 内置控制，由下方 Compose 控制层接管
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    this.player = player
                }
            },
            update = { view -> if (view.player !== player) view.player = player },
            modifier = Modifier.fillMaxSize(),
        )

        // 画面手势层：位于视频之上、控制层之下（控制层按钮/滑杆先命中并消费触摸，
        // 不会穿透到这里）。单击显隐控制层；水平拖动 seek 预览、松手 seek；
        // 左半屏垂直调亮度、右半屏垂直调音量。锁定/出错/面板展开时整层不挂载。
        if (gesturesEnabled) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        try {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val widthPx = size.width.toFloat()
                                val heightPx = size.height.toFloat()
                                if (widthPx <= 0f || heightPx <= 0f) return@awaitEachGesture
                                val slop = viewConfiguration.touchSlop

                                var traveled = Offset.Zero
                                var mode: PlayerGestureMode? = null
                                var finishedNormally = false

                                var seekStartPositionMs = 0L
                                var seekDurationMs = 0L
                                var seekTargetMs = 0L
                                var brightnessStart = 0f
                                var volumeStart = 0f

                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    val stateNow = controller.state.value
                                    // 按住期间被锁定/进入失败态：放弃手势，不 seek 也不当点击
                                    if (!PlayerGestureLogic.gesturesAllowed(stateNow)) break

                                    if (!change.pressed) {
                                        if (mode == null) {
                                            // 未越过阈值松手 = 单击画面，切换控制层显隐
                                            if (!change.isConsumed) {
                                                speedMenuOpen = false
                                                settingsVisible = false
                                                interactionTick++
                                                controller.toggleControls()
                                            }
                                        } else {
                                            if (mode == PlayerGestureMode.SEEK) controller.seekTo(seekTargetMs)
                                            change.consume()
                                            finishedNormally = true
                                        }
                                        break
                                    }
                                    if (change.isConsumed) break

                                    val delta = change.positionChange()
                                    traveled += delta

                                    if (mode == null) {
                                        val classified = PlayerGestureLogic.classifyDrag(
                                            dx = traveled.x,
                                            dy = traveled.y,
                                            startX = down.position.x,
                                            width = widthPx,
                                            touchSlop = slop,
                                        )
                                        if (classified != null) {
                                            mode = classified
                                            gestureHudToken++
                                            when (classified) {
                                                PlayerGestureMode.SEEK -> {
                                                    seekStartPositionMs = stateNow.positionMs
                                                    seekDurationMs = stateNow.durationMs
                                                    seekTargetMs = seekStartPositionMs
                                                }
                                                PlayerGestureMode.BRIGHTNESS -> brightnessStart = brightness
                                                PlayerGestureMode.VOLUME -> volumeStart = volume
                                            }
                                        }
                                    }

                                    when (mode) {
                                        null -> Unit
                                        PlayerGestureMode.SEEK -> {
                                            change.consume()
                                            seekTargetMs = PlayerGestureLogic.seekTargetMs(
                                                startPositionMs = seekStartPositionMs,
                                                dragDxPx = traveled.x,
                                                widthPx = widthPx,
                                                durationMs = seekDurationMs,
                                            )
                                            gestureHud = PlayerGestureHud.Seek(seekTargetMs, seekDurationMs)
                                        }
                                        PlayerGestureMode.BRIGHTNESS -> {
                                            change.consume()
                                            val adjusted = PlayerGestureLogic.adjustBrightness(
                                                start = brightnessStart,
                                                dragDyPx = traveled.y,
                                                heightPx = heightPx,
                                            )
                                            brightness = adjusted
                                            brightnessTouched = true
                                            gestureHud = PlayerGestureHud.Brightness(
                                                PlayerGestureLogic.brightnessPercent(adjusted),
                                            )
                                        }
                                        PlayerGestureMode.VOLUME -> {
                                            change.consume()
                                            val adjusted = PlayerGestureLogic.adjustVolume(
                                                start = volumeStart,
                                                dragDyPx = traveled.y,
                                                heightPx = heightPx,
                                            )
                                            volume = adjusted
                                            gestureHud = PlayerGestureHud.Volume(
                                                PlayerGestureLogic.volumePercent(adjusted),
                                            )
                                        }
                                    }
                                }

                                if (mode != null) {
                                    if (finishedNormally) {
                                        val token = ++gestureHudToken
                                        gestureScope.launch {
                                            delay(GESTURE_HUD_LINGER_MILLIS)
                                            if (token == gestureHudToken) gestureHud = null
                                        }
                                    } else {
                                        gestureHudToken++
                                        gestureHud = null
                                    }
                                }
                            }
                        } finally {
                            // 组合销毁/手势层卸载（如中途锁定）时清掉残留提示
                            gestureHud = null
                        }
                    },
            )
        }

        // 缓冲指示（自定义控制层里显示，替代 PlayerView 内置缓冲圈）
        if (state.buffering && !state.showError && !state.allLinesFailed && !state.locked) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center),
                color = Color.White,
            )
        }

        // 锁定状态：只保留解锁与必要返回
        if (state.locked) {
            LockedControls(
                onBack = onBack,
                onUnlock = {
                    interactionTick++
                    controller.toggleLock()
                },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(16.dp),
            )
        } else if (state.controlsVisible && !state.showError && !state.allLinesFailed && !state.playbackEnded) {
            PlayerTopBar(
                state = state,
                onBack = {
                    touch()
                    onBack()
                },
                onCast = {
                    touch()
                    controller.closePanel()
                    settingsVisible = false
                    speedMenuOpen = false
                    castController.open()
                },
                onSettings = {
                    touch()
                    controller.closePanel()
                    if (cast.sheetVisible) castController.close()
                    speedMenuOpen = false
                    settingsVisible = !settingsVisible
                },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding(),
            )

            PlayerBottomBar(
                state = state,
                seekingPositionMs = seekingPositionMs,
                speedMenuOpen = speedMenuOpen,
                isLandscape = isLandscape,
                onTogglePlayPause = {
                    touch()
                    controller.togglePlayPause()
                },
                onSeekChange = { fraction ->
                    touch()
                    val duration = state.durationMs
                    seekingPositionMs = if (duration > 0L) {
                        (duration * fraction).toLong().coerceIn(0L, duration)
                    } else {
                        0L
                    }
                },
                onSeekFinished = {
                    seekingPositionMs?.let { controller.seekTo(it) }
                    seekingPositionMs = null
                    interactionTick++
                },
                onSpeedMenuOpen = {
                    touch()
                    speedMenuOpen = true
                },
                onSpeedMenuDismiss = { speedMenuOpen = false },
                onSpeedSelected = { speed ->
                    controller.setSpeed(speed)
                    speedMenuOpen = false
                    interactionTick++
                },
                onOpenPanel = {
                    touch()
                    speedMenuOpen = false
                    settingsVisible = false
                    if (cast.sheetVisible) castController.close()
                    controller.togglePanel()
                },
                onToggleOrientation = {
                    touch()
                    activity?.requestedOrientation = if (isLandscape) {
                        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    } else {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    }
                },
                onToggleFullscreen = {
                    touch()
                    controller.toggleFullscreen()
                },
                onLock = {
                    touch()
                    controller.toggleLock()
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding(),
            )
        }

        // 投屏面板展开时悬浮在画面中央（可滚动，避免小屏被裁切）
        if (cast.visible && cast.sheetVisible) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 88.dp, bottom = 144.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    CastPanel(
                        cast = cast,
                        onModeSelect = { mode ->
                            if (mode == CastMode.Relay &&
                                ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.POST_NOTIFICATIONS,
                                ) != PackageManager.PERMISSION_GRANTED
                            ) {
                                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            castController.selectMode(mode)
                        },
                        onSelect = castController::castTo,
                        onRediscover = castController::open,
                        onClose = castController::close,
                        onStop = castController::stop,
                    )
                }
            }
        } else if (cast.visible) {
            cast.active?.let { active ->
                CastStatusBar(
                    active = active,
                    needsRecast = cast.needsRecast,
                    onRecast = castController::open,
                    onStop = castController::stop,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 136.dp),
                )
            }
        }

        // 停止投屏后的提示条：恢复播放 / 保持暂停可继续；短暂展示后自动消失
        if (state.castStopHint != CastStopHint.None && !state.locked) {
            CastStopHintPill(
                hint = state.castStopHint,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 72.dp, start = 16.dp, end = 16.dp),
            )
        }

        // 设置面板：音量/亮度滑杆 + 自动下一集开关 + 倍速记忆（当前倍速/默认倍速选择）
        if (settingsVisible && !state.locked && !state.showError && !state.allLinesFailed) {
            SettingsPanel(
                volume = volume,
                onVolumeChange = {
                    touch()
                    volume = it
                },
                brightness = brightness,
                onBrightnessChange = {
                    touch()
                    brightnessTouched = true
                    brightness = it
                },
                autoNextEpisode = state.autoNextEpisode,
                onAutoNextChange = { enabled ->
                    touch()
                    controller.setAutoNextEpisode(enabled)
                },
                speed = state.speed,
                onSpeedChange = { speed ->
                    touch()
                    controller.setSpeed(speed)
                },
                onClose = {
                    touch()
                    settingsVisible = false
                },
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
            )
        }

        // 选集/换源底部面板：覆盖在控制层之上（自身带全屏遮罩拦截手势与点击），
        // 面板展开时控制层保持可见、自动隐藏计时暂停；锁定/失败态不展示
        if (state.panelVisible && !state.locked && !state.showError && !state.allLinesFailed) {
            EpisodeLinePanel(
                state = state,
                onSelectLine = { index -> controller.selectLine(index) },
                onSelectEpisode = { index ->
                    controller.selectEpisode(index)
                    interactionTick++
                },
                onClose = {
                    interactionTick++
                    controller.closePanel()
                },
            )
        }

        // 手势提示：画面中央胶囊，拖动时实时更新，松手后短暂保留再消失
        gestureHud?.let { hud ->
            PlayerGestureHudPill(
                hud = hud,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // 播放失败/全部线路失败的覆盖层始终位于最上层，按钮可点击且文案与既有行为一致
        when {
            // 全部线路失败：明确失败提示，用户不会困在错误页
            state.allLinesFailed -> AllLinesFailedOverlay(onBack)
            // 单条线路失败：错误 + 一键"重试并切换线路"
            state.showError -> PlaybackErrorOverlay(
                onRetryAndSwitch = {
                    interactionTick++
                    controller.retryAndSwitchLine()
                },
                onRetryCurrent = {
                    interactionTick++
                    controller.retryCurrent()
                },
                onBack = onBack,
            )
        }

        // 播放结束覆盖层：自动下一集未触发（已到最后一集或自动下一集关闭）时展示；
        // 不自动循环，只提供"重播"与"返回"，并拦截下层控制层/手势的点击
        if (!state.allLinesFailed && !state.showError && state.playbackEnded) {
            PlaybackEndedOverlay(
                isLastEpisode = state.isLastEpisode,
                autoNextEpisode = state.autoNextEpisode,
                onReplay = {
                    interactionTick++
                    controller.replay()
                },
                onBack = onBack,
            )
        }
    }
}

/** 手势松手后提示胶囊停留时长，让用户看清最终值再消失。 */
private const val GESTURE_HUD_LINGER_MILLIS = 600L

/** 停止投屏后的提示展示时长，到点自动消失（用户操作也会提前清除）。 */
private const val CAST_STOP_HINT_MILLIS = 3_000L

/** 播放中无操作后自动隐藏控制层的等待时间。 */
private const val CONTROLS_AUTO_HIDE_MILLIS = 3_500L

/** 进度刷新间隔：控制层显示当前播放位置的精度。 */
private const val PROGRESS_REFRESH_MILLIS = 500L

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
