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
| 2026-08-15 | v2.1 | 磁盘缓存开关改为**「缓存存储」介质选择**（内存 / 临时文件）；磁盘模式下两个容量档位**整组隐藏**，`demuxer-max-bytes` / `demuxer-max-back-bytes` 改用内部 metadata 预算常量而非用户档位；`demuxer-cache-dir` 更正为「项目选择」而非 mpv 必填项 | v2.0 的容量档位在 `cache-on-disk=yes` 下会悄然从"媒体数据容量"变成"packet metadata 容量"，同一个「128 MB」两种含义。详见「v2.1：磁盘模式下的容量语义收敛」 |
| 2026-08-15 | v2.2 | 磁盘模式**新增「临时文件缓存上限」**（1/2/4/8 GB，默认桌面 4 GB / 移动 2 GB）+ 内部「最低剩余磁盘空间 5 GiB」保护：运行期读 `file-cache-bytes`，触达任一条件即 `cache-on-disk=no` 且本次会话不再自动重开 | mpv 的临时缓存文件只增不减且无任何限容选项，实测 10 分钟 /5 Mbps 样片即写出 363.6 MiB，长片可写满用户磁盘。详见「v2.2：临时文件缓存上限与剩余空间保护」 |
| 2026-08-15 | v2.3 | **设置页行序与措辞调整**：「缓冲存储」提到首位（它决定后续行的可见性），UI 用词统一为"缓冲"（播放缓冲 / 缓冲存储 / 前向缓冲时长 / 前向缓冲容量上限 / 回退缓冲容量），「临时文件」对用户称「本地存储」 | 产品要求。**纯展示层调整**：mpv 参数映射、语义与数据层/api 层类型名均不变 |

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
| ~~`cache-on-disk` 不配 `demuxer-cache-dir` 会失败并**静默**退回内存缓存~~ | 当时日志 `[lavf] Failed to create file cache.`；显式给目录后文件正常落盘。**v2.1 更正**：mpv 文档把 `demuxer-cache-dir` 标注为 Optional，留空时它自行选择系统临时目录，故该现象另有原因（很可能是当时环境的临时目录不可写），不能外推成"启用磁盘缓存的强制条件"。项目仍显式指定，但那是项目选择 |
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

### 参数映射（v2.0 建立，设置项名称按 v2.3 更新）

| 设置项（UI） | mpv 参数 | 语义 |
|---|---|---|
| 前向缓冲时长 | `cache-secs` | 当前播放位置之后最多预读多久 |
| 前向缓冲容量上限 | `demuxer-max-bytes` | 前向预读最多占用多少 packet cache |
| 回退缓冲容量 | `demuxer-max-back-bytes` | 已播放/历史数据的保留容量 |
| 缓冲存储＝本地存储 | `cache-on-disk`（+ 可选的 `demuxer-cache-dir`，项目选择） | 是否使用 mpv 原生 disk-backed cache |
| 本地存储缓冲上限 | —（mpv 无对应选项，见 v2.2 运行期判定） | 本次播放允许缓冲文件增长到多大 |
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
| 已写入磁盘的数据在本次播放内始终可 seek | 文件 append-only 增长，但 metadata 被 prune 后该段即不可 seek（v2.2 补充直接证据：文件涨到 32.5 MiB 时 ranges 起点已前移到 26 秒） |
| `demuxer-max-bytes` 是整个 packet cache 的总预算 | 它只约束**前向**；后向另有 `demuxer-max-back-bytes` |
| 前向容量应按码率 × 时长折算，以保证缓存满指定时长 | 两者是并列约束取先触达者；折算属自造抽象，且码率随片源浮动 |
| 后向 64 MB 就只占 64 MB | `donate-buffer` 默认 yes 时可占到前后向之和；须显式置 no |

### 决策

