# ADR-0033: 弹幕匹配算法重构、渲染引擎重写与播放器面板契约调整

- 状态：已接受
- 日期：2026-06-30
- 关联：ADR-0030（许可证边界）、ADR-0031（编排归属）、ADR-0032（兼容源 + 多源单选）、
  弹幕 stage plan、`docs/stages/changes/danmaku-overlay-and-match-rework.md`

## 背景

用户对播放器/overlay 弹幕提出 11 项优化/修复/新增，涉及三类契约级改动：自动匹配算法、Compose
渲染引擎、播放器内面板与数据回传。实测两个 danmu_api 自部署源「剑来」返回「第一季/第二季/电视剧/
360 重复源」多候选，原匹配算法用「单集标题 vs 番剧标题」做 Levenshtein、且集号从 `episodeTitle`
首数字正则（"剑来2_01" 抽到季号 2），无法稳定选中正确番剧与集。

## 决策

### 1. 匹配算法（item 11）

- `DanmakuMatch` 增结构化字段：`animeTitle`、`episodeNumber`、`animeType`、`animeEpisodeCount`。
  Provider 只产结构化候选，**打分集中到 `DanmakuMatcher`**，两 provider 共用，避免发散。
- `DanmakuMatcher.scoreMatch(query, match)`：综合分 = 标题相似度 0.5 + 季号一致 0.25 + 集号一致
  0.25。标题相似度先 `normalizeTitle`（剥离 `(年份)`/`【类型】`/`from 源`/季后缀/标点空白），季号由
  `parseSeasonFromTitle`（支持「第N季/第N期/season N」，N 支持中文数字）单独解析。
- 集号：兼容源优先用 API `episodeNumber` 字段；回退正则取**最后一组**数字（季号在前、集号在后）。
- 搜索关键词：剧集用 **series 标题**（经 `PlayerEpisodeContext.seriesTitle` 透出），非单集标题。
- `DanmakuUseCase.resolve`：第一个「最佳候选综合分 ≥ 0.5 阈值」的源胜出，取该源最高分候选 fetch；
  仍单源生效不合并。阈值集中在 `RealDanmakuUseCase.MATCH_ACCEPT_THRESHOLD`，可按真机表现调整。

### 2. 数据回传（item 1）

- `DanmakuUseCase.resolve`/`manualFetch` 返回类型由 `List<Danmaku>` 改为 `DanmakuResolveOutcome`
  （danmaku + sourceName + animeTitle + episodeTitle + providerId），驱动面板显示「当前弹幕：源 · 番名」。

### 3. 渲染引擎（items 5/6/8 + item 7）

- 几何完全由弹幕自身 `playTimeMs(+offset)` 推导（`ActiveDanmaku.entryTimeMs`），消除「成批同刻涌出/
  堆叠」。
- 文本用 `TextMeasurer` 实测宽度（`softWrap=false, maxLines=1`），修复「进场折多行后变一行」与「未离屏
  就消失」（仅 `x+measuredWidth<0` 才回收）。
- 滚动弹幕恒定像素速度（`rollingPxPerSec`），轨道入场净空（`blockingDurationMs`）保证不重叠。
- 配置即时生效且作用于已显示弹幕：影响布局的变更（字号/区域/类型开关）触发对可见集合**重排**
  （`relayoutVisible`，无网络成本）；纯绘制项每帧实时读 config。

### 4. 描边（item 9）

- `DanmakuConfig.strokeWidth`（默认 2f，范围 0–6）。渲染改「黑色 Stroke 描边 + 彩色 Fill 填充」。

### 5. 面板与交互（items 2/3/4）

- 移除面板内「源启停」开关（源管理归设置页 D5，共用 `danmaku.sources`）。
- 时间轴偏移加 ±0.5s 按钮（滑块保留），`−10s..+10s` 夹取。
- 手动选集改为「手动选择弹幕」按钮 → `Popup`（focusable）弹窗，不用平台 Dialog（桌面 overlay 独立
  HWND airspace，与 ADR-0027 同源）。

### 6. mpv status 等级（item 10）

