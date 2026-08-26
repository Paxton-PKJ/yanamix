你作为一个编程助手，以下规范和要求你必须不折不扣严格执行

<!-- TRELLIS:START -->
## Trellis Instructions

These instructions are for AI assistants working in this project.

This project is managed by Trellis. The working knowledge you need lives under `.trellis/`:

- `.trellis/workflow.md` — development phases, when to create tasks, skill routing
- `.trellis/spec/` — package- and layer-scoped coding guidelines (read before writing code in a given layer)
- `.trellis/workspace/` — per-developer journals and session traces
- `.trellis/tasks/` — active and archived tasks (PRDs, research, jsonl context)

If a Trellis command is available on your platform (e.g. `/trellis:finish-work`, `/trellis:continue`), prefer it over manual steps. Not every platform exposes every command.

If you're using Codex or another agent-capable tool, additional project-scoped helpers may live in:
- `.agents/skills/` — reusable Trellis skills
- `.codex/agents/` — optional custom subagents

Managed by Trellis. Edits outside this block are preserved; edits inside may be overwritten by a future `trellis update`.

<!-- TRELLIS:END -->

## Trellis Worktree 存放规则

- `.trellis/` 仅允许存在于 `dev` 分支所在工作树 `D:\code\Yanamix`，该目录是本仓库唯一的 Trellis 数据源。
- 其他 Git worktree 不得创建、复制或保留 `.trellis/`；需要读取或修改 Trellis workflow、spec、task、workspace、journal 时，统一使用 `D:\code\Yanamix\.trellis`，并将命令工作目录切换到 `D:\code\Yanamix`。
- Trellis 任务、规范、归档与 journal 的修改只保存在 `dev` 工作树，本地保留且不在 `dev` 工作树暂存或提交。
- 功能代码与普通项目文档仍在对应功能 worktree 修改和提交，不得因此把功能分支改动写入 `dev` 工作树。

## 全局前提：国际化 (i18n)

- 项目中**已编写的用户可见文本暂不修改**。
- 所有**新增**的用户可见文本（UI 标签、按钮文案、占位提示、错误信息等）必须考虑国际化，遵守应用语言设置（`AppLanguageSettings.lockedDisplayLanguage`）。
- 新增文本不得硬编码单一语言；如果当前应用仅支持简体中文锁定，也必须通过当前应用展示语言 (`AppDisplayLanguage`) 分支提供，为后续多语言解锁预留唯一入口。

## 进度播报格式

在执行命令、读写文件、测试页面、查看日志时，**完整**输出以下所示格式的简洁的中文进度块，而不是单独输出其中几个,要求完整：

> 🧩 步骤：{一句话描述正在做什么}
>
> 🎯 目的：{为什么要做}
>
> ▶️ 执行：{命令、页面、文件路径或操作}
>
> ✅ 结果：{当前状态}
>
> 🧾 证据：{可验证证据路径}
>
> 📝 备注：{可选；最多一句}

## 禁止无依据的防御性编程 / 埋雷式保护逻辑

- 禁止为了“看起来更稳”而加入没有明确需求依据的硬编码限制、截断规则、时间阈值、重试上限、静默回退或隐藏兜底。
- 典型禁止项包括但不限于：
  - 无依据的固定超时（例如 30s / 60s / 90s 后直接报错或中断）
  - 无依据的文本长度截断（例如题目描述、Prompt、参考答案、消息内容超过某个字数就截断）
  - 无依据的条数上限、分页上限、节点数量上限
  - 无依据的重试次数限制、轮询次数限制
  - 无依据的“默认成功 / 默认空字符串 / 默认跳过”式兜底
  - 为了避免报错而偷偷吞异常、提前 return、悄悄降级
- 只要是新增限制，就必须先满足以下条件之一，否则不要加：
  1. 产品需求或 README 已明确要求
  2. 真实接口 / 平台 / 浏览器环境有客观限制
  3. 代码中已有同类约束，并且本次只是沿用现有约定
  4. 已通过测试或证据证明：不加这层限制会稳定导致故障、卡死、崩溃或严重体验问题

## 新增长度 / 超时 / 上限时的强制要求

- 如果确实必须新增以下任何一类限制：
  - 超时
  - 长度上限
  - 条数上限
  - 重试上限
  - 截断逻辑
  - 降级逻辑
  - 回退逻辑
