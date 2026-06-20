# 媒体详情页四项改进

## Context

Stage-8 详情页布局重构（v1.41）已落地 hero 叠加、轨道选择持久化、续播目标解析。当前页面仍有四个体验缺陷需要修复：

1. **Logo 显示**：hero 底部的剧集 Logo 用固定 `widthIn(max=320.dp).height(96.dp)`，宽幅 Logo 被裁到 320px 后高度被 `ContentScale.Fit` 压得很矮，有的剧集 Logo 显示过小；且未利用 Emby 的明/暗 Logo 区分（Emby 提供 `Logo`、`LogoLight`、`LogoLightColor` 三种图片类型）。
2. **播放按钮进度**：进度填充 Box 被画在不透明的 Material `Button` **背后**，永远不可见（进度"无效"）；进度填充用 `RoundedCornerShape(8dp)` 而 Button 是胶囊形 → 出现"半圆按钮 + 圆角矩形按钮叠加"的视觉 bug。
3. **没有视轨（实为版本选择器）**：当前"视频轨选择器"被 `tracks.video.size > 1` 门控永远不显示。实际需求是一个 **Source（版本）选择器**，以视频流元数据作为显示内容。
4. **简介位置**：简介当前渲染在最底部、"季"之下，且无行数限制。需移到操作行下方、剧集上方，点击弹出全文。

---

## 1. Logo：尺寸自适应 + 明暗自动选择

### 决策

- **明暗选择机制**：对 hero 渐变遮罩底色做 `Color.luminance()` 判定。暗底色→选浅色 Logo，亮底色→选深色 Logo。遮罩底色来自 `colorScheme.background`，天然随主题走，未来加亮色主题时自动翻转，无需额外逻辑。
- **三档回退**：
  1. 有浅色 Logo（`LogoLightColor`/`LogoLight`）+ 普通 Logo → 按亮度选
  2. 只有普通 Logo → 使用它，加阴影/发光（`shadow` elevation 或 `drawBehind` glow）保证在暗背景上可读
  3. 无 Logo → 回退到文字标题 + text shadow
- **尺寸自适应**：高度随 hero（`heroHeight * 0.22`），宽度随屏宽（`maxWidth * 0.62`），`ContentScale.Fit` 保持宽高比。最小高度 `56.dp` 保底。

### 实现

#### 1a. 领域模型
- [MediaImage.kt](shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/media/MediaImage.kt)：`MediaImageKind` 枚举新增 `LogoLight`。