- ~~Windows + Android 初始化加 `osd-level=3`~~（v1 方案，已废弃 / Superseded）。
- **修订（用户实测反馈）**：`osd-level=3` 导致 mpv 在左上角常驻渲染内置 status（一个计时器），且在
  level 3 下内置 status 占用 OSD 槽，使统计层 `osd-msg1`（为 level 1 设计）点击无渲染。用户澄清意图为
  「不要左上角计时器 + 统计按钮可用」。故**回退到 mpv 默认 `osd-level=1`**（不显式设置）：无内置计时
  器，`osd-msg1` 统计层在 level 1 正常显示。原「status 等级 3」字面诉求被该澄清意图取代。

### 7. 视频未加载完成弹幕已播放（用户实测反馈，追加）

- 根因：mpv 在 file-loaded 即报 `Playing`（视频输出尚未配置、画面仍在加载转圈），弹幕控制器此刻放行
  时钟。修复：弹幕时钟改为「`wantsPlay && FirstFrameRendered`」双门控，与桌面视频遮罩同口径，等首帧
  渲染再放行；切集（Loading）重置首帧标志。

### 8. 统计层「broken escape sequences」+ 缓冲时弹幕仍播 + 繁转简（第二轮实测反馈，追加）

- **统计层转义乱码**：根因＝mpv 的 `${osd-ass-cc/0}`/`${osd-ass-cc/1}` 转义开关在单条 osd-msg 内只能
  可靠使用一次。§5 增强版给每个分组标题各开一对，第一对之后的 `{\b1\1c…}` ASS 标签退回转义模式被当
  字面文本渲染。修复：开头只切一次（仅设 `{\fs16}`），分组标题改纯文本前缀「■ 」，不再 per-section
  着色；动态数据行全部保留。结论补强 §6：本统计层只能依赖单次转义区，不得多次开合。
- **缓冲时弹幕仍播**：§7 门控只看 `wantsPlay && FirstFrameRendered`，播放中途 buffering（画面卡住）
  未冻结弹幕。修复：门控扩展为 `&& !buffering`，订阅 `PlayerEvent.BufferingChanged`，切集 Loading 一并
  重置 buffering 标志。
- **繁体转简体开关（新增）**：新增 `TraditionalToSimplified` 逐字繁→简映射（常用字表），未收录字符原样
  保留、按原文 memoize；`DanmakuConfig.convertToSimplified` 配置项 + DTO round-trip；渲染层
  `displayText(convertToSimplified)` 与 `DanmakuHostState.measuredWidth` 同口径转换（几何与绘制一致），
  即时生效且作用于已显示弹幕；面板新增开关。

### 9. 统计层乱码字符 + 布局过大 + 繁简覆盖扩充（第三轮实测反馈，追加）

- **统计层「io」状乱码**：根因＝§8 用了装饰字符 `■`(U+25A0) 作分组标题前缀，但本 LGPL libmpv 字体无该
  字形，libass 回退渲染成乱码。修复：标题改纯 ASCII `=== X ===`，并加 commonTest 断言整张模板 ASCII-only
  （`${property}` 运行时值可非 ASCII，仅模板受限）。
- **布局过大／限高**：用户要求限制在 3/4 屏高、超出则缩字号。mpv OSD 在固定 720 单位虚拟画布上按窗口
  缩放（`osd-scale-by-window` 默认开），故按行数推导字号：`statsOverlayFontSize(lineCount)` 让整块始终
  ≤ 720×0.75，行多则自动缩小（夹在 8–18px）。这是有依据、有注释、有单测的显式排版约束，非静默截断。
- **繁简覆盖扩充 + 生僻字排除**：`TraditionalToSimplified` 字表补齐港台地区变体字（OpenCC hk2s/tw2s 字符级
  子集：綫→线、牀→床、羣→群、峯→峰、爲→为、衞→卫、裏→里 等）。**只做字符级、不做词组级**（词组级有
  上下文误转风险，如 著名 不可变 着名，且弹幕逐字渲染）。性能：字符级 `HashMap` O(1) 查找与表大小无关，
  叠加按串 memoize，与 OpenCC 字符级同级——OpenCC 优势是字表更全而非更快，且 commonMain 无干净 OpenCC
  KMP 库（opencc4j 仅 JVM），数据无论如何须内嵌。按用户要求**生僻字不纳入**（弹幕罕见且逐条核对易错）。
  `TABLE` 构建用 `buildMap` 跳过长度≠2 或繁简同字的无效项，防手误连锁错位。

