# 模块职责与依赖边界

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["architecture/modules"],"sources":["shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/YanamixApplication.kt","shared/data/src/commonMain/kotlin/me/paxton/yanamix/data/DataResources.kt","settings.gradle.kts","docs/adr/0008-stage-4-di-composition-boundary.md","docs/architecture/danmaku.md","docs/architecture/sync-center.md","docs/01-initial-project-structure.md","docs/initial-changes/2026-06-09-default-player-backend-mpv.md","docs/initial-changes/2026-06-29-danmaku-module-group.md","docs/initial-changes/2026-06-30-danmaku-compatible-provider.md","docs/initial-changes/2026-07-21-video-player-backend-mediamp.md"]} -->

本文件承接初始结构文档中仍有效的模块职责与依赖约束。旧目录树、include 草案、早期技术假设与修订记录保留在 [建设期原文](../01-initial-project-structure.md)，不再作为现行实现清单或开发顺序。原模块盘点核对基线为 `a443f9df`，当时仅查阅源码／构建声明，未运行 Gradle 或全仓依赖审计；下文容器与资源所有权已按当前源码同步，不据此补写运行验收。

## 模块身份与命名

- 实际显式 include 以 [settings.gradle.kts](../../settings.gradle.kts) 为准，依赖声明以各模块 build.gradle.kts 为准；不维护第二份手抄 include 总表。目录存在、项目被注册、功能已实现、平台已验收是不同事实。
- 当前三个 app 入口为 android-mobile、android-tv、desktop；普通业务按 feature 划分，手机/平板/TV 的呈现差异不另建同义 feature 副本。
- 当前显式注册 playback/video-player 的叶子模块，没有旧草案中的父模块显式 include；其父目录没有 tracked build.gradle.kts。Gradle 可以隐式创建父 project，不能据此声称父 project 不存在，也不恢复“先把业务合并到父模块”的建设期策略。
- 业务/角色名能独立成立时用 player、foundation 等名称；api/backend/resolver 等技术角色保留父前缀，如 video-player-api、playback-resolver。新模块有实际职责才创建，不生成空模板目录。
- commonMain/commonTest 承担共享逻辑与测试，desktop target 的 source set 为 desktopMain/desktopTest。Android source set/测试任务按当前 convention 与插件核对，不能复制早期 androidUnitTest 草案。
- 依赖版本集中于 version catalog，构建约定由 build-logic 管理；实际插件注册/引导依赖按各自构建文件核对，不把旧“所有版本一律只有一个文件”的口号当作已验证事实。Windows Gradle 执行和共享 daemon 保护见 [构建规范](../development/build.md)。

## 各层职责

