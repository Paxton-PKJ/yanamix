# Stage 6.1 libmpv 原生接入与渲染验证(综合报告)

日期:2026-06-09

关联文档:

- `docs/stages/stage-6-mpv-player-backend-plan.md`
- `docs/adr/0016-stage-6-libmpv-spike-render-thread-license-gates.md`
- `docs/protocols/01-emby.md`

## 范围(Scope)

本报告综合 Stage 6.1 在 Windows Desktop 上的两部分验证,合并为一份测试说明与结论:

1. **原生接入与控制面**:`libmpv-2.dll` 经 JNA 加载,通过 `SwingPanel` + 重量级 AWT `Canvas` + `wid` 嵌入 Compose Desktop 窗口;验证 init、seek、pause/play、事件循环→Flow 桥接。
2. **渲染面(HDR/SDR 显示)**:对 4K HDR HEVC 直传源,确认 libmpv 收到正确 HDR 信号,并在 HDR 显示器(HDR 直通)与 SDR 显示器(SDR tone-map)上分别得到目视正确的输出。

画面正确性以人工 render gate 为准,**不依赖 AWT/JVM 截图**(AWT 截图无法捕获 `--wid` 下 mpv 的原生渲染输出)。HDR/SDR 显示相关结论一律以本报告「渲染面」各节为准。

未写入任何敏感值:无 token 值、无完整播放 URL、无 URL 凭据查询参数、无媒体标题。

---

# 一、原生接入与控制面

## 原生运行时包与许可

下载并解压 zhongfly `mpv-winbuild` LGPL dev 包:

- Release tag:`2026-06-08-6444c05059`
- Asset:`mpv-dev-lgpl-x86_64-20260608-git-6444c05059.7z`
- 本地 ignored 路径:`shared/video-player/video-player-backend-mpv/build/spike-runtime/libmpv-dev/`
- SHA256:`173fb74be1b8f0648ef7b557235177ce4a668201001e2afd053472360f6221f9`

解压出的必需文件:

- `libmpv-2.dll`(`97679360` 字节)
- `libmpv.dll.a`(`53308` 字节)
- `include/mpv/client.h`
- `include/mpv/render.h`
- `include/mpv/render_gl.h`
- `include/mpv/stream_cb.h`

导出符号验证(因无 `dumpbin`,用 MSYS2 `objdump.exe`):`libmpv-2.dll` 导出了所需的 `client.h` 符号:`mpv_client_api_version`、`mpv_create`、`mpv_initialize`、`mpv_set_option`、`mpv_set_option_string`、`mpv_command`、`mpv_observe_property`、`mpv_set_wakeup_callback`、`mpv_wait_event`、`mpv_terminate_destroy`。

许可(zhongfly README 措辞):`mpv-dev-lgpl-xxxx.7z` 为 `LGPLv2.1+` 的 libmpv,禁用了与 LGPLv2.1+ 不兼容的组件,并静态链接 `LGPLv3` 的 FFmpeg。维护者声明非律师、不保证已禁用所有 LGPL 不兼容组件,因此**生产打包仍需一次 release-license 审计**。

## 绑定选择(Binding)

选用 JNA 而非 JDK Panama:Yanamix 已在 Windows Credential Manager 使用 JNA,且 JNA 足以绑定 libmpv `client.h` 中所需的稳定函数,无需为本 spike 引入 Panama 的 preview/runtime 约束。

ignored harness 中已绑定的函数:`mpv_client_api_version`、`mpv_create`、`mpv_initialize`、`mpv_set_option`、`mpv_set_option_string`、`mpv_command`、`mpv_observe_property`、`mpv_set_wakeup_callback`、`mpv_wait_event`、`mpv_terminate_destroy`。

## Harness

临时 ignored harness:

- `shared/video-player/video-player-backend-mpv/build/spike-runtime/jna-compose-wid/`

Gradle 仅通过 Windows `gradlew.bat` 调用,`JAVA_HOME=C:\Program Files\Android\Android Studio\jbr`,未使用 WSL `./gradlew`。

Harness 通过 `SwingPanel` + 重量级 AWT `Canvas` + `wid` 嵌入 mpv,把 Canvas 的原生 HWND 作为 `wid` 传给 libmpv。

## 控制面结果

来自 `result.json` 的证据:

