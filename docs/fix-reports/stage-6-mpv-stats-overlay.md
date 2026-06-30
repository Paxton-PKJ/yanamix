# Stage 6 Fix Report: mpv 播放统计数据层（OSD stats overlay）

## Background

用户要求在播放器 overlay 增加一个开关按钮，开启 / 关闭 libmpv 的播放详细数据层。首版实现调用 mpv 内置 `stats.lua` 的 `script-binding stats/display-stats-toggle`，用户实测桌面端报错 `script-binding failed with mpv error -12`。

`MPV_ERROR_COMMAND`（-12）表示命令已派发但执行失败。对 `script-binding` 而言，等价于目标 binding 未注册——即当前 `Paxton-PKJ/libmpv` 自构建 LGPL 产物（Windows / Android）未编译 Lua，内置 `stats.lua` 不会加载，`stats/display-stats-toggle` 不存在。spike 日志只见 libass / libplacebo，无任何 script 加载记录，佐证该结论。

## Change

- 新增 `MpvStatsOverlay`：改用 libmpv 自身 OSD 渲染统计层，不依赖 Lua。
  - 持久 OSD 槽 `osd-msg1`，模板含 `${property}` 表达式，由 libmpv 每次 OSD 重绘时重新求值，数值实时刷新。
  - 模板分 File / Video / Audio / Cache 段，对齐 mpv `stats.lua` page 1 信息密度。
  - 模板首部用 `${osd-ass-cc/0}{\fsN}${osd-ass-cc/1}` 切换 raw ASS 设小字号再恢复转义，避免多行统计溢出视频窗口（mpv 默认 OSD 字号过大会裁掉下方行）。
- Windows / Android engine 新增 `toggleStatsOverlay`：维护 `statsOverlayVisible`，在统计模板与空值间切换 `osd-msg1`，并在 `release` 复位。
- 公共 `MediaPlayer` / `MpvEngine` / `MpvCommandAdapter` 链路与能力门控见 ADR-0026。

## Android OSD 字体调查

桌面端验证通过（统计层正常显示并实时刷新）。Android 真机实测按钮点击后统计层不显示。

通过设备 `logcat` 抓取 mpv 日志，定位根因：

```
[osd/libass] can't find selected font provider
[osd/libass] fontselect: failed to find any fallback with glyph 0x0 for font: (Roboto, 400, 0)
```

- Android libmpv 运行期没有可用 libass font provider（无 fontconfig 数据库），libass 无法按名选字。
- mpv OSD 文本与文本字幕都经 libass 渲染；无字体时 `osd-msg1` 设置成功（无错误码）但渲染不出任何字形——与"按钮点击无反应"现象一致。
- 对照 upstream media-kit：其 Android 路径专门捆绑 `subfont.ttf` 并设 `config` / `sub-fonts-dir` / `sub-font`，正是为规避同一问题。
- spike 中 Android 已验证的是 PGS（位图字幕），不经字体，故不能证明文本渲染可用。

Android engine 已加入 libass 字体配置（`sub-fonts-dir` / `sub-font` / `osd-font` 指向系统字体目录 `/system/fonts`，并优先选取 Roboto / Droid Sans / Noto Sans）。设备侧确认：app 沙箱可读取并可 `readdir` `/system/fonts`（226 个字体，非 SELinux 拦截）。但实测该 libmpv 仍报 `can't find selected font provider`，说明该构建即使指定 `sub-fonts-dir` 也缺少可消费目录字体的 provider。

结论：Android OSD 文本能否渲染取决于 native 构建侧 libmpv / libass 的字体 provider 与字体捆绑。该项移交用户在 native 构建侧确认，按钮与命令链保留，渲染缺口记录到 `docs/stage-follow-ups.md`。

## Protection Logic

本次未新增固定超时、固定重试、长度截断、条数上限、静默回退或伪成功状态。

- `toggleStatsOverlay` 在未加载媒体 / 后端不支持时返回显式 `InvalidState` / `UnsupportedOperation`。
- Android libass 字体探测失败时跳过字体选项（不阻断初始化、不伪造成功），mpv 保持默认行为；该跳过为有依据的可选增强，不改变正常成功路径。
- OSD 字号 ASS 头是为避免统计行溢出窗口被裁，属显式排版需求，非时间 / 长度阈值。

## Test Plan

- `:shared:video-player:video-player-api:allTests`
- `:shared:video-player:video-player-backend-fake:allTests`
- `:shared:video-player:video-player-backend-mpv:allTests`
- `:shared:video-player:video-player-ui:compileKotlinDesktop`
- `:shared:video-player:video-player-ui:compileAndroidMain`
- Windows desktop `:app:desktop:run` 真机：统计层显示并实时刷新。
- Android `:app:android-mobile:installDebug` 真机 + `logcat`：定位 libass 无 font provider。

## Risk

- 桌面端依赖系统字体；正常环境可用。
- Android OSD 文本渲染待 native libass 字体捆绑；当前该端按钮可点击但统计层暂不显示，已记录为 follow-up，不阻塞桌面端能力。

## 追加修订（2026-06-30，用户实测反馈）

用户要求「播放统计数据＝mpv 自带最详细的那一档」，并反馈修改前那一档「仍缺部分播放时动态数据且分组格式不明显」。

背景澄清：本 LGPL 构建无 Lua，mpv 真正的 `stats.lua`（及其 page 1–4 分档）无法加载，所以本统计层是用 `osd-msg1` 模板手写、原仅对齐 stats.lua page 1 的静态快照。「最详细一档」在本构建语境下＝把该模板补齐到 stats.lua 最详尽信息密度。

改动（`MpvStatsOverlay`）：

- 分组化：用 raw-ASS 加粗琥珀色标题 `■ File / Playback / Video / Performance / Audio / Cache`，分组格式明显（标题在 `${osd-ass-cc/0}` 段内着色，`${property}` 前切回 `${osd-ass-cc/1}` 转义防注入）。
- 补播放时动态数据（stats.lua 同款、libmpv 每次 OSD 重绘重算）：`A-V sync` 漂移与 `total-avsync-change`、`playtime-remaining`、丢帧 `frame-drop-count`/`decoder-frame-drop-count`/`vo-delayed-frame-count`、vsync `jitter`/`ratio`/`mistimed-frame-count`、`demuxer-cache-time`、`cache-speed`、`chapter` 等。
- 字号由 `{\fs18}` 调小为 `{\fs16}`：行数增多，避免最详细一档溢出视频窗口被裁。
- display-sync 专属指标（vsync ratio/jitter、mistimed）非 display-sync 模式下读不可用值，保留是因为用户要「最详细一档」，stats.lua 同样展示这些项。

### osd-level 误用回退（同次反馈）

另一处反馈「左上角多了计时器」「点击播放统计无响应」根因同一处：本次曾误加 `osd-level=3`。mpv 语义中 `osd-msgN` 仅在 `osd-level==N` 显示；强制 level 3 使 `osd-msg1` 统计层不再显示（按钮无响应），且 level≥2 自动渲染 mpv 内置 status（左上角计时器）。已回退到 mpv 默认 `osd-level=1`：无计时器，统计层恢复。结论：本统计层依赖默认 osd-level 1，engine 不得抬高 osd-level。见 ADR-0033 §6/§7。
