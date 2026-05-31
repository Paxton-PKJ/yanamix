# Emby 协议接入指引

> 本文是一份**协议索引**，不是 API 全文。它的目的：给实现者（人或 AI agent）一份
> 「权威来源 + 阶段 4 端点清单 + 必须核对项 + fixtures 约定」，
> 防止凭记忆生成端点 / 字段——尤其是把 Emby 和 Jellyfin 混淆。
>
> **铁律：本文里所有以「候选」标注的端点路径、参数、字段，都必须先在第 1 节权威来源核对后再写进代码。** 
> 核对完打勾并记录权威来源位置。本文不替代 spec，只是带你快速定位到 spec 的对应位置。
> 本文中S4表示Stage 4建议实现的api调用

---

## 0. 版本绑定（先填这里）

| 项                   | 值        |
| ---------------------- | ----------- |
| 参照的 emby SDK 版本 | 4.9.5.0   |
| 本文最近一次核对日期 | 2026.5.30 |

> Emby 的 SDK / REST 文档随服务器版本自动更新，端点与字段会随版本变化。
> 任何来自**其他版本**的描述（包括本文残留的候选值、训练数据里的记忆、Jellyfin 的经验）都必须重新核对。

---

## 1. 权威来源

1. **Emby SDK 本地包**：docs/external/emby-sdk
   含离线文档 + 6 种以上语言的 REST client 源码。

   - 我们**不**用它的 client 代码当依赖（Yanamix 手写 Ktor + 自己的 DTO/mapper）。
   - 它的强类型 client（如 TS / Java / C# 版）可作**交叉校验**：拿不准字段名时翻一份对照。

> 实现规则：**端点路径、查询参数、请求/响应 schema 一律以来源 1 为准；字段名拿不准时用来源 1 强类型 client 交叉确认。**

---

## 2. 能力域索引

下面每项给出「候选端点 / 约定」作为**查找起点**。写进代码前去第 1 节核对，核对完勾选。

### A. 连接与认证

- [ ] 〔S4〕认证头格式（候选：`X-Emby-Authorization`，含 Client / Device / DeviceId / Version；登录后携带返回 token，候选 `X-Emby-Token`）→ 核对**确切头名**与字段，确认 token 放 header 还是 query。⚠️ Emby↔Jellyfin 此处最易混。
- [ ] 〔S4〕认证头：

  - 核对 `Authorization` 与 `X-Emby-Authorization` 在目标版本中的可用性
  - 核对 header schema：`Emby UserId="...", Client="...", Device="...", DeviceId="...", Version="...", Token="..."`
  - 登录返回的 `AccessToken` 后续优先按官方文档使用 `X-Emby-Token`
- [ ] 〔S4〕登录（候选：`POST /Users/AuthenticateByName`）

  - body 字段候选：`Username` + `Pw`，不要想当然写成 `password`
  - 返回候选：`AccessToken` / `User.Id` / `ServerId`
  - 后续请求候选：通过 `X-Emby-Token` 携带 token
- [ ] 〔S4〕公共系统信息（候选：`GET /System/Info/Public`，无需鉴权）→ 连接测试用。
- [ ] 〔S4〕鉴权后系统信息（候选：`GET /System/Info`）。
- [ ] 〔S4〕登出 / 会话失效（候选：`POST /Sessions/Logout`）→ 核对。
- [ ] 〔S8+〕上报客户端能力（候选：`POST /Sessions/Capabilities/Full`）→ 可选。

### B. 媒体浏览

- [ ] 〔S4〕用户的库 / 视图（候选：`GET /Users/{UserId}/Views`）。
- [ ] 〔S4〕库内条目（候选：`GET /Users/{UserId}/Items`，参数 `ParentId` / `IncludeItemTypes` / `Recursive` / `SortBy` / `Fields`）→ 核对分页 `StartIndex` / `Limit`，确认要带哪些 `Fields`。
- [ ] 〔S4〕季 / 集（候选：`GET /Shows/{SeriesId}/Seasons`、`GET /Shows/{SeriesId}/Episodes`，带 `UserId` / `SeasonId`；或按 `ParentId` 取）→ 核对层级取法。
- [ ] 〔S7/S8+〕首页行：最近添加 / 继续观看 / 下一集（候选：`/Users/{UserId}/Items/Latest`、`/Users/{UserId}/Items/Resume`、`/Shows/NextUp`）→ 阶段 4 库兼首页可先不做，丰富首页时再接。
- [ ] 〔S8+〕分类浏览：类型 / 工作室 / 人物（候选：`/Genres`、`/Studios`、`/Persons`）→ 可选。

