# Fix Report: Stage 6 Emby PlaybackInfo streaming bitrate ceiling

- 日期: 2026-06-12
- 关联 Stage Plan: `docs/stages/stage-6-mpv-player-backend-plan.md`
- 关联协议文档: `docs/protocols/01-emby.md`

## 背景

用户复测 v1.26 后，mpv 日志仍显示实际播放源为 H.264/AAC 1080p 转码，视频与音频均标出 `9600 kbps`，且 `sid=no`、没有字幕轨。

这说明 PGS 仍未进入 mpv 字幕管线。前序修复已经禁用服务端字幕选择、禁止 burn-in，并补齐 mpv 容器/视频/音频 decode 声明；剩余高概率触发条件是 PlaybackInfo 请求未声明客户端 streaming bitrate 能力，Emby 套用服务端默认 streaming bitrate 后拒绝高码率直连/直流源。

官方 Emby reference 将 `PlaybackInfoRequest.MaxStreamingBitrate` 声明为 `integer (int64)`，plugin API 类型为 `long? MaxStreamingBitrate`。

## 触发条件

满足以下条件时触发：

- 待播放媒体原始码率高于 Emby 当前默认 streaming bitrate。
- PlaybackInfo 请求未携带 `MaxStreamingBitrate`。
- Emby 因默认 streaming bitrate 选择 HLS / H.264 / AAC 转码源。
- 内封 PGS 未作为 mpv 可见字幕轨交付，mpv 侧显示 `sid=no`。

## 目的

- 明确告诉 Emby：Yanamix/mpv 不施加客户端 streaming bitrate ceiling。
- 避免服务端默认 9.6Mbps 转码阻断高码率直连/直流源。
- 让内封 PGS 随 direct / direct stream source 进入 mpv 原生字幕渲染链路。
- 保留服务端转码能力用于真正不兼容的音视频场景，不把合法直连内容误判为必须转码。

## 影响范围

- `datasource/emby`: PlaybackInfo request body/query 增加 `MaxStreamingBitrate=Long.MAX_VALUE`。
- `datasource/emby` tests: 验证 query/body 均携带该字段。
- `docs/protocols/01-emby.md`: 记录字段来源、语义和后续策略边界。
- `docs/stages/stage-6-mpv-player-backend-plan.md`: 记录 v1.27 修复留痕。

不改变：

- `DeviceProfile` 的容器、编码、字幕 delivery 映射。
- mpv 后端播放配置。
- `PlaybackDelivery.Transcoded` 的保留能力。
- feature、playback、video-player API 契约。

## 新增限制说明

本次新增的是 Emby 官方 `MaxStreamingBitrate` 字段，值为 `Long.MAX_VALUE`。

该字段名是“最大码率”，但本次取 int64 最大值的语义不是限制用户内容，而是取消客户端侧的实际码率约束：不让字段缺失触发 Emby 服务端默认 streaming bitrate。

触发条件：每次 Emby PlaybackInfo 协商都会携带该值。

目的：避免服务端默认码率把可直连/直流高码率片源压成转码流。

影响范围：仅 Emby PlaybackInfo 协商。它不改变 mpv 对返回 URL 的加载逻辑，也不会在 Yanamix 本地截断、降级或提前失败。

后续可调整性：若未来需要按网络/设备性能限制码率，应新增可观测、可配置的播放策略字段，而不是复用本次的“无客户端 ceiling”常量。

## 实现方式

- `EmbyPlaybackInfoRequestDto` 增加 `MaxStreamingBitrate`。
- `EmbyDatasource.playback()` 在 body 设置 `maxStreamingBitrate = Long.MAX_VALUE`。
- `playbackInfoQueryParameters()` 同步写入 `MaxStreamingBitrate`，与现有 `SubtitleStreamIndex` query/body 同步策略一致，兼容服务端协商路径。
- `playback_info_request` 摘要输出 `maxStreamingBitrate`，便于用户下次复测确认真实请求。

本次没有新增固定超时、重试上限、长度截断、条数上限、降级逻辑、回退逻辑、静默 fallback 或伪成功错误处理。

## 测试方式

Windows 侧 Gradle 验证命令：

```powershell
.\gradlew.bat :datasource:emby:allTests :shared:data:allTests :shared:video-player:video-player-backend-mpv:allTests --rerun-tasks --console=plain
```

重点断言：

- PlaybackInfo URL 包含 `MaxStreamingBitrate=9223372036854775807`。
- PlaybackInfo body 包含 `"MaxStreamingBitrate": 9223372036854775807`。
- 既有 direct / transcode / direct+transcode mapping 仍保持原行为。

## 验证结果

- `:datasource:emby:allTests --rerun-tasks --console=plain`: `BUILD SUCCESSFUL in 14s`。
- `:shared:data:allTests :shared:video-player:video-player-backend-mpv:allTests --rerun-tasks --console=plain`: `BUILD SUCCESSFUL in 23s`。
- `datasource:emby` 编译输出既有 `kotlinx.io.IOException` deprecation warning，非本次变更引入的失败项。

## 风险

- Emby 官方字段类型为 int64；若某个旧服务端内部错误地按 32-bit 处理该字段，可能仍需要改成该服务端接受的最高可表达值并补真实服务器证据。
- 该修复只处理“默认 streaming bitrate 触发转码”的路径。若下一次 PlaybackInfo response 摘要显示 direct source 仍不可用，需要继续依据 `transcodingReasons`、direct play error 和媒体源轨道信息定位。
