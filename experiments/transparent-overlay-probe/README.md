# Transparent Overlay Probe

透明窗口渲染路径验证项目。

## 用途

验证 Compose Desktop `transparent = true` 窗口的底层实现机制：
- 是否使用 `WS_EX_LAYERED`
- 渲染性能（FPS）
- Owned 窗口关系的稳定性

## 运行

```bash
gradlew.bat :experiments:transparent-overlay-probe:run
```

## 操作说明

1. 启动后会看到主窗口（模拟 mpv 输出）
2. 点击"显示 Overlay"按钮，会创建透明叠加窗口
3. 观察：
   - 主窗口和 Overlay 窗口的 FPS
   - Overlay 控件的淡入淡出动画是否流畅
   - 控制台输出的 `WS_EX_LAYERED` 和 `WS_EX_NOACTIVATE` 标志
4. 测试场景：
   - 拖动主窗口，Overlay 是否跟随
   - 最小化主窗口，Overlay 是否自动隐藏
   - 切换到其他应用，Overlay 是否正确显示在主窗口之上但不遮挡其他应用

## 测试发现（2026-06-23）

### 关键发现

- **WS_EX_LAYERED: false** - Compose Desktop 透明窗口**不使用**传统的 GDI 分层窗口
- **WS_EX_NOACTIVATE: true** - Owned 窗口成功设置为不抢焦点

### 推论

由于 `WS_EX_LAYERED = false`，Compose Desktop 的透明窗口很可能使用以下之一：
1. **DwmExtendFrameIntoClientArea** + D3D/OpenGL swapchain（最有可能）
2. 直接 D3D/OpenGL 渲染 + alpha blending

这意味着**不会**触发 DWM 强制回退到 software composition，性能表现应该良好。

## 相关文档

详细调研报告见：`docs/research/desktop-transparent-overlay.md`
