## ADR 0004:播放器抽象——Yanamix 自有播放器接口,不直接围绕 MediampPlayer 组织业务

- 状态:已接受
- 日期:2026-05-21(按实际决策日调整)
- 相关:ADR 0005、ADR 0014、`docs/01-initial-project-structure.md`

### 更新记录

2026-06-09：本 ADR 的核心结论“Yanamix 自有播放器抽象、不向上暴露具体后端类型”仍然有效。原文中以 MediaMP 作为阶段六默认真实后端的表述已被 ADR-0014 替代，当前阶段六默认真实后端为 `video-player-backend-mpv`。

### 背景

Yanamix 需要在 Windows/Linux/Android(手机/平板/TV)上播放来自 Emby 的视频,后续还要扩展 Jellyfin、WebDAV 等媒体源。播放器结构借鉴了 Animeko 的集中式播放器模块思路,而 Animeko 使用 open-ani/mediamp(下称 MediaMP)。

最直接的做法是让 feature、playback、UI 直接把 MediaMP 的 `MediampPlayer` 等类型当作公共契约。但这有两个问题:一是上层全部绑死单一后端,未来要换或加播放器后端(mpv、VLC、Media3 等)就得改动 feature 与 playback;二是 MediaMP 的 API/ABI 目前尚未稳定,其破坏性变更会直接穿透到业务层。

### 决策

Yanamix 定义自己的稳定播放器抽象,集中在 `shared/video-player/video-player-api`:`MediaPlayer`、`PlayerMedia`、`PlayerState`、`PlayerEvent`、`PlayerCommand`、`PlayerCapabilities`、`PlayerSurface`、`PlayerError` 等。

- 所有 feature、playback、UI 只依赖 `video-player-api`,不依赖任何具体后端。
- 具体后端(MediaMP、mpv、vlc、media3 等)实现 `MediaPlayer` 接口,各自放在 `video-player-backend-*` 模块,通过 DI 注入。
- `video-player-api` 必须独立设计,**不**向任何具体后端类型做 typealias 或 inline 继承。
- 播放 URL 解析、播放会话、进度上报、resume/watched 同步不属于播放器后端,拆入 `shared/playback`。

### 否决的替代方案

1. **直接以**  **`MediampPlayer`**  **为公共契约**:上层绑死 MediaMP,换后端成本高,且 MediaMP 不稳定的破坏性变更会直接冲击 feature/playback。否决。
2. **用 typealias 把 MediaMP 类型别名成 Yanamix 类型**:typealias 不构成真正的边界,上游类型变更仍会穿透;01 已明确禁止。否决。
3. **每平台直接用原生播放器并各自暴露**(如 Android 用 Media3、desktop 另选播放器):缺少统一抽象,feature 层被迫写平台分支,违反"UI 不按平台拆"。否决,但保留为后续可平行加入的 backend,并可指定生效平台并提供切换功能。

### 后果

正面:

- feature/playback/UI 与具体后端解耦;新增后端只需在 `video-player-backend-<name>` 实现 `MediaPlayer` 并替换 DI 工厂,上层不动。
- 具体播放器后端的不稳定性被隔离在对应 `video-player-backend-*` 模块内。
- 可用 `video-player-backend-fake` 做测试与 Compose Preview,不依赖真实后端。

负面/成本:

- 需要自行设计并维护一套播放器接口,以及在每个后端做"后端能力 → `PlayerCapabilities`"的映射适配层。
- 接口若脱离真实后端能力闭门设计可能需要迭代;因此阶段 1 只定最小接口,真实能力细节(编码/容器/surface 绑定)推迟到阶段 6 接入真实后端后再补。当前阶段六真实后端见 ADR-0014。
