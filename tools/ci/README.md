# Yanamix 自动验证与发行

GitHub 托管的 Windows 2025 作业使用 Corretto 21 和仓库的 `gradlew.bat`。Android SDK 平台来自版本目录。桌面需要 MSVC、Windows SDK 和弹幕图集构建所需的 JNI 头文件。播放器依赖由 Maven 解析，构建无需本地 libmpv ZIP。

## 验证与合并

在 [Verification](../../.github/workflows/verify.yml) 中查看最新正式 PR 的 `verify` 检查。维护者可以在 `dev` 的分支规则中将它设为必需检查。工作流本身不会更改仓库规则。

- 每个 PR 都检查 CI 工具、国际化、提交对象、文档及变更范围。同一 PR 更新时取消过期运行，不取消其他 PR 或 `dev` 推送。批量开发时尽量在同一轮评审修订完成后一起推送，按冲突、依赖与合并规则决定何时同步 `dev`，避免逐次合并后更新所有分支。
- 草稿只给出 `draft-preview`，跳过本工作流的 Gradle 和报告比较，不能作为合并依据。转为正式、退回草稿、重开或更新时都会重新判定，即使提交未变。打包工作流有独立路径规则。工具不支持草稿时，可先在开发分支完成准备再开 PR。
- 正式 PR 仅在整个差异都命中[文档白名单](fetch_baseline.py)时免跑 Gradle。其余正式 PR、手动运行、推送到 `dev` 和版本验证均运行完整回归。合并前确认最新版本的 `verify` 通过，若 `dev` 失败，先核实影响再合并依赖它的改动。
- 查看预检摘要中的 `full`、`docs` 或 `draft` 与原因。预检日志记录经过 URL 编码的变更路径。`Prediction only` 表示按路径预测的目标，只统计明确的单端 Kotlin 目录，混合、未知或空差异保留双端。预测不改变矩阵或报告校验。
- 桌面运行 `desktopTest`、`:app:desktop:test` 和独立冷启动测试。仅 GitHub 托管且未发现物理显示适配器时标记虚拟显示环境。Android 运行平台和 MediaMP 主机测试，检查手机及 TV 的编译、合并清单、直接依赖与 Debug APK 内容。
- 两组使用 `--rerun-tasks --no-build-cache --continue`。仅 `dev` 推送允许写入 Gradle 依赖缓存。原始日志、JUnit XML 和构建模型归档在 `verify-evidence-*`，摘要和实际检出身份在 `verify-report-*`。
- `verify-comparison-*` 按模块、任务、完整类名和方法比较测试结果。仅采用匹配提交与 Git 树的成功 `dev` 推送结果。首次部署、依赖其他 PR 的分支或产物过期时会显示未比较。新增跳过、删除和重命名需要人工复核。失败、缺少必需任务或结果错配都会阻止检查通过。
- 运行失败后，如需重新生成完整比较，请选择 **Re-run all jobs**。不同 attempt 的产物不会拼成同一轮验收。

### 缓存与过期运行

预检、Gradle、报告比较与汇总均留在 Windows。已取消按 PR 切换辅助作业的试验入口。打包与验证各自按 PR 编号取消旧运行，手动打包相互独立。取消后不再启动报告比较，真实回归失败仍执行比较并保留证据。

[构建环境](../../.github/actions/setup-build/action.yml)使用[缓存标识工具](gradle_cache.py)读取当前检出提交中的 Gradle 脚本、wrapper、版本目录、锁文件、构建约定及验证配置。文件的模式、路径或内容改变会更新标识。只改业务代码时可复用同一缓存，测试身份仍按实际检出 SHA、树和运行轮次校验。

固定的 `gradle/actions/setup-gradle` v5.0.2 以 `GRADLE_BUILD_ACTION_CACHE_KEY_JOB_EXECUTION` 替换默认键末尾的提交 SHA，保留系统、工作流、作业及矩阵维度。完整键命中时不再保存新快照。首次切换或构建输入变化时仍可按原前缀恢复，缺失的依赖由 Gradle 正常解析。检查运行日志中的 `Gradle input key` 和实际恢复记录，不能只凭主键命中断定所有子缓存都已恢复。

此覆盖项依赖 [Action 的实现](https://github.com/gradle/actions/blob/0723195856401067f7a2779048b490ace7a47d7c/sources/src/caching/cache-key.ts)，升级时核对恢复和保存两阶段。若新增外部依赖输入，须同步补充标识范围与测试。若需回退至按提交缓存，移除调用标识工具的步骤即可，无须删除现有缓存。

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

## 离线检查

按 CI 版本使用 Python 3.11 运行 `python -m unittest discover -s tools/ci -v`。工具测试仅使用标准库和 Git，临时夹具不需要签名密钥。执行 `actionlint` 检查工作流语法。另可在有 PyYAML 和 PowerShell 7 的环境运行 `python tools/tests/verify_workflow_smoke.py`，对实际工作流的结果判定脚本传入成功、失败、取消和跳过组合。此检查仅用于离线复核，托管作业不新增 Python 依赖。
