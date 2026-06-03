# Yanamix 阶段 5：播放业务层开发计划

本文基于 `docs/01-initial-project-structure.md`、`docs/02-development-order.md`、`docs/stages/stage-4-emby-minimum-mainline-plan.md`、`docs/stage-follow-ups.md`、ADR-0004、ADR-0005、ADR-0009 与 ADR-0010，指导 Yanamix 阶段 5「播放业务层」开发。

## 1. 阶段目标

阶段 5 的目标是把阶段 4 已取得的 Emby `DatasourcePlayback` 接入 Yanamix 自有播放业务层，打通：

```text
Details / Player 入口 -> shared:data PlaybackUseCase
  -> MediaDatasource.playback
  -> playback-resolver: DatasourcePlayback -> PlayerMedia
  -> playback-session: 创建本地 session 并保存 playSession/mediaSource 上下文
  -> player events: started / progress / ended -> reporter start / progress / stop / watched-resume sync
  -> manual user-data action: mark watched / unwatched -> shared:data 独立 UserData use case -> PlayedItems
  -> feature/player + fake player 验证真实 Emby item 播放准备流程
```

完成后应满足：

- `DatasourcePlayback` 可以稳定转换为 `PlayerMedia`。
- `feature/player` 仍只依赖 `PlaybackUseCase` 与 `video-player-api`，不直接依赖 datasource、resolver、session 或具体播放器后端。
- fake player 可以加载真实 Emby item 准备出的 `PlayerMedia`，并通过 fake player 的 started / progress / ended 事件驱动 start / progress / stop 上报。
- Emby UserData 写入、resume/watched 同步、播放 session 上报具备 datasource reporter stub、真实 reporter 请求测试与基础单元测试。
- 播放自然结束时的 watched / resume 判定交给 Emby `Sessions/Playing/Stopped`；`PlayedItems` 只用于用户手动“标记已看 / 未看”，避免完成播放时双写。
- 手动“标记已看 / 未看”不归 playback-session；它是与播放 session 无关的用户数据动作，应由 `shared:data` 的独立 UserData / media use case 调用 datasource watch-state 写入。
- Stage 5 follow-ups 已处理：收藏状态建模已评估并记录决策；resolver 边界已通过真实 Emby item + fake player 验证。

## 2. 当前基线

阶段 4 已完成：

- 真实 Emby 登录、服务器/session/token 持久化、媒体库、搜索、详情、PlaybackInfo。
- `datasource-api` 已有 `DatasourcePlayback`、`DatasourcePlaybackSource.mediaSourceId`、`requiredHttpHeaders`、`playSessionId`。
- `datasource-api` 已有 `DatasourcePlaybackReporter` 契约：start / progress / stop / watch state。
- `shared/data` 已有 `PlaybackUseCase` facade 与 `FakePlaybackUseCase`。
- `MediaPlayerFactory` 与 `MediaPlayer` 均已暴露 `PlayerCapabilities`；Stage 5 fake 链路使用 fake factory capabilities，Stage 6 替换为真实后端 capabilities。
- `PlayerMedia` / `PlayerMediaSource` / `PlayerTracks` 已存在于 `shared/video-player/video-player-api`。
- `datasource/emby.playbackReporter(session)` 当前尚未实现真实 reporter。
- Stage 4 已读取 UserData 并映射 `watchedState`，但 UserData 写入、播放进度上报、已播/未播标记和收藏建模留到 Stage 5+。
- 本计划有意比 `docs/02-development-order.md` 的最小 stub 要求更进一步：Stage 5 需要实现真实 Emby reporter 的请求构造与测试。原因是 Stage 4 已保留 `playSessionId`、`mediaSourceId` 与 UserData 写入边界，若 Stage 5 只停在 stub，Stage 6 接真实播放器时会同时承担播放后端与 server reporting 两类风险。

## 3. 开发边界

### 3.1 本阶段要做

- 建立或补齐 `shared/playback/playback-resolver`，把 `DatasourcePlayback` 转换为 `PlayerMedia`。
- 建立或补齐 `shared/playback/playback-session`，管理播放业务 session 生命周期。
- 建立或补齐 `shared/playback/playback-testing`，提供 resolver fixtures、reporter stub、fake session 测试工具。
- 在 `shared/data` 实现真实 `PlaybackUseCase`，组合 `MediaDatasource`、session 恢复、resolver、session manager、reporter 与 typed playback result / error。
- 在阶段 5 开始实现 resolver 前，定下 `requiredHttpHeaders` 在 `video-player-api` 中的承载契约；fake player 不使用 header，但测试必须验证 header 从 datasource 播放源保留到 player media 契约。
- 在 `datasource/emby` 实现阶段 5 必需的播放上报 reporter，并明确自然播放结束与手动标记的分工：
  - 开始播放
  - 进度上报
  - 停止播放；自然播放完成、退出和 resume 落点通过该路径交给 Emby 服务端判定 watched / resume
  - watched / unwatched 状态写入；仅提供给 `shared:data` 的独立 UserData / media use case，用于用户手动标记已看 / 未看，不由 playback-session 或自然播放完成自动调用
- 在 `shared:data` 建立独立 UserData / media use case，提供手动标记已看 / 未看的业务入口，调用 datasource watch-state 写入能力；该 use case 不依赖活跃 playback session。
- 设计“播放器事件 -> reporter 调用”的接缝：prepare 只解析媒体并创建本地 session，不调用 `reportStart`；`reportStart`、progress、stop 均由 fake / 真实播放器事件驱动。
- 按 ADR-0013 建立服务端请求频率策略：播放 periodic progress 必须在 playback-session 中央层限频，默认至少间隔 10 秒；start / stop / completed 立即上报；pause checkpoint 可立即上报一次最新 position。
- 在 fix report 中记录新增 progress 限频的触发条件、目的、影响范围、测试方式和风险，避免把频率限制变成无来源的隐藏兜底。
- 明确单活跃 session 策略：新 prepare 到来时必须处理旧 session；已 started 的旧 session 先 stop，未 started 的旧 session 只关闭本地状态。
- 结合 UserData 写入策略评估收藏状态：
  - 若仅评估不实现，需在 Stage 5 完成记录中说明继续延期原因。
  - 若要把收藏纳入 domain 通用模型或独立用户数据模型，属于影响领域模型/接口契约的中变更，应新增或更新 ADR，并同步更新 stage plan、协议文档和 follow-ups。
- 更新 `feature/player` 接线，使真实 Emby item 进入 PlayerScreen 时调用真实 `PlaybackUseCase.prepare`。
- 用 fake player 验证真实 Emby item 的 `DatasourcePlayback -> PlayerMedia -> player UI` 准备流程。
- 补充 resolver、session、reporter、data use case 的单元测试。

### 3.2 本阶段不做

