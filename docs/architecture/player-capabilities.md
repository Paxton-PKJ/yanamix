# Emby 播放器能力清单

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["architecture/player-capability-reference"],"sources":["docs/architecture/playback.md","docs/mediamp-mpv/mediamp-integration.md"]} -->

> [统一播放器后端决定](../adr/822701f8-ee64-44fa-8934-ef0e9ee45cbb-mediamp-platform-players.md)生效后，具体平台差异以[播放器后端](player-backends.md)和对应源码为准。下文旧 Android libmpv 的字幕、解码和 JNI 验证不能移用到 ExoPlayer。

> 2026-10-02 职责校准：本清单保留能力分类与早期目标，不是“当前每个后端已支持”的验收矩阵，也不再按 P0/P1/P2 强制阶段排期。现行能力/协商边界归 [播放契约](playback.md)，具体后端差异归 [MediaMP 集成](../mediamp-mpv/mediamp-integration.md) 与各后端声明；旧 Stage 6 spike 只证明原版本。特别是原生字幕、硬解、HLS seek、自动降级、转码释放及 Linux/iOS/macOS 支持，不能仅因在下表出现就宣称已实现。预览协议实际采用 Emby ThumbnailSet，不把清单中的 Trickplay 泛称当作 Jellyfin endpoint 接入依据。

> 范围说明：本清单针对 **播放器（Player）**，即"接收媒体流 → 解码 → 渲染 → 回报"的播放内核及其 Emby 协议适配层。**不包含**登录鉴权 UI、媒体库浏览、刮削、用户管理、服务器设置等**客户端（Client）**职责。
>
> 优先级：**P0** = 可用所需的核心能力 / **P1** = 体验所需的重要能力 / **P2** = 增强或可选能力。

---

## MediaMP能力与证据的后续校准

2026-10-04在`a49bfae6`全文审定[0.2.0能力研究](../mediamp-mpv/research-report-windows-codec-container-capability.md)与[集成说明](../mediamp-mpv/mediamp-integration.md)，静态全文读MediampCapabilities及MediampRuntimeDecoderMatrixTest；未运行native或读取外部制品。0.3.0的本仓声明有AVI/ASF、AC3/EAC3/DTS/TrueHD/Vorbis/ALAC、MPEG2/VC1等，仍无FLV；RM支持的原描述不在现枚举申报，audio passthrough为空，不能把decode集合称为位流直通。

现matrix用例在非Windows直接return；Windows路径创建无媒体实例，检查固定八decoder、avi/asf两demuxer和flv不存在。它没有从整个PlayerCapabilities自动生成全部断言，也不播放对应媒体、审runtime manifest/许可证或验证设备硬解。因此旧研究“申报与实际自动守住”只按这些具体项目解释，不把测试名、regex命中或本批文档通过扩大为全矩阵当前运行成功。原EAC3单项历史成功和其余格式未验分别保留。

## 1. 封装格式（容器）解析

| 能力 | 优先级 | 说明 |
|---|---|---|
| MKV / MKA | P0 | Emby 直连播放最常见格式，必须支持 |
| MP4 / M4V / MOV | P0 | 移动端与流式核心格式 |
| TS / M2TS / MPEG-TS | P0 | HLS 切片与录制内容 |
| WebM | P1 | VP9/AV1 常见封装 |
| AVI / FLV / WMV(ASF) | P1 | 老旧媒体库兼容 |
| MPEG-PS / VOB / OGM | P2 | 兼容性补充 |
| 封装元数据读取 | P0 | 轨道列表、时长、章节、附件字体（ASS 用） |

## 2. 视频解码

| 能力 | 优先级 | 说明 |
|---|---|---|
| H.264 / AVC | P0 | 解码底线 |
| H.265 / HEVC（8/10bit） | P0 | 4K/HDR 主力编码 |
| VP9 | P1 | WebM/网络流 |
| AV1 | P1 | 新一代编码，逐渐普及 |
| MPEG-2 / MPEG-4 ASP / VC-1 | P1 | 旧片源兼容 |
| **硬件解码** | P0 | 关键：调用 GPU 解码，避免高码率卡顿/发热 |
| └ VideoToolbox | P0 | iOS / macOS |
| └ MediaCodec | P0 | Android |
| └ D3D11VA / DXVA2 | P0 | Windows |
| └ VAAPI / VDPAU | P1 | Linux |
| └ NVDEC / NVENC | P1 | NVIDIA 平台 |
| 硬解失败软解回退 | P0 | 保证可播放性 |

