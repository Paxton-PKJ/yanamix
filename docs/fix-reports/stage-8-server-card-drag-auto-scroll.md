# Stage 8 Fix Report: Server Card Drag Auto-scroll

## Background

服务器管理页面的列表模式和网格模式原本只能在当前视口内拖拽排序。拖拽卡片到可滚动区域顶部或底部时，Lazy 容器不会继续滚动，因此无法在一次拖拽中移动到初始不可见的服务器。

## Root Cause

- 列表和网格没有持有并传入可驱动滚动的 `LazyListState` / `LazyGridState`。
- 旧手势由卡片自行消费，只更新本地拖拽中心与排序预览，没有任何边缘滚动驱动。
- 旧排序算法冻结拖拽开始时可见卡片的 bounds。即使单独补 `scrollBy`，滚动后新进入视口的卡片也没有槽位信息，仍然无法完成长距离重排。
- 卡片本身可点击，直接把拖拽 handle 放到卡片内部会与 clickable 手势竞争，Desktop 实测无法稳定开始拖拽。

## Fix

- 为列表和网格分别创建 `rememberLazyListState` / `rememberLazyGridState`，并把同一 state 同时传给 Lazy 容器和 `rememberReorderableLazyListState` / `rememberReorderableLazyGridState`。
- 使用项目既有的 `sh.calvin.reorderable` 3.1.0 统一处理拖拽项位移、目标项发现和边缘自动滚动，不新增第三方依赖版本。
- 使用 `ReorderableItem` 包裹每张服务器卡片；drag handle 放在可点击卡片外层的 `Box`，避免卡片点击手势抢占拖拽。
- 保留生产环境长按拖拽。拖拽中只更新 `orderedServers` 本地预览；结束时仅在顺序变化后调用一次 `onServerOrderChanged`。
- 自定义 detector wrapper 在系统取消时恢复拖拽开始顺序，并清理本次拖拽快照。
- 删除只适用于冻结可见 bounds 的旧几何算法及对应纯函数测试，改用真实 `ServerManagementScreen` Desktop 交互测试覆盖生产路径。

## Verification

新增 `ServerDragAutoScrollDesktopTest`，覆盖：

- 生产 `LongPress` detector 可以完成可见列表项换位并提交。
- 列表拖至底部边缘后滚动到初始不可见服务器，并提交长距离重排结果。
- 网格拖至底部边缘后滚动到初始不可见行，并提交跨行重排结果。

完整门禁：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
.\gradlew.bat :shared:feature:server-management:check `
  :shared:feature:server-management:compileAndroidMain `
  :app:desktop:createDistributable
```

结果：`BUILD SUCCESSFUL`；`desktopTest`、`allTests`、Android 编译和 Desktop distributable 均通过。

## Risk And Limits

- 自动化回归已覆盖向下边缘滚动；向上边缘、离开边缘停止和滚动边界停止仍依赖 reorderable 既有实现，本次未单独新增页面级用例。
- detector wrapper 保留取消回滚实现，但 Compose Desktop 测试注入无法可靠触发生产 pointer cancel，因此未保留不稳定的取消用例。
- 不改变 repository、Holder、服务器排序持久化契约或卡片视觉尺寸。
- 未新增生产超时、长度上限、条数上限、重试上限、截断、降级、回退或自定义滚动阈值。
