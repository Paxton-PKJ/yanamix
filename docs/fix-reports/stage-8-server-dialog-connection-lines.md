# Stage 8 Fix Report: Server Dialog Connection Lines

## Background

用户要求添加 Emby 服务器弹窗改为结构化表单：服务器名称、服务器地址 / 端口、路径、用户名 / 密码；弹窗左下角提供添加备选线路按钮；每条备选线路包含线路名称、服务器地址 / 端口、路径，并在分割线上提供删除按钮。

后续补充要求：测试连接成功时提示文本显示为绿色；服务器地址填写 `http` 时端口输入框提示显示并默认填充 `80`，填写 `https` 时端口输入框提示显示并默认填充 `443`，且用户可以直接填写其他端口覆盖；服务器列表中每个服务器提供选项按钮，选项列表暂时只提供编辑功能，点击编辑后复用添加服务器窗口但使用不同标题。

后续修复要求：添加 / 编辑服务器弹窗中，每个输入框获得焦点时，整个弹窗会出现细微抖动，需要稳定弹窗布局。

后续修复要求（补充）：必填提示文本（“必填”）出现 / 消失会撑高添加服务器弹窗，并在聚焦切换时引起高度抖动；要求除显式增删备选线路外，整个弹窗不应有尺寸变化。

后续修复要求（补充二）：仅做 supporting text 行高占位后，输入框获得焦点时聚焦框以下元素仍出现一瞬间的高度方向微小弹跳。**该轮曾推断来源是 `BringIntoViewRequester` 聚焦自动滚动，已废弃 / Superseded（见补充三）**。

后续修复要求（补充三，最终）：用户复核确认抖动**并非聚焦自动滚动导致**，要求把聚焦自动滚动能力加回来（回退补充二方案）。用户精确观察：① 单独点击一个输入框无抖动；② 切换点击两个输入框时，在两个输入框 label 上浮 / 下沉动画时长内出现一次轻微抖动；③ 切换发生在两个有“必填”提示的输入框间时抖动稍大。据此定位根因为 **Material 浮动标签（label）在空输入框聚焦 / 失焦时的上浮 / 下沉动画，叠加必填提示文本出现 / 消失，使 OutlinedTextField 在动画期间测量高度发生细微变化**。按用户决定：保留浮动标签、锁定字段高度。合并到 v1.37。

## Changes

