# Stage Follow-ups

本文件用于记录开发过程中发现的、需要在后续阶段补充处理的事项。

## Stage 1

## Stage 2

## Stage 3

## Stage 4

- [ ] 在 Stage 4 补充：评估并设计 desktop 端系统级安全存储接入，例如 OS keychain / credential manager 或等价平台能力。原因：Stage 3 的 `DesktopSecureStorage` 只按既有契约提供基础本地文件实现，系统级安全存储涉及平台契约与依赖选型，不阻塞当前阶段目标。
- [ ] 在 Stage 4 补充：扩展 `NetworkMonitor` 对真实网络链路的诊断能力，并评估是否需要 Flow 动态网络状态契约。原因：Stage 3 当前契约只有 `currentState`，真实 Emby HTTP 接入后才有明确调用方和诊断需求。

## Stage 5

- [ ] 在 Stage 5 补充：结合播放会话与 UserData 写入策略，评估是否需要把收藏状态纳入 domain 通用模型或独立用户数据模型。原因：Stage 4.4 已读取到 Emby `IsFavorite`，但当前 domain 只有 watched / resume 承载字段，收藏写入与同步不属于本阶段目标。

## Stage 6

## Stage 7

- [ ] 在 Stage 7 补充：为 `AppFileSystem` 增加大文件流式读写契约，避免下载视频或压缩包等大文件通过 `readBytes()` / `writeBytes()` 一次性进入 JVM 堆内存。原因：Stage 7 下载、离线与后台执行会引入大文件读写场景，当前 Stage 3 只实现既有基础文件契约。

## Stage 8

## Stage 9

## Stage 10

## 待分配阶段