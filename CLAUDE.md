@AGENTS.md

## Claude Code

请优先遵守 AGENTS.md 中的项目规则。
每次执行任务前，先阅读 ./docs 下与当前任务相关的文档。

## Gradle 命令执行方式

执行 Gradle 命令时，必须使用 PowerShell 语法，通过 `powershell.exe -Command` 调用。
在 bash 中调用时，外层使用**单引号**包裹整个 PowerShell 命令，确保 `$env:` 不被 bash 展开：

```bash
powershell.exe -Command '$env:JAVA_HOME="C:\Program Files\Android\Android Studio\jbr"; $env:PATH="$env:JAVA_HOME\bin;$env:PATH"; .\gradlew.bat <tasks>'
```

禁止在 bash 中直接使用 `cmd.exe /D /C` 或 `./gradlew` 执行 Gradle。

`cmd.exe` 形态被禁的原因是**易错**，不是「不能用」：Git Bash 会把 `/D`、`/C` 及路径参数做 MSYS 路径转换，
不加 `MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'` 前缀时 cmd 会挂在交互提示符上、gradle 根本不启动，
而退出码看起来正常（假绿）。PowerShell 形态无此陷阱，故统一走 PowerShell。

需要实时进度时，用 PowerShell 内部重定向 `*>` 落盘并回显退出码（详见 AGENTS.md「观察构建进度」）：

```bash
powershell.exe -Command '$env:JAVA_HOME="C:\Program Files\Android\Android Studio\jbr"; $env:PATH="$env:JAVA_HOME\bin;$env:PATH"; .\gradlew.bat <tasks> *> build.log; Write-Output "GRADLE_EXIT=$LASTEXITCODE"'
```

不要在 bash 侧接 `| tail -N`：`tail` 要等流结束才能确定「最后 N 行」，会让日志全程 0 字节，看起来像卡死。
