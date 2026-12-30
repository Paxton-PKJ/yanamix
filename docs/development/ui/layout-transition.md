# Compose Layout Transition Guidelines

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["ui/layout-transition"],"sources":["docs/fix-reports/server-management-and-cross-server-episode-recommendation.md"]} -->

来源：旧 `.trellis/spec/frontend/layout-transition-guidelines.md`，SHA-256 `714c475c8e682a1555a840a43e7a803c257ac4890d0f6a33cebaecf9618910ba`；原件保留只读，逐文件映射见迁移工作记录。迁移仅整理已有约束，不代表重新执行了文中业务测试。

## Scope

适用于同一稳定条目集合在 List/Grid 或其他布局呈现之间切换的 Compose UI。若切换前后内容量与条目身份相同，动画应表达同一张卡片改变位置和尺寸，而不是替换两张页面。

## Contract

- 使用 `SharedTransitionLayout` 包裹两个真实布局，并让 `AnimatedContent` 使用 `EnterTransition.None togetherWith ExitTransition.None`；页面容器不得整体淡入淡出。
- 每个目标布局保留真实的 `LazyColumn`/`LazyVerticalGrid`、对应 Lazy state 与既有 reorderable state；共享边界只包裹单张卡片内容，不能包裹 `ReorderableItem`、拖拽 handle 或根层 Lazy 容器。
- `sharedBounds` 的 `rememberSharedContentState` key 必须由稳定领域 id 派生，例如 `server-card-${server.id.value}`，不能使用列表位置。
- 当目标布局会重新测量卡片内容时使用 `SharedTransitionScope.ResizeMode.RemeasureToBounds`，并通过 `BoundsTransform` 插值起止边界；卡片内部内容必须继续受卡片边界约束。
- 同一卡片内的 Leading/Background 等局部呈现可继续使用局部 `AnimatedVisibility`，不要用第二个整页过渡掩盖布局变形。

## 服务器四种呈现的来源与覆盖

2026-10-03 在 `ba50f87f` 关联四文件的服务器卡片过渡任务与[卡片报告](../../fix-reports/server-management-and-cross-server-episode-recommendation.md)，核对生产ServerManagementScreen与ServerListCountsAlignmentDesktopTest指定段落。四组合为List/Grid × Leading/Background；任务只要求每次改变一个维度，不额外要求对角同时切换的专用动画。

- 当前List/Grid各持真实Lazy state和拖拽state，用server.id作为共享边界身份、RemeasureToBounds插值，不整页fade。Leading以展开/收缩加fade，Background以局部fade；局部两层中间共存不能代替卡片几何插值。
- 旧报告240/176dp被后续220/160dp Grid替代，List当前96dp；标签预览后来使用可用高度，不能因过渡任务要求“保持尺寸”恢复早期卡片尺寸。视觉参数来源与当前卡片细则见[UI通用约束](common.md)。
- 当前四态测试枚举八个单维方向，先检查离场/入场节点共存、结束只剩目标，再检查目标内容未越布局边界。几何测试另用三台服务器的第二项，在600×480dp/Leading和160ms中间帧断言left/top/width/height严格在起止间；不是所有卡片/窗口/字体的逐帧覆盖。
- 两类过渡各保存一个指定中间帧PNG并查非单色，不是每方向截图、golden对比或全平台观感验收；卡片点击、滚动、拖拽与持久化仍需各自行为证据。本批未重跑这些用例或查看私人旧截图。

下列Tests Required是后续修改的验证要求，不是本迁移已运行清单。

## Tests Required

- 使用真实生产页面和至少三条稳定 id 的数据，选择非首项卡片覆盖 List→Grid 与 Grid→List 双向切换。
- 关闭自动时钟并采集中间帧，断言同一卡片的 `left`、`top`、`width`、`height` 严格位于真实起止值之间；最终帧只保留目标布局节点。
- 断言目标卡片内容边界没有越出目标布局容器，并持久化至少一张非单色生产截图供人工查看。
- 保留既有拖拽、点击、滚动和固定卡片高度测试；不以测试专用简化布局代替生产组合。

## Wrong vs Correct

### Wrong

```kotlin
AnimatedContent(targetState = displayMode) {
    // 默认 fade-through 只表达页面替换，隐藏同一批卡片的真实移动。
    ServerListOrGrid(displayMode = it)
}
```

### Correct

```kotlin
SharedTransitionLayout {
    AnimatedContent(
        targetState = displayMode,
        transitionSpec = { EnterTransition.None togetherWith ExitTransition.None },
    ) { mode ->
        ServerCard(
            modifier = with(this@SharedTransitionLayout) {
                Modifier.sharedBounds(
                    sharedContentState = rememberSharedContentState("server-card-$serverId"),
                    animatedVisibilityScope = this@AnimatedContent,
                    resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
                )
            },
        )
    }
}
```

`sharedBounds` 示例中的 `serverId` 必须是稳定领域身份；实际页面仍需让每个 List/Grid 分支使用自己的真实 Lazy state。
