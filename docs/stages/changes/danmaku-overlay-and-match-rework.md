# Stage Change Proposal: 弹幕 overlay 体验修复 + 自动匹配算法重构

> 类型：大变更（11 项，跨 danmaku-api / danmaku-ui / data / feature-player / video-player-ui /
> video-player-backend-mpv，新增 ADR-0033）。
> 模式：无人值守。用户已授权「依据拷问结果直接执行」。本文记录拷问问题树与决策理由，作为实现依据。
> 日期：2026-06-30。

## Problem

用户在播放器 / overlay 弹幕上提出 11 项优化/修复/新增。当前实现存在三类问题：

1. **渲染引擎缺陷**（最严重）：弹幕成批同时从右侧同一时刻涌出并在多条轨道堆叠；单条弹幕进场时先折成多行、随滚动逐渐变回一行；弹幕未完全滚出左边缘就被裁剪消失；样式/区域/偏移等配置改动对「已经显示」的弹幕不生效。
2. **自动匹配算法错误**：`DanmakuMatcher.scoreWithEpisode` 用「剧集标题」对「番剧标题」做 Levenshtein，且集号用 `episodeTitle` 首个数字正则（"剑来2_01" 抽到季号 2 而非集号 1），duration 从不传入。实测「剑来 第二季 第一集」搜索返回 第一季/第二季/电视剧/360 重复源 多个候选，现算法无法稳定选中正确番剧与集。
3. **overlay 面板信息与交互**：面板不显示当前命中的弹幕源与 animeTitle；保留了应移除的「源启停」开关；时间轴偏移只有滑块、缺少按钮微调；手动选集常驻内联、未做成「按钮 + 弹窗」。

另：mpv `osd-level`（status 等级）当前未显式设置，用户要求调到 3；并要求新增「弹幕描边粗细」设置。

## Why It Matters

弹幕是新子系统主交付。渲染堆叠/折行/早消失直接破坏可用性；匹配错误导致自动加载到错误番剧的弹幕（体验比无弹幕更糟）；配置不即时生效违背播放时即时调节的使用场景，也与 D6「即时生效」完成标准冲突。这些都阻塞弹幕系统从「能跑通」到「可用」。

## 拷问问题树与决策（Question Tree + Decisions）

### A. 自动匹配算法重构（item 11）

**Q-A1：根因是什么？**
- 决策：现算法把 `query.title` 设为 Emby「剧集标题」，再与候选 `animeTitle` 做 Levenshtein；而 `animeTitle` 带 `(2025)`/`【动漫】`/`from tencent`/`第二季` 等修饰，相似度被噪声拉低；集号用 `episodeTitle` 首数字正则会抽到季号；duration 恒为 null。需整体重构。
- 不选「小修补分数权重」之因：噪声、集号、季匹配三处都错，调权重无法纠正选错番剧。

**Q-A2：搜索关键词用什么元数据？**
- 决策：剧集用「剧名（series title）」而非「单集标题」作为搜索关键词；季号、集号、单集时长作为打分维度。电影用媒体标题。
- 落地：`RealPlaybackUseCase` 已能拿到 series detail（`resolveEpisodeContext` 走 seriesId）。把 series title + 季号 注入 `PlayerEpisodeContext`（新增 `seriesTitle`/季在 episode 上已有），`buildSearchQuery` 改用 series title。
- 不选「继续用单集标题」之因：弹弹play/兼容源按番剧名检索，单集标题（如「第1集」「剑来2_01」）검不到或检偏。

**Q-A3：候选打分维度与权重？**
- 决策：归一化标题相似度（剥离 `(年份)`/`【类型】`/`from 源`/季后缀/空白）+ 季号一致 + 集号精确一致 + 时长接近 + 集数合理性（候选 episodeCount 覆盖目标集号）。集号优先用 API 的 `episodeNumber` 字段（兼容源 bangumi 提供），无则回退 `episodeTitle` 正则但**排除季号位**。
- 权重（初版，可调、写注释）：标题 0.45 + 季 0.2 + 集 0.25 + 时长 0.1；集号必须最终用于「选哪一集」，季+标题用于「选哪部番」。
- 不选「只看标题」之因：第一季/第二季 标题极近，必须靠季号区分。

**Q-A4：DanmakuMatch 是否扩展结构化字段？**
- 决策：扩展 `DanmakuMatch` 增加 `animeTitle`、`episodeIndex:Int?`、`category:String?`（type）。Provider 输出结构化候选，打分集中在 `DanmakuMatcher`，避免两 provider 各写一份打分逻辑发散。
- 不选「在 provider 内打分」之因：dandanplay 与 compatible 会各写一份，难一致；集中到 matcher 便于测试与一致演进。

