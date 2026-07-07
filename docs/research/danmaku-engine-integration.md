# 弹幕系统接入调研（独立调研版，参考 mediamp / animeko 弹幕引擎）

> 类型：调研结果文档（非 Stage Plan、非 ADR）。本文用于在动工前对齐方案，落地时按 AGENTS.md 补 ADR / Stage Plan。
>
> 目标平台：Android（手机 / 平板 / TV）、Windows、Linux（预支持）、Apple（预支持）。
>
> 项目性质：**LGPL 商业化目标**。这一点直接决定「能参考什么、能链接什么、什么必须独立重写」，见 §1.3 与 §4。
>
> 本版为**重新独立调研**，不沿用旧版结论。已用 GitHub API / raw 源码**实测核验** mediamp 与 animeko 两个参考工程的模块结构、许可证、弹幕引擎真实类型签名、弹弹play v2 接口形态；带 `路径:行号` 的本仓结论均逐文件读取核验。

---

## 1. 结论速览（TL;DR）

1. **可行，且与现有架构对齐度高**。Yanamix 已有的 `MediaPlayer` 事件流（`PlayerEvent`）、`feature/player` 元数据链路、`SettingsStore` + `RealTrackSelectionRepository` 列表型持久化、`MediaDatasource` 多源 + `DatasourceCapabilities` 能力声明、Koin 分层 module，全都能干净承载一个「多源在线弹幕」子系统，无需推翻播放架构。

2. **参考标的纠正（关键）**：用户指定的可参考实现是 **mediamp 的弹幕引擎**。**实测核验结论：mediamp 仓库本身不含弹幕模块**（其模块只有 `mediamp-api / -ui / -compose / -mpv / -exoplayer / -vlc / -ffmpeg ...`，无 `danmaku`），许可证为 **Apache-2.0**。真正的弹幕引擎在**同组织的 animeko 工程**里（`danmaku/api`、`danmaku/ui`、`danmaku/ui-config`、`danmaku/dandanplay`），而 **animeko 是 AGPL-3.0**。两者必须分开对待，见 §1.3 / §4。

3. **三个硬约束必须先定调，否则返工**：
   - **（许可证，最关键）** 弹幕引擎源码在 **AGPL-3.0** 的 animeko 里。**AGPL 比 GPL 更严（含网络分发传染条款）**，把它的 danmaku 源码（渲染算法、provider、会话）复制/改编进 **LGPL 商业工程会造成许可证冲突**。可以**参考架构思想 + 直接调用弹幕服务器公开 HTTP API**，但渲染层 / 会话时序 / provider 客户端必须**独立重写（clean-room）**。mediamp（Apache-2.0）可安全参考/链接，但它不提供弹幕能力。见 §4。
   - **（渲染飞地 — 已解决）** Windows 桌面用 libmpv `--wid` 把视频渲染进重量级 AWT 子窗口（ADR-0018、`DesktopPlayerSurfaceHost`），但项目已建成 `DesktopPlayerOverlayWindow`（独立透明 Win32 owned HWND + Skia/D3D11 硬件加速），播放控制层已在其上正常运行。弹幕 Compose 层放入同一 overlay 即可，**airspace 问题已解决**。Android 同样无此问题。全平台统一 Compose 渲染可行。见 §6.4。
   - **（时间同步）** 弹幕时钟不能逐帧用 `PlayerEvent.PositionChanged` 驱动（该事件面向进度上报、约秒级）。须以它做**锚点**，两锚点间用本地帧时钟插值推进，并在 `SeekCompleted` / 暂停 / `StateChanged(Loading)` / 倍速变化时重排纠偏。见 §6.3。

4. **本仓现状**：全仓搜索 `danmaku|弹幕|barrage|bullet` —— **零命中**，绿地新建。

---

## 1.1 用户需求拆解 → 能力点

| # | 需求原文 | 能力点 |
|---|---|---|
| R1 | 在播放器中加入弹幕系统 | 播放页叠加弹幕渲染层，受播放时间/暂停/seek/倍速驱动 |
| R2 | 在线搜索弹幕 | 对当前媒体向多个弹幕源检索匹配（自动 + 手动选集兜底） |
| R3 | 添加弹幕 API（源） | 设置内增删/启停弹幕源，持久化；可填自建/第三方源 |
| R4 | 弹幕关键词屏蔽 | 关键词 / 正则黑名单过滤，渲染前剔除 |
| R5 | 识别各弹幕源的标签文本代码，渲染表情 | 各 provider 的标签语法（如 `[emoji]`/转义/BBCode 类）→ 统一富文本/表情模型 → 渲染 |
| R6 | 弹幕渲染区域设置 | 显示区域占比、行数/轨道、顶/底/滚动开关、透明度、字号、速度 |
| R7 | 弹幕时间轴调整 | 全局时间偏移（提前/延后秒数），叠加源自带 `shift` 偏移 |
| R8 | 其他常见弹幕功能 | 总开关、不透明度、防挡字幕、合并去重、限流密度、彩色弹幕开关、（可选）发送弹幕 |

