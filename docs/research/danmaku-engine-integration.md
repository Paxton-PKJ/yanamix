# 弹幕引擎接入调研（参考 open-ani/animeko danmaku 包）

> 类型：调研结果文档（非 Stage Plan、非 ADR）。本文用于在动工前对齐方案，后续若落地需按 AGENTS.md 规则补 ADR / Stage Plan。
>
> 目标平台：Android（手机 / 平板 / TV）、Windows、Linux（预支持）、Apple（预支持）。
>
> 项目性质：**商业闭源**。这一点直接决定了「能不能照搬 animeko 代码」，见 §4.6 许可证约束。

---

## 1. 结论速览（TL;DR）

1. **可行**。Yanamix 已有的 `MediaPlayer` 事件流、`feature/player` 元数据、`SettingsStore` 持久化、Koin DI、聚合 datasource 模式，都能干净地承载一个「多源在线弹幕」子系统，无需推翻现有播放架构。
2. **架构对齐度高**。「多弹幕服务器 / 自动匹配 / 设置增删与开关 / 播放内开关」这组需求，可直接复刻 Yanamix 现有的两套成熟模式：`datasource-api + 多 datasource 实现 + DatasourceCapabilities`（多源 + 能力声明）与 `RealTrackSelectionRepository`（按 JSON 存进 `SettingsStore` 的列表型偏好）。
3. **两个硬约束必须先定调，否则后面会返工**：
   - **（许可证）animeko 是 GPLv3，不能把其 danmaku 代码复制进闭源工程**。只能参考架构思路 + 直接调用弹幕服务器公开 API（如弹弹play），渲染层必须**独立重写（clean-room）**。见 §4.6。
   - **（渲染飞地）Windows 桌面用 libmpv `--wid` 把视频渲染进一个重量级 AWT 子窗口**（见 ADR-0018、`DesktopPlayerSurfaceHost`）。Compose 弹幕叠加层若直接盖在它上面会被原生窗口**遮挡（airspace 问题）**，这和 animeko 的纯 Compose 表面前提不同。Android 没有此问题。Windows 需走「弹幕转 ASS 交给 mpv 原生渲染」或「独立透明叠加窗」方案。见 §5.2 与 §6.4。
4. **时间同步要点**：弹幕时钟不能直接用 `PlayerEvent.PositionChanged` 逐帧驱动（该事件频率低，约秒级，面向进度上报）。应以该事件做**锚点**，在两次事件之间用本地帧时钟插值推进，并在 `SeekCompleted` / 暂停 / `StateChanged` 时重新对齐 / 重排。见 §6.3。
5. **匹配难点**：Yanamix 播放的是 Emby 流，**没有本地文件**，无法用弹弹play 最稳的「文件 hash 匹配」。需以「标题 + 季 + 集号 + 时长」做检索匹配，并提供**手动搜索选集**兜底 UI。见 §6.5。

---

## 2. 调研范围与方法

**范围**：弹幕**引擎接入**的架构调研——模块边界、数据流、渲染叠加、时间同步、多源搜索/匹配/聚合、设置与持久化、DI 接线。不含具体 UI 视觉稿、不含逐行实现。

**方法与工具可用性说明（重要，符合 AGENTS.md「显式暴露问题」原则）**：

- Yanamix 现状部分：**逐文件读取源码核验**，下文带 `路径:行号` 的结论均可复查。
- animeko 内部细节部分：调研当时 **WebSearch / WebFetch / `gh` / 子 agent 均因模型分类器临时不可用而被拦截**，无法实时拉取 animeko 仓库与弹弹play 官方文档。因此 §4 中 animeko 模块名、类名、API 路径标注为 **「待核验（unverified）」**，来自既有背景知识，落地前必须按 §9 的命令对照实际仓库与官方文档核对，不得直接当成事实写进代码或 ADR。

---

## 3. 需求拆解

用户原始需求 → 拆成可落地的能力点：

