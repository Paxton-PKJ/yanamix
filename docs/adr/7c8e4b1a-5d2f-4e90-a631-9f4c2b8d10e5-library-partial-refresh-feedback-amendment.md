# 媒体库部分刷新失败提示修订（ADR-0062 §3：胶囊结构化警告徽章 + 去重 Snackbar）

<!-- agent-docs {"kind":"decision","status":"accepted","id":"7c8e4b1a-5d2f-4e90-a631-9f4c2b8d10e5","scope":["feature/library","ui/common"],"sources":["docs/adr/0062-library-partial-refresh-failure-keeps-cached-content.md","docs/development/ui/common.md"]} -->

## 背景

[ADR-0062](0062-library-partial-refresh-failure-keeps-cached-content.md) §3 规定媒体库部分刷新失败时保留已缓存分区内容，并在左上角 `ServerBadge` 胶囊内渲染单点提示以避免内容区布局抖动。既有实现在胶囊内直接渲染了无容器、无图标的裸红色 `Text(color = MaterialTheme.colorScheme.error)`，缺乏非颜色视觉信号，也不提供直接重试的瞬态反馈通道。

## 决定（修订 ADR-0062 §3）

1. **保留零布局抖动与缓存内容保留契约**：`LibraryUiState.Content` 与 `LibraryUiState.Partial` 继续共用单点内容子树，不向页面内容区顶部插入横幅，已缓存分区 rail 保持原位不变。
2. **胶囊内升级为结构化警告指示器**：`ServerBadge` 在 `hasPartialFailure == true` 时将裸错误 `Text` 替换为圆角胶囊 `Surface`（使用 `resolveAppBannerColors(AppBannerSeverity.Warning, MaterialTheme.colorScheme)` 提供的 WCAG 2.2 对比度色板与 `Icons.Filled.Warning` 图标），保留 `Modifier.statusLiveRegion(StatusLiveRegionRole.Status, mergeDescendants = true)` 以及窄屏服务器名可读宽度与 420dp 胶囊上限约束。
3. **补充全局去重 Snackbar**：`LibraryScreen` 在进入 `LibraryUiState.Partial` 时通过 `LocalAppSnackbarManager.current` 发送按 `library-partial-refresh:<serverId>` 去重的 `AppSnackbarMessage(severity = AppSnackbarSeverity.Warning, actionLabel = retry, onAction = onRefresh)`；当 `shellChrome.snackbar` 关闭或未挂载宿主时安全降级为仅显示胶囊指示器。

## 验证与边界

- `LibraryServerBadgeDesktopTest` 验证 360dp 竖屏下服务器名保留 ≥ 72dp 可读宽度、桌面端胶囊 ≤ 420dp 上限，以及 RTL + 1.5x 字体缩放下管理与刷新区域可达。
- 静态检查 `tools/ci/check_feedback_ui.py` 禁止在 UI 模块新增裸内联错误/警告 `Text`。