1. **不实现任何应用侧的缓存淘汰算法**。区间的创建 / 合并 / 淘汰、前后向空间调度一律交给 mpv。
   应用侧只做三件事：下发参数、读取 `demuxer-cache-state`、如实显示。
2. **不按码率折算任何参数**。`cache-secs` 与 `demuxer-max-bytes` 各自独立下发。
3. **`demuxer-donate-buffer=no` 固定下发**，使两个方向的预算严格独立。
4. **磁盘缓存只做开关，删除容量档位**。mpv 无任何限制该文件大小的选项，提供"容量上限内内容
   始终有效"式的档位等于向用户承诺 mpv 保证不了的行为。`DiskCacheLimiter` 及其单测、
   `MediampDiskCacheLimitTest` 一并删除。
   **v2.2 部分修订**：磁盘模式改为「介质选择 + 临时文件缓存上限」。新上限只承诺"到量停止写入、
   已缓存内容仍可用"（已实测），不承诺"上限内始终有效"，故与被废弃的 v1.x 档位语义不同。
5. **进度条缓存段完全以 `seekable-ranges` 为准**。某段被 mpv 淘汰即从上报中消失，UI 同步取消显示；
   **不**用磁盘文件物理大小、下载历史或客户端记录的 seek 历史推断。~~`parseFileCacheBytes` 已删除，
   从源头杜绝该误用。~~ **v2.2 修订**：该解析恢复，但**仅用于限制磁盘占用**，其 KDoc 写死这条
   用途边界；进度条与缓存有效性判断仍只看 `seekable-ranges`，本条决策本身不变。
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

### ~~若将来仍需"磁盘容量上限"~~（v2.0 判断，已由 v2.2 部分修正）

~~必须作为**独立功能**实现，不与 `cache-on-disk` 共用设置项或概念：由客户端自建稀疏临时文件、
自行限容、自行管理生命周期（HTTP → 客户端缓存文件 → mpv）。~~

**v2.2 修正**：上述判断混淆了两件不同的事。**限制文件增长**不需要自建缓存层——运行期监控
`file-cache-bytes` 并在触达时停止落盘即可，且已实测确认满足"播放不中断、已缓存内容仍可用"
（见「v2.2」）。v2.0 之所以否定这条路，是因为当时把该方案同时用于**判断有效缓存范围**，
那才是错的。两个用途分开后，限制文件增长是成立的（v2.2 已实现）。

仍然成立的部分：若产品需要"**写满即停、此前写入内容在整个会话内始终可 seek**"这种更强的语义，
必须自建稀疏文件缓存层——mpv 的 metadata 仍会按预算 prune，磁盘上有字节 ≠ 该位置可 seek。

## v2.1：磁盘模式下的容量语义收敛

### 问题

v2.0 把磁盘缓存做成开关后，四个设置项在两种模式下**共用同一组数字**：

```
前向预读时长      2 分钟
前向缓存容量上限  128 MB      ← 开启磁盘缓存后含义改变
回退缓存容量       64 MB      ← 同上
磁盘缓存           开启
```

用户会自然理解成「前向媒体数据最多 128 MB、后向最多 64 MB」。但 `cache-on-disk=yes` 时
packet payload 写入临时文件，`demuxer-max-bytes` / `demuxer-max-back-bytes` 转而主要约束**内存中
的 packet metadata**（mpv 文档："packet data is written to a temporary file rather than stored in
memory ... metadata remains in memory"），与磁盘上的媒体数据体积无关。同一个「128 MB」在两种模式
下是两件事，这正是 v2.0 遗留的语义偏差。

实测量级差异（同一片源、同样 2 分钟预读）：内存模式 `fw-bytes`＝**77.1 MiB**（媒体数据），
磁盘模式 `fw-bytes`＝**2.4 MiB**（仅 metadata），相差约 32 倍。

### 决策

