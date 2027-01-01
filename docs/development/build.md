# 终端与构建规范

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["development/build"]} -->

来源：AGENTS.md 在提交 `aed3594259dfb37723cf8bacaa3c67b8ced417b3` 的对应章节。2026-10-01 获用户批准外置，原有要求继续有效。

## PR 自动验证

2026-12-29 用户要求编译、测试优先使用项目远端 Actions。本机仅补验远端缺少硬件、受控素材或其他确需本地条件的项目。清理限本项目已确认可再生的产物，先核实工作树归属、实际路径和独有证据，保留原始资料与其他项目的缓存。

[验证入口](../../.github/workflows/verify.yml) 对 PR、公开 `dev` 推送和手动触发调用[共享验证](../../.github/workflows/_verify.yml)。按[半自动验证决定](../adr/553e3429-6e32-4e05-9c3a-9b9a78374672-semi-automatic-pr-verification.md)，草稿和正式代码 PR 自动轻检分别返回 `draft-preview` 和 `pr-preview`。向已转正式的 PR 新增 `ci:full` 才触发当前版本的双端回归与按需打包。正式 PR 仅在整个差异符合现有文档白名单时可自动免跑并取得 `verify`。单端预测仅供观察。推送到 `dev`、手动完整验证和发布均运行双端回归。

验证流程的预检、回归、报告比较和汇总均使用托管 Windows 2025。Gradle 使用 Corretto 21 和 `gradlew.bat`，按[构建输入](../../tools/ci/gradle_cache.py)复用依赖缓存。完整回归仍强制执行任务，只有公开 `dev` 推送可写入缓存。桌面运行 `desktopTest :app:desktop:test` 和独立的图集冷启动测试。Android 运行平台与 MediaMP 的 `testAndroidHostTest`，编译并检查手机和 TV 的 Debug APK、清单和依赖。已移除独立 mpv 工程及其本地 ZIP 输入。

