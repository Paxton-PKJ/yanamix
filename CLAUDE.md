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