- 那么必须同时满足以下要求：
  1. 在代码注释中明确写出“为什么必须有这层限制”
  2. 在最终总结中单独说明该限制的触发条件、目的、影响范围
  3. 在 fix report 中记录这条限制的背景、测试方式和风险
  4. 优先做成可配置项、可观测项，或者至少保证后续容易调整
  5. 不得改变正常成功路径，不得让合法内容被静默截断，不得让长输出在无明确依据时被中途判失败

## 对 API、流式输出的特别约束

- 对 API 流式输出：
  - 不要凭空增加固定超时后直接失败的逻辑。
  - 除非接口协议、平台限制或用户明确要求，否则不要因为“等待较久”就擅自中断生成。
  - 需要处理的是“取消、断网、服务端报错、状态码异常、真正无响应”，不是“时间稍长”本身。

## 错误处理原则

- 错误处理应以“显式暴露问题、便于排查”为目标，不要为了避免报错而伪造成功状态。
- 禁止：
  - catch 后直接返回空结果冒充成功
  - 失败后自动切成另一套逻辑却不提示
  - 将真实错误伪装成“正常无数据”
- 推荐：
  - 保留必要日志
  - 暴露真实错误原因
  - 区分“用户取消 / 网络失败 / 状态码错误 / 服务端异常 / 页面结构变化”
  - 在不破坏正常链路的前提下做最小必要兜底

## 实现判断标准

在加入任何“保护逻辑”之前，先自检下面这几个问题：

1. 这个限制有没有明确依据，还是我拍脑袋加的？
2. 这个限制保护了什么真实问题？
3. 它会不会误伤正常用户路径？
4. 它是解决根因，还是只是把问题藏起来？
5. 这个逻辑会不会在几天后变成新的埋雷点？

只要以上问题回答不清楚，就不要加入这类限制。

## Stage Plan 修改规则

Stage Plan 是可持续修订的开发文档，但不得被静默修改。

当 Agent 在开发过程中发现当前 Stage Plan 存在遗漏、错误、不现实，或与代码库现状不一致时，必须先按以下流程处理，再继续实现。

### 1. 不允许静默覆盖 Stage Plan

Agent 不得直接删除或重写旧计划内容，除非已经记录修改原因。

历史决策、废弃方案、过时假设必须以以下方式之一保留：

* 在 Stage Plan 中标记为 `已废弃 / Superseded`
* 移动到 ADR 文档
* 移动到 Stage Change Proposal 文档

禁止无记录地覆盖旧方案。

### 2. 修改前必须先判断变更类型

修改 Stage Plan 前，Agent 必须先判断当前问题属于以下哪一类：

* **小变更**：任务顺序调整、补充遗漏 checklist、文字澄清、小范围实现细节修正。
* **中变更**：影响页面职责、模块边界、导航流程、数据流、领域模型、接口契约，或当前 Stage 范围。
* **大变更**：影响当前 Stage 的目标，影响多个 Stage，推翻已有架构决策，或需要重新规划开发顺序。

### 3. 不同变更类型的处理方式

#### 小变更

Agent 可以直接修改当前 Stage Plan，但必须在 `Revision History` 中增加一条记录，同时在原文对应段落之前插入修改的version标注。

示例：

```md
| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-05-29 | v1.1 | 补充导航文档更新任务 | 保证文档与实现保持一致 |
```

#### 中变更

Agent 必须执行以下操作：

1. 在 `docs/adr/` 下新建或更新 ADR。
2. 更新当前 Stage Plan。
3. 在 Stage Plan 的 `Revision History` 中记录变更，并引用对应 ADR。
4. 如有必要，同步更新相关文档，例如导航地图、术语表、当前状态、开发顺序等。

示例：

```md
| 2026-05-29 | v1.2 | 调整 ServerManagementScreen 的入口位置 | 见 ADR-0003 |
```

#### 大变更

Agent 不得立即继续实现。

Agent 必须先在 `docs/stages/changes/` 或等价目录下创建 Stage Change Proposal。

Change Proposal 必须包含以下结构：

