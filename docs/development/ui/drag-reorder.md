# Compose Lazy Drag Reorder Guidelines

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["ui/drag-reorder"]} -->

来源：旧 `.trellis/spec/frontend/drag-reorder-guidelines.md`，SHA-256 `b61911f46a2e4bdcda74a46493cf6b5e02bf3990977b0cfc4d2c10eb976cda31`；原件保留只读，逐文件映射见迁移工作记录。本页合并旧拖拽规范和旧 dialog-guidelines §8 的当前契约；不引入 §8H 已废弃的冻结槽位方案。

## Scope

适用于 Compose Multiplatform 中使用 `sh.calvin.reorderable` 的 `LazyColumn`、`LazyRow`、`LazyVerticalGrid` 拖拽排序页面，也适用于因跨列表 / 标签区域而必须自持根级 pointer 生命周期的自定义 Lazy 重排，尤其是需要拖拽到视口边缘后继续滚动的场景。

## State Contract

Lazy 容器与 reorderable state 必须共享同一个 Lazy state 实例：

```kotlin
val lazyListState = rememberLazyListState()
val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
    orderedItems = orderedItems.moved(from.index, to.index)
}

LazyColumn(state = lazyListState) {
    items(orderedItems, key = { it.id }) { item ->
        ReorderableItem(reorderableState, key = item.id) {
            // item content
        }
    }
}
```

网格同理使用同一 `LazyGridState` 创建 `rememberReorderableLazyGridState` 并传给 `LazyVerticalGrid`。只创建 state 但没有传入真实 Lazy 容器，会导致自动滚动驱动的不是页面正在显示的滚动状态。

## Gesture Contract

- 如果内容根节点包含 `clickable`，drag handle 优先放在 clickable 外层的 `Box` / 布局节点，避免点击手势抢占拖拽。
- `ReorderableItem` 必须使用与 Lazy item 相同且稳定的 key。
- `onMove` 只更新本地预览顺序；持久化在一次拖拽结束时最多提交一次，顺序未变化时不提交。
- 若产品要求系统取消恢复原顺序，必须保存拖拽开始快照，并通过可区分 end/cancel 的 detector 明确恢复；不得把 cancel 静默当作成功结束。
- reorderable 3.1.0 的 `onDragStopped` 无参，库在手势正常结束与取消时都会**同步**调用它（`DragGestureDetector.detect` 的 onDragEnd / onDragCancel 都走 `state.onDragStop()` → `onDragStopped()`）。因此区分取消要在交给库的 onDragCancel **之前**记下，不能在之后按快照回滚——那时 `onDragStopped` 已执行完。组件卸载时库经 DisposableEffect 调用 `onDragStopped`，不经过取消回调，按正常结束处理。
- 状态由调用点本地持有的排序列表使用 foundation 的 `rememberReorderableDraft`（`ReorderableDraft.kt`）：`move` 更新草稿、`onDragStarted` / `onDragStopped { commit }` 包住一次拖拽、`wrapDetector(base)` 生成传给 `draggableHandle(dragGestureDetector = …)` 的检测器；只在正常结束且顺序变化时提交，取消或未变化时回到最新来源顺序。长按入口用 `draggableHandle` + 包装后的 `DragGestureDetector.LongPress`，与 `longPressDraggableHandle` 在库内等价。状态在调用方上层的（侧边栏）用 `cancelAwareDragGestureDetector`，在取消回调里恢复拖拽起点快照。
- 拖拽位移交给 reorderable 处理；`animateItem()` 只用于非拖拽项的布局变化，不再叠加自研 translation offset。

## Wrong vs Correct

### Wrong

```kotlin
val state = rememberLazyListState()
val reorderable = rememberReorderableLazyListState(state) { from, to -> move(from, to) }

// Missing state = state: auto-scroll drives a detached state.
LazyColumn {
    ReorderableItem(reorderable, key = item.id) {
        ClickableCard(Modifier.draggableHandle())
    }
}
```

### Correct

```kotlin
LazyColumn(state = state) {
    ReorderableItem(reorderable, key = item.id) {
        Box(Modifier.draggableHandle()) {
            ClickableCard()
        }
    }
}
```

## Required Tests

