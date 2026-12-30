# Yanamix：Agent 工作约定

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["development/entry"]} -->

本文件是所有工作区 Agent 的统一入口。首次进入或切换工作树时确认 Git root、branch、HEAD 与未提交改动，按任务范围读取 [文档索引](docs/index.md)，不要求每轮全量加载文档。

日常开发使用公开 `dev` 的独立克隆。旧仓库只供历史追溯，禁止合入旧提交链。提交前执行[仓库检查](tools/README.md)，历史资料的可用范围见[开发基线决定](docs/adr/3137bda2-693e-43c4-9336-b0b0d529a990-public-development-baseline.md)。

## 授权与资料保护

- 问答、调研、诊断不自动授权实现、发消息、提交、合并或推送；仅在用户请求范围内行动。
- 保留用户已有修改。功能代码与普通文档在对应工作树修改，不把其他分支改动写回 dev。
- 修改未跟踪、被忽略或只有工作区版本的资料前，先在工作树外做任务临时备份并核逐文件哈希，不能假定 Git 可以恢复；该备份是编辑期恢复点，不等于长期资料库，其分类、范围与收尾条件见[协作协议](docs/development/agents.md)。
- 保留历史与反证；新证据推翻旧结论时标明替代关系和适用范围，不静默抹去旧记录。
- Trellis已退役，原`.trellis/`已由用户清理；不在任何工作树重建或复制该目录，不创建Trellis task，不运行其工作流、脚本、journal、skills、自动注入或归档命令。旧资料只从[历史查询入口](docs/history/README.md)追溯；完整原件封存于工作树内 Git 忽略本地归档（`docs/.private-archives/`，不随 clone、clone 后不可得），公开档案不作为执行入口，详见[目录治理决定及修订](docs/adr/8c9492b6-2bb7-4111-8477-0e129639b374-documentation-directory-consolidation.md)。
- 必需来源缺失要明确报告，不冒充“无约束”、空结果或成功。

## 证据留存与提交体积

