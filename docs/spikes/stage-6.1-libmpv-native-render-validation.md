# Stage 6.1 自建 LGPL libmpv 原生渲染验证报告

本报告由 Android 与 Windows 自建 LGPL libmpv 验证记录合并而成，覆盖旧版 Stage 6.1 原生渲染报告。

## Android 验证


**日期**：2026-06-13

## 结论

**Go：`Paxton-PKJ/libmpv` 自构建 LGPL `libmpv-lgpl-android-arm64-v8a.zip` 能在 Android 端按 Stage 6.1 参数播放《星际穿越》。**

HDR 与 SDR 各复测一次，均能完成 libmpv 初始化、打开 Emby direct MKV URL、识别 11 条媒体轨、选中 PGS 字幕轨、输出 `gpu-next` 视频画面并推进 `time-pos`。两次测试均触发 30 秒自动关闭，日志记录 `auto_close_observed=true`。

本轮未再出现上一版产物的 HTTPS/networking 失败：

```text
https protocol not found
Protocol not found
```

## 验证对象

* 来源：`Paxton-PKJ/libmpv`
* 当前附件：`C:\Users\52563\Downloads\libmpv-lgpl-android-arm64-v8a.zip`
* SHA256：`7207F115CAF92CB902F3FD798A726CE0EF37F9448E9C2A41244D749BFE5E222D`
* ABI：`arm64-v8a`
* zip 内容：
  * `libmpv.so`
  * `libavcodec.so` / `libavdevice.so` / `libavfilter.so` / `libavformat.so` / `libavutil.so` / `libswresample.so` / `libswscale.so`
  * `libplacebo.so`
  * `include/mpv/*.h`

补充附件：

* `C:\Users\52563\Downloads\libmpv-lgpl-android-armeabi-v7a.zip`
* SHA256：`8CD9E2F2211E81757F6722E5437518AF4D9C00947C60105BEB088068C2BB4BE8`
* ABI：`armeabi-v7a`
* zip 内容与 arm64-v8a 同构：`libmpv.so`、FFmpeg LGPL 动态库、`libplacebo.so`、`include/mpv/*.h`

## 环境

* 设备：`4cc7e3f0`
* 型号：`M2012K11C`
* Android：`14`
* CPU ABI：`arm64-v8a`
* APK：`shared/video-player/video-player-backend-mpv/build/spike-runtime/android-app/build/outputs/apk/debug/YanamixMpvAndroidSpike-debug.apk`

APK native 清单：

```text
lib/arm64-v8a/libavcodec.so
lib/arm64-v8a/libavdevice.so
lib/arm64-v8a/libavfilter.so
lib/arm64-v8a/libavformat.so
lib/arm64-v8a/libavutil.so
lib/arm64-v8a/libc++_shared.so
lib/arm64-v8a/libmpv.so
lib/arm64-v8a/libplacebo.so
lib/arm64-v8a/libswresample.so
lib/arm64-v8a/libswscale.so
lib/arm64-v8a/libyanamix_mpv_spike.so
```

## 播放输入

播放输入沿用 Stage 6.1 Android 验证参数：

* 媒体项：`194319`，《星际穿越》
* 起播点：`start=1260`，第 21 分钟
* 来源：Emby `PlaybackInfo` 返回的 direct 原始 MKV URL
* 输入协商结果：`source_delivery=direct`
* 轨道计数：`video=1`、`audio=3`、`subtitle=7`
* 请求 header 数量：`2`

HDR 参数：

```text
vo=gpu-next
gpu-api=opengl
gpu-context=android
opengl-es=yes
force-window=yes
android-surface-size=2320x1080
hwdec=mediacodec-copy
target-colorspace-hint=yes
hdr-compute-peak=no
blend-subtitles=no
sub-hdr-peak=sdr
image-subs-hdr-peak=sdr
```

SDR 参数：

```text
vo=gpu-next
gpu-api=opengl
gpu-context=android
opengl-es=yes
force-window=yes
android-surface-size=2320x1080
hwdec=mediacodec-copy
target-prim=bt.709
target-trc=gamma2.2
tone-mapping=bt.2390
tone-mapping-param=0.25
gamut-mapping-mode=perceptual
hdr-compute-peak=yes
hdr-contrast-recovery=0.25
blend-subtitles=no
sub-hdr-peak=sdr
image-subs-hdr-peak=sdr
```

