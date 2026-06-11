# Stage 6.1 libmpv 原生渲染验证报告

**日期**：2026-06-11

本报告完全覆盖旧版 Stage 6.1 spike 记录。旧报告中的 Android media-kit 结论只作为已验证失败/被取代的背景，不再作为当前集成依据。

## 验证范围

**平台结论**：

* **Windows**：使用 `zhongfly/mpv-winbuild`，渲染路径固定为 `--wid` 子窗口。
* **Android**：使用 `jarnedemeulemeester/libmpv-android v1.0.0`，渲染路径为 Java `Surface` `--wid`，视频输出为 `vo=gpu-next`。
* **Linux**：Stage 6 暂不提供 native runtime，也不测试。

**媒体来源**：

* 使用本机本项目加密存储的 Emby 服务器资源。
* 媒体项：`194319`，《星际穿越 (Interstellar)》。
* 播放时间点：第 21 分钟，`start=1260`。
* 播放来源：Emby `PlaybackInfo` 返回的 direct 原始 MKV URL。
* 字幕要求：不允许要求服务端字幕转码或烧录；Emby 字幕能力矩阵必须由 libmpv 原生渲染。
* 敏感信息：报告与日志摘录均不得包含 token、完整播放 URL 或原始认证 header。

## Native Artifacts

### Windows

* 来源：`zhongfly/mpv-winbuild`
* 版本：`2026-06-08-6444c05059`
* 开发包：`mpv-dev-lgpl-x86_64-20260608-git-6444c05059.7z`
  * SHA256: `173FB74BE1B8F0648EF7B557235177CE4A668201001E2AFD053472360F6221F9`
* 运行库：`mpv-x86_64-20260608-git-6444c05059.7z`
  * SHA256: `240E4A49CA8098A6B4DA017740ABB8882A22D566BDEB60A4C09752B3C9C7E478`
* 渲染路径：AWT heavyweight child window HWND，通过 `--wid` 传给 mpv。
* 当前结论：通过 HDR / SDR 人工验收。

### Android

#### 当前采用：`jarnedemeulemeester/libmpv-android`

* 来源：`jarnedemeulemeester/libmpv-android`
* 版本：`v1.0.0`
* 产物：`libmpv-release.aar`
* SHA256: `DF146592480FC8418415A06B1F1A1D6318B0088E21F52254B0E9A82B61CA8FA2`
* AAR 大小：`47574467` bytes
* ABI：`arm64-v8a`、`armeabi-v7a`、`x86_64`、`x86`
* 测试 ABI：`arm64-v8a`
* mpv 版本：`mpv v0.41.0`
* libplacebo：`v7.360.1`
* FFmpeg：构建脚本记录为 `v_ffmpeg=8.1`
* Android minSdk：`26`
* 渲染路径：AAR 自带 `dev.jdtech.mpv.MPVLib.attachSurface(Surface)`，native 层将 Java `Surface` global ref 作为 `wid` 传给 mpv。
* 当前结论：通过 Android HDR / SDR `vo=gpu-next` 验证。

**license 观察**：

* AAR wrapper 项目声明 MIT license。
* 上游构建脚本 `buildscripts/scripts/ffmpeg.sh` 启用 `--enable-gpl --enable-version3`。
* 因此该 Android native stack 不能按 LGPL-only 产物记录。生产发布若继续采用该 AAR，必须接受并处理 GPL/version3 发布义务；若产品必须保持 LGPL-only，则需要自建等价的 mpv 0.41+、libplacebo、`gpu-next` Android 产物。

#### 被取代：`media-kit/libmpv-android-video-build`

* `default-*` 变体：拒绝采用，缺失 `hdmv_pgs_subtitle` 解码能力，无法满足 Emby 字幕矩阵。
* `full-arm64-v8a-v1.1.11.jar`：可原生渲染 PGS 字幕，但 mpv 版本为 `v0.36.0-549-g78d43740f5-dirty`，构建配置禁用 `libplacebo`，运行 `vo=gpu-next` 会失败。
* 旧 media-kit full 路径已被本次 `jarnedemeulemeester/libmpv-android v1.0.0` 取代。

## Windows 验证

### HDR passthrough 配置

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

### SDR tone-map 配置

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