- 不接入 MediaMP、MPV、VLC、Media3 等真实播放器后端；真实后端属于阶段 6。
- 不验证真实播放器是否能播放 URL，也不验证 surface 生命周期。
- 不实现下载、离线缓存、SQLDelight schema；属于阶段 7。
- 不实现 Android TV 专属遥控器/焦点体验；属于阶段 8。
- 不引入无依据的固定进度上报节流时间、固定重试次数、固定播放准备超时、静默 fallback 或伪成功错误处理。ADR-0013 的 10 秒 progress 限频是本次产品安全需求触发的服务端保护策略，必须保持可配置、可测试并记录在 fix report 中。
- 不在 prepare 成功时调用 Emby `POST /Sessions/Playing`；prepare 成功但播放器开流失败时，不应向 Emby 报告一个从未真正播放的 session。
- v1.14 Superseded：不再沿用“Stage 5 不固定真实播放器进度上报节奏，全部留到 Stage 6 决定”的旧边界。由于 fake player 已能驱动真实 Emby reporter 且真实账号已观测到过快回传风险，Stage 5 必须先建立 playback-session 中央 progress 限频；Stage 6 只继续验证真实播放器事件语义与 seek / pause / `IsPaused` 字段映射。
- 不用个人或生产 Emby 账号验证 fake player 进度写入；真实 reporter 的主要验证应依赖脱敏 fixture / fake HTTP 请求断言。
- 不让 Emby DTO、Ktor、Emby endpoint 泄漏到 `shared/playback`、`shared/data`、`shared/feature` 或 `shared/video-player`。

## 4. Current Plan

阶段 5 按以下顺序推进，后续实现如需调整，必须在本文 `Revision History` 记录原因。

> v1.1：prepare 只负责解析 `PlayerMedia`、计算 resume 起点并创建本地 session；Emby reporter start / progress / stop 统一由播放器 started / progress / ended 事件驱动，避免 prepare 成功但真实播放器开流失败时误报 Playing。
>
> v1.1：本计划的模块依赖方向与 `docs/01-initial-project-structure.md` 保持一致，作为允许依赖的上限；实现层可以减少实际 import，但若要移除模块级依赖，需要同步修订 01 或记录 ADR。
>
> v1.1：`requiredHttpHeaders` 是 Stage 6 真实播放关键路径，Stage 5 必须先定下 `video-player-api` 承载契约并用 resolver 测试证明 header 没有丢失，不能只靠 fake player 冒烟验证。
>
> v1.1：`docs/02-development-order.md` 中的“播放进度节流上报”在 Stage 5 不落固定间隔；Stage 5 只交付事件驱动上报接缝与可测试 reporter，真实播放器时钟下的节奏策略记录到 Stage 6 follow-up。
>
> v1.2：自然播放完成、退出和 resume 落点只走 `Sessions/Playing/Stopped`，由 Emby 服务端按自身规则更新 watched / resume；`PlayedItems` 只作为用户手动标记已看 / 未看的写入路径，避免客户端 watched 策略与服务器阈值冲突。
>
> v1.2：事件到 reporter 的语义翻译放在 `feature/player` 或 data facade 的 player event collector 中：它消费 `video-player-api` 的 `PlayerEvent` / `PlayerState`，转换成 `PlaybackUseCase.reportStarted/reportProgress/reportCompleted` 等基础入参；`playback-session` 不直接消费 `PlayerEvent`。
>
> v1.3：手动标记已看 / 未看不经过 playback-session。该动作可能发生在 Details 等非播放页面，归属 `shared:data` 的独立 UserData / media use case；playback-session 只处理活跃播放 session 的 start / progress / stop。
>
> v1.4：Stage 5 将独立 UserData / media use case 作为交付物，原因是本文已要求 datasource reporter 提供 PlayedItems 能力并覆盖手动标记测试；测试必须能追溯到明确建造任务。

> v1.14：见 ADR-0013。Stage 5 新增服务端请求频率策略，局部取代 v1.1 / 3.2 / 4.3 / 6 中“progress 节奏留到 Stage 6 决定”的旧结论。`PlaybackSessionManager` 必须对 periodic progress 做中央限频，默认至少间隔 10 秒；10 秒内收到的 progress 只更新本地最后位置，不调用 datasource reporter；pause checkpoint 可立即上报一次；start / stop / completed 仍作为生命周期关键事件立即上报。

### 4.1 协议、API 契约与 UserData 写入决策

目标：先固定 Stage 5 要写哪些 Emby UserData / playback session 接口，避免凭记忆写 endpoint。

任务：

- 核对 `docs/protocols/01-emby.md` 中 Stage 5 候选端点：
  - `POST /Sessions/Playing`
  - `POST /Sessions/Playing/Progress`
  - `POST /Sessions/Playing/Stopped`
  - `POST` / `DELETE /Users/{UserId}/PlayedItems/{Id}`
- 明确 `DatasourcePlaybackReporter` 的现有字段是否足够表达 Emby reporter 请求。
- 明确 Stopped 与 PlayedItems 的分工：
  - 播放自然完成、退出播放、resume position 回传只调用 `reportStop` / `Sessions/Playing/Stopped`。
  - 不在 ended / completed 事件后额外调用 `reportWatchState(Watched)`。
  - `reportWatchState` / `PlayedItems` 只用于用户手动标记已看 / 未看，且由独立 UserData / media use case 调用，不经过 playback-session。
- 明确 `PlaybackUseCase.prepare` 与事件上报的 typed result / error 契约：
  - prepare 成功返回 ready / prepared 结果，失败返回可被 `feature/player` 映射为错误弹窗的 typed error。
  - loading 属于 `PlayerStateHolder` / `PlayerUiState`，不下沉到 datasource 或 resolver。
  - 至少区分 missing session、reporter unsupported、authentication expired、network failure、response failure、resolver failure、storage failure。
- 明确 `requiredHttpHeaders` 在 `video-player-api` 的承载位置。当前 `PlayerMediaSource` 尚无 header 字段，Stage 5 必须在 resolver 实现前完成契约决策；如扩展 `PlayerMediaSource` 或 `PlayerMedia`，需按中变更创建或更新 ADR，并同步本文 Revision History。
- 评估收藏状态：
  - `IsFavorite` 是否只作为后续收藏功能读取/展示？
  - 是否需要新增 domain 通用 `UserMediaState` / `FavoriteState`？
  - 是否需要 datasource reporter 增加 favorite 写入能力？
- 若收藏状态进入 domain 或 datasource-api，创建 ADR；若不进入 Stage 5，更新完成记录并保留 follow-up。

完成标准：

- Stage 5 用到的 Emby playback / UserData 写接口已在协议文档核对。
- Stopped 与 PlayedItems 的写入边界已确定：自然播放结束不双写 PlayedItems。
- `PlaybackUseCase` 的 ready / typed-error 契约已确定，`feature/player` 有明确 UI state 映射入口。
- `requiredHttpHeaders` 的 player-api 承载契约已确定，并有后续 resolver 测试任务覆盖。
- 收藏状态有明确阶段决策，不能继续处于“已发现但无处理结论”状态。
- 若发生契约变更，ADR、stage plan、protocols、follow-ups 同步更新。

#### 4.1 完成留痕

v1.5：本节已完成阶段决策，详见 ADR-0012 与 `docs/protocols/01-emby.md` 的 Stage 5 核对记录。为避免直接覆盖原计划内容，本段记录完成结论，后续 4.2+ 实现以这些结论为输入：

