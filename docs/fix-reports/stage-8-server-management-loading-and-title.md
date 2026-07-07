# Stage 8 Fix Report: Server Management Loading And Title

## Background

用户反馈：切换到服务器管理页面时，如果加载时间短则不要显示加载中，避免屏闪；竖屏 UI 下服务器管理页面和媒体库页面的页面标题高度不一致，需要统一为媒体库页面标题高度。

## Changes

- 将 `ServerManagementStateHolder` 提升到 `shared/app-shell` 长期持有，避免顶层导航切换到服务器管理页时反复创建 holder 并立即进入初始 Loading。
- 为 `LoadingState` 增加可选 `visibilityDelay` 参数，默认值为 `Duration.ZERO`，因此既有页面仍立即显示加载态。
- 服务器管理页单独设置 150ms 加载指示器显示延迟：只有 Loading 状态持续超过该延迟才显示“正在加载服务器…”。该延迟只影响加载指示器呈现，不取消、不中断、不判失败任何数据加载。
- 将服务器管理页标题区改为与媒体库页相同的标题垂直 padding；右侧“添加”按钮在标题区内居中对齐，不再撑高标题行。

## Limit Rationale

150ms 是显示层阈值，来源于本次产品要求“加载时间短则不要显示加载中，避免屏闪”。服务器列表正常路径是本地 settings 读取，短加载场景不需要向用户展示 spinner；当真实读取、存储异常处理或设备较慢导致 Loading 持续超过该阈值时，仍显示加载态。

该阈值的影响范围仅限 `ServerManagementScreen` 调用 `LoadingState` 的加载指示器呈现。数据请求、错误暴露、成功路径、重试、登录、退出和服务器切换逻辑均不受该阈值影响。

## Testing

- 已运行：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  ```
- 结果：`BUILD SUCCESSFUL`。
- 人工验证重点：Android 竖屏下从媒体库切到服务器管理页时，短加载不显示“正在加载服务器…”；服务器管理页标题高度与媒体库页标题一致；长加载或错误仍显式呈现。

## Risk

- 150ms 内的服务器管理页首次加载会显示空白内容区而不是 spinner；这是为了避免短加载屏闪。若后续实测认为等待感不足，可调整 `ServerManagementLoadingIndicatorDelay`，不会影响其他页面，因为 `LoadingState` 默认仍为立即显示。
