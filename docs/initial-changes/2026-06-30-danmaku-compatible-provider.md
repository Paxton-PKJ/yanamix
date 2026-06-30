# Initial Structure Change Proposal: 新增 danmaku-source-dandanplay-compatible 模块

## Problem

`docs/01-initial-project-structure.md` 当前 `shared/danmaku/` 聚合模块组只含四个子模块（danmaku-api、danmaku-ui、danmaku-source-dandanplay、danmaku-testing）。需要新增 `danmaku-source-dandanplay-compatible` 子模块，承载兼容弹弹play API 规范、无需签名、baseUrl 可配的自部署弹幕源 provider（如 danmu_api）。

## Why It Matters

`docs/01-initial-project-structure.md` 是项目结构优先级最高的文档。新弹幕源模块的目录、依赖方向、禁止条款、settings include 都以它为准。不更新将导致新模块缺乏结构约束，且与 ADR-0032 决策脱节。

## Options

1. 改造现有 `danmaku-source-dandanplay` 支持可配置 baseUrl + 签名开关，不新增模块。
2. 新增 `danmaku-source-dandanplay-compatible` 子模块，与 `danmaku-source-dandanplay` 并列。

## Decision

采用方案 2。新增 `shared/danmaku/danmaku-source-dandanplay-compatible/`，与 `danmaku-source-dandanplay` 同风格并列。理由见 ADR-0032：
- 弹弹play官方（需签名）和 danmu_api（无需签名、baseUrl 可配）在身份和演化方向上不同，混在一个 provider 会让签名/baseUrl 逻辑纠缠。
- ADR-0031 已明确"新增弹幕源只需在 `shared/danmaku/` 下新建 `danmaku-source-<name>/`，不改 feature 或 data"。

## Impact

- `docs/01-initial-project-structure.md`：
  - 推荐目录树 `shared/danmaku/` 下新增 `danmaku-source-dandanplay-compatible/`
  - 依赖方向图新增：`shared:danmaku:danmaku-source-dandanplay-compatible -> shared:danmaku:danmaku-api -> shared:platform:api`
  - 禁止条款补充：该模块禁止依赖 Compose、其他弹幕源模块；除 `danmaku-source-dandanplay` 和 `danmaku-source-dandanplay-compatible` 外，任何模块禁止包含弹弹play协议 DTO 或签名逻辑
  - settings include 草案新增 `:shared:danmaku:danmaku-source-dandanplay-compatible`
- `settings.gradle.kts`：新增 include
- `shared:app-shell`：DI 装配新增 `dandanplayCompatibleModule`

## Follow-up Tasks

- [x] 新增 ADR-0032
- [ ] 更新 `docs/01-initial-project-structure.md`
- [ ] 更新 `settings.gradle.kts` include 列表
- [ ] 创建模块目录与 build.gradle.kts
