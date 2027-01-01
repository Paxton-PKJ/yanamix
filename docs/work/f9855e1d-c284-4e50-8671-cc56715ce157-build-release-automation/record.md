# Yanamix 构建与发布自动化专项方案

<!-- agent-docs {"kind":"work","status":"active","id":"f9855e1d-c284-4e50-8671-cc56715ce157","scope":["development/ci","release/automation","release/nightly"],"sources":[".github/workflows/verify.yml",".github/workflows/_verify.yml",".github/workflows/build.yml",".github/workflows/_package.yml",".github/workflows/release.yml","tools/ci/README.md","tools/ci/fetch_baseline.py","tools/ci/package_artifacts.py","tools/ci/release_tools.py","tools/ci/release_sign.ps1","docs/development/build.md","docs/development/quality.md","docs/architecture/player-backends.md","docs/adr/81a5ba7b-dc75-47bc-a419-18e6a8413311-android-application-identity-and-test-dependencies.md","docs/adr/553e3429-6e32-4e05-9c3a-9b9a78374672-semi-automatic-pr-verification.md"]} -->

2026-12-31 · 已按维护者指示实施并在独立工作树本地验证，生产启用待验。基线为公开 [dev@ff880bbb](https://github.com/Paxton-PKJ/yanamix/tree/ff880bbb3957c040bf4cf8bb145c950766186ebc)，分支为 `feat/release-automation`。第 1 至 7 节保留调研时的状态、建议和验收条件，第 8 节记录实施结果。[渠道决定](../../adr/374295e9-306e-45ae-a173-e4c5404c6a1f-release-channels-and-android-nightly.md)与[发行说明](../../../tools/ci/README.md#android-nightly)为当前入口。

## 1. 建议与交付目标

**先打通不会对外发布的演练，再上线 Android Nightly。** Windows 便携版等数据隔离和分发审查通过后再加入。Preview 与 Stable 复用已有的受保护标签流程，签名及校验完成后生成草稿，由维护者决定公开时间。

用户能识别自己安装的渠道、更新同一渠道、回到上一个可用版本的下载页。维护者能从每个下载文件追溯源码、验证运行、构建参数和签名证书。无变更时不启动重构建，失败时不替换已发布的可用版本。

| 渠道 | 触发与来源 | 建议交付物 | 对外行为 |
|---|---|---|---|
| Development | 保留 [Build packages](../../../.github/workflows/build.yml) 手动选分支及目标 | 按需 Debug APK、未签名 Release APK、Windows ZIP 或 MSI | 仅 Actions 产物，明确标记用途，不创建 Release |
| Nightly | 默认分支 dev 定时检查，保留手动补跑 | 首批手机与 TV 的独立签名 APK，之后增加 Windows 便携 ZIP | 验收前仅演练。批准后自动发布独立预发布版本，永不占用 Latest |
| Preview | 受保护的 `v1.2.0-alpha.1`、`v1.2.0-beta.1`、`v1.2.0-rc.1` 等标签 | 手机 APK、TV APK、Windows ZIP 和 MSI，全部签名 | 自动生成预发布草稿，人工审核后公开，排除 Latest |
| Stable | 受保护的 `v1.2.0` 等标签 | 同 Preview，加正式变更说明、校验文件与分发所需材料 | 自动生成正式草稿，仅在人工发布时确认 Latest |

第一期不做应用内自动更新、商店上传、自动推版本提交、自动删除旧版本，保持 [PR 半自动验证](../../adr/553e3429-6e32-4e05-9c3a-9b9a78374672-semi-automatic-pr-verification.md)。不把每个 PR 当作发布源，不在每次合并后额外打包。Gradle 继续使用 Windows、Corretto 21 和 `gradlew.bat`，既有发布授权和草稿创建作业的平台保持现状。

## 2. 当前基础与上线阻塞项

| 已核实情况 | 对这次设计的约束 |
|---|---|
| [共享验证](../../../.github/workflows/_verify.yml) 已提供双端报告、实际检出身份、Gradle 日志与 JUnit XML。[共享打包](../../../.github/workflows/_package.yml) 已支持四种产物 | 复用构建、检查和证据格式。Nightly 新增渠道参数和选择逻辑，避免复制两套完整流水线 |
| [正式发布入口](../../../.github/workflows/release.yml) 监听 `v*`，已有版本校验、全量回归、签名、验签、校验和及草稿创建 | 延续正式版的人工发布边界。仓库调研时该工作流运行记录和 Release 列表均为空，尚无真实签名发布验收 |
| 现有 [release_tools.py](../../../tools/ci/release_tools.py) 会逐个解析历史 Release 的标签并读取其版本目录。遇到不符合正式格式的标签直接失败 | 首个 Nightly 创建前先部署渠道识别。仅排除可确认身份的 Nightly，未知、同名冲突和缺失历史仍需显式处理 |
| [GitHub Releases API](https://docs.github.com/en/rest/releases/releases#list-releases) 说明只有推送权限调用者能列出草稿。现有 gate 只读，最后的 draft 作业才有写权限 | 只读检查可提前拒绝明显错误。创建草稿前用受控写入身份再次读取所有分页，覆盖未发布草稿并重算版本顺序。不可把只读返回空列表视为从未发行 |
| 调研时未见 `v*` 保护规则、`release` 环境、仓库级对应的 6 项签名配置或 `WINDOWS_DISTRIBUTION_APPROVED` | 先完成无密钥演练。启用真实签名前核实环境、审批、证书来源及备份。缺少条件就明确阻止相应渠道，不自动改发未签名包 |
| [播放器分发约束](../../architecture/player-backends.md#版本制品与许可) 仍列有 Windows 原生运行时许可、版权、精确源码及替换材料缺口 | Windows 对外产物继续受分发批准约束，覆盖 Actions 上传与 Release 附件。首批 Android Nightly 作为独立目标集，不绕过现有正式四端门禁 |

## 3. Nightly 运行规则

### 3.1 何时构建

建议每天北京时间 **04:17** 检查一次，UTC cron 为 `17 20 * * *`。避开整点调度高峰，日期取北京时间。GitHub [定时事件](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#schedule)可能延迟或漏跑，保留 `workflow_dispatch` 补跑。只接受本仓库默认分支 `dev`，在入口固定完整 SHA 和 Git 树，后续步骤不得重新解析浮动分支。

1. **先判重。** 从上次成功公开的同渠道清单取得源码与目标集。若同一 SHA、目标集和渠道配置已发布，直接汇报已有链接。若仅命中现行纯文档白名单，且工具链、签名身份、目标集和分发材料未变，也跳过。首次运行、未知路径及混合改动进入验证。查询失败或历史损坏必须报告，不能伪装成无变化。
2. **检查精确基线。** 仅接受同仓库、`verify.yml`、`push`、`dev`、当前 SHA 与树、同一成功 attempt 的双端结果。复用 [fetch_baseline.py](../../../tools/ci/fetch_baseline.py) 的身份与摘要校验，给查询显式传入固定 SHA。不得用 PR 轻检、旧提交或任意分支的手动结果代替。
3. **决定验证动作。** 精确结果可用时复用源码回归证据。运行中则记录待验证并结束，由后续补跑重新判断。失败或取消时阻止发布，先查原因。首轮没有基线或证据已过期时，允许调用一次既有完整验证，保留本次证据。API 错误、报告身份不符和缺失单端结果直接阻止发布。任何路径都须另验 Nightly 专用配置、编译、清单和最终包。
4. **只构建声明的目标。** 首批固定为 `android-mobile`、`android-tv`。目标集合在打包前写入清单。两个目标均通过才可发布。Windows 获批后通过独立变更加入 ZIP，后续任何已启用目标失败都不自动缩减发布范围。
5. **签名后先生成草稿。** 建议使用不可复用的 `nightly-YYYYMMDD.N` 标签。用固定 SHA 创建标签，上传并复核资产，明确 `prerelease=true`、`make_latest=false`。公开前重查源提交、上次发布与目标集，拒绝较旧任务覆盖较新版本。首轮须经人工确认，稳定后再开放自动公开开关。下载入口建议使用 [Nightly 列表](https://github.com/Paxton-PKJ/yanamix/releases?q=nightly)，正式版继续使用 `/releases/latest`。

按渠道串行化版本分配与发布，等待中的重复请求以重新判重为准。保留上次可用版本直至新版本公开验证完成。先不移动固定标签、不删除历史版本。若日后需要滚动清理，依据实际产物大小和下载需求单独决定。

### 3.2 安装、数据和版本

| 项目 | 推荐处理 | 必验内容 |
|---|---|---|
| Android Nightly | 候选安装 ID 为 `me.paxton.yanamix.nightly` 和 `me.paxton.yanamix.tv.nightly`，保留现有 namespace 和入口类。使用不可调试的独立构建变体、稳定的 Nightly 签名和可辨识的应用名称 | 两端分别与官方版共存。连续两次夜间版可以覆盖安装，正式版数据、凭据、组件权限与 Provider authorities 无冲突 |
| Nightly 安装序号 | 用独立、可恢复的递增序号 N，同时写入两个 APK、Nightly 标签和清单。按可信历史中已预留的最高序号分配，包含草稿与未完成的已占用标签。串行占号并检查上限 2,100,000,000 | 同日补跑不重号，失败占号不分配给另一份源码。工作流改名或重建不回退序号。不使用日期拼接长整数或单独依赖 run number |
| Preview / Stable | 延续[应用身份决定](../../adr/81a5ba7b-dc75-47bc-a419-18e6a8413311-android-application-identity-and-test-dependencies.md)的官方安装 ID 和版本目录，建议两者共用官方签名和递增序列。当前目录是 `1.0.0`、`versionCode=2` | 告知用户 Preview 会更新同一安装，不能承诺原地降级。每次预发布及正式版显式递增 versionCode。验证 rc → 正式升级，不得将 Nightly 计入官方序列 |
| Windows Stable / Nightly 便携版 | 按[便携版存储决定](../../adr/429a9415-cd95-4031-8493-b58cb5da51f0-windows-portable-data-and-player-cache.md)，各自使用 EXE 旁的 `data/`，凭据保存在 Windows 凭据管理器并按渠道和实例 UUID 隔离。视频缓冲默认用内存，临时文件沿用系统 Temp | [桌面存储实现](../../../shared/platform/desktop/src/desktopMain/kotlin/me/paxton/yanamix/platform/desktop/DesktopPlatformModule.kt)现有配置与凭据前缀仍固定。首启、更新、移动、独立复制、清理时均须保护其他实例和安装版资料 |
| Windows Preview / Stable | 沿用数字 MSI 版本。发布标签与文件名保留 alpha、beta、rc 标识。锁定安装器升级身份后再对外发 MSI | `v1.2.0-rc.1` 与 `v1.2.0` 可能产生相同数字版本。验证安装器升级、修复、卸载和保留数据，冲突未解决时阻止相应发行 |

新增的渠道身份、显示名称和序号策略已写入渠道决定。正式版版本目录、关于页与 Emby 请求版本保持现有契约。新增可见文本沿用项目国际化规则。不得复制、迁移或清除正式用户数据来完成试验。

## 4. 正式发布与安全边界

**维护者确认版本和源提交 → 推送受保护版本标签 → 检查版本及来源 → 双端回归 → 四端未签名包 → 受控签名与复核 → 创建草稿 → 人工发布。**

- 保留 `vX.Y.Z[-alpha.N|-beta.N|-rc.N]` 语法、目录版本匹配、标签指向源码及提交属于 dev 历史的检查。推送标签前确认目标 SHA，只有明确获准的维护者或受控发布身份能创建标签。限制更新与删除。不要依赖默认 `GITHUB_TOKEN` 推标签后再次自动触发工作流，[GitHub 对递归触发有限制](https://docs.github.com/en/actions/how-tos/write-workflows/choose-when-workflows-run/trigger-a-workflow)。
- 创建独立 `nightly` 与 `release` 环境。限制前者为受信任的 dev 来源，后者为受保护的版本标签并配置审批。普通 PR、分支构建和无密钥演练不接触签名凭据。只有最终发布作业获得必要写权限。签名阶段运行受审脚本，不执行产物内程序，不在含密钥的步骤执行 Gradle 或 PR 代码。
- 官方 Android 沿用 `ANDROID_KEYSTORE_BASE64`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD` 环境密钥名称。Nightly 使用独立材料。记录预期证书指纹并与实际签名匹配。备份与恢复演练在受控环境完成，密钥值不得进入仓库、聊天或日志。
- Windows 现有 [签名脚本](../../../tools/ci/release_sign.ps1) 依赖可导入的 PFX。证书若要求硬件或云端托管，就在实施前确定服务接口和最小权限，不能为了兼容脚本而导出不可导出的密钥。保留时间戳、MSI 签名与 ZIP 内启动器验签，单列 MSI 内安装后启动器的签名验收。
- 公开仓库的 Actions 产物可能被下载。演练默认只输出检查摘要。未批准对外分发时，不把完整候选包上传为公开仓库的中间产物。跨作业传递正式候选包前核对分发授权和可见范围，必要时使用已批准的受控存储。
- 现有流程最后一步创建草稿，保留人工确认。Preview 明确为预发布。仅正式版允许成为 Latest。发布后从下载页回读文件清单、下载链接、大小、校验和及签名，验证对外可见资产与审核清单一致。

## 5. 产物、失败处理与回退

每次发布应有唯一渠道、标签、源提交 SHA、Git 树、验证 run / attempt、构建 run / attempt、构建配置、目标清单、版本号、证书指纹和文件 SHA-256。沿用 `build-info.json` 与 `SHA256SUMS.txt`，新增字段时兼容旧清单或显式升级 schema。建议文件名为 `Yanamix-<tag>-<target>.<ext>`。Nightly 变更说明从上个成功的 Nightly 源提交计算，Stable 从上个正式版计算。披露已知问题、安装兼容性、回退限制和许可材料位置。

| 情形 | 处理与恢复 |
|---|---|
| 同一事件重复、运行取消、发现已有草稿 | 核对渠道、标签、SHA、目标和摘要。已完整发布则返回原链接。部分草稿停止并报告缺项，仅允许经授权按原始清单补齐，禁止混合不同 attempt 的包 |
| 签名、验签、校验和或附件上传失败 | 禁止公开，保留上次可用发布和失败证据。清理临时证书与密钥。记录首个失败阶段，修复后从可验证的输入继续 |
| Nightly 出现严重缺陷 | 关闭后续自动公开，指向上个可用下载。已安装用户优先发布更高序号的修复包，不能用更低 versionCode 强行覆盖 |
| Preview / Stable 出现回归 | 暂停后续发布，标注风险并由维护者决定是否撤下。保留旧标签和审计链。发布递增版本的修复版，数据库降级需独立验证 |
| 凭据泄露或身份存疑 | 停止签名及发布，撤销受影响权限，按平台规则处置证书与密钥。未确认恢复路径前不得继续分发 |

## 6. 实施拆分与验收

以下每步可单独评审和回退。建议使用公开 dev 的独立工作树，按 [PR 操作说明](../../../tools/ci/README.md#验证与合并) 先轻检，再对最后版本添加 `ci:full`。涉及安装、真实签名或外部发布时，按已取得的授权范围执行。

### A · 先解决两个渠道共用 Release 历史的问题

- [x] 先在 `tools/ci/test_release_tools.py` 添加混合历史、跨页草稿、未知标签、非法序号、重复版本和仅有 Nightly 的测试。证明现有逻辑会拒绝合法 Nightly，以及只读列表无法证明没有草稿。
- [x] 在 `tools/ci/release_tools.py` 分离历史分类与序号检查。仅凭前缀不豁免历史，核对受控标签、目标提交和可信清单。官方版本比较继续计入全部 Preview、Stable 与未发布官方草稿。
- [x] 在 `.github/workflows/release.yml` 的受控写入步骤执行最后一次版本检查，覆盖同版本并发发布和同名草稿。无密钥测试使用模拟 API，不创建真实标签或草稿。
- [x] 验收以 Nightly 不阻塞正式发布、非法或不可核实的历史无法放行、原有拒绝条件仍生效为准。此步未完成前不创建任何 Nightly Release。

### B · 实现可手动演练的 Nightly 计划与判重

- [x] 新增 `tools/ci/nightly.py` 和 `tools/ci/test_nightly.py`。以固定来源、上次清单、目标集及精确验证证据为输入，输出 `skip`、`wait`、`verify`、`build` 或 `blocked`，附机器可读原因。覆盖同 SHA 重复触发、仅文档、来源变更、证据过期、基线失败和 API 权限错误。
- [x] 新增 `.github/workflows/nightly.yml`。先只开放手动演练，默认不签名、不发布。复用 `tools/ci/fetch_baseline.py` 与 `_verify.yml`，保留已有 PR、dev 和发布的验证边界。无变更时只执行计划判断。
- [x] 在 `tools/ci/README.md` 与 `docs/development/build.md` 写清触发、恢复与权限。演练输出固定 SHA、选择理由、复用证据链接、预期目标及拟生成的文件名。以同一输入重复演练不触发第二次重构建为验收条件。

### C · Android Nightly 构建、隔离与签名

- [x] 先就安装身份和版本方案补充决定。修改 `build-logic/convention/src/main/kotlin/YanamixAndroidApplicationConventionPlugin.kt`、两个 Android 入口模块和 `shared/app-shell/build.gradle.kts`，用独立渠道输入生成 Nightly 构建，原有 Debug / Release 任务和正式应用身份保持不变。
- [x] 扩展 `_package.yml`、`tools/ci/package_artifacts.py`、`tools/ci/release_sign.ps1` 与各自测试，按渠道检查安装 ID、版本、非调试标志、ABI、原生库、对齐和证书指纹。正式版与 Nightly 的验收条件互不放宽。
- [ ] 用隔离的试验凭据和受控设备验证手机与 TV 的独立安装、两版连续覆盖、登录与数据互不影响。错误签名、错误安装 ID 或任一目标缺失都必须阻止公开。模拟测试、包内检查和设备验收分别记录。

### D · 有条件启用 Nightly 发布与定时任务

- [ ] 在正式授权后配置专用环境、标签保护、发布身份和凭据。先用受控草稿演练中途失败与恢复。确认资产下载可核验、Latest 不变、重复运行不覆盖、失败不改变上次可用版本。
- [ ] 人工验收首个 Nightly 后，再按批准的时区与频率启用定时检查及自动公开。发布开关与生成计划分开，关闭自动公开时不得创建标签或 Release。
- [ ] 审查首批运行的跳过原因、验证复用、各作业运行器分钟、产物大小和失败位置。只有实际数据证明需要时才调整留存和构建范围。

### E · Windows 便携版及正式发行演练

- [ ] 按已确认的存储决定检查便携标记、用户数据不入包、覆盖升级保留数据、跨渠道误覆盖与只读目录报错、独立副本生成新身份以及跨机器重新登录。安装版保留原有目录和凭据。
- [ ] 区分普通应用缓存和播放临时文件。在隔离环境验证默认内存模式、磁盘模式使用系统临时目录、媒体关闭后回收及多实例互不清理。不引入长期视频缓存或新增视频路径设置。
- [ ] Windows 先核对 `DesktopPlatformModule.kt`、`app/desktop/build.gradle.kts` 和 `tools/ci/package_msi.ps1` 的数据路径、凭据、包身份和安装升级。完成第三方许可、源码与替换材料核验后，才提请批准增加 Windows Nightly 目标。
- [ ] 以受控预发布版本验证正式流程。检查错误来源、未受保护标签、旧 versionCode、证书不符、上传中断均无法公开。核实四类签名产物、校验文件、安装升级和发布说明。真实公开仍需维护者确认。
- [ ] 满足正式版门槛后才发布 Stable。若 Windows 条件暂未满足，保持官方四端发布阻塞。改为 Android 单独正式发布需要另行决定，不自动缩减目标。

### 通用验证命令

以下为实施后的验收入口。各项实际执行范围见第 8 节。

```text
python -m unittest discover -s tools/ci -v
python tools/tests/test_agent_docs.py
python tools/agent_docs.py check --root .
actionlint
```

Gradle 按受影响模块使用 Windows Java 和 `gradlew.bat`，保留本轮真实命令、退出码和 XML。新变体任务名以实际 Gradle 任务发现为准。打包仅证明产物可生成，不能代替安装、升级或签名链验收。

## 7. 需要维护者决定的事项

| 决策 | 推荐起点 | 影响 |
|---|---|---|
| Nightly 面向谁 | 先维护者演练，再向愿意尝鲜的用户开放 | 决定何时允许公开链接与自动发布 |
| 夜间时间与入口 | 北京时间 04:17，有变化才构建，独立标签和统一列表入口 | 控制 CI 消耗并保留可追溯历史 |
| 安装与更新 | Nightly 独立身份，Preview 与 Stable 共用官方身份 | 决定是否可共存、是否需重新登录及如何回退 |
| Windows 上线条件 | 先完成资料、签名和数据隔离，优先 ZIP | 不因缺少 Windows 材料阻塞 Android Nightly |
| 正式发布权限 | 维护者控制标签、审批与最终公开，AI 默认只做检查和准备 | 避免自动化误发以及未签名包流入正式渠道 |

原方案建议首个 PR 先做 A 与 B。后续维护者要求按方案实施，本次在同一独立分支完成渠道代码和离线验证，上线仍按阶段验收。

## 8. 实施结果及剩余验收

### 已实现

- [Nightly 入口](../../../.github/workflows/nightly.yml)支持只读计划、无签名构建、受控草稿及自动预发布。首版必须人工确认，未配置开关时不启动定时作业。规划读取固定提交和树，核对双端证据及历史签名，输出建议序号、链接及文件名。只有已公开且可核实的历史可以判重，重复运行只读计划不会发起构建。
- [Nightly 发布工具](../../../tools/ci/nightly_release.py)绑定分支、工作流、轮次、目标、APK 和证书，复查远端提交、草稿和序号后创建新标签。正式流程在只读预检和最终写入时分别检查版本，写入前补查草稿，按上个公开 Stable 生成变更说明。所有公开前上传均核对 GitHub 资产摘要。部分草稿、损坏历史和未知渠道阻断相关操作。
- 两款 Android Nightly 变体均使用独立安装身份和启动器名称，默认构建不创建 Nightly。Windows 便携 ZIP 带渠道标记，安装版沿用原路径。便携版使用 `data/`、持久 UUID、独占锁及按渠道和实例区分的 Windows 凭据。维护窗口提供副本分离与确认清理。视频缓存路径未改动。

### 本地验证

本轮未推送或部署工作流，使用独立工作树的 Windows Java 与 `gradlew.bat` 验证。日志、报告与 SHA 记录保留在 Git 忽略的 `build/release-automation/`，下列日志名相对其 `logs/`。仅本机可恢复原始输出，新克隆可按命令重新检验代码。包检查使用全零模拟提交标识与测试轮次，不能用于真实发布。

| 范围 | 证据与结果 |
|---|---|
| Nightly 构建 | `integration-02.log`、`model-02.json`、`nightly-03.log`。传入 `-Pyanamix.nightlyVersionCode=3`，分别执行两端的 `processNightlyMainManifest`、`compileNightlyKotlin`、`assembleNightly`。模型及合并清单检查通过，两个 APK 均为 `1.0.0-nightly.3`，code 3，非调试，无签名，各含四种 ABI。 |
| 默认构建与 Android 主机测试 | `regression-07.log`。不带 Nightly 参数，两端 Debug 主清单与构建模型检查通过，保留官方 ID 和 `1.0.0 (2)`。平台和 MediaMP 的 `testAndroidHostTest` 分别通过 18 和 78 项。 |
| Windows 两类包 | `windows-06.log`、`regression-07.log`、`msi-inspection.log`、`unsigned-packages-08.log`。完成 `:app:desktop:createDistributable` 与 `:app:desktop:packageMsi`。ZIP 解压校验确认 EXE 旁有 stable 标记，未含 data。MSI 无标记，WiX 反编译有 DARK1059 界面表警告，305 个文件大小与 MSI 数据库一致。未执行安装程序。 |
| 桌面及缓存 | `windows-06.log` 中 17 项便携测试通过。扩展执行桌面平台、应用、缓存设置及播放器缓存用例，见 `desktop-cache-14.log`。首次两项 UnifiedCaptureTest 因 javac 的 GBK 提示被按 UTF-8 读取而失败，原 XML 留在 `14-xml/`。仅在复测进程设置英文及 UTF-8 的 JAVA_TOOL_OPTIONS 后，重跑 `:app:desktop:test` 成功，见 `desktop-15.log`。最终桌面相关 96 项通过、7 项跳过，含需额外运行条件的图形及播放测试。 |
| 签名演练 | `local-nightly-sign-11.log` 证明当前 Build Tools 的 `V3.0 Signer:` 与旧格式不同，最初脚本拒绝。修复并补测后，`local-nightly-sign-12.log` 记录两款真实 APK 通过本机一次性测试证书签名、验签、证书 SHA-256、16 KiB 对齐和签名回执检查。临时密钥和测试签名包已清理，Windows 签名仅模拟外部工具。 |
| 历史与计划 | 开发期只读查询在基线 `ff880bbb` 命中 dev 运行 `52961266690` 第 1 轮，模拟决定为 `build`，候选标签 `nightly-20261231.1`。此记录仅证明当时能读取基线。未占号、未在 GitHub 实际执行新工作流。 |
| 自动化与文档 | `ci-18.log` 的 183 项工具测试、`smoke-18.log` 的 10 项工作流测试、`fixture-18.log` 的签名夹具、`doc-tests-19.log` 的 42 项文档工具测试、国际化和 actionlint 通过。便携测试增加临时目录回收后，`desktop-platform-21.log` 中桌面平台 33 项复测通过。 |

编辑前副本由本次实施会话保全。[恢复清单](evidence/edit-recovery.json)登记 23 个来源与去重后的 17 个成员。按其中路径在本机工作树内的 Git 忽略归档读取，核对整档和成员 SHA-256 后恢复到另一个空目录。工作树内的 `docs/.private-archives/f9855e1d-c284-4e50-8671-cc56715ce157/implementation/` 另存基于上述提交的实现补丁。归档与补丁不随克隆提供。

### 初次实施时尚待上线验收

尚未创建任何远端标签、草稿或 Release，未配置仓库开关、环境、审批和密钥。按[操作顺序](../../../tools/ci/README.md#启用顺序)先做线上只读演练。设备共存和升级、真实 Windows 凭据与维护窗口、跨用户登录、真实播放回收、生产证书、MSI 内启动器与版本升级、第三方分发材料、草稿写入权限、下载及 Latest 均需专项验收。历史运行过期或 API 额度不足将中止核验，不能按空历史继续。

## 9. 首次发布前的命名修订

[PR #138](https://github.com/Paxton-PKJ/yanamix/pull/138) 的[完整验证](https://github.com/Paxton-PKJ/yanamix/actions/runs/52982518327)通过后已合入 dev。已配置独立 Nightly 签名环境和标签保护。首版公开前，维护者将公开序号改为提交哈希。第 1 至 8 节中的数字标签和版本名仅保留为当时的设计与测试记录，当前以[渠道决定修订](../../adr/374295e9-306e-45ae-a173-e4c5404c6a1f-release-channels-and-android-nightly.md#首版前修订)为准。

合并提交 `91cec886` 的[首轮桌面回归](https://github.com/Paxton-PKJ/yanamix/actions/runs/52984271040/attempts/1)中，缓存基准热读 37.50 ms，未缓存 35.55 ms。热读新增凭据读取及 JSON 解码均为零，耗时断言失败。[第二轮](https://github.com/Paxton-PKJ/yanamix/actions/runs/52984271040/attempts/2)中该项通过，唯一失败为 `DataModuleTest.stopEnqueueLogOpensATrace` 遍历异步日志时发生并发修改。仅调整测试记录器的并发写入与快照读取，保留生产实现和全部断言。两轮原始报告位于本机公开仓库工作树的 Git 忽略路径 `build/releases/review-138/`，不随克隆提供。