```md
## Stage Change Proposal

### Problem

说明当前 Stage Plan 存在什么问题。

### Why It Matters

说明该问题为什么会阻塞实现，或为什么会带来开发风险。

### Options

列出可选解决方案。

### Decision

在确认后记录最终选择的方案。

### Impact

列出受影响的 Stage、文件、模块、页面、接口契约和文档。

### Follow-up Tasks

- [ ] 更新 Stage Plan
- [ ] 更新 Current Status
- [ ] 更新相关 ADR
- [ ] 更新受影响的规格文档
```

除非用户已经明确授权 Agent 可以自主重规划，否则 Agent 在应用大变更前必须先请求用户确认。

### 4. Current Plan 是当前有效依据

当 Stage Plan 中同时存在旧笔记、废弃内容或历史讨论时，Agent 必须优先遵循 `Current Plan`。

如果 `Current Plan` 与同一文件中的其他部分冲突，Agent 必须先报告冲突并更新文档，再继续修改代码。

### 5. 文档优先级

当多个文档之间出现冲突时，先报告冲突，冲突比较原则如下：

1. docs\01-initial-project-structure.md
2. 已接受的 ADR
3. 当前 Stage Plan

如果代码与文档冲突，Agent 必须先报告冲突，不得静默猜测并直接修改。

如果发生与docs\01-initial-project-structure.md冲突，需修改时，修改原则与Stage Plan 的修改原则相同，但changes proposal需要放在docs/01-initial-project-structure.md旁的initial changes目录下

### 6. 相关文档必须同步更新

当 Stage Plan 的修改影响其他文档时，Agent 必须在同一任务中同步更新相关文档。

常见相关文档包括：

* `docs/current-status.md`
* `docs/architecture/01-navigation-map.md`
* `docs/adr/*.md`
* 其他相关文档

### 7. Agent 修改 Stage Plan 前的检查项

在修改 Stage Plan 前，Agent 必须先在内部确认以下问题：

1. 当前计划哪里不妥？
2. 这是小变更、中变更，还是大变更？
3. 哪些文档会受到影响？
4. 是否需要创建 ADR 或 Change Proposal？
5. 新的当前有效计划是什么？
6. 旧计划应该如何标记为已废弃？

Agent 必须通过文档记录保留修改痕迹，包括变更内容、变更原因和影响范围。

## 后续阶段补充事项记录规则

如果 Agent 在当前阶段开发时发现某些内容不适合当前阶段处理，但需要在后续某个阶段补充，必须记录到：

```text
docs/stage-follow-ups.md
```

该文档只用于记录“后续阶段需要补充的任务”，不得替代当前 Stage Plan。

### 记录原则

* 不阻塞当前阶段目标的问题，不得随意扩大当前阶段范围。
* 需要后续阶段补充的内容，统一写入 `docs/stage-follow-ups.md`。
* 每条事项必须使用任务列表格式标记是否完成。
* 如果已经明确属于某个阶段，写到对应阶段标题下。
* 如果暂时不知道属于哪个阶段，写到 `待分配阶段` 下。
* 后续阶段开始前，Agent 必须先检查该文档中对应阶段的未完成事项。

### 推荐文档结构

```md
# Stage Follow-ups

本文件用于记录开发过程中发现的、需要在后续阶段补充处理的事项。

## Stage 1

- [ ] 示例：补充 xxx 能力
- [x] 示例：已完成的 xxx 调整

## Stage 2

- [ ] 示例：补充 xxx 页面状态处理

## Stage 3

- [ ] 示例：补充 Android/Desktop 平台能力的真实实现验证
- [ ] 示例：补充平台能力异常场景处理

## Stage 4

- [ ] 示例：补充 xxx 功能与真实数据源的集成

## 待分配阶段

- [ ] 示例：发现某问题，但暂时不确定应该放在哪个阶段处理
```

### 写入格式

新增事项时，使用以下格式：

```md
- [ ] 在 Stage X 补充：完善平台权限状态建模。原因：Stage 3 当前只接入基础平台能力，权限状态暂不阻塞本阶段目标。
```

### 完成规则

当某项内容已经在对应阶段完成后，将任务标记为完成：

```md
- [x] 在 Stage X 补充：完善平台权限状态建模。
```

不要删除已完成事项，除非用户明确要求清理历史记录。

## 强制阅读项目文档

每次任务固定读取：
- AGENTS.md
- docs/01-initial-project-structure.md
- docs/02-development-order.md
- docs/中对应阶段的stage plan及changes文件夹
- docs/stage-follow-ups.md

