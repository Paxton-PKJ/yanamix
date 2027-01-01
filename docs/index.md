# Yanamix 文档索引

<!-- agent-docs {"kind":"index","status":"accepted","scope":["documentation/navigation"],"sources":["docs/adr/8c9492b6-2bb7-4111-8477-0e129639b374-documentation-directory-consolidation.md"]} -->

按功能或问题读取当前分支的相关专题，不全量加载历史。规范描述当前契约，ADR解释取舍，work记录接续，history保存版本证据；代码事实和已批准目标有差异时明确记录。

| 主题 | 当前入口 |
|---|---|
| Agent协作、记录与旧注释查询 | [协作协议](development/agents.md) |
| 终端、Windows Java/Gradle、并行构建 | [构建](development/build.md) |
| Nightly、Preview、Stable 与 Windows 便携版 | [发行操作说明](../tools/ci/README.md#android-nightly) · [渠道与安装身份](adr/374295e9-306e-45ae-a173-e4c5404c6a1f-release-channels-and-android-nightly.md) · [便携版存储](adr/429a9415-cd95-4031-8493-b58cb5da51f0-windows-portable-data-and-player-cache.md) |
| Windows x64 Nightly 再分发审查 | [架构与分发条件](adr/4a7af3fe-0a11-4d29-97e7-abca3fed6be0-windows-nightly-portable.md) · [清点结论与未决项](work/fe4e281a-de2c-40cd-af3f-d8e7bebc07f4-windows-nightly-review/record.md) |
| 错误处理、限制依据和验证等级 | [质量](development/quality.md) |
| 提交说明 | [提交规范](development/commits.md) |
| 公开基线、旧仓库及提交体积 | [基线决定](adr/3137bda2-693e-43c4-9336-b0b0d529a990-public-development-baseline.md)、[检查工具](../tools/README.md) |
| SQL、成员、本地意图、队列、就绪与清除 | [存储与用户态](development/data/local-membership.md) |
| 请求资格、缓存身份、详情快照和取消 | [请求与缓存](development/data/request-cache-lifecycle.md) |
| 跨服判同、质量排名与只读推荐 | [质量评估](development/data/cross-server-evaluation.md) |
| 聚合双开关、分区、失败与渐进展示 | [渐进聚合](development/data/progressive-aggregation.md) |
| UI通用组件、收藏显示与交互 | [UI约束](development/ui/common.md) |
| 弹窗事务与呈现 | [弹窗](development/ui/dialogs.md) |
| 拖拽与自动滚动 | [拖拽](development/ui/drag-reorder.md) |
| UI请求归属、刷新和载荷轴 | [请求所有权](development/ui/request-ownership.md) |
| List/Grid布局变换 | [布局切换](development/ui/layout-transition.md) |
| 双live树与全局主题过渡 | [根主题过渡](development/ui/root-transition-theme.md) |
| 主题、外观与状态图标 | [主题](development/ui/theme.md)、[外观](development/ui/appearance-selection.md)、[图标](development/ui/stateful-icons.md) |
| 图片身份、显示、缓存与预热 | [图片](development/ui/image-loading.md) |
| 日志写入、事件身份、数据源与持久化 | [日志](development/logging.md) |
| 模块与依赖方向 | [模块](architecture/modules.md) |
| 平台装配、凭证、网络与文件能力 | [平台能力](architecture/platform-capabilities.md) |
| 登录、session、登出与认证阻塞 | [认证](architecture/server-authentication.md) |
| 播放协商、轨道、会话上报与退出 | [播放](architecture/playback.md) |
| 后端、MediaMP版本/许可、surface与线程 | [播放器后端](architecture/player-backends.md) |
| 导航与输入/窗口形态 | [导航](architecture/navigation.md)、[自适应](architecture/adaptive-ui.md) |
| Emby接口和播放能力 | [协议](protocols/emby.md)、[能力](architecture/player-capabilities.md) |
| 弹幕源、编排、时钟与设置 | [弹幕](architecture/danmaku.md) |
| 同步状态、动作、角标与覆盖层 | [同步中心](architecture/sync-center.md) |
| 领域术语 | [CONTEXT](../CONTEXT.md) |

重要决定在[UUID ADR目录](adr/)，独立工作在[UUID work目录](work/)；按任务范围枚举或使用只读`agent-docs List/Inspect`，不在本页复制进度总表。

追溯旧文档、Stage、Trellis、数字ADR、旧注释或原验证时，从唯一[历史查询入口](history/README.md)进入。归档不恢复旧流程，原件不可用须明确说明；当前开发不依赖本机Trellis原文。