---

## 1.3 两个参考工程定性（实测核验）

| 工程 | 是否含弹幕引擎 | 许可证 | 对本项目（LGPL 商业）可用度 |
|---|---|---|---|
| **mediamp**（open-ani/mediamp） | **否**（仅播放器：`mediamp-api/-ui/-compose/-mpv/-exoplayer/-vlc/-ffmpeg/...`） | **Apache-2.0** | 可安全参考甚至链接，但**它没有弹幕能力**，对本需求帮助有限 |
| **animeko**（open-ani/animeko） | **是**（`danmaku/api`、`danmaku/ui`、`danmaku/ui-config`、`danmaku/dandanplay`） | **AGPL-3.0** | **只能参考架构思想，不能复制源码**；按 clean-room 独立重写 |

> 实测命令见 §9。结论：用户要参考的「mediamp 弹幕引擎」实际是 **animeko 的弹幕模块**（mediamp 是 animeko 抽出的播放器内核，不含弹幕）。下文 §4 的类型签名取自 **animeko 真实源码**，仅作**架构对照**，落地必须独立实现。

---

## 2. 调研范围与方法

**范围**：弹幕系统**接入架构** —— 模块边界、数据流、渲染叠加（分平台）、时间同步、多源在线搜索/匹配/聚合、标签文本与表情渲染、关键词屏蔽、渲染区域/时间轴设置、持久化、DI 接线、落地顺序、风险。不含 UI 视觉稿、不含逐行实现。

**方法**：
- Yanamix 现状：**逐文件读取源码核验**（带 `路径:行号`）。
- 参考工程（mediamp / animeko）：本轮**已用 GitHub API + raw 源码实测**（许可证、模块树、弹幕真实类型签名、弹弹play 接口）。下文标 `(animeko 实测)` 的为真实核验、仅作架构参考。
- 弹弹play 协议细节：已从 animeko 的 `DandanplayClient` 实测出**接口路径与签名机制**；具体配额/字段以**弹弹play 官方文档为准**（§9 列出待二次核验项）。

---

## 3. animeko 弹幕引擎架构参考（✅ 实测，仅供架构对照，禁止复制源码）

> 以下类型签名来自 animeko `main` 分支真实源码，用于说明**值得借鉴的结构与时序思想**。**因 AGPL，不得复制/改编其实现进本工程。**

### 3.1 模块三分（与 Yanamix `video-player-api/-ui/-backend` 同构）

- `danmaku/api`：领域模型 + 会话 + provider 抽象。无渲染、无具体 HTTP。
- `danmaku/ui-config`：`DanmakuConfig` / `DanmakuStyle`（渲染配置，独立成模块便于 api 与 ui 共享）。
- `danmaku/ui`：纯 Compose 渲染引擎（`DanmakuHost` + `DanmakuHostState` + 轨道）。只吃状态对象。
- `danmaku/dandanplay`：弹弹play 的 provider 实现（Ktor + 签名）。协议 DTO 收敛在此。

### 3.2 领域模型（animeko 实测）

```kotlin
// danmaku/api/.../DanmakuInfo.kt
data class DanmakuInfo(
    val id: String, val serviceId: DanmakuServiceId, val senderId: String,
    val content: DanmakuContent,
) { val playTimeMillis; val color; val text; val location } // 委托到 content
data class DanmakuContent(
    val playTimeMillis: Long, val color: Int /*RGB*/, val text: String, val location: DanmakuLocation,
)
enum class DanmakuLocation { TOP, BOTTOM, NORMAL }   // 顶部固定 / 底部固定 / 从右向左滚动
value class DanmakuServiceId(val value: String) {     // 多源：Dandanplay / Bilibili / AcFun / Baha / ...
    companion object { val Dandanplay = DanmakuServiceId("Dandanplay"); /* ... */ }
}
```

