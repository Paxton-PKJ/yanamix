# Stage 8 Fix Report: Server Card Drag Reorder Stability

## Background

用户反馈服务器管理页面中的卡片拖拽不顺手：

- 拖拽时其他卡片会反复抖动。
- 需要较大的偏移才能使其他卡片位移。

排查后定位到服务器管理页拖拽重排判定存在两个问题：

- 重排目标使用拖拽过程中其他卡片当前的 `bounds`，而其他卡片正在执行 `animateItem()`，bounds 会随动画变化，可能导致预览顺序被反复判定回旧位置。
- 旧判定要求拖拽卡片中心跨过目标卡片中心才换位；相邻卡片之间需要拖过半个卡片加间距，触发偏晚。

## Fix

- 拖拽开始时记录当前可见卡片槽位快照。
- 拖拽过程中基于稳定槽位快照选择当前拖拽中心最近的槽位：
  - 列表模式按纵向距离。
  - 网格模式按二维距离。
- 每次拖拽更新都从拖拽开始时的原始服务器顺序重新生成预览顺序，避免增量移动与动画 bounds 相互影响。
- 新增 `ServerManagementDragReorderTest.listDragMovesToNextSlotAfterCrossingSlotMidpoint`，覆盖拖拽越过相邻槽位中点即可换位。

## Verification

Windows Gradle 命令：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
.\gradlew.bat :shared:feature:server-management:allTests --rerun-tasks
```

结果：

- 修复前：新增测试失败，证明旧算法在越过相邻槽位中点后仍不换位。
- 修复后：`BUILD SUCCESSFUL`。

## Risk

- 本次只改变拖拽过程中的本地预览重排算法，不改变拖拽结束只提交一次最终顺序。
- 不改变 `ServerRepository.reorderServers(serverIds)` 持久化契约、服务器 profile 字段、图标包语义或导航契约。
- 本次未新增超时、长度上限、条数上限、重试上限、截断、降级或回退逻辑。
