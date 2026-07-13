# Yanamix 弹幕系统,发计划,//

本文基于 `docs/research/danmaku-engine-integration.md`（v2.0 独立调研）、`docs/01-initial-project-structure.md`、`docs/02-development-order.md`、ADR-0011、ADR-0013、ADR-0018、ADR-0022 与 ADR-0027，指导 Yanamix 弹幕系统的开发。

弹幕系统作为独立功能模块，不绑定任何现有 Stage 编号；可在 Stage 6 播放器基线稳定后启动，与 Stage 7/8 并行推进。

## 1. 阶段目标

构建完整的「多源在线弹幕」子系统，覆盖：

- 弹幕领域模型与多 provider 抽象（clean-room 独立实现）
- 弹弹play v2 作为首个 provider 接入
- 纯 Compose 弹幕渲染引擎（全平台统一）
- 播放器时钟同步（低频锚点 + 帧插值）
- 自动匹配 + 手动选集兜底
- 设置持久化（源管理、样式、关键词屏蔽）
- 播放内控制面板

完成后应满足：

- 播放 Emby 剧集/电影时，弹幕自动匹配并渲染；匹配失败可手动选集
- 弹幕随播放/暂停/seek/倍速/切集正确同步
- 用户可在设置中增删弹幕源、调整样式、管理关键词黑名单
- 播放控制层内可快捷开关弹幕、调整显示参数
- Android、Windows、TV 全平台统一体验
- 不引入 AGPL 代码，所有实现 clean-room 独立完成

## 2. 当前基线

Stage 6 已完成（弹幕系统的前置依赖）：

- `MediaPlayer` 事件流：`PositionChanged`（秒级）、`SeekCompleted`、`StateChanged`、`BufferingChanged`、`PlaybackCompleted`、`PauseCheckpoint`
- `DesktopPlayerOverlayWindow`：独立透明 Win32 owned HWND + Skia/D3D11 硬件加速，播放控制层已正常运行
- `PlayerUiPlaceholder`：Compose Box 内视频表面 + overlay 层叠结构
- `SettingsStore` + `RealTrackSelectionRepository`：列表型 JSON 持久化范式
- `EmbyHttpClient`：Ktor client 范式（ContentNegotiation + Logging + 错误分类）
- `DatasourceCapabilities`：多源能力声明模式
- Koin 分层 DI module 装配
- `episodeContext`（季集列表 + 当前集 SxxExx）已接入 `PreparedPlayback`
- `PlaybackSpeed` state 已有，但**无倍速变化事件**（需补）

弹幕系统当前状态：

- 全仓搜索 `danmaku|弹幕|barrage|bullet` —— **零命中**，绿地新建

## 3. 许可证约束（硬性前提）

- **animeko（AGPL-3.0）**：弹幕引擎源码所在，**禁止复制/改编源码**进本工程
- **mediamp（Apache-2.0）**：可安全参考/链接，但不含弹幕能力
- **可以做**：阅读 animeko 架构思想、借鉴模块边界与时序策略；调用弹幕服务器公开 HTTP API
- **必须做**：渲染层 / 会话时序 / provider 客户端一律 **clean-room 独立实现**
- 动工前出 ADR 固化边界，PR review 增加「禁止夹带 animeko 片段」检查项

## 4. 模块划分

新增 `shared/danmaku/` 聚合模块组（与 `shared/video-player`、`shared/playback` 同风格）：

```text
shared/danmaku/
├── danmaku-api/                # 模型+抽象：Danmaku/DanmakuLocation/DanmakuConfig/
│                               # DanmakuProvider/DanmakuMatcher/DanmakuSession/
│                               # DanmakuRichText/能力声明。禁 HTTP/Compose/具体源
├── danmaku-ui/                 # 纯 Compose 渲染：DanmakuHost + DanmakuHostState + 轨道
│                               # 仅依赖 danmaku-api、shared:ui:foundation、shared:ui:adaptive
├── danmaku-source-dandanplay/  # 弹弹play provider（Ktor+签名）
│                               # 唯一允许写弹弹play 协议/DTO
└── danmaku-testing/            # fake provider、fixtures（配合 TDD）
```

编排归属：

- `DanmakuUseCase`（取详情 + 扇出 provider + 合并 + 过滤）→ **`shared/data`**（与 `PlaybackUseCase` 同位）
- `DanmakuSettingsRepository`（源列表 + 配置 + 黑名单 + 绑定）→ **`shared/data`**

依赖方向：

```text
shared:data
  -> shared:danmaku:danmaku-api            # 用抽象编排
  -> (DI 注入) shared:danmaku:danmaku-source-dandanplay

shared:feature:player
  -> shared:data                           # 取 DanmakuUseCase（已允许）
  -> shared:danmaku:danmaku-ui             # 渲染 DanmakuHost（新增允许项，需 ADR）
  -> shared:video-player:video-player-ui

shared:danmaku:danmaku-ui
  -> danmaku-api
  -> shared:ui:foundation
  -> shared:ui:adaptive

shared:danmaku:danmaku-source-dandanplay
  -> danmaku-api
  -> shared:platform:api                   # HTTP/存储抽象
```

## 5. 渲染方案（已确定）

全平台统一 Compose 渲染，无分歧：

| 平台 | 方案 | 挂载位置 |
|---|---|---|
| Android / 触屏 / TV | Compose overlay | `PlayerUiPlaceholder` Box 内，SurfaceView 之上 |
| Windows / Linux 桌面 | Compose overlay | `DesktopPlayerOverlayWindow` 内容，控制层同级（Z-order 低于控制层） |

桌面端 `DesktopPlayerOverlayWindow` 已解决 airspace 问题（独立 Win32 owned HWND + Skia/D3D11 + DWM alpha），弹幕直接放入该 overlay 即可。`DanmakuHost` composable 在 commonMain 定义，平台差异仅在挂载位置。

## 6. 开发阶段（增量、可验证）

### D0：决策与 ADR

