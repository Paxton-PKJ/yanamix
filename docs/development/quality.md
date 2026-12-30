# 质量与错误处理规范

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["development/quality"],"sources":["docs/fix-reports/danmaku-render-frame-pacing.md","docs/fix-reports/danmaku-motion-clock-resync.md","docs/fix-reports/danmaku-loaded-notice-banner.md","docs/fix-reports/danmaku-scale-with-window.md","docs/fix-reports/stage-8-page-entry-loading-state-investigation.md","docs/fix-reports/stage-8-library-browser-cache-schema.md","docs/fix-reports/stage-8-details-episode-preview-selection.md","docs/fix-reports/stage-8-details-four-experience-fixes.md","docs/fix-reports/stage-8-search-empty-suggestions.md","docs/fix-reports/stage-8-search-filter-options.md","docs/history/archive.md","docs/fix-reports/stage-8-android-system-back.md","docs/fix-reports/stage-8-desktop-embedded-titlebar.md","docs/initial-changes/2026-06-09-default-player-backend-mpv.md","docs/initial-changes/2026-06-29-danmaku-module-group.md","docs/initial-changes/2026-06-30-danmaku-compatible-provider.md","docs/initial-changes/2026-07-21-video-player-backend-mediamp.md","docs/research/desktop-transparent-overlay.md","docs/research/desktop-transparent-overlay-summary.md","docs/research/step1-execution-report.md","docs/research/step2-execution-report.md","docs/research/step3-execution-report.md","docs/research/step3-final-report.md","docs/research/danmaku-engine-integration.md","docs/research/image-loading-strategy-grilling.md","docs/research/server-management-and-aggregate-media-ux.md"],"archived_sources":["docs/history/migrations/af681ce8-ac74-4aea-a801-3f38cf21c883-document-memory-migration/migration-map.json"]} -->

来源：AGENTS.md 在提交 `aed3594259dfb37723cf8bacaa3c67b8ced417b3` 的对应章节。2026-10-01 获用户批准外置，原有要求继续有效。

## 运行验证的默认与证明范围

来源：2026-10-12 用户明确要求“运行验证尽量通过直接 gradle 运行测试，而不是打包测试”，落实取舍见[资料边界与直接验证决定](../adr/002bd1bc-1cde-4e1e-9c25-3b2c4b29b091-agent-material-boundary-and-direct-gradle-validation.md)。

- **默认直接 Gradle 目标测试**：Gradle 模块按任务发现真实测试任务与受影响范围，用 Windows Java + `gradlew.bat` 直接跑单元、集成、受控组件与针对性 native 测试（见[终端与构建规范](build.md)），不先 `createDistributable`/MSI/APK 再验包。文档工具等非 Gradle 工具保持其对应检查入口，不为套用本规则增加 Gradle 包装或应用打包。
- **各环节只证明其范围**：编译/`compile*` 只证明可编译，`--dry-run` 只证明任务图，打包成功只证明包能生成，人工/设备反馈只证明所观察场景；**打包成功不能替代测试通过**，反之亦然。保留真实命令、实际启动的目标任务与退出证据（XML/退出码），区分取消、无可用任务、fixture/素材 skip 与真实断言失败。
- **受控例外**：只有明确需要验证分发包、安装行为、包内 runtime 装配或人工设备体验时，才写明直接测试不能覆盖的具体内容、必要产物与操作范围，按**已有明确授权**执行对应打包/安装/启动；已有授权不重复审批。测试框架内的受控测试不属“自动操作正式用户应用”。
- **禁止兜底**：测试失败、无测试任务或素材 skip 时，不得擅自改用 `createDistributable`/MSI/APK 或启动应用“兜底验证”；用户未授权该类操作时说明缺口，不自动打包/启动/复制 profile。测试本身也不得越过正式应用、真实 profile、网络与自动化点击的既有授权边界。
- **测试素材最小化**：普通测试优先 fake/合成夹具/独占临时配置；确需真实 profile 时写明必要性、任务范围与清理，不因隔离复现顺带复制完整真实 profile、凭据或数据库。
- 本节不引入新的超时、长度或重试上限。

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


## Testing Requirements



- Mutation evidence must preserve the exact production patch and the tested source version (source
  snapshots or hashes), together with the command, real exit marker, and test XML. If an assertion
  or fixture changes after the red run, repeat the mutation for that test; an older failure is not
  evidence for the revised assertion.
- 行为变异必须在目标行为上失败。旧 ADR-0069 client-clock skew 样例仅适用于历史增量同步：时间戳相等断言失败不证明丢条目。当前同步已取消增量过滤，不得为复刻旧测试恢复已退役接口。
- Full verification uses `--rerun-tasks --no-build-cache --continue` with Windows `gradlew.bat`.
  Snapshot XML immediately after the full run and before any targeted rerun; retain both runs.
  A targeted run's other copied XML files are historical evidence, not newly executed tests.
- Compare failures by fully qualified class and test name, not only by aggregate count. Equal
  failure totals can conceal a different failing test; classify each new identity separately.
- An asynchronous initialization-window test must keep initialization suspended with an explicit
  signal, count calls at entry, and assert the intended old snapshot without extra CacheOnly network
  calls. Use different old/new items to prove that a post-commit read selects the new projection.
- A production hook alone does not make a test production-equivalent. Media datasource fakes must
  honor MediaQuery.mediaTypes on browse, watchHistory and favorites, not only in one custom handler.
  Assert the actual page query shape: LibraryStateHolder uses Movie/Episode for continuing, while
  Episode favorites need their own coverage; a Movie-only favorite test proves nothing about them.
- Preserve device feedback verbatim, including failures after synchronization or manual refresh.
  Old-build success is not current-build evidence. If a device disproves closure, mark the earlier
  conclusion Superseded and retain its XML as evidence for the narrower tested conditions.
- An unchanged test body and a passing targeted rerun do not prove an extra full-suite failure is
  pre-existing flakiness. Keep its causal relation to changed production code unresolved until an
  actual comparison establishes it. P5 staleHitBackgroundRefreshInheritsParentTrace is a historical example, not a declaration that the current test remains unresolved.

## P5 历史证据的采信边界

