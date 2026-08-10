# MediaMP Windows 编解码与容器能力缺口调研报告

> **状态：核心结论已废弃 / Superseded（2026-08-10，MediaMP 0.3.0）。**
>
> 本报告调研的是 MediaMP **0.2.0** runtime 的解码白名单裁剪问题。MediaMP 0.3.0 的官方 runtime
> 已升级到 FFmpeg 8（avcodec-62）并启用了 ac3 / eac3 / dca(DTS) / truehd / vorbis / alac 音频、
> mpeg2video / vc1 视频与 avi / asf / rm 容器（**flv 仍未启用**），本报告认定的能力缺口不复存在。
>
> - **已废弃**：§1 调研目标、§2 结论摘要、§3.1、§3.2（白名单清单）、§5.3 / §5.4（自构建 runtime 与
>   上游 PR 方案）、§6.1–§6.3（实施步骤）——它们的前提「runtime 缺少这些 decoder」已不成立。
> - **继续有效**：**§3.3（能力放宽的次序约束：必须先有 runtime 支持、再放宽 capability，否则 Emby
>   会 direct play 后静默解码失败）**、§4（FFmpeg component 名称映射，仍是查证参考）、§7（验收矩阵）、
>   §8（许可证与专利说明）。
> - 实际放宽结果与执行方式见 **ADR-0047** 与 `mediamp-integration.md` §10；申报与 runtime 实际能力的
>   一致性现由 `MediampRuntimeDecoderMatrixTest`（读真实加载的 libmpv `decoder-list` /
>   `demuxer-lavf-list`）自动守住，不再依赖文档同步。

## 1. 调研目标

> 已废弃 / Superseded：本节描述的缺口在 MediaMP 0.3.0 已消失，见文首说明。

本文调研 MediaMP 0.2.0 提供的 Windows mpv Render API runtime 为什么只支持以下有限格式，以及 Yanamix 应如何补齐能力：

- 音频仅 AAC、Opus、MP3、FLAC，缺少 AC-3、E-AC-3、DTS。
- 视频缺少 MPEG-2 Video、VC-1。
- 容器缺少 AVI、FLV、ASF。

调研范围包括 Yanamix 当前能力声明与 Emby 协商链路、MediaMP Windows native runtime 的 FFmpeg/mpv 构建方式、可替换 runtime 接口、实施方案、验收门禁和许可证影响。

调研日期：2026-07-22。

## 2. 结论摘要

> 已废弃 / Superseded：MediaMP 0.3.0 的 runtime 已自行补齐这些 decoder/demuxer，因此「短期保留窄能力
> 声明 + 长期自建 runtime」的两层方案已无必要；Yanamix 直接按新 runtime 放宽申报即可（ADR-0047）。
> 本节保留的仍然有效的判断是：**能力声明会经 `PlayerCapabilities -> DatasourcePlaybackProfile ->
> Emby DeviceProfile` 链路直接影响 DirectPlay/Transcode 决策，因此不能先于 runtime 放宽。**

能力缺口不是 mpv 上游不支持这些格式，而是 MediaMP 0.2.0 Windows runtime 使用从 `--disable-everything` 开始的裁剪 FFmpeg 构建，只显式启用了少量 decoder、demuxer 和 parser。

Yanamix 的 `mediampWindowsCapabilities()` 当前是对该 runtime 的如实声明。它会经 `PlayerCapabilities -> DatasourcePlaybackProfile -> Emby DeviceProfile` 链路直接影响 Emby 的 DirectPlay/Transcode 决策。因此不能只扩大 Yanamix capability；若 runtime 尚未补齐而先声明支持，Emby 会返回 direct play，MediaMP 随后仍会因 decoder/demuxer 缺失而播放失败。

推荐分两层处理：

1. 短期继续保留现有窄能力声明，让 Emby 对缺失格式转码；无可用转码或需要原始直放时，用户可选择现有 mpv 后端。
2. 根治方案是沿 MediaMP 自己的 Windows 构建链扩充 FFmpeg 白名单，并重建匹配的 FFmpeg DLL、patched libmpv、`mediampv.dll` 和 runtime manifest；真实播放验证通过后，再同步扩大 Yanamix capability 与 Emby DeviceProfile。

