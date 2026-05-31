# Yanamix 阶段 3：平台能力实现开发计划

本文基于 `docs/01-initial-project-structure.md`、`docs/02-development-order.md`、`docs/stage-2-ui-shell-fakeloop-plan.md` 与阶段 2 已完成状态，指导 Yanamix 阶段 3「平台能力实现」开发。

## 1. 阶段目标

阶段 3 的目标是把阶段 2 中由 `shared/app-shell` 装配的内存 fake 平台能力，替换为 Android、desktop 的真实平台实现，同时保持 feature、data、UI 对平台实现无感知。

完成后应满足：

- `app/android-mobile` 使用 `shared/platform/android` 提供的真实平台服务启动 `shared/app-shell`。
- `app/desktop` 使用 `shared/platform/desktop` 提供的真实平台服务启动 `shared/app-shell`。
- `app/android-tv` 建立最小入口与 manifest，可启动同一个 `shared/app-shell`；TV 体验深化留到阶段 8。
- `shared/app-shell` 不再硬编码阶段 2 的 `platformFakeModule` 作为正式 app 入口默认平台装配。
- `shared/feature:*`、`shared/ui:*`、`shared:data` 不直接依赖 Android / desktop API，也不依赖 `shared/platform/android` 或 `shared/platform/desktop`。
- 真实平台能力只实现 `shared/platform/api` 已有契约，不为了阶段 3 提前引入真实 Emby、MediaMP、SQLDelight、下载执行器或后台服务。

本阶段的核心心智模型是**替换平台实现，不改变业务链路**：

```text
阶段 2：app-shell -> platform-api 内存 fake
阶段 3：app entry -> platform/android|desktop -> platform-api -> app-shell
阶段 4：data fake -> datasource/emby 真实数据链路
阶段 6：fake player -> MediaMP backend
```

## 2. 当前基线

阶段 2 完成后已具备：

- `shared/platform/api` 已定义 `TokenStore`、`SettingsStore`、`SecureStorage`、`NetworkMonitor`、`AppFileSystem`、`AppLogger`、`CrashReporter`、`PlatformServices`。
- `shared/app-shell` 中已有 `PlatformFakes.kt`，提供内存 fake 平台能力。
- `shared/platform/android`、`shared/platform/desktop` 模块已 include，但当前仅为空占位对象。
- `app/android-mobile`、`app/desktop` 已能调用同一个 `YanamixApp()`。
- `app/android-tv` 模块已存在，但阶段 2 不要求接线。

当前缺口：

- app-shell 平台 DI 装配还没有对正式 app 入口开放替换点。
- Android / desktop 真实 `PlatformServices` 尚未实现。
- Android mobile / desktop 入口尚未依赖并注入对应平台模块。
- Android TV 尚未按阶段 3 范围做最小入口确认。
- 诊断页目前只能展示 fake 平台能力，阶段 3 需要能反映真实平台实现来源。

## 3. 开发边界

### 3.1 本阶段要做

- 调整 `shared/app-shell` 的平台 DI 装配边界：允许 app 入口传入平台 Koin module 或等价平台服务装配。
- 保留阶段 2 的 fake 平台装配，供 preview、测试、开发占位使用；但正式 Android / desktop 入口使用真实平台 module。
- 实现 `shared/platform/android` 的最小真实平台能力：
  - token / settings / secure storage。
  - network monitor 当前状态。
  - app directories 与基础文件读写。
  - app logger。
  - noop crash reporter 聚合。
  - `PlatformServices` 聚合。
- 实现 `shared/platform/desktop` 的最小真实平台能力：
  - token / settings 持久化。
  - secure storage 的阶段 3 基础实现。
  - app directories 与基础文件读写。
  - network monitor 当前状态。
  - app logger。
  - noop crash reporter 聚合。
  - `PlatformServices` 聚合。
- 接线 `app/android-mobile`、`app/desktop`，让两端注入对应平台 module 后启动 app-shell。
- 建立 `app/android-tv` 最小入口：manifest、launcher、调用 app-shell、注入 Android 平台 module。
- 更新 diagnostics 展示：能区分当前平台服务来自 Android / desktop / fake。
- 补充阶段 3 的构建与边界检查。

### 3.2 本阶段不做