#### 1b. Emby 映射
- [EmbyMediaMapper.kt:167](datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/mapper/EmbyMediaMapper.kt#L167) `toMediaImages`：在现有 `imageFor("Logo", Logo, …)` 之后新增 `imageFor("LogoLightColor", LogoLight, …)`。沿用现有 `imageFor` 工具，`ImageTags` 已在所有 `Fields` 查询里请求，无需改查询。

#### 1c. hero 渲染
- [DetailsScreen.kt](shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt) `DetailsHeroBackdrop`：
  - Logo URL 选择：`val overlayColor = colorScheme.background; val useLightLogo = overlayColor.luminance() < 0.5; val logoUrl = if (useLightLogo) lightLogoUrl ?: logoUrl else logoUrl ?: lightLogoUrl`
  - 尺寸约束：`heightIn(min = 56.dp, max = heroHeight * 0.22f).widthIn(max = maxWidth * 0.62f)` + `ContentScale.Fit`
  - 只有 Logo 时加 `Modifier.shadow(elevation = 4.dp, shape = RectangleShape)` 或等效 glow
  - 无 Logo 时 `Text(title)` + `shadow` style

---

## 2. 播放按钮：进度可见 + 消除形状叠加

### 决策

- 进度语义 = 续播目标集（PlaybackTarget episode）的观看进度，数据链路不变
- 弃用 `YanamixButton`，就地自绘单一胶囊容器，不抽公共组件

### 实现

- [DetailsScreen.kt:359-381](shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt#L359-L381) `PlayButton` 重写：
  - 外层 `Box`：`height(buttonMinHeight)`、`clip(RoundedCornerShape(percent = 50))`、底色 `primary`、`clickable(enabled)`
  - 进度层：`progressFraction` 非 null 时，内嵌 `Box.fillMaxHeight().fillMaxWidth(fraction)`，对齐 `Alignment.CenterStart`，色 `primaryContainer`，**与外层共享胶囊裁剪**
  - 文本层：居中 `Text(button.text)`，色 `onPrimary`
  - `enabled=false` 时 `alpha(0.38f)` + 禁用点击

---

## 3. 版本选择器（原"视轨"）

### 决策

- **语义重定义**：这是一个 **Source 选择器**（Emby MediaSource 级），不是 source 内部的 video track 选择。UI 标签改为"版本"。
- **选择生效时机**：详情页选、播放时生效。选中结果存到 `UserTrackSelection.preferredSourceId`，resolver 通过已有的 `PlaybackPreference.preferredSourceId` 链路消费。
- **显示内容**：
  - 选项主文本：视频流的 `title` 字段，无 title 时用 `displayTitle`
  - 选项副行（标签 chip 样式）：分辨率 → 容器格式 → BitRate → Codec → VideoRange，有值才显示，按固定顺序横向排列
  - 收起态：显示当前选中 source 的 title，下方固定高度单行横向标签栏（不换行）

### 实现

#### 3a. 数据层扩展
- [EmbyPlaybackDtos.kt:52-68](datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/dto/EmbyPlaybackDtos.kt#L52-L68) `EmbyMediaStreamDto`：新增 `@SerialName("VideoRange") val videoRange: String? = null`
- [DatasourcePlayback.kt:38-45](datasource/datasource-api/src/commonMain/kotlin/me/paxton/yanamix/datasource/api/DatasourcePlayback.kt#L38-L45) `DatasourceVideoTrack`：新增 `val title: String? = null`、`val bitRate: Int? = null`、`val videoRange: String? = null`
- [EmbyPlaybackMapper.kt:88-98](datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/mapper/EmbyPlaybackMapper.kt#L88-L98) `toVideoTrack()`：映射 `title = title`、`bitRate = bitRate`、`videoRange = videoRange`、`displayName = displayTitle`
- [PlayerVideoTrack](shared/video-player/video-player-api/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/api/) 相应新增字段透传

#### 3b. 领域/持久化
- [UserTrackSelection.kt](shared/domain/src/commonMain/kotlin/me/paxton/yanamix/domain/playback/UserTrackSelection.kt)：新增 `val preferredSourceId: String? = null`
- [RealTrackSelectionRepository.kt:84-88](shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/playback/RealTrackSelectionRepository.kt#L84-L88) `UserTrackSelectionDto`：新增 `@SerialName("preferredSourceId") val preferredSourceId: String? = null`。向后兼容（默认 null）。
- 调用 resolver 时将 `userSelection.preferredSourceId` 传入 `PlaybackPreference(preferredSourceId = ...)`

#### 3c. UI
- [DetailsScreen.kt](shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt)：
  - 把原"视频轨选择器"（`if (tracks.video.size > 1)`）替换为**版本选择器**：列出 `PlayerMedia.sources`，门控改为 `sources.isNotEmpty()`
  - 每个选项：主文本 = `source.tracks.video.firstOrNull()?.title ?: source.tracks.video.firstOrNull()?.displayName ?: source.id`
  - 副行（标签 chip）：按顺序拼接有值字段（分辨率 `${width}x${height}` / 容器 `source.container` / BitRate / Codec / VideoRange）
  - 收起态固定高度、标签横向单行
  - 选中后 save `preferredSourceId = source.id` 到 `UserTrackSelection`

---

## 4. 简介：上移 + ModalBottomSheet 全文

### 决策

- 位置：操作行下方、剧集上方
- 交互：页面内限制显示行数（约 4 行）+ 限制行宽，点击简介文本弹出 ModalBottomSheet 显示全文

### 实现

- [DetailsScreen.kt](shared/feature/details/src/commonMain/kotlin/me/paxton/yanamix/feature/details/DetailsScreen.kt) `DetailsContent`：
  - 简介块从末尾移到 ActionRow/错误提示之后、剧集区之前
  - `Text(overview, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 600.dp).clickable { showSheet = true })`
  - `var showSheet by remember { mutableStateOf(false) }`
  - `if (showSheet) ModalBottomSheet(onDismissRequest = { showSheet = false }) { Text(overview, modifier = Modifier.padding(24.dp).verticalScroll(rememberScrollState())) }`

---

## 关键文件

| 模块 | 文件 | 改动 |
|------|------|------|
| domain | `MediaImage.kt` | 新增 `LogoLight` |
| domain | `UserTrackSelection.kt` | 新增 `preferredSourceId` |
| datasource-api | `DatasourcePlayback.kt` | `DatasourceVideoTrack` 新增 title/bitRate/videoRange |
| emby | `EmbyPlaybackDtos.kt` | DTO 新增 `videoRange` |
| emby | `EmbyPlaybackMapper.kt` | 映射 title/bitRate/videoRange + LogoLightColor |
| emby | `EmbyMediaMapper.kt` | 映射 LogoLightColor |
| video-player-api | `PlayerVideoTrack.kt` | 透传 title/bitRate/videoRange |
| data | `RealTrackSelectionRepository.kt` | DTO 新增 preferredSourceId |
| feature/details | `DetailsScreen.kt` | 四项 UI 改动主战场 |
| docs | `ADR-0023` / stage-8 plan | 文档同步 |

---

## 文档同步

- ADR-0023 增补"明暗 Logo 选择"与"版本选择器语义（Source 级）"两段决策
- stage-8 plan `Revision History` 增加本次四项修正记录

---

## 验证

- Gradle 测试：`:shared:feature:details:allTests`、`:datasource:emby:desktopTest`、`:shared:domain:allTests`、`:shared:playback:playback-resolver:allTests`
- 补充测试：Emby mapper 测试增加 `LogoLightColor → LogoLight` 断言；playback resolver 测试增加 `preferredSourceId` 排序断言
- 实跑确认：
  - 宽幅 Logo 不再过小、有 LogoLightColor 的剧集用浅色 Logo
  - 播放按钮进度条可见、单一胶囊无叠加
  - 版本选择器出现且显示正确元数据
  - 简介位于操作行与剧集之间、点击弹出 BottomSheet 全文
