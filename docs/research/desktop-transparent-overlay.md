# Compose Desktop 透明窗口底层实现调研报告

## 调研目标

确认 `ComposeWindow(transparent = true)` 的 Win32 实现细节，评估透明叠加方案的可行性。

## 调研方法

### 方法 1：源码阅读

阅读 JetBrains Compose Multiplatform 源码中与透明窗口相关的实现。

**调研对象**：
- `SkiaWindow.kt`
- `ComposeWindow`
- `SkiaLayerComponent`

**关键问题**：
1. `transparent = true` 时是否设置 `WS_EX_LAYERED`？
2. 渲染路径是 `UpdateLayeredWindow`（GDI）还是 `DwmExtendFrameIntoClientArea` + D3D/OpenGL swapchain？
3. Skia 的 surface type 是 `kRaster_GrBackend` 还是 `kOpenGL_GrBackend` / `kDirect3D_GrBackend`？

**源码阅读结果**：

TODO: 填入源码阅读结果

### 方法 2：实证验证（Probe 项目）

创建独立的最小 demo 项目 `experiments/transparent-overlay-probe/`，实测验证以下内容：

**测试环境**：
- 操作系统：Windows 11 Home 10.0.26200
- 显示器：TODO
- CPU：TODO
- GPU：TODO
- JDK：Android Studio JBR (C:\Program Files\Android\Android Studio\jbr)
- Compose Desktop 版本：1.7.0-beta01
- Kotlin 版本：2.0.0

**测试项目结构**：
```
experiments/transparent-overlay-probe/
├── build.gradle.kts
└── src/main/kotlin/
    ├── Main.kt          # 主测试窗口 + 透明 overlay 窗口
    └── User32Ext.kt     # JNA Win32 API 封装
```

**测试场景**：
1. 主窗口渲染旋转色块（模拟 mpv D3D11 输出）
2. 透明 overlay 窗口渲染半透明控件条，带淡入淡出动画
3. Overlay 窗口设置 owned 关系 + `WS_EX_NOACTIVATE`

**测试执行**：
```bash
gradlew.bat :experiments:transparent-overlay-probe:run
```

**测试结果**：

#### 维度 A：渲染后端

**测试方法**：
- 通过 JNA 读取 overlay 窗口的 `WS_EX_LAYERED` 标志
- 观察 FPS 和 GPU 占用情况

**实测数据**：

TODO: 填入实测数据

- `WS_EX_LAYERED`: TODO (true/false)
- `WS_EX_NOACTIVATE`: TODO (true/false)
- 主窗口 FPS（旋转色块）: TODO
- Overlay 窗口 FPS（淡入淡出动画）: TODO
- GPU 占用: TODO

**结论**：

- [ ] A1 (绿)：Skia 走 D3D/OpenGL hardware，与 mpv D3D11 混合无 DWM 降级
- [ ] A2 (红)：强制 GDI raster + `UpdateLayeredWindow`
- [ ] A3 (黄)：D3D 可用但需显式配置

**证据**：TODO

#### 维度 B：Owned + transparent 稳定性

**测试方法**：
- 设置 owned 关系（`GWL_HWNDPARENT`）
- 拖动主窗口，观察 overlay 是否跟随
- 最小化主窗口，观察 overlay 是否自动隐藏
- 切换到其他应用，观察 overlay 是否遮挡

**实测现象**：

TODO: 填入实测现象

**结论**：

- [ ] B1 (绿)：无已知 issue
- [ ] B2 (黄)：有 workaround 的已知 issue
- [ ] B3 (红)：blocker issue 无 workaround

**证据**：TODO

#### 维度 C：跨场景兼容性

**测试方法**：
- 在不同 DPI 显示器间拖动窗口
- 在多显示器环境下测试

**实测现象**：

TODO: 填入实测现象

**结论**：

- [ ] C1 (绿)：Win10/11 + 高DPI + 多显示器无已知问题
- [ ] C2 (黄)：特定场景需 workaround

**证据**：TODO

## 决策矩阵

根据三个维度的评估结果，按照 PLAN.md Step 1.5 的决策规则：

- **全绿 (A1 + B1 + C1)**：继续 Step 2
- **部分黄 (A3 / B2 / C2)**：锁定版本 / 记录 workaround / 增加回归测试，继续 Step 2
- **渲染后端红 (A2)**：触发 Fallback 评估流程
- **Owned 稳定性红 (B3)**：停止计划上报

**当前决策**：TODO

## 技术细节

### Compose Desktop 透明窗口实现机制

TODO: 根据源码阅读和实测结果总结

### JNA Win32 API 封装

项目中实现了自定义的 `User32Ext` 接口，封装以下 Win32 API：
- `GetClientRect`: 获取窗口客户区尺寸
- `ClientToScreen`: 将客户区坐标转换为屏幕坐标
- `SetWindowPos`: 设置窗口位置和尺寸
- `GetWindowLong` / `SetWindowLong`: 读写窗口属性

关键常量：
- `WS_EX_LAYERED` (0x00080000): 分层窗口标志
- `WS_EX_NOACTIVATE` (0x08000000): 不抢焦点标志
- `GWL_EXSTYLE` (-20): 扩展样式索引
- `GWL_HWNDPARENT` (-8): 父窗口句柄索引

### Owned 窗口关系

通过 `SetWindowLong(overlayHwnd, GWL_HWNDPARENT, ownerHwnd)` 建立 owned 关系：
- Overlay 窗口在 z-order 上始终高于 owner
- Overlay 窗口随 owner 最小化而隐藏
- Overlay 窗口不会遮挡其他应用

## 参考资料

- [JetBrains Compose Multiplatform GitHub](https://github.com/JetBrains/compose-multiplatform)
- [Microsoft Docs - Layered Windows](https://docs.microsoft.com/en-us/windows/win32/winmsg/window-features#layered-windows)
- [Microsoft Docs - Window Styles](https://docs.microsoft.com/en-us/windows/win32/winmsg/window-styles)
- [JNA Platform User32](https://github.com/java-native-access/jna/blob/master/contrib/platform/src/com/sun/jna/platform/win32/User32.java)

## 附录

### Probe 项目代码结构

**Main.kt**:
- `main()`: 应用入口，创建主窗口和 overlay 窗口
- `RotatingContent()`: 主窗口内容（模拟 mpv 输出）
- `TransparentOverlayWindow()`: 透明 overlay 窗口
- `OverlayContent()`: Overlay 内容（半透明控件条 + 动画）
- `syncBounds()`: 同步 overlay 窗口位置到主窗口

**User32Ext.kt**:
- JNA 接口定义，封装 Win32 API

### 后续工作

- [ ] 运行 probe 项目并记录实测数据
- [ ] 填写调研报告的所有 TODO 项
- [ ] 根据决策矩阵确定是否继续 Step 2 或触发 Fallback 评估

---

**调研执行时间**：2026-06-23

**调研执行人**：Claude Code

**文档版本**：v1.0
