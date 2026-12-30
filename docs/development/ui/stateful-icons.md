# Stateful Icon Guidelines

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["ui/stateful-icons"],"sources":["docs/fix-reports/stage-8-icon-management-duplicate-icon-key.md","docs/adr/0026-stage-8-server-icon-management.md"]} -->

来源：旧 `.trellis/spec/frontend/stateful-icon-guidelines.md`，SHA-256 `b593f16cbec60207b29ce163e20655389c83a3b1b1380f48e367198db22ae784`；原件保留只读，逐文件映射见迁移工作记录。迁移仅整理已有约束，不代表重新执行了文中业务测试。

## 1. Scope / Trigger

- 当一个图标由业务状态驱动，且状态来源位于 feature、图标资源与控件位于 UI 模块时适用。
- 目标是让 feature 只投影稳定 UI 状态，让 UI 模块拥有具体 `ImageVector`，避免跨层传递图标资源或散落布尔分支。

## 2. Signatures

播放器弹幕按钮当前契约：

```kotlin
enum class PlayerDanmakuIconState {
    Disabled,
    EnabledUnmatched,
    EnabledMatched,
}

fun VideoPlayerUi(
    // ...
    danmakuIconState: PlayerDanmakuIconState = PlayerDanmakuIconState.EnabledUnmatched,
)

internal fun playerDanmakuIcon(state: PlayerDanmakuIconState): ImageVector
```

feature 层从已有状态投影：

```kotlin
internal fun resolvePlayerDanmakuIconState(
    enabled: Boolean,
    currentDanmakuCount: Int?,
): PlayerDanmakuIconState
```

## 3. Contracts

| Feature state | UI state | Icon |
|---|---|---|
| `enabled == false` | `Disabled` | `MingCuteIcons.DanmakuOffFill` |
| `enabled == true && currentDanmakuCount == null` | `EnabledUnmatched` | `MingCuteIcons.DanmakuFill` |
| `enabled == true && currentDanmakuCount != null` | `EnabledMatched` | `MingCuteIcons.DanmakuOnFill` |

- `currentDanmakuCount == 0` 表示匹配流程成功但结果为 0 条，仍属于 `EnabledMatched`。
- 媒体切换或清空时先清除旧匹配信息，避免新媒体继承上一媒体的 `EnabledMatched`。
- feature 不得引用具体 MingCute vector；video-player-ui 不得读取 repository、config 或匹配结果对象。

## 设置入口与图标包身份不是同一种状态

2026-10-03 在 `ba50f87f` 关联设置主页四任务材料、图标管理六材料与[duplicate-key报告](../../fix-reports/stage-8-icon-management-duplicate-icon-key.md)，核对SettingsScreen、图标key及选定状态投影。设置首页音轨用MusicNote、弹幕用共享DanmakuLine，播放器仍按上表三态；无controller时调用方投影Disabled。媒体变化先updateMatchInfo(null,null)清旧匹配，0条与null仍不同；本批不整体审定弹幕编排或播放链。