| # | 需求原文 | 拆解能力点 |
|---|---|---|
| R1 | 在播放器中接入弹幕系统 | 播放页叠加一层弹幕渲染，受播放时间/暂停/seek 驱动 |
| R2 | 通过多弹幕服务器在线搜索正在播放媒体的弹幕 | 多 `DanmakuProvider`，对当前媒体并发检索 |
| R3 | 在所选的弹幕服务器中自动匹配 | 按 标题/季集/时长 自动匹配 episodeId 并拉取弹幕；失败可手动选 |
| R4a | 在设置中填写添加弹幕源、开启/关闭 | 设置页弹幕源列表（增/删/启停），持久化 |
| R4b | 播放时也能添加/开启/关闭 | 播放内弹幕控制面板（启停、临时加源、显示开关） |

---

## 4. animeko danmaku 包架构参考（⚠ 待核验）

> 本节为架构参考，类名/路径以实际仓库为准（§9 提供核验命令）。这里关注**值得借鉴的结构思想**，而非可复制的代码。

### 4.1 模块划分（思想）

animeko 把弹幕拆成「抽象 / 渲染 / 数据源」三类，和 Yanamix 拆 `video-player-api / video-player-ui / video-player-backend-*` 的思路同构：

- **danmaku-api（抽象层）**：弹幕领域模型（`Danmaku`、位置枚举、`DanmakuConfig`）、会话/时序抽象（`DanmakuSession`）、数据源抽象（`DanmakuProvider` / `DanmakuFetcher` / `DanmakuMatcher`）。无渲染、无具体 HTTP。
- **danmaku-ui（渲染层）**：纯 Compose 的 `DanmakuHost` + `DanmakuHostState`，负责轨道（lane）分配、碰撞规避、滚动动画、样式（字号/透明度/速度/显示区域）。只吃「状态对象」，不关心数据从哪来。
- **danmaku 数据源实现**：弹弹play（dandanplay）为主，另有自建聚合服务器/其他来源。每个实现 `DanmakuProvider`，类似 Yanamix 的 `datasource/emby` 实现 `MediaDatasource`。

### 4.2 数据模型（思想）

- `Danmaku`：`id`、来源、`playTimeMillis`（出现时间）、发送者、`location`、`text`、`color`。
- 位置 `DanmakuLocation`：`NORMAL`（从右向左滚动）/ `TOP`（顶部固定）/ `BOTTOM`（底部固定）。
- 展示包装：在 `Danmaku` 之上加「是否本人、是否屏蔽」等表现态。

### 4.3 时间轴 / 会话（思想，对 Yanamix 关键）

- `DanmakuSession` 吃一个「当前播放进度」的 `Flow`，吐出「此刻该出现哪些弹幕」的事件（新增 / seek 后重排 repopulate）。
- 核心是**时间驱动**：用一份按时间排序的弹幕列表 + 当前时间游标，配合本地时钟在事件之间插值，保证滚动平滑，同时在 seek/暂停时纠偏。Yanamix 必须复刻这套「低频锚点 + 本地插值」策略（§6.3）。

### 4.4 渲染引擎（思想）

- 纯 Compose / Canvas 绘制。把可视区域分成若干轨道，新弹幕进来时挑一条空闲轨道，从右边缘动画到左边缘；顶部/底部弹幕则按栈叠放。文本先测量宽度再决定速度与占用时长，避免重叠。
- **关键前提：视频表面是 Compose 可叠加的**。animeko 桌面端播放器表面可被 Compose 叠层覆盖，所以纯 Compose overlay 成立。**Yanamix Windows 端不满足此前提**（§5.2）。

### 4.5 弹弹play 匹配流程（思想，⚠ API 细节待核验）

典型两条路径：

1. **文件特征匹配**：文件名 + 文件大小 + 前 16MB 的 hash + 时长 → `match` 接口 → 直接拿到 `episodeId`。**Yanamix 拿不到本地文件，这条基本不可用。**
2. **名称检索匹配**：按番名搜索 → 选中作品 → 取分集 → 得到 `episodeId`。
3. 拿到 `episodeId` 后 → `comment/{episodeId}` 拉评论。返回里每条形如 `p="时间,模式,颜色,uid"` + `m=文本`，模式区分 滚动/顶部/底部。

