# Yanamix 导航 / 屏幕地图（阶段 2）

> **范围**：跨屏导航的单一事实来源——启动流程、屏幕清单、路由与参数、屏间跳转、根导航与导航栏结构。
> **不在范围**：单屏的布局、组件、视觉与交互细节——那些由各 feature 的 `Screen` / `UiState` 代码承载，本文不重复。
> **与自适应 UI 的关系**：本表是**导航契约**（目的地、路由、参数、跳转）的单一事实来源；导航栏的**呈现形态**——竖屏底部导航 vs 横屏左侧侧边栏，以及竖屏底部栏只展示高频子集——由 `docs/architecture/03-adaptive-ui.md` 决定，本表不重复。两文档冲突时：目的地 / 路由 / 参数契约以本表为准，呈现形态以自适应 UI 文档为准；顶层目的地集合须两文档保持一致。

## 1. 启动与根导航

app 启动先显示 **Splash（启动动画 + logo）**，期间读取 fake `ServerRepository`，随后按是否存在 `Server` 决定起始目的地：

- **无 `Server`** → 进入 `ServerManagementScreen`（起始目的地，Splash 不入后退栈）。
- **有 `Server`** → 将「上次关闭前的 `Server`」置为**当前激活 Server**，进入其 `LibraryScreen`（起始目的地，Splash 不入后退栈）。

进入主区域后，导航栏提供**六个已接入顶层目的地**：`ServerManagementScreen` / `LibraryScreen` / `SearchScreen` / `FavoritesScreen` / `AggregateHistoryScreen` / `SettingsScreen`；另有一个**预留顶层 slot「缓存」，当前尚未接入 route**（见 §2 / §4）。`DetailsScreen` / `PlayerScreen` / `DiagnosticsScreen` 由顶层 push 进入，返回回到来源。

> **聚合历史为条件顶层目的地（ADR-0042）**：`AggregateHistoryScreen` 仅在**聚合模式开启**时出现于导航栏；关闭聚合模式即隐藏该顶层项并清空其独立回退栈（因每 tab 独立回退栈，切设置关开关时人已不在该 tab，无「停在栈内被关闭」问题）。其**顶层语义**恒定，但窄屏（竖屏底部栏 ≤5 项约束）下**降级为二级入口**，呈现位置让步、顶层语义保留——具体降级承载位置以 `03-adaptive-ui.md` 为准。内容仅「继续观看」，按服务器分区。

> **顶层标签各自保留独立回退栈（ADR-0032，2026-07-03 起）**：四个顶层目的地不再「相互切换不深入后退栈 / 切走清栈」，改为**每个标签各持一条独立回退栈**——切到其它标签再切回时，原标签栈（如 `Library → LibraryBrowse → MediaList → Details`）完整保留，返回父页数据 + 界面位置全保留、无需重新加载。系统返回键只在当前标签栈内出栈，到根不跨标签（栈空交还系统）。页面切换新增过渡动画：标签互切用淡入淡出（无方向），栈内 push/pop 用横向滑动（有方向）。`Player` 为独立全屏覆盖层（不纳入标签栈、退出即释放），`Splash` 为 app 级前置态（切出不回）。切换当前激活 Server 时清空依赖服务器的标签栈（Library / Search 回根）。详见 `docs/adr/0032-stage-8-per-tab-backstack-and-page-transitions.md`。

> **顶层目的地 ≠ 始终出现在底部导航**：按 `03-adaptive-ui.md`，竖屏底部导航只展示高频子集（服务器、媒体库，以及处于不可用占位状态的缓存），搜索与设置经左上角导航按钮进入的**定宽完整侧边栏**到达；横屏形态下全部顶层入口位于**左侧侧边栏**。本表只规定顶层目的地与路由契约，不规定它们在何种形态下如何排布。

> 无 `Server` 时 Splash 直接进入 `ServerManagementScreen`，此时尚无媒体库；点击LibraryScreen切换到媒体库页将显示空白并提示添加媒体库

> **当前激活 Server 是 app 级状态**：启动时置为持久化的 lastServerId（阶段 2 由 fake `SettingsStore` 提供），在 `ServerManagementScreen` 中切换。`LibraryScreen` / `SearchScreen` （非聚合搜索状态）反映当前激活 Server，故其路由不带 `serverId`。聚合搜索只是把查询范围扩到多个 server，**不改变当前激活 Server**。

## 2. 屏幕与路由

