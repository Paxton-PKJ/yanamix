# 统一使用 MediaMP 平台播放器

<!-- agent-docs {"kind":"decision","status":"accepted","id":"822701f8-ee64-44fa-8934-ef0e9ee45cbb","scope":["architecture/player-backends","development/build"],"sources":["gradle/libs.versions.toml","shared/video-player/video-player-backend-mediamp/build.gradle.kts","app/desktop/build.gradle.kts"]} -->

## 决定

维护者确认手机和 TV 迁移到 MediaMP ExoPlayer，随后退役自维护的 libmpv 后端。桌面继续使用 MediaMP mpv Render API。两端只在后端模块接触上游播放器，由应用注入画面，业务选源、选轨、弹幕和播放会话仍走 Yanamix 接口。

## 平台差异

- Android 使用应用 Context 在主线程创建播放器。Media3 负责解复用、解码与 HLS，协商按设备解码器和字幕交付方式生成。切源和打开新一集时重新绑定轨道，主机测试不能证明设备的 HDR、音频直通、复杂 ASS 特效或真实转码行为。
- Windows 的视频与控制层在同一个 Compose 窗口中。创建实例时读取播放缓存和引擎设置，保留日志、增强、截图及全屏。旧 `player.backend` 键不再读取，也不改写用户保存的值。`yanamix.player.backend` 调试覆盖随经典实现移除。
- 保留测试用 Fake。未来 Android MPV 需独立确认已发布运行库、设备兼容性和许可后再决定是否接入。

## 构建与回退

版本由 Gradle 版本目录管理。构建无需本地播放器 ZIP、NDK 包装桥或手动复制 DLL。Windows 运行库来自平台专用 Maven 制品，弹幕图集仍需 MSVC 与 Windows SDK。发布前仍需核对第三方许可、对应源码与替换材料。

切换发生在两次独立变更中。若要恢复经典桌面配置，先回退退役变更并恢复其需要的原生输入。若还要恢复旧 Android 实现，再回退 Android 迁移。新版本不自动尝试旧后端。