- `mpv_client_api_version`:`131077`(`2.5`)
- `mpv_create`:成功
- `mpv_initialize`:返回码 `0`
- `wid`:记录到非零 HWND
- `time-pos`:首个观察到的播放进度 `1.0223333333333333`
- pause 属性:命令后观察到 `true`
- play 属性:取消暂停后观察到 `false`
- seek 目标:`60.0`;seek 后观察到的 `time-pos`:`60.0`
- wakeup callback 计数:`38`;Flow 桥事件计数:`45`

控制面检查清单:

- [x] libmpv init 成功:`mpv_create` 成功、`mpv_client_api_version=131077`、`mpv_initialize=0`。
- [x] `wid` 嵌入完成:记录到非零 HWND(实际画面正确性见「二、渲染面」)。
- [x] seek 成功:`seek 60 absolute` 后观察到 `time-pos` 到达 `60.0`。
- [x] play/pause 成功:命令后分别观察到 `pause=true` 与 `pause=false`。
- [x] wakeup callback → coroutine/Flow 桥接成功:callback 计数 `38`、Flow 事件计数 `45`。

## 线程与渲染归属

线程模型与 ADR-0016 一致,无需更新 ADR。

- Compose Desktop UI 线程托管 `SwingPanel`,其中含重量级 AWT `Canvas`。
- `--wid` 路径将该 HWND 的渲染器与原生 GL/video context 交由 mpv 拥有;本 spike 未调用 libmpv render API 函数。
- `mpv_set_wakeup_callback` 由 mpv 的外部线程调用,只把一次 wakeup 入队到 JVM 队列。
- 一个专用的 event-drain 线程循环调用 `mpv_wait_event(ctx, 0)` 直到 `MPV_EVENT_NONE`,再把经脱敏的事件记录发往 coroutine `MutableSharedFlow`。
- event 线程不调用 render-context API。

---

# 二、渲染面(HDR/SDR 显示)

## Direct 源策略

在带 DeviceProfile(DirectPlayProfiles + HLS TranscodingProfiles)的 PlaybackInfo 协商下,该样本被服务器判为 `SupportsDirectPlay=false` / `SupportsDirectStream=false`,只回 HLS `TranscodingUrl`。为把**原始 HDR 信号**喂给 libmpv,渲染面验证改用 **A-1 direct static Emby stream URL** 绕过协商:

```text
/Videos/<item-suffix>/stream?static=true&mediaSourceId=<source-suffix>
```

鉴权放在 mpv HTTP header 字段中,选项值的冒号后无空格;加载前移除 URL 凭据查询参数。

来自 Emby item media source 的源元数据:

- Item suffix:`194319`
- Source suffix:`0f3689`
- 视频编码:`hevc`
- 视频尺寸:`3840x2160`
- 视频范围:`HDR 10`
- 色彩传输:`smpte2084`

## video-params 证据

在该 4K HDR HEVC 直传源播放过程中观察到:

- `transfer`:`pq`
- `primaries`:`bt.2020`
- `sig-peak`:`19.704433`
- `pixelformat`:`yuv420p10`
- `colormatrix`:`bt.2020-ncl`
- `max-luma`:`4000.000000`
- `max-cll`:`1242.000000`
- `max-fall`:`436.000000`

机器信号 gate 结果:**通过**(「libmpv 收到 PQ / BT.2020 HDR 信号」)。`sig-peak 19.704` 与 `max-luma 4000` 按 203 cd/m² 参考白点归一化后自洽。

## 已验证的配置档

桌面色彩/HDR 处理需要两套互斥的 mpv 配置档,由运行时显示器 HDR 能力选择。分界 flag 是 `target-colorspace-hint` 与 `target-trc`。

**HDR passthrough 配置档**(HDR 显示器、系统 HDR 开):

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

说明:不设 `target-trc` / `target-prim`,使其保持 `auto`,swapchain 由 colorspace hint 驱动到 PQ / BT.2020。

**SDR tone-map 配置档**(SDR 显示器,或系统 HDR 关):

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

说明:`target-trc=gamma2.2` 强制 SDR 输出,因此与 HDR passthrough 互斥——它绝不能混入 passthrough 配置档。`gamut-mapping-mode=perceptual` 把 BT.2020 色域压进 BT.709 时比 relative 更自然。`hdr-compute-peak=yes` 配 `hdr-contrast-recovery=0.25` 是 libplacebo 现代的 SDR tone-map 组合;若观察到逐场景亮度 pumping,改用 `hdr-compute-peak=no` 配固定 `target-peak`。次要项:libplacebo 中 BT.2390 EETF 基本无可调参,故 `tone-mapping=bt.2390` 下的 `tone-mapping-param=0.25` 很可能不起作用,无害,保留为当前取值。

## 人工 HDR Gate