## 3. HDR / 色彩

| 能力 | 优先级 | 说明 |
|---|---|---|
| HDR10 | P1 | 静态元数据 HDR |
| HLG | P1 | 广播级 HDR |
| HDR10+ | P2 | 动态元数据 |
| Dolby Vision（含 Profile 处理） | P2 | 杜比视界，平台依赖强 |
| HDR → SDR Tone Mapping | P1 | 非 HDR 屏幕上正确显示 |
| 色彩空间转换（BT.601/709/2020） | P1 | 避免偏色 |

## 4. 音频解码与输出

| 能力 | 优先级 | 说明 |
|---|---|---|
| AAC / MP3 / AC3 / EAC3 | P0 | 主流音频软解 |
| FLAC / ALAC / Opus / Vorbis | P1 | 无损与开源音频 |
| DTS / DTS-HD MA | P1 | 高码率音轨 |
| TrueHD / Dolby Atmos | P2 | 顶级音频格式 |
| **音频直通（Passthrough/Bitstream）** | P1 | DTS-HD/TrueHD/Atmos 原码输出至功放 |
| 多声道处理（5.1 / 7.1） | P1 | 声道映射正确 |
| 声道下混（Downmix 5.1→2.0） | P1 | 双声道设备播放 |
| 音量归一化 / 增益调节 | P2 | 听感一致性 |
| 音频延迟（音画同步微调） | P1 | 手动校正 A/V sync |

## 5. 字幕

| 能力 | 优先级 | 说明 |
|---|---|---|
| SRT / WebVTT | P0 | 文本字幕 |
| ASS / SSA（样式/特效/字体/定位） | P0 | 需完整渲染样式，含内封字体 |
| PGS（图形字幕） | P0 | Stage 6 libmpv 必须原生叠加渲染，不要求服务端烧录 |
| VobSub / DVD Sub / DVB Sub | P0 | Stage 6 libmpv 必须原生叠加渲染，不要求服务端烧录 |
| 内封字幕加载 | P0 | 从容器读取字幕轨 |
| 外挂字幕加载（含服务器下发 URL） | P0 | Emby 外挂字幕 |
| 多字幕轨实时切换 | P0 | |
| 字幕样式自定义（字体/字号/颜色/描边/位置） | P1 | |
| 字幕时间轴偏移调整 | P1 | 不同步时手动校正 |
| 字幕烧录（Burn-in）识别与处理 | P1 | 只作为服务器返回状态识别；Stage 6 mpv profile 不得把能力矩阵字幕声明为必须烧录 |

## 6. 播放控制

| 能力 | 优先级 | 说明 |
|---|---|---|
| 播放 / 暂停 / 停止 | P0 | |
| Seek（精准 + 关键帧定位） | P0 | 包含转码流 seek |
| 续播（Resume 到上次位置） | P0 | 配合服务器进度 |
| 倍速播放（0.5x–4x） | P1 | |
| 章节（Chapter）导航 | P1 | |
| 音轨 / 字幕轨切换 | P0 | |
| A/V 同步与手动音画校正 | P1 | |
| 逐帧前进/后退 | P2 | |
| AB 循环 | P2 | |
| 截图 / 帧导出 | P2 | |

## 7. 流媒体与网络

| 能力 | 优先级 | 说明 |
|---|---|---|
| HTTP / HTTPS 直连播放 | P0 | Direct Play 基础 |
| HLS 播放（含转码流 seek） | P0 | 服务器转码下发 |
| 自定义 HTTP Header（Token/UA） | P0 | 携带 Emby 鉴权 |
| Range 请求（按字节 seek） | P0 | 直连 seek |
| DASH | P2 | 部分场景 |
| 自适应码率（ABR） | P1 | 网络波动适配 |
| 缓冲管理（预加载 / 缓冲区可配） | P1 | |
| 带宽探测 | P1 | 转码码率决策参考 |
| 断线重连 | P1 | 弱网鲁棒性 |

## 8. Emby 服务器协同（核心区分点）

