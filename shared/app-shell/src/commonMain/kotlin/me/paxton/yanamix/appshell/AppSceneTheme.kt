package me.paxton.yanamix.appshell

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.appshell.theme.SceneThemeTarget
import me.paxton.yanamix.appshell.theme.rememberResolvedColorScheme
import me.paxton.yanamix.appshell.theme.PageTransitionThemeTargetCoordinator
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.withPageScope
import me.paxton.yanamix.ui.foundation.transition.PageTransitionRegistry
import androidx.compose.runtime.MutableState

internal data class AppSceneTheme(
    val sceneTarget: ColorScheme,
    val playerColorScheme: ColorScheme,
    val effectiveFrostedBackdropUrl: String?,
    val onSceneSeedChange: (Color?) -> Unit,
    val onPageBackdropChange: (String?) -> Unit,
    val frostedPreviewActiveState: MutableState<Boolean>,
    val frostedPreviewExitSignalState: MutableState<Int>,
)

@Composable
internal fun rememberAppSceneTheme(
    currentRoute: AppRoute,
    globalTheme: AppGlobalTheme,
    libraryDynamicThemeEnabled: Boolean,
    detailDynamicThemeEnabled: Boolean,
    frostedPageBackgroundEnabled: Boolean,
    pageTransitions: PageTransitionRegistry,
    tabTransitionRunning: Boolean,
): AppSceneTheme {
    val themeMode = globalTheme.themeMode
    val systemInDark = globalTheme.systemInDark
    val globalSeed = globalTheme.seed
    val amoledBlack = globalTheme.amoledBlack
    // 场景种子色（封面/推荐图取色），在导航壳层级统一 resolveColorScheme + animateColorSchemeAsState 派生
    // 缓动 ColorScheme，用 YanamixTheme 包裹整棵 YanamixNavigationScaffold——侧边栏 / 底部栏 / 抽屉 + 内容区
    // 全部跟随场景动态主题色，调色板在该页完全不生效。场景 seed=null（未启用 / 未取色）时回退全局方案。
    val themeMode = globalTheme.themeMode
    val amoledBlack = globalTheme.amoledBlack
    val systemInDark = globalTheme.systemInDark
    val systemAccentArgb = globalTheme.systemAccentArgb
    val libraryDynamicThemeEnabled by settingsRepository.libraryDynamicThemeEnabled.collectAsState()
    val detailDynamicThemeEnabled by settingsRepository.detailDynamicThemeEnabled.collectAsState()
    // 媒体库 / 详情整页毛玻璃背景（外观设置开关；关闭后两页用纯色底）。
    val frostedPageBackgroundEnabled by settingsRepository.frostedPageBackgroundEnabled.collectAsState()
    // 毛玻璃遮罩强度（外观设置，仅毛玻璃开启时生效）：主内容区与侧边栏两路独立不透明度，下发导航壳。
    val frostedContentScrimAlpha by settingsRepository.frostedContentScrimAlpha.collectAsState()
    val frostedSidebarScrimAlpha by settingsRepository.frostedSidebarScrimAlpha.collectAsState()
    // 背景模糊半径（外观设置，仅毛玻璃开启时生效）：用户可调模糊强度，下发导航壳。
    val frostedBackdropBlurDp by settingsRepository.frostedBackdropBlurDp.collectAsState()
    // 聚合模式全局开关（ADR-0042）：驱动聚合历史顶层入口显隐，及关闭时清空其独立回退栈。
    val aggregationEnabled by settingsRepository.aggregationEnabled.collectAsState()
    val aggregateUserIds = remember { mutableStateMapOf<me.paxton.yanamix.domain.id.ServerId, UserId>() }
    LaunchedEffect(serverRepo, aggregationEnabled) {
        // 同上：聚合模式的逐服务器会话解析同属壳层会话恢复，标为「会话恢复」来源。
        withPageScope(LogEntry.PAGE_SCOPE_SESSION_RESTORE) {
            if (!aggregationEnabled) {
                aggregateUserIds.clear()
            } else {
                when (val result = serverRepo.servers()) {
                    is DomainResult.Success -> {
                        val resolved = buildMap {
                            result.value.filter { it.participatesInAggregation && it.loggedIn }.forEach { server ->
                                when (val user = serverRepo.currentUser(server.id)) {
                                    is DomainResult.Success -> user.value?.profile?.id?.let { put(server.id, it) }
                                    is DomainResult.Failure -> Unit
                                }
                            }
                        }
                        aggregateUserIds.clear()
                        aggregateUserIds.putAll(resolved)
                    }
                    is DomainResult.Failure -> aggregateUserIds.clear()
                }
            }
        }
    }
    val globalSeed = globalTheme.seed

    // 场景种子色（ADR-0031 §4.2 P-T6 / §4.3 P-T8，v1.6 导航壳覆盖；v1.7 场景色生命周期）：
    // 由当前页 LibraryRoute/DetailsRoute 经 onSceneSeedChange 回传封面/推荐图取色种子。
    //
    // 生命周期（v1.7，解决「进出场景页 / 场景页间加载态闪回全局色 + 闪切」）：
    // - sceneSeed 持有「最近一次成功取色」的种子。场景页翻页、场景页间切换、新场景页图片加载中均保留，
    //   不因路由变化清空——新场景页加载期间以上一场景色作底色，待其图片出现、取色成功后再过渡到新封面色。
    //   这是用户明确要求（加载态不恢复应用主题色、两个动态主题页之间在图片出现后过渡切换），非隐藏兜底。
    // - 仅当「离开场景动态上下文」时才清空 sceneSeed：当前路由非场景页，或当前场景页动态主题已关闭。
    //   清空后 sceneTarget=globalScheme，导航壳经 animateColorSchemeAsState 平滑过渡回全局调色板。
    // - 场景页加载中 / 取色失败回传 null 时不清空（保留上一成功种子作加载态底色）；清空时机由下方
    //   LaunchedEffect(currentRoute, currentSceneDynamicEnabled) 统一控制，不由回传 null 触发。
    var sceneSeed by remember { mutableStateOf<Color?>(null) }

    // 当前路由是否为「动态主题开启的场景页」（Library / Details 且对应开关开启）。
    // 用于判定是否仍处于场景动态上下文——仅在离开该上下文时清空 sceneSeed。
    val currentSceneDynamicEnabled: Boolean = when (currentRoute) {
        is AppRoute.Library -> libraryDynamicThemeEnabled
        is AppRoute.Details -> detailDynamicThemeEnabled
        else -> false
    }
    // 离开场景动态上下文（非场景路由，或场景路由但动态主题关）时清空 sceneSeed，导航壳缓动回全局调色板。
    // 仍在场景上下文内（含场景页间切换、场景页加载态）时不清空，保留上一成功种子作加载态底色。
    LaunchedEffect(currentRoute, currentSceneDynamicEnabled) {
        if (!currentSceneDynamicEnabled) sceneSeed = null
    }
    // 场景种子回传：仅非空 seed 更新 sceneSeed；null（场景页加载中 / 取色失败）不清空，保留上一成功种子。
    // 清空时机由上方 LaunchedEffect 统一控制。SideEffect + Color 值类型结构相等，不会因 resolveColorScheme
    // 每次返回新实例触发重组循环。
    val onSceneSeedChange: (Color?) -> Unit = { seed ->
        if (seed != null) sceneSeed = seed
    }

    // 整页毛玻璃背景图源（媒体库 / 详情，全窗口，含侧边栏区域）：由当前场景页经 onPageBackdropChange 回传，
    // 导航壳据此在侧边栏与内容区之下铺一张横跨整窗的模糊图 + 遮罩（见 NavigationFrostedBackdrop）。
    // 生命周期与 sceneSeed 同构：加载中 / 未取到图（回传 null）时保留上一成功图源作底色，避免闪切；
    // 仅当离开「毛玻璃场景上下文」（非场景路由 / 毛玻璃开关关闭）时清空、导航壳缓动回纯色底。
    var pageBackdropUrl by remember { mutableStateOf<String?>(null) }
    // 当前路由是否为「毛玻璃开启的场景页」（Library / Details 且整页毛玻璃开关开启）。
    val currentSceneFrostedEnabled: Boolean = frostedPageBackgroundEnabled && when (currentRoute) {
        is AppRoute.Library, is AppRoute.Details -> true
        else -> false
    }
    LaunchedEffect(currentRoute, currentSceneFrostedEnabled) {
        if (!currentSceneFrostedEnabled) pageBackdropUrl = null
    }
    // 图源回传：仅非空 URL 更新（加载中 / 无图回传 null 不清空，保留上一成功图源）；清空时机由上方效果统一控制。
    val onPageBackdropChange: (String?) -> Unit = { url ->
        if (url != null) pageBackdropUrl = url
    }
    // 外观设置预览用：保留最近一张背景图 URL（不受导航切换清空影响），供外观设置页拖动滑块时实时预览。
    var lastKnownBackdropUrl by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pageBackdropUrl) {
        if (pageBackdropUrl != null) lastKnownBackdropUrl = pageBackdropUrl
    }
    // 外观设置页拖动毛玻璃滑块时进入预览态：把 lastKnownBackdropUrl 喂给真正的导航壳背景层，使整窗（含侧边栏）
    // 呈现与详情页完全一致的毛玻璃预览；松手退出，导航壳背景层随 Crossfade 复原。设置页正文淡出仅留拖拽条。
    val frostedPreviewActiveState = remember { mutableStateOf(false) }
    var frostedPreviewActive by frostedPreviewActiveState
    // 预览态退出信号（计数器）：预览态收到返回 / Esc 时自增，经 AppearanceRoute 传入外观页触发退出预览
    // （而非导航返回 / 退出页面）。满足「可通过返回按钮、esc 退出预览」。
    val frostedPreviewExitSignalState = remember { mutableStateOf(0) }
    // 安全复位：离开外观设置页时强制退出预览态，避免松手回调偶发缺失导致预览态残留（非静默兜底，是显式的
    // 生命周期边界复位——预览仅在外观设置页有意义）。
    LaunchedEffect(currentRoute) {
        if (currentRoute !is AppRoute.AppearanceSettings) frostedPreviewActive = false
    }
    // 导航壳实际使用的背景图源：预览态用 lastKnownBackdropUrl（覆盖当前 pageBackdropUrl——设置页本无背景），
    // 否则用场景页回传的 pageBackdropUrl。预览态进出切换背景图源，导航壳内 Crossfade 负责淡入 / 复原过渡。
    val effectiveFrostedBackdropUrl: String? =
        if (frostedPreviewActive) lastKnownBackdropUrl else pageBackdropUrl

    // 场景主题解析目标使用结构稳定的输入值，而非每次重组新建的 ColorScheme 实例。顶层 tab transition
    // running 时协调器保持切换开始前已提交目标；真正 idle 后直接提交本次重组看到的 latest target，
    // 因而快速连续切 tab 或期间 seed 再变化都只落最终值、不补播中间主题动画（ADR-0031 v1.12）。
    val latestSceneThemeTarget = SceneThemeTarget(
        themeMode = themeMode,
        systemInDark = systemInDark,
        seed = sceneSeed ?: globalSeed,
        amoledBlack = amoledBlack,
    )
    val sceneThemeTargetCoordinator = remember {
        PageTransitionThemeTargetCoordinator(initialTarget = latestSceneThemeTarget)
    }
    val committedSceneThemeTarget = sceneThemeTargetCoordinator.targetFor(
        latestTarget = latestSceneThemeTarget,
        // ADR-0033 v1.7：门控从「仅顶层标签 fade」扩展到「一切页面过渡」，含 NavDisplay 栈内 push/pop
        // 横向滑动（媒体库→详情 / →分区浏览）。归档调查（08-19）测到的乘法成本对两类过渡同样成立——
        // 栈内滑动期同样保留来源页与目标页两棵树，而 v1.6 明确把栈内 push/pop 排除在外。
        //
        // 仍显式或上 tabTransitionRunning，而不是只读 registry：registry 经 DisposableEffect 登记，
        // 比组合晚一帧；标签互切时目标色与切换同帧变化（activeTab 一变，currentSceneDynamicEnabled 随之
        // 变化并清 sceneSeed），差这一帧就会先提交新目标、动画照跑，门控失效。
        //
        // ADR-0033 v1.8：栈内滑动同样有这一帧空档，此前误判为「无此风险」。理由曾是「新页要等数据 +
        // 取色才上报 seed，早已过了首帧」——但那只覆盖「新种子到来」这一种目标变化，漏掉了另一种：
        // 上方 LaunchedEffect(currentRoute, currentSceneDynamicEnabled) 离开场景页时清空 sceneSeed，
        // 它不等任何数据，就落在这一帧空档里。真机实测该漏洞使「媒体库 → 分区浏览」100% 掉帧
        // （见 docs/history/legacy/fix-reports/stage-8-page-transition-jank-ledger.md）。故补传 route + registrationEpoch，
        // 由协调器判定 running 是否已权威。
        route = currentRoute,
        registrationEpoch = pageTransitions.registrationEpoch,
        transitionRunning = tabTransitionRunning || pageTransitions.running,
    )
    val sceneTarget: ColorScheme = rememberResolvedColorScheme(
        mode = committedSceneThemeTarget.themeMode,
        systemInDark = committedSceneThemeTarget.systemInDark,
        seed = committedSceneThemeTarget.seed,
        amoled = committedSceneThemeTarget.amoledBlack,
    )
    // 全色板缓动过渡（时长 = SceneThemeTransitionMillis = 480ms，已与图片 crossfade 解耦，非新增硬编码超时）：
    // 用户要求「减缓全局主题色切换时的过渡速度」，故从旧 300ms 上调；场景页翻页 / 场景页间切换 / 进出场景页 /
    // 取色成功时整棵导航壳颜色平滑过渡，避免侧边栏与内容区不同步跳变。无条件调用（Composable hooks 规则）；
    // 目标与当前各字段结构相等时无实际动画。
    // v1.7：始终用缓动方案——离开场景页时也由 animateColorSchemeAsState 从场景色平滑过渡到全局目标，
    // 不再用 sceneSeed!=null 条件切换（条件切换会在 null 边界闪切，违反「过渡而非闪切」）。
    // AnimatedSceneTheme below owns the frame-by-frame reads; AppShell only reads the target.

    // 播放页 ColorScheme（ADR-0031 §4.1 v1.11）：始终深色沉浸方案，但强调色跟随用户调色板种子色。
    // isDark = true 固定深色（不受全局 themeMode / 场景 sceneSeed 影响，保持沉浸式播放本意）；
    // seed = globalSeed（调色板或系统强调色，与全局同色源，见 §2.6），使进度条 / 选中高亮 / 错误色等
    // colorScheme 着色遵守调色板。amoled = false：保持既有沉浸深色表面（非纯黑），仅新增「强调色跟随调色板」，
    // 不改动播放页表面明度（零表面回归）。globalSeed 恒非空（系统强调色或调色板种子色，见上方 §2.6 色源），
    // 故播放页强调色始终经 dynamicColorScheme 由种子色 tonal 派生。
    val playerColorScheme: ColorScheme =
        rememberResolvedColorScheme(ThemeMode.Dark, systemInDark = true, seed = globalSeed, amoled = false)

    return AppSceneTheme(
        sceneTarget, playerColorScheme, effectiveFrostedBackdropUrl,
        onSceneSeedChange, onPageBackdropChange,
        frostedPreviewActiveState, frostedPreviewExitSignalState,
    )
}