### Windows 结果

* `set_option start=1260 code=0`
* `set_option wid=<HWND> code=0`
* `VO: [gpu-next] 3840x2160 d3d11[p010]`
* `hwdec-current=d3d11va`
* `video-params/primaries=bt.2020`
* `video-params/gamma=pq`
* `track_count=11`
* 已选字幕轨：`sid=3`, `hdmv_pgs_subtitle`, `chs&eng`
* HDR：用户确认渲染正常。
* SDR：用户确认渲染正常。

## Android 验证

### 测试沙盒

* 路径：`shared/video-player/video-player-backend-mpv/build/spike-runtime/android-app/`
* 包名：`me.paxton.yanamix.mpvspike`
* APK：`build/outputs/apk/debug/YanamixMpvAndroidSpike-debug.apk`
* 设备：`4cc7e3f0`，`M2012K11C`，`arm64-v8a`
* AAR 解包路径：`vendor/jarnedemeulemeester-v1.0.0/`

### Android gpu-next 基础配置

Android 不使用 Windows 的 D3D11 配置。当前 Android `gpu-next` 配置为：

```text
vo=gpu-next
gpu-api=opengl
gpu-context=android
opengl-es=yes
force-window=yes
android-surface-size=<actual-surface-size>
hwdec=mediacodec-copy
blend-subtitles=no
sub-hdr-peak=sdr
image-subs-hdr-peak=sdr
```

**关键约束**：

* `android-surface-size` 必须使用实际 `surfaceChanged` 尺寸同步更新。
* 若只在启动时使用旧的纵屏尺寸，例如 `1080x2320`，而实际横屏 surface 为 `2320x1080`，画面会被压扁。
* 本次修复后日志记录为 `set_option android-surface-size=2320x1080 code=0`，画面比例恢复正常。

### Android HDR 配置

```text
target-colorspace-hint=yes
hdr-compute-peak=no
blend-subtitles=no
sub-hdr-peak=sdr
image-subs-hdr-peak=sdr
```

### Android HDR 结果

* `spike=stage-6.1-android-jarnedemeulemeester profile=hdr`
* `artifact=jarnedemeulemeester/libmpv-android v1.0.0`
* `set_option vo=gpu-next code=0`
* `set_option gpu-api=opengl code=0`
* `set_option gpu-context=android code=0`
* `set_option hwdec=mediacodec-copy code=0`
* `set_option sub-hdr-peak=sdr code=0`
* `set_option image-subs-hdr-peak=sdr code=0`
* `set_option target-colorspace-hint=yes code=0`
* `set_option hdr-compute-peak=no code=0`
* `Initialized libplacebo v7.360.1`
* `Using underlying hw-decoder 'hevc_mediacodec'`
* `Using subtitle decoder pgssub`
* `track-list/count=11`
* `sid=3`
* `video-params/primaries=bt.2020`
* `video-params/gamma=pq`
* `video-out-params/primaries=bt.2020`
* `video-out-params/gamma=pq`
* `VO: [gpu-next] 3840x2160 nv12`
* 时间从 `1260` 持续推进。
* 用户确认 HDR 测试完成，画面正常。

### Android SDR 配置