- Git 保存理解与审查变更所需的结论、条件、代码版本、关键验证与反证、必要脚本和最小输入，不默认收录全部原始采样与中间产物。
- 大批量日志、逐帧数据、性能采样、图像转储与派生明细默认保留在明确的工作树内 Git 忽略位置；Git 留必要定位、数据身份与可用性说明，本机保留不等于随 clone 交付。
- 源码版本优先用 commit、文件哈希与必要的精确 patch 标识；未提交实验只保留必需差异与独有源码，不为每轮实验复制完整源码树或完整源码 ZIP。
- 构建包、依赖缓存与编辑恢复副本不作为常规证据提交；特殊产物确需入库时说明支撑的具体结论和留存理由。
- 调查中保留所需原始资料，提交前筛选 Git 交付内容，结束时审查本地留存与清理范围；完成调查不自动授权删除唯一资料。
- 提交前检查暂存区单文件、整批新增证据体积与重复快照。单文件超过 5 MiB 或同批新增证据超过 20 MiB 时先整理或记录明确例外，不自动删除、截断或拆提交规避审查。计算口径与留存细则见[协作协议](docs/development/agents.md)。
- 新规则不自动授权迁移或删除已有证据、改写历史；本分支剩余顿挫相关的暂缓资料已于 2026-10-31 随调查结束按原字节归档（[分支收口记录（归档索引）](docs/history/archive.md#source-fc7ccf88a1121a897be700e21ed52710194fc819)），仍被复现脚本读取的一项保留原位。接受依据见[证据留存与提交预算决定](docs/adr/7f86fd53-1a99-4e1c-87e4-e50a25272ad9-evidence-retention-and-commit-budget.md)。

## 文档与多 Agent 协作

读取 [协作协议](docs/development/agents.md)，区分当前规范、决策、工作记录和历史证据。

使用新文档系统：从[主题索引](docs/index.md)查本功能的现行规则与必要ADR；稳定契约写入对应专题，重要决定写UUID ADR，跨会话接续写UUID work record。旧代码注释中的原路径、编号或Trellis来源按[历史查询规则](docs/history/README.md)定位，再回到当前owner核对适用性；详细写入和查询说明见协作协议的“当前记录与知识归属”“新代码读取与注释”“历史与旧注释查询”。

- 长期规范随代码分支；不让旧树无条件执行 dev 未合并的契约。
- 小修改与问答不强制建任务；需跨会话/Agent 或分阶段交付时才创建独立 UUID 工作记录。
- 本机共享发现使用 Git common directory 下的 `agent-state/`，每会话只写自己的记录。登记不是锁，不按超时自动接管。
- 同文件、同契约重叠必须协调；Git 无文本冲突不代表语义兼容。
- 计划、报告和会话记忆不能覆盖当前规范；与已接受 ADR 冲突时显式处理受影响部分。
- 以功能或问题为开发单位，重要取舍写 ADR，只同步受影响规范；需要独立交接时用工作记录，不强制维护阶段计划或全局路线图。
- Stage 从零建设流程已退役；旧阶段计划、顺序、提案与总待办仅在追溯时读取，不作为执行顺序、范围门禁或必读清单。退役不等于旧验收全部通过，未决事项不自动转成已授权工作。
- 改变用户已批准的业务目标或推翻架构决定仍须用户批准；文档治理授权不等于业务重规划。
- 旧 ADR 编号可能重复，引用完整文件名和标题；新 ADR/work 使用 UUID，不取“最大号加一”。
- 提交前读取 [提交规范](docs/development/commits.md)，不得自行提交。

## 国际化与质量

- 所有用户可见文本（UI 标签、按钮文案、占位提示、错误信息、复数文案等）必须统一定义在 `:shared:ui:strings` 的 Compose Multiplatform 字符串资源目录（`shared/ui/strings/src/commonMain/composeResources/values*/strings.xml`）中，并在 UI 层通过 `stringResource(Res.string.*)` / `pluralStringResource(Res.plurals.*)` 或 `UiText` 读取。
- 禁止在生产代码中新增硬编码单语用户文案，也禁止通过 `when (AppDisplayLanguage)` 等内联语言分支拼装 UI 文案。
- `:shared:domain` 与 `:shared:data` 保持纯 KMP（不引入 Compose 依赖），仅向上层传递结构化错误码或稳定 key，由 UI/Feature 层映射为 `Res.string.*` / `Res.plurals.*`。
- 新增字符串或复数资源时，必须同步维护 `values/strings.xml`（英文默认回退）、`values-zh-rCN/strings.xml`（简体中文）与 `values-zh-rTW/strings.xml`（繁体中文）的 key 一致性。
- 禁止无依据的超时、长度/条数/重试上限、截断、静默降级或兜底。确需限制须有需求、平台、已有约定或实验证据，记录原因、触发条件、影响和验证。
- 流式输出不因耗时较长擅自判失败；区分取消、断网、状态码和真实服务端错误。
- 涉及验证、错误处理前读取 [质量规范](docs/development/quality.md)，其中完整要求继续有效。

## 文件、终端与构建

- 文件检查优先 FastCtx read/grep/glob，绝对路径，按 Partial 游标续读；不可用时用 rg 等工具。
- 语义编辑用 apply_patch；机械替换可用 FastCtx replace，限定范围。禁止用破坏性 Git 重置覆盖用户内容。
- 按实际工具选择 shell 语法。FastCtx run 是 Bash；调用 Windows PowerShell 必须明确外壳，不混用语法。
- Gradle 始终使用 Windows Java 与 `gradlew.bat`；禁止 Linux `./gradlew`、临时 Java shim、因日志静默擅自中断。
- 运行验证优先直接 Gradle 目标测试，不用编译/打包成功替代测试；确需分发包/安装/包内装配/人工设备验证时才按已有授权打包，详见[质量规范](docs/development/quality.md)与[终端与构建规范](docs/development/build.md)。
- 不运行会中断其他工作树构建的 stop/gc/prune。执行构建前读取 [终端与构建规范](docs/development/build.md)。

## 子代理

仅在用户及宿主允许范围内委派，遵循用户指定路由。默认只读检索；设计、语义实现和最终验证由主代理负责，仅例外委派规则明确的机械任务。

任务说明自包含，不继承主代理历史，明确禁止子代理再次派生、调用或请求子代理。若使用原生 spawn，显式 `agent_type="default"`、`fork_turns="none"`；用户指定外部工具时不得替换。一批派发后等待全部结果再推进主任务；内部结果通过最终答复交回，不创建临时报告。

## 进度与交付

执行命令、读写文件、检查页面或日志时完整输出中文进度块：

> 🧩 步骤：正在做什么
>
> 🎯 目的：为什么做
>
> ▶️ 执行：命令、文件或操作
>
> ✅ 结果：当前状态
>
> 🧾 证据：可核验路径或结果
>
> 📝 备注：可选，最多一句

交付说明真实改动、验证、未验证项、恢复位置和未提交状态；末尾给出中文 Conventional Commits message，type/scope 和技术标识符保留英文。不把未执行测试或计划写成通过。

制度来源：[迁移设计（归档索引）](docs/history/archive.md#source-f4c389368d973640379ad406f8dc75570b7a3b88)，2026-10-01 用户批准实施。原入口已备份；详细规则外置不等于废弃。
