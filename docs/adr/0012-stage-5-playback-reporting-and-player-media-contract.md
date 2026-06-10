## ADR 0012: 阶段 5 播放上报、PlayerMediaSource headers 与 UserData 写入边界

- 状态: 已接受
- 日期: 2026-06-02
- 相关: `docs/stages/stage-5-playback-business-plan.md`、`docs/stages/stage-6-mpv-player-backend-plan.md`、`docs/protocols/01-emby.md`、ADR-0004、ADR-0009、ADR-0010

### 背景

阶段 5.1 需要在实现 resolver、session manager 与真实 Emby reporter 前，先固定以下契约：

- Emby playback session 上报使用哪些 endpoint 与请求字段。
- `DatasourcePlaybackReporter` 是否能表达 Emby `PlaybackStartInfo` / `PlaybackProgressInfo` / `PlaybackStopInfo` 的必要字段。
- `DatasourcePlaybackSource.requiredHttpHeaders` 应如何进入 `video-player-api`，避免 Stage 6 真实播放器请求播放 URL 时丢失服务端要求的 header。
- 自然播放完成与用户手动“标记已看 / 未看”之间的写入边界。
- Stage 4 已发现的 `IsFavorite` 是否进入 Stage 5 domain / datasource-api 契约。

### 决策

阶段 5 使用 Emby SDK 4.9.5.0 本地包核对以下 endpoint：

- `POST /Sessions/Playing`，body 为 `PlaybackStartInfo`。
- `POST /Sessions/Playing/Progress`，body 为 `PlaybackProgressInfo`。
- `POST /Sessions/Playing/Stopped`，body 为 `PlaybackStopInfo`。
- `POST /Users/{UserId}/PlayedItems/{Id}` 用于用户手动标记已看。
- `DELETE /Users/{UserId}/PlayedItems/{Id}` 用于用户手动标记未看。

`PlaybackStartInfo` / `PlaybackProgressInfo` / `PlaybackStopInfo` 的 Stage 5 最小通用字段为：`ItemId`、`PlaySessionId`、`MediaSourceId`、`PositionTicks`，以及可用时的 `RunTimeTicks`。Emby DTO 只存在于 `datasource/emby` 内部；`Duration` 到 ticks 的转换在 datasource 边界完成。

`DatasourcePlaybackReporter` 的 report model 增加 `playSessionId` 与 `mediaSourceId`。这些字段来自 Stage 4 已保留的 `DatasourcePlayback.playSessionId` 与 `DatasourcePlaybackSource.mediaSourceId`，由 playback session 保存并在 start / progress / stop 上报时传入 reporter。`reportWatchState` 不需要这两个字段，因为 `PlayedItems` 只依赖 `UserId` 与 `ItemId`。

Stage 6.5.7 补充：`PlaybackProgressReport` 增加 `isPaused: Boolean = false`。该字段只用于 progress 上报，来源是播放器 `PlayerEvent.StateChanged(..., Paused)` 或 `PlayerEvent.PauseCheckpoint` 进入 `PlayerPlaybackEventBridge` 后传入 `PlaybackUseCase.reportProgress(..., isPaused = true)`，再由 `playback-session` 统一交给 datasource reporter。普通 periodic progress 与 seek checkpoint 保持 `isPaused = false`。Emby datasource 将其映射为 `PlaybackProgressInfo.IsPaused`；字段仍不进入 start / stop report，也不让播放器后端直接依赖 Emby DTO。

自然播放完成、退出播放与 resume 落点只调用 `reportStop` / `Sessions/Playing/Stopped`；不在同一次 completed / ended 事件中额外调用 `reportWatchState(Watched)` 或 `PlayedItems`。`PlayedItems` 只用于用户手动“标记已看 / 未看”，并由 `shared:data` 的独立 UserData / media use case 调用，不经过 playback-session。

`PlayerMediaSource` 增加 `requiredHttpHeaders: Map<String, String>`，作为 `DatasourcePlaybackSource.requiredHttpHeaders` 在 `video-player-api` 的承载位置。resolver 必须原样保留这些 header；fake player 可以不使用 header，但 resolver / video-player-api 契约测试必须证明 header 没有丢失。

`PlayerMediaSource` 增加通用 `delivery: PlayerMediaDelivery?`，用于承载 direct / transcoded source 类型。该字段不引入 Emby 专有类型，也不让 fake player 必须真实区分播放效果；它只为 Stage 6 真实后端基于能力做 source 选择提供结构化输入。