**目标**：固化许可证边界与模块归属决策。

任务：

- [x] ADR：许可证边界 —— 参考 animeko 架构但禁止复制 AGPL 源码、渲染独立实现、弹弹play 仅调公开 API（ADR-0030）
- [x] ADR：弹幕编排归属 —— `DanmakuUseCase` 放 `shared:data`；`feature/player` 新增对 `danmaku-ui` 的依赖（ADR-0031）
- [x] 更新 `docs/01-initial-project-structure.md`（补 `shared/danmaku/` 聚合模块组）—— 按 initial-changes 流程
- [x] 更新 `settings.gradle.kts` include 列表（新模块占位）

完成标准：

- ADR 已接受
- 初始结构文档已更新
- 空模块可编译

---

### D1：领域抽象与 Fake（TDD）

**目标**：建立弹幕领域模型、provider 抽象、会话时序、匹配打分、富文本模型，并用 fake 验证。

任务：

- [x] `danmaku-api` 模块：
  - `Danmaku`（id, providerId, playTimeMs, color, text, location, richContent）
  - `DanmakuLocation`（ROLLING, TOP, BOTTOM）
  - `DanmakuConfig`（enabled, opacity, speed, fontScale, displayAreaRatio, allowTop/Bottom/Rolling, enableColor, mergeDuplicates, densityLimit, globalOffsetMs, strokeWidth, convertToSimplified, fontId, bold）
    > v1.14 修订（ADR-0035）：补 `strokeWidth`（v1.9）/ `convertToSimplified`（v1.11）/ `fontId`+`bold`（v1.14）四个已上线字段，使字段清单与代码一致。`fontId`/`bold` 为本版新增，驱动字体切换与粗体。
  - `DanmakuProvider` 接口（search, fetch, capabilities）
  - `DanmakuProviderCapabilities`（supportsHashMatch, requiresCredentials, supportsSend, tagSyntaxSet）
  - `DanmakuMatcher`（自动匹配打分：标题相似度 + 集号 + 时长接近度）
  - `DanmakuSession` 接口（events Flow, requestRepopulate）
  - `DanmakuRichText = List<DanmakuSpan>`（Text / Emoji / StyledRun）
  - `DanmakuSearchQuery`（title, season, episode, duration, externalIds）
  - `DanmakuMatch`（episodeId, title, score）
- [x] `danmaku-testing` 模块：
  - `FakeDanmakuProvider`
  - 弹幕 fixtures（不同时间分布、不同 location、不同颜色）
  - `FakeDanmakuSession`
- [x] commonTest：
  - 匹配打分算法测试（Levenshtein 相似度 + 集号 + 时长权重）
  - 富文本标签解析测试（`[emoji]` → DanmakuSpan.Emoji）
  - 会话事件时序测试（repopulate after seek, pause freezes）

完成标准：

- `danmaku-api` 与 `danmaku-testing` 独立编译
- 匹配打分 / 标签解析 / 时序测试通过
- 无 HTTP / Compose / 平台依赖

---

### D2：数据层（弹弹play + UseCase + 持久化）

**目标**：接入弹弹play 作为首个真实 provider，建立编排 UseCase 和设置持久化。

任务：

- [x] `danmaku-source-dandanplay` 模块：
  - Ktor client（仿 `EmbyHttpClient` 骨架：ContentNegotiation + Logging + 错误分类）
  - 签名机制：`X-AppId` / `X-Timestamp` / `X-Signature`（Base64-SHA256）
  - 端点：`search/anime`、`search/episodes`、`POST match`、`comment/{episodeId}`
  - DTO → `Danmaku` 映射（mode 1→ROLLING / 4→BOTTOM / 5→TOP；p 字段解析）
  - 标签文本 → `DanmakuRichText` 归一
  - `shift` 偏移传递
  - 实现 `DanmakuProvider` 接口
- [x] `shared/data` 新增：
  - `DanmakuUseCase`：
    - `resolve(query)` → 按源管理列表顺序 fan-out search → 算法 B（第一个有匹配的源胜出，同源内取最高分）→ 只从该源 fetch → 关键词过滤（ADR-0032 v1.8 修订：不再「多源合并」，每次仅一个源生效）
    - `search(query)` → 对所有启用源 fan-out search → 返回按源分组的 `List<DanmakuSourceSearchResult>`（每源带 matches + error，驱动手动选集分 Tab）
    - `manualFetch(providerId, episodeId)` → 按 providerId 路由 fetch
    - 失败源显式标记，不拖累其他
    - 手动选集兜底接口
  - `DanmakuSettingsRepository`（仿 `RealTrackSelectionRepository`）：
    - `danmaku.sources`（源列表 JSON）
    - `danmaku.config`（全局配置）
    - `danmaku.blocklist`（关键词/正则黑名单）
    - `danmaku.binding.<serverId>.<mediaId>`（每集绑定）
    - `observe` 跨屏同步
  - `danmakuModule` Koin DI 装配
  > v1.4 修订：此项原标记完成但实际遗漏了 `DandanplayProvider` 的 DI 注册（`danmaku-source-dandanplay` 无 Koin module、`app-shell` 未依赖该模块），导致 `getAll<DanmakuProvider>()` 返回空、弹幕加载直接 Failure 且错误被静默吞掉。已新增 `dandanplayModule` 并在 `app-shell` 装配；同时在弹幕全链路（`DandanplayClient` / `RealDanmakuUseCase` / `PlayerDanmakuEffect`）接入 `AppLogger`，暴露真实错误原因（无 provider / 凭证缺失 / HTTP 错误 / 未匹配等）。
- [x] 凭证存储：弹弹play AppId/Secret 走 `TokenStore`/安全存储（ADR-0011）
- [x] commonTest：
  - `DanmakuUseCase` 用 fake provider 测试 fan-out/合并/过滤/失败隔离
  - `DanmakuSettingsRepository` 测试 JSON 序列化/反序列化/observe

完成标准：