1. **磁盘缓存开关改为「缓存存储」介质选择**：内存 / 临时文件。
2. **磁盘模式下两个容量档位整组隐藏**（不是禁用、不是改名保留）。理由：它们在该模式下不表示
   用户关心的任何东西——媒体数据占多少由 mpv 管、metadata 占多少用户无从判断该给多少。改名成
   「缓存元数据内存上限」放进高级设置也不做：那是把一个用户无法合理决策的旋钮换个名字继续摆着。
3. **磁盘模式的 metadata 预算用内部常量**（前向 128 MiB / 后向 64 MiB，见
   `DesktopMediampPlatform.DISK_MODE_*_METADATA_BYTES`）。沿用内存模式的同一数量级，因为该值
   已被实测验证不影响正常播放；**不做动态计算**——metadata 体量与码率、packet 密度相关，按当前
   证据无法可靠估算，拍一个公式属无依据的自造抽象。
4. **语义收敛做在类型上而非注释上**：`PlayerCacheStorage` 是 sealed interface，容量字段只存在于
   `Memory` 分支，`TempFile` 分支根本没有这两个字段。调用方在磁盘模式下**传不进**用户档位，
   不依赖谁记得这条规则。
5. **数据层仍保留两个容量档位**（不做成 sealed）：用户在两种模式间来回切换时，内存模式下选过的
   档位必须记住。数据层是"用户选过什么"的存档，语义收敛发生在下发给后端的转换点。

### `demuxer-cache-dir` 的定位更正

v1.x–v2.0 的注释写「必须显式提供，否则 mpv 静默退回内存缓存」。**这个说法不准确**：mpv 文档把该
选项标注为 Optional（留空时它自行选择系统临时目录）。当初的实测现象另有原因，不能外推成"启用磁盘
缓存的强制条件"。**保留显式指定**——统一临时文件位置便于排查与清理，但注释与文档改为「这是项目
选择」。参数下发逻辑随之改为 `diskCacheDir?.let { ... }`：为 null 时不写该属性，而不是不开磁盘缓存。

### 实测验证（2026-08-15）

环境同 v2.0（真实 libmpv + 本地 range server，600s / 381 MB / 5.08 Mbps）。

**磁盘模式参数回读**：`cache-secs=120`、`demuxer-max-bytes=134217728`、
`demuxer-max-back-bytes=67108864`（内部常量）、`demuxer-donate-buffer=no`、`cache-on-disk=yes`、
`demuxer-cache-dir=<项目指定目录>`、`demuxer-cache-unlink-files=immediate`。

**`file-cache-bytes` 确实增长，且内存占用大幅下降**：

```
[play+2s]  fw=2.4 MiB  total=2.4 MiB  file=74.3 MiB   ranges=[0..121.97]
[play+20s] fw=2.4 MiB  total=2.8 MiB  file=85.2 MiB   ranges=[0..139.97]
[seek3@420s] fw=2.4 MiB total=10.8 MiB file=328.7 MiB ranges=[0..541.97]
[seek9@30s]  fw=11.3 MiB total=12.0 MiB file=363.6 MiB ranges=[0..599.98]
```

对照内存模式同一时刻的 `fw=77.1 MiB / total=79.1 MiB`：磁盘模式下内存里只剩 metadata
（2.4 MiB），媒体数据 74→364 MiB 全在临时文件里。整片 metadata 终值仅约 **12 MiB**——这解释了
为什么 128/64 MiB 的内部预算对本片源绰绰有余（全程未触顶，ranges 覆盖到全片）。

**被 prune 的 range 不再显示为有效缓存**（把 metadata 预算压到 512 KiB / 64 KiB 强制触发）：

```
[prune+2s]  file=16.8 MiB  ranges=[ 0.00..25.97]
[prune+14s] file=24.1 MiB  ranges=[12.00..37.97]
[prune+28s] file=32.5 MiB  ranges=[26.00..51.97]
```

