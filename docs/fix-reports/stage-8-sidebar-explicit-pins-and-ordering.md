# Stage 8 Fix Report: Sidebar Explicit Pins And Ordering

## Background

侧边栏服务器原先由 `usageCount` / `lastUsedAt` 算法自动选择并排列，成员会随登录或激活行为变化，用户无法固定自己的快速切换布局。本次将侧边栏服务器改为每台服务器显式钉选，并让已钉列表由用户手动排序；同时明确取消钉选、退出登录和删除服务器是三种互不等价的操作。

## Changes

- 在服务器管理的现有服务器编辑弹窗中加入“钉在侧边栏”开关；新增服务器弹窗不显示该开关。新钉选或重新钉选追加到列表末尾，新版运行时不限制钉选数量。
- `ServerRepository` 与真实数据层改为持久化有序钉选 ID 列表，支持单台 pin / unpin 和完整成员重排；重排提交必须恰好覆盖当前钉选成员。
- 侧边栏改为只读取显式钉选列表，不再使用频率算法。已钉服务器可长按拖拽排序；长按未移动松手进入显示叉的排序态，排序态仍可拖拽，也支持叉移除以及无障碍“上移／下移／从侧边栏移除”。
- 进入其他导航操作、轻点操作、展开／收起、遮罩或布局形态切换时退出排序态；Esc／系统返回只退出排序态；滚轮、触控板和触摸滚动不退出。排序持久化失败时恢复确认快照并显示真实错误。
- 已钉但未登录的服务器继续显示；点击后进入服务器管理并自动打开目标服务器登录弹窗。当前服务器退出登录时保留当前身份和导航栈，服务器绑定页面淡出旧内容并显示重新登录状态。
- 取消当前服务器钉选不改变当前服务器、不清导航栈、不关闭播放器，也不提示切换服务器。只有删除当前服务器才清当前身份、服务器相关导航栈和播放器，且不自动选择下一台服务器；删除任何服务器记录都会同步移除其钉选。
- `servers()`、`server()`、`activeServer()`、`currentUser()` 返回一致的 `pinnedToSidebar` 状态，避免同一服务器在管理页、当前身份和侧边栏呈现不同 pin 值。
- 新增用户可见文本均通过 `AppLanguageSettings.lockedDisplayLanguage` / `AppDisplayLanguage` 提供中英文分支；logout 本地会话清理失败在 feature 层本地化操作标题和本次新增的回滚诊断标签，保留底层异常类型与详情，data 层不依赖 UI 语言。

## Mutation Ordering And Storage Consistency

- App Shell 通过 `SidebarServerMutationQueue` 串行执行取消钉选与排序持久化，保证提交顺序与用户操作顺序一致。若某项失败，失败回调恢复该批次开始前的确认快照，并丢弃队列中依赖失败乐观状态的后续命令，避免继续向仓库提交无效成员集合。
- 真实仓库复用同一个 `sidebarStorageMutex` 串行 pin、侧边栏排序、旧数据迁移、激活服务器、服务器管理顺序、图标、参与聚合标记、登录／退出本地提交以及删除本地事务。这样每次读—改—写都基于锁内最新记录，不会用过期 `records` 覆盖并发删除。
- 删除服务器在锁内一次性处理 active key、显式 pin 列表、服务器记录和 token；任一步本地写失败都会尝试恢复此前状态并显式返回原错误及可选回滚错误。旧安装缺少 active key 时，会按兼容语义把列表第一台视为隐式当前服务器；删除它会写入显式“无当前服务器”，不得自动选择下一台。
- 删除成功后才释放存储锁并调用远端 logout。网络等待不会阻塞侧边栏读取、取消钉选或排序；远端 logout 失败不撤销已完成的本地删除，沿用删除操作“本地记录为权威”的既有语义。
- 普通 logout 的远端请求也位于锁外；网络返回后重新读取最新记录和 token。若期间服务器已删除，或已通过重新登录获得不同 session/token，则不写回旧快照，避免复活已删除服务器或覆盖新认证。
- App Shell 的外部 mutation 失败刷新统一调用 `ServerManagementStateHolder.refreshAfterExternalChange()`，使管理页使用同一刷新入口读取仓库确认状态。

