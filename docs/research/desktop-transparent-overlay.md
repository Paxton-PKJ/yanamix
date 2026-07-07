# Compose Desktop 透明窗口底层实现调研报告

## 调研目标

确认 `ComposeWindow(transparent = true)` 的 Win32 窗口样式与 owned/no-activate 组合是否阻塞桌面 mpv 透明叠加方案。

## 调研方法

### 源码阅读

本次没有拿到可作为 gate 证据的 Compose Desktop 源码路径结论。因此 Step 1 的 gate 证据以独立 probe 实测为准，源码阅读不单独支撑完成状态。

### 实证验证

Probe 项目：`experiments/transparent-overlay-probe/`

测试内容：

- 主窗口渲染旋转色块，模拟 mpv 输出区域。
- 透明 overlay 窗口渲染半透明控件条和动画。
- 通过 JNA 设置 owned 关系与 `WS_EX_NOACTIVATE`。
- 通过 JNA 读取 overlay 扩展窗口样式。

测试环境：

- 操作系统：Windows 11 Home 10.0.26200。
- JDK：Android Studio JBR (`C:\Program Files\Android\Android Studio\jbr`)。
- Compose Desktop：1.7.0-beta01。
- Kotlin：2.0.0。
- 显示器、CPU、GPU、FPS 与 GPU 占用：未记录，不能作为已验证结论。

执行证据：`docs/research/step1-execution-report.md`、`experiments/transparent-overlay-probe/src/main/kotlin/Main.kt`。

实测输出：

```text
主窗口 HWND: native@0x4620cf2
Overlay HWND: native@0x1a0496
WS_EX_LAYERED: false
WS_EX_NOACTIVATE: true
```

## 维度 A：渲染后端

评级：A1（绿，gate 通过）。

证据：

- Probe 读取 `WS_EX_LAYERED=false`。
- Probe 能创建透明 overlay 并显示下层主窗口内容。
- 未发现 `UpdateLayeredWindow` / GDI layered window 路径的窗口样式证据。

边界：

- 本次没有记录 FPS、CPU/GPU 占用或 4K mpv 播放叠加性能数据。
- `WS_EX_LAYERED=false` 能排除传统 layered-window GDI 路径作为当前窗口样式，但不能替代 Step 3.5 / Step 8 的真实 mpv 性能冒烟。

## 维度 B：Owned + transparent 稳定性

评级：B2（黄，API 路径可用，真实窗口行为待人工冒烟）。

已验证：

- `SetWindowLongPtrA(GWL_HWNDPARENT, ownerHwnd)` 调用路径可用。
- `WS_EX_NOACTIVATE=true` 设置成功。
- 生产代码已接入 owner / overlay WndProc 安装与释放：`DesktopPlayerOverlayWindow.kt`。

未验证：

- 快速拖动 / 缩放主窗口时 overlay 是否肉眼无错位。
- 最小化、Win+D、Alt+Tab、切换应用后的隐藏与 z-order 行为。
- 与 app/desktop 现有自定义标题栏 WndProc 链式调用的真实交互。

结论：没有 B3 blocker 证据；允许继续 Step 2，但 Step 8 必须保留人工验证项。

## 维度 C：跨场景兼容性

评级：C2（黄，跨 DPI / 多显示器待人工冒烟）。

已验证：

- 当前 Windows 11 单环境可创建透明 overlay 并读取窗口样式。

未验证：

- 高 DPI 缩放。
- 多显示器。
- 不同 DPI 显示器之间拖动。

结论：没有阻塞 gate 的红色结论；跨场景兼容性不能标记为完成。

## Go/No-Go 决策

决策：GO，允许继续 Step 2。

理由：

- 维度 A 未触发 A2；当前透明窗口不是 `WS_EX_LAYERED` GDI layered-window 路径。
- 维度 B 未发现 B3 blocker；owned/no-activate API 路径可用。
- 维度 B/C 的黄项属于真实桌面交互冒烟，不阻塞 Step 2，但不得被记录为已完成。

当前状态：Step 1 gate passed / compatibility smoke pending。

## 后续验证

- [ ] 拖动、缩放、最小化、Win+D、Alt+Tab、切换应用 z-order。
- [ ] 高 DPI 与多显示器。
- [ ] 4K mpv + 透明 overlay 的 FPS / GPU 占用。

## 参考资料

- [Microsoft Docs - Layered Windows](https://docs.microsoft.com/en-us/windows/win32/winmsg/window-features#layered-windows)
- [Microsoft Docs - Window Styles](https://docs.microsoft.com/en-us/windows/win32/winmsg/window-styles)
- [JNA Platform User32](https://github.com/java-native-access/jna/blob/master/contrib/platform/src/com/sun/jna/platform/win32/User32.java)

---

**调研执行时间**：2026-06-23
**文档版本**：v1.1
**状态**：gate passed / compatibility smoke pending
