# ADR 0015: Stage 6 播放器能力与 Emby DeviceProfile 边界

- 状态: 已接受
- 日期: 2026-06-09
- 相关: ADR-0014、ADR-0016、ADR-0012、`docs/protocols/01-emby.md`、`docs/architecture/02-emby-player-capabilities.md`、`docs/stages/stage-6-mpv-player-backend-plan.md`

## 背景

Stage 4 的 `MediaDatasource.playback(session, ref)` 只传入认证会话和媒体引用，`datasource/emby` 构造 `POST /Items/{Id}/PlaybackInfo` 时没有 `DeviceProfile`。这能完成最小 PlaybackInfo 验证，但不能让 Emby 根据真实播放器能力决定 direct play、direct stream 或 transcode。

Stage 6 改用 mpv 作为默认真实后端后，Emby `DeviceProfile` 必须来自当前注入的播放器后端能力，而不是 datasource 内部凭空硬编码。当前 `PlayerCapabilities` 主要是 UI/命令级布尔能力，也不足以完整表达容器、编码、字幕、协议、headers、硬解等 Emby 播放协商所需信息。

## 决策

Stage 6 在实现真实 mpv 后端前，先补充播放器能力到播放协商的通用边界：

- `video-player-api` 继续持有当前后端能力的源头。若现有 `PlayerCapabilities` 字段不足，应在 `video-player-api` 增加结构化能力字段或独立的播放器播放 profile 类型，表达容器、视频编码、音频编码、字幕格式、流协议、外部字幕、headers、HLS、硬解等 Emby P0 所需能力。
- `datasource-api` 不依赖 `video-player-api`。播放协商入参应改为或补充为 datasource-neutral 的 request 类型，例如 `DatasourcePlaybackRequest`，其中携带 `MediaRef` 与由 `shared:data` 映射出的通用 `DatasourcePlaybackProfile`。
- `shared:data` 负责从当前注入的 `MediaPlayerFactory.capabilities` 或扩展后的播放器 profile 生成 `DatasourcePlaybackProfile`，再调用 datasource playback。
- `datasource/emby` 只负责把 `DatasourcePlaybackProfile` 映射为 Emby 内部 `DeviceProfile` DTO。Emby DTO、DirectPlayProfile、TranscodingProfile、CodecProfile 等类型不得泄漏到 `shared:data`、`shared/playback`、`shared/video-player` 或 feature。
- `DeviceProfile` 必须覆盖 DirectPlayProfiles、TranscodingProfiles 与带条件的 CodecProfiles，不能只声明 DirectPlayProfiles。
- `SubtitleProfile` 的 delivery method 必须与真实 pipeline 一致。Stage 6 mpv profile 必须把 SRT、WebVTT、ASS、SSA、PGS、VobSub、DVD Sub、DVB Sub 声明为 libmpv 可原生渲染；不得为这些字幕要求 Emby 服务端烧录或字幕转码。
- 音频能力按 decode 与 passthrough 分开建模。mpv 可软解 DTS、FLAC、Opus、Vorbis 等常见格式时，应按真实 decode 能力声明，不能只因阶段六不做 passthrough 就把这些音频排除在可播放能力外。
- 视频编码能力同样按 decode 建模，软解与硬解都算。DeviceProfile 不应在 PlaybackInfo 前因为无法确定某条流是否能硬解而保守缩窄；硬解失败后的 hwdec -> sw decode 回退属于播放器运行时行为。
- 面向弱设备的性能 gating 不进入 Stage 6 P0。若后续要按设备/平台档位限制 4K HEVC 10bit 等高负载内容 direct play，需要独立建模评估时点和粒度，不能用脆弱的运行时 probe 直接改通用 DeviceProfile。
- mpv 真实路径必须提供播放器 profile；fake/test 路径若不需要真实 Emby 协商，必须在测试装配中显式使用 fake profile 或显式标记为无真实 DeviceProfile 验证，不允许静默伪装为 mpv 能力。
- 不在 datasource 中加入“直连失败自动转码”的隐藏兜底。若 Stage 6 实现失败降级，必须先基于 Emby 返回错误、mpv 明确 load failure 和产品需求记录触发条件，并同步 Stage Plan / fix report。

## 否决的替代方案

1. **在 `datasource/emby` 内硬编码 mpv DeviceProfile**：实现直接，但会让 datasource 假装知道当前播放器后端，违反协议文档中“DeviceProfile 由后端能力映射而来”的要求。否决。
2. **让 `datasource-api` 直接依赖 `video-player-api`**：少写一层 mapper，但会把播放器层反向灌入 datasource 公共接口，破坏初始依赖方向。否决。
3. **继续不发送 DeviceProfile**：能保持 Stage 4 简单路径，但无法满足 Emby 播放协商 P0 要求。否决。
4. **用字符串 metadata 传递能力**：短期灵活，但字段缺少类型语义，容易导致合法能力丢失或拼写错误。否决。

## 后果

正面:

- Emby PlaybackInfo 可以基于真实 mpv 能力协商 direct / stream / transcode。
- datasource-api 与 video-player-api 仍保持解耦，依赖方向不被反转。
- Stage 6 的能力字段、DeviceProfile DTO 和 mapper 都可以单元测试覆盖。

成本:

- `MediaDatasource.playback` 契约、测试 fake datasource、`RealPlaybackUseCase` 和 `datasource/emby` 都需要同步更新。
- 需要为 mpv 能力建模选择足够通用的字段，避免把 Emby DTO 或 mpv property 名直接放入公共 API。
- 若新增平台能力差异字段，需要在阶段六验证记录中按 Android / Windows / Linux 分别说明。

## 验证

Stage 6 实现时至少验证：

- datasource-api contract test 覆盖 `DatasourcePlaybackRequest` / `DatasourcePlaybackProfile`。
- `shared:data` 测试证明真实 `PlaybackUseCase.prepare` 会把当前播放器能力传入 datasource playback。
- `datasource/emby` fake HTTP 请求断言证明 PlaybackInfo request body 携带由 profile 映射出的 `DeviceProfile`。
- `DeviceProfile` mapper 测试覆盖容器、视频编码、音频编码、PGS subtitle delivery、宽音频 decode、TranscodingProfiles、CodecProfiles、headers、HLS / HTTP 直连能力。