- 弹弹play provider 可通过真实 API 搜索并拉取弹幕（集成测试或 mock server）
- UseCase fan-out / 过滤 / 合并逻辑通过单测
- 设置持久化 JSON round-trip 通过
- 未接 UI，纯数据层验证

---

### D3：Compose 渲染引擎

**目标**：构建纯 Compose 弹幕渲染引擎，全平台共享。

任务：

- [x] `danmaku-ui` 模块：
  - `DanmakuHostState`：
    - 帧时间插值引擎（锚点 + 本地帧时钟推进）
    - `setAnchor(positionMs, wallNanos, speed)` —— 收 PositionChanged 时调用
    - `setPaused(paused)` —— 冻结/恢复推进
    - `repopulate(danmakuList, currentPosMs)` —— seek/切集后重排
    - `tick(frameTimeNanos)` —— 每帧推进，计算当前 estPosMs
    - `updateSpeed(rate)` —— 倍速变化
    - `updateConfig(config)` —— 即时样式更新
  - 轨道系统：
    - `RollingTrack`（从右向左滚动，碰撞规避 + 速度扰动）
    - `FixedTrack`（顶部/底部固定，栈叠 + 超时消失）
    - 轨道数量由 `displayAreaRatio` + 字号动态计算
  - `DanmakuHost` composable：
    - 接收 `DanmakuHostState` + `DanmakuConfig`
    - Canvas 绘制弹幕文本（描边 + 填充 + 阴影）
    - 富文本/表情渲染（`inlineContent` / `AnnotatedString`）
    - 显示区域裁切（上半/下半/全屏等）
  - 性能：
    - 跳过屏外弹幕绘制
    - 密度限流（超出上限跳过低优先级弹幕）
    - 合并去重（相似内容 + 相近时间 → 合并计数）
- [x] commonTest / preview：
  - DanmakuHostState 时序测试（anchor/tick/pause/repopulate/speed）
  - Compose Preview 验证不同配置下的渲染效果

完成标准：

- `danmaku-ui` 独立编译，不依赖 data / 具体源
- 时序引擎单测通过（帧插值精度、暂停冻结、seek 重排）
- Compose Preview 可见弹幕滚动效果

---

### D4：播放器接线

**目标**：将弹幕系统接入播放器，实现播放同步。

任务：

- [x] `video-player-api` 补充：
  - `PlayerEvent.SpeedChanged` 已存在（Stage 6 已补），无需新增
- [x] `feature/player` 接线：
  - 注入 `DanmakuUseCase` + `DanmakuSettingsRepository`，通过 `PlayerDanmakuEffect` composable 编排
  - 创建 `DanmakuHostState`，订阅播放器事件：
    - `PositionChanged` → `syncPosition`
    - `StateChanged(Playing)` → `setPaused(false)`
    - `StateChanged(Paused)` → `setPaused(true)`
    - `StateChanged(Loading)` → 清空重置（切集）
    - `SeekCompleted` → `repopulate`
    - `SpeedChanged` → `updateSpeed`
  - 弹幕层挂载：
    - `danmakuContent` 参数插槽已在 `PlatformPlayerSurfaceContent` / `VideoPlayerUi` / Android / Desktop 全链路就绪
    - `PlayerRoute` 调用 `PlayerDanmakuEffect` 生成 composable lambda 传入 `VideoPlayerUi`
  - 切集时清空弹幕 + 对新集重新 resolve（`LaunchedEffect(media)` 驱动）
- [ ] 联调验证：
  - 播放/暂停弹幕同步
  - seek 后弹幕重排
  - 倍速切换弹幕速度跟随
  - 切集弹幕清空 + 重新匹配
  - 全屏/退出全屏弹幕正确覆盖

完成标准：

- 真实 Emby 剧集播放时弹幕自动出现并同步
- 暂停/seek/倍速/切集/全屏行为正确
- Android + Windows 均验证通过

---

### D5：设置 UI

> v1.5 修订：设置页弹幕分区职责收窄为「源管理 + 凭证 + 关键词黑名单」三项低频全局配置；弹幕总开关、样式参数（透明度/字号/速度/显示区域占比）、类型开关（滚动/顶部/底部/彩色）、时间轴偏移等高频渲染参数全部移至 D6 播放器内控制面板。原因：渲染参数属于播放时即时调节项，放在播放器内更符合使用场景；设置页只保留低频、与具体播放会话无关的全局配置，职责更清晰，也消除 D5/D6 原本对「弹幕总开关」「临时启停源」的职责重叠。
>
> v1.8 修订（ADR-0032）：源管理改为「内置 `dandanplay` 源（只做开关，不可删/不可编辑地址）+ 用户添加 `dandanplay-compatible` 自部署源（名称 + 地址，可删/可开关）」。添加弹幕源对话框只对 `dandanplay-compatible` 生效，收名称 + 地址。弹弹play 凭证配置（AppId/AppSecret）暂不暴露 UI，后续按需补充。
>
> v1.14 修订（ADR-0035）：设置页弹幕分区增「字体管理」子项——导入用户字体文件（.ttf/.otf，从内部 name table 读 family name 作显示名，写入 app 私有 fonts 目录）、切换已导入字体、粗体开关。字体切换/粗体与 D6 播放器面板共用同一份 `DanmakuConfig.fontId`/`bold`，双向经 `DanmakuSettingsRepository.setConfig` 持久化（read-merge-write，不覆盖播放器面板 owns 的 opacity/speed 等）。导入仅 D5 有；切换/粗体 D5、D6 都有。
>
> v1.19 修订（ADR-0039 v1.1，当前有效）：D5 管理 UI 重组。上方 v1.14 的「D5 粗体开关」已废弃 / Superseded，粗体仅留 D6；D5 字体区只保留「字体管理」入口，弹窗内完成导入/删除/选择。D5 重新提供 `DanmakuConfig.enabled` 全局「启用弹幕」开关；源区收敛为总开关 + 源管理弹窗（标题行添加、逐项启停/删除，内置 dandanplay 删除按钮置灰）；关键词黑名单改名「弹幕过滤」，以可换行标签直接管理（点击主体启停、`×` 删除、纯文本/正则视觉区分、显示操作提示，标题行加号打开输入弹窗）。D6 过滤卡同步改为同款标签直接管理，不再打开第二层列表弹窗。

