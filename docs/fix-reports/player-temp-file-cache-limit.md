# Fix Report：临时文件缓存上限与最低剩余磁盘空间保护

- 日期：2026-08-15
- 关联：ADR-0048 v2.2、`docs/spikes/memory-cache-pruning-and-seekable-ranges.md`
- 范围：Windows MediaMP 后端的磁盘缓存模式（自构建 mpv 后端与本设置脱钩，不受影响）

## 背景

ADR-0048 v2.0/v2.1 把磁盘缓存模式做成"体量完全由 mpv 管"。但 mpv 的 `cache-on-disk` 临时文件
**只增不减**，唯一回收时机是媒体关闭，且 mpv **没有任何**限制该文件大小的选项（已穷举其全部
cache 相关选项）。

实测量化该风险：600 秒 / 5.08 Mbps 样片播完即写出 **363.6 MiB**。按此速率一部 4K 长片可无声
写满用户磁盘——"完全交给 mpv"在这一点上不是克制，而是缺了一层必要边界。

## 本次新增的限制（AGENTS.md「新增长度/超时/上限」要求的完整记录）

### 背景与依据

**客观依据是底层能力缺失**：mpv 缺少限容选项，文件只增不减。不是"看起来更稳"的防御。

剩余空间保护有**独立**依据：用户设的上限只约束**本应用**写多少，而磁盘可能被其他程序占满。
没有它，用户设 8 GB 上限却在只剩 200 MB 的盘上播放就会把系统写死。

### 触发条件（满足任一）

```
file-cache-bytes >= 用户设定的临时文件缓存上限
OR
缓存目录所在文件系统 usableSpace <= 5 GiB
```

判定挂在**既有**的 1 秒缓冲采样上，不新增轮询循环。

### 动作与影响范围

仅把 `cache-on-disk` 置 `no`，停止**新增**落盘。

**不做的事**：不删除、不 truncate、不移动 mpv 正在使用的缓存文件；不清空已有缓存；不中断播放；
不改变正常成功路径；不实现任何应用侧缓存**淘汰**算法。

### 恢复时机

本次会话内**不再自动重新开启**。文件只增不减，按"降到阈值以下就恢复"会立刻反复横跳；剩余空间
也可能只是短暂回升。下次 load 新媒体时重置（mpv 关闭媒体即删除缓存文件，每次播放全新预算）。

### 可观测性

触发时一条 info 日志，含实际用量、上限、剩余空间、保护线四个值：

```
[Yanamix mediamp][info] stopped writing new data to the temporary cache file
(file=77457014 B, limit=67108864 B, usable disk space=23721287680 B, floor=5368709120 B).
Playback continues, already-cached content stays seekable, further caching goes to memory.
```

### 可配置 / 可测试

上限是**构造参数**而非硬编码常量，因此真实容量下的验证无需下载数 GB——测试注入 64 MiB 即可对
真实 libmpv 验证完整触发路径。5 GiB 保护线是内部常量（用户无从判断该给多少，且写满系统盘的后果
由整机承担），但它在 `DiskCacheCutoff.MIN_FREE_SPACE_BYTES` 公开可读、单测写死其取值。

### 风险

- 判定按秒采样，实际落盘量最多超出上限约「一秒的下载量」。实测超出 **10.3 MiB**（77.4 vs 64 MiB）。
  上限档位以 GB 计，该误差可忽略；换取的是不新增任何轮询。
- 达到上限后该次播放的后续缓存转入内存，内存占用回到内存模式水平（此时 `demuxer-max-bytes` /
  `demuxer-max-back-bytes` 为磁盘模式的内部 metadata 预算 128/64 MiB，仍有上界）。

## 与已废弃的 v1.x `DiskCacheLimiter` 的区别

两者都读 `file-cache-bytes`，但用途不同：

| | v1.x（已废弃） | 本次 |
|---|---|---|
| 用它限制磁盘占用 | 是 | 是 |
| 用它判断**有效缓存范围** | **是 ← 错误所在** | **否** |
| 对用户的承诺 | "写满即停、上限内内容始终有效" | 仅"到量停止写入；已缓存内容仍可用" |