> 弹弹play v2 API 一般需要注册 **AppId + AppSecret**，并对请求做 **签名（X-AppId / X-Signature / X-Timestamp 之类）**。这是真实接入约束，需在 provider 实现内处理，凭证不可硬编码进客户端明文（见 §7 风险）。具体 header/签名算法以官方文档为准。

### 4.6 ⚠ 许可证约束（必须最先决策）

- **animeko 采用 GPLv3**。把其 danmaku 任意源码（含渲染算法实现、provider 实现）复制/改编进 **Yanamix 这一商业闭源工程，会违反 GPL 传染条款**。
- **可以做的**：阅读其架构、借鉴模块边界与时序思想；直接对接**弹幕服务器的公开 HTTP API**（API 本身不是 GPL 代码）。
- **必须做的**：弹幕**渲染层、会话/时序、provider 客户端一律独立重写（clean-room）**，不抄 GPL 源码。
- 建议：动工前出一条 ADR 固化「参考但不复制，渲染独立实现」的边界，避免后续 PR 夹带 GPL 片段。

---

## 5. Yanamix 现状映射（✅ 已核验源码）

### 5.1 播放器 API：时间与事件如何暴露

- `MediaPlayer`（`shared/video-player/video-player-api/.../MediaPlayer.kt:6`）：`state: StateFlow<PlayerState>`、`events: Flow<PlayerEvent>`、`capabilities`。
- **当前播放位置不在 `state` 里**（`PlayerState` 只是 `Idle/Playing/Paused/...` 枚举，`PlayerState.kt:5`）。**位置走事件流** `PlayerEvent.PositionChanged(position)`（`PlayerEvent.kt:9`），另有 `SeekCompleted`、`PauseCheckpoint`、`StateChanged`（`PlayerEvent.kt`）。
- 结论：**弹幕时钟的输入 = 订阅 `player.events` 的 `PositionChanged`**，并结合 `StateChanged`(Playing/Paused) 与 `SeekCompleted` 做启停/重排。`video-player-ui` 已经在这么订阅（`PlayerUiPlaceholder.kt:82-110`）。

### 5.2 渲染表面：⚠ 平台差异是最大技术风险

- 叠加层的物理位置：`PlayerUiPlaceholder.kt:192-209` 的 `Box` 内，`PlayerSurfaceHost` 之上、控制条之下——这是弹幕 overlay 的天然插入点。
- **但表面是平台原生的**：
  - **Android**：`SurfaceView`（`AndroidPlayerSurfaceHost.kt:47`）。同一窗口内、在 `AndroidView` 之后绘制的 Compose 内容会盖在其上 → **Compose 弹幕 overlay 可行**（注意别把 SurfaceView 设成 ZOrderOnTop）。
  - **Windows 桌面**：libmpv `--wid` 渲染进一个重量级 `java.awt.Canvas`，包在 `SwingPanel` 里（`DesktopPlayerSurfaceHost.kt:36-58、124-128`；渲染路径见 ADR-0018、Stage 6.1 spike report）。**重量级 AWT 组件永远盖在 Compose（Skia 轻量层）之上 → Compose 弹幕 overlay 会被视频窗口遮挡，看不见（经典 AWT/Swing airspace 问题）。**
- 结论：**不存在一套 Compose overlay 通吃所有平台**。Android 用 Compose overlay；Windows 必须另寻路（§6.4）。这是 Yanamix 与 animeko 的根本差异（animeko 桌面表面可被 Compose 叠加）。

### 5.3 feature/player：匹配所需元数据

