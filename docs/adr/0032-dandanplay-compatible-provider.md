# ADR-0032：dandanplay-compatible provider、多源单选策略与接口演进

- 状态：Accepted
- 日期：2026-06-30
- 关联：ADR-0030、ADR-0031、`docs/01-initial-project-structure.md`、`docs/stages/stage-danmaku-plan.md`、`https://github.com/huangxd-/danmu_api`

## Context

D5/D6 完成后，弹幕系统只有一个 provider：`dandanplay`（弹弹play 官方 API，需签名凭证）。用户反馈需要支持 [danmu_api](https://github.com/huangxd-/danmu_api) 这类**自部署、兼容弹弹play API 规范、无需签名**的弹幕源，并能在设置中添加此类源地址。

实测验证（2026-06-30）确认：
- danmu_api 的端点路径与响应 JSON 结构（`animes`/`animeId`/`episodes`/`comment` 的 `p`+`m` 字段）与弹弹play 官方 API 完全一致，**协议兼容**。
- 但各 danmu_api 实例的 animeId/episodeId 是其私有数据库的自增编号，**跨源完全不重叠**（同一部番《进击的巨人》在两个 danmu_api 实例和弹弹play官方的 animeId 各不相同）。
- 差异：danmu_api 用可选 TOKEN 路径前缀（`/{TOKEN}/api/v2/...`），无需 `X-AppId`/`X-Signature` 签名；弹弹play官方需签名。

同时用户明确了多源弹幕的加载策略，与 D2 当时的"多源合并"假设不同：
- 进入视频后对所有启用源 fan-out search，按源管理列表顺序 + 是否能匹配**选一个最优源**，**每次只有一个源生效**（不合并多源弹幕）。
- 播放器内手动选集列出**所有源的搜索结果**（按源分 Tab），用户手动选用一条。

## Decision

### 1. 新增 `dandanplay-compatible` provider 模块

新增 `shared/danmaku/danmaku-source-dandanplay-compatible/` 模块，provider id = `dandanplay-compatible`。

- 复用弹弹play 协议的 DTO 结构和 `p` 字段解析逻辑，但**各持一份 internal 副本**（不共享 `danmaku-source-dandanplay` 的 DTO/mapper）。理由：两 provider 演化方向可能不同（官方加签名字段、danmu_api 加 `source`/`mergedChild` 等字段），强行共享会逼一方忽略另一方变化；重复量小（~80 行），不值得为去重引入共享抽象层。
- **不签名、不碰 `TokenStore`**：请求不带 `X-AppId`/`X-Timestamp`/`X-Signature`。
- **baseUrl 用户自填**：每个用户添加的源地址不同，从 `DanmakuSourceEntry.address` 读取。
- **address 规范化**：仅去尾斜杠后拼 `/api/v2/...`，不智能剥离用户多填的路径（填错由日志暴露真实原因）。

### 2. `DanmakuSourceEntry` 加 `address: String? = null`

```kotlin
data class DanmakuSourceEntry(
    val providerId: String,
    val name: String,
    val enabled: Boolean = true,
    val address: String? = null,
)
```

- `dandanplay`（官方）条目 `address = null`（用固定官方 baseUrl）。
- `dandanplay-compatible` 条目 `address` 填用户输入的地址。
- 持久化 JSON 加可选字段，`ignoreUnknownKeys = true` + `encodeDefaults = false` 保证旧数据兼容。

### 3. 内置 `dandanplay` 源默认写入 sources 列表

`RealDanmakuSettingsRepository.getSources()` 保证返回的列表含一条内置 `dandanplay` 条目（`DanmakuSourceEntry("dandanplay", "弹弹play", enabled=true, address=null)`）：
- 持久化列表无该条目时补一条并写回，返回补全后的列表。
- 已有则直接返回。
- 这样 UI 和 UseCase 都拿到完整有序源列表，无需各自补内置条目；`isProviderEnabled` 不再走"空列表默认 true"分支。

### 4. `DanmakuProvider` 接口演进

`search` 加可选 `address` 参数，支持 `dandanplay-compatible` 多地址：

```kotlin
interface DanmakuProvider {
    val id: String
    val capabilities: DanmakuProviderCapabilities
    suspend fun search(query: DanmakuSearchQuery, address: String? = null): DanmakuProviderResult<List<DanmakuMatch>>
    suspend fun fetch(episodeId: String): DanmakuProviderResult<List<Danmaku>>
}
```

- `dandanplay` provider 忽略 `address`（固定官方 baseUrl）。
- `dandanplay-compatible` provider 用 `address` 作为 baseUrl。
- `fetch` 不加 `address`——episodeId 编码了溯源信息（见下）。

### 5. `DanmakuMatch` 加 `providerId`

```kotlin
data class DanmakuMatch(
    val episodeId: String,
    val title: String,
    val score: Double,
    val providerId: String,
)
```

实测确认跨源 episodeId 不兼容（各源私有编号），用 A 源 episodeId 去 B 源 fetch 必然失败。`providerId` 让 UseCase 按 match 来源路由 fetch，避免跨源误请求。

### 6. episodeId 编码 `address|realId`（dandanplay-compatible 多地址溯源）

`dandanplay-compatible` provider 内部多地址扇出时，`search` 返回的 `DanmakuMatch.episodeId` 拼成 `"$address|$realEpisodeId"`。`fetch` 时 split 出 address 和 realId，定向请求该地址。

- 无状态溯源——`fetch` 不依赖内部 map，重启后仍可 fetch（对"手动选集结果持久化，下次播放同一集直接使用"的关键保障）。
- `|` 在 URL 中不出现，安全；split 限制 2 段。
- `dandanplay` provider 的 episodeId 仍是纯数字，无 `|`。

### 7. 多源单选策略（算法 B）

**自动匹配（`resolve`）**：按 `sources` 列表顺序遍历每个源条目，调对应 provider 的 `search(query, address)`。**第一个返回非空 match 的源胜出**，取该源内最高分 match，只从该源 `fetch`。后续源不再考虑。返回 `DomainResult<List<Danmaku>>`（弹幕列表，类型不变）。

- 源顺序是主因素（用户通过添加顺序控制优先级），同源内取最高分。
- 不再"汇总全局最高分 + 对所有 provider 用同一 episodeId fetch 合并"——这违背"每次仅一个源生效"且跨源 episodeId 不兼容。

**手动选集（`search`）**：对所有启用源 fan-out search，保留每源各自结果和状态，返回 `List<DanmakuSourceSearchResult>`：

```kotlin
data class DanmakuSourceSearchResult(
    val providerId: String,
    val sourceName: String,
    val matches: List<DanmakuMatch>,
    val error: String?,
)
```

- 放 `shared/data` 层（与 `DanmakuUseCase`/`DanmakuSourceEntry` 同位）。
- 驱动播放器内手动选集的按源分 Tab UI：每个 `DanmakuSourceSearchResult` 一个 Tab，`error` 非 null 显示错误，matches 空且 error null 显示"无结果"。

**`manualFetch(providerId, episodeId)`**：按 providerId 找对应 provider，调 `fetch(episodeId)`。episodeId 对 `dandanplay-compatible` 含 `address|realId` 编码，provider 内部解析定向。

### 8. UseCase 按 source entry 粒度遍历

`RealDanmakuUseCase` 不再用 `getAll<DanmakuProvider>()` 的 provider 粒度扇出，改为按 `settingsRepository.getSources()` 的 **source entry 粒度**遍历：
- 每条 entry 的 `providerId` 映射到 `DanmakuProvider` 实例（`providers.find { it.id == entry.providerId }`）。
- `dandanplay-compatible` entry 用 `entry.address` 调 `search(query, address)`。
- 每个 `dandanplay-compatible` 用户源是独立逻辑源/独立 Tab（方案 B），不是一个 provider 挤一个 Tab。

### 9. D5 设置页添加源对话框

添加弹幕源功能**只对 `dandanplay-compatible` 生效**：
- 对话框固定添加 `dandanplay-compatible` 类型，收**名称 + 地址**两字段，providerId 对用户不可见。
- `dandanplay` 内置源在源列表中只做开关，不可删除、不可编辑地址（UI 按 `providerId == "dandanplay"` 判断）。
- `dandanplay-compatible` 用户源可删除、可开关。
- 弹弹play 凭证配置（AppId/AppSecret）本次不做，后续按需补充。

## Consequences

正面：
- 支持 danmu_api 等自部署兼容源，用户可添加任意数量源地址。
- 多源单选策略符合用户心智模型（每次一个源生效，按优先级选用）。
- 手动选集按源分 Tab，清晰展示所有源结果和失败状态。
- episodeId 无状态溯源，手动选集持久化绑定重启后仍可 fetch。
- `DanmakuMatch.providerId` 修正了跨源 episodeId 不兼容的潜在缺陷。

负面：
- `DanmakuProvider.search` 接口签名变更，所有 provider 实现（dandanplay、dandanplay-compatible、FakeDanmakuProvider）要适配。
- `DanmakuMatch` 加字段，现有测试和 `DanmakuMatcher` 要适配。
- `RealDanmakuUseCase` 的 `resolve`/`search`/`collectDanmaku` 逻辑重写，现有测试要重写。
- 新模块 + DTO 复制增加少量代码量。

## 否决的替代方案

1. **改造现有 `DandanplayProvider` 支持可配置 baseUrl + 签名开关**（问题 1 方案 B）：弹弹play官方（需签名）和 danmu_api（无需签名）在身份上不同，混在一个 provider 会让签名/baseUrl 逻辑纠缠。否决。
2. **DTO/mapper 提取到 danmaku-api 共享**（问题 3 选项 2）：违反 ADR-0031——danmaku-api 禁止依赖具体弹幕源协议 DTO。否决。
3. **DTO/mapper 提取到共享 `danmaku-source-dandanplay-protocol` 模块**（问题 3 选项 3）：为去重引入抽象层，违反 AGENTS.md「无理由新增抽象层」；两 provider 演化方向不同。否决。
4. **跨 provider 用同一 episodeId fetch 合并多源弹幕**（问题 8 方案 1）：实测确认跨源 episodeId 不兼容，会产生无意义失败请求和日志噪音，且违背"每次仅一个源生效"。否决。
5. **`dandanplay-compatible` 多地址对外是单 provider/单 Tab**（问题 14 方案 A）：用户添加的多个自部署源挤一个 Tab，无法区分，违背"每个添加的源是独立源"的心智模型。否决。
6. **`AddressableDanmakuProvider` 子接口**（问题 15 做法 2）：多一层接口，UseCase 要类型检查分支；不如 search 加可选 address 参数简洁。否决。

## Impact

- 新增模块：`shared/danmaku/danmaku-source-dandanplay-compatible/` + `settings.gradle.kts` include
- `docs/01-initial-project-structure.md`：目录树、依赖图、禁止条款、settings include 草案新增模块（按 initial-changes 流程）
- `danmaku-api`：`DanmakuProvider.search` 加 address 参数；`DanmakuMatch` 加 providerId
- `shared/data`：`DanmakuSourceEntry` 加 address；新增 `DanmakuSourceSearchResult`；`DanmakuUseCase.search` 返回类型变更；`RealDanmakuSettingsRepository.getSources` 补内置条目；`RealDanmakuUseCase` 重写 resolve/search/collectDanmaku
- `danmaku-source-dandanplay`：`DandanplayProvider.search` 适配新接口 + 填 providerId
- `danmaku-testing`：`FakeDanmakuProvider.search` 适配新接口
- `feature/settings`：添加源对话框改为名称+地址；源列表按 providerId 区分内置/可删
- `feature/player`：手动选集改分 Tab；`ManualSearchResult` 加 providerId；`manualFetch` 用 result.providerId
- 测试：`DanmakuUseCaseTest`/`DanmakuSettingsRepositoryTest`/`DanmakuMatcherTest` 同步更新

## Follow-up Tasks

- [ ] 更新 `docs/01-initial-project-structure.md`（initial-changes）
- [ ] 更新 `settings.gradle.kts` include
- [ ] 更新 `docs/stages/stage-danmaku-plan.md` Revision History
