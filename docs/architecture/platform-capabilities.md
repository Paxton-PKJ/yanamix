# 平台能力与装配契约

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["architecture/platform"],"sources":["app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt","app/android-mobile/src/main/kotlin/me/paxton/yanamix/YanamixApplication.kt","app/android-tv/src/main/kotlin/me/paxton/yanamix/YanamixApplication.kt","docs/stages/stage-3-platform-capabilities-plan.md","docs/adr/0011-stage-4-platform-secure-storage-and-network-diagnostics.md","shared/platform/api/src/commonMain/kotlin/me/paxton/yanamix/platform/api/PlatformServices.kt","shared/platform/android/src/androidMain/kotlin/me/paxton/yanamix/platform/android/AndroidPlatformModule.kt","shared/platform/desktop/src/desktopMain/kotlin/me/paxton/yanamix/platform/desktop/DesktopPlatformModule.kt","shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt","shared/feature/settings/src/commonMain/kotlin/me/paxton/yanamix/feature/settings/AboutScreen.kt","shared/app-shell/build.gradle.kts","docs/fix-reports/stage-8-android-system-back.md","docs/fix-reports/stage-8-desktop-embedded-titlebar.md","docs/research/desktop-transparent-overlay.md","docs/research/desktop-transparent-overlay-summary.md","docs/research/step1-execution-report.md","docs/research/step3-execution-report.md","docs/research/step3-final-report.md"]} -->

本页承接建设期平台计划的有效契约，按 `49ff4212` 源码及已接受的 [安全存储与网络诊断决定](../adr/0011-stage-4-platform-secure-storage-and-network-diagnostics.md) 校准。旧计划的开发顺序、阶段禁用依赖、构建命令与完成勾选仅为 [历史证据](../stages/stage-3-platform-capabilities-plan.md)，不再要求恢复 fake 链路或阶段门禁。本次为静态核对，不是平台运行验收。

## 边界与生命周期

- app 入口选择 Android/Desktop 平台 module，经 app-shell 的 `createYanamixApplication` 组合进程容器，再传给 `YanamixApp`；app-shell 不直接依赖具体平台实现模块。feature 经业务接口、设置 facade 或注入的展示状态使用能力，不持有 Android Context、原生窗口或具体存储实现。完整依赖规则与合法 expect/actual 特例见 [模块边界](modules.md)，不把早期绝对禁令扩展成禁止所有专用平台适配。
- `PlatformServices` 聚合 token、安全存储、设置、系统语言、系统外观、网络、文件、日志和 crash reporter。平台层提供能力，不承载媒体业务、datasource 协议或 feature 流程；新增接口由真实调用需求驱动，不为了旧路线图预建通知/代理空契约。
- Android mobile／TV 由自定义 `YanamixApplication` 在 `Application.onCreate` 创建容器，Activity 重建继续复用，平台模块使用 Application context。Desktop 在组合外创建容器，后端激活状态变化不重启 eager 单例。测试和预览仍可由组合记忆容器，但须显式选择模块。旧的默认 fake 装配已由[测试依赖决定](../adr/81a5ba7b-dc75-47bc-a419-18e6a8413311-android-application-identity-and-test-dependencies.md)替代。
- 手机的应用标识为 `me.paxton.yanamix`，TV 的应用标识为 `me.paxton.yanamix.tv`。TV 新标识不继承旧安装的数据，需要重新登录。两端的源码命名空间和入口类所在包保持不变。
- 两端 `PlatformServices` 都是 Koin `createdAtStart` 单例，解析会构造网络／外观监听、日志排空和文件目录初始化。平台 module 通过 `onClose` 关闭网络、外观监听及日志资源；不依赖 Koin 各定义的任意关闭顺序处理存在前后关系的资源。此前“未核验统一销毁／注销链路”的说明属于旧实现边界，不能覆盖当前关闭接线，也不能把新增接线当作设备验证已经通过。
- Desktop 等 Compose `application(exitProcessOnExit = false)` 返回后关闭容器及进程 scope，再退出 JVM；关闭失败须暴露，有原始应用异常时保留为 suppressed。Android 容器随 Application 存活，不在 Activity 销毁时关闭；系统直接结束进程不提供可靠的应用级收尾回调，不承诺该路径完成排空。数据工作者与 driver、HTTP 客户端、播放器观察 scope 的所有权见[模块边界](modules.md)，日志排空保证见[日志契约](../development/logging.md)。
- 诊断展示应通过 app-shell 组装的纯展示数据辨认装配来源，不向 feature 暴露具体实现类型。系统外观与展示语言遵守 [主题](../development/ui/theme.md) 和统一入口的 i18n 约定。

