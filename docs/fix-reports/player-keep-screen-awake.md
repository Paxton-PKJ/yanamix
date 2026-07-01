# Fix Report: 播放时阻止系统休眠 / 锁屏 / 熄屏

## Background

播放器在长时间播放（尤其无鼠标/触摸交互）时，桌面与移动端系统会按各自的空闲计时进入熄屏、锁屏或休眠，
打断观看。需要在"正在播放"时向系统申请保持唤醒，播放结束、暂停或离开播放器时释放，交还系统正常的空闲计时。

## Change

在 `video-player-ui` 新增 expect/actual `KeepScreenAwake(active: Boolean)`（`@Composable`），
由 `VideoPlayerUi`（`PlayerUiPlaceholder.kt`）按播放状态驱动：

- 门控：`active = playerState == Playing || playerState == Buffering`。
  播放中（含缓冲）保持唤醒；暂停 / 停止 / 完成 / 错误 / 离开播放器（组合体离场）自动释放。
- **桌面（Windows）** `KeepScreenAwake.desktop.kt`：`DisposableEffect(active)` 中调用
  `Kernel32.SetThreadExecutionState(ES_CONTINUOUS | ES_DISPLAY_REQUIRED | ES_SYSTEM_REQUIRED)`；
  `onDispose` 或 `active` 变 false 时用 `SetThreadExecutionState(ES_CONTINUOUS)` 只清持续标记、
  交还空闲计时。新增 JNA 绑定 `platform/Kernel32Ext.kt`（沿用模块既有 `Native.load(name, class)` 风格）。
  `ES_DISPLAY_REQUIRED` 挡熄屏，`ES_SYSTEM_REQUIRED` 挡休眠，`ES_CONTINUOUS` 让请求持续到显式撤销。
- **Android** `KeepScreenAwake.android.kt`：`DisposableEffect(view, active)` 置 `LocalView.current.keepScreenOn`，
  离场复位为 false。`keepScreenOn` 即 `FLAG_KEEP_SCREEN_ON`，无需任何 manifest 权限。

## Why This Placement

- `VideoPlayerUi` 是唯一持有 `player.state` 且横跨两端的组合入口，播放状态在此处天然可见，
  避免把平台电源/窗口 API 泄漏进 feature 层。
- expect/actual 与既有 `hasRenderedFirstFrame` 的平台分工同构：common 出门控、平台各自 actual。
- 用 `DisposableEffect` 而非手动生命周期管理：组合体离场（退出播放器、进程回收组合）即触发 `onDispose` 释放，
  不会遗留"永不熄屏"的悬挂请求。

## Limits / Guards

未新增任何固定超时、长度 / 条数 / 重试上限、截断、降级或静默回退。保持唤醒是纯状态驱动布尔，
随真实播放状态自动开合，不基于时间等待、不会"播放较久"后擅自释放，也不强制唤醒或改动其它电源状态
（桌面 release 只清 `ES_CONTINUOUS`，Android 只复位 `keepScreenOn=false`）。

## Test Plan

- `:shared:video-player:video-player-ui:compileKotlinDesktop` → `BUILD SUCCESSFUL`
- `:shared:video-player:video-player-ui:compileAndroidMain` → `BUILD SUCCESSFUL`
- Windows / Android 真机冒烟（待用户复测）：
  - 播放中静置超过系统熄屏/休眠阈值：屏幕保持常亮、系统不休眠。
  - 暂停后静置：恢复系统正常熄屏/休眠。
  - 退出播放器后静置：恢复系统正常熄屏/休眠（无悬挂的常亮请求）。
  - 缓冲（Buffering）期间：保持常亮（视为播放中）。

## Risk

- 桌面 `SetThreadExecutionState` 是线程关联的电源请求；`KeepScreenAwake` 的申请与释放都在 Compose/AWT
  同一 UI 线程的 `DisposableEffect` 中成对执行，不跨线程；若后续把该 effect 移出 UI 线程需复核成对性。
- Android `keepScreenOn` 绑定到当前 `LocalView`；播放器所在 View 若被替换，`DisposableEffect(view, ...)`
  的 key 含 view，会在旧 view 上复位、在新 view 上重置，行为正确。
