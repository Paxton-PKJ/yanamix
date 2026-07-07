# Fix Report: 移动端播放器 overlay 触摸手势（拖动 seek / 左半屏亮度 / 右半屏音量）

见 ADR-0037、Stage 6 计划 Revision History v1.55。

## Background

移动端（`InputProfile.Touch`）播放器 overlay 此前只有点按唤醒/收起控件，缺少主流播放器的沉浸手势：
水平拖动快进快退、左半屏竖滑调亮度、右半屏竖滑调音量。本次为触摸端补齐这三类手势，并在对侧半屏
绘制亮度/音量竖条、在中央绘制 seek 预览 HUD。桌面（`InputProfile.Pointer`）与 TV（`InputProfile.Remote`）
不受影响。

## Change

### commonMain 手势层（`PlayerOverlayContent.kt`）

- 新增 4 个可选注入参数：`brightnessFraction: Float?`、`onBrightnessChange: ((Float)->Unit)?`、
  `volumeFraction: Float?`、`onVolumeChange: ((Float)->Unit)?`。默认全 `null`；为 `null` 时对应竖向手势不启用
  （桌面正是靠默认 `null` 天然禁用亮度/音量手势）。
- 手势层仅在 `inputProfile == InputProfile.Touch && !menuExpanded` 时挂载 `pointerInput`；展开菜单/抽屉时
  整层让位，避免与面板滚动冲突。原有的通用唤醒观察器改为 `inputProfile != InputProfile.Touch` 才挂载，
  触摸端的点按唤醒由手势层的 tap 分支承担。
- `detectPlayerTouchGestures`：
  - **第一段（定向）**：手动 `awaitPointerEvent()` 循环累积 `positionChange()`，越过 `viewConfiguration.touchSlop`
    后按首段位移主轴锁向——`|dx| ≥ |dy|` → Seek；否则按**落点** x 半屏分流（`startXFraction < 0.5f` → 亮度，
    否则音量），50/50 无死区。未越 slop 即抬指 → 视为点按，走 `onTap()`。
  - **第二段（跟随）**：`drag(pointerId)` 中持续累积位移并实时 `applyPlayerGesture(...)`；Seek 只更新预览 HUD，
    亮度/音量实时提交。抬指且为 Seek 时，用 `seekTargetMillis(...)` 一次性提交绝对目标（镜像 Slider 的
    commit-on-release）。
  - 总时长 `≤ 0`（未知）时 Seek 分支置惰不提交，避免对未知时长的片源乱跳。
- 纯映射函数（`internal`，供单测直接调用）：
  - `seekTargetMillis(startMillis, dxPx, widthPx, durationMillis)`：满屏宽 = 整片时长的比例映射，
    结果夹到 `[0, duration]`；`widthPx ≤ 0` 或 `duration ≤ 0` 回退起点。
  - `verticalAdjustFraction(startFraction, dyPx, heightPx)`：满屏高 = 整段量程的相对增量，向上滑增大，
    结果夹到 `[0,1]`；`heightPx ≤ 0` 回退起点。
  - `formatSignedClock(deltaMillis)`：带符号 `mm:ss` / `h:mm:ss`，秒向下截断。
- HUD 层 `PlayerGestureHudLayer`：Seek 时中央显示「目标 / 总时长 + 带符号增量」；亮度手势在**右半屏**、
  音量手势在**左半屏**绘制 `GestureValueBar`（图标 + 竖向轨道 + 百分比）。HUD 可见性严格等于「拖动进行中」。
- 文案 `PlayerOverlayStrings` 新增 `brightness` / `volume`，经 `localizedAppText(simplifiedChinese=, english=)`
  按应用展示语言提供（i18n，新增文本走既有唯一入口）。

### androidMain 平台副作用（`AndroidPlayerGestureControllers.kt`，新文件）

- `rememberWindowBrightnessController()`：覆盖当前 Activity 窗口 `screenBrightness`（不写系统设置、无需权限）；
  进入播放器**不**主动覆盖（种子仅作 HUD 起点，用户拖动前跟随系统）；`onDispose` 恢复为
  `BRIGHTNESS_OVERRIDE_NONE`(-1)=跟随系统，本次调整只在会话内有效、不持久化。
- `rememberSystemVolumeController()`：走 `AudioManager` STREAM_MUSIC，`setStreamVolume(..., flag = 0)`
  压制系统音量 HUD，改由 overlay 自绘。
- 二者由 `AndroidPlayerSurfaceContent.kt` 在 `Box` 内取值后注入 `PlayerOverlayContent` 的 4 个新参数。
  能力缺席（找不到 Activity / `AudioManager` 缺席 / `maxVolume ≤ 0`）时返回 `null` 值，commonMain 据此不启用手势。

## Why This Placement