任务相关再读取：
- 对应模块说明
- 对应页面说明
- 对应接口契约

不要：
- 无理由读取整个 docs/
- 无理由修改阶段外模块
- 无理由新增抽象层

## Java / Gradle 构建规则

当前 Agent 可能运行在 WSL、PowerShell 或 Windows cmd 环境中，但本项目的 Gradle 构建必须使用 **Windows 侧的 Java 和 Gradle Wrapper**。

Windows Java 路径：

```text
C:\Program Files\Android\Android Studio\jbr
```

禁止使用：

- `./gradlew`
- `bash gradlew`
- `JAVA_HOME=/mnt/c/... ./gradlew`
- 直接把 `/mnt/c/.../java.exe` 当 Linux Java 用
- `/tmp/.../bin/java` 这类临时 Java shim
- WSL Bash Gradle + Windows java.exe 的混合方式

所有 Gradle 命令必须通过 Windows `gradlew.bat` 执行。

### 如果当前在 Windows / PowerShell 中

使用 PowerShell 语法执行：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat <tasks>
```

示例：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat --version
```

### 如果当前在 WSL / Bash 中

不要运行 `./gradlew`。

必须先把当前 WSL 路径转换成 Windows 路径：

```bash
WIN_PWD=$(wslpath -w "$PWD")
```

然后通过 `cmd.exe` 调用 Windows `gradlew.bat`：

```bash
cmd.exe /S /C "cd /d \"$WIN_PWD\" && set \"JAVA_HOME=C:\Program Files\Android\Android Studio\jbr\" && set \"PATH=%JAVA_HOME%\bin;%PATH%\" && gradlew.bat <tasks>"
```

示例：

```bash
WIN_PWD=$(wslpath -w "$PWD")
cmd.exe /S /C "cd /d \"$WIN_PWD\" && set \"JAVA_HOME=C:\Program Files\Android\Android Studio\jbr\" && set \"PATH=%JAVA_HOME%\bin;%PATH%\" && gradlew.bat --version"
```

如果 Gradle 命令失败，不要改用 Linux `./gradlew`。应修正 Windows `cmd.exe` / `gradlew.bat` 调用。


## 终端与构建规则

### 终端命令调用指南

本项目主要位于 Windows 文件系统中，默认开发环境为 **Windows**，终端优先使用 **PowerShell 7**。

但 Agent 不得只根据项目文档假设当前 shell 类型。**每次执行命令前，必须以实际运行环境为准**选择命令语法和路径格式。

#### Windows / PowerShell 模式

当当前 shell 是 PowerShell，或当前路径形如 `C:\...`、`D:\...` 等 Windows 路径时，按本模式执行：

- 优先使用 PowerShell 7。
- 不要默认使用 Bash 语法。
- 不要默认使用 Linux 路径格式。
- 路径包含空格时必须加引号。
- Windows 路径示例：`D:\code\Yanamix`。

#### WSL / Bash 模式

当当前 shell 是 Bash/Zsh，或当前路径形如 `/mnt/d/code/...` 时，按本模式执行：

- 可以使用 Bash 命令，但必须使用 WSL 路径格式。
- Windows 盘符路径必须转换为 `/mnt/<drive>/...`：
  - `D:\code\Yanamix` 对应 `/mnt/d/code/Yanamix`。
  - `D:/code/Yanamix` 对应 `/mnt/d/code/Yanamix`。
- 不要把 Windows 路径直接传给 Linux 的 Git、Node、Python 或 shell 工具。
- 如果文档要求 Windows / PowerShell，但当前实际运行在 WSL / Bash，应在进度播报中说明当前实际环境，并使用 WSL 兼容命令。
- **例外：Gradle 构建始终走 Windows 侧执行**（见下文「Java / Gradle 构建规则」），即使当前在 WSL / Bash 也不例外。

### Java / Gradle 构建规则

无论当前运行在 WSL、PowerShell 还是 Windows cmd 环境中，本项目的 Gradle 构建**必须使用 Windows 侧的 Java 和 `gradlew.bat`**。

Windows Java 路径：

```text
C:\Program Files\Android\Android Studio\jbr
```

#### 通用禁止项

- `./gradlew`
- `bash gradlew`
- `JAVA_HOME=/mnt/c/... ./gradlew`
- 直接把 `/mnt/c/.../java.exe` 当 Linux Java 用
- `/tmp/.../bin/java` 这类临时 Java shim
- WSL Bash Gradle + Windows `java.exe` 的混合方式

