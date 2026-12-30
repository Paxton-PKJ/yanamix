# Windows 默认字体的首次实际测宽缓存预填

<!-- agent-docs {"kind":"decision","status":"accepted","id":"13a12aa1-b9d9-4176-b394-da0a8f459687","scope":["feature/danmaku","desktop/text-measurement"],"sources":["docs/architecture/danmaku.md","docs/adr/fecf6595-4729-4811-96bc-4b388be3a018-desktop-atlas-capture-initialization.md","docs/history/archive.md"],"archived_sources":["docs/work/2fbb3da9-e2ea-4520-958c-438273e81fcb-danmaku-initial-width/record.md"]} -->

## 背景与授权

用户继续要求定位并处理显示停顿。本决定为该授权内的实现选择，不冒充用户逐项批准参数或真实播放验收。此前native初始化离开UI后，首次完整TextMeasurer仍造成百毫秒同步tick；采样显示大量首次类加载聚合。Intrinsic不能避开主要布局链；等待后台完成后再发射会改变可见时机，均不采用。

## 决定

- Windows atlas在原有首次有效Host绘制内，为第一个真实、尚未进入既有50ms发射前视窗口的潜在宽度miss预填BASE宽度。候选查询只读，不推进游标、不占轨、不改变entry。已有notice、可见项、缓存或待回补时不抢测；已经due的合法miss不能被跳过以准备后面的条目。
- 窗口根提供标准font resolver的引用作为授权token；Host要求其与当前LocalFontFamilyResolver同一引用，且fontFamily参数为null。显式选择字体、嵌套custom resolver与未提供token的Host保留原路径。当前不宣称支持独立异步字体或自定义字体预填。
- 复用renderer唯一CPU worker，按实际bold、density及系统fontScale、layoutDirection，独占创建resolver／measurer，调用原完整单行测量函数。该measurer只服务一次实际请求，不保留LRU；只有测得的Float交回UI，Paragraph和resolver不跨线程共享。
- UI依据Host owner和请求epoch重新接纳成功／失败；数据、seek、测量器、配置、过滤、density或notice变更使旧请求过期。缓存已有UI测量结果时不覆盖；过期或closed请求不迟到发布。仍有效的错误沿既有renderer失败路径显式暴露。
- 未及时完成的cache miss仍调用原同步measurer，不等待prefetch，不延后帧循环／采样窗口，不估算宽度、丢条或重定义入场时间。因此不保证所有负载下消除首测阻塞，但保留原发射和轨道语义。
- renderCache明确以State身份为世代key。替换同dataGeneration的State也重建renderer、owner与一次性attempt，旧renderer通过原幂等close结束请求所有权。
- 默认启用符合条件的准备；`yanamix.experiment.danmakuInitialWidthPrefetch=false`为显式诊断对照，true为启用，非法值拒绝。受控测试用对应Gradle属性传入，普通启动不需参数。Android／非atlas不实现该后台能力。

## 已测收益与代价

同源码、输入、普通probe、Composed Flip约8.33ms周期的单次30秒配对中，首条tick132.6816→1.6946ms，最大全窗显示保持216.6538→58.296ms。实际worker测同一文本209.162ms，在首条visible集合tick前约69.95ms完成；该tick无同步测量，同文本UI base测量次数从1变0。entry仍为340ms／track0，实际代表绘制比基线更接近入场时刻，并未延后发射来隐藏成本。

额外worker Java分配185023104→191368304B；窗口GC均16次、总暂停39.5059→42.6061ms，最大6.3123→5.9197ms。这里降低的是UI关键路径，不是分配或全部GC优化。剩余实际首绘49.9164ms、显示58.296ms仍红；不宣称所有顿挫关闭。

一次prefetch=false受控基线在弹幕窗口之前发生视频D3D12／Skiko Surface wrapping原生崩溃，原件与真实失败保留。后续配对未复现，因果仍未关闭，不能改写成既有flaky。完整红绿、最终回归及适用边界见工作记录；真实用户媒体、正式profile与跨设备验收未执行。
