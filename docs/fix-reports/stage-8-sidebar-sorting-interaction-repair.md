# Stage 8 Fix Report: Sidebar Server Sorting Interaction Repair

## Background

Stage 8 的显式钉选与手动排序实现已经具备服务器管理页编辑弹窗开关、侧边栏拖拽排序和排序态移除入口，但首轮交互实现仍有四类缺陷：服务器管理卡片缺少独立钉选入口；内容区任意轻点都会退出排序态；拖拽态显示了不需要的阴影；排序态缺少明确的抖动提示，且移除按钮可能被内容面板覆盖裁切。

本报告的 v1.144 交互记录曾写为“普通页面区域的单击不退出排序态”；该表述已由 v1.145 **Superseded**。当前产品决策是：排序态中页面内空白区域和侧边栏空白区域的未消费单击退出排序态；点击任意侧边栏服务器也退出排序态并继续切换服务器；服务器、导航按钮、重试和取消钉选按钮等已消费子控件保留自身行为。

## Changes

- 在服务器管理列表和网格的每台服务器卡片选项菜单中增加“钉在侧边栏”开关。
  - 开关读取当前 `ServerProfile.pinnedToSidebar`。
  - 保存中复用现有 `sidebarPinUpdatesInProgress` 禁用态。
  - 状态变化复用 `onServerPinnedToSidebarChanged`，继续经过既有状态 holder、队列、错误提示和回滚链路。
  - 新增菜单尾部内容能力时保留既有菜单调用方行为。
  - 新增文案通过 `AppLanguageSettings.lockedDisplayLanguage` 提供简体中文和英文分支。
- 在 Bottom、Rail／Side 的页面根内容和侧边栏面板上增加“未被子控件消费的单击退出排序态”处理。
  - 页面内空白区域和侧边栏内空白区域单击退出排序态。
  - 服务器选项的 `onSidebarServerSelected` 仍由导航壳显式调用 `exitSidebarSorting()`，随后继续执行服务器切换。
  - 服务器、导航按钮、重试、取消钉选按钮等已消费子控件保留自身行为；主导航、侧边栏展开／收起、返回、遮罩、形态切换、Esc／系统返回等显式退出路径保持不变。
- 将排序态抖动从每个条目提升到服务器区共享的 `rememberInfiniteTransition`，使用轻微 `rotationZ` 往返动画（幅度 `±1.5°`）；所有未拖拽服务器读取同一动画进度，拖拽项旋转归零，拖拽结束后回到共享动画当前相位。
- 移除侧边栏服务器拖拽时的 `shadowElevation`，仅保留现有 `1.03x` 轻微放大反馈。
- 服务器区分割线与列表在无钉服务器到出现首个服务器、以及最后一个服务器移除时直接 `fadeIn` / `fadeOut`；加载中的空列表切换为服务器列表时，列表本身同步淡入。
- 移除叉继续位于服务器条目右侧，并将其尾部安全间距纳入 `contentOverlap`，使按钮在内容面板向左覆盖时完整位于可见侧边栏区域内。

## Verification

### v1.145 增量复验

- 使用 Windows Android Studio JBR 与 `gradlew.bat` 运行：

  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:feature:server-management:allTests :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:desktop:compileKotlin --rerun-tasks
  ```

- 结果：`BUILD SUCCESSFUL in 1m 1s`，288 个 actionable tasks 完成；foundation、server-management、app-shell 测试以及 Android Mobile/Desktop Kotlin 编译通过。
- `git diff --check`：通过；仅保留工作区既有的 LF/CRLF 转换 warning，无 whitespace error。

### Automated verification

- `git diff --check`：通过。
- 使用 Windows JBR 与 `gradlew.bat` 执行：

  ```powershell
  $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
  $env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
  .\gradlew.bat :shared:ui:foundation:allTests :shared:feature:server-management:allTests --rerun-tasks
  ```

- 结果：`BUILD SUCCESSFUL`，62 个 actionable tasks 全部执行；foundation 与 server-management 的 Desktop 编译和测试通过。

- 使用同一 Windows JBR 环境执行 app-shell 与应用级编译：

  ```powershell
  .\gradlew.bat :shared:app-shell:allTests :app:android-mobile:compileDebugKotlin :app:desktop:compileKotlin --rerun-tasks
  ```

- 结果：`BUILD SUCCESSFUL in 1m 25s`，280 个 actionable tasks 全部执行；app-shell 测试、Android Mobile Kotlin 编译和 Desktop Kotlin 编译通过。

### Manual verification scope

当前仓库没有针对 `YanamixNavigationScaffold` 的 Compose UI 测试基础设施，且侧边栏裁切和指针长按拖拽依赖真实窗口形态，因此以下项目需要在应用窗口中人工验证：

- Bottom、Rail、Side 三种形态下，排序态点击页面内空白区域或侧边栏空白区域会退出；点击任意侧边栏服务器会退出排序态并切换到该服务器。
- 服务器、导航按钮、重试和取消钉选按钮等子控件仍执行自身行为，不被空白点击层误判。
- 长按未移动松手进入排序态后，所有未拖拽服务器共享同一轻微抖动进度；拖拽时无阴影且只轻微放大，拖拽结束后抖动相位连续。
- 无钉服务器区出现首个服务器、加载空列表切换为服务器列表、最后一个服务器移除时均只发生淡入淡出，不发生额外展开/滑入动画。
- 展开态和收起态的取消钉住按钮均完整显示，不被侧边栏／内容区边缘裁切。
- 服务器管理列表和网格中，每张卡片菜单均显示独立钉选开关；保存失败时沿用现有显式错误和回滚行为。

## Risk And Follow-up

- 本次未新增超时、重试次数、条数上限、文本截断、静默回退或降级逻辑。
- 无限抖动动画仅在排序态且非拖拽时显示；退出排序态后旋转值恢复为 `0°`。动画由服务器区共享，因此拖拽结束不会为单个条目重新建立独立相位。
- 首个/最后一个服务器的出现与移除只改变服务器区和分割线的可见性并使用淡入淡出，不引入展开、滑入或额外布局限制。
- 本次修复未改变侧边栏成员来源、持久化顺序、当前服务器身份或导航栈语义；相关数据一致性和队列测试继续由既有 Stage 8 测试覆盖。