`file-cache-bytes` 从 16.8 单调涨到 32.5 MiB（0–52 秒的媒体数据**全都还在磁盘文件里**），
但 ranges 起点同步从 0 前移到 26 秒。**磁盘上有字节 ≠ 该位置可 seek**——这条 v2.0 的论断至此有了
直接证据，也再次确认「监控 `file-cache-bytes` 做限容」的旧方案不可能正确。进度条只画
`seekable-ranges`，故被 prune 的段会同步从 UI 消失，不会谎称仍可秒开。


## v2.2：临时文件缓存上限与剩余空间保护

### 问题

v2.0/v2.1 把磁盘模式做成"体量完全由 mpv 管"，但 mpv 的临时缓存文件**只增不减**、且**没有任何**
限制其大小的选项。实测：10 分钟 / 5 Mbps 样片播完即写出 **363.6 MiB**；按此速率一部 4K 长片
可无声写满用户磁盘。"完全交给 mpv"在这一点上不是克制，而是缺了一层必要边界。

### 新增限制的完整说明（AGENTS.md 要求）

**限制**：临时文件缓存上限，可选 1 / 2 / 4 / 8 GB（桌面默认 4 GB，移动端默认 2 GB）；
另有内部「最低剩余磁盘空间 5 GiB」保护，不暴露给用户。

**为什么必须有**：mpv 缺少该能力（已穷举其全部 cache 选项），文件只增不减、唯一回收时机是媒体
关闭。**客观依据是底层缺失**，不是"看起来更稳"。剩余空间保护另有独立依据：用户设的上限只约束
**本应用**写多少，而磁盘可能被其他程序占满——没有它，用户设 8 GB 上限却在只剩 200 MB 的盘上
播放就会把系统写死。

**触发条件**（满足任一）：
- `file-cache-bytes >= 用户设定上限`
- 缓存目录所在文件系统 `usableSpace <= 5 GiB`

**动作**：仅把 `cache-on-disk` 置 `no`，停止**新增**落盘。
**不做的事**：不删除、不 truncate、不移动 mpv 正在使用的缓存文件；不清空已有缓存；不中断播放；
不改变正常成功路径；不实现任何应用侧缓存**淘汰**算法。

**恢复时机**：本次会话内**不再自动重新开启**。文件只增不减，按"降到阈值以下就恢复"会立刻反复
横跳；剩余空间也可能只是短暂回升。下次 load 新媒体时重置——mpv 关闭媒体即删除缓存文件，
每次播放是全新预算。

**可观测性**：触发时输出一条 info 日志，含实际用量、上限、剩余空间与保护线四个值。按产品决定
不在 UI 打扰用户。实测日志：
```
stopped writing new data to the temporary cache file (file=77457014 B, limit=67108864 B,
usable disk space=23721287680 B, floor=5368709120 B). Playback continues,
already-cached content stays seekable, further caching goes to memory.
```

**可配置 / 可测试**：上限是构造参数而非硬编码常量，因此真实容量下的验证无需下载数 GB——
`MediampDiskCacheCutoffTest` 注入 64 MiB 即可对真实 libmpv 验证完整触发路径。判定逻辑本身是纯
函数 [`DiskCacheCutoff`]，边界（含"取不到读数时不得触发"）由 `DiskCacheCutoffTest` 覆盖。

**风险**：判定挂在每秒一次的缓冲采样上，故实际落盘量最多超出上限约「一秒的下载量」（实测超出
10.3 MiB）。上限档位以 GB 计，该误差可忽略；换取的是不新增任何轮询。

### 与已废弃的 v1.x `DiskCacheLimiter` 的区别（关键）

两者都读 `file-cache-bytes`，但**用途不同**：

| | v1.x（已废弃） | v2.2（本次） |
|---|---|---|
| 用它限制磁盘占用 | 是 | 是 |
| 用它判断**有效缓存范围** | **是 ← 错误所在** | **否** |
| 对用户的承诺 | "写满即停、此前内容始终有效" | 仅"停止继续写入；已缓存内容仍可用" |

