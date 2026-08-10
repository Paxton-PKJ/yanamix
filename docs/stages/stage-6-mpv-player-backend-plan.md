# Yanamix 阶段 6：mpv 真实播放器后端开发计划

本文基于 `docs/01-initial-project-structure.md`、`docs/02-development-order.md`、`docs/stages/stage-5-playback-business-plan.md`、`docs/stage-follow-ups.md`、`docs/architecture/02-emby-player-capabilities.md`、`docs/protocols/01-emby.md`、ADR-0004、ADR-0012、ADR-0013、ADR-0014、ADR-0015、ADR-0016、ADR-0017 与 ADR-0018，指导 Yanamix 阶段 6「mpv 真实播放器后端」开发。

> v1.57：Windows 新增 MediaMP Render API 并存后端；本计划原有 mpv 条款继续约束 `video-player-backend-mpv`，MediaMP 的 Windows 主窗口 Compose 画布路径、设置切换和独立验收见 `docs/stages/changes/stage-6-windows-mediamp-backend-coexistence.md` 与 `docs/mediamp-mpv/mediamp-integration.md`。

## 1. 阶段目标

阶段 6 的 mpv 基线目标是构建 `shared/video-player/video-player-backend-mpv`，统一 Android、Windows 两端 mpv 调用接口，并让真实 Emby 播放链路走通；Windows 同时允许使用独立的 `video-player-backend-mediamp` Render API 后端。Linux 当前 Stage 6 暂不提供 native runtime，也不做真实播放测试：

```text
feature/player
  -> shared:data PlaybackUseCase.prepare
  -> MediaDatasource.playback(request with backend playback profile)
  -> datasource/emby PlaybackInfo + DeviceProfile
  -> playback-resolver DatasourcePlayback -> PlayerMedia
  -> video-player-backend-mpv MediaPlayer.load/play
  -> mpv events -> PlayerEvent
  -> PlayerPlaybackEventBridge -> PlaybackUseCase reportStarted/progress/stopped
  -> playback-session -> Emby reporter
```

完成后应满足：

- Android 通过 Yanamix `MediaPlayer` / `MediaPlayerFactory` 创建和控制 mpv 后端；Windows 通过同一公共接口选择 mpv 或 MediaMP；Linux 当前 Stage 6 不提供 runtime、不做真实播放验证。
- `feature/player`、`shared:data`、`shared/playback`、`video-player-ui` 仍只依赖 `video-player-api`，不直接依赖 mpv、libmpv、JNI/JNA、native window 或平台 mpv binding。
- mpv 后端能真实使用 `PlayerMediaSource.uri`、`delivery`、`requiredHttpHeaders`、track 和 selected source 信息。
- Emby PlaybackInfo 请求中的 `DeviceProfile` 来自当前 mpv 后端能力映射，不在 `datasource/emby` 内硬编码默认播放器能力。
- 真实播放器事件能驱动 Stage 5 已建立的 start / progress / stop 上报链路，且 progress 不绕过 ADR-0013 的中央限频。
- 至少覆盖 Emby 播放器能力清单中 MVP/P0 的真实播放路径：HTTP/HTTPS 直连、HLS 转码流、headers、seek、resume、音轨/字幕轨切换、基础字幕、播放/暂停/停止、surface 生命周期、错误显式暴露和转码会话释放。

## 2. 当前基线

阶段 5 已完成：

- `DatasourcePlayback -> PlayerMedia` resolver。
- `PlayerMediaSource.requiredHttpHeaders` 与 `delivery` 契约。
- `PlaybackSessionManager`、Emby reporter、真实 `PlaybackUseCase`、fake player 到 reporter 的事件桥。
- ADR-0013 的 progress 中央限频：periodic progress 默认至少间隔 10 秒，pause checkpoint 可立即上报，stop / completed 不受 progress 限频影响。
- fake player 可以接收真实 Emby item 准备出的 `PlayerMedia`。

阶段 6 开始前的缺口：

- `settings.gradle.kts` 尚未 include `:shared:video-player:video-player-backend-mpv`。
- 当前 `MediaDatasource.playback(session, ref)` 没有 `DeviceProfile` / 播放器能力 profile 入参。
- 当前 `PlayerCapabilities` 主要是命令/UI 级布尔能力，不足以完整表达 Emby DeviceProfile 所需的容器、编码、协议、字幕、headers、HLS、硬解等能力。
- 当前 `PlayerSurface` 只是 marker interface，无法独立承载 Android / desktop 的真实渲染 surface 句柄。
- 当前 `PlayerEvent` 没有独立 seek 事件；Stage 6 不能把所有 position jump 猜成 seek，需要基于 mpv 明确事件或公共契约增量处理。
- libmpv 原生接入 spike 已验证 Android `Paxton-PKJ/libmpv` 自构建 LGPL `gpu-next` 路径与 Windows `--wid` 路径；生产 native binding、Android ABI 全量分发、事件线程和 packaging 审计仍是 Stage 6 风险。
- HLS/transcode seek 不能假设对 mpv 透明可用，可能需要重新协商带起点的 Emby `TranscodingUrl`。
- Emby `DeviceProfile` 若字幕、音频、TranscodingProfiles 或 CodecProfiles 声明不准，会直接造成多余转码或字幕失效。
- `docs/current-status.md` 当前不存在，因此本阶段计划不更新该文件。

## 3. 变更记录

阶段六从 MediaMP 改为 mpv 属于大变更，已按项目规则记录；Windows MediaMP 并存属于后续大变更，已按项目规则追加记录：

- Stage Change Proposal：`docs/stages/changes/stage-6-mediamp-to-mpv.md`
- Initial Structure Change Proposal：`docs/initial-changes/2026-06-09-default-player-backend-mpv.md`
- ADR-0014：默认播放器后端改为 mpv
- ADR-0015：播放器能力与 Emby DeviceProfile 边界
- ADR-0016：libmpv 原生接入 Spike、渲染线程与发布许可门禁
- ADR-0017：Windows spike 后先推进 5.2 契约建模，Android 验证仍保留为 Stage 6 完成门禁
- ADR-0018：native 产物来源、Windows `--wid` 路径、Android `Paxton-PKJ/libmpv` 自构建 LGPL `gpu-next` 产物与 Linux 当前阶段延期
- ADR-0005：已标记为已废弃 / Superseded
- Windows MediaMP 并存提案：`docs/stages/changes/stage-6-windows-mediamp-backend-coexistence.md`

本文的 `Current Plan` 是阶段 6 当前有效依据。mpv 条款约束 `video-player-backend-mpv`；v1.57 追加的 Windows MediaMP 并存路径受上述提案、`docs/mediamp-mpv/mediamp-integration.md` 和应用设置契约约束。若旧阶段计划、旧 ADR 或 `docs/02-development-order.md` 中仍出现 MediaMP 作为唯一默认阶段六路径的历史描述，以本文 v1.57、ADR-0014、ADR-0015、ADR-0016、ADR-0017 和 ADR-0018 为准；若实现过程中发现冲突，必须先更新对应文档并记录 Revision History。

## 4. 开发边界

### 4.1 本阶段要做

- 新建 `shared/video-player/video-player-backend-mpv` 模块，并实现 `MediaPlayerFactory` / `MediaPlayer`。
- 在公共契约定型前先完成 libmpv spike：Android 真机 + Windows desktop 至少各渲染一帧，并验证 Emby direct、HLS transcode 与 headers。Linux 当前 Stage 6 不提供 runtime、不测试。
- 在 `video-player-api` 补齐阶段六必需的播放器能力 profile、surface carrier、必要事件或命令语义。
- 在 `datasource-api` 补齐播放协商 request/profile 入参，让 Emby `DeviceProfile` 由当前后端能力映射而来。
- 在 `datasource/emby` 实现 PlaybackInfo request body 的 `DeviceProfile` 映射，并核对直链、HLS、外挂字幕和转码释放 endpoint。
- 封装 Android、Windows 的 mpv 接入差异；Linux 后续恢复所需 native runtime、surface binding 与打包策略只留在 `video-player-backend-mpv` 内部记录，不扩散到上层。
- 让 mpv 后端真实执行 load / play / pause / stop / seek / release、音轨/字幕/视频轨或 source 选择、倍速播放、surface bind / unbind。
- 让 mpv 后端发布 `PlayerEvent`：state、position、buffering、tracks、source、surface、error、completed，以及 Stage 6 需要新增的明确 seek / pause 语义。
- 明确 libmpv event loop / wakeup callback、coroutine / Flow 桥接、UI 主线程、mpv event 线程和 GL/render 线程的职责边界。
- 在进入可发布完成前完成 native dependency license 决策；若采用 GPL 构建，必须记录发布影响。
- 接入 DI：正式运行默认 mpv backend，preview/dev/test 仍可使用 fake backend。
- 用真实 Emby 测试媒体验证 direct / direct stream / transcode 播放、headers、字幕、音轨切换、seek、pause、stop、resume 回传和转码会话释放。
- 补充单元测试、fake mpv engine 测试、边界扫描与 Android / Windows 冒烟记录；Linux 后续恢复事项记录到 follow-up。

### 4.2 本阶段不做

- 已废弃 / Superseded v1.57：不接入 MediaMP。Windows MediaMP 已按并存提案接入；本条仍适用于 Android/Linux 及其他未明确支持的平台，且不改变 mpv backend 的独立路径。
- 不实现下载、离线缓存、SQLDelight schema 或本地文件播放；属于阶段 7。
- 不深化 Android TV 专属遥控器/焦点体验；Android TV 只要求后端不破坏 app-shell / Player route，完整 TV 体验属于阶段 8。
- 不实现 Emby P1/P2 全量体验：HDR/Tone Mapping 精细配置、音频直通、PGS/VobSub UI 全场景、Trickplay、Live TV、投屏、预加载、逐帧、AB 循环等留后续阶段，除非阶段六真实播放 P0 被其阻塞。注意：PGS 即使不做完整 UI 体验，也必须在 DeviceProfile 中与真实 pipeline 保持一致，避免静默烧录转码或字幕失效。
- 不新增无依据的固定播放准备超时、固定重试次数、自动转码降级、静默 fallback、错误吞掉或伪成功状态。
- 不在 datasource 层吞掉 mpv load/play 失败；真实错误必须显式进入 `PlayerError` 或 datasource typed error。
- 不把 mpv command/property/event/native handle 放入 `video-player-api` 公共类型；公共 API 只能表达 Yanamix 自有语义。

## 5. Current Plan

阶段 6 按以下顺序推进，后续实现如需调整，必须在本文 `Revision History` 记录原因。

> v1.1：见 ADR-0016。旧的“先做 5.1 契约审计与能力建模，再实现 mpv 后端”的顺序已被局部替代。Stage 6 现在必须先做 libmpv 原生接入 spike，用真实 Android 与至少一端 desktop 的渲染、headers、direct/HLS、线程和 license 结果反向校准 capability / surface / event 契约。
>
> v1.2：见 ADR-0016。5.1 spike 不只是“供料”步骤，也是一道 go/no-go 决策门禁。若 spike 暴露硬阻塞，必须按 5.1 决策分支处理，不能把“记录阻塞”当作 Stage 6 继续推进或完成的依据。spike 代码默认一次性废弃，生产 backend 基于定型后的公共契约重写。
>
> 已废弃 / Superseded v1.3：见 ADR-0017 旧版。该记录允许先用 Windows `--wid` 结果推进 5.2，并把 Android spike 暂缓。2026-06-11 已补齐 Android full 变体 HDR/SDR 字幕验证。
>
> 已废弃 / Superseded v1.7：见 ADR-0018 旧版。旧计划曾要求 Windows / Linux 桌面生产路径统一按 libmpv render API 建模，并把 `--wid` harness 排除在生产路径外。该假设已被 2026-06-11 Stage 6.1 重新验证推翻。
>
> v1.12：见 ADR-0017、ADR-0018 与 Stage 6.1 spike report。当前有效结论为：Windows 使用 `Paxton-PKJ/libmpv` 自构建 LGPL Windows x86_64 产物并采用 `--wid` child-window surface；Android 使用 `Paxton-PKJ/libmpv` 自构建 LGPL `gpu-next` 产物；Linux 当前 Stage 6 暂不提供也不测试；Emby 能力矩阵中的字幕由 libmpv 原生渲染，DeviceProfile 不得为这些字幕要求服务器 `Encode` / burn-in。
>
> v1.13：Windows desktop production backend 已按 Stage 6.1 结论实现 libmpv JNA `--wid` engine。实现范围限定在 `video-player-backend-mpv`，通过 `DesktopChildWindowPlayerSurface` 取得 AWT HWND，使用 `vo=gpu-next` / D3D11 / `hwdec=d3d11va` 配置，load 在 surface bind 前会记录为待执行请求以适配当前 PlayerRoute 生命周期；Windows 真实播放冒烟与 packaging gate 仍归入 5.9。
>
> v1.14：修复 Windows desktop app 从子目录启动时无法发现 worktree `libmpv-2.dll` 的问题。`JnaWindowsMpvNativeApiProvider` 现在会从 `user.dir` 向上查找 Stage 6.1 worktree runtime，并把所有失败候选保留到初始化错误 cause；`PlayerRoute` 展示 `PlayerError.cause`，避免只显示泛化的 `Windows libmpv runtime could not be loaded.`。
>
> v1.15：修复 Windows 首帧后 `mpv_event` JNA `Structure` 读取崩溃。JNA 通过反射读取 structure 字段时要求 structure class 可访问，生产代码中的 top-level private `JnaMpvEvent*` class 会触发 `IllegalAccessException` 并中断 event loop；现已改为 backend 内部可访问 class，并在 event loop 中把 JNA 非 VM fatal event decoding `Error` 显式转成 `PlayerError` 事件。
>
> v1.16：修复 Windows 播放页进入后黑屏且没有 mpv 日志输出的问题。生产 Windows engine 现在按 Stage 6.1 spike 的验证方式调用 `mpv_request_log_messages("info")` 并输出 `MPV_EVENT_LOG_MESSAGE`；播放页进入后会自动启动播放；播放器控制区从 AWT `SwingPanel` 覆盖区域移出，避免 `--wid` child window 黑色画布遮住播放按钮和状态信息。
>
> v1.17：修复 Windows 有声音但无视频画面，mpv 日志显示 `vo/gpu-next/win32 unable to create window!` 的问题。生产 engine 原先在 `load()` 阶段先执行 `mpv_initialize()`，随后 surface bind 时才设置 `wid`；Stage 6.1 spike 的通过路径是先设置 `wid` 再 initialize。现已将 Windows libmpv core 初始化延迟到 desktop child-window surface bind 后，保证 `wid` 在 `mpv_initialize()` 前写入。
>
> v1.18：继续修复 Windows 黑屏且 mpv 仍报 `vo/gpu-next/win32 unable to create window!` 的问题。生产 UI 原先在 AWT child window 仅 `isDisplayable`、但尚未 `isShowing` 时就发布 surface request，mpv 可能拿到已经有 peer 但尚未附着到可见窗口的 HWND；现改为只在 child `Canvas` 已 displayable、showing 且尺寸为正时发布 `DesktopChildWindowPlayerSurface`，并在 backend 侧拒绝 hidden child window 绑定。
>
> v1.19：修复播放器控制器出现前已经有视频声音的问题。`PlayerRoute` 原先在准备阶段调用 `play()`，此时 `VideoPlayerUi` 与 desktop surface 尚未进入 composition；现改为准备阶段只完成 `load` / resume seek，自动播放由 `VideoPlayerUi` 在收到 `SurfaceChanged(handle != null)` 后触发，保证 surface 与控制器已创建后才启动音视频。
>
> v1.20：继续修复 Windows `--wid` 未被 VO 正确使用的问题。生产后端原先通过 `mpv_set_option_string("wid", hwnd.toString())` 传递 HWND；`wid` 在 libmpv native API 中是 `MPV_FORMAT_INT64` 句柄值，现改为 `mpv_set_option(..., MPV_FORMAT_INT64, &hwnd)`，避免窗口句柄经字符串解析路径后未按原生句柄生效。
>
> v1.21：修复播放器控制区按内容高度挤占视频 surface 的问题。用户日志显示绑定给 mpv 的 child window 只有 `944x47`，`wid` 已 showing 且初始化顺序正确，但 Windows `gpu-next` 仍无法创建 VO；现将控制区改为固定比例的可滚动区域，避免其把视频 `SwingPanel` 压缩到不可用高度。
>
> v1.22：修复 Windows 系统 HDR 关闭时字幕没有按 SDR profile 渲染的问题。生产 Windows options 原先使用 HDR passthrough 倾向的 `target-colorspace-hint=yes` / `hdr-compute-peak=no`，与当前测试环境“系统 HDR 关闭”不匹配；现默认改为 Stage 6.1 SDR tone-map profile，并保留 `blend-subtitles=no`、`sub-hdr-peak=sdr`、`image-subs-hdr-peak=sdr`。
>
> v1.23：继续修复 Windows《星际穿越》字幕位置和显色问题。用户复测显示 v1.22 后仍异常，且当前真实播放日志显示视频以 `h264 1920x1080` 进入 mpv，已不同于 Stage 6.1 spike 的 4K PGS 验证路径；生产 Windows profile 现在禁用用户 `mpv.conf` 干扰，改用 `blend-subtitles=video` 让 HDR subtitle peak 参与视频色彩管理路径，并启用 `image-subs-video-resolution=yes` 处理转码/缩放后 PGS 坐标系不匹配，同时输出 `option_snapshot` 日志验证实际生效值。
>
> v1.24：修复 Emby PlaybackInfo 默认字幕选择导致 PGS 被服务端烧录的问题。用户复测日志中 `sid=no`、无 `Subs --sid` 轨道，且视频已变为 `h264 1920x1080 bt.709`，说明当前字幕不在 mpv 字幕管线内，mpv SDR / PGS option 无法作用；现在 PlaybackInfo 请求显式设置 `SubtitleStreamIndex=-1`，阻止服务端选择并烧录默认字幕，让内封 PGS 轨道随直连/直流源交给 mpv 原生渲染。

