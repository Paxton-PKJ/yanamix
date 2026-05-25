# Yanamix 导航 / 屏幕地图（阶段 2）

> **范围**：跨屏导航的单一事实来源——启动流程、屏幕清单、路由与参数、屏间跳转、根导航与导航栏结构。
> **不在范围**：单屏的布局、组件、视觉与交互细节——那些由各 feature 的 `Screen` / `UiState` 代码承载，本文不重复。

## 1. 启动与根导航

app 启动先显示 **Splash（启动动画 + logo）**，期间读取 fake `ServerRepository`，随后按是否存在 `Server` 决定起始目的地：

- **无 `Server`** → 进入 `ServerManagementScreen`（起始目的地，Splash 不入后退栈）。
- **有 `Server`** → 将「上次关闭前的 `Server`」置为**当前激活 Server**，进入其 `LibraryScreen`（起始目的地，Splash 不入后退栈）。

进入主区域后，导航栏提供**四个顶层目的地**：`ServerManagementScreen` / `LibraryScreen` / `SearchScreen` / `SettingsScreen`，相互切换不深入后退栈。`DetailsScreen` / `PlayerScreen` / `DiagnosticsScreen` 由顶层 push 进入，返回回到来源。

> 无 `Server` 时 Splash 直接进入 `ServerManagementScreen`，此时尚无媒体库；点击LibraryScreen切换到媒体库页将显示空白并提示添加媒体库

> **当前激活 Server 是 app 级状态**：启动时置为持久化的 lastServerId（阶段 2 由 fake `SettingsStore` 提供），在 `ServerManagementScreen` 中切换。`LibraryScreen` / `SearchScreen` 反映当前激活 Server，故其路由不带 `serverId`。（备选：把 `serverId` 作为 `LibraryRoute` 入参显式传递——按需二选一。）

## 2. 屏幕与路由

| 中文概念 | Screen | Route | 入参 | 用途 |
|---|---|---|---|---|
| 启动页 | `SplashScreen` | `SplashRoute` | — | 启动动画 + logo，判定起始目的地（属 app-shell 启动逻辑，非 feature 模块） |
| 服务器管理页 | `ServerManagementScreen` | `ServerManagementRoute` | — | **导航栏顶层目的地**；添加 / 选择服务器、测试连接、展示服务器；**登录在此页弹窗输入，不单独建 Screen** |
| 媒体库页 | `LibraryScreen` | `LibraryRoute` | —（读当前激活 Server） | 媒体库主页，主区域起点（兼任「首页」） |
| 搜索页 | `SearchScreen` | `SearchRoute` | —（读当前激活 Server） | 搜索媒体；**阶段二预留**，可先做空壳 |
| 详情页 | `DetailsScreen` | `DetailsRoute` | `mediaId: MediaId` | 展示电影 / 剧集 / 季 / 集详情 |
| 播放页 | `PlayerScreen` | `PlayerRoute` | `mediaId: MediaId`、`resume: Boolean = false` | 播放入口、播放控制、fake player 联调 |
| 设置页 | `SettingsScreen` | `SettingsRoute` | — | 应用设置、播放偏好、外观设置 |
| 诊断页 | `DiagnosticsScreen` | `DiagnosticsRoute` | — | 网络、平台能力、日志、错误诊断 |

参数一律用 domain ID（`MediaId` 等），不传 DTO，也不传整个 model。

## 3. 跳转关系

```mermaid
flowchart TD
    Splash([Splash: logo + 动画]) -->|无 Server| SM[ServerManagementScreen]
    Splash -->|有 Server：激活 lastServer| Lib[LibraryScreen]

    SM -. 添加服务器：弹出登录对话框 .-> SM
    SM -->|登录成功 / 选择服务器，置为激活| Lib

    subgraph NavBar[导航栏顶层（可互相切换）]
        SM
        Lib
        Search[SearchScreen]
        Set[SettingsScreen]
    end

    Lib -->|选择媒体 mediaId| Det[DetailsScreen]
    Search -->|选择媒体 mediaId| Det
    Det -->|确认播放 mediaId + resume| Play[PlayerScreen]
    Play -->|退出| Det

    Set -->|诊断| Diag[DiagnosticsScreen]
    Diag -->|返回| Set
```

边表（精确版）：

| 从 | 触发 | 到 | 参数 | 备注 |
|---|---|---|---|---|
| Splash | 无 Server | ServerManagement | — | replace，不入栈 |
| Splash | 有 Server | Library | 激活 lastServer | replace，不入栈 |
| ServerManagement | 添加服务器 | （本页登录对话框） | — | 对话框，非 Route |
| ServerManagement | 登录成功 / 选择服务器 | Library | 置为当前激活 Server | — |
| Library | 选择媒体 | Details | `mediaId` | — |
| Search | 选择媒体 | Details | `mediaId` | 阶段二预留 |
| ServerManagement / Library / Search / Settings | 导航栏切换 | 彼此 | — | tab 切换，不深入后退栈 |
| Details | 确认播放 | Player | `mediaId`、`resume` | — |
| Player | 退出 | Details | — | 返回 |
| Settings | 诊断 | Diagnostics | — | — |
| Diagnostics | 返回 | Settings | — | 返回 |

阶段 2 假数据主链路：`Library → Details → Player`（`Search` 预留后同理 `Search → Details → Player`）。

## 4. 约定

- **登录是 `ServerManagementScreen` 内的对话框**，不是独立 Screen、不是 Route、不入导航栈；在此输入服务器地址与账号信息。
- **Splash 不入后退栈**：判定后用 replace 进入起始目的地，无法返回 Splash。
- **导航栏四顶层（ServerManagement / Library / Search / Settings）**为 tab 切换语义，互相切换不堆后退栈；`Details` / `Player` / `Diagnostics` 为 push，返回回到来源。`ServerManagementScreen` 经导航栏进入，不从设置页进入。
- **当前激活 Server** 为 app 级状态，启动时取持久化 lastServerId，在 `ServerManagementScreen` 切换。
- 路由 key 与参数是**稳定契约**：屏内实现可随意改，但改路由 key / 参数算导航契约变更，需同步本表。
- **新增屏幕先在本表登记路由与跳转，再写屏代码。**