### 3.3 会话 / 时序（animeko 实测，对 Yanamix 关键）

```kotlin
// danmaku/api/.../DanmakuSession.kt
interface DanmakuSession {
    val events: Flow<DanmakuEvent>   // 吐「此刻该出现哪些弹幕」/「seek 后重排 Repopulate」
    fun requestRepopulate()
}
```
- 渲染态 `DanmakuHostState`（`danmaku/ui`）核心是**帧时间插值**：`interpolateFrameLoop()` / `tick()` / `repopulate(list, currentPlayMillis)` / `setPaused(pause)`。即「外部低频喂当前播放毫秒，内部用帧时钟（`frameTimeNanos`）平滑推进」。**这正是 Yanamix 必须复刻的策略**（§6.3）。

### 3.4 渲染引擎（animeko 实测）

- 轨道分两类：`FloatingDanmakuTrack`（滚动，含 `canPlace/tryPlace/willClash/isNonOverlapping` 碰撞规避 + `speedMultiplier` + 随机速度扰动）、`FixedDanmakuTrack`（顶/底固定，栈叠）。
- `DanmakuConfig`（`danmaku/ui-config` 实测）字段，**几乎 1:1 对应用户 R6/R7/R8**：
  `style(DanmakuStyle: fontSize/fontWeight/alpha/strokeColor/strokeWidth/shadow)`、`speed`、`safeSeparation`、`displayArea`(显示区域占屏比)、`enableColor`、`enableTop`、`enableFloating`、`enableBottom`、`isDebug`。
- **关键前提**：animeko 的视频表面是 Compose 可叠加的；**Yanamix Windows 端不满足**（§5.2）。

### 3.5 多源 provider + 匹配（animeko 实测）

```kotlin
// danmaku/api/.../provider/DanmakuProvider.kt
sealed interface DanmakuProvider {
    val providerId: DanmakuProviderId; val mainServiceId: DanmakuServiceId
    suspend fun fetchAutomatic(request: DanmakuFetchRequest): ...
}
class DanmakuFetchRequest(
    val subjectId, val subjectPrimaryName, val subjectNames: List<String>, val subjectPublishDate,
    val episodeId, val episodeSort, val episodeEp, val episodeName,
    val filename: String?, val fileHash: String?, val fileSize: Long?, val videoDuration: Duration,
)
// danmaku/api/.../provider/DanmakuMatcher.kt
fun interface DanmakuMatcher { fun match(list: List<DanmakuEpisodeWithSubject>): DanmakuEpisodeWithSubject? }
object DanmakuMatchers {
    fun first(); fun mostRelevant(targetSubjectName, targetEpisodeName) // 内部用 Levenshtein 编辑距离打分
}
```
- 匹配走「番名/季集/时长/（可选）文件 hash」。**Yanamix 播 Emby 流、无本地文件**，`fileHash/fileSize` 基本拿不到 → 以「标题 + 季集 + 时长」为主，hash 作为 provider 可选能力。

### 3.6 弹弹play v2 接口（animeko `DandanplayClient` 实测）

- 鉴权：HTTP header `X-AppId` / `X-Timestamp` / `X-Signature`，签名 = `Base64(SHA256(appId + timestamp + path + appSecret))`。**AppId/AppSecret 是接入约束，不可明文硬编码进客户端**（§7）。
- 端点：`GET /api/v2/search/anime`、`GET /api/v2/search/episodes`、`POST /api/v2/match`（文件特征匹配，可带 fileHash）、`GET /api/v2/comment/{episodeId}?chConvert=0&withRelated=true`（拉弹幕）、`GET /api/v2/bangumi/...`（取分集）。
- 评论格式（`MatchVideo.kt` 实测）：每条 `{ cid, p, m }`，`m`=文本；`p="time,mode,color,userId"`：`time`=秒(double)、`mode`(**1=滚动 / 4=底部 / 5=顶部**)、`color`=RGB int。分集还带 `shift: Double`（**弹幕时间偏移秒数**，直接服务 R7 时间轴）。

---

## 4. 许可证边界（LGPL 商业目标，必须最先决策）

