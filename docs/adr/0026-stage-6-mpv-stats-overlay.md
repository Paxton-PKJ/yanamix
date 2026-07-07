# ADR 0026: Stage 6 播放统计数据层（mpv OSD stats overlay）

- 状态: 已接受
- 日期: 2026-06-25
- 相关: ADR-0004、ADR-0014、ADR-0015、ADR-0018、`docs/stages/stage-6-mpv-player-backend-plan.md`

## 背景

用户要求在播放器 overlay 增加一个开关按钮，用于开启 / 关闭 libmpv 的播放详细数据层（编码、分辨率、色彩空间、FPS、码率、A-V sync、丢帧、缓存等运行态统计）。

mpv 桌面端通常用内置 `stats.lua` 的 `script-binding stats/display-stats-toggle` 打开统计层。但当前阶段六使用的 `Paxton-PKJ/libmpv` 自构建 LGPL 产物（Windows / Android，见 ADR-0018）不包含 Lua，调用该 script-binding 会返回 `MPV_ERROR_COMMAND`（-12）。因此统计层不能依赖 Lua 脚本实现。

overlay 控件层只能通过 `video-player-api` 的 `MediaPlayer` 接口驱动真实后端（见 ADR-0004），不允许把 mpv command / property / 具体后端类型泄漏到公共契约。新增统计层开关因此需要一个后端中性的播放器能力与方法。

向 `MediaPlayer` 接口新增方法属于中变更（影响接口契约与所有实现方），按项目规则记录本 ADR。

## 决策

- `video-player-api`：`MediaPlayer` 新增 `suspend fun toggleStatsOverlay(): PlayerResult<Unit>`；`PlayerCapabilities` 新增 `supportsStatsOverlay: Boolean = false`。两者均为后端中性语义，不暴露 mpv / OSD / 统计字段细节。
- 统计层由 libmpv 自身 OSD 渲染，不依赖 Lua：使用持久 OSD 槽 `osd-msg1`，其 `${property}` 表达式由 libmpv 在每次 OSD 重绘时重新求值，保持运行态数值实时刷新。模板（File / Video / Audio / Cache 分段）对齐 mpv `stats.lua` page 1 的信息密度，集中在后端内部常量 `MpvStatsOverlay`，不进入公共 API。
- `MpvMediaPlayer.toggleStatsOverlay()`：按 `supportsStatsOverlay` 能力门控，且要求已加载媒体；不支持返回 `PlayerError.UnsupportedOperation`，未加载返回 `PlayerError.InvalidState`，不伪造成功。
- Windows / Android 两个 engine 各自维护 `statsOverlayVisible`，在统计模板与空值之间切换 `osd-msg1`，并在 `release` 复位。
- `video-player-backend-fake` 与各 `MediaPlayerFactory` 默认 `supportsStatsOverlay = false`；该能力仅在 mpv runtime `nativeRuntimeProvided == true` 时开启，因此 Linux（不提供 runtime）与 fake 后端不展示该按钮。
- overlay UI：`PlayerOverlayContent` 新增图标按钮，仅在 `onToggleStats != null`（即后端声明支持）时显示；按钮文案经 `localizedAppText` 提供简体中文 / 英文，符合 i18n 规则。`VideoPlayerUi` 依据 `player.capabilities.supportsStatsOverlay` 决定是否下传回调。

## 否决的替代方案

1. **依赖 mpv 内置 `stats.lua` 的 script-binding**：当前自构建 LGPL libmpv 无 Lua，命令返回 -12，统计层无法显示。否决。
2. **在 Compose overlay 中自绘统计面板**：需要把大量 mpv 运行态 property 经后端中性事件 / property 通道透传到 UI，改动面远大于本次目标的可见收益，留作后续可选项。否决。
3. **在 `video-player-api` 暴露统计字段或 mpv property 名**：违反 ADR-0004 的后端隔离原则。否决。

## 后果

正面:

- feature / playback / UI 仅依赖 `video-player-api`，统计层实现与 mpv 细节封装在 `video-player-backend-mpv` 内。
- 统计层由 libmpv 原生 OSD 渲染并实时刷新，不引入 Lua 依赖，不新增固定超时 / 重试 / 截断 / 静默兜底。
- 能力位驱动按钮显隐，fake / Linux / 未提供 runtime 的后端自动不显示该按钮。

成本 / 已知限制:

- `MediaPlayer` 接口与 `PlayerCapabilities` 各新增一个成员，所有实现方（mpv / fake / 测试桩）需同步实现。
- mpv OSD 文本渲染依赖 libmpv 的 libass 字体。桌面端（Windows）通过系统字体可正常显示；当前 `Paxton-PKJ/libmpv` Android 构建的 libass 无可用 font provider（设备日志 `can't find selected font provider`），OSD 文本暂时渲染不出。Android engine 已加入 libass 字体配置路径（`sub-fonts-dir` / `sub-font` / `osd-font` 指向系统字体目录），但实际生效仍需 native 构建侧确认 libass 字体捆绑。该 Android 渲染缺口记录到 `docs/stage-follow-ups.md`，详见 `docs/fix-reports/stage-6-mpv-stats-overlay.md`。

## 验证

- `:shared:video-player:video-player-api:allTests`
- `:shared:video-player:video-player-backend-fake:allTests`
- `:shared:video-player:video-player-backend-mpv:allTests`（含 `osd-msg1` 设置 / 清除且不发 script-binding、加载后切换发命令、未加载 / 不支持的显式失败路径）
- `:shared:video-player:video-player-ui:compileKotlinDesktop`、`:shared:video-player:video-player-ui:compileAndroidMain`
- Windows desktop 真机：统计层正常显示并实时刷新。
- Android 真机：按钮与命令链已接通，OSD 文本渲染待 native libass 字体捆绑确认。
