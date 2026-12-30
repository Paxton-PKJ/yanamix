# 按完整读取身份共享缓存观察上游

<!-- agent-docs {"kind":"decision","status":"accepted","id":"da85104f-8f80-4d5f-85b3-e6017bc7214d","scope":["data/cache-read-sharing"],"sources":["docs/history/archive.md","docs/development/data/request-cache-lifecycle.md","docs/history/legacy/adr/0066-reactive-read-boundary-and-resource-type.md","docs/history/legacy/adr/0069-list-membership-local-derivation.md"],"archived_sources":["docs/work/aebd7cb0-8e59-4b29-8b8d-3356b2149ebf-startup-interaction-query-sharing/record.md"]} -->

依据：用户在本批工作记录所载授权中要求消除同完整缓存身份多订阅的 SQL 读取放大，并保留逐订阅刷新、错误、trace 与生命周期。该决定只细化已批准的共享读源范围，不改变 CachePolicy、TTL、业务载荷或清除语义。

## 决定

`observeCachedResource` 共享 `CacheRead<T>` 的 SQL listener、物化和派生读源选择。共享身份包含 serverId、userId、CachedContentKind、完整带版本 cacheKey、reader 语义、捕获的 session fingerprint 和清除 ReadGeneration。每种返回类型和 reader 语义拥有独立的有类型登记表，不通过泛型强转在不同 reader 间复用载荷。fingerprint 沿用既有 sessionId/userId/token/serverUrl/authState 比较，只参与内存判同，不输出日志。

每个活跃登记由参与 collection 引用计数共同拥有。首参与者建立上游，之后参与者读取同一份最新 CacheRead；上游 Job 独立于首参与者的取消，由登记控制。任一参与者退出只释放自己的引用；末位退出在登记临界区标记 retiring 并取消上游，保留身份占位，在锁外等待上游和 SQL listener 清理完成，再于登记临界区移除条目并完成 retired 信号。同 key 新订阅在锁外等待该信号后重新竞争，不读取退休 replay，也不在旧清理结束前建立第二上游；不同 key 继续正常获取登记。移除先于完成信号，避免等待者醒来后在旧占位上空转。取消期间以 NonCancellable 的 finally 完成等待与撤销，不设 stopTimeout、debounce、轮询、容量阈值或无人持有的后台观察。

上游正常完成和真实异常显式传播给所有参与者；异常继续由既有 Resource 边界映射，不转成成功空值。共享最新 CacheRead 不共享 Resource、刷新意图、revalidation、错误状态、trace 或网络结果；每个订阅保留自己的刷新参与和成功后确认读。既有网络协调器独立承担回源合流。

清除 ReadGeneration 继续驱动每个订阅的外层 flatMapLatest：清除期间暂停，完成后重新选择读源并按原策略重算刷新意图。新代身份不能加入旧代登记，发射前原有 isCurrentReadGeneration 围栏继续阻止旧代晚到值。新 collection 捕获的 session fingerprint 不同则不能加入旧会话登记；本决定不引入运行中 collection 自动跟随账号变化的新行为，账号变化继续由既有页面/session 生命周期重建。

membership-ready 的重选放在共享 CacheRead 上游内部，仍只在 WatchHistory/Favorites 启用；它不重算每个订阅的刷新意图，也不取消在飞刷新或新增回源。Browse、Libraries、FavoritePeople 不额外订阅 ready。不同查询和不同 reader 仍分别读取；SQLDelight 无关表通知及同值写后的重读不在本次消除范围。

## 与既有决定的关系

ADR-0066“重订阅-刷新闭环”中的不共享 Resource/刷新语义继续有效；本次只共享其下的 CacheRead，故不以共享整个 observe 流替换逐订阅意图。ADR-0069 §4.2/§4.7 的清除代际、ready 只重选读源及 CacheOnly 零网络继续有效。详情 realtime、独立 observeGenres 和 suspend 确认读不纳入本次共享，不改 schema、连接池或事务装配。

## 验证口径

真实文件 SQLite/WAL factory 与 generated commit notification 统计实际 executeQuery 物化次数。同键 1/2/4 个观察者在同一有效提交后应只物化一份读链；本夹具的非空 Browse 是 snapshot/images/effective-user 各一次，共三 SELECT，不作为其他 reader 的统一预算。必须先断言全体内容正确，再核 SQL 成本；同值写后 Resource 不多发。共享专有生命周期测试覆盖单个/末位取消、无 listener 残留、新订阅新快照；会话、清除和 ready 的保持性覆盖复用既有契约测试。实际红绿与未验范围归本批 query 证据，不以本文 accepted 状态宣称已通过。

## 2026-10-29 退休交错修订

独立代码评审发现，初版先移除登记再 join，允许旧上游 finally 尚未完成时同 key 新订阅启动第二上游；初版30绿只覆盖 join 返回后重订，不能证明该交错安全。新增显式清理门闩测试在初版达到 starts 目标1/实际2的行为红。当前契约明确以 retiring 占位和 retired 信号串行同身份生命周期，等待不持有 registry Mutex，不阻塞不同 key；原始红绿和准确源码补丁保留于本批 `evidence/query/retirement-fix/`。