## Required Rollback Logic

本次新增一项仅在 **logout 本地提交失败**时触发的回滚，不属于静默降级：

- **触发条件**：远端 logout 已成功（或服务端明确返回 `InvalidSession` 可视为会话已失效），随后清除本地 token 或写入 `session = null` 的服务器记录时，任一存储写抛错。
- **目的**：token 与服务器记录中的 session 共同表示同一份本地登录状态；必须一起提交，否则会留下“记录仍显示已登录但 token 已丢失”的半提交状态。
- **行为**：在同一 `sidebarStorageMutex` 临界区内尝试恢复操作前 token 与服务器记录，再返回 `DomainError.ExternalFailure`；若回滚自身失败，也把回滚原因附在错误 cause 中，不伪造成功、不吞异常。
- **影响范围**：只进入本地存储失败路径，不改变正常 logout 成功路径，不新增超时、重试、截断、上限或自动降级。
- **测试方式**：`logoutServerRecordWriteFailureRestoresTokenAndSession` 注入服务器记录写失败，验证操作返回真实错误，且原 token 与已登录 session 均恢复。
- **风险**：底层存储若连回滚写也失败，本地状态仍可能不一致；该情况会通过返回错误中的 `rollback:` 详情显式暴露。服务器管理页按 `AppDisplayLanguage` 本地化本次新增的操作标题及固定回滚标签，但保留异常类型和异常 message 作为排查证据。

## Limit Rationale

本次保留一项**仅用于一次性兼容迁移的 6 台上限**，依据是旧版本侧边栏实际最多显示 6 台服务器，迁移需要复刻升级前用户可见的列表，而不是重新扩大旧状态。

- **触发条件**：`emby.sidebarPinnedServers` key 缺失，表示该安装尚未执行旧频率数据迁移。
- **迁移行为**：仅从存在本地 session 的服务器中，先按 `usageCount` 倒序，再按 `lastUsedAt` 倒序，取前 6 台并将其 ID 顺序写入新的显式钉选列表。
- **目的**：把旧版算法在升级时刻实际可见的服务器及顺序转换为新版显式钉选状态，避免升级后侧边栏成员无故扩大或丢失。
- **影响范围**：只影响首次迁移；新版运行时没有 6 台上限，用户之后可钉选任意数量的已有服务器并手动排序。
- **状态区分**：key 缺失表示尚未迁移；key 已存在且保存空列表表示用户明确不钉选任何服务器，后续不得再次运行旧算法迁移。
- **完成语义**：写入显式钉选列表后清除服务器记录中的 `usageCount` / `lastUsedAt`。迁移读写失败显式返回真实错误，不回退旧算法，也不伪装迁移完成。
- **测试方式**：`sidebarServersMigratesLegacyVisibleSixOnceAndClearsUsageFields` 验证仅迁移有本地 session 的旧版前 6 台、相同频率按最近使用时间排序、清除旧统计字段，以及显式空列表不会再次迁移。

## Red-Green Evidence

- `deleteServerReleasesStorageMutexBeforeRemoteLogout`：修复前远端 logout 在 Mutex 内等待，测试失败（`BUILD FAILED in 35s`）；将本地删除与远端通知分段后通过（`BUILD SUCCESSFUL in 25s`，36 tasks）。
- `pendingLogoutDoesNotRestoreConcurrentlyDeletedServer`：修复前待完成 logout 会用旧记录复活已删除服务器，测试失败（`BUILD FAILED in 35s`）；网络返回后按最新 session/token 条件提交后通过（`BUILD SUCCESSFUL in 27s`，36 tasks）。
- 新增存储串行化／事务测试在修复前 25 项中有 5 项失败（`BUILD FAILED in 30s`）：
  - `activateServerSerializesWithConcurrentDelete`
  - `reorderServersSerializesWithConcurrentDelete`
  - `updateServerCustomIconSerializesWithConcurrentDelete`
  - `updateServerAggregationSettingSerializesWithConcurrentDelete`
  - `logoutServerRecordWriteFailureRestoresTokenAndSession`