- Stage 5 playback / UserData 写接口已按 Emby SDK 4.9.5.0 核对：`POST /Sessions/Playing`、`POST /Sessions/Playing/Progress`、`POST /Sessions/Playing/Stopped`、`POST /Users/{UserId}/PlayedItems/{Id}`、`DELETE /Users/{UserId}/PlayedItems/{Id}`。
- `DatasourcePlaybackReporter` 现有字段不足以表达 Emby reporter 请求，v1.5 已补充 `playSessionId` 与 `mediaSourceId`；这两个字段由 playback session 从 `DatasourcePlayback.playSessionId` / `DatasourcePlaybackSource.mediaSourceId` 保存并传递。
- 自然播放完成、退出播放和 resume position 回传只走 `reportStop` / `Sessions/Playing/Stopped`；`PlayedItems` 只用于用户手动标记已看 / 未看，且由独立 UserData / media use case 调用，不经过 playback-session。
- `PlaybackUseCase.prepare` 仍返回 ready / prepared 结果，loading 属于 `PlayerStateHolder` / `PlayerUiState`；v1.5 已新增 typed `PlaybackError`，覆盖 missing session、reporter unsupported、authentication expired、network failure、response failure、resolver failure、storage failure。
- `requiredHttpHeaders` 的承载位置已确定为 `PlayerMediaSource.requiredHttpHeaders`；resolver 必须从 `DatasourcePlaybackSource.requiredHttpHeaders` 原样映射到该字段，并在后续 resolver 测试中继续验证。
- 收藏状态已评估：Stage 5 不新增 domain 通用 `UserMediaState` / `FavoriteState`，不让 datasource reporter 增加 favorite 写入能力；`IsFavorite` 后续延期到 Stage 8 独立处理，已同步 `docs/stage-follow-ups.md`。

### 4.2 Playback Resolver

目标：实现 `DatasourcePlayback -> PlayerMedia` 的稳定转换边界。

任务：

- 建立 `PlaybackResolver` 或等价接口。
- 输入：`DatasourcePlayback`、用户播放偏好、`PlayerCapabilities`。用户播放偏好如落在 domain，resolver 保持对 `shared:domain` 的依赖；这与 `docs/01-initial-project-structure.md` 的依赖图一致。运行时 capabilities 来源为当前注入的 `MediaPlayerFactory.capabilities` 或已创建 `MediaPlayer.capabilities`；Stage 5 使用 fake backend capabilities，Stage 6 切换为真实后端 capabilities。
- 输出：`PlayerMedia`。
- 映射 source：
  - `DatasourcePlaybackSource.id -> PlayerMediaSource.id`
  - `uri -> PlayerMediaSource.uri`
  - `container -> PlayerMediaSource.container`
  - tracks 映射到 `PlayerTracks`
- 映射 audio / subtitle / video tracks，保留 codec、language、displayName、resolution 等通用字段。
- 处理 `requiredHttpHeaders`：
  - Stage 5 必须先完成 player-api header 承载契约，再实现 resolver。
  - resolver 测试必须证明 `DatasourcePlaybackSource.requiredHttpHeaders` 被保留到 `PlayerMedia` / `PlayerMediaSource` 的既定字段或 metadata 中。
  - fake player 可不实际使用 header，但不得成为“header 不丢失”验证的唯一依据。
- 处理 source 选择：
  - 当前 fake player 可不真实区分 direct/transcode 播放效果，但 resolver 必须保留来源信息，供阶段 6 后端能力适配继续验证。
- 不在 resolver 中读取 Emby DTO，不调用 datasource，不访问 platform storage。

完成标准：

- direct stream 与 transcode fixture 都能转换为 `PlayerMedia`。
- `PlayerMedia` 不包含 Emby DTO 或 Emby 专有类型。
- resolver 单元测试覆盖 source、track、duration、required headers、用户偏好、capabilities、空 source 错误。

#### 4.2 完成留痕

v1.6：本节已完成 `shared/playback/playback-resolver` 初版实现，后续 4.3+ 可以直接以 `PlaybackResolver` 输出的 `PlayerMedia` 作为播放 session 输入：

- 已新增 `PlaybackResolver` / `DefaultPlaybackResolver` 与 `PlaybackPreference`，输入为 `DatasourcePlayback`、用户播放偏好和 `PlayerCapabilities`，输出为 `DomainResult<PlayerMedia>`。
- 已按 4.1 决策把 `DatasourcePlaybackSource.requiredHttpHeaders` 原样映射到 `PlayerMediaSource.requiredHttpHeaders`，并用 resolver 测试覆盖。
- 已映射 source id、uri、delivery、container、duration、audio / subtitle / video tracks 的 codec、language、displayName、resolution 与 external subtitle 状态；`PlayerMediaSource.delivery` 契约补充见 ADR-0012。
- 已覆盖 direct source、transcode source、multi audio、multi subtitle、external subtitle、source preference、capabilities 与空 source typed failure 测试。
- resolver 未依赖 Emby DTO、datasource implementation、Ktor、platform storage 或具体播放器后端。

### 4.3 Playback Session

目标：建立播放业务 session 生命周期与进度/完成同步策略。

任务：

- 建立 `PlaybackSessionManager` 或等价组件。
- `prepare` 成功后只创建本地 prepared session，不调用 reporter start，并保存：
  - `MediaRef`
  - 当前 user/server session 信息
  - `DatasourcePlayback.playSessionId`
  - 当前 source / mediaSourceId
  - duration / resume 起点
- resume 起点来自 Stage 4 已读取的 UserData，即 `MediaDetail.watchedState` / `MediaItem.watchedState` 中的 `PlaybackPosition`，不从 `DatasourcePlayback` 推断。
- 接收 data facade 转换后的基础事件入口，不直接消费 `PlayerEvent`：
  - first started / playing 事件由 feature/player 或 data facade 转换为 `reportStarted(session, position)`，session manager 调用 reporter start，并把本地 session 从 prepared 标记为 started。
  - progress 事件转换为 `reportProgress(session, position)`，session manager 调用 reporter progress，并更新内存 session 状态。
  - ended / stopped / exit 事件转换为 `reportCompleted` / `reportStopped`，session manager 调用 reporter stop。
- start 上报位置：resume 播放时，`reportStarted` 传入 resume 起点或播放器 started 当刻的当前 position，不使用固定 0。
- watched / resume 写入分工：
  - 自然播放结束、退出播放和 resume 落点只通过 `reportStop` / Emby `Sessions/Playing/Stopped` 回传最终 position，让服务端按自己的 MaxResumePct / watched 规则处理。
  - session manager 不在 ended / completed 后额外调用 `reportWatchState(Watched)`。
  - `reportWatchState` 不属于 session manager 的自动播放完成路径；用户手动标记已看 / 未看由 `shared:data` 的独立 UserData / media use case 调用 datasource reporter 或等价 datasource 写入能力。
- 单活跃 session 策略：
  - 新 prepare 到来时，如果旧 session 已 started，先用最后已知 position 调用 stop，再替换为新 session。
  - 如果旧 session 只是 prepared 但从未 started，只关闭本地状态，不向 Emby 发送 stop。
  - PlayerScreen 退出时必须 stop 已 started session；未 started session 只清理本地状态。
- 错误处理必须显式暴露：
  - session 不存在
  - reporter 不支持
  - datasource 网络失败
  - datasource 响应失败
  - 认证失效
- 错误分层：resolver failure、storage failure 属于 `PlaybackUseCase.prepare` / data facade 层；session manager 只产生 session 生命周期与 reporter 调用相关错误。
- v1.14 Superseded：旧的“Stage 5 不在业务层固定 progress 间隔，真实播放器时钟下节奏留到 Stage 6 决定”已被 ADR-0013 局部替代。Stage 5 现在按产品安全需求在 playback-session 中央层实现 periodic progress 限频，默认至少间隔 10 秒；pause checkpoint 可立即上报一次；seek checkpoint 因当前 `PlayerEvent` 缺少独立 seek 事件，仍留到 Stage 6 真实播放器事件契约验证。