> v1.25：继续修复 v1.24 后 PGS 仍被服务端烧录的问题。复测日志仍显示 `sid=no` 且只有 H.264/AAC 转码视频，说明仅在 PlaybackInfo body 设置 `SubtitleStreamIndex=-1` 仍不足以约束当前服务端协商；现在将 `SubtitleStreamIndex=-1`、DirectPlay/DirectStream/Transcoding 开关和 `AlwaysBurnInSubtitleWhenTranscoding=false` 同步写入 PlaybackInfo query/body，并输出不含 URL/token/header value 的协商摘要日志，用于确认服务端实际返回直连、直流还是转码源及字幕轨状态。
>
> v1.26：继续修复 v1.25 后 PGS 仍被服务端烧录的问题。复测日志仍显示 mpv 收到的是 H.264/AAC 转码视频且无字幕轨，说明问题不只在字幕选择参数，也可能由生产 mpv profile 容器、视频或宽音频 decode 声明过窄触发服务器转码；现在按 Stage 6.2 能力矩阵补齐 mpv profile 的 WebM/AVI/FLV/ASF、VP9/AV1/MPEG-2/MPEG-4 ASP/VC-1、ALAC/TrueHD 声明，并同步 datasource profile 与 DeviceProfile mapper 测试，避免可直连片源因能力误报被迫转码后烧录 PGS。
>
> v1.27：继续修复 v1.26 后 PGS 仍被服务端烧录的问题。复测日志仍显示 mpv 收到 9.6Mbps H.264/AAC 转码源且 `sid=no`，且用户粘贴日志中未出现 PlaybackInfo response 摘要；当前有效假设是 PlaybackInfo 省略 `MaxStreamingBitrate` 后 Emby 使用服务端默认 streaming bitrate，拒绝高码率直连/直流源。现在按官方 `PlaybackInfoRequest.MaxStreamingBitrate` int64 字段设置 `Long.MAX_VALUE`，并同步写入 query/body 与请求摘要日志，表达 Yanamix/mpv 不施加客户端码率 ceiling，避免默认 9.6Mbps 转码路径继续吞掉内封 PGS 字幕。
>
> v1.28：修复直连 PGS 字幕位置异常和切换后消失的问题。v1.27 后用户复测显示 4K HEVC 直连和 PGS 显色已恢复，但 `image-subs-video-resolution=yes` 仍沿用旧 1080p 转码路径假设，会把直连 PGS 的 bitmap canvas 强制套到视频分辨率；同时 Emby `MediaStream.Index` 是全局流索引，而 mpv `sid` / `aid` / `vid` 使用类型内轨道 ID，直接把 `6` 写入 `sid` 会选到错误字幕或无字幕。现在 Windows profile 将 `image-subs-video-resolution` 恢复为 `no`，并在 mpv backend load request 内把数字全局流索引规范化为 mpv 类型内 ordinal；数字外挂字幕 ID 加 `external:` 前缀后继续走 `sub-add select`。
>
> v1.29：将当前生产 native runtime 切换为 `docs/external/Paxton-PKJ/libmpv` 下的自构建 LGPL 产物，只接入 Windows 与 Android。Windows loader 当前优先使用显式 `yanamix.mpv.windows.dll`，正式 desktop run 由 Gradle 展开 `libmpv-lgpl-windows-x86_64.zip` 到 `shared/video-player/video-player-backend-mpv/build/generated/libmpv/windows-x86_64/bin/libmpv-2.dll` 并传入该路径；Android 通过 Gradle 展开 `libmpv-lgpl-android-arm64-v8a.zip` / `libmpv-lgpl-android-armeabi-v7a.zip`，用 NDK 编译 backend 内部 JNI wrapper `libyanamix_mpv.so`，并让 mobile / TV APK 打包对应 ABI 的 `libmpv.so`、FFmpeg LGPL 动态库、`libplacebo.so` 与 wrapper。Linux 仍保持 Stage 6 不提供、不测试；Android 真机播放冒烟仍是后续门禁，不因 APK 构建通过而视为完成。
>
> v1.30：见 ADR-0019。为修复字幕轨列表副标题语言代码无法区分真实轨道组合的问题，`DatasourceSubtitleTrack` 与 `PlayerSubtitleTrack` 增加可选 `title` 元数据；Emby mapper 读取 `MediaStreams[].Title` 但不替换 `DisplayTitle` 主标题，`ui/mediaselect` 仅在副标题语言代码摘要中优先使用该标题推断 `eng`、`zh-Hans`、`zh-Hant` 以及双语字幕的组合代码。
>
> v1.31：补齐音轨与字幕轨语言摘要、播放语言偏好和自动选轨 UI 状态。轨道列表副标题在音轨/字幕轨信息中识别到两种语言或文字时完整显示两种语言代码；涉及中文时中文代码统一使用 BCP 47 `language-Script` 形式。设置页语言偏好只展示常见语言，中文仅保留简体中文与繁体中文；偏好匹配按当前顺序取第一个匹配项，若没有匹配项则回退到 datasource / 播放源标记的默认轨道；播放前 UI 需要把自动选择结果作为已选中状态展示。
>
> v1.32：见 ADR-0019。默认轨回退需要 datasource-api 与 video-player-api 透传默认轨标记：`DatasourceAudioTrack` / `DatasourceSubtitleTrack` 增加 `isDefault`，`PlayerSubtitleTrack` 增加 `isDefault`，`PlayerAudioTrack.isDefault` 改为保留 datasource 默认标记；resolver 自动选择顺序为语言偏好命中的第一个可选轨道，其次是第一个默认标记轨道，最后不伪造选择。
>
> v1.33：见 ADR-0019。播放器控制组件的视频轨列表改为优先显示 Emby PlaybackInfo 视频 `MediaStream.DisplayTitle`，并且即使只有一条视频轨也展示视频轨 section。为此 `DatasourceVideoTrack` 增加可选 `displayName`，`datasource/emby` 从视频 `DisplayTitle` 映射该字段，resolver 透传到 `PlayerVideoTrack.displayName`；字段缺失时继续使用宽高分辨率标签作为展示回退。
>
> v1.34：播放器控制组件的音轨主标题改为明确显示 Emby PlaybackInfo 音频 `MediaStream.DisplayTitle` 透传后的 `PlayerAudioTrack.displayName`，不再把 `Language` 作为主标题回退；`Language` 继续只用于副标题语言代码摘要。缺少 `DisplayTitle` 时保留轨道 ID 作为可点击行标签。
>
> v1.35：修复 Windows 偶现进入播放器有声音但黑屏，点击视频轨后才显示画面的问题。用户日志显示首次 `--wid` 绑定后 mpv 报 `vo/gpu-next/win32 unable to create window!` 且 `vo-configured=no`，随后 AWT child window 换成新 HWND；生产后端现在在同一播放加载已接受后，如果新 HWND 绑定完成且 mpv 仍未配置 VO，会重选当前视频轨以触发 mpv 重新打开视频输出。该触发条件来自真实日志与 mpv 运行态属性，不新增固定延时、重试次数或静默降级；见 `docs/fix-reports/stage-6-windows-wid-rebind-video-output.md`。
>
> 已废弃 / Superseded v1.37：修复 Windows 主窗口拖边缩放期间 player overlay 画布不扩展的问题。36 轮诊断证明 HWND 几何同步和 Compose `scene.size` bridge 可用，但 frame pump、flush 与 `Direct3DRedrawer.changeSize` 都不能作为干净生产路径；旧方案采用 G1 fallback：`WM_ENTERSIZEMOVE` 隐藏 overlay，拖拽中继续同步 HWND 几何与 Compose scene size，`WM_EXITSIZEMOVE` 后先完成最终同步再 `SW_SHOWNOACTIVATE` 显示 overlay。实际运行观察证明移动主窗口不需要隐藏 overlay，且拖边扩展时真正问题是初始 backing canvas 不足；该默认隐藏/恢复策略已被 v1.38 替代。见 `docs/fix-reports/overlay-resize-windows.md`。
>
> v1.38：Windows player overlay 改为预扩画布策略。overlay 安装时枚举所有显示器 `work area`，取面积最大的单个显示器宽高作为预扩物理像素尺寸；枚举失败时记录 `[Yanamix overlay][error]` 并按用户明确要求 fallback 到 `2560x1440`。播放页生命周期内 overlay HWND 与 Compose scene 保持该预扩尺寸，左上角锚定实际播放器 viewport 左上，允许右/下超出屏幕；控件布局仍限制在实际播放器 viewport 内，viewport 外 hit-test 全部透传，viewport 内继续只让顶部/底部控制区接收事件。预扩成功时不再在 `WM_ENTERSIZEMOVE` 隐藏 overlay；显示器拓扑 / DPI 变化后优先重建 overlay，不在线扩容旧 overlay。见 `docs/fix-reports/overlay-resize-windows.md`。
>
> v1.39：修复 v1.38 预扩 HWND 右/下透明区域阻挡其他应用点击获取焦点的问题。`HTTRANSPARENT` 只作为 overlay 内部控制区 / 视频区命中判定，不再作为预扩 HWND 跨进程输入区域裁剪的唯一依据；生产路径保留预扩 HWND 与 Compose scene 尺寸，但每次同步时用 Win32 `SetWindowRgn` 将 overlay 原生 window region 裁到实际播放器 viewport。这样预扩 backing canvas 仍能覆盖拖拽扩展，viewport 之外的其他应用窗口也不再处于 overlay HWND 原生区域内。`CreateRectRgn` / `SetWindowRgn` 失败时记录 `[Yanamix overlay][error]` 并让本次 sync 失败进入隐藏 overlay 路径，避免继续显示会阻挡其他应用点击的预扩窗口；正常成功路径不隐藏 overlay。
>
> v1.40：为 AltSnap / 全局窗口管理器这类组合快捷键工具补充 overlay 命中透传。overlay `WM_NCHITTEST` 现在会先检查常见组合起始修饰键：`Alt`、`Ctrl`、`Shift`、`Win` 的聚合键与左右实体键；任一处于按下状态时，overlay 全域返回 `HTTRANSPARENT`，让工具优先命中主窗口或下层渲染窗口。未按修饰键时继续执行 v1.39 的 viewport / 控制区命中规则。该策略会让 overlay 自身不接收 `Alt/Ctrl/Shift/Win + 鼠标点击` 组合交互；当前播放器 overlay 没有这类交互需求，后续如增加需重新评估。
>
> v1.41：修复 v1.40 后 AltSnap 仍选中 overlay HWND 的问题。实测说明 AltSnap 目标选择不能只依赖 `WM_NCHITTEST`，因此 Windows overlay 安装期间按一帧节奏读取 Win32 全局键鼠状态；当 `Alt` / `Ctrl` / `Shift` / `Win` 任一修饰键按下且鼠标位于实际播放器 viewport 内时，临时 `SW_HIDE` overlay HWND。隐藏状态会保持到鼠标按键释放，期间主窗口移动 / 缩放仍继续同步 overlay 位置、region、viewport 和 Compose scene size，但不重新显示 overlay；释放修饰键与鼠标后通过现有 bounds 同步路径 `SW_SHOWNOACTIVATE` 恢复。`16ms` 为检测节奏，不是超时或重试上限，原因、测试和风险记录在 `docs/fix-reports/overlay-resize-windows.md`。
>
> v1.42：见 ADR-0026。播放器 overlay 增加 libmpv 播放统计数据层开关。`video-player-api` 的 `MediaPlayer` 新增后端中性 `toggleStatsOverlay()`，`PlayerCapabilities` 新增 `supportsStatsOverlay`；统计层由 libmpv 自身 OSD `osd-msg1` + `${property}` 模板实时渲染（File / Video / Audio / Cache，对齐 stats.lua page 1），不依赖 Lua——当前 `Paxton-PKJ/libmpv` 自构建 LGPL 产物无 Lua，`script-binding stats/display-stats-toggle` 返回 `MPV_ERROR_COMMAND`(-12)。能力门控 + 需已加载媒体，否则显式 `UnsupportedOperation` / `InvalidState`；overlay 按钮仅在后端声明支持时显示，文案经 `localizedAppText`。桌面端已验证显示并实时刷新；Android OSD 文本受 libmpv libass 无 font provider 限制暂不渲染，engine 已加入 libass 字体配置路径，实际生效待 native 构建侧字体捆绑确认，记录于 `docs/fix-reports/stage-6-mpv-stats-overlay.md` 与 `docs/stage-follow-ups.md`。

> v1.57：Windows MediaMP Render API 后端与应用内切换完成。MediaMP adapter / runtime / 主窗口 Compose canvas surface 仅位于 `video-player-backend-mediamp` 与 desktop assembly；mpv `--wid` backend、Win32 fullscreen 与 overlay 生命周期保持独立。设置变更在下次进入播放器时生效，不热替换当前实例；真实 Windows 长时、多显示器与 resize 验收仍是 follow-up。见 `docs/stages/changes/stage-6-windows-mediamp-backend-coexistence.md`。

> v1.58：修复 MediaMP 原地换集旧帧、seek 加载提示与缓冲速度常驻状态。Compose-canvas 路径接入已有 `FirstFrameRendered` 黑底门控；adapter 将 mpv `seeking` 合成为后端中性缓冲事件，并把 cache-speed 状态采样从 buffering collector 解耦。MediaMP 0.2.0 无原生 stats feature 且 runtime 禁用 Lua，统计层继续使用既有 `osd-msg1` 模板。见 `docs/mediamp-mpv/fix-report-playback-state-and-buffering.md`。

> v1.59：修复 MediaMP 全屏顶部露底、失焦退出、退出/返回卡顿、窗口比例错乱、连续 resize 卡死和 Maximized 恢复错误。MediaMP 主 Compose 画布不再使用独占 `WindowPlacement.Fullscreen/Floating`，改由主窗口专用 Win32 无边框控制器保存/恢复完整 placement；隐藏导航时 scaffold 下发零 padding 完整客户区；Windows 明确的交互 resize 生命周期内暂时卸载 MediaMP GPU surface。mpv child Canvas + overlay 全屏路径保持不变。见 `docs/mediamp-mpv/adr-0002-compose-window-fullscreen-and-resize.md` 与 `docs/mediamp-mpv/fix-report-fullscreen-window-and-resize.md`。

> v1.60：修复长时间播放后返回详情闪回整页 Loading、退出动画不明显与退出前等待 stop/report IO。dirty 详情改为保留 Content 的后台真实性重读；播放器 route 先退出并开始动画，session close/release 继续由 `NonCancellable finally` 完成；route 卸载后的退出容器使用黑色滑出块。该共享生命周期修复同时覆盖 MediaMP 与 mpv。见 `docs/mediamp-mpv/adr-0003-player-exit-and-details-refresh.md` 与 `docs/mediamp-mpv/fix-report-player-exit-and-details-refresh.md`。

> v1.61：MediaMP 升级到 0.3.0。适配器完整迁移到上游 playback-state v2（`state` 三正交轴 + `events` 边沿事实），删除为绕开 v1 缺口而存在的自研机制：手写 mpv `start` 选项、load 后补 resume、`stopRequested` 区分 Stopped/Completed、16ms 轮询 `seeking` 合成 seek 完成。v2 强制命令线程约束，由适配器内部切到状态机线程承接，`video-player-api` 与宿主零改动。同时 0.3.0 的官方 runtime（FFmpeg 8）解除了解码白名单裁剪，Windows 能力申报新增 ac3/eac3/dts/truehd/vorbis/alac、mpeg2/vc1 与 avi/asf（flv 仍未启用，不申报），并由新增的 runtime 实测测试守住申报与实际能力的一致性。v1.58 所述「MediaMP 0.2.0 无原生 stats feature、runtime 禁用 Lua」在 0.3.0 仍然成立，统计层继续使用 `osd-msg1` 模板。见 ADR-0047。

### 5.1 libmpv 原生接入与渲染 Spike

目标：在公共契约定型前，用一次性 spike 提前暴露 libmpv 原生库、渲染嵌入、线程模型、headers、HLS 和 license 风险。

任务：

- Android 真机 spike：
  - 选择至少一个 ABI，优先 `arm64-v8a`；若预期支持 `armeabi-v7a` / `x86_64`，记录 native dependency 来源和缺口。
  - 加载 libmpv 及其 ffmpeg 等 native 依赖，验证 JNI / KMP 模块可调用。
  - 渲染至少一帧到 Android surface。
  - 播放一条 Emby direct URL 和一条 HLS transcode URL。
  - 验证视频请求携带等价 `requiredHttpHeaders`。
- Desktop spike：
  - Windows 或 Linux 任选一端先验证，但必须记录另一端预计差异。
  - Windows 使用 SwingPanel / AWT heavyweight child window + `--wid` 验证；libmpv render API 不作为当前 Stage 6 Windows 生产路径。
  - 验证 libmpv 初始化、渲染至少一帧、direct URL、HLS transcode、headers。
  - 记录 native library loading 差异：Windows DLL、Linux `.so`、搜索路径、打包方式。
- 线程与事件 spike：
  - 记录 libmpv event loop、wakeup callback、render context 调用线程要求。
  - 验证 mpv event 到 coroutine / Flow 的桥接方式，不在错误线程调用 render context。
  - 记录 UI 主线程、mpv event 线程、render 线程的职责边界。
- Emby 行为 spike：
  - 验证 `sub-add` 或等价外挂字幕加载时字幕请求是否携带同一鉴权 header；若不能携带，记录缺口和后续方案。
  - 验证 HLS/transcode seek 行为：本地 mpv seek 是否可用，或是否需要重新协商带起点的 `TranscodingUrl`。
- License spike：
  - 记录使用预编译 libmpv 还是自编 libmpv / ffmpeg。
  - 记录是否包含 GPL 组件，例如 x264 / x265。
  - 明确 LGPL-only 构建是否可行；若不可行，记录对发布和源码开放策略的影响。
- 输出 `docs/spikes/stage-6-libmpv-native-spike.md` 或等价 spike 记录文档，记录 spike 环境、命令、结论、阻塞点和对 5.2 契约的影响。
- spike go/no-go 决策分支：
  - Go：Android 与至少一端 desktop 完成首帧、direct、HLS、headers、线程和 license 基础验证，且另一端 desktop 没有已知不可解 blocker；进入 5.2 契约定型。
  - Change render path：若 desktop `--wid` 渲染路径失败，但 native loading、headers 和播放链路成立，必须重新记录可行 surface 方案并更新 ADR / Stage Plan 后再定 `PlayerSurface` 契约。
  - Platform blocker：若 Android、Windows 或 Linux 任一目标端存在 native 分发、渲染嵌入或线程模型硬阻塞，不得把“记录阻塞”当作通过；需要先修复 blocker。若要把该端移出 Stage 6 必过范围，必须新建 Stage Change Proposal 并请求用户确认。
  - Backend re-evaluation：若 libmpv 在两类平台均无法在可接受实现复杂度内完成渲染与播放闭环，必须创建新的 Stage Change Proposal，比较 mpv、VLC、Media3 或分平台后端方案。
- spike 代码处置：
  - spike 代码默认一次性废弃，不直接沉淀为生产 `video-player-backend-mpv` 实现。
  - 如需复用 spike 代码，必须按生产边界重写或评审：mpv 类型不得外泄，backend 外不得出现 mpv import，线程和资源释放规则必须进入正式实现测试。
  - spike 结论沉淀到 spike report / Stage Plan / ADR；生产 backend 基于定型后的 `video-player-api` 契约实现。

完成标准：

- Android 真机和一端 desktop 都完成 libmpv 初始化、首帧渲染、Emby direct、HLS transcode 与 headers 验证；若出现阻塞，必须按 go/no-go 决策分支处理，不能只记录后继续推进。
- spike report 包含 go/no-go 结论、阻塞分类、采用的渲染路径、被放弃路径和 spike 代码处置结论。
- Stage 6 后续 capability / surface / event 契约必须引用 spike 结论。
- license 决策已有明确记录；未完成 license 决策时不得进入“可发布完成”判断。
#### 5.1 执行留痕

##### v1.4 （2026-06-10）

状态：5.1 已完成 Windows Desktop spike 留痕，但未满足原 5.1 全量完成标准。Android 真机 spike 仍未完成，继续作为 Stage 6 完成门禁；本记录不表示 Stage 6 可进入 Stage 7。

已完成范围：

- Windows Desktop libmpv 初始化、JNA 控制面、`SwingPanel` + AWT heavyweight `Canvas` + `--wid` 嵌入路径验证。
- Windows Desktop seek、pause/play、wakeup callback 到 coroutine / Flow 桥接验证。
- Windows Desktop HDR passthrough 与 SDR tone-map 配置档记录。
- Windows Desktop native dependency 来源与 LGPL dev 包 license 观察记录。
- spike 代码处置结论：代码保留在 ignored spike runtime 路径，不提升为生产 `video-player-backend-mpv`。

未完成范围：

- Android 真机 libmpv 初始化、首帧、direct/HLS、headers、surface 与 native packaging 验证未完成。
- Linux desktop 真实验证未完成。
- 桌面 HLS/transcode seek、外挂字幕请求 header 与 release-license 审计仍需后续验证或审计，不计入本次已完成范围。
- 已废弃 / Superseded：Android 相关 capability / surface / event 能力不得视为已验证。2026-06-11 full 变体已补齐 Stage 6.1 Android HDR/SDR 字幕验证。

