# Fix Report: 弹幕随窗口尺寸等比缩放（不调整字号）

## Background

ADR-0035 上线后口径：弹幕字体切换/粗体即时生效、且任何设置变更不影响已显示弹幕布局（见
`danmaku-font-bold-immediate-effect.md`）。在此基础上用户进一步要求：**弹幕渲染大小应当随窗口尺寸缩放一起缩放，但不调整字号**——即拖大/缩小窗口时弹幕整体按比例变大变小，`fontScale`（字号滑块）保持原职责不动。

`/grilling` 拷问后确定的口径见下方「决策」。

## 现状（改动前）

- `DanmakuHost.Canvas` 是 `fillMaxSize`，`onDraw` 把 `size.width/height`（物理 px）直传 `setHostSize`。
- 字号 `BASE_FONT_SIZE(24) × fontScale` 经 `.sp` → 随**显示 density** 缩放，但**不随窗口 resize**。
  后果：弹幕在跨 DPI 显示器上占窗口比例恒定，但**窗口 resize 时相对越来越偏大/偏小**（小窗里弹幕巨大挡画面、大窗里弹幕细小不可读）。
- 滚动速度已与 `hostWidth` 成比例 → 过屏时间已 resize 稳定；但字号/轨道高度未 resize → 几何不对称。

## 决策（`/grilling`）

| 维度 | 决策 |
|---|---|
| 参考高度（scale=1） | `1080.dp`（主流视频高度，1080p 全屏 density=1 时与今天完全一致 → 上线零回归） |
| 驱动维度 | **高度**：`s = hostHeightDp / 1080`（轨道/显示区域本就按高度算） |
| 实现方式 | **渲染变换**：状态机跑「设计坐标系」，`onDraw` 用 `DrawScale.scale(s)` 映射回物理 px。纯尺寸 resize（同比例）下设计高不变 → 轨道数不变 → 零重排、零 rebook、零缓存失效，仅 `s` 平滑变。 |
| 设计坐标系口径 | **设计 dp**（数字 24/4/48 兼容现有公式） |
| density 归一 | `s` 用 `hostHeightDp`（= 物理 px / density），与 `.sp` 体系一致、不被二次放大 |
| 上下限 | **不设**（线性；用户已有 `fontScale` 0.5–2.0 兜底） |
| 轨道高度/间距 | **×density**（与 `.sp` 字号同口径，修复 HiDPI 上 `trackHeight < 字高` 的潜在轨道重叠） |
| 描边 strokeWidth | **×density 再被 scale(s)**（与字号同口径；跨 DPI 与跨窗口描边/字号比例恒定） |

参考高度选 1080 而非「视频原始高度」的理由：`PlayerMedia`/overlay 不暴露/不使用视频原始尺寸，overlay
覆盖整个 surface（含黑边），「视频原始高度」会把本问题和「弹幕应只在视频画面内」搅在一起，影响面大、属另一回事。

## Change

### `DanmakuHost.kt`

- `LocalDensity.current` 取 density；`onDraw` 算 `hostHeightDp = size.height/density`、`hostWidthDp = size.width/density`、
  `s = hostHeightDp / DESIGN_HEIGHT_DP(=1080)`。
- `setHostSize(hostWidthDp, hostHeightDp, density.density)` 传**设计 dp** + density。
- `s <= 0` 跳过绘制（防退化尺寸）。
- `drawDanmaku` 整体包进 `scale(s, s, Offset.Zero){...}`，**所有坐标在设计坐标系计算，scale 只在末尾施加**。
- 新增 `private const val DESIGN_HEIGHT_DP = 1080f`。
- `drawDanmaku` 多收 `density: Float` 参数；`strokeWidth` ×density 进 `Stroke(width=)`。
- `fontKey`（渲染缓存 key）**不含 `s`** → 纯 resize 不重测 layout（jank 零）。

### `DanmakuHostState.kt`

- 新增 `density: Float` 字段（`setHostSize` 同步更新）。
- `setHostSize(width, height, density)`：宽高是设计 dp；`sizeChanged || densityChanged` 时 `recomputeTrackMetrics`
  （纯 resize 同比例下设计高不变 → `recomputeTrackMetrics` 内 eq 判断跳过替换分配器 → 不重排）。
- `trackHeightPx() = (BASE_FONT_SIZE×fontScale + TRACK_GAP)×density`。
- `blockingDurationMs` 内 `TRACK_HORIZONTAL_GAP` ×density。
- `rollingPxPerSec()` 注释更新为「设计 dp/s」（公式不变；onDraw 的 scale 使其与字号同比例缩放，过屏时间仍 ~8s 基准）。

`measureSingleLine`/`renderCache` 不变：`fontSize = (BASE_FONT_SIZE×fontScale).sp` 自带 density，缓存 key 不含 `s`。

## 关键不变量（resize 体验）

- 给定显示器 density 恒定 → 设计高 `hostHeightDp = size.height/density`，**同比例 resize 时设计高不变** →
  轨道数不变 → 不重排、不 rebook、缓存不失效，只有 `s` 平滑变 → 缩放平滑、无抖。
- 窗口形变（比例变化）：设计宽变 → 滚动速度按比例自适应（过屏时间仍 ~8s 基准），轨道数（按高度）仍不变 → 不重排。
- `fontScale`/`displayAreaRatio` 变更仍走既有 `rebookVisibleIntoAllocator`（已显示弹幕保原轨道）。

## Limits / Guards

- **未新增**任何超时、长度/条数/重试上限、截断、降级或静默回退。
- `s <= 0` 跳过绘制：退化尺寸（设计高 ≤ 0，如 surface 尚未测量）下不绘制、不抛异常，是 drawPhase 的客观边界
  （`size.height/density` 为 0 时 scale 无意义），非新增行为限制。
- density 切换（窗口跨屏拖动）会改 density → 触发 `recomputeTrackMetrics` 重算轨道数。这是 density 真实变化的
  客观结果（HiDPI 切换本应改变布局），`rebookVisibleIntoAllocator` 未在此路径调用——`setHostSize` 是 drawPhase
  写状态机、不应在此再写 `visibleDanmaku`（与既有「setHostSize 只 recompute 不 relayout」口径一致）。跨屏场景
  极罕见且属「窗口物理环境变化」，预存在行为，不在本次「设置即时生效」范围。
- HiDPI 上 trackHeight 由「裸常量」改为 «×density» → 轨道数变少（从可能重叠 → 正常布局）。这是修复 density>1
  时的潜在轨道重叠，density=1 时与历史完全一致。视觉上 HiDPI 全屏会显示更少轨道，属正确化。

## Test Plan

- `:shared:danmaku:danmaku-ui:compileKotlinDesktop` → `BUILD SUCCESSFUL`
- `:app:android-mobile:compileDebugKotlin`（含 `:shared:danmaku:danmaku-ui:compileAndroidMain` 实际重编）→ `BUILD SUCCESSFUL`
- Windows / Android 真机冒烟（待用户复测）：
  - 1080p@100% 全屏 → 弹幕尺寸/布局与改动前完全一致（零回归）。
  - 拖大/缩小窗口 → 弹幕整体按比例缩放；字号滑块仍独立生效（`fontScale` 不变）。
  - 纯 resize（同比例）→ 已显示弹幕**不跳轨、不重排**，平滑缩放。
  - HiDPI（150%/200%）全屏 → 轨道不再因 trackHeight<字高 而重叠。
  - 切字体/粗体/类型/字号/显示区域 → 既有即时生效 + 不重排口径不变。
