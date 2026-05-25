# Yanamix 阶段 2：基础 UI、App Shell 与假数据闭环 执行计划

本文基于 `docs/01-initial-project-structure.md`、`docs/02-development-order.md` 与已完成的阶段 1 契约层，指导 Yanamix 阶段 2「基础 UI、App Shell 与假数据闭环」开发。

## 1. 阶段目标

在阶段 1 已固定 `domain` / `datasource-api` / `platform-api` / `video-player-api` 四个核心契约的基础上，用**假数据**打通应用壳、导航和基础页面，产出一个**不连接任何真实服务器、不接真实播放器后端、不接真实平台能力**也能在 Android mobile 与 desktop 上启动并跑通主链路的可运行界面。

完成后应满足：

- Android mobile 和 desktop 能启动同一个 `shared/app-shell`。
- 不连接真实服务器，也能用假数据从媒体库进入详情、再进入播放页。
- 播放页使用 `video-player-backend-fake`，具备播放、暂停、进度推进、错误态展示。
- 所有真实接入点（Emby、MediaMP、平台能力、缓存）都通过 DI 以假实现占位，后续阶段按相同接口逐个替换，不改 feature。

本阶段的核心心智模型是**渐进替换**：

```
阶段 2：feature → shared/data(内存 fake repo) → domain
        feature/player → video-player-ui → MediaPlayer(由 video-player-backend-fake 注入)
        app-shell → platform-api(内存 fake)
阶段 3：替换 platform-api 的 fake 为真实 platform/android、platform/desktop
阶段 4/5：替换 shared/data 的 fake 为真实 datasource/emby + resolver + session 编排
阶段 6：替换注入的 fake player 为 video-player-backend-mediamp
```

每一次替换只动 DI 装配与被替换模块，不动 feature、UI、契约。

## 2. 当前项目基线

阶段 1 完成后假定如下：

- 已独立编译的契约模块：`:shared:domain`、`:datasource:datasource-api`、`:shared:platform:api`、`:shared:video-player:video-player-api`。
- `:datasource:emby` 占位实现已适配 `MediaDatasource`，仍不接真实 HTTP/DTO。
- `domain` 已有最小媒体/服务器/用户/播放历史/下载任务模型、查询分页类型、repository 契约、`DomainError`/`DomainResult`。
- `datasource-api` 浏览/详情/搜索返回 domain model，仅播放协商/认证/能力/进度上报用自有类型。
- `video-player-api` 已有 `MediaPlayer`、`PlayerMedia`、`PlayerState`、`PlayerEvent`、`PlayerCommand`、最小 `PlayerCapabilities`、`PlayerSurface`、`PlayerError`。
- `:shared:data`、`:shared:app-shell`、`:app:*`、`:shared:platform:android`、`:shared:platform:desktop` 模块已存在（阶段 0 迁移产物），但仅为骨架/空实现。

当前缺口（阶段 2 要补的模块）：

- `:shared:ui:foundation`、`:shared:ui:adaptive`、`:shared:ui:mediaselect` 尚未建立或仍为空。
- `:shared:video-player:video-player-backend-fake`、`:shared:video-player:video-player-ui` 尚未 include / 建立。
- `:shared:feature:*`（server-management、library、search、details、player、settings、diagnostics）尚未建立（无 auth/home：登录为 server-management 弹窗、首页并入 library；Splash 归 app-shell）。
- `shared/data` 还没有任何（哪怕是 fake 的）repository 实现，无法驱动 UI。
- `app/android-mobile`、`app/desktop` 还没有真正把 `app-shell` 接起来运行。
- Compose Multiplatform、Koin、Coil 等 UI/DI 运行时依赖尚未在任何模块启用。

## 3. 开发边界

### 3.1 本阶段要做

- 建立 `shared/ui/foundation`：主题、颜色、排版、基础控件、加载/错误/空状态组件。
- 建立 `shared/ui/adaptive`：`LayoutProfile`、`InputProfile`、窗口尺寸与输入策略的**最小**模型。
- 建立 `shared/ui/mediaselect`：音轨/字幕/清晰度选择的复用 UI 块。
- 建立 `shared/video-player/video-player-backend-fake`：commonMain 内存假播放器，用协程模拟进度推进。
- 建立 `shared/video-player/video-player-ui`：播放控制层 UI，接 `MediaPlayer` 抽象（由 fake backend 注入）。
- 在 `shared/data` 中实现内存 fake repository 与最小 `PlaybackUseCase` facade（含 fake 实现），驱动页面。
- 建立 `shared/app-shell`：启动判定（Splash → 有/无 Server 分流）、根导航、登录态切换、主题/窗口/输入 profile 注入、feature route 组合、阶段 2 DI 装配。
- 建立 7 个最小 feature 页面：server-management、library、search（预留）、details、player、settings、diagnostics（登录为 server-management 内弹窗、无独立 auth；首页并入 library；Splash 归 app-shell）。导航结构见 `docs/architecture/01-navigation-map.md`。
- 在 `app/android-mobile`、`app/desktop` 做**最小入口接线**：启动并展示 `app-shell`。
- 引入并在 version catalog 注册 Compose Multiplatform、Koin、Coil、（可选）导航方案等运行时依赖。
- 做依赖边界人工检查与一条假数据主链路冒烟。

