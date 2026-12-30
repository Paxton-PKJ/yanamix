# ADR-0065: 认证阻塞的页面内登录与 Snackbar 提示

<!-- agent-docs {"kind":"historical","status":"historical","scope":["history/legacy"],"sources":["docs/history/paths.json"]} -->

本文件是退役/历史来源展示版。原路径`docs/adr/0065-auth-blocked-inline-login-snackbar.md`，原SHA`1c02350eec37005fa0f81862906479e30db7de9cde837af726a09f7161fa2ed6`。旧状态、日期、Current Plan/GO/流程命令只表示当时记录，不作为当前指令；接受事实与局部替代不因归档抹除。当前归属：[server-authentication.md](../../../architecture/server-authentication.md)、[sync-center.md](../../../architecture/sync-center.md)。


## Status

Accepted（2026-09-05）

> 职责校准（2026-10-02）：当前归属为 [服务器认证](../../../architecture/server-authentication.md) 与 [同步中心](../../../architecture/sync-center.md)。本决定保留为目标及理由；Snackbar“查看”动作按后续同步中心决定。消息键模型、页面离开后清除等目标与当前实现的差异见认证专题，不凭本文件 Accepted 状态宣称已经全部实现或真机通过。

## Context

认证失败会让同步器把服务器置为持久 `Blocked`。现有 app-shell 用顶部 `SyncAttentionIndicator` 展示该状态并导航到服务器管理页，遮挡内容且打断当前操作。用户要求移除顶部横幅：认证状态在服务器管理卡片用户名行表达；401 首次发生和主动操作失败用 Material 3 Snackbar；主动操作直接在当前页面打开服务器管理页既有登录 Dialog。

## Decision

1. `Blocked` 仍是数据层持久真相，队列行继续保持 `Pending`，不增加自动解除或重试上限。
2. `AppSnackbarManager`/`AppSnackbarHost` 放在 app-shell + ui/foundation 的组合层，统一消息严重等级、语义颜色、图标、Action、FIFO 与去重。消息保存本地化键和参数，不保存最终字符串。
3. Blocked 首次出现发送一次 `sync-blocked:<serverId>` Snackbar；重复 401 不重复堆积。
4. 只有明确的用户主动操作触发登录 gate；后台刷新、图片、预取和同步器请求不打开 Dialog。
5. 登录 Dialog 从 server-management 提取为共享 Composable，由 app-shell 直接托管。登录成功仍经过现有 repository 持久化与 `onSessionUpdated`，随后解除 Blocked 并唤醒队列。
6. 服务器管理卡片用户名行显示 Authenticated（绿点+用户名）、Blocked（红点+登录失效）或 SignedOut（红点+未登录）。

## Consequences

- 当前页面不会被顶部横幅占用，认证阻塞仍可在服务器管理页定位。
- Snackbar 是瞬时反馈，离开当前页面后不保留；持久状态由卡片和数据层保留。
- 主动操作需要在 app-shell 统一包装，feature 不各自维护认证弹窗或 Snackbar 队列。
- 登录 Dialog 复用会减少字段/校验分叉，但需要把原私有 Composable 的参数契约公开到合适模块。

## Alternatives Rejected

- 保留顶部横幅：视觉突兀且遮挡用户内容，用户明确要求移除。
- 仅使用 Snackbar、不保留服务器管理状态：离开消息后无法判断服务器为何暂停，状态不可发现。
- 所有 401 都立即弹登录 Dialog：后台读请求会抢焦点并造成重复弹窗。
- 从当前页面跳转服务器管理页登录：丢失用户上下文，不符合“当前页面直接弹窗”。

## Compatibility

- 不改 `PendingOperation` schema、同步器 disposition、重试表或 token 存储。
- 现有 server-management 添加/编辑流程保持字段、校验和登录回调兼容。
- 现有 `MissingServerContent` 页面级登录态继续可用，作为无 session 的读路径表达。

## Verification

- 计划覆盖 manager 去重/FIFO/Action、认证状态投影、主动 gate、Dialog 生命周期和顶部横幅移除。
- 真机视觉与真实 401 现场验证另行执行；本 ADR 不把单测或编译当作真机证据。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-09-05 | v1.0 | 移除顶部认证横幅；新增 Snackbar 即时提示、服务器管理卡片认证状态、当前页面登录 Dialog 和主动操作 gate | 用户要求降低视觉干扰并保留可发现、可恢复的认证状态 |