## Harness

验证使用临时 spike APK 中的自编 JNI wrapper：`libyanamix_mpv_spike.so`，直接链接用户自建 `libmpv.so` 与 `libavcodec.so`。APK 未包含旧的第三方 `libplayer.so` wrapper。

为适配本次 zip 展开结构，spike 工程的 NDK include 路径指向：

```text
vendor/self-built-lgpl-arm64-v8a/mpv-install-android-arm64-v8a/include
```

## HDR 结果

日志路径：

```text
shared/video-player/video-player-backend-mpv/build/spike-runtime/android-app/result-hdr-gpu-next-self-built-lgpl-android.txt
```

关键证据：

```text
spike=stage-6.1-android-self-built-lgpl-direct-jni profile=hdr
artifact=self-built/libmpv-lgpl-android-arm64-v8a.zip sha256=7207F115CAF92CB902F3FD798A726CE0EF37F9448E9C2A41244D749BFE5E222D
av_jni_set_java_vm=0
set_option vo=gpu-next code=0
set_option gpu-api=opengl code=0
set_option gpu-context=android code=0
set_option hwdec=mediacodec-copy code=0
set_option target-colorspace-hint=yes code=0
set_option hdr-compute-peak=no code=0
mpv_initialize code=0
loadfile code=0 url=<redacted>
property label=file-loaded track-list/count=11
property-change hwdec-current=mediacodec-copy
property-change sid=3
AO: [audiotrack] 48000Hz 5.1 6ch s16
VO: [gpu-next] 3840x2160 nv12
property-change time-pos=1260.000000
property-change time-pos=1274.440000
auto_close_observed=true
```

HDR 色彩观察：

```text
property-change video-params/primaries=bt.2020
property-change video-params/gamma=pq
property label=video-reconfig video-out-params/primaries=bt.2020
property label=video-reconfig video-out-params/gamma=pq
```

## SDR 结果

日志路径：

```text
shared/video-player/video-player-backend-mpv/build/spike-runtime/android-app/result-sdr-gpu-next-self-built-lgpl-android.txt
```

关键证据：

```text
spike=stage-6.1-android-self-built-lgpl-direct-jni profile=sdr
artifact=self-built/libmpv-lgpl-android-arm64-v8a.zip sha256=7207F115CAF92CB902F3FD798A726CE0EF37F9448E9C2A41244D749BFE5E222D
av_jni_set_java_vm=0
set_option vo=gpu-next code=0
set_option gpu-api=opengl code=0
set_option gpu-context=android code=0
set_option hwdec=mediacodec-copy code=0
set_option target-prim=bt.709 code=0
set_option target-trc=gamma2.2 code=0
set_option tone-mapping=bt.2390 code=0
set_option tone-mapping-param=0.25 code=0
set_option gamut-mapping-mode=perceptual code=0
set_option hdr-compute-peak=yes code=0
set_option hdr-contrast-recovery=0.25 code=0
mpv_initialize code=0
loadfile code=0 url=<redacted>
property label=file-loaded track-list/count=11
property-change hwdec-current=mediacodec-copy
property-change sid=3
AO: [audiotrack] 48000Hz 5.1 6ch s16
VO: [gpu-next] 3840x2160 nv12
property-change time-pos=1260.000000
property-change time-pos=1277.443000
auto_close_observed=true
```

SDR 色彩观察：

```text
property-change video-params/primaries=bt.2020
property-change video-params/gamma=pq
property label=video-reconfig video-out-params/primaries=bt.2020
property label=video-reconfig video-out-params/gamma=pq
```

## 自动关闭说明

本次 spike harness 按验证条件保留 30 秒自动关闭：

* 触发条件：Activity native start 后延迟 `30000ms` 调用 `finish()`。
* 目的：自动结束一次 HDR / SDR 真机验证，避免人工关闭影响记录。
* 影响范围：仅 `build/spike-runtime/android-app` 临时 spike APK，不进入生产播放器后端。
* 结果：HDR / SDR 日志均记录 `auto_close_observed=true`。

由于播放初始化、demux 与首帧输出会占用启动时间，日志中可见的 `time-pos` 推进分别约为 HDR `14.44s`、SDR `17.443s`；同时两次均已进入真实播放链路并输出 `VO: [gpu-next] 3840x2160 nv12`。