证据：

- spike report：`docs/spikes/stage-6.1-libmpv-native-render-validation.md`
- 继续推进 5.2 的边界决策：ADR-0017 `docs/adr/0017-stage-6-contract-modeling-after-windows-spike.md`
- Stage 6 完成门禁仍见本文第 8 节和第 9 节。

##### v1.12（2026-06-11）

状态：5.1 已按本次 Stage 6.1 重新验证结论补齐 Windows 与 Android。Windows 使用 `--wid` child-window；Android 使用 `Paxton-PKJ/libmpv` 自构建 LGPL 产物，通过 Java `Surface` `--wid` 与 `vo=gpu-next` 渲染。Android media-kit default 变体缺失 `hdmv_pgs_subtitle` decoder；media-kit full 变体可渲染 PGS 但不提供 `gpu-next`，不作为当前 Android 结论。

已完成范围：

- Windows HDR / SDR：`Paxton-PKJ/libmpv` 自构建 LGPL Windows x86_64 产物、`--wid`、D3D11、D3D11VA、`gpu-next`、第 21 分钟、内封 PGS 字幕轨 `sid=3`，验证记录确认两次渲染正常。
- Android HDR / SDR：`Paxton-PKJ/libmpv` 自构建 LGPL arm64-v8a 产物、Java `Surface` `--wid`、`vo=gpu-next`、`gpu-api=opengl`、`gpu-context=android`、`mediacodec-copy`、第 21 分钟、内封 PGS 字幕轨 `sid=3`，验证记录确认 HDR 与 SDR 正常。
- Emby 字幕策略：不得要求服务端字幕转码或 burn-in；mpv profile 必须让 Emby 能力矩阵中的字幕由 libmpv 原生渲染。

证据：

- Spike report：`docs/spikes/stage-6.1-libmpv-native-render-validation.md`
- Android HDR/SDR 日志：`shared/video-player/video-player-backend-mpv/build/spike-runtime/android-app/result-hdr-gpu-next-self-built-lgpl-android.txt`、`shared/video-player/video-player-backend-mpv/build/spike-runtime/android-app/result-sdr-gpu-next-self-built-lgpl-android.txt`
- Windows HDR/SDR 日志：`shared/video-player/video-player-backend-mpv/build/spike-runtime/wid-win32/result-hdr-wid.txt`、`shared/video-player/video-player-backend-mpv/build/spike-runtime/wid-win32/result-sdr-wid.txt`

### 5.2 契约审计与能力建模

目标：基于 5.1 spike 结论补齐真实播放器和 Emby PlaybackInfo 协商之间的公共契约，避免公共 API 脱离 libmpv 真实 surface、线程和事件模型。

任务：

- 审计 `docs/architecture/02-emby-player-capabilities.md`，把 Stage 6 MVP/P0 能力拆成公共能力字段：
  - 容器：MKV、MP4/M4V/MOV、TS/M2TS。
  - 视频：H.264、HEVC 8/10bit 等按“mpv 能 decode”声明，软解和硬解都算；硬解是否成功不作为 PlaybackInfo 前的 direct play 能力门槛。
  - 音频：AAC、MP3、AC3、EAC3 之外，还要按 mpv 真实软解能力评估 DTS、FLAC、Opus、Vorbis 等常见格式；直通 passthrough 与解码 decode 分开建模。
  - 字幕：SRT、WebVTT、ASS/SSA、PGS、VobSub、DVD Sub、DVB Sub、内封字幕、外挂字幕 URL；mpv profile 必须把 Emby 能力矩阵字幕声明为 libmpv 原生渲染，不能要求服务器烧录或按错误 delivery method 决策。
  - 网络：HTTP/HTTPS、HLS、自定义 headers、Range seek。
  - 控制：play/pause/stop/seek/resume、音轨/字幕轨切换。
- 在 `video-player-api` 评估并补充结构化能力表达。现有 `PlayerCapabilities` 可扩展，但不得把 Emby DTO 或 mpv property 名直接放入公共类型。
- 在 `video-player-api` 评估并补充 surface carrier 与 event 语义时，必须引用 5.1 spike 的渲染路径和线程结论。
- 在 `datasource-api` 新增或调整 playback 协商入参，例如 `DatasourcePlaybackRequest(ref, profile)`，profile 使用 datasource-neutral 类型。
- 在 `shared:data` 建立 player profile mapper：从当前 `MediaPlayerFactory.capabilities` 或扩展 profile 生成 datasource playback profile。
- 更新 `RealPlaybackUseCase.prepare`：调用新的 datasource playback request，不绕过当前后端能力。
- 保持 fake/test 后端 profile 明确可见：fake 不伪装为 mpv 能力；需要真实 DeviceProfile 的测试使用 mpv profile fixture。

完成标准：

- `datasource-api` contract test 覆盖新的 playback request/profile。
- `shared:data` 测试证明 `PlaybackUseCase.prepare` 会把当前播放器能力传入 datasource。
- 公共能力类型不包含 Emby DTO、mpv command/property/event/native handle。
- surface / event 契约能表达 5.1 spike 中确认的渲染路径、线程限制、seek 和 pause 语义。
- DeviceProfile 编码声明与 hwdec 成败解耦；弱设备性能 gating 不进入 Stage 6 P0，后续若需要按设备档位转码，记录到 Stage 8 follow-up。

#### 5.2 执行留痕

##### v1.4（2026-06-10）

状态：5.2 已完成。公共能力模型、datasource-neutral playback profile、`shared:data` mapper 与测试已落地；Emby `DeviceProfile` DTO / mapper 未实现，按计划留到 5.3。

已完成范围：

- `video-player-api` 新增结构化能力表达：`PlayerPlaybackProfile`、容器、视频 decode、硬解路径、音频 decode / passthrough、字幕 delivery、网络、surface 与 event 能力。
- `PlayerCapabilities` 扩展 `playbackProfile`、`surfaceCapabilities`、`eventCapabilities`；`PlayerSurface` 增加 backend-neutral descriptor；`PlayerEvent` 增加 `SeekCompleted` 与 `PauseCheckpoint`。
- `datasource-api` 新增 `DatasourcePlaybackRequest` 与 `DatasourcePlaybackProfile`，并把 `MediaDatasource.playback` 改为接收 request。
- `shared:data` 新增 `PlayerCapabilities -> DatasourcePlaybackProfile` mapper，`RealPlaybackUseCase.prepare` 已使用当前 `MediaPlayerFactory.capabilities` 构造 playback request。
- fake/test 后端 profile 保持明确：fake 默认不伪装 mpv 能力，真实 DeviceProfile 相关测试使用 `mpvDesktopPlayerCapabilitiesFixture`。
- `docs/architecture/02-emby-player-capabilities.md` 已补 Stage 6.2 公共能力字段审计。

验证：

- Windows Gradle 命令：

```powershell
.\gradlew.bat :shared:video-player:video-player-api:allTests :datasource:datasource-api:allTests :shared:data:allTests :datasource:emby:allTests :shared:video-player:video-player-backend-fake:allTests --console=plain
```

- 结果：`BUILD SUCCESSFUL in 1m 17s`，50 个 actionable tasks。
- 边界扫描结果：`video-player-api` 未命中 `DeviceProfile` / `Emby` / `mpv` 公共类型；`shared:data` 未命中 Emby DTO / DeviceProfile / Emby endpoint；mpv 命名只出现在测试 fixture `mpvDesktopPlayerCapabilitiesFixture`。

证据：

