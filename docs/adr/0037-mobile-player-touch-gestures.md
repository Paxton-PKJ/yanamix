# ADR-0037：移动端播放器 overlay 触摸手势（进度/亮度/音量）

- 状态：Accepted
- 日期：2026-07-06
- 关联：[[0026-stage-6-player-stats-overlay]] · [[0027-stage-6-player-fullscreen]] · [[0029-stage-6-player-episode-navigation]]
- 变更类型：中变更（触摸输入模型 + 播放器 overlay 行为 + 新增 androidMain 平台副作用；不推翻既有架构、不跨多个 Stage）

## Context

播放器 overlay（`PlayerOverlayContent`，commonMain）此前仅提供点按控件：进度条 `Slider`、播放/暂停、轨道菜单、选集抽屉等。移动端（`InputProfile.Touch`）缺少主流播放器常见的「全屏拖动」手势：

- 水平拖动屏幕拉动进度；
- 左半屏竖向拖动调屏幕亮度；
- 右半屏竖向拖动调音量。

需求还要求亮度/音量条显示在**对侧**半屏（左调亮度→右显条、右调音量→左显条），并在拖动时给出可视反馈。

约束与既有事实：

- overlay 是 commonMain 共享内容，桌面/Android 共用；平台差异经 `LocalInputProfile` 分档（`Touch`/`Pointer`/`Remote`）。
- `MediaPlayer` API（video-player-api）**不含**音量/亮度能力，且不应为此扩展——音量/亮度是「设备/窗口」副作用，与「播放器命令」正交。
- Android 侧调节系统音量（`AudioManager` STREAM_MUSIC）与窗口亮度（`Activity.window.attributes.screenBrightness`）都**无需权限**；桌面端无等价的"应用内亮度/音量覆盖"语义。
- 平台注入缝是 androidMain 的 `AndroidPlayerSurfaceContent`（已在此装配 `PlayerOverlayContent`），**不是** `PlatformPlayerSurfaceContent` 的 expect/actual 签名，也不是 `VideoPlayerUi`。

## Decision

### 1. 手势仅 Touch 档位生效

手势层挂在 overlay 根 Box 上，仅当 `LocalInputProfile.current == InputProfile.Touch` 且当前无展开菜单（`menuExpanded == false`）时启用。`Pointer`（桌面鼠标）保留既有「移动/按下唤醒控件 + 双击全屏」；`Remote`（TV）不启用（遥控体验后续 TV 阶段处理）。

原通用唤醒观察者（`Move`/`Press` → 唤醒控件）按档位收敛：Touch 不在此唤醒，改由 Touch 专用手势层区分「点按唤醒」与「拖动只显 HUD、不弹控件」。

### 2. 亮度/音量作为 androidMain 平台副作用，经可选参数注入 common

`PlayerOverlayContent` 新增 4 个末尾可选参数（默认 `null`）：

```
brightnessFraction: Float? = null,
onBrightnessChange: ((Float) -> Unit)? = null,
volumeFraction: Float? = null,
onVolumeChange: ((Float) -> Unit)? = null,
```

- androidMain 的 `AndroidPlayerSurfaceContent` 用 `rememberWindowBrightnessController()` / `rememberSystemVolumeController()` 构造「当前归一化值 + 提交回调」并注入。
- desktop 不传（保持 `null`）→ common 层据此**不启用**对应竖向手势（水平 seek 与 `InputProfile` 一致地对桌面本就不启用）。
- **不改** `MediaPlayer` API、**不改** `PlatformPlayerSurfaceContent` expect/actual 签名、**不改** `VideoPlayerUi`。所有调用点均用命名参数，末尾追加可选参数安全。

### 3. 手势映射语义

- **方向锁**：`awaitFirstDown` → `awaitTouchSlopOrCancel`，按越过 slop 后首段位移主轴锁定：`|dx| >= |dy|` 记横向 seek，否则纵向；纵向再按**落点** x（`< 0.5` 左半屏=亮度，否则右半屏=音量），50/50 无死区。
- **水平 seek**：满屏宽 = 整片时长的**比例**映射（向右为正），拖动中只更新居中预览 HUD（目标/总时长/带符号增量），**抬指时**提交一次绝对目标（镜像进度条 `onValueChangeFinished`：mpv 原生取消在途 seek 直接跳转）。总时长未知（`duration <= 0`，直播/未就绪，与进度条 `enabled` 一致）时该手势**置惰**：消费事件但不预览、不提交、不显 HUD。
- **竖向亮度/音量**：满屏高 = 整段量程的**相对**增量（向上滑增大），拖动中**实时**提交（所见即所得）。对应控制器缺席（fraction 为 `null`）时同样置惰。
- **点按**：未越过 slop 便抬指 → 唤醒控件（唯一唤醒路径；拖动不唤醒，满足"拖动只显 HUD、不弹控件"）。

### 4. HUD 展示

- 亮度/音量条各自**居中于对侧半屏**（屏幕左右两半 `weight(1f)`，条落在与调节侧相反的半屏中央）：图标 + 竖向轨（底部填充表示当前量）+ 百分比，纯样式无胶囊底。
- 水平 seek 预览居中显示「目标 / 总时长」+ 带符号增量。
- HUD 可见性**严格等于「拖动进行中」**：越过 slop 出现、抬指/取消即隐藏。**不引入任何 linger 计时器或残留时长阈值**（遵守 AGENTS「禁止无依据的时间阈值」）。

### 5. 亮度仅会话、音量压制系统 HUD

- 亮度只覆盖**当前 Activity 窗口** `screenBrightness`（不写系统设置、无需权限）；退出播放器时 `onDispose` 恢复为 `BRIGHTNESS_OVERRIDE_NONE`（-1，跟随系统），不持久化本次调整。
- 音量走 `AudioManager.setStreamVolume(STREAM_MUSIC, index, flag = 0)`，`flag = 0` 压制系统音量 HUD，改由 overlay 自绘音量条。

## Consequences

正面：

- 手势逻辑集中在 commonMain overlay，平台仅注入两个能力对；桌面零改动、零风险。
- 纯映射函数（`seekTargetMillis` / `verticalAdjustFraction` / `formatSignedClock`）可单测，与既有 `playerOverlayMenu*Position` 纯函数同款。
- 未触碰 `MediaPlayer` API / expect-actual 契约，向后兼容。

代价 / 风险：

- 真机手势手感（slop、比例映射灵敏度、对侧条位置）需真机验证（见 Stage 6 Follow-ups）。
- 音量种子值不监听硬件音量键外部变化，拖动起点可能短暂陈旧（后续可加 `ContentObserver`，记入 Follow-ups）。
- 自动亮度等场景 `SCREEN_BRIGHTNESS` 键可能缺失，UI 起点回退 0.5（不影响真实系统亮度，见 fix-report）。

## Follow-ups

- 真机验证移动端三类手势的方向锁、比例灵敏度、对侧条与 seek 预览显示、亮度会话恢复、音量 HUD 压制（记入 `docs/stage-follow-ups.md` Stage 6）。
- TV/遥控档位的等价交互（若需要）留待 TV 深化阶段。
- 评估音量硬件键外部变化的 `ContentObserver` 同步。