- `PlayerRoute`（`shared/feature/player/.../PlayerRoute.kt:29`）入参只有 `mediaRef: MediaRef`、`resume`，外加 `playbackUseCase`、`playerFactory`、`trackSelectionRepository`。
- 准备结果 `PreparedPlayback.media: PlayerMedia` 带 `title`、`duration`、`metadata: Map<String,String>`（`PlayerMedia.kt:5`）。
- 更丰富的匹配元数据在 domain：`MediaDetail`（`MediaDetail.kt`）有 `title/type/runtime/productionYear/externalIds(TMDB/TVDB/IMDB)/seasons/episodes`；`EpisodeSummary`（`EpisodeSummary.kt`）有 `seasonNumber/episodeNumber/title/runtime`。
- `RealPlaybackUseCase.prepare` 内部已会调用 `datasource.details(...)`（`RealPlaybackUseCase.kt:152`），说明详情数据在播放准备链路里本就可得。
- 结论：自动匹配需要的 标题/季/集/时长/外部 id **都拿得到**，但当前没透传到弹幕逻辑。最干净的做法是新增一个 `DanmakuUseCase.resolve(mediaRef)`，内部取详情 + 扇出 provider（§6.5）。

### 5.4 设置与持久化：现成可复刻的模式

- 设置页：`SettingsScreen.kt` / `SettingsStateHolder.kt` / `SettingsUiState.kt` / `SettingsRoute.kt`。新增一个「弹幕」分区就是在 `SettingsScreen` 加 Row + 一个 `SettingsUiState.Content` 字段 + StateHolder 读写。
- 持久化抽象：`SettingsStore`（`shared/platform/api/.../storage/SettingsStore.kt:3`）只有 `readString/writeString/readBoolean/writeBoolean`。
- **列表型偏好的标准写法已有范例**：`RealTrackSelectionRepository`（`shared/data/.../playback/RealTrackSelectionRepository.kt`）把「每媒体的轨道选择」用 `kotlinx.serialization` 序列化成 JSON 字符串塞进 `SettingsStore`。**弹幕源列表、弹幕全局配置照此办理**：一个 `DanmakuSettingsRepository`，key 如 `danmaku.sources` / `danmaku.config`，value 是 JSON。
- 语言偏好的「key 常量 + 选项列表」模式见 `PlaybackLanguageSettings`（被 `SettingsStateHolder.kt:8` 引用），弹幕配置可仿建 `DanmakuSettings` 常量持有者。

### 5.5 DI 接线

- 分层 module：`dataFakeModule` / `dataRealServerModule`（`shared/data/.../DataModule.kt`）、`embyDatasourceModule`、`MpvPlayerBackendModule`、平台 module 等，由 app 入口在 `App.kt` 组合。
- `PlayerRoute` 在 `App.kt:383` 被装配，依赖从 DI 取。
- 结论：新增 `danmakuModule`（绑定 providers + `DanmakuUseCase` + `DanmakuSettingsRepository`），在 app 入口 `App.kt` 注入，`PlayerRoute` 多收一个 `danmakuUseCase` 参数即可。

### 5.6 是否已有弹幕痕迹

- 全仓搜索 `danmaku|弹幕|bullet comment|barrage`：**无任何命中**。绿地新建。

---

## 6. 集成设计建议

### 6.1 模块划分提案（对齐现有聚合模块约定）

新增 `shared/danmaku/` 聚合模块组（与 `shared/video-player`、`shared/playback` 同风格，见 `01-initial-project-structure.md` §聚合模块约定）：

```text
shared/danmaku/
├── danmaku-api/                # 抽象+模型：Danmaku/DanmakuLocation/DanmakuConfig/
│                               # DanmakuProvider/DanmakuMatcher/DanmakuSession。禁止 HTTP/Compose/具体源依赖
├── danmaku-ui/                 # 纯 Compose 渲染：DanmakuHost + DanmakuHostState。仅依赖 ui/foundation、ui/adaptive
├── danmaku-source-dandanplay/  # 弹弹play 的 DanmakuProvider 实现（Ktor）。唯一允许写弹弹play 协议/DTO/签名
└── danmaku-testing/            # fake provider、fixtures（可选，配合 TDD）
```

聚合编排（`DanmakuUseCase`：取详情 + 扇出多 provider + 合并）建议**放进 `shared/data`**，与 `PlaybackUseCase` 同位，理由是 `feature/player` 当前只允许依赖 `shared:data` + `video-player-api/ui`（见依赖图）。这样不动既有「feature 只走 data」的防火墙。代价是 `shared/data` 体积增长——可接受。

