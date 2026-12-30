# 使用Python标准库提供跨平台文档工具

<!-- agent-docs {"kind":"decision","status":"accepted","id":"3c84abd8-9d5d-4528-8678-65a7c8b4414e","scope":["documentation/tool-portability"],"sources":["docs/history/archive.md","tools/README.md"],"archived_sources":["docs/work/0ad681c9-8dd4-430e-b217-79e675320830-cross-platform-agent-docs/record.md"]} -->

2026-10-04用户指出PowerShell文档检查和测试入口没有考虑其他平台开发者，明确要求重构。本决定只改变文档工具的运行方式，保持协作/历史身份及业务验证边界。

## 决定与理由

采用Python3.10+标准库和Git，提供`tools/agent_docs.py`及`tools/tests/test_agent_docs.py`。Windows/Linux/macOS使用相同代码，不依赖PowerShell、Windows路径、npm或第三方Python包；CLI提供位置命令inspect/check/list、`--root`与`--json`，JSON schema_version保持1。保留只读Git、共享session、不按超时接管、必需/可选来源、历史编号空间和vendor排除的语义。

不要求Linux/macOS安装PowerShell以迁就旧接口，因为项目检查需求不依赖PowerShell功能。也不为只读文档工具引入应用Gradle/JVM启动和构建，或为JSON/Git/文件遍历引入包安装步骤。旧两个PS版本原字节归档，当前工具只有一套实现；原计划/已完成检查点中的PS命令仍描述对应版本，不重写冻结来源。

## 兼容与限制

原参数`-Command/-Root/-Json`迁为位置命令及`--root/--json`，现行使用说明同步更新，不提供失败后静默转旧工具的兼容回退。默认inspect、结构化诊断严重级别、失败非零及coverage保持；新参数错误由argparse退出2。

旧协作协议和迁移设计的“PowerShell100层输出序列化上限”仅适用于原实现，由本决定替代其现行工具适用性。Python使用原生JSON能力；深度110元数据可完整输出，替代关系用显式栈支持长链，没有新固定长度/深度/超时限制。发生真实解析或序列化错误时明确诊断并非零，不能输出截断成功。UTF-8输出不依赖Windows代码页；POSIX路径保留大小写，引用应遵守准确的仓库相对大小写。

## 验证与未验证

同一41项标准库回归已在Windows Python3.10.10/Git2.52.0和Ubuntu WSL的原生Python3.12.3/Git2.43.0通过，无跳过；Linuxfixture实际位于Linux临时目录，不使用Windows工作树Git元数据。涵盖旧协议行为、只读文件/index指纹、Unicode/空格/BOM、目录链接、工作树/clone、旧编号、源可用性、1100节点替代链和真实序列化失败输出。真实共享记录另暴露Python3.10拒绝PS七位小数时间戳的差异，已补充回归并分别验证格式/日历/时区，原字符串和小数精度不变。

真实dev与外部原PowerShell只读版本的诊断对照、原件SHA及文档检查结果由[执行记录（归档索引）](../history/archive.md#source-469aaf92e9167a197bc8a26470e20f442a4c96ee)维护。macOS未实测；没有运行应用、Gradle、native、设备或服务器验证，不把工具结构检查写成业务完成。