| 能力 | 优先级 | 说明 |
|---|---|---|
| **DeviceProfile 生成与上报** | P0 | 声明支持的容器/编码/码率/字幕，决定直连或转码 |
| PlaybackInfo 请求 | P0 | 获取播放 URL 与转码决策 |
| Direct Play / Direct Stream / Transcode 配合 | P0 | 三种模式正确处理 |
| 转码会话管理（创建/保持/释放） | P0 | 停止时通知服务器结束转码，避免资源占用 |
| 进度回报 PlaybackStart | P0 | |
| 进度回报 PlaybackProgress（定时上报） | P0 | 续播、已观看状态依赖 |
| 进度回报 PlaybackStopped | P0 | |
| MediaSource 选择（多版本/多轨） | P1 | 选定播放源与音轨/字幕轨 |
| 服务器端 seek（转码流重定位） | P0 | 转码时 seek 需重新起转码点 |
| 直连失败自动降级转码 | P1 | 容错回退 |
| 鉴权 Token 传递（X-Emby-Token / api_key） | P0 | |
| 外挂字幕 URL 获取 | P0 | |
| 转码参数协商（目标码率/分辨率/编码） | P1 | |
| 跳过片头/片尾（Intro/Credits Skip） | P2 | Emby 媒体段功能 |
| Trickplay / BIF 缩略图（进度条预览） | P2 | 拖动预览 |
| Live TV 直播流播放 | P2 | 直播频道 |

## 9. 渲染与显示

| 能力 | 优先级 | 说明 |
|---|---|---|
| 渲染后端（OpenGL/Metal/Vulkan/D3D） | P0 | |
| 画面比例（16:9 / 4:3 / 填充 / 适应） | P1 | |
| 缩放 / 裁剪 | P1 | |
| 去隔行（Deinterlacing） | P1 | 隔行片源 |
| 帧率匹配 / 刷新率切换（24p 判定） | P2 | 避免抖动（平台依赖） |
| 视频滤镜（锐化/降噪） | P2 | 可选增强 |
| HiDPI / 多分辨率适配 | P1 | |

## 10. 平台适配与系统集成

| 能力 | 优先级 | 说明 |
|---|---|---|
| 跨平台内核封装（统一接口） | P0 | iOS/Android/Win/macOS/Linux/TV 视目标而定 |
| 系统媒体控制（锁屏/通知栏/MediaSession） | P1 | 移动端必备体验 |
| 音频焦点管理 | P1 | 移动端打断/恢复 |
| 后台播放 / 画中画（PiP） | P1 | |
| TV 端遥控器交互适配 | P1 | 若目标含 TV |
| 投屏端点（AirPlay/Chromecast 作为接收/发送） | P2 | 视需求而定 |

## 11. 性能与资源

| 能力 | 优先级 | 说明 |
|---|---|---|
| 起播速度优化（首帧时间） | P1 | 体验关键指标 |
| 内存 / 缓存管理 | P1 | 防 OOM 与泄漏 |
| 预加载下一集 | P2 | 连续观看流畅 |
| 电量优化 | P2 | 移动端续航 |
| 多实例管理 | P2 | |

---

## 建议的能力分层（供排期参考）

- **MVP（第一阶段，全 P0）**：选定播放内核 → 主流容器/编码软硬解 → 字幕矩阵（SRT/WebVTT/ASS/SSA/PGS/VobSub/DVD Sub/DVB Sub）由 libmpv 原生渲染 → 播放控制（播放/暂停/seek/续播/轨道切换）→ HTTP 直连 + HLS 转码流 → **DeviceProfile 上报 + PlaybackInfo + 三段进度回报 + 转码会话管理**。完成即可在 Emby 上正确点播、续播、状态同步。
- **第二阶段（P1）**：HDR/Tone Mapping、音频直通与多声道、倍速/章节、ABR 与缓冲优化、系统媒体控制、直连失败降级、起播优化。
- **第三阶段（P2）**：Dolby Vision/Atmos、跳过片头片尾、Trickplay 预览、Live TV、投屏、预加载、逐帧/AB 循环等增强项。

> 备注：DeviceProfile 与服务器交互的具体 API 字段建议以目标 Emby Server 版本的官方文档/Swagger 为准，不同版本接口可能略有差异。