v1.x 的错误不在于监控这个字段，而在于把它当作 seekability 的度量、并据此承诺 mpv 保证不了的
行为。v2.2 只用它做资源限制，有效缓存范围仍**只看 `seekable-ranges`**——被 prune 的段照常从
进度条消失。`DemuxerCacheStateParser.parseFileCacheBytes` 的 KDoc 明确写死这条用途边界。

### 实测验证（2026-08-15，真实 libmpv）

**前置验证**：运行时 `cache-on-disk=yes → no` 的五条前提（在实现上限逻辑**之前**单独验证）。
样片 600s / 381 MB / 5.08 Mbps，在 pos=12s、`file-cache-bytes=84.2 MiB` 时手动翻转：

| 验证项 | 结果 |
|---|---|
| 1. 播放不中断 | `pause=no` 全程未变，位置从 12s 连续走到 32s，终态 `state=Playing` |
| 2. `file-cache-bytes` 停止增长 | 翻转后**冻结在 80.3 MiB**，此后 20 秒逐次采样完全不变 |
| 3. 已有磁盘缓存仍可用 | 回跳到 10s 后正常播放；**range server 全程零新请求**（4 次请求中无一对应该回跳） |
| 4. 后续缓存转为内存 | `fw-bytes` 从 2.4 MiB 持续涨到 14.9 MiB、`total-bytes` 涨到 15.6 MiB（磁盘模式下原为 metadata-only 的 2.4 MiB） |
| 5. `seekable-ranges` 正常 | 翻转后继续单调增长（`[0..133.97]`→`[0..151.97]`）；前跳到 500s 后正常出现第二段 `[500..599.98]` |

**端到端验证**（走生产判定路径，注入 64 MiB 上限）：`MediampDiskCacheCutoffTest` 断言触发后
`cache-on-disk=no`、播放状态仍 Playing 且位置继续前进、`file-cache-bytes` 增量 < 8 MiB、
内存 `total-bytes` 反而增长、`seekable-ranges` 非空且回跳不卡、会话内不再自动重开。实测在
`file=77.4 MiB` 时触发（超出上限 10.3 MiB＝约一秒下载量，与上述"风险"一致）。

**真机验收通过**（2026-08-15，用户实测）：真实 Emby 流 + GB 级上限下，**临时文件缓存上限正常
生效**、**到量后自动切换到内存缓存正常生效**、播放不中断。这覆盖了合成验证之外的两点：真实
GB 量级上限下的触发，以及真实片源长时间播放期间临时文件从 0 增长到上限的完整过程。
仍未实测的只有「按**剩余空间** ≤ 5 GiB 条件触发」（需构造低空间卷），见 `docs/stage-follow-ups.md`。



「设置 → 播放器」页内分组：

| 分组 | 可见性 | 内容 |
|---|---|---|
| 播放后端 | 仅桌面 | MediaMP / mpv（Android 后端固定，整组不渲染） |
| 播放缓冲 | 仅当**当前端的后端消费该设置**时 | 缓冲存储 + 前向缓冲时长；存储＝内存时再显示两个容量上限，＝本地存储时显示文件上限 |

页面结构（v2.3 措辞与行序）：

```
播放缓冲
切换后于下次进入播放页时生效，不影响正在进行的播放。

  缓冲存储          内存
  前向缓冲时长      2 min
    前向缓冲容量上限  128 MB      ← 仅「内存」时显示
    回退缓冲容量       64 MB      ← 仅「内存」时显示
```

切到「本地存储」后，两个内存容量行整体消失，改为显示本地存储上限：

```
  缓冲存储          本地存储
    媒体数据写入本地临时文件以降低内存占用；达到设置上限或磁盘空间不足后，将停止继续写入。退出播放即删除。
  前向缓冲时长      2 min
  本地存储缓冲上限   4 GB
    本次播放允许本地缓冲文件增长到的最大体量。达到后停止继续写入，已缓冲内容仍可用。
```