来源：[G1（归档索引）](../history/archive.md#source-f9441bbe15ba2763be6072a5d4bdf3c301bc3301)、[G2（归档索引）](../history/archive.md#source-3442add01e33ab13428768b0b0a18a2ce0677d07)、[G3（归档索引）](../history/archive.md#source-f609ecc22cb2b6295622d6f2b2db4ff904ed67ed)、[G4（归档索引）](../history/archive.md#source-27afa9413ab876b24dbaaa153f0da9d44052075e)、[G5（归档索引）](../history/archive.md#source-6eb223019b4df60c4db6c8d19fc30a6b1a646f17)。2026-10-02 全文核对报告，在 `e3e8c25e` 定向读相关测试和装配，不重跑业务验收。

- 测试名、目录名与勾选不是判据：G1 的 progress-green-valid 实际为行为红，另一个 green 目录是编译失败；G5 两次准备失败也不是行为红。函数名保留 userDelta 不表示当前仍用增量 API，实际前置和断言必须随版本核对。
- 生产 hook、真实查询形态、完整装饰器委托和用户页面效果是不同层次。当前 CountingMediaDatasource 的普通 browse/watchHistory/favorites 分支已按类型过滤，但自定义 handler、第二快照分支和具体用例仍需单独核对；原 G1 收藏 hook 仍只测 Movie、已看用例的查询类型为空，不能单靠这几条声称所有 Episode 页面场景被覆盖。
- JUnit 失败身份用 XML 解析器按 testcase 的 failure/error 子节点读取，不能以正则跨配对 `</testcase>` 提取：通过用例可为自闭合标签，正则会把后一个失败错配给前一个通过项，而 suite 总数仍正确。保留提取脚本、双方原始 XML 和更正记录；无法取得原 XML 时只引用报告结论，不声称重新核验身份。
- 测量须写清计时范围、客户端、版本来源与请求形态。G2 的2333条/1请求/3.5192067秒只属于当时 .NET HTTP 下载、解析及覆盖检查，不含SQL、UI或凭据读取；保存 profile 的版本不是当场版本探针。当前生产已不走顶层全量，不把该值当预算、超时、规模上限或当前初始化耗时。
- 人工确认记录须区分“通过”“未提供”“无法构造”“用户豁免/允许收口”；旧构建通过、截图或自动化不能代替指定构建的书面确认。后续清单重编号或换项目时按项目语义关联，不能用同号推定同一项。G4 后文的用户收口裁定有效，但其末表第4项已从季计数改成离线收藏、第3项缩写为断网起播；保留这一差异，不伪造原四项同构建全部实测。

G1/G3 的旧撤回、G4 的后续用户裁定与两轮全量220/1740/8及220/1740/9各保留其时点。后续实现或定向复查通过不能追溯改写失败；不按旧父任务的五项门禁重启当前开发流程。

## P4a–P5f：纠偏本身也须核对

来源：[P4a 验证复核（归档索引）](../history/archive.md#source-5f895ef28b132c81610919be1433ba63a052d303)、[P4c（归档索引）](../history/archive.md#source-1093ca935e87e980571f70b1e14e148badb7f670)、[P5e（归档索引）](../history/archive.md#source-ce971227afb4ea515bf6fe3e35e1b95fae2ec68b)、[P5f（归档索引）](../history/archive.md#source-dab5645675e21973da3635f76f90a5bf48132d37)；2026-10-03 读取九份本批报告全文，定向核对 `4896f30a` 与历史 `ab37725d`/`09d1c431`，未重跑业务或读取私有 XML。

- 纠正旧推断不等于新的解释天然正确。P4a 队列恢复的唯一键冲突推翻了初报“瞬态波动”；P5e 时钟变异的“只测轴隔离”又被历史测试源码推翻：实际先比较 metadata 时间戳，再比较 user 不变。但时间戳红仍不证明后续条目遗漏，不能用测试名或已有行为断言代替该版本的真实失败位置。
- P5f 旧红 XML 与后来前移的成员断言版本不同；续做先因缺媒体实体失败，补独立实体前置后才得到列表漏项红/绿。该准备失败保留为失败，不计有效变异。后来加强窗口测试导致整文件哈希不同，只有已逐字核对的时钟函数可以继承对应证据，不能把不同整文件哈希说成同一冻结快照。
- “落库失败”按实际注入点解释：P5c/P5f 早期缺 library_id 在 groupByLibrary 校验处失败，不能称 SQL 写到一半的回滚证明；当前同名测试已在成员 INSERT 抛错，并播种单值水位断言不变。该断言也不独自证明所有表逐行回滚、通知和磁盘恢复；当前两条 Date 失败测试不是旧双轴用例原样重跑。
- 生产接线要独立验证：P4c 手工构造同步器的算法测试曾全部通过，真机却因懒 DI 无消费者而零请求；eager definition 断言、启动日志、队列终态及离线 UI 操作各自取证。后来的 Desktop 请求200与队列归零不代替尚未确认的断网/恢复目视场景，也不把 P5d 的显式内部同步前置称为 app 入口验收。
- `.dll.lck` 的随机UUID清理标记、目录权限故障、loader回退和最终任务失败分别判断。P4a复核明确并非可一概忽略的噪声；P4c“无害回退成立”只能解释当次任务继续，不是普遍无害保证。P4c补实际worker属性的历史修复不授权现在改配置；现行操作入口见[构建规范](build.md)。
- P4a复核的213/1622/9与data-only 30/344/0分开，不能把后跑绿写回全量；P5a–d的217/1687/7、P5e的219/1699/8、P5f旧219/1705/8与续做220/1709/9→7各守原范围。P5f旧第八项实际是PlaybackLoop Ready/Paused，不是同轮已通过的Anime4K；app JVM四例为补跑既有测试，不是P5f新增。
- P5f跨测试后台写异常是 `UncaughtExceptionsBeforeTest`，不等于轮换断言红；24例联合定向绿及最后全量中两类日志测试通过不证明清理竞态已修复。保留失败来源与当时未修状态，后续日志方案替代按已审日志专题解释，不恢复旧滚动实现或把旧未勾选当当前执行授权。

## 响应式读取与日志归因的反证纪律

依据P2四报告、手动刷新/重定向报告、序号身份/后台来源报告全文，2026-10-03在 `be7bb840` 裁定：

- 日志计数先核对调用位置：建立段日志不能当SQL发射次数；表级通知不等于每次通知都重订阅，也不能从JOIN条件推导listener粒度。P2的有限空闲窗口零增长支持该次观察，不证明所有输入下永不再现。源码存在无结果终态与用户真实四症状的因果、GUI验收不是同一证据。
- P2重订阅报告曾把症状3全归洪流，后续症状报告明确独立Corrupt路径；序号报告又记录重复LazyColumn key和用户滚动验收，不能沿用“查看器崩溃只由OOM”概括所有时点。29条同文本只定位一组候选，28/28、771/780与52/57来自当时DB分类，不从模糊reason文本直接复算，也不推广到当前缓存。
- 原分类报告由EnableUserData和hint=0反推实际响应含IsFavorite，受mapper缺省false影响，证据链不充分；22份样本应按服务器版本、请求与实际类型限定。报告“6个未带参数构造器”的列表实际列7个，保留矛盾，不在缺历史完整调用清单时自行统一17/11/6。修复后章节与末尾“未做任何修复/测试仍红”并存是时点叠加，不恢复旧停工要求。
- 日志分组`.11`的joined与终态是交叉维度，39/7/31/4不能当互斥桶相加证明81全覆盖；无终态本身不证明全部是取消。`.12`旧metadata与其余提交成功也不单独证明某次异常的类型或彻底排除该身份的等待；保留原报告/工单的归因和验证边界。
- `.11`实际四轮变异含M1b零红，开跑前取消红来自cachedLoad，不能采纳ADR §28i残留的“删observeCachedResource ATOMIC即红”。`.12`首轮5例4红，第5例原本即绿后由M4守护；四个红包含三异常出口和一个诊断记录断言，不是四种后台异常路径。报告恢复哈希dc6abb9b与表中c9ba1cb7不一致，ADR后者口径另记；未取原副本不替历史证明恢复同源。
- 来源机制测试、生产壳层接线、颜色文本测试与目视效果分开；SessionRestore改null曾零红、outline真机不可分、`.12`未上真机均保留。历史207/1595/8、231/1888/8及模块绿不改写成全绿；suite集合未减少不等于无业务回归，后续通过不追溯修复旧失败。

本批只做静态与版本化fixture结构核对，未跑业务测试或私人取证；不因发现覆盖缺口自动扩成实现任务，不增超时、重试或截断。

## 跨快照现场推断

来源：[P5i（归档索引）](../history/archive.md#source-74f95a6956685d7dd487ec761b71110858168bb1)、[P5j/P5k（归档索引）](../history/archive.md#source-e5c976c620a0a43d2ec0f972e2bf997442153da2)、[P5m（归档索引）](../history/archive.md#source-0e1a045a5054715928ba28ee9e67fc55c55ba763)。区分已记录的事件、持久状态复算、代码路径和待验证的因果；异常类别不直接等于根因，首条异常命名不等于受影响总数。

比较不同现场副本时，匿名scope编号只有在映射明确继承时才能关联；行数差、target/kind交集不证明某个队列id的连续生命周期。副本完整性检查不等于数据库与滚动日志在同一瞬间采样，缺少响应时间/终态不等于未发请求或服务端未生效。确认报告原文与来源可用性，原XML/副本不可得时只引用报告级结论，不补造重新取证。

唯一标记日志测试证明的是原因可见性，不是业务效果；历史编译失败或英文-only断言与锁定语言不符不计入有效红绿对。针对外部事件重读的测试也不代替首帧覆盖或交替修改两集的组合验收。后续人工批准/豁免与旧失败分别保留时点，不把未确认的时序推测升格。

## 重建证据与执行前失败

来源：[P5n .2e（归档索引）](../history/archive.md#source-f36fcc96287ea79bbdbe3d032a88aa10ab89d8fa)、[P5o .3（归档索引）](../history/archive.md#source-5194b7b11742cf7b9e8dae3faed4fc6625d238f2)、[P5p .3/.7（归档索引）](../history/archive.md#source-7d7c6b4c13fd383992a7e9bccbe78dd5613a74bb)。红态源码丢失不能只靠XML证明单变量；后补绿XML、从原文件加补丁重建的变异副本必须标明版本和重建方式，不冒充当时封存原件。fixture修订后要让旧实现真正到达目标断言；仅因缺Date在准备路径失败，不证明“禁止枚举”断言有效。

执行前重定向失败可能让Gradle从未启动，却保留上一个LASTEXITCODE=0；验收必须同时确认命令实际启动、目标任务及新产物，不能只看孤立退出码。P5p .7已记录该假绿并重跑。本批文档检查与临时测试clone不替代业务运行或最终版本clone。

版本/范围不同时不强行合并数字。报告间的请求总数、失败身份拼写或总量矛盾保留并标未重核；“模块未改+定向后来通过”只支持更窄观察，不能独自排除跨层回归。计时公式区分SQL调用数、数据量/CPU、合成库与磁盘真机；旧基准阈值不升级成产品限制。

## 清理与分支交付证据分层

来源：[P7（归档索引）](../history/archive.md#source-8d56849c00ac35cb90fdd34fddc5eebca21e095b)、[分支收尾（归档索引）](../history/archive.md#source-38454e442b3369d35efa95f3048b75697c73bbf7)、[最终交接（归档索引）](../history/archive.md#source-01a535f3c11f760f6f668cfa6bc39c32000cedc2)。2026-10-02 在 `50dfa683` 裁定报告全文及选定源码/提交；未重跑业务门禁或读取原始私有运行资料。

- “阶段完成”不等于全绿：P7 最终为223/1821/8；BR.1为240/2123/7，BR.3a为240/2148/7，后续BR.3b/3c仍有失败，BR.3d才报告2149/0。后来的测试修正不追溯抹掉旧失败，也不把“历史相同身份”自动当豁免。P7三任务含Android host，BR桌面门禁不含，数字不能直接相减为新增测试数。
- 测试名、注释和迁移SQL不代替断言覆盖。区分版本红、行为红、fixture自身错误；P7.6 JDBC多语句种数未执行完造成的红不能当有效变异。P7.3曾在stash窗口跑回归并作废该轮，文档所记当时删除事实保留，不把缺失原件当可复查证据；今后保持测试期间源码冻结及完整前后哈希。
- 分组清单只说明归属，不证明各中间提交可独立构建；最终树相同也不证明每组通过。保留 BR.3a 的42、BR.3c的48、BR.3d的51个文件各自时点，不混成一份清单。被中止的run-01只有基线无构建结果，不能与run-02拼成一次成功。
- 构建退出码、实际任务图、XML时间/来源与解析结果共同取证；模块路径含android不代表执行了Android目标。旧残留XML不计本轮但不删除，迁移任务成功仍可带native DLL告警，不能写“日志无异常”。部分文件哈希不证明全工作树未变。
- 启动应用会迁库、刷新和补发队列，不是只读检查；真机操作按profile、条目及副作用授权。队列为空不单独证明同步成功，总行数变化不单独证明GC正确，用户未报告异常不等于未走场景通过。

历史本地集成可由祖先提交 `1d7f4961cb3efd675fa7f4015bea279ec8413788` 核实，其树与最终交付 `4cd6a869` 同为 `d0e75e98fd937ca9303237ce69f30c57e599dcb5`；报告顶部“随后合并”是当时状态，不表示该历史分支今天仍待集成。提交说明中的2149/0与迁移/编译结果仍属历史报告证据，不冒充本批复跑；这次历史授权不授予文档迁移分支合并、推送或部署权限。

### BR.2 专项红绿与复核口径

来源：[F1（归档索引）](../history/archive.md#source-2ebe83c1e58e87c9780b08348fcb144ec9abe72b)、[F2（归档索引）](../history/archive.md#source-0cf8fe317fada0c8806bc9ecfde307e4c5a11e48)、[F2a（归档索引）](../history/archive.md#source-69ced8dad5d3eef6e816b391a0c93976bb789ed7)全文；`eb2a7a96` 静态核对选定测试，不重新执行历史业务验证。

- F1 T1/T2/T3有旧实现红轮，T4/T5/T6表中“红”是推导，T7修复后才新增；N1/N2各只还原一个调用点、分别跑T1/T3，不是七例全部变异。T6收紧null断言后有独立绿轮，不能继承不存在的旧红证据。
- F1首次全量768/1、隔离诊断1/1与末次768/0并列保留；调用链未经过改动文件、后跑通过或用户未报告异常均不能单独证明无因果。违反停止指令后的额外诊断/重跑不因后来测试变更被追认授权；BR.3c后续同步修正与当时未决状态分时点解释。
- F2的两条旧用例改写与新增六条Holder/两条UI用例分开计数，表中十行不是十个新增。首轮注释编辑作废使实际Gradle调用为八轮，不能只数七轮有效表。通配符还匹配CrossServer类：主审75=55+4+16、F2a85=65+4+16；后者编译依赖可UP-TO-DATE，不称又一次无缓存全量。
- F2a repro/N1证明旧资源回放机制，N2证明资源先确认后不能无条件重新挂覆盖；run-02只为mark记录修复前行为红，unmark有绿轮，不能说两例均已独立红绿。run-01的data768/0与run-02的details123/0保持批次分离。
- 日志p=Favorites不区分单服/聚合，不能凭页面标签认定具体入口；同步2xx/Completed也不包含UI逐帧。F2a“电影资源更密集”已撤回，不能重新用作根因。源码未变与原路径不可用分别报告，不能用当前代码补造原XML。

F1 §2指向不存在的§5.5；F2 §8的“§3/§6”缺少清楚的文件归属，原默认null描述在F2报告§2，替代条款在ADR-0047 §6/§7。保留原文，在迁移映射明确定位差异；文件链接检查通过不等于页内锚点和证据表语义已自动验证。

## 聚合与卡片历史验收的范围

2026-10-03 以 `330a6f69` 裁定八任务目录与六报告，定向读生产页、Holder 和断言；不重算旧 XML、截图或重新运行业务。

- 卡片排序报告的首轮“红灯”来自 `stableOrderByCrossServerCardState` 缺失而编译失败；海报报告 v1.192 也记录编译红。它们约束接口准备，不能计为旧实现到达目标断言的行为变异。首项 diagnosis 的 278→214、几何 1→2、快拖松手和反向逐帧红各有具体版本/入口；后续 v1.24/v1.25 技术替代不抹掉旧红，也不继承旧算法全部验收。
- Desktop production-page 测试证明所构造状态的布局/按钮回调，不等于真实服务器请求、设备焦点或动画观感。标题间距使用既有容差；captureToImage 后只断言像素非均匀，不是 golden 截图比对或所有文字可读性证明。Missing/NotFound Holder 两例只断言重新传入的候选集合；不能由此证明完整链路请求数、当前来源永不重复解析或任意并发隔离。
- 当前 blocklist 测试已适配 Resource，旧 favorites()/continueWatching() 不恢复。早期 collectFavoriteItems/collectContinueWatchingItems 会遍历有限 fake Flow、忽略外层 Failure、按每台后续非 revalidating 发射覆盖 map；其“集齐即停/首个终态”注释不等于实际生产长期收集保障。后续 BR.2 favoriteUpdates 显式 fail 外层、逐份加工是另一入口，不能追溯修复旧 helper 的断言边界。Episode/seriesRef 去重用例和 Movie 策略用例各守范围。
- 收藏过滤报告两条 data 全量失败与隔离重跑通过并存；仅凭后来通过和“既有”称谓不能证明与修复无因果。海报报告 v1.177 首轮缺 import、v1.189 SettingsRouteKt 类加载失败、v1.190 的目视通过被用户后测推翻、v1.191 以后多轮按要求未 Desktop Run 均保留；不把这些轮次拼成当前全绿或真机通过。
- 旧过滤提交 c03e037b 对象存在但不在本基线祖先链；a8771114 是祖先。不能把 task 空 commit 字段改成猜测提交，也不能据非祖先直接推定当前完全没有过滤：当前公共过滤已存在，但聚合搜索分类事件接线仍有差异。来源状态裁定与材料审阅各自保留，不重新执行旧 Trellis 命令。

## 拖拽、弹窗与侧栏证据边界

2026-10-03 按五任务目录32材料和五报告裁定，核对 `0201637e` 的生产组合/队列/选定断言；不重跑业务、读取私人截图或 XML。

- 标注测试注入方式。服务器可见换位一例LongPress，两条底部自动滚动用例默认Press；三例均只留最后 committedOrder，没有回调计数。研究中的“生产手势长距离范式”不能越过这个边界；显示后段项和 index > 0不等于任意目标/成员保真。上边缘、离边停止、滚动边界、快释放与取消仍按报告未验范围保留，不由库存在或 TypeOrder另场景测试补证。
- TypeOrder前置研究记录的是改造前缺口，后续用例已补上下边缘、跨区和最终草稿；不能因旧研究未覆盖就声称当前没有这些用例。三向 release最后可见Rect的零容差断言与 reducer cancel分开；报告只修release原点，不把 insertion差异升级为已复现缺陷。本批未重跑旧红轮或证明任意中断交错。
- 标准弹窗初次浅/深目视后又有多轮生产红绿；保留240dp整体最小高度导致底边62dp、行72dp和长标签删除不可见等原时点。四个当前布局测试仅指定640×480dp Surface与默认MaterialTheme；截图写PNG/非单色不是人工复验。旧001762d提交与后来未提交的ToggleTag改动并存，不用task in_progress或全勾选替它们统一结案。
- 侧栏报告称缺少专用Compose交互验收设施是当时范围；当前已有导航scaffold Desktop类，但其唯一测试是隐藏导航的全屏内容边界/像素，不涉及钉选排序、未消费点击、DPAD、裁剪、抖动相位或真实长按。两条 SidebarServerMutationQueueTest 只测顺序与结果型Failure后丢弃已排队第二项，不包含真实Repo/UI、抛异常或scope取消恢复。
- 来源提交、task空commit字段和implement的“未提交/已提交/重建旧提交”分别核实。原build截图路径是否存在与“重新查看/重新运行”分开；缺原XML时不重算报告测试数。旧页面的固定槽位红不迁作当前库算法验收，UI队列也不与媒体持久意图队列混算。

## 主题、过渡与性能来源的采信

2026-10-03按`f48c85a3`裁定四目录与六报告；CSV仅结构/组计数，JFR仅身份，不复跑测量、解码运行事件或重算百分位/收益。

- 固定480ms视觉序列与Transition true-idle重叠窗口不是同一统计对象；前者包含门控后主题阶段，不能凭整体成本最大否定机制或凭重叠排序宣称总成本消失。原overlap-01两方向为负、overlap-02两方向为正，不是单轮“两负两正”。摘要与CSV分组数对应仅证明条目口径，不验证百分位、刷新率、墙钟误差、JFR热点或因果。
- 主诉“媒体库详情”是LibraryBrowse，不是Details。B为持续动画区间，C后来拆为C1组合/布局与C2首绘；计时区间、首冷样本、库ID/条目数、配置/图源分支和物理像素/dp均必须记录。根composable/measure/draw counters不是整棵子树或GPU全部工作，waitForIdle泵异步effect不自动变成composition成本；1×1 fake NETWORK结果也不覆盖真实解码/纹理上传。
- 保留120→165Hz/8.33→6.06ms和掉帧9.09ms口径更正；这些仅属原显示器/实验判据，不设项目SLO。B/C表、早期93%目标页/纹理主体和两blur阈值归因已被后续2×2、来源页/存储读与图片档位实验更正；旧P1实施后因用户UI缺陷回退并冻结，不恢复低分辨率blur建议或GC/96MiB参数。
- 初始无元数据目录的30–50图、300ms crossfade、预期60–80%收益和阈值是待验证方案，不是结果。fillrate首版纯色不可导航、来源路由误标混合桶、物理窗口与图源分支、未标注图片档位和C2双峰均保留；noImages还删除painter/Compose，不是只去像素。单机/单服务器、跑间方差、额外六站点无前后测量不推广全场景收益或“峰值恒1/方向永不负”。
- 原11失败与报告stash比较是历史报告证据，本批不取XML确认，未统一判flaky或全绿。协调器当前六例/栈内三例、登记两例、交接五例的字符串/模拟信号与App接线及性能分别验证；编译红与行为红分开，helper旧“无首帧风险”注释不覆盖第三空档例。同URL相等赋值与协作取消不冒充重复发射或抗取消验证。
- 精确字符串在有限refs的-S未命中，不足证明“从未提交/任何形式从未实施”；保留报告撤回旧记忆的结论与范围，不恢复旧方案。本基线仍有FrameProbe及实验装置，旧“用完删除”不是本批清理授权。PowerShell日志编码按实际版本/BOM/源编码处理；旧“*>一律UTF-16LE”不能推广pwsh7，本批7.6.6日志前缀无FF FE且为ASCII，不推定所有旧日志同编码或丢字节都不可恢复。

34份任务叙述/汇总材料与16附件分级登记：8CSV字段/计数对应已核，8JFR只核大小/哈希；未声明的sampleBoundary/window不补默认事实。完整源范围见迁移映射theme-transition-performance-v1，不把旧“唯一总账/待办/删除装置”升级为当前流程或业务任务。

## 弹幕反证、模拟帧与当前未完成目标

2026-10-03在`e99166c0`裁定四目录23材料和八报告；读取Host/State、编排、设置链路与选定测试，不跑业务、真实高密度片源、截图或性能。来源范围见迁移映射`danmaku-settings-clock-render-v1`。

- 分配/布局优化保留，但用户同场景仍顿挫，不能继续把已降低的短命分配当该症状确定根因。后续tick→sync→tick的期望32/实际16ms旧红与当前四同步测试支持有限重锚序列，不证明所有后端事件顺序、首帧/buffering、长时漂移或真实运动匀速；没有原XML/日志时只引用报告历史结果，不声称重跑红绿。
- 模拟120帧cache例实际是Int泛型loader的120次getOrPut；高密度seam实际是手动tick后的索引/集合比较。它们没有Canvas、TextMeasurer实测、VSYNC/GPU/GC或逐帧位移统计。两D5 Holder例为顺序fake，不能证明独立composition即时重组、长按/焦点或并发存储。纯函数/源码接线/渲染/运行反馈分别取证。
- notice报告“28 tests通过、仅1项失败”不能拼成全绿；“既有无关”属于原报告归因，本批不补原XML证明因果。后续fixture换same-text/100ms和注释“相同错峰”也需实际复算：rollingEntryJitter种子含text hash及playTime，当前两条jitter为−276/−176ms、有效入场4724/4924ms，间隔200ms。仍小于所构造占用条件不代表注释的100ms不变量正确；静态复算不是Kotlin测试执行或真实随机分布测量。
- 缩放先核实际坐标调用：旧height/density不随resize改变的结论错误，当前width/s、height/s才产生固定P高度；注释残留、数学推导和设备验证分开。notice“不早于当前/完全从右缘”已被取消clamp修订，合成宽度回收例不证明含背景padding的全部像素边界。
- 四任务metadata completed/空commit与实施勾选不同步；亚毫秒实施项未勾选，当前tick仍整毫秒量化，不能用旧运动测试或归档标签关闭16.666ms目标。真实路由JSONL与_example分开，归档后旧研究路径按原来源定位，不执行Trellis。源状态保留，不新建业务门禁或默认把旧未决项视为授权实现。

全部参数沿既有代码/决定，未新增长度、超时、密度或缓存上限。相关ADR仅列明条款关联，B4剩余来源及B5最终clone/真实新会话入口仍开放。

## 播放器呈现、native窗口与后端选项的证据边界

2026-10-03在`aa0b4678`裁定六目录37材料及九报告，定向核源码/断言，不跑Gradle、真实窗口/播放、原生API、画质或性能。范围见迁移映射player-presentation-lifecycle-v1；相关MediaMP四报告/完整ADR仍另批保留。

- step1–5“完成描述过度”修复、首帧Loading假设被Playing仍白框推翻、OSD Lua/转义/行高因子失败和AltSnap v1至v6每轮反证分开保留。缺函数的编译红不是Native行为红；后续helper存在/编译成功不补v6用户中断轮或GUI待验。旧删除探针、临时clone/上报issue和不可控API建议不自动授权执行。
- resize helper两布尔断言仅证明宿主不卸载；三个RecordingFullscreenHost例只验证状态/placement传回/重复调用，不操作真实Win32。六退出模型/颜色例无AnimatedVisibility、真实surface或最后帧，Fake pause例只验Paused，不断言回调数量、Buffering/失败或完整cleanup。keep-awake无本批OS实测，setter未核返回不当系统已批准。
- geometry、3×3锁边、delta和popup坐标用合成数字验证；native工具线程/EDT/Skiko重绘/region生命周期要独立取证。sync返回true但bridge缺失仍可显示、Canvas无region直接跳过与overlay失败隐藏不同，不能用pure bounds测试关闭全屏/DPI/最小化/跨断点跟手。Volatile depth不是跨线程原子保证，不因短区间注释推定全部回环已排除。
- MediaMP首个position近似无硬“一帧”延迟上界证据，classic playback-restart也须按各后端实际事件验证。native smoke为无媒体创建/属性/surface协议；Performance/Off手注尺寸并读shader列表，不是Quality/视觉/HDR/PGS电影效果。当前PGS用例只读四属性，三个EngineSettings例只常量/类型；严格parser两例不覆盖当前editor或backend无效行抽取，拒绝选项Warning与真正应用成功分开。
- stats3/4高度断言用31行和标定1.1模型，8–18 clamp另有1000行取8例；不能称任意新增行仍3/4内。静态同公式复算1000×8×1.1=8800>540只是模型反例，不测真实libass；不为纠正文字新增行数上限或砍字段。恢复默认55也不是用户旧字号快照恢复；font/body两次写入不是事务，partial failure不能据此宣称零副作用。

十九Markdown/十二JSONL/六元数据分类型登记：十JSONL_example，两增强JSONL为实际spec/设计路由；旧initial路径按建设期档案定位而不执行工作流。planning/in_progress、空commit、未勾目标与当前局部实现保持不同事实，不自动填业务验收。所有既有参数原样，本批不新增限制/回退，B4剩余来源/完整ADR与B5最终clone/真实新会话入口继续开放。

## 播放链路、交互与缓存报告的断言边界

2026-10-03在`49ed7ce5`全文审定九播放报告、四MediaMP局部报告与一缓存调查；规则分别归播放契约、MediaMP集成、UI通用和弹窗。本批只运行文档治理检查，不重跑Kotlin/native业务、Gradle、应用、真实HTTP流/低盘或性能实验。

- fake clock的9→10秒、重复checkpoint和stop样本证明顺序业务调用，不证明生产HTTP节奏、多个collector并发幂等或任意旧session永久去重。progress sink用例只断言传给fake列表且reporter未调用，不证明真实队列落库/同步成功；生产行为仍按本地意图规范。MockEngine的Long.MAX_VALUE query/body与source顺序不证明真实Emby不转码或PGS成功。
- 语言formatter/resolver与倍速/手势纯函数断言分别证明样本归一化、选择、格式和数学映射，不能代证设备亮度/硬件键、手势取消、长按恢复、返回键或TV。共享倍速的4×上限与配置倍率5×不同；首次longPressNoDragKeepsBase期望值写错、后来两位小数修订保留，不把首轮红改成产品缺陷。Fake缺SpeedChanged不能由native编译绿补成fake端到端已验。
- 旧MediaMP报告记seeking monitor/16ms和seek buffering true→false，当前WindowsMediampPlaybackLoopTest已经改为等待上游SeekCompleted，只另断言非buffering时有非负速率。原地重载例等待PositionChanged并断言Playing，没有新epoch像素/起播精确5s断言，SharedFlow replay也不是新媒体事件证明。布尔play-action和首帧mask测试只守投影；resize两Boolean仍不代GPU/ring或多显示器体验。
- 三cache override用例只创建native实例读参数；MediampCachedRangesTest用lavfi，允许空ranges，forEach端点断言可零次执行。缺Windows或cutoff缺YANAMIX_CACHE_PROBE_URL时直接return，不把runner绿计作真实网络验收。64MiB cutoff样本的文件增量<8MiB不是产品超限硬界，不检查回访请求计数、低空间卷、写属性拒绝或新load重新开启。
- DiskCacheCutoff纯函数的null/触线/重复/内存分支与生产usableSpace>0归一化分开：纯函数可接受0，生产0为未知；已有读属性/set失败Warning与标记先置位边界需独立测试。解析器为顶层字段最小解析，不从非null推导整个JSON/区间集合完整正确。现有无媒体参数回读不保证长片体量/设置覆盖后仍生效。
- 缓存调查的六岛共存、后续GOP更密时ranges可见、1–2段prune和metadata512KiB实验是不同条件；同时保留无效片源/旧server残留/Gradle参数未传的反证。原报告84.2MiB与翻转后80.3MiB、注入64MiB触发77.4MiB均按其物理读数原样记录，不凭叙述重算或修正。用户8月15日GB级成功与低盘未验分开，旧“既有失败无关”不由本批文档绿补因果。

关联ADR仅核列明条款，不整份标已审；旧PNG/XML/原生库及运行日志此次未读取，历史命令不自动成为新执行清单。全部原参数不变，没有新增生产上限、超时或回退。

## 页面加载、详情与搜索来源的验证分层

2026-10-03在`ae7c9001`全文裁定六报告，含851行页面调查；不以原“唯一台账/主诉结案”覆盖后续Resource、本地用户态与正式迁移。旧Phase 2统一排期不恢复，调查的“六个内容页”实际枚举七项等历史数字原样保留，不为凑统一进度重算。

- 调查的C1 mean39.59→30.46、median39.44→28.57和末六样本38.24→26.23属旧单变量A/B；C2双峰/库构成污染限制、红检与flaky声称保留，不将差异百分比当当前收益、确定因果或全平台结论。本批不读原UTF-16LE运行日志、不重算测量或补缺XML；“data全树零withContext”“无Flow/共享过渡”等零命中只属原基线。
- 0052–0059逐轮旧自动化和8月26日用户人工确认保留原时点，不能因ADR早写待验而抹掉后来确认，也不把后来确认补成当前所有UI/session/抗取消已验。旧手写schema维护、CachedContentRefreshed、provenance与人物不可缓存已被后续替代；400ms重入仍未复现。blob自身清理与保护根、先显示缓存与真正刷新成功须按不同证据核验。
- 详情初始目标测试只断言播放目标/显式选择/简介；首载复用已有detail的fake计数不是端到端三个HTTP证明。resolve失败例用ExternalFailure和fake计数3，证明局部循环耗尽，不验证错误资格、真实HTTP、存储选择读取失败或所有取消。手动刷新门闩例保真sources可见且次数1→2，dirty返回例维持1；换目标例验证完整详情投影清真sources，不验证selectSeason/selectEpisode继承cachedSources的缺口。
- SearchStateTest覆盖顺序建议、刷新成功/失败和筛选数学，未构造query A/B抗取消、重复刷新、刷新中改filter或慢建议/搜索交错。MockEngine hints包装/裸数组/空映射与标准Items参数只验证样本请求；fallback断言用contains(Items)，不单独排除Items/Latest后缀，当前endpoint事实须读生产代码。Genre/Tag两页3行与Years“1/1967/2024”不证明任意服务器分页、变动总数或所有合法年份表示。
- 建议当前自定义布局的150ms冻结、单行长文本与旧FlowRow不同；本批相关测试不渲染该建议云。详情Logo/简介/capsule样本、节点状态与源列表字段不代真实图片/GPU/大字体/TV；报告Test Plan/命令清单未写通过时不补造成功。旧Genre编译绿不证明旧库升级/故障回滚，正式迁移另遵守现有存储验证。

本批仅运行文档工具和保全检查，未运行Gradle、Kotlin/UI业务、数据库升级、应用、真实服务/图片/窗口或性能；关联ADR只核条款不整份结案，没有新增生产限制、重试或回退。

## 跨层、复用与验证

2026-10-03在`07c54f4c`审定六份overlay研究与Step 1–3交付记录（1400行），按窗口样式观测、源码、编译、接线、几何/像素与平台/性能分层，不将六份互相转述算作六次独立实测。

- 详细v1.1的A1/B2/C2与总结v1.0硬件强句、Step 1旧B1/4K60FPS和“核心验证完成”并列保留；GO不等于兼容性/性能完成。旧输出无独立CPU/GPU/FPS原数据，源码能看到delay循环计数/静态60但不能反推当时present帧率；已纳管Probe使用当前catalog，未重跑构建/窗口或取新输出。
- Step 2的SurfaceFlinger/零拷贝/60FPS和纯UI“易测试”是架构解释/预期，不是设备测量。原98 tasks含78/20，Step 3 build含14/84，最后compile含11/19按各轮保持；task数/文件行数不转化成测试例数或独立执行次数。v1.1的补齐菜单/错误与旧未勾项分时点，不删除原反证。
- Step 3“核心完成未集成”→热区/WndProc“全部技术要求编译通过”→后来源码接线已修且真实冒烟待验是不同状态；PLAN已历史，待办Superseded不授权恢复Step 4–8。旧所有WndProc自然EDT、DeferWindowPos减少闪烁和DisposableEffect自动生命周期不能代证线程、原生返回、异常恢复或无泄漏。
- 缓存轨道wiring是生产公共组件的整帧像素样本，回调为空；action/图标/格式/手势数学与WindowProc几何测试各有边界。Static80/200px热区、viewport区域函数参数和真实Popup/中心控制/键输入不混同；没有因局部像素绿就证明owned窗口、focus/z-order、所有DPI/多显示器/AltSnap真实运行。

本批未跑Gradle/Kotlin/native/UI业务、Probe、真实播放/窗口/Android设备/GPU性能，不读取私人运行日志/XML/截图/凭据或外部库字节码；原实验代码/探针和所有参数保持，未新增限制、回退或清理流程。原研究与后续修复源码并列，完整ADR/MediaMP集成及B4/B5仍开放。

2026-10-03在`756257a4`审定两平台报告与四初始结构提案，保留原Decision/Follow-up、外部参考、多轮证伪和未验。初始结构已经归档/薄入口，提案审定不重新启动Stage或修改业务架构；猜错ADR-0032文件名不是来源缺失。

- Android报告的用户提供logcat与本机adb无设备分别记录；旧removeLast反汇编检查不是本批当前产物检查。push/pop/canGoBack模型及两入口BackHandler静态接线不证明Android预测式手势/TV设备/页面按钮，也不证明排序、sheet、预览、player、NavDisplay/Dialog的完整优先级组合。
- 标题栏初期无native、后续JNA、四轮控制失效/DPI/原点/发布更正均守版本。旧背景称四类却列五项不自行统一；v1.25底栏让位被后续需求推翻，运行命令清单不补成功。旧“自动适配任意DPI/回退可用”须按实际坐标/返回值/部分失败收窄，当前无列明CaptionHitState/WindowProc实机断言；全屏RecordingHost与其职责不同。
- MediaMP提案理由“上层全不动”与Impact中的API/UI透传并列，六月默认mpv与七月并存/当前桌面默认分时点。Koin工厂测试只检查eagerInstances的bean元数据，不启动容器或构造工厂，不证明成功创建后才固定能力、失败回滚或native效果；提案箭头链不当作真实Gradle依赖审计。旧平台统一目标、非破坏/零回归和全勾清单不关闭占位平台或制品许可。
- compatible提案三未勾不否定现目录/include/DI，亦不因存在就补所有协议测试通过。provider逐anime失败continue和comment mapNotNull是当前边界，日志request-id mock不代完整业务映射/地址编码/真实服务；源/渲染许可与公开API调用分开，不读取外部源码或凭据。

本批未运行Gradle、Kotlin/native/UI业务、窗口/设备/服务器/性能或许可制品检查；既有1:1、几何让位和默认值不改，无新增生产限制/重试/回退。关联ADR及原MediaMP集成/弹幕研究仅列明条款，未整份结案。

2026-10-03以`2e4b0763`审定六任务目录32材料（16Markdown/10JSONL/6metadata）。四JSONL为真实路由：manual implement四条/check两条，日志implement三条/check两条；另六为_example，不运行其get_context命令。bootstrap两个未勾项、manual全部PRD未勾与D2未验、UX实施七项视觉矩阵未勾、日志六未勾与completed分别保留，不用“材料已审”关闭业务。

- bootstrap是泛化引导模板，举真实代码/先导入既有约定的原则不授权重新创建Trellis体系；ORM/routes等泛例不当作Yanamix当前技术栈。六metadata commit皆空与文内具体提交/源码证据并列，不能据空值断言纯规划或无实现。
- UX研究的PRD同时写已批准实现与旧Planning Out of Scope“不改生产”，实施也有代码/测试与未验矩阵，按时点保留而不抹平。旧当前服务器不参评、像素数/固定delivery排序、旧chips已被现行[质量评估](data/cross-server-evaluation.md)和[UI通用](ui/common.md)替代；纯展示不改播放、明确identity/错误和不伪造字段仍有效。相关原研究报告只关联条款，不整份标已审。
- 两集成记录的相同Git tree/父顺序是文件对象证据，历史“相同tree沿用旧构建”不是新的运行结果；原13模块、MSI、12Android编译和门禁声明均保留版本，未读旧日志/XML/产物。当前baseline ancestry只说明历史继承，不证明现时dev/来源branch指针或旧stash清理状态；不执行重写、合并或清理命令。
- 手动刷新组件静态分派/挂载焦点与真实设备事件分开，旧九/十数量和全量/七模块验证口径不强行统一。当前键分支无isRefreshing门控、双live树存在性不保证当前焦点归属；已审搜索/Resource差异不由done、Content测试或构建绿补全平台通过。
- 日志key人工序号例与存储分配测试分开；旧恢复+append用例声明不能证明当前仅内存路径仍测试该功能。实施勾选GUI项内明确未滚动，保留该限制，不读私人corrupt/Warning日志或重跑统计。源码KDoc、原要求和实际调用不同要显式记录，不擅自删除辅助函数或新增上限。

本批只运行文档治理/保全检查，未运行业务、Gradle、真实GUI或历史集成；附件的既有身份/结构读取层级继续以各材料组为准，不能因目录覆盖齐全称所有436任务文件全文/全部性能或业务验收完成。

来源：旧 spec 的 guides/index、code-reuse-thinking-guide、cross-layer-thinking-guide。保留适用于本项目的原则，Trellis 自身模板注册/发布站点和重复段落留在原件，不进入项目执行要求。

- 新增或修改行为前先找已有实现、常量和读写入口；复用由语义与维护收益决定，不机械规定出现几次才抽象。
- 跨层修改明确输入、转换、持久化、读取、展示和错误归属；验证空值、无效值和往返保存，不让 UI 重定义传输或数据库契约。
- 同一未类型化载荷由一个入口解码；过滤、投影、reducer 消费规范化结果，不在多个消费者里分别强转。
- action/kind/state 分支用可穷举结构，新增值检查全部分发入口，不让默认分支冒充另一种情况。
- 同一数据经过不同生成/复制/更新路径时，优先共用唯一枚举来源；无法共用则对输出集合做一致性测试。
- 事件身份由写入方产生，投影保留来源 id/seq，不另发明游标；历史重放和实时过滤使用同一语义。
- 网络探测区分确实不存在与传输失败；交互、批处理、快捷路径保持同等错误质量，源切换清除上一上下文，不解析截断 JSON。
- 审核意见须回到实际数据源、变量定义、现行契约与测试验证；不把受控内部数据一律当不可信输入，不把已记录的设计取舍误报为 bug。

## 真实回调同步与 native 断言

来源：[BR.3c trace 采样报告（归档索引）](../history/archive.md#source-67b878d43488bf2855dd0f23709953695d477c66)与 [BR.3d 初始化同步报告（归档索引）](../history/archive.md#source-3a67d0f13820a8b6d8ddef99c230fe829a4237aa)；在 `88f305c3` 静态核对 CachingMediaRepositoryTest 的两个 trace 用例/受控例及 WindowsMediampSmokeTest 的对应方法。本次未重跑这些业务或 native 测试。

- 虚拟时间的 `delay` 不保证真实 dispatcher 的回调已完成；以实际调用点的 Deferred/事件建立同步。真实采样允许为 null 时，用可空完成值表达结果，不用同一个 null 同时表达“未完成”和“真实为空”，也不为凑绿过滤 null。
- 采样完成不等于后台提交完成。等待采样、join 任务和关闭资源分别承担不同职责；失败路径也须先取消并等待所属任务，再关闭它仍可能访问的测试库。
- 无媒体测试注入合成状态前，先等初始化回调已处理；收尾屏障不代替初始化就绪信号。保持必要的真实调度器，不以加长延时或延长超时掩盖时序缺口。
- native 诊断回执只用于同步，不独自证明操作成功。按后端线程约束读取真实属性并断言；用“仍发成功回执、但不实际执行命令”的负对照证明断言能够发现未生效。日志 sink 不阻塞 native/状态机回调，不等待或做 IO。
- 受控重放必须明确是模拟已观察顺序，不称第二次自然复现；单跑通过不能推翻先前失败。BR.3c 与 BR.3d 分别保留各自门禁结果，后续通过不追溯改写旧失败，也不证明所有历史 trace 波动、真实播放竞态或其他平台都已解决。

## 存储观测系列的证据纪律

依据 [数据库并发（归档索引）](../history/archive.md#source-945d6e339810991398b8d2adfca5c7337ee14f43)、[CT计时](../history/legacy/fix-reports/cache-commit-timing.md)、[索引（归档索引）](../history/archive.md#source-2cb8dd24bc897df9e1a6412fdcad5cc38461393c)、[共享根](../history/legacy/fix-reports/shared-scope-media-gc.md)全文及BR.3三报告，2026-10-03按 `3c5a8541` 裁定；不重验历史业务。

- “改动前就绿”的保持性或可达性用例不强求造红：CT.1a A5/A6证明等待可达，logger缺席不是logger抛错，Q7同仓库串线不等于跨仓库用例也应红。变异以完整语义为单位，删SQL分支时同步调整绑定是一个语义变异，不用参数错误冒充保护根丢失。
- 使用能区分竞争与持锁、不等间隔及非零起点的时钟；同线程重入可能隐藏锁泄漏，另一线程恢复才覆盖该面。CT.4 M1/M2是探针等待导致的既有测试超时，不改写成目标断言失败；BR.3d的属性负对照才是非超时行为红。测试通过次数有限，不证明不存在偶然调度。
- 文件哈希注明工作区字节/SHA-256与Git对象口径，CRLF/LF差异本身不是损坏。XML按轮次、版本及实际任务归属保存；两目录同一XML不能算两轮，成功日志不能补失去的XML/退出码，构建缓存命中不冒充任务实际执行。
- 保留CT.1/1a早期无变异源码/XML、CT.1a.1重复试验“失败/成功/类加载失败”、文件时间重叠迹象及CT.4两trace用例混淆的更正；后来的完整补跑不修复旧证据缺失。重复失败不以变异为必要条件，不等于证明无间接因果。
- DB.2首次并行变异混合源码整批作废，N9最初无红后才补schema对象比较；不能采纳前文“空库迁移必然no such table”的旧推断。DB.3新增数、D3/D6去重名单和额外trace“无关”措辞也须与实际表项分开，原XML不可得时不自行统一或宣布因果。
- CT.5c补关库重开后重新跑整组，不混旧测试版本；CT.5d负向发生在DI尚未绿的中间态，green-six同时是首次绿与恢复绿，一轮不能重复计数。换生产driver匹配真实装配是采用理由，不证明此前SQLITE_LOCKED与通知丢失同源或已确定修复。
- BR.3b缺导航完整日志与陈旧EXIT=0、BR.3c不完整负对照和cmd stderr自检都保留本来身份；后者虽标GRADLE_EXIT=7但不是Gradle。BR.3d无媒体初始化顺序修正不外推真实播放或其他平台，既有60s预算不推广为产品等待限制。

本批未重新读取私人运行证据、重算历史XML或性能数据；报告中清test-results/覆盖派生副本的历史动作只留作事实，不作为当前应执行的清理流程。受控副本实验、生产装配测试、用户运行与受控收益对照分别报告，不能互相替代。

## 原始研究、已确认决策与实现证据

2026-10-03在`8ef52424`全文审定弹幕接入、图片决策树、服务器管理与聚合体验三研究775行；来源层级与差异见迁移映射`danmaku-image-aggregate-research-v1`，当前规则归各专题，原正文逐字节保留。

- 研究中的“实测”说明当时方法，不证明本批读取了原GitHub响应、外部许可证/制品或官方协议。弹幕研究§1/§5.2称overlay已解决而§3.4残留相反前提，不能编造本批修复历史；Linux与Win32、硬件解释与设备测量分开。原勾选/零命中、S0–S7和未勾配额/标签/凭证目标均保持，不能因存在模块/公开API而认证分发合规、密钥安全或全部产品需求已交付。
- 富文本模型存在、provider调用解析器、渲染投影、图片来源与真实像素各自取证：当前parser八样本只涵盖英文方括号、文本/嵌套/空白；Active例只核Text/StyledRun文本及实例复用。不能将Emoji类型、StyledRun字段或原“统一Compose”概括成图片表情/样式绘制完成，亦不补无依据标签限制或兜底。
- 图片研究Q1/Q2/Q16/Q17–Q26存在显式撤回与实现期修正，应依同文件演化和后续ADR逐项关联。共享失败测试的“mount”只做读取，不是真实composition；索引测试不证明所有consumer都等最终失败。Library显式Executor、Hero与残留隐藏Rail层分别核生命周期，不把源码存在/策略名称当作全页面迁移、零网络或取消无重启证明。
- UX研究§4.2首版不解析建议与§4.3/§7后来的产品确认不是同一层；“当前不参评”已被后续接受修订取代，不抹旧决定。fake当前源复用用例与真实服务器请求、多端卡片/焦点/网格拖拽分别报告；推荐单一赢家不代表自动播放或健康探测。旧推荐矩阵是验收要求，不补作本批通过记录。

本批仅运行文档治理工具/保全检查，不运行Gradle、Kotlin业务、真实图片/服务器/播放/overlay、设备或性能，不读取私人DB/日志/XML/截图/凭据与外部参考工程/字节码。完整ADR、剩余MediaMP/native来源与B4/B5仍开放；未新增或调整生产超时、长度、重试预算、限流、缓存容量或回退。

## B4来源审定与停止边界

2026-10-04剩余66份ADR、MediaMP/native三材料与九Trellis资产经全文/结构层级审定；原状态和正文、旧参数、修订与反证保留。当前规范的正常读取不需要旧Trellis；journal/workflow/config的旧派发/轮转/提交命令不执行，私有身份值不抄进新台账。审阅误用dev旧入口与分页遗漏已纠正，错误摘要不作为现分支证据。

旧编号定位只证明身份，line/offset对应编辑前快照，不反推旧源码或B0行号。明确缺证的0035§四、0057旧0041标题和外部上游路径分别处理；不靠猜链接制造全绿，不把已登记未决当未读。B4可在未决业务/历史缺证仍保留时完成资料治理，但不能以此关闭业务目标或省略证据范围。

本批只运行文档治理与保全，工具测试中的临时仓库/worktree/clone是既有B2fixture；不执行B5最终提交独立clone、真实Codex/Claude/Copilot新会话或其他工作树入口集成。B4通过后按用户要求停止，B1旧树集成与B5保持开放；不合并dev、不推送/部署/回收、不改业务或新增限制/回退。

## 本迁移的兼容说明

原文要求的 fix report 由独立报告或正式工作记录的验证/风险段承载，按任务实际需要选择，不为了同一证据重复写文件。以上均为开发规范，不要求每个文档修改重跑全部应用测试。
