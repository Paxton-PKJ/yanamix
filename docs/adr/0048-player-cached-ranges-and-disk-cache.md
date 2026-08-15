# ADR-0048：播放器缓存区间上报与磁盘缓存

- 状态：Accepted
- 日期：2026-08-12
- 关联：ADR-0037（能力缺席即隐藏）、ADR-0047（MediaMP 0.3.0 升级）、`docs/mediamp-mpv/mediamp-integration.md`

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-12 | v1.0 | 初版 | 见下文 |
| 2026-08-12 | v1.1 | 档位改为两端统一阶梯（内存 64 MB→1 GB、磁盘 256 MB→4 GB 逐档翻倍），三项交互由平铺 RadioButton 改为折叠下拉，并合并到「播放缓存」单一子标题下；说明文案由分组级小字拆进各行 summary | 产品要求；平台保护从"限制可选范围"改为"保守默认值"，详见「设置项」一节 |
| 2026-08-15 | v2.0 | **按 mpv 原生 demuxer cache 模型重建缓存设置**：前向拆为「时长 `cache-secs`」＋「容量 `demuxer-max-bytes`」两个并列约束；新增 `demuxer-donate-buffer=no` 使前后向预算独立；磁盘缓存删除容量档位改为纯开关（`DiskCacheLimiter` / `parseFileCacheBytes` / `MediampDiskCacheLimitTest` 一并删除）；不再按码率折算任何参数、不实现任何应用侧缓存淘汰；缓存设置**仅对接 MediaMP 后端**，自构建 mpv 后端脱钩 | v1.x 把缓存建模成"前向/后向/磁盘三个独立池"，与 mpv 实际工作方式不符，多条假设经实测推翻。详见「v2.0：按 mpv 原生缓存模型重建」 |

## Context

进度条需要在同一轨道上区分「已播放 / 未播放但本地已缓存 / 未播放」，并让用户感知到「看过的内容
反复拖动不会重新下载」。原实现有两处根本问题：

1. **数据源语义错误**。缓冲条取 mpv `demuxer-cache-time`，而 mpv 官方文档明确该属性是
   *"guessed buffering amount"*（猜测值），且写明 seek range 的末端**通常小于**它。也就是说
   旧实现承诺的缓冲区间里有一部分，用户拖过去仍会重新拉流。
2. **单端点模型撑不起需求**。`bufferedPosition: Duration?` 只能表达一个末端，无法表达跳着看
   留下的多个缓存孤岛。

同时，"不重新下载"的保证范围受限于内存缓存容量（桌面 512 MiB 前向 / 256 MiB 后向），在 20 Mbps
码率下后向仅约 1.7 分钟，一集 24 分钟的番剧远装不下。

### 实测确认的关键事实

以下均以真实 libmpv（Windows MediaMP runtime）验证，非文档推断：

| 事实 | 证据 |
|---|---|
| `demuxer-cache-state` 是 NODE 属性，**所有子路径经字符串接口一律返回 null** | `demuxer-cache-state/seekable-ranges`、`.../0/start` 等全部为 null；整体读为字符串则返回完整 JSON |
| 其 JSON 的 `ts-per-stream` 子数组**含有与顶层同名的 `cache-end`/`reader-pts`** | 全文正则匹配键名会误取子对象的值 |
| `cache-on-disk` 不配 `demuxer-cache-dir` 会失败并**静默**退回内存缓存 | 日志 `[lavf] Failed to create file cache.`；显式给目录后文件正常落盘 |
| 磁盘缓存**不损失** seekability | 开/关磁盘缓存对照：`seekable-ranges` 与 `debug-byte-level-seeks` 均一致，内存占用从 1154560 B 降至 83648 B |
| 运行时禁用 `cache-on-disk` 后，**已落盘部分仍可 seek** | 禁用后连续三次前后向 seek，`low=0 byte=0`，ranges 不变 |
| mpv **没有任何**限制磁盘缓存文件大小的选项 | 穷举手册全部 cache 相关选项：`cache` / `cache-on-disk` / `cache-pause{,-initial,-wait}` / `cache-secs` / `demuxer-cache-{dir,unlink-files,wait}` / `demuxer-seekable-cache`（其余 4 个为 gpu-shader/icc 无关项） |
| mpv 的秒级缓冲选项**只作用于预读方向**，后向没有 | 秒级仅 `cache-secs` / `demuxer-readahead-secs` / `demuxer-hysteresis-secs`；后向唯一选项是 `demuxer-max-back-bytes`，不存在 `*-back-secs`。故前向可按时长、后向只能按容量（v2.0 保留该结论） |
| `--demuxer-max-bytes` 在 `cache-on-disk=yes` 下只约束**元数据** | mpv 文档：元数据超限只裁元数据、**不裁缓存文件**；缓存文件 append-only，唯一回收时机是媒体关闭 |

