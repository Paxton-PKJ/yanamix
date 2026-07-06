# Fix Report：播放器交互与界面选项（手势开关 / overlay 显示项 / 长按加速）

- 日期：2026-07-06
- 关联：ADR-0038（引用 ADR-0037）；Stage 6 Plan v1.56
- 变更类型：中变更（设置子页面 + 播放器 overlay 行为 + 新增电池/时钟/缓冲速率能力接入）

## 背景

在 ADR-0037 移动端触摸手势落地后，用户要求把这些交互做成**可配置**，并补充 overlay 信息显示与长按加速：

1. 新增设置子页面「交互与界面选项」，含三组开关：
   - 手势组：左侧亮度滑动、右侧音量滑动、横向进度滑动（三个独立开关）；
   - overlay 显示组：缓冲速度、系统时间、剩余电量、logo（四个独立开关）；
   - 长按加速组：长按加速总开关、加速倍率调整条、长按时滑动可调倍率开关。
2. 把上述配置项接入播放器 overlay 实际行为。
3. 保证「安卓独占」功能（触摸手势、系统亮度/音量、电池）在桌面/TV 不显示其设置项。

## 实现要点

### 配置与持久化

`PlayerInteractionConfig`（shared/data commonMain）承载 10 个字段：`brightnessGestureEnabled` / `volumeGestureEnabled` / `seekGestureEnabled` / `showBufferSpeed` / `showSystemTime` / `showBattery` / `showLogo` / `longPressSpeedEnabled` / `longPressSpeedMultiplier`(Float, 默认 2.0) / `longPressSlideAdjustEnabled`。持久化沿用弹幕设置同款 config↔Dto 镜像 + `observeConfig()` 先发当前值再发后续变更。

### overlay 行为接入

配置经 `interactionOptions` 一路透传至 `PlayerOverlayContent`，据此门控手势层各分支、logo 显隐、以及 overlay 信息簇（`PlayerOverlayInfoCluster`，TopEnd 常驻）中缓冲速度 / 系统时间 / 电量三项文案的显隐。

### 平台能力（ADR-0037 空能力口径的延续）

沿用 ADR-0037「androidMain 提供能力对、desktop 传 null → common 据此隐藏」的模式，新增三类能力：

- **系统时间**：`rememberSystemTimeLabel(enabled)`，1s ticker；actual 用 `SimpleDateFormat("HH:mm", Locale.getDefault())`（无 kotlinx-datetime，走 expect/actual 墙钟）。桌面亦有实现（时钟非安卓独占）。
- **剩余电量**：`rememberBatteryPercent(enabled): Int?`。Android actual 监听 `ACTION_BATTERY_CHANGED` sticky broadcast（首次注册即返回当前值），`DisposableEffect` 按 `enabled` 注册/注销；desktop actual 返回 null（无电池能力接入，非防御兜底，是真实「该端无此能力」语义）。→ 桌面即使开开关也不显示电量，其设置项亦按平台档位隐藏。
- **缓冲下载速率**：见下节引擎接入。

### 长按加速

- 检测：在既有触摸手势 `AwaitPointerEventScope` 循环中，用**指针事件时基**的 `withTimeoutOrNull(longPressTimeoutMillis)` 与 touch-slop 循环竞速；长按触发后 `HapticFeedbackType.LongPress` 震动（commonMain 可用，桌面 no-op）。长按加速关闭时用哨兵 `Long.MAX_VALUE / 2` 表示「永不超时」。
- 倍率提交：长按开始经 `PlayerSpeedBoostController` 捕获并暂存当前速度与播放态，`setPlaybackSpeed(PlaybackSpeed)` 提交 boost 倍率；抬指恢复。`speedBoostActive` 标志隔离引擎回声 `SpeedChanged` 事件。引擎不支持变速（`!capabilities.supportsPlaybackSpeedChange`）时控制器自动为 null，功能隐藏。
- 长按时滑动调倍率：`longPressSlideAdjustEnabled` 开时，长按后水平滑动经纯函数 `longPressAdjustedMultiplier(base, dxPx, widthPx)` 映射（满屏宽 = `[MIN, MAX]` 全量程相对增量），HUD 用 `formatSpeedMultiplier` 显示「N.N×」。

