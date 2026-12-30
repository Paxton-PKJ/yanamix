# Yanamix 自动验证与发行

GitHub 托管的 Windows 2025 作业使用 Corretto 21 和仓库的 `gradlew.bat`。Android SDK 平台来自版本目录。桌面需要 MSVC、Windows SDK 和弹幕图集构建所需的 JNI 头文件。播放器依赖由 Maven 解析，构建无需本地 libmpv ZIP。

## 验证与合并

在 [Verification](../../.github/workflows/verify.yml) 中查看固定名称的 `verify` 检查。维护者可以在 `dev` 的分支规则中将它设为必需检查。工作流本身不会更改仓库规则。

- 每个 PR 都有检查。同一 PR 更新后取消过期运行。仅命中 [文档白名单](fetch_baseline.py) 的 PR 跳过 Gradle，仍运行 CI 脚本测试并记录范围。手动运行、推送到 `dev` 和版本验证均运行完整回归。
- 桌面运行 `desktopTest`、`:app:desktop:test` 和独立冷启动测试。仅 GitHub 托管且未发现物理显示适配器时标记虚拟显示环境。Android 运行平台和 MediaMP 主机测试，检查手机及 TV 的编译、合并清单、直接依赖与 Debug APK 内容。
- 两组使用 `--rerun-tasks --no-build-cache --continue`。仅 `dev` 推送允许写入 Gradle 依赖缓存。原始日志、JUnit XML 和构建模型归档在 `verify-evidence-*`，摘要和实际检出身份在 `verify-report-*`。
- `verify-comparison-*` 按模块、任务、完整类名和方法比较测试结果。仅采用匹配提交与 Git 树的成功 `dev` 推送结果。首次部署、依赖其他 PR 的分支或产物过期时会显示未比较。新增跳过、删除和重命名需要人工复核。失败、缺少必需任务或结果错配都会阻止检查通过。
- 运行失败后，如需重新生成完整比较，请选择 **Re-run all jobs**。不同 attempt 的产物不会拼成同一轮验收。

## 专项检查

在 [Targeted diagnostics](../../.github/workflows/diagnostics.yml) 选择分支、模块、完整测试类名和可选方法名。例如，选择 `:shared:video-player:video-player-backend-mediamp` 和 `me.paxton.yanamix.videoplayer.backend.mediamp.AndroidMediampTrackMappingTest` 执行 Android 选轨主机测试。支持的组合见 [diagnostics_tests.py](diagnostics_tests.py)。硬件显示、受控片源、真实网络和设备体验需另行取证。

## 测试包

在 [Build packages](../../.github/workflows/build.yml) 选择分支或标签和目标。Android 可选 debug 或 release，前者使用该次构建的调试签名，后者未签名。Windows 构建标准 Compose ZIP 和 MSI。每份可下载产物含一个包、`build-info.json` 和 `SHA256SUMS.txt`。不同作业的临时调试密钥不保证支持覆盖安装，勿清除已有用户资料。

修改打包工作流或检查工具的 PR 会额外装配和检查四类包，不上传这些包。手动构建时，公开仓库中的 Windows 产物上传要求维护者在核实第三方版权、许可、对应源码及替换材料后设置仓库变量 `WINDOWS_DISTRIBUTION_APPROVED=true`。未批准时仅在 runner 检查 Windows 文件。

## 签名与草稿

1. 为 `v*` 标签配置创建、更新和删除保护，只允许授权维护者操作。在 `release` environment 配置必要审批和部署来源限制。签名凭据仅放在该环境，禁止存放在仓库文件或传入普通构建。
2. Android 需要 `ANDROID_KEYSTORE_BASE64`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS` 和 `ANDROID_KEY_PASSWORD`。Windows 使用可导入的 PFX，配置 `WINDOWS_CERTIFICATE_BASE64` 和 `WINDOWS_CERTIFICATE_PASSWORD`。使用硬件或云签名时需要另行适配签名步骤。
3. 在 [版本目录](../../gradle/libs.versions.toml) 保持数字版本，如 `1.2.3`。每次发布含预发布均显式增加 Android versionCode。标签可用 `v1.2.3`、`v1.2.3-alpha.1`、`v1.2.3-beta.1` 或 `v1.2.3-rc.1`。预发布标识出现在标签和发行文件名，MSI 仍用数字版本。
4. [受保护标签工作流](../../.github/workflows/release.yml) 检查提交在 `dev` 历史中、版本、已有发行和分发批准，再执行回归、打包、签名及校验。仅最后创建草稿的作业有 `contents: write`。Windows 验证 MSI 外层和免安装包启动器的签名。Android 验证签名、证书指纹和对齐。
5. 人工核对草稿、四个包、校验和及验证回执后再决定是否公开。上传中断会保留草稿，重跑前核实同标签原有草稿。工作流不自动覆盖或删除已有发布。

Python 工具测试使用标准库，可在 Python 3.11 及以上运行 `python -m unittest discover -s tools/ci -v`。测试使用临时夹具，不要求签名密钥。