## 存储：接口相同不等于保障相同

| 能力 | Android 当前实现 | Desktop 当前实现 |
|---|---|---|
| TokenStore | 独立的 EncryptedSharedPreferences | 委托 SecureStorage，键前缀 `token.` |
| SecureStorage | EncryptedSharedPreferences | Windows Credential Manager / Linux Secret Service `secret-tool` |
| SettingsStore | 普通私有 SharedPreferences | `settings.properties`，协程 Mutex 与实例内 Properties 缓存 |

- token/secret 不写入普通 settings，不为系统能力缺失静默回退到明文文件。Desktop 不支持的平台显式失败；Linux 需要可用的 Secret Service 与 `secret-tool`。源码包含 Linux 分支不等于 Linux 应用或播放器已经验收。
- Android 写入检查同步 commit 的返回值；文件、凭证与设置失败应显式暴露，遵守 [错误处理规范](../development/quality.md)。不把“未找到值”与“读失败”合并为正常空值。
- Android 手机与 TV 保留普通数据备份。旧版备份、云备份和设备迁移均排除 `yanamix_tokens_encrypted.xml`、`yanamix_secure_storage_encrypted.xml`，设备 Keystore 密钥不能靠复制偏好文件恢复。既有云端副本不做删除或改写，解密失败保留原数据并报告原因。
- 切换深浅色由 Activity 接收 `uiMode` 变化，系统外观提供者通过 `onConfigurationChanged` 更新主题状态。毛玻璃、详情亮度与主题取色遇到 Android O 及以上的硬件位图时先复制到软件位图，操作完成仅回收临时副本，原图仍归 Coil。
- Desktop settings 的 Mutex/缓存只在该 store 实例内，不是跨进程文件锁，也不证明原子落盘或外部修改自动重载。多个 worktree 启动应用可能落到同一用户目录；文档系统的 Git `agent-state` 隔离不提供应用数据隔离。
- 旧 Stage 3 的 token/secure properties 方案已被 ADR-0011 替代；ADR 记录了历史 Windows smoke，但本轮未操作真实凭证，也未验证旧明文数据迁移或清理。不能从“不再写旧文件”推导“机器上旧文件已经删除”。

## 网络状态不等于请求可达性

- [NetworkMonitor](../../shared/platform/api/src/commonMain/kotlin/me/paxton/yanamix/platform/api/network/NetworkMonitor.kt) 提供 `state: StateFlow<NetworkState>`，`currentState` 兼容读取 `state.value`。旧“只实现 currentState、不扩 Flow”仅是建设期范围，已由 ADR-0011 取代。
- Android 使用默认网络回调，`isOnline` 读取 `NET_CAPABILITY_INTERNET`；Desktop 根据活跃、非 loopback、非 virtual 网卡给出 Other/Offline。它们都不证明某个 Emby endpoint、认证会话或互联网请求一定成功。
- Desktop 既有 2 秒轮询来自 JDK 缺少跨平台网卡变更回调的约束，仅用于网络诊断状态更新；不是 HTTP 超时、重试预算或离线期间自动失败的依据。本批没有新增该间隔或其他限制。
- 真实请求仍分别处理取消、传输失败、状态码与服务端错误，详见 [请求与缓存](../development/data/request-cache-lifecycle.md)。不能据平台网络提示伪造业务成功。

## 文件与目录

- [AppFileSystem](../../shared/platform/api/src/commonMain/kotlin/me/paxton/yanamix/platform/api/file/AppFileSystem.kt) 负责文件能力，调用方使用 FileRef/目录契约，不自行复制各平台的用户路径推导。
- 当前目录包括 cache、database、settings、downloads、fonts、logs。Android 的非 cache 目录位于 filesDir；Desktop 配置根使用 APPDATA 或 XDG_CONFIG_HOME，缓存根使用 LOCALAPPDATA 或 XDG_CACHE_HOME（各有源码定义的默认路径），downloads 位于用户 Downloads/Yanamix。目录存在不证明下载执行器或离线业务已实现。
- Desktop 仅缓存目录有 `yanamix.desktop.cacheDir` 覆盖项；不能把它当作整个应用配置、凭证、数据库与日志的 worktree 隔离开关。
- 两端 `deleteRecursively(directory, allowedRoot)` 都先 canonicalize 路径，要求目标为 allowedRoot 的严格后代，拒绝根本身与逃逸路径；这与普通 delete 不同。不因整理文档执行任何实际清除。
- 日志目录不在可回收 cache 中；当前正式 logger 为 StorageBackedLogger + PersistentLogStorage，并保留 logcat/stdout/stderr 委托，不再只是旧计划的控制台桥接。详细身份、持久化和查询规则归 [日志规范](../development/logging.md)，本页不重复维护。
- 两端仍聚合 `NoopCrashReporter`。这是既有契约的明确占位，不是已接入崩溃上报，也不是新增其他无调用方空接口的先例。

