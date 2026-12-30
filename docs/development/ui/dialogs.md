# Dialog Guidelines

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["ui/dialogs"],"sources":["docs/adr/0046-server-card-custom-tags.md","docs/fix-reports/server-management-and-cross-server-episode-recommendation.md","docs/fix-reports/stage-8-server-dialog-connection-lines.md","docs/fix-reports/danmaku-blocklist-overlay-panel-ui.md","docs/fix-reports/danmaku-panel-ui-reset.md"]} -->

来源：旧 `.trellis/spec/frontend/dialog-guidelines.md`，SHA-256 `19c651926f189e627a467f4859e082f1ffe2afeb6a465a3b4ae9f54a7b1ad2a1`；原件保留只读，逐文件映射见迁移工作记录。本页只保留弹窗通用契约；原 §8 当前跨区契约并入拖拽规范，§8H 保留为原件历史，不双写。

## 1. Scope / Trigger

- 适用于 `YanamixDialog`、居中多选弹窗、设置管理弹窗及其内部列表/设置项。
- 适用于媒体库分类管理等包含子列表拖拽/排序手势的居中管理弹窗；标准对话框没有底部 Sheet 的下拉关闭手势，子列表可继续自行处理拖拽。
- 当对话框内容使用 `YanamixListItem`、`YanamixSettingsRow`、`YanamixSwitchRow`、`YanamixCheckboxRow` 或 `YanamixSelectionRow` 时触发本规范。
- 原因：这些行组件页面默认色为 `MaterialTheme.colorScheme.surface`；直接嵌入默认使用 `surfaceContainerHigh` 的 Material 3 `AlertDialog`，会在浅色形成纯白卡片块、深色形成纯黑卡片块。

## 2. Signatures

共享行组件公开以下向后兼容参数：

```kotlin
containerColor: Color = MaterialTheme.colorScheme.surface
contentColor: Color = MaterialTheme.colorScheme.onSurface
contentPadding: PaddingValues = PaddingValues(horizontal = spacingL, vertical = spacingM)
```

`contentPadding` 适用于 `YanamixListItem`、`YanamixSettingsRow`、`YanamixSwitchRow` 的完整转发链；
新增该参数时默认值必须等于原行组件的既有 padding，调用方不传参时测量和视觉不得变化。

`YanamixDialog` 的标题操作使用：

```kotlin
titleContent: (@Composable () -> Unit)? = null
```

标题行复用：

```kotlin
YanamixDialogTitle(
    title: String,
    actionContentDescription: String? = null,
    onAction: (() -> Unit)? = null,
    actionIcon: (@Composable () -> Unit)? = null,
)
```

`YanamixToggleTag` 的交互层级保持：

```kotlin
Surface {
    Row(Modifier.toggleable(...)) {
        TagContent()
        IconButton(onClick = onDelete)
    }
}
```

## 3. Contracts

- 普通页面、底部 Sheet、服务器管理和播放器 overlay：不传 `containerColor` 时保持既有 `surface` 默认值。
- 共享列表/设置/Switch 行不传 `contentPadding` 时继续使用 `horizontal = spacingL, vertical = spacingM`；新增参数不得改变既有调用方的行高。
- 标准居中弹窗内部行：显式传入 `MaterialTheme.colorScheme.surfaceContainerHigh`，与 `AlertDialog` 容器融合。
- 弹窗内需要提高条目密度的纯 Switch 列表，可在调用侧显式传 `PaddingValues(horizontal = spacingL)` 移除设置页默认垂直 padding；Switch 自身仍须保留 Material 48.dp 最小触控高度，Lazy 列表不得再叠加 item spacing。
- `contentColor` 默认保持 `onSurface`；除非有明确视觉需求，不因容器融合而降低文本对比度。
- 标题行添加等操作使用 `YanamixDialogTitle`；关闭/确认操作使用底部 `YanamixDialogActions`。
- 需要底部操作区贴合容器底边的标准 `YanamixDialog` 不得仅为保持旧面板高度而对整个 AlertDialog 添加 `heightIn(min = ...)`。Material 3 AlertDialog 不保证把该约束产生的空闲高度分配给 text 区；稀疏内容时空闲高度可能落在 actions 之后，使按钮悬在底部上方。没有明确最小高度需求时保持 wrap-content；确有内容区最小高度需求时只约束内容区并验证 actions bounds。
- 不得仅因弹窗内容含拖拽/排序手势就改用独立 `YanamixCenteredPanel` 风格；先判断冲突来源。若冲突仅来自底部 Sheet 的父级关闭手势，迁移到 `YanamixDialog` 即可消除父级手势竞争，同时保留子列表实现。
- 不以硬编码白色、黑色或按主题手写分支实现颜色适配。
- 可启停且可删除的标签：启停 `toggleable` 状态层放在完整标签容器上，覆盖删除按钮背后的区域；删除按钮作为嵌套子交互目标，点击删除不得触发父级启停。
- 可删除的用户标签必须先为 trailing 删除按钮保留固定操作槽；标签文本使用剩余宽度参与者（例如 `weight(1f, fill = false)`）自然换行。不得用 `maxLines`、ellipsis、字符截断或长度上限隐藏领域值来换取删除按钮可见。