### 3.2 本阶段不做

- 不接真实 Emby HTTP、不引入 Emby/Jellyfin/WebDAV DTO、不接 Ktor。
- 不实现 MediaMP、MPV、VLC、Media3 等真实播放器后端（播放页只用 `video-player-backend-fake`）。
- 不实现真实平台能力（Android/desktop 的 storage、network、notification 等），平台能力一律用内存 fake；真实实现是阶段 3。
- 不实现 `shared/data` 的真实编排（datasource + resolver + session），阶段 2 的 data 只有内存 fake；真实编排是阶段 4/5。
- 不引入 SQLDelight、本地缓存、下载执行器。
- 不做真实搜索功能（按 02，search 随真实数据在阶段 4 接入）；阶段 2 只建立 `SearchRoute` / `SearchScreen` 空壳与导航入口。
- 不做 Android TV 焦点/遥控器体验、tablet 专属布局策略（入口在阶段 3，体验深化在阶段 8）。
- 不做完整国际化与 accessibility（阶段 8）；阶段 2 只搭好 composeResources 机制并放最小文案。
- 不向服务器上报真实进度（fake session 仅在内存推进）。

## 4. 总体设计约束

- **UI 不按平台拆。** feature 与 UI 模块目录里不出现 phone/tablet/tv/desktop 分叉；形态差异只通过 `LayoutProfile` / `InputProfile` 与局部 layout policy 处理。
- **`video-player-ui` 不依赖任何后端。** 它只依赖 `video-player-api`、`ui/foundation`、`ui/adaptive`、`ui/mediaselect`；只面向 `MediaPlayer` 抽象，fake backend 由上层 DI 注入，UI 里不出现 `video-player-backend-*`、datasource、playback 模块。
- **`feature/player` 不直接碰播放管线。** 不依赖 `playback-resolver`/`playback-session`/`datasource:*`/任何播放器后端；统一通过 `shared/data` 暴露的 `PlaybackUseCase` 拿到就绪 `PlayerMedia`。
- **`ui/foundation` 不依赖 feature 或 data。** 它是被依赖方，只放原子组件、设计 token、主题。
- **假实现集中在 DI 装配处，可被同接口替换。** fake repo / fake platform / fake player 都实现阶段 1 的契约接口，替换时不动 feature 与 UI。
- **设计 token 保持最小但要成体系。** 颜色、排版、间距用语义化 token（如 `colorSurface`、`spacingM`），不在组件里散落硬编码值；丰富视觉风格留待后续，但 token 入口现在就立好。
- **加载/错误/空状态是一等公民。** 列表、详情、播放页都要能表达 loading / error / empty，假数据闭环必须能演示这三态加正常态。
- **依赖版本只走 `libs.versions.toml`。** Compose、Koin、Coil、导航等新依赖只在 version catalog 注册一次。
- **库选型决策落 ADR，不在计划里硬绑。** 导航方案（如 Compose Navigation Multiplatform / Decompose / Voyager）与 feature 状态持有方案（如 KMP `ViewModel` / 自建 `StateHolder` + `StateFlow`）请各记一条 ADR；本计划只约定架构角色（app-shell 持有根导航、feature 暴露 route 与入口 Composable、状态以 `StateFlow` 暴露 UI state），不绑定具体库。
- 错误显式表达，不伪造成功；不引入无依据的固定超时、重试、截断、静默兜底。

## 5. 开发顺序

### 5.1 `settings.gradle.kts` include 与模块骨架

目标：先让阶段 2 需要的模块在 Gradle 9 下存在且能空编译（被 include 的目录缺失会直接构建失败）。

任务：

- 确保以下模块已 include，且目录与最小 `build.gradle.kts` 存在（阶段 0/1 若已建空模块则只需后续填充）：

```kotlin
include(
    ":shared:ui:foundation",
    ":shared:ui:adaptive",
    ":shared:ui:mediaselect",

    ":shared:video-player:video-player-backend-fake",
    ":shared:video-player:video-player-ui",

    ":shared:feature:server-management",
    ":shared:feature:library",
    ":shared:feature:search",
    ":shared:feature:details",
    ":shared:feature:player",
    ":shared:feature:settings",
    ":shared:feature:diagnostics",
)
```

