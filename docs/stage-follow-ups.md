# Stage Follow-ups

本文件用于记录开发过程中发现的、需要在后续阶段补充处理的事项。

## Stage 1

## Stage 2

## Stage 3

## Stage 4

- [x] 在 Stage 4 补充：评估并设计 desktop 端系统级安全存储接入，例如 OS keychain / credential manager 或等价平台能力。原因：Stage 3 的 `DesktopSecureStorage` 只按既有契约提供基础本地文件实现，系统级安全存储涉及平台契约与依赖选型，不阻塞当前阶段目标。完成：见 ADR-0011；desktop token / secure storage 已改为 Windows Credential Manager 或 Linux Secret Service。
- [x] 在 Stage 4 补充：扩展 `NetworkMonitor` 对真实网络链路的诊断能力，并评估是否需要 Flow 动态网络状态契约。原因：Stage 3 当前契约只有 `currentState`，真实 Emby HTTP 接入后才有明确调用方和诊断需求。完成：见 ADR-0011；`NetworkMonitor` 已增加 `StateFlow<NetworkState>`，Diagnostics 订阅动态网络状态。

## Stage 5

- [x] 在 Stage 5 补充：结合播放会话与 UserData 写入策略，评估是否需要把收藏状态纳入 domain 通用模型或独立用户数据模型。原因：Stage 4.4 已读取到 Emby `IsFavorite`，但当前 domain 只有 watched / resume 承载字段，收藏写入与同步不属于本阶段目标。完成：见 ADR-0012；收藏状态不进入 Stage 5 domain / datasource-api 契约，延期到 Stage 8 独立处理。
- [x] 在 Stage 5 补充：验证 `DatasourcePlayback -> PlayerMedia` 的 resolver 边界，并用 fake player 完成真实 Emby item 的播放准备流程。原因：Stage 4.7 只验证 Emby PlaybackInfo datasource 契约，不验证 PlayerMedia 转换、播放 session、进度上报或 resume/watched 写入。完成：见 Stage 5 plan v1.6 与 v1.11；resolver 已覆盖 PlayerMedia 转换，PlayerRoute 已接入真实 PlaybackUseCase prepare 与 fake player started/progress/completed 事件桥测试。

## Stage 6

- [x] 在 Stage 6 补充：接入 mpv 真实播放器后端时验证 `PlayerCapabilities` 能力适配、真实播放、音轨/字幕/清晰度选择效果、surface 生命周期、HTTP headers、HLS/转码流和播放进度回传。原因：Stage 4.7 不验证真实后端是否能播放 PlaybackInfo 返回的 URL，真实播放器正确性属于 Stage 6 验收范围。
- [x] 在 Stage 6 补充：接入 mpv 真实播放器后端时验证 mpv 事件流符合 Stage 5 服务端请求频率策略，并补齐 seek、pause、`IsPaused`、buffering、错误事件等真实后端事件到 reporter 字段的映射。原因：ADR-0013 已在 Stage 5 建立播放 progress 中央限频，Stage 6 仍需验证真实播放器事件语义不会绕过该策略。
- [x] 在 Stage 6 补充：先完成 libmpv 原生接入 spike，验证 Android 真机与至少一端 desktop 的首帧渲染、direct/HLS、headers、线程模型、HLS seek、native packaging 与 license gate。原因：公共 surface / capability / event 契约必须建立在真实 libmpv 约束上，见 ADR-0016。

## Stage 7

- [ ] 在 Stage 7 补充：为 `AppFileSystem` 增加大文件流式读写契约，避免下载视频或压缩包等大文件通过 `readBytes()` / `writeBytes()` 一次性进入 JVM 堆内存。原因：Stage 7 下载、离线与后台执行会引入大文件读写场景，当前 Stage 3 只实现既有基础文件契约。

## Stage 8

