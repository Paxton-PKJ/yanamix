# ADR-0038：播放器交互与界面选项（手势开关 / overlay 信息展示 / 长按加速）

- 状态：Accepted
- 日期：2026-07-06
- 关联：[[0037-mobile-player-touch-gestures]] · [[0026-stage-6-player-stats-overlay]] · [[0029-stage-6-player-episode-navigation]] · [[0014-mpv-as-default-backend]]
- 变更类型：中变更（新增设置子页 + 播放器交互配置领域模型 + overlay 行为/展示扩展 + 引擎新增 cache-speed 观察；不推翻既有架构、不跨多个 Stage）

## Context

ADR-0037 为移动端 overlay 落地了三类全屏拖动手势（进度/亮度/音量），但它们**恒定开启**、不可关闭，且 overlay 未提供任何可配置的信息展示项。本次需求在设置中新增「交互与界面选项」子页，把交互行为收敛为**用户可控开关**，并扩展 overlay 的信息展示与快捷交互：

1. **三个滑动手势开关**：左侧亮度、右侧音量、横向进度——逐项开关，对应 ADR-0037 的三类手势。
2. **四个 overlay 展示开关**：缓冲速度、系统时间、剩余电量、是否显示 logo。
3. **长按加速**：主开关 + 倍率调整条 + 「长按时滑动可调倍速」开关。
4. **安卓独占项在其他端不显示**：亮度/音量手势、剩余电量属于 `InputProfile.Touch` / Android 设备能力，桌面/TV 端**连设置项都不出现**。

约束与既有事实：

- 配置持久化沿用弹幕设置既有模式（config data class ↔ `@Serializable ...Dto`，`observeConfig()` 先发当前值再续发变更），不引入新的持久化机制。
- overlay 是 commonMain 共享内容；平台差异经 `LocalInputProfile` 分档、以及 ADR-0037 确立的「androidMain 注入可选能力参数、desktop 传 `null` 即隐藏」缝。
- 剩余电量、系统时间是**设备/平台能力**，与 ADR-0037 的亮度/音量同构：Android 有真实数据源，桌面当前无等价能力 → 复用「null 能力即隐藏」口径，**不**为此扩展 `MediaPlayer` API。
- 缓冲速度来自播放引擎（mpv `cache-speed` 属性），属于**播放状态**而非设备副作用，应经 `PlayerBufferingState` 契约上报。

## Decision

### 1. 交互配置领域模型 `PlayerInteractionConfig`（10 字段）

在 data 层新增 `PlayerInteractionConfig`（commonMain）及其 `@Serializable` DTO，字段：

```
brightnessGestureEnabled: Boolean       // 左侧亮度滑动手势
volumeGestureEnabled: Boolean            // 右侧音量滑动手势
seekGestureEnabled: Boolean              // 横向进度滑动手势
showBufferSpeed: Boolean                 // overlay 显示缓冲速度
showSystemTime: Boolean                  // overlay 显示系统时间
showBattery: Boolean                     // overlay 显示剩余电量
showLogo: Boolean                        // overlay 显示 logo
longPressSpeedEnabled: Boolean           // 长按加速主开关
longPressSpeedMultiplier: Float = 2.0f   // 长按加速倍率
longPressSlideAdjustEnabled: Boolean     // 长按时滑动可调倍速
```

持久化与 `observeConfig()` 语义镜像弹幕设置；经 `PlayerRoute` 注入 overlay。

### 2. 手势开关：三类手势逐项受配置门控

ADR-0037 的三类手势不再恒定开启，改由 `PlayerInteractionConfig` 逐项门控：

- 横向 seek ← `seekGestureEnabled`
- 左半屏亮度 ← `brightnessGestureEnabled`
- 右半屏音量 ← `volumeGestureEnabled`

关闭某项时该方向手势**置惰**（与 ADR-0037 既有的「能力缺席即置惰」同款路径：消费/不消费一致，不预览、不提交、不显 HUD）。桌面端本就无 Touch 手势，不受影响。

### 3. overlay 信息展示：能力对齐 ADR-0037 的「null 即隐藏」

overlay 右上角新增常驻信息簇 `PlayerOverlayInfoCluster`，按开关与数据可用性组合展示：

- **系统时间** ← `showSystemTime`，经 `rememberSystemTimeLabel(enabled)`（expect/actual，1s 定时器，`SimpleDateFormat("HH:mm")`）。无 kotlinx-datetime 依赖，走各端 JVM 时钟。
- **剩余电量** ← `showBattery` **且** `batteryPercent != null`。`rememberBatteryPercent(enabled)` expect/actual：Android 用 `ACTION_BATTERY_CHANGED` sticky broadcast（`DisposableEffect` 按 `enabled` 注册/注销，首帧即得当前值）；desktop 返回 `null`（无电量能力）→ 该端连开关生效也无数据，自然隐藏。
- **缓冲速度** ← `showBufferSpeed` **且** `downloadRateBytesPerSec != null`（见决策 5）。
- **logo** ← `showLogo` 控制既有 `logoUrl` 的展示。

