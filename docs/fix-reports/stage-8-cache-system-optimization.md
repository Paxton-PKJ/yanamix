# Stage 8 缓存系统全面优化完成报告

## 范围

本轮只治理缓存请求并发、媒体实体/子资源 ownership、生命周期、刷新事件隔离与结构化观测。
保持既有 cache-first、SWR、CacheOnly、ForceRefresh、12 小时 TTL 与页面 Partial 语义；页面转场性能
测试和 C1/C2 优化不在本任务范围。

## 已完成设计

### 同 identity 并发与会话提交权

- MISS、SWR、ForceRefresh 统一按 `serverId + userId + kind + cacheKey` single-flight。
- ForceRefresh supersede 旧 generation；取消后的活跃 waiter 可重新取得生产权。
- 单次 `SessionSnapshot` 贯穿请求与提交，generation/session fingerprint 共同阻止乱序、账号切换、
  登出或服务器删除后的旧响应写库和广播。
- 不同 identity 保持并行；网络/resolver 在协调锁外，最终短事务处于同 identity 提交临界区。

### 媒体聚合根与子资源

- `CachedQueryResult` 只保存查询成员关系与顺序。
- 普通媒体资料按 query `source_key` 写入 `CachedMediaItemContribution`，版本退休或来源清空只撤销
  自身 contribution；`CachedMediaItem` 是版本化 canonical root，从存活 contribution 逐字段物化。
- watched/resume/favorite 独立到 `CachedMediaUserState`；未知收藏不固化为 false。
- 图片身份包含 owner kind、owner id、source key、image kind；Media/Library/Genre 和不同查询来源互不串扰。
- 播放轨道按 datasource `mediaSourceId` 保存文件 owner；direct/transcoded 同文件归并时优先 direct
  固有属性。URI、header、PlaySessionId、delivery、字幕 URL、selectedTracks 从不落盘。
- 详情、人物详情、演员收藏继续使用各自版本化 blob；季集、演职人员和章节由完整详情快照拥有。

### 迁移、生命周期与事件

- 无法证明来源的旧共享媒体根、图片表与播放轨道表定向失效，不解析后缀或伪造 provenance。
- server/user/global 清理覆盖所有缓存业务表；媒体 contribution commit 在 scope 清理后回收孤儿，
  global 清理直接清空。
- endpoint family/version 在新版本成功提交后退休同 scope 旧 key，并执行 canonical 重投影与引用安全 GC。
- `CachedContentRefreshed` 携带 user identity；单服务器和聚合消费者按 Server→User 快照精确过滤，
  `userId=null` 只保留旧事件兼容。

## 错误与观测语义

- 缓存中的媒体 type、图片 kind、观看态、收藏态、payload 或 aggregate version 损坏时，完整快照
  显式 `Corrupt`；CacheOnly 返回 `NotFound`，不默认 `Unknown` / `Primary` / false，不返回部分成功。
- 协调日志记录脱敏 identity、intent、generation、producer/join/supersede、commit rejection。
- endpoint retirement 记录退休 key 数与受影响媒体候选数；reference-safe GC 记录动作与脱敏 scope；
  session fingerprint rejection 补齐 intent。
- `MutableSharedFlow(replay=0, extraBufferCapacity=64, DROP_OLDEST)` 不暴露被覆盖旧元素，故未伪造
  精确 dropped-count。若未来必须提供该指标，需要另立显式可计数队列/序号模型。

## 验证

- `:shared:data:allTests`
- `:shared:data:compileAndroidMain`
- `:shared:data:verifySqlDelightMigration`
- `:shared:feature:library:allTests`
- `:shared:feature:library-browser:allTests`
- `:shared:feature:favorites:allTests`
- `:shared:feature:details:allTests`
- `:shared:feature:aggregate-history:allTests`
- `:shared:app-shell:compileKotlinDesktop`
- `:shared:app-shell:compileAndroidMain`

以上均使用 Windows Android Studio JBR 与 `gradlew.bat` 验证通过。migration worker 仍可能打印已知
`C:\WINDOWS\sqlite-*.dll.lck AccessDeniedException`，但 aggregate task 最终 `BUILD SUCCESSFUL`。

## 回滚点

- `8a8a4024`：播放轨道文件 ownership 与并发提交守卫。
- `61c17f19`：direct/transcoded 固有属性归并加固。
- `9bc80cfd`：缓存枚举损坏显式失败。
- `2a569ce3`：媒体 source contribution 与 canonical root。
- `b6ba58a5`：生命周期、版本退休、GC 与观测收口。

页面性能误入范围的提交 `b044dc5c` 已由 `657133f4` 完整 revert，不属于本缓存交付。

## 2026-08-27 补充修复：继续观看图片

- 真机测试发现继续观看是条目唯一已加载来源时，网络结果带图，但缓存往返后图片集合变空。根因是
  v1.257 将“稀疏空图片不得覆盖”实现成了“WatchHistory 永不保存图片”。
- 修订后，WatchHistory 非空图片按条目替换自身 source contribution；空图片刷新保留旧贡献；条目退出
  当前 WatchHistory 快照时清理其旧贡献。query 仍只读取精确 source key，canonical 图片选择仍优先
  非 WatchHistory 来源，不跨来源按 kind 拼接。
- 继续观看卡为 16:9 横版，图片选择按类型区分：Movie 使用
  `Backdrop → Thumbnail → Primary → 首个可用`，避免优先选择 2:3 海报；Episode 保持本集
  `Primary → Thumbnail → Backdrop → 首个可用`，避免误用整部剧背景。
- 回归测试：`watchHistoryCacheRoundTripPreservesItsOwnImagesWhenNoCanonicalSourceExists`、
  `repeatedSparseWatchHistoryRefreshKeepsItsExistingImageContribution`、
  `removingWatchHistoryItemDeletesOnlyItsOwnImageContribution`、
  `movieLandscapeCardPrefersBackdropOverPortraitPrimary`、
  `episodeLandscapeCardKeepsItsOwnPrimaryAheadOfSeriesBackdrop`。