```text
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

### Android SDR 结果

* `spike=stage-6.1-android-jarnedemeulemeester profile=sdr`
* `artifact=jarnedemeulemeester/libmpv-android v1.0.0`
* `set_option vo=gpu-next code=0`
* `set_option gpu-api=opengl code=0`
* `set_option gpu-context=android code=0`
* `set_option hwdec=mediacodec-copy code=0`
* `set_option target-prim=bt.709 code=0`
* `set_option target-trc=gamma2.2 code=0`
* `set_option tone-mapping=bt.2390 code=0`
* `set_option tone-mapping-param=0.25 code=0`
* `set_option gamut-mapping-mode=perceptual code=0`
* `set_option hdr-compute-peak=yes code=0`
* `set_option hdr-contrast-recovery=0.25 code=0`
* `Initialized libplacebo v7.360.1`
* `Using underlying hw-decoder 'hevc_mediacodec'`
* `Using subtitle decoder pgssub`
* `track-list/count=11`
* `sid=3`
* `VO: [gpu-next] 3840x2160 nv12`
* 时间从 `1260` 持续推进。
* 用户确认 SDR 测试正常，并已手动关闭。

**SDR 属性观察**：

* SDR tone-map 相关 option 均返回 `code=0`。
* 测试日志中的 `video-out-params/primaries` 与 `video-out-params/gamma` 仍报告为 `bt.2020` / `pq`。因此本次只记录“选项被接受且人工 SDR gate 正常”，不把这些 property 解读为 Android 输出已经被 mpv property 证明为 `bt.709` / `gamma2.2`。

### Android 关闭日志说明

手动关闭或 surface 销毁后，结果文件中可能出现：

```text
surface_destroyed detach_surface=ok
Error opening/initializing the VO window.
Error opening/initializing the selected video_out (--vo) device.
```

该日志发生在测试结束的 surface detach / Activity 关闭路径之后，不作为播放阶段 `gpu-next` 初始化失败判断。播放阶段已经记录 `VO: [gpu-next] 3840x2160 nv12`、`vo-configured=yes`、`time-pos` 持续推进，并由用户确认正常。

## Emby 字幕结论

* `default-*` media-kit 变体缺失 PGS decoder，不能满足 Yanamix Emby 字幕矩阵。
* `jarnedemeulemeester/libmpv-android v1.0.0` 已验证 `hdmv_pgs_subtitle` 内封 PGS 字幕轨可由 `pgssub` 原生解码。
* Emby `DeviceProfile` 不能为 SRT、WebVTT、ASS、SSA、PGS、VobSub、DVD Sub、DVB Sub 默认要求 `Encode` 或 burn-in。
* 服务端转码仍可用于视频/音频交付，但不能作为这些字幕格式的渲染修复方案。

## Go / No-Go

**结论：Windows 与 Android Stage 6.1 native 渲染验证 Go。**

当前有效约束：

* Windows 使用 `zhongfly/mpv-winbuild` + `--wid` child window + `vo=gpu-next` D3D11。
* Android 使用 `jarnedemeulemeester/libmpv-android v1.0.0` + Java `Surface` `--wid` + `vo=gpu-next` OpenGL ES。
* Android 的 `android-surface-size` 必须跟随实际 surface size 更新。
* Android 当前 validated artifact 不是 LGPL-only native stack；生产发布必须处理 GPL/version3 义务，或替换为自建 LGPL-only 等价产物。
* Linux 当前 Stage 6 仍不提供、不测试。

## 生产影响

* Android 当前 profile 应从 media-kit full 切换为 `jarnedemeulemeester/libmpv-android v1.0.0` 或等价自建产物。
* Android `PlayerRenderPath` 仍是平台 surface；底层通过 Java `Surface` `--wid` 绑定。
* Android `gpu-next` profile 使用 OpenGL ES：`vo=gpu-next`、`gpu-api=opengl`、`gpu-context=android`、`hwdec=mediacodec-copy`。
* Android surface 生命周期必须处理 `surfaceChanged` 尺寸更新，否则可能出现画面比例错误。
* 发布许可 gate 需要重新评估：`jarnedemeulemeester/libmpv-android v1.0.0` 的 FFmpeg 构建启用了 GPL/version3。

## 凭证文件

本地忽略的凭证路径：

* `shared/video-player/video-player-backend-mpv/build/spike-runtime/wid-win32/result-hdr-wid.txt`
* `shared/video-player/video-player-backend-mpv/build/spike-runtime/wid-win32/result-sdr-wid.txt`
* `shared/video-player/video-player-backend-mpv/build/spike-runtime/android-app/vendor/jarnedemeulemeester-v1.0.0/libmpv-release.aar`
* `shared/video-player/video-player-backend-mpv/build/spike-runtime/android-app/result-hdr-gpu-next-jarnedemeulemeester-android.txt`
* `shared/video-player/video-player-backend-mpv/build/spike-runtime/android-app/result-sdr-gpu-next-jarnedemeulemeester-android.txt`
* `shared/video-player/video-player-backend-mpv/build/spike-runtime/android-app/android-hdr-gpu-next-jarnedemeulemeester-current.png`
* `shared/video-player/video-player-backend-mpv/build/spike-runtime/android-app/android-sdr-gpu-next-jarnedemeulemeester-current.png`