- **animeko = AGPL-3.0**：最强 copyleft，含**网络服务分发传染**。把其 danmaku 任意源码（渲染算法、provider、会话）复制/改编进 **LGPL 商业 Yanamix 会冲突**。
- **mediamp = Apache-2.0**：宽松，可安全参考/链接 —— 但**不含弹幕**，对本需求无直接复用价值。
- **可以做**：阅读 animeko 架构、借鉴模块边界与「低频锚点 + 帧插值」时序思想；直接对接**弹幕服务器公开 HTTP API**（API 本身非 GPL 代码）。
- **必须做**：弹幕**渲染层 / 会话时序 / provider 客户端一律独立 clean-room 重写**，不抄 AGPL 源码（含算法逐行翻译）。
- **建议**：动工前出一条 ADR 固化「参考 animeko 架构但不复制 AGPL 源码、渲染独立实现、弹弹play 仅调公开 API」的边界，PR review 增加「禁止夹带 animeko 片段」检查项。

---

## 5. Yanamix 现状映射（✅ 逐文件核验）

### 5.1 播放器时间与事件（弹幕时钟输入）

- `MediaPlayer`（`shared/video-player/video-player-api/.../MediaPlayer.kt:6`）：`state: StateFlow<PlayerState>`、`events: Flow<PlayerEvent>`、`capabilities`。位置**不在 state**，走事件流。
- `PlayerEvent`（`PlayerEvent.kt`）可用信号：`PositionChanged(PlayerPosition)`、`SeekCompleted(PlayerPosition)`、`PauseCheckpoint`、`StateChanged(from,to)`、`BufferingChanged`、`FirstFrameRendered`、`PlaybackCompleted`。`PlayerPosition` 带 `position: Duration` + 可空 `duration`。
- 倍速：`PlaybackSpeed(rate: Float)`（`PlayerState.kt:23`）+ `MediaPlayer.setPlaybackSpeed(...)`。**但目前没有「倍速变化」事件**——弹幕时钟要拿当前 rate，需在调用 `setPlaybackSpeed` 处同步通知弹幕引擎（或新增一个 speed StateFlow，属小改）。
- `video-player-ui` 已有「单一收集器 + `rememberUpdatedState`」订阅范式（`PlayerUiPlaceholder.kt`，本会话刚重构），弹幕层应复用同一套、并在 `StateChanged(Loading)` 时随之复位（与切集逻辑一致）。

### 5.2 渲染表面（已解决，分平台统一 Compose）

- 叠加层物理插入点：`PlayerUiPlaceholder.kt` 的 `Box` 内、`PlatformPlayerSurfaceContent` 之上、控制层之下/同层。
- **Android**：`SurfaceView`，同窗口内其后绘制的 Compose 会盖在其上 → **Compose 弹幕层可行**（确认 SurfaceView 不 `setZOrderOnTop(true)`）。
- **Windows 桌面**：libmpv `--wid` → 重量级 `java.awt.Canvas`（`DesktopPlayerSurfaceHost.kt`）。虽然 AWT Canvas 会遮挡同窗口 Compose 内容，但项目**已有独立透明置顶 overlay 窗口**（`DesktopPlayerOverlayWindow.kt`）完整解决了 airspace 问题：
  - 独立 Win32 HWND，`transparent=true` + `undecorated=true`
  - 通过 `SetWindowLongPtrA(GWL_HWNDPARENT, ...)` 建立 owned 关系，Z-order 永远在 mpv canvas 之上
  - 渲染走 Skia/D3D11 硬件加速 + DWM per-pixel alpha 混合，无 GDI 性能损耗
  - 位置同步通过 `onGloballyPositioned` + `SetWindowPos` 实时跟踪视频区域
  - 全屏时 overlay 自动跟随 reparent 到全屏 canvas
  - 播放控制层已在此 overlay 内正常运作
- **结论：弹幕 Compose 层直接放入现有 overlay 窗口内容即可，桌面与 Android 统一使用 Compose 渲染**，无需 ASS 降级方案。

### 5.3 匹配所需元数据（都拿得到）

- `PreparedPlayback.media: PlayerMedia` 带 `title`、`duration`、`metadata`，本会话已新增 `episodeContext`（季集列表 + 当前集 SxxExx）。
- 更全的匹配键在 domain：`MediaDetail`（`title/type/runtime/productionYear/externalIds(TMDB/TVDB/IMDB)/seasons/episodes/seriesId`）、`EpisodeSummary`（`seasonNumber/episodeNumber/title/runtime`）。
- `RealPlaybackUseCase.prepare` 已会调 `datasource.details(...)`（本会话已为 logo/episodeContext 复用该详情抓取）。**自动匹配需要的标题/季/集/时长/外部 id 都可得**，只是未透传到弹幕逻辑 → 新增 `DanmakuUseCase.resolve(mediaRef)` 内部取详情 + 扇出 provider（§6.5）。