- 不接真实 Emby HTTP，不引入 Ktor，不实现真实登录、媒体库、搜索、详情数据源。
- 不接 MediaMP、MPV、VLC、Media3 等真实播放器后端。
- 不引入 SQLDelight、本地媒体缓存、离线下载执行器。
- 不实现 Android TV 遥控器焦点、TV 首页、TV 专属布局策略；这些留到阶段 8。
- 不实现通知系统、通知接口占位、后台下载服务、托盘菜单；当前 `platform-api` 没有 notification 契约，阶段 3 不为无调用方的能力提前扩 API。通知明确推迟到阶段 7：当下载任务、离线缓存、后台执行器需要向用户报告进度、完成、失败或暂停/恢复状态时，再补 notification 契约与平台实现。
- 不实现系统代理接口占位、keychain、credential manager 等复杂平台集成；当前 `platform-api` 没有 proxy / credential 契约，阶段 3 不为无调用方的能力提前扩 API。系统代理明确推迟到阶段 4：当 Emby HTTP 客户端接入真实网络请求，需要读取系统代理或提供代理诊断时，再补 proxy 契约与平台实现。
- 不把 Android `Context`、desktop window、文件路径实现泄漏到 feature、data、UI。
- 不加入无依据的固定超时、重试上限、截断、静默 fallback 或伪成功错误处理。

## 4. 总体设计约束

- **平台实现只在 `shared/platform/android` 与 `shared/platform/desktop` 内使用平台 API。** 其他共享业务模块仍只依赖 `shared/platform/api`。
- **app 入口负责选择平台实现。** app-shell 可以组合平台 module，但不应硬编码 Android / desktop 实现。
- **feature 不感知平台实现。** feature 继续通过 repository、settings facade、ui state 或 app-shell 注入结果间接使用平台能力。
- **优先实现已有契约，不提前扩 API。** 若现有 `platform-api` 无法表达真实需求，再做最小契约增量，并同步文档。
- **阶段 3 范围以真实基线契约为准。** `docs/02-development-order.md` 中提到的 notification、系统代理属于早期设想清单；因当前 `platform-api` 尚无对应接口，且阶段 3 最小主链路没有调用方，本阶段明确不做 noop/占位实现。系统代理推迟到阶段 4，由真实 Emby HTTP 网络链路触发；通知推迟到阶段 7，由下载、离线与后台执行触发。
- **CrashReporter 继续 noop 是本阶段占位先例。** `CrashReporter` 已有 `platform-api` 契约且阶段 1 明确可用 noop 实现，因此阶段 3 继续聚合 noop；notification / proxy 没有现成契约，不按 CrashReporter 模式新增空接口。
- **平台能力错误显式暴露。** 文件读写、secure storage、settings 写入失败不伪造成成功；在当前接口无法返回错误时，应让异常暴露给上层排查，而不是吞掉。
- **依赖版本只走 `libs.versions.toml`。** 若引入 AndroidX Security、DataStore、multiplatform-settings 或日志库，必须先注册 version catalog。
- **真实平台能力仍是阶段 4/5/7 的基础设施。** 本阶段只确保能力可用，不在平台层承载业务流程。

## 5. 开发顺序

### 5.1 调整 app-shell 平台装配边界

目标：让平台实现可以由 app 入口传入，完成阶段 2 fake 到阶段 3 real 的替换点。

任务：

- 将 `YanamixApp()` 调整为可接收平台装配参数，例如：

```kotlin
@Composable
fun YanamixApp(
    platformModule: Module = platformFakeModule,
)
```

或提供等价的 app-shell composition API。

- `appShellModule` 保留 data fake 与 fake player 装配，但平台 module 由外部组合。
- preview / demo / tests 仍可使用 `platformFakeModule`。
- 不让 feature 直接调用 Koin 或平台实现。

完成标准：

- app-shell 可在不修改 feature 的情况下切换 fake / Android / desktop 平台实现。
- `shared/app-shell` 不依赖 `shared/platform/android` 或 `shared/platform/desktop`。
- `./gradlew :shared:app-shell:build` 通过。

### 5.2 实现 `shared/platform/android`

目标：提供 Android 平台真实 `PlatformServices`。

建议结构：

```text
shared/platform/android/src/androidMain/kotlin/me/paxton/yanamix/platform/android/
├── AndroidPlatformModule.kt
├── AndroidPlatformServices.kt
├── storage/
│   ├── AndroidTokenStore.kt
│   ├── AndroidSettingsStore.kt
│   └── AndroidSecureStorage.kt
├── network/
│   └── AndroidNetworkMonitor.kt
├── file/
│   └── AndroidAppFileSystem.kt
└── logging/
    └── AndroidAppLogger.kt
```

