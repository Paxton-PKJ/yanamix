# Stage 8 Scene Backdrop Handoff Fix Report

## Problem

① 媒体库页面与媒体详情页互相切换、以及不同服务器的媒体库互相切换时，若切换前后两侧都开启了整页毛玻璃背景，
整窗背景不是从旧图直接过渡到新图，而是先退化成实色背景、等新图加载完成后才「跳」成新页面的毛玻璃背景。

② 背景切换不应与页面过渡动画同时进行——两张全窗模糊图的 crossfade 叠在页面滑动 / 淡入淡出上会掉帧；
应当等页面过渡动画结束后再切换背景。

③ 开启毛玻璃后，切换媒体库的过程是「保持上一个媒体库的毛玻璃背景 → 突然显示纯色占位 → 推荐图片加载完成
→ 背景图切换完成」。中间那块纯色占位的突然出现观感极差。媒体详情页顶部大图同样如此。

## Root Cause

整窗毛玻璃背景由导航壳统一绘制（`NavigationFrostedBackdrop`，ADR-0031 v1.6 上提），图源由场景页经
`onPageBackdropChange` 上报。上报侧的生命周期是对的：app-shell 的 `onPageBackdropChange` **忽略 null**
（`App.kt`「仅非空 URL 更新」），故新页加载期间 `pageBackdropUrl` 仍是旧页那张，背景不会提前清空。

问题在**换图那一层**：`NavigationFrostedBackdrop` 用 `Crossfade(targetState = imageUrl)` 做换图过渡，
而 `Crossfade` 是**按时间推进**的——目标一变就立刻开始淡出旧槽位、淡入新槽位。这带来两个后果：

- 对 ①：新槽位此刻通常还没有像素。新图未加载完成时 `AsyncMediaImage` 的 loading 分支画的是
  `ImagePlaceholder(null)`，即**不透明的 `surfaceVariant` 方块**；且该层 `transitionPolicy = Preload`，
  图到了也不在层内淡入（`shouldAnimateImageTransition` 对 `Preload` 返回 false），是直接出现。
  于是 480ms（`SceneThemeTransitionMillis`）过渡走完时画面已是一整片实色，新图到位那一刻再硬切。
  跨页与跨服务器切换恰恰都是「新图不在内存缓存里」的场景，所以每次都能看到。
- 对 ②：换图与页面过渡动画各自独立起跑，谁也不等谁。图已在缓存里时（例如从详情返回媒体库、
  或切回刚看过的服务器）换图立刻开始，正好压在页面滑动上。

③ 是另一处独立根因，在**媒体库 hero 自身**而非导航壳：`RecommendationPageBackground` 的外层 Box 恒铺
不透明 `MaterialTheme.colorScheme.surfaceVariant`，`AsyncMediaImage` 内部的加载 / 错误占位
（`ImagePlaceholder`）也是同色不透明。整窗毛玻璃底铺在页面之下，hero 这块不透明底正好把它盖住，
于是切库 / 切服务器时先看到一整块纯色，等 hero 图到位才恢复。

该不透明底不是随手写的，它承载一条既有不变量（§四 无缝切换）：翻页过渡时**入场层**必须不透明，
否则会透出下层离场页、并露出离场页视差左移在右侧留下的容器缝（旧实现正因未保证这点出现过
「上一页仍占大部分 + 右侧纯深色 + 闪现铺满」）。但该不变量只对入场层成立——静止页与离场层下方
并没有需要遮挡的东西。原实现对三种角色一视同仁，才把「翻页需要」误用成了「恒需要」。

详情页 `DetailsHeroBackdrop` 是同一形态的两处：`backdropUrl != null` 但图未加载时走 `AsyncMediaImage`
的默认不透明占位；`backdropUrl == null` 时显式铺一层 `surfaceVariant`。详情页 hero **没有翻页舞台**，
不存在需要被入场层遮挡的离场页，故不涉及上述不变量。

## Fix

### 换图时机门控

新增 `rememberSettledImageSource(url, deferAdvance, warm)`（`shared/ui/foundation/.../image/SettledImageSource.kt`）：
返回的图源只在 **`warm` 完成** 且 **`deferAdvance` 为 false** 后才推进。`NavigationFrostedBackdrop` 据此
驱动 `Crossfade`，故过渡两端都是已就绪的图，且不与页面过渡动画同时跑。

