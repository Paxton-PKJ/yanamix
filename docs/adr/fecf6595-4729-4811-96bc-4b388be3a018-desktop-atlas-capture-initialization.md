# Windows 图集捕获资源异步初始化

<!-- agent-docs {"kind":"decision","status":"accepted","id":"fecf6595-4729-4811-96bc-4b388be3a018","scope":["feature/danmaku","desktop/atlas-lifecycle"],"sources":["docs/architecture/danmaku.md","docs/adr/b7d12e45-a432-4a42-9753-ae3b9574c76f-default-desktop-danmaku-atlas.md","docs/history/archive.md"],"archived_sources":["docs/work/d697614a-100c-40d0-a797-cd36f764c3e6-danmaku-display-tail/record.md"]} -->

## 背景与实施依据

用户要求继续分析定位并处理显示尾部停顿。本决定是该授权内的实现选择，不冒充用户逐项批准此方案或真实播放验收。原图集首次 draw 在 UI 捕获实际 paragraph 时同步初始化反射缓存、提取 DLL、校验写回和加载 bridge；定向采样确认这些工作落在冷 draw 内，但不能将整段冷 draw 都归因于 DLL。首次完整 TextMeasurer 的冷类加载与此为两个区间，仍未解决。

## 决定

- renderer 的唯一 CPU worker 首先初始化实际捕获资源。它不生成虚构文本、paragraph 或 glyph，不改变帧测量起点。
- UI 在访问捕获／矩阵辅助类前读取明确 ready 状态；初始化期间沿用完整 Compose 冷绘制，零 capture、不等待 JVM 类初始化。ready 后只捕获当前真实布局，Compose paragraph 仍不跨线程，worker 仍只处理独立 native 克隆。
- 成功发布与 close 协调，不在关闭后发布 ready；播放沿下一帧时钟，暂停按既有 ready 失效策略重绘。初始化失败保存原 cause，按现有绘制／probe路径显式暴露，不能无限当作未完成。
- 构造期间可能启动 worker，因此 renderer 自身实现 RememberObserver；forgotten／abandoned 与 Host 显式关闭共用幂等、非阻塞 close。清理排在同一 worker 上，UI 不 join。进程已加载的 DLL 不尝试卸载。
- DLL 提取后的写回完整性用资源原字节与读回字节逐项相等检查，保留 ABI 检查及显式失败。原双 SHA 比较没有固定预期构建摘要，这里同样不宣称验证 DLL 构建身份。

## 验证与边界

同源门控测试在保留旧提前捕获行为时有效红；真实 composition 放弃／销毁的两项测试在缺少 RememberObserver 清理时有效红。最终直接 Gradle 模块241项通过；此前独立GPU的1项JUnit含48组真实Direct3D RGBA比较，capture／loader／GPU源码与最终一致，renderer随后增加生命周期清理，未将此前GPU轮冒充最终所有字节复验。

最终30秒原场景确认捕获辅助类及 bridge 初始化全部在 worker 完成，首测发生前约332ms已结束，paragraph capture仍全在AWT线程。但普通探针仍有150.103ms和55.9807ms显示保持，增强observer边界轮最大319.6707ms；显示模式／周期与探针成本不同，不能由此宣称显示收益或全部顿挫关闭。主未决为公共文本首用以及冷draw未覆盖成本；真实用户播放、多屏／DPI／设备验收未执行。完整命令、源码身份、反证、XML及本机raw路由见工作记录。
