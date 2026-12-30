# 实验证据留存与提交体积审查预算

<!-- agent-docs {"kind":"decision","status":"accepted","id":"7f86fd53-1a99-4e1c-87e4-e50a25272ad9","scope":["development/agent-contracts","development/evidence-retention"],"sources":["AGENTS.md","docs/development/agents.md","docs/development/quality.md","docs/adr/002bd1bc-1cde-4e1e-9c25-3b2c4b29b091-agent-material-boundary-and-direct-gradle-validation.md","docs/adr/39c997ef-e571-4ed2-9743-50eb4970bf47-completed-danmaku-evidence-retention.md","docs/adr/ac953ba4-250f-415b-a492-a1a218e34ee8-legacy-package-local-retention.md"]} -->

## 接受依据与问题

2026-10-19 用户因剩余顿挫尚未解决，要求暂止进一步清理，待解决后一并完成，并询问如何防止后续提交与证据留档再次膨胀。在收到“必要交付证据入 Git、批量原始资料本地保留、最小源码差异、提交前体积审查”的具体建议后，用户明确表示“同意你对agents.md的修改”。本决定据此修订当前规则，不以文档 accepted 状态自行扩大授权。

此前公开原始证据默认全部随 clone 移交，使批量采样、派生明细与逐轮完整源码 ZIP 长期累积到 Git。单个文件小也会累积成大提交；事后从当前树删除不能回收历史对象。因此调整后续采集和提交默认，不继续堆叠逐批例外。

## 决定

1. Git 保存理解和审查变更所需的结论、条件、版本、关键验证与反证、必要脚本、最小输入和必要原件；不得只挑最好样本或以汇总替代质量规范必需的 XML、精确 patch 等证据。
2. 批量原始日志、性能采样、逐帧数据、图像转储与派生明细默认在工作树内明确的 Git 忽略任务目录保留。Git 留批次级简明索引、必要定位与 SHA-256，分别说明理解、原字节恢复与复算的 clone 可用性。不重复生成全项目清单或多份 manifest，不把本机保留说成灾备或原观察可再生。
3. 源码用 commit、必要文件哈希与精确差异标识。未提交实验保留恢复实际测试版本必需的 patch 和独有源码；哈希不能恢复缺失源码，不为每轮保存完整源码树或 ZIP。构建产物、缓存、编辑恢复副本不常规入库；特殊产物需具体留存理由。
4. 调查中保留所需原始资料，提交前筛选交付内容，结束时审查留存与清理；完成、体积、时间不自动授权删除唯一资料。已有资料迁移仍需明确范围及原字节保全核验。
5. 接受建议的单文件 5 MiB、单批新增证据 20 MiB 作为工程审查预算，原因是本分支已出现证据与源码快照持续放大 Git 历史的实际问题。超过预算时先整理或记录路径、体积、必要性与例外范围，不静默删除或截断。按暂存目标 blob 的完整字节检查，整批包括新增与更新证据，同任务连续提交合并审查，不能拆提交规避。当前落实为 Agent 提交前义务，未安装自动 hook/CI。

## 与旧决定的关系及边界

本决定仅替代[资料边界与直接 Gradle 验证决定](002bd1bc-1cde-4e1e-9c25-3b2c4b29b091-agent-material-boundary-and-direct-gradle-validation.md)第 1 条及协作协议中“公开原始证据全部入 Git、随 clone”的默认存储要求。旧原文和[首批归档决定](39c997ef-e571-4ed2-9743-50eb4970bf47-completed-danmaku-evidence-retention.md)、[第二批与历史包决定](ac953ba4-250f-415b-a492-a1a218e34ee8-legacy-package-local-retention.md)的固定范围及实际迁移事实保留。因属部分替代，不用 supersedes 元数据把整份旧 ADR 标为失效。

规则面向后续采集与提交，不自动授权清理已有资料。剩余顿挫相关 337 个 defer 项继续原位保留，既有归档不移动，历史处理继续暂停且需另行授权。私有数据保护、外部编辑前临时备份及其收尾、机外长期根授权、直接 Gradle 验证等其余要求保持有效；不因新规则扩展机外目录或修改产品行为。

## 落实与验证范围

根 [AGENTS.md](../../AGENTS.md)保留简明指令，计算口径与生命周期统一由[协作协议](../development/agents.md)维护；旧 ADR 增加部分替代说明。按文档结构检查与限定范围的差异检查验证，不运行 Gradle 或实验，不修改现有证据、不改写历史、不自行提交。自动体积闸门可在后续单独实施，本次没有自动拦截能力交付。

## 2026-10-31 暂缓项后续

用户实机测试后宣布弹幕分支到此为止，并批准按推荐收口。上文"337 个 defer 项继续原位保留"的当前状态被替代：其中 336 项已按冻结清单原字节归档并移除原路径，仍被 `855e3e67-…/setup.py` 读取的 `f74f1e44-…/evidence/source-tail-1.zip` 保留原位。范围、回执与验证见[分支收口记录（归档索引）](../history/archive.md#source-fc7ccf88a1121a897be700e21ed52710194fc819)。本决定其余条款不变，历史处理仍须用户另行决定是否采用演练结果。
