# Stage 8 Details Track Selection and Playback Target Resolution

详情页轨道选择持久化与续播目标解析的架构决策。覆盖轨道选择回写模型、`TrackChangeOrigin` 公共契约、mpv ordinal 反向映射边界，以及 `ResolvePlaybackTargetUseCase` 的独立拆分。

## 轨道选择回写模型

轨道选择在详情页和播放器内都是发生点。用户在详情页选轨道 → 持久化到 `TrackSelectionRepository`；用户在播放器内改轨道 → `PlayerPlaybackEventBridge` 监听 `PlayerEvent.TracksChanged` 回写同一 repository。点播放时 `RealPlaybackUseCase.prepare` 读 repository 并传给 resolver，resolver 有 `userSelection` 时直接覆盖 `selectedTracks`，不再走语言偏好/isDefault 自动选轨。

**Why:** 详情页需要预览轨道（调 `PlaybackUseCase.resolvePlayback`），播放器内也可能临时调整。统一回写让两次进入同一 media 的选择一致。不回写（只当会话临时状态）会丢失用户调整，违反"选轨只在详情页"的单一发生点原则——但实际播放器内改轨道也是合理发生点，所以接受双发生点 + 统一回写。

**Rejected alternative:** 播放器内改轨道不回写（只当会话临时状态）。被否决因为用户在播放器里调的轨道下次进详情页会丢失，体验代价不值得换模型简单性。

## `TrackChangeOrigin` 公共契约

`PlayerEvent.TracksChanged` 新增 `origin: TrackChangeOrigin`（`User` / `System`）。`User` = 用户主动切轨（响应 `selectAudioTrack` 等命令），`System` = resolver 自动选轨或 mpv 运行时变更（响应 property 观察）。`PlayerPlaybackEventBridge` 只在 `origin == User` 时回写 `TrackSelectionRepository`。

**Why:** 不区分会导致 resolver 的自动选轨（语言偏好/isDefault）被当成用户选择持久化。下次用户在设置页改了语言偏好，再进同一 media 时 resolver 读到持久化的 `userSelection` 直接覆盖，绕过新的语言偏好——用户的语言偏好变更对该 media 失效。

**Rejected alternative:** bridge 持有 `initialSelectedTracks`，首次 `TracksChanged` 与之相同则不回写（路径 2 比较法）。被否决因为 mpv 可能在 load 后异步发现真实轨道列表，首次 `TracksChanged` 可能已带 mpv 自己的默认选择（≠ resolver 选择），路径 2 会把 mpv 默认选择当用户选择回写。

## mpv ordinal → datasource id 反向映射在 backend 内部

> **已废弃 / Superseded（2026-06-28，见 ADR-0028）**：下述"tracks 用 ordinal、selected 反查回 datasource id"的双向映射会让 `TracksChanged.tracks`（ordinal）与 `selected`（datasource id）落在两个 id 空间，overlay 选轨器高亮 `selected == track.id` 必然错位；且当 datasource id 非纯数字时 `toMpvOrdinalIdMap` 返回空表、ordinal 被旁路导致选轨失效。现行模型见 ADR-0028：datasource id 在所有 `PlayerEvent`/UI/`select*` 边界保持规范，mpv ordinal 仅在引擎设置 `aid/vid/sid` 的调用点由 `MpvLoadRequest` 的正向映射（datasource id → ordinal）翻译。`containsUnmappedTracks` 已随之删除。

`MpvMediaLoader` 在把 `PlayerTracks` 的 track id 替换成 mpv ordinal 时，保留 `ordinalToOriginalId: Map<String, String>`（mpv ordinal → datasource id），传给 `MpvMediaPlayer`。`MpvEventAdapter` 发 `TracksChanged` 前用此 map 把 `selected.audioTrackId` / `subtitleTrackId` / `videoTrackId` 反查成 datasource id。查不到的保留 mpv ordinal 并设 `TracksChanged.containsUnmappedTracks = true`，bridge 跳过回写。