- 添加 `ServerConnectionLine` domain 模型。
- `ServerProfile` 增加 `alternateLines`，`ServerLoginRequest` 增加 `serverName` 与 `alternateLines`。
- `RealServerRepository` 持久化服务器名称和备选线路；旧数据读取时备选线路为空列表。
- 添加服务器弹窗改为四行主表单，并支持动态添加 / 删除备选线路。
- 登录已有服务器时回填已保存的备选线路，避免重新登录覆盖为空。
- 按“未标选填即必填”修正校验：主线路服务器地址、端口、用户名、密码必填；备选线路线路名称、服务器地址、端口必填。
- 必填字段初始不标红；字段失焦一次后仍为空才标红，点击登录时统一标红全部缺失必填项并阻止提交。
- 已废弃 / Superseded：v1.34 曾记录移除添加服务器弹窗中的独立测试连接按钮；v1.35 按用户新要求保留弹窗内测试连接反馈，并将成功提示显示为绿色。
- 登录成功保存前校验每条备选线路的线路可用性和认证有效性；失败信息保留在添加 / 登录服务器弹窗内展示，不再落到服务器管理页。
- `YanamixTextField` 增加 `placeholder` 参数，用于显示“选填，自动获取”和“选填，无则留空”。
- `ServerManagementDialogMessage` 增加成功 / 错误类型，测试连接成功提示使用绿色成功色，错误提示继续使用错误色。
- 端口字段根据服务器地址协议默认填充：`http` / `http://...` 对应 `80`，`https` / `https://...` 对应 `443`；用户填写其他端口时使用用户输入。
- 端口输入框下方显示“默认 xx，可覆盖”说明文本。
- 新增 foundation 菜单 wrapper，服务器列表每个服务器提供“服务器选项”按钮，当前菜单项仅包含“编辑”。
- 编辑入口复用添加服务器弹窗结构，标题显示“编辑服务器”，确认按钮显示“保存”，并回填服务器名称、主线路和备选线路。
- `YanamixDialog` 文本内容容器改为填满 Dialog 可用宽度，避免输入框 focus 状态变化触发内容 intrinsic 宽度重新测量。
- 添加 / 编辑服务器弹窗的滚动表单、地址 / 端口输入行、用户名 / 密码输入行显式填满可用宽度，稳定带权重输入框的布局计算，修复聚焦时弹窗细微抖动。
- 必填输入框 `RequiredServerTextField` 无论是否报错都恒定保留一行 supporting text 高度（报错显示“必填”，否则占位空行），使弹窗高度不随报错切换或字段失焦变化，修复聚焦切换时的高度抖动，并防止必填提示文本撑高弹窗。除显式增删备选线路外，弹窗不再有尺寸变化。
- 已废弃 / Superseded：曾用 `LocalBringIntoViewSpec` 在指针 / 遥控输入下关闭“聚焦即滚动”以消除弹跳；用户复核确认抖动非聚焦自动滚动导致，本轮已回退该改动、恢复默认 `BringIntoViewRequester`（聚焦自动滚动能力保留）。
- 新增 `Modifier.lockGrownHeight()`（局部于服务器弹窗）：记录输入框出现过的最大高度并以 `heightIn(min)` 钉住，使字段高度只增不减、不随聚焦 / 失焦 / 报错回缩，从而消除 Material 浮动标签上浮 / 下沉动画（叠加必填提示文本）在动画期间引起的输入框测量高度变化与聚焦框以下元素弹跳；字体放大等更高需求仍可继续增大、不裁剪。已应用到主表单与备选线路的名称 / 地址 / 端口 / 路径 / 用户名 / 密码输入框。保留浮动标签外观不变。

## Scope

本次完成表单、登录请求、登录反馈和持久化。主线路由登录认证判断连接和账号密码是否正确；备选线路在保存前做线路与认证有效性校验。备选线路的手动切换、自动故障重试和诊断展示不在本次范围，已记录到 `docs/stage-follow-ups.md`。

本次校验只按用户表述区分“选填”和必填，不新增字段长度上限、备选线路数量上限、固定超时或重试上限。端口默认值来自用户明确规则，不会阻止用户手动覆盖。

本次聚焦抖动修复只改变布局测量方式，不新增固定超时、文本截断、条数上限、重试上限、降级逻辑或静默回退，也不改变登录、测试连接、表单校验和持久化路径。

本轮高度稳定修复只对必填输入框恒定保留一行 supporting text 高度，不改变必填判定、报错触发时机和提交校验逻辑；占位空行不显示任何可见文本，报错时仍正常显示“必填”并标红。状态提示文本与端口默认值提示由测试连接 / 登录 / 地址输入触发，不属于聚焦路径，本轮未改动其显示策略。

高度锁定修复（`Modifier.lockGrownHeight()`）只作用于添加 / 编辑服务器弹窗内的输入框，采用“记录历史最大高度并以 `heightIn(min)` 钉住”的只增不减策略：字段只会增大、不会回缩，因此 label 动画 / 报错切换期间布局不变。它不裁剪任何合法内容（字体放大等更高需求仍可继续增大），不改变必填判定、报错触发时机与提交校验，不影响其它页面。曾经的“聚焦关闭自动滚动”方案已回退，聚焦自动滚动恢复为 Compose 默认行为（含 Android 软键盘场景）。本修复不新增超时、长度上限、条数上限、重试上限、截断、降级或静默回退逻辑，代码注释已写明依据。

## Testing

- 已运行：
  ```powershell
  .\gradlew.bat :shared:data:desktopTest :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  .\gradlew.bat :shared:ui:foundation:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  ```
