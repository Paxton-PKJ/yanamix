# 开发基线和历史资料分离

<!-- agent-docs {"kind":"work","status":"done","id":"0e08c3ef-52f2-464c-b8a5-e5d29d9f17ec","scope":["development/collaboration"],"sources":["docs/adr/3137bda2-693e-43c4-9336-b0b0d529a990-public-development-baseline.md","docs/history/archive.md","tools/ci/test_check_repository.py"]} -->

## 2026-12-30 的核对范围

对比公开提交 `d8cd7c44` 和归档提交 `65a2aa2d` 的 Git 树。应用、共享模块、数据源、构建逻辑、Gradle 配置及包装器、工作流、CI 工具和 SkikoAgent 内容相同。旧实验目录、诊断工具、说明文件及资料不在一致范围内。公开开发仓库从前者独立克隆，保留已有公开实验目录，未将旧开发历史接入新提交。

原仓库的独立 Git bundle 已在镜像仓库恢复，核对 150 条引用并执行完整对象检查。主工作树和另外 15 个现存工作树均保留在原位。4 个工作树中的 73 项未提交资料逐件与源文件核对。受控归档的 229,689 个文件均已回读校验，另选一份工作树快照实际解压，其 21 个文件均与原件一致。一条登记的临时工作树目录已不存在，无法恢复其未提交状态。清单、原始日志及恢复回执不随克隆提供。

## 验证与限制

在新仓库运行 `python -m unittest discover -s tools/ci -v`。首次使用 Windows Python 3.12.0，两个既有 Windows 运行库夹具报告 `Truncated PE header pointer`。相同失败在原仓库同版本复现。改用工作流指定的 Python 3.11 系列，3.11.9 下 91 项通过。保留两次结果，不改动运行库检查和测试断言。

文档工具的 42 项测试在 Windows Python 3.11.9 下通过。修正公开基线的 6 处失效链接，其中一处原引 ADR 不可得，已标明原文件名和可核对的本文章节。保留旧 ADR 重号提示，按完整文件名区分。

首次[远端验证](https://github.com/Paxton-PKJ/yanamix/actions/runs/52697845856)在 `c11eaa9c` 暴露路径断言问题。Windows 运行器的临时目录采用 8.3 短名，Git 返回长路径。两者指向同一个仓库。本机将 `TMPDIR`、`TMP` 和 `TEMP` 同时指向真实短名后，`test_inspect_identity_and_default_command` 在原断言下失败，改为检查绝对路径和文件系统身份后通过。仍校验仓库 HEAD，其他汇总检查保持原有失败传播行为。

公开验证可按[工具说明](../../../tools/README.md)复跑。应用的实际播放、设备体验与历史性能采样不在本次仓库治理的本地验收范围内。