**Why:** `TracksChanged.selected` 出 backend 边界时必须是 datasource id，否则 bridge 回写的是 mpv ordinal，下次 prepare 时 resolver 拿 ordinal 去 `PlayerTracks`（datasource id 集）找不到，回退 isDefault，等于白写。把反查收在 backend 内部符合 ADR-0015"公共 API 只表达 Yanamix 自有语义"——`TrackChangeOrigin` 和 `containsUnmappedTracks` 是 Yanamix 语义，mpv ordinal 不外泄。

**Rejected alternatives:**
- bridge 持有 `PlayerMedia` + backend 暴露 `ordinalToDatasourceIdMap`：让 bridge 依赖 backend 内部映射表，跨层泄漏 mpv 概念。
- `PlayerTracks` 增加 `originalId` 字段：污染所有 backend（fake backend 不需要 `originalId`）。

## `ResolvePlaybackTargetUseCase` 独立于 `PlaybackUseCase`

新增 `ResolvePlaybackTargetUseCase`（`shared/data`），依赖 `MediaRepository`，签名 `suspend fun resolve(ref: MediaRef): DomainResult<MediaRef>`——输入 series ref，输出续播 episode ref（电影返回自身）。详情页和未来的"继续观看"列表共用此逻辑。

2026-06-26 修订：`DetailsRoute` 允许接收可选 `playbackTargetRef`。继续观看 episode 使用 series ref 打开同一个 Details 页面，同时传入 episode ref 作为目标集；详情页优先使用该目标集来选择季、播放按钮进度和轨道预览。用户在详情页选择音轨 / 字幕 / 版本时，持久化 key 使用当前 `playbackTargetRef`，保证点播放时 `PlaybackUseCase.prepare(episodeRef)` 读取到同一集的选轨。

**Why:** 续播目标判定依赖 `MediaDetail.episodes` 的 `watchedState` + `lastPlayedDate`（来自 `MediaRepository.details`）。`PlaybackUseCase` 当前不依赖 `MediaRepository`，把目标解析塞进去会让它新增 `MediaRepository` 依赖，职责膨胀。独立 use case 让"给定 series 算续播集"这条规则有单一归属，避免详情页和未来"继续观看"重复实现。

**Rejected alternative:** 逻辑放 `DetailsStateHolder`（划法 A），等"继续观看"出现时再上提。被否决因为用户已明确"继续观看"也要用此逻辑，说明已有第二个调用方预期，现在不上提等于 knowingly 制造未来重复。

## 明暗 Logo 选择（hero 标题区）

hero 底部标题区优先用剧集 Logo 图替代文字标题。Emby 提供 `Logo`（深色透明底）与 `LogoLightColor`（浅色）两种类型，分别映射到 `MediaImageKind.Logo` 与 `MediaImageKind.LogoLight`。渲染时对 hero 渐变遮罩底色（`colorScheme.background`）做 `Color.luminance()` 判定：暗底（< 0.5）选浅色 Logo，亮底选深色 Logo；缺失则回退到另一种 Logo，两者皆无再回退到文字标题。尺寸用 `heightIn(min=56dp, max=heroHeight*0.22).widthIn(max=maxWidth*0.62) + ContentScale.Fit` 自适应，不再固定 320x96。

**Why:** 固定 `widthIn(max=320).height(96)` 会把宽幅 Logo 裁窄后再被 Fit 压矮，显示过小。明暗判定挂在 `colorScheme.background` 上天然随主题走，未来加亮色主题自动翻转，无需额外条件分支。

**Rejected alternative:** 始终用单一 `Logo` 图、靠阴影/发光保证可读。被否决因为 Emby 已提供现成的浅色 Logo，按亮度直接选比叠加视觉特效更简单可靠。

## 版本选择器语义（Source 级，非 video track）

详情页操作行的"版本"选择器列出 `PlayerMedia.sources`（Emby MediaSource 级），不是某个 source 内部的 video track。选中结果存到 `UserTrackSelection.preferredSourceId`，经已有的 `PlaybackPreference.preferredSourceId` 链路被 resolver 消费（resolver 把匹配 source 排到首位）。选项主文本取该 source 首条视频流的 `title`，回退 `displayName`、再回退 source id；副行按分辨率 → 容器 → BitRate → Codec → VideoRange 顺序拼接有值标签。