### C. 搜索

- [ ] 〔S4〕搜索（候选：`GET /Users/{UserId}/Items?SearchTerm=&IncludeItemTypes=&Recursive=true`）→ 核对是否另有 `/Search/Hints`，以及哪个更适合搜索页。

### D. 详情与元数据

- [ ] 〔S4〕单条详情（候选：`GET /Users/{UserId}/Items/{Id}`）→ 核对 `Fields` 能否带 `ProviderIds`、`Overview`、`People` 等。
- [ ] 〔S4〕外部 ID：domain `MediaDetail.externalIds` ↔ Emby `ProviderIds`，注意 key 映射（Tmdb / Tvdb / Imdb），保持通用键、**不**用 datasource 专有字段名。
- [ ] 〔S4〕图片 URL（候选：`/Items/{Id}/Images/{Type}`，带 `tag` / `maxWidth` 等）→ 核对参数。
- [ ] 〔S8+〕相似 / 推荐（候选：`/Items/{Id}/Similar`）→ 可选。

### E. 用户数据与状态

- [ ] 〔S4 读 / S5 写〕条目上的 UserData（候选字段：`PlaybackPositionTicks`、`Played`、`PlayCount`、`IsFavorite`）→ 详情/列表里随条目返回，核对字段名。
- [ ] 〔S5〕标记已播 / 未播（候选：`POST` / `DELETE /Users/{UserId}/PlayedItems/{Id}`）→ 核对。
- [ ] 〔S8+〕收藏 / 取消（候选：`POST` / `DELETE /Users/{UserId}/FavoriteItems/{Id}`）→ 可选。

### F. 播放协商（PlaybackInfo）

- [ ] 〔S4〕播放信息

  - 优先实现 `POST /Items/{Id}/PlaybackInfo`，body 使用 `PlaybackInfoRequest`，用于携带 `UserId`、`DeviceProfile`、直连/转码能力等播放能力信息。
  - 官方也存在 `GET /Items/{Id}/PlaybackInfo?UserId=...`，可用于简单核对，但阶段 4 以 POST 为准。
- [ ] 〔S4〕返回的 `MediaSources` / `MediaStreams`（容器、视频/音频/字幕轨、编码、直链 vs 转码）→ 字段形状**对着真实响应**确认。
- [ ] 〔S6〕`DeviceProfile`：决定服务器是否/如何转码。其内容应由 `PlayerCapabilities`（video-player 后端）映射而来，**不**在 datasource 里硬编码能力。

### G. 播放流地址

> ⚠️ **优先使用 PlaybackInfo 返回的** **`MediaSources`** **里给出的 URL（如** **`TranscodingUrl`**  **/**  **`DirectStreamUrl`**  **/**  **`Path`** **），不要凭记忆手拼**——手拼流地址是幻觉高发区。

- [ ] 〔S6〕直链 / 直接 stream（候选：`/Videos/{Id}/stream`，带容器/容器扩展名与参数）→ 核对，优先用 PlaybackInfo 返回值。
- [ ] 〔S6〕HLS 转码（候选：`/Videos/{Id}/master.m3u8`，带 `MediaSourceId`、`DeviceId`、`PlaySessionId` 等）→ 核对，优先用返回的 `TranscodingUrl`。
- [ ] 〔S6〕音频流（候选：`/Audio/{Id}/...`）→ 按需核对。
- [ ] 〔S6〕字幕投递（候选：`/Videos/{Id}/{MediaSourceId}/Subtitles/{Index}/Stream.{ext}`）→ 核对外挂字幕取法。
- [ ] 〔S6〕结束转码会话 / 释放资源（候选：`DELETE /Videos/ActiveEncodings`，带 `PlaySessionId` / `DeviceId`）→ 退出播放时清理。

### H. 播放会话上报

> 与 `shared/playback/playback-session` 对接；进度上报要**节流**，不要每帧/每秒猛发。