## Decision

### 1. 缓存区间改用 `seekable-ranges`，契约支持多段

- `PlayerBufferingState.bufferedPosition: Duration?` → `cachedRanges: List<CachedRange>?`
- `null` = 该指标不可用（UI 不画）；**空列表 = 确实没有可 seek 的缓存**。两者语义不同，不可合并
- 不新增 `supportsCachedRanges` 能力位：三端同为 mpv 且都能读该属性，恒 true 的标志属无依据抽象

**多段支持不是预留而是刚需**（2026-08-12 实测补充）：跳跃访问 6 处后 `seekable-ranges` 实测累积
到 **6 段并全部保留**，回访已缓存位置命中缓存、不重新下载，该岛就地向后延伸。区间列表按最近访问
排序（当前所在岛恒在首位）。若沿用单端点 `bufferedPosition` 模型，这 6 段只能塌成 1 个数字。
详见 `docs/spikes/memory-cache-pruning-and-seekable-ranges.md`。

### 2. 手写最小解析器，置于 `video-player-api`

- 不引入 kotlinx.serialization：两个后端模块依赖极简（koin + coroutines + jna），为两个字段
  各加一份序列化插件与依赖不成比例
- **只在嵌套深度 1 匹配键名**，规避 `ts-per-stream` 同名字段
- 放 api 模块而非任一后端：两后端都要用且彼此不依赖，让 backend-mediamp 依赖 backend-mpv 会把
  后者的 JNI 原生构建与 libmpv 解包一并拖进来

### 3. 采样借用既有心跳

`demuxer-cache-state` 无法 observe（NODE 属性）。MediaMP 侧复用既有 1s 轮询；裸 mpv 两端借
`cache-speed` 的秒级属性通知作为采样点。均不新增轮询循环。

### 4. 磁盘缓存 ~~+ 应用侧容量上限~~（v2.0 修订）

- 启用 `cache-on-disk` 并**显式**提供 `demuxer-cache-dir`（Android 用应用私有缓存目录）
- ~~上限由应用侧实现（mpv 无此能力）：监控 `demuxer-cache-state/file-cache-bytes`，触达即
  `cache-on-disk=no`~~ **（已由 v2.0 废弃，理由见下文）**

## ~~新增限制的完整说明（AGENTS.md 要求）~~（v1.0–v1.1，已由 v2.0 移除）

> **已废弃（Superseded by v2.0）**。该方案基于两条后被推翻的认识：一是把 `file-cache-bytes`
> （磁盘文件的**物理大小**）当作"有效缓存范围"的度量，二是把 `cache-on-disk` 当成一个有独立
> 容量预算的二级缓存。实际上文件里仍有数据 ≠ 该位置仍可 seek——对应的 demuxer metadata 被 mpv
> prune 后即失效；`cache-on-disk` 也只是改变 packet payload 的存储介质，缓存范围仍由同一个
> demuxer cache 按前后向预算管理。原文保留于 git 历史，此处不再展开。
> 取而代之的是「磁盘缓存只做开关」，见下文 v2.0 决策 4。

## v2.0：按 mpv 原生缓存模型重建

### 事实：mpv 只有一个 demuxer cache

v1.x 把缓存建模成"前向内存池 + 后向内存池 + 独立磁盘池"三套机制，这与 mpv 实际工作方式不符。
真实结构是：

```
             mpv demuxer cache（唯一）
                       │
         ┌─────────────┴─────────────┐
     metadata                  packet payload
         │                            │
        RAM              cache-on-disk=no  → RAM
                         cache-on-disk=yes → 临时缓存文件
```

`cache-on-disk` **只改变 packet payload 的存储介质**，元数据始终在内存，缓存范围仍由同一个
demuxer cache 按下述预算管理。它不是独立的二级缓存，也没有独立容量语义。

### 参数映射（v2.0 最终口径）

| 设置项 | mpv 参数 | 语义 |
|---|---|---|
| 前向预读时长 | `cache-secs` | 当前播放位置之后最多预读多久 |
| 前向缓存容量上限 | `demuxer-max-bytes` | 前向预读最多占用多少 packet cache |
| 回退缓存容量 | `demuxer-max-back-bytes` | 已播放/历史数据的保留容量 |
| 磁盘缓存 | `cache-on-disk`（+ 必填 `demuxer-cache-dir`） | 是否使用 mpv 原生 disk-backed cache |
| —（固定下发） | `demuxer-donate-buffer=no` | 前后向预算相互独立 |