普通上游预编译 libmpv 或 Yanamix 现有 Paxton-PKJ libmpv 不能直接替换 MediaMP 的 `libmpv-2.dll`。MediaMP Windows Compose-canvas 路径依赖尚未进入普通发行版的 D3D11 Render API patch，JNI wrapper 与 patched libmpv 必须保持匹配。

## 3. 当前链路与根因

### 3.1 Yanamix 当前依赖与加载方式

Yanamix 使用 Maven Central 发布的 MediaMP 0.2.0：

- `org.openani.mediamp:mediamp-api`
- `org.openani.mediamp:mediamp-mpv`
- `org.openani.mediamp:mediamp-mpv-runtime-windows-x64`

`app/desktop` 通过 `runtimeOnly` 引入 Windows runtime JAR。首次构造 `MpvMediampPlayer` 时，MediaMP 从 classpath runtime JAR 解包 DLL 并完成 native 初始化。

MediaMP 同时支持应用自管 native runtime：在第一个 player/handle 创建前调用 `MpvMediampPlayer.prepareLibraries(path)`，可以指定已有 native 目录；上游 `LibraryLoader.desktop.kt` 最终调用带校验的 `NativeRuntimeLoader.setRuntimeDirectory(...)`。

### 3.2 FFmpeg 白名单裁剪

MediaMP 上游 `buildSrc/src/main/kotlin/ffmpeg/FfmpegTargets.kt` 的 `commonConfigureFlags` 明确：

```text
--disable-everything
```

在此基础上，当前音频 decoder 只显式启用：

```text
aac, opus, mp3, flac
```

当前主要视频 decoder 为：

```text
h264, hevc, av1, vp9, mpeg4
```

当前主要媒体 demuxer 为：

```text
mpegts, mov, matroska, flac, mp3, ogg, aac, concat, hls
```

白名单中没有 AC-3、E-AC-3、DTS、MPEG-2 Video、VC-1 decoder，也没有 AVI、FLV、ASF demuxer。这与 Yanamix 真机观察一致：E-AC-3 direct play 会记录 `Failed to initialize a decoder for codec 'eac3'`，并表现为无声。

### 3.3 能力声明为何不能单独放宽

`mediampWindowsCapabilities()` 当前只声明与官方 runtime 匹配的格式：

- 容器：MKV/MKA、MP4/M4V/MOV、TS/M2TS、WebM。
- 视频：H.264、HEVC 8/10bit、VP9、AV1、MPEG-4 ASP。
- 音频：AAC、MP3、Opus、FLAC。

`shared:data` 将该 profile 映射为 datasource-neutral profile，`datasource:emby` 再将容器和 decoder 集合写入 `DirectPlayProfiles`、`TranscodingProfiles` 和 `CodecProfiles`。

因此顺序必须是：

```text
扩充 native runtime
  -> 验证真实 decoder/demuxer
  -> 扩充 mediampWindowsCapabilities()
  -> 验证 Emby PlaybackInfo 协商为 DirectPlay
```

反向执行会造成能力误报，不能作为临时修复。

## 4. FFmpeg 组件映射

本次目标对应的 FFmpeg 内置组件如下：

| Yanamix 能力 | FFmpeg component | 类型 |
|---|---|---|
| AC-3 | `ac3` | decoder；建议同步启用 `ac3` parser |
| E-AC-3 | `eac3` | decoder；建议同步启用 `ac3` parser |
| DTS | `dca` | decoder；建议同步启用 `dca` parser |
| MPEG-2 Video | `mpeg2video` | decoder；建议同步启用 `mpegvideo` parser |
| VC-1 | `vc1` | decoder；建议同步启用 `vc1` parser |
| AVI | `avi` | demuxer |
| FLV | `flv` | demuxer |
| ASF | `asf` | demuxer |

这些 decoder/demuxer 是 FFmpeg 内置组件，不需要引入 libx264、libx265、FDK-AAC 等额外 codec 库。

容器支持与编码支持是两个维度。启用 AVI/FLV/ASF 只代表能够解析容器；若真实文件包含当前未声明的其他编码，例如 WMV/WMA 系列，仍需按测试样本补充相应 decoder，不能因 demuxer 成功就笼统声明容器内所有内容均可播放。

## 5. 方案比较

### 5.1 保留 Emby 转码

做法：维持当前 `mediampWindowsCapabilities()`，让 Emby 对不支持的容器/编码协商转码。

优点：

