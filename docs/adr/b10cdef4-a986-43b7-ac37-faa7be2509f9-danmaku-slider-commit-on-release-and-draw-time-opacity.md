# 描边粗细与字号松手生效，透明度改为绘制时着色

<!-- agent-docs {"kind":"decision","status":"accepted","id":"b10cdef4-a986-43b7-ac37-faa7be2509f9","scope":["feature/danmaku","feature/player/danmaku-panel"],"sources":["docs/architecture/danmaku.md","docs/adr/b7d12e45-a432-4a42-9753-ae3b9574c76f-default-desktop-danmaku-atlas.md","docs/history/archive.md"],"archived_sources":["docs/work/cd2c9d09-378f-44fe-9f80-8833c44b62ce-danmaku-probe-session/record.md"]} -->

## 接受依据与问题

2026-10-31 用户报告：拖动弹幕面板的描边滑块时，已显示弹幕在变化过程中出现很大顿挫，并提议改成拖动结束后才修改。分析后用户裁定："放宽松手生效""暂时都不加档位""同意"（透明度改为绘制时着色）、"不加"（不加示例预览）。

原因（读代码确认，未单独实测）：描边宽度、字号、透明度都进入文字布局缓存键（`DanmakuLayoutStyle` 的 drawStyle / 字号 / paintColor）。连续滑块的每个新值都会让全部可见弹幕重新测量、Compose 冷绘一帧并在桌面图集里重新捕获和构建资产；拖动期间几乎每帧都是全量重建。描边烘焙（49cd9f25）后描边与正文共用一份资产，描边宽度变化还会连带正文一起重建。

## 决定

1. **描边粗细与字号松手生效。** 面板滑块拖动期间只更新本行滑块与数值显示，松手（含点按、键盘调整结束，M3 `Slider` 均回调 `onValueChangeFinished`）才写一次配置；复位按钮仍立即写入。配置下发、持久化与已显示弹幕的处理不变，只是从"每个中间值"变为"一次手势一次"。两项不加档位、不加预览。
2. **透明度保持实时，改为绘制时着色。** 布局缓存键使用不透明颜色；透明度随绘制颜色传入。Compose 路径用 `drawText(color)` 设置画笔颜色（同色为无操作，异色只更新前景画笔并重排，不重新分词/测量）。桌面图集的覆盖纹理与颜色无关，页面着色器的 tint 由本次绘制的 ARGB 计算，颜色变化只重建页面 paint（uniform），不重新捕获、不重建纹理。
3. **其余滑块不变。** 速度与显示区域不涉及文字布局，保持实时。

## 与旧约定的关系

此前约定"修改任何 overlay 弹幕设置都对已显示弹幕立即生效、不重排"（见[弹幕架构](../architecture/danmaku.md)"配置即时生效"一条）。本决定只把描边粗细与字号的"立即"放宽为"手势结束时生效"；生效后仍作用于已显示弹幕、仍按原轨道重新登记、不重排。透明度、速度、显示区域、字体、粗体、类型开关仍立即生效。

## 验证

- `DanmakuSliderCommitTest`（真实 M3 Slider 鼠标手势）：松手生效行在按下期间 0 次写入、显示拖动值，松手后 1 次；普通行每次移动写入；复位立即写入。
- `DanmakuPaintLayoutTest`：仅透明度不同返回同一 layout；同一 layout 以 0.3/1/0.65 透明度绘制与新测 layout 逐像素一致。
- `DesktopAtlasTextRendererTest.anOpacityChangeRedrawsTheHotAssetWithoutRecapturingAndMatchesAFreshBuild`：改透明度不新增捕获、不退役资产，像素与按新透明度新建的资产一致；`DesktopAtlasGpuTest.actualDirect3DAtlasDrawnAtANewOpacityMatchesFreshNativeTwoPasses`：在 D3D12 上与原生两次绘制逐像素一致。
- 变异：热路径固定用捕获时颜色绘制，透明度测试失败。
- 未做：真实播放中拖动三个滑块的体感与采集复测。