## 非阻塞观察项

以下日志仍出现，但未阻止本轮 HDR / SDR 播放：

```text
set_option sub-hdr-peak=sdr code=-5
set_option image-subs-hdr-peak=sdr code=-5
pl_gpu_create_gl: OpenGL error: GL_INVALID_OPERATION
libplacebo compiled without LittleCMS 2 support!
hevc_mediacodec: Both surface and native_window are NULL
```

其中 `sub-hdr-peak` / `image-subs-hdr-peak` 返回 `code=-5` 表示当前 libmpv 对这两个选项未接受；`hevc_mediacodec` 的初始 surface 日志之后，播放器仍成功进入 `hwdec-current=mediacodec-copy` 和 `VO: [gpu-next]`。

## 结论摘要

* HTTPS/networking：通过，未再出现 protocol not found。
* mpv 初始化：HDR / SDR 均 `mpv_initialize code=0`。
* 媒体打开：HDR / SDR 均 `loadfile code=0`。
* 真实轨道：HDR / SDR 均 `track-list/count=11`。
* 视频输出：HDR / SDR 均 `VO: [gpu-next] 3840x2160 nv12`。
* 硬解状态：HDR / SDR 均观察到 `hwdec-current=mediacodec-copy`。
* 字幕轨：HDR / SDR 均观察到 `sid=3`，对应 `chs&eng` PGS 字幕。
* 自动关闭：HDR / SDR 均 `auto_close_observed=true`。

## Windows 验证


**日期**：2026-06-13

## 结论

**Go：`Paxton-PKJ/libmpv` 自构建 LGPL `libmpv-lgpl-windows-x86_64.zip` 能在 Windows 端按 Stage 6.1 参数播放《星际穿越》，且本轮 `d3d11va` 硬解已成功启用。**

HDR 与 SDR 各测试一次，均完成 libmpv 初始化、打开 Emby direct MKV URL、识别 11 条媒体轨、选中内封 PGS 字幕轨、使用 `gpu-next` + D3D11 输出 4K HEVC Main10 画面，并在视频输出配置后继续播放 30 秒自动关闭。

本轮与上一版自建 Windows 产物的关键差异是：

```text
set_option gpu-api=d3d11 code=0
set_option gpu-context=d3d11 code=0
option_snapshot ... hwdec=d3d11va hwdec-current=d3d11va ...
Using hardware decoding (d3d11va).
VO: [gpu-next] 3840x2160 d3d11[p010]
```

因此，上一轮记录的 `d3d11va` 零拷贝硬解失败问题已由新构建产物修复。

## 验证对象

* 来源：`Paxton-PKJ/libmpv`
* 当前附件：`C:\Users\52563\Downloads\libmpv-lgpl-windows-x86_64.zip`
* 压缩包 SHA256：`A68E26D9F51682F43A10A994FCF610F55451B8201F3ABC0BF61E445435E3CC72`
* `bin/libmpv-2.dll` SHA256：`3B74300892E3DCB956739597E6B4F8F0E0C087EBE9DEDFEC579CB6A8DB06537E`
* 平台：Windows x86_64
* 自建 runtime 展开目录：`shared/video-player/video-player-backend-mpv/build/spike-runtime/native/windows/self-built-lgpl-x86_64/`
* 主要内容：
  * `bin/libmpv-2.dll`
  * FFmpeg LGPL 动态库：`avcodec-60.dll`、`avdevice-60.dll`、`avfilter-9.dll`、`avformat-60.dll`、`avutil-58.dll`、`swresample-4.dll`、`swscale-7.dll`
  * `libplacebo-338.dll`
  * `libshaderc_shared.dll`、`libspirv-cross-c-shared.dll`
  * `libass-9.dll`、FreeType、FriBidi、HarfBuzz 等字幕依赖
  * `include/mpv/*.h`

## 环境

* 渲染路径：Win32 top-level window HWND + libmpv `wid`
* 测试 harness：`shared/video-player/video-player-backend-mpv/build/spike-runtime/wid-win32/mpv_wid_spike.exe`
* 运行脚本：`shared/video-player/video-player-backend-mpv/build/spike-runtime/wid-win32/run_wid_spike.ps1`
* 编译器：`C:\environments\msys64\ucrt64\bin\g++.exe`