v1.x 的错误不在于监控这个字段，而在于把它当作 seekability 的度量并据此承诺 mpv 保证不了的行为。
本次只用它做资源限制；有效缓存范围仍**只看 `seekable-ranges`**——被 prune 的段照常从进度条消失。
`DemuxerCacheStateParser.parseFileCacheBytes` 的 KDoc 写死这条用途边界。

## 测试方式与结果

### 1. 前置验证（在实现之前单独做）

真实 libmpv + 本地 range server（必须走 HTTP：mpv 不为本地文件维护 seekable 缓存）。
样片 600s / 381 MB / 5.08 Mbps，在 pos=12s、`file-cache-bytes=84.2 MiB` 时**手动**翻转
`cache-on-disk=yes → no`，逐秒采样 20 秒并前后 seek：

| 验证项 | 结果 |
|---|---|
| 1. 播放不中断 | `pause=no` 全程未变，位置 12s→32s 连续推进，终态 `state=Playing` |
| 2. `file-cache-bytes` 停止增长 | 翻转后**冻结在 80.3 MiB**，此后逐次采样完全不变 |
| 3. 已有磁盘缓存仍可用 | 回跳 10s 正常播放；**range server 零新请求**（全程 4 次请求无一对应该回跳） |
| 4. 后续缓存转为内存 | `fw-bytes` 2.4 → 14.9 MiB，`total-bytes` → 15.6 MiB（磁盘模式下原为 metadata-only 的 2.4 MiB） |
| 5. `seekable-ranges` 正常 | 翻转后继续单调增长 `[0..133.97]`→`[0..151.97]`；前跳 500s 后正常出现第二段 `[500..599.98]` |

### 2. 端到端（走生产判定路径）

`MediampDiskCacheCutoffTest`（注入 64 MiB 上限，需 `YANAMIX_CACHE_PROBE_URL`，未设置即跳过）：
断言触发后 `cache-on-disk=no`、状态仍 Playing 且位置继续推进、`file-cache-bytes` 增量 < 8 MiB、
内存 `total-bytes` 反而增长、`seekable-ranges` 非空且回跳不卡、会话内不再自动重开。
**结果：通过**（实测在 `file=77.4 MiB` 触发）。

### 3. 纯函数边界

`DiskCacheCutoffTest`（7 例，全通过）覆盖：低于上限不触发、达到上限即触发（取等号）、剩余空间
触线独立触发、已触发后恒不再触发、内存模式整条短路、**取不到读数时不得触发**（`file-cache-bytes`
或 `usableSpace` 为 null 都不构成触发依据，但不阻断另一条件）、保护线取值。

### 4. 回归

`PlayerCacheSettingsRepositoryTest`（11 例）、`PlayerSettingsScreenDesktopTest`（7 例）、
`MediampDemuxerCacheOverrideTest`（3 例，双模式真实 libmpv 参数回读）、
`DemuxerCacheStateParserTest`（6 例）全部通过；桌面 + Android 双端编译通过。

已知的两个**既有**失败与本次无关（已在干净 HEAD 复现确认）：`SettingsScreenDesktopTest`
（陈旧的入口数量断言）、`CachingMediaRepositoryTest`（既有 flaky）。

### 5. 真机验收（2026-08-15，用户实测）

真实 Emby 流 + 用户设定的 GB 级上限，确认：**临时文件缓存上限正常生效**（达到上限即停止继续
写入临时文件），**到量后自动切换到内存缓存也正常生效**（后续缓存转入内存，播放不中断）。

这条覆盖了此前只有"注入 64 MiB 小上限"合成验证的两个环节：真实 GB 量级上限下的触发，
以及真实片源长时间播放期间临时文件从 0 增长到上限的完整过程。

## 未覆盖 / 后续

- **剩余空间保护（≤ 5 GiB）未做真机触发验证**：需要特意构造一块剩余空间 < 5 GiB 的真实卷。
  判定逻辑由 `DiskCacheCutoffTest` 覆盖，「到量停止写入 + 转内存」路径已由上述真机验收确认，
  但"真实低空间盘上确实按**剩余空间**这一条件触发"仍是推断。已记入 `docs/stage-follow-ups.md`。