**目标**：设置页弹幕子页，供用户控制弹幕总开关并管理弹幕源、源凭证、弹幕过滤规则与弹幕字体（低频全局配置）。

任务：

- [x] 设置页「弹幕」分区：
  - 「弹幕源」：全局「启用弹幕」开关 + 「管理弹幕源」入口；管理弹窗标题行带添加按钮，逐项启停/删除，内置 `dandanplay` 删除按钮置灰，用户添加的 `dandanplay-compatible` 源可删除
  - 添加弹幕源对话框（名称 + 地址，固定添加 `dandanplay-compatible` 类型，兼容弹弹play协议的自部署源如 danmu_api）
  - 「弹幕过滤」：单一标签式管理项；规则标签支持启停/删除，纯文本与正则视觉区分，标题行加号打开输入 + 正则开关弹窗
  - 「弹幕字体」：单一字体管理入口；弹窗导入用户字体文件（.ttf/.otf，按内部 name table family 名作显示名，写 app 私有 fonts 目录）、切换已导入字体（含「默认」）、删除已导入字体；D5 不再提供粗体，粗体仅留 D6
- [x] 所有新增文案通过 `localizedAppText(simplifiedChinese=..., english=...)` 国际化
- [x] 设置变更即时持久化到 `DanmakuSettingsRepository`

完成标准：

- 设置页弹幕子页可开关弹幕总显示、增删自部署源、开关内置/用户源、以标签管理弹幕过滤规则
- 设置页弹幕子页可导入/删除/切换字体；粗体仅在播放器 D6 面板调节
- 修改即时持久化
- 中英文文案均可用

---

### D6：播放内控制 + 手动选集

> v1.5 修订：本阶段承接原 D5 移出的全部高频渲染参数——弹幕总开关、样式设置（透明度/字号/速度/显示区域占比）、类型开关（滚动/顶部/底部/彩色）、时间轴偏移。原因见 D5 v1.5 修订说明。
>
> v1.6 修订：澄清「源启停」职责——D5 设置页与 D6 播放器面板的源启停**共用同一份持久化 `danmaku.sources`**，不引入会话级临时覆盖状态。D5 定位为「源生命周期管理（增删 + 凭证 + 全局启停）」，D6 定位为「播放时快捷操作（启停同一份数据 + 重新匹配 + 手动选集 + 渲染参数）」。原 v1.5「消除临时启停源职责重叠」指消除重复的临时覆盖语义，而非禁止两入口共用持久化数据。
>
> v1.14 修订（ADR-0035）：面板增「字体切换 + 粗体」两项高频渲染参数（导入入口仍在 D5）。字体切换在已导入字体列表 + 「默认」间切换，与 D5 共用同一份 `DanmakuConfig.fontId`/`bold`，即时生效并持久化。`DanmakuHost` 接收 `fontFamily`/`bold` 参数；`PlayerDanmakuEffect` 把 `config.fontId` 经 `DanmakuFontStore.fontFile` 解析为磁盘路径、`rememberFontFamilyFromFile` 加载为 `FontFamily` 注入（fontId 为 null 或字体已被删除时回退平台默认，不阻断渲染）。测量器缓存 key 已编码 fontFamily/bold，字体/粗体变更触发重测 + 已显示弹幕重排。
>
> v1.19 修订（ADR-0039 v1.1，当前有效）：字体切换仍与 D5 共用 `fontId`，但粗体只保留在 D6；屏蔽词卡改名「弹幕过滤」，直接显示可换行标签与添加按钮，不再通过「入口行 + 管理弹窗」。标签点击切换启停、`×` 删除，并显示操作提示；数据仍写同一份 `danmaku.blocklist`，即时过滤契约不变。

**目标**：播放控制层内弹幕面板，承载全部高频渲染参数即时调节，以及匹配失败时的手动选集兜底。

任务：

- [x] 播放控制层弹幕面板（非侧边栏，遵 ADR-0022）：
  - 弹幕总开关（即时切换）
  - 样式设置：透明度、字号、速度、显示区域占比（即时调节）
  - 类型开关：滚动/顶部/底部弹幕开关、彩色弹幕开关
  - 字体切换 + 粗体（v1.14 / ADR-0035）：在已导入字体 + 「默认」间切换、粗体开关；与 D5 共用 `DanmakuConfig.fontId`/`bold`，即时生效并持久化；fontId 解析失败回退默认字体不阻断渲染
  - 时间轴偏移（全局）：滑块或输入框
  - 源启停（与 D5 设置页共用同一份持久化 `danmaku.sources`，即时生效并持久化）
  - 当前集「重新匹配」按钮
  - 「手动选集」入口
- [x] 手动选集 UI（ADR-0032 v1.8 修订：按源分 Tab）：
  - 搜索框（输入番名关键词）
  - 搜索结果按弹幕源分 Tab 展示（每源一个 Tab，含成功结果/失败错误/无结果三种状态）
  - 选中后按该条结果的 `providerId` 路由 `manualFetch` 并 repopulate
  - 选择结果持久化到 `danmaku.binding`（编码 `providerId|episodeId`，下次播放同一集直接使用）
- [x] 导航契约：手动选集登记到 `docs/architecture/01-navigation-map.md`
- [x] 表情/富文本渲染：
  - DanmakuHost 消费 `richContent`：`DanmakuSpan.Text` / `DanmakuSpan.StyledRun` 走文本直绘（含 Unicode emoji 字符自然渲染）
  - `DanmakuSpan.Emoji` 图片渲染（Coil3 异步加载）暂不实现——当前唯一 provider 弹弹play 不产生有意义的 emoji 图片 id，无图片 URL 映射源，记为弹幕 D7 follow-up