完成标准：

- prepared 不触发 start、started 触发 start、progress 触发 progress、ended/exit 触发 stop 均有 reporter stub 测试。
- prepare 成功但播放器未 started 即失败时，不会向 Emby 发送 start / stop。
- ended / completed 不额外调用 PlayedItems；用户手动标记的 PlayedItems 测试归独立 UserData / media use case，不归 session 测试桶。
- 新 prepare 替换旧 session、退出 stop、未 started 清理本地状态均有测试。
- session 不存在、reporter 缺失、网络失败等错误不伪装成功。
- 不新增无依据固定超时、重试上限或静默 fallback。

#### 4.3 完成留痕

v1.7：本节已完成 `shared/playback/playback-session` 初版实现，后续 4.5 data facade 可以组合 resolver 输出与 session manager 建立 prepared playback：

- 已新增 `PlaybackSessionManager` / `DefaultPlaybackSessionManager`、`PlaybackSessionPrepareRequest` 与 `PreparedPlaybackSession`，prepare 只创建本地 prepared session，不调用 reporter start。
- prepared session 已保存 `MediaRef`、`UserId`、`PlayerMedia`、`DatasourcePlayback.playSessionId`、当前 `mediaSourceId`、duration 与 resume 起点；resume 起点由调用方传入，不从 `DatasourcePlayback` 推断。
- 已建立 data facade 可调用的基础事件入口：`reportStarted`、`reportProgress`、`reportCompleted`、`reportStopped` 与 `close`，session manager 不消费 `PlayerEvent`。
- 已实现单活跃 session 策略：新 prepare 会 stop 已 started 的旧 session；未 started 的旧 session 只清理本地状态；退出 started session 会按最后已知 position stop。
- completed / stopped 只调用 `DatasourcePlaybackReporter.reportStop`，不调用 `reportWatchState` / PlayedItems。
- 已覆盖 prepared 不 start、started/progress/completed/stopped、resume/current start position、未 started 清理、替换旧 session、missing session、reporter unsupported、network/response/auth failure 测试。
- v1.14：已按 ADR-0013 新增可配置的 progress 回传限频，默认至少间隔 10 秒。该限制只作用于 periodic progress 服务端回传，10 秒内仍更新本地最后位置，不影响 start / stop / completed 正常路径；未新增固定重试、固定超时、静默 fallback 或伪成功错误处理。

### 4.4 Emby Playback Reporter

目标：让 `datasource/emby.playbackReporter(session)` 返回真实 reporter。

任务：

- 实现 Emby reporter HTTP 请求与 DTO：
  - playing start
  - playing progress
  - playing stopped，用于自然完成、退出播放、resume 落点回传
  - played / unplayed，仅提供给独立 UserData / media use case，用于用户手动标记已看 / 未看
- DTO 只存在于 `datasource/emby` 内部。
- duration / position 统一在 datasource 边界转换为 Emby ticks。
- 使用 `DatasourcePlayback.playSessionId`、`mediaSourceId` 等 Stage 4 保留字段。
- reporter 只由 playback session 的播放器事件处理路径调用，不由 prepare 直接调用。
- reporter stop 与 played / unplayed 不能在同一个自然播放完成事件中双写；自然播放完成只发 stop。
- 保存脱敏 fixture：
  - `sessions_playing`
  - `sessions_progress`
  - `sessions_stopped`
  - `played_item`
  - `unplayed_item`
- 补充 error mapping 测试。

完成标准：

- `playbackReporter(session)` 不再固定返回 null。
- reporter 成功与失败分支均有测试。
- 自然播放完成只构造 `Sessions/Playing/Stopped` 请求，不构造 `PlayedItems` 请求；手动标记已看 / 未看只构造 `PlayedItems` 请求。
- fixture / fake HTTP 请求断言是 reporter 正确性的主要验证方式；真实服务器冒烟只能使用专门测试账号。
- token、password、认证 header 不进入日志、UI 或 fixture。

#### 4.4 完成留痕

v1.8：本节已完成 `datasource/emby` 真实 playback reporter 实现，后续 4.5 data facade 可以通过 `MediaDatasource.playbackReporter(session)` 获取 Emby reporter：

- `playbackReporter(session)` 不再固定返回 null，Emby datasource capabilities 已声明支持 playback reporting。
- 已新增 `EmbyPlaybackReporter`，实现 `POST /Sessions/Playing`、`POST /Sessions/Playing/Progress`、`POST /Sessions/Playing/Stopped`、`POST /Users/{UserId}/PlayedItems/{Id}` 与 `DELETE /Users/{UserId}/PlayedItems/{Id}`。
- 已新增 datasource 内部 `PlaybackStartInfo` / `PlaybackProgressInfo` / `PlaybackStopInfo` DTO；DTO 只存在于 `datasource/emby` 内部。
- `Duration` 到 Emby ticks 的转换保留在 datasource/emby mapper 边界，未泄漏到 shared playback / data / feature。
- 自然播放完成路径只由 `reportStop` 构造 `Sessions/Playing/Stopped`；`PlayedItems` 只由 `reportWatchState(Watched/Unwatched)` 构造，`InProgress` 会显式返回 unsupported。
- 已保存脱敏 fixture：`sessions_playing`、`sessions_progress`、`sessions_stopped`、`played_item`、`unplayed_item`。
- 已覆盖 start / progress / stop / watched / unwatched / missing token / response failure 测试，并通过 `.\gradlew.bat :datasource:emby:allTests` 验证。

### 4.5 Real PlaybackUseCase

目标：让 `shared/data` 成为 feature 与播放业务层之间的唯一 facade。

任务：

- 新增真实 `PlaybackUseCase` 实现。
- 从 `SettingsStore` + `TokenStore` 恢复当前 `DatasourceAuthSession`。
- 调用 `MediaDatasource.playback(session, ref)` 获取 `DatasourcePlayback`。
- 当 `request.resume = true` 时，从 Stage 4 已读取的 UserData / watched state 计算 resume 起点；如果没有可用 resume position，则以正常起点准备播放并显式记录该状态，不伪造 resume。
- 调用 resolver 生成 `PlayerMedia`。
- 调用 session manager 创建 prepared `PlaybackSessionRef`，但不调用 reporter start。
- `PlaybackUseCase` 或等价 facade 需要暴露 player event 入口，例如 `reportStarted` / `reportProgress` / `reportCompleted`，由 PlayerScreen / player event collector 调用并转发到 session manager。事件翻译层负责把 `PlayerEvent.StateChanged(to = Playing)`、`PlayerEvent.PositionChanged`、`PlayerEvent.PlaybackCompleted` 等 video-player-api 事件转换为 use case 的基础入参；session manager 不直接依赖具体 `PlayerEvent`。
- `reportStarted` 入参必须包含 started position；resume 播放时使用 resume 起点或播放器当前 position，不能固定为 0。
- `reportCompleted` / `reportStopped` 只触发 stop 上报；用户手动“标记已看 / 未看”需走独立 UserData / media use case 入口或显式 action，不从自然 completed 自动调用 `PlayedItems`，也不经过 playback-session。
- DI 中保留 fake playback use case 用于 preview/dev/test，正式 app 使用真实实现。
- 不让 `feature/player` 直接依赖 resolver/session/datasource。