## 播放输入

播放输入沿用 Stage 6.1 Windows 验证参数：

* 媒体项：《星际穿越》
* 起播点：`start=1260`，第 21 分钟
* 来源：Emby `PlaybackInfo` 返回的 direct 原始 MKV URL
* 输入协商结果：`source_delivery=direct`
* 轨道计数：`video=1`、`audio=3`、`subtitle=7`
* 请求 header 数量：`2`

HDR 参数：

```text
vo=gpu-next
gpu-api=d3d11
gpu-context=d3d11
hwdec=d3d11va
target-colorspace-hint=yes
hdr-compute-peak=no
blend-subtitles=no
sub-hdr-peak=sdr
image-subs-hdr-peak=sdr
```

SDR 参数：

```text
vo=gpu-next
gpu-api=d3d11
gpu-context=d3d11
hwdec=d3d11va
target-prim=bt.709
target-trc=gamma2.2
tone-mapping=bt.2390
tone-mapping-param=0.25
gamut-mapping-mode=perceptual
hdr-compute-peak=yes
hdr-contrast-recovery=0.25
blend-subtitles=no
sub-hdr-peak=sdr
image-subs-hdr-peak=sdr
```

## Harness 说明

本次复测复用 `wid-win32` spike harness：

* 脚本优先加载 `native/windows/self-built-lgpl-x86_64/bin/libmpv-2.dll`，并将该 `bin` 目录加入进程 `PATH`，满足 Windows DLL 依赖搜索规则。
* harness 在 `vo-configured=yes` 后第一次采样到 `time-pos` 时记录 `playback_started`，再播放 30 秒后自动发送 `WM_CLOSE` 并记录 `auto_close_observed=true`。
* harness 支持诊断用 `-Hwdec` / `-LogLevel` 参数；本轮正式 HDR / SDR 验证均使用默认值 `hwdec=d3d11va`、`LogLevel=info`。

## HDR 结果

日志路径：

```text
shared/video-player/video-player-backend-mpv/build/spike-runtime/wid-win32/result-hdr-wid-self-built-lgpl-windows.txt
```

关键证据：

```text
spike=stage-6.1-windows-wid profile=hdr
set_option start=1260 code=0
set_option wid=<HWND> code=0
set_option vo=gpu-next code=0
set_option gpu-api=d3d11 code=0
set_option gpu-context=d3d11 code=0
set_option hwdec=d3d11va code=0
set_option target-colorspace-hint=yes code=0
set_option hdr-compute-peak=no code=0
mpv_initialize code=0
loadfile code=0 url=<redacted>
option_snapshot label=file-loaded ... gpu-api=d3d11 gpu-context=d3d11 hwdec=d3d11va hwdec-current=d3d11va ... sid=3 ...
track_count=11
track index=6 id=3 type=sub codec=hdmv_pgs_subtitle lang=zh-Hans title="chs&eng" selected=yes
Using hardware decoding (d3d11va).
AO: [wasapi] 96000Hz 7.1 8ch float
VO: [gpu-next] 3840x2160 d3d11[p010]
playback_started first_time_pos=1263.387 auto_close_after_ms=30000
sample time-pos=1293.417000 ... hwdec-current=d3d11va vo-configured=yes ... sid=3 ...
auto_close_observed=true elapsed_ms=30000 first_time_pos=1263.387 last_time_pos=1293.417
summary profile=hdr saw_file_loaded=1 saw_video_reconfig=1 saw_first_time_pos=1 auto_close_observed=1
```

HDR 色彩观察：

```text
video-params/primaries=bt.2020
video-params/gamma=pq
video-out-params/primaries=bt.2020
video-out-params/gamma=pq
```

## SDR 结果

日志路径：

```text
shared/video-player/video-player-backend-mpv/build/spike-runtime/wid-win32/result-sdr-wid-self-built-lgpl-windows.txt
```

关键证据：