### 迁移到标准容器不改变调用方事务

2026-10-03 在 `0201637e` 关联统一视觉与服务器弹窗任务全文机械整理，主代理核对关键 implement、YanamixForm/Rows/ToggleTag 及生产四布局测试。旧“有拖拽必须保留 CenteredPanel”的局部方案已撤回；共享组件仍存在且其旧 KDoc 保留，不以定义或 Sheet/Panel 函数名推定当前页面使用旧容器，也不为文档迁移删除其他用途。

- YanamixDialog 只包装 AlertDialog 的标题、text、confirm/dismiss 插槽和 onDismissRequest；YanamixDialogActions 只排按钮并转发回调。它们不自动持久化、提交/回滚草稿或等待业务完成。媒体库页分类关闭时应用、服务器管理分类即时写入、标签编辑、聚合开关及 TypeOrder显式Save各按调用方状态机，不因统一容器而改变。
- 服务器管理Route把分类勾选/排序直接交给setCategoryVisible/reorderCategories；Holder先改缓存与Ready展示，再异步调用categoryPreferenceRepo.set，关闭仅清缓存。当前persistCategoryPreference未消费set返回结果，不具备由此方法可确认的失败回滚；旧Holder/容器测试不能证明该路径已显式反馈错误。本批仅登记，不把媒体库页的deferred apply或其他mutation回滚补到这里。
- 容器色与 contentPadding 逐层透传 SwitchRow → SettingsRow → ListItem；原页面默认值保持，紧凑行只由弹窗调用侧覆盖。当前聚合六行布局用例在指定主题/视口断言首行48dp及下一行0dp间距，没有点击整行/Switch验证回调，也不证明所有长名称、字体缩放下都固定48dp。Material触控最小值与内容实际测量分开。
- 标签删除槽、长文字剩余宽度、底部关闭区域及 wrap-content 是独立问题。旧实测先称浅/深三弹窗正确，随后仍发现72dp行、关闭文字、长标签删除与单行底边62dp返修；保留各轮，不用初次截图关闭后续反证。
- 当前四个 ServerManagementDialogLayoutDesktopTest 直接渲染生产组合：滚动前后关闭 bounds 相等、稀疏内容左右/底部 inset相等、长标签删除节点显示及紧凑行测量。截图实际写PNG并查非单色；不做 golden 对比、所有文本可读性或真实存储操作断言。旧 implement记人工查看与浅/深运行是当时证据，本批未重新打开截图或运行应用。

