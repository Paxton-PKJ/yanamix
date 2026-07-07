# Fix Report: desktop overlay Step 1-5 completion repair

## Background

用户要求检查 `PLAN.md` 中 Step 1-5 是否存在“弄虚作假”，并修复未完成内容。审计结果显示：Step 1/3/5 的完成描述过度，Step 2/4 有部分实现但文档证据落后于代码。

## Changes

- `PlayerOverlayContent` 补齐 tracks、selected、sources、commandError 和音轨 / 字幕 / source 选择回调的叠加层接线。
- Android actual 将 SurfaceView 与 `PlayerOverlayContent` 叠加，并传入轨道、source 和错误回调参数。
- Desktop actual 正常路径使用全尺寸 `PlayerSurfaceHost` + `DesktopPlayerOverlayWindow`，并保留 owner window 未找到时的 inline controls 路径。
- Desktop overlay 安装 owner / overlay WndProc，dispose 时恢复原 WndProc 与原 owner 关系；最小化隐藏 overlay，恢复/激活时重新同步。
- `docs/research/desktop-transparent-overlay.md` 与 summary 移除占位项，明确 Step 1 是 gate passed / compatibility smoke pending。
- `PLAN.md` 增加 v3.1 Revision History，标记旧版计划为已废弃 / Superseded，并纠正 Step 1-5 的真实状态。

## Limits And Fallbacks

### Desktop owner window inline path

触发条件：`DesktopPlayerSurfaceContent` 无法取得正在显示且无 owner 的 desktop 主窗口。

目的：避免 overlay owner 缺失时播放页失去控制入口。该路径会显示内嵌分栏 controls，不伪造透明 overlay 成功。

影响范围：仅 desktop 播放 UI；正常取得 owner window 时不改变透明 overlay 路径。风险是 fallback 路径仍会占用视频区域，需通过真实 desktop 冒烟确认 owner 查找是否稳定。

### Overlay auto-hide timing

触发条件：`PlayerState.Playing` 且用户在叠加控件区域无交互达到 3 秒。

目的：控制视频播放 UI 的可见性节奏：3 秒后开始淡出，300ms 动画结束后进入 Hidden。

影响范围：只影响控件显示/隐藏，不作为播放准备、API、流式输出、网络请求或错误判定超时。合法播放内容不会被截断，长时间播放不会被判失败。

## Verification

- 已验证命令：`.\gradlew.bat :shared:video-player:video-player-ui:compileKotlinDesktop :shared:video-player:video-player-ui:compileAndroidMain :shared:video-player:video-player-ui:compileKotlinMetadata`
- 结果：`BUILD SUCCESSFUL in 7s`。
- 格式检查：`git diff --check` 通过；仅有 Git 提示未来会把 LF 转为 CRLF。

## Residual Risk

- Step 1 的 A1 gate 通过，但 B/C 兼容性仍需人工冒烟：拖动、缩放、最小化、Win+D、Alt+Tab、z-order、高 DPI、多显示器。
- Step 3 源码集成已完成，但真实 mpv 桌面窗口视觉对齐、焦点、热区穿透和 FPS/GPU 占用仍未自动化验证。
- Step 5 自动隐藏已编译通过，但 desktop 静态热区与 Hidden 状态的完整鼠标闭环仍需真实窗口验证。