## About / Diagnostics：展示值与采集事实分开

2026-10-02 在 `a32e704f` 定向核对 App.kt、AboutScreen/AboutInfo 与 app-shell 构建生成任务。独立 About 子页的交付提交为 `cb61f5ce`，不是旧任务中“将 Diagnostics 改为六卡 About”的完成证明；两个页面的路由仍按[导航地图](navigation.md)分别维护。

- 当前 AboutInfo 是 appVersion/platformType/playerBackend/mediaDataSource 四个字符串；appVersion 来自 version catalog 的 `yanamix-app` 经 `generateYanamixBuildInfo` 生成。该任务只生成版本常量，不证明 Git commit、渠道、构建时间或全部依赖版本已经采集。
- 其余三个值由 app-shell 传入的诊断配置组装，不是对注入实例或 native API 的逐字段自动探测。App.kt 中仍有固定的实现名称和旧阶段描述；不能把“经 app-shell 传入”直接等同于全部真实运行期观测，本迁移不修改这些现有用户可见文本。
- 旧任务要求的六类卡片、RuntimeValue 四态、RuntimeInformationProvider、AppBuildMetadata、MediaPlayerDiagnostics、刷新/最后观测语义，保留为验收状态待确认的历史需求；本轮检索当前 shared 源码未发现这些拟定契约类型。名称未命中不证明所有相关能力不存在，也不授权新增接口或替换页面。
- 原需求中的来源真实性、字段失败原因、平台/播放器各自采集与 app-shell 组合、避免 feature 直接访问 native 的意图保留；不据旧设计自动引入 WMI、网络探针、轮询、权限或上传。当前诊断值的准确性、旧任务各字段及多平台验收仍须在相应功能任务确认。