完成标准：

- 真实 data module 绑定真实 `PlaybackUseCase`，且 prepare / started / progress / completed 的 typed result 与错误映射可被 feature 测试覆盖。
- fake module 仍绑定 `FakePlaybackUseCase`。
- app-shell 与 feature 无 Emby datasource / Ktor / resolver / session 直接依赖。

#### 4.5 完成留痕

v1.9：本节已完成 `shared:data` 真实 `PlaybackUseCase` 初版实现，后续 4.6/4.7 可以分别接入独立 UserData use case 与 PlayerScreen 事件流：

- 已新增 `RealPlaybackUseCase`，组合 `MediaDatasource`、`SettingsStore`、`TokenStore`、`PlaybackResolver`、`PlaybackSessionManager` 与当前注入的 `MediaPlayerFactory.capabilities`。
- `prepare` 会从 `SettingsStore` + `TokenStore` 恢复当前 `DatasourceAuthSession`，调用 `MediaDatasource.playback(session, ref)`，再通过 resolver 生成 `PlayerMedia`。
- 当 `request.resume = true` 时，resume 起点来自 datasource detail 的 `watchedState.position`；无可用 resume position 时返回正常 prepared 结果，不伪造 resume。
- `prepare` 只调用 session manager 创建 prepared session，不调用 reporter start；`reportStarted`、`reportProgress`、`reportCompleted`、`reportStopped` 仅转发到 session manager。
- 真实 `dataRealServerModule` 已绑定 `DefaultPlaybackResolver`、`DefaultPlaybackSessionManager` 与 `RealPlaybackUseCase`；`dataFakeModule` 仍保留 `FakePlaybackUseCase`。
- 已覆盖 session restore 成功、datasource playback failure、resolver failure、reporter failure、resume 起点、prepare 不触发 start、completed 只 stop 的 data use case 测试。
- 已通过 `.\gradlew.bat :shared:data:allTests` 与 `.\gradlew.bat :shared:data:build` 验证，并完成 shared:data Emby DTO / endpoint / Ktor 边界搜索。

### 4.6 Manual UserData UseCase

目标：为用户手动“标记已看 / 未看”提供独立 data facade，避免把非播放动作耦合进 playback-session。

任务：

- 在 `shared:data` 建立 UserData / media use case 或等价 facade，提供手动 watched / unwatched action。
- 从 `SettingsStore` + `TokenStore` 恢复当前 `DatasourceAuthSession`。
- 调用 datasource watch-state 写入能力或 `DatasourcePlaybackReporter.reportWatchState`，写入 Emby `PlayedItems`。
- 该 use case 不要求存在 `PlaybackSessionRef`，支持 Details 等非播放页面的未来调用方。
- 该 use case 不处理自然播放 completed / stopped；自然播放完成仍只由 playback session 的 stop 上报处理。

完成标准：

- 手动 watched / unwatched action 有 data use case 测试覆盖。
- 无活跃 playback session 时也能构造 PlayedItems 写入请求。
- 自然 completed 不会调用该 use case。

#### 4.6 完成留痕

v1.10：本节已完成 `shared:data` 独立 Manual UserData / media use case，后续 4.7 Player Feature 接线可以把用户显式“标记已看 / 未看”动作接入该 facade，而自然播放完成继续只走 playback session stop：

- 已新增 `MediaUserDataUseCase`、`RealMediaUserDataUseCase` 与 `FakeMediaUserDataUseCase`，提供 `markWatched(ref)` / `markUnwatched(ref)` 两个手动 UserData 动作入口。
- `RealMediaUserDataUseCase` 会从 `SettingsStore` + `TokenStore` 恢复当前 `DatasourceAuthSession`，通过 `MediaDatasource.playbackReporter(session).reportWatchState(...)` 写入 `PlayedItems`，不要求存在 `PlaybackSessionRef`。
- 手动 watched / unwatched 只构造 `WatchStateReport(Watched/Unwatched)`；该 use case 不处理自然 completed / stopped，也不会触发 playback start / progress / stop 上报。
- 已在 `dataRealServerModule` 绑定真实实现，在 `dataFakeModule` 保留 fake 实现，供 preview/dev/test 使用。
- 已覆盖手动 watched、手动 unwatched、无存储 session、reporter 缺失、reporter failure 与无活跃 playback session 写入测试。
- 已通过 `.\gradlew.bat :shared:data:allTests` 验证。

### 4.7 Player Feature 接线与 fake player 验证

目标：完成 Stage 5 follow-up 中“真实 Emby item + fake player”的验证。

任务：

- PlayerScreen 进入时调用 `PlaybackUseCase.prepare(mediaRef, resume)`。
- 加载成功后把 `PreparedPlayback.media` 交给 fake player UI。
- fake / 真实播放器发出 started 事件后调用 `reportStarted` 或等价 start 上报入口；prepare 成功本身不触发 start。
- resume 播放时，started 上报带 resume 起点或 started 当刻播放器 position。
- 播放过程中由播放器 progress 事件触发 `reportProgress`。
- 播放页退出、停止或完成时调用 `reportCompleted` / `reportStopped` 或等价 stop 流程；若 session 从未 started，只清理本地状态。
- 播放自然完成不调用“标记已看”动作；用户手动标记已看 / 未看需走单独 UI action，并调用独立 UserData / media use case。
- 若 fake player 当前不能触发足够事件，优先在 fake player / player feature 测试中补齐事件模拟，而不是提前接真实播放器。

完成标准：

- 从真实 Emby 详情页点击播放，能进入 PlayerScreen 并看到由真实 PlaybackInfo 转换出的 `PlayerMedia`。
- fake player 可完成播放准备流程。
- started / progress / completed 会走真实 data playback use case 与 reporter stub/真实 reporter。
- prepare 成功但 fake player 未 started 时，不会产生 Emby Playing 上报。
- Stage 6 仍负责真实播放正确性。

#### 4.7 完成留痕

v1.11：本节已完成 Player Feature 与 fake player 的 Stage 5 接线，后续 4.8 可以继续整理 playback-testing 资产，Stage 6 再接真实播放器后端：

- `PlayerRoute` 进入时会调用 `PlaybackUseCase.prepare(mediaRef, resume)`，成功后创建当前注入的 `MediaPlayerFactory` player，并把 `PreparedPlayback.media` 交给 player `load` 与 `VideoPlayerUi`。
- 已新增 `PlayerPlaybackEventBridge`，由 feature/player 消费 `PlayerEvent` 并调用 `PlaybackUseCase.reportStarted`、`reportProgress`、`reportCompleted`、`reportStopped`；`playback-session` 仍不直接消费 `PlayerEvent`。
- prepare / load 成功本身不会触发 start；fake player `StateChanged(..., Playing)` 才触发 started 上报，`PositionChanged` 触发 progress，`PlaybackCompleted` 触发 completed/stop 路径。
- resume 播放会先 seek 到 `PreparedPlayback.resumePosition`，started 上报以该位置作为起点；若 load / resume seek 失败，会关闭 prepared session 并显式进入错误状态。
- PlayerRoute 退出或被替换时会通过 `PlaybackUseCase.close(session)` 清理 prepared session；未 started session 只关闭本地状态，已 started session 由 session manager 按最后已知 position stop。
- 播放自然完成仍只走 playback stop 路径，不调用独立 Manual UserData `markWatched` / `markUnwatched`。
- 已用 `FakeMediaPlayer` 测试覆盖：load 不触发 start、started/progress/completed 驱动 PlaybackUseCase、stop 只上报一次、close 可清理未 started prepared session。
- 已通过 `.\gradlew.bat :shared:feature:player:allTests :shared:data:allTests` 与 `.\gradlew.bat :shared:feature:player:build` 验证，并完成 feature/player datasource / Ktor / playback internal 边界搜索。

