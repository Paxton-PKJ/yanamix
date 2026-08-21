# Fix Report: 弹幕位置事件硬重锚导致周期性顿挫

## Background

第一次针对高密度场景优化了 Canvas 热路径的集合复制、字符串 key 和文本测量，但用户用同一场景复测后，
滚动弹幕仍有明显“一顿一顿”。因此重新建立针对**逐帧位移连续性**的反馈环，不再以平均吞吐替代运动平滑度。

## Reproduction

最小状态序列：

1. `tick(T0)` 建立帧锚点，位置 0ms。
2. `tick(T0 + 16ms)`，位置 16ms。
3. 收到 `PositionChanged(16ms)`，调用旧版 `syncPosition`。
4. `tick(T0 + 32ms)`。

旧实现第 3 步设置 `needsAnchorReset=true`；第 4 步只重设 wall anchor、elapsed=0，位置仍为 16ms，确定性冻结一个
VSYNC。播放器位置事件持续到达时，这种重新起步会周期出现，正对应用户观察到的运动顿挫。

回归测试 `positionSyncKeepsNextFrameMoving` 在修复前稳定失败：期望 32ms，实际 16ms。

## Root Cause

- MediaMP 与自构建 mpv 均观察原生 `time-pos`；事件经过后端协程和 StateFlow/EventFlow 异步传递，不携带采样
  时刻对应的单调 wall timestamp。
- `PlayerDanmakuEffect` 对每个 `PositionChanged` 无条件调用 `DanmakuHostState.syncPosition`。
- 旧 `syncPosition` 立即覆盖 `estimatedPositionMs` 并清空 wall anchor。结果既会冻结下一帧，也可能被迟到样本向前/
  向后小幅拉动。
- seek、切集本来已有独立 `repopulate` 精确校正路径；普通播放事件不应重复承担 seek 语义。

## Change

- 播放中的 `PositionChanged` 不再硬重锚位置；连续运动只由 `withFrameNanos` 的单调帧时钟推进。
- 暂停、加载、缓冲期间帧时钟冻结，此时 `PositionChanged` 仍更新冻结位置；恢复播放时以该位置建立新 wall anchor。
- seek / 切集继续通过 `repopulate` 立即精确校正；倍速继续通过 `updateSpeed` 以当前估计位置重锚。
- 移除 `PlayerDanmakuEffect` 的第二套 `lastKnownPositionMs`。异步匹配完成时直接读取
  `DanmakuHostState.currentPositionMs`，避免 seek 后迟到旧事件污染加载位置。

## Limits / Guards

- 未新增误差阈值、固定超时、平滑时长、重试次数、密度限制或降级策略。
- 未改变弹幕速度、错峰、轨道、显示区域、发射与离屏回收语义。
- 播放中不再用无采样时间戳的异步位置事件修正 wall-clock 漂移；单调帧时钟用于短期连续运动，seek、暂停、缓冲、
  切集和倍速边界仍提供精确重锚。这是明确的时钟职责划分，不是静默忽略错误。

## Tests

- `positionSyncKeepsNextFrameMoving`：相同位置采样到达后，下一帧继续从 16ms 推进到 32ms。
- `laggingPositionSampleDoesNotMoveRollingDanmakuBackward`：迟到样本不拉回滚动位置。
- `leadingPositionSampleDoesNotDisturbActiveFrameClock`：无采样 wall time 的超前样本不制造前跳。
- `positionSyncUpdatesFrozenClockBeforePlaybackResumes`：暂停/加载中位置采样仍更新冻结位置，恢复后连续推进。
- 既有 pause/resume、seek/repopulate、speed、轨道和渲染测试全部通过。
- Windows Gradle wrapper：
  - `:shared:danmaku:danmaku-ui:allTests`
  - `:shared:feature:player:compileKotlinDesktop`
  - `:shared:feature:player:compileAndroidMain`
  - 结果：`BUILD SUCCESSFUL`。

## Manual Verification

使用此前可稳定观察顿挫的同一高弹幕片源复测：正常 1.0× 播放时滚动弹幕应持续匀速，不再随播放器位置事件周期性
停一帧；同时复测暂停/恢复、缓冲恢复、seek、倍速和切集同步。