| 中文概念 | Screen | Route | 入参 | 用途 |
| --- | --- | --- | --- | --- |
| 启动页 | `SplashScreen` | `SplashRoute` | — | 启动动画 + logo，判定起始目的地（属 app-shell 启动逻辑，非 feature 模块） |
| 服务器管理页 | `ServerManagementScreen` | `ServerManagementRoute` | — | **导航栏顶层目的地**；添加 / 选择服务器、展示服务器；**登录在此页弹窗输入并校验连接与账号，不单独建 Screen** |
| 媒体库页 | `LibraryScreen` | `LibraryRoute` | —（读当前激活 Server） | 媒体库主页，主区域起点（兼任「首页」） |
| 搜索页 | `SearchScreen` | `SearchRoute` | —（读当前激活 Server） | 搜索媒体；**聚合模式开启且参与服务器 ≥2** 时向各参与服务器扇出同一查询、结果按服务器分区展示（不去重、不判同，各结果带自己的 serverId）；聚合模式关闭或参与 <2 时回退当前激活 Server 单服务器搜索并显式提示；见 ADR-0042 |
| 收藏页 | `FavoritesScreen` | `FavoritesRoute` | —（读当前激活 Server） | **导航栏顶层目的地（侧边栏 Main 段，Library 之下）**；顶部 `YanamixSegmentedControl` 切换电影/剧集/演员/集/季五个标签，展示当前激活 Server 上标记为收藏的条目；**聚合模式开启且参与 ≥2** 时每个类型标签内层再按服务器分区（演员不去重）；筛选选项从已加载结果本地聚合；见 ADR-0037、ADR-0042 |
| 聚合历史页 | `AggregateHistoryScreen` | `AggregateHistoryRoute` | —（读所有参与聚合的 Server） | **导航栏顶层目的地（仅聚合模式开启时出现）**；仅展示「继续观看」内容，按服务器分区；参与 <2 时仍显示但带提示；聚合模式关闭时该顶层项与其独立回退栈一并销毁；窄屏（竖屏底部栏）降级为二级入口、顶层语义保留；见 ADR-0042 |
| 详情页 | `DetailsScreen` | `DetailsRoute` | `mediaRef: MediaRef`, `playbackTargetRef: MediaRef? = null` | 展示电影 / 剧集 / 季 / 集详情；继续观看 episode 可用 `mediaRef=seriesRef` 打开剧集详情，同时用 `playbackTargetRef=episodeRef` 指定播放按钮、进度与选轨目标；**聚合模式开启**时底部展示「其他服务器上的同一部」卡片区（含当前服务器、永不为空、当前服务器打标记；进页自动判同；强键 provider id → 弱键标题+年份+类型兜底并标「可能」），聚合模式关闭时整区隐藏；见 ADR-0042 |
| 播放页 | `PlayerScreen` | `PlayerRoute` | `mediaRef: MediaRef`、`resume: Boolean = false` | 播放入口、播放控制、fake player 联调 |
| 设置页 | `SettingsScreen` | `SettingsRoute` | — | 应用设置、播放偏好、外观设置 |
| 聚合与优选设置页 | `AggregationSettingsScreen` | `AggregationSettings`（`AppRoute`） | — | 从设置页 push；承载聚合总开关、自动优选开关、基础预设与详细八项排序。返回回到设置页；见 ADR-0042 v1.6 |
| 诊断页 | `DiagnosticsScreen` | `DiagnosticsRoute` | — | 网络、平台能力、日志、错误诊断 |
| 交互与界面选项子页 | `PlayerInteractionSettingsScreen` | `PlayerInteractionSettings`（`AppRoute`） | — | 从设置页 push；播放器滑动手势开关（亮度/音量/进度）、overlay 显示项开关（缓冲速度/系统时间/剩余电量/Logo）、长按倍速（开关 + 倍率条 + 长按滑动调速开关）；安卓独占项（`InputProfile.Touch`）在桌面/TV 不显示。返回回到设置页 |
| 弹幕设置子页 | `DanmakuSettingsScreen` | `DanmakuSettings`（`AppRoute`） | — | 从设置页 push；「弹幕源」（总开关 + 源管理弹窗）、「弹幕过滤」（标签式规则管理）、「弹幕字体」（字体管理弹窗）三段，按 `SectionHeader` 分区。返回回到设置页；见 ADR-0039 v1.1 |
| 演职人员详情页 | `PersonDetailsScreen` | `PersonDetailsRoute` | `personRef: PersonRef` | 人物简介、参与作品、外部链接 |
| 媒体库浏览页 | `LibraryBrowseScreen` | `LibraryBrowseRoute` | `libraryId: LibraryId`, `libraryName: String` | 某媒体库内全部/类型/文件夹三 tab 浏览（点库卡片进入） |
| 媒体列表页 | `MediaListScreen` | `MediaListRoute` | `serverId: ServerId`, `libraryId: LibraryId`, `title: String`, `filter: MediaListFilter` | 按类型（`MediaListFilter.Genre(genreRef)`）或文件夹（`MediaListFilter.Folder(folderRef)`）过滤的媒体列表（单层下钻，不递归子文件夹） |
| 图标管理页 | `IconManagementScreen` | `IconManagementRoute` | `mode: IconManagementMode`（管理模式或 `serverId` 选择模式） | 从服务器管理页管理图标包；从服务器卡片为指定服务器选择自定义图标 |
| 外观设置页 | `AppearanceScreen` | `AppearanceSettingsRoute` | — | 从设置页顶部入口进入的外观设置子页面：主题模式 / 主题色（系统强调色 vs 调色板 双字段互斥）/ 动态主题（媒体库 + 详情页）/ AMOLED；见 ADR-0031 |
| 关于子页 | `AboutScreen` | `About`（`AppRoute`） | — | 从设置页 push（主页最末入口）；只读展示应用标识、版本信息（版本号 / 运行平台 / 播放器后端 / 数据源，运行期由 app-shell 注入）、技术构成与「Licenses」开源许可入口。返回回到设置页；不含写操作与网络请求 |
| 开源许可子页 | `OpenSourceLicensesScreen` | `OpenSourceLicenses`（`AppRoute`） | — | 从关于页「Licenses」入口 push；列表展示第三方开源组件（名称 + 许可证 + 项目主页 URL），点击条目经 `LocalUriHandler` 打开对应项目主页（失败显式报错）；含 libmpv/FFmpeg/libplacebo LGPL 动态链接声明。返回回到关于页 |
| 日志查看器子页 | `LogViewerScreen` | `LogViewer`（`AppRoute`） | — | 从设置页 push；「操作 → 请求 → 日志行」两级树，按等级筛选、暂停实时追加、清空（见 ADR-0048）。日志随写入实时追加（订阅 `LogStorage.changes`，见 ADR-0049）。**桌面端**顶栏另有「弹出为独立窗口」：弹出后本页出栈、内容移交独立窗口（不入任何标签栈、非路由），此时设置页入口改为聚焦该窗口；关闭窗口即收回，下次进入仍是本页。移动 / TV 无弹出入口。返回回到设置页 |
| 缓存（预留） | `CacheScreen`（暂定） | **route 未接入（待定）** | 待定 | **预留顶层 slot**，当前阶段尚未接入正式 route。在导航栏与侧边栏中只能以**显式不可用占位**出现，点击不触发导航；接入为正式顶层目的地前，须先在本表登记 route 与参数并补必要 ADR（见 §4） |

