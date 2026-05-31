## ADR 0009: 阶段 4 读取 Emby UserData，写入与同步留到阶段 5

- 状态: 已接受
- 日期: 2026-05-31
- 相关: `docs/protocols/01-emby.md`、`docs/stages/stage-4-emby-minimum-mainline-plan.md`

### 背景

`docs/protocols/01-emby.md` 将条目 UserData 标为「S4 读 / S5 写」。Emby 的列表与详情响应通常会随条目返回 `PlaybackPositionTicks`、`Played`、`PlayCount`、`IsFavorite` 等用户状态。Stage 4 的最小链路虽然以登录、媒体库、详情、PlaybackInfo 为主，但如果此时完全不读取 UserData，阶段 5 的 resume/watched 同步会缺少真实服务端状态基础。

现有 domain 已有 `WatchedState`、`WatchStatus`、`PlaybackPosition` 等概念，但 `MediaItem` / `MediaDetail` 尚未承载条目级用户状态。

### 决策

阶段 4 读取 Emby UserData，并映射为 domain 可表达的条目用户状态：

- `datasource/emby` 在列表、搜索和详情 mapper 中读取 UserData。
- 阶段 4 允许对 domain model 做最小契约增量，例如在 `MediaItem` / `MediaDetail` 上增加可空 `WatchedState` 或等价通用字段。
- `PlaybackPositionTicks` 映射为 domain 的 `PlaybackPosition` / `Duration`，ticks 不得泄漏到 feature 或 domain API 外层。
- `Played` / `PlayCount` 映射为 domain 的 watched 状态语义。
- `IsFavorite` 如现有 domain 无承载字段，阶段 4 可以先记录为后续收藏能力补充项；不得用 Emby 专有字段名直接进入 domain。
- 阶段 4 只读 UserData，不调用标记已播、收藏、播放进度上报等写接口。
- UserData 写入、resume/watched 判定阈值、播放 session 上报和同步策略仍属于阶段 5。

### 否决的替代方案

1. **把 UserData 全部推迟到阶段 5**：实现更少，但阶段 5 才发现 domain/list/detail 没有承载服务端状态会扩大改动面。否决。
2. **把 Emby UserData DTO 直接放进 domain 或 feature**：实现快，但违反 DTO 不出 datasource 边界。否决。
3. **阶段 4 同时实现 UserData 写入**：会提前进入播放 session/reporting 范围，扩大阶段目标。否决。

### 后果

正面:

- 阶段 4 的真实列表和详情能携带 resume/已播基础状态。
- 阶段 5 可在已有读取模型上实现播放会话、进度回传和 watched/resume 同步。

负面/风险:

- 需要一次小的 domain model 增量，并同步 fake data / mapper 测试。
- 收藏状态可能需要后续 domain 字段或 repository 能力，阶段 4 不强行扩大收藏功能。

缓解:

- Stage 4 plan 明确 UserData 只读范围。
- 如果 `IsFavorite` 暂不承载，写入 `docs/stage-follow-ups.md` 或 Stage 4 完成记录，不静默丢失原因。