- [ ] 〔S5〕开始播放（候选：`POST /Sessions/Playing`，body 含 `ItemId`、`PlaySessionId`、`MediaSourceId` 等）。
- [ ] 〔S5〕进度上报（候选：`POST /Sessions/Playing/Progress`，含 `PositionTicks`、`IsPaused` 等）。
- [ ] 〔S5〕停止播放（候选：`POST /Sessions/Playing/Stopped`，含最终 `PositionTicks`）→ resume position 经此回传。
- [ ] 〔S5〕核对节流间隔与 resume/watched 判定阈值由谁决定（应在 playback-session，不在 datasource）。

### I. 下载与离线

> ⚠️ Emby 的 Sync/部分下载能力可能受 **Emby Premiere** 限制；务必结合第 0 节版权/订阅状态核对。

- [ ] 〔S7〕直接下载原文件（候选：`GET /Items/{Id}/Download`）→ 核对鉴权与是否受限。
- [ ] 〔S7〕Sync API（候选：`/Sync/Items`、`/Sync/JobItems` 等）→ 复杂且版本/订阅敏感，按需核对；能用直接下载满足离线就优先简单方案。
- [ ] 〔S7〕离线 resume/watched：断网时记本地，恢复后通过 H 区上报（与 WebDAV 的 local history reporter 思路一致）。

---

## 3. 全局约定与已知坑（贯穿所有阶段）

- [ ] **时间单位 ticks**：Emby 用 ticks（候选换算：1 秒 \= 10,000,000 ticks，1 tick \= 100ns）→ 核对 `RunTimeTicks` / `PlaybackPositionTicks` / `PositionTicks` 换算，**在 domain 内统一成毫秒 /**  **`Duration`**，不让 ticks 漏到上层。
- [ ] **错误响应结构**与各端点 HTTP 状态码语义（认证失败、找不到、转码相关）。
- [ ] **分页**：`StartIndex` + `Limit`，返回 `TotalRecordCount`（核对实际字段名）。
- [ ] **PlaySessionId / DeviceId 一致性**：协商(F)、流地址(G)、会话上报(H)、结束转码(G) 之间要串同一组标识，核对来源与传递。
- [ ] **边界（架构铁律）** ：以上所有 DTO **只允许存在于** **`datasource/emby`** **内部**，不得泄漏到 `feature` / `playback` / `video-player`；能力差异统一经 `DatasourceCapabilities` 暴露，UI/feature 不得出现 `if (emby)`；流地址优先用服务端返回值而非手拼。

---

## 4. Fixtures 约定（跑通各阶段时顺手留，不必抓包）

每接通一个能力域，就把其真实响应存成 fixture，供 mapper 单测、resolver fixtures、session 上报测试复用——等于零额外成本。

- 用 `curl` 即可，无需 Wireshark/代理嗅探：

bash

```bash
  curl -H "X-Emby-Authorization: <核对后的头>" \
       -H "X-Emby-Token: <token>" \
       "<server>/Users/<userId>/Items?IncludeItemTypes=Movie&Recursive=true&Limit=20" \
       > items_movies.json
```

- 建议目录：`datasource/emby/src/commonTest/resources/fixtures/emby/`
- 命名：`<能力>_<场景>.json`，例如`auth_success.json`、`system_info_public.json`、`views.json`、`items_movies.json`、`search_inception.json`、`item_detail_series.json`、`episodes_s1.json`、`playbackinfo_directplay.json`、`playbackinfo_transcode.json`、`sessions_playing.json`、`sessions_progress.json`、`download_item.json`
- **脱敏**：抹掉真实 token、密码、用户名、服务器地址；内部 Id 可保留或替换占位。

  如响应里包含本地文件路径、公网域名、内网 IP、真实媒体文件名，可按需替换。
- 每份 fixture 顶部（或同名 `.md`）记一行：来自哪个 Emby 版本 + 抓取日期。

---

## 5. 边界与非本文范围

- **非 Emby 数据源**（Jellyfin / WebDAV / 其他）走各自的协议文档；它们可复用本文的 HTTP/mapper/playback 经验，但差异通过 `DatasourceCapabilities` 与各自 datasource policy 处理，**不**写进本文。
- 不在此定义 SQLDelight schema、UI 行为、播放器后端实现——本文只管 Emby 协议的读取与调用。
- 受 Emby Premiere 限制的能力（部分 Sync 等）需在第 0 节标明订阅状态后再核对可用性。