任务：

- 定义 `androidPlatformModule(context: Context): Module` 或等价工厂。
- `TokenStore` / `SettingsStore`：使用 Android 本地持久化实现，读写 `String` 与 `Boolean`。
- `SecureStorage`：实现基础安全存储；如果引入 AndroidX Security 等依赖，必须通过 version catalog。
- `NetworkMonitor`：返回当前网络状态；阶段 3 只需满足现有 `currentState` 契约，不提前扩展为 Flow。
- `AppFileSystem`：使用 app 私有 cache / files / downloads 目录实现 `exists`、`readBytes`、`writeBytes`、`delete`、`createDirectories`。
- `AppLogger`：桥接 Android logcat。
- `CrashReporter`：继续使用 noop，除非后续阶段另有接入计划。
- 聚合为 `PlatformServices`。

完成标准：

- `./gradlew :shared:platform:android:build` 通过。
- Android 实现中平台 API 不向 `shared/platform/api` 反向泄漏。
- 无真实 Emby、Ktor、SQLDelight、MediaMP 引入。

### 5.3 接线 `app/android-mobile`

目标：Android mobile 用真实 Android 平台 module 启动 app-shell。

任务：

- `app/android-mobile` 增加 `implementation(project(":shared:platform:android"))`。
- `MainActivity` 中创建 Android 平台 module，并传给 `YanamixApp(...)`。
- manifest 只增加阶段 3 真实需要的权限或配置。
- 保持 app 模块只做入口、平台装配与外壳配置，不承载业务 UI。

完成标准：

- `./gradlew :app:android-mobile:assembleDebug` 通过。
- app-shell diagnostics 可看到当前平台能力来自 Android 实现。

### 5.4 实现 `shared/platform/desktop`

目标：提供 desktop 平台真实 `PlatformServices`，覆盖 Windows/Linux 的最小阶段 3 能力。

建议结构：

```text
shared/platform/desktop/src/desktopMain/kotlin/me/paxton/yanamix/platform/desktop/
├── DesktopPlatformModule.kt
├── DesktopPlatformServices.kt
├── storage/
│   ├── DesktopTokenStore.kt
│   ├── DesktopSettingsStore.kt
│   └── DesktopSecureStorage.kt
├── network/
│   └── DesktopNetworkMonitor.kt
├── file/
│   └── DesktopAppFileSystem.kt
└── logging/
    └── DesktopAppLogger.kt
```

任务：

- 定义 `desktopPlatformModule(): Module` 或等价工厂。
- 确定应用目录策略：config / cache / downloads 三类路径。
- `SettingsStore` / `TokenStore`：用本地文件持久化实现；格式保持简单可排查。
- `SecureStorage`：阶段 3 做基础实现；若没有明确 keychain 依赖，不引入复杂平台差异。
- `NetworkMonitor`：在现有 `currentState` 契约下给出当前可用状态。
- `AppFileSystem`：基于 JVM file API 实现读写、删除、建目录。
- `AppLogger`：输出到 stdout/stderr 或统一日志 facade。
- `CrashReporter`：继续 noop。
- 聚合为 `PlatformServices`。

完成标准：

- `./gradlew :shared:platform:desktop:build` 通过。
- Windows/Linux 差异只在 desktop platform 内部处理，不进入 feature 或 app-shell。
- 无业务流程下沉到 platform 实现。

> v1.1 / v1.2：以下完成记录用于保留 5.4 实施与复查痕迹；后续阶段补充事项已移入 `docs/stage-follow-ups.md`，Stage Plan 不替代后续任务清单。

完成记录：

- 2026-05-29：已实现 `desktopPlatformModule()`、desktop `PlatformServices` 聚合、文件持久化 Token/Settings/SecureStorage、JVM 文件系统、当前网络状态与 stdout/stderr logger。
- 2026-05-29：已验证 `./gradlew.bat :shared:platform:desktop:build` 通过。
- 2026-05-29：根据实现复查，将 desktop properties store 从 JVM `synchronized` 调整为协程 `Mutex`，并加入进程内 properties 缓存，避免每次读写都重新加载文件。

### 5.5 接线 `app/desktop`

目标：desktop 用真实 desktop 平台 module 启动 app-shell。

任务：