- [x] 播放器内调节的渲染参数即时持久化到 `DanmakuSettingsRepository`（与设置页共用同一份配置，跨会话生效）

完成标准：

- 播放中可快捷开关弹幕、调节全部渲染参数（透明度/字号/速度/显示区域/类型开关/时间轴偏移/字体切换/粗体）
- 渲染参数修改即时生效并持久化，下次播放沿用
- 自动匹配失败时可手动搜索并绑定弹幕集
- 富文本/Unicode emoji 文本弹幕正确渲染（`DanmakuSpan.Emoji` 图片渲染见 D7 follow-up）
- 手动选集结果持久化，下次播放同一集直接使用

---

### D7：多端打磨

**目标**：完善各平台体验细节和高级功能。

任务：

- [ ] TV 焦点：弹幕面板 D-pad 导航、遥控器快捷键
- [ ] 桌面键盘快捷键：`D` 键切换弹幕开关
- [ ] 横竖屏：竖屏时弹幕区域自动调整
- [ ] 多源聚合去重：相似弹幕合并（内容相似 + 时间接近 → 显示一条 + 计数标记）
- [ ] 密度限流：超出密度阈值时按优先级（时间接近度）丢弃
- [ ] 防挡字幕：检测底部字幕区域，该区域弹幕上移
- [ ] （可选）发送弹幕：需源支持 + 凭证，先 UI 预留，实现按需

完成标准：

- TV 遥控器可完整操作弹幕面板
- 高密度弹幕场景不卡顿、不重叠覆盖字幕
- 全平台体验一致

## 7. 关键风险

| # | 风险 | 影响 | 缓解措施 |
|---|---|---|---|
| 1 | AGPL 代码泄入 | 法律合规 | ADR 固化 + PR review 检查项 + 不 fork animeko |
| 2 | 弹弹play 凭证明文泄露 | 安全 | AppSecret 走 TokenStore/安全存储；评估服务端代理签名 |
| 3 | 倍速变化事件缺失 | 弹幕速度不同步 | D4 补充 speed StateFlow（小改，跨 video-player-api） |
| 4 | 高密度弹幕性能 | 帧率下降 | Canvas 绘制优化 + 密度限流 + 屏外跳过 |
| 5 | 弹弹play 配额/限流 | 匹配失败 | 本地缓存已拉取弹幕；失败显式标记不吞 |

## 8. 待二次核验项（动工前）