**前向两项是并列约束、取先触达者**，mpv 文档明确 demuxer「stop reading additional packets as
soon as **one of the limits** is reached」。因此：

- `cache-secs` 本身已能限制低码率媒体的前向预读时长，**不需要**按媒体码率 × 时长去算
  `demuxer-max-bytes`（v1.x 曾如此，已删除）。
- `demuxer-max-bytes` 是**独立的内存资源保护上限**（默认 128 MiB），不是"为了保证一定缓存满
  指定时长"而派生的值，也**不是整个 packet cache 的总预算**——它只约束前向。

**为什么必须 `demuxer-donate-buffer=no`**：该选项默认 `yes`，此时后向可借用前向暂时空闲的预算
（mpv 文档：「the back buffer may use memory up to the **sum** of the forward and back buffer
options, minus the active size of the forward buffer」）。默认值下用户设的"回退 64 MB"实际会
占到 64 + 128 MB，两个设置项互相串味、页面上的数字与实际占用对不上。置 `no` 后严格独立。

### 被推翻的假设（均经实测）

| 曾经的假设 | 实际情况 |
|---|---|
| 磁盘缓存是独立的二级缓存，有自己的容量预算 | 同一个 demuxer cache 换存储介质而已 |
| `demuxer-max-bytes` 可作磁盘文件的容量上限 | 该模式下它约束的是内存中的元数据，与文件大小无关 |
| 已写入磁盘的数据在本次播放内始终可 seek | 文件 append-only 增长，但 metadata 被 prune 后该段即不可 seek |
| `demuxer-max-bytes` 是整个 packet cache 的总预算 | 它只约束**前向**；后向另有 `demuxer-max-back-bytes` |
| 前向容量应按码率 × 时长折算，以保证缓存满指定时长 | 两者是并列约束取先触达者；折算属自造抽象，且码率随片源浮动 |
| 后向 64 MB 就只占 64 MB | `donate-buffer` 默认 yes 时可占到前后向之和；须显式置 no |

### 决策

1. **不实现任何应用侧的缓存淘汰算法**。区间的创建 / 合并 / 淘汰、前后向空间调度一律交给 mpv。
   应用侧只做三件事：下发参数、读取 `demuxer-cache-state`、如实显示。
2. **不按码率折算任何参数**。`cache-secs` 与 `demuxer-max-bytes` 各自独立下发。
3. **`demuxer-donate-buffer=no` 固定下发**，使两个方向的预算严格独立。
4. **磁盘缓存只做开关，删除容量档位**。mpv 无任何限制该文件大小的选项，提供容量档位等于向用户
   承诺 mpv 保证不了的行为。`DiskCacheLimiter` 及其单测、`MediampDiskCacheLimitTest` 一并删除。
5. **进度条缓存段完全以 `seekable-ranges` 为准**。某段被 mpv 淘汰即从上报中消失，UI 同步取消显示；
   **不**用磁盘文件物理大小、下载历史或客户端记录的 seek 历史推断。`parseFileCacheBytes` 已删除，
   从源头杜绝该误用。
6. **本阶段仅对接 MediaMP 后端**。自构建 mpv 后端（Android + 桌面经典）完全脱钩，沿用其自身内置
   行为（桌面经典在 `windowsMpvInitialOptions` 显式声明 512/256 MiB；Android 不声明任何 demuxer
   缓存选项、用 mpv 上游默认值），待 MediaMP 提供全平台 mpv 内核后统一接入——避免同一套设置在两个
   后端上表现不一致。随之删除 `PlayerCacheSettingsProvider`（其唯一消费者即 backend-mpv）与
   `androidMpvCacheOptions`。

### 实测验证（2026-08-15）

环境：真实 libmpv（Windows MediaMP runtime）＋本地 range server（必须走 HTTP：mpv 认为本地文件
本就能瞬时 seek，**完全不维护 seekable 缓存**）。样片 600 秒 / 381 MB / 5.08 Mbps，
产品默认档位（前向 2 分钟 + 128 MB / 回退 64 MB / 磁盘关闭）。

**参数确实到达 native**（回读 mpv 属性）：`cache-secs=120`、`demuxer-max-bytes=134217728`、
`demuxer-max-back-bytes=67108864`、`demuxer-donate-buffer=no`、`cache-on-disk=no`。