```text
spike=stage-6.1-windows-wid profile=sdr
set_option start=1260 code=0
set_option wid=<HWND> code=0
set_option vo=gpu-next code=0
set_option gpu-api=d3d11 code=0
set_option gpu-context=d3d11 code=0
set_option hwdec=d3d11va code=0
set_option target-prim=bt.709 code=0
set_option target-trc=gamma2.2 code=0
set_option tone-mapping=bt.2390 code=0
set_option tone-mapping-param=0.25 code=0
set_option gamut-mapping-mode=perceptual code=0
set_option hdr-compute-peak=yes code=0
set_option hdr-contrast-recovery=0.25 code=0
mpv_initialize code=0
loadfile code=0 url=<redacted>
option_snapshot label=file-loaded ... gpu-api=d3d11 gpu-context=d3d11 hwdec=d3d11va hwdec-current=d3d11va ... sid=3 ...
track_count=11
track index=6 id=3 type=sub codec=hdmv_pgs_subtitle lang=zh-Hans title="chs&eng" selected=yes
Using hardware decoding (d3d11va).
AO: [wasapi] 96000Hz 7.1 8ch float
VO: [gpu-next] 3840x2160 d3d11[p010]
playback_started first_time_pos=1261.802 auto_close_after_ms=30000
sample time-pos=1291.832000 ... hwdec-current=d3d11va vo-configured=yes ... sid=3 ...
auto_close_observed=true elapsed_ms=30000 first_time_pos=1261.802 last_time_pos=1291.832
summary profile=sdr saw_file_loaded=1 saw_video_reconfig=1 saw_first_time_pos=1 auto_close_observed=1
```

SDR 属性观察：

```text
video-params/primaries=bt.2020
video-params/gamma=pq
video-out-params/primaries=bt.2020
video-out-params/gamma=pq
```

SDR tone-map 相关 option 均被当前 libmpv 接受，但本次日志中的 `video-out-params` 仍报告 `bt.2020` / `pq`。因此本报告只把 SDR 结论限定为“SDR profile 参数被接受且播放链路通过”，不把 `video-out-params` 解读为已经由 mpv property 证明输出为 `bt.709` / `gamma2.2`。

## 自动关闭说明

本次 spike harness 按用户要求保留 30 秒自动关闭：

* 触发条件：`vo-configured=yes` 后第一次采样到 `time-pos`，记录为 `playback_started`，随后经过 `30000ms` 发送 `WM_CLOSE`。
* 目的：自动结束一次 HDR / SDR Windows 验证，避免人工关闭影响记录。
* 影响范围：仅 `build/spike-runtime/wid-win32` 临时 spike 程序，不进入生产播放器后端。
* 结果：HDR / SDR 日志均记录 `auto_close_observed=true`，且最终 `time-pos` 分别推进到 `1293.417` 与 `1291.832`。

## 非阻塞观察项

以下日志仍出现，但未阻止本轮 HDR / SDR 播放：

```text
set_option sub-hdr-peak=sdr code=-5
set_option image-subs-hdr-peak=sdr code=-5
libplacebo compiled without LittleCMS 2 support!
```

与上一版失败结论不同，本轮以下关键项均已进入成功路径：

```text
set_option gpu-api=d3d11 code=0
set_option gpu-context=d3d11 code=0
Using hardware decoding (d3d11va).
VO: [gpu-next] 3840x2160 d3d11[p010]
hwdec-current=d3d11va
```

## 结论摘要

* DLL 加载：通过；需要将 self-built `bin` 目录加入进程 `PATH` 以解析依赖 DLL。
* mpv 初始化：HDR / SDR 均 `mpv_initialize code=0`。
* 媒体打开：HDR / SDR 均 `loadfile code=0`。
* 真实轨道：HDR / SDR 均 `track_count=11`。
* 视频输出：HDR / SDR 均 `VO: [gpu-next] 3840x2160 d3d11[p010]`。
* 硬解：HDR / SDR 均 `Using hardware decoding (d3d11va)`，且 `hwdec-current=d3d11va`。
* 字幕轨：HDR / SDR 均选中 `sid=3`，`chs&eng` PGS 字幕。
* 播放推进：HDR `1263.387 -> 1293.417`；SDR `1261.802 -> 1291.832`。
* 自动关闭：HDR / SDR 均 `auto_close_observed=true`。
* 结论：新版 Windows 自建 LGPL libmpv 产物通过 Stage 6.1 Windows `--wid` HDR / SDR 播放验证，并恢复 D3D11VA 零拷贝硬解路径。
