# ADR-0035: 弹幕字体切换、粗体开关与字体文件导入

- 状态：已接受
- 日期：2026-07-03
- 关联：ADR-0030（许可证边界）、ADR-0031（编排归属）、ADR-0033（渲染重写 + 即时生效 config + 缓存 key）、
  弹幕 stage plan v1.14、`docs/stage-follow-ups.md`

## 背景

用户要求：

1. **overlay 弹幕设置（D6 播放器内面板）** 增加字体切换 + 粗体开关。
2. **设置页弹幕项目（D5）** 增加字体文件导入 + 字体切换 + 粗体开关。

`/grilling` 拷问后确定的实现口径：

- 字体来源 = 平台默认 + 用户导入字体（不内置字体列表）。
- 导入字体显示名 = 从字体文件内部 name table 读 family name（**不**弹重命名对话框）。
- family name 解析放 `danmaku-api` commonMain 统一实现（跨平台一致；Android `Typeface` 不暴露 family name）。
- 仅支持 `.ttf` / `.otf`。
- 直接实现后补文档。

## 决策

### 1. 数据模型：`DanmakuConfig` 增 `fontId` / `bold`

- `DanmakuConfig.fontId: String? = null`（null = 平台默认字体；非空指向已导入字体 `DanmakuFontEntry.id`）。
- `DanmakuConfig.bold: Boolean = false`（true → `TextStyle.fontWeight = Bold`，单 face 字体由 Skia 合成伪粗）。
- D5 设置页与 D6 播放器面板**共用同一份 `DanmakuConfig`**，双向均经 `DanmakuSettingsRepository.setConfig` 持久化，互为一致（在任一入口切字体/粗体，另一入口即反映）。
- 序列化沿用既有 DTO + `Json { ignoreUnknownKeys = true; encodeDefaults = false }`：`fontId=null` / `bold=false` 默认值不写出，旧配置文件 round-trip 仍正确（缺字段回退默认）。
- **read-merge-write**：`SettingsStateHolder` 只追踪 `fontId`/`bold`，写 config 时必须先读当前完整 config 再 `copy` 目标字段写回，否则会用默认值覆盖用户在播放器面板设的 `opacity`/`speed`/`fontScale` 等（非「防御性兜底」，是字段归属约束）。

### 2. 字体元数据 + 文件存储

- `DanmakuFontEntry(id, displayName, fileName)` 持久化在 `DanmakuSettingsRepository`（`getFonts`/`setFonts`/`observeFonts`，JSON 列表，与 sources/blocklist 同范式）。
- `DanmakuFontStore`（`saveFont`/`deleteFont`/`fontFile`）只管「文件字节」，写入 app 私有 `fonts` 目录。`RealDanmakuFontStore` 用 `AppFileSystem.directories.fonts`。
- `AppDirectories` 新增 `fonts: FileRef` 字段；desktop 配 `config` 区私有目录，android 配 app 私有目录。
- `DanmakuModule` 注册 `RealDanmakuFontStore`；`App.kt` `koinInject` 后按参数线程下发到 `SettingsRoute` / `PlayerRoute`（与既有 `DanmakuSettingsRepository` 同风格，feature 层 Koin-free）。
- 导入编排（`SettingsStateHolder.importDanmakuFont`）：校验扩展名 → 解析 family name → 生成 8 字节随机 hex id → 存盘文件名 `$id.$ext` → 先乐观更新列表 + 异步写盘，写盘失败回滚 + 显式报错（不吞为「成功无数据」）。

### 3. family name 解析：`FontNameTableParser`（danmaku-api commonMain）

- 纯字节解析 TTF/OTF name table，取 `nameID=1`（family）。
- 语言优先级：Windows 平台（`platformID=3`）下 `preferred > en-US(0x0409) > 其它 Windows > Unicode 平台 > Mac 英文`。`preferred` 由 `AppDisplayLanguage` 映射（zh-CN→0x0804 / zh-TW→0x0404 / en→0x0409 / ja→0x0411 / ko→0x0412 / 其它→null）。
- 任何结构异常（字节过短 / 无 name table / 记录越界 / 解码失败）返回 `null`，调用方回退到去扩展名的文件名。
- 放 commonMain 的理由：跨平台一致 + Android `Typeface` 不暴露 family name，不能依赖平台 API。仅读 `nameID=1`；不处理 TTC/OTC 集合（v1 仅单字体 .ttf/.otf）。

### 4. 运行时字体加载：`rememberFontFamilyFromFile`（ui:foundation expect/actual）

