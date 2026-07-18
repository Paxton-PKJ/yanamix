# Stage 8 Fix Report: Type Order Dialog Drag Reorder

## Background

“设置 → 聚合与优选 → 详细模式”的 HDR / 音频编码顺序偏好弹窗同时包含上方有序列表和下方待排序标签。历史实现为了维持跨区形态、首项锚点、边缘滚动和让位动画，逐步叠加了冻结槽位、累计滚动位移、根层全列表副本、release 副本和按钮副本。实测仍会出现跨区不跟手、滚动后错位、快速换位闪现、卡片越出列表以及草稿被旧输入回滚。

## Root Cause

- 目标解析、preview keyed 布局和动画后几何相互反馈；同一指针位置可能因上一帧输出改变下一帧输入。
- 冻结 bounds 无法自然覆盖滚动后新进入视口的 Lazy item；根层复制行又脱离 LazyColumn 的真实滚动、裁剪和节点回收。
- 位移、release 与按钮各有根层副本事务，视觉完成条件与真实节点生命周期分离，修复一条轨道容易把错误转移到另一条轨道。
- 首版新浮层使用 `fillMaxSize()`，会参与父级测量并在起拖后撑大根容器，导致整座弹窗上移约一个操作区高度，短拖因此误判到列表末尾。
- `LaunchedEffect(initialOrder, interactionActive)` 在交互结束时会因 key 变化重启，即使外部输入未变，也可能用旧 `initialOrder` 覆盖刚提交的本地 draft。
- 单项列表没有非活动候选槽位；若 release target 只从候选行获取，活动 overlay 无法归位并会停留在 Settling。
- 列表来源保留透明源行时，候选已经是当前真实 Lazy 行中心；再人为扣除一个 source slot 会过度推进 insertion。

## Fix

- 将 `TypeOrderEditorDialog` 提取到 `feature:settings` 同包独立文件，调用签名、HDR / 音频业务入口和保存契约保持不变。
- 由编辑器根节点持有唯一 pointer detector；列表仅显式 DragHandle 起拖，标签整块直接拖动，bounds registry 随节点组合注册和注销。
- 拖拽期间以 `startOrder` 保持稳定 Lazy key，以 `baseOrder + insertion` 纯计算 preview；正常结束只提交一次 final draft，取消恢复起始顺序。
- insertion 只读取当前 `LazyListState.layoutInfo.visibleItemsInfo`，活动项和测量占位不参与候选；使用当前真实候选中心，不做 source-gap 位移。每次实际 `scrollBy` 后重新解析，新进入视口的行可继续成为目标。
- 非活动行在真实 Lazy item 内使用可中断 `Animatable<Float>` 与 `graphicsLayer.translationY` 完成让位；删除冻结槽位、累计滚动位移、根层全列表 displacement/release/button 副本和 Lazy placement fallback。
- 活动 overlay host 使用 `matchParentSize()`，只覆盖已测量根容器而不参与父测量；列表来源进入标签区时源行折叠，标签来源进入列表时用固定末尾透明行提供真实卡片高度和滚动范围。
- 显式区分 Idle、Dragging、Settling 与 ButtonMoving；Settling 等待当前可见受影响行和活动 overlay 完成后原子提交/回滚，不使用固定延迟。单项列表使用当前活动 Lazy 槽位归位。
- 外部输入以 `lastSyncedInitialOrder` 记录上次真实同步值，仅在交互空闲且输入确实变化时更新 draft。
- 保留既有顶部/底部 48.dp edge 与 4.dp/帧最大增量；离开 edge、跨到标签区、结束、取消或滚动边界 consumed 为零时停止。

## Verification

定向生产组件与状态机回归：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
.\gradlew.bat :shared:feature:settings:desktopTest `
  --tests "me.paxton.yanamix.feature.settings.TypeOrderDragBehaviorTest" `
  --tests "me.paxton.yanamix.feature.settings.TypeOrderViewportDesktopTest"
```

结果：`BUILD SUCCESSFUL`。覆盖可见相邻换位与快速 release、首项视口锚点、按钮行内动画、单项列表 release、标签→列表、列表→标签、向下和向上滚动到初始不可见项并保存、离开 edge 后停止滚动、registry 注册/注销以及 cancel/end reducer。

提交前完整门禁：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
.\gradlew.bat :shared:feature:settings:check `
  :shared:feature:settings:compileAndroidMain