该旧任务的完整资料去向见[迁移映射（归档索引）](../history/archive.md#source-64b57de1f3cdec771aa834ea7a4a8de35bae802b)的 `historical_task_material_review`。其“MediaMP 未集成”是早期背景，不能覆盖当前[播放后端边界](playback.md)；拟建 ADR-0047 也不能指向现在任一同号文件。

## Windows标题栏历史来源与当前命中

2026-10-03以`756257a4`全文审定[标题栏多轮报告](../fix-reports/stage-8-desktop-embedded-titlebar.md)，关联ADR-0020/0022涉及条款。初期undecorated+Compose拖拽已被标准系统框架+JNA WindowProc替代；旧“未接管Win32/未来才评估”不作当前实现说明。外部Animeko调研/未复制声明保留原证据，本批未读取外部工程，不据参考关系认证许可。

- 当前NCCALCSIZE隐藏视觉标题带，最大化仅仍有THICKFRAME时内缩；NCHITTEST边缘物理几何先行，最大化/无缩放框跳过边缘判定，标题/按钮随后按收到消息的HWND的ScreenToClient/GetClientRect与scene尺寸比例转换。可用尺寸不足沿原1:1，不保证首帧或任意DPI天然准确。客户端按钮保持HTCLIENT，子窗口非客户端命中透传父，不实现HTMAXBUTTON悬停Snap面板。
- 原子窗口未创建、尺度差、原点差、buttonRects SideEffect未可靠发布四轮原因/假设与继续失败反馈逐时点保留；当前ensureChildProc在init/WINDOWPOS补装、按钮回调即时发布，不能把代码存在或最后修复段当用户已确认全绿。子窗口按最大客户区面积选择，不保证重建/重选、任意Skiko层级或热插拔都验证；不按旧调试建议加探针/运行窗口。
- caption高度/左让位/scene尺寸/按钮矩形是分别发布的Volatile字段，不是原子几何快照；KDoc关于同EDT的假设也不是本批线程运行证据。父/子坐标和scale必须在实际宿主验证，不以“比例换算”宣称任意多显示器/DPI无偏差。标题让位参数与导航布局仍有耦合，不能由固定56/220dp推导所有当前控件都匹配。
- 外层安装异常会打印并走既有系统标题栏后备，但ScreenToClient、SetWindowLongPtr安装/恢复、Dwm/SetWindowPos等路径并非全部核返回值；GetClientRect失败则尺寸不可用，旧1:1分支仍可能继续。close依次关child/parent，不保证所有原生失败都抛异常/完整回滚或父过程必恢复。仅记录静态边界，不新增回退/校验或调整调用顺序。
- 旧侧栏停在底部导航上方的v1.25理解被v1.26整窗覆盖取代，旧push返回进侧栏又有后续导航决定；native命中、UI让位、遮罩和返回入口分别解释。resize消息虽仍发状态，MediaMP surface当前保持挂载的后续事实沿[播放契约](playback.md)，不由旧注释恢复卸载黑底。

本批未实测Windows11拖拽/按钮hover-click、Aero Snap、系统菜单、多显示器/高DPI或Android/TV。现有WindowsComposeFullscreenController的RecordingHost断言是全屏策略，不代标题栏WindowProc命中/按钮/安装失败验收；六材料原构建声明/只列命令及多轮未验均保留本来含义。

## 证据与未决边界

### 透明窗口Probe与owned叠层的证据边界

2026-10-03以`07c54f4c`审定透明窗口详细报告/总结及Step 1执行记录。报告环境为Windows11 Home10.0.26200、Compose1.7.0-beta01/Kotlin2.0；本机设备/CPU/GPU/FPS未记录。当前Probe源码可取得且settings仍include，但构建使用项目catalog插件，当前CMP1.11.1/Kotlin2.3.21/JNA5.15，不是把历史环境原样重放。

- 原两样式位输出只支持那个窗口时点的观察：WS_EX_LAYERED=false、NOACTIVATE=true不独自识别DwmExtendFrame/Skia backend、证实owned关系/不抢焦或排除全部software composition。详细报告B2/C2与Step 1旧B1、总结已勾“无DWM降级”和同文推测/未记录性能并列，不能把A1标签提升成GPU/4K60FPS验收。
- Probe为800×600dp合成色块，不播放mpv媒体。其“旋转/FPS”实际用delay(16)循环改角度/颜色并计迭代，静态模式直接写60，overlay循环也按delay计数；不是present/帧时钟测量，更无GPU利用率采集。syncBounds只初始化调用，owned setter未回读owner确认，若干native返回也未检查，不能用源码本身重证报告实测值或全部B/C场景。
- 当前classic MainWindowProc源码明确回调在AWT-Windows native toolkit thread而非EDT；setup/close和Swing操作的EDT约束与native同步分开。旧WM_ACTIVATE和“所有消息自然EDT”叙述不作当前路径说明，独立overlay与主窗标题栏的WindowProc也不是同一个对象或同一责任。
- 当前OverlayWindowProc按viewport判静态80px顶部/200px底部CLIENT，其余及viewport外透传；旧updateHotZones接口未在该当前类中实现，两个高度为私有默认字段，没有由生产Compose几何逐帧发布的证据。原“静态可靠/动态更新已接线”不能保证后续增加的中部控件、菜单和所有DPI输入，几何函数的人工参数例不证明真实可点击。

owned/NOACTIVATE、region裁剪、主/子窗口坐标、最小化/恢复、Win+D/Alt+Tab和多显示器需各自运行证据。本批未启动Probe、读取原日志/截图、反编译库或测量硬件；不改样式、热区值、计时器、探针或fallback。

本次完整核对 Stage 3 档案、ADR-0011、PlatformServices、Android/Desktop module，以及 NetworkMonitor/AppFileSystem；并检索三个 app 入口和 YanamixApp 的装配参数。旧安全存储/网络两条 follow-up 保留其历史完成记录，不因此新建同义任务或重验所有旧业务。

仍未验证：当前 Android/TV/Linux 启动与网络变化、系统凭证真实读写、监听器释放、跨进程 settings 并发和旧凭证迁移。Linux `secret-tool` 实现将退出码 1 解释为缺值（clear 同样接受 1），且合并 stderr/stdout；本轮未实测目标环境中该退出码是否足以区分所有失败。保留这一实现与“错误显式暴露”目标之间的待核实点，不凭静态阅读宣称所有错误路径完备，也不在文档迁移中顺带修改代码。

平台运行、数据清除与凭证写入需在对应功能任务中明确范围；执行构建遵守 [Windows 构建规范](../development/build.md)，不要复制历史 `./gradlew` 命令。
