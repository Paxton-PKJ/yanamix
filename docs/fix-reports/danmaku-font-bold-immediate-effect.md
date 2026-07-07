# Fix Report: 弹幕设置即时生效 + 不影响已显示弹幕布局

## Background

ADR-0035 引入弹幕字体切换 + 粗体开关，设计口径为「即时生效」（ADR-0035 §8）。实测两个问题：

1. 切换字体 / 开关粗体后，**已显示弹幕的字形/字重不改变**（看似不生效）。
2. 切换时**部分弹幕位置突然调整**（垂直跳轨）。

用户进一步强调通用要求：**修改任何 overlay 弹幕设置，都要对已显示弹幕立即生效，且不能影响弹幕已有布局**（不重排、不跳位）。

## Root Cause

### 症状 1（字体/粗体不对已显示弹幕生效）：重组不传播

`rememberPlayerDanmakuController` 是一个**可重启作用域**。它内部读 `danmakuState.config` 派生 `fontFamily`/`bold`，
塞进返回的 `danmakuContent` lambda。但 `PlayerRoute` 只持有 `danmakuController` 的**返回值**（非快照状态），
并不直接读 `danmakuState.config`。所以当 `danmakuState.config` 变化时：

- `rememberPlayerDanmakuController` 自己会重组 → 产出新的 `danmakuContent` lambda；
- 但 `PlayerRoute` 作用域**不会**重组 → `danmakuController` 引用不换 → `VideoPlayerUi` 一直调用**旧 lambda**
  → `DanmakuHost` 永远收不到新的 `fontFamily`/`bold` 参数。

这解释了「只有字体/粗体不生效」：其它配置（字号/透明度/速度/描边/颜色/繁简…）之所以即时，是因为
`DanmakuHost` / `drawDanmaku` **内部直接读 `state.config`**（drawPhase + composition），不走参数；唯字体/粗体
因 `danmaku-ui` 不依赖 `data`、无法在内部解析 `fontId → 文件`，必须经参数注入，才受这条「外层重组不传播到
调用方」断裂影响。（首版修复误判为「Flow 滞后导致渲染缓存污染」，把派生源改成 `liveConfig` 仍在外层作用域，
故无效。）

### 症状 2（位置突跳）：relayoutVisible 重分配轨道

`DanmakuHostState.updateConfig` 与 `setWidthMeasurer` 在配置变更时都调 `relayoutVisible()`，它**从头重新分配
轨道**（reset 分配器 → 按入场时间重排 → 重新 allocate 轨道），把已显示弹幕**垂直跳到新轨道**。但字号/显示区域
之外的大多数变更并不改变 `trackHeight`（取决于 `fontScale`）→ 轨道数不变 → 已显示弹幕的轨道仍有效，根本
不需要重排。

## Change

### A. 字体/粗体即时生效（`PlayerDanmakuEffect.kt`）

把 `fontId → filePath → FontFamily` 与 `bold` 的派生**移入 `danmakuContent` lambda 内**，使其读取发生在
lambda 的组合作用域（由 `VideoPlayerUi` 调用）：

- 面板切字体/粗体 → `onConfigChange` 同步 `danmakuState.updateConfig`（`danmakuState.config` 即时变）。
- lambda 内读 `danmakuState.config` → 该作用域重组 → 重新解析 `fontFamily`/`bold` 并以新值调用 `DanmakuHost`。
- `DanmakuHost` 渲染缓存的 `fontKey` 亦取自同一份 `state.config`，key 与测量值同源、同帧更新，无缓存污染。
- `DanmakuHost` 的 `LaunchedEffect(textMeasurer, fontFamily, bold)` 随之即时重建测量器（`setWidthMeasurer`
  清 `baseWidthCache`），几何与字形同帧对齐。

### B. 任何设置变更都不重排、不跳位（`DanmakuHostState.kt` + `TrackAllocator.kt`）

重写 `updateConfig`，按变更类型走「即时生效 + 不动轨道」的路径，**彻底移除 `relayoutVisible`**：

- **纯绘制项**（透明度/颜色/描边/繁简/总开关）与**偏移项**（时间轴/速度）：drawPhase / 发射门限每帧实时读
  `config`，天然即时、无布局影响，无需处理。
- **字体/粗体**：清 `baseWidthCache`（字形宽度变化），不重排（`trackHeight` 未变）。
- **类型开关**（滚动/顶部/底部）：立即 `removeAll` 已被禁用类型的已显示弹幕（即时生效），幸存弹幕保持原轨道。
- **字号 / 显示区域**（会改变轨道数）：`recomputeTrackMetrics` 重建分配器后，新增 `rebookVisibleIntoAllocator`
  把已显示弹幕**按其当前轨道**重新登记进新分配器（`TrackAllocator.book`，`maxOf` 既有 tail 避免覆盖更晚占用），
  使后续新发射弹幕的 `allocate` 既用新轨道数、又尊重已显示弹幕占用、**不重叠**；已显示弹幕轨道与位置不变。
  轨道数变少时，超出新轨道数的高轨弹幕移除（绘制本会因 y 越界裁剪）。

`setWidthMeasurer` 同样去掉 `relayoutVisible`（只清 `baseWidthCache`）。`setHostSize`（窗口尺寸变化，由 drawPhase
调用）保持原状只写普通变量、不触碰 `visibleDanmaku`（避免 drawPhase 写快照状态）；其轨道数变化时新分配器
丢失旧占用的既有行为是 resize 场景的预存在行为，不在本次「设置即时生效」范围内。

`relayoutVisible` 方法随之删除（无调用方）。`TrackAllocator` 新增 `book(location, track, entryTime, duration)`。

## Limits / Guards

- **未新增**任何超时、长度/条数/重试上限、截断、降级或静默回退。
- 字号增大导致轨道数变少时，高轨弹幕被移除（无空间容纳，绘制本会裁剪）——这是「字号变大、可显示区
  容纳不下」的客观结果，非新增限制，亦非位置突跳。
- 未改变持久化链路：面板改动仍经 `onConfigChange` 即时下发 + `setConfig` 异步持久化；D5↔D6 经共享
  `DanmakuConfig` 的一致性不变。
- `config.enabled` 挂载判定仍读 Flow `config`（其即时性已由 `DanmakuHost` 内部 `state.config.enabled` 兜底），
  不在本次范围。

## Test Plan

- `:shared:danmaku:danmaku-ui:compileKotlinDesktop` / `compileAndroidMain` → `BUILD SUCCESSFUL`
- `:shared:feature:player:compileKotlinDesktop` / `compileAndroidMain` → `BUILD SUCCESSFUL`
- `:app:android-mobile:compileDebugKotlin` → `BUILD SUCCESSFUL`
- Windows / Android 真机冒烟（待用户复测）：
  - 播放中切字体/粗体 → 已显示与后续弹幕**立即**换字形/字重；反复切换不残留旧字形。
  - 切换字体/粗体/透明度/描边/颜色/繁简/速度/时间轴 → 已显示弹幕**不发生轨道跳变**（位置不突跳）。
  - 切换字号/显示区域 → 已显示弹幕保持原轨道（仅按新字号/区域比例整体缩放，无重新分配轨道的跳变）；
    后续新弹幕按新轨道数分配，且不与已显示弹幕重叠。
  - 关闭某类型开关（滚动/顶部/底部）→ 该类型已显示弹幕立即消失，其余弹幕位置不变。
  - D5↔D6 双向一致不变。
