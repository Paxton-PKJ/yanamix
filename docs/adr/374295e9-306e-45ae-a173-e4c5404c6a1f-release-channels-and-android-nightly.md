# 发布渠道与 Android Nightly 安装身份

<!-- agent-docs {"kind":"decision","status":"accepted","id":"374295e9-306e-45ae-a173-e4c5404c6a1f","scope":["development/ci","release/automation","release/nightly","platform/android"],"sources":[".github/workflows/nightly.yml",".github/workflows/release.yml",".github/workflows/_package.yml","tools/ci/nightly.py","tools/ci/nightly_release.py","tools/ci/release_tools.py","build-logic/convention/src/main/kotlin/YanamixAndroidApplicationConventionPlugin.kt"]} -->

2026-12-31，维护者要求按[构建与发布方案](../work/f9855e1d-c284-4e50-8671-cc56715ce157-build-release-automation/record.md)实施。此决定确定代码与渠道契约。配置生产环境、启用自动公开和发布具体版本仍由维护者控制。

## 来源与交付

- Development 保留手动构建和 PR 半自动验证。Nightly 只取默认分支 dev 的事件 SHA 和 Git 树。北京时间 04:17 的定时检查、分发、自动公开各自有开关。手动默认只规划。首个预发布由维护者审查并公开草稿，后续才可自动公开。旧标签和发行资产不滚动替换。
- 仅在目标、证书与来源相同，或仅有现行白名单文档变化时跳过。只复用同一仓库、同一 SHA 与树的 dev 推送完整回归，要求双端证据来自同一成功轮次。缺少运行或双端报告均明确过期时重新验证。进行中等候补跑，失败、取消、单端缺失或证据不一致时阻断。
- 首批 Nightly 仅包含手机和 TV。两个 APK 缺一不可。先用受控身份复核 dev、草稿和最高序号，只允许新建标签。上传后核对资产集合、大小与 SHA-256，公开前再次复核，使用预发布且排除 Latest。未完成的草稿须人工处理。
- Preview 和 Stable 共用受保护的官方标签流程，强制双端回归和四包签名，仅创建草稿。最终写入前再次读取含草稿的历史。只有标签、源码、清单、资产和工作流身份均可核验的 Nightly 才能排除在官方序号之外。未知或损坏的历史阻断发行。

## Android 安装与更新

本决定仅对 Nightly 扩展[Android 应用身份与测试依赖决定](81a5ba7b-dc75-47bc-a419-18e6a8413311-android-application-identity-and-test-dependencies.md)。官方应用 ID、namespace、入口类、共享显示版本及 Emby 客户端版本沿用原契约。

| 渠道 | 手机 / TV 应用 ID | 更新方式 |
|---|---|---|
| Nightly | `me.paxton.yanamix.nightly` / `me.paxton.yanamix.tv.nightly` | 独立的固定证书，系统显示版本为 `<yanamix-app>-nightly.<SHA前12位>`，启动器显示 Yanamix Nightly |
| Preview、Stable | `me.paxton.yanamix` / `me.paxton.yanamix.tv` | 共用官方证书和目录中显式递增的 versionCode。Preview 更新同一安装，不承诺降级 |

### 首版前修订

2026-12-31，维护者要求以提交哈希取代公开序号。修订时仓库没有 Nightly 标签、草稿或发布记录。原先的 `nightly-YYYYMMDD.N` 仅用于早期设计和离线演练。自首次发布起，标签和下载文件名使用北京时间日期与提交 SHA 的前 12 位，例如 `nightly-20261231-91cec8861165`。缩写长度沿用开发包，校验仍绑定完整提交和 Git 树，重名标签拒绝覆盖。

同时提供 `-Pyanamix.nightlyVersionCode=N` 和 `-Pyanamix.nightlySourceSha=<完整提交>` 才生成不可调试、未签名的 Nightly 变体。Android 需要正整数 versionCode 才能可靠覆盖升级。它仅用于安装和构建记录，独立于不可排序的哈希。每个受保护且禁止更新和删除的 Nightly 标签占用一个安装码，下一值为全部保留标签数加一，包含草稿和中断上传，最高 2,100,000,000。发布前按完整分页重新核对，缺失标签或标签与源码不符即中止。按 GitHub 公开时间选取上一版，禁止按哈希字符串排序。证书遗失时暂停分发并按已验证的恢复流程处理。

## Windows 和启用条件

Windows ZIP 遵循[便携版数据与缓存决定](429a9415-cd95-4031-8493-b58cb5da51f0-windows-portable-data-and-player-cache.md)。首版 Nightly 仅发布 Android。2027-01-01 的[便携版补充决定](4a7af3fe-0a11-4d29-97e7-abca3fed6be0-windows-nightly-portable.md)允许经审查后加入未签名的 Windows x64 测试 ZIP。Preview 和 Stable 保留原有签名、分发与同数字版本 MSI 升级验收。开关、环境配置和恢复流程见[发行操作说明](../../tools/ci/README.md#android-nightly)。