- `@Composable expect fun rememberFontFamilyFromFile(filePath: String?): FontFamily?`，按 `filePath` `remember` 缓存。
- **Android actual**：`FontFamily(android.graphics.Typeface.createFromFile(File(filePath)))`。`createFromFile` 在路径无效/非字体时抛异常，`runCatching` 回退 null。
- **Desktop actual**：`FontFamily(Font(File(filePath)))`，`Font` 来自 `androidx.compose.ui.text.platform.Font`（public static，无 `@RequiresOptIn`）。非法路径/非字体抛异常 → 回退 null。
- **勘误（重要）**：原计划用 `org.jetbrains.skia.Typeface.makeFromFile` 加载桌面字体——经 javap 核对 skiko 0.144.6 的 `Typeface` **没有** `makeFromFile`（只有 `Companion.makeEmpty()`），该 API 在当前 skiko 版本不存在。文件加载的等价入口是 `FontMgr.getDefault().makeFromFile(path, index)`，但 Compose 公开支持的最简路径是 `androidx.compose.ui.text.platform.Font(File)` → `FontFamily(Font)`，故采用之。此勘误记于此 ADR 供后续复查。
- 加载失败一律回退 null（调用方用平台默认字体），**不伪造成功**。
- `fontId → filePath → FontFamily` 解析发生在 `feature/player` 的 `PlayerDanmakuEffect`（`fonts.find { it.id == config.fontId }` → `danmakuFontStore.fontFile(fileName).value` → `rememberFontFamilyFromFile`）：因为 `danmaku-ui` 不依赖 `data`（见 ADR-0031 依赖图），不能在 `DanmakuHost` 内部解析，由上层解析后以 `fontFamily: FontFamily?` 参数注入。

### 5. 文件选择器：`rememberFontFilePicker`（ui:foundation expect/actual）

- 返回一个启动函数，调用时弹出系统文件选择对话框，选中后回调 `(fileName, bytes)`。
- **Android**：`rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument())`，MIME 用 `arrayOf("*/*")`（字体 MIME 不可靠），扩展名校验留给导入编排。
- **Desktop**：`java.awt.FileDialog(Frame(), ..., FileDialog.LOAD)`，按扩展名 `.ttf/.otf` 过滤。
- 桌面侧按扩展名过滤、Android 侧用通配放行——差异原因：Android 系统的字体 MIME 类型不可靠，桌面 `FileDialog` 的扩展名过滤可靠。两侧最终都在 `SettingsStateHolder.importDanmakuFont` 做同一道 `.ttf/.otf` 扩展名校验，拒绝时显式提示。

### 6. `.ttf` / `.otf` 限制依据

- 该限制有明确依据，非「拍脑袋」：
  1. **用户明确要求**（`/grilling` Q4：「仅 .ttf/.otf」）。
  2. **真实平台/格式约束**：`.ttf`/`.otf` 是 Android `Typeface.createFromFile` 与 Compose desktop `Font(File)` + 本 `FontNameTableParser` 共同可加载的格式；WOFF2 等网页字体格式在上述加载入口下不可靠。
- 该限制**只拒绝非 ttf/otf 扩展名**，不截断合法字体内容、不设大小上限、不设条数上限、不设超时、不静默降级；拒绝时经 `localizedAppText` 显式提示「仅支持 .ttf / .otf 字体文件」。
- 本特性**未新增**任何超时 / 长度截断 / 条数上限 / 重试上限 / 静默回退。

### 7. i18n

- 所有新增用户可见文本（字体选择器「字体」「默认」「粗体」「导入字体」、删除确认、错误文案「仅支持 .ttf / .otf」「字体文件写入失败」等）均经 `localizedAppText(simplifiedChinese=, english=)`，按 `AppLanguageSettings.lockedDisplayLanguage` 分支提供，未硬编码单一语言。

### 8. D5 / D6 职责划分

