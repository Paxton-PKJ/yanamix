# ADR-0071：应用日志落盘（滚动文件）

<!-- agent-docs {"kind":"historical","status":"historical","scope":["history/legacy"],"sources":["docs/history/paths.json"]} -->

本文件是退役/历史来源展示版。原路径`docs/adr/0071-application-log-persistence.md`，原SHA`2169726ec52129f1782d4edb71f35544a3c2fc174603af23f9aae00ae55a35a3`。旧状态、日期、Current Plan/GO/流程命令只表示当时记录，不作为当前指令；接受事实与局部替代不因归档抹除。当前归属：[logging.md](../../../development/logging.md)。


<!-- migration-b4-review:start -->

## B4来源裁定与当前归属（2026-10-04）

本批以`a49bfae6`审定来源；当前规则见[logging](../../../development/logging.md)。原状态、决定、修订、失败与验收正文保留；部分替代不宣布整份失效。

v2启动独立文件、内存查看/清空与异步磁盘分流取代滚动/prev-session；无界队列/flush非fsync/退出接线仍有边界。

读取范围及旧引用定位见[本批审计（归档索引）](../../archive.md#source-ad288b78c15cf70173226505de16576d099632b6)与[迁移映射（归档索引）](../../archive.md#source-64b57de1f3cdec771aa834ea7a4a8de35bae802b)。原Stage/Trellis/GO/旧执行命令不自动生效；本批不重跑业务、平台、性能或许可验证，不把原“已完成/待验”改成当前全通过。
<!-- migration-b4-review:end -->

- 状态：**Accepted / Implemented（2026-09-01）**
- 日期：2026-09-01
- 阶段：**P4 的前置**（不属于 P4 本身；与 P2/P3 无依赖）
- 关联：兑现 [ADR-0068](0068-local-first-write-queue-and-overlay.md)「一条阶段间依赖，须在开工前确认」；
  沿用 [ADR-0067](0067-storage-foundation-persistent-migrations-gc-roots.md) §3「库体积失控只有一个预警」
  的理由**拒绝**把日志并入 P3 那个 SQLDelight 库；
  保住 [ADR-0049](../../../adr/0049-log-viewer-detached-window-and-live-tail.md) 建立的
  `LogStorage.changes`「订阅即得一次」契约
- 实现提交：`db49e9e0`（LogSink 与 logs 目录）、`f757a051`（滚动文件与行编解码）、
  `a6a233d7`（PersistentLogStorage）、`9f384983`（生产 DI 接线）

## 背景

### 日志进程退出即全丢

`LogStorage` 唯一实现是 `InMemoryLogStorage`，纯内存环形缓冲。两处生产 DI
（`DesktopPlatformModule.kt:61`、`AndroidPlatformModule.kt:56`）都显式传 `maxCapacity = 2000`。

> **一处数字更正**：`InMemoryLogStorage.kt:16` 的**类默认值**是 5000，但两处生产 DI 都覆盖为 2000，
> 故 **2000 才是应用实际在跑的数字**，ADR-0068 记的「2000 条」是对的。5000 是没有调用点的默认值
> （另有 `MpvLogStore` 独立沿用 5000，与本 ADR 无关）。

ADR-0049 已解决「运行时看不到日志」（桌面端独立日志窗口），剩余缺口是**留存**：
进程一退出，全部历史消失。

### 为什么它是 P4 的前置

ADR-0068 引入待同步队列与后台同步器。真机上排查「为什么这条操作没同步上去」，
问题几乎必然在**发现时已经过去了**——用户先看到状态不对，才去翻日志。而那时进程可能已经重启过。
没有历史日志，这类排查只能靠复现，而写队列的失败路径（离线、令牌过期、多端冲突）恰恰不易复现。

## 决策

### 1. 落成滚动文件，不并入 P3 的 SQLDelight 库

| 判据 | 文件 | 那个 SQLDelight 库 |
|---|---|---|
| 读写画像 | 高频 append-only + 滚动淘汰 | 可重建的媒体缓存 + P4 的不可重建队列 |
| 迁移纪律 | 无 schema，格式向前兼容即可 | P3 刚建立 `.sqm` 迁移纪律与引用回收根 |
| 体积归属 | 独立目录，独立上限 | 库体积会被日志主导 |

第三行是决定性的：ADR-0067 §3 刚把「缓存大小显示」升格为体积失控的**唯一**预警。
日志表进那个库，等于让这个唯一预警从此读的是「缓存 + 日志」的和，两者谁在涨都分不出来。

### 2. `AppDirectories` 新增 `logs`，且**不在 cache 区**

桌面 `%APPDATA%/Yanamix/logs`，Android `filesDir/logs`，与 `database` 同级。

**不放 cacheDir**：Android 的 cacheDir 系统可随时回收，而本目录的全部价值就是「进程退出后仍然存在」——
被回收等于这项能力不存在。这与 P3 把数据库从 cache 迁走是同一条理由，不是新判据。

### 3. 形状是「内存快 + 磁盘久」，内存缓冲不删

> [!NOTE]
> **v2.0 部分 Superseded（2026-09-19）**：
> 如下「读：上次进程的来自磁盘段，首次读取时懒加载一次」已被推翻（详见决策 8 与 [变更提案（归档索引）](../../archive.md#source-76fee4cc874db2f55554f6b875c85b2055ce0183)）。
> 磁盘段不再进入实时查看器，查看器只读本进程内存缓冲（2000 条）。「写：双写且均不阻塞」原则继续有效保留。

`PersistentLogStorage` 组合既有 `InMemoryLogStorage` 与新的 `RollingLogFileStore`：

- **写**：两端各交一次，都不等 IO。磁盘侧只是一次无界 `Channel.trySend`。
- **读**：本进程的日志来自内存段；上次进程的来自磁盘段，首次读取时懒加载一次。

内存段容量沿用 2000，**内存侧行为零变化**——本 ADR 只是在其旁边多加一条磁盘通道。

### 4. 两段**不得相交**：给上次进程的数据一个本进程绝不写入的文件名

> [!WARNING]
> **v2.0 整段 Superseded（2026-09-19）**：
> 在 2026-09-19 裁定中，查看器不再合并「本进程 + 上次进程」，查看器仅直接读取内存缓冲，两段不再合并展示，故两段相交问题不复存在。
> 磁盘落盘改为「每次启动一个独立文件」，`prev-session` 继承文件与改名机制整段退场。

这是实施中唯一有实质难度的地方，且初版是错的。

初版让磁盘段直接读 `current` / `previous`。写完才发现：本进程刚写的条目**同时**出现在内存段与磁盘段里，
查看器显示重复；更糟的是本进程一旦发生滚动，`previous` 就被本进程的数据覆盖，
**重复范围随运行时长漂移**——这种缺陷在真机上几乎无法复现排查。

解法：构造时（同步，早于本进程第一条日志写入）把上次的 `current` 改名为
`app-log.prev-session.txt`，本进程从空的 `current` 开始写。磁盘段内容因此在整个进程生命周期内**恒定**，
与内存段**不可能相交**。

代价：磁盘上最多三段而非两段（上限相应记为 3 MiB）。这是正确性的必要开销。
上次的 `previous` 与更早的 `inherited` 一并丢弃——保留会让「历史」的定义随重启次数累积，
磁盘上限也不再是个定值。

### 5. 容量上限：数字由实测决定，且做成可失败的闸门

> [!NOTE]
> **v2.0 单段滚动上限退场（2026-09-19）**：
> 2026-09-19 裁定：单次启动内不设滚动上限、不限文件大小（实测单会话约 480 KB，MB/天量级，磁盘客观限制远大于此），亦不进行自动清理。
> 下文实测数据及 `MEASURED_ENTRY_BYTES = 256L` 仍作为有效经验记录与单条日志尺寸基线保留。

AGENTS.md 点名管辖本情形（「新增长度/超时/上限时的强制要求」）。四项要求逐条落地：

**① 为什么必须有**：append-only 文件无上限会随运行时长单调增长直到占满磁盘。
属「真实环境有客观限制」（磁盘容量有限），不是「看起来更稳」的防御。

**② 数字的依据**：取仓内三类真实日志形状编码后实测——

| 形状 | 来源 | 实测字节 |
|---|---|---|
| HTTP 图片请求（长 URL + 状态码 extras + trace/request/page） | `EmbyImageInterceptor.kt:93` | 195 |
| 缓存陈旧命中（中文 message + domain + operation + 两个 extras） | `CachingMediaRepository.kt:1140` | 228 |
| 纯业务操作（无 extras） | 会话恢复类日志 | 91 |

算术平均 **171 字节**，取 `MEASURED_ENTRY_BYTES = 256` 留约 1.5 倍余量。
单段条数取 4000（内存缓冲 2000 的两倍量级，不另造数量级）⇒ 单段 1 MiB、三段共 **3 MiB**、
约 13000~18000 条。

> **初版这个常量是拍脑袋的 320。** 反向红（临时改成 100）时测试打印出真实尺寸，
> 才发现 320 高于实测均值近一倍，遂按实测改为 256。这正是把它做成**闸门**而非注释的意义。

**③ 触发条件与影响范围**：一批写入结束后当前段 ≥ 1 MiB 则滚动一次，只丢弃最旧的段。
**不停止写入、不截断单条日志、不改变正常写入路径。**

**④ 可配置 / 可观测**：`maxSegmentBytes` 是构造参数；条数经 `LogStorage.getLogCount()` 可见；
滚动与失败经 `onFailure` 通道可见。

**明确没有加的**：任何时间阈值（不存在「N 天前的日志删除」）、任何「日志过多就静默停止记录」的兜底。
两者都没有依据支持。

### 6. 写入端拆出 `LogSink`，与读接口分开

`StorageBackedLogger` 原先依赖具体类 `InMemoryLogStorage`，只为拿到 `append`。
让它依赖 `LogStorage`（五个成员全部面向读取）会迫使任何写入实现都实现四个用不到的方法；
把 `append` 并进 `LogStorage` 则让那个接口的「面向读取」不再成立。故按能力拆两个窄接口，
具体实现同时实现二者。

`LogSink.append` 的 KDoc 把「不得让调用方等待 IO」提升为**接口契约**——它原本只是
`InMemoryLogStorage` 的实现形状，写成契约后落盘实现无法在此静默塞进一次同步磁盘等待。

### 7. 磁盘格式：手写行格式，不引入 JSON

`platform/api` 是全仓叶子模块，`commonMain` 当前只依赖 `kotlinx-coroutines-core`。
`LogEntry` 是扁平的、字段全为 String/Long/枚举的数据类，JSON 的表达力用不上，
而引入 `kotlinx-serialization-json`（虽已在版本目录里，但不在本模块依赖上）会让这个
被几乎所有模块依赖的叶子的依赖面变宽。

格式为 TAB 分隔的 `key=value`，转义 `\` TAB `\n` `\r` `=` 五个字符。
**关键选择是把 `LogContext.extras` 平铺成同级 `key=value` 而非嵌套**：嵌套会带来
「在已转义的值里再转义一层」的双重转义，那正是手写格式最易出错处。平铺后每个键、每个值
都恰好被转义一次。

真机日志证实转义确有必要：实测出现 222 处需转义的 `=`（如 `userId\ed4da...`、`serverName\enyamedia`），
以及中文与 emoji 服务器名（`这只猫😸Emby`）。

### 8. 按启动分文件（v2.0 新增，2026-09-19）

为彻底解决真机排查中新旧会话日志混淆、查看器定位模糊的问题，落实如下改动：
1. **每次启动独立成文件**：以进程启动时刻命名 `app-log-<yyyyMMdd-HHmmss>.txt`（本地时区）。若同秒内多次启动撞名，追加 `-1`/`-2` 等后缀，保证不覆盖。
2. **单次会话不滚动、不限大小**：一次会话约 480 KB，全量追加写入，完整保存本进程全部档案。
3. **历史文件不自动清理**：由用户手动删除；外部目录入口在工单 `.9b` 中建立。
4. **查看器只读本进程内存**：只读 `memory`（2000 条），不读任何磁盘文件。当单次运行超过 2000 条时，早期日志从查看器移出，但磁盘文件完整保留。
5. **清空只清内存**：点击「清空」仅重置内存环形缓冲，磁盘文件一律不动。
6. **旧格式文件不迁移**：旧的 `app-log.txt` / `app-log.1.txt` / `app-log.prev-session.txt` 原样留存目录中。

## 三个坑的处置

**坑 1：写日志的路径自己不能写日志。** 落盘失败走独立 `onFailure` 通道（默认平台 stderr），
**不经过 AppLogger**——那条错误日志会再次触发落盘、再次失败，无限递归。
同时**不静默吞掉**（AGENTS.md 错误处理原则）。`diskFailureReportingDoesNotRecurse` 断言
一次失败恰好上报一次。

**坑 2：`changes` 的「订阅即得一次」契约。** 保住，并单独立测（不靠 `InMemoryLogStorage`
那条测试代劳，因为本实现自己持有 `changes`）。

本实现比内存实现多**第三个**变更来源：磁盘历史懒加载完成。那一刻可读内容从「只有本进程」
变成「本进程 + 上次进程」，不发信号则历史要等下一条无关日志才显现。

> **初版在此也错了一次**：用一个协程订阅内存的 `changes` 再转发。`appendEmitsChangeSignal`
> 抓出问题——那样会在写入与信号之间插入一次协程调度，信号是否送达取决于该协程有没有被调度到；
> scope 一旦取消，`append` 仍能写入而信号彻底停发。改为在 `append` / `clearAllLogs` 里直接
> `tryEmit`，与 `InMemoryLogStorage` 的形状一致。

**坑 3：不重抛 CancellationException 的错误不得复制。** `writeBatch` 显式重抛。
仓内已有三处 `withStorageErrorMapping` 把用户取消伪装成失败（提案 §17.4 第 14 条，归 P4 修），
本类不成为第四处，并有断言钉住。

## 明确不做的事

- **不改 schema、不动 domain 类型、不新增第三方依赖。**
- **不做日志导出 / 分享**：本 ADR 只解决「留存」，「拿得出去」仍在此前待分配事项里。
- **不做 token 脱敏**：见下节的安全结论——扫描确认当前落盘内容不含凭据，
  故脱敏不是本 ADR 的阻塞项；但它已因落盘而**从可选升级为必须**，归后续 follow-up。
- **不动 mpv 日志**（`MpvLogStore`）：ADR-0048 决策 27f 已裁定它与应用日志是两条独立的光流。
  它同样进程退出即全丢，仍在 follow-up 里。
- **不改日志查看器 UI**：`LogStorage` 五个成员未变，查看器（含 DetachedLogWindow）零改动（注：查看器目录入口在 `.9b` 进行）。

## 安全影响

日志从「只在内存」变成「留在磁盘」，暴露面随之变化，故实测扫描了两次会话的落盘文件：

- `api_key` / `X-Emby-Token` / `password` / `secret` / `authorization`：**零命中**。
  凭据走请求头，不进日志正文。
- `userId` 与 `serverUrl` **以明文出现**。二者不是密钥（`userId` 是服务端标识，
  `serverUrl` 用户自己就知道），但它们此前只在内存里，现在留在磁盘上。

结论：**当前落盘内容无凭据泄露**，故本 ADR 不被脱敏阻塞。但导出功能落地前必须先做脱敏——
届时是把文件交给第三方，判据与「留在本机私有目录」完全不同。已写入 follow-up 并标注该项
因本 ADR 而升级为必须。

## 验证

### 单元测试（32 条新增，全绿）

- **核心**：`logsSurviveStorageRecreation`——写入 → 换一个不共享任何内存状态的新实例 → 仍读得到。
- 两段合并不仅重复、最新在前、`getLogCount` 不重复计数；等级与标签筛选在两段口径一致；
  `maxCount` 由内存段优先占满（内存足够时完全不读盘）；内存淘汰的条目仍在磁盘上。
- 滚动**淘汰最旧、保留最新、不停止写入**，磁盘占用受段数约束，时间戳单调。
- 不相交：本进程条目不出现在「上次进程」读结果里；本进程多次滚动后「上次进程」那段仍原样可读。
- 编解码：五个转义字符同时出现于 message（并断言编码结果仍是单行）、extras 键值含分隔符、
  中日文与 emoji、截断行/非数字时间戳/未知等级名/缺必填字段/非法转义序列均解为 null、
  未知键忽略（跨版本兼容）、每个 `LogLevel` 与 `LogDomain` 逐个往返。
- 落盘失败：内存日志不受影响、必须上报、**恰好上报一次**（钉住坑 1 的递归）。
- 取消不被误报为失败（钉住坑 3）。测试用 `Job.join()` 而非轮询 `delay`——后者在 `runTest`
  虚拟时间里立即返回，根本不会等到 IO 线程上的协程终止，断言会恒真。

**两处反向红**：① `MEASURED_ENTRY_BYTES` 临时改为 100，容量闸门按预期变红并打印出实测值
`[195, 228, 91]`；② 临时删掉 `append` 里的 `files.enqueue`，核心断言按预期变红（`but was:<[]>`），
另 8 条真正依赖落盘的测试同时变红。恢复后均转绿。

### 真机桌面冒烟（两次会话）

- 会话 1：启动后 15s 内 `app-log.txt` 出现，220 行，合法 UTF-8，中文与 emoji 正确往返，
  **零 Error / 零 Warning**。
- **硬杀**两个 Yanamix 进程（无优雅关停，是更严的验证），文件保留 62037 字节。
- 会话 2：15s 内出现 `app-log.prev-session.txt`，**大小恰为 62037 字节**，末行与杀进程前逐字节相同；
  同时新建空的 `app-log.txt`。跨边界时间戳严格有序（`...737103` → `...787076`），
  **两文件时间戳零交集**——不相交不变量在真实数据上成立。
- 顺带核对 P2 迁移过的页面：会话 2 出现 `hit_fresh` 7 次、`hit_stale` 13 次
  （会话 1 全为 `miss`），证明 P2 响应式读路径确实在从缓存供数并做 SWR；
  `Library` / `Favorites` / `AggregateHistory` / `Search` 四个页面作用域均有取数且零错误。

> **冒烟的边界**：上述页面核对**只基于日志证据**（页面确实初始化并成功取数），
> **未做目视确认**——无法驱动 GUI，故「不白屏、不无限转圈、内容能出来」的目视部分未验。
> 完整手动验证按既有裁定推迟至 P5 之后。

### 全量与 Android

- 全量 Desktop：**206 classes / 1593 tests / 8 failures / 0 errors / 0 skipped**。
  8 项失败与基线一致（4 项 `ResolveColorSchemeTest` + 2 项 `PlayerSettingsScreenDesktopTest` +
  1 项 `AppNavigationStateTest` = 7 项 G2 稳定基线，加 1 项已登记的
  `staleHitBackgroundRefreshInheritsParentTraceId` 波动）。`WindowsMediampSmokeTest` 本轮 5/0 全绿。
- **必须带 `--continue`**：不带时 Gradle 在首个失败任务处停止，只跑了 93 classes / 602 tests，
  会造成「测试数变少」的假象。
- **一处未解释的计数差异**：基线 1553 + 我新增 32 = 1585，实测 1593，多出 8。
  已确认**不是本次引入**：`git diff` 显示除 3 个新测试类外，只有 4 个既有测试文件各加一行
  `logs =` 字段、无新增测试方法；类数 203 → 206 恰为 3 个新类。两个候选原因（MediaMP smoke
  失败时报告的用例数较少；P2c→P2d 基线本身 1562 → 1553 而无测试被删）**均未验证**，
  按实测记录，不编造解释。
- **Android 单测记「不适用」**：全仓仅 `shared/platform/android` 有 `androidUnitTest` 源集，
  `app:*` 的 `testDebugUnitTest` 为 NO-SOURCE。本次新增实现全在 `platform/api` 的 `commonMain`，
  测试在 `desktopTest`。已验证 `:shared:platform:api` 与 `:shared:platform:android` 的
  `compileAndroidMain` 通过。
- 全部 Gradle 命令用 Windows `gradlew.bat` + Android Studio JBR，带 `--rerun-tasks --no-build-cache`。

## 后续

- 导出 / 分享入口 + token 脱敏：`stage-follow-ups.md` 待分配阶段（本 ADR 已把脱敏标为必须）。
- mpv 日志落盘：同上，独立条目。
- **关停时最后批日志可能丢失**：`flushToDisk()` 已提供，但生产关停路径未调用它，
  桌面端 `System.exit` 可能早于写入协程排空积压。属本 ADR 范围外，记入 follow-up。

## 修订记录

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-09-01 | v1.0 | 建立并实施决策：日志落成滚动文件而非并入 SQLDelight 库；新增 `AppDirectories.logs`（非 cache 区）；内存快+磁盘久；以「本进程绝不写入的文件名」保证两段不相交；容量上限按实测定数并做成可失败闸门；拆出 `LogSink`；手写行格式保持叶子模块零新增依赖 | 兑现 ADR-0068「一条阶段间依赖」，为 P4 真机排查提供历史日志。三处实施中被测试抓出的错误已并入正文记录：容量常量初版拍脑袋偏高、磁盘段初版与内存段重叠、`changes` 初版经协程转发导致信号依赖调度 |
| 2026-09-19 | v2.0 | 裁定推翻决策 3/4：按启动分文件持久保存（`app-log-<yyyyMMdd-HHmmss>.txt`），单次运行内不滚动、不限大小、不自动清理；查看器只读本进程内存缓冲（2000 条），清空只清内存；旧格式文件保留不迁移；存储层重构为 `LaunchLogFileStore` | 解决真机上上次进程与本次日志在查看器混淆导致无法判断修复是否生效的问题；职责清晰化为磁盘是完整档案、查看器是本次实时窗口 |