- 当前已经生效，不需要 native 构建改动。
- capability 与 runtime 一致，不会制造 direct play 误报。
- 不增加新的 native 发布物和维护链路。

缺点：

- 依赖 Emby 服务器允许且有能力转码。
- 增加服务器 CPU/GPU 负载，可能影响画质、码率、首帧和 seek。
- 本地文件、离线播放或禁用转码的服务端无法通过该路径解决。

结论：作为短期兼容策略保留，但不是根治方案。

### 5.2 复杂格式改用现有 mpv 后端

做法：用户在设置中选择现有 mpv 后端；该后端使用 Paxton-PKJ 自构建全功能 LGPL libmpv，不受 MediaMP FFmpeg 白名单限制。

优点：

- 仓库已经保留完整 mpv 后端和应用内切换入口。
- 不需要修改 MediaMP native runtime。
- 可立即用于无法转码或希望 direct play 的媒体。

缺点：

- Windows mpv 使用 child Canvas + overlay，MediaMP 使用 Compose canvas，两套 surface、全屏与 resize 生命周期不同。
- 目前设置语义是“下次进入播放器生效”，不支持当前 player 无缝热替换。
- 自动按媒体格式选择后端需要在 PlaybackInfo 协商前决定 profile，或引入二阶段协商，不能只在 load 失败后静默切换。

结论：适合作为显式用户选择和诊断逃生口；不建议为本问题优先增加自动后端路由。

### 5.3 自构建 MediaMP Windows runtime

做法：修改 MediaMP FFmpeg 白名单，使用 MediaMP 自己的 native 构建任务重建完整 Windows x64 runtime。

优点：

- 保留 MediaMP Compose-canvas、D3D11 surface ring 和现有 UI/fullscreen 路径。
- 目标格式可以直接播放，不依赖服务端转码。
- 缺失组件均为 FFmpeg 内置组件，构建改动集中且可向上游贡献。

缺点：

- 需要维护 native 构建环境、产物发布和升级回归。
- 不能只替换 FFmpeg 或普通 libmpv DLL；必须保证 patched libmpv、FFmpeg ABI、JNI wrapper 和 runtime manifest 一致。
- Windows D3D11/Skiko interop、长时播放、resize、多显示器仍需完整回归。

结论：推荐的根治方案。

### 5.4 向 MediaMP 上游提交 Issue/PR

做法：向 `open-ani/mediamp` 提交格式需求、FFmpeg 白名单改动、component 检查和 runtime 冒烟测试。

优点：

- 后续可以继续使用官方 Maven runtime，减少 Yanamix 的长期 native 维护成本。
- 其他 MediaMP 用户可共享相同修复。

缺点：

- 合并与发版时间不可控。
- 上游可能希望维持小体积裁剪策略，需要讨论是否按 build variant 或可配置 feature set 提供。

结论：应与本地验证并行推进，不能作为短期唯一方案。

## 6. 推荐实施方案

### 6.1 修改 MediaMP FFmpeg 白名单

在 MediaMP `commonConfigureFlags` 中补充至少以下配置：

```kotlin
add("--enable-decoder=ac3")
add("--enable-decoder=eac3")
add("--enable-decoder=dca")
add("--enable-decoder=mpeg2video")
add("--enable-decoder=vc1")

add("--enable-demuxer=avi")
add("--enable-demuxer=flv")
add("--enable-demuxer=asf")

add("--enable-parser=ac3")
add("--enable-parser=dca")
add("--enable-parser=mpegvideo")
add("--enable-parser=vc1")
```

不能仅检查 configure 命令是否包含这些字符串。FFmpeg 对未知 component 可能不会按预期产生硬失败，应检查 configure summary、生成配置或产物自身的 decoder/demuxer 列表，确认组件确实进入最终库。

若希望 MPEG-2/VC-1 使用 D3D11VA 硬解，应另行核对当前 FFmpeg 版本提供的 Windows hwaccel component 名称及 MediaMP/mpv 的实际选择日志。即使暂不新增对应 hwaccel，软件 decoder 成功也足以支持 Yanamix 按“能 decode”声明 DirectPlay；硬解成功与否不应提前缩窄 DeviceProfile。

### 6.2 重建匹配的 MediaMP runtime