Stage 6.3 补充：`DatasourceSubtitleTrack` 与 `PlayerSubtitleTrack` 增加通用 `url: String?` 字段，用于承载 Emby PlaybackInfo `MediaStream.DeliveryUrl` 或其他 datasource 返回的外挂字幕 URL。`external` / `isExternal` 仍只表达字幕是否为外挂轨道；真实播放器后端加载外挂字幕时使用 `PlayerSubtitleTrack.url`，请求 header 继续从所属 `PlayerMediaSource.requiredHttpHeaders` 读取。该字段不引入 Emby DTO、endpoint 或 mpv 命令到公共 API，resolver 只做原样传递，不手拼字幕地址。

`PlaybackUseCase.prepare` 继续返回 prepared 结果，loading 仍属于 `PlayerStateHolder` / `PlayerUiState`。播放业务错误使用独立 typed error 覆盖以下最小类别：missing session、reporter unsupported、authentication expired、network failure、response failure、resolver failure、storage failure。feature/player 可以按这些类型映射错误弹窗；现阶段不把 loading 下沉到 datasource、resolver 或 session manager。

`IsFavorite` 在 Stage 5 不进入 domain 通用模型、独立用户数据模型或 datasource reporter 写入能力。原因是 Stage 5 的目标是播放业务层、session 上报与手动 watched / unwatched；收藏展示和写入会影响领域模型、页面动作与 UserData 能力边界，延期到 Stage 8 按独立功能处理。

### 否决的替代方案

1. **把 required headers 放进 `PlayerMedia.metadata`**：实现简单，但 metadata 没有结构化语义，真实播放器后端难以区分“请求播放 URL 必须携带的 header”和普通展示元数据。否决。
2. **自然播放完成同时调用 `Sessions/Playing/Stopped` 与 `PlayedItems`**：看似能更快标记已看，但会让客户端阈值与 Emby 服务端 MaxResumePct / watched 规则冲突。否决。
3. **Stage 5 同时新增 Favorite domain / reporter 契约**：会扩大阶段范围，并影响 Details 等非播放页面动作。否决，记录到 Stage 8 follow-up。
4. **为 progress 上报立即固定节流间隔**：当前 Stage 5 只有 fake player 与事件接缝，没有真实播放器时钟依据。否决，节奏策略留到 Stage 6 基于真实后端事件决定。

### 后果

正面:

- Stage 5 resolver 能在实现前拥有明确的 header 承载契约。
- Emby reporter 的请求构造可以从通用 report model 获得必要的 `PlaySessionId` 与 `MediaSourceId`，不需要回读 Emby DTO。
- 自然播放完成与手动 UserData 写入边界清晰，避免 watched / resume 双写。
- 收藏状态不再停留在“已发现但无结论”，后续阶段有明确入口。

负面/成本:

- `video-player-api` 与 `datasource-api` 都有小幅契约增量，需要同步 fake 实现与契约测试。
- Stage 6 真实播放器后端可以基于 `PlayerMediaSource.delivery` 区分直连与转码，但仍需要结合真实后端能力和服务端返回源质量做最终选择。
- Stage 6 真实播放器后端需要读取并使用 `PlayerMediaSource.requiredHttpHeaders`，否则真实播放 URL 请求仍可能失败。
- Stage 6.3 后，真实播放器后端可以从 `PlayerSubtitleTrack.url` 获取外挂字幕 URL；若 datasource 未返回 URL，后端不得凭 Emby 记忆手拼地址，需要让 datasource 协商层补齐或显式暴露不支持。
- 收藏功能继续延期，Stage 5 只保留已读的 watched / resume 状态。

### 验证

- `:datasource:datasource-api:build`
- `:shared:video-player:video-player-api:build`
- `:shared:data:build`
- `:shared:feature:player:build`
- Stage 6.5.7 补充验证：`.\gradlew.bat :shared:video-player:video-player-backend-mpv:allTests :shared:feature:player:allTests :shared:playback:playback-session:allTests :shared:data:allTests :datasource:emby:allTests :datasource:datasource-api:allTests`

### Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-06-10 | v1.1 | Stage 6.3 补充外挂字幕 URL 在 datasource / player 公共轨道契约中的承载字段 | Emby PlaybackInfo 可返回 `MediaStream.DeliveryUrl`，mpv 后端后续加载外挂字幕需要 URL；仅靠 `external` / `isExternal` 无法定位字幕资源，且不应在 backend 手拼 Emby 字幕 endpoint |
| 2026-06-10 | v1.2 | Stage 6.5.7 补充 `PlaybackProgressReport.isPaused` 与 `PlaybackProgressInfo.IsPaused` 映射 | 真实 mpv pause 事件需要驱动 Emby progress 上报中的 paused 状态，同时仍必须经过 Stage 5 playback-session 中央限频和 checkpoint 策略 |
