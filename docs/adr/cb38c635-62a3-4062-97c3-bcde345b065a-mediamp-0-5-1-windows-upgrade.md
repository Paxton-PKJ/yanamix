# MediaMP 0.5.1 Windows 升级与显示尺寸接线延期

<!-- agent-docs {"kind":"decision","status":"accepted","id":"cb38c635-62a3-4062-97c3-bcde345b065a","scope":["architecture/player-backends","player/mediamp-upgrade"],"sources":["docs/history/archive.md","docs/architecture/player-backends.md","docs/development/quality.md"],"archived_sources":["docs/work/324fd01a-c6d8-4ff4-81a5-e5eb85fd8214-mediamp-0-5-1/record.md","docs/work/324fd01a-c6d8-4ff4-81a5-e5eb85fd8214-mediamp-0-5-1/delivery-review.md"]} -->

## 背景与授权

2026-10-08 用户授权在既有 `feature/mediamp-0.5.1-upgrade` 工作树实施升级，指定主代理设计/审查、Claude Code B 实现。2026-10-09 主审根据实际制品、native/窗口运行和反证裁定本次交付。此决定适用于该分支的未提交实现，不表示已经合并或允许发布。

## 决定

1. Windows x64 使用 Maven Central 的 MediaMP 0.5.1 api/mpv/native-loader 与平台专用 runtime，不引入聚合或 Linux runtime。工具链对齐 CMP 1.12.0、AGP 9.1.1、compileSdk 37、Gradle 9.3.1；保留 Kotlin/coroutines 声明和 minSdk/targetSdk。
2. 首次装载需要真实 surface；不依赖 load 成功后才挂 surface。native 装载测试使用公开 ComposeWindow/MediampVideoSurface，取消测试覆盖裸实例和真实 PlayerRoute 卸载路径。
3. 项目 color/PGS/cache 与用户有效选项按原顺序移入 configureOptions。构造后只重放上游再次覆盖的四键：save-position-on-quit、force-window、idle、keep-open，保序保重复。失败仍显式暴露。
4. 缓冲速率取 NetworkStats，UNKNOWN_SPEED→null，0保留0。按媒体生命周期取消/重建订阅；速率字段、缓冲事件发布与边界清空共用锁，release在上游close前清空。保留1s缓存区间/磁盘占用采样，保持背压，不丢事件、不加产品超时。
5. **本次不交付显示尺寸接线。** 真实SAR媒体曾从1024×576回退到720×576，并使增强effective由Off变Performance；旋转媒体也未按预期交换宽高。按原计划的保守适配安排撤回E接线，继续读既有video-params/w,h。原E源码、素材、失败XML均保全，目标延期而非宣布已解决。
6. POM与FFmpeg运行时许可声明只作制品证据。发布前仍须解决[分发材料清单（归档索引）](../history/archive.md#source-ee6e8bba90910080234e7d673eb90dae7116780d)的缺件；不将当前测试包描述为分发验收完成。

## 代价与边界

每媒体订阅与缓冲锁增加少量内部状态；慢事件消费者可能使持锁emit等待，这是接受的既有背压语义。显示尺寸收益延期，原编码尺寸路径的SAR/旋转局限与切音频瞬时旧尺寸观察继续保留。不同GPU、多屏/DPI、HDR/真实字幕与真实Emby尚不能由本机测试推定。

最终源码六个测试任务共293例零失败零跳过、Android Mobile/TV编译与桌面createDistributable通过；独立OpenGL两例通过。详细版本、反例、截图与恢复点在[交付复审（归档索引）](../history/archive.md#source-bd70c776e9aea148ada8995be0ebe82a8b1bdb70)。本决定仅更新对应版本/选项/速率/首次surface条款，不撤销其它播放、缓存和会话契约。