- `app/desktop` 增加 `implementation(project(":shared:platform:desktop"))`。
- desktop `main()` 中传入 desktop 平台 module。
- 设置窗口标题与最小尺寸；窗口状态持久化如需做，必须走 `SettingsStore`，不要在 feature 内处理。
- 保持 app 模块只做入口和平台外壳。

完成标准：

- `./gradlew :app:desktop:build` 通过。
- diagnostics 可看到当前平台能力来自 desktop 实现。

> v1.4：以下完成记录用于保留 5.5 desktop 入口接线与构建验证痕迹。

完成记录：

- 2026-05-29：`app/desktop` 已依赖 `shared:platform:desktop`，并在 desktop `main()` 中通过 `desktopPlatformModule()` 启动 `YanamixApp(platformModule = ...)`。
- 2026-05-29：desktop window 已设置标题 `Yanamix` 与最小尺寸；窗口状态持久化未在 5.5 范围内实现。
- 2026-05-29：app-shell 已支持由入口传入平台诊断文案，desktop 入口传入 `Desktop 实现 (shared/platform/desktop)`，用于 diagnostics 区分 desktop 平台装配。
- 2026-05-29：已验证 `./gradlew.bat :app:desktop:build` 通过；构建日志仍包含既有 Skiko 依赖版本兼容警告，未在 5.5 范围内处理。

### 5.6 建立 `app/android-tv` 最小入口

目标：阶段 3 打开 Android TV 的最小 app 入口，但不做 TV 体验深化。

任务：

- 确认 `app/android-tv` 依赖 `shared:app-shell` 与 `shared:platform:android`。
- Activity 中调用同一个 `YanamixApp(...)`，注入 Android 平台 module。
- manifest 增加 TV launcher / leanback 必需声明；仅加入启动所需配置。
- 不在 feature 目录增加 TV 专属分支。

完成标准：

- `./gradlew :app:android-tv:assembleDebug` 通过。
- Android TV 入口可安装启动到 app-shell；焦点/遥控器体验问题记录为阶段 8 范围。

> v1.6：以下完成记录用于保留 5.6 Android TV 最小入口接线与构建验证痕迹。

完成记录：

- 2026-05-30：`app/android-tv` 已依赖 `shared:platform:android`，并在 `MainActivity` 中通过 `androidPlatformModule(applicationContext)` 启动 `YanamixApp(...)`。
- 2026-05-30：Android TV manifest 已补充 leanback、非触摸屏、TV launcher 与 banner 启动声明；未实现 TV 焦点、遥控器体验或 TV 专属布局。
- 2026-05-30：已验证 `./gradlew.bat :app:android-tv:assembleDebug` 通过。

### 5.7 更新 diagnostics 与自检信息

目标：让阶段 3 的运行态可观察，确认当前使用真实平台服务而不是 fake。

任务：

- 在 platform module 中提供平台来源信息，或通过 `PlatformServices` 组合时传入 diagnostics 所需的最小文案。
- diagnostics 展示：平台类型、storage 类型、network monitor 类型、file directories。
- 不把平台实现类直接暴露给 feature；若需要展示，优先通过 app-shell 组装诊断 UI state。

完成标准：

- diagnostics 可区分 fake / Android / desktop 平台装配。
- 不破坏 feature 对平台实现无感知的边界。

> v1.7：以下完成记录用于保留 5.7 diagnostics 与自检信息更新痕迹。

完成记录：

- 2026-05-30：diagnostics 已展示平台类型、TokenStore、SettingsStore、SecureStorage、NetworkMonitor、当前网络状态、AppFileSystem 与 cache/settings/downloads 目录。
- 2026-05-30：app-shell 通过 `PlatformServices` 组装 diagnostics UI state，feature diagnostics 只接收纯展示数据，不依赖 `shared/platform/android` 或 `shared/platform/desktop`。
- 2026-05-30：Android mobile、Android TV 与 desktop 入口分别传入平台 diagnostics 配置，用于区分 fake / Android / Android TV / desktop 平台装配。
- 2026-05-30：已验证 `./gradlew.bat :shared:app-shell:build :app:desktop:build :app:android-mobile:assembleDebug :app:android-tv:assembleDebug` 通过；构建日志仍包含既有 Skiko 依赖版本兼容警告，未在 5.7 范围内处理。

## 6. 模块依赖方向

阶段 3 激活后的依赖方向：