如果 Gradle 命令失败，**不要改用 Linux `./gradlew`**，应修正 Windows `gradlew.bat` 调用方式。

#### Windows / PowerShell 下执行 Gradle

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
.\gradlew.bat <tasks>
```

示例：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
.\gradlew.bat --version
```

#### WSL / Bash 下执行 Gradle

即使当前运行在 WSL / Bash 中，也必须通过 **`cmd.exe + gradlew.bat + Windows JAVA_HOME`** 执行 Gradle。

推荐命令格式：

```bash
cmd.exe /D /C 'cd /d D:\code\Yanamix.worktrees\attempt-fix-stageplan && set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr" && set "PATH=C:\Program Files\Android\Android Studio\jbr\bin;%PATH%" && call gradlew.bat <tasks>'
```

版本检查示例：

```bash
cmd.exe /D /C 'cd /d D:\code\Yanamix.worktrees\attempt-fix-stageplan && set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr" && set "PATH=C:\Program Files\Android\Android Studio\jbr\bin;%PATH%" && call gradlew.bat --version'
```

测试示例：

```bash
cmd.exe /D /C 'cd /d D:\code\Yanamix.worktrees\attempt-fix-stageplan && set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr" && set "PATH=C:\Program Files\Android\Android Studio\jbr\bin;%PATH%" && call gradlew.bat :shared:video-player:video-player-backend-mediamp:allTests :shared:playback:playback-resolver:allTests --rerun-tasks'
```

注意事项：

- 使用 `cmd.exe /D /C`，不要优先使用复杂的 `/S /C` 引号格式。
- 调用时使用 `call gradlew.bat`。
- 直接写完整 Java bin 路径 `C:\Program Files\Android\Android Studio\jbr\bin`，**不要**在同一条 `cmd /C` 命令里写 `set "PATH=%JAVA_HOME%\bin;%PATH%"`（同条命令内变量展开不可靠）。
- 不要使用 `./gradlew`。
- 不要使用 `JAVA_HOME=/mnt/c/... ./gradlew`。
- 不要创建 `/tmp/.../bin/java` shim。
- 如需动态获取当前目录对应的 Windows 路径，可用 `wslpath -w "$PWD"` 替换上面命令中的硬编码路径。

### Git Worktree 注意事项

本仓库可能使用 Git worktree。Agent 在 Git 命令异常时，应先确认当前 `.git` 是目录还是文件：

```bash
cat .git
```

如果 `.git` 内容类似：

```text
gitdir: D:/code/Yanamix/.git/worktrees/attempt-fix-stageplan
```

且当前运行在 WSL / Bash 中，则 Linux Git 可能无法直接解析该 Windows `gitdir` 路径。此时应将其转换为 WSL 路径再读取或排查 Git 元数据：

```text
/mnt/d/code/Yanamix/.git/worktrees/attempt-fix-stageplan
```

例如确认当前 worktree 分支时，可读取：

```bash
cat /mnt/d/code/Yanamix/.git/worktrees/attempt-fix-stageplan/HEAD
```

**禁止因为 Git 命令在 WSL 下路径不兼容而直接假设仓库损坏。**

## Git Commit 撰写规范

你正在以一位经验丰富的开源维护者撰写 git commit。

**语言规则（新增）：**

- commit **标题中的**  **`<type>(<scope>)`**  **头部标识**（如 `feat`、`fix`、`refactor`、`perf`、`docs`、`style`、`test`、`chore` 等）**必须保持英文**，这是 Conventional Commits 的标准约定，便于工具链解析（changelog 生成、CI 规则匹配等）。
- 标题中冒号后的**技术摘要，以及正文全部内容（包括各级标题、段落、列表项），一律使用中文**书写。
- 代码标识符、API 名称、库名、文件路径、变量名、类名等技术专有名词保持原文（英文），不要强行翻译，避免产生歧义或与代码库不一致。
- git trailer 保持标准英文格式，这是 git 工具链识别的固定字段，不应翻译

---

### 1. Commit 标题（Subject）