- 公共播放器 profile：`shared/video-player/video-player-api/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/api/PlayerPlaybackProfile.kt`
- datasource-neutral profile：`datasource/datasource-api/src/commonMain/kotlin/me/paxton/yanamix/datasource/api/DatasourcePlaybackProfile.kt`
- data mapper：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/playback/PlayerPlaybackProfileMapper.kt`
- prepare 接线：`shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/playback/RealPlaybackUseCase.kt`
- contract tests：`shared/video-player/video-player-api/src/commonTest/kotlin/me/paxton/yanamix/videoplayer/api/VideoPlayerApiContractTest.kt`、`datasource/datasource-api/src/commonTest/kotlin/me/paxton/yanamix/datasource/api/DatasourceContractTest.kt`、`shared/data/src/commonTest/kotlin/me/paxton/yanamix/data/playback/RealPlaybackUseCaseTest.kt`

##### v1.5（2026-06-10）

状态：5.2 后续修复已完成并留痕。`PlayerEvent` 在 5.2 新增 `SeekCompleted` 与 `PauseCheckpoint` 后，`video-player-ui` 与 `feature/player` 的穷尽 `when` 分支未同步覆盖，导致 `:app:desktop:run` 在 `:shared:video-player:video-player-ui:compileKotlinDesktop` 编译失败。该失败不是预期结果。

修复范围：

- `video-player-ui` 显式处理 `SeekCompleted` 与 `PauseCheckpoint`，同步 UI position。
- `feature/player` 的 `PlayerPlaybackEventBridge` 显式处理 `SeekCompleted` 与 `PauseCheckpoint`，按既有 `PlaybackProgressReason.Checkpoint` 上报 checkpoint progress。
- `PlayerPlaybackEventBridgeTest` 增加 seek completed 与 pause checkpoint 桥接测试。

验证：

- Windows Gradle 命令：

```powershell
.\gradlew.bat :shared:feature:player:allTests :shared:video-player:video-player-ui:compileKotlinDesktop --console=plain
.\gradlew.bat :app:desktop:classes --console=plain
.\gradlew.bat :app:desktop:run --console=plain
```

- 结果：`feature/player` 测试与 `video-player-ui` desktop 编译 `BUILD SUCCESSFUL in 15s`；`:app:desktop:classes` `BUILD SUCCESSFUL in 10s`；`:app:desktop:run` 已进入运行态并发出 Emby 请求，收到 `System/Info` 与多个 `Items` 请求的 200 响应，随后手动中断常驻桌面进程。
- 构建期间仍有既有 Skiko 版本不一致 warning，非本次失败原因。

证据：

- fix report：`docs/fix-reports/stage-6-desktop-run-player-event-exhaustive.md`
- UI 修复：`shared/video-player/video-player-ui/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/ui/PlayerUiPlaceholder.kt`
- 事件桥修复：`shared/feature/player/src/commonMain/kotlin/me/paxton/yanamix/feature/player/PlayerPlaybackEventBridge.kt`
- 测试：`shared/feature/player/src/commonTest/kotlin/me/paxton/yanamix/feature/player/PlayerPlaybackEventBridgeTest.kt`

本次不改变 Stage 6 目标、模块边界或 5.3 之后顺序；未新增固定超时、重试上限、截断、静默 fallback 或伪成功错误处理。

### 5.3 Emby DeviceProfile 与播放协商

目标：让 Emby PlaybackInfo 基于真实 mpv 能力协商播放源。

任务：

- 在 `datasource/emby` 内部新增 DeviceProfile DTO / mapper：`DatasourcePlaybackProfile -> Emby DeviceProfile`。
- PlaybackInfo request body 继续使用 `POST /Items/{Id}/PlaybackInfo`，并携带 `UserId`、`Id` 与映射后的 `DeviceProfile`。
- DeviceProfile 必须包含 DirectPlayProfiles、TranscodingProfiles 与带条件的 CodecProfiles，不能只声明 DirectPlayProfiles。
- SubtitleProfiles 的 delivery method 必须与真实 pipeline 一致：SRT、WebVTT、ASS/SSA、PGS、VobSub、DVD Sub、DVB Sub 由 libmpv 原生渲染；Stage 6 mpv profile 不得为这些格式声明 `BurnInRequired`。
> v1.26：本条当前有效范围按 Stage 6.2 公共能力矩阵执行；mpv profile 需要覆盖现有公共枚举内可由 libmpv 解码的容器、视频和音频格式，避免因能力声明过窄触发不必要的服务端转码。
- 音频 profile 按 mpv decode 能力声明，不把“不做 passthrough”误写成“不能 decode”。AAC、MP3、AC3、EAC3、DTS、FLAC、Opus、Vorbis、ALAC、TrueHD 等解码能力需按 5.1 spike / mpv capability 记录评估。
- 复核 direct play、direct stream、transcode source 的字段：`DirectStreamUrl`、`TranscodingUrl`、`Path`、`RequiredHttpHeaders`、`PlaySessionId`、`MediaSourceId`。
- 继续优先使用 PlaybackInfo 返回的 URL，不凭记忆手拼 `/Videos/{Id}/stream` 或 HLS URL。
- 核对外挂字幕 URL 获取方式，确保 `DatasourceSubtitleTrack.external` 与 `PlayerSubtitleTrack.isExternal` 能被 mpv 后端使用。
- 核对转码会话释放 endpoint：候选 `DELETE /Videos/ActiveEncodings`，明确触发点、所需参数、与 `reportStopped` 的先后顺序和幂等性。Emby stop 上报可能已经释放转码，显式 DELETE 只能作为有依据的补充清理路径。
- 明确 Emby ticks 与 mpv seconds double 的转换边界；progress / resume / seek 起点换算和取整必须集中测试。
- 不实现无依据的直连失败自动转码 fallback；如果要做，必须先补 ADR / fix report，写清触发条件、目的和影响范围。

完成标准：

- fake HTTP 请求断言证明 PlaybackInfo body 携带由 profile 映射出的 DeviceProfile。
- DeviceProfile mapper 测试覆盖 PGS subtitle delivery、宽音频 decode 能力、TranscodingProfiles、CodecProfiles。
- direct / transcode fixtures 继续映射出 `requiredHttpHeaders`、`playSessionId`、`mediaSourceId`。
- 转码释放 endpoint 已核对并有实现或明确记录阻塞原因。

#### 5.3 执行留痕

##### v1.6（2026-06-10）

状态：5.3 已完成 DeviceProfile mapper、PlaybackInfo request 接线和播放协商测试；转码释放 endpoint 已核对并记录接入边界，显式 DELETE 调用保留到 mpv stop/release 路径验证。

已完成范围：

- `datasource/emby` 新增内部 DeviceProfile DTO 与 `DatasourcePlaybackProfile -> Emby DeviceProfile` mapper，输入来自 `shared:data` 已传入的 datasource-neutral profile，不在 datasource 内硬编码 mpv 能力。
- PlaybackInfo request body 继续使用 `POST /Items/{Id}/PlaybackInfo`，携带 `Id`、`UserId` 与映射后的 `DeviceProfile`。
- DeviceProfile 覆盖 `DirectPlayProfiles`、`TranscodingProfiles`、`CodecProfiles`、`SubtitleProfiles`；Emby 能力矩阵字幕按 mpv profile 显式映射为 `Embed` / `External` / `Hls`，不得为 mpv 需要支持的字幕生成 `Encode`，宽音频 decode 覆盖 DTS / FLAC / Opus / Vorbis，HEVC 8/10bit 通过 `VideoBitDepth` 条件表达。
- 复核 direct / transcode fixture 映射：`DirectStreamUrl`、`TranscodingUrl`、`RequiredHttpHeaders`、`PlaySessionId`、`MediaSourceId` 继续通过既有 datasource playback mapper。
- 补充外挂字幕 URL 承载：Emby `MediaStream.DeliveryUrl` 映射到 `DatasourceSubtitleTrack.url`，resolver 原样传递到 `PlayerSubtitleTrack.url`；见 ADR-0012 v1.1。
- 通过官方 C# client `ApiClient.StopTranscodingProcesses` 核对 `DELETE /Videos/ActiveEncodings`，query 使用 `DeviceId` 与可选 `PlaySessionId`。

未接入范围：

- 显式 `DELETE /Videos/ActiveEncodings` 暂不接入当前 `reportStop`。原因：Emby `Sessions/Playing/Stopped` 可能已经释放转码，且当前尚无生产 mpv backend 的 stop/release 触发点来验证 DELETE 与 stop 上报的顺序、幂等性和错误暴露策略。该验证仍保留在 5.7 / 阶段完成门禁。
- Linux 真实 mpv 字幕加载不属于当前 Stage 6 提供范围；Android full 变体已验证内封 PGS 字幕渲染。外部字幕 header 与 HLS/transcode seek 仍按 5.6 / 5.9 后续门禁处理。

验证：

- Windows Gradle 命令：

```powershell
.\gradlew.bat :datasource:emby:allTests :datasource:datasource-api:allTests :shared:playback:playback-resolver:allTests --console=plain
.\gradlew.bat build --console=plain
```

- 结果：相关模块测试 `BUILD SUCCESSFUL in 16s`，34 个 actionable tasks；全项目 `build` `BUILD SUCCESSFUL in 2m 4s`，930 个 actionable tasks。构建仍出现既有 Skiko 版本不一致 warning 与 Android native strip warning，非本次变更引入。

证据：

- DeviceProfile DTO：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/dto/EmbyDeviceProfileDtos.kt`
- DeviceProfile mapper：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/mapper/EmbyDeviceProfileMapper.kt`
- PlaybackInfo 接线：`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/EmbyDatasource.kt`
- 外挂字幕 URL 契约：`datasource/datasource-api/src/commonMain/kotlin/me/paxton/yanamix/datasource/api/DatasourcePlayback.kt`、`shared/video-player/video-player-api/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/api/PlayerTrack.kt`
- 测试：`datasource/emby/src/commonTest/kotlin/me/paxton/yanamix/datasource/emby/EmbyDeviceProfileMapperTest.kt`、`datasource/emby/src/commonTest/kotlin/me/paxton/yanamix/datasource/emby/EmbyDatasourcePlaybackTest.kt`、`shared/playback/playback-resolver/src/commonTest/kotlin/me/paxton/yanamix/playback/resolver/PlaybackResolverTest.kt`

本次未新增固定超时、重试上限、长度截断、静默 fallback 或伪成功错误处理。

### 5.4 mpv 后端模块骨架

目标：建立 `video-player-backend-mpv` 的 Gradle、source set 和内部边界。

任务：

- 新建 `shared/video-player/video-player-backend-mpv`。
- 更新 `settings.gradle.kts` include 列表。
- 所有依赖版本放入 `gradle/libs.versions.toml`；模块 build file 不硬编码版本。
- commonMain 暴露 `MpvMediaPlayerFactory` 或等价 public factory，只实现 `video-player-api`。
- commonMain 内部定义后端私有边界，例如：
  - `MpvEngine`
  - `MpvCommandAdapter`
  - `MpvEventAdapter`
  - `MpvTrackMapper`
  - `MpvErrorMapper`
  - `MpvMediaLoader`
- androidMain / desktopMain 分别建立平台 mpv engine factory 入口；5.4 阶段允许 native binding 未接入，但必须显式返回错误，不得伪造 fake player 成功。
- desktopMain 先只承载 Windows `--wid` 所需公共 Kotlin 适配；Linux 当前 Stage 6 不提供 runtime、不做测试，不把 Linux surface 策略扩散到上层。
- 落地 mpv / libmpv 分发策略：Android `Paxton-PKJ/libmpv` 自构建 LGPL `gpu-next` native library / ABI、Windows 运行时依赖或打包方式、license 影响和开发机前置条件。Linux 当前 Stage 6 暂不提供 runtime，也不做测试。该策略是 Stage 6 gate，不是普通记录项。
- 5.4 先记录 native 来源：Windows 与 Android 当前验证均使用 `Paxton-PKJ/libmpv` 自构建 LGPL 产物；当前附件包含 `libmpv-lgpl-windows-x86_64.zip`、`libmpv-lgpl-android-arm64-v8a.zip` 与 `libmpv-lgpl-android-armeabi-v7a.zip`，生产接入仍需补 ABI packaging 与设备覆盖记录。
- 桌面生产路径按 Windows `--wid` child window 建模，不使用 libmpv render API 作为当前 Stage 6 Windows 路径。

完成标准：

- `:shared:video-player:video-player-backend-mpv:build` 通过。
- backend-mpv 之外没有 mpv / libmpv / IPC / binding import。
- 缺少 native runtime 时返回显式 `PlayerError.BackendFailure` 或 `MediaLoadFailed`，不伪造 fake player 成功。
- native dependency 来源与 license gate 已记录，且与实际构建配置一致；5.4 阶段允许仅记录来源和显式 runtime gate，实际 native 打包与 release-license 审计仍是后续发布门禁。

#### 5.4 执行留痕

##### 已废弃 / Superseded v1.7（2026-06-10）

状态：5.4 已完成 mpv 后端模块骨架。模块已 include，可执行 targeted tests；native binding 尚未接入，默认平台 engine 会显式返回 `BackendFailure`，不伪造 fake player 成功。

已完成范围：

- 新增 `:shared:video-player:video-player-backend-mpv` 模块。
- `commonMain` 暴露 `MpvMediaPlayerFactory`，实现 Yanamix `MediaPlayerFactory`。
- `commonMain` 建立后端内部边界：`MpvEngine`、`MpvCommandAdapter`、`MpvEventAdapter`、`MpvTrackMapper`、`MpvErrorMapper`、`MpvMediaLoader`。
- `androidMain` / `desktopMain` 建立平台 engine factory 入口；native binding 未接入时统一走显式 unavailable engine。
- 已废弃：Windows profile 记录 desktop render API surface。当前 Windows profile 使用 `Paxton-PKJ/libmpv` 自构建 LGPL Windows x86_64 产物与 `--wid` child-window surface。
- 已废弃：Android profile 记录 `media-kit/libmpv-android-video-build` 产物作为当前路径。media-kit full 可渲染 PGS，但不提供 `gpu-next`。
- 已废弃：Linux profile 记录为当前 Stage 6 不提供 runtime、不做测试，但后续方向为 desktop render API。
- 已废弃：`shared/playback/playback-testing` 的 mpv desktop 测试能力档已切换为 render API surface，不再使用 `DesktopChildWindow` 作为当前 mpv desktop fixture。

##### v1.12（2026-06-11）

状态：5.4 native profile 已按 Stage 6.1 重新验证结论修订。Windows profile 使用 `MpvDesktopRenderBinding.WindowId` 与 `DesktopChildWindow` surface；Android profile 使用 `MpvNativeArtifact.PaxtonPkjLibmpvAndroidLgplGpuNext` 自构建 LGPL `gpu-next` 产物；Linux profile 不提供 runtime 且不声明 surface 能力。

证据：

- ADR：`docs/adr/0017-stage-6-contract-modeling-after-windows-spike.md`、`docs/adr/0018-stage-6-lgpl-native-artifacts-and-renderapi.md`
- Spike report：`docs/spikes/stage-6.1-libmpv-native-render-validation.md`
- 代码：`shared/video-player/video-player-backend-mpv/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/backend/mpv/MpvRuntimeProfile.kt`

验证：

```powershell
.\gradlew.bat :shared:video-player:video-player-backend-mpv:allTests --console=plain
.\gradlew.bat :shared:video-player:video-player-backend-mpv:build --console=plain
.\gradlew.bat :shared:video-player:video-player-backend-mpv:allTests :shared:video-player:video-player-api:allTests :shared:data:allTests --console=plain
```

结果：三条命令均 `BUILD SUCCESSFUL`；backend-mpv `build` 结果为 `BUILD SUCCESSFUL in 17s`，受影响模块测试结果为 `BUILD SUCCESSFUL in 33s`。

证据：

- 模块构建：`shared/video-player/video-player-backend-mpv/build.gradle.kts`
- factory：`shared/video-player/video-player-backend-mpv/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/backend/mpv/MpvMediaPlayerFactory.kt`
- native 来源 profile：`shared/video-player/video-player-backend-mpv/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/backend/mpv/MpvRuntimeProfile.kt`
- 显式 runtime gate：`shared/video-player/video-player-backend-mpv/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/backend/mpv/MpvEngine.kt`
- 验证测试：`shared/video-player/video-player-backend-mpv/src/commonTest/kotlin/me/paxton/yanamix/videoplayer/backend/mpv/MpvMediaPlayerFactoryTest.kt`

### 5.5 Surface、渲染绑定与线程模型

目标：让真实视频帧能在 Compose Player UI 中显示，并明确 libmpv render context、事件线程、UI 主线程和 coroutine / Flow 桥接边界。

任务：

- 审计当前 `PlayerSurface` marker contract 是否足够；若不足，在 `video-player-api` 平台 source set 中增加 backend-neutral surface carrier。
- Android surface 只暴露 Android 平台 surface 语义，不暴露 mpv 类型。
- Desktop surface 只暴露 desktop 平台 child window / canvas 语义，不暴露 mpv 类型。
- Windows Desktop 渲染路径按 ADR-0018 使用 AWT heavyweight child window + `--wid`；计划和实现不能假设 Compose Skia 自带原生 video surface。
- `video-player-ui` 负责创建平台 surface host 并调用 `MediaPlayer.bindSurface` / `unbindSurface`，但不依赖 backend-mpv artifact。
- backend-mpv 负责把公共 surface carrier 转换为 mpv 可用的渲染目标。
- render context 相关调用必须发生在持有 GL/render context 的线程上；mpv event loop / wakeup callback 不直接跨线程调用 render context。
- `MpvEventAdapter` 负责把 libmpv 事件桥到 coroutine / Flow，并明确 dispatcher / scope / cancellation 规则；release 时必须关闭 event loop 与 render resources。
- surface 生命周期必须覆盖：首次 bind、尺寸变化、PlayerScreen 退出 unbind、player release、错误状态释放。

完成标准：

- Android 和 desktop 至少各有一个 surface bind / unbind 测试或可执行冒烟记录。
- PlayerScreen 退出后不会继续持有已释放 surface。
- surface 失败显式进入 `PlayerError.SurfaceBindingFailed`，不静默黑屏。
- event loop、wakeup callback、render thread、Flow collector 的线程边界有实现说明和测试 / 冒烟记录。

#### 5.5 执行留痕

##### v1.8（2026-06-10）

状态：5.5 已完成实现级验证。Android / desktop surface carrier、Compose surface host、backend-mpv surface 生命周期和事件 Flow dispatcher 边界已落地；真实 Android / Windows native engine 冒烟、Windows `--wid` 首帧和真实 wakeup callback 仍按 5.9 阶段门禁验证，不因本记录视为 Stage 6 全量完成。

已完成范围：

- `video-player-api` 在平台 source set 增加 backend-neutral carrier：Android 为 `AndroidPlayerSurface(android.view.Surface)`，desktop 当前 Windows 路径为 `DesktopChildWindowPlayerSurface(java.awt.Component)`；公共 API 不暴露 mpv command / property / event / native handle。
- `video-player-ui` 增加 `PlayerSurfaceHost` expect/actual：Android 使用 `SurfaceView` 创建 Android surface，desktop 使用 AWT heavyweight child window carrier；UI 只调用 `MediaPlayer.bindSurface` / `unbindSurface`，不依赖 `video-player-backend-mpv`。
- `VideoPlayerUi` 把平台 surface host 放入播放区域，并把 surface bind / unbind 失败显式显示为 `PlayerError.SurfaceBindingFailed`，不静默黑屏。
- `video-player-backend-mpv` 校验 surface descriptor 与当前 runtime capabilities；unsupported / unknown surface 会在调用 engine 前失败并进入 `SurfaceBindingFailed`。
- `MpvMediaPlayer` 管理 active surface handle：首次 bind、尺寸变化导致的二次 bind、显式 unbind、player release 都会走清晰的 bind / unbind / release 顺序。
- `MpvEventAdapter` 使用可注入 dispatcher 将 engine event Flow 与 collector 隔离；event bridge 不在 render target dispatcher 内执行。

验证：

- Windows Gradle 命令：

```powershell
.\gradlew.bat :shared:video-player:video-player-api:allTests :shared:video-player:video-player-ui:allTests :shared:video-player:video-player-backend-mpv:allTests --console=plain
.\gradlew.bat :shared:video-player:video-player-backend-mpv:allTests :shared:video-player:video-player-api:compileAndroidMain :shared:video-player:video-player-ui:compileAndroidMain :shared:video-player:video-player-backend-mpv:compileAndroidMain --console=plain
```

- 结果：两组命令均 `BUILD SUCCESSFUL`。
- 测试证据：`shared/video-player/video-player-backend-mpv/src/commonTest/kotlin/me/paxton/yanamix/videoplayer/backend/mpv/MpvSurfaceBindingTest.kt` 覆盖 Android / desktop surface bind / unbind、unknown surface、unsupported host、二次 bind 前解绑、release 前解绑、surface bind failure；`MpvEventAdapterTest.kt` 覆盖 dispatcher 注入的 Flow 桥接。

### 5.6 媒体加载、headers、source/track 控制与 transcode seek

目标：让 `PlayerMedia` 的真实信息进入 mpv，而不是只调用一个 URL。

任务：

- `load(media)` 选择当前 source，并把 `PlayerMediaSource.requiredHttpHeaders` 转成 mpv 请求 headers。
- 支持 direct source 与 transcoded source；source 选择使用 `PlayerMediaSource.delivery` 与 resolver 排序结果，不在 backend 内重新写 Emby 业务规则。
- 外挂字幕 URL 通过 mpv 可观测命令或配置加载，并保留语言、displayName、forced/external 信息；必须验证字幕 HTTP 请求也携带 Emby 鉴权 header，否则记录缺口并补 datasource / backend 方案。
- 内封音轨/字幕/视频轨从 mpv track list 映射回 `PlayerTracks` 与 `SelectedTrackState`。
- `selectAudioTrack`、`selectSubtitleTrack`、`selectVideoTrack`、`selectSource` 映射到 mpv 命令；不支持的能力返回 `PlayerError.UnsupportedOperation`。
- direct source 的 `seek` 支持真实 seek，完成后发布明确 position / seek 语义，不把任意 position jump 当作 seek。
- HLS/transcode source 的 `seek` 作为独立路径验证：如果 mpv 本地 seek 只能命中已转码范围，或 Emby 需要 `startTimeTicks` 重新起转码，则 `seek` 必须重新走 PlaybackInfo / TranscodingUrl 协商，不假设 mpv seek 透明可用。
- `setPlaybackSpeed` 使用 `PlaybackSpeed`，非法 speed 已由 API 构造约束处理，backend 不新增额外无依据范围限制。

完成标准：

- 单元测试用 fake mpv engine 断言 headers、URL、subtitle、track/source/speed/seek 命令被正确发送。
- 真实 Emby direct 与 HLS/transcode 至少各完成一次 load/play 冒烟。
- HLS/transcode seek 的可行路径已验证并记录：本地 seek 可用，或重新协商 URL 可用。
- 外挂字幕 URL 鉴权 header 已验证，或记录为阻塞项并不得标记完整字幕通过。
- 音轨/字幕切换效果可观察，失败时显式错误。

#### 5.6 执行留痕

##### v1.9（2026-06-10）

状态：5.6 已完成实现级 command-plan 验证。`PlayerMediaSource` 的 URL、delivery、requiredHttpHeaders、source tracks 与 external subtitle 信息已进入 `video-player-backend-mpv` 内部 mpv 请求模型；source/track/speed/seek 命令已通过 fake engine 测试验证。真实 Android / Windows native engine 的 direct/HLS load-play、外挂字幕真实 HTTP header、HLS/transcode seek 可行路径仍按 5.9 与阶段级门禁验证，不能因本记录标记为完整真实播放通过。

已完成范围：

- `MpvLoadRequest` / `MpvSeekRequest` / `MpvTrackSelection` / `MpvSubtitleSelection` / `MpvSourceSelection` 作为 backend-mpv 内部请求模型承载 mpv 命令输入；公共 `video-player-api` 未暴露 mpv command / property。
- `MpvMediaLoader.load(media)` 使用 resolver 已排序的第一个 source 作为当前 source，并把 `PlayerMediaSource.requiredHttpHeaders`、`delivery`、container、mimeType、tracks 传入 mpv load request；backend 不重新写 Emby source 选择规则。
- external subtitle URL 被转换为 `MpvExternalSubtitle`，保留 language、displayName、forced/external，并携带当前 source 的 required headers；真实 subtitle HTTP 请求是否确实带 header 仍需 native request 观察验证。
- `selectAudioTrack`、`selectSubtitleTrack`、`selectVideoTrack`、`selectSource` 映射到内部 mpv selection request；对应能力不支持时返回 `PlayerError.UnsupportedOperation`，并在调用 engine 前失败。
- `selectSource` 会为目标 source 重新构建 load request，保留 transcode source 的 HLS URL、delivery 和 headers，并发布 `SourceChanged` / `TracksChanged`。
- `seek` 在已加载 source 上发送 `MpvSeekRequest`，携带当前 sourceId 与 direct/transcoded delivery；成功后发布 `PositionChanged` 与明确的 `SeekCompleted`。HLS/transcode seek 当前仅完成请求语义验证，真实 seek 或重新协商 URL 仍未完成。
- `setPlaybackSpeed` 直接使用 API 层 `PlaybackSpeed` 值，backend 未新增额外速率范围限制。
- `MpvTrackMapper` 增加 mpv observed track list 到 `PlayerTracks` / `SelectedTrackState` 的映射测试，覆盖 video/audio/subtitle 与 external subtitle 元数据。

验证：

- Windows Gradle 命令：

```powershell
.\gradlew.bat :shared:video-player:video-player-backend-mpv:allTests --console=plain
```

- 结果：`BUILD SUCCESSFUL`。
- 测试证据：`shared/video-player/video-player-backend-mpv/src/commonTest/kotlin/me/paxton/yanamix/videoplayer/backend/mpv/MpvMediaLoadingAndControlTest.kt` 覆盖 headers、URL、direct/transcoded delivery、external subtitle metadata/header、track/source/speed/seek command request、unsupported capability error、empty source load failure 与 track mapper 映射。
- 保护逻辑检查：本批次未新增无依据超时、重试、文本截断、条数上限、静默 fallback 或隐藏降级；新增的 no source / no loaded media / unknown track-source / unsupported capability 分支均为显式契约错误。

### 5.7 mpv 事件映射与播放上报

> v1.10：本节实现级验证已完成。`MpvEngineEvent` 增加 backend-neutral 原始事件模型，由 `MpvEventAdapter` 映射到 `PlayerEvent`；`PlayerPlaybackEventBridge` 继续复用 Stage 5 `PlaybackUseCase` / `PlaybackSessionManager` 上报链路，并补齐 `PlaybackProgressReport.isPaused -> Emby PlaybackProgressInfo.IsPaused`。本批次未接入显式 `DELETE /Videos/ActiveEncodings`，原因仍沿用 5.3 结论：需要真实 mpv stop/release 与转码链路验证顺序、幂等性和参数来源后再接入。

目标：把 mpv 真实事件转换为 Yanamix `PlayerEvent`，并保持 Stage 5 上报策略。

任务：

- 映射状态：Idle / Loading / Ready / Buffering / Playing / Paused / Stopped / Completed / Error / Released。
- 映射 position / duration / buffered position。
- 映射 buffering 状态，不用 buffering 伪装 play/pause。
- 映射 tracks changed 与 selected track changed。
- 映射 mpv error / end-file reason 到 `PlayerError`。
- `MpvEventAdapter` 的事件循环、wakeup callback、Flow emit、collector dispatcher 必须有明确线程模型，不在 render context 线程执行阻塞上报逻辑。
- 补齐 pause checkpoint：mpv paused 状态应驱动 `PlaybackUseCase.reportProgress(..., PauseCheckpoint)` 或现有等价入口。
- 补齐 `IsPaused` reporter 字段需要的 data flow；如果现有 datasource report model 不足，按中变更新 ADR / stage plan revision 后再扩展。
- 补齐 seek 语义：优先使用 mpv 明确 seek / playback restart 事件或命令路径，不做无依据 position jump 推断。
- completed / stopped / release 路径必须最终触发 Stage 5 `reportStop`，已 started session 才上报 stop。
- `reportStopped` 与转码释放 DELETE 的调用顺序必须按 5.3 协议核对结果执行，并保证重复 stop / release 不伪造成功或吞掉真实错误。

完成标准：

- fake mpv engine 事件测试覆盖 playing、pause、seek、buffering、completed、error。
- Stage 5 的 `PlaybackReportingPolicy` 测试继续通过，mpv progress 事件不会绕过中央限频。
- `IsPaused` / pause checkpoint 有 datasource reporter 请求测试或明确延期记录。
- event loop / wakeup callback 到 Flow 的线程桥接有测试或真实冒烟记录。

完成记录：

- 代码证据：`shared/video-player/video-player-backend-mpv/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/backend/mpv/MpvEngine.kt`、`MpvEventAdapter.kt`、`MpvMediaPlayer.kt`。
- 上报证据：`shared/feature/player/src/commonMain/kotlin/me/paxton/yanamix/feature/player/PlayerPlaybackEventBridge.kt`、`shared/playback/playback-session/src/commonMain/kotlin/me/paxton/yanamix/playback/session/DefaultPlaybackSessionManager.kt`、`datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/EmbyPlaybackReporter.kt`。
- 测试证据：`MpvEventAdapterTest.kt` 覆盖 raw mpv state / position / buffering / tracks / seek / completed / error 映射与 `MediaPlayer.state` 同步；`PlayerPlaybackEventBridgeTest.kt` 覆盖 pause checkpoint `isPaused=true`；`PlaybackSessionManagerTest.kt` 与 `RealPlaybackUseCaseTest.kt` 覆盖 `isPaused` 透传；`EmbyPlaybackReporterTest.kt` 覆盖 `IsPaused` 请求体。
- 验证命令：`.\gradlew.bat :shared:video-player:video-player-backend-mpv:allTests :shared:feature:player:allTests :shared:playback:playback-session:allTests :shared:data:allTests :datasource:emby:allTests :datasource:datasource-api:allTests`。
- 验证结果：`BUILD SUCCESSFUL`。
- 保护逻辑检查：本批次未新增无依据固定超时、重试上限、长度截断、条数上限、静默 fallback 或伪成功错误处理；新增 `isPaused` 为显式 report 字段扩展，默认 `false` 仅表示非暂停 progress。

### 5.8 DI 与应用接线

> v1.11：完成 DI 与应用接线。正式 app 入口默认注入 `MpvMediaPlayerFactory`，preview/test 仍通过无参 `YanamixApp()` 与 `fakePlayerBackendModule` 使用 fake 后端；backend-mpv 依赖只出现在 app 入口层。

目标：让正式 app 使用 mpv 后端，同时保留 fake 后端用于测试和 preview。

任务：

- app 入口 DI 引入 `video-player-backend-mpv` factory。
- debug/test/preview 装配仍可选择 fake backend。
- `shared:data` 获取当前 `MediaPlayerFactory.capabilities` 或扩展 profile 时不关心具体后端类型。
- `feature/player` 不出现 backend-mpv、mpv、Emby DTO、resolver/session 直接依赖。
- `app/android-mobile`、`app/android-tv`、`app/desktop` 只做后端 factory 注入，不承载 mpv 命令、PlaybackInfo 决策或播放业务。

完成标准：

- 正式运行默认 mpv backend。
- 测试和 preview 可继续使用 fake backend。
- 边界搜索没有具体后端 import 泄漏。

完成记录：

- 代码证据：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt` 新增可注入的 `playerBackendModule`，默认仍为 `fakePlayerBackendModule`；`shared/video-player/video-player-backend-mpv/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/backend/mpv/MpvPlayerBackendModule.kt` 只对外暴露 `MediaPlayerFactory` 绑定 module，不把 mpv 命令或 native 类型暴露给 feature / data / playback。
- App 接线证据：`app/android-mobile/src/main/kotlin/me/paxton/yanamix/MainActivity.kt`、`app/android-tv/src/main/kotlin/me/paxton/yanamix/MainActivity.kt`、`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt` 正式入口传入 `mpvPlayerBackendModule()`；Compose Preview 继续调用无参 `YanamixApp()` 使用 fake。
- 构建证据：`app/android-mobile/build.gradle.kts`、`app/android-tv/build.gradle.kts`、`app/desktop/build.gradle.kts` 仅在 app 入口层依赖 `:shared:video-player:video-player-backend-mpv`。
- 测试证据：`shared/app-shell/src/commonTest/kotlin/me/paxton/yanamix/appshell/PlayerBackendModuleTest.kt` 覆盖 fake 默认 module 与自定义 factory module 替换。
- 验证命令：`.\gradlew.bat :shared:app-shell:allTests :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin --console=plain` 与 `.\gradlew.bat :shared:video-player:video-player-backend-mpv:allTests --console=plain`，结果均为 `BUILD SUCCESSFUL`。
- 边界扫描：`rg "video-player-backend-mpv|backend\.mpv|mpv|Mpv|datasource\.emby|playback-resolver|playback-session" shared\feature shared\data shared\video-player\video-player-ui app -g "*.kt" -g "*.kts"`；命中仅为 app 入口选择、既有 test fixture 与允许的 datasource app 入口导入。
- 保护逻辑检查：本批次未新增超时、重试上限、长度截断、条数上限、静默 fallback 或伪成功错误处理。

