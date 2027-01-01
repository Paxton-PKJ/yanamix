# Windows Nightly 便携版的架构与分发条件

<!-- agent-docs {"kind":"decision","status":"accepted","id":"4a7af3fe-0a11-4d29-97e7-abca3fed6be0","scope":["development/ci","release/nightly","release/portable","platform/windows"],"sources":[".github/workflows/nightly.yml",".github/workflows/_package.yml","tools/ci/windows_distribution.py","tools/ci/windows_inventory.py","tools/ci/windows_nightly.py","tools/ci/nightly_release.py","docs/adr/374295e9-306e-45ae-a173-e4c5404c6a1f-release-channels-and-android-nightly.md","docs/adr/429a9415-cd95-4031-8493-b58cb5da51f0-windows-portable-data-and-player-cache.md"]} -->

2027-01-01，维护者指定本轮 Windows 仅提供开发测试用未签名 Nightly 便携版，授权审查与工作流适配。在确认原生依赖缺口后，维护者允许暂缓 Windows x86。本决定修订[原渠道决定](374295e9-306e-45ae-a173-e4c5404c6a1f-release-channels-and-android-nightly.md)中 Windows Nightly 的签名与接入条件。公开分发仍需完成材料审查和单独批准。

## 渠道

- Windows 目前只接入 x64 ZIP。使用 `Yanamix-<nightly 标签>-windows-x64-portable.zip`，与两款 APK 共用完整源码提交和标签。保留启动器的数字文件版本。EXE 旁的 `portable.json` 声明 `nightly`，更新、凭据和播放缓存遵守[便携版存储决定](429a9415-cd95-4031-8493-b58cb5da51f0-windows-portable-data-and-player-cache.md)。
- 仅允许该启动器未签名，清单如实记录 `unsigned`。由发布说明提示 SmartScreen 风险。SHA-256 供核对文件完整性，不能证明发布者身份。Android 仍要求两个 APK 都签名且指纹命中独立 Nightly 证书。正式渠道的四类包、签名和审批保持原约束。
- 不引入 Windows MSI、EXE 安装器或 x86 发布目标。当前 JVM、Skiko、MediaMP 与弹幕 JNI 必须匹配目标架构。未来接入 x86 前，要有实际 32 位运行时、依赖与平台验收。合成 PE 测试只证明检查器能辨别架构。

## 实施与批准

Windows 先运行不上传包的独立检查。启用时，以已人工审查的依赖清单 SHA-256 作为 Nightly 专用仓库变量。未设置时只发布原有 Android 目标。清单变化、来源不符、应有包缺失或批准撤销时停止相关发布，禁止隐式减少目标。构建、签名完成后的组装和最终写入前分别核验，旧记录按当时清单核验。

Windows 包与 Android 密钥步骤分离，Windows 仅在 APK 完成签名后进入候选目录。公开 Actions 产物同样受分发条件约束。维护者可移除专用变量停用后续 Windows 分发，不删除已发布的资产。审批和恢复见[运行手册](../../tools/ci/README.md#windows-x64-nightly-便携版)。初次审查与缺口见[专项记录](../work/fe4e281a-de2c-40cd-af3f-d8e7bebc07f4-windows-nightly-review/record.md)。