- 无独立 `auth` 模块：登录为 `server-management` 内的弹窗。无独立 `home` 模块：首页并入 `library`。`Splash` 启动页归 `app-shell`。导航结构见 `docs/architecture/01-navigation-map.md`。
- `:shared:feature:search` 本阶段先 include 为空壳/预留（导航栏顶层之一）；真实搜索在阶段 4。
- 在 `libs.versions.toml` 注册阶段 2 新依赖别名：Compose Multiplatform、Koin（core + compose）、Coil 3、（按 ADR 决策）导航库、（可选）协程测试与 Compose UI test。
- 为 Compose / UI 模块准备 convention：确认 `yanamix.compose.multiplatform` convention 可用，UI 模块 `plugins { id("yanamix.kotlin.multiplatform"); id("yanamix.compose.multiplatform") }`。

UI 模块最小 `build.gradle.kts` 示意：

```kotlin
plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.ui.foundation"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }
}
```

完成标准：

- `./gradlew projects` 能看到上述新模块。
- `./gradlew build` 在空/最小实现下通过。
- 新增依赖均来自 `libs.versions.toml`，无硬编码版本。

### 5.2 `shared/ui/foundation`

目标：建立跨 feature 的设计基线与基础组件，作为所有页面的地基。

建议结构：

```text
shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/
├── theme/
│   ├── YanamixTheme.kt
│   ├── Color.kt
│   ├── Typography.kt
│   └── Dimens.kt
├── component/
│   ├── YanamixButton.kt
│   ├── YanamixCard.kt
│   ├── MediaPoster.kt
│   └── SectionHeader.kt
├── state/
│   ├── LoadingState.kt
│   ├── ErrorState.kt
│   └── EmptyState.kt
└── image/
    └── AsyncMediaImage.kt
```

任务：

- 定义语义化设计 token：颜色、排版、间距/圆角（`Color.kt` / `Typography.kt` / `Dimens.kt`），并由 `YanamixTheme` 统一提供（支持浅色/深色基础切换即可）。
- 基础控件：按钮、卡片、媒体海报卡、分区标题等最小集合。
- 三态组件：`LoadingState`、`ErrorState`（含重试回调入口）、`EmptyState`。
- 异步图片组件 `AsyncMediaImage`：用 Coil 3 加载 `MediaImage` 的 URL；阶段 2 用 fake/占位 URL，加载失败要落到占位图而非崩溃。
- 把阶段 0 模板/app-shell 里现有的基础 `MaterialTheme` 包装迁移进 `YanamixTheme`，让主题入口统一收口到 foundation，app-shell 不再自带主题。

设计要求：

- 只依赖 Compose、Coil；**不**依赖 feature、data、video-player、平台实现。
- 组件接受 domain model 或纯 UI 参数，不接受 datasource/DTO 类型。
- 颜色/排版/间距通过 token 取用，组件内不硬编码具体色值与尺寸。
- **Coil 只允许出现在本模块的 `AsyncMediaImage` 组件内部。** feature 与 `video-player-ui` 永远通过 `AsyncMediaImage` 加载图片，禁止直接依赖 `coil-compose` 或直接 import Coil API。这样 Coil 也是可换的。

完成标准：

- `./gradlew :shared:ui:foundation:build` 通过。
- 可在 Compose Preview 中渲染按钮、海报卡、三态组件。

### 5.3 `shared/ui/adaptive`

目标：建立窗口与输入策略的**最小**模型，让同一套 feature 在不同形态下选择布局，而不分叉目录。

建议结构：

```text
shared/ui/adaptive/src/commonMain/kotlin/me/paxton/yanamix/ui/adaptive/
├── LayoutProfile.kt
├── InputProfile.kt
├── WindowSizeClass.kt
└── AdaptiveScaffold.kt
```

任务：

- `WindowSizeClass`：紧凑/中等/扩展三档窗口尺寸枚举（基于宽度断点）。
- `LayoutProfile`：由窗口尺寸推导的布局档（如 单栏 / 列表+详情双栏 / 大屏栅格）。
- `InputProfile`：触摸 / 指针(鼠标键盘) / 遥控器(D-pad) 输入档枚举。
- `AdaptiveScaffold` 或等价 helper：把 `LayoutProfile`/`InputProfile` 通过 CompositionLocal 注入子树，feature 据此选布局。

设计要求：