### 10. 弹幕设置双写竞态 + 显示区域下限放宽（第四轮实测反馈，追加）

- **显示区域设置疑似失效**：用户实测调「显示区域占比」滑块无可见变化。诊断日志（临时埋点，定位后移除）
  显示渲染层 `DanmakuHostState.config.displayAreaRatio` 卡在中间值（如 0.56）而非拖到的最小值，且弹幕已被
  正确限制在 `displayHeightPx` 内（`maxTrackYtop < displayH`）——即渲染裁剪本身正确，问题在 config 值本身没到位。
- **根因（双写竞态）**：`danmakuState.config` 有两条写路径互相覆盖：①面板滑块 `onConfigChange` 立即
  `danmakuState.updateConfig(newConfig)` 并异步 `setConfig` 持久化；②`rememberDanmakuHostState(config)` 每次
  重组都**无条件** `state.updateConfig(config)`，而 `config` 来自持久化 Flow（`observeConfig` 走磁盘写入→
  `getConfig` 读盘反序列化，异步滞后）。拖动时滑块刚把 config 设为新值，Flow 仍停在旧值，任意一次重组即用
  旧值覆盖新值 → config 卡在 Flow 滞后的中间值。此竞态**影响所有弹幕设置**；显示区域因「稀疏弹幕顶部聚集、
  本就变化不明显」叠加覆盖，才显得完全失效。
- **修复（UI 事件单向驱动）**：`rememberDanmakuHostState` 把无条件 `updateConfig` 改为 `LaunchedEffect(config)`，
  只在 `config` 引用真正变化时应用一次，不在每帧重组里用滞后 Flow 值覆盖。滑块的即时 `updateConfig` 成为拖动
  期间权威，Flow 最终 emit 同值收敛，竞态消除。
- **显示区域下限放宽**：区域调到最小仍有约 6 行。根因＝滑块 `valueRange` 下限 0.2 在当前窗高（~960px）下
  = `0.2×960/32 ≈ 6` 轨。改下限 0.2→0.05（最小约 1-2 行；`recomputeTrackMetrics` 的 `coerceAtLeast(1)` 保底
  至少 1 轨，不归零）。属显式档位调整，非静默限制。

### 11. 滚动弹幕入场横向错峰（第五轮实测反馈，追加）

- **一批齐头并排涌入**：用户实测弹幕加载/播放时常「一批并排齐头出现」。根因＝弹幕源常把一批弹幕打**同一
  `playTimeMs`**；渲染 x 由 `elapsed = currentMs − entryTimeMs` 推算，同 playTime 的一批 `entryTimeMs` 相同 →
  `elapsed` 相同 → **x 相同** → 它们被分到不同轨道（`TrackAllocator` 防同轨重叠）但水平位置一致 → 垂直「齐头
  并排」列入。`TrackAllocator` 只防同轨重叠，不管跨轨的水平入场位置。
- **修复（确定性伪随机错峰，有效时间驱动）**：给每条 **ROLLING** 的入场叠加一个确定性伪随机偏移
  `[-1000, 1000)ms`（`rollingEntryJitterMs`，前后各 1s）：种子＝`text.hashCode()*31 + playTimeMs` → 同一条每帧
  算出相同偏移（不抖动）、不同内容分散。**关键：偏移并入「有效入场时间」`effectiveEntryBaseMs = playTime +
  jitter`，驱动整个发射管线（排序 / 发射门限 / entryTime），而非只挪渲染 x。** 因此负偏移的弹幕在
  `currentMs` 到达 `playTime−1s` 时就被发射，发射瞬间 `elapsed=0` → **照常从右边缘滑入，无 pop-in**（修复
  「负偏移弹幕从屏幕中部凭空出现」）。`allDanmaku` 按 `effectiveEntryBaseMs` 排序以维持 `nextIndex` 单调游标；
  轨道 blocking / 渲染 x / 过期回收都用 `entryTime`，自动一致。TOP/BOTTOM 居中固定、无齐头问题，不错峰。
