# ADR 0011: 阶段 4 平台安全存储与网络诊断补充

- 状态: 已接受
- 日期: 2026-06-01
- 相关: `docs/stages/stage-4-emby-minimum-mainline-plan.md`、`docs/stage-follow-ups.md`

## 背景

阶段 4 接入真实 Emby 登录后，token 已成为真实敏感数据。Android 端已使用 `EncryptedSharedPreferences`，但 desktop 端仍使用本地 properties 文件保存 token 与 secure storage 内容，不满足目标全平台的系统级安全存储要求。

同时，阶段 4 有真实 HTTP 链路，Diagnostics 需要展示当前网络状态，并在平台网络变化后更新。原 `NetworkMonitor` 只有 `currentState` 一次性读取，无法让 UI 观察变化。

## 决策

- `NetworkMonitor` 增加 `state: StateFlow<NetworkState>`，`currentState` 保留为 `state.value` 的兼容读取方式。
- Android `NetworkMonitor` 使用 `ConnectivityManager.registerDefaultNetworkCallback` 更新 `StateFlow`。
- Desktop `NetworkMonitor` 使用 JDK `NetworkInterface` 读取当前状态，并以 2 秒间隔刷新 `StateFlow`。该固定间隔仅用于 desktop diagnostics，因为 JDK 标准库没有跨 Windows/Linux 的网络接口变更回调。
- AppShell Diagnostics 改为收集 `networkMonitor.state`，网络状态会随平台实现更新。
- Android 保持 `EncryptedSharedPreferences` 作为 Android 平台系统级加密存储。
- Desktop 改为系统级安全存储：Windows 使用 Credential Manager，Linux 使用 Secret Service 的 `secret-tool`。`DesktopTokenStore` 通过 `SecureStorage` 保存 Emby token，不再写入 `tokens.properties`。
- 不对 desktop secure storage 做静默文件回退；如果系统不支持或缺少 `secret-tool`，读写会显式失败并暴露错误原因。

## 后果

正面:

- Android/Desktop 的 token 存储都走平台安全存储路径。
- Diagnostics 可以观察网络状态变化，不只显示进入页面时的快照。
- 失败路径显式暴露，避免 token 在系统能力缺失时被悄悄写入普通文件。

负面/风险:

- Linux 运行环境需要可用 Secret Service 与 `secret-tool`。缺失时 desktop 登录 token 保存会失败，需要安装系统能力或后续接入 DBus Secret Service 原生实现。
- Desktop 网络状态刷新有 2 秒轮询间隔。触发条件是 desktop app 启动后 `DesktopNetworkMonitor` 初始化；目的只用于诊断状态更新；影响范围限于 desktop diagnostics 状态观察，不影响 Emby HTTP 请求超时、重试或业务成功路径。
- Windows Credential Manager 通过 JNA 调用系统 API。2026-06-02 已发现并修复 JNA structure / proxy 访问私有 Kotlin 类型导致的 `IllegalAccessException`，`CREDENTIAL`、`FILETIME` 与 `Advapi32` 保持 internal 可见性以允许 JNA 反射访问。

## 验证

- `:shared:platform:api:allTests`
- `:shared:platform:android:build`
- `:shared:platform:desktop:build`
- `:shared:app-shell:build`
- `:app:desktop:build`
- `:app:android-mobile:assembleDebug`
- `:app:android-tv:assembleDebug`
- `./gradlew.bat build`
- 2026-06-02 Windows smoke：临时 desktop test 调用 `DesktopSystemSecureStorage.write/read/remove(SecureStorageKey("smoke-test"))`，修复 JNA 可见性后通过；仓库内未发现 `tokens.properties` 或 `secure-storage.properties`。