- 本阶段只给最小可用模型，**不**穷尽所有设备策略；详细的 tablet/TV/desktop 策略推迟到阶段 8（详见 `docs/architecture/03-adaptive-ui.md`，该文档此时只放最小模型说明）。
- 输入档真正的差异化交互（遥控器焦点、键盘快捷键）阶段 8 再深化；阶段 2 只把档位模型与注入通道立好。
- 只依赖 Compose 与 `ui/foundation`（如需 token），不依赖 feature/data。

完成标准：

- `./gradlew :shared:ui:adaptive:build` 通过。
- 同一 Composable 在不同 `WindowSizeClass` 下能选择不同布局分支（可用 Preview 演示）。

### 5.4 `shared/ui/mediaselect`

目标：抽出音轨/字幕/清晰度选择的复用 UI 块，供 `feature/player` 与 `video-player-ui` 共用。

任务：

- 定义选择面板 Composable：列出可选音轨、字幕轨、清晰度/播放源变体，并回调选择事件。
- 入参使用 `video-player-api` 的轨道模型（`PlayerAudioTrack` / `PlayerSubtitleTrack` / `PlayerVideoTrack` 等）与当前选择状态。
- 阶段 2 用 fake player 暴露的假轨道列表驱动。

设计要求：

- 依赖 `video-player-api`（轨道类型）与 `ui/foundation`（控件/主题）。
- **不**依赖任何播放器后端、datasource、playback、feature。

完成标准：

- `./gradlew :shared:ui:mediaselect:build` 通过。
- 面板能从一组假轨道渲染并回传选择。

### 5.5 `shared/video-player/video-player-backend-fake`

目标：提供纯 commonMain 的内存假播放器，作为阶段 2 联调与测试的默认 `MediaPlayer` 实现。

任务：

- 在 `settings.gradle.kts` include `:shared:video-player:video-player-backend-fake`。
- 实现 `MediaPlayer`，覆盖完整生命周期命令：`load`、`play`、`pause`、`stop`、`seek`、`release`。
- 明确状态语义（这些不变量直接作为单测断言）：
  - 只在 `Playing` 状态用协程按真实时间推进 position（可配置时长与倍速）。
  - `pause` 后停止推进并保留当前位置。
  - `stop` / `release` 后状态明确（已停止 / 已释放），不残留推进协程。
- 通过 `StateFlow` 暴露 `PlayerState`、通过 `Flow` 暴露 `PlayerEvent`。
- 暴露一组假轨道（音轨/字幕/清晰度）供 mediaselect 联调。
- 提供显式“触发错误”的入口，便于演示 `PlayerError` 错误态。
- surface 绑定只返回 fake handle 或明确 unsupported，不引入任何平台类型。
- 实现 `MediaPlayerFactory`（fake 版），供 DI 注入。
- 若阶段 1 在 commonTest 写过临时 fake player，将其合并/提升到本模块，避免两份。

设计要求：

- 只依赖 `video-player-api` 与 Kotlin stdlib/coroutines。
- **不**引入任何真实播放器、平台、UI 依赖。

完成标准：

- `./gradlew :shared:video-player:video-player-backend-fake:build` 通过。
- fake player 能在单测中完成 load → play → 进度推进 → pause(保留位置) → seek → stop → release，并能发出错误事件。

### 5.6 `shared/video-player/video-player-ui`

目标：建立播放控制层 UI，先接 fake player，验证“能播、能控、能显错”。

任务：

- 播放控制 UI：播放/暂停按钮、进度条（拖动 seek）、时间显示、缓冲态指示、退出回调。
- 完整呈现播放器 UI 状态：loading、playing、paused、completed、error（每种都要有对应视觉）。
- 组合 `ui/mediaselect` 的音轨/字幕/清晰度面板。
- 只**观察并命令**传入的 `MediaPlayer`（`video-player-api` 抽象）：读 `PlayerState`/`PlayerEvent` 渲染，把用户操作转成 `PlayerCommand`。**自身绝不创建 `MediaPlayer`**——播放器由上层经 `MediaPlayerFactory` 注入。
- 控制层布局按 `InputProfile` 预留 touch/pointer/remote 差异入口（具体差异化阶段 8 深化）。

设计要求：

- 依赖 `video-player-api`、`ui/foundation`、`ui/adaptive`、`ui/mediaselect`。
- **禁止**依赖任何具体 backend artifact、datasource 或 playback 模块；只面向 `MediaPlayer` 抽象。

完成标准：

- `./gradlew :shared:video-player:video-player-ui:build` 通过。
- 在 Preview/宿主页面中接 `video-player-backend-fake`，可播放、暂停、拖动进度、展示错误态。
- 保持 backend-independent：UI 不创建播放器、不 import 任何 `video-player-backend-*` 模块。

### 5.7 `shared/data`：阶段 2 假实现