- 测试：`rolling_sameTimestampBatch_isStaggered_notHeadAligned` 断言同刻批次 `entryTime` 被打散为多个值且
  仍落在 `[playTime-1000, playTime+1000)`；受错峰窗口影响的 ROLLING 计时测试统一 tick 到超过 `playTime+1s`
  以确保入场，涉及顺序的断言改为集合断言（错峰会改变同刻批次发射顺序）。

### 12. 弹幕多时轻微掉帧——渲染缓存（第六轮实测反馈，追加）

- **根因**：`drawDanmaku` 每帧、每条可见弹幕都重算两样最贵的东西——`displayText`（展开 richContent + 逐字繁
  转简）与 `TextLayoutResult`（`measureSingleLine` 文本 layout，含字形坐标）。宽度已有 `baseWidthCache`，但
  绘制用的 layout 与 displayText 完全没缓存 → N 条 × 60fps 全量重算 → 弹幕多时掉帧。
- **修复（两级 HashMap 缓存）**：新增 `DanmakuRenderCache`（随播放会话 `remember`，跨帧复用）：
  - displayText 缓存 key＝`convert 标志 + 原始文本`；layout 缓存 key＝`fontSize + displayText`。**key 已编码
    fontSize/convert**，故调字号/繁简只是产生新 key、旧值仍复用（切回不重算）——满足「调字号不重渲染」，无需
    config 变化时清缓存。同文本弹幕跨条共享 layout。
  - **容量上限 20000 + 超限整体 clear**（非 LRU）：仅为长时间播放/高弹幕量下防内存无界增长（AGENTS：新增上限
    需有依据+可观测）。依据＝单个 `TextLayoutResult` 约 5KB，20000 条 ≈ 100MB 上界，覆盖绝大多数单集已显示的
    文本×字号组合。选整体 clear 而非 LRU：LRU 每次访问维护顺序会增热路径开销；整体 clear 是 O(1) 罕见事件，
    热路径零成本，代价仅那一帧重建可见弹幕 layout（等价一次「全部弹幕首帧」，正常单集几乎不触发）。clear 时
    打日志可观测，频繁出现即提示上调上限。
- 未改渲染语义（几何/裁剪/描边/透明度均不变），纯性能优化。

### 13. 年份入分 + 弹幕数量惰性二次排序（第七轮：用户要求将「年份」「弹幕数量」纳入评分，追加）

- **诉求**：自动/手动匹配仅靠 标题+季+集 定位「哪部番哪一集」，对「同名不同年」（翻拍/不同制作年份）
  与「同分但弹幕多寡」无区分能力，用户希望把年份与弹幕数量也作为评分因子。
- **年份——入快速分（即时可得，安全）**：
  - query 侧年份来自播放媒体 series 的 `productionYear`：`RealPlaybackUseCase.resolveEpisodeContext`
    在已 fetch 的 `seriesDetail` 上透传 `seriesYear` → `PlayerEpisodeContext.seriesYear` →
    `PlayerDanmakuEffect` 构造 `DanmakuSearchQuery(year=...)`（自动 + 手动搜索两条路径均注入）。
    **无额外网络请求**（seriesDetail 本就是 episode 导航所需、已被 fetch）。
  - 候选侧年份由各 provider 从 `animeTitle` 的 `(YYYY)` 括号经 `DanmakuMatcher.parseYearFromTitle`
    统一解析填入 `DanmakuMatch.animeYear`（官方/兼容源 DTO 均无稳定 year 字段，从标题取用是唯一即时口径）。
  - `scoreMatch` 新增 yearScore 维度：相等=1.0、一方未知=0.5（中性，不奖不罚）、不等=0.0。权重重分配为
    **标题 0.45 / 季 0.2 / 集 0.2 / 年份 0.15**（标题仍主导定位「哪部番」，季/集定位「哪一季哪一集」，
    年份辅助区分同名不同年）。标题完全相同但季/集/年均未知时综合分 = 0.45+0.2·0.5+0.2·0.5+0.15·0.5
    = 0.725，仍高于 `MATCH_ACCEPT_THRESHOLD(0.5)`，不误伤「信息缺失的合理命中」。