- `warm` 用既有的 `rememberImagePreloadExecutor()`，请求 `fullSize = true`，与该层显示请求同口径。
  预热能精确命中显示层要用的那条缓存，靠的是既有约定：`buildYanamixImageRequest` 无条件
  `size(Size.ORIGINAL)` 且 `memoryCacheKey = identity.memoryCacheKey`（只由 source + decodeClass 决定），
  其注释已明确「让预热与在屏路径产出同尺寸位图」（ADR-0030/0045）。因此**请求总数不变**：未缓存时预热是
  唯一那次网络请求，显示层随后走内存缓存；已缓存时预热本身即内存命中、立即返回。
- 预热**不受过渡门控**：它只是后台取图 + 解码，不占主线程、也不上 GPU（位图上传发生在首次真正绘制，
  即换图之后）。提前热好才能在过渡一结束就立刻换图，而不是过渡结束后再等下载。
- `ImagePreloadRole` 新增 `SceneBackdropHandoff`。角色只用于日志归因（`ImagePreloadEvent.role`），
  不改变执行路径；单独取名是因为这次预热不是投机预热，而是「换图的前置条件」。

### 页面过渡动画状态

新增 `PageTransitionRegistry`（`shared/ui/foundation/.../transition/PageTransitionRegistry.kt`）：一张计数式
登记表 + `Register(active)` composable，`running` 表示是否有任一页面过渡在跑。判定一律直接问真实
`Transition`，**不用 delay / 超时 / 轮询推测动画结束**（与 ADR-0033 v1.6 的 tabTransition 同口径）。

为什么是登记表而不是一个布尔参数：栈内横向滑动由 `NavDisplay` 内部的 `AnimatedContent` 驱动，壳层拿不到
那个 `Transition`；但每个条目的内容都能经 Nav3 的 `LocalNavAnimatedContentScope` 读到驱动自身 enter/exit 的
那个 `Transition`。故：

- `App.kt` 顶层：`pageTransitions.Register(tabTransitionRunning)`（标签互切淡入淡出）。
- `App.kt` 的 `entryProvider` 条目包装内：读 `LocalNavAnimatedContentScope.current.transition` 并登记
  （栈内 push/pop 横向滑动）。进场与离场两个条目会同时在动，故用计数而非布尔。

`YanamixNavigationScaffold` 新增 `pageTransitions: PageTransitionRegistry? = null` 参数，透传给背景层。
**只有背景层读 `running`**：本类持有 Compose 状态，谁读谁重组——在壳层顶部读会让整棵导航壳在每次过渡起止
各重组一次，与本次要解决的性能问题自相矛盾。

### hero 占位底按角色区分（③）

`RecommendationStageBackgroundLayer` 按角色算出 `opaquePlaceholder`，向下贯穿到
`RecommendationPageBackground` / `RecommendationBackdropImage`：

```kotlin
val opaquePlaceholder = !frostedPageBackgroundEnabled || role == RecommendationStageRole.Incoming
```

- **入场层**（`Incoming`）保持不透明：§四 无缝切换不变量的前提，不动。
- **静止页 / 离场层**在毛玻璃态改为透明：整层不铺 `surfaceVariant`，且把 `AsyncMediaImage` 的
  `loadingContent` / `errorContent` 换成空槽 `TransparentImageSlot`。两处都要改——`AsyncMediaImage`
  的默认占位同样是不透明 `surfaceVariant`，只改外层会被它盖住，等于没改。
- **毛玻璃关闭**时一律保持原不透明占位：那时页面自绘纯色 `background`，占位与之同色本就不突兀。

顺带修正一处既有失准：hero 前景文字 / logo 的明暗判定（ADR-0050 的 `isNeutralPageForegroundLight`）
采样的是导航壳毛玻璃底，而此前 hero 那块不透明 `surfaceVariant` 会盖在它上面——判定依据与实际渲染
并不一致。改透明后二者重新对齐。

详情页 `DetailsHeroBackdrop` 按同一原则处理，规则更简单——它没有翻页舞台，故毛玻璃态下无条件透明：

