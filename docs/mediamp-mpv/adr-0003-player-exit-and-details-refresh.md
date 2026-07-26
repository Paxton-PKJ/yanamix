# ADR-0003: 播放器退出先响应导航，详情页保留内容完成真实性重读

- 状态：Accepted
- 日期：2026-07-22
- 范围：MediaMP 与 mpv 共用的播放器覆盖层、详情状态生命周期

## Context

详情页 Holder 在播放器 overlay 覆盖期间保持存活。播放进度成功上报后，`DataChangeBus` 发送
`PlaybackProgressChanged`，Holder 只置 dirty；返回可见时才重读服务器数据。这一真实性重读是正确的，
但旧实现有三处呈现/时序问题：

1. `onVisible()` 调普通 `load()`，先把仍存活的 Content 覆盖为整页 Loading；长时间播放后返回必然看到
   详情重新加载。
2. `PlayerRoute.exitPlayer()` 在导航前等待 `eventBridge.close()`；该 close 会执行服务端 stop/report，网络耗时
   直接阻塞退出动画开始。
3. `AnimatedVisibility` 在 route 清空后卸载真实播放器，只保留容器做滑出；容器却改成与下层详情相同的
   page background，视觉上像没有动画。

## Decision

1. dirty 详情从 Content 返回可见时走 preserve-content refresh：保留当前详情并置 `isRefreshing=true`，后台
   重读成功后原子替换；失败沿用既有 `preserveOnError` 契约保留旧内容并结束 refreshing。
2. `exitPlayer()` 立即调用 `onExit()`，不在 UI 导航前等待 session close。
3. session close 和 player release 继续由播放器 `LaunchedEffect` 的 `finally + NonCancellable` 严格执行；不删除
   stop/progress 上报，也不把失败伪造成成功；关闭/释放失败写入 `AppLogger` Warning。
4. route 已清空后的 `AnimatedVisibility` 退出容器使用黑色块滑出；活动窗口态仍用页面色覆盖下层详情，
   全屏态仍保持透明让视频画布显示。

## Consequences

- 返回详情时已有海报、标题和滚动位置不消失；刷新图标可表达正在同步服务端进度。
- 退出动画在点击时立即开始，不受 Emby stop/report 网络时延阻塞。
- MediaMP 与 mpv 共用修复；mpv 原生窗口仍按既有策略在 route 清空时先卸载，避免 HWND 不随 Compose 动画移动。

## Verification

- `DetailsStateHolderTest.playbackProgressRefreshOnReturnKeepsExistingDetailsVisible` 覆盖 dirty 事件、门闩中的
  preserve-content refreshing 与最终真实数据替换。
- `PlayerOverlayPresentationTest` 覆盖全屏透明、活动窗口态页面色、退出阶段黑块三态。
- feature/player、app-shell、details desktop tests 与 Android compile 共同验证两后端共用链路。
