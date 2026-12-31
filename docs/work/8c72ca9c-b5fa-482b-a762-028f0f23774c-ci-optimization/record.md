# CI 专项优化实施与抽样验证

<!-- agent-docs {"kind":"work","status":"active","id":"8c72ca9c-b5fa-482b-a762-028f0f23774c","scope":["development/ci","github-actions/verification"],"sources":[".github/workflows/verify.yml",".github/workflows/_verify.yml","tools/ci/fetch_baseline.py","tools/ci/test_fetch_baseline.py","tools/tests/verify_workflow_smoke.py","tools/ci/README.md","docs/development/build.md"]} -->

2026-12-31，按维护者批准的专项方案在公开基线 `5db96c1a8604973bd856d522d165ccd748964016` 实施。工作流及工具已做离线检查。真实事件验收留给后续自然提交的 PR。使用方式和回退见 [CI 说明](../../../tools/ci/README.md)。

## 取舍

- 北京时间 12 月 30 日 13:30 至 31 日 12:00，[运行列表](https://api.github.com/repos/Paxton-PKJ/yanamix/actions/runs?per_page=100&created=2026-12-30T05%3A30%3A00Z..2026-12-31T04%3A00%3A00Z)按 run ID 去重有 219 次 PR、45 次 dev 推送。Stitch 触发的 210 次 PR 运行有 210 个不同 head SHA，只有 8 次取消。62 个提交标题涉及同步 dev，无法据此认定每次同步都能省略。优先集中同轮推送，避免无差别更新全部分支。
- 以 `d8cd7c44..5db96c1a` 的第一父链合并差异回放 44 个 Stitch PR，41 个涉及共享源码或测试。预测 43 个双端，仅 [#25](https://github.com/Paxton-PKJ/yanamix/pull/25) 为桌面。合并差异不能代表所有中间提交。保留正式代码 PR、dev 推送、手动和发布双端回归，草稿只做预检，原文档白名单继续生效。
- 辅助作业可按 PR 编号试用 Ubuntu，默认关闭。Windows Gradle、打包、签名、缓存写权限、基线查找和证据保留策略不变。未启用合并队列或分支保护。撤回草稿分流时须一起恢复入口、共享流程和分类器，避免混用两套输出。

## 既有桌面失败复核

对每次失败 dev 推送，以第二父提交查找同 head、首轮成功的 PR 运行。用双方 `verify-report-desktop-1` 的 identity 和 summary 核对检出 SHA、Git 树及测试身份。以下各 dev 运行另核 `verify-evidence-desktop-1` 的提交与 GitHub SHA-256 摘要，读取 Gradle 日志和 JUnit XML 的 failure/error 子节点。11 次退出码均为 1，共 12 条失败，涉及 6 个用例。表中 Git 树按 PR / dev 顺序，标识为前 12 位。

| PR | 对照运行 | dev 失败运行 | Git 树 | 失败 |
|---|---|---|---|---|
| #59 | [52892169270](https://github.com/Paxton-PKJ/yanamix/actions/runs/52892169270) | [52893828951](https://github.com/Paxton-PKJ/yanamix/actions/runs/52893828951) | 同树 37158f2c2679 | 图标 |
| #52 | [52889860167](https://github.com/Paxton-PKJ/yanamix/actions/runs/52889860167) | [52891870221](https://github.com/Paxton-PKJ/yanamix/actions/runs/52891870221) | bdac38a043ad / 0b1439368d13 | 播放 |
| #32 | [52886630099](https://github.com/Paxton-PKJ/yanamix/actions/runs/52886630099) | [52888312187](https://github.com/Paxton-PKJ/yanamix/actions/runs/52888312187) | de07166f6818 / f6087b6c5581 | 图标 |
| #37 | [52886628623](https://github.com/Paxton-PKJ/yanamix/actions/runs/52886628623) | [52888184593](https://github.com/Paxton-PKJ/yanamix/actions/runs/52888184593) | 同树 c199d0d91a91 | 图标、日志 |
| #38 | [52798049609](https://github.com/Paxton-PKJ/yanamix/actions/runs/52798049609) | [52886390140](https://github.com/Paxton-PKJ/yanamix/actions/runs/52886390140) | 同树 7ac4ec2b79a8 | 图标 |
| #47 | [52786132048](https://github.com/Paxton-PKJ/yanamix/actions/runs/52786132048) | [52886200149](https://github.com/Paxton-PKJ/yanamix/actions/runs/52886200149) | 9b3c76648179 / 2d8147b412b2 | 图标 |
| #35 | [52782575580](https://github.com/Paxton-PKJ/yanamix/actions/runs/52782575580) | [52784217801](https://github.com/Paxton-PKJ/yanamix/actions/runs/52784217801) | 同树 9b3c76648179 | 图标 |
| #18 | [52770630748](https://github.com/Paxton-PKJ/yanamix/actions/runs/52770630748) | [52772666762](https://github.com/Paxton-PKJ/yanamix/actions/runs/52772666762) | ff3a957731d4 / 35debedecf51 | 刷新 |
| #49 | [52737868946](https://github.com/Paxton-PKJ/yanamix/actions/runs/52737868946) | [52759890132](https://github.com/Paxton-PKJ/yanamix/actions/runs/52759890132) | 8abbc777e67d / c2d06df37c61 | 图标，PR 无此身份 |
| #19 | [52740633741](https://github.com/Paxton-PKJ/yanamix/actions/runs/52740633741) | [52759843489](https://github.com/Paxton-PKJ/yanamix/actions/runs/52759843489) | 08994647092f / 1c12826607e7 | 启动 |
| #27 | [52689145226](https://github.com/Paxton-PKJ/yanamix/actions/runs/52689145226) | [52705190690](https://github.com/Paxton-PKJ/yanamix/actions/runs/52705190690) | 175f2b82c606 / 7068f52b07bd | 存储 |

各项均为 `desktopTest` 的 `[desktop]` 用例，类名相对 `me.paxton.yanamix`。

| 项目 | 类与方法 | 观察 |
|---|---|---|
| 图标 | `data.icon.RealIconPackRepositoryTest.cacheIconsFailureCancelsSiblingsAndRollsBackOnlyNewlyStagedFiles` | 7 次在检查兄弟下载是否已取消时失败。测试等待批次返回后直接读取回调设置的布尔值，需进一步核实回调和业务取消的完成顺序 |
| 播放 | `videoplayer.backend.mediamp.MediampEventSinkDeadlockTest.commandsAndReleaseCompleteWhileCollectorStallsBeyond32Events` | ConcurrentModificationException |
| 日志 | `platform.api.logging.PersistentLogStorageTest.clearKeepsFilesOnDisk` | 日志文件写入失败 |
| 刷新 | `data.media.CachingMediaRepositoryTest.staleConsumersShareOneBackgroundRefreshPerCacheKey` | 期望 2 次，实际 3 次 |
| 启动 | `appshell.diagnostics.LibraryNavigationStartupTest.readyFullAppDrawGateHoldsQueuedInputUntilRelease` | NoSuchElementException |
| 存储 | `data.DataModuleTest.productionStorageWritesLeaveTheCallerThread` | SQLite 报告事务嵌套错误 |

4 组同树对照中，对应 PR 的失败身份均曾通过。其余 7 组包含其他变化。后续 [5db96c1a 的 dev 运行](https://github.com/Paxton-PKJ/yanamix/actions/runs/52896367461) 为 `GRADLE_EXIT=0`，6 个身份均在 XML 中实际执行并通过。不能据此判定根因或豁免测试。本次不改业务或断言，不自动重试。原始产物由 GitHub 保管，存在到期限制，未复制到 Git。

## 离线检查与后续验收

- Windows Python 3.11.9 与 Ubuntu 24.04 WSL Python 3.12.3 各执行 `python -m unittest discover -s tools/ci` 110 项、`python tools/tests/test_agent_docs.py` 42 项和 `python tools/ci/check_ui_i18n.py` 372 个 Kotlin 文件及资源目录，均通过。Windows 默认 Python 3.12.0 修改前在两项 ZIP 内 PE 头测试失败，同一基线用 3.11.9 执行 106 项通过，未修改打包代码。
- Windows `actionlint` 1.7.12 通过。`python tools/tests/verify_workflow_smoke.py` 使用 PyYAML 6.0.2 和 PowerShell 7，核工作流接线和 23 组结果判定。相同检出模拟草稿创建、转正式、推送、手动运行，依次为 draft、full、full、full。模拟不能证明 GitHub 的调度及取消行为。
- 后续从采用本配置的新 PR 中选 3 个不同样本，优先多轮更新或草稿转正式、共享或跨端改动、单端或白名单文档各一。使用自然运行，不为补样本创建 PR、触发重跑或重复执行矩阵。记录未覆盖情形。
- 逐份保留 PR 与运行链接、事件、base/head/实际树、工作流版本、attempt、预期与实际目标、等待和作业时间、测试身份及合并后结果。先确认无漏测、误放行、混用和不明跳过，再比较每 PR 完整次数和运行器分钟（按已启动作业的运行秒数求和，含取消前时间）。三例仅作试点，未实测的节省和平台风险不作承诺。

## 2026-12-31 首批新 PR 的线上基线与本地回放

从 #61–#68 抽取 SQLDelight 迁移、共享功能逻辑、缓存批处理各一项。查询时均为正式 PR，未合并，各有一次 `pull_request` 运行，attempt 均为 1。三个合并提交的第一父均为 `5db96c1a8604973bd856d522d165ccd748964016`，第二父均为对应 head，报告 SHA 和树与 Git 一致。线上入口、共享验证、分类器的 Git blob 分别为 `7fe88dabf112`、`b5f345b32b20`、`6d166506a4f9`，均为优化前版本。

| 样本 | 线上运行 | head / 检出合并提交 / 树 | 首作业等待 / 总耗时 / 累计作业秒 | 桌面通过 / 跳过 / 失败 | 线上及本地判定 |
|---|---|---|---|---|---|
| [#63](https://github.com/Paxton-PKJ/yanamix/pull/63) | [52906315994](https://github.com/Paxton-PKJ/yanamix/actions/runs/52906315994) | `1d084c39702c` / `a8ed35da33ef` / `9fb082978327` | 2 / 527 / 844 | 3650 / 17 / 0 | 通过 |
| [#64](https://github.com/Paxton-PKJ/yanamix/pull/64) | [52906391390](https://github.com/Paxton-PKJ/yanamix/actions/runs/52906391390) | `38098221877f` / `6d675213b978` / `e0853e6b354a` | 2 / 625 / 1007 | 3650 / 17 / 1 | 失败 |
| [#68](https://github.com/Paxton-PKJ/yanamix/pull/68) | [52907851278](https://github.com/Paxton-PKJ/yanamix/actions/runs/52907851278) | `6270e9811c2e` / `ce3ef1958d2b` / `a51f83b71ce8` | 3 / 615 / 976 | 3653 / 17 / 1 | 失败 |

首作业等待按运行创建到首个作业开始计算，总耗时截至运行最后更新。六个作业按预检、桌面、Android、报告比较、共享汇总、最终检查顺序耗时分别为 #63 的 44/441/327/27/2/3 秒、#64 的 54/534/393/20/3/3 秒、#68 的 56/515/373/27/3/2 秒。累计 2,827 作业秒。三例 Android 各 72 项通过，双端均完成与 [dev 基线](https://github.com/Paxton-PKJ/yanamix/actions/runs/52896367461) 的精确比较，无新增跳过。

- #64 的 `:shared:data:desktopTest` 失败。原始 XML 指向 `RealIconPackRepositoryTest.cacheIconsFailureCancelsSiblingsAndRollsBackOnlyNewlyStagedFiles[desktop]` 第 791 行，兄弟请求取消断言与此前 7 次失败相同。
- #68 的 `:app:desktop:test` 失败。原始 XML 指向 `GcCandidateCaptureTest.realBaselineExplicitCollectionIsFullAndConcurrentCandidateRetainsTheRequest` 第 131 行，两个 JFR 与 QPC 偏移区间无交集。两次失败均为 `GRADLE_EXIT=1`，各有一个失败身份。未证明失败由对应 PR 引入。
- 按运行核对两端报告、比较产物和桌面原始证据的 SHA-256，原件由 GitHub 保存，受保留期限制。新版分类器对三份真实 Git 差异均返回 `full`、预测双端。模拟同一提交转为草稿和恢复正式时依次返回 `draft`、`full`。将线上实际结果输入本地两层 PowerShell 判定，依次通过、失败、失败。

这些样本证明了本地判定与现有运行的一致性。没有触发重跑、改动 PR 或发布工作流。新版的真实事件调度、取消过期运行、草稿转正式、Ubuntu 辅助作业、单端与文档范围、合并后结果和实际节省仍待验证。

## 2026-12-31 GitHub 托管运行对照

**结论**　默认完整回归未观察到稳定提速。三组中两组更慢，一组更快，累计作业时间由 2,507 秒变为 2,686 秒，增加 179 秒（7.1%）。同一 PR 内两端的任务状态、测试身份、执行次数和结果完全一致。辅助作业切换到 Ubuntu 的单次试验值得继续观察，默认配置保持不变。

### 对照条件

- 维护者授权将优化推到独立分支，并使用上述三个 PR 做真实运行对照。北京时间 13:42–13:54，在[实验分支](https://github.com/Paxton-PKJ/yanamix/tree/ci/verify-ab-20261231)上用 `workflow_dispatch` 触发 `verify.yml`。每个快照只运行一次，均为 attempt 1。该分支依次存放不同 PR 的对照快照，不应合入开发分支。原 PR 与 `dev` 都未修改。
- 旧版使用上表的 PR 合并树，新版在相同树上只覆盖[优化提交 6bc88f1d](https://github.com/Paxton-PKJ/yanamix/commit/6bc88f1d48578bcdc5dd15589861ce340545cbbb)相对 `5db96c1a` 的 8 个工作流、工具、测试与文档文件。每组可用 `git diff --name-only <旧提交> <新提交>` 核对。#63 和 #68 先旧后新，#64 先新后旧。组内相隔 7 秒触发，作业并行，分配的虚拟机不同。
- 两版均走完整验证。双端回归均使用 `windows-2025` 镜像版本 `20261213.340.1`，均完成与 [dev@5db96c1a](https://github.com/Paxton-PKJ/yanamix/actions/runs/52896367461) 的精确基线比较。手动事件没有执行仅在 PR 或 dev 推送启用的提交对象检查，也没有模拟草稿。上节原始 PR 事件的耗时不计入本表。

### 真实运行时间

单位为秒，箭头左侧为旧版、右侧为新版。总耗时从运行创建算到最终更新，作业累计按各作业开始至完成的秒数相加。Gradle 列仅累计两端的完整回归步骤。辅助作业包括预检、报告比较、共享汇总和外层检查。首作业等待从运行创建算到第一个作业启动。并行累计时间不能直接换算成用户等待或账单。

| 样本 | 旧版运行及提交 | 新版运行及提交 | 总耗时 | 作业累计 | Gradle 步骤 | 辅助作业 | 首作业等待 |
|---|---|---|---:|---:|---:|---:|---:|
| #63 | [52910451796](https://github.com/Paxton-PKJ/yanamix/actions/runs/52910451796) · `3ec834fe` | [52910465124](https://github.com/Paxton-PKJ/yanamix/actions/runs/52910465124) · `b3c2baa1` | 504 → 618 | 871 → 981 | 666 → 754 | 79 → 85 | 6 → 4 |
| #64 | [52910493088](https://github.com/Paxton-PKJ/yanamix/actions/runs/52910493088) · `3c9f45eb` | [52910478807](https://github.com/Paxton-PKJ/yanamix/actions/runs/52910478807) · `9abd97a4` | 629 → 502 | 984 → 774 | 758 → 582 | 81 → 81 | 4 → 4 |
| #68 | [52910506666](https://github.com/Paxton-PKJ/yanamix/actions/runs/52910506666) · `62bcbe6e` | [52910520793](https://github.com/Paxton-PKJ/yanamix/actions/runs/52910520793) · `2f209ecf` | 438 → 585 | 652 → 931 | 490 → 722 | 68 → 79 | 4 → 3 |

三组总耗时相加为 1,571 → 1,705 秒（+8.5%）。累计作业增加的 179 秒中，144 秒来自任务清单不变的 Gradle 步骤，17 秒来自辅助作业，余下 18 秒来自两端作业的其他步骤。样本不足以区分运行器差异、缓存与工作流本身的因果影响。

### #63 单独试验 Ubuntu 辅助作业

[运行 52910738172](https://github.com/Paxton-PKJ/yanamix/actions/runs/52910738172) 对应 [08dc6e8a](https://github.com/Paxton-PKJ/yanamix/commit/08dc6e8af5c1c3bd895f7e90cb06a231950d0928)。与 #63 新版 `b3c2baa1` 相比，仅实验入口一行改为手动事件启用 `ubuntu_helpers`。未设置仓库变量。三个切换作业由 82 秒降到 44 秒，其中预检 54 → 25，报告比较 22 → 15，共享汇总 6 → 4。外层检查始终在 Windows，均为 3 秒。

总耗时 618 → 433 秒，累计作业 981 → 776 秒。期间仍在 Windows 的两个 Gradle 步骤也由 754 → 610 秒，因此不能把整个差值归给 Ubuntu。此项不计入上表。

### 覆盖与留证

7 次运行全部成功。双端日志各有一个 `GRADLE_EXIT=0`，桌面和 Android 分别记录 1,102 和 846 个 Gradle 任务。按模块、任务、完整类名、方法名和结果重算 JUnit XML，与各自的摘要逐项相符。三组新旧及 #63 Ubuntu 对照均无新增、移除、结果变化或执行次数差异。

| 样本 | 桌面通过 / 跳过 / 失败 | Android 通过 / 跳过 / 失败 | 每次 XML 文件数 |
|---|---|---|---:|
| #63，含 Ubuntu 试验 | 3650 / 17 / 0 | 72 / 0 / 0 | 481 |
| #64 | 3651 / 17 / 0 | 72 / 0 / 0 | 481 |
| #68 | 3654 / 17 / 0 | 72 / 0 / 0 | 482 |

上节 #64 的兄弟请求取消断言与 #68 的 JFR/QPC 断言在本次所有运行中均执行并通过。未修改断言，也未证明先前失败已经解决。草稿与转正式事件、取消过期版本、实际 PR 编号选择 Ubuntu、合并后的行为仍未在线验收。

核对每次运行的提交、检出树和 5 份产物的 GitHub SHA-256。35 份 ZIP、作业及摘要共涵盖 3,369 份 XML。本机保留在工作树内忽略目录 `docs/.private-archives/ci/8c72ca9c-b5fa-482b-a762-028f0f23774c/20261231/<run_id>/`，其中 `artifact-identities.json` 列出产物编号和校验值，`jobs.json` 与 `metrics.json` 保留分步时间和复核结果。原件不随克隆交付，GitHub 上的可用性受保留期限限制。

## 2026-12-31 Android 在 Windows 和 Ubuntu 上的同提交对照

**建议保留当前默认运行器。** Ubuntu 能完成本次 Android 验证，三组的任务、测试和 APK 内容比对结果一致，但现有缓存条件下未显示出稳定的耗时收益。本轮只验证独立实验分支，不变更项目的日常 Gradle 约定。

### 试验范围与首轮反证

维护者同意继续验证 Android 在 Ubuntu 上的表现。仅在 `ci/verify-ab-20261231` 的手动事件启用[实验矩阵](https://github.com/Paxton-PKJ/yanamix/blob/daf985b70b8c8ab7cceac3e2c8a0c902ff949438/.github/workflows/_verify.yml)。每份 PR 的业务与测试输入保持前表合并树的版本，同次运行并行执行 Windows 桌面、Ubuntu Android 和 Windows Android 对照。两端 Android 都使用 Corretto 21、Android SDK 37.0、同版 wrapper 和相同 Gradle 任务参数。对照产物单独命名，双端比较只读取 Windows 桌面和 Ubuntu Android 报告。没有发布或上传 APK。

[首次 #63 运行 52912940997](https://github.com/Paxton-PKJ/yanamix/actions/runs/52912940997) 的两端 Android Gradle 均退出 0，各 846 个任务和 72 个用例的原始结果一致。Windows 对照实际写入 `ci-reports/android/`，上传却读取 `ci-reports/android-windows/`，导致缺少摘要，最终检查如实失败。保留该次原始证据，未补造摘要。[修订 daf985b7](https://github.com/Paxton-PKJ/yanamix/commit/daf985b70b8c8ab7cceac3e2c8a0c902ff949438) 统一读写路径并增加检查，另加 DEX 逐类核对。修订前未执行同等探测，因而不并入下表。

### 修订后实测

以下各列均为 Windows → Ubuntu，单位为秒。作业总时间从作业开始到结束，包含环境、Gradle、实验专用摘要生成、报告和上传。Gradle 列只计 `Run full Gradle regression` 步骤。三次运行均为首次尝试，双端回归与最终检查均成功。

| 样本及运行 | 实验提交 | 环境准备 | Gradle | 摘要生成 | Android 作业总时间 | 桌面作业 |
|---|---|---:|---:|---:|---:|---:|
| [#63 · 52914591722](https://github.com/Paxton-PKJ/yanamix/actions/runs/52914591722) | `daf985b7` | 30 → 10 | 379 → 403 | 68 → 50 | 505 → 479 | 523 |
| [#64 · 52915967532](https://github.com/Paxton-PKJ/yanamix/actions/runs/52915967532) | `f9072355` | 30 → 11 | 297 → 441 | 45 → 50 | 399 → 519 | 541 |
| [#68 · 52916050344](https://github.com/Paxton-PKJ/yanamix/actions/runs/52916050344) | `ef990157` | 35 → 10 | 370 → 418 | 67 → 50 | 502 → 494 | 501 |
| 合计 | | 95 → 31 | 1046 → 1262 | 180 → 150 | 1406 → 1492 | 1565 |

- Ubuntu 的 Android 作业累计多 86 秒（+6.1%），Gradle 三组均更慢，累计多 216 秒（+20.7%）。实验专用摘要生成也有成本，不能把作业总时间直接外推到常规 CI。
- Windows 三次均从已有 Gradle 用户目录恢复依赖，Ubuntu 三次均显示 `Gradle User Home cache not found`。手动验证保持缓存只读，两端均强制重新执行任务并禁用构建结果缓存。此结果反映当前仓库实际条件，无法单独归因于操作系统。后续比较需控制依赖缓存冷热状态。
- #63 和 #64 的桌面回归均晚于两个 Android 作业完成。#68 的 Windows Android 作业只比桌面晚 2 秒结束。按本轮完成顺序，替换 Android 运行器对等待全部回归结束的影响有限。未实测移除对照作业后的完整流水线用时。

### 结果与可复查范围

- 每组 Android 两端 846 个 Gradle 任务和状态相同，8 份 XML 中 72 个测试身份、次数及结果相同，无失败或跳过。Gradle 退出码、日志、XML 和报告一致。43 个模块的配置模型中有 42 处依赖差异，逐项核对均为桌面配置按宿主选择的 Compose 库，Android 配置及直接依赖未见差异。
- 两端手机与 TV 的规范化合并清单均匹配。手机 APK 各含 421 个文件，TV 各含 422 个文件，每个 APK 的 8 个原生库均按路径及 SHA-256 匹配。在 21 个 DEX 中，仅 `classes2.dex` 至 `classes8.dex` 的文件编号发生循环移位。Windows 中的 2–7 依次对应 Ubuntu 的 3–8，8 对应 2，按此映射全部文件内容摘要一致。
- [逐类核对工具](https://github.com/Paxton-PKJ/yanamix/blob/daf985b70b8c8ab7cceac3e2c8a0c902ff949438/tools/ci/AndroidDexProbe.java)使用各端 SDK 自带的 baksmali。每个 APK 中 #63 和 #68 各有 46,497 个类，#64 有 46,501 个类。每对有 3,010 个类的 DEX 编号不同，没有类增删，保留和剔除调试信息后按类比较均无内容摘要差异。没有证明 APK 整包逐字节相同，也未验证真机、发行签名或安装升级。
- 四次运行的 27 份 ZIP 均按 GitHub SHA-256 核对。本机原始数据和逐作业时间存于工作树中忽略目录 `docs/.private-archives/ci/8c72ca9c-b5fa-482b-a762-028f0f23774c/20261231-android/<run_id>/`。修订后的各次还保留 `android-comparison.json`、`dex-summary.json` 和 `cache-conditions.json`。这些文件不随克隆交付。实验分支只作证据，不合入开发分支。

## 2026-12-31 Android 同缓存条件对照

**建议继续保留现有默认平台，优先保证依赖缓存可用。** 有缓存时两端都明显更快。Ubuntu 的三组合计用时较短，但 #63 和 #68 在两种条件下都是 Windows 更快。此前 Windows 命中缓存而 Ubuntu 未命中的结果只适用于当时的流水线，不能用来推断同缓存下 Ubuntu 一定更慢。

### 试验设计

北京时间 16:15–16:40，按维护者要求在[实验分支专项入口](https://github.com/Paxton-PKJ/yanamix/blob/7cb0ccef801a884402a619ba134d06ca7a000633/.github/workflows/diagnostics.yml)手动调度 3 次，每份业务树的 Windows 与 Ubuntu 并行。沿用 #63、#64、#68 的固定合并树，每组两端使用相同 SHA，三组使用相同[测量脚本](https://github.com/Paxton-PKJ/yanamix/blob/7cb0ccef801a884402a619ba134d06ca7a000633/tools/ci/android_cache_trial.py)。不运行桌面回归，不变更正式验证与缓存。只在独立分支的专项事件启用该入口。

1. 两端都跳过 `setup-gradle` 的共享缓存读写。每台运行器创建空的 `GRADLE_USER_HOME`，首次在独立干净工作树在线构建，计入 wrapper 与依赖下载。
2. 同一台运行器保留本轮 Gradle 用户目录，换用同一 SHA 的另一份干净工作树，加 `--offline` 重建。两轮均用 `--no-daemon -Pkotlin.compiler.execution.strategy=in-process --no-configuration-cache --rerun-tasks --no-build-cache --continue`，隔离常驻编译器、项目输出与任务结果缓存。
3. 6 台运行器均从 0 个依赖文件、0 个 wrapper 启动库开始。冷构建后均有 1,594 个依赖文件和 1 个 Gradle 9.3.1 启动库。热构建前后清单与冷构建结束时完全相同。Windows 与 Ubuntu 之间有 1,593 个依赖文件的相对路径和大小一致，剩下的一个是各平台对应的 `aapt2-9.1.1-14792394`。热构建没有重新下载 wrapper。
4. 两端使用 Corretto 21、Android SDK 37.0，Windows 与 Ubuntu 镜像分别为 `20261213.340.1` 和 `20261214.36.1`。从启动 wrapper 到进程退出以单调时钟计秒，不含作业排队、工作树准备、SDK 安装、检查及上传。表内先按原始纳秒汇总再四舍五入。

### 对照结果（秒）

| 样本与 GitHub 运行 | 提交 | 冷 Windows | 冷 Ubuntu | 热 Windows | 热 Ubuntu |
|---|---|---:|---:|---:|---:|
| [#63 · 52930786844](https://github.com/Paxton-PKJ/yanamix/actions/runs/52930786844) | `388d702a` | 319.7 | 393.6 | 174.1 | 187.9 |
| [#64 · 52930928676](https://github.com/Paxton-PKJ/yanamix/actions/runs/52930928676) | `4aa6583e` | 564.6 | 338.1 | 268.3 | 163.2 |
| [#68 · 52929658427](https://github.com/Paxton-PKJ/yanamix/actions/runs/52929658427) | `7cb0ccef` | 342.0 | 407.4 | 192.8 | 200.7 |
| 合计 | | 1226.3 | 1139.1 | 635.3 | 551.7 |
| 中位数 | | 342.0 | 393.6 | 192.8 | 187.9 |

- 冷缓存下 Ubuntu 合计少用 87.2 秒（7.1%），热缓存下少用 83.6 秒（13.2%）。#64 单组 Ubuntu 分别快 226.5 秒和 105.2 秒，超过合计优势。#63、#68 的热构建则分别由 Windows 快 13.8 秒和 7.8 秒。保留 #64 的观测值，尚无证据将它归因于某个代码改动或系统特性。
- 同平台从在线冷构建改为本机离线热构建，Windows 合计缩短 48.2%，Ubuntu 缩短 51.6%。这包含依赖下载、Gradle 用户目录内的工具与转换缓存、离线模式和先冷后热的顺序影响。每个样本每平台只有一次配对，无法单独隔离网络或托管机器差异。未测常规 Actions 跨作业远程缓存恢复成本，不将上述百分比当作上线收益。
- 12 次构建均为 `GRADLE_EXIT=0`。每次 846 条任务状态一致，451 个可执行任务全部执行，无 `FROM-CACHE`。每次 8 份 XML 的 72 项主机测试均通过，无跳过。43 个模块的配置模型按宿主归一化 Compose 桌面依赖后无其他差异。
- 手机和 TV 的合并清单、原生库及 APK 内文件摘要集合均一致。同平台冷、热两轮逐路径一致，跨平台仍只有前述 7 个 DEX 编号循环移位。未验证真机、安装升级和发行签名。
- 6 个产物 ZIP 已按 GitHub SHA-256 核验，共 96 份 XML。本机原始证据保留在忽略目录 `docs/.private-archives/ci/8c72ca9c-b5fa-482b-a762-028f0f23774c/20261231-cache/<run_id>/`。其中 `artifacts.json` 保存编号和摘要，`jobs.json` 保存作业时间，`metrics.json` 保存测量与对照结果。各 ZIP 的 `cold/`、`warm/` 中有依赖清单、命令、检出身份、日志、原始测试与产物摘要。原件不随克隆交付，不含 APK 或依赖缓存本体。

## 2026-12-31 保留 Windows，减少缓存重复保存和过期作业

维护者决定暂缓 Python、文档及报告迁移。此前的 Ubuntu 辅助作业试验仅保留历史结论。[本轮实现](https://github.com/Paxton-PKJ/yanamix/commit/16409e72bbf3095335f378191f38908c439c144f)移除按 PR 切换辅助作业的入口。验证所有作业继续使用 Windows 2025，既有发布流程不变。同一 PR 再次触发打包时取消原打包运行，手动请求互不影响。取消后不再启动报告比较，回归失败仍须比较和留证。保留草稿预检、正式代码双端回归与每次 dev 推送验证。

### 缓存依据与实施

北京时间 17:04，[仓库缓存清单](https://api.github.com/repos/Paxton-PKJ/yanamix/actions/caches?per_page=100)有 93 条、11,062,759,891 字节，其中 33 条 Gradle 转换缓存占 9,472,974,122 字节（85.6%）。按键类型汇总，不能假设各条内容完全重复。本次没有删除缓存，也没有更改缓存配额。

[缓存工具](../../../tools/ci/gradle_cache.py)使用检出树中构建输入的模式、对象 ID 和路径确定键后缀，保留系统、作业与矩阵维度。固定 Gradle Action v5.0.2，依据其[生成键](https://github.com/gradle/actions/blob/0723195856401067f7a2779048b490ace7a47d7c/sources/src/caching/cache-key.ts)和[完整命中不重复保存](https://github.com/gradle/actions/blob/0723195856401067f7a2779048b490ace7a47d7c/sources/src/caching/gradle-user-home-cache.ts#L95-L125)的行为。维护和回退方式见 [CI 说明](../../../tools/ci/README.md)。

对 `git rev-list --first-parent d8cd7c44..5db96c1a` 的每个提交读取 `git ls-tree -r -z`，调用 `execution_key`。在单一平台、工作流、作业和矩阵目标下，45 个提交对应 9 组构建输入。此项只说明历史键的种类，不能换算成实际命中率、节省空间或运行时间。

### 验证与局限

- Windows Python 3.11.9 上 112 项 CI 工具测试、42 项文档工具测试、国际化检查通过。5 组离线工作流测试及 actionlint 通过，覆盖构建输入与普通业务修改的区分、重命名、运行器、只读策略和取消条件。
- [独立分支手动运行 52936117869](https://github.com/Paxton-PKJ/yanamix/actions/runs/52936117869) 的 6 个 Windows 作业均成功，耗时 545 秒。核对 5 份产物及 481 份 XML。桌面 3,648 项通过、17 项跳过，Android 72 项通过。两端退出码均为 0，与 [dev 基线](https://github.com/Paxton-PKJ/yanamix/actions/runs/52896367461) 的用例身份和结果一致。
- [Android](https://github.com/Paxton-PKJ/yanamix/actions/runs/52936117869/job/163891141354) 和[桌面](https://github.com/Paxton-PKJ/yanamix/actions/runs/52936117869/job/163891141393)实际请求键均使用 `inputs-5cd21778f1fa…` 后缀，矩阵前缀不同。两端按原前缀恢复 `dev@5db96c1a` 的依赖、转换缓存与 wrapper。手动运行只读，尚未证明 dev 首次写入后的完整键命中和重复保存抑制，也没有制造连续 PR 测试取消。
- 工作树内忽略目录 `docs/.private-archives/ci/8c72ca9c-b5fa-482b-a762-028f0f23774c/20261231-input-key/` 的 `cache-summary.json` 保存缓存清单与历史回放，运行编号子目录保存产物、作业、摘要和缓存日志摘录。原件不随克隆交付。