线性播放稳定态——**时长档位先触达**（120 秒 × 5 Mbps ≈ 77 MiB < 128 MiB 容量上限）：

```
[play+2s]  fw=77.1 MiB  total=79.1 MiB  back=2.0 MiB   ranges=[0..121.97]
[play+12s] fw=77.3 MiB  total=85.6 MiB  back=8.3 MiB   ranges=[0..131.97]
[play+24s] fw=77.4 MiB  total=93.3 MiB  back=15.9 MiB  ranges=[0..143.97]
```

`fw-bytes` 恒定在 77 MiB（＝2 分钟的量）、区间末端始终领先播放位置 120 秒，二者互相印证。

**后向预算独立生效**：`total - fw` 从 2.0 MiB 单调增长到 63.5 MiB 后**停在该值不再增长**，
与 `demuxer-max-back-bytes=64 MiB` 吻合。若 `donate-buffer` 仍为默认 `yes`，此处会继续涨到
前后向之和——这条数据即该选项生效的直接证据。

**反复 seek 后旧缓存由 mpv 正常 prune**（跨 10 个位置来回跳转）：

```
[seek0@60s]  ranges(n=1)=[0..183.97]                          ← 与起始区间连成一段
[seek1@180s] ranges(n=1)=[84..303.97]      total=141 MiB      ← 起点前移，旧数据被裁
[seek3@420s] ranges(n=1)=[324..541.97]     total=141 MiB      ← 同上
[seek5@120s] ranges(n=2)=[120..241.97], [504..599.98]         ← 两个孤岛共存
[seek9@30s]  ranges(n=2)=[30..153.97], [504..599.98]
```

`total-bytes` 在整个 seek 序列中稳定在约 141 MiB（≈ 前向 77 + 后向 63）**不再增长**，区间起点
随播放位置前移、超出预算的旧段被丢弃，段数在 1~2 之间波动而非无限累积——即 mpv 在预算压力下
正常 prune。range server 侧全程仅 5 次 Range 请求，跳回已缓存位置未产生新请求。

> 复现配方：`ffmpeg -f lavfi -i testsrc2=size=1280x720:rate=30 -t 600 -b:v 5M -g 60` 生成样片，
> 配自实现 206 + `Content-Range` 的本地 range server（Python `SimpleHTTPRequestHandler`
> **不支持** Range 请求，seek 会直接坏掉）。详见
> `docs/spikes/memory-cache-pruning-and-seekable-ranges.md`。

### 若将来仍需"磁盘容量上限"

必须作为**独立功能**实现，不与 `cache-on-disk` 共用设置项或概念：由客户端自建稀疏临时文件、
自行限容、自行管理生命周期（HTTP → 客户端缓存文件 → mpv）。只有这样才能保证"写满即停、
此前写入内容始终有效、退出时统一删除"。届时新增独立设置项（如「临时播放缓存上限」）。

## 设置项

「设置 → 播放器」页内分组：

| 分组 | 可见性 | 内容 |
|---|---|---|
| 播放后端 | 仅桌面 | MediaMP / mpv（Android 后端固定，整组不渲染） |
| 播放缓存 | 仅当**当前端的后端消费该设置**时 | 前向时长 / 前向容量 / 回退容量（折叠下拉）+ 磁盘缓存（开关） |

**可见性口径（v2.0）**：两个分组都按「当前端有没有后端消费它」渲染，缺席即整组隐藏——镜像项目
既有的「能力缺席即隐藏」口径。缓存设置当前只由 MediaMP 后端消费，而 MediaMP 仅装配在桌面；
Android/TV 走自构建 mpv 后端、沿用其内置缓存行为，此时渲染该分组等于给用户一组改了不生效的开关。
实现上由装配层传 `cacheRepository = null` 控制（与既有的 `backendRepository` 同一模式），
**UI 层本身完全平台无关**：待 MediaMP 提供全平台 mpv 内核、自构建后端下线后，装配处改传非 null
即全端显示，UI 与状态层零改动。`PlayerSettingsScreenDesktopTest.cacheGroupIsAbsentWhenNoBackendConsumesIt`
守住该口径。

**为什么四项合并在一个子标题下**：四者是同一个 demuxer cache 的不同约束维度（不是四个独立
缓存池），且生效时机完全一致（都在播放器实例创建时写入 mpv）。