| 路径 | 显示状态 | 配置档 | 复核结果 |
|---|---|---|---|
| HDR passthrough | 系统 HDR + 屏幕 HDR 开 | HDR passthrough 配置档 | 正确、不发灰、确认直通 |
| SDR tone-map | 系统 HDR 关 / SDR 屏幕 | SDR tone-map 配置档 | 正确、不发灰、高光保留 |

人工 gate 状态:**两条路径均通过**。

对外宣称 HDR 直通能力前需补充确认(已记录):用 mpv stats 叠加层核实 HDR 路径确为真直通(`target-trc=pq`、第二页不显示 tone-mapping、显示器进入 HDR 模式),而非碰巧可接受的 tone-map。

---

# 三、结论与影响

## Go / No-Go

决定:**Windows Desktop = Go。Android 端验证本阶段暂缓(略过),不阻塞推进。**

Windows Desktop gate 结果:

- 控制面:通过 —— libmpv init、`wid` 嵌入、seek、pause/play、wakeup→Flow 事件桥均有证据。
- `video-params` gate:通过(`transfer=pq`、`primaries=bt.2020`、`sig-peak=19.704433`)。
- 人工色彩正确性 gate:通过 —— HDR passthrough 配置档与 SDR tone-map 配置档均产生目视正确、不发灰的输出,已人工签字。
- `--wid` child-HWND 嵌入:确认对控制面、HDR passthrough 与 SDR tone-map 均可用。

Android 端处置:

- Android 6.1 原生验证**本阶段主动暂缓(略过)**,不作为继续推进 5.2 的阻塞项。Windows 的 D3D11 / `target-colorspace-hint` 配置不适用于 Android——其 HDR 输出走 MediaCodec / `Surface` 与设备 HDR 能力。Android 需在其上线前单独补做 decode、信号与人工 HDR 验证;在此之前,5.2 中与 Android 相关的能力不得视为已验证。

## 对 5.2 假设的影响

- direct static 源策略能为该样本把原始 HDR 信号喂给 libmpv,因此 5.2 可区分 direct-static HDR 验证与 HLS 转码播放。
- `--wid` child-HWND 架构可用于正确的桌面输出。桌面 `PlayerSurface` 可保持 child-HWND / AWT `Canvas` 嵌入形态,无需 mpv 自有 out-of-tree 顶层窗口。画面正确性验证须用 mpv 自身的 `screenshot-to-file` 或人工目视,不得用 AWT/JVM 截图。
- 桌面色彩/HDR 处理需要两套互斥的 mpv 配置档,由运行时显示器 HDR 能力选择。分界 flag 是 `target-colorspace-hint` 与 `target-trc`;`target-trc=gamma2.2` 绝不能出现在 passthrough 配置档中。
- 5.2 待决的 capability 选项:
  - **Capability Option 1 —— 运行时配置档切换。** 运行时探测显示器 / 系统 HDR 状态,选择匹配配置档,并在 `PlayerCapabilities` 中宣称桌面 HDR passthrough。代价:需运行时 HDR 状态探测与热切换;`target-colorspace-hint=yes` 在 Windows 上 resize/全屏时已知的闪烁是需处理的毛病。
  - **Capability Option 2 —— v1 仅 SDR tone-map。** 在所有桌面显示器上统一使用 SDR tone-map 配置档,不宣称 HDR passthrough,把直通作为后续增强。代价:HDR 显示器拿不到完整范围;好处:单一配置档、任何显示器都正确、契约最简单。两套配置档现均已验证正确,故任一选项均可行。
- DeviceProfile 映射:桌面可直传 HDR HEVC(decode 已确认,且 passthrough 或正确的 SDR tone-map 均已验证),因此 DeviceProfile 的 `DirectPlayProfiles` 桌面端可包含 HEVC Main 10。
- 许可:生产打包前需对所选 libmpv/FFmpeg 构建做一次 release-license 审计(确认是否纯 LGPL、是否含 x264/x265 等 GPL 组件)。

## Spike 代码处置

- Spike 代码与原生运行时文件仅在 ignored 路径 `shared/video-player/video-player-backend-mpv/build/spike-runtime/`,未提升进生产 `video-player-backend-mpv`。
- 未向 `video-player-api`、`video-player-ui`、`shared:data`、`shared:playback` 或 feature 模块新增任何 mpv/libmpv 类型。
- 生产 `video-player-backend-mpv` 须置于 Yanamix 播放器契约之后实现;本 harness 不作为实现代码提升。Android 暂缓;本轮不定型 5.2 契约。