内容身份用 `MediaRef(serverId, mediaId)`，而非裸 `mediaId`：这样一条结果（包括聚合搜索里来自其他 server 的结果）能被唯一定位到「哪台 server 的哪个条目」，并据此取详情 / 播放。其余参数一律用 domain 类型，不传 DTO，也不传整个 model。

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

    Lib -->|选择媒体 mediaRef| Det[DetailsScreen]
    Search -->|选择媒体/演员：切到媒体库标签并挂到 Library 栈| Det
    Det -->|确认播放 mediaRef + resume| Play[PlayerScreen]
    Play -->|退出| Det

    Set -->|诊断| Diag[DiagnosticsScreen]
    Diag -->|返回| Set

    Set -->|交互与界面选项| PInter[PlayerInteractionSettingsScreen]
    PInter -->|返回| Set

    Set -->|弹幕| Danmaku[DanmakuSettingsScreen]
    Danmaku -->|返回| Set

    Set -->|聚合与优选| AggSettings[AggregationSettingsScreen]
    AggSettings -->|返回| Set

    Set -->|关于| About[AboutScreen]
    About -->|返回| Set
    About -->|Licenses| Licenses[OpenSourceLicensesScreen]
    Licenses -->|返回| About

    Set -->|日志查看器| LogV[LogViewerScreen]
    LogV -->|返回| Set
    LogV -. 桌面：弹出为独立窗口（出栈，非路由） .-> LogWin([独立日志窗口])
    LogWin -. 关闭 = 收回 .-> Set
    Set -. 已弹出时点入口：聚焦该窗口 .-> LogWin
