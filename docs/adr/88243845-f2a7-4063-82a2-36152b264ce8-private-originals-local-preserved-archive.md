# 私有原件保全到 docs 本地 Git 忽略归档

<!-- agent-docs {"kind":"decision","status":"accepted","id":"88243845-f2a7-4063-82a2-36152b264ce8","scope":["documentation/private-preservation","documentation/evidence-consolidation"],"sources":["docs/development/agents.md","docs/history/archive.md","docs/adr/8c9492b6-2bb7-4111-8477-0e129639b374-documentation-directory-consolidation.md"],"archived_sources":["docs/work/8e4a6fcc-0fd0-4083-8f4e-a9bedc1eb70a-external-materials-consolidation/private-preservation-addendum.md","docs/work/8e4a6fcc-0fd0-4083-8f4e-a9bedc1eb70a-external-materials-consolidation/external-roots-closure-plan.md","docs/work/8e4a6fcc-0fd0-4083-8f4e-a9bedc1eb70a-external-materials-consolidation/evidence/external-root-closure/README.md"]} -->

## 接受依据与问题

本分支 `feature/mediamp-0.5.1-upgrade` 在收敛外部目录时，剩余 54 份**真正私有原件**（账号访问令牌、真实 SQLite 缓存库及 `-wal`/`-shm`、未脱敏应用日志与运行 stdout、用户设置）留在外部，处置待定；终局目标是三个外部根（`<旧证据根>`、`<旧备份根>`、`<旧文档备份根>`）最终都不存在。此前本分支一度引入「私有原件只能永久外存」的表述，把外部私有恢复区当作保留原三根的理由。

用户在本分支剩余私有原件混有**更早用户数据副本**的情形下再次要求继续处理。这既不构成「销毁唯一私有资料/数据库/凭据」的授权，也不能靠改名、第四个机外文档根或永久保留外部例外冒充完成。需要一条既能让外部根消失、又不丢失唯一原字节的存储路线。

## 决定

1. 私有原件**可保全到工作树内 Git 忽略的本地归档**（本分支落点 `docs/.private-archives/mediamp-0.5.1-private-originals.zip`，根级 `.gitignore` 锚定 `/docs/.private-archives/`）。归档以无损压缩保存**全部原字节**，逐成员与整档 SHA 可独立复核；成员名等于原 `src`（还原即 `src_root + '/' + member`）。
2. 该归档是**本机受控本地恢复副本**：**不入 Git 可交付资料**、**不随 clone 传播、clone 后不可得**、**不作正常开发或历史查询的必要入口**，不使用 `git add -f`。
3. 公开侧只登记**相对来源路径、大小、SHA、归档身份**与「本地不可 clone」事实；**不复制凭据/数据库/日志内容**，不输出秘密值。
4. 删除外部原件前必须**独立重开归档逐成员核 SHA/集合/字节**并与**仍在的源**比对，且复核源未并发变化；删除只针对已验证的**单个**原文件与**空目录**，不做根的递归盲删。
5. 原「仅留外部私有恢复区」表述由本决定取代：外部私有恢复区**仍是允许的一种**，但**不再是唯一**，也不作为保留外部根的理由。工作树外「编辑前先备份并核逐文件哈希」的既有备份规则不变。

## 与既有决定的关系

[文档目录集中归档](8c9492b6-2bb7-4111-8477-0e129639b374-documentation-directory-consolidation.md)（`8c9492b6…`）关于目录治理、历史非执行入口、公开/受控来源分层的条款继续有效；本决定**只**修订其关于私有原件「受控外部保全」的**存储位置**含义，使该保全也可落在工作树内 Git 忽略本地归档。原决定原文、其修订与本决定的替代关系均保留，不宣布整份决定失效，也不改动其阶段三其余条款。

## 取舍与影响

- 不选「仅销毁私有原件」：会丢失唯一私人资料/数据库/凭据，超出用户授权。
- 不选「永久保留外部私有根」：不满足三根最终不存在的目标，且把易失的机外目录当作必需恢复点。
- 不选「明文入 Git」：凭据/真实 DB/未脱敏日志进入可交付与可 clone 范围，违反既有隐私边界。
- 采用本地方案：外部源可删、三根可收敛，同时原字节在本机可恢复；代价是恢复依赖本机该归档，换机必须另行取证，且**不证明数据库副本事务一致性、不替代恢复运行测试**。

## 验证与后续

首次落实证据（2026-10-12）：54 成员、未压缩 676,305,691 字节、整档 SHA256 `406ee0ef86ac09c2289e223c14d3845d4d86f042799042865aaac0f814201aa0`；`build_private_archive.py` 与 `verify_private_archive.py` 两轮独立重开比对 0 不符；逐文件核后删除外部源与空目录，`<旧证据根>` 与 `<旧备份根>` 均已不存在，`<旧文档备份根>` 未动（属合并后范围）。`per-file-disposition.json` 相应处置更新为 `private-local-preserved`，原 `pending-private.json` 逐字节保留、另有现行清单 `private-local-preserved.json`。逐文件路由复验 `verify_route.py` 2,878 条目 0 错误。

后续（阶段二/阶段三）：本地合并 dev 后将本机私有归档按同法逐成员/整档核同保全到 dev 的同一 docs 本地忽略位置；受控治理原件在 `docs/history` 公共封存与 docs 本地忽略私有保全之间按本决定审定归属，不恢复 `.trellis` 工作目录或执行旧流程；最终验收仍为三个绝对根均不存在且公开记录可移交、私有原件本机可恢复。
