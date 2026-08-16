# ADR 0047: MediaMP 0.3.0 升级——playback-state v2 迁移与 Windows 能力申报放宽

- 状态: 已接受
- 日期: 2026-08-10
- 相关: ADR-0014（mpv 作为默认后端）、ADR-0015（后端能力 → Emby DeviceProfile 边界）、ADR-0023（datasource id 纪律）、ADR-0029（原地换集）、`docs/stages/changes/stage-6-windows-mediamp-backend-coexistence.md`、`docs/mediamp-mpv/research-report-windows-codec-container-capability.md`

## 背景

MediaMP 于 2026-08-09 发布 0.3.0（Maven Central `org.openani.mediamp:*`）。Yanamix 的 Windows MediaMP 后端此前固定在 0.2.0。跟进 0.3.0 时发现这不是常规版本号提升，而是同时带来两项互相独立的破坏性变化。

### 1. 播放状态模型重构（上游称 playback-state v2）

上游规范 `docs/playback-state-v2.md` 为 normative 文档，明确「与 KDoc 冲突时以本文为准」。相对 0.2.0：

- 单枚举 `PlaybackState` 整体 `@Deprecated`，由三正交轴的原子快照取代：
  `PlayerState(mediaStatus, playWhenReady, isBuffering)`，其中 `MediaStatus` 为 sealed（Idle / Opening / Ready / Ended / Error / Released）。v1 的序数比较契约被显式撤销。
- 新增 `events: SharedFlow<PlaybackEvent>`（MediaEnded / ErrorOccurred / SeekCompleted / ExternalPlayWhenReadyChanged），replay=0。理由：`state` 是 conflated StateFlow，会丢边沿；推进会话的反应（自动下一集）必须消费 events。
- `setMediaData(data, playWhenReady, startPositionMillis)` 改为 **eager open**：调用内完成 `loadfile` 并挂起到 file-loaded，起播位置与播放意图随 open 原生下发；打开失败在调用内抛 `PlaybackException`。v1 的「setMediaData 只登记、resume 才 loadfile」被明确废除。
- `resume()` → `play()`；`mediaData: Flow` → `StateFlow`；`MediaProperties.durationMillis: Long` → `Long?`。
- **命令线程约束由约定改为强制**：`play/pause/stopPlayback/seekTo/skip` 与 `PlaybackSpeed.set` 必须在 `mainDispatcher` 线程调用，违反抛 `IllegalStateException`（v1 的未强制 `@UiThread` 变为真实校验）。
- `Buffering.isBuffering` 废弃并转发到 `state` 的 isBuffering 轴。

Yanamix 适配器 `DesktopMediampMediaPlayer` 原本正是围绕 v1 的这些缺口构建的：`desiredPlaying` + `resumeFromReadyLocked` 手工实现「装载后续播」、手写 mpv `start` 选项注入起播位置、`stopRequested` 标志区分 Stopped/Completed、以 16ms 轮询 mpv `seeking` 属性合成 seek 完成信号。这些机制在 v2 中都有了一等公民替代。

关键风险在于：由于上游保留了 v1 的 deprecated API，**仅升级版本号可以编译通过，但语义已经改变**（例如 `stopPlayback()` 现在派生 `CREATED` 而非 `FINISHED`，会静默破坏 `stopRequested` 的 Stopped/Completed 判定）。因此不存在「只升版本、不动适配器」的安全选项。

### 2. 官方 runtime 解码白名单大幅放宽

`docs/mediamp-mpv/research-report-windows-codec-container-capability.md` 记录的根因是：MediaMP 官方 FFmpeg 构建以 `--disable-everything` 起点做白名单裁剪，0.2.0 无 ac3/eac3/dts 等解码器，真机实测 eac3 direct play 失败（`Failed to initialize a decoder for codec 'eac3'`）并无声。该报告给出的硬性次序约束是：**先扩充 runtime → 验证真实 decoder/demuxer → 再放宽能力申报 → 最后验证 Emby 协商**；能力先于 runtime 放宽会导致能力误报、direct play 后静默播放失败。

0.3.0 的 runtime 已升级到 FFmpeg 8（avcodec-62）并启用了 ac3 / eac3 / dca(DTS) / truehd / vorbis / alac / mpeg2video / vc1，以及 avi / asf / rm demuxer 与 libdav1d。**flv demuxer 仍未启用。**

## 决策

### 决策一：适配器完整迁移到 state-v2，不保留 v1 兼容层

`DesktopMediampMediaPlayer` 改为消费 `state` + `events`，并删除全部为绕开 v1 缺口而存在的自研机制：

| 移除的 v1 机制 | v2 替代 |
|---|---|
| 手写 mpv `start` 选项注入起播位置 | `setMediaData(startPositionMillis = ...)` |
| `resumeFromReadyLocked`（load 后补 resume） | `setMediaData(playWhenReady = ...)` |
| `stopRequested` 标志区分 Stopped / Completed | `stopPlayback()` → Idle；EOF → `MediaStatus.Ended` + `PlaybackEvent.MediaEnded` |
| 16ms 轮询 mpv `seeking` 合成 seek 完成 | `PlaybackEvent.SeekCompleted` |
| `loadfileIssuedEpoch` / `seekMonitorToken` 世代门控 | 由 MediaMP 的 session/seek 世代机制承担；适配器只保留 `loadInProgress` 装载窗口标志 |
| 订阅 `Buffering.isBuffering` feature | `state.isBuffering` 轴 |

线程约束由适配器统一承接：新增 `onMachineThread { }`，把宿主发来的命令切到 `mediamp.mainDispatcher`。**宿主（PlayerRoute / VideoPlayerUi / 弹幕）无需感知该约束**，Yanamix `MediaPlayer` 接口全部为 suspend 方法，这一适配不外泄。