`batteryPercent: Int?` 经 `PlatformPlayerSurfaceContent` expect/actual 与 `VideoPlayerUi` 逐层透传（Android actual 计算并注入，desktop actual `@Suppress("UNUSED_PARAMETER")` 忽略），最终进 `PlayerOverlayContent`。**不改** `MediaPlayer` API。

**安卓独占项的设置可见性**：设置子页对亮度手势、音量手势、剩余电量开关按 `LocalInputProfile.current == InputProfile.Touch` 门控——非 Touch 端**不渲染这些设置项**，满足「安卓独占功能在其他端不显示其设置项目」。

### 4. 长按加速

- **长按检测**：`awaitFirstDown` 后，用 `AwaitPointerEventScope.withTimeoutOrNull(longPressTimeoutMillis)`（pointer-event 时基，非 kotlinx.coroutines）竞速 touch-slop 循环；`longPressSpeedEnabled` 关闭时以哨兵 `Long.MAX_VALUE / 2` 表「永不超时」。触发时 `performHapticFeedback(LongPress)`（commonMain，可用；desktop 无操作）。
- **加速执行**：`PlayerSpeedBoostController(onStart/onAdjust/onEnd)` 捕获并在结束时恢复 boost 前的倍速与播放态；仅当 `player.capabilities.supportsPlaybackSpeedChange` 为真时装配，否则 `null`（自动隐藏该能力）。经 `MediaPlayer.setPlaybackSpeed(PlaybackSpeed)` 提交；`speedBoostActive` 标志隔离引擎 `SpeedChanged` 回声。
- **滑动调倍速** ← `longPressSlideAdjustEnabled`：长按中水平滑动经纯函数 `longPressAdjustedMultiplier(base, dxPx, widthPx)` 映射，满屏宽 = `[LONG_PRESS_SPEED_MIN=1.0f, LONG_PRESS_SPEED_MAX=5.0f]` 全量程相对增量，结果夹取。HUD 经 `formatSpeedMultiplier` 显示「N.N×」。
- **倍率区间** `[1.0, 5.0]` 有依据：倍速下限 1.0（加速不应减速）、上限取常见播放器长按加速上限；写入代码注释与 fix-report。

### 5. 缓冲速度：引擎经 `PlayerBufferingState.downloadRateBytesPerSec` 上报

- 契约：`PlayerBufferingState` 新增 `downloadRateBytesPerSec: Long? = null`（video-player-api，向后兼容默认 null）。
- Windows/Android 两端 mpv 引擎新增观察 `cache-speed`（`FormatInt64`，int64 bytes/sec，userdata=5）。因 `cache-speed` 与 `paused-for-cache` 是两个**独立异步**属性事件，引擎各保留最新值（`lastBufferingActive` / `lastCacheSpeedBytesPerSec`），任一变更时合成完整 `PlayerBufferingState`。
- 展示经纯函数 `formatDownloadRate(bytesPerSec)`：1024 进制自动单位（B/s 取整，KB/s·MB/s 一位小数）。
- 未上报该属性的后端（`downloadRateBytesPerSec == null`）→ overlay 不显缓冲速度，与「null 即隐藏」一致。

### 6. i18n

新增设置子页文案经 `localizedAppText(simplifiedChinese=, english=)`（遵循 `AppLanguageSettings.lockedDisplayLanguage`）。overlay 上的电量「N%」、速率「N.N MB/s」、倍率「N.N×」、时钟「HH:mm」为纯数字/符号指示，语言中立，**不**做本地化。既有硬编码中文不改。

## Consequences

正面：

- 交互行为全部收敛为用户可控开关；ADR-0037 手势由「恒开」升级为「可关」，无回归。
- 电量/系统时间沿用 ADR-0037 的「null 能力即隐藏」缝，桌面零改动；缓冲速度经既有 `PlayerBufferingState` 契约，未触碰 `MediaPlayer` API。
- 长按倍率映射与格式化均为纯函数（`longPressAdjustedMultiplier` / `formatSpeedMultiplier` / `formatDownloadRate`），desktopTest 覆盖。
- 安卓独占项按 `InputProfile` 门控设置可见性，跨端体验干净。

代价 / 风险：

- 长按加速依赖后端 `supportsPlaybackSpeedChange`；不支持的后端自动隐藏该能力（非静默失败，是能力缺席）。
- 电量 sticky broadcast 首值依赖系统，真机需验证注册/注销时机与 `enabled` 联动。
- 长按倍率上限 5.0 为经验取值，做成常量便于后续调整（见 fix-report）。
- 真机需验证长按触发时机、滑动调速手感、缓冲速度在弱网下的刷新表现（记入 `docs/stage-follow-ups.md`）。

## Follow-ups

- 真机验证：手势开关逐项生效、长按加速触发与滑动调速、电量/系统时间/缓冲速度展示、logo 开关（记入 `docs/stage-follow-ups.md` Stage 6）。
- 评估长按倍率上限是否需做成设置项细粒度可调。
- 评估其他后端（如 mediamp）是否上报等价的下载速率，以统一缓冲速度展示。
