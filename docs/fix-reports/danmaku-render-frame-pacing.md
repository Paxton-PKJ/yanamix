# Fix Report: 高密度弹幕渲染帧节奏优化

> 2026-08-21 后续更正：本报告中的分配/文本布局优化已落地并保留，但用户复测确认滚动顿挫未解决，
> 因此它们不是该症状的直接根因。直接根因是每个 `PositionChanged` 都硬重锚弹幕帧时钟，使事件到达后的
> 下一 VSYNC 冻结或发生前后校正；见 `docs/fix-reports/danmaku-motion-clock-resync.md`。

## Background

用户反馈弹幕量较大时，滚动弹幕从右向左运动会出现细微的“一点一顿”。现有位置公式使用帧时钟插值，
速度本身连续；诊断重点因此转向每帧热路径的瞬时工作量与短命分配。

## Root Cause

1. `DanmakuHost` 每帧用 `visibleDanmaku.toList()` 复制所有可见弹幕引用，产生 O(V) 短命集合。
2. 文本与布局缓存命中时仍逐条拼接 String key；richContent 展开与繁简转换也可能在连续帧重复执行。
3. 新弹幕入场时，轨道占用宽度与绘制文本分别展开/转换，批量入场帧放大工作尖峰。
4. 「已装载 N 条弹幕」notice 存活期间每帧重新创建 `TextLayoutResult`。
5. 布局缓存原本未绑定 `TextMeasurer` / `FontFamily` 世代；跨 DPI、字体 resolver 或 layout direction 变化时，
   可能复用旧像素布局，与已按新 measurer 清理的几何宽度缓存失去一致性。

## Change

- `ActiveDanmaku` 在入场时缓存展开后的原文，并按需缓存简体文本；连续帧和过期扫描复用同一 String 实例。
- 发射路径只展开一次 richContent，并把同一文本/简体结果同时用于轨道宽度和 ActiveDanmaku。
- 布局缓存改为结构化 `DanmakuLayoutStyle(fontSizeBits, fontId, bold)` + displayText 两级 Map，移除逐条 String key 拼接。
- 每帧只创建一个 layout style，普通弹幕与 notice 共用布局缓存；notice 不再逐帧测量。
- `renderCache` 以 `textMeasurer + fontFamily + bold` 为 remember key，环境或真实字形变化时开启新缓存世代。
- Canvas 直接按索引只读 `SnapshotStateList`，删除每帧 `toList()` 复制；tick 与 draw 仍保持同一帧线程串行、draw 不写列表。
- 普通弹幕布局使用实际注入的 `bold`，与宽度测量器保持同一字形口径。
- notice 绘制字号不随 `config.fontScale`，过期宽度同步移除该系数，保证“完整离屏才回收”。
- 将 flaky 轨道测试改为相同文本 + 100ms 原始时间差，使确定性错峰相同、有效入场差严格可控。

## Limits / Guards

- 沿用既有 `TextLayoutResult` 缓存上限 20,000 及其清理日志；本次没有新增或调整任何上限。
- 未新增超时、重试、密度限流、条数截断、弹幕丢弃、降级或静默回退。
- 未改变滚动速度、错峰幅度、轨道数、发射窗口、固定弹幕停留时间或离屏回收条件。
- 自动测试证明热路径工作复用与行为正确性；真实高密度片源的最终帧节奏仍需用户在 Windows 播放环境目视复测。

## Tests

- `DanmakuRenderCacheTest`
  - 同一文本/样式模拟 120 帧只执行一次 loader。
  - 字号、字体、粗体分别产生独立缓存项。
  - 达到既有容量后清理并重新加载。
- `ActiveDanmakuTest`
  - richContent 展开后的原文/简体文本在连续帧复用同一实例。
- `DanmakuHostStateTest`
  - 轨道分配用例改为确定性输入。
  - 高密度批量发射、连续绘制读取与批量过期后，生产索引迭代 seam 保持完整稳定。
  - `fontScale=2` 时 notice 仍按实际固定字号完整离屏后回收。
- Windows Gradle wrapper：
  - `:shared:danmaku:danmaku-ui:allTests`
  - `:shared:danmaku:danmaku-ui:compileKotlinDesktop`
  - `:shared:danmaku:danmaku-ui:compileAndroidMain`
  - 结果：`BUILD SUCCESSFUL`。
