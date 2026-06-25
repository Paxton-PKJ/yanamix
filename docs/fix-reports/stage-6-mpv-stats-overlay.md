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
