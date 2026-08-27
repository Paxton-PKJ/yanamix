# Stage Change Proposal：缓存实体与并发协调重构

## Problem

ADR-0045 已建立 server/user/query identity、原子查询快照和 stale single-flight，但实现仍只合流后台 SWR；冷 MISS、ForceRefresh 与后台刷新可同时回源并按完成顺序覆盖。`cachedLoad` 计算 key 后，各 `refresh*` 又重新读取 session，存在请求身份与写入 scope 分裂的窗口。`CachedMediaItem` 同时被 browse/latest/watchHistory/favorites 整行替换，不同端点会以较贫乏响应覆盖同一媒体已有字段。

## Why It Matters

这些问题会造成重复网络/事务、旧结果覆盖用户主动刷新、账号切换期间错误写入，以及不同页面互相清空已缓存资料。它们会让 cache-first 首屏内容和后续页面转场性能基线不稳定。

## Options

1. 只扩大现有后台刷新 key set：无法保护冷 MISS、ForceRefresh、会话切换或数据库提交。
2. 全局串行所有缓存请求：正确但会破坏不同服务器/查询之间的吞吐。
3. 按完整 cache identity 建立 in-flight generation，并把媒体资料重构为聚合根与子资源。

## Decision

采用选项 3，分三步交付：并发协调与会话身份；媒体聚合根与子资源；生命周期、事件和可观测性。每步独立测试和提交。

## Impact

- Stage 8 缓存 Current Plan、ADR-0045 的 single-flight 实现边界。
- `shared/data` 缓存仓储、SQLDelight schema、服务器生命周期和事件观测。
- 不改变导航、页面 UI、12 小时 TTL、CacheOnly、cache-first 或 Partial 状态语义。

## Follow-up Tasks

- [x] 更新 Stage Plan 与 ADR，完成同 identity 并发协调和会话提交守卫。
- [x] 实现媒体聚合根、媒体子资源和独立用户状态缓存（普通资料 contribution/canonical root、用户状态、图片 ownership、播放轨道文件 ownership 及旧共享根定向失效均已完成）。
- [x] 实现结构化 endpoint 生命周期、用户级事件隔离和观测字段；SharedFlow 精确 dropped-count 因现有 API 不可证明而明确不伪造。
- [x] 完成缓存跨子任务集成验证与 Windows 构建门。真实页面性能新基线不属于本缓存优化任务，另由页面性能计划管理。