目标：让 feature 有数据可用，同时把“真实接入点”收口到可替换的接口背后。

任务：

- 在 `shared/data` 实现 domain repository 接口的**内存 fake**：
  - `ServerRepository`（fake：内存维护若干假服务器、假登录态切换）。
  - `MediaRepository`（fake：返回假媒体库、假媒体库分组（library 首页区块）、假详情、假剧集列表；能模拟 loading/error/empty）。fake `MediaItem` 必须使用 `MediaRef`，fake `MediaDetail` 必须包含至少一组通用 `externalIds`，不得出现 Emby `ProviderIds` 原始字段名。
  - `PlaybackHistoryRepository`（fake：内存 resume 位置与 watched 状态）。
- 定义并实现最小 `PlaybackUseCase` facade（feature/player 的稳定入口）：
  - 接口本阶段在 `shared/data` 引入（按 01 定位，PlaybackUseCase 属于 data，不放 domain）。
  - fake 实现：根据请求返回一个就绪的假 `PlayerMedia` 与会话句柄；进度/结束仅在内存推进。
  - 形态保持最小（如 `prepare(request): DomainResult<PreparedPlayback>` + 进度/结束入口），真实实现在阶段 5。
- 提供一个阶段 2 的 fake DI 模块（如 `dataFakeModule`），集中装配上述 fake，供 app-shell 组合。

设计要求：

- 阶段 2 的 `shared/data` 只依赖 `shared/domain`（与 `video-player-api`，因为 `PlayerMedia` 在该层产出）。
- **不**依赖 datasource、resolver、session、平台实现（这些在阶段 4/5 接入并替换 fake 内部实现，接口不变）。
- fake 返回的全部是 domain model / `PlayerMedia`，不出现任何 DTO。

完成标准：

- `./gradlew :shared:data:build` 通过。
- fake repo 能被 feature 状态持有者消费，能演示三态；fake `PlaybackUseCase` 能产出可交给 fake player 的 `PlayerMedia`。

### 5.8 `shared/app-shell`

目标：把各模块装配成一个可启动的应用壳。

任务：

- 根导航：注册各 feature route，并实现启动判定与登录态切换——Splash 判定后，无 `Server` → `server-management`（含登录弹窗）；有 `Server` → 上次激活 Server 的 `library`。导航栏顶层为 `server-management` / `library` / `search` / `settings`（详见 `docs/architecture/01-navigation-map.md`）。
- 主题与 profile 注入：注入 `YanamixTheme`、`LayoutProfile`/`InputProfile`（由当前窗口尺寸与输入推导）。
- DI 组合根（Koin）：装配阶段 2 的 fake —— `dataFakeModule`、platform-api 的内存 fake（`TokenStore`/`SettingsStore` 等）、`MediaPlayerFactory` 注入 `video-player-backend-fake`。
- 暴露根 Composable（如 `YanamixApp()`），供 `app/*` 调用。

设计要求：

- 依赖 `shared:feature:*`、`shared:ui:adaptive`（及组合所需的 data/平台 fake 装配）。
- app-shell 负责“装配与导航”，不承载具体业务页面逻辑（那是各 feature 的事）。
- 平台能力此处用内存 fake；阶段 3 用真实 `platform/android`、`platform/desktop` 替换这部分装配，app-shell 结构不变。

完成标准：

- `./gradlew :shared:app-shell:build` 通过。
- `YanamixApp()` 能在宿主中渲染并完成未登录 ↔ 已登录的根导航切换。

### 5.9 最小 feature 页面（7 个）

目标：用假数据建立可运行的页面与主链路。每个 feature 自带 route、状态持有者、UI state、Composable，内部按 `LayoutProfile`/`InputProfile` 选布局，不按平台拆目录。屏幕与跳转以 `docs/architecture/01-navigation-map.md` 为准（无独立 auth/home：登录是 server-management 弹窗，首页并入 library；Splash 归 app-shell）。

每个 feature 建议结构（以 library 为例）：

```text
shared/feature/library/src/commonMain/kotlin/me/paxton/yanamix/feature/library/
├── LibraryRoute.kt          # 路由 + 入口 Composable
├── LibraryStateHolder.kt    # 状态持有者，暴露 StateFlow<LibraryUiState>
├── LibraryUiState.kt        # UI state（含 loading/error/empty/数据）
└── LibraryScreen.kt         # 纯展示 Composable
```

各 feature 阶段 2 范围：