- **弹幕数量——不入快速分，改 UI 层惰性二次排序**：
  - **为何不入分**：search/bangumi 不返回逐集弹幕数，数量只能在「对单集额外 fetch」后得到。若把数量放进
    `scoreMatch`，则搜索瞬间需对每个候选逐条 fetch 才能打分 → 重新引入任务4 已消除的「手动选集切换卡顿」
    （违反「不得为打分而退回同步阻塞」）。故数量不进快速分。
  - **改为惰性二次排序**：`DanmakuControlPanel` 在某源 Tab 的结果列表 `else` 分支，对已按 score 降序到达的
    `active.matches` 再以「弹幕数量」做次级排序——`compareByDescending(score).thenByDescending(loadedCount)`，
    未加载（Loading/Failed/未触达）取 `Int.MIN_VALUE` 不干扰 score 主序。`remember` key 含
    `state.manualCounts`，数量回填后自动重排。数量本就只在用户切到该 Tab 后才逐集 fetch（`onLoadCounts`），
    故二次排序不引入任何额外请求或卡顿，任务4（切 Tab 不卡）不回归。
- **新增字段（默认值兼容）**：`DanmakuSearchQuery.year`、`DanmakuMatch.animeYear`、
  `PlayerEpisodeContext.seriesYear`，均为 `Int? = null`，旧调用方与 DTO round-trip 不破坏。
- **测试**：DanmakuMatcherTest 新增 `parseYear_fromBrackets`、`scoreMatch_prefersCorrectYear`、
  `scoreMatch_yearUnknown_isNeutral`；既有 season/episode/reject 断言在新权重下仍成立（已验证）。

## 影响

- 契约破坏：`DanmakuUseCase.resolve`/`manualFetch` 返回类型变更（同仓调用方一并改）；`DanmakuMatch`
  与 `DanmakuConfig` 加字段（默认值兼容，DTO round-trip 已同步）。§13 追加 `DanmakuSearchQuery.year`、
  `DanmakuMatch.animeYear`、`PlayerEpisodeContext.seriesYear`（均 `Int? = null`，默认值兼容）。
- 模块：danmaku-api/ui/source-dandanplay/source-dandanplay-compatible、data、feature/player、
  video-player-api/ui、video-player-backend-mpv。
- 测试：DanmakuMatcherTest、DanmakuUseCaseTest、DanmakuHostStateTest 重写；全量 desktop + Android
  编译通过，弹幕测试全绿（唯一失败 `DataModuleTest` 为 Stage 8 既有遗留，见 stage-follow-ups）。
  §13 追加 `parseYear_fromBrackets`/`scoreMatch_prefersCorrectYear`/`scoreMatch_yearUnknown_isNeutral`。

## 新增限制与依据（AGENTS 强制说明）

- `MATCH_ACCEPT_THRESHOLD = 0.5`：依据「标题完全相同但季/集/年份均未知」综合分 = 0.725 的下界推导
  （§13 新权重 0.45/0.2/0.2/0.15），取 0.5 纳入「标题强相似、季集年份缺失」的合理命中、排除「仅搜到
  无关番剧」。已注释、集中、可调、可观测（命中/跳过均打日志）。不改变成功路径，不静默截断合法内容。
- `parseYearFromTitle` 年份 plausible 范围 1900..2100（§13）：仅对 `(YYYY)` 解析结果做有效性过滤，
  滤掉非年份的 4 位括号数字（如版本号 `(1024)` / `(2999)`），避免污染 yearScore。非内容截断——真实
  首播年份必落此区间，合法年份不受影响；超出范围的括号数字本就不是年份，返回 null 取中性分。
- 渲染密度：`densityLimit` 沿用既有配置；无空轨时丢弃低优先级弹幕并保留（非静默吞）。无新增固定超时。