按实际 Gradle 退出标记、任务状态和本轮 XML 核对结果。仅有精确匹配的公开 `dev` 推送基线才自动比较。托管虚拟显示不证明真实 Direct3D 显示同步，主机测试与 APK 校验也不证明设备播放。手动构建、专项测试、签名草稿和环境配置见 [Actions 说明](../../tools/ci/README.md)。原 Windows 工作流的前提和反证见[首批记录（归档索引）](../history/archive.md#source-33168bae7460553a7c3af431ec10f6be93c94365)。

以下工作站规则沿用本机的 Windows JBR 路径。由 PowerShell 7 启动的 Gradle 若让 `build-native.ps1` 找不到 `Get-FileHash`，可在该次构建进程内将 `PSModulePath` 指向 `$env:SystemRoot\System32\WindowsPowerShell\v1.0\Modules`，保持原生输入校验。不要更改系统级环境变量。

### 构建约定与配置核验

- KMP 库使用 `yanamix.kotlin.multiplatform`。Android SDK 取版本目录，默认 namespace 由项目路径推导，保留已有包名所需的例外在模块内显式覆盖。commonTest 统一获得 kotlin-test。选用 Compose 桌面 JUnit 4 测试的模块使用 `yanamix.compose.desktop-test`，其他测试基础设施保持原配置。
- Android 应用标识和版本见[应用身份与测试依赖决定](../adr/81a5ba7b-dc75-47bc-a419-18e6a8413311-android-application-identity-and-test-dependencies.md)。Preview 和 Stable 共用官方安装身份，发布时显式递增 `yanamix-android-versionCode`。应用显示版本、桌面包版本和官方 Android versionName 共用 `yanamix-app`。
- 按[发布渠道决定](../adr/374295e9-306e-45ae-a173-e4c5404c6a1f-release-channels-and-android-nightly.md)，独立 Nightly 变体需同时提供正整数 `-Pyanamix.nightlyVersionCode=N` 和 `-Pyanamix.nightlySourceSha=SHA`，其中 SHA 为 `git rev-parse HEAD` 返回的完整提交。使用 `.nightly` 安装后缀和独立签名，版本名使用提交前 12 位。无密钥检查用 `:app:android-mobile:assembleNightly :app:android-tv:assembleNightly`，同次传入 `--no-configuration-cache -I tools/ci/build-model.init.gradle :app:android-mobile:processNightlyMainManifest :app:android-tv:processNightlyMainManifest`，再执行 `python tools/ci/check_build_model.py --nightly-version-code N --nightly-source-sha SHA`。本地试验不占用安装码。
- Windows ZIP 在打包时向 EXE 旁写入 `portable.json`，原始 Compose 镜像与 MSI 不写标记、不收录用户数据。便携目录、凭据和系统临时播放文件见[存储决定](../adr/429a9415-cd95-4031-8493-b58cb5da51f0-windows-portable-data-and-player-cache.md)。分发和恢复按[发行说明](../../tools/ci/README.md#android-nightly)执行。
- Windows Actions 的 Android 作业还运行两端 `processDebugMainManifest`。用 [Gradle 初始化脚本](../../tools/ci/build-model.init.gradle)记录实际 Android 配置和直接依赖声明，输出 `build/reports/build-model.json`。为确保该脚本随每次审计实际执行，只在这一作业停用配置缓存。随后用 Python 3.11 及以上执行[清单及依赖检查](../../tools/ci/check_build_model.py)。模型不含完整的传递依赖图，合并清单校验不代表 APK 已生成或能在设备上安装。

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

即使当前运行在 WSL / Bash 中，也必须走 **Windows 侧的 `gradlew.bat` + Windows JAVA_HOME**。
调用外壳统一用 `powershell.exe -Command`，外层单引号包裹，确保 `$env:` 不被 bash 展开。

强制命令格式（同时满足「真实执行」与「实时进度」两个要求）：

```bash
powershell.exe -Command '$env:JAVA_HOME="C:\Program Files\Android\Android Studio\jbr"; $env:PATH="$env:JAVA_HOME\bin;$env:PATH"; Set-Location "<worktree 的 Windows 路径>"; .\gradlew.bat <tasks> *> build.log; Write-Output "GRADLE_EXIT=$LASTEXITCODE"'
```

要点：

- `*>` 是 **PowerShell 内部**重定向，逐步落盘，`build.log` 在构建进行中即可读（2026-08-27 实测：真实 Gradle 任务下 3s/6s/15s 分别为 1180 / 7412 / 7632 字节）。
- 结尾必须回显 `GRADLE_EXIT=$LASTEXITCODE`，并同时核对 Gradle 确已启动、实际目标任务及本轮 XML/产物来源；不能把孤立退出码当成唯一通过依据。真实非零失败、取消/中断和命令未启动分别报告（见[质量规范](quality.md)）。
- 长任务配 `run_in_background: true`，再按需读 `build.log` 尾部看进度。

**`cmd.exe` 形态：必须带 MSYS 前缀，否则假绿。** 从 Git Bash 调用 `cmd.exe` 时，
MSYS 会把命令里的 `/d`、`/C` 等参数和 `D:\...` 路径当成 POSIX 路径去转换，`&&` 链因此被拆坏、
被 cmd 当成交互输入 —— 结果只打印 Windows 版本横幅和一个交互提示符 `D:\...>` 就挂住，
gradle 从未启动，既不刷新 build 产物也不写日志。据此判「通过」会得到**假绿**，且进程需手动 kill。

```bash
# 反例：无 MSYS 前缀，30s 后日志仅 127 字节，停在交互提示符，gradle 未执行
cmd.exe /D /C 'cd /d D:\... && set "JAVA_HOME=..." && call gradlew.bat --version'

# 正确：加 MSYS 前缀后正常执行
MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*' cmd.exe /D /C 'cd /d D:\... && set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr" && call .\gradlew.bat --version'
```

2026-08-27 单变量实测：两条命令仅差前缀，无前缀 127 字节挂死，有前缀正常输出 Gradle 9.1.0。
本节推荐的 `powershell.exe` 形态不受此影响（不经 cmd 参数转换），且能直接给出实时进度与
`GRADLE_EXIT`，故仍以 PowerShell 为首选；若沿用仓库历史记录里的 cmd 形态，**前缀不可省**。

其它禁止项：

- 不要使用 `./gradlew`。
- 不要使用 `JAVA_HOME=/mnt/c/... ./gradlew`。
- 不要创建 `/tmp/.../bin/java` shim。
- 如需动态获取当前目录对应的 Windows 路径，可用 `wslpath -w "$PWD"`。

#### 运行测试（默认验证入口）

运行验证**优先直接跑目标测试任务**，不先打包再验包（完整规则见[质量规范](quality.md)）。Windows / PowerShell：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
.\gradlew.bat :shared:video-player:video-player-ui:desktopTest
.\gradlew.bat :shared:feature:player:desktopTest --tests "me.paxton.yanamix.feature.player.PlayerRouteAutoNextTest"
```

要点：

- 目标名以模块实际配置为准：如上的 `:shared:video-player:video-player-ui`、`:shared:feature:player` 其 KMP 桌面测试任务为 `desktopTest`；Android 变体与纯 JVM 模块的测试任务名不同，先 `.\gradlew.bat :<module>:tasks` 或 `--dry-run` 确认再跑，不照搬旧草案任务名。
- 全量回归用 `--rerun-tasks --no-build-cache --continue` 并即时快照 XML（见[质量规范](quality.md)）；以真实退出标记与实际启动的任务/XML 取证，不只看孤立退出码。
- **不得**在无测试任务、`--tests` 无匹配、测试失败或素材 skip 时改用 `createDistributable`/MSI/APK 或启动应用兜底；无任务时说明检查过的任务名，失败如实报告。只有明确需要验分发包/安装/包内装配/人工设备体验的任务，才按已有授权执行必要打包（见[质量规范](quality.md)）。

#### 观察构建进度

- **不要用「日志 0 字节」判断构建卡死。** 若在 bash 侧接了 `| tail -N`，`tail` 按语义必须等到流结束才能确定「最后 N 行」，因此**全程 0 字节属于正常现象**，与构建是否卡死无关。要实时进度就用上面的 `*>` 形态，不要接 `tail`。
- 日志确实不动时，看累计 CPU 秒判进度，涨即在编译：

```bash
powershell.exe -Command 'Get-Process java | Select-Object Id,@{n="CPU_s";e={[int]$_.CPU}}'
```

- **多 worktree 并行构建会共用同一个 Gradle daemon 与 `~/.gradle`**，被阻塞的一侧可能长时间静默。此时**禁止** `gradlew --stop`、`gradle gc`、`git worktree prune` —— 会掐掉其它 worktree 里正在进行的构建。
- 若复用的daemon引用已被宿主删除的会话TEMP，导致Kotlin编译在创建 `.alive` 文件时抛 `NoSuchFileException`，保留执行前失败及0测试事实；可使用 `--no-daemon` 在当前有效TEMP下启动独立构建，不停止共享daemon。此方式已在图集接入的完整回归中验证，不能把这类环境错误计为产品断言失败。
- 构建被中断不等于失败。重跑看目标任务是否 `UP-TO-DATE` 即可判断上次是否已编完。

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

## SQLDelight Windows worker

来源：旧 database-guidelines 的 Query Patterns。SQLDelight 2.0.2 生成 task 使用 WorkerExecutor.processIsolation，Gradle 9.1 的 process worker 不保证继承 daemon 的系统属性或 JAVA_TOOL_OPTIONS/TEMP/TMP。

需要 SQLite native 解压目录时，必须设置实际 worker 的 forkOptions.systemProperty("org.sqlite.tmpdir", ...)，用 --info 的 worker command line 验证参数确实生效；Desktop Test worker 用 Test.systemProperty。现有入口为 yanamix.sqldelight.sqlite-worker，默认目录模块 build/sqlite-native，允许显式覆盖。不要增加 Linux Java shim。

## Shell 选择澄清

上文路径示例是历史已核实调用方式；实际使用的工具决定 shell 语法。FastCtx run 为 Git Bash，应通过 powershell.exe/pwsh 明确调用 Windows 侧命令。不要仅因工作目录有盘符就把 PowerShell 语法直接传给 Bash。

## Windows 弹幕图集 native 资源

Windows x64 图集链接器启用 `/Brepro`，避免相同输入仅因 COFF 时间戳不同而改变便携版清单。变更工具链后须重新核对 DLL 哈希及图集测试。Windows Nightly 便携包的单独检查、分发范围和回退见[操作说明](../../tools/ci/README.md#windows-x64-nightly-便携版)。

Windows x64弹幕图集使用固定Skiko/Skia ABI的本地JNI桥；[决定与边界](../adr/b7d12e45-a432-4a42-9753-ae3b9574c76f-default-desktop-danmaku-atlas.md)。普通 `run`、desktop测试及模块JAR所依赖的 `desktopProcessResources` 自动执行 `:shared:danmaku:danmaku-ui:buildWindowsDanmakuAtlas`，不用手动运行实验脚本或复制历史DLL。

- Windows源码构建需要已安装MSVC x64 C++工具链、vswhere、完整Windows SDK（UM/Shared/UCRT头和x64库）以及当前Windows Java的JNI头文件。任务通过vswhere和SDK注册信息发现路径；缺失时明确失败，不下载安装工具链，不跳过native资源冒充完整成功。
- 69份精确Skia头文件及LICENSE/来源SHA随源收录，构建逐项核SHA；不从docs或网络动态取头。`/MT`桥不依赖另行安装的MSVC动态CRT，产物和Skia许可证进入模块classpath资源。发行程序运行不要求安装编译器。
- Android编译不执行此desktop资源任务。固定ABI版本不匹配时运行失败，升级依赖须同步核头文件、桥和字形/生命周期验证。
- `:shared:danmaku:danmaku-ui:desktopTest` 覆盖CPU/状态行为，`:shared:danmaku:danmaku-ui:desktopAtlasGpuTest` 为独立真实Direct3D像素夹具，测试agent不进入应用资源。图形测试与app native窗口夹具顺序执行，避免窗口/呈现争用。
- `:shared:danmaku:danmaku-ui:desktopAtlasDrawTypePreparationTest` 独立启动冷测试JVM，使用真实`jdk.ClassLoad`记录验证默认renderer启动worker已解析冷绘制的Brush类型；普通desktopTest排除此类，避免其他raster测试先加载目标类型而污染前提。沿用普通desktopTest的Java launcher与classpath，实际执行捕获资源初始化，不创建窗口／假glyph。逐轮JFR保留在模块`build/diagnostics/class-preparation/`的独占UUID文件，长期必要证据另按work归档；不将该类加载条件测试当作显示帧时SLO通过。依据与真实红绿见[工作记录（归档索引）](../history/archive.md#source-e24f3d6979ce87bbfc8140f794377cd09a3694e8)。
- `:app:desktop:atlasPlaybackCompose` 与 `:app:desktop:atlasPlaybackDefault` 是显式视频对照测试，顺序执行于独立JVM。必须提供 `-Pyanamix.atlas.media`、`-Pyanamix.atlas.presentMon`、`-Pyanamix.atlas.pythonw` 的实际受控本机素材/工具；可用 `-Pyanamix.atlas.captureRoot` 指定独占输出，已存在的同名capture不覆盖。未提供素材不算测试通过，不启动正式profile/服务器或打包兜底。
- 含点的完整 `-P...=...` 参数在PowerShell中逐项加引号，包括传给Python验证wrapper时。采样秒数是显式测试协议参数，不成为应用运行上限；默认协议180秒，沿用图形夹具300秒终止预算。
- 两个 atlas 播放任务默认在 worker 启动时显式设置 `kotlinx.coroutines.debug=off`，匹配普通 `run` 未启用断言时的协程 debug 状态，同时保留 Gradle/JUnit 断言。`-Pyanamix.atlas.coroutineDebug=on` 是独立新 JVM 的显式调试对照；不在测试方法内改这个启动属性。该开关也影响协程 stacktrace recovery，不能把差异全部归为线程改名成本。
- `:app:desktop:atlasCoroutineEnvironmentTest` 不播放视频，验证真实 EDT 上协程的挂起、恢复、身份区分与线程名还原；分别运行默认和显式 `on`。播放回执另保留实际 debug 值、断言状态、首次 Host 线程名和 coroutines 来源。旧 `auto`/`on` 采样保留其原配置，不能视为新的 `off` 结果；修正只对齐一个诊断维度，不证明与普通运行完全等价，依据见[残余显示保持记录（归档索引）](../history/archive.md#source-e24f3d6979ce87bbfc8140f794377cd09a3694e8)。
- `-Pyanamix.atlas.cohortWidthPrefetch=true` 是默认关闭的同批测宽诊断：沿用原50ms发射前视跨度，将准备范围限于当前游标最近未来项起点的同一有限窗口。每次真实draw最多提交一个请求，完成不递归调度，遇过滤/无轨/已到发射期仍停止；普通启动和未覆盖的测试继续最近单条策略。采集driver可用 `--cohort-width off|on` 做同源码对照，实际值记录在 `cohort_width_prefetch`；它不表示显示保持已消除，依据和局限见同一残余保持记录。
- 残余保持driver的 `--observer pipeline` 显式选择 `tools/diagnostics/SkikoAgent.java`，观测Skiko同步边界及调度协程分段；默认 `none` 仍不安装代理。当前版本还包围非native的 `Direct3DContextHandler.flush(LayerDrawScope)`，实际JFR验证其为drawAndSwap直接子span。pipeline不采逐字形构建，不把跨挂起区间当一次绘制；新增边界也增加观察成本，比较须核源码/JAR身份，不能据一轮显示差异宣称收益。
- pipeline另记录`Paragraph.layout/paint`、独立测宽、Paragraph capture和整请求图集build边界；180秒有效播放已验证这些边界实际产生事件。`analyze_font_requests.py`检查有效播放回执、新XML和必需字体边界，再按UI/worker投影wall时间与时间重叠；它不观测完整Compose测量入口、所有字体解析步骤或原生等待对象，不把重叠当作持锁证明。新增事件与旧observer的观察成本不同，不能直接把不同版本间的长帧差异归为产品收益。
- 系统补采 `scheduler_capture.py --gpu` 显式选择单一 `GPU.light` profile（已含CSwitch/ReadyThread/ProcessThread、DxgKrnl及stackwalking），默认仍为无stackwalking的 `CPU.light`。可显式转发 `--observer pipeline` 和 `--cohort-width on|off`；沿用同一独占UUID与原180秒协议，不自动提权、不取消其他会话。GPU观察成本更高，成功preflight不等于已取得GPU ETL，实际损失/时钟与provider覆盖在收到新收据后核验。
- `scheduler_capture.py --gpu --observer pipeline --tail-trigger` 是默认关闭的尾部触发采集：使用内置 `GPU.Light.Memory` 循环缓冲，在首次真实热态atlas绘制之后，首个成功且完整起于armed之后的 `flush/swap/update` 单次wall达到25ms时保存自己持有的WPR；原180秒夹具继续保存完整JFR/CSV。25ms来自本次25–44ms调查条件，不是产品SLO；多个较短阶段叠加的显示保持可能不触发。marker由独立daemon线程原子发布，UI/render不做文件IO；controller每0.1秒检查marker，沿用已有采集工具的就绪轮询方式，不设新超时。无触发时仅保存测量结束时的内存尾段并明确标记；实际保留范围、丢事件和marker与显示保持的关系都须离线核验。该内置profile本机配置约1976MiB系统/事件缓冲，内存与观察成本不能忽略。直接atlas任务对应 `-Pyanamix.atlas.tailTrigger=true`，要求method observer；Compose夹具不支持。当前已通过有限JVM策略/IO测试、实际10秒atlas入口及真实180秒无触发WPR尾段保存，尚未验证命中后的提前保存。
- 循环缓冲的kernel与GPU provider可能保留不同时间范围，`EventsLost=0`不代表没有覆盖掉前缀。`tail-trigger-23`的CSwitch最早约+30.92秒，DxgKrnl最早约+153.81秒；早于GPU留存的空表不能排除GPU工作。早期Thread/Start被覆盖时，旧完整轨迹分析器的PID/lifetime前提不成立。新增`ThreadIdentityExport.java`和`analyze_tail_scheduler.py`只在唯一非virtual JFR线程的事件前后界、匹配ETW退出记录、无冲突生命周期及独立xperf进程/QPC见证全部成立后，分析所选区间；不回填原始二进制的未知PID。`EtlBounds`导出各provider/CPU的观测首尾，`analyze_tail_cpu.py`将xperf标签用于选定CPU时隙投影。CPU归属包括中断工作，跨核累计不当作墙钟或独占用户态CPU；具体结论见[本轮记录（归档索引）](../history/archive.md#source-e24f3d6979ce87bbfc8140f794377cd09a3694e8)。
- `--gpu-cache zero|128m` 是显式缓存诊断，分别将 `-Pyanamix.atlas.gpuResourceCacheLimit=0|134217728` 对应的既有 `skiko.gpu.resourceCacheLimit` 送入atlas测试worker；`default`或缺省均不设置。128MiB来自实测阻塞分配和固定Skia默认256MiB预算的对照，零值是缓存排除条件。播放夹具断言并记录实际SkiaLayer的配置值，环境任务覆盖worker启动属性。零缓存已有持续绘制退化反证；128MiB的一轮系统对照未出现旧后段256MiB新分配，但仍有显示保持，普通默认和其他负载尚待验证。均不作为产品预算或显存硬上限，默认策略不改；依据与限制见上述[残余保持记录（归档索引）](../history/archive.md#source-e24f3d6979ce87bbfc8140f794377cd09a3694e8)。
