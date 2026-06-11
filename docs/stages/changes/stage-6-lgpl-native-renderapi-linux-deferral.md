# Stage 6 变更提案：原生构件、Windows window-id 路径及 Linux 推迟

## 阶段变更提案

### 问题背景（Problem）

Stage 6 要求在生产环境后端能够真实宣告 Emby 播放能力之前，必须确定原生 libmpv 构件（Artifacts）的选择以及平台表面绑定（Surface Binding）的决策。

当前已验证的要求如下：

* **Windows 构建版本**：使用 `zhongfly/mpv-winbuild`。
* **Windows 渲染方式**：使用 `--wid` 子窗口（Child Window）。
* **Android 构建版本**：使用 `jarnedemeulemeester/libmpv-android v1.0.0`。
* **Android 渲染方式**：使用 Java `Surface` `--wid`，并使用 `vo=gpu-next`。
* **Android 旧 media-kit 结论**：`default-*` 缺失 PGS decoder；`full-*` 可渲染 PGS，但 mpv 0.36 构建不提供 `vo=gpu-next`。
* **Linux 支持状态**：在 Stage 6 中不提供且不进行测试。
* **Emby 字幕矩阵格式**：必须由 libmpv 进行原生渲染，不允许通过服务端字幕转码（Transcode）或烧录（Burn-in）来实现。

### 为什么重要（Why It Matters）

原生构件的选择和表面绑定直接影响到 `video-player-backend-mpv`、`PlayerSurface` 契约、Emby `DeviceProfile` 的生成、原生打包以及 Stage 6 的验证门禁。

media-kit `full-*` 变体解决了 PGS 字幕，但不满足 Android `gpu-next` 目标。`jarnedemeulemeester/libmpv-android v1.0.0` 同时提供 mpv 0.41、libplacebo、`vo=gpu-next` 与 PGS 字幕解码，是本次 Android native spike 的当前有效结论。

### 备选方案（Options）

1. 保持旧版 Windows/Linux render API 计划。
2. 使用 Windows `--wid`、Android media-kit `full-*`，将 Linux 排除在 Stage 6 之外。
3. **（采用）** 使用 Windows `--wid`、Android `jarnedemeulemeester/libmpv-android v1.0.0` + `gpu-next`，将 Linux 排除在 Stage 6 之外，并要求 libmpv 进行原生字幕渲染。
4. 将 Windows 和 Android 拆分为独立的播放器后端。
5. 针对 Android 默认 libmpv 无法解码的字幕格式，要求 Emby 进行字幕转码或烧录。

### 最终决策（Decision）

采用方案 3。

Stage 6.4+ 将在 `video-player-backend-mpv` 中记录原生配置文件的决策：

* **Windows**: `zhongfly/mpv-winbuild` + `MpvDesktopRenderBinding.WindowId`。
* **Android**: `jarnedemeulemeester/libmpv-android v1.0.0` + `MpvNativeArtifact.JarnedemeulemeesterLibmpvAndroidGpuNext`。
* **Linux**: 在 Stage 6 中无运行时，亦无实际播放测试。

mpv 播放配置文件必须包含对以下格式的原生字幕渲染能力：SRT、WebVTT、ASS、SSA、PGS、VobSub、DVD Sub 以及 DVB Sub。生产环境的 `DeviceProfile` 生成逻辑绝不能针对这些格式请求 `Encode`（转码）。

`jarnedemeulemeester/libmpv-android v1.0.0` 的 FFmpeg 构建启用了 GPL/version3。发布阶段必须处理该 license gate；如需 LGPL-only 发布，需要自建等价 Android libmpv 产物并重新验证。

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
* [ ] **Stage 6.5+**: Android 原生绑定切换到 `jarnedemeulemeester/libmpv-android v1.0.0` 或等价自建 `gpu-next` 产物
* [ ] **Stage 6.5+**: 处理 Android GPL/version3 license gate；如需 LGPL-only，补自建产物验证
* [ ] **Stage 6.5+**: 实现 Windows `--wid` 原生绑定
* [ ] **后续阶段**: 决定并验证 Linux 原生运行时的来源、表面绑定及打包方案
