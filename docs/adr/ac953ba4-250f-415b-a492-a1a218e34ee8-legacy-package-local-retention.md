# 第二批已完成实验证据、历史应用包保全与未决顿挫资料暂缓

<!-- agent-docs {"kind":"decision","status":"accepted","id":"ac953ba4-250f-415b-a492-a1a218e34ee8","scope":["development/evidence-retention","danmaku/diagnostics"],"sources":["docs/development/agents.md","docs/adr/002bd1bc-1cde-4e1e-9c25-3b2c4b29b091-agent-material-boundary-and-direct-gradle-validation.md","docs/history/archive.md"],"archived_sources":["docs/work/ac0959e5-3282-4d8d-a293-6a5c689957b9-danmaku-evidence-second-review/review-manifest.json","docs/work/ac0959e5-3282-4d8d-a293-6a5c689957b9-danmaku-evidence-second-review/package-inventory.json","docs/work/8e4a6fcc-0fd0-4083-8f4e-a9bedc1eb70a-external-materials-consolidation/evidence/external-root-closure/README.md"]} -->

## 接受依据与范围

2026-10-18 用户要求：

> 继续审清，强调和本分支剩余未处理顿挫有关的内容暂缓清理，同时两个大包也要审清处理
> 处理历史待你查清后再授权

据此，首轮继续审查 865 个候选，涉及剩余顿挫及其复现/测量依赖的内容暂缓。两个经审查与当前未决问题无直接输入依赖的历史应用包，可在保全全部原字节、核验原始来源与恢复条件后转入本机忽略存储。当时没有销毁唯一原件、改写历史、提交或推送的授权；下节另记用户对 528 项及提交的后续明确接受。

首次接受的迁移范围是以下两个包，位于 `docs/work/8e4a6fcc-0fd0-4083-8f4e-a9bedc1eb70a-external-materials-consolidation/evidence/external-root-closure/archives/`：

| 文件 | 来源 Git blob | 原字节 | 原 ZIP SHA-256 |
|---|---|---:|---|
| `external-stage-packages.zip` | `780683dc4b5e28c40f527d7f51dfbd1d97abffd2` | 1,208,770,258 | `c82c01e58e8f3349a54cd465f108ce32665bb5d39306821bf8a0d24e30b188ec` |
| `private-material3-public-packages.zip` | `b6e5b6c2eeaabd451694790fe7156acd6c0387b7` | 604,086,605 | `1067657a10f51ecb6cc0db804c5e518ccbd8acd0ddd59a6d87e41f2baa0ea0cb` |

## 审查事实与决定

两包是旧 jpackage app-image、runtime、JAR/DLL 等恢复资产，分别有 1341 和 673 个文件成员，ZIP 采用 STORED。2014 个成员的大小与 SHA 均与旧 `per-file-disposition.json` 的原来源和 archive_member_sha256 一致；没有重名、越界成员、符号链接或大小写不敏感冲突。源 ZIP 的整档 SHA 与原 README 所记身份一致。

第一个包保留 MediaMP lock-fix 等旧包备份，第二个包保留 textfield ABI 修复前后的两套 app-image。它们没有被当前产品代码、活跃采集/复现脚本直接读取。正式图集实现和模块装配不依赖 docs 运行资产；当前开放的是原生首用尖峰、GC 代价等运行问题。不能由包名推断可再生，也没有证明可重建这两个旧包的原字节。

因此采用**原 ZIP 不重压、不改成员，完整本机保全**：复制到 `docs/.private-archives/legacy-package-retention/ac0959e5-3282-4d8d-a293-6a5c689957b9/` 的同名文件，独立核整档和全部成员，完成空目录恢复核验后，才移除两个公开原路径。现有逐成员 SHA 文件、原来源清单和报告保留 Git；新增路由回执说明旧 archive 路径的后续位置，不改写历史校验结论。