#### v1.13 Windows desktop native engine 实现留痕

状态：Windows desktop backend 已从 unavailable 工厂切换为 `WindowsMpvEngineFactory`，真实播放冒烟、安装包 DLL 分发和发布 packaging 策略仍按 5.9 门禁补齐。

完成范围：

- `DesktopMpvPlatform` 在 Windows 返回 native `WindowsMpvEngineFactory`；Linux 和 unsupported desktop 仍显式 unavailable。
- `WindowsMpvEngine` 使用 JNA 调用 libmpv client API，绑定 `DesktopChildWindowPlayerSurface` 的 AWT HWND 到 `wid`，并应用 Stage 6.1 验证过的 Windows `gpu-next` / D3D11 / `d3d11va` 基础配置。
- native runtime 加载顺序为显式系统属性 `yanamix.mpv.windows.dll`、Stage 6.1 spike worktree runtime、JNA library path；全部失败时返回显式 backend failure，不伪造成功。
- 由于当前 `PlayerRoute` 在 `VideoPlayerUi` surface 出现前调用 `load` / resume `seek`，Windows engine 会把 load 与早期 seek 记录为 pending，在 `bindSurface` 和 mpv `file-loaded` 后执行；后续真实失败仍通过 mpv event 暴露为 `PlayerError`。
- `PlayerRoute` 不再把 `MediaPlayer.load` 失败固定覆盖成“加载媒体失败”，而是展示 `PlayerError.message`，便于定位 native runtime、surface 或媒体加载错误。
- `http-header-fields` 使用 mpv string-list 转义，避免 header value 中的 comma/backslash 破坏列表解析。

证据：

- 代码：`shared/video-player/video-player-backend-mpv/src/desktopMain/kotlin/me/paxton/yanamix/videoplayer/backend/mpv/WindowsMpvEngine.kt`、`WindowsMpvNativeApi.kt`、`DesktopMpvPlatform.kt`、`shared/feature/player/src/commonMain/kotlin/me/paxton/yanamix/feature/player/PlayerRoute.kt`。
- 测试：`shared/video-player/video-player-backend-mpv/src/desktopTest/kotlin/me/paxton/yanamix/videoplayer/backend/mpv/WindowsMpvEngineTest.kt` 覆盖 Windows factory、pending load 到 surface bind、play-before-bind 暂停状态、header 转义和 libmpv load 失败显式错误。
- 验证命令：`.\gradlew.bat :shared:video-player:video-player-backend-mpv:compileKotlinDesktop --console=plain` 与 `.\gradlew.bat :shared:video-player:video-player-backend-mpv:allTests --console=plain`。
- 验证结果：`BUILD SUCCESSFUL`。
- 保护逻辑检查：未新增固定失败超时、固定重试、长度截断、条数上限、静默 fallback 或伪成功错误处理；`mpv_wait_event(0.0)` 仅用于 libmpv wakeup callback 后的非阻塞事件队列 drain，不作为播放准备超时或失败判定。

#### v1.14 Windows runtime discovery 修复留痕

状态：修复 Windows 播放时报 `Windows libmpv runtime could not be loaded.` 但无法看到具体候选路径的问题；真实播放冒烟和安装包 DLL 分发仍按 5.9 门禁补齐。

问题：

- v1.13 默认只按 `user.dir/shared/video-player/video-player-backend-mpv/build/spike-runtime/native/windows/self-built-lgpl-x86_64/bin/libmpv-2.dll` 查找 worktree runtime。
- 当 desktop app 从 `app/desktop` 或其他子目录启动时，`user.dir` 不一定是 worktree 根目录，导致默认 worktree runtime 路径失配。
- `PlayerRoute` 只展示 `PlayerError.message`，会把包含候选路径和底层 JNA 错误的 `cause` 留在内部，不利于定位。

修复范围：

- `JnaWindowsMpvNativeApiProvider` 对显式系统属性支持文件或目录形式；目录形式会尝试 `libmpv-2.dll` 和 `mpv-2.dll`。
- 默认 worktree runtime discovery 从 `user.dir` 向上查找祖先目录下的 Stage 6.1 `self-built-lgpl-x86_64/bin/libmpv-2.dll`，适配 `app/desktop` 等子目录启动。
- 所有 candidate 加载失败仍被记录到最终 initialization failure cause；没有静默成功、默认成功或隐藏降级。
- `PlayerRoute` 对播放器错误展示 `message + cause`，便于看到具体 DLL 路径、JNA load error 和配置提示。

证据：

- 本机 DLL 检查：`LoadLibrary` 和 `mpv_client_api_version` / `mpv_create` 对 `shared/video-player/video-player-backend-mpv/build/spike-runtime/native/windows/self-built-lgpl-x86_64/bin/libmpv-2.dll` 均成功。
- 测试：`WindowsMpvEngineTest.defaultRuntimeDiscoverySearchesAncestorsOfUserDir` 覆盖从 `app/desktop` 子目录向上发现 worktree runtime。
- 验证命令：`.\gradlew.bat :shared:video-player:video-player-backend-mpv:allTests :shared:feature:player:allTests --rerun-tasks --console=plain`。
- 验证结果：`BUILD SUCCESSFUL`。
- 保护逻辑检查：未新增固定失败超时、固定重试、长度截断、条数上限、静默 fallback 或伪成功错误处理；祖先目录查找是有限的文件系统父链遍历，不作为播放准备失败判定。

#### v1.15 Windows JNA event structure 修复留痕

状态：修复 Windows 播放首帧后 event loop 崩溃，用户堆栈为 `Exception reading field 'eventId' in class ... JnaMpvEvent`，底层原因为 JNA `Structure` 无法访问 Kotlin top-level private structure class。

问题：

- `JnaMpvEvent`、`JnaMpvEventProperty`、`JnaMpvEventEndFile` 原为 top-level private class。
- JNA `Structure` 在 `read()` / layout 推导时通过反射读取字段；即使字段是 `@JvmField public`，外部 JNA class 仍不能访问非 public class 的成员。
- `WindowsMpvEngine.consumeWakeups` 只捕获 `RuntimeException`，而 JNA `Structure` 会把该类反射失败包装为 `java.lang.Error`，导致 coroutine event loop 直接崩溃。

修复范围：

- 将三个 JNA event structure class 调整为 backend 内部可访问 class，保持在 `video-player-backend-mpv` 模块内，不暴露到公共 API。
- `consumeWakeups` 对 JNA event decoding 的非 `VirtualMachineError` 级 `Error` 显式转成 `MpvEngineEvent.Error`，避免事件线程无声退出；根因仍通过 `PlayerError` 暴露，不伪造成功。
- 补充 `jnaMpvEventStructureCanReadLibmpvEventFields` 单元测试，直接构造 native memory 验证 `eventId` / `error` / `replyUserdata` 可读。

证据：

- 验证命令：`.\gradlew.bat :shared:video-player:video-player-backend-mpv:allTests --rerun-tasks --console=plain`。
- 验证结果：`BUILD SUCCESSFUL`。
- 保护逻辑检查：未新增固定失败超时、固定重试、长度截断、条数上限、静默 fallback 或伪成功错误处理；event decoding error 会作为显式播放器错误暴露。

#### v1.16 Windows 黑屏与 mpv 日志可观测性修复留痕

状态：修复 Windows 播放页进入后只显示黑色 child-window 且终端没有 mpv 日志的问题。

问题：

- 生产 `WindowsMpvEngine` 只 drain 普通 mpv event/property，没有调用 `mpv_request_log_messages`，因此 VO 初始化、解码、网络和 `loadfile` 失败不会出现在终端；这与 Stage 6.1 Windows spike 的验证方式不一致。
- 播放页 `load()` 成功后默认停在 Ready，由用户手动点播放；但 Windows `--wid` 使用 AWT heavyweight child window，`SwingPanel` 会覆盖 Compose overlay，黑色画布可能遮住播放按钮和状态文字。
- 在上述组合下，真实播放没有启动或 VO 初始化失败时，用户只能看到黑屏，且缺少 mpv 侧证据。

修复范围：

- `WindowsMpvNativeApi` 增加 `mpv_request_log_messages` 和 `MPV_EVENT_LOG_MESSAGE` / `mpv_event_log_message` JNA 映射。
- `WindowsMpvEngine.initialize` 按 spike 结论请求 `info` 级 mpv 日志；log-message event 输出为 `[Yanamix mpv][level][prefix] message`。
- `PlayerRoute` 在 `load` / resume seek 成功后调用 `play()`，让从媒体库进入播放页即进入真实播放路径。
- `VideoPlayerUi` 将 surface 与控制区改为上下布局，控制区不再绘制在 AWT `SwingPanel` 上层，避免 Windows child-window 遮挡。

证据：

- 单元测试新增 `initializeRequestsMpvLogMessagesBeforeInitialize` 与 `jnaMpvLogMessageStructureCanReadLibmpvLogFields`。
- 验证命令：`.\gradlew.bat :shared:video-player:video-player-backend-mpv:allTests :shared:feature:player:allTests :app:desktop:compileKotlin --rerun-tasks --console=plain`。
- 保护逻辑检查：未新增固定失败超时、固定重试、长度截断、条数上限或静默 fallback；日志订阅失败会作为明确初始化错误暴露，正常成功路径会输出 mpv 原生日志。

#### v1.17 Windows `--wid` 初始化时序修复留痕

状态：修复 Windows 播放有声音但无视频画面的问题，用户提供的 mpv 日志包含 `unable to create window!`、`Failed initializing any suitable GPU context!`、`Video: no video`。

问题：

- Stage 6.1 Windows spike 的通过顺序是：创建 HWND -> `set_option wid=<HWND>` -> `mpv_request_log_messages` / observe -> `mpv_initialize` -> `loadfile`。
- 生产 engine 在 `PlayerRoute.load()` 阶段已经执行 `mpv_initialize()`，但此时 Compose/Swing surface 尚未创建；之后 `bindSurface()` 才设置 `wid`。
- 对 Windows `vo=gpu-next` 的 `--wid` child-window 路径来说，VO 初始化时没有可用 window id 会触发 `vo/gpu-next/win32 unable to create window!`，音频仍可能继续播放。

修复范围：

- `WindowsMpvEngine.initialize()` 只创建 libmpv handle 并设置非 surface 初始化选项，不再立即执行 core `mpv_initialize()`。
- `bindSurface()` 在拿到 HWND 后先写入 `wid`，再执行 property observe、`mpv_request_log_messages("info")`、`mpv_initialize()` 和 wakeup event loop 启动。
- 如果在 surface bind 前已经 `load()` / `play()`，请求继续按 pending load 与 desired pause 状态保存，surface bind 后按正确时序执行。
- 补充 `bindSurfaceSetsWidAndRequestsLogsBeforeCoreInitialize` 单元测试，验证 `option:wid` 与 `request-log:info` 均发生在 core `initialize` 之前。

证据：

- 用户日志：`[Yanamix mpv][error][vo/gpu-next/win32] unable to create window!`。
- 验证命令：`.\gradlew.bat :shared:video-player:video-player-backend-mpv:allTests :shared:feature:player:allTests :app:desktop:compileKotlin --rerun-tasks --console=plain`。
- 保护逻辑检查：未新增固定失败超时、固定重试、长度截断、条数上限或静默 fallback；初始化失败仍显式暴露为播放器错误。

#### v1.18 Windows hidden child-window surface 修复留痕

状态：继续修复 Windows 播放页控制组件可见但视频区域全黑的问题，用户确认 v1.17 后仍输出 `vo/gpu-next/win32 unable to create window!`。

问题：

- v1.17 已保证 `wid` 早于 `mpv_initialize()`，但 `DesktopPlayerSurfaceHost` 在 `JPanel.addNotify()` 和 resize 阶段会过早发布 surface。
- AWT `component.isDisplayable` 只表示 native peer 已创建，不保证 `Canvas` 已经附着到可见窗口；`--wid` 绑定到尚未 showing 的 child HWND 时，Windows `gpu-next` 仍可能无法创建 VO window。
- Spike 通过路径是在可见窗口中绑定 HWND，而不是仅有 displayable peer。

修复范围：

- `DesktopPlayerSurfaceHost` 只在 child `Canvas` 同时满足 `isDisplayable`、`isShowing`、宽高为正时发布 `PlayerSurfaceRequest`。
- surface 发布监听 child `componentShown`、`componentResized` 和 hierarchy showing 变化；`addNotify()` 后使用 AWT event queue 的下一轮布局事件重新检查，不使用固定时间等待。
- `JnaWindowsHwndProvider` 增加 `isShowing` 检查，避免 backend 绑定 hidden child window 并把问题伪装成 mpv VO 失败。

证据：

- 用户日志：`[Yanamix mpv][error][vo/gpu-next/win32] unable to create window!` 在 v1.17 后仍出现。
- 验证命令：`.\gradlew.bat :shared:video-player:video-player-backend-mpv:allTests :shared:feature:player:allTests :app:desktop:compileKotlin --rerun-tasks --console=plain`。
- 保护逻辑检查：未新增固定失败超时、固定重试、长度截断、条数上限或静默 fallback；只根据 AWT surface 可见性事件发布可绑定 surface。

#### v1.19 Surface-ready autoplay 修复留痕

状态：修复播放器控制器还没出现时已经有视频声音的问题。

问题：

- `PlayerRoute` 在 `PlaybackUseCase.prepare`、`MediaPlayer.load` 和 resume seek 完成后立即调用 `play()`。
- 对 desktop mpv 来说，此时 `VideoPlayerUi` 还没进入 composition，`SwingPanel` child window 和控制器都尚未创建；音频会先启动，视频 surface 仍等待后续绑定。
- 该时序也会放大 Windows `--wid` 绑定过早或绑定失败时的黑屏体验。

修复范围：

- `PlayerRoute` 准备阶段只负责 `load` 与 resume seek，成功后设置 `prepared/player` 进入播放器 UI。
- `VideoPlayerUi` 收到 `PlayerEvent.SurfaceChanged(handle != null)` 后只触发一次自动 `play()`。
- 若 surface bind 或 play 失败，错误仍通过播放器错误状态展示，不静默回退。

证据：

- 用户反馈：播放器控制器还没出现时，已经有视频的声音。
- 验证命令：`.\gradlew.bat :shared:video-player:video-player-backend-mpv:allTests :shared:feature:player:allTests :app:desktop:compileKotlin --rerun-tasks --console=plain`。
- 保护逻辑检查：未新增固定失败超时、固定重试、长度截断、条数上限或静默 fallback；自动播放触发点改为明确的 surface bound event。

#### v1.20 Windows `wid` native int64 option 修复留痕

状态：继续修复 Windows `vo/gpu-next/win32 unable to create window!`。

问题：

- `wid` 是 libmpv 的窗口句柄 option，native API 类型为 `MPV_FORMAT_INT64`。
- 生产后端原先使用 `mpv_set_option_string("wid", hwnd.toString())`，虽然返回值可被 fake 测试覆盖，但真实 HWND 应走 native integer option 路径，避免字符串解析和句柄语义不一致。

修复范围：

- `WindowsMpvNativeApi` 增加 `mpv_set_option` JNA binding，并通过 `LongByReference` 写入 `MPV_FORMAT_INT64`。
- `WindowsMpvEngine.bindSurface()` 在 core initialize 前用 INT64 option 写入 `wid`。
- `WindowsMpvEngineTest` 记录并断言 `wid` 经 INT64 option 设置，避免回退到字符串路径。

证据：

- 用户日志：v1.18 / v1.19 后仍输出 `vo/gpu-next/win32 unable to create window!`。
- 验证命令：`.\gradlew.bat :shared:video-player:video-player-backend-mpv:allTests :shared:feature:player:allTests :app:desktop:compileKotlin --rerun-tasks --console=plain`。
- 保护逻辑检查：未新增固定失败超时、固定重试、长度截断、条数上限或静默 fallback；这是 native option 类型修正。

#### v1.21 Video surface layout height 修复留痕

状态：继续修复 Windows `vo/gpu-next/win32 unable to create window!`。

问题：

- backend 诊断日志显示 `bind --wid hwnd=48762302 displayable=true showing=true size=944x47 preferred=944x47 coreInitialized=false`。
- 这说明 HWND、showing 状态和初始化顺序已经成立，但播放器 UI 控制区按内容高度占用了几乎全部垂直空间，导致传给 mpv 的 child window 只有 47px 高。
- Windows `gpu-next` 在该极小 child window 上仍无法创建 VO，表现为音频可播、视频 `Video: no video`。

修复范围：

- `VideoPlayerUi` 将控制区改为与视频区共同按比例分配高度。
- 控制区开启垂直滚动，避免媒体选择、标题、时间线和按钮按内容高度继续挤压视频 surface。
- 视频 surface 不再被控制器压缩到几十像素。

证据：

- 用户日志：`size=944x47 preferred=944x47` 后仍输出 `vo/gpu-next/win32 unable to create window!`。
- 验证命令：`.\gradlew.bat :shared:video-player:video-player-backend-mpv:allTests :shared:feature:player:allTests :app:desktop:compileKotlin --rerun-tasks --console=plain`。
- 保护逻辑检查：未新增固定失败超时、固定重试、长度截断、条数上限或静默 fallback；这是 UI 布局尺寸约束修复。

#### v1.22 Windows SDR subtitle profile 修复留痕

状态：修复《星际穿越》播放测试中字幕位置/亮度渲染不正确，且字幕未按 SDR 功能渲染的问题。

问题：

- 用户明确当前 Windows 系统 HDR 关闭。
- 生产 Windows mpv 初始配置仍采用 HDR passthrough 倾向配置：`target-colorspace-hint=yes`、`hdr-compute-peak=no`。
- 该配置与 Stage 6.1 SDR spike profile 不一致，可能导致 `blend-subtitles=no`、`sub-hdr-peak=sdr`、`image-subs-hdr-peak=sdr` 的实际输出效果不符合 SDR 渲染预期。