- `server-management`：服务器列表 / 添加服务器 UI；**登录在本页弹窗输入**（无独立 auth 页）；展示 fake server 并**明确标注当前为假数据源**；“连接测试”走 fake 成功，不做真实连接。是导航栏顶层之一，也是无 Server 时 Splash 的落点。
- `library`：主区域起点（**兼首页**，无独立 home）；从 fake `MediaRepository` 取假媒体库/分组并渲染，按 `LayoutProfile` 切换列表/双栏/栅格；能演示 loading/error/empty；点击媒体进入 details。
- `search`：**阶段二预留**，先做空壳（导航栏顶层之一）；选择结果进入 details 的链路待阶段 4 接真实搜索后打通。
- `details`：假详情信息 + 剧集列表（系列）；“播放”按钮进入 player。
- `player`：通过 `PlaybackUseCase` 拿到假 `PlayerMedia`，把 `video-player-backend-fake` 注入的 `MediaPlayer` 交给 `video-player-ui`；处理退出、错误弹窗、（占位的）下一集。
- `settings`：基础设置 UI（主题切换等），读写 fake `SettingsStore`；提供进入 diagnostics 的入口。
- `diagnostics`：展示当前 fake data / fake player / adaptive profile 等运行态，**作为“确认没有接真实 Emby 与 MediaMP”的自检面板**，而不只是开发日志。

设计要求：

- feature 依赖 `shared:data`、`shared:domain`、`shared:ui:foundation`、`shared:ui:adaptive`；`feature/player` 额外依赖 `video-player-api`、`video-player-ui`。
- feature **不**直接依赖 datasource、playback、播放器后端、平台实现。
- UI 只消费 domain model 或 feature UI state，不消费 DTO。
- 状态持有者以 `StateFlow` 暴露 UI state；具体 ViewModel/状态库方案按 ADR。

完成标准：

- 各 `:shared:feature:*:build` 通过。
- 假数据下 library → details → player 链路可走通；player 能播放/暂停/进度推进/显错；无 Server 时经 server-management 弹窗登录可进入 library。

### 5.10 `app/android-mobile`、`app/desktop` 最小入口接线

目标：让两端真正启动 `app-shell`。本阶段只做最小接线，平台能力仍是 fake。

任务：

- `app/android-mobile`：Activity 中 `setContent { YanamixApp() }`；manifest 最小可启动配置。
- `app/desktop`：Compose Desktop `application { Window { YanamixApp() } }`；窗口标题与最小尺寸。
- 两端启动同一个 `app-shell`，注入相同的阶段 2 fake DI（差异仅在窗口/平台外壳）。
- `app/android-tv` 本阶段不接线（入口在阶段 3，体验在阶段 8）。

设计要求：

- `app/*` 仍然只做入口与装配，不承载业务/共享 UI。
- 真实平台能力注入留到阶段 3；阶段 2 两端都用内存 fake platform-api。

完成标准：

- `./gradlew :app:android-mobile:assembleDebug`（或等价）可产出可安装包并启动到 app-shell。
- `./gradlew :app:desktop:run`（或等价）能启动桌面窗口并展示 app-shell。

## 6. 模块依赖方向

阶段 2 激活后的依赖方向（01 全量方向的子集）：

```text
app/android-mobile, app/desktop
  -> shared:app-shell
  -> (阶段 2) platform-api 内存 fake 装配   # 阶段 3 换真实 platform/android|desktop

shared:app-shell
  -> shared:feature:*
  -> shared:ui:adaptive
  -> shared:data            # 仅为装配 fake DI
  -> shared:video-player:video-player-api            # MediaPlayerFactory 抽象类型
  -> shared:video-player:video-player-backend-fake   # 仅在 DI 装配处注入 fake 实现

shared:feature:*
  -> shared:data
  -> shared:domain
  -> shared:ui:foundation
  -> shared:ui:adaptive

shared:feature:player
  -> shared:data
  -> shared:video-player:video-player-api
  -> shared:video-player:video-player-ui

shared:video-player:video-player-ui
  -> shared:video-player:video-player-api
  -> shared:ui:foundation
  -> shared:ui:adaptive
  -> shared:ui:mediaselect

shared:ui:mediaselect
  -> shared:video-player:video-player-api
  -> shared:ui:foundation

shared:video-player:video-player-backend-fake
  -> shared:video-player:video-player-api

shared:data            # 阶段 2 fake 形态
  -> shared:domain
  -> shared:video-player:video-player-api   # PlaybackUseCase 产出 PlayerMedia

shared:ui:foundation, shared:ui:adaptive
  -> (Compose / Coil，无 feature/data 依赖)
```

关键约束（正向表述）：具体 fake player 只在 `shared/app-shell` 装配处通过 `MediaPlayerFactory` 抽象注入；`feature/player` 与 `video-player-ui` 都不依赖 `video-player-backend-fake`；fake data 统一放在 `shared/data`，feature 只依赖 data facade。

禁止（应在人工检查、后续在阶段 9 由 detekt/CI 强制）：