**行序：存储方式在最前**（v2.3）——它决定后面哪些行出现（内存→两个容量上限；本地存储→文件上限），
先选介质再调该介质下的量，读者不必先看到一堆可能消失的行。
`PlayerSettingsScreenDesktopTest.storageRowComesBeforeTheDurationRow` 按纵向落位守住该顺序。

**UI 措辞统一为"缓冲"（v2.3）**：子标题「播放缓冲」，各行「缓冲存储 / 前向缓冲时长 /
前向缓冲容量上限 / 回退缓冲容量 / 本地存储缓冲上限」。这是展示用词的调整，**不改变任何 mpv
参数映射与语义**——底层仍是同一个 demuxer cache。数据层与 api 层的类型名
（`PlayerCacheConfig` / `PlayerCacheStorage.TempFile` 等）保持不变：它们描述技术事实
（mpv 的 cache、一个播放结束即删除的临时文件），且改名会牵动持久化键值。

**可见性口径（v2.0）**：两个分组都按「当前端有没有后端消费它」渲染，缺席即整组隐藏——镜像项目
既有的「能力缺席即隐藏」口径。缓存设置当前只由 MediaMP 后端消费，而 MediaMP 仅装配在桌面；
Android/TV 走自构建 mpv 后端、沿用其内置缓存行为，此时渲染该分组等于给用户一组改了不生效的开关。
实现上由装配层传 `cacheRepository = null` 控制（与既有的 `backendRepository` 同一模式），
**UI 层本身完全平台无关**：待 MediaMP 提供全平台 mpv 内核、自构建后端下线后，装配处改传非 null
即全端显示，UI 与状态层零改动。`PlayerSettingsScreenDesktopTest.cacheGroupIsAbsentWhenNoBackendConsumesIt`
守住该口径。

**容量两行只在内存模式渲染，本地存储上限只在该模式渲染（v2.1 / v2.2）**：前者理由见
「v2.1：磁盘模式下的容量语义收敛」——那两个数字在磁盘模式下不再表示媒体数据容量；后者只约束
临时文件体量，内存模式下展示它属无意义的旋钮。两个方向由
`PlayerSettingsScreenDesktopTest.tempFileStorageHidesTheMemoryCapacityRowsAndShowsTheFileLimit`
与 `memoryStorageNeverMentionsTheTempFileLimit` 守住。

**为什么各项合并在一个子标题下**：它们是同一个 demuxer cache 的不同约束维度（不是多个独立
缓存池），且生效时机完全一致（都在播放器实例创建时写入 mpv）。

**为什么用折叠下拉而非平铺 RadioButton（v1.1）**：档位共 5+5+4+2＝16 项，平铺会把一组撑成
16 行且当前值需要逐行扫描才能找到。折叠后每项一行、当前值常驻右侧。复用
`YanamixDropdownSelectRow`——**缓存存储也用它而非开关行**（v2.1）：两个选项各自需要一段
说明当前语义的 summary，开关行只能挂一段固定文案。少量档位且各项需要 summary 说明的场景
（如播放后端）仍用 `YanamixSelectionRow`。

**档位阶梯（v2.0 / v2.1 / v2.2）**：前向时长 30 秒 / 1 / 2 / 4 / 8 分钟；前向容量 64 / 128 /
256 / 512 MB / 1 GB；回退容量 64 / 128 / 256 / 512 MB（均 64 MB 起逐档翻倍）；缓存存储＝内存 /
临时文件；临时文件上限 1 / 2 / 4 / 8 GB（v2.2 新增）
（~~v1.x 的磁盘容量档位~~已于 v2.0 删除，~~v2.0 的开 / 关开关~~已于 v2.1 改为介质选择）。