- 结果：`BUILD SUCCESSFUL`。
- 本轮已运行：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin
  ```
- 结果：`BUILD SUCCESSFUL`。
- 必填高度稳定修复轮已运行（Git Bash 经 `cmd.exe` 调 Windows `gradlew.bat`，用 `.\gradlew.bat` 显式相对路径绕开 Git Bash 的 `NoDefaultCurrentDirectoryInExePath`）：
  ```bash
  MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*' cmd.exe /D /C 'cd /d D:\code\Yanamix.worktrees\try-mpv && set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr" && call .\gradlew.bat :shared:feature:server-management:allTests :shared:ui:foundation:allTests'
  MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*' cmd.exe /D /C 'cd /d D:\code\Yanamix.worktrees\try-mpv && set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr" && call .\gradlew.bat :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin'
  ```
- 结果：两条命令均 `BUILD SUCCESSFUL`；`server-management` 的 desktop / android 编译实际执行通过，`app-shell` 测试通过。
- 聚焦自动滚动修复轮（合并入 v1.37）已运行：
  ```bash
  MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*' cmd.exe /D /C 'cd /d D:\code\Yanamix.worktrees\try-mpv && set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr" && call .\gradlew.bat :shared:feature:server-management:compileKotlinDesktop'
  MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*' cmd.exe /D /C 'cd /d D:\code\Yanamix.worktrees\try-mpv && set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr" && call .\gradlew.bat :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin'
  ```
- 结果：两条命令均 `BUILD SUCCESSFUL`；`BringIntoViewSpec` / `LocalBringIntoViewSpec` 在 Compose MP 1.11 下编译通过，`server-management` desktop / android 编译与 `app-shell` 测试均通过。
- 说明：`compileKotlinDesktop` / `compileAndroidMain` 已验证编译正确；聚焦弹跳为运行期交互表现，建议在真实窗口（含小于表单高度的小窗口）中手动复核聚焦不再引起内容弹跳。
- 高度锁定修复轮（最终，合并入 v1.37：回退聚焦自动滚动方案 + 新增 `Modifier.lockGrownHeight()`）已运行：
  ```bash
  MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*' cmd.exe /D /C 'cd /d D:\code\Yanamix.worktrees\try-mpv && set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr" && call .\gradlew.bat :shared:feature:server-management:compileKotlinDesktop'
  MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*' cmd.exe /D /C 'cd /d D:\code\Yanamix.worktrees\try-mpv && set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr" && call .\gradlew.bat :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin'
  ```
- 结果：两条命令均 `BUILD SUCCESSFUL`；`Modifier.lockGrownHeight()` desktop / android 编译通过，`app-shell` 测试通过。高度锁定为运行期表现，建议真机 / 真实窗口手动复核聚焦切换不再弹跳。

## Risk

- 用户可以先保存已通过登录校验的备选线路，但当前媒体读取、播放信息、图片加载等网络请求不会自动使用它们；后续实现线路切换时需要明确触发条件、错误分类和可观测信息。
- 端口现在按用户规则视为必填；旧服务器如果主 URL 中没有端口且地址不是 `http` / `https`，重新登录时需要补填端口后才会提交。
- 当前编辑入口仍通过登录 / 保存路径写入服务器信息；如果编辑时改变主线路 URL，底层记录会按现有 server id 规则使用新 URL 生成身份，不在本次 UI 小变更中新增独立编辑契约。
- 端口默认填充值仅在地址能识别为 `http` / `https` 时写入；其他协议或无协议地址仍需要用户显式填写端口。
- 聚焦抖动修复同时影响所有 `YanamixDialog` 的文本内容容器宽度；当前仓库内该 Dialog wrapper 只被服务器管理弹窗使用，风险集中在该弹窗的宽度呈现。
- 高度锁定 `Modifier.lockGrownHeight()` 采用“只增不减”：字段会被钉在历史最大高度，未聚焦 / 无报错时可能比其自然高度略高（多出 label 浮动 / 报错占位对应的少量高度），属于为消除抖动的有意取舍；不裁剪内容，且仅作用于本弹窗输入框。聚焦自动滚动已恢复默认行为，不再有此前“关闭聚焦滚动”的取舍。该弹跳为运行期交互表现，编译已验证，建议真机 / 真实窗口手动复核。
