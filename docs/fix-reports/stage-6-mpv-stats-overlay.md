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

- 分组化：分组标题 `■ File / Playback / Video / Performance / Audio / Cache`（纯文本前缀，见下「转义乱码修订」——不用 per-section ASS 着色）。
- 补播放时动态数据（stats.lua 同款、libmpv 每次 OSD 重绘重算）：`A-V sync` 漂移与 `total-avsync-change`、`playtime-remaining`、丢帧 `frame-drop-count`/`decoder-frame-drop-count`/`vo-delayed-frame-count`、vsync `jitter`/`ratio`/`mistimed-frame-count`、`demuxer-cache-time`、`cache-speed`、`chapter` 等。
- 字号由 `{\fs18}` 调小为 `{\fs16}`：行数增多，避免最详细一档溢出视频窗口被裁。
- display-sync 专属指标（vsync ratio/jitter、mistimed）非 display-sync 模式下读不可用值，保留是因为用户要「最详细一档」，stats.lua 同样展示这些项。

### osd-level 误用回退（同次反馈）

另一处反馈「左上角多了计时器」「点击播放统计无响应」根因同一处：本次曾误加 `osd-level=3`。mpv 语义中 `osd-msgN` 仅在 `osd-level==N` 显示；强制 level 3 使 `osd-msg1` 统计层不再显示（按钮无响应），且 level≥2 自动渲染 mpv 内置 status（左上角计时器）。已回退到 mpv 默认 `osd-level=1`：无计时器，统计层恢复。结论：本统计层依赖默认 osd-level 1，engine 不得抬高 osd-level。见 ADR-0033 §6/§7。

## 追加修订（2026-07-01，第二轮实测反馈：broken escape sequences）

用户实测点击播放统计后左上角显示「broken escape sequences」（乱码）。

根因：mpv 的 `${osd-ass-cc/0}`（关转义、解释 raw ASS）/`${osd-ass-cc/1}`（开转义）开关在**单条 osd-msg 内只能可靠使用一次**。上一版「最详细一档」给每个分组标题各开一对 `${osd-ass-cc/0}…{\b1\1c…}…${osd-ass-cc/1}` 着色；第一对之后的 `{\b1\1c…}` ASS 标签退回转义模式，被当字面文本原样渲染——即用户看到的乱码。原 page-1 版本只在开头切一次（仅 `{\fs}`）故无此问题。

修复：

- 转义开关只在模板开头使用一次（仅设 `{\fs16}` 字号）。
- 分组标题改纯文本前缀 `■ `（无 per-section ASS 着色标签），分组仍清晰且不依赖二次转义区。
- 所有动态数据行保留不变。

结论补强：本 `osd-msg1` 统计层只能依赖**单次**转义区，后续若要加样式必须并入开头那次切换，不得在消息中部再次开合 `${osd-ass-cc/*}`。见 ADR-0033 §8。

## 追加修订（2026-07-01，第三轮实测反馈：乱码字符 + 布局过大 + 限高）

用户反馈统计层出现形如「io」的怪异字符，且布局过大，要求限制在 3/4 屏高、超出则缩字号。

- **乱码根因**：§第二轮用 `■`(U+25A0) 作分组标题前缀，但本 LGPL libmpv 字体无该字形，libass 回退渲染成怪异字符。修复：分组标题改纯 ASCII `=== X ===`；加 commonTest 断言整张模板 ASCII-only（`${property}` 运行时值可非 ASCII，仅模板受限）。
- **限高根因/方案**：mpv OSD 在固定 720 单位虚拟画布上按窗口缩放（`osd-scale-by-window` 默认开），即统计块占屏高的恒定比例。新增 `statsOverlayFontSize(lineCount)`：按行数推导字号使整块 ≤ 720×0.75（3/4 画布高），行多则自动缩小，夹在 8–18px（min 保可读、max 防少行时过大）。当前约 31 行 → 12px。
- 这是有依据、有注释、有单测（`MpvStatsOverlayTest`）的显式排版约束：不改变正常成功路径，不静默截断数据行（是缩字号让全部行可见，而非砍行）。

同轮另一需求「繁简转换覆盖港台地区差异」属弹幕 `TraditionalToSimplified`，不在本 fix report；见 ADR-0033 §9 与 stage-danmaku-plan v1.12。

## Protection Logic（第二轮补充）

本轮（缓冲门控 / 繁转简 / 转义修复）未新增固定超时、固定重试、长度截断、条数上限、静默回退或伪成功状态。