在 MediaMP checkout 中使用 Windows Gradle Wrapper 执行：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
.\gradlew.bat :mediamp-mpv:mpvAssembleWindowsX64
.\gradlew.bat :mediamp-mpv:mpvRuntimeJarWindowsX64
```

`mpvAssembleWindowsX64` 会基于 MediaMP 的 FFmpeg install prefix 构建 patched libmpv 和 JNI wrapper，并组装依赖 DLL。最终 runtime 应作为整体分发，不能从其他 libmpv 发行版挑选单个 DLL 混装。

### 6.3 在 Yanamix 中接入

优先选择版本化、可复现的内部 Maven artifact，替换 `app/desktop` 当前官方 runtime 的 `runtimeOnly` 坐标；MediaMP API/Kotlin artifact 仍保持 0.2.0 对应版本，避免 JNI/API 漂移。

开发期也可在创建首个 `MpvMediampPlayer` 前调用：

```kotlin
MpvMediampPlayer.prepareLibraries(runtimeDirectory)
```

该方式适合本地验收，不应以开发机绝对路径作为正式发布方案。

### 6.4 最后同步 capability

只有在目标 runtime 的真实媒体矩阵通过后，才向 `mediampWindowsPlaybackProfile()` 增加：

- `PlayerAudioCodec.Ac3`
- `PlayerAudioCodec.Eac3`
- `PlayerAudioCodec.Dts`
- `PlayerVideoDecoder.Mpeg2`
- `PlayerVideoDecoder.Vc1`
- `PlayerMediaContainer.Avi`
- `PlayerMediaContainer.Flv`
- `PlayerMediaContainer.Asf`

同步更新 MediaMP capability tests、`shared:data` profile mapper fixture、Emby DeviceProfile mapper tests，并观察 PlaybackInfo 响应从转码变为 DirectPlay/DirectStream。

## 7. 验收矩阵

### 7.1 Native component 门禁

- FFmpeg 构建结果明确包含 `ac3`、`eac3`、`dca`、`mpeg2video`、`vc1` decoder。
- FFmpeg 构建结果明确包含 `avi`、`flv`、`asf` demuxer。
- runtime JAR manifest、DLL 集与构建输出一致。
- `mediampv.dll`、patched `libmpv-2.dll` 和 FFmpeg DLL major ABI 匹配。

### 7.2 独立媒体样本

至少准备以下可识别来源、可重复使用的短样本：

- MKV + AC-3
- MKV + E-AC-3
- MKV + DTS
- MPEG-TS 或 MPEG-PS + MPEG-2 Video
- ASF + VC-1
- AVI + MPEG-4 ASP/MP3
- FLV + H.264/AAC

分别验证：首帧、音频输出、duration、seek、pause/resume、轨道切换、结束事件和 release。容器与 codec 应交叉覆盖，避免只验证“能打开文件”而未验证目标 decoder。

### 7.3 Yanamix/Emby 链路

- MediaMP backend capability 与实际 runtime 一致。
- Emby PlaybackInfo 请求的 DeviceProfile 包含新增容器和 decoder。
- 支持样本协商为 DirectPlay 或符合预期的 DirectStream，不再因能力缺失转码。
- `requiredHttpHeaders`、外挂字幕、内封字幕、resume、seek 和 stop reporting 保持正常。
- 不支持的真实编码仍显式协商转码或暴露错误，不伪造成功。

### 7.4 Windows 渲染回归

- Compose-canvas 首帧与换集 first-frame mask。
- 窗口 resize 退出后 surface 正常恢复。
- 窗口化、最大化、全屏进入/退出和原 placement 恢复。
- 多显示器、混合 DPI、Alt+Tab、Win+D。
- 长时播放、连续 seek、连续 resize、退出释放。
- 安装包环境可从正式 runtime 位置加载，不依赖开发机 Gradle cache。

## 8. 许可证与发布影响

Yanamix 当前依赖的 MediaMP 0.2.0 runtime POM 按 GPLv3 声明，项目文档也按 GPLv3 runtime 处理。仅启用上述 FFmpeg 内置 decoder/demuxer，不需要引入 GPL/nonfree 外部 codec 库，原则上不会单独改变当前 GPLv3 分发口径；正式发布仍需继续满足既有 GPLv3 对应源码、许可证和构建可获取性要求。

如果未来希望生成 LGPL runtime，应作为独立工程处理：

- mpv 使用 `-Dgpl=false`。
- FFmpeg 禁用 GPL/nonfree 组件并审计全部子项目和链接方式。
- 保留 MediaMP D3D11 patch 后重新核对其文件许可证、JNI wrapper 与完整组合产物。
- 完成 LGPL 动态/静态链接与可重新链接要求的发布审计。

开源许可证不自动授予专利许可。AC-3、E-AC-3、DTS、MPEG-2、VC-1 在目标发行国家或地区的专利状态与授权需求，应由发布方单独评估。

## 9. 风险与非目标

- 本报告没有执行 MediaMP native 重编译，也没有宣称目标格式已经通过真实播放。
- 本报告不建议加入 direct play 失败后的静默自动换后端或自动转码 fallback；若未来需要，应先定义可观察的错误、协商重入与 session 清理语义。
- 本报告不改变当前后端默认值、设置生效语义、播放器公共 API 或 Stage 6 目标。
- 本报告不以启用 AVI/FLV/ASF demuxer 替代对容器内实际 codec 的逐项验证。
- 本报告不处理 Linux、Android MediaMP runtime 的同类能力扩展。

## 10. 证据与参考

### 10.1 项目内证据

- `shared/video-player/video-player-backend-mediamp/src/desktopMain/kotlin/me/paxton/yanamix/videoplayer/backend/mediamp/MediampCapabilities.kt`
- `shared/video-player/video-player-backend-mediamp/src/desktopMain/kotlin/me/paxton/yanamix/videoplayer/backend/mediamp/DesktopMediampPlatform.kt`
- `shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/playback/PlayerPlaybackProfileMapper.kt`
- `datasource/emby/src/commonMain/kotlin/me/paxton/yanamix/datasource/emby/mapper/EmbyDeviceProfileMapper.kt`
- `app/desktop/build.gradle.kts`
- `gradle/libs.versions.toml`
- `docs/mediamp-mpv/mediamp-integration.md`
- `docs/stages/changes/stage-6-windows-mediamp-backend-coexistence.md`

### 10.2 MediaMP 上游证据

- FFmpeg 构建白名单：<https://github.com/open-ani/mediamp/blob/main/buildSrc/src/main/kotlin/ffmpeg/FfmpegTargets.kt>
- Windows native runtime loader：<https://github.com/open-ani/mediamp/blob/main/mediamp-mpv/src/desktopMain/kotlin/LibraryLoader.desktop.kt>
- Windows D3D11 Render API 方案：<https://github.com/open-ani/mediamp/blob/main/mediamp-mpv/mpv-d3d11-rendering.md>
- MediaMP 仓库：<https://github.com/open-ani/mediamp>

### 10.3 mpv 与 FFmpeg 官方资料

- mpv Windows 构建：<https://github.com/mpv-player/mpv/blob/master/DOCS/compile-windows.md>
- mpv README 与许可证入口：<https://github.com/mpv-player/mpv/blob/master/README.md>
- FFmpeg codec 文档：<https://ffmpeg.org/ffmpeg-codecs.html>
- FFmpeg format 文档：<https://ffmpeg.org/ffmpeg-formats.html>

### 10.4 调研时使用的可复现命令

```powershell
smart-search doctor --format json
smart-search fetch "https://raw.githubusercontent.com/open-ani/mediamp/main/buildSrc/src/main/kotlin/ffmpeg/FfmpegTargets.kt" --format markdown
smart-search fetch "https://raw.githubusercontent.com/open-ani/mediamp/main/mediamp-mpv/src/desktopMain/kotlin/LibraryLoader.desktop.kt" --format markdown
smart-search fetch "https://raw.githubusercontent.com/open-ani/mediamp/main/mediamp-mpv/mpv-d3d11-rendering.md" --format markdown
smart-search fetch "https://raw.githubusercontent.com/mpv-player/mpv/master/DOCS/compile-windows.md" --format markdown
smart-search fetch "https://raw.githubusercontent.com/mpv-player/mpv/master/README.md" --format markdown
ffmpeg -hide_banner -decoders
ffmpeg -hide_banner -demuxers
```

调研时 `smart-search doctor` 的主搜索 provider 因配置模型不可用返回 HTTP 503，但 Tavily fetch 与 Context7 能力可用；本报告的关键外部结论均来自成功抓取的官方源码/文档，并与本地 MediaMP 参考 checkout `D:\code\mediamp` 交叉核验。
