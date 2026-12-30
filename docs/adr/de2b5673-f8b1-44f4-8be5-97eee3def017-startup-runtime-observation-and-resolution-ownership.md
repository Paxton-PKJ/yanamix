# 启动图片runtime、Library观察会话与解析共享的所有权

<!-- agent-docs {"kind":"decision","status":"accepted","id":"de2b5673-f8b1-44f4-8be5-97eee3def017","scope":["startup/runtime","library/read-session","ui/image-resolution"],"sources":["docs/development/ui/image-loading.md","docs/development/ui/request-ownership.md","docs/history/archive.md"],"archived_sources":["docs/work/d9191f2e-5c39-4104-883a-596aa28bd39e-startup-runtime-refactor/record.md","docs/work/d9191f2e-5c39-4104-883a-596aa28bd39e-startup-runtime-refactor/plan.md"]} -->

日期：2026-10-27。接受依据：用户本轮明确批准实施图片runtime异步初始化、Library首读持续观察会话、同身份图片在途解析合并；本决定记录该授权范围内已实现并经default审查的设计，不扩大业务目标。当前行为细节归[图片规范](../development/ui/image-loading.md)与[请求所有权规范](../development/ui/request-ownership.md)，过程与反证归[work（归档索引）](../history/archive.md#source-3abfa057affce006a92ba03ad85260aaa52f04e7)。

## 取舍

应用组合生命周期中的单一owner在后台dispatcher构造ImageLoader、外部DiskCache和图片HttpClient，UI只读取稳定输入并等待就绪。未就绪时维持现有Splash，侧栏偏好、活动服务器读取及最短Splash计时并行进行；构造失败显式传播，取消后晚到资源和中途失败已获取资源均释放，释放异常不遮蔽原构造异常。runtime负责先关闭loader再关闭外部缓存/client，Coil注册不承担资源关闭。

首次启动读取和导航完成状态属于同一nav生命周期，runtime更换不能重读输入或重发导航。初次导航尚未完成时等待当前owner。UI组合线程登记实际Coil singleton loader，与LocalImageLoader一致；通过setUnsafe替换已取用实例。过期dispose仅移除自身，不清除后来的注册；放弃的组合恢复仍存活的前一注册，最后注册释放时reset。

Library每个加载代由LibraryObservationSession持有history、libraries和各rail的持续producer。首份满足既有条件的Resource完成initial Deferred后等待commit gate；偏好、全部rail首读和归属解析完成后原子提交，再顺序消费后续更新。producer不挂在有限首载归约或单次libraries回调下，不在缓存首值之后取消再重建回源。换代/成员移除取消所属producer，调度前已取消也清理登记；有限Flow完成后保留成员记录，直到移除重加或换代。

图片解析在相同ImageSourceResolutionCache、identityRevision、URL内共享一次在途resolver，每个等待者独立取消，最后等待者离开才取消未完成操作并释放条目。revision换代摘除旧任务，抗取消旧结果不能覆盖或删除替代任务。成功Ready仍支持同步热命中；公开身份直接就绪，Unavailable不缓存为成功。cache、等待者登记、revision切换和结果收尾限定在同一Compose UI dispatcher；resolver内部可以切后台，返回后须回到该dispatcher再访问共享状态。不新增跨线程共享承诺或全局无主scope。

## 保持的业务契约

图片质量、Size.ORIGINAL、缓存权威/容量/目录/身份、server/user和loader隔离、headers、最新token读取、请求变体、错误/取消/重试、动画、日志及既定全页预热范围不变。共享仅覆盖来源身份解析，不替代Coil位图缓存。

Library保留全部分类（含隐藏）、初载原子提交、归属解析、合法空结果、失败保留与Partial/Degraded、Default/ForceRefresh/CacheOnly、新鲜度、库改名及generation/身份隔离。首载与后续更新复用producer，不让旧代晚到结果提交，不引入事件缓冲、conflate/debounce、固定延迟或无依据上限。

## 证据与限制

功能与所有权机制经目标测试、负对照和default审查；集成后的完整app-shell125项通过。foundation149项和Library139项仅按源码/依赖SHA继承前轮联合full，见[继承核验（归档索引）](../history/archive.md#source-731a67b8f8f402c971078df7cf342b63dd63ae12)。

独立性能1项失败，首绘后冷/热最大队列延迟388.8717/62.6109ms，含首绘前997.2344/87.0696ms；193.266ms既有判据未改。[性能证据（归档索引）](../history/archive.md#source-4dd11002fe833fec520381affdd6b69e020a3a52)不支持宣布启动卡顿解决，也没有证明真实profile/设备性能收益。work保持active；未授权修改业务目标、降低质量或放宽性能门槛。