- [ ] 弹弹play 官方文档最新版：AppId/Secret 申请流程、配额、限流策略、`comment` 是否需鉴权
- [ ] Android SurfaceView 是否被 `setZOrderOnTop(true)`，确认 Compose overlay z-order
- [ ] 其他弹幕源（Bilibili/AcFun 等）标签语法，确定富文本归一模型覆盖面
- [ ] LGPL 商业分发下弹弹play 凭证是否需服务端代理签名

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-06-29 | v1.0 | 初版 | 基于 danmaku-engine-integration.md v2.0 调研结论生成开发计划 |
| 2026-06-29 | v1.1 | D2 标记完成 | 数据层实现完毕：dandanplay provider + UseCase + SettingsRepository + 测试全通过 |
| 2026-06-29 | v1.2 | D3 标记完成 | Compose 渲染引擎实现完毕：DanmakuHostState 帧插值 + TrackAllocator 轨道分配 + DanmakuHost Canvas 渲染 + 18 项单测全通过 |
| 2026-06-30 | v1.3 | D4 接线代码完成 | PlayerDanmakuEffect 编排弹幕生命周期；PlayerRoute/App.kt 注入 DanmakuUseCase + SettingsRepository；SpeedChanged 事件已存在无需新增；danmakuContent 插槽全链路就绪；联调验证待真机确认 |
| 2026-06-30 | v1.4 | 修复 D2 弹幕 provider DI 装配遗漏 + 全链路日志 | `DandanplayProvider` 未注册到 Koin（`danmaku-source-dandanplay` 无 Koin module、`app-shell` 未依赖该模块），导致 `getAll<DanmakuProvider>()` 返回空、弹幕无法加载且错误被静默吞掉（用户无法区分源请求 / overlay 加载问题）。新增 `dandanplayModule` 并在 `app-shell` 装配；`DandanplayClient`/`RealDanmakuUseCase`/`PlayerDanmakuEffect` 接入 `AppLogger` 暴露真实错误原因 |
| 2026-06-30 | v1.5 | 调整 D5/D6 弹幕设置职责划分 | 用户要求设置页只保留弹幕源列表、弹幕源登录、关键词黑名单三项低频全局配置；弹幕总开关、样式参数（透明度/字号/速度/显示区域占比）、类型开关（滚动/顶部/底部/彩色）、时间轴偏移等高频渲染参数全部移至 D6 播放器内控制面板。消除 D5/D6 原本对「弹幕总开关」「临时启停源」的职责重叠 |
| 2026-06-30 | v1.6 | 澄清 D6「源启停」与表情渲染范围 | ①澄清 D5/D6 源启停共用同一份持久化 `danmaku.sources`，不引入会话临时覆盖状态；②表情渲染当前仅做 Unicode 文本直绘，`DanmakuSpan.Emoji` 图片渲染因弹弹play 无 emoji 图片源记为 D7 follow-up |
| 2026-06-30 | v1.7 | D5、D6 标记完成 | D5：设置页弹幕分区（源列表 + 弹弹play 凭证对话框 + 关键词黑名单），StateHolder 注入 `DanmakuSettingsRepository` + `TokenStore`，凭证写入 `dandanplay.appId`/`dandanplay.appSecret`。D6：播放器控制层弹幕面板（总开关 + 样式滑块 + 类型开关 + 时间轴偏移 + 源启停 + 重新匹配 + 手动选集），通过 `danmakuPanelContent` slot 注入 `PlayerOverlayContent`（遵 ADR-0031 弹幕 UI 不入 video-player-ui 内部、经 slot 传入）；`PlayerDanmakuEffect` 重构为 `rememberPlayerDanmakuController`，接入配置即时下发 + 持久化、手动选集 search/fetch/绑定、手动绑定优先加载；DanmakuHost 消费 `richContent`（Text/StyledRun 直绘，Emoji 图片记 D7）；导航地图登记手动选集为播放器内面板交互。全量编译通过（desktop + Android） |
| 2026-06-30 | v1.8 | 新增 dandanplay-compatible provider + 多源单选策略 + 接口演进（中变更） | 见 ADR-0032。①新增 `danmaku-source-dandanplay-compatible` 模块（兼容弹弹play协议、无需签名、baseUrl 可配，支持 danmu_api 等自部署源）；②`DanmakuSourceEntry` 加 `address`；③`DanmakuMatch` 加 `providerId`；④`DanmakuProvider.search` 加可选 `address` 参数；⑤`DanmakuUseCase.search` 返回按源分组的 `List<DanmakuSourceSearchResult>`；⑥`resolve` 改算法 B（按源顺序单源 fetch，不再多源合并）；⑦`getSources` 保证内置 dandanplay 条目存在；⑧D5 添加源对话框改为收名称+地址（固定 dandanplay-compatible）；⑨D6 手动选集改按源分 Tab；⑩手动绑定编码 `providerId\|episodeId`。实测验证跨源 episodeId 不兼容。全量编译通过（desktop + Android），弹幕测试全通过 |
| 2026-06-30 | v1.9 | 弹幕 overlay 体验修复 + 自动匹配算法重构（大变更） | 见 ADR-0033 与 `docs/stages/changes/danmaku-overlay-and-match-rework.md`。11 项：①面板显示当前命中源+animeTitle（`DanmakuUseCase.resolve`/`manualFetch` 返回 `DanmakuResolveOutcome`）；②移除面板源启停开关（归设置页）；③偏移加 ±0.5s 按钮；④手动选集改按钮+Popup 弹窗；⑤⑥⑧渲染引擎重写（按 playTime 进场消除批量堆叠、实测宽度禁折行、恒速不重叠、仅真正离屏才回收）；⑦全部配置即时生效且作用于已显示弹幕（布局项触发重排）；⑨新增描边粗细 `DanmakuConfig.strokeWidth`；⑩mpv `osd-level=3`；⑪匹配算法重构（`DanmakuMatcher.scoreMatch` 标题归一+季号+集号，搜索关键词改用 series 标题，集号用 API 字段/末位数字）。D4/D6 联调验证项待真机确认 |
| 2026-06-30 | v1.10 | 实测反馈修复（追加） | ①视频未加载完成弹幕已播放——弹幕时钟改「wantsPlay && FirstFrameRendered」双门控，与视频遮罩同口径；②回退 item 10 `osd-level=3`——该选项导致左上角常驻计时器且使统计层 `osd-msg1` 点击无响应（level 3 内置 status 占 OSD 槽），回退到 mpv 默认 osd-level 1，无计时器且统计按钮恢复。见 ADR-0033 §6/§7 |
| 2026-07-01 | v1.11 | 第二轮实测反馈修复（追加） | ①统计层 broken escape sequences——mpv `${osd-ass-cc/0/1}` 转义开关单条消息内只能用一次，分组标题各开一对致后续 ASS 标签被当字面渲染；改为开头单次切换+纯文本「■ 」标题；②缓冲时弹幕仍播——弹幕时钟门控加 `&& !buffering`，订阅 BufferingChanged；③新增繁体转简体开关——`TraditionalToSimplified` 逐字映射 + `DanmakuConfig.convertToSimplified` + 面板开关，渲染/几何同口径即时生效。见 ADR-0033 §8 |
| 2026-07-01 | v1.12 | 第三轮实测反馈修复（追加） | ①统计层「io」状乱码——分组标题用了 `■`(U+25A0) 但 LGPL libmpv 字体无该字形回退乱码，改纯 ASCII `=== X ===` 并加 ASCII-only 单测；②布局过大——按行数推导字号 `statsOverlayFontSize`，整块限 ≤3/4 OSD 画布高（720×0.75），超出自动缩小（8–18px）；③繁简覆盖扩充——补港台变体字（綫→线/牀→床/羣→群/峯→峰/爲→为/衞→卫/裏→里 等，字符级），按用户要求生僻字不纳入；`TABLE` 用 buildMap 跳过无效项。见 ADR-0033 §9 |
| 2026-07-02 | v1.13 | 年份入分 + 弹幕数量惰性二次排序（中变更）+ 手动搜索面板收缩修复 | 见 ADR-0033 §13。①`DanmakuMatcher` 权重重分配 标题0.45/季0.2/集0.2/年份0.15，新增 yearScore 维度（相等1.0/一方未知0.5/不等0.0）与 `parseYearFromTitle`（从 `(YYYY)` 解析，1900..2100 plausible 过滤非年份 4 位括号数字）；②query 年份经 `PlayerEpisodeContext.seriesYear`（`RealPlaybackUseCase` 透传已 fetch 的 `seriesDetail.productionYear`，无额外请求）注入 `DanmakuSearchQuery.year`（自动+手动搜索两路径）；③候选 `DanmakuMatch.animeYear` 由 dandanplay/compatible 两 provider 经 `parseYearFromTitle` 填入；④弹幕数量不入快速分（search 不返回逐集数，入分需逐候选 fetch 会重引入任务4 切 Tab 卡顿），改 `DanmakuControlPanel` 按源 Tab 内 `compareByDescending(score).thenByDescending(loadedCount)` 惰性二次排序，`remember(active.matches, manualCounts)` 数量回填自动重排，未加载取 `Int.MIN_VALUE` 不干扰 score 主序；⑤修复手动搜索点击后面板收缩——首次搜索 loading 中 results 为空时旧 `when` 两分支均不命中致占位消失、居中弹窗高度从 120dp 塌到 ~0，统一为 `ManualSelectionEmptyState` 等高容器（idle 引导/ loading 转圈）。DanmakuMatcherTest 加 `parseYear_fromBrackets`/`scoreMatch_prefersCorrectYear`/`scoreMatch_yearUnknown_isNeutral`，全量 desktop 编译 + danmaku-api 测试通过 |
| 2026-07-03 | v1.14 | 弹幕字体切换 + 粗体开关 + 字体文件导入（中变更） | 见 ADR-0035。①`DanmakuConfig` 增 `fontId`/`bold`（D5/D6 共用，双向持久化，read-merge-write 不覆盖播放器面板 owns 的 opacity/speed 等）；②`DanmakuFontEntry`/`DanmakuFontStore`/`AppDirectories.fonts`——字体元数据持久化 + 文件字节写 app 私有 fonts 目录，`DanmakuModule` 注册 `RealDanmakuFontStore`；③`FontNameTableParser`（danmaku-api commonMain）纯字节解析 TTF/OTF name table 取 family name（语言优先 preferred>en-US>其它，异常回退 null→文件名），Android `Typeface` 不暴露族名故不依赖平台 API；④`rememberFontFamilyFromFile`（ui:foundation expect/actual）——android `Typeface.createFromFile`、desktop `FontFamily(Font(File))`（勘误：skiko 0.144.6 `Typeface.makeFromFile` 不存在，改走 `androidx.compose.ui.text.platform.Font`），加载失败回退默认不伪造成功；⑤`rememberFontFilePicker`（android `OpenDocument` + */* MIME、desktop `FileDialog` 按扩展名过滤），扩展名校验集中在 `SettingsStateHolder.importDanmakuFont`（仅 .ttf/.otf，依据=用户要求+平台格式约束，拒绝显式提示）；⑥D5 设置页字体子项（导入/切换/粗体/删除）、D6 面板字体切换+粗体（导入仅 D5）；⑦`PlayerDanmakuEffect` 把 `config.fontId`→`fontFile`→`rememberFontFamilyFromFile` 解析为 FontFamily 注入 `DanmakuHost`（danmaku-ui 不依赖 data，故解析在上层）；⑧全部新增文案经 `localizedAppText` i18n。测试：`FontNameTableParserTest`(6)+`RealDanmakuSettingsRepositoryTest`(6，含 read-merge-write 保留其它字段)+`DanmakuSettingsRepositoryTest` 字体 round-trip 全通过；全量 desktop + Android 编译通过 |
| 2026-07-03 | v1.15 | 屏蔽词管理移入 overlay 面板 + 过滤职责下移到渲染层（中变更） | 见 ADR-0036 与 `docs/fix-reports/danmaku-blocklist-overlay-panel.md`。①屏蔽词过滤从 `RealDanmakuUseCase.applyFilters` 移除（`resolve`/`countDanmaku` 不再按 blocklist 过滤/扣数，返回完整集合），改由渲染层 `DanmakuHostState.blockPredicate` 承担——增删改屏蔽词即时生效、不重拉网络、不重排轨道；②D6 overlay 面板新增「屏蔽词」分组卡（index 6，插在类型/时间轴间，`GROUP_CARD_COUNT` 7→8），列表可启停/删除 + overlay `Popup` 添加弹窗（关键词/正则 + 正则开关 + 空/重复/正则非法校验），与 D5 设置页共享同一 `setBlocklist` 持久化源双向同步；③`feature/player` 把 enabled blocklist 编译成 `(Danmaku)->Boolean` 谓词（关键词 `text.contains(ignoreCase)`、正则 `containsMatchIn` 且 `runCatching` 归 null 不误伤），在 `danmakuContent` lambda 内 `remember(blocklist)` 后注入 `DanmakuHost`（同字体注入范式，避免外层重组不传播）；④`DanmakuHostState.setBlockPredicate` 注入即对已显示集合 `removeAll` 命中项（新增词屏上即消失），删词只影响后续发射（单调游标 nextIndex 不回补，与滚动弹幕「错过即错过」语义一致），发射门限 `emitNewDanmaku` 在 allocate 前跳过命中弹幕；⑤`DanmakuUseCaseTest.resolve_filtersBlockedKeywords` 改为验证新契约（resolve 不再过滤）。全量 desktop + Android 编译通过，`DanmakuUseCaseTest` 通过 |
| 2026-07-03 | v1.16 | 修复屏蔽词即时/后续屏蔽不生效（注入路径修订） | 见 ADR-0036 §2 修订与 fix report 修订 v1。v1.15 把谓词编译放 `danmakuContent` lambda 内、经 `DanmakuHost.blockPredicate` 参数注入，实测「播放中添加屏蔽词即时与后续屏蔽均不生效」。根因：`danmakuContent` lambda 实际在 overlay 独立 composition（桌面 overlay HWND / Android surface）内 invoke，`blocklist` 是 collectAsState，跨 composition 订阅不可靠——blocklist 变化未驱动 lambda 重组，谓词从不更新（字体/粗体生效靠同 composition 的 `danmakuState.config` mutableStateOf，不能证明 blocklist 跨 composition 订阅成立）。修复：谓词编译与注入改在 `rememberPlayerDanmakuController` 父组合作用域 `LaunchedEffect(blocklist) { danmakuState.setBlockPredicate(...) }`（blocklist 作 key 在父作用域直接读取 → 订阅同 composition 作用域，可靠）；移除 `DanmakuHost` 的 `blockPredicate` 参数与对应 LaunchedEffect（避免默认 `{false}` 覆盖父作用域注入）；`DanmakuHostState.setBlockPredicate` 由 internal 改 public（跨模块调用）。决策不变（ADR-0036 渲染层过滤职责不变），仅注入实现路径修正。全量 desktop + Android 编译通过 |
| 2026-07-03 | v1.17 | overlay 屏蔽词管理 UI 改版：卡内入口行 + 管理弹窗（小变更） | 见 ADR-0036 §4 修订与 `docs/fix-reports/danmaku-blocklist-overlay-panel-ui.md`。D6 屏蔽词卡从「卡内列表 + 独立添加弹窗」改为「卡内入口行 + 管理弹窗」：①`BlocklistSummaryRow`——单行显示 `N 条规则 · M 条生效`（空态「未设置屏蔽词」）+ 编辑图标按钮（`Icons.Filled.Edit`）打开管理弹窗，卡片不再铺列表、不占纵向高度；②`BlocklistManageDialog`——复刻 `ManualSelectionDialog` 外壳的 overlay `Popup`（居中定位 + 弹性进出动画 + 半透 Surface），宽 320–420，内部上半限高滚动列表（复用 `BlocklistRow` 启停/删除，空态引导）+ 下半内联添加表单（输入框 + 正则开关 + 即时校验正则非法/重复 + 添加按钮，添加后清空不关面板，新条目默认启用）；③删除旧 `BlocklistSection` 与独立 `AddBlocklistDialog`（添加表单并入管理弹窗，避免两层 Popup 嵌套）；④打开弹窗同口径收起设置卡片组（`cardsExpandTarget` 同时扣两个弹窗），两弹窗互斥不加显式锁；⑤删除低危不二次确认；⑥全部文案 `localizedAppText`，按钮「管理屏蔽词」/面板标题「屏蔽词管理」略区分。不改回调签名/注入链路/数据流，`GROUP_CARD_COUNT` 维持 8。全量 desktop + Android 编译通过 |
| 2026-07-07 | v1.18 | 设置页弹幕设置项统合为独立路由子页 + StateHolder 拆分（中变更） | 见 ADR-0039 与 `docs/architecture/01-navigation-map.md`。D5 设置页内联弹幕分区（`DanmakuSettingsSection`）改为独立 `AppRoute.DanmakuSettings` 路由子页（对齐 `AppearanceSettings` / `PlayerInteractionSettings`）：①新增 `DanmakuSettingsScreen`（`verticalScroll` + 三段 `SectionHeader`：弹幕源 / 屏蔽关键词 / 字体，字体段顺序 选择器→已导入列表→导入按钮→加粗开关）+ `DanmakuSettingsRoute`；②新建独立 `DanmakuSettingsStateHolder` + `DanmakuSettingsUiState`，把弹幕全部逻辑（源增删启停、dandanplay 凭证 `TokenStore`、屏蔽词、字体导入/选择/加粗）从 `SettingsStateHolder` 完整迁出，`SettingsStateHolder` 构造函数移除 `danmakuSettingsRepository` / `danmakuFontStore` / `tokenStore` 依赖；③沿用一次性 `get` + 乐观更新 + 异步持久化范式（非响应式 observe），行为与旧内联段落一致，`persistConfig` read-merge-write 不覆盖播放器面板 owns 的 opacity/speed 等字段；④`SettingsScreen` 弹幕入口 Row 置于「交互与界面选项」之后，静态副标题「弹幕源、屏蔽关键词与字体」，`onNavigateToDanmaku` push 进入；⑤`App.kt` 经 `nav.entryHolder` 创建 `DanmakuSettingsStateHolder`、`PageBackAction` 包裹、`backLabel` 复用 `strings.backToSettings`；⑥删除旧 `DanmakuSettingsSection.kt`；⑦新增文案经 `localizedAppText` i18n。范围限于原设置页已有的源/屏蔽词/字体，不引入 `DanmakuConfig` 运行时渲染参数。全量 desktop + Android 编译通过 |
| 2026-07-13 | v1.19 | 弹幕设置/播放器过滤器管理 UI 重组（中变更） | 见 ADR-0035 v1.1、ADR-0039 v1.1 与导航地图。D5：共享 `SectionHeader` 强化层级；源区改为总开关 + 管理弹窗，逐项源操作按当前列表索引定位（不新增持久化 id），内置源删除按钮置灰；屏蔽关键词改名弹幕过滤并用标签直接管理，显示启停/删除操作提示；字体区只保留字体管理弹窗，D5 粗体入口废弃、粗体仅留 D6。D6：过滤卡改为同款标签直接管理，移除第二层列表弹窗。持久化键、provider/过滤/字体数据模型与导航契约不变 |

## D4/D6 联调验证项（v1.9 起，待真机确认）

- [ ] 自动匹配「剑来 第二季 第一集」命中第二季而非第一季/电视剧（单测 `scoreMatch_prefersCorrectSeason` 已覆盖逻辑，真机确认端到端）
- [ ] 同名不同年番剧（如翻拍/不同制作年份）按 series 首播年份命中正确年份候选（单测 `scoreMatch_prefersCorrectYear` 已覆盖逻辑，真机确认 Emby `ProductionYear` → `seriesYear` 透传链路）
- [ ] 手动选集按源 Tab 内同分候选弹幕多者靠前（数量惰性回填后重排，不卡顿）
- [ ] 手动搜索点击搜索后面板不收缩（首次搜索 loading 中保持等高占位）
- [ ] 弹幕按时间均匀进场、不再成批同刻堆叠、同轨不重叠
- [ ] 弹幕进场即单行（不折多行）、滚出左边缘才消失
- [ ] 透明度/字号/速度/区域/类型开关/偏移/描边/繁简/字体切换/粗体/总开关修改即时生效并作用于已显示弹幕
- [ ] D5 导入的字体在 D6 面板可选；D5/D6 任一入口切字体/粗体，另一入口即时反映；fontId 指向已删字体时回退平台默认字体不阻断渲染（ADR-0035）
- [ ] 调整显示区域后已显示弹幕按新区域重排
- [ ] 面板顶部显示「当前弹幕：源 · 番名」
- [ ] 偏移 ±0.5s 按钮、手动选择弹幕按钮弹窗、描边滑块工作正常
- [ ] mpv status（osd-level 3）常驻显示