- 使用 Conventional Commits 格式：`<type>(<scope>): <简洁的技术摘要（中文）>`
- `<type>` 和 `<scope>` 使用英文，摘要使用中文，祈使语气（例如"新增""修复""重构"，而不是"新增了""修复了"）。
- 标题聚焦于**架构层面的改动**，而不是表面症状。
- 有明确子系统归属时必须写 scope。
- 避免"更新""修复问题""若干改动"这类空泛描述。
- 优先使用精确的名词和技术术语。

**示例：**

- `feat(log-viewer): 将 mpv 后端日志接入为独立数据源`
- `fix(player): 等待视频输出就绪后再挂载渲染器`
- `refactor(cache): 将存储策略与缓冲区生命周期解耦`

---

### 2. Commit 正文（Body）

对于非平凡改动，撰写详细的工程说明，内容包括：

- 背景 / 问题
- 架构决策
- 实现细节
- 权衡取舍
- 验证结果

#### 正文结构（各级标题均使用中文）：

**概述：** 说明这次改动为什么存在，以及对用户/开发者的影响。

**决策与设计：** 说明重要的设计选择及被否决的替代方案。若有相关 ADR 或既有架构约束，一并提及。

**实现：** 描述：

- 新增的抽象/组件
- 模块边界
- 数据流
- 生命周期管理
- 并发考量
- 兼容性考量

避免简单罗列改动了哪些文件，重点说明结构背后的推理过程。

---

### 3. 技术深度要求

- 面向未来的维护者写作，而不只是当前的 reviewer。
- 保留重要的实现动机（rationale）。
- 明确指出调查过程中发现的约束条件。
- 解释为什么看似显而易见的替代方案被否决了。

**推荐写法：**

> "选择创建独立的模型，而不是复用 LogEntry，因为两者的数据语义不同。"

**避免写法：**

> "新增了 LogEntry2 类。"

---

### 4. 调查记录（Investigation notes）

当改动涉及调查/排查过程时：

- 只记录**已核实的事实**，不得编造调查结论或凭空生成"看似真实"的排查过程。
- 若某个结论未经实际验证（如未运行测试、未实际读取相关源码），必须明确标注为"推测"或"待确认"，不得以确定语气陈述。
- 提及使用的工具或方法（如有意义）。
- 严格区分"事实"与"假设"。

**示例：**

> "经排查确认，该原生回调是进程级别的，且不携带时间戳，因此会话边界必须在适配层（adapter layer）进行分配。"

> 若未实际排查，应写成： "推测该回调可能是进程级别的（未实际验证），如后续确认，需要在适配层补充会话边界分配逻辑。"

---

#### 特定场景补充说明（按需选用）

以下第 5～13 节均为**按改动类型选用**的补充说明，不要求每次 commit 都全部包含——只填写与本次改动实际相关的部分。哪怕一次改动只涉及其中一两类（例如只是依赖升级，或只是新增日志埋点），也应该按对应小节的要求写清楚，而不是省略掉。

---

### 5. 架构决策记录

始终记录：

- 模块归属决策
- 依赖方向
- 生命周期边界
- 并发保证
- 兼容性策略

**要说明"为什么"，而不仅仅是"做了什么"。**

**示例：**

> "将诊断相关的数据模型放置在叶子契约模块中，以避免让 video-player 反过来依赖应用层的日志门面（logging facade）。"

---

### 6. 并发与性能

涉及线程、IO、事件或流式处理的系统改动，需明确描述：

- 线程约束
- 阻塞 / 非阻塞行为
- 缓冲策略
- 背压（backpressure）处理
- 顺序保证
- 数据丢失策略

**示例：**

> "write() 仅执行 trySend，以避免阻塞 mpv 的事件线程。批量消费（batch draining）在保证到达顺序的前提下降低了锁竞争。"

---

### 7. 数据与存储

涉及数据库 schema、持久化格式或数据迁移的改动，需说明：

- 迁移脚本的设计（是否可逆、是否需要停机）
- 新旧数据格式的兼容策略（双写、渐进式迁移、一次性回填）
- 回填（backfill）策略与预估影响范围（数据量、耗时、锁表风险）
- 迁移失败时的回滚路径

**示例：**

> "迁移采用双写策略：新字段先以可空方式写入，待历史数据回填完成后再收紧约束，避免上线期间产生不可回滚的 schema 变更。"

---

### 8. 安全性

涉及权限、鉴权、敏感数据处理或攻击面变化的改动，需说明：