```

边表（精确版）：

| 从 | 触发 | 到 | 参数 | 备注 |
| --- | --- | --- | --- | --- |
| Splash | 无 Server | ServerManagement | — | replace，不入栈 |
| Splash | 有 Server | Library | 激活 lastServer | replace，不入栈 |
| ServerManagement | 添加服务器 | （本页登录对话框） | — | 对话框，非 Route |
| ServerManagement | 登录成功 / 选择服务器 | Library | 置为当前激活 Server | — |
| ServerManagement | 页右上角图标管理选项 | IconManagement | `IconManagementMode.ManageOnly` | push；管理图标包，点击图标卡片无动作 |
| ServerManagement | 服务器卡片自定义图标选项 | IconManagement | `IconManagementMode.PickForServer(serverId)` | push；点击图标卡片后为该服务器设置自定义图标并返回 |
| Library | 选择媒体库卡片 | LibraryBrowse | `libraryId`, `libraryName` | 点库卡片进入浏览页；push |
| LibraryBrowse | 选择类型/文件夹卡片 | MediaList | `serverId`, `libraryId`, `title`, `filter: MediaListFilter` | 单层下钻，不递归子文件夹；push |
| LibraryBrowse | 选择媒体（「全部」tab） | Details | `mediaRef` | push |
| MediaList | 选择媒体 | Details | `mediaRef` | push；无 MediaList→MediaList 自递归 |
| Library | 选择媒体 | Details | `mediaRef` | — |
| Library | 选择继续观看 episode | Details | `mediaRef=seriesRef`, `playbackTargetRef=episodeRef` | push；仍进入同一个 Details 页面，播放按钮、进度和选轨目标为该 episode |
| Library | 选择继续观看 movie | Details | `mediaRef` | push；movie 不需要额外播放目标参数 |
| Search | 选择媒体 | Details | `mediaRef` | **切到媒体库标签并把 Details 压入 Library 栈**（保留其现有浏览栈），侧边栏高亮媒体库、过渡为标签切换淡入淡出；Search 栈原样保留。聚合结果带各自 serverId |
| Search | 选择演员 | PersonDetails | `personRef` | 同上，切到媒体库标签并把 PersonDetails 压入 Library 栈 |
| Favorites | 选择电影/剧集 | Details | `mediaRef` | push；见 ADR-0037 |
| Favorites | 选择季 | Details | `mediaRef=seasonRef` | push；见 ADR-0037 |
| Favorites | 选择集 | Details | `mediaRef=seriesRef`, `playbackTargetRef=episodeRef` | push；进入剧集详情，播放目标为该集；见 ADR-0037 |
| Favorites | 选择演员 | PersonDetails | `personRef` | push；见 ADR-0037 |
| ServerManagement / Library / Search / Favorites / Settings | 导航栏切换 | 彼此 | — | tab 切换；~~不深入后退栈~~ 自 ADR-0032 起各标签保留独立回退栈，切换即换活动栈、不清栈；过渡用淡入淡出 |
| Details | 确认播放 | Player | `mediaRef`、`resume` | — |
| Details | 选择演职人员 | PersonDetails | `personRef` | personRef 非空时卡片可点击 |
| PersonDetails | 选择作品 | Details | `mediaRef` | 点击参与电影/剧集条目 |
| Player | 退出 | Details | — | 返回 |
| Settings | 诊断 | Diagnostics | — | — |
| Diagnostics | 返回 | Settings | — | 返回 |
| IconManagement | 返回 / 选择完成 | ServerManagement | — | 返回来源；选择模式保存服务器图标后返回服务器管理页 |
| Settings | 顶部「外观」入口 | AppearanceSettings | — | push；见 ADR-0031 |
| AppearanceSettings | 返回 | Settings | — | 返回；系统返回键 / 顶栏返回按钮均出栈 |
| Settings | 交互与界面选项 | PlayerInteractionSettings | — | push |
| PlayerInteractionSettings | 返回 | Settings | — | 返回 |
| Settings | 弹幕 | DanmakuSettings | — | push；见 ADR-0039 |
| DanmakuSettings | 返回 | Settings | — | 返回 |
| Settings | 聚合与优选 | AggregationSettings | — | push；迁入既有聚合总开关并提供服务器自动优选策略；见 ADR-0042 v1.6 |
| AggregationSettings | 返回 | Settings | — | 返回；系统返回键 / 页面返回按钮均出栈 |
| Settings | 关于 | About | — | push；只读信息子页（版本 / 技术构成 / Licenses 入口） |
| About | 返回 | Settings | — | 返回；系统返回键 / 页面返回按钮均出栈 |
| About | Licenses | OpenSourceLicenses | — | push；开源组件列表，点击条目打开对应项目主页（外部浏览器，非导航） |
| OpenSourceLicenses | 返回 | About | — | 返回；系统返回键 / 页面返回按钮均出栈 |
| Settings | 日志查看器 | LogViewer | — | push。**但**若日志已弹出为独立窗口，则不 push，改为把该窗口置前取焦（见 ADR-0049） |
| LogViewer | 返回 | Settings | — | 返回；系统返回键 / 页面返回按钮均出栈 |
| LogViewer | 弹出为独立窗口（桌面独占） | Settings | — | 本页出栈（等价于返回），内容移交独立窗口。该窗口**不入任何标签栈、不是路由**，故不出现在本表的路由语义内；关闭窗口即「收回」，下次从设置进入仍是本页。移动 / TV 无此入口 |
| Details | 其他服务器上的同一部 | Details | 目标 `mediaRef` | 聚合模式下详情页底部「同一部」卡片区，跨 server 判同后跳到另一 server 的同一部；当前服务器卡片打标记、点击不导航；见 ADR-0042 |
| AggregateHistory | 选择继续观看 movie | Details | `mediaRef` | push；结果自带来源 serverId，进入该 server 的 Details；见 ADR-0042 |
| AggregateHistory | 选择继续观看 episode | Details | `mediaRef=seriesRef`, `playbackTargetRef=episodeRef` | push；进入该 server 的剧集详情，播放目标为该集；见 ADR-0042 |

> **缓存为预留顶层 slot，当前无已接入跳转**，故不出现在上图与边表；其 route 接入后再补登记进入 / 返回跳转。

阶段 2 假数据主链路：`Library → Details → Player`（`Search` 预留后同理 `Search → Details → Player`）。

> 跨 server 导航（均经 `MediaRef`，均为**后续阶段**功能，不在阶段 2 实现）：① 聚合搜索结果可能来自其他 server，点击后用结果自带的 `mediaRef` 进入该 server 的 Details；② Details 的「其他服务器上的同一部」用判同得到的目标 `mediaRef` 跳到另一 server 的 Details。两者都不依赖「当前激活 Server」。

## 4. 约定

- **登录是 `ServerManagementScreen` 内的对话框**，不是独立 Screen、不是 Route、不入导航栈；在此输入服务器地址与账号信息。
- **已钉但未登录服务器复用服务器管理登录流程**：点击侧边栏服务器条目时切换到 `ServerManagementScreen`，并自动打开该服务器的编辑／登录对话框；该对话框仍不是独立 Route，也不进入导航栈。登录成功后再激活目标服务器。
- **钉选、登录与当前激活 Server 相互独立（ADR-0044 v2.0）**：取消当前服务器钉选只让它从侧边栏消失，不改变当前身份、任何标签栈或播放器；当前服务器退出登录时保留当前身份与标签栈，不自动切服，当前服务器绑定的 Library、非聚合 Search／Favorites、Details、PersonDetails、LibraryBrowse、MediaList 旧内容淡出并显示重新登录状态；只有删除当前服务器才清空当前身份、清除服务器相关标签栈并关闭播放器，且不自动选择下一台服务器。
- **Splash 不入后退栈**：判定后用 replace 进入起始目的地，无法返回 Splash。
- **导航栏五顶层（ServerManagement / Library / Search / Favorites / Settings）**为 tab 切换语义；~~互相切换不堆后退栈~~ **（自 ADR-0032 起）** 各标签**各自保留独立回退栈**：切标签只切换活动栈、不清空任何栈，返回时数据 + 界面位置全保留；系统返回键只弹当前活动标签栈，到根不跨标签（栈空交还系统）。切换活动服务器时清空依赖服务器的标签栈（Library / Search / Favorites 回根），Settings / ServerManagement 栈不受影响。`Details` / `Player` / `Diagnostics` 为 push，返回回到来源；其中 `Player` 为独立全屏覆盖层（不纳入标签栈、退出即释放）。`ServerManagementScreen` 经导航栏进入，不从设置页进入。页面切换动画：标签互切淡入淡出（无方向）、栈内 push/pop 横向滑动（有方向）。详见 ADR-0032。
- **导航栏呈现以 `03-adaptive-ui.md` 为准**：顶层目的地集合在本表定义，但竖屏底部导航 / 横屏侧边栏的具体排布、以及竖屏底部栏只展示高频子集（顶层目的地不等于始终出现在底部导航），由自适应 UI 文档决定。
- **缓存为预留顶层 slot，当前未接入**：在 route 接入前，缓存入口在底部导航与侧边栏中只能以**显式不可用占位**呈现（禁用态加标签），不得伪装为可用功能；将其升级为正式顶层目的地，必须先在本表登记 route 与参数、补必要 ADR，再放开占位。
- **当前激活 Server** 为 app 级状态，启动时取持久化 lastServerId，在 `ServerManagementScreen` 切换；聚合搜索不改变它。
- **内容身份用 `MediaRef(serverId, mediaId)`**：Details / Player 以它为入参，跨 server 结果（聚合搜索、详情判同）才可寻址；server 上下文是状态、不进路由。
- **搜索结果详情挂到媒体库标签栈**：从 `SearchScreen` 点击媒体 / 演员进入 `Details` / `PersonDetails` 时，不压入 Search 栈，而是**切到 Library 标签并把详情追加到 Library 栈顶**（保留其现有浏览栈），侧边栏高亮媒体库；过渡为标签切换淡入淡出。搜索结果语义上属媒体库分支，返回回到用户之前的媒体库浏览页；Search 栈原样保留（查询状态不丢）。由 `AppNavigationState.navigateToInTab(tab, route)` 承载。
- **侧边栏 / 底部栏高亮由 `activeTab` 驱动**（非 `currentRoute`）：标签栈内所有子页（含 `Details` / `LibraryBrowse` / `MediaList`）统一高亮所属标签；`activeTab==null`（Splash 前置态）各项均不高亮。
- 路由 key 与参数是**稳定契约**：屏内实现可随意改，但改路由 key / 参数算导航契约变更，需同步本表。
- **新增屏幕先在本表登记路由与跳转，再写屏代码。**
- **聚合与优选是 Settings 栈内子页**：不新增顶层目的地；聚合总开关继续使用既有持久化值，自动优选策略只控制详情来源卡推荐，不直接改变 active server 或播放目标。

## 变更记录

| 日期 | 变更 | 原因 |
| --- | --- | --- |
| 2026-08-18 | 补登记 `LogViewer` 子页（此前实现已存在但本表漏登，属文档欠账）；同时登记桌面端「弹出为独立窗口」交互：本页出栈 + 内容移交独立窗口（不入标签栈、非路由），已弹出时设置页入口改为聚焦该窗口，关窗即收回 | 用户要求桌面端可弹出独立日志窗口以便运行时实时看日志；独立窗口置于导航模型之外故路由契约不变，见 ADR-0049 |
| 2026-07-15 | 登记 `AggregationSettings`（“聚合与优选”子页）与 Settings↔AggregationSettings push/back；聚合总开关从 Settings 主页迁入该页，并增加只影响服务器间推荐的基础/详细策略 | 用户要求把聚合模式和优选控制集中到设置子页；该 route 属 Settings 独立栈内子页，不新增顶层目的地；见 ADR-0042 v1.6 |
| 2026-06-15 | 登记「缓存」预留顶层 slot（未接入占位）；明确导航栏呈现以 `03-adaptive-ui.md` 为准、顶层目的地不等于始终出现在底部导航；补充两文档冲突时的优先级约定 | 与 `03-adaptive-ui.md` v1.1 对齐，消除缓存缺失与导航栏呈现两处不吻合 |
| 2026-06-16 | 澄清竖屏完整侧边栏为定宽侧边栏，经左上角导航按钮打开，不是全屏覆盖式导航页 | 与 `03-adaptive-ui.md` v1.4 对齐，响应竖屏 Android 导航呈现调整 |
| 2026-06-17 | 移除服务器管理页独立测试连接职责描述，改为登录弹窗内校验连接、线路和账号结果 | 用户要求不再提供测试连接按钮，登录时直接判断并在添加服务器窗口内提示 |
| 2026-06-21 | 登记 `PersonDetailsRoute(personRef)` 与 Details↔PersonDetails 跳转 | 新增演职人员详情页，见 ADR-0024 |
| 2026-06-22 | 登记 `LibraryBrowseRoute(libraryId, libraryName)` 与 `MediaListRoute(serverId, libraryId, title, filter)` 及 Library→LibraryBrowse、LibraryBrowse→MediaList/Details、MediaList→Details 跳转 | 新增媒体库分类浏览页（全部/类型/文件夹三 tab）与媒体列表页；路由参数用 domain 引用（不传整个 model），见 ADR-0025 |
| 2026-06-25 | 登记 `IconManagementRoute(mode)` 及服务器管理页到图标管理页的管理/选择跳转 | 新增服务器自定义图标与图标包管理页面，见 ADR-0026 |
| 2026-06-26 | `DetailsRoute` 增加可选 `playbackTargetRef`，登记 Library 继续观看 episode 进入同一剧集详情页但指定目标集 | 用户要求通过继续观看进入媒体详情页与点击媒体卡片进入媒体详情页为同一页面，播放按钮与选轨直接对应继续观看集；见 ADR-0027 修订 |
| 2026-06-30 | 登记弹幕「手动选集」为播放器 overlay 内面板交互，不引入新 Screen/Route、不入导航栈 | 手动选集是 `PlayerScreen` 控制层弹幕面板内的搜索 + 结果列表 + 绑定操作，属播放器内交互（与音轨/字幕选择面板同级），非独立目的地；选择结果持久化到 `danmaku.binding.<serverId>.<mediaId>`，下次播放同一集直接使用。见弹幕 Stage Plan D6 |
| 2026-07-02 | 登记 `AppearanceSettingsRoute` 及 Settings→AppearanceSettings 跳转 | 新增外观设置子页面，`SettingsScreen` 顶部入口 row push 进入；主题模式 / 主题色 / 动态主题 / AMOLED 从 Settings 内联段落改为独立子页面；不新增顶层目的地；见 ADR-0031 v1.1 |
| 2026-07-03 | 顶层 tab 切换语义从「不堆后退栈」改为「各标签各自保留独立回退栈」：切标签不清栈、返回数据 + 界面位置全保留；系统返回停当前栈根不跨标签；换活动服务器清依赖服务器标签栈（Library / Search）；新增页面切换动画（标签互切淡入淡出、栈内 push/pop 横向滑动）；`Player` 明确为独立全屏覆盖层 | 反转 ADR-0006 决策第 4 条，见 ADR-0032 与 `docs/stages/changes/stage-8-per-tab-backstack-and-transitions.md` |
| 2026-07-04 | 导航**契约不变**（目的地 / 路由 / 参数 / 跳转与 ADR-0032 一致），仅**实现机制**从自研导航壳改为多平台 Navigation 3：`AppRoute : NavKey`，每标签一个 `NavDisplay`（外套按标签 `SaveableStateHolder`）承载 per-tab 多栈 + 状态保留 + 切换动画，`AppNavigationState` 保留为 Nav3 门面（feature 仍只调 `navigateTo` / `goBack`）。ADR-0032 的 UX 需求全部沿用 | 见 ADR-0033 与 `docs/stages/changes/stage-8-nav3-adoption.md` |
| 2026-07-06 | 登记 `FavoritesRoute`（收藏页）为第五个顶层目的地（侧边栏 Main 段，Library 之下，读当前激活 Server，不入竖屏底部导航）；登记 Favorites→Details（电影/剧集/季）、Favorites→Details(seriesRef+playbackTargetRef)（集）、Favorites→PersonDetails（演员）跳转；切换活动服务器时 Favorites 栈随 Library / Search 一并回根 | 新增收藏页（电影/剧集/演员/集/季五标签），见 ADR-0037 |
| 2026-07-06 | 登记 `PlayerInteractionSettingsRoute`（「交互与界面选项」子页）与 Settings↔PlayerInteractionSettings 跳转 | 新增播放器交互与界面选项设置子页（滑动手势开关 / overlay 显示项开关 / 长按倍速），从设置页 push 进入、返回回到设置页，与 Diagnostics 同款子页模式；见 ADR-0038 |
| 2026-07-07 | Search→Details / Search→PersonDetails 改为**切到 Library 标签并压入 Library 栈**（保留其现有浏览栈、过渡为标签切换淡入淡出、Search 栈原样保留），不再压入 Search 栈；新增 `AppNavigationState.navigateToInTab(tab, route)`。同时明确侧边栏 / 底部栏高亮由 `activeTab` 驱动（非 `currentRoute`），修正此前所有 Details 页不高亮任何标签的实现不一致 | 用户要求：搜索结果进入后导航栈挂到媒体库下、侧边栏高亮媒体库 |
| 2026-07-07 | 登记 `DanmakuSettings`（「弹幕」子页）与 Settings↔DanmakuSettings 跳转（在「交互与界面选项」之后）；将弹幕源 / 屏蔽关键词 / 字体设置从设置页内联段落改为独立子页面，设置页仅保留摘要入口 row（副标题「弹幕源、屏蔽关键词与字体」）；不新增顶层目的地 | 弹幕设置项统合进独立子页并优化布局，与 Diagnostics / Interaction 同款子页模式；见 ADR-0039 |
| 2026-07-08 | 登记「页面重新可见时触发内容刷新」的信号链（**导航契约不变**：不新增 route / 目的地 / 参数 / 跳转）：`App.kt` 以 `nav.activeTab` + `nav.currentRoute` 为可见性唯一真源，在其变化时对新可见页对应 holder 调用 `onVisible()`；holder 订阅 domain 层 `DataChangeBus` 事件按 ref 标脏（Library 只关心 WatchedChanged、Favorites 关心两者、Details 只关心自身 / 当前播放目标 ref），可见时对缓存端点走 `Default`（命中即 SWR）、对 live 端点仅在脏时重读。写侧在 `setFavorite` / `markWatched` / `markUnwatched` / `PlaybackRepository.stop` 成功后 `emit` 事件。见 ADR-0041 | 常驻根标签 holder 只在 init 读一次、跨页面改动不回传，补显式刷新触发；见 ADR-0041 |
| 2026-07-09 | 落地 ADR-0041 §5「手动刷新」为三平台交互（**导航契约不变**：不新增 route / 目的地 / 参数 / 跳转）：新增共享包装 `YanamixRefreshablePage`，按 `LocalInputMode` 分发——Touch 用下拉刷新 `PullToRefreshBox`、Pointer 用 F5 键、Remote 用菜单键，Pointer/Remote 额外提供右上角刷新按钮；各内容页 holder 新增 `forceRefresh()`（区别于 `retry()`），Content 态置 `isRefreshing` 并保留旧内容重读、失败仅清 `isRefreshing` 不覆盖为 Error（沿用 ADR-0041 §4.5），非 Content 态退化为整页 `load()`。覆盖 Library / LibraryBrowser / MediaList / Details / PersonDetails / Search / AggregateSearch / Favorites / AggregateFavorites / AggregateHistory。见 ADR-0043 | 落地 ADR-0041 §5 手动刷新（此前仅规范未实现）；见 ADR-0043 |
| 2026-07-10 | 明确显式钉选服务器的导航语义：已钉但未登录服务器点击后进入 `ServerManagementScreen` 并自动打开目标登录对话框；取消当前服务器钉选不改变当前身份／栈／播放器；当前服务器退出登录保留身份与栈并让绑定页面进入重新登录态；仅删除当前服务器才清身份、服务器相关栈和播放器，且不自动切服 | 对齐 ADR-0044 v2.0 的显式钉选、退出登录与删除语义 |
| 2026-07-13 | 导航契约不变，仅校准 `DanmakuSettingsScreen` 页面描述：源区收敛为总开关 + 管理弹窗，过滤规则改为标签式直接管理，字体改为管理弹窗；D5 不再展示粗体 | 设置子页管理 UI 快捷修复；见 ADR-0039 v1.1 与弹幕 Stage Plan v1.19 |
| 2026-07-26 | 登记 `AboutScreen` / `About`（`AppRoute`）「关于」子页与 Settings↔About push/back（在诊断信息之后、作为设置主页最末入口）；只读页，展示应用版本、运行平台、播放器后端、媒体数据源、技术构成与开源许可（含 libmpv LGPL 动态链接声明）；不新增顶层目的地、无数据契约与网络请求 | 用户要求为设置页新增关于子页；与 Diagnostics / Interaction / Danmaku 同款 push 子页模式 |
| 2026-07-26 | 登记 `OpenSourceLicensesScreen` / `OpenSourceLicenses`（`AppRoute`）「开源许可」子页与 About↔OpenSourceLicenses push/back；关于页开源许可段从内嵌清单改为「Licenses」入口 row，清单移入该子页并升级为可点击列表（名称 + 许可证 + 项目主页 URL），点击经 `LocalUriHandler` 打开项目主页、失败显式报错 | 用户要求关于页开源许可改为 Licenses 独立页面，列表展示并点击跳转对应项目主页 |