v1.13：本节补充修复 Details -> Player 播放入口，避免把 Emby Series / Show 容器 id 直接送入 `PlaybackUseCase.prepare` 并请求 `Items/{SeriesId}/PlaybackInfo`：

- Details 顶部主播放目标现在按媒体类型选择：Movie / Episode 播放自身，Series 播放第一集；Series 无集、Season、Collection、Folder、Unknown 不再触发主播放请求。
- Series 集列表中的每一集现在提供独立播放入口，点击时传入该 Episode 的 `MediaRef`。
- 已新增 Details 播放目标选择测试，覆盖 Movie、Episode、Series 首集、Series 无集与非可播放容器。
- 该修复不改变 playback-session、resolver、datasource 或 PlayerRoute 边界，不新增 retry、timeout、fallback 或静默成功逻辑。

### 4.8 Playback Testing

目标：为阶段 6 接真实播放器前建立稳定测试资产。

任务：

- `shared/playback/playback-testing` 提供：
  - datasource playback fixtures builder
  - fake reporter
  - fake capabilities
  - fake session factory
- resolver 测试：
  - direct source
  - transcode source
  - multi audio
  - multi subtitle
  - external subtitle
  - empty source failure
- session 测试：
  - prepare creates local session without start report
  - started event reports start
  - started report uses resume/current position, not fixed zero
  - progress
  - completed / stopped
  - completed sends stop only, not PlayedItems
  - prepare failure before started does not report start / stop
  - new prepare stops previous started session
  - reporter missing
  - reporter failure
- data use case 测试：
  - session restore 成功
  - datasource playback failure
  - resolver failure
  - reporter failure
  - manual watched / unwatched action sends PlayedItems through independent UserData / media use case

完成标准：

- 不依赖真实服务器即可测试 Stage 5 核心业务。
- fixtures 不包含真实 token、用户名、域名、IP 或敏感路径。

#### 4.8 完成留痕

v1.12：本节已完成 `shared/playback/playback-testing` 测试资产模块，并让 resolver / session / data 核心测试复用该模块，作为 Stage 6 接真实播放器前的稳定测试基础：

- 已新增并 include `:shared:playback:playback-testing`，提供 datasource playback fixture builder、direct / transcode source fixture、fake reporter、fake capabilities、fake session id factory 与 fake player factory。
- resolver 测试已复用 playback-testing fixtures，继续覆盖 direct source、transcode source、multi audio、multi subtitle、external subtitle、empty source failure、required headers、用户偏好与 capabilities。
- session 测试已复用 playback-testing fake reporter 与 fake session id factory，继续覆盖 prepared 不 start、started/progress/completed/stopped、自然 completed 只 stop 不写 PlayedItems、未 started 清理、替换旧 session、reporter missing 与 reporter failure。
- data use case 测试已复用 playback-testing datasource playback fixture、fake reporter 与 fake player factory，继续覆盖 session restore、datasource playback failure、resolver failure、reporter failure，以及独立 Manual UserData watched / unwatched 写入。
- 新增 playback-testing 自测，验证 fixture builder、fake reporter、fake session id factory 与 fake player factory 的基础行为。
- fixtures 使用 `example.invalid` / `example.test`、placeholder token 与通用测试 id，不包含真实 token、用户名、域名、IP 或敏感路径。

## 5. 模块依赖方向

目标依赖方向：

```text
shared:data
  -> shared:domain
  -> datasource:datasource-api
  -> shared:platform:api
  -> shared:playback:playback-resolver
  -> shared:playback:playback-session
  -> shared:video-player:video-player-api

shared:playback:playback-resolver
  -> datasource:datasource-api
  -> shared:video-player:video-player-api
  -> shared:domain

shared:playback:playback-session
  -> datasource:datasource-api
  -> shared:domain
  -> shared:video-player:video-player-api

shared:feature:player
  -> shared:data
  -> shared:video-player:video-player-api
  -> shared:video-player:video-player-ui

datasource:emby
  -> datasource:datasource-api
  -> shared:domain
  -> shared:platform:api
```

禁止：

- `shared:feature:player` 直接依赖 `shared:playback:*`、`datasource:emby`、Ktor 或具体播放器 backend。
- `shared:playback:*` 依赖 `datasource:emby` 或 Emby DTO。
- `shared:video-player:*` 依赖 Emby datasource。
- `shared:data` import Emby DTO 或 endpoint。
- 除 `video-player-backend-mediamp` 外，任何模块 import MediaMP。

说明：本节与 `docs/01-initial-project-structure.md` 保持一致，表示阶段 5 允许的模块依赖上限。实现中如果某个模块暂时不需要其中一条依赖，可以在 `build.gradle.kts` 中不声明；但若要把 01 中的模块级依赖关系正式收窄，需要同步更新 01 或通过 ADR 记录原因。

## 6. 后续事项纳入

来自 `docs/stage-follow-ups.md` 的 Stage 5 事项：

- 结合播放会话与 UserData 写入策略，评估收藏状态是否进入 domain 通用模型或独立用户数据模型。
- 验证 `DatasourcePlayback -> PlayerMedia` resolver 边界，并用 fake player 完成真实 Emby item 的播放准备流程。

处理原则：

- resolver 验证是 Stage 5 必做项。
- 收藏状态是 Stage 5 必评估项，但不一定必实现；若实现会影响 domain / datasource-api / feature 展示，应按中变更处理并记录 ADR。
- 若收藏写入继续后延，应把 `docs/stage-follow-ups.md` 中 Stage 5 事项标记为“已评估，并延期到具体阶段”，不能保持无结论。
- v1.14 Superseded：Stage 5 已按 ADR-0013 固定服务端 progress 回传的中央限频策略，Stage 6 后续事项调整为验证真实播放器事件流符合该策略，并补齐 seek、pause、`IsPaused` 等真实后端事件映射。

## 7. 建议提交拆分

1. `docs`: 创建 Stage 5 播放业务层计划并核对 Emby S5 playback/UserData 端点。
2. `playback-resolver`: 新增 resolver 契约、实现与 fixtures 测试。
3. `playback-session`: 新增 session manager、reporter stub 与生命周期测试。
4. `emby-reporter`: 实现 Emby playback reporter 与手动 `PlayedItems`（标记已看 / 未看）写入能力。
5. `data-playback`: 接入真实 PlaybackUseCase 与 DI 绑定。
6. `data-userdata`: 建立独立 UserData / media use case，提供手动标记已看 / 未看入口。
7. `player-feature`: PlayerScreen 接入真实 prepare/progress/completed 流程。
8. `tests`: 补齐 data use case、resolver、session、reporter 边界测试。
9. `docs`: 收口 follow-ups、Revision History 与 Stage 6 交接说明。

## 8. 验证计划

### 8.1 构建验证