| 层 | 负责 | 不负责 |
|---|---|---|
| app/* | Activity/窗口、平台初始化和正式构建的依赖装配选择，调用共享壳 | 外部 endpoint/DTO/HTTP 业务、媒体聚合、播放 URL 决策 |
| shared/domain | 业务实体、身份、查询和业务接口 | Compose、Ktor、SQLDelight、具体平台/播放器实现 |
| shared/data | Repository 实现、跨源 use case、会话/缓存/本地状态/设置编排 | 重复解析具体 datasource DTO、持有 Compose 渲染状态 |
| shared/data-testing | 测试专用的仓储、用例替身及其显式 DI 组合 | 进入应用生产依赖或作为缺失数据源时的默认装配 |
| shared/platform | 平台能力接口与 actual/adapter | feature 流程、媒体业务、具体 datasource 实现 |
| shared/app-shell | 根 DI 组合、导航与 app 状态、主题/语言/窗口输入注入、feature route 组合 | Emby endpoint/DTO/HTTP 实现 |
| shared/ui | foundation 组件/token/主题，adaptive 窗口输入策略，mediaselect 复用版本与轨道展示逻辑 | feature/data 业务及具体媒体源协议 |
| shared/feature | 功能的 route、holder、UI state 与界面 | 绕过 use case 直接操作具体 datasource/播放器 backend |
| shared/playback | datasource 播放协商结果到 PlayerMedia 的解析、播放会话与 reporting | 具体播放器后端和界面 |
| shared/video-player | 公共播放器 API、控制 UI、独立后端适配 | 具体媒体源协议、媒体业务与播放 URL 策略 |
| datasource/* | 外部协议、认证、DTO/mapper、能力差异 | UI/feature/播放器 backend |

功能范围与目录不等于所有能力已实现。旧表中的通知、下载服务、离线仓储、WebDAV local reporter 等是职责设想，不据此宣称生产可用。

## 依赖与装配：不能混淆两种关系

[DI 决定](../adr/0008-stage-4-di-composition-boundary.md) 明确：

- app 入口可依赖具体 datasource，仅选择公开 DI module 传入 app-shell；不能因此在 app 编写协议业务。
- app-shell 组合 data、platform API、feature 与 UI；data 通过 datasource-api 和 DI 获得 MediaDatasource。两者不能直接依赖 datasource:emby。
- 当前 app 构建也依赖具体播放器 backend 用于入口装配；这不授权普通 feature 引用 backend。
- 当前 app-shell 依赖两个弹幕 provider module 进行组合，data 依赖 danmaku-api；旧图中的“data → (DI) provider”是运行时注入关系，不是 data 的 Gradle 依赖边。弹幕不是 datasource:emby，不把媒体源 DI 禁止条款机械套成对所有插件装配的禁止。
- playback-testing 可以依赖 fake backend，为生产层测试提供工厂/fixture；不能把测试依赖误报为生产 resolver/session 依赖具体后端。审核 Gradle 声明时区分 main/test source set。
- [应用身份与测试依赖决定](../adr/81a5ba7b-dc75-47bc-a419-18e6a8413311-android-application-identity-and-test-dependencies.md)确定三个入口显式传入模块。生产容器不再绑定模拟播放历史仓储。数据测试支撑模块和假播放器仅通过测试配置或专用测试支撑模块引入，平台替身留在 app-shell 的 commonTest。诊断展示文字仅为兼容保留，不据此推断运行时实际绑定。

### 组合根与资源所有权

正式入口负责进程容器：Desktop 在组合外、Android mobile／TV 在 Application 中调用 app-shell 的 `createYanamixApplication`，`YanamixApp` 通过 `KoinContext` 消费已有容器。重组、播放器后端激活参数变化和 Activity 重建不重新执行 eager 单例启动；Activity 与页面回调不进入进程 module。测试／预览省略外部容器时，组合记忆并拥有独立容器，在被遗忘或放弃时关闭。

Koin 4.0.3 的 Module 内 `InstanceFactory` 保存单例值，不能假定复用 Module 对象就能隔离两个 Koin 容器。组合 helper 为每个容器复制 factories，保留定义、aliases、includes、scope 与 eager 成员及 `onClose` 回调；一个容器关闭不得释放另一个容器的实例。该实现使用当前锁定版本的 Koin 内部 API，升级时须复核这些行为。eager 初始化失败也须关闭已创建的容器资源，并保留原始失败及关闭失败。

持有工作者、driver、HTTP 客户端或平台监听器的单例须有明确 owner 与关闭入口，由其 DI 定义的 `onClose` 接入容器退出。`DataResources` 统一拥有数据后台 scope 与唯一生产 SqlDriver，先取消并等待工作者，再关闭仍可能被访问的 driver；SettingsRepository、同步器与队列观察器使用各自的子 scope，不取消调用方 scope。缓存仓储直接借用 DataResources 的刷新作用域，空闲时不额外挂接等待自身退出的长期 Job。Emby 与图标仓储的 HTTP owner 只关闭自身创建的 transport／client，不接管外部注入对象；Emby 共用受所有权保护的 transport，关闭与并发首次创建须协调，避免退出后迟到创建。这些接线不代表所有其他 HTTP 单例或外部 provider 的关闭都已核验。桌面播放器工厂在创建实例时取得引擎设置流，旧后端选择观察子作用域已随选择器移除。

有关闭先后关系的资源应聚合到 owner，不依赖 Koin 定义遍历顺序。平台日志资源先结束已接受的异步 append，再关闭并等待磁盘队列，具体保证与失败边界见[日志契约](../development/logging.md)；平台监听器与桌面退出路径见[平台能力](platform-capabilities.md)。容器进程生命周期不替代页面 Holder 的取消边界，后者按[导航契约](navigation.md)的根页代际与栈条目身份管理。

### 实现入口与内部协作

- `App.kt` 负责组合与页面身份。启动导航、全局主题、场景过渡和根页持有者分别由 `AppStartupNavigation.kt`、`AppTheme.kt`、`AppSceneTheme.kt` 和 `AppRootPageHolders.kt` 承接。功能路由见同包的 `App*Routes.kt`。侧栏服务器操作在 `AppSidebarServers.kt`，同步队列投影、反馈和面板在 `AppSyncShell.kt`。页面状态和作用域的创建时机仍遵循上面的组合根契约。
- `EmbyDatasource` 保留接口实现与客户端所有权。服务器、浏览、推荐、活动、搜索、详情和播放请求分别由同包的资源实现处理。鉴权入口在 `EmbyDatasourceRuntime.kt`，各端点请求字段见 `EmbyFields.kt`。不同集合即使只差一个字段也要按协议分别核实。API 和图片传输的设置见[请求与缓存](../development/data/request-cache-lifecycle.md)。
- `shared/platform/api` 的 `jvmMain` 为 Android 与桌面共享文件操作、日志追踪和日期格式化实现，各平台仍负责目录和服务装配。`datasource/emby` 的 `jvmMain` 提供两端共用的 OkHttp 引擎构造。日志契约继续归平台 API。
- 媒体年份、单集信息与继续观看的导航目标由领域层 `MediaItemContent.kt` 给出。卡片的本地化文字、图片优先级与格式化仍归 foundation。详情页、服务器管理、导航和播放浮层保留原入口。分集、时间轴、卡片和拖拽等具体实现查同包职责文件，时间轴的源码约束测试直接读取 `PlayerOverlayTimeline.kt`。

## 公共模型与协议边界

- ID 使用领域 value class 区分语义；时间用 Duration 或明确单位字段，不混用秒、毫秒、ticks 与百分比。null 表达真实缺失，不替代加载/错误/权限状态。
- domain 使用 DomainError/DomainResult，datasource-api 使用 DatasourceError/DatasourceResult，播放器 API 使用 PlayerError/PlayerResult；跨层边界显式映射，不把下层结果模型作为上层公共契约。PlaybackUseCase 组合非 domain 概念，归 data 而非 domain。

- 跨服媒体身份为 MediaRef(serverId, mediaId)，不能用裸 mediaId 替代；外部 id 使用通用领域类型，不把 Emby DTO/字段名上浮到 domain。判同和聚合编排归 data，具体规则见 [质量评估](../development/data/cross-server-evaluation.md) 与 [渐进聚合](../development/data/progressive-aggregation.md)。
- datasource-api 的浏览/搜索/详情返回 domain 模型，查询入参复用 domain；认证会话、能力、播放协商和上报的传输类型归 datasource-api。具体 DTO 在实现内部映射，不由 data 再解析。
- capability 或明确的 datasource-specific policy 表达能力差异，普通 feature 不散落按 Emby/Jellyfin/WebDAV 判断的协议分支。
- 用户态、成员关系和请求缓存遵守 [本地存储](../development/data/local-membership.md) 与 [请求契约](../development/data/request-cache-lifecycle.md)，不按旧初始图重建一套真相源。

## 播放器边界

- video-player-api 保持 Yanamix 自有 MediaPlayer/PlayerMedia/PlayerCapabilities 等契约，不暴露后端类型、native handle 或后端 typealias；API/UI 均不依赖具体 backend artifact。
- video-player-ui 可依赖 API、foundation、adaptive、mediaselect，不依赖 datasource/playback；feature/player 经 data 准备播放，再组合公共 API/UI 和独立弹幕 UI，不直接调用 resolver/session 或具体 backend。
- [统一播放器后端决定](../adr/822701f8-ee64-44fa-8934-ef0e9ee45cbb-mediamp-platform-players.md)退役了独立的 backend-mpv。MediaMP、Android Media3 与 Windows mpv 的平台适配归 video-player-backend-mediamp，入口注入画面与工厂。后端把能力映射到公共契约，不反向决定 domain/UI 模型。
- 新后端优先适配现有接口并更新组合根；若确实改变公共 capability/event/surface，必须显式审查契约及受影响消费者，不能承诺新增后端永远不需要调整任何上层。
- 旧结构文档引用的 04-playback-pipeline.md 并不存在；不伪造该文档或空模板。当前先按 [播放媒体与上报决定](../adr/0012-stage-5-playback-reporting-and-player-media-contract.md)、[播放能力边界](../adr/0015-stage-6-player-profile-and-device-profile-boundary.md) 追溯；涉及的未提取细则不因此失效。

## 特例与禁止边界

- domain 不反向依赖 data/feature/app，foundation 不依赖 data/feature，platform 不承载 feature/UI/datasource 实现；禁止依赖不能靠运行时注入措辞掩盖实际构建反向边。
- 普通业务不直接读 Android Context 或窗口 API；已明确接受的专用平台适配（例如 foundation 字体 expect/actual）按所属决定处理，不把旧绝对句解释为禁止所有非 platform 目录中的合法 actual。
- 弹幕 API/UI/provider 的许可、DTO、组合与注入规则见 [弹幕专题](danmaku.md)；同步中心唯一动作适配器与 SQL 状态源见 [同步中心专题](sync-center.md)。这些专题维护细则，本页不再复制字段总表。
- UI 形态、导航参数与路由归 [自适应](adaptive-ui.md) 和 [导航地图](navigation.md)；“server 是 app 状态”不等于所有带 serverId 的路由都非法，具体参数以导航契约为准。
- 不根据旧“Emby 完善后才做 Jellyfin/WebDAV”恢复阶段门禁。当前 settings 只显式 include Emby；新增源的优先级与范围由用户功能需求决定，职责边界仍须遵守。

## 初始结构提案的后续归属

2026-10-03在`756257a4`全文审定四份[播放器默认提案](../initial-changes/2026-06-09-default-player-backend-mpv.md)、[弹幕模块组提案](../initial-changes/2026-06-29-danmaku-module-group.md)、[兼容源提案](../initial-changes/2026-06-30-danmaku-compatible-provider.md)、[MediaMP并存提案](../initial-changes/2026-07-21-video-player-backend-mediamp.md)。其旧“初始结构最高优先级/Stage进入门禁”只属建设期制度；现规范在本页及相关专题，薄入口和历史正文不重新扩写。原已勾/未勾与目录/include/实际实现/平台验收分别记录。

- 六月默认mpv与七月MediaMP并存是两个时点；当前桌面选择策略归[播放契约](playback.md)。六月未勾的Stage 9 import/native扫描项不自动成为现行开发任务，也不能仅凭它声称已有全仓依赖门禁通过。
- MediaMP提案理由写API/UI等全不动，但同文Impact已列surface枚举、UI分流和注入透传；不沿前句保证零公共契约变化。其箭头链不能读成video-player-api依赖org.openani：实际vendor依赖属于backend-mediamp，API保持中立；新增后端仍按上述契约审查规则处理。旧“默认null/非破坏/零回归”是兼容意图，不等于所有调用/平台验证。
- 当前settings登记五个danmaku叶子模块（含compatible），由最初四模块提案扩展而来；data编排与feature挂载仍沿[弹幕契约](danmaku.md)。兼容源提案的API→platform箭头也不是实际构建边：danmaku-api只声明coroutines API，compatible自己直接依赖danmaku-api/platform/Ktor/Koin。真实Gradle边与DI注入关系不同，不据旧图补反向依赖。
- compatible目录、include和组合根已存在，原三个未勾Follow-up保留为历史观察，不自动勾选或重新创建模块。ADR-0032的现存完整文件为[兼容源决定](../adr/0032-dandanplay-compatible-provider.md)，不能因猜错同号文件名报缺失。GPL/LGPL/AGPL与“未复制源码”按各来源/制品分开，本批未读取外部代码或制品，不认证许可或分发条件。

## 修改与验证

修改模块或公共依赖时同时审查：真实 Gradle main/test 边、生产组合根、协议类型泄漏、资源/生命周期所有权及相关专题。重要取舍写 ADR；普通小改不必新建 Stage/提案套件。构建与代码若违反已接受边界，应报告差异，不因文档整理静默修代码或把现状自动升级为新规则。

本轮仅核对 settings 与 app/app-shell/data/playback/video-player/datasource 的项目依赖声明，并使用既有专题决定解释边界；不声称全部 feature/import 扫描通过，也不宣称所有目标平台都可运行。
