# Windows 桌面保留显式 GC 并使用 G1 并发回收

<!-- agent-docs {"kind":"decision","status":"accepted","id":"9b8c2284-ecfd-49f1-a85f-04112483fb36","scope":["desktop/gc","feature/danmaku"],"sources":["docs/history/archive.md","docs/architecture/danmaku.md","app/desktop/build.gradle.kts"],"archived_sources":["docs/work/24a95c8f-4a70-44d4-86b0-77bc3ab54558-danmaku-gc-stall/record.md"]} -->

2026-10-19 用户原话为“继续解决GC相关长帧”，上一轮已指定复杂任务由 Codex 承接、收集机械任务由 B 承接。主代理据此限定任务：不禁用 GC、不改堆、不打包、不操作正式 main/profile，并用受控测试验证。以下具体 JVM 选项是该修复授权内的实施决定，不是用户另行逐项批准的原话；不改变业务目标，不表示真实用户播放已验收。

原修复后完整 CJK 样本的 gcId25 为 G1Full / System.gc()，24.603ms，完整包含在 25.6426ms Picture 内。定向复现以未截断栈确认实际 Skiko0.150.1 `FrameWatcher$start$1:29` 调用；发布 JAR 的精确类字节反汇编确认每30000ms检查累计帧数>1000时请求GC。它不是按native分配字节阈值触发。复现Full前堆used约30.23MB、committed82.84MB、max512MiB，不能归因堆耗尽。旧D样本没有调用栈，不冒称当时已逐栈确认。

Windows Compose Desktop application JVM 参数与app测试JVM共用 `-XX:+ExplicitGCInvokesConcurrent`。普通启动和后续分发launcher配置使用同一参数列表；本轮不打包、不运行正式main/profile。保留既有G1选择、Skiko原显式调用和正常回收，不使用DisableExplicitGC、不改变Xmx、不删除探针或减语料。显式诊断的baseline／concurrentGc=false传负选项覆盖默认值，保持旧对照入口可达；非Windows不新增该策略。

同完整CJK2000/100ms、30秒、原合成视频、默认atlas/VBlank/视频独立层/D3D，两次定向GC采样中真实FrameWatcher调用仍发生，候选invokedConcurrent=true且无G1Full。窗口pause max24.1861→3.7729ms，count15→21、total51.2032→41.394ms；明确保留次数增加和候选humongous相关暂停，不宣称GC全面减少。两轮均600份窗口内完成资产，worker累计分配折合305560.77→305607.47B/完成资产，非分配优化。PresentMode为Composed Flip／Independent Flip，显示统计不可直接归因于参数；早期最大显示保持仍存在。精确命令、栈、heap、源码、XML及后续默认light验证以work为准。

该选项允许显式回收以G1并发周期执行，仍有初始标记／remark等STW暂停和并发CPU成本，不保证任何堆规模／设备的tail。范围为当前Windows HotSpot/JBR G1；依赖、JVM或collector改变须重新验证，不强制其他collector。单次System.gc调用时长不是暂停总量。真实用户片源、其他显示模式／设备、分发包runtime和未关联显示尾部继续开放。