```powershell
.\gradlew.bat :shared:playback:playback-resolver:build
.\gradlew.bat :shared:playback:playback-session:build
.\gradlew.bat :shared:playback:playback-testing:build
.\gradlew.bat :shared:data:build
.\gradlew.bat :datasource:emby:build
.\gradlew.bat :shared:feature:player:build
.\gradlew.bat :shared:app-shell:build
.\gradlew.bat build
```

### 8.2 单元测试

```powershell
.\gradlew.bat :shared:playback:playback-resolver:allTests
.\gradlew.bat :shared:playback:playback-session:allTests
.\gradlew.bat :shared:data:allTests
.\gradlew.bat :datasource:emby:allTests
```

重点覆盖：

- `DatasourcePlayback -> PlayerMedia`。
- Direct / Transcode source。
- audio / subtitle / video tracks。
- required headers 通过 `PlayerMediaSource.requiredHttpHeaders` 传递。
- prepare 不触发 start，started 事件才触发 start。
- started 上报带 resume/current position。
- playback start / progress / stop / watched write。
- periodic progress 默认至少间隔 10 秒才调用 reporter；10 秒内的 progress 只更新本地最后位置。
- pause checkpoint 可立即触发一次 progress；stop / completed 不受 progress 限频影响。
- 自然 completed 只 stop，不双写 PlayedItems；手动 watched / unwatched 通过独立 UserData / media use case 写 PlayedItems。
- session missing / reporter missing / reporter failure。
- 单活跃 session 替换、退出 stop、未 started 清理。
- datasource playback failure。
- token / header 脱敏。

### 8.3 运行冒烟

- Desktop：使用专门测试 Emby 账号登录 -> Library -> Details -> Player -> fake player 接收真实 `PlayerMedia` -> started -> progress -> completed。
- Android mobile：同一链路至少验证到 PlayerScreen 准备成功。
- Android TV：至少验证 app-shell 与 Player route 未因 Stage 5 接线破坏启动。
- 重启后再次进入同一 item，resume 参数与 server session 恢复应能进入 prepare 流程。
- 一旦真实 reporter 接上，fake player 的模拟 position 会写入 Emby 账号并影响继续观看 / 已播状态；真实服务器冒烟只能使用专门测试账号与可污染测试媒体。reporter 正确性的主要验证方式是脱敏 fixture、fake HTTP 请求断言与单元测试。

### 8.4 边界检查

```powershell
Select-String -Path shared\feature\**\*.kt -Pattern "datasource\.emby|io\.ktor|playback-resolver|playback-session|Emby"
Select-String -Path shared\playback\**\*.kt -Pattern "datasource\.emby|Emby.*Dto|io\.ktor"
Select-String -Path shared\data\**\*.kt -Pattern "Emby.*Dto|Users/|Sessions/Playing|X-Emby"
Select-String -Path shared\**\*.kt -Pattern "org\.openani\.mediamp"
Select-String -Path datasource\emby\src\**\*.kt -Pattern "println\(|password|AccessToken|X-Emby-Token"
Select-String -Path shared\playback\**\*.kt,shared\data\**\*.kt,datasource\emby\src\**\*.kt -Pattern "timeout|Timeout|retry|Retry|truncate|Truncate|fallback|Fallback|catch\s*\("
```

命中不等于失败；需要逐项确认是否符合边界、是否有依据、是否显式暴露错误。

## 9. 阶段完成标准

本节是阶段 5 的唯一阶段级完成标准；前文各小节的完成标准只作为局部检查点，若两者出现冲突，以本节和第 10 节检查清单为准，并在 Revision History 记录修订原因。

- `PlaybackUseCase.prepare` 对真实 Emby item 返回可用于 fake player 的 `PreparedPlayback`。
- `PlaybackUseCase.prepare` 只创建 prepared session，不调用 reporter start；start / progress / stop 由播放器事件驱动。
- `PlaybackUseCase` 的 prepare / started / progress / completed typed result 与 typed error 已定义，`feature/player` 可以映射到 loading / ready / error UI state。
- resume 起点明确来自 Stage 4 已读取的 UserData / watched state。
- `PlayerCapabilities` 运行时来源明确为当前注入的 `MediaPlayerFactory.capabilities` / `MediaPlayer.capabilities`，Stage 5 使用 fake capabilities，Stage 6 替换为真实后端 capabilities。
- 单活跃 session 策略已实现：新 prepare 会处理旧 session，退出会 stop 已 started session，未 started session 不产生 server stop。
- 事件到 reporter 的翻译层已确定：feature/player 或 data facade 消费 `PlayerEvent` 并调用 use case 基础事件入口，session manager 不直接消费 `PlayerEvent`。
- started 上报带 resume 起点或播放器当前 position，不固定为 0。
- 自然播放完成、退出和 resume 落点只走 `Sessions/Playing/Stopped`；`PlayedItems` 只用于用户手动标记已看 / 未看。
- 手动标记已看 / 未看归属 `shared:data` 独立 UserData / media use case，不经过 playback-session，支持无活跃 session 的详情页操作。
- `requiredHttpHeaders` 的 player-api 承载契约已定，并由 resolver 测试证明从 datasource 播放源保留到 `PlayerMedia`。
- `DatasourcePlayback -> PlayerMedia` 转换有测试覆盖。
- playback session start / progress / stop 有测试覆盖。
- 手动 watched / unwatched 通过独立 UserData / media use case 测试覆盖。
- `datasource/emby.playbackReporter(session)` 实现真实 reporter 或明确记录未实现原因；若未实现真实 reporter，Stage 5 不可标记完成。
- fake player 可以完成真实 Emby item 的播放准备流程。
- fake player 的 started / progress / ended 事件可以驱动 reporter 路径；prepare 成功但未 started 不会向 Emby 上报 Playing。
- fake player 的 250ms UI progress 事件不会直接变成 250ms Emby progress 请求；periodic progress 必须经过 `PlaybackReportingPolicy` 限频。
- `feature/player` 不直接依赖 datasource、resolver、session 或具体 backend。
- Emby DTO 不泄漏到 playback、data、feature、video-player。
- 收藏状态 follow-up 已有明确决策并记录。
- 真实 reporter 的验证以 fixture / fake HTTP 请求断言为主；真实服务器冒烟使用专门测试账号。
- ADR-0013 的 progress 限频有产品安全依据、代码注释、fix report 和测试覆盖；未新增无依据固定超时、重试上限、截断、静默 fallback 或伪成功错误处理。
- `.\gradlew.bat build` 通过，或仅存在与 Stage 5 无关且已记录的既有问题。

## 10. 进入阶段 6 前检查清单

v1.16：2026-06-03 阶段 5 验收收口已完成。以下检查项按当前代码、ADR、协议文档、fix report、单元测试、模块构建、全量构建与边界搜索结果更新为当前有效状态；未执行真实服务器冒烟的原因记录在对应条目中。

