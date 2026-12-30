# 主题、场景色与页面可读性

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["ui/theme","ui/page-readability"],"sources":["docs/adr/0031-stage-8-theme-system.md","docs/adr/0050-frosted-page-text-contrast-adaptation.md","docs/development/ui/root-transition-theme.md"]} -->

本专题收敛 Stage 8 §5.8 的长期契约。决定与理由保留于 [主题系统 ADR](../../adr/0031-stage-8-theme-system.md)（特别是 v1.6–v1.13）和 [页面对比度 ADR](../../adr/0050-frosted-page-text-contrast-adaptation.md)（v1.2–v1.6）；旧提案、旧基线与验收原文保留于 Stage 8 history。本次只整理文档，源码核对基线为 `58cac656`，不代表重新通过应用或真机验收。

## 归属与解析

- `ui/foundation` 的 `YanamixTheme` 只接收已解析的 `ColorScheme` 和内容；`resolveColorScheme(mode, systemInDark, seed, amoled)` 负责深浅、种子色与 AMOLED 派生。不恢复多参数优先级链，也不让 feature 再实现一套解析规则。
- app-shell 在组合内以这四个输入记忆解析目标；无关状态或动画帧重组复用同一色板，任一输入改变则重新解析。纯解析函数与无条件全色板动画保持原职责，不新增跨组合种子缓存。
- 平台层负责系统外观能力，data 的 `SettingsRepository` 负责持久偏好及响应式流，app-shell 收集、组合并注入；feature 不直接调用平台 API。
- 当前平台接口实际为 `isSystemInDarkTheme: StateFlow<Boolean>` 与 `systemAccentColorArgb: StateFlow<Long?>`，后者为 packed ARGB；UI 转成 `Color`。旧 ADR 中 `StateFlow<Color?>` 是早期草图，不据此向 platform/api 添加 Compose 依赖。
- `SettingsStore` 不增加监听接口；Repository 写入先完成持久化，再发布 flow。此约定不授权吞掉读写失败。
- MaterialKolor 用于色板生成及 Desktop 量化；Android 取色使用 Android 专属 palette 依赖。实际版本由 version catalog 维护，不在规范中复制一个独立版本真相源。

## 色源与作用域

1. 深浅模式是基础：Light / Dark / Auto；Auto 消费平台深浅状态。
2. 全局种子由系统强调色与预设调色板二选一。保留 `dynamicColorEnabled` 与 `selectedPalette` 两个字段，启用系统强调色不清除调色板选择；系统强调色不可用时 UI 明示不可用、保留持久值，渲染使用调色板。不能把“保存的开关值”误称为“此刻有系统强调色”。
3. Library 与 Details 的动态主题开关独立。场景种子覆盖整棵导航壳（内容、侧栏、底栏、竖屏抽屉），不再仅覆盖 Route 子树；`windowOverlay` 不因此成为场景子树。
4. AMOLED 仅在最终深色时把 `background` / `surface` 置黑，其他着色仍由种子派生；这一派生在场景种子之后。
5. 播放器是明确例外：始终深色，强调色使用全局种子而非场景种子，`amoled=false` 保持既有沉浸表面；不是完全忽略用户调色板。原有视频叠层黑白前景不因本规范改动。

外观入口仍是 Settings 内的 push 子页，不新增顶层目的地；控件样式见 [外观选择](appearance-selection.md)，路由见 [导航地图](../../architecture/navigation.md)。新增文案遵守应用语言，现有用户可见文本不改。

## 场景生命周期与动画

