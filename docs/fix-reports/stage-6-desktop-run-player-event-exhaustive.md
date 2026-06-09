# Fix Report: Stage 6 desktop run PlayerEvent 穷尽匹配失败

- 日期: 2026-06-10
- 关联 ADR: `docs/adr/0017-stage-6-contract-modeling-after-windows-spike.md`
- 关联 Stage Plan: `docs/stages/stage-6-mpv-player-backend-plan.md`

## 背景

Stage 6.2 为播放器公共事件契约新增了 `PlayerEvent.SeekCompleted` 与 `PlayerEvent.PauseCheckpoint`，用于表达真实播放器 seek 完成与 pause checkpoint 语义。

随后执行 `:app:desktop:run` 时，`shared/video-player/video-player-ui` 中对 `PlayerEvent` 的穷尽 `when` 未覆盖新增事件，Kotlin desktop 编译失败：

```text
> Task :shared:video-player:video-player-ui:compileKotlinDesktop FAILED
'when' expression must be exhaustive. Add the 'is PauseCheckpoint', 'is SeekCompleted' branches or an 'else' branch.
```

该失败不是 Stage 6 预期结果。`desktop:run` 应能至少完成编译并进入应用运行态；新增 sealed event 分支后，所有穷尽消费者都必须显式同步处理。

## 触发条件

满足以下条件时触发：

- 代码包含 Stage 6.2 新增的 `PlayerEvent.SeekCompleted` 与 `PlayerEvent.PauseCheckpoint`。
- 编译包含 `video-player-ui` 或 `feature/player` 的 desktop 目标。
- `when (event)` 使用 sealed `PlayerEvent` 穷尽匹配，但消费者未覆盖新增分支。

## 目的

- 恢复 `:app:desktop:run` 的 desktop 编译链路。
- 保证播放器公共事件扩展后，UI 与播放进度桥接不会遗漏新事件。
- 让 seek completed 与 pause checkpoint 进入既有 Stage 5 checkpoint progress 语义，不绕过 `PlaybackSessionManager` 的中央策略。

## 影响范围

- `shared/video-player/video-player-ui`: 新增事件同步 UI position。
- `shared/feature/player`: `PlayerPlaybackEventBridge` 将新增事件映射为 checkpoint progress。
- `shared/feature/player` tests: 覆盖新增事件的桥接行为。

不改变：

- `video-player-api` 的新增事件契约。
- `PlaybackProgressReason` 枚举。
- `PlaybackSessionManager` 的 progress 限频策略。
- datasource、Emby reporter 或 mpv 后端边界。

## 实现方式

- `PlayerUiPlaceholder` 对 `SeekCompleted` 与 `PauseCheckpoint` 显式赋值 `position = event.position`。
- `PlayerPlaybackEventBridge` 新增 `reportPositionCheckpoint(position)`，先更新当前 position，再复用既有 `reportProgressCheckpoint()`。
- `PlayerPlaybackEventBridgeTest` 增加：
  - `seekCompletedReportsCheckpointAtSeekPosition`
  - `pauseCheckpointReportsCheckpointAtEventPosition`

本次没有新增固定超时、重试上限、长度截断、条数上限、降级逻辑、回退逻辑、静默 fallback 或伪成功错误处理。

## 测试方式

Windows 侧 Gradle 验证命令：

```powershell
.\gradlew.bat :shared:feature:player:allTests :shared:video-player:video-player-ui:compileKotlinDesktop --console=plain
.\gradlew.bat :app:desktop:classes --console=plain
.\gradlew.bat :app:desktop:run --console=plain
```

## 验证结果

- `:shared:feature:player:allTests :shared:video-player:video-player-ui:compileKotlinDesktop`：`BUILD SUCCESSFUL in 15s`。
- `:app:desktop:classes`：`BUILD SUCCESSFUL in 10s`。
- `:app:desktop:run`：已越过原编译失败并进入运行态；桌面应用启动后发出 Emby `System/Info`、`Views` 与多个 `Items` 请求，响应为 200；随后手动中断常驻运行进程。
- 构建仍输出既有 Skiko 版本不一致 warning，非本次失败原因。

## 风险

- 当前修复保证公共事件消费者显式覆盖新增分支；真实 mpv 后端的 seek / pause 事件来源、`IsPaused` reporter 字段与 datasource 请求字段仍属于 Stage 6 的 5.7 后续实现范围。
- `SeekCompleted` 与 `PauseCheckpoint` 当前统一复用 `PlaybackProgressReason.Checkpoint`。如果后续产品需要区分 seek checkpoint 与 pause checkpoint 的服务端字段，应按 Stage Plan 修改规则扩展契约并补充 ADR / 测试。
