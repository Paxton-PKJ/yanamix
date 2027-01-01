# Yanamix 自动验证与发行

GitHub 托管的 Windows 2025 作业使用 Corretto 21 和仓库的 `gradlew.bat`。Android SDK 平台来自版本目录。桌面需要 MSVC、Windows SDK 和弹幕图集构建所需的 JNI 头文件。播放器依赖由 Maven 解析，构建无需本地 libmpv ZIP。

## 验证与合并

合并前查看 [Verification](../../.github/workflows/verify.yml) 对当前 PR 版本给出的 `verify`。工作流不修改分支保护。未将 `verify` 设为必需检查时，GitHub 可能允许只做过轻检的 PR 合并，维护者和 AI 必须自行核对。

| 操作 | 运行范围 | 结果名称 |
|---|---|---|
| 草稿创建、更新或退回草稿 | 自动轻检 | `draft-preview` |
| 正式代码 PR 创建、更新、重开或转正式 | 自动轻检 | `pr-preview` |
| 正式 PR 仅改[白名单文档](fetch_baseline.py) | 自动检查及范围判定，免跑 Gradle | `verify` |
| 给正式代码 PR 新添加 `ci:full` | 重做预检、双端回归、证据比较和按需打包 | `verify` |
| 从 Actions 手动运行 Verification | 对选定分支或标签完整回归 | `verify-manual` |

### 给 AI 的操作指令

> 按仓库半自动 CI 处理这个 PR。平时只看自动轻检。准备合并或我要求完整验证时，确认 PR 已转正式，记录目标分支与最新 head SHA。若已有对应的完整检查，跟踪它或复用同一版本的成功结果。否则新增 `ci:full` 标签，已有旧标签时先移除再添加。确认新的 PR 运行已启动，等 `verify` 成功并核对双端回归、报告及适用的打包结果。纯文档只有工作流明确判为 `docs` 且 `verify` 成功才可豁免。追加提交需要重新验证。最后回报 PR、SHA、检查结果和运行链接。仅在我明确授权合并时，复核目标、冲突和当前 SHA，按已验证 SHA 合并。

有标签权限的维护者或 AI 可在 PR 的 Labels 中操作。使用 T3 时，通过 `pull_request_update` 的 `addLabels` 添加标签，必要时先单独调用 `removeLabels`。只有本次新增标签的事件有效。普通推送不会继承旧请求，移除标签不会启动验证。其他标签不会取消正在运行的完整验证。草稿上加标签仍只轻检，转正式后重新添加。

确认运行事件为 `pull_request`，对应当前 PR 和最新 head，实际检出的是该 PR 的合并提交。不要把合并提交 SHA 当作分支 head SHA。若完整检查缺失、跳过、失败或取消，先查明原因。不要用旧结果、手动分支运行或 `pr-preview` 代替。通过 GitHub Actions 自身的 `GITHUB_TOKEN` 添加标签通常不会再触发工作流，应使用具有标签权限的维护者或 GitHub App 身份。没有权限时报告阻塞，勿自行扩大权限。

### 验证内容

- 每个 PR 都检查 CI 工具、国际化、提交对象、文档及变更范围。同一 PR 更新时取消过期运行，不取消其他 PR 或 `dev` 推送。批量开发时尽量在同一轮评审修订完成后一起推送，按冲突、依赖与合并规则决定何时同步 `dev`，避免逐次合并后更新所有分支。
- 推送到 `dev` 和版本验证仍自动运行完整回归。若 `dev` 失败，先核实影响再合并依赖它的改动。
- 查看预检摘要中的 `full`、`docs`、`draft` 或 `preview` 与原因。预检日志记录经过 URL 编码的变更路径。`Prediction only` 表示按路径预测的目标，只统计明确的单端 Kotlin 目录，混合、未知或空差异保留双端。预测不改变矩阵或报告校验。
- 桌面运行 `desktopTest`、`:app:desktop:test` 和独立冷启动测试。仅 GitHub 托管且未发现物理显示适配器时标记虚拟显示环境。Android 运行平台和 MediaMP 主机测试，检查手机及 TV 的编译、合并清单、直接依赖与 Debug APK 内容。
- 两组使用 `--rerun-tasks --no-build-cache --continue`。仅 `dev` 推送允许写入 Gradle 依赖缓存。原始日志、JUnit XML 和构建模型归档在 `verify-evidence-*`，摘要和实际检出身份在 `verify-report-*`。
- `verify-comparison-*` 按模块、任务、完整类名和方法比较测试结果。仅采用匹配提交与 Git 树的成功 `dev` 推送结果。首次部署、依赖其他 PR 的分支或产物过期时会显示未比较。新增跳过、删除和重命名需要人工复核。失败、缺少必需任务或结果错配都会阻止检查通过。
- 运行失败后，如需重新生成完整比较，请选择 **Re-run all jobs**。不同 attempt 的产物不会拼成同一轮验收。