### 5.4 持久化（现成范式）

- `SettingsStore`（`shared/platform/api/.../storage/SettingsStore.kt`）：`readString/writeString/readBoolean/writeBoolean`。
- **列表型偏好标准写法已有范例**：`RealTrackSelectionRepository`（`shared/data/.../playback/RealTrackSelectionRepository.kt`）—— `kotlinx.serialization` 序列化成 JSON 塞 `SettingsStore`，并暴露 `observe(ref): Flow` 做跨屏同步 + `MutableSharedFlow` 写信号。**弹幕源列表、全局配置、关键词黑名单、每集源绑定照此办理**。
- 凭证（弹弹play AppSecret 等）走 `TokenStore`/安全存储（ADR-0011），不与普通配置同存明文。

### 5.5 多源能力声明 + DI（现成范式）

- `DatasourceCapabilities`（`datasource/api/.../DatasourceCapabilities.kt`）—— 多源差异用「能力字段」表达，UI 禁 `if(emby)`。弹幕 provider 仿此建 `DanmakuProviderCapabilities`（是否支持 hash 匹配 / 是否需凭证 / 是否支持发送 / 支持的标签语法集）。
- DI 分层 module（`DataModule.kt` 的 `dataFakeModule`/`dataRealServerModule`、`embyDatasourceModule`、`MpvPlayerBackendModule`），由 `App.kt` 组合；`PlayerRoute` 依赖从 DI / 构造参数注入。新增 `danmakuModule` 同此装配。
- ktor client 范式见 `EmbyHttpClient`（`ContentNegotiation(json)` + `Logging` + `expectSuccess=false` + `try/catch` 分类错误且 `CancellationException` 重新抛出）。弹幕 provider 的 HTTP 层照搬此骨架。
- i18n：新增文案统一 `localizedAppText(simplifiedChinese=..., english=...)`（本会话播放器文案即此模式），不硬编码单一语言。

---

## 6. 集成设计建议

### 6.1 模块划分（对齐聚合模块约定）

新增 `shared/danmaku/` 聚合模块组（与 `shared/video-player`、`shared/playback` 同风格，见 `01-initial-project-structure.md` §聚合模块约定）：

```text
shared/danmaku/
├── danmaku-api/                # 模型+抽象：Danmaku/DanmakuLocation/DanmakuConfig/
│                               # DanmakuProvider/DanmakuMatcher/DanmakuSession/能力声明。禁 HTTP/Compose/具体源
├── danmaku-ui/                 # 纯 Compose 渲染：DanmakuHost + DanmakuHostState + 轨道。仅依赖 ui/foundation、ui/adaptive
├── danmaku-source-dandanplay/  # 弹弹play provider（Ktor+签名）。唯一允许写弹弹play 协议/DTO
└── danmaku-testing/            # fake provider、fixtures（配合 TDD）
```

- **编排** `DanmakuUseCase`（取详情 + 扇出多 provider + 合并 + 过滤）放进 **`shared/data`**（与 `PlaybackUseCase` 同位），不动「feature 只走 data」防火墙。代价：data 体积增长，可接受。
- **渲染** `danmaku-ui` 作为 UI 模块**被 `feature/player` 依赖**（新增允许项，属**中变更需 ADR**）。
- 多源标签语法差异：在 **provider 内**把各源标签代码归一成统一富文本/表情模型（§6.7），UI 不写 `if(dandanplay)`。

### 6.2 依赖方向（建议，需 ADR 记录新增项）

```text
shared:data
  -> shared:danmaku:danmaku-api            # 用抽象编排
  -> (DI 注入) shared:danmaku:danmaku-source-dandanplay
shared:feature:player
  -> shared:data                           # 取 DanmakuUseCase（已允许）
  -> shared:danmaku:danmaku-ui             # 渲染 DanmakuHost（新增允许项，ADR 记录）
  -> shared:video-player:video-player-ui
shared:danmaku:danmaku-ui      -> danmaku-api, shared:ui:foundation, shared:ui:adaptive   # 禁依赖 data/具体源
shared:danmaku:danmaku-source-dandanplay -> danmaku-api, shared:platform:api               # 走平台 HTTP/存储抽象
```

### 6.3 弹幕时钟同步（必须，clean-room 自研）