- 真实页面入口：生产长按 detector 能完成一次可见项换位，并断言只提交一次最终顺序。
- 长列表：拖拽到顶部或底部边缘后，断言出现初始不可见项且最终顺序改变。
- 网格：拖拽跨越初始不可见行，断言滚动和跨行重排同时生效。
- 若实现取消回滚：使用平台可可靠注入 cancel 的测试验证不提交并恢复初始顺序；测试平台无法可靠注入时，在 fix report 明确记录该验证边界。
  - 桌面 `TouchInjectionScope.cancel()` 不派发任何事件（compose ui-test-desktop 1.12.0 的 `SkikoInputDispatcher.enqueueCancel` 为空实现），用它写的取消用例会在拖拽仍进行中时断言，「没有提交」恒成立而假绿。当前做法：在被测内容外包一层祖先 `pointerInput`，置标记后于 `PointerEventPass.Initial` 消费后续事件，子级拖拽循环读到已消费事件即走 onDragCancel（与上层抢走手势同一路径）；并先断言拖拽中确已换位。
  - 按下、移动、结束分成多个 `performTouchInput` 并在其间 `waitForIdle`：库的拖拽开始与换位都在协程里执行，同一次注入里的事件之间不运行排队协程，换位会落到结束之后。
  - 有 `clickable` / 合并语义的行里，按描述定位手柄要用未合并树，否则按下点落在整行中央。桌面 `Slider` 只响应鼠标指针，触摸 `swipe` 不改变取值。

## Common Mistakes

- 用拖拽开始时冻结的可见 item bounds 处理长距离排序：滚动后新进入视口的 item 没有槽位，无法继续重排。
- 只调用 `scrollBy`，但排序命中仍依赖旧可见 bounds：页面虽然滚动，拖拽项仍无法移动到新出现的目标。
- 在简化的测试布局中模拟卡片：会遗漏真实 clickable、Lazy 测量和手势竞争，应优先渲染生产页面或生产复用组件。
- 把 insertion 的 `baseIndex` 当作当前物理 Lazy slot：source 保留全高时，后续真实行 center 已包含 source gap，再按 baseIndex 外推会多移动一槽。
- 直接用 `area.top + item.offset` 当 root 坐标：会漏掉 `viewportStartOffset`，content padding 表现为所有 release endpoint 的固定细微偏移。

## 服务器管理与侧栏：同一库，不同事务边界

2026-10-03 在 `0201637e` 核对[稳定性历史](../../fix-reports/stage-8-server-card-drag-reorder-stability.md)、[自动滚动](../../fix-reports/stage-8-server-card-drag-auto-scroll.md)及[侧栏交互](../../fix-reports/stage-8-sidebar-sorting-interaction-repair.md)：旧可见 bounds 冻结算法曾解决短距离换位，但随后被真实 Lazy state + reorderable 3.1.0 替代，旧纯函数测试已删除。它不能作为当前长距离排序的方案，也不据此恢复自研最近槽位判定。

- 服务器管理 List/Grid 各持有真实 Lazy state，传给对应容器和 reorderable state；Lazy item 与 ReorderableItem 使用同一 serverId key，handle 在可点击卡片外层 Box。onMove 只改本地 orderedServers，finishDrag 比较 ID 顺序，变化才回调 onServerOrderChanged；不是每次移动立即写仓库。
- 服务器管理的取消 wrapper 先转发库的 onDragCancel，再恢复 dragInitialServers 并清快照；这是该页面实现，不是所有 reorderable 调用方自动具备的能力。侧栏使用自己的 longPressDraggableHandle 与 submitted-order 去重，没有同一个取消 wrapper；不能用服务器测试证明侧栏 cancel 回滚已验。
- 当前生产 ServerDragAutoScrollDesktopTest 的单个可见换位用例显式 LongPress；两条底部 List/Grid 滚动用例通过 CompositionLocal 默认注入 Press。它们证明对应生产页面的库接线/滚动和一次最终结果，不能合称“LongPress 加长距离滚动全链已验”。用例只保存最后回调顺序、检查源 index > 0及后段条目可见，没有计数单次提交、断言精确终点或完整成员集合。
- 服务器管理的 LaunchedEffect(servers) 在拖动期间跳过同步；结束本身不在 effect key 中。侧栏对应 LaunchedEffect(sidebarServers) 也只在非拖动时同步，submittedSidebarOrder 是已提交回调的顺序，不是持久化 ACK。外部列表在拖动期间变化、取消回调及形态切换的全部交错未由当前三测试证明；只记录静态边界，不加同步兜底或等待阈值。
- 当前库版本声明仍为3.1.0；TypeOrder研究的 javap/API 记录是历史证据，本批未重新检查二进制。item-scoped handle 不能据其存在推定能接管从下方标签开始的 pointer sequence；跨区 TypeOrder 仍由下节独立根 detector/真实行内动画承担，不复制库内部符号或强行统一事务。

三类保存语义分别为服务器管理结束时回调、侧栏回调后由壳层队列串行持久化、TypeOrder 完成后仅改弹窗 draft并在显式 Save 时保存。库接线、业务保存和真实设备取消必须各自验证，历史模块绿不替代设备验收。