> 备选：让 `feature/player` 直接依赖 `danmaku-api`/`danmaku-ui`。这会扩展依赖规则，属**中变更，需 ADR**。渲染层 `danmaku-ui` 作为 UI 模块被 feature 依赖问题不大；但数据/编排入口仍建议收敛到 `shared:data` 暴露的 facade。

### 6.2 依赖方向（建议）

```text
shared:data
  -> shared:danmaku:danmaku-api        # 用抽象做编排
  -> (DI 注入) shared:danmaku:danmaku-source-dandanplay

shared:feature:player
  -> shared:data                       # 取 DanmakuUseCase（已允许）
  -> shared:danmaku:danmaku-ui         # 渲染 DanmakuHost（新增允许项，建议 ADR 记录）
  -> shared:video-player:video-player-ui

shared:danmaku:danmaku-ui
  -> shared:danmaku:danmaku-api
  -> shared:ui:foundation, shared:ui:adaptive   # 禁止依赖 data/datasource/具体 provider

shared:danmaku:danmaku-source-dandanplay
  -> shared:danmaku:danmaku-api
  -> shared:platform:api               # 走平台 HTTP/存储抽象
```

禁止项（仿 datasource 规则）：`danmaku-api`/`danmaku-ui` 不得依赖任何具体 provider；具体 provider 的协议 DTO/签名不得外泄到 feature/ui。多源差异通过「Provider 能力声明」表达，UI 不写 `if (dandanplay)`。

### 6.3 弹幕时钟同步策略（必须）

- 输入：`player.events` 的 `PositionChanged`（锚点，低频）+ `StateChanged`(Playing/Paused) + `SeekCompleted`。
- 机制：收到 `PositionChanged` 时记录 `(anchorPos, anchorWallClock)`；渲染用本地帧时钟 `now` 推出 `estimatedPos = anchorPos + (now - anchorWallClock) * speed`，驱动弹幕滚动 → 平滑。
- 纠偏：每次 `PositionChanged` 重设锚点；`Paused` 时冻结本地推进；`SeekCompleted` 时清空在屏弹幕并按新位置 **repopulate**；倍速变化时更新 `speed`。
- 理由：`PositionChanged` 面向进度上报、频率约秒级（见 `PlayerPlaybackEventBridge` 的节流语义与 ADR-0013 限频策略），**不可**直接当 60fps 动画时钟。
- **不新增无依据的硬超时/截断**（遵 AGENTS.md）：弹幕拉取失败就显式报错/置空该源，不静默吞。

### 6.4 渲染叠加层方案（分平台，关键决策点）

| 平台 | 推荐方案 | 说明 |
|---|---|---|
| Android / 触屏 / TV | **Compose overlay**（`DanmakuHost` 放进 `PlayerUiPlaceholder` 的 Box，盖在 SurfaceView 之上） | 满足同窗口 z-order；确认 SurfaceView 不置顶 |
| Windows 桌面 | **优先「弹幕转 ASS 交 mpv 原生渲染」**；备选「独立透明叠加窗」 | Compose overlay 会被 `--wid` 原生窗口遮挡，不可用 |

Windows 两方案权衡：

- **A. 弹幕 → ASS 字幕轨，交给 libmpv 渲染**（推荐先验证）：把匹配到的弹幕生成 ASS（带滚动/定位/颜色），通过 mpv 加载为附加字幕轨/overlay。优点：彻底绕开 airspace，复用 mpv 已验证的字幕渲染管线（Stage 6.1 已证 mpv 原生渲染字幕 OK）；跨平台一致（Android 端 mpv 也能用，未来 Linux 同理）。缺点：动态交互（点弹幕、实时增删/屏蔽）弱；需要把弹幕「编译」成 ASS 并随 seek 重灌。
- **B. 独立透明、点击穿透的叠加窗**跟随视频子窗区域：保留 Compose 渲染与交互。缺点：Windows 上要处理分层窗口（透明 + 点击穿透 + 跟随移动/缩放/遮挡/全屏），复杂且易出多窗口同步 bug。
- **C. 改桌面渲染为 libmpv render API（OpenGL/软件→Compose 纹理）**：能让 Compose overlay 复活，但 **ADR-0018 已明确否决 Windows 生产用 render API、改用 `--wid`**。重开此决策属**大变更**，需 Change Proposal + 用户确认，**不建议**为弹幕单独推翻。

