# 历史资料查询

<!-- agent-docs {"kind":"index","status":"accepted","scope":["history/query"],"sources":["docs/history/paths.json","docs/history/archive.md","docs/index.md"]} -->

日常开发从[专题索引](../index.md)进入。公开基线沿用了旧文档的原路径，方便从现有代码注释查回来源。根目录的 PLAN、编号阶段计划和历史报告只用于追溯。旧文档中的已接受、已实现和测试通过均对应当时版本。

## 从旧注释定位当前规范

1. 在[路径对照表](paths.json)中按完整 `source_path` 查找。用 `public_path` 打开公开版本，再按 `current_owners` 核对当前专题。公开版与旧仓库的历史展示版可能有差异。
2. 同号 ADR 以完整文件名和标题区分。例如 [Navigation 3](../adr/0033-stage-8-navigation3-adoption.md) 和[弹幕匹配与渲染](../adr/0033-danmaku-match-and-render-rework.md) 都使用 0033。MediaMP 还有自己的局部编号。
3. `public_path` 为空表示没有对应的公开文件。可在[归档索引](archive.md)搜索标题、工作 UUID 或相对路径。索引覆盖原仓库的工作记录以及专题引用的受控来源。未列出的材料需回到对应版本查证。
4. 确认原文缺失时，写明证据边界。禁止重建或执行已退役的 Trellis 工作流。

## 验证旧版本

归档索引记录文件在旧仓库中的路径和 Git 内容 SHA-256。拥有原仓库或获准访问其镜像的维护者，可用 Git 在该仓库中读取和核对原始字节。以下命令接收索引中的相对路径作为最后一个参数。

```sh
python -c "import hashlib,subprocess,sys; print(hashlib.sha256(subprocess.check_output(['git','show','65a2aa2db7a5cced3d8a4397d0244aab826e6dc9:'+sys.argv[1]])).hexdigest())" docs/work/1c64a3a4-56fd-4bce-b1c5-501a0e86ccd9-first-repair-batch/record.md
```

公开克隆不含该提交、旧工作树、私有归档或采样原件。Git 内容校验不含工作树的换行转换。未提交或被忽略的文件单独按私有备份清单恢复。能恢复字节，也仍需原平台、输入和工具才能复算。详见[开发基线决定](../adr/3137bda2-693e-43c4-9336-b0b0d529a990-public-development-baseline.md)。