- [x] Stage 5 Emby playback / UserData 写接口已核对。
- [x] `PlaybackUseCase` typed result / typed error 契约已确定。
- [x] 事件到 reporter 的翻译层已确定，session manager 不直接消费 `PlayerEvent`。
- [x] `PlayerCapabilities` 运行时来源已确定。
- [x] `requiredHttpHeaders` 的 player-api 承载契约已确定并有测试。
- [x] started 上报带 resume/current position。
- [x] 自然播放完成只走 Stopped；PlayedItems 只用于手动标记已看 / 未看。
- [x] 手动标记已看 / 未看归属独立 UserData / media use case，不经过 playback-session。
- [x] 收藏状态建模已评估并记录决策。
- [x] playback-resolver 已实现并测试。
- [x] playback-session 已实现并测试。
- [x] prepare 不触发 reporter start；started / progress / ended 事件驱动 reporter 路径已验证。
- [x] 单活跃 session、退出 stop、未 started 清理策略已验证。
- [x] playback-testing 已提供 fixtures / reporter stub。
- [x] Emby playback reporter 已实现并测试。
- [x] 真实 `PlaybackUseCase` 已接入 data real module。
- [x] 独立 UserData / media use case 已建立，手动标记已看 / 未看有测试覆盖。
- [x] fake playback use case 仍可用于 preview/dev/test。
- [x] PlayerScreen 已能用 fake player 接收真实 Emby item 的 `PlayerMedia`。
- [x] progress / completed 上报路径已验证。
- [x] periodic progress 已通过 `PlaybackReportingPolicy` 中央限频，fake player 250ms position 事件不会直接形成 250ms 服务端 progress 请求。
- [x] pause checkpoint 可立即 progress；stop / completed 不受 progress 限频影响。
- [x] 真实 reporter 主要正确性验证来自 fixture / fake HTTP 请求断言；本次验收未使用真实服务器账号冒烟，避免污染真实 watched / resume 数据。
- [x] feature、domain、video-player、playback 没有 Emby DTO / Ktor 泄漏。
- [x] 保护逻辑清单已人工检查。
- [x] `.\gradlew.bat build` 通过。

## 11. Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-06-02 | v1.0 | 创建阶段 5 播放业务层开发计划 | 阶段 4 已完成 Emby PlaybackInfo datasource 契约，进入 `DatasourcePlayback -> PlayerMedia`、播放 session 与 UserData 写入同步前需要明确目标、边界、顺序与验收标准 |
| 2026-06-02 | v1.1 | 修订 start 上报时机、header 契约、typed result、resume 来源、单 session 策略、依赖图与冒烟测试风险 | 避免 prepare 成功但真实播放器未开始播放时误报 Emby Playing；在 Stage 5 先定清 Stage 6 关键 API 契约与事件接缝，减少后续接真实播放器返工 |
| 2026-06-02 | v1.2 | 明确 Stopped 与 PlayedItems 写入分工、事件翻译层、capabilities 来源、start position 与错误分层 | 避免自然播放完成时同时写 Stopped 与 PlayedItems 导致 Emby watched / resume 状态冲突，并补齐实现前必须确定的运行时输入与层间职责 |
| 2026-06-02 | v1.3 | 明确手动标记已看 / 未看的归属并修正提交拆分措辞 | 手动 UserData 写入可能发生在无活跃播放 session 的详情页，不应耦合进 playback-session；提交拆分需与 v1.2 的 Stopped / PlayedItems 边界一致 |
| 2026-06-02 | v1.4 | 将独立 UserData / media use case 纳入 Stage 5 交付并拆分 watched 测试表述 | Stage 5 已要求 PlayedItems reporter 能力与手动 watched/unwatched 测试，需补齐对应建造任务；同时避免把 watched state report 与 playback-session start/progress/stop 混列 |
| 2026-06-02 | v1.5 | 完成 4.1 协议核对、playback reporter 字段增量、PlayerMediaSource header 契约、typed playback error 与收藏延期决策 | 见 ADR-0012；Stage 5 resolver/session/reporter 实现前必须先固定 Emby 写接口、PlayerMedia header 承载位置和 UserData 写入边界 |
| 2026-06-02 | v1.6 | 完成 4.2 Playback Resolver 初版模块、实现与测试，并在 ADR-0012 补充 `PlayerMediaSource.delivery` 契约 | 按 Current Plan 建立 `DatasourcePlayback -> PlayerMedia` 转换边界，并验证 source、direct/transcode delivery、track、duration、required headers、用户偏好、capabilities 与空 source 错误 |
| 2026-06-02 | v1.7 | 完成 4.3 Playback Session 初版模块、实现与测试 | 建立 prepared session、播放器事件基础入口、单活跃 session、reporter start/progress/stop 调用与 typed error 映射，为 data facade 接入真实 PlaybackUseCase 做准备 |
| 2026-06-02 | v1.8 | 完成 4.4 Emby Playback Reporter 实现、脱敏 fixture 与 fake HTTP 请求断言测试 | 让 `datasource/emby.playbackReporter(session)` 返回真实 reporter，并按 ADR-0012 验证 start/progress/stop 与手动 PlayedItems 写入边界 |
| 2026-06-02 | v1.9 | 完成 4.5 Real PlaybackUseCase、真实 data module 绑定与 data use case 测试 | 让 `shared:data` 成为 feature 与播放业务层之间的唯一 facade，组合 datasource、resolver、session manager、platform storage 与当前播放器 capabilities |
| 2026-06-03 | v1.10 | 完成 4.6 Manual UserData UseCase、fake/real data module 绑定与 data use case 测试 | 为用户手动“标记已看 / 未看”提供不依赖活跃 playback session 的独立 data facade，并保持自然播放完成只走 session stop 上报 |
| 2026-06-03 | v1.11 | 完成 4.7 Player Feature 接线、播放器事件桥与 fake player 验证测试 | 让 PlayerScreen 使用真实 PlaybackUseCase prepare 结果加载 fake player，并验证 started / progress / completed / close 事件路径不会绕过 data facade 或误触发 PlayedItems |
| 2026-06-03 | v1.12 | 完成 4.8 Playback Testing，新增 playback-testing 测试资产模块并接入 resolver/session/data 测试 | 为阶段 6 接真实播放器前建立可复用 fixtures、fake reporter、fake capabilities、fake session factory 与 fake player factory，保证 Stage 5 核心业务可在无真实服务器环境下测试 |
| 2026-06-03 | v1.13 | 修复 Details 播放入口对 Series 容器 id 发起 PlaybackInfo 的问题 | Emby Series / Show 容器本身不是可播放 item，顶部播放需要指向可播放 Episode，否则会请求 `Items/{SeriesId}/PlaybackInfo` 并暴露 HTTP 500 |
| 2026-06-03 | v1.14 | 新增 Stage 5 服务端请求频率策略并局部替代“progress 节奏留到 Stage 6 决定”的旧结论 | 见 ADR-0013 与 fix report；真实账号测试已观测到 fake player progress 回传过快风险，Stage 5 必须先限制 periodic progress 回传频率，避免异常高频请求影响真实账号 |
| 2026-06-03 | v1.15 | 完成 `PlaybackReportingPolicy`、progress reason、pause checkpoint、限频测试与请求频率边界审计 | periodic progress 默认至少间隔 10 秒才调用 reporter，10 秒内只更新本地最后位置；`.\gradlew.bat build` 已通过，边界搜索未发现其它自动高频服务端请求路径 |
| 2026-06-03 | v1.16 | 完成阶段 5 验收收口，更新进入阶段 6 前检查清单与 app-shell 诊断文案 | 本次验收已重新执行核心测试、模块构建、全量构建、VS Code Problems 检查与边界搜索；真实服务器冒烟因缺少专门测试账号且会污染真实 watched / resume 数据，本次不执行 |