- 弹幕缓冲门控：`buffering` 来自真实 `BufferingChanged` 事件，非时间阈值；缓冲结束即恢复。
- 繁转简 `TraditionalToSimplified`：未收录字符原样保留是明确的功能边界（繁→简逐字映射的优雅降级），非吞错兜底；表为常用字子集，扩展点单一可追加。

## 追加修订（2026-07-01，第四轮实测反馈：限高仍不生效、溢出）

用户反馈：3/4 屏高限制不生效，统计层仍占满整个高度并溢出。补充观测：**字号会随窗口缩放、且各行无折行**。

> 注：本轮先试「行高因子 1.4→2.0」，用户改后重建仍无效（截图佐证正文字号毫无变化）。据此定位到**真正根因**
> 是字号注入通道失效，而非行高因子。以下为最终结论。

### 根因（ASS 转义注入失效，非行高因子）

字号注入原走 `${osd-ass-cc/0}{\fsN}${osd-ass-cc/1}`：先切 raw ASS 使 `{\fsN}` 生效、再恢复转义。实测该 ASS
转义在本 LGPL libmpv 构建**根本不生效**——正文始终渲染在 mpv 默认 `osd-font-size`（≈55），`{\fsN}` 从未应用，
故无论 `statsOverlayFontSize` 算出 13 还是 9，字号都不变、块高恒定溢出。这与本层历史反复出现的「osd-ass-cc
转义不可靠 / broken escape sequences」是同一类顽疾。行高因子 1.4→2.0 因此完全无效（在调一个从未接上的杠杆）。

### 修复（弃用 ASS `\fs`，改用原生 osd-font-size 属性）

- 字号改由 mpv **原生 `osd-font-size` 属性**注入：engine 在 `toggleStatsOverlay` 开启时 `setProperty osd-font-size
  = statsOverlayFontSize(lineCount)`，关闭时复位到 mpv 默认 55。该属性是真属性、同样落在 720 OSD 画布、同样受
  `osd-scale-by-window` 缩放，但**完全不依赖 ASS 转义**，顺带消除顶部残留的字面转义文本。
- `MpvStatsOverlay` 模板去掉 `${osd-ass-cc/0}{\fsN}${osd-ass-cc/1}` 前缀，只留纯文本行；新增
  `statsOverlayOsdFontSize()` / `MPV_OSD_FONT_SIZE_PROPERTY` / `MPV_OSD_FONT_SIZE_DEFAULT`。
- Windows 与 Android engine 的 `toggleStatsOverlay` 同步：先设/复位 osd-font-size，再设/清 osd-msg1；font 设置
  失败显式返回 Failure（不静默）。
- `LINE_HEIGHT_FACTOR` 保留 2.0（现在字号真生效，行高因子才真正决定块高；2.0 使约 29 行→fs9、块高≈0.725×720）。

### 追加微调（同轮，用户反馈字号过小）

osd-font-size 生效后，2.0 因子使字号（约 fs9）观感过小。用户要求「放大一半」→ 行高因子 `2.0 / 1.5 ≈ 1.33`
（字号与因子成反比）：约 29 行时 statsOverlayFontSize≈14（≈9 的 1.5 倍），块高 29×14×1.33≈540≈0.75×720，仍压在
3/4 内。测试 `fontSize_fitsWithinThreeQuartersHeight` 断言的行高因子同步 2.0→1.33。

### 追加微调 2（同轮，用户反馈仍偏小，再放大）

1.33 下块仍只占约半屏多、3/4 预算未吃满，说明真实行高比 1.33 更小。行高因子 1.33→1.1：约 29 行 statsOverlayFontSize≈16，
观感更饱满且仍在 3/4 预算与 MAX_FONT_SIZE(18) 内。测试断言同步 1.33→1.1。

### 测试

- `MpvStatsOverlayTest`：新增「模板无 osd-ass-cc / `\fs` 控制码」「statsOverlayOsdFontSize ∈ 8..18」断言；
  原 3/4 高度断言行高因子同步 2.0。
- `WindowsMpvEngineTest.toggleStatsOverlay…`：新增开启时 osd-font-size = 拟合值、关闭时复位 55 的断言。

### Protection Logic

未新增超时/重试/条数上限/截断/静默回退。osd-font-size 复位值 55 是 mpv 文档默认值（非拍脑袋）；font 设置失败
显式暴露为 Failure，不伪装成功。仍是「缩字号让全部行可见」而非砍行。

## 追加修订（2026-07-01，第四轮·旧稿：误判为行高因子）

> 已废弃 / Superseded：本小节曾把根因判为 `LINE_HEIGHT_FACTOR=1.4` 低估行高并改 2.0；用户重建后证伪（字号
> 无变化）。真正根因见上「第四轮实测反馈」——ASS 转义注入失效。保留此条仅作排查留痕。