本机目标不随新 clone 获得，不提供灾备或加密保证。移除提交后完整恢复需另取该本机 ZIP；原提交 `8902067666d60ef08e8ae902fd72d73595278bec` 在未重写的历史中仍保留旧 blob。此决定只改变两包的存储位置，不改变内容身份。

## 未决顿挫保护与候选边界

第二批 865 项中：

- 暂缓 301 项：帧节奏主调查、早期图集压力、缓冲复用和正式图集接入的相关详细采集与源码快照。
- 暂缓 35 项：观测开销校准输入，避免在未决原生/GC 问题中失去测量边界依据。
- 暂缓 1 项：`long-font-cache/evidence/source-tail-1.zip`，仍是图集压力 `setup.py` 的显式复现依赖。
- 其余 528 项是已完成阶段的源码快照及数值/像素载荷候选，**首次只完成审查，没有按候选身份直接移除**。后续接受和执行范围见下一节，原报告、反证、脚本和暂缓输入仍保持原位。

不得把实验状态 done 当作所有顿挫已解决，也不得根据已有更新样本就删除较早独有观察。关联不明确的新增项先暂缓；不以约 167 MiB 的早先激进情景倒推必须删除的数量。

## 对 528 项归档及提交的后续明确接受

审查交付后，用户询问下一步，主代理提出依次完成“528 项原字节归档及恢复核验、337 项保护及业务代码核对后提交第二批和两个大包记录、最后更新历史方案并等待单独授权”。用户随后明确要求：

> 按你给出的顺序进行

据此新增许可仅覆盖冻结 `review-manifest.json` 中两个 `candidate_closed_*` 分类：467 个数值/像素载荷及 61 个源码快照，共 528 文件、818,985,510 字节。按原 work UUID 分为九个本机忽略 ZIP，保持每文件原字节，包括内层历史源码 ZIP/GZ；独立核验和空目录恢复成功后，才可移除对应原路径。337 个 `defer_*` 项继续原位、原字节保留，不扩大到新增或未审查文件。

新路径及每个成员的身份见 [second-pass-archive.json（归档索引）](../history/archive.md#source-15473788be463892c3fa5831095428ecea57868a)。本机归档不随 clone，Git 保留报告、反证、必要代码/脚本、输入身份和恢复路由。61 个候选源码 ZIP 含历史或临时代码，只能原字节保全，不能声称都可由当前提交替代。恢复原文件不等于已经复算实验。

本次提交授权限归档、迁移说明、保护清单、配套规则和既有两个旧包的收口记录，不包含业务变更、合并或推送。历史方案只更新，不执行历史重写或对象回收。接受前六个拟编辑文件的真实版本已外部备份核同，并封存于本 work 的 `evidence/before-second-pass.zip`，保留原接受范围和审查阶段状态。

## 对既有规则的关系及验收

本决定对[协作协议](../development/agents.md)及[资料边界 ADR 第 1 条](002bd1bc-1cde-4e1e-9c25-3b2c4b29b091-agent-material-boundary-and-direct-gradle-validation.md)的“公开证据随 clone 移交”形成**限两包及后续明确接受的 528 项**的存储例外；旧保护规则、来源历史、私人资产边界、编辑前备份和直接测试规则继续有效。不将其他分支、其他 work 或未审查路径自动纳入例外。

首轮验收要求两 ZIP 与原 Git blob、旧整档 SHA 和全部 2014 来源成员身份核同，865 项均未动，由 package-relocation 和首轮 verification 保留其时点。后续验收要求九包的精确 528 成员集合、大小及 SHA 全同并完成恢复，337 项原位 SHA 全同，范围外代码和资料无额外变化；结果另记 second-pass 阶段回执。accepted 状态不替代执行证明。

本次不重写任何提交、不改共享 refs、不回收 reflog/objects。历史处理须在此次审查交付后另获用户授权；本机对象库不会因普通工作树移除而自动变小。