- 输入：`player.events` 的 `PositionChanged`（锚点，秒级低频）+ `StateChanged(Playing/Paused/Loading)` + `SeekCompleted` + 当前 `PlaybackSpeed`。
- 机制：收 `PositionChanged` 记 `(anchorPosMs, anchorWallNanos)`；渲染帧用本地帧时钟 `now` 推 `estPosMs = anchorPosMs + (now-anchorWallNanos)/1e6 * speed` 驱动滚动 → 平滑。
- 纠偏：每个 `PositionChanged` 重设锚点；`Paused` 冻结推进；`SeekCompleted` 清屏 + 按新位置 `repopulate`；`StateChanged(Loading)`（切集）整体清空重置（与本会话切集复位一致）；倍速变化更新 `speed`。
- 时间轴偏移（R7）：`estPosMs` 再叠加 `globalOffsetMs`（用户设置）+ 源自带 `shift`。负值=提前。
- 依据：`PositionChanged` 面向进度上报、约秒级（ADR-0013 中央限频），**不可**当 60fps 时钟。**不新增无依据硬超时**（AGENTS.md）：拉取失败显式标记该源失败，不静默吞。

### 6.4 渲染叠加层（统一 Compose，已验证可行）

| 平台 | 方案 | 说明 |
|---|---|---|
| Android / 触屏 / TV | **Compose overlay**（`DanmakuHost` 进 `PlayerUiPlaceholder` 的 Box，盖在 SurfaceView 之上） | 确认 SurfaceView 不置顶 |
| Windows / Linux 桌面 | **Compose overlay**（`DanmakuHost` 放入现有 `DesktopPlayerOverlayWindow` 内容） | 复用已有独立透明 overlay 窗口，airspace 已解决 |

- **桌面方案说明**：项目已建成的 `DesktopPlayerOverlayWindow`（独立透明 Win32 owned HWND + Skia/D3D11 硬件加速 + DWM alpha 混合）完整解决了 AWT Canvas airspace 遮挡问题。播放控制层已在该 overlay 内正常运行，弹幕层作为同级 Compose 内容直接放入即可，无需 ASS 降级或额外窗口管理。
- **优势**：全平台统一 Compose 渲染引擎 → 弹幕交互能力完整（实时屏蔽、点击弹幕、即时样式调节、表情/富文本渲染无 ASS 限制）、代码复用率高、`danmaku-ui` 模块跨平台共享。
- **插入点**：`DesktopPlayerOverlayWindow.kt` 的 `overlayContent` lambda 内，`PlayerOverlayContent` 的同级或子层（Box 内 Z-order 低于控制层、高于视频）。Android 端对应位置在 `PlayerUiPlaceholder` 的 Box 内。通过 commonMain 的 `DanmakuHost` composable 统一调用，平台差异仅在挂载位置。
- **结论**：不需要 ASS-via-mpv 方案，不需要平台渲染矩阵 ADR（统一方案无分歧）。`danmaku-ui` 模块确定需要。

### 6.5 多源搜索 / 自动匹配 / 聚合（R2/R3）

- `DanmakuProvider`（抽象）：`suspend fun search(query): List<DanmakuMatch>`、`suspend fun fetch(matchId): List<Danmaku>`、`val capabilities`。
- `DanmakuUseCase.resolve(mediaRef)`（`shared:data`）：① 取 `MediaDetail`/`EpisodeSummary`（标题/季/集/时长/externalIds）；② 对**已启用** providers **并发 search**（fan-out），失败源**显式标记**不拖累其他；③ 自动选最佳（标题相似度 + 集号 + 时长接近度打分，参考 animeko `mostRelevant` 的 Levenshtein 思路但自研）；④ 无把握回退**手动搜索选集 UI**；⑤ `fetch` 后**多源合并**（按时间排序，可选内容去重），交渲染。
- Emby 流无本地文件 → 名称/季集/时长匹配为主，hash 作 provider 可选能力。手动兜底是**必需项**。

### 6.6 设置内增删/开关 + 关键词屏蔽（R3/R4/R6/R7）

- `DanmakuSettingsRepository`（`shared:data`，仿 `RealTrackSelectionRepository`，JSON 进 `SettingsStore`，`observe` 跨屏同步）：
  - `danmaku.sources` → `[{id,name,baseUrl,kind,enabled,credentialsRef?}]`
  - `danmaku.config` → `{enabled, opacity, speed, fontScale, displayAreaRatio, allowTop, allowBottom, allowRolling, enableColor, mergeDuplicates, densityLimit, globalOffsetMs}`
  - `danmaku.blocklist` → `[{pattern, isRegex, enabled}]`（**关键词/正则黑名单**，渲染前过滤；参考 animeko `DanmakuRegexFilter{regex,enabled}` 结构，自研实现）
  - `danmaku.binding.<serverId>.<mediaId>` → 每集手动选定的 `{providerId, episodeId}`（仿轨道选择 per-media 持久化）