动作可达性和布局要求继续有效；回调数量、关闭时提交/跳过、保存失败和真实手势须有相应状态/交互用例，不拿纯容器测试代替。范围与返修原文见[迁移映射（归档索引）](../../history/archive.md#source-64b57de1f3cdec771aa834ea7a4a8de35bae802b)的 `drag-dialog-sidebar-v1`。

## 服务器标签编辑与连接表单的独立边界

2026-10-03 在 `ba50f87f` 关联标签六任务材料、[卡片报告](../../fix-reports/server-management-and-cross-server-episode-recommendation.md)全文、[连接表单报告](../../fix-reports/stage-8-server-dialog-connection-lines.md)全文及ADR-0046相关条款，定向核对当前标签Holder、Repository、编辑器/字段与断言。

- 用户标签是ServerProfile有序String列表，Repository原样保存、不截断/排序/去重；旧JSON缺字段为空。UI提交trim首尾、保留内部空格，空白不提交，完全重复定位已有标签并pulse；系统标签只展示，编辑器按系统→用户→输入排序，仅用户列表持久化。旧输入首项、用户在前、卡片与编辑器共用紧凑规格已被后续替代；当前labelMedium/12×8dp和32dp删除按钮只属于编辑器。
- 新增/删除即时提交完整列表，Holder乐观改卡片与editor，保存中拒绝同editor重入；正常失败恢复捕获的lastPersistedTags，仍开同server编辑器则在内显示，已关闭则落页面。关闭不取消已发保存，不是关闭时提交；草稿仅在提交失败且当前draft为空时回填，不能承诺覆盖用户后来新草稿。当前完成回调只按serverId匹配editor，未带独立编辑会话token；四Holder测试覆盖开关、成功、失败、保存中关闭/拒重入，不证明关后重开同server或外部刷新所有交错。
- 标签排序父层长按只接受当前用户bounds；开始时冻结全用户槽位，按绝对槽位索引重排，取消恢复起始列表。当前名为ReorderableTagFlowRow的函数实际使用自定义Layout计算换行与目标位置，非普通FlowRow/Lookahead animateBounds实现；非拖项使用独立180ms placement，拖项为占位+overlay。结束仅记录变更，归位动画finishedListener才发一次onReorder，不表示存储已成功，也不由函数名保证全部取消/中断路径都提交。冻结槽位只适用此同区可变宽标签场景，不能推广为TypeOrder跨区排序规则。
- v1.172“自身动画叠加是持续抖动根因”被v1.173相同症状和绝对槽位反转反馈环更正。纯函数连续两帧相同指针不反转与真实长按、换行窗口变化、归位中关闭是不同证据；旧computer-use未触发真实长按的限制保留。本批不运行或冒称人工完成。
- 连接表单必填错误只在失焦后或提交时显示；supporting text恒定留行，内容/带权重行fillMaxWidth，字段以lockGrownHeight记录本次挂载历史最大高度、只增不减，字体需要时仍可增大。它是字段局部测量策略，不能恢复整个AlertDialog最小高度；长消息、增删线路、窗口/字体变化仍可改变整体尺寸。旧关闭BringIntoView方案已撤回，不因聚焦问题禁用默认自动滚动，也不沿原“唯一Dialog调用方”概括今天全部页面。
- HTTP/HTTPS协议识别提供80/443，用户非默认端口保留；当前defaultPortForAddressChange对空白或现值80/443可按协议改写，并未记录“手动填写默认端口”的意图。不能声称所有手工端口都永远不变。线路校验/保存与手动切换、自动故障重试分开；报告中的备选线路未被媒体/图片/播放自动使用只作历史交付范围，本批未整体重验认证与运行请求，身份和认证细则见[服务器认证](../../architecture/server-authentication.md)。

卡片+N/两行/尺寸演变见[UI通用约束](common.md)。旧shownItemCount未初始化、删除新旧列表竞态、布局返修和后续有限Desktop目视各保留时点；编译成功不能证明所有聚焦/长按/DPAD/Android键盘与真实持久化通过。

## 弹幕资源Dialog与视频内Popup

2026-10-03在`e99166c0`关联设置快捷修复任务及[旧屏蔽管理报告](../../fix-reports/danmaku-blocklist-overlay-panel-ui.md)、[面板报告](../../fix-reports/danmaku-panel-ui-reset.md)，定向核D5 Screen、D6 Panel和PlayerOverlayDropdownMenu。标准页面管理与视频内独立overlay有不同宿主，不从Panel函数名推定当前容器，或把全部Popup换成平台Dialog。

- D5源/字体管理现用YanamixDialog、标题添加动作和底部关闭，源以itemsIndexed回调当前位置，内置源删除禁用；字体默认/用户条目可选，用户项可删除。过滤标签直接在页面，新增表单为独立Dialog。D6直接标签卡，新增规则和手动选集仍是focusable Popup，用overlay视口定位并保活到退场。旧BlocklistManageDialog、summary row、内联添加不关弹窗已被后续替代，旧300dp管理列表上限不迁为新通用规则。
- D6复位仍取DanmakuConfig默认值，值相等禁用，时间轴沿既有±10s/500ms步进。当前动画项为标题加七张卡，共八项；StaggeredPanelItem从第一帧占完整布局高度，只通过graphicsLayer平移/alpha，进入spring、退出160ms tween并反向55ms错峰。宿主透明分支当前760ms保活，与旧五卡/700ms不同；旧注释“标题+五卡六项”也不是当前枚举。参数只控制既有视觉，不是请求超时或本批新增等待限制。
- 透明菜单内容由宿主提供单个滚动Column，D6不再嵌套另一纵向滚动；普通菜单默认非透明、关闭直接卸载，不因共用helper获得弹幕卡片动画。showManualDialog/showFilterAddDialog仅合成cardsExpandTarget；绘制透明/移出不证明所有键盘/TV输入、快速点击或两Popup互斥已验。
- 新增规则按trim后非空、pattern不重复和合法正则放行；D5点击确认后才以submitted显示校验错误，D6实时显示非法/重复提示并禁用无效确认。合法确认发回调后关闭，不等待Repository成功。标签启停和删除遵守本页父toggleable/独立子删除约束；复位/确认/关闭是UI动作，不能用两Holder fake例推定真实overlay点击、保存失败回滚、退出保活或全平台焦点验收。

持久化、过滤/时钟与字体职责只维护在[弹幕契约](../../architecture/danmaku.md)。这些历史修订不授权恢复旧Popup、改默认菜单或调整用户已有文案。

## 播放器overlay的视口与菜单来源

2026-10-03在`aa0b4678`核[预扩画布报告](../../fix-reports/overlay-resize-windows.md)、[页面区域报告](../../fix-reports/stage-8-player-inline-page-region.md)与局部[MediaMP Popup决定](../../mediamp-mpv/adr-0001-overlay-popup-window-origin.md)涉及条款；仅补播放器特有宿主差异，不改应用标准Dialog默认值。

- 预扩HWND/scene尺寸不是菜单实际可见viewport。经典mpv独立overlay的局部原点与嵌入MediaMP主窗的非零positionInWindow不同；anchored菜单的anchor已在window坐标，应在origin→origin+viewport内夹紧，不重复加origin。未测得正尺寸时whole-window/零origin是原既有行为，不是此批新增静默后备。当前原点/高度定位细节沿现有共用UI，不因后端不同复制业务字段或轨道列表。
- 原固定向上offset和Material私有定位器已被真实viewport Popup方案替代；菜单容器限可见高度、内部滚动，不删轨道数据。坐标纯函数/夹紧断言不证明真实Win32 region、键盘/TV焦点、所有长菜单或DPI输入；native层top/bottom静态命中默认80/200px也不能由实际Compose控件布局自动推定完全匹配。
- step1–5完成修复报告只记录当时接线/编译和兼容冒烟待验，owner找不到时的inline controls不是透明overlay成功。经典路径与ComposeCanvas同窗叠层分开；当前退出snapshot、首帧与控件状态归[播放契约](../../architecture/playback.md)，不把普通布局测试当owned窗口/重绘成功。

旧自动隐藏3s/300ms、预扩2560×1440后备与现存16ms结束采样各有原触发/来源，不能混成网络超时或恢复已撤回的键隐藏策略。未打开窗口、菜单、旧截图或新建参数。

2026-10-03后续审定（`49ed7ce5`）：[Popup/轮盘报告](../../mediamp-mpv/fix-report-overlay-popup-and-speed-wheel.md)已全文纳入材料范围。overlay根positionInWindow通过局部composition local下发，全视口drawer从该原点开始，anchored菜单仍按window anchor在offset viewport内夹紧；正viewport未测量时沿用whole-window/零origin。非零原点的水平/垂直几何断言只证明所构造的坐标计算，不证明生产路线全部Popup都得到local、DPI/区域裁剪与视觉位置。轮盘LazyColumn为过渡保留TopStart，高亮单独Center，不将这条局部修复推广成所有Popup容器的对齐规则；两后端真实选集/弹幕面板和轮盘中心仍按报告待验。

## 4. Validation & Error Matrix

| 条件 | 预期 |
|---|---|
| 浅色 `YanamixDialog` 内行使用默认 `surface` | 失败：出现比弹窗更白的块状卡片 |
| 深色 `YanamixDialog` 内行使用默认 `surface` | 失败：出现比弹窗更黑的块状卡片 |
| 居中弹窗内行使用 `surfaceContainerHigh` | 通过：行背景与弹窗融合，控件和点击反馈保留 |
| 媒体库分类列表在 `YanamixDialog` 内拖拽/上下移动 | 通过：外层无关闭拖拽手势，列表继续拥有排序手势与自动滚动 |
| 点击可启停标签主体 | 通过：状态层覆盖完整标签轮廓，包括删除叉号背后的容器区域 |
| 点击标签删除按钮 | 通过：只触发删除，不同时切换启停状态 |
| 弹窗紧凑 Switch 行显式移除垂直 padding | 通过：生产行高 48.dp，相邻行间距 0.dp，整行与 Switch 均可点击 |
| 普通页面未传 `contentPadding` | 通过：继续使用原水平/垂直 padding，行高与视觉不变 |
| 超长用户标签与固定删除按钮并排 | 通过：文本自然换行、删除按钮完整显示，标签值和删除语义保留完整原值 |
| 单行内容的 Dialog 对整体容器设置旧面板最小高度 | 失败：右侧操作边距为 24dp，但底部边距随未消费空闲高度增大 |
| 单行内容按标准 AlertDialog 自适应测量 | 通过：关闭按钮 trailing inset 与 bottom inset 相等，增加标签行前后都处于右下角 |
| 普通页面未传新参数 | 通过：现有页面卡片/设置行视觉不变 |
| 服务器管理或播放器 overlay 因共享默认值改变 | 失败：属于范围外回归 |

## 5. Good / Base / Bad Cases

- Good：弹幕源、字体、媒体库管理、语言、过滤器和多选弹窗使用标准 `YanamixDialog` 结构；内部行显式传 `surfaceContainerHigh` 或自身使用同层级容器色。
- Good：可删除标签的父 Row 承载启停状态层，内部 `IconButton` 保持独立删除语义。
- Good：紧凑弹窗调用侧覆盖 `contentPadding`，共享行默认值保持兼容；长标签文本占用剩余宽度，删除按钮使用固定 trailing 槽。
- Good：稀疏内容的标准弹窗按内容自适应，actions 由 Material 3 标准 padding 定位；如确需内容最小高度，只约束 text 内容并直接测试操作区边距。
- Base：页面设置项不传参数，继续使用 `surface`。
- Bad：在弹窗内硬编码 `Color.White` / `Color.Black`，全局修改行组件默认值来压缩单个弹窗，或用 ellipsis/字符上限掩盖长标签挤出删除按钮的问题。

## 6. Tests Required

- `:shared:ui:foundation:check`：共享签名编译与测试通过。
- 相关 feature `check`：所有命名参数调用通过。
- Desktop 与 Android 编译：确认 common API 在双目标可用。
- Desktop Run：至少在浅色与深色各打开一个列表弹窗和一个单选/开关弹窗。
- 含拖拽列表的管理弹窗需确认排序手柄、上下移动按钮、滚动区域和底部操作区均可见，且关闭回调时机不变。
- 标签需分别点击主体与删除按钮，断言完整轮廓高亮，且两种回调不会在一次点击中同时触发。
- 紧凑 Switch 列表需渲染生产 Composable，断言行高为 48.dp、相邻行间距为 0.dp；长标签需断言删除节点 `isDisplayed`，关闭按钮需在内容滚动前后保持同一 bounds。
- 稀疏内容弹窗需覆盖最小生产组合，读取 Dialog 容器和底部按钮 bounds，断言 `dialog.right - action.right == dialog.bottom - action.bottom`；不得只在内容足以填满旧最小高度时验证。
- 上述布局回归需持久化真实组合截图并检查非单色像素；人工查看截图中的文本、固定操作槽和底部操作区，不得只断言图片尺寸。
- 断言点：无纯白/纯黑块；文字、单选/复选、开关、删除和标题操作仍清晰可用；排除页面无 diff。

## 7. Wrong vs Correct

### Wrong

```kotlin
YanamixDialog(...) {
    // 默认 surface 在 surfaceContainerHigh 弹窗中形成强烈白/黑卡片块。
    YanamixSelectionRow(
        title = label,
        selected = selected,
        onClick = onClick,
    )
}
```

```kotlin
// Wrong: 页面默认垂直 padding 与 Lazy item spacing 叠加，长标签还会挤出删除按钮。
LazyColumn(verticalArrangement = Arrangement.spacedBy(spacingS)) {
    item { YanamixSwitchRow(...) }
}
Row {
    Text(longTag)
    IconButton(onClick = onDelete) { ... }
}

// Correct: 只在弹窗调用侧压缩行；文本参与剩余宽度分配，固定删除操作始终可见。
LazyColumn {
    item {
        YanamixSwitchRow(
            ...,
            contentPadding = PaddingValues(horizontal = spacingL),
        )
    }
}
Row {
    Text(longTag, Modifier.weight(1f, fill = false))
    IconButton(onClick = onDelete) { ... }
}
```

```kotlin
// Wrong: 旧面板高度直接约束整个 AlertDialog，空闲高度可能出现在 actions 下方。
YanamixDialog(
    modifier = Modifier.heightIn(min = 240.dp),
    confirmButton = { YanamixDialogActions(...) },
) { SparseContent() }

// Correct: 没有产品最小高度需求时由标准 Dialog 自适应内容。
YanamixDialog(
    confirmButton = { YanamixDialogActions(...) },
) { SparseContent() }
```


## 跨区排序

类型顺序的手势、槽位和归位契约统一见 [拖拽规范](drag-reorder.md)。原 8H 已明确 Superseded，不进入当前规则；原始演进留在只读来源。