- `backdropUrl != null` 图未就绪：`loadingContent` / `errorContent` 换成 `TransparentImageSlot`。
- `backdropUrl == null`：毛玻璃态整层不画（`else if (!frostedPageBackgroundEnabled)`），纯色态保留原
  `surfaceVariant` 铺底。

## Added Branch

- 触发条件：导航壳整窗毛玻璃背景的图源变化，且新图源与当前已交接图源不同。
- 目的：换图过渡两端都是已就绪的图（消除中段实色），且不与页面过渡动画同时跑（消除掉帧）。
- 影响范围：仅 `NavigationFrostedBackdrop` 的换图时机。上报侧生命周期、`frostedAlpha` 进出毛玻璃的
  淡入淡出、ADR-0050 的平均色采样链路都不变（采样仍由显示层 `onImageLoaded` 触发）。
- 正常路径：图源未变化 / 首个图源 / 图源置空时不发起交接，行为与此前完全一致。
- 错误路径：预热取不到图时**照常推进**，让它走到与不做本门控时相同的「无图」结局；不停在上一页的图上
  （那会让背景与当前页面长期不符），也不吞异常——`ImagePreloadExecutor` 的失败是正常返回 `Failure`，
  只有取消才抛 `CancellationException`（交接在途时 `url` 再变即取消，只落最后一次意图）。

## No Added Limit

本次未在生产代码新增任何超时、长度上限、条数上限、重试上限或截断逻辑。交接没有时间上限：新图慢就多等、
过渡没结束就再等，期间旧图继续显示；用户此时看到的是上一页的毛玻璃底，而非纯色或空白，故不需要
「等太久就放弃」这类兜底。等待的结束条件全部来自真实事件（预热返回、`Transition` 转 idle），没有计时推测。

唯一新增的时间常量在**测试**里：`LibraryRecommendationPageRestoreDesktopTest` 的
`waitUntil(timeoutMillis = 30_000)`。原因是 `waitUntil` 的超时是真实时间、而翻页过渡要靠它推进虚拟时钟，
默认 1s 在多模块测试并发跑时会偶发超时（已实测复现）。这是测试等待上限，不进生产路径。

## Not Covered

页面内部的内容淡入淡出（`ActiveServerContent` / `ServerBoundContent` 的 `AnimatedContent`）未登记进
`PageTransitionRegistry`。它们是「同一页内换内容」而非页面间过渡；且切服务器必然先走一次真加载才会上报
新背景图，正常不会与那 300ms 淡入淡出重叠。若日后实测发现重叠掉帧，按同一登记表补登即可（无需改门控）。

推荐区**空态占位卡**（`RecommendationEmptyPlaceholder`，可见分区无可推荐内容时出现）仍铺不透明
`surfaceVariant`，本次未动。它不是「图片加载中的临时占位」而是一个稳定的空态卡片；且此时场景页本就没有
背景图可上报、导航壳毛玻璃底同样为空，二者一致，不构成 ③ 描述的那种闪现。

分类 rail 卡片（180×100）的 `surfaceVariant` 底同样未动：小卡片有自己的圆角容器设计，不属于整窗毛玻璃
被遮挡的问题。详情页的海报卡 / 集卡 / 演职人员卡同理未动。

## Verification

- 新增 `shared/ui/foundation/src/desktopTest/.../image/SettledImageSourceDesktopTest.kt`（5 例）：
  - 新图源就绪前必须继续显示旧图，就绪后才交接；
  - **图已就绪也要等页面过渡动画结束才换图**，且预热不受该门控（过渡中就已热好）；
  - 预热失败（正常返回）也推进，不会永远停在上一页的图；
  - 交接在途时更新的图源取代旧意图，不经过中间那张；
  - 重复上报同一图源不发起交接。
  - 反向验证：把「等过渡结束」那一步改成不等，`readySourceStillWaitsForThePageTransitionToFinish`
    立即失败（`过渡动画进行中不得换图 expected:<[first]> but was:<[second]>`）。
- 新增 `shared/ui/foundation/src/desktopTest/.../transition/PageTransitionRegistryDesktopTest.kt`（2 例）：
  进场 + 离场同时在动时仍算「进行中」（故必须计数而非布尔）；调用点在动画途中离开组合时登记随之注销
  （否则计数漏减，背景从此再也不换图）。