`Idle→Idle` 的直译在装载窗口内被 `loadInProgress` 屏蔽：v2 的换集会先经 Idle 再进 Opening，直译会让 UI 在换集瞬间闪一次「未装载」。

### 决策二：本次一并放宽 Windows 能力申报，并以 runtime 实测为唯一口径

`mediampWindowsCapabilities()` 新增申报：

- 音频：`Ac3`、`Eac3`、`Dts`、`TrueHd`、`Vorbis`、`Alac`
- 视频：`Mpeg2`、`Vc1`
- 容器：`Avi`、`Asf`

`Flv` **不申报**（runtime 未启用该 demuxer）。RM/RMVB 虽已被 runtime 支持，但 Yanamix 的 `PlayerMediaContainer` 无对应枚举项，本次不新增枚举、不申报——避免为一个边缘容器改动 `video-player-api` / `datasource-api` 两个公共枚举及其穷尽 `when` 映射。

满足研究报告的次序约束的方式是新增 `MediampRuntimeDecoderMatrixTest`：它构造真实播放器，读取 mpv 的 `decoder-list` / `demuxer-lavf-list`（即当前进程真实加载的 libavcodec/libavformat 提供的清单），逐项断言每个新增申报的解码器/容器确实存在，并反向断言 `flv` 确实不存在。**能力申报与 runtime 实际能力的一致性因此由自动化测试守住，而不是靠文档同步。**

口径来源同样固定：以已发布制品为准，而非本地 mediamp 源码树（后者为 `0.3.1-dev`，领先于已发布版本）。`avcodec-*.dll` 内嵌完整的 FFmpeg configure 命令行，可直接读出。

## 否决的替代方案

- **只升版本号、保留 v1 deprecated API**：可编译，但 `stopPlayback` 的派生语义已从 FINISHED 变为 CREATED，会静默破坏 Stopped/Completed 判定；且自研的 seek 轮询与 start 选项注入会与 v2 的原生机制重叠。属于把破坏性变更藏进「能编译」的假象里。
- **暂不放宽能力申报，留待后续改动**：会让新 runtime 的解码能力白白闲置，Emby 继续对 AC-3/E-AC-3/DTS 转码；且研究报告的次序约束已经满足，没有推迟的技术理由。
- **同时新增 `Rm` 容器枚举**：需改动 `PlayerPlaybackProfile`、`DatasourcePlaybackProfile` 两个公共枚举与两处穷尽 `when`，收益仅覆盖边缘容器，与本次升级主线无关。记入 follow-up。
- **让宿主自己保证在主调度器线程调用命令**：会把上游的线程约束泄漏到 `video-player-api` 的后端中性契约上，违反 `docs/01-initial-project-structure.md` 的后端边界条款（MediaMP 细节不得上浮）。

## 后果

- MediaMP import 仍然只存在于 `video-player-backend-mediamp`，后端边界未变；`video-player-api` / `video-player-ui` / `feature/player` 零改动。
- Emby 协商结果会变化：原本对 AC-3 / E-AC-3 / DTS / TrueHD / MPEG-2 / VC-1 与 AVI / ASF 触发的服务端转码，现在应改为 direct play。这是本次升级的主要用户可感收益，同时也是最需要真机验证的行为变化。
- `docs/mediamp-mpv/research-report-windows-codec-container-capability.md` 的核心结论（§2、§3.1、§3.2 与自构建 runtime 方案 §5.3/§5.4）随之失效，需标记为已废弃；其 §3.3（能力放宽的次序约束）与 §7（验收矩阵）继续有效。
- 测试环境必须显式传入独占单线程调度器作为状态机线程：无窗口进程中 AWT 会在事件队列空闲时终止 EventDispatchThread 并在下次派发时新建，线程身份改变会让 MediaMP 的线程校验失败。这是 MediaMP 明确支持的构造参数覆盖（spec §4「Constructor-overridable（headless/tests）」），生产路径仍用默认 `Dispatchers.Main`。

## 验证

- `:shared:video-player:video-player-backend-mediamp:allTests` 17/17 通过（`--rerun-tasks`），其中 7 项针对真实 native runtime：
  - `WindowsMediampPlaybackLoopTest`：lavfi 合成源驱动 load → play → FirstFrameRendered → pause → seek(SeekCompleted 经 events 到达) → play → stop 全回路；以及原地换集后按延续的播放意图自动续播。
  - `MediampRuntimeDecoderMatrixTest`：新增申报的 8 个解码器与 2 个容器在真实加载的 libmpv 中全部存在，`flv` 确实不存在。
  - `WindowsMediampSmokeTest`：PGS 字幕 profile、创建/绑定/释放生命周期、释放后操作显式失败。
- `:datasource:emby:allTests` 通过（能力 → DeviceProfile 映射链未回归）。
- 适配器编译零 deprecation 警告——迁移是真实的，不是 `@Suppress` 掩盖。
- **真机验证（2026-08-10）：E-AC-3 音轨已能正常播放。** 这是 0.2.0 时代能力缺口最具代表性的一项
  （彼时 direct play 会「Failed to initialize a decoder for codec 'eac3'」无声，只能靠如实申报窄能力
  让服务端转码规避），其解除直接证实了本 ADR 的前提——0.3.0 runtime 确实补齐了解码器，且放宽后的
  能力申报在真实 Emby 协商链路上成立。
- 待真机验收（见 `docs/stage-follow-ups.md`）：其余新增申报编码（AC-3 / DTS / TrueHD / Vorbis /
  ALAC / MPEG-2 / VC-1 / AVI / ASF）逐项确认 direct play 且音画正常，FLV 确认仍走转码；以及原有的
  长测 / 换集 / 全屏 / resize 项目。