## Stage 6.2 公共能力字段审计

Stage 6.2 已将 MVP/P0 能力拆到 Yanamix 自有公共字段，字段同时存在于 `video-player-api` 的播放器侧 profile 与 `datasource-api` 的 datasource-neutral playback profile。二者通过 `shared:data` mapper 转换，`datasource-api` 不依赖播放器 API，Emby DTO 仍只允许存在于 `datasource/emby` 内部。

| 能力域 | 公共字段 |
|---|---|
| 容器 | `PlayerPlaybackProfile.containers` / `DatasourcePlaybackProfile.containers`：MKV/MKA、MP4/M4V/MOV、MPEG-TS/M2TS，并保留 WebM、AVI、FLV、ASF 扩展位 |
| 视频 decode | `video.decoders`：H.264、HEVC 8bit、HEVC 10bit，并保留 VP9、AV1、MPEG-2、MPEG-4 ASP、VC-1；字段表示“能 decode”，不把硬解是否成功作为 PlaybackInfo 前置门槛 |
| 硬件解码 | `video.hardwareAcceleration`：Android MediaCodec、Windows D3D11VA/DXVA2、Linux VAAPI/VDPAU、NVDEC；仅表达后端可尝试的硬解路径，不作为弱设备性能 gating |
| 音频 | `audio.decoders` 与 `audio.passthrough` 分开：AAC、MP3、AC3、EAC3、DTS、FLAC、Opus、Vorbis、ALAC、TrueHD；不把“不做 passthrough”误写成“不能 decode” |
| 字幕 | `subtitles.profiles`：SRT、WebVTT、ASS/SSA、PGS、VobSub/DVDSub/DVBSub 与 `Embedded`、`ExternalUrl`、`HlsSegment`、`BurnInRequired` delivery；Stage 6 mpv profile 必须为能力矩阵字幕声明 libmpv 原生渲染，不得为这些格式生成 `BurnInRequired` |
| 网络 | `network.protocols`、`supportsCustomHttpHeaders`、`supportsRangeSeek`：HTTP/HTTPS、HLS、自定义 header、Range seek |
| 控制 | `controls` 与播放器既有布尔能力映射：play/pause/stop、seek/resume、音轨/字幕轨/视频轨/source 选择、倍速 |
| Surface | `surface.supportedHosts` / `renderPaths`：Android Java `Surface`、Windows desktop child window；Stage 6 当前不提供 desktop OpenGL render target，也不提供 Linux surface runtime |
| 事件 | `events`：state、position、buffering、tracks、source、surface、seek completed、pause checkpoint |

当前验证边界：

- Windows Desktop spike 已验证 `Paxton-PKJ/libmpv` 自构建 LGPL Windows x86_64 产物、`SwingPanel` + AWT heavyweight child window + `--wid` 的 surface 路径、seek、pause/play、D3D11VA、HDR/SDR 与内封 PGS 字幕。
- Android `Paxton-PKJ/libmpv` 自构建 LGPL 产物已验证 Java `Surface` `--wid`、`vo=gpu-next`、decode、headers、HDR/SDR 与内封 PGS 字幕；当前附件包含 `libmpv-lgpl-android-arm64-v8a.zip` 与 `libmpv-lgpl-android-armeabi-v7a.zip`；旧 media-kit full 变体不作为当前 Android 集成依据
- Emby `DeviceProfile` DTO / mapper 属于 Stage 6.3，必须继续以本节字段为输入，不得在 datasource 内硬编码 mpv 能力。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-06-10 | v1.1 | 补充 Stage 6.2 公共能力字段审计结果 | 阶段 6.2 需要把 MVP/P0 能力拆到 `video-player-api` 与 datasource-neutral profile，供后续 Emby DeviceProfile mapper 使用 |
| 2026-06-11 | v1.2 | 移除 Stage 6 公共 surface 契约中的 desktop OpenGL render target 扩展，并更新 native 结论 | Stage 6.1 spike 已确认 Windows 使用 `Paxton-PKJ/libmpv` 自构建 LGPL Windows x86_64 产物与 `--wid` child-window，Android 使用 `Paxton-PKJ/libmpv` 自构建 LGPL `gpu-next` 产物，旧 render API 与 media-kit full 结论不再作为集成依据 |
