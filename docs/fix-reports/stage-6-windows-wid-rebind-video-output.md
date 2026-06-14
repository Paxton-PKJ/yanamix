# Stage 6 Fix Report: Windows --wid rebind video output

## Background

用户反馈偶现进入播放器后有声音但黑屏，点击视频轨选项后画面出现。附件日志显示首次绑定的 HWND 已 `displayable=true`、`showing=true`，但 mpv 随后报 `vo/gpu-next/win32 unable to create window!`、`Failed initializing any suitable GPU context!`，并记录 `Video: no video`、`vo-configured=no`。后续 AWT child window 换成新 HWND，用户点击视频轨后 mpv 重新打开 VO 并显示画面。

## Change

- Windows mpv 后端在 `--wid` 绑定时记录前后 HWND。
- 当同一播放加载已接受、HWND 发生变化，并且 mpv `vo-configured` 仍不是 `yes` 时，后端重选当前视频轨。
- 当前视频轨优先读取 mpv 运行态 `vid`，其次使用 load request 中的选中视频轨，单视频轨时使用该轨道 ID；如果多视频轨且尚无明确选择，则使用 mpv `auto` 让 mpv 按自身规则重新打开视频输出，避免 Yanamix 凭空替用户选择某条视频轨。
- 新增回归测试覆盖“首次绑定后加载、第二次绑定新 HWND 且 VO 未配置时写回 `vid`”。

## Trigger

触发条件限定为：

- Windows desktop mpv 后端；
- 已有上一轮 HWND 绑定；
- 新一轮 `bindSurface` 获得不同 HWND；
- 当前已有播放加载请求；
- mpv `vo-configured` 不是 `yes`。

本次没有新增固定超时、重试次数、长度上限、条数上限、截断逻辑、静默回退或默认成功状态。

## Test Plan

- `:shared:video-player:video-player-backend-mpv:allTests --rerun-tasks`

## Risk

该修复只在 Windows child-window surface 发生 HWND 替换且 VO 尚未配置时触发。正常首绑、同 HWND resize、已配置 VO 的换窗路径不额外重选视频轨。若 mpv 在极早期尚未接受 `vid` 属性，错误会按现有 `BindSurface` 失败路径显式暴露，不伪造成功。