> 倾向：先做 **A（ASS via mpv）** 做 Windows/桌面与移动端的统一渲染底座，Android 若要更强交互可叠加 Compose 方案。这条最省事且与既有 mpv 管线一致。最终需一条 ADR 定平台渲染矩阵。

### 6.5 多源搜索 / 自动匹配 / 聚合（R2、R3）

- `DanmakuProvider`（抽象）：`suspend fun match(query): List<DanmakuMatch>`、`suspend fun fetch(matchId): List<Danmaku>`、`val capabilities`（是否支持 hash 匹配、是否需要凭证等）。
- `DanmakuUseCase.resolve(mediaRef)`（在 `shared:data`）：
  1. 取 `MediaDetail`/`EpisodeSummary`（标题、季、集号、时长、externalIds）。
  2. 对**已启用**的 providers **并发** `match`（fan-out），失败的源**显式标记失败**，不拖累其他源。
  3. 自动选最佳匹配（标题相似度 + 集号 + 时长接近度打分）；无把握时回退「手动搜索选集」UI（仿 animeko 的弹幕源选择对话框）。
  4. `fetch` 命中弹幕，**合并多源**（按时间排序，可选按内容去重），交给会话/渲染。
- Emby 流没有本地文件 → **以名称/季集/时长匹配为主**，hash 匹配作为「provider 能力」可选项（多数情况下不可用）。这是匹配质量的主要风险点，手动兜底是必需项。

### 6.6 设置内 增删/开关（R4a）

- `DanmakuSettingsRepository`（`shared:data`，仿 `RealTrackSelectionRepository`）：
  - `danmaku.sources` → JSON：`[{id, name, baseUrl, kind, enabled, credentialsRef?}]`
  - `danmaku.config` → JSON：`{enabled, opacity, speed, fontScale, displayAreaRatio, allowTop, allowBottom, allowRolling, blockKeywords[]}`
- 设置页加「弹幕」分区：源列表（每行启停 Switch + 删除）、添加源对话框（仿 `ServerManagement` 登录弹窗交互）、全局弹幕开关与样式项。
- 凭证（弹弹play AppSecret 等）**不与普通配置同存明文**，走 `TokenStore`/安全存储（见 ADR-0011 desktop 安全存储），仅存引用。

### 6.7 播放内 添加/开关（R4b）

- 播放页弹幕控制（叠加在控制层）：总开关、显示区域/透明度/速度快捷调节、临时启停某源、对当前集「重新匹配 / 手动选集」。
- 这些操作改 `DanmakuHostState`（即时生效）+ 落 `DanmakuSettingsRepository`（持久）。
- 横屏侧边栏放置原则遵循既有记忆：未经指定不在侧边栏放返回/多余按钮（见 ADR-0022），弹幕控制应做成播放控制层内的面板而非塞侧边栏。

---

## 7. 关键风险与决策点（建议各出一条 ADR）

1. **许可证边界**（§4.6）：参考 animeko 但不复制 GPL 代码，渲染/会话/provider 独立实现。——动工前必须定。
2. **平台渲染矩阵**（§6.4）：Windows = ASS-via-mpv（推荐）/ 透明叠加窗；Android = Compose overlay。是否统一走 ASS？——影响 `danmaku-ui` 是否需要、影响模块划分。
3. **弹幕编排归属**（§6.1）：`DanmakuUseCase` 放 `shared:data`（不动依赖防火墙，推荐）vs 让 `feature/player` 直依 `shared:danmaku`（需扩依赖规则）。
4. **凭证与签名**（§4.5、§6.6）：弹弹play AppId/Secret 的存放与请求签名；闭源客户端如何避免密钥明文泄露（可能需服务端代理签名）。——合规与安全风险。
5. **匹配兜底 UI**（§6.5）：自动匹配不可靠时的手动选集流程，属导航/交互契约，需登记到 `01-navigation-map.md`。