**Why:** 同一 item 的多个 MediaSource（不同清晰度/容器版本）才是用户真正要切的"版本"。原"视频轨选择器"被 `tracks.video.size > 1` 门控，单 source 多视频轨极罕见，实际永不显示。改门控为 `sources.size > 1` 让多版本 item 能选版本。`preferredSourceId` 复用既有 resolver 链路，无需新增解析路径。

**Rejected alternative:** 保留 source 内 video track 选择。被否决因为 Emby 单 source 通常只有一条视频流，该选择器没有实际选项，是无效 UI。

## 详情演职人员映射

`MediaDetail` 新增通用 `credits: List<MediaCredit>`，承载详情页演职人员。`MediaCredit` 只表达跨 datasource 可复用的 `name`、`role`、`category` 与可选 `image`，不暴露 Emby `People` DTO。Emby datasource 通过 `GET /Users/{UserId}/Items?Ids=...&Fields=Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,People&EnableUserData=true` 获取单条详情，按 `People[].Name / Role / Type / PrimaryImageTag` 映射到 `MediaCredit`。详情页在“季”卡片行下方渲染一行演职人员卡片；电影没有“季”时仍在同一详情信息流中展示。

**Why:** 用户需要在媒体详情页直接看到演职人员，且 feature 层不能依赖 Emby DTO 或写 datasource-specific 判断。把人物信息放进 `MediaDetail` 可复用现有详情读取链路，也让 fake 数据与真实 Emby 数据保持同一 UI surface。

**Rejected alternative:** Details UI 直接从 datasource 拉取 People。被否决，因为这会让 feature 绕过 `MediaRepository.details`，并把 Emby 字段语义泄漏到 UI 层。

**Protocol note:** `docs/protocols/01-emby.md` 已记录 SDK 4.9.5.0 的 direct detail 方法不暴露 `Fields` query；因此本实现不把 `Fields=People` 猜测性挂到 `/Users/{UserId}/Items/{Id}`，而是使用已记录的 `Items?Ids=...&Fields=...` 路径。

## 应用展示语言占位与演职人员标签

`shared/domain/settings` 新增 `AppDisplayLanguage` 与 `AppLanguageSettings`。当前应用展示语言锁定为 `SimplifiedChinese (zh-Hans)`；Settings 页面展示常见应用语言选项，但选项禁用、点击不改变状态、不写入 `SettingsStore`。详情页演职人员 `category` 标签通过当前应用展示语言格式化：简体中文下把 `Actor / Director / Writer / Producer / GuestStar` 显示为 `演员 / 导演 / 编剧 / 制片 / 客串`，未知 category 保留原值以暴露真实数据。

**Why:** 用户要求演职人员内容信息按应用展示语言显示，同时要求设置中预留应用语言设置、当前点击无效并锁定简体中文。把语言枚举放在 domain，可让 Settings 与 Details 使用同一个当前语言来源；暂不接入持久化可避免伪造一个可切换但实际未生效的设置。

**Rejected alternative:** 继续在 Details 内硬编码中文演职人员标签。被否决，因为这会让“应用展示语言”无法成为后续解锁语言切换时的单一入口。


- `video-player-api` 公共契约变更：`PlayerEvent.TracksChanged` 增加字段。所有 backend（mpv / fake）需同步实现 `origin` 与 `containsUnmappedTracks`。
- `PlayerPlaybackEventBridge` 构造函数增加 `media: PlayerMedia` 参数（回写时不再需要反查——因为 `TracksChanged.selected` 已是 datasource id，直接写即可）。
- `MpvMediaLoader` / `MpvMediaPlayer` / `MpvEventAdapter` 内部增加 `ordinalToOriginalId` map 的保留与传递。
- `shared/data` 新增 `ResolvePlaybackTargetUseCase` 与 `RealResolvePlaybackTargetUseCase`。
- `PlaybackUseCase` 新增 `resolvePlayback(ref)` 方法（不开会话）。
- `DetailsStateHolder` 新增 `ResolvePlaybackTargetUseCase`、`PlaybackUseCase`、`TrackSelectionRepository` 依赖。