### 缓存与过期运行

预检、Gradle、报告比较与汇总均留在 Windows。PR 更新时按编号取消旧验证及其打包任务，手动打包相互独立。取消后不再启动报告比较，真实回归失败仍执行比较并保留证据。

[构建环境](../../.github/actions/setup-build/action.yml)使用[缓存标识工具](gradle_cache.py)读取当前检出提交中的 Gradle 脚本、wrapper、版本目录、锁文件、构建约定及验证配置。文件的模式、路径或内容改变会更新标识。只改业务代码时可复用同一缓存，测试身份仍按实际检出 SHA、树和运行轮次校验。

固定的 `gradle/actions/setup-gradle` v5.0.2 以 `GRADLE_BUILD_ACTION_CACHE_KEY_JOB_EXECUTION` 替换默认键末尾的提交 SHA，保留系统、工作流、作业及矩阵维度。完整键命中时不再保存新快照。首次切换或构建输入变化时仍可按原前缀恢复，缺失的依赖由 Gradle 正常解析。检查运行日志中的 `Gradle input key` 和实际恢复记录，不能只凭主键命中断定所有子缓存都已恢复。

此覆盖项依赖 [Action 的实现](https://github.com/gradle/actions/blob/0723195856401067f7a2779048b490ace7a47d7c/sources/src/caching/cache-key.ts)，升级时核对恢复和保存两阶段。若新增外部依赖输入，须同步补充标识范围与测试。若需回退至按提交缓存，移除调用标识工具的步骤即可，无须删除现有缓存。

## 专项检查

在 [Targeted diagnostics](../../.github/workflows/diagnostics.yml) 选择分支、模块、完整测试类名和可选方法名。例如，选择 `:shared:video-player:video-player-backend-mediamp` 和 `me.paxton.yanamix.videoplayer.backend.mediamp.AndroidMediampTrackMappingTest` 执行 Android 选轨主机测试。支持的组合见 [diagnostics_tests.py](diagnostics_tests.py)。硬件显示、受控片源、真实网络和设备体验需另行取证。

## 测试包

在 [Build packages](../../.github/workflows/build.yml) 选择分支或标签和目标。Android 可选 debug 或 release，前者使用该次构建的调试签名，后者未签名。Windows 构建标准 Compose ZIP 和 MSI。每份可下载产物含一个包、`build-info.json` 和 `SHA256SUMS.txt`。不同作业的临时调试密钥不保证支持覆盖安装，勿清除已有用户资料。

PR 改动 `.github/workflows/build.yml`、`.github/workflows/_package.yml` 或 `tools/ci/package_*` 时，`ci:full` 对同一版本额外装配和检查四类包，不上传这些包。任一必需打包任务失败或跳过都会阻止 `verify` 通过。手动构建时，公开仓库中的 Windows 产物上传要求维护者在核实第三方版权、许可、对应源码及替换材料后设置仓库变量 `WINDOWS_DISTRIBUTION_APPROVED=true`。未批准时仅在 runner 检查 Windows 文件。

Windows ZIP 将 `portable.json` 放在 EXE 旁，程序以实际启动器目录为准。普通测试 ZIP 使用 stable 渠道，解压到单独空目录。首次启动在 `data/profile.json` 生成实例 UUID。升级同渠道时保留整个 `data/`，跨渠道请分目录。复制目录会复制凭据身份，如需独立使用，先关闭程序，再从副本执行 `me.paxton.yanamix.exe --portable-manage` 生成新身份。清除数据和凭据前必须备份、分离同身份副本并输入 UUID。安装版目录与凭据保持原样。跨 Windows 用户或机器需要重新登录。播放缓冲默认使用内存，磁盘模式沿用系统临时目录。

## Android Nightly

在 [Yanamix Nightly](../../.github/workflows/nightly.yml) 手动选择默认分支 `dev`。先查看计划摘要中的提交、Git 树、判定原因、验证链接和候选文件名。公开标签为 `nightly-YYYYMMDD-<SHA前12位>`。下载文件名包含同一标签，完整 SHA 和 Git 树见 `build-info.json`。

| 模式 | 实际行为 | 前提 |
|---|---|---|
| `plan`（默认） | 只读判断，保留 JSON 和摘要 | 无签名密钥 |
| `windows-check` | 仅在 Windows 构建和审查 x64 便携包，只上传清单。不跑 Android、回归或发布作业 | 无密钥、无需分发批准 |
| `build` | 按判断复用或补跑完整验证，检查两个未签名 APK 和已启用的便携 ZIP，不上传包 | 无签名密钥 |
| `draft` | 只对 Android 使用 Nightly 凭据签名，汇合批准的候选包，创建唯一标签与预发布草稿，复核附件 | 已批准公开仓库的产物可见范围，已配置 `nightly` 环境和 `NIGHTLY_RELEASE_ENABLED=true` |
| `publish` | 完成上述步骤后复查 dev、草稿、序号和上次发布，再公开为预发布并回读资产，排除 Latest | 另需已有人工审查并公开的 Nightly，且 `NIGHTLY_AUTO_PUBLISH=true` |

只有仓库变量 `NIGHTLY_SCHEDULE_ENABLED=true` 时，定时事件才启动计划作业。北京时间每天 04:17（UTC 20:17），GitHub 可能延迟触发。自动公开关闭时定时任务只规划，手动 `draft` 仍可单独批准。三个开关默认均关闭。关闭开关后检查并按需取消已开始的运行，已启动的作业可能仍持有启动时的变量值。

### 启用顺序

1. 先合入受信任的 dev，分别执行 `plan` 和 `build`。确认手机和 TV 的包名分别为 `me.paxton.yanamix.nightly`、`me.paxton.yanamix.tv.nightly`。两者系统版本均为 `<yanamix-app>-nightly.<SHA前12位>`。在隔离设备验证官方版共存、两版覆盖、登录、权限及数据隔离。
2. 限制 `nightly-*` 标签的创建者并禁止更新和删除，确认最终作业的受控身份可创建标签。将 `nightly` 环境限制为 dev，配置审批。仅在此环境保存 `NIGHTLY_ANDROID_KEYSTORE_BASE64`、`NIGHTLY_ANDROID_KEYSTORE_PASSWORD`、`NIGHTLY_ANDROID_KEY_ALIAS`、`NIGHTLY_ANDROID_KEY_PASSWORD`。独立备份固定的 Nightly 签名材料，演练恢复。仓库变量 `NIGHTLY_ANDROID_CERT_SHA256` 填入公开证书 SHA-256 指纹，64 位十六进制，无冒号。尚未启用且没有历史发行或草稿的官方渠道可暂不配置 `ANDROID_CERT_SHA256`，首个官方版本必须配置。两个渠道的指纹必须不同，计划和发布作业均应能读取已配置的指纹。
3. 确认可下载范围后打开 `NIGHTLY_RELEASE_ENABLED`，手动执行 `draft`。**公开仓库的 Actions 中间产物可能在草稿公开前即可下载**。需要保密时保持关闭。检查两个签名 APK、`build-info.json`、`SHA256SUMS.txt`、来源、证书、升级和回退说明。首版由维护者人工发布为预发布，并确认 Latest 未变化。
4. 再运行 `plan` 验证相同来源会跳过，按需启用计划与自动公开。保留审批时签名和写入可能等待审批。默认只包含手机和 TV。普通 Windows 分发开关不影响 Nightly。

### Windows x64 Nightly 便携版

未获批准时保持 `NIGHTLY_WINDOWS_X64_APPROVED_SHA256` 为空。参考[分发审查](../../docs/work/fe4e281a-de2c-40cd-af3f-d8e7bebc07f4-windows-nightly-review/record.md)核对本轮材料。不要把检查摘要直接抄入变量，清点工具只能判断文件是否匹配。

1. 本地检查优先。Windows Java 21 和 MSVC 环境中执行以下命令。检查目录已有产物时先保存原证据，用干净的独立工作树重做。

   ```powershell
   .\gradlew.bat :app:desktop:createDistributable
   python tools/ci/package_artifacts.py --target windows-portable --variant nightly --channel nightly --sha (git rev-parse HEAD) --run-id local-rehearsal --run-attempt 1
   python tools/ci/windows_distribution.py --directory build/ci-packages/windows-portable --output build/ci-windows-inventory/review.json
   $info = Get-Content -LiteralPath build/ci-packages/windows-portable/build-info.json -Raw | ConvertFrom-Json
   pwsh -NoProfile -NonInteractive -File tools/tests/verify_portable_startup.ps1 -ExpectedSha256 $info.payload.sha256
   python -B tools/tests/verify_windows_mediamp_loader.py
   ```

2. 需要核实托管机镜像或获取其清单时，手动运行一次 `windows-check`。查看 `windows-x64-inventory-<attempt>` 中的 `review.json`，重点看 `unmapped_components`、`material_gaps`、原生文件、JDK 模块和包内材料。现有完整验证不证明已获分发许可。公开仓库的 Actions 附件可能被下载，因此未批准的 ZIP 只在构建机检查。
3. 核实许可、对应源码、替换材料及启动与播放测试后，由维护者把**已批准的托管机清单**的 `inventory_sha256` 设置为仓库变量 `NIGHTLY_WINDOWS_X64_APPROVED_SHA256`。该值是 64 位十六进制，不是 ZIP 校验和或签名证书。缺省不加入 Windows，格式错误阻止规划。JDK、编译工具链、第三方资源、JNI 或许可材料变化可能需要重新审查。不要用本机不同构建的值或通用 `WINDOWS_DISTRIBUTION_APPROVED` 替代。探针验证启动器、内置 JVM、隔离存储和同包覆盖，不能代替人工操作或跨版本迁移验证。
4. 用 `plan` 确认目标，再用 `draft` 审核三个包。Windows 不占用 Android 签名材料，保留独立的未签名状态、来源、清单和 SHA-256。可下载的文件名为 `Yanamix-<tag>-windows-x64-portable.zip`。文件内启动器没有 Authenticode 发布者签名，SmartScreen 可能提示风险。不要解压到安装版、稳定版或其他实例目录，更新前关闭程序并保留 `data/`。播放临时文件继续使用系统 Temp。
5. 关闭 Windows 支持时移除专用变量，并核对已在运行的任务。已经开始的作业可能继续使用启动时的变量。无论选择多少目标，失败时都不会自动缩小本次已确定的发布范围。相同提交在同一天已占标签时保留原标签，改用新提交或次日再次规划。

Windows 发行同时上传 `Yanamix-<tag>-windows-sources.zip`，不增加便携包下载体积。源码和补丁来源见[固定归档清单](../../packaging/windows-nightly/licenses/sources.json)，使用方法见[替换说明](../../packaging/windows-nightly/licenses/SOURCES-AND-REPLACEMENT.txt)。打包作业只在批准后取回并逐项校验源码，上传源码后才能上传 ZIP。汇合与创建草稿前再次核对全部成员。复核时可用 `python tools/ci/windows_sources.py --inventory build/ci-windows-inventory/review.json --output build/ci-windows-sources/sources.zip`，加 `--cache <已下载的归档目录>` 完全离线执行。升级 MediaMP 或 Corretto 时核对源码版本、大小、哈希和适用的补丁，更新清单与 `licenses/materials.sha256`，旧授权不能直接复用。原文及哈希按仓库 .gitattributes 保持字节一致。

### 判断与恢复

- `skip` 表示目标及签名身份一致，且已发布相同 SHA 或仅白名单文档变化。`wait` 表示同 SHA 的 dev 推送验证仍在运行，本次结束后可手动补跑。`build` 表示两端回归证据可复用，`verify` 表示无精确运行或两份报告均已明确过期，先调用完整验证。`blocked`、权限失败或历史损坏均需排查。计划不缓存未公开构建结果，主动重复 `build` 可能再次构建。
- Android 内部 versionCode 使用已保留的 Nightly 标签数量加一，两个 APK 同步递增。禁止删除或移动旧标签，草稿和中断上传也保留标签。上传中断或出现同名标签时检查原标签、完整提交和运行轮次的清单，保留草稿并人工处理，不覆盖旧包、不拼接不同轮次。终止后重跑选 **Re-run all jobs**。
- 发生回归时停用自动公开，提供[历史预发布](https://github.com/Paxton-PKJ/yanamix/releases?q=nightly)链接，并用新提交发布修复。Android 不保证低 versionCode 覆盖安装。怀疑密钥泄露时停用分发，先处理凭据和恢复路径。

## 签名与草稿

1. 为 `v*` 标签配置创建、更新和删除保护，只允许授权维护者操作。在 `release` environment 配置必要审批和部署来源限制。签名凭据仅放在该环境，禁止存放在仓库文件或传入普通构建。
2. Android 需要 `ANDROID_KEYSTORE_BASE64`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS` 和 `ANDROID_KEY_PASSWORD`。Windows 使用可导入的 PFX，配置 `WINDOWS_CERTIFICATE_BASE64` 和 `WINDOWS_CERTIFICATE_PASSWORD`。配置公开指纹变量 `ANDROID_CERT_SHA256`、`WINDOWS_CERT_SHA256`，均为 64 位十六进制。硬件或云密钥须另行适配，不要导出受限私钥。
3. 在 [版本目录](../../gradle/libs.versions.toml) 保持数字版本，如 `1.2.3`。每次发布含预发布均显式增加 Android versionCode。标签可用 `v1.2.3`、`v1.2.3-alpha.1`、`v1.2.3-beta.1` 或 `v1.2.3-rc.1`。预发布标识出现在标签和发行文件名，MSI 仍用数字版本。
4. [受保护标签工作流](../../.github/workflows/release.yml) 检查提交在 `dev` 历史中、版本、已有发行和分发批准，再执行回归、打包、签名及校验。仅最后创建草稿的作业有 `contents: write`。Windows 验证 MSI 外层和免安装包启动器的签名。Android 验证签名、证书指纹和对齐。
5. 最后写入前用有权查看草稿的身份重读分页历史、远端标签与官方版本。仅排除来源、清单和运行可验证的 Nightly。历史过多或旧运行无法读取时，检查 API 配额与保留情况，不能跳过来源核对。变更说明以上次公开 Stable 为基准，首版提供源码历史供补写。
6. 人工核对草稿、四个包、校验和、验证回执及许可材料。Preview 与 Stable 共用官方 Android 身份，Preview 可能更新现有安装。确认 MSI 数字版本相同时的升级、修复、卸载、数据保留以及安装后启动器签名，问题未解决时暂停对外发行。Preview 保持预发布，仅在 Stable 人工发布时确认 Latest。上传中断保留草稿，重跑前核实同标签原有草稿。工作流不自动覆盖或删除已有发布。

## 离线检查

按 CI 版本使用 Python 3.11 运行 `python -m unittest discover -s tools/ci -v`。在 Windows PowerShell 7 运行 `pwsh -NoProfile -NonInteractive -File tools/tests/test_release_sign.ps1`，模拟签名适配器、证书和清理失败，不需要实际密钥。执行 `actionlint` 检查工作流语法。另可在有 PyYAML 和 PowerShell 7 的环境运行 `python tools/tests/verify_workflow_smoke.py`，检查验证结果、打包选择器、发布开关和权限分离。此检查仅用于离线复核，托管作业不新增 Python 依赖。