- `shared:video-player:video-player-ui` 依赖任何 `video-player-backend-*`、datasource 或 playback 模块。
- `shared:feature:player` 直接依赖 `playback-resolver`/`playback-session`/`datasource:*`/任何播放器后端。
- `shared:feature:*` 直接依赖 `datasource:*` 或 Emby/DTO 类型。
- `shared:ui:foundation` 依赖 `shared:feature:*` 或 `shared:data`。
- 任何阶段 2 模块出现 `import org.openani.mediamp`、`io.ktor`、`app.cash.sqldelight`。
- feature/UI 模块直接读取 Android `Context` 或 desktop window API（应通过 platform-api，且阶段 2 用 fake）。
- `shared:feature:*` 依赖 `koin-core` / `koin-compose`；依赖通过构造/入口注入，禁止在 Composable 或 StateHolder 中调用 Koin `get()` / `inject()` / `koinInject()`。Koin 只待在 app-shell（组合根）和各层的 Koin module 定义中，feature 不感知 DI 框架。
- `shared:feature:*` 和 `shared:video-player:video-player-ui` 直接依赖 `coil-compose` 或直接 import Coil API；图片加载统一通过 `ui/foundation` 的 `AsyncMediaImage`。
- 任何模块在 `build.gradle.kts` 硬编码版本号。

## 7. 建议提交拆分

建议分约 10 个小提交，便于 review：

1. `settings`: include 阶段 2 模块 + 注册 Compose/Koin/Coil 等依赖别名 + 模块骨架空编译。
2. `ui-foundation`: theme、tokens、基础控件、三态、异步图片。
3. `ui-adaptive`: 最小 LayoutProfile/InputProfile/WindowSizeClass + 注入 helper。
4. `ui-mediaselect`: 音轨/字幕/清晰度选择面板。
5. `video-player-backend-fake`: 内存 fake player + factory。
6. `video-player-ui`: 播放控制 UI，接 fake player + mediaselect。
7. `data-fake`: 内存 fake repository + 最小 PlaybackUseCase + fake DI 模块。
8. `app-shell`: 根导航、登录态切换、主题/profile 注入、Koin 组合根。
9. `features`: 7 个 feature 页面（可按 library/details/player 主链路优先，其余其次）。
10. `app-entries`: android-mobile / desktop 最小入口接线 + 主链路冒烟。

导航方案与状态持有方案的 ADR 建议随第 8、9 提交一并记录。

## 8. 验证计划

### 8.1 构建验证

```bash
./gradlew :shared:ui:foundation:build
./gradlew :shared:ui:adaptive:build
./gradlew :shared:ui:mediaselect:build
./gradlew :shared:video-player:video-player-backend-fake:build
./gradlew :shared:video-player:video-player-ui:build
./gradlew :shared:data:build
./gradlew :shared:app-shell:build
./gradlew build
```

### 8.2 运行与冒烟（手动）

- 启动 `app/desktop` 与 `app/android-mobile`，确认 Splash 后都进入同一个 `app-shell`。
- 走主链路：（无 Server 时经 `server-management` 弹窗 fake 登录）→ `library` → 点击进入 details → 点击播放 → player 页用 fake player 播放/暂停/拖动进度。
- 触发 fake player 错误入口，确认 player 页展示错误态。
- 在 library/details 触发 fake 的 loading/error/empty，确认三态组件正确呈现。
- 从导航栏在 server-management / library / search / settings 之间切换，确认 ServerManagement 经导航栏可达（不经设置页）。
- 切换窗口尺寸（desktop 拉伸窗口 / Android 旋转或分屏），确认 `LayoutProfile` 切换不崩、不分叉。

### 8.3 测试验证

补充轻量 common test，重点是状态流转与 UI 可组合，不追求像素级：

- feature 状态持有者：给定 fake repo，`StateFlow<UiState>` 能从 loading → 数据 / error / empty 正确流转。
- `PlaybackUseCase`(fake)：`prepare` 能返回就绪 `PlayerMedia` 与会话句柄。
- `video-player-backend-fake`：play/pause/seek/stop 与进度推进、错误事件。
- 可选：对主链路关键 Composable 做一条 smoke 级别的 Compose UI test（截图/快照测试留到阶段 9）。

```bash
./gradlew :shared:data:allTests
./gradlew :shared:video-player:video-player-backend-fake:allTests
./gradlew :shared:feature:library:allTests
./gradlew :shared:feature:player:allTests
```

### 8.4 依赖边界人工检查

阶段 2 仍以人工/临时命令检查（完整 detekt rule 在阶段 9）。在 `shared/ui/*`、`shared/video-player/video-player-ui`、`shared/feature/*`、`shared/data` 下检查：

