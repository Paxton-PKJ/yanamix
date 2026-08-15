# Spike：内存/磁盘缓存的孤岛共存与淘汰口径

- 日期：2026-08-12
- 触发：确认「内存缓冲是否滑动窗口；跳跃缓存后淘汰哪一段」
- 环境：真实 libmpv（Windows MediaMP runtime）
- 复现：`MediampCacheIslandsSpike`（探索脚手架，不入库；配方见文末）

## 结论

**用户提出的模型成立**：缓存以「多个孤岛」形式共存，不是单一滑动窗口。

跳跃访问 6 处（间隔 60 秒），每处播放 1.5 秒，`seekable-ranges` 逐个累积到 6 段并全部保留：

```
island @0s    n=1  [0.0..30.0]
island @60s   n=2  [60.0..78.3, 0.0..30.0]
island @120s  n=3  [120.0..140.0, 60.0..78.3, 0.0..30.0]
island @180s  n=4  [180.0..210.0, 120.0..140.0, 60.0..78.3, 0.0..30.0]
island @240s  n=5  [240.0..258.3, 180.0..210.0, 120.0..140.0, 60.0..78.3, 0.0..30.0]
island @300s  n=6  [300.0..330.0, 240.0..258.3, 180.0..210.0, 120.0..140.0, 60.0..78.3, 0.0..30.0]
```

**回访已缓存位置命中缓存、不重新下载**，且该岛就地向后延伸（60s 岛 `[60..78.3]` → `[60..100]`）：

```
revisit 60s   n=6  [60.0..100.0, 300.0..330.0, ..., 0.0..30.0]     ← 岛长大，段数不变
revisit 180s  n=6  [180.0..240.0, 60.0..100.0, ..., 0.0..30.0]     ← 同上
```

区间列表按**最近访问**排序（当前所在岛恒在首位），与「按邻近/新近程度管理孤岛」的模型一致。

### 与「滑动窗口」的关系

线性播放（全程不 seek、`byteSeeks` 恒 0）时预算填满会从时间轴较早端裁剪，起点前移：

```
t=7s pos=6.70 ranges=[]            byteSeeks=0
t=8s pos=7.70 ranges=[8.33..9.97]  byteSeeks=0
```

这不是独立机制，而是**孤岛模型在"只有一个岛"时的退化情形**。

## `seekable-ranges` 的可见条件（重要）

`demuxer-seekable-cache` 默认 `auto`，同一片源、同样预算：

| 配置 | `seekable-ranges` |
|---|---|
| `auto` + 无磁盘缓存 + 播放中（未下完） | `[]`（结构不可见） |
| `auto` + 无磁盘缓存 + 整片已下完（`eof-cached=true`） | 单段 |
| `auto` + **磁盘缓存开启** | **多段孤岛，实时可见** |
| 强制 `yes` + 无磁盘缓存 | 有段，但本实验中未观察到多段累积 |

> **2026-08-15 更正**：上表「无磁盘缓存 + 播放中 → ranges 为空」的结论**不成立**，是当时样片
> 关键帧过疏造成的假象。本页「补充实测」一节用 600 秒 / GOP 2 秒的样片复测：磁盘缓存**关闭**
> 时 ranges 从第 2 秒起就实时可见并持续更新（`[0..121.97]` → `[0..143.97]`），反复 seek 后
> 也正常呈现多段孤岛。ranges 的可见时机取决于**是否已缓存到下一个关键帧**，与磁盘缓存开关无关。
> 另注：产品默认档位在 ADR-0048 v2.0 已改为**磁盘缓存关闭**（原为 4 GB），下方两段按此更正。

## 已推翻的早期结论

初版 spike 曾断言「跳跃 seek 整体丢弃缓存」「不支持多段孤岛」，**两条都错**：

- 误读 `debug-byte-level-seeks`：它只表示"目标位置不在缓存里、需按字节重新请求"，跳到孤岛之间的
  **空隙**本就会递增，与旧孤岛是否保留无关。
- 反证在同批数据里：每次 seek 后 `total-bytes` 只降不归零、同时 `fw-bytes=0`，说明窗口之外一直有
  数据留着。
- 实验设计看不到孤岛：短片 + 每处停留数秒，单块长到吃满预算，其他岛必被挤掉。

## 有效实验配方（前后共 7 次无效设计，逐条消除）