修复范围：

- Windows 默认 profile 改为 SDR tone-map：`target-prim=bt.709`、`target-trc=gamma2.2`、`tone-mapping=bt.2390`、`tone-mapping-param=0.25`、`gamut-mapping-mode=perceptual`、`hdr-compute-peak=yes`、`hdr-contrast-recovery=0.25`。
- 保留字幕 SDR 相关 option：`blend-subtitles=no`、`sub-hdr-peak=sdr`、`image-subs-hdr-peak=sdr`。
- 补充 `windowsInitialOptionsUseSdrToneMappingProfile` 单元测试，避免配置回退。

证据：

- 用户反馈：系统 HDR 关闭；字幕位置渲染不正确，且字幕没有使用 SDR 功能渲染。
- 验证命令：`.\gradlew.bat :shared:video-player:video-player-backend-mpv:allTests :shared:feature:player:allTests :app:desktop:compileKotlin --rerun-tasks --console=plain`。
- 保护逻辑检查：未新增固定失败超时、固定重试、长度截断、条数上限或静默 fallback；这是按当前真实 HDR 状态选择 Windows 默认 mpv profile。

#### v1.23 Windows PGS subtitle coordinate / SDR snapshot 修复留痕

状态：继续修复《星际穿越》播放测试中字幕位置和显色不正确的问题。

问题：

- 用户复测 v1.22 后字幕位置依然不正常，字幕显色依然不正确。
- 本次用户日志显示实际进入 mpv 的视频为 `h264 [Main] 1920x1080 23.976 fps`，而 Stage 6.1 通过的 Windows spike 记录为 `VO: [gpu-next] 3840x2160 d3d11[p010]` 且默认 PGS 字幕 `sid=3`。
- 生产路径没有输出 spike 中的 `option_snapshot`，无法直接确认 `blend-subtitles`、`sub-hdr-peak`、`image-subs-hdr-peak`、`sid`、`sub-visibility` 等实际值。
- 嵌入式播放器默认读取用户 `mpv.conf` 会让 Yanamix profile 被本机全局配置覆盖，导致同一媒体与 spike profile 行为不一致。

修复：

- Windows mpv 初始 option 首项设置 `config=no`，生产播放器不继承用户 `mpv.conf`。
- 将 `blend-subtitles` 从 `no` 改为 `video`，让字幕在视频色彩管理路径中混合，使 `sub-hdr-peak=sdr` / `image-subs-hdr-peak=sdr` 对 HDR→SDR 字幕渲染有可验证效果。
- 增加 `image-subs-video-resolution=yes`，用于处理视频被转码/缩放到 1080p 时 PGS 图形字幕仍按原始画布坐标定位造成的位置异常。
- 增加 `mpv_get_property_string` JNA 绑定，并在 `after-initialize`、`file-loaded`、`video-reconfig` 输出 `option_snapshot`，包含 `blend-subtitles`、`sub-hdr-peak`、`image-subs-hdr-peak`、`image-subs-video-resolution`、`sid`、`sub-visibility`、`vo-configured` 与视频色彩参数。

验证：

- `WindowsMpvEngineTest.windowsInitialOptionsUseSdrToneMappingProfile` 覆盖 `config=no`、`blend-subtitles=video`、`image-subs-video-resolution=yes`。
- 真实复测时日志应出现 `option_snapshot`，其中 `blend-subtitles=video`、`sub-hdr-peak=sdr`、`image-subs-hdr-peak=sdr`、`image-subs-video-resolution=yes`，并可核对 `sid` 是否为预期字幕轨。

保护逻辑检查：未新增固定失败超时、固定重试、长度截断、条数上限、静默 fallback 或伪成功状态；`config=no` 是嵌入式播放器配置隔离，不改变正常成功路径。

#### v1.24 Emby PlaybackInfo server-side subtitle burn-in 修复留痕

状态：修复 PGS 字幕仍然位置异常、颜色异常的问题根因：当前播放源已不是 mpv 原生字幕渲染，而是 Emby 生成的带字幕画面的转码视频。

问题：

- 用户复测 v1.23 后仍异常。
- 用户日志显示 `sid=no`、`secondary-sid=no`，且 mpv `cplayer` 只列出 Video / Audio，没有列出任何 `Subs --sid=...`。
- 用户日志显示当前视频为 `h264 [Main] 1920x1080`，色彩参数为 `bt.709` / `bt.1886`；这与 Stage 6.1 spike 中 `3840x2160 d3d11[p010]` 且 `sid=3` 的内封 PGS 验证路径不同。
- 因此截图中的字幕不是 mpv 正在渲染的字幕轨，而是服务端已合成到视频帧里的字幕；`blend-subtitles`、`sub-hdr-peak`、`image-subs-hdr-peak` 无法改变已烧录进视频的字幕位置或颜色。

修复：

- `EmbyPlaybackInfoRequestDto` 请求体显式设置 `SubtitleStreamIndex=-1`。
- 该值表示不让 Emby 在 PlaybackInfo 阶段选择服务端字幕流；Yanamix 的字幕策略仍是由 mpv 对内封/外挂字幕进行原生渲染。
- 保留 DeviceProfile 中 PGS `Embed` 能力声明，不请求 `Encode` / burn-in。

验证：

- `EmbyDatasourcePlaybackTest.playbackMapsDirectStreamResponse` 断言 PlaybackInfo 请求体包含 `SubtitleStreamIndex=-1`。
- 真实复测时，mpv 日志应重新出现 `Subs --sid=...`，`option_snapshot` 中 `sid` 不应保持 `no`；视频也不应因为字幕默认选择被迫进入带烧录字幕的 H.264 转码路径。

保护逻辑检查：未新增固定失败超时、固定重试、长度截断、条数上限、静默 fallback 或伪成功状态；这是 PlaybackInfo 字幕选择语义修正，不改变错误处理路径。

#### v1.25 Emby PlaybackInfo query/body subtitle burn-in 修复留痕

状态：继续修复 PGS 仍被服务端烧录的问题。v1.24 后用户复测日志仍显示 `sid=no`、无 `Subs --sid=...`，且当前播放源仍是 `h264 1920x1080` 转码视频。

问题：

- `SubtitleStreamIndex=-1` 只写入 PlaybackInfo body 后，当前服务端协商结果仍可能选择带烧录字幕的转码源。
- mpv 日志没有字幕轨，证明问题仍发生在 Emby 播放源协商阶段，而不是 mpv 字幕渲染参数阶段。
- 若继续只看 mpv `option_snapshot`，无法判断 Emby 返回的是仅转码源、直连+转码源，还是原始媒体流中已缺少字幕轨。

修复：

- PlaybackInfo query 和 body 同步设置 `SubtitleStreamIndex=-1`，兼容服务端优先读取 query 参数的协商路径。
- PlaybackInfo query 和 body 显式设置 `EnableDirectPlay=true`、`EnableDirectStream=true`、`EnableTranscoding=true`，避免服务端因请求缺省值把直连/直流路径排除。
- PlaybackInfo query 和 body 显式设置 `AlwaysBurnInSubtitleWhenTranscoding=false`，保留视频/音频转码能力，但不允许转码协商强制把字幕烧录进视频帧。
- `EmbyPlaybackInfoResponseDto` 补充 `DirectPlayErrorCode`、`TranscodingContainer`、`TranscodingSubProtocol`、`TranscodingReasons` 字段用于诊断。
- `EmbyDatasource` 输出 `playback_info_request` 和 `playback_info_response` 摘要日志；日志只包含能力、source id、direct/transcode flags、字幕流数量/codec/delivery、转码原因和 header name，不输出播放 URL、token 或 header value。
- 保留 source 映射中的直连优先顺序；当服务端同时返回 direct 和 transcoded source 时，resolver 首选 direct source，让内封 PGS 交给 mpv 原生渲染。

验证：

- `EmbyDatasourcePlaybackTest.playbackMapsDirectStreamResponse` 断言 PlaybackInfo query/body 同时包含 `SubtitleStreamIndex=-1`、DirectPlay/DirectStream/Transcoding 开关和 `AlwaysBurnInSubtitleWhenTranscoding=false`。
- `EmbyDatasourcePlaybackTest.playbackKeepsDirectSourceBeforeTranscodedSourceWhenBothAreReturned` 断言 direct source 在 transcoded source 前，并保留内封 `pgssub` 字幕轨。
- 运行 `.\gradlew.bat :datasource:emby:allTests --rerun-tasks --console=plain` 通过。

保护逻辑检查：未新增固定失败超时、固定重试、长度截断、条数上限、静默 fallback 或伪成功状态；这是 PlaybackInfo 协商参数和可观测性修复，不改变错误处理路径。

#### v1.26 mpv profile decode matrix 修复留痕

状态：继续修复 PGS 仍被服务端烧录的问题。v1.25 后用户复测仍无变化，mpv 仍只看到 H.264/AAC 转码视频且无字幕轨，说明仅靠 PlaybackInfo 字幕参数不足以让服务端返回携带内封 PGS 的直连/直流源。

问题：

- 生产 `mpvPlayerCapabilities` 只声明 MKV/MKA、MP4/M4V/MOV、TS/M2TS，视频只声明 H.264/HEVC，音频只声明到 DTS/FLAC/Opus/Vorbis。
- Stage 6.2 已定义的公共能力矩阵包含 WebM/AVI/FLV/ASF、VP9/AV1/MPEG-2/MPEG-4 ASP/VC-1、ALAC/TrueHD；mpv/libmpv 也以 decode 能力而非 passthrough 能力参与 PlaybackInfo 协商。
- 当真实片源包含未声明的容器、视频或宽音频格式时，Emby 会按客户端不支持处理，返回 HLS/transcode 源；若服务端同时处理默认 PGS 字幕，就会在 mpv 之前完成烧录，导致 `sid=no`。

修复：

- `MpvCapabilities` 补齐 Stage 6.2 既有容器、视频和音频 decode 矩阵。
- `PlaybackTestingFixtures.mpvDesktopPlayerCapabilitiesFixture` 同步补齐，保证 data 层 datasource profile 测试覆盖同一能力矩阵。
- `EmbyDeviceProfileMapperTest` 更新 DirectPlayProfiles / CodecProfiles 断言，覆盖 ALAC / TrueHD 与 P1 视频格式。

验证：

- `MpvMediaPlayerFactoryTest.mpvProfileDeclaresDecodeMatrixBroadEnoughForDirectPlaybackNegotiation` 覆盖生产 mpv profile。
- `RealPlaybackUseCaseTest.preparePassesCurrentPlayerProfileToDatasourcePlaybackRequest` 覆盖 `shared:data` 传递到 datasource 的 profile。
- `EmbyDeviceProfileMapperTest.mapsPlaybackProfileToDirectTranscodeCodecAndSubtitleProfiles` 覆盖 Emby DeviceProfile 输出。

保护逻辑检查：未新增固定失败超时、固定重试、长度截断、条数上限、静默 fallback、强制禁用转码或伪成功状态；这是能力声明与协商测试修复。

#### v1.28 Windows PGS position / track selection 修复留痕

状态：修复 PGS 显色恢复后仍然位置异常，以及切换 PGS 字幕后字幕消失的问题。当前用户复测日志显示 mpv 已收到 `hevc 3840x2160` 直连视频、`VO: [gpu-next] 3840x2160 d3d11[p010]` 和内封 PGS 字幕轨，说明服务端烧录 / 转码问题已不再是当前主因。

问题：

- `image-subs-video-resolution=yes` 是 v1.23 针对当时 1080p H.264 转码路径的坐标修正；在当前直连 4K PGS 路径中继续强制该选项，会让图形字幕不再按 PGS 自身 bitmap canvas 定位。
- Emby `MediaStream.Index` 来自容器全局流序号，例如视频 `0`、音频 `1..3`、字幕 `4..6`；mpv 的 `sid` / `aid` / `vid` 选择值是类型内轨道 ID。把 Emby 字幕全局索引直接写入 `sid`，会让切换 PGS 时选择错误轨道或选到不存在的轨道，表现为字幕消失。
- Resolver 可能按语言偏好重排音轨 / 字幕列表，因此 mpv backend 不能用当前 UI 列表顺序推断 `sid`，必须基于数字全局索引排序后计算类型内 ordinal。

修复：

- Windows mpv 初始 profile 保留 `blend-subtitles=video`、`sub-hdr-peak=sdr`、`image-subs-hdr-peak=sdr`，仅将 `image-subs-video-resolution` 改为 `no`，让直连内封 PGS 保持自身画布坐标。
- `MpvMediaLoader` 在构造 `MpvLoadRequest` 时将数字型内封 video/audio/subtitle track ID 按类型内升序规范化为 `1..n`，与 mpv `vid` / `aid` / `sid` 选择语义一致。
- 数字型外挂字幕 ID 改写为 `external:<原ID>`，并同步写入 `MpvExternalSubtitle.trackId`，避免与内封 `sid` ordinal 冲突；外挂字幕选择仍通过 `sub-add select`，不走 `sid`。

验证：

- `MpvMediaLoadingAndControlTest.loadNormalizesEmbyNumericStreamIndexesToMpvSelectableTrackIds` 覆盖 Emby 数字全局流索引、重排后的音轨 / PGS 字幕、数字外挂字幕 ID 与选择命令。
- `WindowsMpvEngineTest.windowsInitialOptionsUseSdrToneMappingProfile` 覆盖 `image-subs-video-resolution=no`，并继续覆盖 SDR 字幕显色相关 options。

保护逻辑检查：未新增固定失败超时、固定重试、长度截断、条数上限、静默 fallback 或伪成功状态；这是 mpv 轨道 ID 语义适配和直连 PGS 坐标选项修复。

### 5.9 Android / Windows 真实播放验证与发布门禁

目标：验证阶段六不是“单端能播放”，而是统一后端接口覆盖 Android、Windows。Linux 当前 Stage 6 不提供 runtime、不测试，后续恢复时再单独决定 native runtime 与 surface binding 方案。

任务：

- 使用专门测试 Emby 账号和可污染测试媒体，不使用个人或生产账号验证 watched/resume。
- Android：验证 app 进入 PlayerScreen，mpv surface 显示画面，direct/HLS 至少一条真实播放通过。
- Windows desktop：验证同一 PlayerScreen 真实播放、pause、seek、subtitle/audio 切换和退出 stop。
- Linux desktop：当前 Stage 6 不提供 runtime、不测试；后续恢复时验证同一 PlayerScreen 真实播放、headers、HLS/transcode 和退出释放。
- 验证播放退出后 resume position 回传到 Emby 或 fake reporter；真实服务器验证需记录测试账号和媒体范围。
- 如果 Android 或 Windows 因 mpv 客观分发、硬件解码、系统库缺失或平台 surface 限制无法完成，必须记录具体阻塞证据、影响范围和后续处理方案；但“已记录阻塞”不能替代阶段完成 gate。Linux 当前按 ADR-0018 不属于 Stage 6 提供或测试范围。
- 发布门禁：license 决策、native dependency 来源、Android ABI 覆盖、Windows 打包策略必须有记录；Linux 后续恢复事项必须保留记录；GPL / LGPL 影响未明确时不得标记 Stage 6 完成。

完成标准：

- Android、Windows 验证记录齐全；Linux 当前 Stage 6 不提供不测试，后续恢复事项已记录。
- 至少一条 direct / direct stream 和一条 HLS/transcode 链路通过。
- `requiredHttpHeaders` 已通过 mpv 请求生效验证。
- license 与 native packaging gate 已完成。

## 6. 实现批次建议

1. 原生接入 spike 批次
   - ADR-0014 / ADR-0015 / ADR-0016 已建立。
   - Android 真机 libmpv 初始化、首帧渲染、direct/HLS、headers。
   - Windows desktop libmpv 初始化、`--wid` child-window 渲染路径、首帧渲染、direct/HLS、headers。
   - 线程模型、HLS seek、外挂字幕 header、license 与 native packaging 记录。
2. 文档与契约批次
   - 补 `video-player-api` capability / surface / event 契约。
   - 补 `datasource-api` playback request/profile 契约。
   - 契约定型必须引用 spike 结论。
3. Emby 协商批次
   - `shared:data` player profile mapper。
   - `datasource/emby` DeviceProfile mapper 与 PlaybackInfo request 测试。
   - PGS subtitle delivery、宽音频 decode、TranscodingProfiles、CodecProfiles。
   - 转码释放 endpoint 核对。
4. backend-mpv 骨架批次
   - module include、build file、version catalog。
   - common fake mpv engine tests。
   - Android / desktop actual engine 初版。
   - Android ABI、Windows DLL、license 和 packaging gate；Linux `.so` 留后续恢复。
5. 渲染、线程与控制批次
   - surface host / bind / unbind。
   - event loop / wakeup callback / render thread / Flow bridge。
   - load/play/pause/stop/seek/release。
   - headers、external subtitles、tracks/source/speed、direct seek 与 transcode seek。
6. 事件与上报批次
   - mpv event/property 观察。
   - pause / seek / buffering / error 映射。
   - PlaybackUseCase event bridge 与 reporter 字段补齐。
   - `reportStopped` 与转码释放顺序 / 幂等验证。
7. Android / Windows 验证批次
   - Android、Windows 冒烟；Linux 后续恢复时再补 native runtime 与 surface binding 冒烟。
   - Emby direct/transcode/headers/subtitle/track/seek/resume 验证。
   - 边界扫描、构建、测试和阶段验收记录。

## 7. 测试与验证命令

项目默认 Windows PowerShell 7 环境，建议命令如下：

```powershell
.\gradlew.bat :shared:video-player:video-player-api:allTests
.\gradlew.bat :datasource:datasource-api:allTests
.\gradlew.bat :datasource:emby:allTests
.\gradlew.bat :shared:data:allTests
.\gradlew.bat :shared:feature:player:allTests
.\gradlew.bat :shared:video-player:video-player-backend-mpv:allTests
.\gradlew.bat :shared:video-player:video-player-backend-mpv:build
.\gradlew.bat build
```

边界检查：

```powershell
Select-String -Path shared\**\*.kt,app\**\*.kt,datasource\**\*.kt -Pattern "mpv|libmpv|Mpv|MPV"
Select-String -Path shared\feature\**\*.kt -Pattern "datasource\.emby|io\.ktor|playback-resolver|playback-session|video-player-backend-mpv|mpv|Mpv"
Select-String -Path shared\video-player\video-player-api\src\**\*.kt -Pattern "mpv|Mpv|DeviceProfile|Emby"
Select-String -Path shared\data\**\*.kt -Pattern "Emby.*Dto|DeviceProfile|Videos/|Sessions/Playing|X-Emby"
Select-String -Path datasource\emby\src\**\*.kt -Pattern "println\(|password|AccessToken|X-Emby-Token"
Select-String -Path shared\**\*.kt,datasource\**\*.kt -Pattern "timeout|Timeout|retry|Retry|truncate|Truncate|fallback|Fallback|catch\s*\("
```

命中不等于失败；需要逐项确认是否符合边界、是否有依据、是否显式暴露错误。mpv 相关命中只允许出现在 `video-player-backend-mpv` 或文档/测试允许的 fixture 中。

## 8. 阶段完成标准

本节是阶段 6 的阶段级完成标准；前文各小节的完成标准只作为局部检查点，若两者出现冲突，以本节和第 9 节检查清单为准，并在 Revision History 记录修订原因。

