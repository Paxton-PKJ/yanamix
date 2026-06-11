# Stage 6 变更提案：LGPL 原生构件、Windows window-id 路径及 Linux 推迟

## 阶段变更提案

### 被取代注记（Superseded Note）

本文件中 2026-06-10 的决定选择了一套适用于 Windows/Linux 的桌面渲染 API 方向。该决定现已被 **2026-06-11 Stage 6.1 重新验证** 的结论所取代：Windows 必须使用 `--wid`，Android 必须使用 media-kit 的 `full-*` 变体，而 Linux 在 Stage 6 中暂不提供且不进行测试。

### 问题背景（Problem）

Stage 6 要求在生产环境后端能够真实宣告 Emby 播放能力之前，必须确定原生 libmpv 构件（Artifacts）的选择以及平台表面绑定（Surface Binding）的决策。

当前已验证的要求如下：

* **libmpv 构件兼容性**：必须使用符合 LGPL 规范的原生构件。
* **Windows 构建版本**：使用 `zhongfly/mpv-winbuild`。
* **Windows 渲染方式**：使用 `--wid` 子窗口（Child Window）。
* **Android 构建版本**：使用 `media-kit/libmpv-android-video-build`。
* **Android 变体选择**：必须使用 `full-*` 变体，因为 `default-*` 变体无法解码内嵌的 PGS 字幕。
* **Linux 支持状态**：在 Stage 6 中不提供且不进行测试。
* **Emby 字幕矩阵格式**：必须由 libmpv 进行原生渲染，不允许通过服务端字幕转码（Transcode）或烧录（Burn-in）来实现。

### 为什么重要（Why It Matters）

原生构件的选择和表面绑定直接影响到 `video-player-backend-mpv`、`PlayerSurface` 契约、Emby `DeviceProfile` 的生成、原生打包以及 Stage 6 的验证门禁（Validation Gates）。

如果继续沿用旧的渲染 API 假设，生产环境后端将会暴露错误的桌面表面能力（Desktop Surface Capability）。如果 Android 保持使用 media-kit 的默认（Default）构件，即使视频渲染正常，Emby 的 PGS 字幕也将无法显示。如果 `DeviceProfile` 请求字幕“编码（Encode）”，服务端可能会通过烧录/转码来掩盖原生的字幕问题，而这在规则中是明确禁止的。

### 备选方案（Options）

1. 保持 2026-06-10 针对 Windows/Linux 制定的旧版渲染 API 计划。
2. **（采用）** 使用 Windows `--wid`、Android media-kit `full-*`，将 Linux 排除在 Stage 6 之外，并要求 libmpv 进行原生字幕渲染。
3. 将 Windows 和 Android 拆分为独立的播放器后端。
4. 针对 Android 默认 libmpv 无法解码的字幕格式，要求 Emby 进行字幕转码或烧录。

### 最终决策（Decision）

**采用方案 2。**

Stage 6.4+ 将在 `video-player-backend-mpv` 中记录原生配置文件的决策：

* **Windows**: `zhongfly/mpv-winbuild` + `MpvDesktopRenderBinding.WindowId`。
* **Android**: `media-kit/libmpv-android-video-build` + `MpvNativeArtifact.MediaKitLibmpvAndroidVideoBuildLgplFull`。
* **Linux**: 在 Stage 6 中无运行时，亦无实际播放测试。

mpv 播放配置文件（Playback Profile）必须包含对以下格式的原生字幕渲染能力：SRT、WebVTT、ASS、SSA、PGS、VobSub、DVD Sub 以及 DVB Sub。生产环境的 `DeviceProfile` 生成逻辑绝不能针对这些格式请求 `Encode`（转码）。

### 影响范围（Impact）

#### 受影响的文档：

* `docs/02-development-order.md`
* `docs/stages/stage-6-mpv-player-backend-plan.md`
* `docs/adr/0017-stage-6-contract-modeling-after-windows-spike.md`
* `docs/adr/0018-stage-6-lgpl-native-artifacts-and-renderapi.md`
* `docs/spikes/stage-6.1-libmpv-native-render-validation.md`
* `docs/stage-follow-ups.md`
* `docs/architecture/02-emby-player-capabilities.md`

#### 受影响的模块：

* `shared/video-player/video-player-api`
* `shared/video-player/video-player-ui`
* `shared/video-player/video-player-backend-mpv`
* `shared/playback/playback-testing`
* `shared:data`
* `datasource:emby`

#### 保持不变的边界：

* `video-player-api` 不会暴露 mpv 的原生句柄（Native Handles）、mpv 命令、属性或事件 ID。
* `feature/player`、`video-player-ui`、`shared:data` 不依赖 `backend-mpv`。
* Linux 仍然是长期目标平台，但不作为 Stage 6 的原生运行时或验证目标。

### 后续任务（Follow-up Tasks）

* [x] 更新阶段计划 (Stage Plan)
* [x] 更新开发顺序 (Development Order)
* [x] 更新 ADR-0017 和 ADR-0018
* [x] 更新 Stage 6.1 技术调研报告 (Spike Report)
* [x] 更新阶段后续跟进事项 (Stage Follow-ups)
* [x] 更新 mpv 运行时配置文件及表面能力测试 (Runtime Profile & Surface Capability Tests)
* [ ] **Stage 6.5+**: 针对所有支持的 ABI，使用 media-kit `full` 构件实现 Android 原生绑定
* [ ] **Stage 6.5+**: 实现 Windows `--wid` 原生绑定
* [ ] **后续阶段**: 决定并验证 Linux 原生运行时的来源、表面绑定及打包方案