| 障碍 | 现象 | 解法 |
|---|---|---|
| 片源太短（10s） | 一次停留吃满预算，孤岛无共存空间 | `ffmpeg -stream_loop 59 -i bbb30.mp4 -c copy -t 600` 拼出 10 分钟 / 1.84 GB / 约 3 MB/s |
| 远程长片太慢 | 240 秒拉不到首帧 | 本地 range server（见下） |
| `file://` 本地路径 | mpv 认为本地文件本就能瞬时 seek，**完全不缓存**；`total-bytes` 恒定、ranges 恒空 | 必须走 HTTP 代码路径 |
| **暂停填岛** | 位置不前进 → 数据永不进入后向区域 → `total-bytes` 冻结在一个前向窗口大小 | 每处**播放** 1.5 秒，让数据流过播放位置 |
| `seekable-cache=auto` + 无磁盘缓存 | ranges 恒空，结构不可见 | 开磁盘缓存（= 产品默认），或强制 `yes` |
| Gradle 不转发 `-D` 到 test JVM | 参数读不到，静默跳过 | 改用环境变量（`environment` 默认继承） |
| 预算过小（2 MiB） | 只装得下一个窗口，无法区分滑动窗口与多孤岛 | 前向 4 MiB 封顶单岛 + 后向 24 MiB 容纳多岛 |

**本地 range server**：Python `SimpleHTTPRequestHandler` 不支持 Range 请求（seek 会直接坏掉），
需自行实现 206 + `Content-Range`。这样既走 HTTP 代码路径（mpv 才维护 seekable 缓存），
又是本地磁盘速度（消除网络瓶颈）。

关键判据字段：`total-bytes - fw-bytes` ＝「当前前向窗口之外仍保留的数据」，即孤岛与后向缓存之和；
只看 `total-bytes` 或 `debug-byte-level-seeks` 都会得出错误结论。

## 补充实测（2026-08-15，ADR-0048 v2.0 缓存模型重建）

环境同上（真实 libmpv / 本地 range server），样片改为 **600 秒 / 381 MB / 5.08 Mbps**
（`ffmpeg -f lavfi -i testsrc2=size=1280x720:rate=30 -t 600 -b:v 5M -g 60`），
按 v2.0 产品默认档位下发：`cache-secs=120` / `demuxer-max-bytes=128 MiB` /
`demuxer-max-back-bytes=64 MiB` / `demuxer-donate-buffer=no` / `cache-on-disk=no`。

### 1. 前向时长与容量是并列约束，取先触达者

120 秒 × 5.08 Mbps ≈ 77 MiB < 128 MiB 容量上限，故**时长档位先触达**：

```
[play+2s]  fw=77.1 MiB  total=79.1 MiB  ranges=[0..121.97]
[play+12s] fw=77.3 MiB  total=85.6 MiB  ranges=[0..131.97]
[play+24s] fw=77.4 MiB  total=93.3 MiB  ranges=[0..143.97]
```

`fw-bytes` 恒定在 77 MiB（＝2 分钟的量），区间末端始终领先播放位置 120 秒，二者互相印证。
高码率片源下则会先触达 128 MiB 容量，此时实际预读时长小于档位值——这是 mpv 的原生行为
（「stop reading additional packets as soon as **one of the limits** is reached」），
不是缺陷，设置页文案已明示。

### 2. `demuxer-donate-buffer=no` 使前后向预算独立（该选项生效的直接证据）

`total - fw`（＝后向保留量）从 2.0 MiB 单调增长到 **63.5 MiB 后停住不再增长**，
与 `demuxer-max-back-bytes=64 MiB` 吻合。若该选项仍为 mpv 默认的 `yes`，后向可借用前向预算、
会继续涨到前后向之和（64+128 MiB），用户设定的"回退 64 MB"就名不副实。

### 3. 反复 seek 后旧缓存由 mpv 在预算压力下正常 prune

跨 10 个位置来回跳转（60→180→300→420→540→120→240→360→480→30 秒）：

```
[seek0@60s]  ranges(n=1)=[0..183.97]                      ← 与起始区间连成一段
[seek1@180s] ranges(n=1)=[84..303.97]     total=141 MiB   ← 起点前移，旧数据被裁
[seek3@420s] ranges(n=1)=[324..541.97]    total=141 MiB   ← 同上
[seek5@120s] ranges(n=2)=[120..241.97], [504..599.98]     ← 两个孤岛共存
[seek9@30s]  ranges(n=2)=[30..153.97],  [504..599.98]
```