```text
app/android-mobile
  -> shared:app-shell
  -> shared:platform:android

app/android-tv
  -> shared:app-shell
  -> shared:platform:android

app/desktop
  -> shared:app-shell
  -> shared:platform:desktop

shared:app-shell
  -> shared:platform:api
  -> shared:feature:*
  -> shared:data
  -> shared:video-player:video-player-backend-fake  # 仍是阶段 3 播放器后端

shared/platform/android
  -> shared:platform:api
  -> Android framework / AndroidX storage dependencies

shared/platform/desktop
  -> shared:platform:api
  -> JVM file / desktop platform APIs

shared:feature:*
  -> shared:data
  -> shared:domain
  -> shared:ui:foundation
  -> shared:ui:adaptive
```

禁止：

- `shared:feature:*` 依赖 `shared:platform:android`、`shared:platform:desktop` 或任何 Android / desktop API。
- `shared:ui:*` 依赖平台实现。
- `shared:data` 直接依赖平台实现；如需平台能力，应只依赖 `shared:platform:api`。
- `shared:app-shell` 依赖平台实现模块。
- platform 实现依赖 feature、data、video-player backend、datasource implementation。
- 阶段 3 引入 Ktor、SQLDelight、MediaMP 或真实 datasource 实现接线。

## 7. 建议提交拆分

建议分 7 个提交完成：

1. `app-shell`: 抽出平台 module 注入点，保留 fake 平台装配用于 preview/dev。
2. `platform-android`: 实现 Android PlatformServices。
3. `android-mobile`: mobile 入口注入 Android 平台 module。
4. `platform-desktop`: 实现 desktop PlatformServices。
5. `desktop`: desktop 入口注入 desktop 平台 module。
6. `android-tv`: 建立 TV 最小入口与 manifest。
7. `diagnostics-verification`: 更新 diagnostics 与阶段 3 构建/边界检查。

## 8. 验证计划

### 8.1 构建验证

```bash
./gradlew :shared:platform:android:build
./gradlew :shared:platform:desktop:build
./gradlew :shared:app-shell:build
./gradlew :app:android-mobile:assembleDebug
./gradlew :app:android-tv:assembleDebug
./gradlew :app:desktop:build
./gradlew build
```

### 8.2 运行冒烟

- Android mobile：启动后进入同一个 app-shell，diagnostics 显示 Android 平台服务。
- Desktop：启动后进入同一个 app-shell，diagnostics 显示 desktop 平台服务。
- Android TV：至少能启动到 app-shell；焦点/遥控器体验不作为阶段 3 阻塞。
- 重启 app 后，阶段 3 已接入的 settings / token 类存储应能保持基本持久化。

### 8.3 依赖边界人工检查

```bash
rg -n "android\.content|android\.view|androidx\.activity|java\.awt|androidx\.compose\.ui\.window\.Window" shared/feature shared/ui shared/data
rg -n "platform:android|platform:desktop|me\.paxton\.yanamix\.platform\.android|me\.paxton\.yanamix\.platform\.desktop" shared/feature shared/ui shared/data shared/app-shell
rg -n "org\.openani\.mediamp|io\.ktor|app\.cash\.sqldelight" shared app datasource
rg -n "koinInject\(|org\.koin" shared/feature
rg -n "coil3|coil\.compose|coil" shared/feature
```

### 8.4 保护逻辑检查

```bash
rg -n "timeout|Timeout|retry|Retry|truncate|Truncate|fallback|Fallback" shared/platform app shared/app-shell
rg -n "catch\s*\(" shared/platform app shared/app-shell
```

检查原则：命中不等于失败；逐一确认是否有明确依据，是否显式暴露错误，是否避免静默伪成功。