```bash
rg -n "org\.openani\.mediamp|io\.ktor|app\.cash\.sqldelight" shared/ui shared/video-player/video-player-ui shared/feature shared/data
rg -n "video-player-backend|datasource|playback-resolver|playback-session" shared/video-player/video-player-ui
rg -n "emby|jellyfin|webdav" shared/feature shared/ui
rg -n "androidx\.activity|java\.awt|androidx\.compose\.ui\.window\.Window" shared/feature shared/ui   # 平台/窗口 API 不应出现在 feature/ui
```

并确认 `ui/foundation` 不 import 任何 `feature` 或 `data` 包。

### 8.5 保护逻辑检查（人工复核，非硬性归零）

把 02 与第 4 节“不加无依据的超时/重试/截断/静默兜底”落成一条可扫描清单：列出命中点逐一过一遍，确认每个 `timeout`/`retry`/截断/兜底都有明确依据，且没有 `catch` 把错误静默吞掉（错误应显式表达或上抛）。

```bash
rg -n "timeout|Timeout|retry|Retry|truncate|Truncate|fallback|Fallback" shared datasource
rg -n "catch\s*\(" shared datasource   # 逐个确认无静默吞错
```

注意：`catch` 与超时本身并非错误，正常的错误处理可以保留。这条检查的作用是“拉清单人工过一遍”，**不是要求计数为零**——只要每处都有依据、不静默兜底即可。

## 9. 阶段完成标准

- `shared/ui/foundation`、`ui/adaptive`、`ui/mediaselect`、`video-player-backend-fake`、`video-player-ui`、`data`(fake)、`app-shell` 与 7 个 feature 均能编译。
- Android mobile 与 desktop 启动同一个 `app-shell`（Splash → 有/无 Server 分流正确）。
- 不连真实服务器，假数据下主链路走通：library → details → player（无 Server 时先经 server-management 弹窗登录进入 library；search 预留后同理 search → details → player）。
- player 页用 `video-player-backend-fake`，具备播放、暂停、进度推进、错误态展示。
- 列表/详情/播放页能演示 loading / error / empty 三态。
- 所有真实接入点（Emby、MediaMP、平台能力）均以 fake 经 DI 注入，可同接口替换。
- 依赖边界人工检查无 backend/datasource/playback/平台 API 越界；保护逻辑清单已人工过一遍。
- 未引入 Ktor、MediaMP、SQLDelight、真实平台实现；search 仅预留空壳（不接真实搜索），未做 TV/平板专属体验。
- `./gradlew build` 通过，或仅存在与阶段 2 无关且已记录的既有问题。
- desktop 实际启动验证通过；如无法验证 Android 实机，至少 `assembleDebug` 通过并明确说明。

## 10. 进入阶段 3 前检查清单

进入「平台能力实现」前，确认：

- [ ] 阶段 2 全部新模块已 include，目录与 `build.gradle.kts` 齐备。
- [ ] `ui/foundation` 已有主题、设计 token、基础控件、loading/error/empty 三态、异步图片组件。
- [ ] `ui/adaptive` 已有最小 `WindowSizeClass`/`LayoutProfile`/`InputProfile` 与注入通道。
- [ ] `ui/mediaselect` 已有音轨/字幕/清晰度选择面板，依赖仅 `video-player-api` + `ui/foundation`。
- [ ] `video-player-backend-fake` 实现 `MediaPlayer`，可模拟进度与错误。
- [ ] `video-player-ui` 接 fake player 可控可显错，且不依赖任何 backend/datasource/playback。
- [ ] `shared/data` 有内存 fake repository 与最小 `PlaybackUseCase`(fake)，且仅依赖 `domain`(+`video-player-api`)。
- [ ] `app-shell` 完成启动判定（Splash → 有/无 Server 分流）、根导航、登录态切换、主题/profile 注入、Koin 组合根（装配全部 fake）。
- [ ] 7 个 feature 页面建立，主链路 library→details→player 可用；无 Server 时经 server-management 弹窗登录进入 library 可用；ServerManagement 经导航栏可达。
- [ ] `app/android-mobile`、`app/desktop` 最小入口能启动 app-shell。
- [ ] `./gradlew build` 通过；构建/运行冒烟通过。
- [ ] 依赖边界人工检查通过（无 MediaMP/Ktor/SQLDelight、无 backend/datasource/playback/平台 API 越界；feature 不依赖 koin/coil）。
- [ ] 导航方案与 feature 状态持有方案已各记一条 ADR。
- [ ] platform-api 当前由内存 fake 装配——已确认这是阶段 3 待替换点（替换只动 app-shell DI 装配与 platform 实现）。