`total-bytes` 全程稳定在约 141 MiB（≈ 前向 77 + 后向 63）**不再增长**，区间起点随播放位置前移、
超出预算的旧段被丢弃，段数在 1~2 之间波动而非无限累积。range server 侧全程仅 5 次 Range 请求，
跳回已缓存位置未产生新请求。

**这印证了 v2.0 的核心决策**：区间的创建 / 合并 / 淘汰由 mpv 按预算自行完成，应用侧不需要、
也不应该实现任何缓存淘汰算法。

### 4. 追加的实验陷阱（本轮新踩）

| 障碍 | 现象 | 解法 |
|---|---|---|
| **端口上残留旧 range server** | 上一轮会话的 server 仍在监听同一端口并服务**另一个**样片，探针数据全部对应错误的片源（ranges 末端 659.97s 而样片只有 600s） | 起服前 `netstat -ano \| grep <port>` 确认无残留；发现 `total-bytes` / ranges 与样片时长对不上时优先怀疑此项 |
| **metadata 预算压得不够小** | 想观察 magnetic prune，把 `demuxer-max-bytes` 压到 2 MiB 仍全程不触发 | 整片 metadata 仅约 12 MiB（600s/381MB 样片），要压到 **512 KiB** 量级才会 prune |

## 磁盘模式实测（2026-08-15，ADR-0048 v2.1）

同一环境与样片，改为 `cache-on-disk=yes` + 项目指定 `demuxer-cache-dir`。

### 5. 磁盘模式下内存里只剩 metadata，量级差约 32 倍

```
                fw-bytes    total-bytes   file-cache-bytes
内存模式 play+2s  77.1 MiB    79.1 MiB      —（键不存在）
磁盘模式 play+2s   2.4 MiB     2.4 MiB      74.3 MiB
```

同样 2 分钟预读，内存模式的 `fw-bytes` 是**媒体数据**（77 MiB＝120s×5Mbps），磁盘模式的
`fw-bytes` 只是 **metadata**（2.4 MiB）——媒体数据全在临时文件里。**这就是 v2.1 要消除的语义
偏差**：同一个 `demuxer-max-bytes=128 MiB` 在两种模式下限制的根本不是同一种东西。

`file-cache-bytes` 随播放与 seek 单调增长到整片大小，而内存占用几乎不变：

```
[play+20s]   fw=2.4 MiB   total=2.8 MiB    file=85.2 MiB
[seek3@420s] fw=2.4 MiB   total=10.8 MiB   file=328.7 MiB
[seek9@30s]  fw=11.3 MiB  total=12.0 MiB   file=363.6 MiB   ranges=[0..599.98]
```

整片 metadata 终值仅约 **12 MiB**——故 128/64 MiB 的内部 metadata 预算对本片源绰绰有余，
全程未触顶，ranges 最终覆盖全片。

### 6. 磁盘上有字节 ≠ 该位置可 seek（直接证据）

把 metadata 预算压到 512 KiB / 64 KiB 强制触发 prune：

```
[prune+2s]  file=16.8 MiB  ranges=[ 0.00..25.97]
[prune+14s] file=24.1 MiB  ranges=[12.00..37.97]
[prune+28s] file=32.5 MiB  ranges=[26.00..51.97]
```

`file-cache-bytes` 从 16.8 单调涨到 32.5 MiB——0–52 秒的媒体数据**全都还在磁盘文件里**——
但 ranges 起点同步从 0 前移到 26 秒。被 prune 的段其 metadata 已失效，mpv 不再报告它可 seek。

**这条证据同时否定了两件事**：一是"已落盘即始终可 seek"，二是"监控 `file-cache-bytes` 做容量
限制"的旧方案（v1.x 的 `DiskCacheLimiter`，已删除）——它度量的是文件物理大小，与"哪些位置还能
秒开"无关。进度条只画 `seekable-ranges`，故被 prune 的段会同步从 UI 消失，不会谎称仍可秒开。

### 7. `demuxer-cache-dir` 不是必填项（更正）

本页早期与 ADR v1.x 记载"留空会静默退回内存缓存"。mpv 文档把该选项标注为 **Optional**
（留空时自行选择系统临时目录），当时的现象另有原因（很可能是该环境临时目录不可写），
不能外推成强制条件。项目仍显式指定，但那是**项目选择**（统一临时文件位置、便于排查），
不是启用磁盘缓存的前提。另实测确认 `demuxer-cache-unlink-files` 默认即 `immediate`：
文件创建后即 unlink，进程崩溃也不残留，无需应用侧清理。