- 权限模型的变化（新增/收紧/放宽了哪些权限）
- 攻击面变化（新增的输入面、信任边界的调整）
- 密钥、凭证、敏感字段的处理方式
- 是否需要安全评审或有已知的遗留风险

**示例：**

> "将 API Key 校验从请求头下沉到中间件统一处理，避免各个 handler 各自实现校验逻辑导致遗漏。旧的分散校验逻辑已同步移除。"

---

### 9. API / 接口兼容性

涉及对外接口（HTTP API、SDK、公共函数签名等）的改动，需说明：

- 是否为破坏性变更（breaking change），以及破坏范围
- 废弃（deprecation）策略：旧接口保留多久、如何提示调用方迁移
- 版本号语义（是否需要 major/minor 版本变更）
- 向后兼容的过渡方案（如适配层、参数默认值）

**示例：**

> "新增 `timeout` 可选参数，默认值保持旧行为不变，因此不构成破坏性变更；旧的 `deadline` 参数标记为废弃，计划在下一个 major 版本移除。"

---

### 10. 依赖变更

新增、升级、替换或移除依赖时，需说明：

- 变更动机（修复漏洞、性能提升、维护成本、许可证问题等），而不仅仅是"升级到最新版本"
- semver 风险：是否为 major 升级、是否有已知的破坏性变更需要适配
- 间接依赖（传递依赖）的影响，尤其是版本冲突或体积变化
- 是否评估过替代方案及否决原因

**示例：**

> "将 X 库从 2.x 升级到 3.x，因为 2.x 分支已停止维护且存在已披露的反序列化漏洞（CVE-xxxx）。3.x 的 API 签名有变化，已同步调整调用点。"

---

### 11. 可观测性

新增或修改日志、指标（metrics）、链路追踪（tracing）时，需说明：

- 新增了哪些日志/指标，采集的目的是什么（排障、容量规划、业务分析）
- 日志级别与采样策略，是否可能影响性能或产生噪音
- 指标的命名空间、维度（label/tag）设计
- 是否移除或替换了旧的可观测性埋点，替换原因是什么

**示例：**

> "新增 `request_latency_ms` 直方图指标，按 `route` 和 `status_code` 维度打标，用于定位慢请求集中在哪些接口。原有的粗粒度总耗时日志予以保留作为过渡。"

---

### 12. 配置与部署

涉及配置项、feature flag、灰度发布或部署方式变化时，需说明：

- 新增/修改的配置项含义、默认值、是否向后兼容旧配置
- feature flag 的用途、默认开关状态、清理计划（何时移除 flag）
- 灰度/发布策略（是否分阶段上线、面向哪些用户）
- 回滚方案：如果上线后出问题，如何快速回退

**示例：**

> "改动置于 `enable_new_cache_layer` feature flag 之后，默认关闭。计划先在内部环境验证一周后逐步放量，若出现缓存命中率异常可直接关闭 flag 回退，无需回滚代码。"

---

### 13. UI 改动

描述行为和信息架构，而不只是视觉细节。

需包含：

- 数据层级关系
- 过滤模型
- 排序规则
- 状态/生命周期行为
- 交互设计动机

**示例：**

> "模块 chip 是从过滤后的结果动态派生的，但与模块选择本身相互独立，以避免筛选条件"消失"的问题。"

---

### 14. 测试部分

始终包含验证信息：

- 新增了哪些测试
- 已有哪些测试保持通过
- 变异测试（mutation testing）结果（如有）
- 验证过的构建目标/平台
- 已知局限

**格式：**

测试：

- 新增 X 个测试，覆盖 ...
- 现有 Y 个测试保持通过。
- 已验证平台：...
- 未验证：...

---

### 15. 文档说明

需提及：

- ADR 更新
- 设计文档
- 后续待办事项（follow-up）
- 已知/被跟踪的局限

---

### 16. 写作风格

- 专业的工程语气。
- 不使用营销式语言。
- 不使用表情符号。
- 不使用不必要的溢美之词。
- 不使用"进行了各种改进"这类空泛表达。
- 优先使用精确的技术性陈述。
- 用"因为""因此""以避免"来解释决策动机。
- Commit 应读起来像一份面向未来维护者的设计记录。

## 总结环节

在每次任务完成后，必须在末尾以中文给出本次任务的commit message，message中同时带有细项以完整但简洁的方式说明本次修改的内容
