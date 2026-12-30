# Windows 持续播放最近候选测宽预填

<!-- agent-docs {"kind":"decision","status":"accepted","id":"afc8c246-4532-4165-a747-b0abfa165e78","scope":["feature/danmaku","desktop/text-measurement"],"sources":["docs/architecture/danmaku.md","docs/adr/13a12aa1-b9d9-4176-b394-da0a8f459687-desktop-initial-width-cache-prefill.md","docs/history/archive.md"],"archived_sources":["docs/work/91800426-c2b0-492d-87eb-7e33a36ac85c-danmaku-recurring-stall/record.md"]} -->

## 背景与授权

用户于2026-10-20继续授权分析定位并处理播放期间反复出现的顿挫，并降低首次冷绘制优先级。本决定为该范围内的实现取舍，不代表用户批准了全部性能指标或已完成真实播放验收。先前首条预填后，后续真实文本仍会同步BASE测宽；新180秒采样及减少方法插桩的对照均存在UI tick尾部开销。

本决定只修订[首次测宽决定](13a12aa1-b9d9-4176-b394-da0a8f459687-desktop-initial-width-cache-prefill.md)的一次性请求、一次性worker测量环境和默认准备范围；它的默认字体准入、线程/标量所有权、同步miss语义、旧收益与失败证据继续适用。

## 决定

- Windows atlas在原Host draw中继续寻找`nextIndex`当前项的准备机会。只读验证类型、过滤、寿命、空轨、密度和原50ms发射前视；遇不符合条件项或已有宽度就停止，不扫描更晚条目、不推进游标或预订轨道，不预测整集。
- 每renderer最多一个在途宽度请求，Attempt重建也先检查renderer槽；成功、过期、失败及closed请求的已运行任务都在EDT释放槽。完成回调不安排下一项，下一真实draw结合当前游标决定。未完成/已过期时仍可同步miss，不等待后台、不改entry/轨道/几何和原帧起点。
- 查询去重只在已符合资格后记录epoch、cursor、可见数量和几何；notice与延迟回补解除后可重新查询。连续过滤尾段每次只考察当前游标项，避免每次发射跳过一条后重新扫描剩余尾段。
- 复用原atlas唯一CPU worker。worker为自己的默认字体resolver/measurer保留一个环境；density、系统fontScale、direction变化时重建。每次使用同一完整单行函数，cacheSize=0/skipCache=true，不共享UI Paragraph或resolver，不保留paragraph LRU；仅Float交回UI，并复用owner/epoch/缓存仍缺的接纳规则。
- 准入仍要求fontFamily=null、当前resolver与窗口根授权token同一引用。显式字体、未知resolver、Android/非atlas、notice/待回补等不符合条件时保持原路径。
- 普通启动默认启用。`yanamix.experiment.danmakuContinuousWidthPrefetch=false`保留仅首条路径作诊断；原`danmakuInitialWidthPrefetch=false`关闭全部准备。严格解析boolean，无用户设置入口，不改heap、GC、全局缓存预算或语料。

## 实测与限制

四轮均同生产/测试源码、完整2000条CJK输入与原180秒窗口；方法observer有/无各一组，顺序相反。减少插桩组同步测宽1804→186，tick p99 3.8534→0.3292ms、max14.4545→5.6946ms；插桩组1804→194，tick p99 3.9827→0.4191ms、max19.6989→9.4556ms。worker实际测宽及真实缓存消费由采样与红绿测试共同支持。

减少插桩组worker Java分配1128129288→1138952920B（增加10823632B），process CPU174.703125→182.6875秒/180秒。GC暂停116/199.417ms→120/204.3808ms；插桩组GC总暂停326.8184→324.7648ms，故不称GC/总资源优化。draw p99有所增加，也必须随tick改善一起评估。

基线两轮均出现少量Composed Flip，候选均Independent Flip，模式变化原因未定。保留全部显示保持及相邻模式分层，不将全窗最大保持差异全部当作优化收益。减少插桩候选仍有3项首绘后历史诊断hold（max18.991ms），均有较大脉冲间隔，未见同迟到窗口的同步测宽/GC暂停；两项draw约9–12ms。根因仍开放，不声称所有顿挫消除；该2×参考周期诊断不是产品SLO。

原始JFR/CSV保留于任务Git忽略归档，不随clone；关键命令、版本、失败、XML及最小投影见工作记录。正式用户播放、其他字体/设备/显示条件尚未验证，先前视频Surface原生崩溃因果继续未决。

默认接入后又运行无测宽覆盖参数的完整180秒窗口：同步测宽180次、tick p99 0.289901ms/max5.6541ms，首绘后2项诊断hold/max19.5527ms。264项模块、17项app定向、1项GPU（内部48组像素比较）通过，Android只编译通过。该默认运行用于确认默认行为，不将不同轮次的3→2项差别宣布额外因果收益。