**Q-A5：resolve 命中后如何回传「源 + animeTitle」给 UI（item 1 依赖）？**
- 决策：`DanmakuUseCase.resolve` 返回类型由 `List<Danmaku>` 改为 `DanmakuResolveOutcome(danmaku, sourceName, animeTitle, episodeTitle, providerId)`。手动 fetch 也回传同结构。
- 不选「另开一个 observe 流」之因：命中信息与本次 resolve 强绑定，跟随返回值最直接、无竞态。

### B. 渲染引擎重写（items 5/6/8 + item 7 即时生效）

**Q-B1：成批同时涌出 / 堆叠 根因？**
- 决策：现 `emitNewDanmaku` 把 `entryTimeMs` 设为「发射当下的 estimatedPositionMs」，使一个时间窗内的弹幕全部在同一刻从右侧 x=hostWidth 进入并占满轨道 → 堆叠。改为按弹幕自身 `playTimeMs`（含 offset）决定进场时刻，几何完全由 `playTimeMs` 推导，时间上自然错开、均匀。
- 不选「加随机抖动」之因：抖动是遮丑，不解决「同刻进场」根因，且违反「无依据的随机」。

**Q-B2：进场折多行后变一行 根因？**
- 决策：`drawText` 未禁止换行，可用宽度 = 容器宽 − x；x 接近右边缘时可用宽度极小 → 文本折行；x 左移宽度变大 → 行数减少 → 回到一行。修复：渲染禁止换行（`softWrap=false` / `maxLines=1`，不受容器宽约束）。
- 不选「加大容器宽」之因：根因是换行未禁用，任何 x 都可能触发，与宽度无关。

**Q-B3：未滚出左边缘就消失 根因？**
- 决策：现 `textWidth` 是「字数×系数」估算，CJK/emoji 与实际渲染宽差异大；估算偏小则真实尾巴还在屏内就 `progress=1` 过期被裁；叠加 y 超 `displayHeight` 裁剪。改为用 `TextMeasurer` 实测宽度（带缓存）驱动几何与过期，仅当整条真正滚出左边缘（`x + measuredWidth < 0`）才回收。
- 不选「过期时间加缓冲」之因：缓冲是拍脑袋阈值（违 AGENTS）；实测宽度是根因修复。

**Q-B4：匀速 + 不重叠 如何实现？**
- 决策：滚动弹幕改「恒定像素速度」：`duration = (hostWidth + measuredWidth) / pxPerSec`，长短弹幕同速；轨道分配时校验同轨前一条在新弹幕进场时已右移足够间距（基于实测宽与同速），不足则换轨，无空轨则按密度策略丢弃（显式、可观测）。
- 不选「固定时长（现状）」之因：固定时长使长弹幕更快、追尾前车 → 重叠；恒速是非重叠的前提。

**Q-B5：配置即时生效（item 7）覆盖哪些参数、对已显示弹幕如何处理？**
- 决策：透明度/字号/速度/显示区域占比/各类型开关/时间轴偏移/描边/总开关 全部即时生效，且作用于「已显示」弹幕。几何每帧从「当前 config」实时计算（不把 fontScale 烤进存储宽度，改存实测基准宽 × 当前 fontScale）。影响布局的变更（fontScale、displayAreaRatio）触发对当前可见集合「重排」（重新实测 + 重新分配轨道），权衡选「重排」而非「重新加载」（计划允许，且重排无网络成本、体验连续）。offset 变更按新有效时间重新决定活跃集合（局部 repopulate）。类型开关 / 总开关即时过滤。
- 不选「重新加载弹幕」之因：重排无网络/无闪烁、实现成本可控，符合计划「可权衡」且更优。

### C. overlay 面板与交互（items 1/2/3/4）

**Q-C1（item 1）：源 + animeTitle 显示在哪、数据从哪来？**
- 决策：面板顶部新增一行「当前弹幕：<sourceName> · <animeTitle>」，数据来自 Q-A5 的 `DanmakuResolveOutcome`，经 controller → panelState 暴露。无命中时显示「未匹配」。
- 不选「显示 providerId」之因：providerId 是技术 id，用户要可读的「所属弹幕源 + 番名」。

**Q-C2（item 2）：源启停开关如何移除、会不会断源管理？**
- 决策：从 `DanmakuControlPanel` 删除「弹幕源」启停区与 `onToggleSource`；源的增删/启停仍由设置页 D5 承担（共用 `danmaku.sources`）。面板不再做源管理。
- 不选「隐藏但保留回调」之因：留死代码（违 AGENTS「禁用 _var/留注释」），直接删。