**注意 v1.x 的磁盘档位与 v2.2 的临时文件上限不是同一件事**：前者宣称"容量上限内的内容始终
有效"（做不到），后者只承诺"到量停止写入、已缓存内容仍可用"（已实测）。语义不同，故不是回归。

**产品默认值（v2.2）**：前向预读 2 分钟 / 前向容量 128 MB / 回退容量 64 MB / 缓存存储＝内存 /
临时文件上限 4 GB（移动端 2 GB，其存储通常更紧张）。
`PlayerCacheSettingsRepositoryTest.productDefaultsMatchTheAgreedCacheProfile` 写死该组合。

**存储键（v2.2）**：`player.cache.forwardSecs` / `forwardCapacity` / `backwardCapacity` /
`storage` / `tempFileLimit`。v1.x 的 `player.cache.forward` / `backward` / `diskLimit` 与 v2.0 的
`player.cache.diskEnabled` 均**不再读取**：前者值域与新语义不可换算，后者是布尔而现在是介质枚举。
未知 / 缺失一律回退平台默认——缓存设置无用户数据价值，不做迁移。
`legacyKeysFromTheOldCacheModelAreIgnored` 守住该行为。

**各模式档位跨模式保留（v2.1 / v2.2）**：切到另一模式再切回来，用户此前选过的档位必须还在，
不能被清成默认值。故数据层平铺保存全部档位（不做成 sealed），语义收敛发生在下发给后端的
转换点。`capacityChoicesSurviveARoundTripThroughDiskStorage` 守住该行为。

**说明文案落在行上，不用分组级小字（v1.1）**：各项「控制什么」拆进各行 `summary`，每行自解释；
「何时生效」是各项共有语义，放在分组级说一次。

**文案不得承诺 mpv 保证不了的行为（v2.0 / v2.1）**：前向容量行必须写明"与预读时长取先触达者"
——否则用户会把时长档位当硬保证；磁盘模式的存储行写"实际磁盘占用和可跳转范围由播放器管理"，
且页面**不得出现任何磁盘容量上限文案**。`cacheCopyDoesNotPromiseGuaranteesMpvCannotMake`
与 `tempFileStorageNeverPromisesADiskCapacityLimit` 守住这两处。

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
- **同一个数字不再在两种存储模式下表示两件事**（v2.1）：容量档位只在内存模式出现，磁盘模式下
  由后端使用内部 metadata 预算；该约束落在类型上（`PlayerCacheStorage` 的 sealed 分支），
  不靠注释提醒
- 代价：磁盘模式下用户无法调节 metadata 预算。这是有意的——那个值用户无从合理决策
  （metadata 体量与码率、packet 密度相关，实测整片仅约 12 MiB），暴露出来只会制造误解
- 应用侧不再有任何缓存**淘汰**代码（v1.x 的 `DiskCacheLimiter` 链路整体删除），该职责回到 mpv。
  v2.2 新增的是**资源限制**（临时文件到量即停止写入）而非淘汰：不删除、不 truncate、不移动
  任何已写入数据，区间的创建 / 合并 / 淘汰仍全部由 mpv 负责
- 临时文件不再可能无声写满用户磁盘（v2.2）：上限 + 5 GiB 剩余空间保护双重触发。代价是达到上限后
  该次播放的后续缓存转入内存（mpv 原生行为），内存占用回到内存模式的水平
- 缓存文件在该集关闭时由 mpv 删除，**不跨集、不跨启动**。跨集持久缓存需要自建下载/缓存层
  （mpv 文档明确其缓存文件 "by design" 不可复用），属独立特性，不在本次范围
- 自构建 mpv 后端与本设置系统脱钩，两个后端各自行为稳定、不再互相牵制；代价是 Android 端暂时
  没有可调缓存设置，待 MediaMP 全平台内核接入后统一恢复
- Android JNI 层新增 `getPropertyString`（此前只有 set 通道，读不到任何属性），native 侧按 mpv
  契约以 `mpv_free` 释放返回缓冲区