### 引擎接入缓冲速率（本次新增）

`PlayerBufferingState` 已有共享字段 `downloadRateBytesPerSec: Long?`。两端 MPV 引擎新增订阅 mpv `cache-speed` 属性（int64 bytes/sec，`FormatInt64=4`，userdata=5）：

- **WindowsMpvEngine**（desktopMain）：`propertyEvent` 新增 `cache-speed` 分支；`paused-for-cache` 与 `cache-speed` 是两个独立异步属性事件，各自保留最新值（`lastBufferingActive` / `lastCacheSpeedBytesPerSec`），任一变更都合成含 `downloadRateBytesPerSec` 的完整 `PlayerBufferingState`。
- **AndroidMpvEngine**（androidMain）：同款处理，取 `event.longValue`。

overlay 侧 `formatDownloadRate` 按 1024 进制自动单位（B/s 取整、KB/s·MB/s 一位小数）显示；`showBufferSpeed` 开且 `downloadRateBytesPerSec` 非空时显示，数据为 null（该端未上报）即隐藏。

## 关于新增的数值与阈值（AGENTS 强制说明）

本次新增的以下常量均有客观依据，非拍脑袋防御：

| 常量 | 值 | 依据 |
|---|---|---|
| `LONG_PRESS_SPEED_MIN` / `MAX` | 1.0 / 5.0 | 长按加速倍率量程，产品交互需求（倍率条区间）；映射与夹取纯函数已单测 |
| `longPressSpeedMultiplier` 默认 | 2.0 | 长按加速常见默认倍率；用户可经倍率条调整（可配置项） |
| `cache-speed` userdata | 5 | 沿用引擎 ObservedProperty 递增编号既有约定 |
| 长按哨兵 `Long.MAX_VALUE / 2` | — | 表示「长按关闭时永不超时」，非隐藏截断；仅在开关关闭路径生效，不改成功路径 |

**未新增任何**无依据的固定超时、文本截断、条数上限、重试上限或静默降级。`formatDownloadRate` 对负值（不应出现）按 0 处理，属输入防御性归一化而非业务兜底，已在注释标注。

## 测试

- 新增 desktopTest 纯函数单测（`PlayerTouchGestureMathTest.kt`）：`longPressAdjustedMultiplier`（无位移保持基准 / 左右比例增量 / 上下界夹取 / 宽度非法回退）、`formatSpeedMultiplier`（一位小数 / 四舍五入）、`formatDownloadRate`（B/s·KB/s·MB/s 分段与进制）。
- 修复过程：`longPressNoDragKeepsBase` 首轮断言写错（`milli()` 已 ×1000，期望值应为 2000 而非 200），已改正。
- 构建验证（Windows `gradlew.bat`，`JAVA_HOME=Android Studio jbr`）：
  - `:shared:video-player:video-player-ui:desktopTest` → 64 项全通过；
  - `:shared:video-player:video-player-backend-mpv:desktopTest` 通过；
  - `:shared:video-player:video-player-backend-mpv:compileAndroidMain` 通过（两端引擎 cache-speed 改动编译无误）。

## 风险 / 待验证

- 电池 / 系统时间 / 缓冲速率的真机显示与刷新表现待 Android 真机验证（记入 stage-follow-ups）。
- mpv `cache-speed` 在不同源（本地文件 vs 网络流）下的取值语义（本地文件可能恒为极大值或 0）待真机观测，必要时再调显示口径。
- 长按加速手感（长按阈值、滑动灵敏度、与既有 seek 手势的方向锁竞争）待真机验证。
