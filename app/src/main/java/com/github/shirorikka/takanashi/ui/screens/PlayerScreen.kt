package com.github.shirorikka.takanashi.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.view.OrientationEventListener
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager as AndroidAccessibilityManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.github.shirorikka.takanashi.R
import com.github.shirorikka.takanashi.ui.cast.CastController
import com.github.shirorikka.takanashi.ui.cast.CastMode
import com.github.shirorikka.takanashi.ui.cast.CastPermissions
import com.github.shirorikka.takanashi.ui.player.AutoHideInputs
import com.github.shirorikka.takanashi.ui.player.BackAction
import com.github.shirorikka.takanashi.ui.player.CastStopHint
import com.github.shirorikka.takanashi.ui.player.CastChipAction
import com.github.shirorikka.takanashi.ui.player.ChromeMode
import com.github.shirorikka.takanashi.ui.player.OrientationRequest
import com.github.shirorikka.takanashi.ui.player.PlayerController
import com.github.shirorikka.takanashi.ui.player.PlayerGestureDragTracker
import com.github.shirorikka.takanashi.ui.player.PlayerGestureHud
import com.github.shirorikka.takanashi.ui.player.PlayerGestureLogic
import com.github.shirorikka.takanashi.ui.player.PlayerGestureMode
import com.github.shirorikka.takanashi.ui.player.PlayerPhase
import com.github.shirorikka.takanashi.ui.player.UPRIGHT_SNAP_DEGREES
import com.github.shirorikka.takanashi.ui.player.barsHidden
import com.github.shirorikka.takanashi.ui.player.chromeMode
import com.github.shirorikka.takanashi.ui.player.isUprightPortrait
import com.github.shirorikka.takanashi.ui.player.resolveBackAction
import com.github.shirorikka.takanashi.ui.player.resolveCastChipAction
import com.github.shirorikka.takanashi.ui.player.resolveOverflow
import com.github.shirorikka.takanashi.ui.player.resolvePanelWidthDp
import com.github.shirorikka.takanashi.ui.player.shouldAutoHide
import com.github.shirorikka.takanashi.ui.player.shouldShowBuffering
import com.github.shirorikka.takanashi.ui.player.shouldShowCastChip
import com.github.shirorikka.takanashi.ui.player.shouldShowCastStopHint
import com.github.shirorikka.takanashi.ui.player.shouldShowCentralPlayKey
import com.github.shirorikka.takanashi.ui.player.shouldShowPersistentProgressBar
import com.github.shirorikka.takanashi.ui.screens.player.CAST_CHIP_TRAILING_KEY_WIDTH
import com.github.shirorikka.takanashi.ui.screens.player.LOCK_KEY_START_INSET
import com.github.shirorikka.takanashi.ui.screens.player.PlayerBottomBar
import com.github.shirorikka.takanashi.ui.screens.player.PlayerCastSheet
import com.github.shirorikka.takanashi.ui.screens.player.PlayerCastStatusChip
import com.github.shirorikka.takanashi.ui.screens.player.PlayerCastStopHintCapsule
import com.github.shirorikka.takanashi.ui.screens.player.PlayerCastTapLayer
import com.github.shirorikka.takanashi.ui.screens.player.PlayerCenterBufferingIndicator
import com.github.shirorikka.takanashi.ui.screens.player.PlayerCentralPlayKey
import com.github.shirorikka.takanashi.ui.screens.player.PlayerChromeFade
import com.github.shirorikka.takanashi.ui.screens.player.PlayerChromeFadeKind
import com.github.shirorikka.takanashi.ui.screens.player.PlayerChromeScrims
import com.github.shirorikka.takanashi.ui.screens.player.PlayerEpisodePanel
import com.github.shirorikka.takanashi.ui.screens.player.PlayerGestureHudHost
import com.github.shirorikka.takanashi.ui.screens.player.PlayerLockKey
import com.github.shirorikka.takanashi.ui.screens.player.PlayerLockedTapLayer
import com.github.shirorikka.takanashi.ui.screens.player.PlayerOverlayHost
import com.github.shirorikka.takanashi.ui.screens.player.PlayerPersistentProgressBar
import com.github.shirorikka.takanashi.ui.screens.player.PlayerSettingsPanel
import com.github.shirorikka.takanashi.ui.screens.player.PlayerSidebarBackdrop
import com.github.shirorikka.takanashi.ui.screens.player.PlayerTopBar
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 播放页：ExoPlayer 渲染表面 + 自绘 Compose 控制层。
 *
 * - 全屏与横屏合并为单一相位（[PlayerPhase]，配置横屏 ⇔ 全屏）：全屏键只发
 *   `Toggle`，方向请求由播放页展示纯逻辑（`PlayerPresentationLogic.kt`）决策、页面层落成
 *   `Activity.requestedOrientation`；竖屏进页跟随系统不默认沉浸；
 * - 退出全屏后手动保持竖屏（`manualPortraitHold`），直到传感器读到物理回正
 *   0°±25° 才恢复跟随系统；全屏横握时物理回正 25° 自动退出（500ms 防抖）；
 *   多窗口/分屏只切系统栏、不请求方向，按竖屏全屏兜底呈现；
 * - 系统返回与手势返回共用 [resolveBackAction] 六级返回链；
 * - 系统栏按相位显隐（Inline 显式显示两栏，其余隐藏且可滑动临时唤出），
 *   刘海按形态取 cutout 安全区；浮层展开不恢复系统栏；
 * - 画面手势：水平拖动 seek、左半屏垂直调亮度、右半屏垂直调音量，拖动时显示 HUD；
 *   手势层只在 [PlayerGestureLogic.gesturesAllowed] 且无浮层时挂载，禁用时清 HUD；
 * - 投屏、选集/换源面板、设置面板、失败/结束覆盖层沿用既有行为。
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
    val composeAccessibilityManager = LocalAccessibilityManager.current
    val touchExplorationManager = remember(context) {
        context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AndroidAccessibilityManager
    }
    // 自动隐藏基准 4s + 系统无障碍推荐超时（图标/文字/控件均含），不低于基准
    val autoHideTimeoutMillis = remember(composeAccessibilityManager) {
        val recommended = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            composeAccessibilityManager?.calculateRecommendedTimeoutMillis(
                CONTROLS_AUTO_HIDE_MILLIS,
                containsIcons = true,
                containsText = true,
                containsControls = true,
            ) ?: CONTROLS_AUTO_HIDE_MILLIS
        } else {
            CONTROLS_AUTO_HIDE_MILLIS
        }
        recommended.coerceAtLeast(CONTROLS_AUTO_HIDE_MILLIS)
    }
    var touchExplorationEnabled by remember(touchExplorationManager) {
        mutableStateOf(touchExplorationManager?.isTouchExplorationEnabled == true)
    }
    DisposableEffect(touchExplorationManager) {
        val manager = touchExplorationManager
        if (manager == null) {
            touchExplorationEnabled = false
            onDispose { }
        } else {
            val listener = AndroidAccessibilityManager.TouchExplorationStateChangeListener { enabled ->
                touchExplorationEnabled = enabled
            }
            manager.addTouchExplorationStateChangeListener(listener)
            touchExplorationEnabled = manager.isTouchExplorationEnabled
            onDispose {
                manager.removeTouchExplorationStateChangeListener(listener)
            }
        }
    }
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val activity = context.findActivity()
    val isInMultiWindowMode = activity?.isInMultiWindowMode == true
    val view = LocalView.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current

    // 中转投屏的前台服务通知在 Android 13+ 需要通知权限；拒绝只影响通知可见性
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* 拒绝通知权限不影响中转投屏本身 */ }
    // 投屏发现需要「附近的设备」权限（Android 13+ NEARBY_WIFI_DEVICES；Android 17+
    // ACCESS_LOCAL_NETWORK）。无论用户是否授权都展开面板：未授权时发现失败按
    // 「未发现设备」提示，下次打开面板或重新搜索再请求。
    val castPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { controller.openCastSheet() }
    fun openCastSheetWithPermission() {
        val missing = CastPermissions.required().filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            controller.openCastSheet()
        } else {
            castPermission.launch(missing.toTypedArray())
        }
    }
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

    // 进度刷新：控制层显示当前播放位置与总时长；顺带采样已缓冲位置给三段进度条
    var bufferedPositionMs by remember { mutableStateOf(0L) }
    LaunchedEffect(player) {
        while (isActive) {
            controller.refreshProgress()
            val buffered = player.bufferedPosition
            bufferedPositionMs = if (buffered > 0L) buffered else 0L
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

    // ---- 方向请求执行（Screen 层）：多窗口只切系统栏、不发方向请求 ----
    fun applyOrientationRequest(request: OrientationRequest) {
        val act = activity ?: return
        if (act.isInMultiWindowMode) return
        when (request) {
            OrientationRequest.Landscape ->
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            OrientationRequest.Portrait ->
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            OrientationRequest.None -> Unit
        }
    }

    // 配置方向变化（进页首个组合帧也发一次）：走 reducer，落到 Collapsing 时
    // 无折叠动画、同 handler 立即补发 CollapseFinished（两跳落到 Inline）
    fun handleOrientationChanged(isLandscapeNow: Boolean, isMultiWindowNow: Boolean) {
        val decision = controller.onOrientationChanged(isLandscapeNow, isMultiWindowNow)
        applyOrientationRequest(decision.request)
        if (controller.state.value.phase == PlayerPhase.Collapsing) {
            controller.onCollapseFinished()
        }
    }

    LaunchedEffect(configuration.orientation, isInMultiWindowMode) {
        handleOrientationChanged(isLandscape, isInMultiWindowMode)
    }

    // 系统栏：Inline 显式显示两栏；其余相位（含竖屏全屏兜底）隐藏两栏并允许滑动临时唤出。
    // 浮层/Sheet 展开不改变相位，因此不会恢复系统栏；离开播放页始终恢复。
    val systemBarsHidden = barsHidden(state.phase)
    DisposableEffect(activity, systemBarsHidden) {
        val window = activity?.window
        val insetsController = window?.let { w ->
            WindowCompat.getInsetsController(w, w.decorView).also { insets ->
                insets.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (systemBarsHidden) {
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

    // 离开播放页清 hold 并恢复系统默认方向策略（Activity 处理配置变化不重建，旋转不打断播放）
    DisposableEffect(activity) {
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // 音量真源在 PlayerUiState.volume；这里只做 player.volume 副作用
    LaunchedEffect(player, state.volume) {
        player.volume = state.volume.coerceIn(
            PlayerGestureLogic.MIN_VOLUME,
            PlayerGestureLogic.MAX_VOLUME,
        )
    }

    // 进入时记住原有亮度覆盖值。BRIGHTNESS_OVERRIDE_NONE (-1f) 表示"跟随系统"，
    // 此时 UI 从系统默认值起算，不能把它当作亮度 0 写回窗口（否则一进播放页就黑屏）。
    val originalBrightness = remember(activity) {
        activity?.window?.attributes?.screenBrightness
            ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    }
    // 生效亮度唯一真源：state.brightness（NaN = 未手动调过）→ initialBrightness(originalBrightness)
    val effectiveBrightness = PlayerGestureLogic.effectiveBrightness(state.brightness, originalBrightness)
    // 亮度真源在 PlayerUiState.brightness（NaN = 未手动调过、跟随系统，不写窗口）
    LaunchedEffect(activity, state.brightness) {
        if (state.brightness.isNaN()) return@LaunchedEffect
        val window = activity?.window ?: return@LaunchedEffect
        val attributes = window.attributes
        attributes.screenBrightness = state.brightness.coerceIn(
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

    // ---- 控制层局部 UI 状态 ----
    var speedMenuOpen by remember { mutableStateOf(false) }
    var moreMenuOpen by remember { mutableStateOf(false) }
    var settingsVisible by remember { mutableStateOf(false) }
    var seekingPositionMs by remember { mutableStateOf<Long?>(null) }
    // 手势 HUD：拖动期间显示；松手后短暂停留再消失（换新交互时以 token 作废旧计时）
    var gestureHud by remember { mutableStateOf<PlayerGestureHud?>(null) }
    var gestureHudToken by remember { mutableIntStateOf(0) }
    val gestureScope = rememberCoroutineScope()
    // 每次交互递增：重置自动隐藏计时并显示控制层
    var interactionTick by remember { mutableIntStateOf(0) }
    // 控制层内控件是否获焦（键盘/无障碍焦点导航期间不自动隐藏）
    var chromeFocused by remember { mutableStateOf(false) }
    // 锁定态侧边锁键的唤出状态：锁定时先唤出，2s 无操作自动隐去；点画面/返回键重新唤出
    var lockKeyAwake by remember { mutableStateOf(false) }
    var lockKeyWakeToken by remember { mutableIntStateOf(0) }
    val wakeLockKey: () -> Unit = {
        lockKeyAwake = true
        lockKeyWakeToken++
    }
    val touch: () -> Unit = {
        interactionTick++
        controller.onUserInteraction()
    }
    // 顶/底栏溢出：按屏宽断点把倍速/选集/投屏/设置依次迁入「更多」（规格 §1.4 / §10）
    val overflow = resolveOverflow(configuration.screenWidthDp)

    // 缓冲比例：分段进度条的「缓冲白 42%」段（与 500ms 进度刷新同频采样）
    val bufferedFraction = if (state.durationMs > 0L) {
        (bufferedPositionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    // 顶栏投屏入口：关闭其他浮层后展开投屏 Sheet，并清掉停止投屏轻提示
    fun openCastPanel() {
        touch()
        controller.closePanel()
        settingsVisible = false
        speedMenuOpen = false
        moreMenuOpen = false
        openCastSheetWithPermission()
    }

    // 顶栏设置入口：关闭投屏 Sheet / 倍速 / 更多 / 选集面板，切换设置面板
    fun toggleSettingsPanel() {
        touch()
        controller.closePanel()
        if (cast.sheetVisible) castController.close()
        speedMenuOpen = false
        moreMenuOpen = false
        settingsVisible = !settingsVisible
    }

    // 底栏选集/换源入口：关闭其他浮层，切换选集面板
    fun toggleEpisodePanel() {
        touch()
        speedMenuOpen = false
        moreMenuOpen = false
        settingsVisible = false
        if (cast.sheetVisible) castController.close()
        controller.togglePanel()
    }

    // 「更多」里的倍速行：关闭更多并打开倍速 Popup（锚定当前可见的倍速 chip 或更多键）
    fun openSpeedPopup() {
        touch()
        moreMenuOpen = false
        speedMenuOpen = true
    }

    // 统一返回链（系统返回与手势返回共用）：投屏 Sheet → 设置/倍速/更多浮层 →
    // 选集换源面板 → 锁定提示（不穿透）→ 退出全屏 → 离开页面
    fun handleBackAction() {
        val action = resolveBackAction(
            locked = state.locked,
            castSheetVisible = cast.visible && cast.sheetVisible,
            floatingPanelVisible = settingsVisible || speedMenuOpen || moreMenuOpen,
            episodePanelVisible = state.panelVisible,
            phase = state.phase,
        )
        when (action) {
            BackAction.CloseCastSheet -> castController.close()
            BackAction.CloseFloatingPanel -> {
                settingsVisible = false
                speedMenuOpen = false
                moreMenuOpen = false
            }
            BackAction.CloseEpisodePanel -> controller.closePanel()
            BackAction.ShowUnlockHint -> {
                // 锁定态返回只唤出锁键 + 无障碍提示，不退出全屏/不离开页面
                wakeLockKey()
                Toast.makeText(context, R.string.player_unlock, Toast.LENGTH_SHORT).show()
            }
            BackAction.ExitFullscreen -> {
                val decision = controller.exitFullscreen(isInMultiWindowMode)
                applyOrientationRequest(decision.request)
            }
            BackAction.LeaveScreen -> onBack()
        }
    }
    BackHandler { handleBackAction() }

    // 进入播放结束态：收起菜单/设置面板/拖动状态，保证重播与返回覆盖层不被遮挡
    LaunchedEffect(state.playbackEnded) {
        if (state.playbackEnded) {
            speedMenuOpen = false
            moreMenuOpen = false
            settingsVisible = false
            seekingPositionMs = null
        }
    }

    // 旋转/进出全屏后锚点位置变化：收起锚定 Popup
    LaunchedEffect(state.phase) {
        speedMenuOpen = false
        moreMenuOpen = false
    }

    // 锁定或覆盖层出现时收起全部浮层（避免解锁/重试后残留）；进入锁定同时收起投屏 Sheet
    LaunchedEffect(state.locked, state.showError, state.allLinesFailed, state.playbackEnded) {
        if (state.locked || state.showError || state.allLinesFailed || state.playbackEnded) {
            speedMenuOpen = false
            moreMenuOpen = false
            settingsVisible = false
            seekingPositionMs = null
        }
        if (state.locked && cast.visible && cast.sheetVisible) {
            castController.close()
        }
    }

    // 进入锁定态：锁键先唤出；每次唤出/交互后 2s 无操作自动隐去（规格 §1.7 / §3.9）
    LaunchedEffect(state.locked) {
        if (state.locked) {
            lockKeyAwake = true
            lockKeyWakeToken++
        } else {
            lockKeyAwake = false
        }
    }
    LaunchedEffect(state.locked, lockKeyAwake, lockKeyWakeToken) {
        if (state.locked && lockKeyAwake) {
            delay(LOCK_KEY_AUTO_HIDE_MILLIS)
            lockKeyAwake = false
        }
    }

    // 手势层仅在允许手势且无面板遮挡时挂载；锁定/出错/全部线路失败/选集面板
    // 展开时整层移除，保证仅解锁按钮、返回与覆盖层/面板按钮可点。
    val gesturesEnabled = PlayerGestureLogic.gesturesAllowed(state) &&
        !settingsVisible &&
        !speedMenuOpen &&
        !moreMenuOpen &&
        !(cast.visible && cast.sheetVisible)

    // 任意禁用条件出现时清空 HUD（手势层卸载时 pointerInput 的 finally 也会兜底清空）
    LaunchedEffect(gesturesEnabled) {
        if (!gesturesEnabled) {
            gestureHudToken++
            gestureHud = null
        }
    }

    // ---- 传感器监听（回正判定）：只在 Fullscreen 非多窗或 hold 期间观察 ----
    val lifecycleOwner = activity as? LifecycleOwner
    var windowFocused by remember { mutableStateOf(true) }
    DisposableEffect(view) {
        val observer = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            windowFocused = focused
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(observer)
        windowFocused = view.hasWindowFocus()
        onDispose {
            view.viewTreeObserver.removeOnWindowFocusChangeListener(observer)
        }
    }
    var lifecycleResumed by remember(lifecycleOwner) { mutableStateOf(true) }
    DisposableEffect(lifecycleOwner) {
        val owner = lifecycleOwner
        if (owner == null) {
            lifecycleResumed = true
            onDispose { }
        } else {
            val observer = LifecycleEventObserver { _, _ ->
                lifecycleResumed = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            }
            owner.lifecycle.addObserver(observer)
            lifecycleResumed = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            onDispose { owner.lifecycle.removeObserver(observer) }
        }
    }

    // 控制层当前是否应当显示（未锁定、未出错/全失败/结束、且控制层可见）
    val chromeVisible = !state.locked &&
        state.controlsVisible &&
        !state.showError &&
        !state.allLinesFailed &&
        !state.playbackEnded
    val controlsFocused = chromeFocused && chromeVisible
    LaunchedEffect(chromeVisible) {
        if (!chromeVisible) chromeFocused = false
    }

    // 自动隐藏（规格 §3.8）：4 秒基准 + 系统无障碍推荐超时；任何触摸/状态变化重置计时。
    // 播放中或投屏中（castActive）才隐藏；暂停、scrub、手势 HUD、任意浮层、控件获焦、
    // 触摸探索、失焦/非 RESUMED、覆盖层均不隐藏；缓冲不延长计时。
    val overlayVisible = state.showError || state.allLinesFailed || state.playbackEnded
    // 覆盖层出现立即清空手势 HUD 与停止投屏轻提示（规格 §1.9 / §5.7 / §7）
    LaunchedEffect(overlayVisible) {
        if (overlayVisible) {
            gestureHudToken++
            gestureHud = null
            controller.dismissCastStopHint()
        }
    }
    // 中央播放键 / 缓冲指示 / 侧边锁键显隐（规格 §1.6 / §1.7 / §4 唯一真源）
    val showCentralPlayKey = shouldShowCentralPlayKey(
        isPlaying = state.isPlaying,
        castActive = state.castActive,
        locked = state.locked,
        gestureHudVisible = gestureHud != null,
        overlayVisible = overlayVisible,
    )
    val showBuffering = shouldShowBuffering(
        buffering = state.buffering,
        hasRenderedFirstFrame = state.hasRenderedFirstFrame,
        locked = state.locked,
        castActive = state.castActive,
        overlayVisible = overlayVisible,
    )
    val lockKeyVisible = if (state.locked) lockKeyAwake else chromeVisible
    val anyPanelOpen = settingsVisible ||
        speedMenuOpen ||
        moreMenuOpen ||
        state.panelVisible ||
        (cast.visible && cast.sheetVisible)
    val autoHideInputs = AutoHideInputs(
        controlsVisible = state.controlsVisible,
        isPlaying = state.isPlaying,
        castActive = state.castActive,
        locked = state.locked,
        scrubbing = seekingPositionMs != null,
        gestureHudVisible = gestureHud != null,
        anyPanelOpen = anyPanelOpen,
        focused = controlsFocused,
        touchExploration = touchExplorationEnabled,
        windowFocused = windowFocused,
        resumed = lifecycleResumed,
        overlayVisible = overlayVisible,
    )
    // 到点二次确认读取最新值（聚焦/触摸探索/窗口聚焦/活动已恢复任一不满足则不隐藏）
    val latestControlsFocused by rememberUpdatedState(controlsFocused)
    val latestTouchExploration by rememberUpdatedState(touchExplorationEnabled)
    val latestWindowFocused by rememberUpdatedState(windowFocused)
    val latestResumed by rememberUpdatedState(lifecycleResumed)
    LaunchedEffect(autoHideInputs, interactionTick, autoHideTimeoutMillis) {
        if (!shouldAutoHide(autoHideInputs)) return@LaunchedEffect
        delay(autoHideTimeoutMillis)
        if (latestControlsFocused ||
            latestTouchExploration ||
            !latestWindowFocused ||
            !latestResumed
        ) {
            return@LaunchedEffect
        }
        speedMenuOpen = false
        moreMenuOpen = false
        seekingPositionMs = null
        controller.hideControls()
    }

    val orientationObservationActive =
        (state.phase == PlayerPhase.Fullscreen && !isInMultiWindowMode) || state.manualPortraitHold
    val observeOrientation = orientationObservationActive && windowFocused && lifecycleResumed
    var sensorUpright by remember { mutableStateOf(false) }

    DisposableEffect(activity, observeOrientation) {
        val act = activity
        if (act == null || !observeOrientation) {
            sensorUpright = false
            onDispose { }
        } else {
            val listener = object : OrientationEventListener(act) {
                private var lastReportedUpright: Boolean? = null
                private var lastSwitchAtMs = 0L

                override fun onOrientationChanged(orientation: Int) {
                    if (orientation == ORIENTATION_UNKNOWN) return
                    val normalized = ((orientation % 360) + 360) % 360
                    val upright = isUprightPortrait(
                        normalized,
                        UPRIGHT_SNAP_DEGREES,
                    )
                    val previous = lastReportedUpright
                    if (previous == upright) return
                    val now = SystemClock.elapsedRealtime()
                    // 横↔竖切换后 500ms 内不应用反向方向（防抖动）
                    if (previous != null && now - lastSwitchAtMs < ORIENTATION_DEBOUNCE_MILLIS) return
                    lastReportedUpright = upright
                    lastSwitchAtMs = now
                    sensorUpright = upright
                }
            }
            listener.enable()
            onDispose {
                listener.disable()
                sensorUpright = false
            }
        }
    }

    // 传感器读到回正：hold 期间释放（竖屏配置到达后交还系统自动旋转）；
    // 全屏横屏且非多窗时自动退出全屏（与返回键同路：ExitFullscreen + 置 hold）
    LaunchedEffect(
        sensorUpright,
        state.phase,
        state.manualPortraitHold,
        isLandscape,
        isInMultiWindowMode,
    ) {
        if (!sensorUpright) return@LaunchedEffect
        val current = controller.state.value
        when {
            current.manualPortraitHold -> {
                // 等竖屏配置到达（phase == Inline）再释放，确保强制竖屏请求已生效
                if (current.phase == PlayerPhase.Inline) {
                    val decision = controller.onSensorUpright()
                    if (decision.request == OrientationRequest.None) {
                        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    } else {
                        applyOrientationRequest(decision.request)
                    }
                }
            }
            current.phase == PlayerPhase.Fullscreen && isLandscape && !isInMultiWindowMode -> {
                val decision = controller.onSensorUpright()
                applyOrientationRequest(decision.request)
            }
        }
    }

    // 刘海安全区：竖屏全屏顶 inset 用 displayCutout 顶边距替代状态栏 inset；
    // 横屏全屏左右取 max(left, right) cutout 对称避让；内嵌用常规状态栏/导航栏 inset。
    val chromeForm = chromeMode(state.phase, isLandscape)
    val statusBarTop = WindowInsets.statusBars.getTop(density)
    val navBarBottom = WindowInsets.navigationBars.getBottom(density)
    val cutout = WindowInsets.displayCutout
    val cutoutTop = cutout.getTop(density)
    val cutoutBottom = cutout.getBottom(density)
    val cutoutLeft = cutout.getLeft(density, layoutDirection)
    val cutoutRight = cutout.getRight(density, layoutDirection)
    val topBarInset = with(density) {
        when (chromeForm) {
            ChromeMode.InlinePortrait -> statusBarTop
            ChromeMode.FullscreenPortrait -> cutoutTop
            ChromeMode.FullscreenLandscape -> 0
        }.toDp()
    }
    val bottomBarInset = with(density) {
        when (chromeForm) {
            ChromeMode.InlinePortrait -> navBarBottom
            ChromeMode.FullscreenPortrait, ChromeMode.FullscreenLandscape -> cutoutBottom
        }.toDp()
    }
    val horizontalBarInset = with(density) {
        if (chromeForm == ChromeMode.FullscreenLandscape) maxOf(cutoutLeft, cutoutRight).toDp() else 0.dp
    }
    // 顶栏实际底边（含顶部 inset 与栏内边距）：由 onGloballyPositioned 测量，
    // 投屏状态 chip（顶栏底 + 8dp）与轻提示胶囊（顶栏底 + 12dp）据此落在顶栏正下方。
    var topBarBottomPx by remember { mutableIntStateOf(0) }
    val topBarBottom = if (topBarBottomPx > 0) {
        with(density) { topBarBottomPx.toDp() }
    } else {
        // 首帧尚未测量时的兜底：顶部 inset + 栏内容高（48dp 命中行 + 上下各 5dp 留白）
        topBarInset + 58.dp
    }
    // 浮层三件套的生效显隐与形态（规格 §5.1）：横屏全屏走右侧栏，竖屏走底部 Sheet；
    // 锁定/错误/全部线路失败时不展示（投屏 Sheet 仍只按锁定收起）。
    val isSidebarMode = chromeForm == ChromeMode.FullscreenLandscape
    val settingsPanelVisible = settingsVisible &&
        !state.locked && !state.showError && !state.allLinesFailed
    val episodePanelVisible = state.panelVisible &&
        !state.locked && !state.showError && !state.allLinesFailed
    val castSheetVisible = cast.visible && cast.sheetVisible && !state.locked
    // 投屏状态 chip / 轻提示胶囊显隐（规格 §4 唯一真源）：chip 随控制层 4s 同显隐，
    // 锁定 / 投屏 Sheet / 覆盖层隐藏；设置/选集/倍速/更多浮层与右侧栏（控制层保持可见）保留。
    val showCastChip = shouldShowCastChip(
        castConnected = cast.castConnected,
        controlsVisible = state.controlsVisible,
        locked = state.locked,
        castSheetVisible = castSheetVisible,
        overlayVisible = overlayVisible,
    )
    val showCastStopHint = shouldShowCastStopHint(
        castStopHint = state.castStopHint,
        locked = state.locked,
        overlayVisible = overlayVisible,
    )
    // chip 最大宽度：屏宽 − 32dp − 尾键宽（规格 §1.8）
    val castChipMaxWidth = (configuration.screenWidthDp.dp - 32.dp - CAST_CHIP_TRAILING_KEY_WIDTH)
        .coerceAtLeast(0.dp)
    // 横屏全屏右侧栏展开时底栏右 inset 追加栏宽，按钮组左移不被遮挡
    val sidebarBottomBarInset = if (
        isSidebarMode && (settingsPanelVisible || episodePanelVisible || castSheetVisible)
    ) {
        resolvePanelWidthDp(configuration.screenWidthDp, isLandscape = true).dp
    } else {
        0.dp
    }
    // 任一面板展开期间控制层保持可见（规格 §5.1；自动隐藏亦因 anyPanelOpen 暂停）
    LaunchedEffect(settingsPanelVisible, episodePanelVisible, castSheetVisible) {
        if (settingsPanelVisible || episodePanelVisible || castSheetVisible) {
            controller.showControls()
        }
    }

    // 浮层关闭入口：面板外壳与横屏右侧栏透明命中层共用（同一行为）
    val onSettingsClose: () -> Unit = {
        touch()
        settingsVisible = false
    }
    val onEpisodeClose: () -> Unit = {
        interactionTick++
        controller.closePanel()
    }
    val onCastClose: () -> Unit = {
        castController.close()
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

        // 1. 2dp 常驻进度条（规格 §1.5 / §7）：控制层隐藏且未投屏/未锁定/无覆盖层时贴底绘制，
        // 位于视频之上、scrim/控制层之下，不拦截触摸。
        if (shouldShowPersistentProgressBar(
                controlsVisible = state.controlsVisible,
                castActive = state.castActive,
                locked = state.locked,
                overlayVisible = overlayVisible,
            )
        ) {
            PlayerPersistentProgressBar(
                positionMs = state.positionMs,
                durationMs = state.durationMs,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(),
            )
        }

        // 画面手势层：位于视频之上、控制层之下（控制层按钮/进度条槽先命中并消费触摸，
        // 不会穿透到这里）。单击显隐控制层；水平拖动预览 seek（松手一次 seekTo）；
        // 左半屏垂直调亮度、右半屏垂直调音量；越过阈值后由 PlayerGestureDragTracker 锁存归类。
        // 锁定/出错/投屏/面板展开时整层不挂载。
        if (gesturesEnabled) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        val tracker = PlayerGestureDragTracker()
                        try {
                            awaitEachGesture {
                                tracker.reset()
                                val down = awaitFirstDown(requireUnconsumed = false)
                                if (!PlayerGestureLogic.gesturesAllowed(controller.state.value)) {
                                    return@awaitEachGesture
                                }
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
                                var seekEnabled = false
                                var brightnessStart = 0f
                                var volumeStart = 0f

                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    val stateNow = controller.state.value
                                    // 按住期间被锁定/出错/投屏/面板展开：放弃手势，不 seek 也不当点击
                                    if (!PlayerGestureLogic.gesturesAllowed(stateNow)) break

                                    if (!change.pressed) {
                                        if (mode == null) {
                                            // 未越过阈值松手 = 单击画面，切换控制层显隐（不触发播放/暂停）
                                            if (!change.isConsumed) {
                                                speedMenuOpen = false
                                                moreMenuOpen = false
                                                settingsVisible = false
                                                interactionTick++
                                                controller.toggleControls()
                                            }
                                        } else {
                                            // 松手才真正 seek（拖动期间只更新气泡）
                                            if (mode == PlayerGestureMode.SEEK && seekEnabled) {
                                                controller.seekTo(seekTargetMs)
                                            }
                                            change.consume()
                                            finishedNormally = true
                                        }
                                        break
                                    }
                                    if (change.isConsumed) break

                                    val delta = change.positionChange()
                                    traveled += delta

                                    if (mode == null) {
                                        val classified = tracker.classify(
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
                                                    // 未知时长横滑不 seek、不出气泡，但仍消费该次拖动
                                                    seekEnabled = PlayerGestureLogic.shouldSeekOnHorizontalDrag(
                                                        seekDurationMs,
                                                    )
                                                    if (!seekEnabled) gestureHud = null
                                                }
                                                PlayerGestureMode.BRIGHTNESS -> {
                                                    brightnessStart = PlayerGestureLogic.effectiveBrightness(
                                                        stateNow.brightness,
                                                        originalBrightness,
                                                    )
                                                }
                                                PlayerGestureMode.VOLUME -> {
                                                    volumeStart = stateNow.volume
                                                }
                                            }
                                        }
                                    }

                                    when (mode) {
                                        null -> Unit
                                        PlayerGestureMode.SEEK -> {
                                            change.consume()
                                            if (seekEnabled) {
                                                seekTargetMs = PlayerGestureLogic.seekTargetMs(
                                                    startPositionMs = seekStartPositionMs,
                                                    dragDxPx = traveled.x,
                                                    widthPx = widthPx,
                                                    durationMs = seekDurationMs,
                                                )
                                                gestureHud = PlayerGestureHud.Seek(
                                                    targetMs = seekTargetMs,
                                                    deltaMs = seekTargetMs - seekStartPositionMs,
                                                )
                                            }
                                        }
                                        PlayerGestureMode.BRIGHTNESS -> {
                                            change.consume()
                                            val adjusted = PlayerGestureLogic.adjustBrightness(
                                                start = brightnessStart,
                                                dragDyPx = traveled.y,
                                                heightPx = heightPx,
                                            )
                                            controller.setBrightness(adjusted)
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
                                            controller.setVolume(adjusted)
                                            gestureHud = PlayerGestureHud.Volume(
                                                PlayerGestureLogic.volumePercent(adjusted),
                                            )
                                        }
                                    }
                                }

                                if (mode != null) {
                                    if (finishedNormally) {
                                        if (gestureHud != null) {
                                            val token = ++gestureHudToken
                                            gestureScope.launch {
                                                delay(GESTURE_HUD_LINGER_MILLIS)
                                                if (token == gestureHudToken) {
                                                    gestureHud = null
                                                    // 停留结束：不强制显示控制层；可见时重置 4s 自动隐藏计时
                                                    if (controller.state.value.controlsVisible) {
                                                        interactionTick++
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        gestureHudToken++
                                        gestureHud = null
                                    }
                                }
                            }
                        } finally {
                            // 组合销毁/手势层卸载（如中途锁定、投屏、面板展开）时清掉残留提示
                            gestureHud = null
                        }
                    },
            )
        }

        // 投屏中（castActive）：拖动全禁（上方手势层已卸载），但保留单击唤出/隐藏 chrome；
        // 无锁定/覆盖层/任意浮层时挂载 tap-only 层，只识别未消费单击，不产生拖动（规格 §6.3）。
        if (state.castActive && !state.locked && !overlayVisible && !anyPanelOpen) {
            PlayerCastTapLayer(
                onTap = {
                    speedMenuOpen = false
                    moreMenuOpen = false
                    settingsVisible = false
                    interactionTick++
                    controller.toggleControls()
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 锁定态专用全屏 tap 层（规格 §3.9 / §6.2）：位于视频之上、锁键之下；
        // 单击只唤出锁键 2s，不显示 chrome、不识别/消费拖动（锁定态手势层已卸载）。
        if (state.locked) {
            PlayerLockedTapLayer(
                onTap = { wakeLockKey() },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 3. 顶/底渐变 scrim（规格 §1.2 / §1.11）：位于 2dp 条之上、chip 与顶/底栏之下；
        // 随控制层显隐，容器 300ms 淡入 / 300ms 淡出（减少动画 0ms），不拦截触摸。
        PlayerChromeFade(
            visible = chromeVisible,
            kind = PlayerChromeFadeKind.Container,
            modifier = Modifier.fillMaxSize(),
        ) {
            PlayerChromeScrims(
                chromeMode = chromeForm,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 横屏右侧栏的透明关闭命中层（规格 §5.1）：位于控制层之下、scrim 之上，
        // 侧栏展开时点侧栏外画面关闭，顶/底栏与中央键仍可点击；
        // 竖屏 Sheet 的全屏遮罩仍在面板内（层叠顺序 §7：浮层高于顶/底栏）。
        if (isSidebarMode && (settingsPanelVisible || episodePanelVisible || castSheetVisible)) {
            PlayerSidebarBackdrop(
                onClose = {
                    when {
                        settingsPanelVisible -> onSettingsClose()
                        episodePanelVisible -> onEpisodeClose()
                        castSheetVisible -> onCastClose()
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 4/5/6. 控制层（投屏状态 chip + 顶/底栏 + 中央播放键 + 侧边锁键）：容器带焦点组跟踪
        // 控件获焦（获焦期间不自动隐藏）；本 Box 不消费触摸，位于其下的侧栏命中层照常可点。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .focusGroup()
                .onFocusChanged { focusState -> chromeFocused = focusState.hasFocus },
        ) {
            // 4. 投屏状态 chip（规格 §1.8 / §7）：位于 scrim 之上、顶/底栏之下；
            // 顶栏正下方左对齐（top = 顶栏底 + 8dp、start = 16dp），四种 chrome 形态同一套落位；
            // 单层 300ms 淡入 / 300ms 淡出（减少动画 0ms），随控制层显隐。
            PlayerChromeFade(
                visible = showCastChip,
                kind = PlayerChromeFadeKind.Container,
                modifier = Modifier.align(Alignment.TopStart),
            ) {
                cast.active?.let { active ->
                    PlayerCastStatusChip(
                        active = active,
                        needsRecast = cast.needsRecast,
                        maxWidth = castChipMaxWidth,
                        onChipClick = {
                            when (val action = resolveCastChipAction(cast.needsRecast, cast.active)) {
                                is CastChipAction.Recast -> {
                                    touch()
                                    castController.castTo(action.device)
                                }
                                CastChipAction.OpenSheet -> openCastPanel()
                            }
                        },
                        onStopClick = { castController.stop() },
                        modifier = Modifier.padding(
                            top = topBarBottom + 8.dp,
                            start = horizontalBarInset + 16.dp,
                            end = horizontalBarInset + 16.dp,
                        ),
                    )
                }
            }

            // 5. 顶栏：容器淡入 300ms / 淡出 300ms；栏内按钮控件淡入 200ms / 淡出 300ms。
            PlayerChromeFade(
                visible = chromeVisible,
                kind = PlayerChromeFadeKind.Container,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth(),
            ) {
                PlayerChromeFade(
                    visible = chromeVisible,
                    kind = PlayerChromeFadeKind.Control,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { coordinates ->
                            topBarBottomPx = coordinates.positionInParent().y.roundToInt() +
                                coordinates.size.height
                        }
                        .padding(top = topBarInset, start = horizontalBarInset, end = horizontalBarInset),
                ) {
                    PlayerTopBar(
                        state = state,
                        castConnected = cast.castConnected,
                        castDeviceName = cast.active?.device?.name,
                        overflow = overflow,
                        onBack = {
                            touch()
                            handleBackAction()
                        },
                        onCast = { openCastPanel() },
                        onSettings = { toggleSettingsPanel() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // 5. 底栏：容器淡入 300ms / 淡出 300ms；栏内按钮控件淡入 200ms / 淡出 300ms。
            PlayerChromeFade(
                visible = chromeVisible,
                kind = PlayerChromeFadeKind.Container,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(),
            ) {
                PlayerChromeFade(
                    visible = chromeVisible,
                    kind = PlayerChromeFadeKind.Control,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = horizontalBarInset,
                            end = horizontalBarInset + sidebarBottomBarInset,
                            bottom = bottomBarInset,
                        ),
                ) {
                    PlayerBottomBar(
                        state = state,
                        seekingPositionMs = seekingPositionMs,
                        bufferedFraction = bufferedFraction,
                        overflow = overflow,
                        speedMenuOpen = speedMenuOpen,
                        moreMenuOpen = moreMenuOpen,
                        onTogglePlayPause = {
                            touch()
                            controller.togglePlayPause()
                        },
                        onScrubPreview = { preview -> seekingPositionMs = preview },
                        onSeekCommit = { targetMs ->
                            controller.seekTo(targetMs)
                            seekingPositionMs = null
                            interactionTick++
                        },
                        onSpeedChipClick = {
                            touch()
                            moreMenuOpen = false
                            speedMenuOpen = !speedMenuOpen
                        },
                        onSpeedMenuDismiss = { speedMenuOpen = false },
                        onSpeedSelected = { speed ->
                            controller.setSpeed(speed)
                            speedMenuOpen = false
                            interactionTick++
                        },
                        onMoreClick = {
                            touch()
                            speedMenuOpen = false
                            moreMenuOpen = !moreMenuOpen
                        },
                        onMoreDismiss = { moreMenuOpen = false },
                        onMoreSpeedClick = { openSpeedPopup() },
                        onMoreEpisodesClick = {
                            moreMenuOpen = false
                            toggleEpisodePanel()
                        },
                        onMoreCastClick = {
                            moreMenuOpen = false
                            openCastPanel()
                        },
                        onMoreSettingsClick = {
                            moreMenuOpen = false
                            toggleSettingsPanel()
                        },
                        onOpenPanel = { toggleEpisodePanel() },
                        onToggleFullscreen = {
                            touch()
                            val decision = controller.onFullscreenKey(isInMultiWindowMode)
                            applyOrientationRequest(decision.request)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // 6. 中央播放键（规格 §1.6 / §7）：位于顶/底栏之上、与侧边锁键同级；暂停时显示，
            // 控件淡入 200ms / 淡出 300ms（减少动画 0ms）；缓冲中且首帧已渲染时挂 20dp 环形角标。
            PlayerChromeFade(
                visible = showCentralPlayKey,
                kind = PlayerChromeFadeKind.Control,
                modifier = Modifier.align(Alignment.Center),
            ) {
                PlayerCentralPlayKey(
                    chromeMode = chromeForm,
                    showBufferingBadge = showBuffering,
                    onClick = {
                        touch()
                        controller.togglePlayPause()
                    },
                )
            }

            // 缓冲指示（双形态）：中央键不可见（播放中，或暂停但 HUD 占用等）时画面正中 32dp 白色转圈
            if (showBuffering && !showCentralPlayKey) {
                PlayerCenterBufferingIndicator(
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            // 6. 侧边锁键（规格 §1.7）：仅 Fullscreen 存在（含竖屏兜底），内嵌不提供锁定入口；
            // 未锁随 chrome 显隐；已锁只在唤出时显示 2s；点按切换锁定/解锁（与中央键同级，200/300）。
            if (state.phase == PlayerPhase.Fullscreen) {
                PlayerChromeFade(
                    visible = lockKeyVisible,
                    kind = PlayerChromeFadeKind.Control,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = horizontalBarInset + LOCK_KEY_START_INSET),
                ) {
                    PlayerLockKey(
                        locked = state.locked,
                        onClick = {
                            if (state.locked) {
                                touch()
                                lockKeyAwake = false
                                controller.toggleLock()
                            } else {
                                touch()
                                controller.toggleLock()
                            }
                        },
                    )
                }
            }
        }

        // 浮层三件套（规格 §5 / §7）：设置 / 选集换源 / 投屏 Sheet 共用自建
        // PlayerPanelScaffold，位于顶/底栏与中央键之上、轻提示与覆盖层之下；
        // 三者常驻组合以使关闭动画可播完（不可见且动画结束后不渲染任何内容）。
        PlayerSettingsPanel(
            visible = settingsPanelVisible,
            sidebar = isSidebarMode,
            volume = state.volume,
            brightness = effectiveBrightness,
            autoNextEpisode = state.autoNextEpisode,
            onVolumeChange = {
                touch()
                controller.setVolume(it)
            },
            onBrightnessChange = {
                touch()
                controller.setBrightness(it)
            },
            onAutoNextChange = { enabled ->
                touch()
                controller.setAutoNextEpisode(enabled)
            },
            onClose = onSettingsClose,
        )
        PlayerEpisodePanel(
            visible = episodePanelVisible,
            sidebar = isSidebarMode,
            state = state,
            onSelectLine = { index -> controller.selectLine(index) },
            onSelectEpisode = { index ->
                controller.selectEpisode(index)
                interactionTick++
            },
            onClose = onEpisodeClose,
        )
        PlayerCastSheet(
            visible = castSheetVisible,
            sidebar = isSidebarMode,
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
            onSelectDevice = castController::castTo,
            onRediscover = { openCastSheetWithPermission() },
            onRecast = { cast.active?.device?.let { device -> castController.castTo(device) } },
            onStop = castController::stop,
            onClose = onCastClose,
        )

        // 7. 手势 HUD（规格 §1.10 / §7）：位于浮层同级（与浮层互斥）、轻提示胶囊之下；
        // seek 用 SeekBubble（目标时间 + ±差值），亮度/音量用居中胶囊；
        // 拖动时实时更新，松手后停留 600ms 再淡出 200/300ms（锁定或覆盖层出现时不显示）。
        PlayerGestureHudHost(
            hud = if (state.locked || overlayVisible) null else gestureHud,
            modifier = Modifier.align(Alignment.Center),
        )

        // 8. 停止投屏后的轻提示胶囊（规格 §1.9 / §7）：位于浮层/HUD 之上、覆盖层之下；
        // 顶部居中（top = 顶栏底 + 12dp、start/end = 16dp）、不可点不可关；
        // 淡入 200ms / 淡出 300ms（减少动画 0ms）；锁定时不显示，覆盖层或投屏 Sheet
        // 出现时立即移除（覆盖层出现同时清空 castStopHint），不残留淡出。
        if (!state.locked && !overlayVisible && !castSheetVisible) {
            PlayerCastStopHintCapsule(
                hint = if (showCastStopHint) state.castStopHint else CastStopHint.None,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(
                        top = topBarBottom + 12.dp,
                        start = horizontalBarInset + 16.dp,
                        end = horizontalBarInset + 16.dp,
                    ),
            )
        }

        // 9. 三态覆盖层（规格 §5.7 / §7）：位于最上层（全部线路失败 > 单线路失败 > 播放结束）；
        // 统一黑 72% 遮罩 + 居中卡片，内容淡入 200ms / 淡出 300ms（减少动画 0ms）。
        PlayerOverlayHost(
            allLinesFailed = state.allLinesFailed,
            showError = state.showError,
            playbackEnded = state.playbackEnded,
            isLastEpisode = state.isLastEpisode,
            autoNextEpisode = state.autoNextEpisode,
            onRetryAndSwitch = {
                interactionTick++
                controller.retryAndSwitchLine()
            },
            onRetryCurrent = {
                interactionTick++
                controller.retryCurrent()
            },
            onReplay = {
                interactionTick++
                controller.replay()
            },
            onBack = onBack,
        )
    }
}

/** 手势松手后提示胶囊停留时长，让用户看清最终值再消失。 */
private const val GESTURE_HUD_LINGER_MILLIS = 600L

/** 停止投屏后的提示展示时长，到点自动消失（用户操作也会提前清除）。 */
private const val CAST_STOP_HINT_MILLIS = 3_000L

/** 播放中无操作后自动隐藏控制层的基准等待时间（另计系统无障碍推荐超时）。 */
private const val CONTROLS_AUTO_HIDE_MILLIS = 4_000L

/** 锁定态侧边锁键唤出后无操作自动隐去的等待时间（规格 §1.7 / §3.9）。 */
private const val LOCK_KEY_AUTO_HIDE_MILLIS = 2_000L

/** 进度刷新间隔：控制层显示当前播放位置的精度。 */
private const val PROGRESS_REFRESH_MILLIS = 500L

/** 横↔竖方向切换后的防抖时间：期间不应用反向方向。 */
private const val ORIENTATION_DEBOUNCE_MILLIS = 500L

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
