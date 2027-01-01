# Windows x64 Nightly 便携版再分发审查

<!-- agent-docs {"kind":"work","status":"active","id":"fe4e281a-de2c-40cd-af3f-d8e7bebc07f4","scope":["development/ci","release/nightly","release/portable","platform/windows"],"sources":["docs/adr/4a7af3fe-0a11-4d29-97e7-abca3fed6be0-windows-nightly-portable.md","docs/architecture/player-backends.md","tools/ci/windows_distribution.py","tools/ci/windows_inventory.py","tools/ci/windows_nightly.py","packaging/windows-nightly/THIRD-PARTY.txt","packaging/windows-nightly/licenses/JVM-components.tsv"]} -->

2027-01-01 · 基线 [dev@b2329191](https://github.com/Paxton-PKJ/yanamix/tree/b232919178f80aaad9b90df72e111cfa0a1043ed)，本机独立工作树 `feat/windows-nightly-portable`。仅适配开发测试用的 Windows x64 ZIP，暂缓 x86 和 Linux。第 1 至 4 节保留首次离线审查与当时的缺口，**后续结论及一次性公开条件以第 5 节为准**。操作入口见[发行说明](../../../tools/ci/README.md#windows-x64-nightly-便携版)。

## 1. 制品范围与判断

使用 Windows、Corretto 21.0.11、仓库的 `gradlew.bat :app:desktop:createDistributable` 生成镜像。按发行说明运行 `package_artifacts.py` 和 `windows_distribution.py`。本机试包使用基线 SHA 和 `local-rehearsal`，包含未提交的工作树变更，不属于线上 `b2329191` 的发行资产。

| 核对项 | 结果 |
|---|---|
| ZIP | 179,385,005 字节，SHA-256 `08e6ed74ea5c22dadb8de9c451518082d5ea9f5f0af611f904205eed7fa6523d` |
| 审查指纹 | `b96bc550878ce8b71dcf3227c7e85e26bb0a4518954397074d830e1082efe772`。仅对应本机试包，不能据此授权托管机分发 |
| 镜像和架构 | 启动器未签名，旁有 `channel=nightly` 的 `portable.json`，无用户 data。检查了 67 个独立 PE 和 40 个目标平台加载的 JAR 原生文件，均为 x64。JNA、SQLite JDBC 的其他平台资源随通用 JAR 保留 |
| 全部平台清点 | 147 个 JAR，36 个识别为第一方，110 个应用依赖及 JDK 的 `jrt-fs.jar`。共 153 个原生库文件，其中 DLL 111 个。该统计含其他平台内嵌资源，独立启动器 EXE 另验 |
| 许可文件 | 42 个 JAR 内检出 43 项材料，105 个未检出，其中 70 个为第三方或未知。补入 10 个包外层材料文件。名称扫描、POM 和清单摘要不能证明全部条款均已满足 |
| 范围 | 本机验证 ZIP 结构、哈希与渠道、发布脚本及平台测试。未运行用户配置、未做安装或真实播放，未签名、未做公开上传 |

## 2. 依赖与许可证据

### 应用和 Java 运行时

[JVM 组件表](../../../packaging/windows-nightly/licenses/JVM-components.tsv)记录 110 项制品坐标、缓存原件 SHA-256、POM URL、POM SHA-256 和核对方式。将包内 JAR 文件名去掉 Compose 生成的后缀后，与本机 Gradle 缓存候选逐个比较 SHA-256。109 项与完整 JAR 相同。Skiko runtime 另按展开的三个资源核对。核对当时的 110 个 POM 均取自 Google Maven 或 Maven Central，未将这些项目的许可名称自动当作所有传递库的许可。

- 103 个 POM 声明 Apache 2.0，3 个声明 MIT，2 个 JNA 制品同时给出 LGPL 和 Apache 选项。MediaMP Windows runtime 双项声明见下。SLF4J API 2.0.17 的 POM 未直接列明许可，JAR 中 `META-INF/LICENSE.txt` 有 QOS.ch 的 MIT 文本。
- 随包补入 [Apache 2.0](https://www.apache.org/licenses/LICENSE-2.0.txt)、[Colormath 3.6.1](https://github.com/ajalt/colormath/blob/3.6.1/LICENSE)、[MaterialKolor 2.1.1](https://github.com/jordond/materialkolor/blob/2.1.1/LICENSE) 和 [Skiko NOTICE](https://github.com/JetBrains/skiko/blob/3956e988e6e93eaf1ee985d725049443e7845807/NOTICE)。JNA 5.15.0 和 SQLite JDBC 3.45.2.0 保留原件内的许可材料。需继续核实其他依赖的独立 NOTICE、修改声明和二进制内第三方库。
- `runtime/release` 标明 Java 21.0.11，所列 12 个模块都有 legal 目录，共 59 个文件。JDK 供应方依据本轮构建所用 JDK 和 CI 配置确认。仍需核实实际版本的源代码提供方式和附加组件条款。
- [Skiko 0.150.1](https://github.com/JetBrains/skiko/tree/3956e988e6e93eaf1ee985d725049443e7845807) 原始 runtime JAR SHA-256 为 `22a5e52c9fb4278f998785c5029d96f007c8eb8944f6eb0d3f4b06fb3775edcf`。解包的 DLL、DLL 摘要和 ICU 数据均与原 JAR 逐字节相同。DLL 摘要为 `5061ffbbfbad9fc8c6c8e0c1741b674c863293d3d071b061db9e6e0fc3ef1d38`。自有图集的 Skia 头文件许可已在 danmaku-ui JAR 中。仍需核对[完整 Skia 及其第三方材料](https://skia.org/docs/user/license/)，包括 ICU。
- 四款 MiSans 字体的 name 表标明版本 4.009。官方[协议](https://hyperos.mi.com/font-download/MiSans%E5%AD%97%E4%BD%93%E7%9F%A5%E8%AF%86%E4%BA%A7%E6%9D%83%E8%AE%B8%E5%8F%AF%E5%8D%8F%E8%AE%AE.pdf)第 2 条要求在软件注明、禁止改编或单独分发字体，副本须保留版权声明和协议。保留现有软件署名，并向 Windows Nightly 包加入版权和原始 PDF，SHA-256 为 `4a93a27cd2bd81b3b5ecfd0a853144a876fa26938a93a68443c67d74172fcb86`。本轮未将这些材料加入 Android 或正式版包，其他渠道应单独检查。
- 项目根目录未找到第一方 LICENSE。公开分发前由维护者确认项目自有部分的使用及授权说明，避免误用依赖的开源许可覆盖整个应用。

### MediaMP、mpv 和 FFmpeg

Windows x64 的 [MediaMP 0.5.1 runtime](https://repo.maven.apache.org/maven2/org/openani/mediamp/mediamp-mpv-runtime-windows-x64/0.5.1/) 与 Maven Central 的 SHA-256 相同，均为 `80da20bd37307f3848bb94e67dee067156dc2f264401814ca7705b33617a8a55`。POM 列出 Apache 2.0 与 LGPL 2.1 或更高版本。该 JAR 内未检出独立的第三方许可文本。以 [MediaMP 固定提交](https://github.com/open-ani/mediamp/tree/aef79a3d1a736cf40ecad68250a2e2f8ed92918b)的子模块和构建脚本为线索，不能从 POM 直接推断全部 DLL 的法律状态。

| 组件 | 实包证据与来源 | 缺口 |
|---|---|---|
| JNI、libmpv | `mediampv.dll`、`libmpv-2.dll`。上游指向 [mpv 0.41.0 提交](https://github.com/mpv-player/mpv/tree/41f6a645068483470267271e1d09966ca3b9f413)。随包加入 [Copyright](https://github.com/mpv-player/mpv/blob/41f6a645068483470267271e1d09966ca3b9f413/Copyright) 和 LGPL 文本 | 复核实际构建排除了 GPL-only 文件和相关依赖，确认生产所用补丁、编译参数和可替换性。上游明确指出单独设置 `-Dgpl=false` 不足以证明适用 LGPL |
| FFmpeg | [固定提交](https://github.com/FFmpeg/FFmpeg/tree/449453a9713aa1af31a12e148fb0caba80ed02d7)，随包加入 [LICENSE.md](https://github.com/FFmpeg/FFmpeg/blob/449453a9713aa1af31a12e148fb0caba80ed02d7/LICENSE.md)。7 个 DLL 为 avcodec 62、avdevice 62、avfilter 11、avformat 62、avutil 60、swresample 6、swscale 9 | 上游 [FfmpegTargets.kt](https://github.com/open-ani/mediamp/blob/aef79a3d1a736cf40ecad68250a2e2f8ed92918b/buildSrc/src/main/kotlin/ffmpeg/FfmpegTargets.kt) 的配置未见启用 GPL 或 nonfree。核实实际制品编译记录、静态编入部分及传递库 |
| 其他原生库 | 同一 JAR 另含 28 个 DLL，包括 libass、libplacebo、OpenSSL、GLib、FreeType、HarfBuzz、FriBidi、shaderc、Vulkan、GCC 运行库等。完整文件名、PE 版本和逐文件摘要见清单 | 按实际二进制逐一落实 MSYS2 等来源、版本、补丁、版权、许可及适用的源码义务。缺版本字段时不能仅由文件名猜版本 |

### 初次审查时的待办

1. 完成上表未闭合项和其他依赖 NOTICE 审查，按适用许可提供与实际 DLL 匹配的对应源码、补丁和构建脚本，核实可用性及提供期限。上游链接仅作定位。
2. 对照 [MediaMP 打包脚本](https://github.com/open-ani/mediamp/blob/aef79a3d1a736cf40ecad68250a2e2f8ed92918b/buildSrc/src/main/kotlin/mpv/MpvRuntimePublishing.kt) 查明加载和解包机制。以替换后的兼容库实测加载与回退，说明如何替换、如何处理已解压缓存，确保分发条款不妨碍许可允许的调试与修改。
3. 在隔离的 Windows x64 用户环境验证免装 Java 首启、登录、播放、字幕、弹幕、目录移动和同渠道覆盖更新。确认不读取其他渠道的凭据或数据库、不会打包用户数据。通过审查后再按手册为具体清单单独授权。

## 3. 暂缓 Windows 32 位

实际启动器、JVM、图形库与播放器均为 x64。当前 Maven 依赖的 [Skiko x86 目录](https://repo.maven.apache.org/maven2/org/jetbrains/skiko/skiko-awt-runtime-windows-x86/maven-metadata.xml)及 [MediaMP x86 0.5.1 POM](https://repo.maven.apache.org/maven2/org/openani/mediamp/mediamp-mpv-runtime-windows-x86/0.5.1/mediamp-mpv-runtime-windows-x86-0.5.1.pom)在核查时均返回 404。自有图集的编译器、SDK、资源路径和 DLL 加载目标也固定在 x64。恢复 x86 工作前需确认 32 位 JDK、Skiko、MediaMP 和图集的整套工具链，再在真正的 32 位 Windows 上验证。仅修改包名或在 64 位主机试运行不足以证明兼容。

## 4. 核验与恢复

- Python 3.11 下 `python -B -m unittest discover -s tools/ci -v` 通过 243 项，PowerShell 工作流模拟通过 11 项，签名夹具及 actionlint 通过。真实 ZIP 用匹配和不匹配的清单在隔离进程中测试，只有匹配时生成上传许可输出。未发起远端上传。只读核实历史首个 Android Nightly 仍能通过来源校验并命中相同配置，增加 Windows 后不沿用原跳过结论。
- 先以同一份原生输入编译两次，DLL 的 PE 时间戳与 SHA-256 均不同。使用 `/Brepro` 后两次及最终 ZIP 内图集 DLL 均为 `658435f404e8a0e20508c0131fa9cdf9c9d1c02f000654afe251d259e314baf8`。本机图集测试 21 项、便携测试 17 项通过。尚未验证托管机跨镜像复现性。
- 本机工作树内 `build/ci-packages/windows-portable/` 保存试包和校验文件，`build/ci-windows-inventory/review.json` 保存完整清单，`build/release-automation/windows-inventory/` 保存原始清点、POM、编译对照及早期试包，`build/release-automation/logs/windows-*` 保存日志。均为忽略路径。另有[编辑恢复清单](evidence/edit-recovery.json)，原件与实现补丁在本机 `docs/.private-archives/fe4e281a-de2c-40cd-af3f-d8e7bebc07f4/`。新克隆可查阅表格和复跑检查，不能恢复本机原始字节。

## 5. 对照官方声明后的复核与首次发行验收

维护者授权通过 PR 验证并合并，在材料和验收通过后手动发布一次含 Windows 的 Nightly。仅适用于本次开发测试版，不启用定时或自动公开。保留签名 APK，Windows 仅允许 x64 未签名便携包，附独立的源码 ZIP。以实际托管机清单、草稿和下载件的检查结果为准。本记录不替代法律意见或真实用户环境的兼容性测评。

### 许可和对应源码

首轮遗漏了 [MediaMP 0.5.1 发布方的逐制品许可声明](https://github.com/open-ani/mediamp/blob/aef79a3d1a736cf40ecad68250a2e2f8ed92918b/README.md#license)。Windows x64 运行时为 Apache-2.0 与 LGPL-2.1-or-later，使用 `-Dgpl=false` 的 libmpv，发布方明确支持动态替换并给出对应源码及构建脚本。Linux x64 和聚合制品的 GPL-3.0 声明不适用于此 Windows 坐标。本轮依据发布方声明、实包比对、源码与许可材料以及替换测试进行验收，无需自行重建全部上游二进制。保留第一轮指出的上游构建及静态链接范围的不确定性。

- [播放器材料](../../../packaging/windows-nightly/licenses/player/README.txt)登记了 [37 个 DLL](../../../packaging/windows-nightly/licenses/player/DLLs.tsv)。其中 28 个与 [26 个 UCRT64 软件包](../../../packaging/windows-nightly/licenses/player/MSYS2.tsv)的对应成员逐字节一致，所有配方都与二进制包记录的 PKGBUILD 摘要一致。其余 9 个为 JNI、mpv 和 7 个 FFmpeg 库，按 MediaMP 的实际发布 JAR、版本、配置字符串、子模块及补丁定位。未以自行重编译或包签名验证作为本轮证据。
- [独立源码附件](../../../packaging/windows-nightly/licenses/sources.json)包含 MediaMP、mpv、FFmpeg、dav1d、Corretto 以及 FriBidi、gettext、GLib、Graphite2、libiconv 和 libplacebo 的 MSYS2 源码包。六个源包的配方摘要与上述二进制配方核对一致。保留构建脚本与上游补丁，源包不得由空目录或单纯链接代替。每个成员上传前、合并候选时与发布前均按固定大小与摘要校验，历史记录按整包摘要复核。应用包包含[解包、构建、替换和回退说明](../../../packaging/windows-nightly/licenses/SOURCES-AND-REPLACEMENT.txt)。
- [图形材料](../../../packaging/windows-nightly/licenses/graphics/SOURCES.txt)覆盖 Skiko、Skia、ICU 74.2 和选定的第三方声明。核对了 Chromium ICU 固定版本、Skia 发布包、Skiko Maven 制品和应用实际 icudtl.dat。未逐对象审计所有静态链接依赖。保留第三方授权和调试修改权，未为第一方代码新增或指定开源许可。
- [材料摘要](../../../packaging/windows-nightly/licenses/materials.sha256)固定应用包内 53 份文件，加上清单本身共 54 份外层材料。维护者需在依赖、JDK 或授权材料变化时更新对应记录并复核。确认配套源码和可执行包同时可下载，再结束发布。

### 本地验证与限制

旧版原包与清单已核对后移至本机 `build/release-automation/releases-20270101/pre-supplement/`。新包使用与托管机配置对应的 Corretto 21.0.13.1.2。仅设置 JAVA_HOME 时 Gradle 守护进程仍选用 21.0.11，后续显式指定 Java 安装路径并重建，确认包内 `runtime/release` 为 21.0.13.1。新试包 179,618,837 字节，SHA-256 为 `ecd4c416737901b35b68c5c6c690cdea58f2634bbd0bf5d36d7945e5b06bace5`，仅供本地复核。本次使用 11 个原始归档本地离线生成配套源码包并核对全部成员。

- [动态加载探针](../../../tools/tests/verify_windows_mediamp_loader.py)以独立 JVM 核对原包、同名重打包、恢复原包和显式路径。实测每次默认解包均使用新的临时目录，9 个已加载模块路径与全部 37 项文件摘要吻合。原 JAR 不改动，同版重新封装成功，不能据此承诺不同 ABI 的兼容性。明确目录仅在上游 API 测试，实际应用按说明替换同名 JAR。
- [启动探针](../../../tools/tests/verify_portable_startup.ps1)在独占目录内对 EXE 的配置副本临时切换主类并恢复。三轮均使用内置 Java，首启、移动到含空格路径和同包覆盖保持 UUID、凭据前缀与合成数据库。一次启动后立即改名出现 WinError 5，稍后同目录改名成功。增加每轮包文件逐字节核对后复测通过，未确认首次拒绝原因。该探针不访问正式凭据，不代表跨版本升级或完整 GUI 实测。
- 合成媒体测试验证了 Windows libmpv 的初始化、解码、播放、暂停、定位、停止与截图。登录、字幕选择与用户隔离使用受控测试，不读取真实账号或用户数据库。保留用户环境、第三方修改版 DLL、硬件播放表现和跨版本升级的测试边界。
- 本机证据位于 `build/release-automation/releases-20270101/`、`build/release-automation/player-notices/`、`build/release-automation/portable-startup-proof/` 和 `build/release-automation/windows-loader-proof/`，不随仓库克隆。未将依赖归档、应用包或本机密钥提交到 Git。
