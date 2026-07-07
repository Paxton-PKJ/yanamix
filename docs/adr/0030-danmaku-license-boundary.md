# ADR-0030：弹幕系统许可证边界

- 状态：Accepted
- 日期：2026-06-29
- 关联：ADR-0014、`docs/research/danmaku-engine-integration.md`、`docs/stages/stage-danmaku-plan.md`

## Context

Yanamix 弹幕系统需要参考现有开源弹幕引擎实现。经调研确认：

- **mediamp**（open-ani/mediamp）：Apache-2.0 许可，仅含播放器内核，不含弹幕模块。可安全参考和链接。
- **animeko**（open-ani/animeko）：AGPL-3.0 许可，包含完整弹幕引擎（`danmaku/api`、`danmaku/ui`、`danmaku/ui-config`、`danmaku/dandanplay`）。AGPL 含网络分发传染条款，将其源码复制或改编进 LGPL 商业工程会造成许可证冲突。

弹弹play 作为首个弹幕源 provider，其 v2 API 为公开 HTTP 接口，调用不受 AGPL 约束。

## Decision

### 许可证分区

1. **animeko（AGPL-3.0）弹幕模块**：
   - 可以阅读其架构思想、模块边界设计、时序策略
   - 禁止复制、改编、移植其源码（包括渲染算法、provider 客户端、会话时序实现）
   - 禁止 fork animeko 弹幕模块作为 Yanamix 子模块
   - 禁止将 animeko 弹幕相关类型签名、变量名、注释原封不动搬入本工程

2. **mediamp（Apache-2.0）**：
   - 可安全参考、链接
   - 但其不含弹幕能力，对弹幕功能无直接帮助

3. **弹弹play v2 公开 HTTP API**：
   - 仅调用公开端点（`search/anime`、`search/episodes`、`POST match`、`comment/{episodeId}`）
   - 不使用弹弹play 未公开的内部接口
   - AppId/Secret 走安全存储，不明文写入代码

### Clean-room 独立实现要求

以下模块必须由 Yanamix 团队独立设计和实现，不得基于 animeko 源码改编：

- 弹幕渲染引擎（轨道系统、碰撞规避、帧推进、Canvas 绘制）
- 弹幕会话时序（锚点同步、帧插值、seek 重排、暂停冻结）
- Provider 客户端（HTTP 签名、DTO 解析、错误处理）
- 匹配算法（标题相似度、集号匹配、时长接近度打分）
- 富文本/表情解析（标签语法归一化）

### PR Review 检查项

所有弹幕相关 PR 必须包含以下检查：

- 确认无 animeko 弹幕模块源码片段
- 确认无 animeko 特有的类名/方法名/注释原封搬入
- 确认渲染算法为独立实现

## Consequences

正面：
- 许可证风险在动工前消除，不会在开发中途发现合规问题
- Clean-room 要求确保实现独立性，降低法律风险
- 仍可借鉴 animeko 的架构思想（模块划分、时序策略方向），不是闭门造车

负面：
- 无法直接复用成熟的弹幕渲染代码，开发成本增加
- 需要独立验证渲染性能和时序精度

## 否决的替代方案

1. **直接 fork animeko 弹幕模块并修改**：AGPL 传染，Yanamix LGPL 商业目标不允许。否决。
2. **通过 animeko 弹幕模块作为运行时依赖链接**：AGPL 要求整个组合作品以 AGPL 发布，与 LGPL 商业目标冲突。否决。
3. **放弃参考任何现有实现**：过于保守，架构思想和方向性参考不构成版权侵权。否决。