- `video-player-backend-mpv` 已 include、可构建、可通过同一 `MediaPlayerFactory` 创建 player。
- libmpv spike 已完成并形成记录：Android 真机与至少一端 desktop 的初始化、首帧渲染、Emby direct、HLS transcode、headers、线程模型、HLS seek、license 和 native dependency 来源。
- spike report 已给出 go/no-go 结论；若结论不是 Go，已按 Change render path / Platform blocker / Backend re-evaluation 分支完成处理，不以“记录阻塞”代替阶段通过。
- spike 代码未直接进入生产 backend；若有复用，已按生产边界重写或评审，并通过边界扫描与线程/资源释放测试。
- Android、Windows 的 mpv 后端都通过 Yanamix `MediaPlayer` 接口执行 load / play / pause / seek / stop / release。Linux 当前 Stage 6 暂不提供也不测试；恢复 Linux 支持必须先补 native runtime sourcing、surface binding 和真实播放验证。
- `PlayerMediaSource.requiredHttpHeaders` 被真实 mpv 请求使用。
- 外挂字幕请求的鉴权 header 行为已验证；若未通过，不得标记外挂字幕链路完成。
- Emby PlaybackInfo request 携带由当前后端能力映射出的 DeviceProfile。
- DeviceProfile mapper 覆盖 DirectPlayProfiles、TranscodingProfiles、CodecProfiles、PGS subtitle delivery 与宽音频 decode 能力；不因音频声明过窄造成可直连片源被迫转码。
- DeviceProfile 的视频编码声明按“能 decode”建模，软解和硬解都算；硬解失败回退软解属于 mpv 运行时行为，不在 PlaybackInfo 前缩窄 profile。
- `datasource/emby` 不硬编码 mpv 能力，不泄漏 Emby DTO 到 shared/data/playback/video-player/feature。
- `video-player-api` 不暴露 mpv 类型、mpv property、mpv command、native handle 或 Emby DTO。
- `video-player-ui` 不依赖 backend-mpv artifact。
- `feature/player` 不直接依赖 datasource、resolver、session 或具体 backend。
- mpv 后端能真实显示 surface，并在 PlayerScreen 退出时释放。
- libmpv event loop / wakeup callback / render context 线程约束已在实现说明和测试 / 冒烟记录中体现。
- direct / direct stream 与 HLS/transcode 至少各有一条真实 Emby 播放链路通过。
- HLS/transcode seek 已验证可用路径：本地 mpv seek 或重新协商带起点的 `TranscodingUrl`。
- 音轨/字幕切换、seek、pause、stop、completed、error 映射有测试或真实验证记录。
- mpv progress 事件不绕过 ADR-0013 中央限频；pause checkpoint 与 `IsPaused` 字段按本阶段决策完成或有明确延期记录。
- 转码会话释放 endpoint 已核对，`reportStopped` 与显式 `DELETE /Videos/ActiveEncodings` 的顺序、幂等和参数来源已记录并测试。
- mpv seconds double 与 Emby ticks 的 progress / resume / seek 换算和取整有集中测试。
- license 决策、Android ABI 覆盖、Windows native packaging 策略已完成；Linux 当前 Stage 6 不提供 runtime、不做测试，后续恢复事项已记录。未完成时不得标记 Stage 6 完成。
- 缺少 mpv native runtime、surface 绑定失败、媒体加载失败、网络失败、认证失败都显式暴露，不伪造成功。
- 未新增无依据固定超时、重试上限、长度截断、静默 fallback 或伪成功错误处理；如新增限制，必须有代码注释、最终总结、fix report 和测试覆盖。
- `.\gradlew.bat build` 通过，或仅存在与 Stage 6 无关且已记录的既有问题。

## 9. 进入阶段 7 前检查清单

> v1.36：补齐 `mpv seconds double 与 Emby ticks 转换测试已覆盖` 的集中证据：Windows fake-libmpv 覆盖 `duration` / `time-pos` double 到 `PlayerPosition(Duration)`，`PlayerPlaybackEventBridge` 覆盖 fractional resume start 与 seek checkpoint 透传，`EmbyPlaybackReporter` 覆盖 fractional start/progress `Duration` 到 `PositionTicks` / `RunTimeTicks`。本次只新增测试与清单记录，不改变生产逻辑。

- [x] Stage 6 change proposal 已记录并与当前计划一致。
- [x] ADR-0014 已接受，ADR-0005 已标记 Superseded。
- [x] ADR-0015 已接受，播放器能力与 DeviceProfile 边界已落地。
- [ ] ADR-0016 已接受，libmpv spike、线程模型和 license gate 已落地。
- [x] ADR-0017 已接受，5.2 契约建模边界已落地，Android 验证仍保留为 Stage 6 完成门禁。
- [x] ADR-0018 已接受，native 来源、Windows `--wid` 路径、Android `Paxton-PKJ/libmpv` 自构建 LGPL `gpu-next` 产物和 Linux 当前阶段延期已记录。
- [x] Android 真机 libmpv spike 已完成：初始化、首帧、direct、headers、surface、`gpu-next`、HDR/SDR、内封 PGS 字幕；HLS seek 仍按后续门禁验证。
- [x] Windows desktop libmpv `--wid` spike 已完成：初始化、渲染路径、首帧、direct、headers、HDR/SDR、内封 PGS 字幕。
- [x] spike report 已记录 native dependency 来源、ABI/OS、渲染路径、线程模型、subtitle artifact 结论和 Android LGPL native stack 结论。
- [x] spike report 已给出 go/no-go 结论；结论为 Windows/Android Go，Linux 当前不提供不测试。
- [x] spike 代码已废弃，或复用部分已按生产边界重写/评审并通过边界扫描。
- [x] `video-player-api` 能力 / surface / event 契约已满足 5.2 建模需要；后续 Android spike 若推翻假设需再修订。
- [x] `datasource-api` playback request/profile 已实现并测试。
- [x] `shared:data` 会把当前播放器能力传入 datasource playback。
- [x] `datasource/emby` DeviceProfile mapper 已实现并测试。
- [x] DeviceProfile mapper 覆盖 PGS subtitle delivery、宽音频 decode、TranscodingProfiles、CodecProfiles。
- [x] DeviceProfile 视频编码声明按 decode 能力建模，未把硬解是否成功作为 PlaybackInfo 前置门槛。
- [x] `datasource/emby` direct / transcode / required headers fixture 仍通过。
- [x] 转码会话释放 endpoint 已核对并接入或记录阻塞。
- [x] `reportStopped` 与转码释放 DELETE 的顺序、幂等和参数来源已验证。
- [x] `video-player-backend-mpv` 模块已 include 并通过 targeted `allTests`。
- [x] Android ABI / native dependency packaging 策略已记录。
- [x] Windows native library loading 和 packaging 策略已记录；Linux 当前 Stage 6 不提供 runtime、不做测试，后续恢复事项已记录。
- [x] license gate 已记录：Windows 与 Android 当前验证产物均为 `Paxton-PKJ/libmpv` 自构建 LGPL native stack，实际 ABI packaging 审计仍需在 native packaging 批次完成。
- [x] mpv 后端 Android engine 已实现并冒烟。
- [x] mpv 后端 Windows desktop engine 已实现并通过 fake-libmpv 单元测试。
- [x] mpv 后端 Windows desktop engine 真实播放冒烟已完成。
- [x] 已废弃 / Superseded：mpv 后端 Linux desktop engine 在当前 Stage 6 实现并冒烟。当前按 ADR-0018 不提供也不测试 Linux；后续恢复事项已记录。
- [x] surface bind / unbind / release 已验证。
- [x] event loop / wakeup callback / render thread / Flow bridge 线程模型已完成 5.5 实现级验证；真实 native wakeup callback 冒烟仍随 Android / Windows engine 验证。
- [x] 5.6 fake mpv engine command-plan 已验证：URL、headers、external subtitles、track/source/speed/seek 请求模型。
- [x] load / play / pause / stop / seek / release 已验证。
- [ ] (暂略)headers、HLS、external subtitles 已验证。
- [ ] (暂略)外挂字幕请求携带鉴权 header 或有明确阻塞记录。
- [ ] (暂略)HLS/transcode seek 可行路径已验证。
- [x] mpv seconds double 与 Emby ticks 转换测试已覆盖。
- [x] 音轨 / 字幕轨 / source 切换已验证。
- [x] mpv event -> PlayerEvent 映射已测试。
- [x] mpv event -> PlaybackUseCase 上报桥已验证，不绕过 progress 限频。
- [x] Android、Windows 真实播放验证记录已补充；Linux 当前按 ADR-0018 不属于 Stage 6 提供或测试范围。
- [x] 边界扫描确认 mpv import 未泄漏。
- [x] 保护逻辑清单已人工检查。
- [x] `.\gradlew.bat build` 通过或失败原因已记录。