## Type-Order 跨区拖拽专用契约

适用于上方 `LazyColumn` 有序列表、下方标签流，并允许同一对象跨区切换卡片 / 标签形态的顺序偏好弹窗。此场景不能直接把标签来源的 pointer sequence 转交给 `ReorderableItem`，因此由编辑器根节点持有唯一手势生命周期；但滚动与目标发现仍必须以真实 `LazyListState` 为权威。

2026-10-03 在 `330a6f69` 核对七月首项诊断原文、[海报与排序历史报告](../../fix-reports/stage-8-cross-server-poster-cards.md)及 [ADR-0042 §7.17–7.18](../../adr/0042-server-aggregation-mode.md)：诊断末尾的“最终全列表根层 displacement overlay”只到 v1.20，已由后续 live Lazy 行内 translation 取代。顶部卡片中心越界50%、相邻槽位限速、累计滚动驱动冻结轨道以及首项/第二项专用分支均不恢复；“统一权威”不等于所有场景都选根层副本。

当前编辑器已独立为 feature:settings 内的 TypeOrderEditorDialog.kt；外层八 criterion 列表与内部 HDR/音频类型弹窗是不同测试入口。外层红灯或库管理拖拽范式不能代替内部弹窗的按钮命中、重测量、跨区和滚动测试。内部只在显式保存时调用 onSave，事务完成只提交弹窗 draft；不要把外层 drag-stop 持久化约定机械套入内部弹窗。

### State And Layout Signatures

```kotlin
data class DragSession<T>(
    val item: T,
    val startOrder: List<T>,
    val baseOrder: List<T>,
    val insertionIndex: Int,
    val pointerInRoot: Offset,
    val anchorFraction: Offset,
)

val layoutOrder = activeInteraction?.startOrder ?: draft
val previewOrder = session?.let(::calculatePreviewOrder) ?: draft
```

- `draft` 是弹窗当前已提交草稿；Dragging / Settling 中不得随 pointer frame 改写。
- `startOrder` 是一次事务内稳定的 Lazy keyed 数据；`baseOrder = startOrder - activeItem`。
- `previewOrder` 只决定行内让位目标与最终结果，不得直接成为拖拽期间的 Lazy keyed 顺序。
- interaction 明确区分 Idle、Dragging、Settling、ButtonMoving；正常结束最多提交一次 final draft，取消恢复 `startOrder`。

### Gesture, Target And Motion Contracts

- 编辑器根 `Box.pointerInput(Unit)` 是唯一 pointer owner。列表只注册显式 DragHandle 的 `hitBounds`，标签注册完整 bounds；节点离开组合时必须注销 registry 项。
- 卡片 / 标签形态只读取真实分割线 bounds：分割线上方为卡片，分割线及以下为标签。Lazy 视口 bounds 只负责 edge scroll 与 insertion。
- insertion 每帧读取当前 `LazyListState.layoutInfo.visibleItemsInfo`，把真实可见 key 映射到 `baseOrder` index，并比较浮动卡片视觉中心与真实槽位中心。活动项和末尾测量占位不参与候选。
- 列表来源留在上方时源行保持真实高度但透明。其余候选已经处于当前真实槽位，**不得**再减去一个 source gap 或人为上移中心；移到标签区时源行折叠为零高。
- 标签来源进入列表时只在 Lazy 末尾加入固定透明测量行，用真实列表卡片测量提供新增高度与滚动范围；占位 key 不随 insertion 移动。
- 非活动行只在真实 Lazy item 内用 `Animatable<Float>` + `graphicsLayer.translationY` 到达 preview slot。不得同时生成根层全列表副本、累计 scroll displacement 或启用 Lazy placement fallback。
- 活动项由唯一根层 overlay 跟手与归位。overlay host 必须使用 `matchParentSize()` 覆盖已经测量的编辑器根容器；`fillMaxSize()` 会参与父级测量，起拖后可能撑高根节点并移动整座弹窗。
- insertion geometry 与 release geometry 使用不同 index-space：insertion 将当前候选映射到移除 active item 后的 `baseIndex`；release 必须落到提交后真实卡片的物理槽。列表 source 仍占全高时，release 不得从后续真实行 center 出发再按其 `baseIndex` 外推，否则向下移动会重复跨过 source slot。活动源可见时使用 `activeCenter + (insertion-origin)*slotExtent`；source 不可见时先把参考 baseIndex 映射为当前 physical slot。
- `LazyListItemInfo.offset` 转 root 坐标必须使用 `rootCenter = area.top + info.offset - layoutInfo.viewportStartOffset + info.size/2`。不得把当前 4px before-content padding 写成固定补偿；viewport start 会随布局契约变化。
- Settling 等待当前可见受影响行和活动 overlay 完成后再原子提交 / 回滚，不使用固定延迟。单项列表没有非活动候选时，归位目标使用当前活动 Lazy 槽位。
- 外部 `initialOrder` 只在 interaction 空闲且输入相对上次已同步值真实变化时更新 draft；不能仅把 `interactionActive` 放进 `LaunchedEffect` key 后在事务结束时无条件重同步旧输入。
- edge scroll 使用真实 `LazyListState.scrollBy`；每次实际滚动后重新读取 live layout 解析 insertion。离开 edge、跨到标签区、end/cancel 或 consumed 为零时停止。

