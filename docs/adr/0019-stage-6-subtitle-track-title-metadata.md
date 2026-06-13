# ADR 0019: Stage 6 track language-code display metadata and default selection

- 状态: 已接受
- 日期: 2026-06-13
- 相关: ADR-0012、ADR-0015、`docs/stages/stage-6-mpv-player-backend-plan.md`

## 背景

播放器字幕轨列表需要在副标题位置展示清楚的语言代码。当前 Emby PlaybackInfo 的 `MediaStreams[].Language` 只有单一语言值，例如多条中文 PGS 字幕都可能是 `zho`，`DisplayTitle` 也可能统一为 `Chinese Simplified (PGSSUB)`。这会导致 UI 无法利用实际轨道标题区分简体、繁体以及双语字幕。

Emby 的字幕流可提供 `Title` 字段，里面保留用户或媒体容器中的轨道标题。该字段不是播放选择 ID，也不改变 mpv `sid` 映射，但它是展示语言代码组合所需的元数据。

播放准备还会按用户设置的默认音轨 / 字幕语言选择轨道。用户要求：如果设置偏好没有匹配到对应音频或字幕轨道，则直接使用带有默认标记的轨道，并且 UI 在播放前应把自动选择的项目置为选中状态。

当前 datasource-api 只把 Emby `MediaStreams[].IsDefault` 保留在 DTO 内部，未透传到 `DatasourceAudioTrack` / `DatasourceSubtitleTrack`，resolver 因此无法区分真实默认轨和列表第一项。

## 决策

- `datasource-api` 的 `DatasourceSubtitleTrack` 增加可选 `title` 字段，用于承载外部 datasource 提供的真实字幕轨标题。
- `video-player-api` 的 `PlayerSubtitleTrack` 增加可选 `title` 字段，由 playback resolver 透传。
- `datasource/emby` 读取 `MediaStreams[].Title` 到字幕轨 `title`，但 `displayName` 仍保留 Emby `DisplayTitle`，避免改变主标题显示路径。
- `ui/mediaselect` 的字幕轨副标题语言代码摘要使用 `title` 优先参与推断；主标题仍优先显示 `displayName`。
- `video-player-backend-mpv` 的轨道 mapper 保留 `title` 字段，避免后端轨道事件重建时丢失该展示元数据。
- `DatasourceAudioTrack` 与 `DatasourceSubtitleTrack` 增加 `isDefault` 字段，承载 datasource 提供的默认轨标记。
- `PlayerSubtitleTrack` 增加 `isDefault` 字段；`PlayerAudioTrack` 已有 `isDefault` 字段，resolver 改为保留 datasource 默认标记。
- Emby mapper 将 `MediaStreams[].IsDefault == true` 映射到 datasource 轨道。
- resolver 的自动选择顺序为：语言偏好命中的第一个轨道；如果没有命中，则选择第一个 `isDefault == true` 的可选轨道；如果仍没有，则不伪造选择。
- UI 使用 `PlayerMediaSource.selectedTracks` 初始化选择状态，并继续接受播放器后端 `TracksChanged` 事件覆盖为后端实际轨道 ID。

## 后果

正面:

- 字幕轨副标题可以区分 `eng`、`zh-Hans`、`zh-Hant`、`zh-Hans / eng`、`zh-Hant / eng` 等语言代码组合；“六区”等版本或来源信息不进入语言代码。
- 播放选择 ID、mpv `sid` 选择和 Emby PlaybackInfo 协商路径不变。
- UI 不需要把 Emby 自动生成的 `DisplayTitle` 当作唯一语言判断依据。
- 偏好未命中时不再误选列表第一项或关闭字幕，而是尊重媒体源 / datasource 的默认轨标记。
- 播放前 UI 可以展示 resolver 已自动选择的音轨和字幕。
- 默认轨标记仍是播放器无关元数据，不泄漏 Emby DTO 或 mpv 细节。

成本:

- `DatasourceSubtitleTrack` 与 `PlayerSubtitleTrack` 增加一个可选字段，相关 mapper 需要透传。
- 非 Emby datasource 暂时可以不提供该字段，副标题摘要会继续按现有 `language` / `displayName` 工作。
- datasource-api 与 video-player-api 的轨道模型各增加一个布尔字段，相关 mapper 和测试需要同步。
- 非 Emby datasource 如果不提供默认标记，则保持“不伪造选择”的行为。

## 验证

- `:datasource:emby:allTests` 覆盖 Emby `Title` 与 `DisplayTitle` 分离映射。
- `:datasource:emby:allTests` 覆盖 Emby `IsDefault` 映射。
- `:shared:playback:playback-resolver:allTests` 覆盖 resolver 编译与字段兼容。
- `:shared:playback:playback-resolver:allTests` 覆盖偏好未命中时回退默认音轨 / 字幕轨。
- `:shared:ui:mediaselect:allTests` 覆盖英文、简体中文、繁体中文和中英双语字幕的副标题语言代码摘要。
- `:shared:data:allTests` 覆盖设置语言选项只暴露常见语言且中文为简体 / 繁体。