**Q-C3（item 3）：偏移按钮粒度？**
- 决策：偏移行保留数值显示，新增 `−` / `＋` 按钮按 0.5s 步进（细调），滑块保留作粗调；步进在 `−10s..+10s` 内夹取。
- 不选「纯按钮去掉滑块」之因：大范围拖动滑块更快；按钮解决精确微调，二者互补。

**Q-C4（item 4）：手动选集弹窗用 Dialog 还是 Popup？**
- 决策：用与现有 `PlayerOverlayDropdownMenu` 同源的 `Popup`（focusable、居中、限高滚动）实现模态弹窗，由面板内「手动选择弹幕」按钮触发；不使用平台 `Dialog`。原因：桌面端 overlay 是独立透明 HWND，平台 Dialog 会另开窗口逃逸 overlay airspace；Popup 留在 overlay 窗口内，与现有菜单一致。
- 不选「平台 Dialog」之因：桌面独立 HWND airspace 问题（与 ADR-0027 同源），Popup 已验证可用。

### D. mpv status 等级（item 10）

**Q-D1：「status 等级 3」对应哪个 mpv 概念？**
- 决策：对应 `--osd-level=3`（mpv 规范：0 关闭 / 1 仅交互时 / 2 默认显示时间 / 3 默认显示 status＝时间+符号常驻）。在 Windows 与 Android 初始化选项中显式加 `osd-level=3`。
- 备注：osd-level≥1 时本工程的统计层 `osd-msg1` 才可见；设 3 同时让 mpv 内置 status 常显，并保证统计层可见性。
- 不选「stats.lua 第 3 页」之因：当前 LGPL 构建无 Lua，不存在 page 概念；`osd-level` 才是「status 等级」的字面、规范映射。

### E. 描边粗细（item 9）

**Q-E1：描边怎么渲染、范围？**
- 决策：`DanmakuConfig` 新增 `strokeWidth:Float`（默认沿用当前观感，约 2f；范围 0f..6f）。渲染从「仅阴影」改为「描边(stroke) + 填充(fill)」：先按 strokeWidth 用黑色描边绘制文本，再绘填充文本；strokeWidth=0 时退化为无描边。面板加滑块，DTO 持久化，即时生效。
- 不选「只调阴影模糊」之因：用户要「描边粗细」，阴影≠描边；用 Stroke drawStyle 才是描边。

## Decision（汇总最终方案）

按 A–E 全部采纳上述决策实施。契约级改动（需 ADR-0033）：
- `DanmakuMatch` 增字段；`DanmakuMatcher` 重写打分；`DanmakuUseCase.resolve`/`manualFetch` 返回 `DanmakuResolveOutcome`。
- `DanmakuConfig` 增 `strokeWidth`；DTO round-trip 同步。
- `DanmakuHostState` 几何引擎重写（恒速、实测宽、禁折行、按 playTimeMs 进场、live 重排、offset 生效）。
- `PlayerEpisodeContext`/`PlayerMedia` 透出 series title 供搜索。
- overlay 面板：加「源+animeTitle」、删源开关、加偏移按钮、手动选集改按钮+Popup、加描边滑块。
- mpv 两端加 `osd-level=3`。

## Impact

- 模块：`shared/danmaku/danmaku-api`、`shared/danmaku/danmaku-source-dandanplay`、`shared/danmaku/danmaku-source-dandanplay-compatible`、`shared/danmaku/danmaku-ui`、`shared/data`、`shared/feature/player`、`shared/video-player/video-player-ui`、`shared/video-player/video-player-api`、`shared/video-player/video-player-backend-mpv`。
- 测试：`DanmakuMatcherTest`、`DanmakuUseCaseTest`、`DanmakuHostStateTest`、`DanmakuSettingsRepositoryTest`、`DandanplayCommentMapperTest`（描边/字段无影响则不动）需更新或新增。
- 文档：新增 ADR-0033；更新弹幕 stage plan Revision History 与 D4/D6 验证项；本 Change Proposal；fix report。
- 接口契约破坏：`DanmakuUseCase.resolve` 返回类型变更（同仓全部调用方一并改）；`DanmakuMatch` 加字段（默认值兼容）。

## Follow-up Tasks

- [ ] 更新 Stage Plan（弹幕）Revision History + D4/D6 验证项
- [ ] 更新 Current Status（如有）
- [ ] 新增 ADR-0033（匹配算法 + 渲染引擎 + 面板契约）
- [ ] 更新受影响测试
- [ ] fix report 记录每项根因/改动/限制/测试