.\gradlew.bat :app:android-mobile:compileDebugKotlin `
  :app:android-tv:compileDebugKotlin `
  :app:desktop:compileKotlin
git diff --check
```

结果：两组 Gradle 命令均 `BUILD SUCCESSFUL`；settings `check` / Desktop tests、Android common 编译及 Mobile、TV、Desktop 集成编译全部通过。`git diff --check` 通过，源码检索无旧冻结槽位 / 根层副本符号及调试输出残留。

## Risk And Limits

- 自动化渲染并操作生产 `TypeOrderEditorDialog`；本任务按用户约定不启动 Desktop Run，也不使用 Computer Use 做手工视觉验收。
- cancel 的状态恢复由纯 reducer 覆盖；Compose Desktop 无法稳定注入生产 pointer cancel，因此未保留不可靠的平台 cancel 手势用例。
- 不改变聚合排名算法、类型集合、设置持久化格式、导航、repository 或 datasource 契约；不新增用户可见文本。
- 未新增超时、长度上限、条数上限、重试上限、截断、降级或隐藏回退。48.dp edge 与 4.dp/帧最大增量沿用 ADR-0042 既有产品参数，不是本任务新增限制。

## 2026-07-18 Follow-up: Release Endpoint Continuity

### Symptom And Reproduction

用户实测：被拖拽对象 `finalIndex >= originIndex` 时，归位 overlay 严重偏离最终槽，退场后立即跳到正确位置；`finalIndex < originIndex` 时 overlay 略高，退场后仍有细微修正。

新增生产 `TypeOrderEditorDialog` 手动时钟测试，在 release 后逐帧记录 `TypeOrderListOverlayTestTag` 最后可见 `boundsInRoot`，再读取提交后同 item 的真实行 bounds。最小 `[a,b]` 红灯连续两次得到：

- 向下：overlay top 446，stable top 386，偏低 60px。
- 向上：overlay top 318，stable top 322，偏高 4px。
- left、width、height 差均为 0。

### Root Cause

1. 列表源留在上方时继续在 `startOrder` Lazy layout 中占全高槽位。旧 `targetListBounds` 从非活动参考行的真实 center 出发，却按移除 source 后的 `baseIndex` 外推 insertion；向下移动会重复跨过 source slot。64px 槽距与 -4px 原点误差叠加后表现为 +60px。
2. `LazyListItemInfo.offset` 属于 Lazy viewport 坐标。release target 转为 root 坐标时漏掉 `-layoutInfo.viewportStartOffset`；当前 before-content padding 对应 -4px，因此向上/原位统一偏高 4px。

最后可见 overlay Rect 正好等于旧公式 target，证明不是 spring finished listener 提前退场、scale/anchor 或不对称 card padding。

### Fix

- 新增纯函数 `calculateTypeOrderReleaseCenterY`。活动源可见时，从 active startOrder 物理槽按 `(insertionIndex-originIndex)*slotExtent` 推导 final center。
- source 不可见时，将参考行的 `baseIndex` 先映射为当前 layout 是否包含全高 source 的 physical slot，再外推 final center。
- 调用侧只对 release geometry 应用实时 `-layoutInfo.viewportStartOffset` 修正；insertion resolver 继续使用原 live candidate contract。
- 未增加方向性 if、固定 4px / 64px 补偿、固定延迟或第二套动画机制。

### Verification

- `releaseReturnAnimationSettlesAtFinalSlotWhenMovingDown`
- `releaseReturnAnimationSettlesAtFinalSlotWhenMovingUp`
- `releaseReturnAnimationSettlesAtOriginalSlotWhenOrderDoesNotChange`
- `releaseCenterUsesTheActiveStartOrderSlotForEveryMoveDirection`
- `releaseCenterUsesTheReferencesPhysicalSlotWhenTheSourceIsNotVisible`

三个生产测试以零容差 `assertEquals(stableBounds, overlayEndpoint)` 验证无退场瞬移；完整 `TypeOrderDragBehaviorTest` 与 `TypeOrderViewportDesktopTest` 已 `BUILD SUCCESSFUL`。全量 `:shared:feature:settings:check`、`:shared:feature:settings:compileAndroidMain` 以及 Mobile、TV、Desktop 三端集成编译均 `BUILD SUCCESSFUL`。