- [x] 在 Stage 8 补充：实现收藏状态的通用建模、展示与写入能力，并核对 `POST` / `DELETE /Users/{UserId}/FavoriteItems/{Id}`。原因：ADR-0012 已评估 `IsFavorite` 不属于 Stage 5 播放业务层交付范围，收藏会影响 domain、Details 动作和 datasource user-data 写入契约，应作为独立功能处理。完成：见 Stage 8 plan v1.40。
- [ ] 在 Stage 8 补充：实现媒体库纵向 LazyColumn 的 rail 级窗口外预加载。原因：ADR-0030 图片加载策略 grilling 决定了纵向也预取紧邻视口外的下一个 rail（5c/13a），但纵向预加载需要在 LibraryContent 层追踪各 rail 的「可见卡片已尝试结束」状态并跨 rail 类型（CategoryRail / WatchHistoryRow / MediaRow）提取预加载图片 URL，状态上提与异构 rail 抽象成本较高；本轮 v1.95 先落地横向 per-rail 窗口外预加载（`railPreloadIndexes` + `RailImagePreloadLayers`）与方案 C 动画/退避，纵向预加载留待后续。
- [ ] 在 Stage 8 补充：评估弱设备播放性能 gating，例如按设备/平台档位决定高负载 HEVC 10bit / 4K 内容是否请求转码。原因：Stage 6 P0 的 DeviceProfile 按”能 decode”声明，硬解失败由 mpv 运行时回退处理；性能策略需要设备档位、体验阈值和可观测指标，不适合作为 Stage 6 P0 前置条件。
- [ ] 在 Stage 8 补充：轨道选择持久化的 TV 焦点体验。原因：详情页轨道选择器在 Stage 8 只建立 wrapper 与 layout 扩展点，DPAD 焦点记忆、focusGroup 边界等完整遥控器体验留给后续 TV 深化阶段。见 ADR-0023。
- [ ] 在 Stage 8 补充：轨道选择持久化 key 从 `serverId + mediaId` 迁移到 `serverId + externalIds`。原因：`mediaId` 来自 Emby `Item.Id`，服务器重扫可能失效；episode 级 `externalIds` 当前不映射且 Emby 常缺失，迁移需先补 episode ProviderIds 映射与回退策略。见 ADR-0023 Assumptions。
- [x] 在 Stage 8 补充：修复 `DataModuleTest.realServerModuleUsesRealMediaRepositoryWhenPlatformAndDatasourceAreProvided` 陈旧断言。原因：`dataRealServerModule` 早已将 `MediaRepository` 绑定从 `RealMediaRepository` 改为 `CachingMediaRepository`（依赖 `PlatformServices` 构造 `YanamixCache` SQLDelight driver），但该测试仍只注入 Fake 支撑依赖且断言 `RealMediaRepository`，导致 `NoDefinitionFoundException: PlatformServices`。完成：本轮已补 commonTest 侧 `PlatformServices` fake，并将断言更新为 `CachingMediaRepository`。
- [ ] 在 Stage 8 补充：移除 `feature:person-details` 模块 `build.gradle.kts` 中冗余的 `implementation(projects.shared.data)` 依赖。原因：该模块源码未使用 data 层类型（`MediaRepository` 从 app-shell 构造参数注入，与 `PersonDetailsRoute` 一致），是 ADR-0024 落地时遗留的构建配置冗余；`feature:library-browser` 已按 `01-initial-project-structure.md` 依赖图正确不依赖 data（见 ADR-0025），person-details 应同步修正以保持 feature 模块依赖边界一致。
- [x] 在 Stage 8 补充：完成主题系统 **P-T2**（预设调色板 12 组）。完成：改用用户确认的 MaterialKolor 2.1.1（`com.materialkolor:material-kolor`，material-color-utilities 的 KMP 官方封装）取代 ADR-0031 §3.5 占位坐标；`resolveColorScheme` 经 `dynamicColorScheme(seedColor, isDark, isAmoled=false)` 真正消费 `seed` 生成 tonal 色板（AMOLED 仍由末步 `.copy(background/surface=Black)` 统一置黑，含种子色+AMOLED 单测）；`AppearanceScreen` 新增「主题色 / 调色板」段 12 色块选中高亮网格（FlowRow，`selectable`+`Role.RadioButton` 可访问），接 `SettingsRepository.selectPalette`（§2.6 互斥 setter，选调色板即关系统强调色）；Settings 主页入口摘要按 §2.5 追加「色源」= 调色板名。App.kt 已端到端消费 `selectedPalette.seedColor`。见 ADR-0031 v1.2。
- [ ] 在 Stage 8 补充：完成主题系统 **P-T3**（系统强调色动态色）。原因：在 P-T2（MaterialKolor + `resolveColorScheme` 真实消费 `seed`）之上继续——P-T3 加系统强调色开关与 Android `dynamicColorScheme` / Windows DWM 强调色读取，并按 §2.6 互斥语义在 `dynamicColorEnabled=true` 时置灰调色板网格（P-T2 网格现恒可点，互斥置灰随 P-T3 开关一并接入）。`SettingsRepository` 的 `dynamicColorEnabled` 字段、持久化、互斥 setter 已就绪并有单测；app-shell `ResolvedYanamixTheme` 已按 `dynamicColorEnabled && systemAccentArgb != null` 选系强调色作全局种子，待 P-T3 补系统强调色开关 UI 与平台强调色读取的完整落地。
- [x] 在 Stage 8 补充：完成主题系统 **P-T6 / P-T8**（详情页封面取色 / 媒体库推荐图取色动态主题）。完成：`CoverColorExtractor`（`expect object`，Android 用 `androidx-palette` 从 `coil3.BitmapImage.bitmap` 取 vibrant/dominant 主色，desktop 用 MaterialKolor `QuantizerCelebi`+`Score` 从 `coil3.BitmapImage.bitmap` 经 `asComposeImageBitmap().toAwtImage()` 量化取色）落地；`AsyncMediaImage` 新增 `onImageLoaded: (Image) -> Unit` 回调（内存命中与 SubcomposeAsyncImage onSuccess 两条路径均触发，同源 `memoryCache.get(Key).image`）。P-T6：`DetailsRoute` 在 `detailDynamicThemeEnabled` 开启时以 `DetailsHeroBackdrop` 封面（Backdrop>Thumbnail>Primary）取色为种子，经 `resolveColorScheme` 派生子树 ColorScheme 用 `YanamixTheme` 包裹 `DetailsScreen`，取色失败保留上次成功种子、换媒体重置、首图加载前用全局种子。P-T8：`LibraryRoute` 在 `libraryDynamicThemeEnabled` 开启时从 `RecommendationPager` 当前页 primary backdrop 取色，用松手吸附后稳定 `currentIndex` 触发取色（不在拖拽跟手中实时插值，`loadedPrimaryByIndex` 注册表覆盖「先加载成功后才成为当前页」时序），全色板经 `animateColorSchemeAsState` 做 300ms 缓动过渡（与 `ImageTransitionSpec.crossfadeMillis` 对齐常量），单页失败保留上次种子。app-shell `AppShell` 下钻 `themeMode/systemInDark/amoled/globalSeed/libraryDynamicThemeEnabled/detailDynamicThemeEnabled` 到两 Route；外观设置 `AppearanceScreen` AMOLED 段后追加「动态主题」段，含「媒体库封面取色」「详情页封面取色」两路独立 `YanamixSwitchRow` 并列开关（默认关，opt-in），经 `AppearanceStateHolder`/`SettingsStateHolder`/`SettingsUiState.Content`/`AppearanceStrings`（i18n 简中+英文）全链路接 `SettingsRepository` 两 setter，Settings 主页入口摘要按开启态追加对应片段。见 ADR-0031 v1.3 / v1.4。

## Stage 9

## Stage 10

## 待分配阶段

- [ ] 在待分配阶段补充：恢复 Linux libmpv native runtime sourcing、surface binding 决策、packaging 与真实播放验证。原因：Stage 6 当前按 ADR-0018 暂不提供 Linux runtime，也不做 Linux 测试，但 Linux 仍是长期目标平台。
- [ ] 在待分配阶段补充：实现 Emby 服务器备选线路的手动切换 / 自动故障切换和诊断展示。原因：Stage 8 当前只完成添加服务器弹窗、登录请求和持久化契约，媒体读取与播放链路仍使用主线路；线路切换需要单独定义 data/datasource 网络策略、错误分类和可观测信息。