- 四个管理写入口接入现有 Mutex、logout 加入显式本地回滚后，同一 `RealServerRepositoryTest` 通过（`BUILD SUCCESSFUL in 23s`，36 tasks）。
- 其他关键数据测试：
  - `sidebarMutationsSerializeUnpinBeforeFollowingReorder` 覆盖 unpin 未完成时后续 reorder 等待并基于最新成员提交。
  - `serverLookupsExposeTheSamePinnedStateAsServers` 覆盖 `server/activeServer/currentUser` pin 一致性。
  - `deleteCurrentServerActiveWriteFailureRestoresServerPinsAndToken` 与 `deleteCurrentServerRecordWriteFailureRollsBackActivePinsAndToken` 覆盖删除本地事务回滚。
  - `deleteImplicitCurrentServerDoesNotActivateTheNextServer` 覆盖缺失 active key 的旧安装删除隐式当前服务器后不自动切服。
- `SidebarServerMutationQueueTest` 覆盖按提交顺序执行，以及失败后丢弃依赖失败乐观状态的已排队命令。
- `logoutCallbackRunsOnlyAfterSuccess` 增加本地会话清理失败的 i18n 断言：修复前英文 data 层操作标题会直接进入简中 UI，单项测试失败（`BUILD FAILED in 36s`）；feature 层按 `AppDisplayLanguage` 本地化标题和固定回滚标签后通过（最终单项 `BUILD SUCCESSFUL in 28s`，51 tasks），同时断言主异常、令牌回滚异常和服务器记录回滚异常均未丢失。

## Final Verification

所有 Gradle 命令均使用 Windows JBR 与 `gradlew.bat`。

- 定向联合回归：
  ```powershell
  .\gradlew.bat :shared:data:desktopTest --tests 'me.paxton.yanamix.data.server.RealServerRepositoryTest' :shared:app-shell:desktopTest --tests 'me.paxton.yanamix.appshell.SidebarServerMutationQueueTest' --rerun-tasks
  ```
  结果：`BUILD SUCCESSFUL in 46s`，164 个 actionable tasks 全部执行。
- 四模块 Desktop 完整回归：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:desktopTest :shared:app-shell:desktopTest :shared:feature:server-management:desktopTest :shared:data:desktopTest --rerun-tasks
  ```
  结果：最终复跑 `BUILD SUCCESSFUL in 53s`，174 个 actionable tasks 全部执行。
- Android Mobile 与 Desktop 应用编译：
  ```powershell
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:desktop:compileKotlin --rerun-tasks
  ```
  结果：最终复跑 `BUILD SUCCESSFUL in 1m 12s`，270 个 actionable tasks 全部执行。
- 构建仅出现项目既有警告（expect/actual Beta、旧 IOException typealias、播放器 probe 冗余转换、`TabRow` deprecated 等），没有本功能编译错误。

## Risk And Manual Verification

- 若首次迁移已成功写入钉选列表，但清理旧 `usageCount` / `lastUsedAt` 字段失败，下次读取会保留已写入的显式顺序并继续尝试清理，同时继续显式返回存储错误；不会回退到旧算法，也不会把未完成清理伪装成成功。
- 拖拽排序和取消钉选采用乐观更新；持久化失败会恢复确认快照并显示真实错误。自动测试已覆盖纯状态、队列顺序和存储一致性，但尚未执行 Android 真机触摸长按、Desktop 指针拖拽、边缘自动滚动以及 Bottom／Rail／Side 三种侧边栏形态的人工交互验证。
- 未登录页面状态按服务器身份判定；服务器被重新登录或删除后，App Shell 的映射、当前服务器状态和保留的 Nav3 条目必须同步更新，相关数据、导航和状态 holder 测试用于防止语义回退。
