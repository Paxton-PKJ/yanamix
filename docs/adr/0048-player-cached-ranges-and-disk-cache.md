# ADR-0048：播放器缓存区间上报与磁盘缓存

- 状态：Accepted
- 日期：2026-08-12
- 关联：ADR-0037（能力缺席即隐藏）、ADR-0047（MediaMP 0.3.0 升级）、`docs/mediamp-mpv/mediamp-integration.md`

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
| `--demuxer-max-bytes` 在 `cache-on-disk=yes` 下只约束**元数据** | mpv 文档：元数据超限只裁元数据、**不裁缓存文件**；缓存文件 append-only，唯一回收时机是媒体关闭 |

## Decision

### 1. 缓存区间改用 `seekable-ranges`，契约支持多段

- `PlayerBufferingState.bufferedPosition: Duration?` → `cachedRanges: List<CachedRange>?`
- `null` = 该指标不可用（UI 不画）；**空列表 = 确实没有可 seek 的缓存**。两者语义不同，不可合并
- 不新增 `supportsCachedRanges` 能力位：三端同为 mpv 且都能读该属性，恒 true 的标志属无依据抽象

### 2. 手写最小解析器，置于 `video-player-api`

- 不引入 kotlinx.serialization：两个后端模块依赖极简（koin + coroutines + jna），为两个字段
  各加一份序列化插件与依赖不成比例
- **只在嵌套深度 1 匹配键名**，规避 `ts-per-stream` 同名字段
- 放 api 模块而非任一后端：两后端都要用且彼此不依赖，让 backend-mediamp 依赖 backend-mpv 会把
  后者的 JNI 原生构建与 libmpv 解包一并拖进来

### 3. 采样借用既有心跳

`demuxer-cache-state` 无法 observe（NODE 属性）。MediaMP 侧复用既有 1s 轮询；裸 mpv 两端借
`cache-speed` 的秒级属性通知作为采样点。均不新增轮询循环。

### 4. 磁盘缓存 + 应用侧容量上限

- 启用 `cache-on-disk` 并**显式**提供 `demuxer-cache-dir`（Android 用应用私有缓存目录）
- 上限由应用侧实现（mpv 无此能力）：监控 `demuxer-cache-state/file-cache-bytes`，触达即
  `cache-on-disk=no`

## 新增限制的完整说明（AGENTS.md 要求）

**限制**：磁盘缓存容量上限，默认 4 GB，可在设置中选择 1/2/4/8 GB 或关闭。

**为什么必须有**：mpv 没有任何限制该文件大小的选项（见上表），缓存文件 append-only、只增不减，
唯一回收时机是媒体关闭。不加这层判定，一集 4K 长片可无声写满用户磁盘。这不是"看起来更稳"的
防御，而是补上底层缺失的必要边界。

**触发条件**：`file-cache-bytes >= 用户设定上限`。

**动作与影响范围**：仅关闭 `cache-on-disk`，停止**新增**落盘。不中断播放、不清空已有缓存、
不改变正常成功路径。已落盘部分仍可 seek（实测确认），内存缓存继续按前后向上限工作，进度条缓存段
照常显示。

**恢复时机**：下次 load 新媒体时重新启用——mpv 关闭媒体即删缓存文件，每集是全新预算。不按
"文件缩小到阈值以下"恢复：append-only 决定了它不会缩小，那样等于永不恢复。

**可观测性**：触发时输出一条 info 日志，含实际用量与上限值。按产品决定不在 UI 打扰用户。

**可配置 / 可测试**：上限是构造参数而非硬编码常量，因此真实容量下的验证无需下载数 GB——
`MediampDiskCacheLimitTest` 注入 512 KiB 阈值即可对真实 libmpv 验证触发与「触发后仍可 seek」。
判定逻辑本身是纯函数 `DiskCacheLimiter`，边界由单测覆盖。

**风险**：上限判定挂在每秒一次的缓冲采样上，因此实际落盘量最多超出上限约「一秒的下载量」。
考虑到上限档位以 GB 计，该误差可忽略；换取的是不新增任何轮询。

## 设置项

「设置 → 播放器」由桌面独占页改为**双端共享页**，页内分组：

| 分组 | 可见性 | 内容 |
|---|---|---|
| 播放后端 | 仅桌面 | MediaMP / mpv（Android 后端固定，整组不渲染） |
| 内存缓冲 | 双端 | 前向 / 后向档位，**默认值与档位按平台不同** |
| 磁盘缓存 | 双端 | 1/2/4/8 GB / 关闭，默认 4 GB |

**前向 / 后向按 mpv 官方语义**：前向 = 尚未播放的预读（`demuxer-max-bytes`）；后向 = 已播放且
仍保留在内存中的数据（`demuxer-max-back-bytes`，mpv 文档 "how much **past data** the demuxer is
allowed to preserve"）。

**平台差异有客观依据**：Android 应用堆有硬上限，桌面没有——同一个 512 MiB 在桌面无感，在移动端
可能直接 OOM。故桌面默认 512/256 MiB（沿用既有值），移动端默认 128/64 MiB（沿用 MediaMP 上游的
移动端口径），档位范围同步收窄。

**生效时机**：所有这些值在播放器实例创建时写入 mpv，因此与后端切换同为「**下次进入播放页生效**」。
不做运行时热改：那会让"当前实例用的是哪个值"变得不可预期。页面文案明示该语义。

## Consequences

- 进度条缓存段现在表达的是「拖过去真的不会重新下载」，不再是猜测值
- 支持多段不连续区间，跳着看留下的缓存孤岛可见
- 同一集内看过的内容反复拖动不重新下载，范围从内存容量（约 1.7 分钟）放大到磁盘上限（默认 4 GB）
- 缓存文件在该集关闭时由 mpv 删除，**不跨集、不跨启动**。跨集持久缓存需要自建下载/缓存层
  （mpv 文档明确其缓存文件 "by design" 不可复用），属独立特性，不在本次范围
- Android JNI 层新增 `getPropertyString`（此前只有 set 通道，读不到任何属性），native 侧按 mpv
  契约以 `mpv_free` 释放返回缓冲区
