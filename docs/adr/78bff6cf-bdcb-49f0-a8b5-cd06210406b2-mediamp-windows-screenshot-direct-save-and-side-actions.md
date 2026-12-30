# Windows 截图直存系统图片目录、入口移至右侧中部与锁定抑制互斥解耦

<!-- agent-docs {"kind":"decision","status":"accepted","id":"78bff6cf-bdcb-49f0-a8b5-cd06210406b2","scope":["architecture/player-backends","player/mediamp-windows-features"],"sources":["docs/adr/b715d8c3-bf24-47cb-97b8-c07098493c16-windows-mediamp-screenshot-page-lock.md","docs/architecture/player-backends.md","docs/history/archive.md","docs/development/quality.md"],"archived_sources":["docs/work/910c41bb-8e40-4133-830d-d9143273335b-mediamp-windows-lock-screenshot-investigation/record.md","docs/work/910c41bb-8e40-4133-830d-d9143273335b-mediamp-windows-lock-screenshot-investigation/implementation-plan.md","docs/work/324fd01a-c6d8-4ff4-81a5-e5eb85fd8214-mediamp-0-5-1/windows-features-manual-acceptance.md"]} -->

> 证据入口（2026-10-12，纠正后）：本决定引用的 T6/T7/T8/T9 原始证据已随 Git 收录于本 worktree `docs/work/8e4a6fcc-0fd0-4083-8f4e-a9bedc1eb70a-external-materials-consolidation/evidence/artifacts/`（如 `mediamp-0.5.1-lock-repro/repro1.log`、`mediamp-0.5.1-lock-fix/round-t6-fixes/`、`mediamp-0.5.1-lock-fix/round-t7/`、`mediamp-0.5.1-lock-ui-t8/`、`mediamp-0.5.1-auto-next/round-t5/`、`mediamp-lock-danmaku-t9/`）；外部 `<旧备份根>/mediamp-external-materials-8e4a6fcc-…/retained/` 仅留编辑前原件/旧包恢复副本。文中历史绝对路径按原样保留为 provenance，不全局替换；逐项路由与缺失见 [restoration-manifest.json（归档索引）](../history/archive.md#source-bb183caa0987beb178a70be89e1d6e4d53014f47)。
>
> 终局归档（2026-10-12，阶段一）：上句所称外部编辑前原件/旧包现亦已原字节封存进 [evidence/external-root-closure/（归档索引）](../history/archive.md#source-0c8499ecb84f6cc6dd7267a1c71f838bf8462615)（ZIP + 逐成员 SHA + 逐文件处置清单）；`<旧证据根>` 已不存在，`<旧备份根>` 仅余待用户处置的私有原件（**后续状态**：阶段三后三者均已不存在，私有/治理原件封存于工作树内 Git 忽略本地归档，见 [文档治理原件根终局闭环记录（归档索引）](../history/archive.md#source-1c936abf0920a3dba44c68ed16d1476a9d79bb8f)）。历史绝对路径仅作 provenance，不再是任何证据的必需读取入口。

## T9 修订：锁定保留弹幕（2026-10-11）

用户明确要求“锁定时应当保留弹幕层”，并授权修改范围较小时由主代理直接修改。锁定保留视频、原生字幕及已开启的弹幕绘制；弹幕开关、控制器、时钟与数据生命周期不变，弹幕设置面板仍随普通控件隐藏，输入隔离不变。本条仅替代旧锁定 ADR `b715d8c3-bf24-47cb-97b8-c07098493c16` 决定 3 中“弹幕只停止绘制”的约定，其余约定继续有效；旧实现与验证记录保留其原版本含义。

## 背景与授权

2026-10-11 用户对 [b715d8c3](b715d8c3-bf24-47cb-97b8-c07098493c16-windows-mediamp-screenshot-page-lock.md) 交付的 Windows 截图/锁定做人工反馈，原文：

> 「A1-9正常，B12356正常，B4hdr未做测试，C部分由于锁定之后只有解锁按钮，绝大多数测试都无意义，我认为锁定功能正常，但发现处于正在缓冲状态时，点击锁定无响应，出现首个画面后才进入锁定态，处于锁定态时，没有自动跳转下一集，D1-6正常，E未测试。锁定/截图应该放播放器右侧中部作为两个圆角矩形按钮，截图不询问位置，默认系统图片文件中的本应用图片文件夹。」

本决定**部分替代**旧 ADR 的 §2（截图用 Windows 原生另存为）与 §5 中的实现细节（统计抑制与命令路径共用一把锁），并新增按钮布局条款。旧 ADR 的其余条款（截图能力为可选接口、PNG 真解码校验、锁态为页面会话状态、键盘/焦点隔离、错误不夺走解除路径等）继续有效，**不**宣布整份旧 ADR 失效。本决定适用于 `feature/mediamp-0.5.1-upgrade` 分支的未提交实现，不表示已合并或允许发布。

## 决定

1. **截图不再询问位置**：去掉 Windows 原生「另存为」（AWT `FileDialog.SAVE`）与整套对话框生命周期（`ScreenshotSaveDialogFlow` / `ScreenshotSaveDialogLifecycle` / `ScreenshotSaveDialog` 及其测试，均无其他消费者，删除）。桌面保存默认直接写入**系统「图片」目录**下本应用文件夹 `<Known Folder Pictures>/Yanamix/`。
2. **路径取自 Windows Known Folder，不猜测**：经 JNA `Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_Pictures)` 解析，尊重用户图片目录重定向与 OneDrive Known Folder Move；**不**退回 `user.home/Pictures`、`Downloads` 等猜测路径，也**不**给 `AppDirectories` 增加全平台必填字段。JNA（`jna-platform`）只进 `feature:player` 的 desktopMain，**不进** commonMain。目录解析/建目录/写文件都在 `Dispatchers.IO` 且**点击时懒解析**；解析失败（如 `Win32Exception`）、建目录失败 → 局部失败，取消透传，VM `Error` 不吞。
3. **绝不覆盖已有文件**（取代旧 §2 的「用户确认后才替换」）：本轮无用户覆盖确认，故提交**不得**替换目标。实现为（a）提交前显式预检目标存在即局部失败；（b）提交用 `Files.move` **不带任何选项**（`REPLACE_EXISTING` / `ATOMIC_MOVE` 均不传）。此提交在**本构建实际使用的 Windows 默认文件系统 provider** 上满足「不覆盖 + 一次发布」，依据是**已核验的该 provider 实现**（逐字节反汇编 `java.base` 的 `sun.nio.fs.WindowsFileCopy.move`：对文件、非原子路径落到 `MoveFileEx(src, dst, 0)`，flags=0 既不含 `MOVEFILE_REPLACE_EXISTING`（目标存在即失败、不替换）也不含 `MOVEFILE_COPY_ALLOWED`（不启用跨卷「复制 + 删除」回退，该回退仅在错误 17 `ERROR_NOT_SAME_DEVICE` 触发，而临时文件与目标恒同目录、不触发）；已存在的目标在 move 调用前即被 JDK 抛 `FileAlreadyExistsException`）**加上**本机真实并发用例。这是**该 provider 下已核验的实现行为**，**不是** `Files.move` 的跨 provider 规格保证：刻意**不**声称「同一文件系统 rename 必定原子」或「Java 规格对所有 provider 保证并发」（`ATOMIC_MOVE` 在 Windows 上反而用 flags=1 = `MOVEFILE_REPLACE_EXISTING`，允许替换）。并发发布同名目标时只有一个成功（已由真实并发用例验证），失败方得到局部失败而不会覆盖胜者。临时文件、取消提交边界与清理失败告警沿用旧实现。
4. **锁定/截图入口移出底栏，放播放器右侧中部**：两个**独立圆角矩形**按钮，**锁定在上、截图在下**，`Alignment.CenterEnd` 纵向列、相对播放器区域垂直居中；沿用既有半透明深色底、`Color.White` 图标、`strings.lock` / `strings.screenshot` 的 Tooltip 与无障碍标签。底栏不再重复呈现这两个入口。显示/隐藏沿用既有策略：同 overlay 自动隐藏的 `visibilityState`、跟随 `overlayAlpha` 淡入淡出、锁定时整棵 overlay 不组合（整列不组合）。截图入口保持能力/忙态/换集/锁定前置门控（不可用时可见但禁用）。解锁入口布局不变。
5. **统计 OSD 抑制与命令路径解耦**（修正「缓冲中点锁定要等首帧才生效」）：`DesktopMediampMediaPlayer` 引入独立的 `statsOverlayMutex`，保护统计可见/抑制位与 `osd-font-size` / `osd-msg1` 两个 native 写入。`setStatsOverlaySuppressed` **只取**该锁（不再与 `load` 争 `commandMutex`，故其**不等待整段 open 完成**——`load` 在整个 `setMediaData` 挂起期间持有 `commandMutex`，仅与同锁的 `toggleStatsOverlay` 串行；此处只描述实现性质、不作时长承诺）；`toggleStatsOverlay` 仍可取命令锁后再取该锁，唯一锁序 `commandMutex → statsOverlayMutex`，绝不反向。`release` 在调用 `mediamp.close()` **之前**经同一锁立起显式关闭位，保证「close 开始后不能再写 handle」，不只依赖异步的 `state == Released`。抑制仍只清正文、保留用户请求的可见性、不动字号与字幕，失败为局部结果。既有 `PlayerPageLockController` 契约（先抑制成功再置锁）不变。
6. **锁定期的自动续播**（用户「锁定时没有自动跳转下一集」）：本决定下达时识别为**待后续委派**事项（T5），其后已按用户反馈补齐，见独立 ADR [928e8f54](928e8f54-e731-40d2-aa91-cd4abc010560-mediamp-episode-auto-next.md)。锁定态**不新增**手动切集控件；锁定后「只剩视频与解除按钮」的契约不变。

## 验证与代价

- T1：原红例 `MediampLockDuringLoadSuppressionTest.statsSuppressionForPageLockIsNotBlockedByAnInFlightLoad`（复现轮红证据见 `<旧证据根>/mediamp-0.5.1-lock-repro/repro1.log`）红→绿；新增回读真实 `osd-msg1` / `osd-font-size` / `sid` 的在途 load 抑制用例、重复抑制/释放与释放后拒绝用例；`PlayerPageLockControllerTest` 18 项回归全绿。定向结果 4/0/0/0 + 3/0/0/0 + 18/0/0/0。
- T2：生产 `PlayerOverlayContent` 真渲染，窗口宽（1280×720）与窄（640×360）两尺寸断言两入口靠右缘、垂直居中、锁定在上、各唯一、点击回调正确、禁用不可点、锁定时不存在，并落盘 PNG 供目视。
- T3：实际保存器 + 注入受控根目录，验证只生成 `<root>/Yanamix/*.png`、字节精确、自动建目录、解析/建目录失败转局部失败、不覆盖（含真实并发发布只一个成功）、取消清理；真实 Windows Known Folder 只做**只读**解析记录（不写用户图片目录）。
- 代价与边界：截图按固定文件名语义**不再支持覆盖**——同名（时间戳+随机后缀，实际几乎不撞）已存在时保存失败而非替换，属用户明确要求「不询问位置」的取舍；`PlayerScreenshotSaveResult.Cancelled` 保留为公共契约成员（桌面不再主动返回）。用户在**旧构建**上的 A–F 反馈与依赖（Material3 1.12.0-alpha03）修复来自其他会话，不构成本轮新包的验收；B4（HDR）与 E 组仍未测。
- 所有代码提交只表示通过本轮主审；不构成合并、推送、安装或完整分发材料验收。

## 后续修订（2026-10-11，T8；用户授权）

用户对**上一（T7）包**实测交回（原文逐字）：

> 「1abc通过，2b测试时间太长不测，2acd通过，3a通过，4ab通过，4c无法判断文件创建时文件名无法创造条件跳过，4de跳过，5a通过。发现两点ui需要修改，右侧锁定和截图按钮的高亮形状和按钮形状不对，高亮被错误呈现为圆形。解除锁定按钮应当是锁定按钮的一体两态（实现复杂可改为和现在策略一样但仅移动位置和改变外观和锁定按钮一致），且保留鼠标静止后隐藏的机制。」

用户**明确授权**修改本决定 §4 的入口实现与旧 [b715d8c3](b715d8c3-bf24-47cb-97b8-c07098493c16-windows-mediamp-screenshot-page-lock.md) §5「解除始终可见」条。本小节**部分修订**上述条款，其余条款（截图直存、不覆盖、Known Folder 路径、统计抑制解耦、自动续播等）继续有效：

7. **入口高亮形状＝按钮形状（修订 §4 的实现细节）**。§4 原文只规定「独立圆角矩形按钮」与复用底衬，未锁定**高亮**的裁切形状；实测中高亮被 Material3 默认 `IconButton` 自带的 `CircleShape` 裁成圆（外层圆角矩形 `clip` 对已内切于方框的圆不起作用）。现抽取共享 `PlayerSideActionButton`（`video-player-ui` 的 `PlayerSideActions.kt`），用本版 Material3 的 `IconButton` **显式 `shape` 重载**，使底衬、ripple、hover/focus 高亮全部收在**同一个** `RoundedCornerShape(cornerRadiusM)` 里；`Modifier.size(48.dp)`、半透明深色底（沿用 `PlaybackSpeedButtonBackgroundAlpha`）、白图标、Tooltip 与无障碍标签不变。**不**改 `YanamixIconButton` 的全局默认，也不以「去掉反馈」代替修复。锁定 / 截图 / 解除三处共用该组件与共享列 `PlayerSideActionColumn`。
8. **解除＝锁定按钮的一体两态 + 自动隐藏（修订 b715d8c3 §5「固定可见」）**。`PlayerPageLockOverlay` 的解除按钮改为与锁定按钮**同一 `PlayerSideActionColumn` 的上槽**（下槽用等高 `Spacer` 保位），只变图标（`Icons.Filled.LockOpen`）与语义（「解除锁定 / Unlock」）；故窗口态 / 全屏态 / 窄窗下解除按钮与锁定按钮落在**同一矩形**，不因少一颗截图按钮而垂直跳动。解除按钮随鼠标静止**自动隐藏**：复用共享的 `OverlayAutoHideDelay`（3 秒）/ `OverlayFadeDuration`（300ms），入锁先可见；任何真实指针活动（进入/移动/按下/抬起/滚动）立即唤醒并复位倒计时，静止即便悬停也隐藏。透明遮罩**始终保留**并继续吞掉一切非解除指针事件（隐藏 ≠ 解锁、不放行底层）；隐藏态按钮**不组合**，故隐藏态首个点击/触摸只把它唤醒、不同次解除或误触视频。键盘退路保留：App 根 `playerPageLockKeyGate`、成对消费（KeyDown 吞、KeyUp 解除）、Alt+F4 放行；`PlayerPageLockState.requestUnlockFocus` 现先经锁层登记的**显现回调**把隐藏按钮带回（复位倒计时 + 标记待聚焦），锁层在按钮重新组合后落焦点——故自动隐藏不会让「Tab 找回解除」这条退路失效；隐藏态清 `isUnlockFocused`，根门控照旧消费 Enter/Space（不穿透）。不新增任何超时（复用既有 3s/300ms）。

**验证（T8，定向/模块级，非全量）**：`video-player-ui` 新增/扩展用例——高亮形状（hover 后按灰底像素的角区探针判定为圆角矩形而非圆；修前圆形结构的负对照探针不成立，PNG `highlight-{before,after}-hover.png`）、锁定按钮与解除按钮在 1280×720 与 640×360 的 `getUnclippedBoundsInRoot()` **完全相等**、自动隐藏/移动复位/隐藏首击只唤醒/`requestUnlockFocus` 显现并聚焦/遮罩吞点击不穿透（`PlayerSideActionsColumnTest` 7、`PlayerPageLockAutoHideTest` 5）；`feature:player` 与 `app-shell` 相关锁用例改用 `contentDescription` 定位解锁按钮（不再用可见文字；Tooltip 的 `Text` 不得冒充按钮）。模块回归 `video-player-ui:desktopTest` 138/0/0/0、`feature:player:desktopTest` 116/0/0/0、`app-shell:desktopTest` 86/0/0/0（合计 340/0/0/0，`--rerun-tasks --no-daemon`）。**未**打包、**未**做真机；N1/N2 两项人工检查见[人工清单（归档索引）](../history/archive.md#source-5477e240bb5df4234b222b7b2b34852783e86e58)。
