# 仓库与文档检查

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["development/tooling"],"sources":["tools/agent_docs.py","tools/ci/check_repository.py",".githooks/pre-commit"]} -->

## 提交前检查

在仓库根目录运行 `python tools/ci/check_repository.py --staged`。新克隆如需自动执行，先用 `git config --show-origin --get core.hooksPath` 和 `git rev-parse --git-path hooks/pre-commit` 查看已有钩子。确认没有要保留的钩子后执行 `git config --local core.hooksPath .githooks`。已有钩子可直接调用检查脚本，不要覆盖个人配置。Windows 与类 Unix 系统均需 Python 3.10 以上及 Git。

推送前用 `python tools/ci/check_repository.py --range <基线完整提交ID> <分支完整提交ID>` 检查整个分支。PR 和公开 dev 的推送在验证工作流内使用 `--event` 自动选取范围。每个新提交对比第一父提交，包含中间提交曾经添加后又删除的内容。同批相同路径和相同 blob 只记一次，换名、复制和不同版本分别计入。跨 PR 的同一实验仍需合并人工审查。

- 检查全部目标 blob 的单文件 5 MiB 预算。常见日志、数据库、压缩包、安装包和构建输出需要审查。私有目录、签名密钥路径及退役工具工作目录禁止提交。文件名匹配无法判断内容是否敏感。
- 对 `docs/work/`、`docs/history/`、任意 `evidence/` 和命中的产物按完整字节合计，审查 20 MiB 批次预算并提示重复内容。原始采样默认放在 `docs/.private-archives/<任务 UUID>/`。常规构建输出留在各模块构建目录。
- 对确需随源码发布的字体、测试夹具或最小原件，在[例外清单](ci/repository-exceptions.json)中添加包含 `path`、`blob`、`reason` 的 JSON 对象。用 `git rev-parse :相对路径` 取得已暂存内容的完整对象 ID，记录用途和对应决定，随 PR 一起审查。路径或内容变化后必须重新说明。例外仍显示在总量中，仅从待审预算中扣除。私有路径不可豁免。
- 使用 `python -m unittest discover -s tools/ci -v` 复跑 CI 工具套件。与 Actions 对照时使用 Python 3.11。

## 跨平台文档工具

需要Python 3.10+和PATH中的Git；使用Python标准库，无第三方包，无PowerShell、Node/npm或应用构建依赖。Windows可用`python`（安装了Python launcher也可用`py -3`），Linux/macOS使用`python3`。所有命令在项目根执行，支持普通仓库、clone和Git worktree。

## 运行

| 操作 | Windows | Linux / macOS |
|---|---|---|
| 查看仓库与共享会话 | `python tools/agent_docs.py inspect --root .` | `python3 tools/agent_docs.py inspect --root .` |
| 列出文档 | `python tools/agent_docs.py list --root .` | `python3 tools/agent_docs.py list --root .` |
| 检查并输出JSON | `python tools/agent_docs.py check --root . --json` | `python3 tools/agent_docs.py check --root . --json` |
| 工具回归 | `python tools/tests/test_agent_docs.py` | `python3 tools/tests/test_agent_docs.py` |

位置命令不区分大小写，省略时为inspect；`--root`默认当前目录，指定的是待查询的Git工作目录。路径含空格时用引号，例如Windows的`--root "D:/code/项目 目录"`、Linux/macOS的`--root "/path/项目 目录"`。工具自身无需复制到目标worktree，可以从其实际路径启动并用`--root`选择目标。

退出码：0表示本次检查没有error诊断（warning/info仍须阅读），1表示明确检查或序列化失败，2表示参数用法错误。`--json`输出UTF-8、schema_version=1；标准文本模式显示身份、文档或会话以及诊断。字段和诊断保持[协作协议](../docs/development/agents.md)的含义。

## 行为边界

- Inspect只查询Git身份、dirty、worktree清单及Git common directory中的共享会话；不按时间结束或接管登记，不把不可见会话当无人工作。
- Check/List读取根入口和docs文档；本机`docs/external/`及`docs/history/vendor/emby-sdk/`原件不纳入治理扫描，公开vendor索引仍检查。链接路径不遍历，明确报告；档案里登记的必需来源仍检查。
- Check验证元数据、内联本地Markdown目标、必需来源、重复UUID和替代环；旧编号保留主ADR/MediaMP局部命名空间。可选来源缺失显式报告，不能覆盖同时声明的必需来源。
- 不验证远程URL、页内锚点、业务完成、GPU/设备或服务器效果；不发送网络请求，不执行Trellis、hook、文档命令或应用。Git始终带`--no-optional-locks`，不会刷新用户index或改session。
- 路径按宿主Python规则规范化，Windows处理大小写和两种分隔符，POSIX保留大小写；项目引用应使用准确大小写和仓库相对路径，以支持Linux。跨平台不可访问的旧worktree路径明确警告，不自动转换或猜替代。
- Python没有原PowerShell100层序列化限制，也不新设文档长度、图深度或进程超时。实际JSON解析/序列化错误显式非零，不打印部分成功JSON。

回归测试只在系统临时目录创建Git仓库、工作树和clone，使用运行它的Python解释器及PATH中的原生Git；不修改用户工作树、共享登记或个人Git配置。清理范围限于该次fixture。现已实测Windows Python3.10/Git2.52与Ubuntu Python3.12/Git2.43；macOS使用同一入口与标准库实现，但本次没有macOS运行环境，未实测。

原`tools/agent-docs.ps1`和`tools/tests/agent-docs.Tests.ps1`已退出现行入口，其原字节及旧命令见[历史工具索引（归档索引）](../docs/history/archive.md#source-8f581edd49029aed989416784e0ea0163550668c)。不要依据旧完成记录恢复PowerShell依赖或另一套工具实现。