- 设置页加「弹幕」分区：源列表（启停 Switch + 删除）、添加源对话框（仿 `ServerManagement` 登录弹窗）、全局开关与样式项、关键词黑名单编辑。
- 凭证走 `TokenStore`/安全存储，仅存引用。

### 6.7 标签文本与表情渲染（R5）

- 各源把表情/样式编码进文本标签（如 `[妙啊]`、HTML 转义、BBCode 类、自定义 `{emoji:xxx}`）。**归一策略**：在**各 provider 内**把源标签解析成统一 `DanmakuRichText = List<DanmakuSpan>`（`Text(str)` / `Emoji(key, url?)` / `StyledRun(...)`），UI 只认这个中性模型。
- 表情资源：源内联图（URL/base64）→ 经 ui/foundation 图片管线（Coil3）异步加载并缓存；纯文本 emoji（unicode）直绘。
- Compose 渲染用 `inlineContent`/`AnnotatedString` 渲染富文本，全平台统一。
- 安全：标签解析**白名单**化，禁止源文本注入控制序列或 Compose 渲染异常。

### 6.8 播放内控制（R8）

- 播放控制层内弹幕面板（非侧边栏，遵 ADR-0022）：总开关、显示区域/透明度/速度/字号快捷调节、临时启停某源、当前集「重新匹配 / 手动选集」、发送弹幕（可选，需源支持 + 凭证）。
- 操作即时改 `DanmakuHostState` + 落 `DanmakuSettingsRepository` 持久化。

---

## 7. 关键风险与决策点（建议各出一条 ADR）

1. **许可证边界**（§4）：animeko=AGPL 不可复制；mediamp=Apache 但无弹幕；渲染/会话/provider 独立 clean-room。——动工前必须定。
2. ~~**平台渲染矩阵**~~（§6.4）：**已解决**。全平台统一 Compose 渲染（桌面复用已有 `DesktopPlayerOverlayWindow`，Android 直接 Compose overlay）。`danmaku-ui` 模块确定需要，无平台分歧。
3. **弹幕编排归属**（§6.1）：`DanmakuUseCase` 放 `shared:data`（推荐）vs `feature/player` 直依 `danmaku-*`（扩依赖规则，需 ADR）。
4. **凭证与签名**（§3.6/§6.6）：弹弹play AppId/Secret 存放与请求签名；LGPL 商业客户端如何避免密钥明文泄露（可能需**服务端代理签名**）。——合规与安全。
5. **匹配兜底 UI + 手动选集**（§6.5）：属导航/交互契约，需登记 `docs/architecture/01-navigation-map.md`。
6. **倍速事件缺口**（§5.1）：当前无「速率变化」事件，弹幕时钟取 rate 需补一个 speed 通知（小改，但跨 `video-player-api` 契约，记一笔）。

---

## 8. 建议落地顺序（增量、可验证）

1. **S0 决策**：出 ADR —— 许可证边界 + 编排归属。（渲染方案已确定：全平台统一 Compose，无需决策。）
2. **S1 抽象**：`danmaku-api`（模型 + `DanmakuProvider`/`DanmakuSession`/能力声明 + 富文本模型）+ `danmaku-testing` fake，commonTest 覆盖时序/匹配打分/标签解析（TDD）。
3. **S2 数据**：`danmaku-source-dandanplay`（Ktor+签名）+ `DanmakuUseCase`（fan-out/合并/关键词过滤）+ `DanmakuSettingsRepository`（JSON 持久化）+ `danmakuModule` DI。先不接 UI，测试驱动匹配/拉取/过滤。
4. **S3 渲染**：`danmaku-ui` 的 `DanmakuHost`（纯 Compose，全平台共享）。桌面挂载进 `DesktopPlayerOverlayWindow`，Android 挂载进 `PlayerUiPlaceholder` Box。
5. **S4 播放接线**：`PlayerRoute` 注入 `danmakuUseCase`，订阅 `PositionChanged` + 速率驱动时钟，叠加渲染；联调 播放/暂停/seek/倍速/切集复位。
6. **S5 设置 UI**：设置页弹幕分区（源增删/启停/样式/区域/时间轴/关键词黑名单）。
7. **S6 播放内控制**：控制层弹幕面板 + 手动选集兜底 + 表情渲染。
8. **S7 多端打磨**：TV 焦点、桌面、横竖屏；多源聚合去重、密度限流、防挡字幕。