## 10. Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-06-09 | v1.0 | 创建阶段 6 mpv 真实播放器后端开发计划 | 用户明确决定阶段六不使用 MediaMP，改用 mpv，并要求 Android、Windows、Linux 三端通过 `video-player-backend-mpv` 暴露统一调用接口；同时需满足 Emby 播放器能力清单与 Stage 5 播放上报边界 |
| 2026-06-09 | v1.1 | 将 libmpv 原生接入 spike 前置为契约定型门禁，并补充渲染线程、DeviceProfile、HLS seek、license 与三端 gate | 见 ADR-0016；libmpv 原生分发、Compose Desktop 渲染嵌入、event/render 线程、PGS/audio profile、transcode seek 和 license 是 Stage 6 最大不确定性，必须先验证再定公共 API |
| 2026-06-09 | v1.2 | 补充 spike go/no-go 决策分支、spike 代码处置规则，并明确 DeviceProfile 编码声明按 decode 能力建模 | 见 ADR-0015 / ADR-0016；spike 需要能触发廉价转向，快脏 spike 代码不得绕过生产边界，硬解可用性不应在 PlaybackInfo 前把可 decode 内容保守转码 |
| 2026-06-10 | v1.3 | 允许基于 Windows Desktop spike 先完成 5.2 datasource-neutral 契约建模，同时保留 Android 验证为 Stage 6 完成门禁 | 见 ADR-0017；当前 spike 已验证 Windows `--wid` surface 与 event bridge，但 Android 暂缓，公共 profile 可先落地，Android 能力不得宣称已验证 |
| 2026-06-10 | v1.4 | 补充 5.1 Windows Desktop spike 执行留痕、5.2 契约建模完成留痕，并更新 5.2 相关检查清单 | 用户指出 5.1 / 5.2 缺少完成留痕；补齐证据路径、验证命令、未完成门禁和局部检查项状态 |
| 2026-06-10 | v1.5 | 补充 `:app:desktop:run` PlayerEvent 穷尽匹配失败修复留痕与 fix report | 用户指出本次修复缺少留痕；5.2 扩展 `PlayerEvent` 后 UI 与事件桥消费者必须同步覆盖新增分支，否则 desktop run 编译失败 |
| 2026-06-10 | v1.6 | 完成 5.3 Emby DeviceProfile mapper、PlaybackInfo request 接线、外挂字幕 URL 契约补充与 ActiveEncodings endpoint 核对留痕 | 见 ADR-0012 v1.1；5.3 需要让 PlaybackInfo 基于当前播放器 profile 协商播放源，并为后续 mpv 外挂字幕加载提供 URL；显式转码释放 DELETE 需等待 mpv stop/release 路径验证顺序和幂等性 |
| 2026-06-10 | v1.7 | 完成 5.4 mpv 后端模块骨架，并记录 native 来源、desktop render API 路径和 Linux 当前阶段延期 | 见 ADR-0018 与 Stage Change Proposal；Windows 与 Android 当前验证使用 `Paxton-PKJ/libmpv` 自构建 LGPL `gpu-next` 产物，Linux 暂不提供不测试 |
| 2026-06-10 | v1.8 | 完成 5.5 Surface、渲染绑定与线程模型实现级验证 | 补齐平台 surface carrier、Compose surface host、backend-mpv surface 生命周期和 event Flow dispatcher 边界；真实 Android / Windows native engine 冒烟仍按后续门禁验证 |
| 2026-06-10 | v1.9 | 完成 5.6 媒体加载、headers、source/track 控制与 transcode seek command-plan 验证 | 补齐 mpv 内部 load/selection/seek 请求模型、external subtitle metadata/header 传递、unsupported capability 显式错误与 track mapper；真实 native direct/HLS load-play、subtitle header 和 HLS/transcode seek 仍按后续门禁验证 |
| 2026-06-10 | v1.10 | 完成 5.7 mpv 事件映射与播放上报实现级验证，并扩展 `IsPaused` 上报字段 | 真实 mpv 事件需要先映射到 backend-neutral `PlayerEvent`，再复用 Stage 5 中央上报策略；`PlaybackProgressReport.isPaused` 已按中变更同步 ADR-0012 与 Emby 协议文档 |
| 2026-06-10 | v1.11 | 完成 5.8 DI 与应用接线留痕 | 正式 app 入口默认注入 `MpvMediaPlayerFactory`，preview/test 默认保留 fake 后端；backend-mpv 依赖只出现在 app 入口层 |
| 2026-06-11 | v1.12 | 重新记录 Stage 6.1 native 结论：Windows 使用 `--wid`，Android 使用 `Paxton-PKJ/libmpv` 自构建 LGPL `gpu-next` 产物，Emby 字幕矩阵由 libmpv 原生渲染，Linux 当前不提供不测试 | 见 ADR-0017、ADR-0018 与 `docs/spikes/stage-6.1-libmpv-native-render-validation.md`；Android media-kit full 可渲染 PGS 但不提供 `gpu-next`，服务端字幕转码/烧录不允许作为修复路径 |
| 2026-06-11 | v1.13 | 实现 Windows desktop libmpv JNA `--wid` native engine，并记录真实冒烟仍属 5.9 门禁 | 基于 Stage 6.1 spike 结论修复 Windows 媒体库播放时 backend 仍返回 unavailable 的问题；实现生产边界内的 DLL 定位、HWND 绑定、pending load/seek、headers 和错误显式暴露 |
| 2026-06-11 | v1.14 | 修复 Windows desktop app 从子目录启动时无法发现 worktree libmpv runtime，并展示初始化失败 cause | 用户反馈 Windows 播放提示 `Windows libmpv runtime could not be loaded.`；默认 runtime discovery 需要适配 `app/desktop` 等子目录启动，错误展示需要暴露候选路径和底层 JNA 原因 |
| 2026-06-11 | v1.15 | 修复 Windows `mpv_event` JNA structure 读取崩溃并显式上报 event decoding error | 用户反馈首帧后卡住并抛出 `Exception reading field 'eventId'`；JNA `Structure` 不能反射访问 top-level private Kotlin class |
| 2026-06-11 | v1.16 | 修复 Windows 播放页黑屏且无 mpv 日志输出 | 生产 engine 未订阅 `MPV_EVENT_LOG_MESSAGE`，且 Windows AWT `SwingPanel` child window 会遮挡 Compose overlay 控制区；进入播放页后应自动启动播放并保留 mpv 原生日志证据 |
| 2026-06-11 | v1.17 | 修复 Windows `--wid` 设置晚于 `mpv_initialize()` 导致 VO 无法创建窗口 | 用户提供 mpv 日志显示 `vo/gpu-next/win32 unable to create window!`；生产路径需要与 Stage 6.1 spike 一样先绑定 HWND 再初始化 libmpv core |
| 2026-06-11 | v1.18 | 修复 Windows surface request 在 AWT child window 尚未 showing 时过早发布 | 用户反馈 v1.17 后仍黑屏且 mpv 继续报 `vo/gpu-next/win32 unable to create window!`；`--wid` 需要绑定已附着到可见窗口的 child HWND |
| 2026-06-11 | v1.19 | 将自动播放从 PlayerRoute 准备阶段后移到 surface bind 成功之后 | 用户反馈播放器控制器出现前已经有声音；播放应在 UI controller 和 surface 已创建后启动 |
| 2026-06-11 | v1.20 | 将 Windows `wid` 从 string option 改为 libmpv INT64 native option | `wid` 是 HWND 句柄值，应按 `MPV_FORMAT_INT64` 写入，避免真实 VO 初始化时未获得有效窗口句柄 |
| 2026-06-11 | v1.21 | 约束播放器控制区高度，避免视频 surface 被压缩到 47px | 用户 backend 日志显示 HWND 有效但 video child window 尺寸为 `944x47`；Windows `gpu-next` 需要可用尺寸的 child window |
| 2026-06-11 | v1.22 | Windows 默认 mpv profile 改为 SDR tone-map 并保留字幕 SDR options | 用户强调系统 HDR 关闭；生产配置应与 Stage 6.1 SDR spike profile 一致，避免字幕 HDR peak 和 tone-map 行为不匹配 |
| 2026-06-11 | v1.23 | Windows mpv profile 隔离用户配置，启用 video subtitle blending、PGS 视频分辨率坐标，并输出 option snapshot | 用户复测 v1.22 后字幕位置和显色仍异常；当前真实播放为 1080p h264 路径，需要处理转码后 PGS 坐标与 HDR→SDR 字幕混合，并提供实际生效参数日志 |
| 2026-06-11 | v1.24 | Emby PlaybackInfo 请求禁用服务端字幕流选择，避免 PGS 被烧录进转码视频 | 用户复测日志显示 `sid=no` 且无 mpv 字幕轨，证明字幕不在 mpv 管线；应让 PGS 随直连/直流源交给 mpv 原生渲染，而不是由 Emby 选择并烧录默认字幕 |
| 2026-06-11 | v1.25 | Emby PlaybackInfo query/body 同步禁用服务端字幕选择和强制 burn-in，并输出协商摘要日志 | 用户复测 v1.24 后仍显示 `sid=no` 且仍为 H.264/AAC 转码视频；需要兼容服务端 query 优先协商路径，并记录服务端实际返回的 source / subtitle / transcode reason |
| 2026-06-11 | v1.26 | 补齐生产 mpv playback profile 的容器、视频和宽音频 decode 矩阵 | 用户复测 v1.25 后仍无变化且 mpv 仍收到 H.264/AAC 转码视频；生产能力声明需与 Stage 6.2 公共矩阵一致，避免可直连片源因 ALAC/TrueHD 等能力误报被迫转码后烧录 PGS |
| 2026-06-12 | v1.27 | PlaybackInfo 请求设置 `MaxStreamingBitrate=Long.MAX_VALUE` 并记录新增 ceiling 的依据、测试与风险 | 用户复测 v1.26 后仍收到 9.6Mbps H.264/AAC 转码且无字幕轨；官方字段可表达客户端 streaming bitrate 能力，缺省时 Emby 可能使用服务端默认码率导致高码率源被迫转码 |
| 2026-06-12 | v1.28 | 修复直连 PGS 坐标选项和 Emby 全局流索引到 mpv 类型内轨道 ID 的映射 | 用户复测显示颜色正确且直连 4K PGS 已恢复，但字幕位置仍异常，切换 PGS 后字幕消失；当前问题在 mpv 本地图形字幕坐标和 `sid` 选轨语义，不再是服务端烧录路径 |
| 2026-06-13 | v1.29 | 将生产 native runtime staging 切换到 `docs/external/Paxton-PKJ/libmpv` 自构建 LGPL 产物，并补 Android JNI wrapper / ABI packaging | 用户要求当前生产播放后端使用自构建 libmpv 且只接入 Windows 与 Android；Linux 仍按 ADR-0018 延后，Android 真机播放冒烟继续作为后续门禁 |
| 2026-06-13 | v1.30 | 补充字幕轨 `title` 元数据契约，并让字幕列表副标题语言代码摘要使用真实轨道标题区分简体、繁体和双语字幕 | 见 ADR-0019；Emby `Language` 与 `DisplayTitle` 不足以区分多条中文 / 双语字幕轨，真实轨道标题需要作为展示元数据跨 datasource、resolver、player API 透传 |
| 2026-06-13 | v1.31 | 补齐音轨/字幕轨语言摘要、常见语言偏好选项、默认轨回退和播放前 UI 自动选中状态 | 用户要求双语轨道完整显示两种语言代码，中文使用 BCP 47 `language-Script`，偏好未命中时使用默认轨，并在播放前将自动选择项目置为选中 |
| 2026-06-13 | v1.32 | 补充默认轨标记透传契约，支持偏好未命中时选择 datasource 默认音轨 / 字幕轨 | 见 ADR-0019；默认轨回退不能靠列表第一项猜测，需要跨 datasource-api、resolver 与 player API 传递真实默认标记 |
| 2026-06-14 | v1.33 | 视频轨展示改为优先使用 Emby `DisplayTitle`，并在单视频轨时仍显示视频轨列表 | 用户要求播放器控制组件的视频轨列表展示真实 DisplayTitle；该展示元数据需要从 datasource-api 透传到 video-player UI，见 ADR-0019 |
| 2026-06-14 | v1.34 | 音轨主标题改为显示 Emby `DisplayTitle`，副标题继续使用语言摘要 | 用户要求音频轨道主标题展示 DisplayTitle；`Language` 不再作为音轨主标题回退，仅参与副标题语言代码摘要 |
| 2026-06-14 | v1.35 | Windows 新 HWND 绑定后在 VO 未配置时重选当前视频轨 | 用户日志显示偶现有声音黑屏时首次 VO 创建窗口失败，点击视频轨会恢复画面；后端应在 surface HWND 替换后基于 `vo-configured` 状态主动触发同等视频输出重建，见 fix report |
| 2026-06-14 | v1.36 | 补齐 mpv seconds double 与 Emby ticks 转换测试并勾选 Stage 7 前检查项 | Windows fake-libmpv、播放器事件桥和 Emby reporter 已覆盖 fractional progress / resume / seek 换算链路；本次只新增测试与清单记录，不改变生产逻辑 |
| 2026-06-24 | v1.37 | 已废弃 / Superseded：Windows player overlay resize 采用 G1 隐藏/恢复 fallback，并保留 Compose scene size bridge | 36 轮诊断证明当前 Compose Desktop / Skiko 在 Win32 modal resize loop 下没有不改上游源码的非 EDT 安全 surface resize 生产入口；实际运行观察后由 v1.38 预扩画布策略替代；见 `docs/fix-reports/overlay-resize-windows.md` |
| 2026-06-25 | v1.38 | Windows player overlay resize 改为最大显示器 work area 预扩画布、viewport 裁剪和 viewport 外透传 | 用户实际观察证明主窗口移动不需要隐藏 overlay，扩大拖边时问题来自初始 overlay backing canvas 不足；预扩 overlay HWND / Compose scene 避免拖拽扩展时动态扩容 Skiko surface，`2560x1440` fallback 为用户明确要求的 monitor 枚举失败路径 |
| 2026-06-25 | v1.39 | Windows player overlay 预扩 HWND 增加 viewport window region 裁剪 | 用户复测发现预扩透明区域会阻挡其他应用点击获取焦点；仅返回 `HTTRANSPARENT` 不足以作为跨进程输入区域裁剪依据，需用 `SetWindowRgn` 将原生 window region 限定到实际播放器 viewport |
| 2026-06-25 | v1.40 | Windows player overlay 在常见组合起始修饰键按下时全域命中透传 | 用户要求 AltSnap 等组合快捷键工具从 overlay 上方触发时操作主应用窗口；`Alt` / `Ctrl` / `Shift` / `Win` 按下时 overlay 返回 `HTTRANSPARENT`，普通鼠标交互仍沿用既有控制区命中规则 |
| 2026-06-25 | v1.41 | Windows player overlay 对 AltSnap 等组合快捷键工具增加主动隐藏 HWND 路径 | 用户复测 v1.40 后 AltSnap 仍选中 overlay，说明目标选择不只依赖 `WM_NCHITTEST`；修饰键按下且鼠标位于播放器 viewport 内时临时隐藏 overlay，鼠标释放后按现有同步路径恢复 |
| 2026-06-25 | v1.42 | 播放器 overlay 增加 libmpv 播放统计数据层开关 | 见 ADR-0026；`MediaPlayer` 新增中性 `toggleStatsOverlay()` 与 `supportsStatsOverlay` 能力，统计层用 libmpv `osd-msg1` 渲染（当前自构建 LGPL libmpv 无 Lua，`script-binding stats/display-stats-toggle` 返回 -12）；桌面端已验证，Android OSD 文本渲染待 native libass 字体捆绑，见 `docs/fix-reports/stage-6-mpv-stats-overlay.md` 与 follow-up |
| 2026-06-25 | v1.43 | 已废弃 / Superseded by v1.44–v1.45：Windows player overlay 对 owner resize border 增加实时 hover 隐藏与 `WM_NCHITTEST` 透传 | 用户复测证明仅靠 window region 剔除仍无法让被 overlay 接触的主窗口边缘触发缩放；该路径只改 overlay 顶层窗，未触及真正阻挡命中的下层 mpv Canvas，已由 v1.44 替代并在 v1.45 移除，见 `docs/fix-reports/overlay-resize-windows.md` |
| 2026-06-25 | v1.44 | 定位 resize 边缘真正阻挡者为 overlay 下层 mpv `--wid` Canvas，对其 window region 内缩让出，并修复 overlay resize 边缘判定坐标系 | 复盘窗口层叠确认 mpv Canvas 默认 `HTCLIENT` 吞掉边缘命中，故所有只改 overlay 的方案无效；`DesktopPlayerSurfaceHost` 复用 `playerOverlayWindowRegion` + `SetWindowRgn` 把 owner resize border 从 Canvas（连带渲染子窗口）剔除，命中回落主窗口 `FrameWindowProc`；同时把 overlay `WM_NCHITTEST` 与轮询的 resize 边缘判定坐标改用 `ScreenToClient(ownerHwnd)`，消除侧边栏偏移导致的左右边缘错位，见 `docs/fix-reports/overlay-resize-windows.md` |
| 2026-06-25 | v1.45 | 移除 overlay resize 边缘强制隐藏机制，仅保留两层静态 window region 让出 | v1.44 内缩让出经用户复测确认能稳定触发系统 resize，v1.41/v1.42 为绕过 Canvas 吞命中而加的 overlay 强制隐藏（`hiddenForResizeBorderBypass` 状态机 + `WM_NCHITTEST` 隐藏 + 16ms 轮询维持）失去前提；删除该路径及无引用的 `playerOverlayShouldBypassResizeBorder` 与其单测，保留 AltSnap 快捷键隐藏路径，消除“鼠标停在边缘时 overlay 闪隐”副作用 |
| 2026-06-25 | v1.46 | 内缩让出的 resize 边缘间隙改用页面色填充，呈现播放器嵌入页面的视觉 | 用户反馈内缩间隙显示为白色像被白边框住；根因是 `SwingPanel` 未设 `background` 参数，Compose interop 缺省填充白色；改为 `background = MaterialTheme.colorScheme.surface` 并同步 `modifier` 背景，mpv Canvas/letterbox 仍为黑色，见 `docs/fix-reports/overlay-resize-windows.md` |
| 2026-06-25 | v1.47 | 播放器 overlay 增加全屏开关与全屏行为（桌面 + Android 移动/TV） | 见 ADR-0027；overlay 新增全屏按钮（`onToggleFullscreen != null` 显示，TV 不显示）、桌面双击切换；全屏状态由 app-shell 持有、回调上提，全屏时隐藏导航骨架与窗口标题栏、播放铺满；返回键先退全屏再退播放器（TV 直接退播放器）。桌面采用方案一（整窗 `SetWindowPos` 铺满显示器，可逆），方案二（reparent mpv child Canvas）记录为 fallback；移动端沉浸式隐藏系统栏 + 锁横屏，TV 进入即自动全屏、不锁横屏 |
| 2026-06-25 | v1.48 | 已废弃 / Superseded by v1.49：桌面全屏锁定窗口尺寸并消除铺满时的边缘”白边” | 见 ADR-0027（方案一补充）；`WindowsFullscreenController` 进入全屏时去除 owner 窗口 `WS_THICKFRAME`（保存/还原 `GWL_STYLE`）以在系统层面锁定尺寸、禁止任何边缘 resize 与 Aero Snap 缩放。该样式位作为全屏信号被三处读取：自定义标题栏 `WM_NCHITTEST` 新增 `hasResizableFrame()` 守卫跳过缩放边框命中；overlay (`playerOverlayResizeBorder`) 与 mpv Canvas (`applyMpvSurfaceResizeBorderRegion`) 经共享 helper `ownerWindowHasResizableFrame` 在无 `WS_THICKFRAME` 时取零边框、不再内缩让出，画面贴到显示器边缘、消除 v1.44 让出露出的页面色间隙 |
| 2026-06-26 | v1.49 | 桌面全屏从方案一（整窗 SetWindowPos 铺满）切换到方案二（canvas + overlay 独立 reparent 全屏） | 见 ADR-0027 v2。方案一实测暴露两个不可接受问题：(1) Compose recomposition 隐藏 chrome 的时序与 Win32 SetWindowPos 异步导致 chrome 残留；(2) DWM border/shadow 在无框 Compose 窗口上残留 1-2px “白边”无法消除。方案二将 canvas HWND reparent 为顶层 WS_POPUP 窗口直接铺满显示器，overlay 独立覆盖同一显示器，主 Compose 窗口不动；彻底绕过 Compose 渲染管线参与全屏。旧 WindowsFullscreenController（操作主窗口 style/rect）被替换为新 PlayerFullscreenController（操作 canvas + overlay HWND），位于 video-player-ui desktopMain。v1.47/v1.48 中方案一相关的 WS_THICKFRAME 去除、hasResizableFrame 守卫、三处 resize border 取零逻辑不再需要（全屏时 canvas 是独立顶层窗口，不存在 resize 边缘问题） |
| 2026-06-28 | v1.50 | 播放器 overlay 增加上一集/下一集按钮与进度条左上方集名标签（`SxxExx · 集名`，电影仅标题） | 见 ADR-0029。`MediaDetail` 新增 `seriesId`；`PlayerMedia` 新增 `episodeContext`（`PlayerEpisodeContext`/`PlayerEpisode`）；`prepare()` 对 Episode 额外拉一次 series detail 装配兄弟集列表与当前下标（失败降级为 null，不阻塞播放）。换集采用原地重载：`PlayerRoute` 新增 `onPlayEpisode`，app-shell 经 `AppNavigationState.replaceCurrent` 用相邻集 ref 替换 Player 路由并 `resume=true` 续播，连看多集后返回直接回详情页。首/末集对应按钮置灰不循环；电影隐藏按钮对。剧集列表一次性接入为后续 overlay 选集列表预留唯一数据入口 |
| 2026-06-28 | v1.51 | 切集改为同播放器实例原地重载（不重建播放器） | 见 ADR-0029 v2。v1.50 用替换路由触发整套 `PlayerRoute` 重建：`VideoPlayerUi` 连同 surface 与桌面原生全屏控制器一起卸载重建，导致切集后「全屏退出、变为无侧边栏窗口态」且反复加载闪烁。改为 `PlayerRoute` 生命周期拆成 player（`LaunchedEffect(Unit)` 创建一次、dispose 释放）+ media（`LaunchedEffect(mediaRef)` 每次换集 close 旧 session bridge → prepare → 既有 player 上 `load()`+resume seek → 新 session bridge）两段；`replaceCurrent` 仅替换路由 mediaRef、composable 身份不变，故 player/surface/全屏全部存活，仅原地换源（mpv loadfile replace）|
| 2026-06-28 | v1.52 | 修复原地切集后 overlay 状态过期与全屏切集黑屏 | 见 ADR-0029 v2.1。根因：`VideoPlayerUi` 用 `remember(media)` 承载每集 UI 状态（position/tracks/selected/hasRenderedFirstFrame），而 v1.51 在 `load()` 之后才赋值 `media`；`load()` 已先流出 StateChanged(Loading)/TracksChanged/FirstFrameRendered，随后的 `remember(media)` re-key 把这些结果抹掉——overlay 信息过期，且 FirstFrameRendered 每 load 仅一次、已消费无法重发，全屏遮黑门控 `!hasRenderedFirstFrame` 永不解除（切回窗口无遮黑故正常）。修复：把 `media` 与新 session bridge 提前到 `load()` 之前发布，re-key 先建立干净新集基线，load 事件再按序细化 |
| 2026-06-28 | v1.53 | 彻底修复原地切集后进度条/选轨器/已播时长/全屏遮黑冻结（v1.52 仅缓解、未根除） | 见 ADR-0029 v2.2。v1.52 的发布顺序只在「media 重组早于事件到达」时生效，根因仍在：每集状态用 `remember(media)` 重键，而事件收集器 `LaunchedEffect(player)` 在原地切集（复用同一 player）时不重启，持续写首次组合捕获的旧 `MutableState`，切集后组合侧读新的、收集器写旧的，全部冻结在复位值。改为这些状态用稳定 `remember{}`、由收集器独占所有权：在 `StateChanged→Loading`（mpv 每次 loadfile 都发）时复位到新集基线（`rememberUpdatedState(media)` 提供），随后事件在同一收集器协程内按序细化，消除双真相源竞态。进度上报为另一收集器（bridge），属同根因，修后随进度条恢复 |
| 2026-06-28 | v1.54 | 修复切集时旧集仍播一段、不显缓冲、起点闪帧重现 | 见 ADR-0029 v2.3。三处：(1) 旧集立即停——媒体 effect 进入即对在播集 `stop()`，不再让旧集在 prepare 网络往返期间继续播放；(2) 切集中缓冲态——`PlayerRoute` 持 `switching` 标志（停旧集→新集 load 返回为 true），经 `VideoPlayerUi(loadingOverride=)` OR 进 buffering，prepare 窗口内 overlay 显缓冲转圈；(3) 无起点闪帧——`MediaPlayer.load` 新增可选 `startPosition`，透传到 `MpvLoadRequest.startPosition`，两端引擎 `executeLoadLocked` 用它设 mpv `start=`；PlayerRoute 改 `load(startPosition=resume)` 并删除独立 `seek()`，消除 post-load seek 的「先放帧0再跳历史位置」闪帧（原 `pendingSeek→start=` 路径保留为延迟 load 场景回退）。Android 引擎此前无 `start=` 逻辑，一并补上 |
| 2026-07-06 | v1.55 | 移动端播放器 overlay 增加水平拖动 seek、左半屏调亮度/右半屏调音量的触摸手势（含对侧半屏亮度/音量条与居中 seek 预览 HUD） | 见 ADR-0037。手势层仅 `InputProfile.Touch` 且无展开菜单时生效；越过 touchSlop 后按首段主轴锁向（`\|dx\|≥\|dy\|` seek，否则纵向按落点半屏分亮度/音量，50/50 无死区），因 Compose 2D `awaitTouchSlopOrCancel` 为 internal，改用公开 `awaitPointerEvent` 循环手动实现 slop 检测。水平 seek 满屏宽=整片时长比例映射、抬指提交一次绝对目标（总时长未知则置惰）；亮度/音量满屏高=量程相对增量、拖动中实时提交。亮度/音量作为 androidMain 平台副作用（`rememberWindowBrightnessController`/`rememberSystemVolumeController`：窗口 `screenBrightness` 仅会话、退出恢复跟随系统；`AudioManager` STREAM_MUSIC `flag=0` 压制系统 HUD）经 4 个可选参数注入 common，不改 `MediaPlayer` API / expect-actual / `VideoPlayerUi`，桌面零改动。HUD 可见性严格等于拖动进行中、无 linger 计时器。纯映射函数 `seekTargetMillis`/`verticalAdjustFraction`/`formatSignedClock` 覆盖单测，见 `docs/fix-reports/stage-6-mobile-player-touch-gestures.md` |
| 2026-07-06 | v1.56 | 新增「交互与界面选项」设置子页并接入 overlay：3 类手势开关 + 4 项 overlay 显示开关（缓冲速度/系统时间/剩余电量/Logo）+ 长按加速（开关+倍率条 1.0–5.0×+长按滑动调速开关）；引擎接入 mpv `cache-speed` 上报下载速率 | 见 ADR-0038（承接 ADR-0037 平台副作用注入口径）。`PlayerInteractionConfig` 扩为 10 字段，经 `observeConfig()` 持久化，`PlayerRoute` 注入 overlay。手势开关分别门控 v1.55 三类手势；overlay 显示项经 `interactionOptions` 逐项开关；系统时间/剩余电量为「安卓独占」——`rememberSystemTimeLabel`/`rememberBatteryPercent` expect/actual，桌面 actual 返回 null 即隐藏，遵循 ADR-0037 「能力缺席→功能隐藏」口径，非防御性兜底。长按加速用 `AwaitPointerEventScope.withTimeoutOrNull` 竞速 `longPressTimeoutMillis` 检测长按，`PlayerSpeedBoostController` 捕获/恢复 boost 前速率与播放态、`speedBoostActive` 隔离引擎回声，仅 `supportsPlaybackSpeedChange` 时启用。缓冲速度经 `PlayerBufferingState.downloadRateBytesPerSec` 显示，两端引擎新增 `cache-speed`（FormatInt64）ObservedProperty，与 `paused-for-cache` 各保留最新值合成缓冲状态。纯函数 `longPressAdjustedMultiplier`/`formatSpeedMultiplier`/`formatDownloadRate` 覆盖单测，见 `docs/fix-reports/stage-6-player-interaction-options.md` |
| 2026-07-21 | v1.57 | 新增 Windows MediaMP Render API 并存后端与应用内切换，并明确与 mpv `--wid` 路径的渲染/全屏边界 | 见 `docs/stages/changes/stage-6-windows-mediamp-backend-coexistence.md`、`docs/initial-changes/2026-07-21-video-player-backend-mediamp.md` 与 `docs/mediamp-mpv/mediamp-integration.md` |
| 2026-07-22 | v1.58 | 修复 MediaMP 换集旧帧、seek 缓冲提示、缓冲速度常驻采样，并记录无原生 stats feature 的结论 | 见 `docs/mediamp-mpv/fix-report-playback-state-and-buffering.md`；共享 UI 仅消费后端中性首帧/缓冲状态，mpv 路径保持不变 |
| 2026-07-22 | v1.59 | MediaMP 主画布改用非独占 Win32 无边框全屏，修复零 padding、原窗口 placement 恢复，并在交互 resize 期间门控 GPU surface | 见 `docs/mediamp-mpv/adr-0002-compose-window-fullscreen-and-resize.md` 与 `docs/mediamp-mpv/fix-report-fullscreen-window-and-resize.md`；mpv child Canvas + overlay 全屏路径保持不变 |
| 2026-07-22 | v1.60 | 返回详情改为保留 Content 的真实性重读，播放器退出先开始导航动画、再由既有 NonCancellable 生命周期关闭 session/player | 见 `docs/mediamp-mpv/adr-0003-player-exit-and-details-refresh.md` 与 `docs/mediamp-mpv/fix-report-player-exit-and-details-refresh.md`；MediaMP 与 mpv 共用修复 |
| 2026-08-10 | v1.61 | MediaMP 升级 0.3.0：适配器迁移到 playback-state v2，Windows 能力申报按新 runtime 放宽（新增 ac3/eac3/dts/truehd/vorbis/alac、mpeg2/vc1、avi/asf） | 见 ADR-0047；后端边界与 mpv 路径不变，能力申报一致性由 runtime 实测测试守住 |