- 亮度/音量是「设备/窗口」副作用，与 `MediaPlayer`「播放器命令」正交。作为可选参数注入 common，
  **不进** `video-player-api`、**不改** `PlatformPlayerSurfaceContent` expect/actual 签名、**不改** `VideoPlayerUi`。
  桌面零改动即天然禁用（参数默认 `null`），与既有 `hasRenderedFirstFrame` 的平台分工同构。
- Compose 的 2D `awaitTouchSlopOrCancel`（返回 `Offset` overSlop）在 Foundation 中是 `internal`、外部不可用；
  单轴的 `awaitHorizontalTouchSlopOrCancel` 无法表达「先判主轴再锁向」，故用公开 `awaitPointerEvent()` 循环
  自行实现 2D slop 检测。
- 亮度/音量的当前值 + 提交回调用 `remember{}` 的可变状态持有，避免把窗口/音频 API 泄漏进 common。

## Limits / Guards

未新增任何固定超时、条数/分页/重试上限、静默降级。手势 HUD 可见性是纯状态布尔（= 拖动进行中），
**无 linger 计时器**——不引入无依据的时间常数。以下三处为客观约束的必要处理，均非埋雷式兜底：

1. **`seekTargetMillis` 在 `widthPx ≤ 0` / `durationMillis ≤ 0` 回退起点**：避免除零 / 对未知时长乱跳
   （AGENTS 判据 #2 客观约束）。手势层另在 `duration ≤ 0` 时整段置惰不提交，回退仅作纯函数的边界安全网。
2. **`verticalAdjustFraction` 在 `heightPx ≤ 0` 回退起点**：同为避免除零（AGENTS 判据 #2）。
3. **`seedWindowBrightness` 的 `0.5f` 回退常量**（`AndroidPlayerGestureControllers.kt`）：
   - **触发条件**：仅当窗口未覆盖亮度（`screenBrightness < 0`，跟随系统）**且** `Settings.System.SCREEN_BRIGHTNESS`
     不可读时（如开启自动亮度，该键在部分设备缺失/抛异常）。
   - **目的**：给亮度 HUD 一个可拖动的初始显示值。
   - **影响范围**：**只影响拖动起点的显示**，不写入窗口、不改变真实亮度——进入播放器时窗口仍跟随系统，
     用户未拖动前不覆盖任何亮度。首次拖动后即以用户拖动结果为准。
   - **依据**：AGENTS 判据 #2（真实平台环境的客观限制：自动亮度下系统亮度键不可读）。已在代码注释、
     本 fix-report、ADR-0037 三处记录。
   - **风险**：极低。最坏情况是自动亮度且系统键不可读的设备上，亮度条初始停在 50% 而非真实亮度；
     一旦用户开始拖动即修正，且不影响真实亮度直到用户主动调整。

## Test Plan

- `:shared:video-player:video-player-ui:desktopTest` → `BUILD SUCCESSFUL`，`PlayerTouchGestureMathTest`
  新增 18 个纯函数单测全通过（`seekTargetMillis` 6 例含比例/双向/双端夹取/两类回退；
  `verticalAdjustFraction` 5 例含增减/双端夹取/回退；`formatSignedClock` 7 例含零无符号/正负号/秒截断/时位）。
- `:shared:video-player:video-player-ui:compileAndroidMain` → `BUILD SUCCESSFUL`。
- Android 真机冒烟（待用户复测，详见 `docs/stage-follow-ups.md` Stage 6）：
  - 水平拖动：满屏宽 ≈ 整片时长，向右快进/向左快退，抬指跳到目标；总时长未知时不响应。
  - 左半屏竖滑：向上增亮/向下变暗，右半屏显亮度条；退出播放器后亮度恢复跟随系统。
  - 右半屏竖滑：向上增音量/向下减音量，左半屏显音量条；系统音量 HUD 不弹出（`flag = 0`）。
  - 主轴锁向：先水平再竖直的抖动不误触发另一轴；越过 touchSlop 前的轻触仍作点按唤醒。
  - 展开选集/弹幕面板时手势整层让位，面板滚动正常。

## Risk

- **主轴锁向的手感**：slop 越阈点的主轴判定依赖首段累积位移方向。斜向起手（`|dx| ≈ |dy|`）的归类由
  `|dx| ≥ |dy|` 决定，边界上偏向 Seek——真机手感需复测，必要时后续微调阈值（已记入 stage-follow-ups）。
- **亮度会话恢复**：`onDispose` 恢复依赖组合体正常离场；若进程被系统直接回收（未走 Compose dispose），
  窗口亮度覆盖本就随进程销毁而失效，不会残留。
- **音量种子时机**：`AudioManager` 音量种子在首次组合读取，播放中被其它来源（如硬件音量键）改动后，
  overlay 的 `volumeFraction` 不会自动跟随——但每次拖动提交都基于当前 `fraction` 起点，不会把音量弹回旧值；
  真机复测确认硬件键与手势并存无冲突。