---

## 9. 已核验事项与待二次核验项

**本轮已实测核验（GitHub API / raw 源码）**：

- [x] mediamp 许可证 = **Apache-2.0**；模块树**无 danmaku**（仅 player 模块）。
- [x] animeko 许可证 = **AGPL-3.0**；弹幕在 `danmaku/api`、`danmaku/ui`、`danmaku/ui-config`、`danmaku/dandanplay`。
- [x] animeko 弹幕真实类型：`DanmakuInfo/DanmakuContent/DanmakuLocation(TOP/BOTTOM/NORMAL)/DanmakuServiceId`、`DanmakuSession{events,requestRepopulate}`、`DanmakuProvider/DanmakuFetchRequest/DanmakuMatcher(mostRelevant=Levenshtein)`、`DanmakuConfig(speed/displayArea/enableTop/Bottom/Floating/style)`、渲染 `DanmakuHostState(interpolateFrameLoop/tick/repopulate/setPaused)` + `Floating/FixedDanmakuTrack`（碰撞规避）。
- [x] 弹弹play v2：`X-AppId/X-Timestamp/X-Signature`(Base64-SHA256(appId+ts+path+secret))；`search/anime`、`search/episodes`、`POST match`、`comment/{episodeId}?chConvert&withRelated`；评论 `p="time,mode(1滚/4底/5顶),color,uid" m=文本`；分集带 `shift` 偏移秒。
- [x] Yanamix 现状：事件/元数据/持久化/DI/HTTP 范式（带行号，§5）。

**待二次核验（落地前）**：

- [ ] 弹弹play 官方文档最新版：AppId/Secret 申请与配额、`chConvert`(简繁) 参数、限流、`comment` 是否需鉴权、`withRelated` 语义。
- [ ] Yanamix Android `SurfaceView` 是否被置顶（`setZOrderOnTop`/`setZOrderMediaOverlay`），确认 Compose overlay z-order 成立。
- [x] ~~「弹幕→ASS 交 mpv」~~ 不再需要——已确认全平台统一 Compose overlay 可行（桌面复用 `DesktopPlayerOverlayWindow`）。
- [ ] 其他弹幕源（Bilibili/AcFun 等）的标签语法清单，确定富文本/表情归一模型覆盖面。
- [ ] LGPL 商业分发下弹弹play 凭证方案是否需服务端代理签名（合规）。

---

## 10. 参考链接

- open-ani/mediamp（Apache-2.0，播放器内核，无弹幕）：https://github.com/open-ani/mediamp
- open-ani/animeko（**AGPL-3.0**，含弹幕引擎，仅供架构参考）：https://github.com/open-ani/animeko
- 弹弹play 开放平台 API（待二次核验最新地址）：https://api.dandanplay.net/
- 项目内：`docs/adr/0018-stage-6-lgpl-native-artifacts-and-renderapi.md`（Windows `--wid` 决策）、`docs/01-initial-project-structure.md`（模块/依赖边界）、`shared/data/.../playback/RealTrackSelectionRepository.kt`（列表型偏好持久化范例）、`datasource/emby/.../http/EmbyHttpClient.kt`（ktor 范式）、`shared/video-player/.../PlayerEvent.kt`（事件契约）。

---

## 变更记录

| 日期 | 版本 | 变更 | 原因 |
|---|---|---|---|
| 2026-06-20 | v1.0 | 初版（参考 animeko，假定 GPLv3，部分待核验） | 旧版调研 |
| 2026-06-28 | v2.0 | **独立重调研并整体覆盖**：实测核验 mediamp(Apache-2.0,无弹幕)/animeko(AGPL-3.0,含弹幕引擎) 定性与真实类型签名、弹弹play v2 接口；按 LGPL 商业目标重写许可证边界；补齐在线搜索/弹幕 API/关键词屏蔽/标签表情归一(R5)/渲染区域(R6)/时间轴(R7)/常见功能(R8) 与本仓现状映射、分平台渲染、落地顺序与风险 | 用户要求忽略旧文档独立调研，明确「可参考的 KMP 弹幕实现为 mediamp 弹幕引擎、LGPL 商业、不得照抄」，覆盖该报告 |