- feature 上报种子 `Color?`，不回传每次新建的 `ColorScheme`。Library 主视觉取色不使用透明 Logo；Details 使用封面。消费已加载图片，不重复发请求。
- Desktop 的封面取色与壳背景平均色只读取既有 Java2D 分析缩图选中的行/像素，保留最长边112/256、BGRA→非预乘sRGB转换及SrcOver舍入，避免先把整张大图复制到JVM数组。Coil位图、显示质量与请求尺寸不变；Hero局部亮度分析仍沿用其原实现。像素等价、生产种子/平均色与读取失败传播由 `AnalysisImageTest` 覆盖，实机启动性能单独验收。
- `sceneSeed` 保留最近成功结果；场景内加载中/取色失败上报 null 不清空，也不闪回全局色。仅离开场景动态上下文或关闭对应开关才清空；无历史成功种子的初次进入使用全局色，不新增冷启动种子缓存。
- 种子变化有确定性订阅；不能依赖无关 Route 重组顺带上报。推荐区主导图跨过半个视口时离散切换取色目标，色板自身缓动，不能退回只在松手后换色。
- 始终调用全色板动画，包括场景色退出到全局色；不在null边界跳变。当前顶层tab与登记的栈内push/pop都与主题动画错峰，并处理路由改变后的登记空档；精确规则只维护在[根过渡与主题动画](root-transition-theme.md)。主题ADR v1.12仍写“栈内不门控”的旧局部范围，已由Nav3 ADR后续v1.7/v1.8替代，不因本批重写整个ADR。
- AppShell只读取目标色板，逐帧动画值由可重启的 `AnimatedSceneTheme` 在主题提供位置读取；避免颜色动画让整个AppShell每帧重执行。不能把读取移回壳层或取消该重启作用域来整理代码。全部颜色角色、目标协调与动画语义保留，相关颜色消费者仍随动画更新。
- 色板发布节奏（2026-10-30 用户批准，修订上一条“相关颜色消费者仍随动画更新”的频率）：`AnimatedSceneTheme` 使用 `animateColorSchemeAsPacedState`，48 个字段仍逐帧插值，但向下游发布新 `ColorScheme` 最多每 1/60 秒一次（`SceneThemePublishIntervalNanos`），其间返回同一实例。原因：`ColorScheme` 无 `equals`，`MaterialTheme` 以 static local 下发，每个新实例都让整个导航壳无法跳过重组；165Hz 屏上一次 480ms 过渡由最多约 79 次降到约 29 次（自动化测得原实现换色 73 帧、发布 28 次）。不变的部分：480ms 时长、缓动曲线、插值方式、页面过渡门控、结束色；每次发布的颜色等于原实现同一帧的值，到达目标立即发布，静止时不请求帧。60Hz 及以下屏幕与逐帧发布相同，其他动画仍按刷新率运行。代价是高刷屏上颜色分级等同 60Hz；冷启动单帧已超过 16.7ms 时几乎不省。要改变节奏或改回逐帧发布须用户确认。过程与验证见[第二批 work（归档索引）](../../history/archive.md#source-10636908e8883dfcb15a653027e4c98ab09b9163)。
- 既有全色板 480ms、顶层 tab 300ms 是视觉节奏，不是请求超时，也不据此添加 delay 或轮询。推荐 Hero 已在后续舞台模型重构中使用 `RecommendationTransitionDurationMillis=420`，吸附按剩余进度派生；旧主题 ADR 的 260ms 只保留为历史。推荐调度与版本来源见 [图片规范](image-loading.md)，不在主题专题维护第二份动画参数表。

## 连续绘制值与图源交接分开

2026-10-03在`f48c85a3`核对[帧内工作](../../fix-reports/stage-8-transition-frame-work.md)和[背景交接](../../fix-reports/stage-8-scene-backdrop-handoff.md)：NavigationFrostedContext当前稳定持State<Float>，alpha连续量在drawBehind/graphicsLayer读取，visible等阶跃用derivedStateOf；TopAddedPaddingValues已有equals/hashCode。不恢复旧裸Float的static local或顶层逐帧读值，也不由根计数下降断言所有子节点/GPU工作均消失。

种子目标、原始pageBackdropUrl、已交接settledImageUrl和显示层平均色是不同轴。两个Library/Details场景各按主题/毛玻璃开关判断；回传null保留最近成功值，离开对应上下文才清。背景层局部读registry.running、主题门控在App根读running/epoch，各有必要范围；旧“只有背景层能读登记表”不能覆盖后续主题消费者。预热完成不直接代表平均色已采样，取色仍由显示层onImageLoaded推进，连续等待与失败语义见[图片专题](image-loading.md)。

当前AnimateColorScheme.copy为48项逐字段动画；历史47/48表述保留各自口径，不当作收益倍数。本批未反编译Material3或重验原JFR热点，不将报告对static local与后续可变色字段的不同解释强行合并为全版本机制保证。

## 毛玻璃页面可读性

- Library/Details 页面文本依据导航壳提供的 `FrostedPageBackground`：按真实绘制顺序合成模糊图平均色、主题底色和用户遮罩；不能只看主题 `background` 推断实际背景。
- 可读性使用既有 WCAG AA 4.5:1 判据；不足时在保留原 alpha 的黑/白中取对比度更好的颜色。二值前景、Logo 明暗素材、指示点、halo 与成对错误色共享同一明暗结论，不另设 `luminance < 0.5` 第二套阈值。
- 主题色前景只缓动校正差量；中性黑白与成对色直接缓动结果，文本和顶部按钮共用既有 300ms 常量。Logo 素材选择与预热侧判据保持二值，不能对资源身份插值。
- hero 原图顶部按钮仍用局部采样；滚出 hero 或图片未就绪时才使用页面背景判据。毛玻璃关闭时保留主题默认语义。
- 不透明容器、弹窗、菜单等不纳入页面反色；侧栏/底栏/抽屉的文本可读性扩面仍是独立待办，不能把场景色覆盖范围等同于文本校正范围。
- ADR-0050 v1.5“跳过 hero 自绘模糊铺底”的改法已由 v1.6 回退；不得以本次提取恢复。成本观测仍保留，不能把回退改法误写为推翻全部实验事实。
- 平均色是既有近似，不声称逐像素正确或所有动画中间帧均达到 4.5:1；不修改用户遮罩范围来掩盖误判。

## 持久化与未决差异

六个原主题键为 `theme_mode`、`dynamic_color_enabled`、`selected_palette`、`amoled_black`、`library_dynamic_theme_enabled`、`detail_dynamic_theme_enabled`；完整常量在 `SettingsRepository`，新增偏好不在此维护重复字段总表。

旧 `dark_theme` 迁移的历史文字存在矛盾：[主题系统 ADR-0031](../../adr/0031-stage-8-theme-system.md) §6 同时写“true→dark / false→light”与“存在旧键时默认 auto”。当前 `migrateLegacyDarkThemeKey` 实际保留已有新键，只有新键缺失才按旧 Boolean 映射；无旧键时读默认 Auto，旧键不删。这是源码事实，不是本次重新决定兼容语义。若要改变映射需用户裁定和迁移测试；不能照歧义句覆盖已有用户偏好。

## 验证要求

主题修改覆盖模式/种子/AMOLED 优先级、系统能力缺席、持久化先后、旧键迁移、场景切换和空 seed、播放器独立色源；性能修改覆盖根过渡的真实生命周期。可读性覆盖合成顺序、二值与颜色判据一致、hero/内容背景分界、关闭毛玻璃及已回退的改法。历史“已编译/已截图”只适用于原记录版本，本迁移不替代真实双平台体验验收。
