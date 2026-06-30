# Yanamix 弹幕系统开发计划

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
  - `DanmakuConfig`（enabled, opacity, speed, fontScale, displayAreaRatio, allowTop/Bottom/Rolling, enableColor, mergeDuplicates, densityLimit, globalOffsetMs）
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
    - `resolve(mediaRef)` → 取 MediaDetail/EpisodeSummary → 构造 DanmakuSearchQuery → fan-out search → 自动选最佳 → fetch → 多源合并 → 关键词过滤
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

**目标**：设置页弹幕分区，供用户管理弹幕源和渲染参数。

任务：

- [ ] 设置页「弹幕」分区：
  - 弹幕总开关
  - 弹幕源列表（启停 Switch + 删除 + 添加按钮）
  - 添加弹幕源对话框（仿 `ServerManagement` 登录弹窗：名称 + 地址 + 凭证）
  - 样式设置：透明度、字号、速度、显示区域占比
  - 类型开关：滚动/顶部/底部弹幕开关、彩色弹幕开关
  - 时间轴偏移（全局）：滑块或输入框
  - 关键词黑名单管理：列表 + 添加/删除/启停 + 正则开关
- [ ] 所有新增文案通过 `localizedAppText(simplifiedChinese=..., english=...)` 国际化
- [ ] 设置变更即时持久化到 `DanmakuSettingsRepository`

完成标准：

- 设置页弹幕分区可增删源、调整所有参数
- 修改即时生效（播放中改透明度/字号等实时反映）
- 中英文文案均可用

---

### D6：播放内控制 + 手动选集

**目标**：播放控制层内弹幕面板，以及匹配失败时的手动选集兜底。

任务：

- [ ] 播放控制层弹幕面板（非侧边栏，遵 ADR-0022）：
  - 弹幕总开关（即时切换）
  - 显示区域 / 透明度 / 速度 / 字号快捷调节
  - 临时启停某个源
  - 当前集「重新匹配」按钮
  - 「手动选集」入口
- [ ] 手动选集 UI：
  - 搜索框（输入番名关键词）
  - 搜索结果列表（番名 + 集数）
  - 选中后 fetch 弹幕并 repopulate
  - 选择结果持久化到 `danmaku.binding`
- [ ] 导航契约：手动选集登记到 `docs/architecture/01-navigation-map.md`
- [ ] 表情/富文本渲染：
  - `DanmakuSpan.Emoji` → Coil3 异步加载图片 + `inlineContent` 渲染
  - unicode emoji 直绘

完成标准：

- 播放中可快捷开关/调节弹幕
- 自动匹配失败时可手动搜索并绑定弹幕集
- 表情弹幕正确渲染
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