- 新增 `shared/app-shell/src/desktopTest/.../navigation/NavEntryPageTransitionSignalDesktopTest.kt`（2 例）：
  用与 `App.kt` 同构的条目包装 + 同样的横向滑动 spec 驱动真实 `NavDisplay`，断言 push / pop 滑动进行中
  `registry.running` 为真、滑完回到 idle。这条假设若不成立，整个「过渡后再换图」会**静默失效**
  （不报错也看不出来），故单独钉住，同时守住后续 Nav3 版本升级。为此给 app-shell 新增 `desktopTest`
  依赖（`compose.desktop.currentOs` + `ui-test-junit4`），与 ui.foundation / icon-management 既有写法一致。
- 新增 `shared/feature/library/src/desktopTest/.../LibraryRecommendationHeroPlaceholderDesktopTest.kt`（2 例）：
  用**无任何图片**的条目构造「图片永远不就绪」这一稳定状态（不触发任何图片加载），把 `LibraryScreen`
  叠在一块站位色上，取 hero 上部中央像素：
  - 毛玻璃开启 → 像素等于站位色（不铺任何底，透出下方整窗毛玻璃）；
  - 毛玻璃关闭 → 像素等于 `surfaceVariant`（原不透明占位不变）。
  - 反向验证：把 `opaquePlaceholder` 改回恒为 true，第一例立即失败
    （`expected:<-8708190> but was:<-1580820>`，即取到 `surfaceVariant`）。
- 新增 `shared/feature/details/src/desktopTest/.../DetailsHeroPlaceholderDesktopTest.kt`（2 例）：
  同样用无图 `MediaDetail` 构造「图片永远不就绪」，取窗口上部中央像素（hero 占页面上方 55%）。
  这里按 root 取图而不是按节点——无图片时 hero 内根本没有可命中的图片节点，正是本测试要覆盖的状态。
  - 反向验证：两处改回原样后第一例立即失败（同样取到 `surfaceVariant`）。
- 已运行 `.\gradlew.bat --continue :shared:ui:foundation:desktopTest :shared:app-shell:allTests
  :shared:feature:library:allTests :app:desktop:compileKotlin :app:android-mobile:compileDebugKotlin
  :app:android-tv:compileDebugKotlin`：编译与 library 全量测试通过；测试失败仅剩两处**既有失败**，
  均已 `git stash` 到未改动状态复跑确认与本次无关：
  - `ResolveColorSchemeTest` 4 例（`LightColorScheme.background` 与 `resolveColorScheme` 亮色结果不一致：
    期望 `0.972549…`，实际 `0.9411765…`）；
  - `AppNavigationStateTest.entryHolderScopeCancelledOnPopAndRecreatedFresh` 1 例（`Expected value to be false`）。
- **未做真机 / 真实服务器的目视确认**：需要两台已登录服务器与真实媒体库图源，本次以自动化测试锁住
  交接时机与过渡信号这两处根因逻辑。

## Risk

预热与显示层共用 `identity.memoryCacheKey`，故内存缓存被清空（如 `identityRevision` 变化、内存压力驱逐）
时显示层可能仍需重新加载。此时退化为修复前的行为（过渡中段可能露出实色），不是新增风险。

交接期间旧图会多显示一段时间（等长于「新图加载耗时 + 剩余过渡时长」）。这正是本次要的行为，但也意味着
「新页已到、背景还是上一页」的窗口比此前更长；该窗口内背景是上一页的毛玻璃底而非纯色，与 ADR-0031 v1.7
「加载中保留上一成功图源作底色」的既有取向一致。

`PageTransitionRegistry` 的计数依赖 `Register` 的注销正确执行。漏减会让 `running` 永久为真、背景再也不换图；
该风险已由「调用点离开组合即注销」的测试直接覆盖。

hero 透明占位改变的是「图片未就绪时那块区域画什么」。毛玻璃态下它此刻透出的是**上一页 / 上一个库的**
模糊背景，而不是与当前 hero 内容对应的图——这正是本次想要的连续感，但也意味着这段时间里 hero 文字压在
旧图的模糊底上。文字可读性由 ADR-0050 按真实背景采样保证（且采样对象正是那张旧图，判定与渲染一致，
比改动前更准）。若某天希望这段时间显示别的东西（例如 hero 自身的低清缩略预览），应在此处扩展而非退回纯色。