---

## 8. 建议落地顺序（增量、可验证）

> 当前主线在 Stage 8（详情页/轨道选择）。弹幕是新特性域，建议作为独立特性推进，每步可单测/可联调。

1. **S0 决策**：出 ADR——许可证边界 + 平台渲染矩阵 + 编排归属。
2. **S1 抽象**：建 `danmaku-api`（模型 + `DanmakuProvider`/`DanmakuSession` 抽象）+ `danmaku-testing` fake，commonTest 覆盖时序/匹配打分（TDD）。
3. **S2 数据**：`danmaku-source-dandanplay`（Ktor + 签名）+ `DanmakuUseCase`（fan-out/合并）+ `DanmakuSettingsRepository`（JSON 持久化）+ `danmakuModule` DI。先不接 UI，用测试驱动匹配/拉取。
4. **S3 渲染（按 S0 决策）**：
   - ASS 路线：弹幕→ASS 生成器 + 经 `MediaPlayer` 加载附加字幕/overlay；Windows + Android 同步验证。
   - 或 Compose 路线：`danmaku-ui` 的 `DanmakuHost`（Android 先行），Windows 另议。
5. **S4 播放接线**：`PlayerRoute` 注入 `danmakuUseCase`，订阅 `PositionChanged` 驱动时钟，叠加渲染；联调 播放/暂停/seek/倍速。
6. **S5 设置 UI**：设置页弹幕分区（增删/启停/样式）。
7. **S6 播放内控制**：播放控制层弹幕面板 + 手动选集兜底。
8. **S7 多端**：TV 焦点、桌面、横竖屏适配；多源聚合与去重打磨。

---

## 9. 待验证事项（外部工具恢复后立即执行）

> 调研时外部检索被拦截，§4 全部需对照实际仓库/文档核验。命令示例（Git Bash / `gh` 可用时）：

- [ ] animeko 弹幕模块真实结构：
  ```bash
  gh api repos/open-ani/animeko/git/trees/HEAD?recursive=1 \
    --jq '.tree[].path | select(test("danmaku"; "i"))'
  ```
- [ ] 确认 animeko 许可证：
  ```bash
  gh api repos/open-ani/animeko --jq '.license'
  ```
- [ ] 核对 `Danmaku` / `DanmakuLocation` / `DanmakuSession` / `DanmakuProvider` 真实类名与签名（读上一步命中的文件）。
- [ ] 弹弹play 官方 API：`match` / 搜索 / `comment/{episodeId}` 的真实路径、鉴权（AppId/Secret + 签名 header）、`p` 字段格式、限流与 chConvert 参数。
- [ ] 核验 Yanamix Android `SurfaceView` 是否被置顶（ZOrderOnTop / zOrderMediaOverlay），确认 Compose overlay z-order 成立。
- [ ] 验证「弹幕→ASS 交 mpv 渲染」在 `MpvMediaPlayer` 上的可行接口（附加字幕轨/`sub-add`/overlay），确认 seek 重灌成本。

---

## 10. 参考链接

- open-ani/animeko：https://github.com/open-ani/animeko
- 弹弹play 开放平台（API 文档，待核验最新地址）：https://api.dandanplay.net/
- 项目内相关：`docs/adr/0018-stage-6-lgpl-native-artifacts-and-renderapi.md`（Windows `--wid` 决策）、`docs/spikes/stage-6.1-libmpv-native-render-validation.md`（mpv 原生字幕渲染已验证）、`docs/01-initial-project-structure.md`（模块/依赖边界）、`shared/data/.../playback/RealTrackSelectionRepository.kt`（列表型偏好持久化范例）。

---

## 变更记录

| 日期 | 版本 | 变更 | 原因 |
|---|---|---|---|
| 2026-06-20 | v1.0 | 初版弹幕引擎接入调研 | 用户要求参考 animeko danmaku 包调研接入方案并生成调研文档 |