源码核对边界：当前 visibleSlots 为 insertion 构造 `area.top + info.offset + info.size/2`，targetListBounds 才增加 `-viewportStartOffset` 并按真实 physical slot 外推 release。上文 root 坐标公式不能被读成生产 insertion/release 已统一使用同一修正。现有 release 零容差断言不单独证明任意 padding 的 insertion 阈值；此差异仅记录，未运行复现或修改代码。

本批补充来源：[TypeOrder 后续报告](../../fix-reports/stage-8-type-order-dialog-drag-reorder.md) §2026-07-18 Follow-up 明确要求仅 release geometry 修正原点，保留 insertion 的 live candidate 契约。因此上段差异不是本批新判定的缺陷，不把4px/64px写成固定补偿；任意 padding 插入行为仍没有本批运行证据。向下、向上、原位用例比较最后可见 overlay 与最终真实行 Rect，不证明所有窗口密度或任意反向中断；纯 reducer 的 cancel 测试不等于真实 pointer cancel，报告明确 Desktop 注入缺口。

### Validation Matrix

| 条件 | 预期 |
|---|---|
| 标签拖入列表并滚动到初始不可见项 | 新进入视口的真实行立即成为候选，release 后 final draft 只提交一次 |
| 列表源透明保留高度 | 候选中心直接使用 `visibleItemsInfo`，不扣 source gap |
| 单项列表 release | overlay 归位到活动 Lazy 槽位，Settling 能完成 |
| 起拖前后弹窗 root bounds | top/height 不变；overlay 不得改变父测量 |
| interaction 结束且 `initialOrder` 未变 | 保留刚提交 draft，不被旧输入覆盖 |
| pointer cancel | 恢复 `startOrder`，停止 edge scroll，不触发保存 |
| 列表项向下 / 向上 / 原位 release | overlay 最后可见 Rect 与提交后真实行 Rect 完全相等，不发生退场跳变 |
| source 滚出视口后 release | 参考 baseIndex 先映射 physical slot，再解析最终 center；不得多跨 source slot |

### Tests Required

- 生产 `TypeOrderEditorDialog`：可见相邻换位、50ms 左右快速 release、首项视口锚点和按钮换位均稳定。
- 生产组件：标签→列表、列表→标签即时切换形态并保存最终 draft。
- 长列表：底部与顶部 edge 均可移动到拖拽开始时不可见项；离开 edge 后滚动停止。
- 单项列表：release 能完成；起拖前后弹窗根 bounds 不变。
- 归位末端：手动时钟逐帧记录 overlay 消失前最后 `boundsInRoot`，向下、向上、原位三种场景均以零容差比较提交后真实行 Rect。
- 纯函数 / reducer：live visible-slot resolver、registry 注册/注销、normal end 单次结果与 cancel 回滚。
- 平台无法稳定注入 pointer cancel 时，必须在 fix report 明确该自动化边界，不能用不可靠用例伪造覆盖。

### Wrong vs Correct

```kotlin
// Wrong: overlay enters parent measurement and can move the dialog.
OverlayHost(Modifier.fillMaxSize())

// Correct: overlay covers the already measured root without adding demand.
OverlayHost(Modifier.matchParentSize())
```

```kotlin
// Wrong: preview layout feeds its moved geometry back into the next target.
items(previewOrder, key = itemKey)

// Correct: keyed layout stays stable; preview only drives row translation.
items(startOrder, key = itemKey)
```

```kotlin
// Wrong: reference center is in startOrder physical layout, but baseIndex excludes source.
reference.centerY + (insertionIndex - reference.baseIndex) * slotExtent

// Correct: prefer the active physical slot; map a fallback reference to physical index first.
activeCenterY + (insertionIndex - originIndex) * slotExtent
```

```kotlin
// Wrong: Lazy viewport offset is treated as a root offset.
area.top + info.offset + info.size / 2f

// Correct: account for viewportStartOffset (including before-content padding).
area.top + info.offset - layoutInfo.viewportStartOffset + info.size / 2f
```