- 旧任务九入口是当时范围；当前SettingsHomeEntry有13种，PlayerBackend仅在提供回调的平台显示。入口图标统一24dp、tint和间距，装饰图标contentDescription为null，交互由行承载；滚动及测试边界见[UI通用约束](common.md)。不能按旧九项删后续入口。
- MingCute共享向量旁已记录固定revision `490ddfc916056b847d1b3b011de1a8efb7670adf`与Apache-2.0来源。此次只核代码声明，不重新下载官方SVG、比对全部path或关闭TV辨识验收。
- 图标包normalized source URL、pack id、服务器自定义图标引用和LazyGrid key各有语义。[图标ADR](../../adr/0026-stage-8-server-icon-management.md)后续Decision已扩展同包重复项：当前UI key为packId/name/remoteUrl/index，index来自当前visibleIcons列表；不同包同名和同包完全重复两例只断言所构造key集合唯一。报告首版三字段不能覆盖当前四字段，也不能由index唯一证明筛选/排序间同条目拥有永久稳定UI身份。
- index只用于网格节点，不写进元数据/服务器图标记录。包更新原地replaceRecord保序，新包追加；reorder按传入ID选现存记录，未列出的保原序追加并返回成功快照，Holder不以整页load覆盖。当前cacheIcons/reorder共享实例mutex，但不能推广成全部导入、更新、删除或多实例写入原子性；本批未审全图标存储事务。
- Holder reorder回调使用调用前捕获的Content快照，strip仅在packs effect且未拖动时接收外部列表；不由“保序/不load”保证异步选择、导入、取消全部交错均保留最新状态。旧R5手绘Emby已改为foundation内置ImageVector，custom优先、仅Emby有default，内置图不写用户缓存；当前ServerLogo标注Simple Icons来源但无固定revision/许可证定位，不能把MingCute的来源声明借给它或称所有外部矢量已审。自定义本地Logo沿既有Full解码/publicContentKey，不推广到普通媒体下载原图。
- R3/R4当前网格名称显式onSurface；包tab选中或hover才用上圆角/不透明surfaceContainerHigh与4dp阴影，拖拽8dp，未选且未hover透明。条带为阴影保留既有8dp余量，选中指示条按切换方向缩放，升高与shape同步不插值。代码注释的偏侧光照/像素数是历史观察，本批未重新测量或断言任意窗口阴影；这些局部样式不改变包选择/更新/持久化，也不恢复旧整条surface底。

R6旧WrapContent Panel方案已由后续标准Dialog迁移替代，见[弹窗规范](dialogs.md)；保留定义不授权改回旧容器。图标导入/删除、当前本地文件缓存与设置图标三态不借duplicate-key修复互相证明业务完成。

## 4. Validation & Error Matrix

| Condition | Required result |
|---|---|
| 关闭且残留非空计数 | `Disabled`；关闭状态优先 |
| 开启且计数为 `null` | `EnabledUnmatched` |
| 开启且计数为 `0` | `EnabledMatched` |
| 开启且计数大于 `0` | `EnabledMatched` |
| 新媒体匹配尚未完成 | 旧匹配先清空，显示 `EnabledUnmatched` |

该投影为纯 UI 状态，不新增错误吞并、回退或默认成功路径。

## 5. Good / Base / Bad Cases

- Good：关闭弹幕后，即使上一媒体已匹配，按钮立即使用 off 图标。
- Base：开启但尚未匹配时使用无状态标记的普通实心图标。
- Good：匹配成功后使用 on 图标；0 条结果仍视为完成匹配。
- Bad：用面板是否展开、弹幕列表是否瞬时为空或旧媒体的计数推断状态。

## 6. Tests Required

- feature 单元测试覆盖关闭优先、开启未匹配、开启匹配 0 条与正数。
- UI 单元测试穷举每个 enum 分支并断言对应共享 `ImageVector` 对象。
- Android/Desktop 编译必须共同通过，保证 expect/actual 和独立 Desktop overlay 参数链未漏传。
- 第三方 SVG path 需与固定官方 revision 比对，并人工检查各状态标记可辨识。

## 7. Wrong vs Correct

Wrong：feature 直接选择图标，导致资源归属泄漏并在不同平台复制分支。

```kotlin
val icon = if (config.enabled) MingCuteIcons.DanmakuOnFill else MingCuteIcons.DanmakuOffFill
VideoPlayerUi(danmakuIcon = icon)
```

Correct：feature 投影 enum，UI 穷举 enum 到共享向量。

```kotlin
val state = resolvePlayerDanmakuIconState(config.enabled, currentDanmakuCount)
VideoPlayerUi(danmakuIconState = state)

internal fun playerDanmakuIcon(state: PlayerDanmakuIconState) = when (state) {
    PlayerDanmakuIconState.Disabled -> MingCuteIcons.DanmakuOffFill
    PlayerDanmakuIconState.EnabledUnmatched -> MingCuteIcons.DanmakuFill
    PlayerDanmakuIconState.EnabledMatched -> MingCuteIcons.DanmakuOnFill
}
```