- **字体导入**：仅 D5 设置页（低频全局配置，与具体播放会话无关）。
- **字体切换 + 粗体**：D5 与 D6 都有。D6 供播放时即时调节，D5 供非播放时配置；二者共用 `DanmakuConfig.fontId`/`bold`，任一入口修改即时持久化并反映到另一入口。
- `DanmakuHost` 接收 `fontFamily: FontFamily?` + `bold: Boolean` 参数，透传到 `TextMeasurer` 与 `drawDanmaku`；测量器缓存 key 已编码 `fontFamily`/`bold`（见 ADR-0033 §12 缓存策略），字体/粗体变更触发 `LaunchedEffect` 重建测量器闭包使后续 `baseWidth` 重测用新字形。**不触发已显示弹幕重排**（见下方勘误：原「属布局变更触发重排」的口径已废）。
- **勘误（2026-07-03，二次修正）**：本节「即时生效」经两轮修复，根因与口径校正如下：
  1. **字体/粗体不对已显示弹幕生效**：根因是**重组不传播**——`rememberPlayerDanmakuController` 是可重启作用域，其返回值（`PlayerDanmakuController`，含 `danmakuContent` lambda）非快照状态，`PlayerRoute` 不直接读 `danmakuState.config`，故外层重组不会传播到 `PlayerRoute` → `VideoPlayerUi` 一直调用旧 lambda → `DanmakuHost` 收不到新 `fontFamily`/`bold`。其它配置之所以即时，是因 `DanmakuHost` 内部直接读 `state.config`；唯字体/粗体因 `danmaku-ui` 不依赖 `data` 须经参数注入才受此断裂影响。修复：把 `fontId→FontFamily`/`bold` 派生**移入 `danmakuContent` lambda 内**，使读取发生在 lambda 的组合作用域，config 变更时该作用域重组并以新值调用 `DanmakuHost`。（首版误判为「Flow 滞后导致 `layoutCache` 污染」、把派生源改成 `liveConfig` 仍在外层作用域，无效。）
  2. **切换时位置突跳 + 通用要求**：用户要求**任何**设置变更对已显示弹幕即时生效且**不影响已有布局**。原 `updateConfig`/`setWidthMeasurer` 的 `relayoutVisible` 从头重分配轨道 → 已显示弹幕垂直跳轨。修复：`updateConfig` 按「即时生效 + 不动轨道」重写——字体/粗体只清 `baseWidthCache`；类型开关 `removeAll` 禁用类型但幸存弹幕保持原轨道；字号/显示区域重建分配器后 `rebookVisibleIntoAllocator` 把已显示弹幕**按原轨道**重登记（`TrackAllocator.book`）使新发射弹幕不重叠、位置不变。`relayoutVisible` 删除。详见 `docs/fix-reports/danmaku-font-bold-immediate-effect.md`。

> **2026-07-13 v1.1 修订（当前有效）**：上方「字体切换 + 粗体在 D5 与 D6 都有」中的 **D5 粗体入口已废弃 / Superseded**。D5 弹幕设置子页改为低频资源管理：通过「字体管理」弹窗导入、删除和选择字体；`bold` 仅保留在 D6 播放器内弹幕面板，供播放时即时调节。`fontId` 仍由 D5/D6 共用同一份 `DanmakuConfig`，字体选择的持久化与即时生效契约不变。原因：本轮设置子页按「弹幕源 / 弹幕过滤 / 弹幕字体」三个管理入口收敛；见 ADR-0039 v1.1 与弹幕 Stage Plan v1.19。

## 备选方案（`/grilling` 已排除）

- **重命名对话框**：被否。导入字体直接读内部 family name 作显示名，少一步 UX。
- **各平台分别解析 family name**：被否。Android `Typeface` 不暴露 family name，且跨平台一致性更重要，故 commonMain 统一解析。
- **放开所有字体格式**：被否。仅 `.ttf`/`.otf` 与加载入口 + 解析器能力对齐，且为用户明确要求。

## 测试

- `FontNameTableParserTest`（6 项，danmaku-api）：语言优先级（preferred > en-US > 其它）、`nameID` 过滤、结构异常回退 null。
- `RealDanmakuSettingsRepositoryTest`（6 项，data，内存 `SettingsStore`）：config 默认值、`fontId`/`bold` round-trip（新实例模拟进程重启）、**read-merge-write 保留其它字段**（改 `fontId` 不丢 `opacity`/`speed`）、fonts 列表 round-trip、`observeFonts` 变更发射。
- `DanmakuSettingsRepositoryTest`（FakeRepo）：`config_roundTrips_fontIdAndBold` + `fonts_getSetObserve`。
- 全量 desktop 编译通过（`:shared:app-shell:compileKotlinDesktop` + `:app:android-mobile:compileDebugKotlin`）。

## 影响

- `danmaku-api`：`DanmakuConfig`（+fontId/bold）、`FontNameTableParser`（新增）。
- `danmaku-ui`：`DanmakuHost`（+fontFamily/bold 参数 + 缓存 key）。
- `data`：`DanmakuSettingsRepository`（+fonts API + `DanmakuFontEntry`）、`DanmakuFontStore`（新增）、`DanmakuModule`（注册 `RealDanmakuFontStore`）、`RealDanmakuSettingsRepository`（fonts 序列化）。
- `platform/api`：`AppDirectories`（+fonts 字段）。
- `platform/desktop` / `platform/android`：`AppDirectories.fonts` 接线。
- `ui/foundation`：`rememberFontFamilyFromFile`（expect/actual）、`rememberFontFilePicker`（expect/actual）。
- `feature/settings`：`SettingsStateHolder`/`SettingsUiState`/`SettingsRoute`/`SettingsScreen`/`DanmakuSettingsSection`（D5 字体导入 + 切换 + 粗体 UI 与编排）。
- `feature/player`：`DanmakuControlPanel`（D6 字体切换 + 粗体 UI）、`PlayerDanmakuEffect`（fontId→FontFamily 解析）、`PlayerRoute`（线程 `DanmakuFontStore`）。
- `app-shell`：`App.kt`（`koinInject DanmakuFontStore` 下发 `SettingsRoute`）、`PlatformFakes`（`AppDirectories.fonts`）。