**为什么用折叠下拉而非平铺 RadioButton（v1.1）**：前三项档位共 5+5+4＝14 项，平铺会把一组撑成
14 行且当前值需要逐行扫描才能找到。折叠后每项一行、当前值常驻右侧。复用
`YanamixDropdownSelectRow`。磁盘缓存只有开 / 关，用 `YanamixSwitchRow`；少量档位且各项需要
summary 说明的场景（如播放后端）仍用 `YanamixSelectionRow`。

**档位阶梯（v2.0）**：前向时长 30 秒 / 1 / 2 / 4 / 8 分钟；前向容量 64 / 128 / 256 / 512 MB /
1 GB；回退容量 64 / 128 / 256 / 512 MB（均 64 MB 起逐档翻倍）；磁盘缓存**只有开 / 关**
（~~v1.x 的 256 MB / 512 MB / 1 / 2 / 4 GB 容量档位已删除~~，理由见 v2.0 决策 4）。

**产品默认值（v2.0）**：前向预读 2 分钟 / 前向容量 128 MB / 回退容量 64 MB / 磁盘缓存关闭。
`PlayerCacheSettingsRepositoryTest.productDefaultsMatchTheAgreedCacheProfile` 写死该组合。

**存储键随模型一并更新（v2.0）**：新键为 `player.cache.forwardSecs` / `forwardCapacity` /
`backwardCapacity` / `diskEnabled`。旧键（`player.cache.forward` / `backward` / `diskLimit`）
的值域是"前向字节容量 / 磁盘容量档位"，与新语义**不可换算**（前向现在是时长、磁盘现在是开关），
沿用旧键会把旧值误读成新档位。旧键不再被读取，等同首次使用取平台默认——缓存设置无用户数据价值，
不做迁移。`legacyKeysFromTheOldCacheModelAreIgnored` 守住该行为。

**说明文案落在行上，不用分组级小字（v1.1）**：各项「控制什么」拆进各行 `summary`，每行自解释；
「何时生效」是四项共有语义，放在分组级说一次。

**文案不得承诺 mpv 保证不了的行为（v2.0）**：前向容量行必须写明"与预读时长取先触达者"——否则
用户会把时长档位当硬保证；磁盘缓存行写"缓存范围仍由播放器管理"且**不得出现任何容量档位文案**。
`PlayerSettingsScreenDesktopTest.cacheCopyDoesNotPromiseGuaranteesMpvCannotMake` 守住这两处。

**平台差异从「收窄可选范围」改为「保守默认值」（v1.1）**：客观依据不变——Android 应用堆有硬上限，
桌面没有。v2.0 下该差异落在**前向容量**上（移动端 64 MB / 桌面 128 MB）：容量才是内存占用的实际
约束；前向**时长**两端同为 2 分钟，因为时长本身不决定内存占用，占用由容量兜住。可选档位两端一致，
`PlayerCacheSettingsRepositoryTest.everyDeclaredChoiceIsAcceptedOnBothPlatforms` 守住该口径。

**前向 / 后向按 mpv 官方语义**：前向 = 尚未播放的预读（`cache-secs` + `demuxer-max-bytes`）；
后向 = 已播放且仍保留的数据（`demuxer-max-back-bytes`，mpv 文档 "how much **past data** the
demuxer is allowed to preserve"）。

**生效时机**：所有这些值在播放器实例创建时写入 mpv，因此与后端切换同为「**下次进入播放页生效**」。
不做运行时热改：那会让"当前实例用的是哪个值"变得不可预期。页面文案明示该语义。

## Consequences

- 进度条缓存段现在表达的是「拖过去真的不会重新下载」，不再是猜测值
- 支持多段不连续区间，跳着看留下的缓存孤岛可见
- 设置项语义与 mpv 原生模型一一对应：用户看到的数字就是 mpv 收到的参数，无中间折算层
- 应用侧不再有任何缓存淘汰 / 容量判定代码（v1.x 的 `DiskCacheLimiter` 链路整体删除），
  该职责回到 mpv
- 缓存文件在该集关闭时由 mpv 删除，**不跨集、不跨启动**。跨集持久缓存需要自建下载/缓存层
  （mpv 文档明确其缓存文件 "by design" 不可复用），属独立特性，不在本次范围
- 自构建 mpv 后端与本设置系统脱钩，两个后端各自行为稳定、不再互相牵制；代价是 Android 端暂时
  没有可调缓存设置，待 MediaMP 全平台内核接入后统一恢复
- Android JNI 层新增 `getPropertyString`（此前只有 set 通道，读不到任何属性），native 侧按 mpv
  契约以 `mpv_free` 释放返回缓冲区