## 9. 变更历史

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-05-29 | v1.1 | 记录阶段 3 5.4 desktop platform 实现完成与构建验证结果 | 保留阶段计划执行痕迹，便于后续 5.5 接线继续推进 |
| 2026-05-29 | v1.2 | 补充 desktop platform 实现复查结论与已知限制 | 区分 5.4 可立即修正的问题和需要后续契约变更的问题 |
| 2026-05-29 | v1.3 | 将后续阶段补充事项移入 `docs/stage-follow-ups.md`，并为 5.4 完成记录补充 version 标注 | 符合 AGENTS.md 的 Stage Plan 修改与后续事项记录规则 |
| 2026-05-29 | v1.4 | 记录阶段 3 5.5 desktop app 接线完成情况 | 保留 app/desktop 注入 desktop 平台 module 的执行痕迹 |
| 2026-05-29 | v1.5 | 补充 desktop diagnostics 平台来源文案接线 | 满足 5.5 完成标准中 desktop diagnostics 可区分真实平台实现的要求 |
| 2026-05-30 | v1.6 | 记录阶段 3 5.6 Android TV 最小入口接线完成情况 | 保留 Android TV 入口注入 Android 平台 module 与 TV launcher manifest 声明的执行痕迹 |
| 2026-05-30 | v1.7 | 记录阶段 3 5.7 diagnostics 与自检信息更新情况 | 保留运行态平台能力可观察信息与边界自检的执行痕迹 |
| 2026-05-30 | v1.8 | 完成进入阶段 4 前检查清单收口 | 记录阶段 3 构建验证、平台入口接线与边界检查均已通过 |

## 10. 阶段完成标准

- `shared/platform/android`、`shared/platform/desktop` 已实现 `PlatformServices` 及现有平台 API 契约。
- app-shell 平台装配可替换，正式 app 入口不再默认使用 `platformFakeModule`。
- Android mobile、desktop、Android TV 都能通过对应构建任务。
- Android mobile 与 desktop 使用真实平台 module；Android TV 至少完成最小入口。
- diagnostics 能显示当前平台服务来源，便于确认不是 fake。
- settings / token / file system 基础能力在对应平台可用。
- feature、UI、data 不依赖平台实现或平台 API 细节。
- 未接入真实 Emby、MediaMP、SQLDelight、下载执行器。
- 未新增 notification / 系统代理 noop 或占位契约；系统代理推迟到阶段 4 的 Emby HTTP 网络接入，通知推迟到阶段 7 的下载、离线与后台执行。
- CrashReporter 继续 noop 聚合，作为已有契约的占位先例。
- 未加入无依据的固定超时、重试上限、截断、静默 fallback。
- `./gradlew build` 通过，或仅存在与阶段 3 无关且已记录的既有问题。

## 11. 进入阶段 4 前检查清单

进入「Emby 最小主链路」前，确认：

- [x] `shared/platform/android` 已提供真实 Android `PlatformServices`。
- [x] `shared/platform/desktop` 已提供真实 desktop `PlatformServices`。
- [x] `app/android-mobile` 注入 Android 平台 module。
- [x] `app/desktop` 注入 desktop 平台 module。
- [x] `app/android-tv` 有最小启动入口。
- [x] app-shell 不依赖平台实现模块，只依赖 `shared/platform/api` 和注入参数。
- [x] `platformFakeModule` 仍可用于 preview/dev，但不是正式 app 入口默认装配。
- [x] diagnostics 可显示 Android / desktop / fake 平台服务来源。
- [x] 平台能力实现没有业务逻辑下沉，没有真实 datasource / player 接入。
- [x] notification / 系统代理未在阶段 3 提前扩契约；系统代理已明确推迟到阶段 4，通知已明确推迟到阶段 7。
- [x] CrashReporter 继续 noop 聚合，且没有以此为理由新增 notification / proxy 空契约。
- [x] 依赖边界人工检查通过。
- [x] 保护逻辑清单已人工过一遍。
- [x] `./gradlew build` 通过。

检查记录：

- 2026-05-30：已验证 `./gradlew.bat :shared:platform:android:build :shared:platform:desktop:build :shared:app-shell:build :app:android-mobile:assembleDebug :app:android-tv:assembleDebug :app:desktop:build` 通过。
- 2026-05-30：已验证 `./gradlew.bat build` 通过。
- 2026-05-30：源码边界检查未发现 `shared/feature`、`shared/ui`、`shared/data` 直接依赖 Android / desktop 平台 API 或平台实现模块；未发现 feature 直接使用 Koin 或 Coil；未发现阶段 3 提前接入 MediaMP / Ktor / SQLDelight。
- 2026-05-30：保护逻辑检查未发现新增无依据 timeout / truncate / fallback / catch 吞错；命中的 retry 均为现有 UI 错误态用户重试入口，不属于自动重试上限或静默兜底。
- 2026-05-30：构建日志仍包含既有 Skiko 依赖版本兼容警告，以及 Android release strip debug symbols 对 `libandroidx.graphics.path.so` 的提示；二者未阻塞构建，且不属于阶段 3 平台能力范围。
