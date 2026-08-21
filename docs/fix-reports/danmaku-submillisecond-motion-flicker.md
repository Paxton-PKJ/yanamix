# Fix Report: 弹幕亚毫秒位移频闪

## Background

用户反馈上一轮时钟重锚修复后，顿挫大幅缓解，但出现更密集的“闪烁感”。这与弹幕位置仍然周期性微停的观感
不同；诊断重点转向帧间位移增量是否均匀。

## Root Cause

`DanmakuHostState.tick` 原先计算：

```kotlin
val elapsedMs = (elapsedNanos / 1_000_000L * speed).toLong()
```

真实 VSYNC 间隔常为 16.666ms。提前除以 `1_000_000L` 后，连续帧被量化成 16ms/17ms 交替，滚动文本每帧位移不均；
文字又以亚像素坐标经过整体 scale 绘制，Skia 抗锯齿覆盖率随不均匀增量变化，主观上呈现频闪。

## Change

- 新增内部 `estimatedPositionFractionalMs: Double` 与 `anchorPositionFractionalMs`。
- elapsed 先以 `Double` 纳秒转毫秒并乘播放倍速，再计算 fractional position；`estimatedPositionMs` 仍保留整数毫秒，
  继续驱动既有发射窗口与公共位置契约。
- 滚动弹幕 x、notice 位移、滚动/固定弹幕过期判断使用 fractional position，保留连续几何。
- `playTimeMs` 排序、发射边界、seek/切集和对外 `currentPositionMs` 仍使用毫秒语义。
- 暂停恢复同步 fractional anchor，避免恢复后回到旧整数位置。

## Limits / Guards

- 未取整绘制坐标，因此不会重新引入上一轮已修复的跳格运动。
- 未调整描边、速度、轨道、密度、错峰、发射窗口或回收阈值。
- 未新增超时、误差阈值、平滑时长、重试次数或降级逻辑。
- 公共毫秒 API 与弹幕数据模型保持不变；新增精度只存在于 danmaku-ui 内部运动几何。

## Tests

- `DanmakuClockPrecisionTest`
  - 16.666667ms 帧间隔保留 fractional elapsed。
  - 播放倍速在高精度毫秒值上计算。
- 既有 `DanmakuHostStateTest` 全部通过，包含暂停恢复、seek、倍速、notice、轨道与高密度发射。
- Windows Gradle wrapper：
  - `:shared:danmaku:danmaku-ui:allTests`
  - `:shared:danmaku:danmaku-ui:compileKotlinDesktop`
  - `:shared:danmaku:danmaku-ui:compileAndroidMain`
  - 结果：`BUILD SUCCESSFUL`。

## Manual Verification

请用此前相同的高弹幕片源、窗口大小、播放速度复测：滚动弹幕应保持连续运动，之前观察到的高频微顿/频闪应减弱；
同时检查暂停、seek、缓冲恢复和倍速变化。
