# Windows 便携版数据、凭据和播放临时文件

<!-- agent-docs {"kind":"decision","status":"accepted","id":"429a9415-cd95-4031-8493-b58cb5da51f0","scope":["release/portable","platform/windows","playback/cache"],"sources":["shared/platform/desktop/src/desktopMain/kotlin/me/paxton/yanamix/platform/desktop/DesktopPlatformModule.kt","app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt","shared/data-playback-api/src/commonMain/kotlin/me/paxton/yanamix/data/player/PlayerCacheSettingsRepository.kt","shared/video-player/video-player-api/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/api/mpv/DiskCacheCutoff.kt","tools/ci/package_artifacts.py"]} -->

2026-12-31，维护者同意 Windows 便携版的数据与凭据隔离方案，并明确当前只需要运行时视频缓存，磁盘模式使用系统临时目录。[便携身份实现](../../shared/platform/desktop/src/desktopMain/kotlin/me/paxton/yanamix/platform/desktop/DesktopPortableProfile.kt)和[离线维护入口](../../app/desktop/src/main/kotlin/me/paxton/yanamix/PortableStartup.kt)已在实施分支完成，现状及待验项见[专项记录](../work/f9855e1d-c284-4e50-8671-cc56715ce157-build-release-automation/record.md)。

## 存储归属

| 内容 | 安装版 | Stable / Preview / Nightly 便携版 |
|---|---|---|
| 设置、数据库、字体、日志 | 保留原有 AppData 路径 | 各自 EXE 所在目录下的 `data/` |
| 普通应用缓存、下载 | 保留原有目录 | 各自的 `data/cache/` 和 `data/downloads/` |
| 登录凭据 | 保留 Windows 凭据管理器中的 `Yanamix/<key>` | 同一系统服务，目标名为 `Yanamix/portable/<channel>/<uuid>/<key>` |
| 视频播放缓冲 | 默认内存，可选系统临时文件 | 沿用相同策略，不随便携数据迁移 |

## 便携版的生命周期

- ZIP 随程序提供 `portable.json` 声明模式和渠道，发行包不带用户 `data/`。按 EXE 所在路径解析，首次运行生成 `data/profile.json` 保存渠道与实例 UUID。目录不可写、已有身份损坏或渠道不符时明示问题，不能静默切换到安装版目录或打开另一渠道的数据库。
- 同渠道更新保留整个 `data/`。同一 Windows 用户在同一台机器移动目录时保留实例身份。跨机器或跨 Windows 用户使用时，凭据不随文件复制，缺少凭据需重新登录。旧版资料仅经用户明确选择导入。
- 直接复制整份目录也会复制 UUID。同一台机器上的独立副本必须显式生成新 UUID，不能把路径变化直接当成新实例。凭据按渠道与 UUID 分组，避免正常操作时互相覆盖，不提供针对同一用户下其他进程的安全隔离。
- 提供经用户确认的当前实例清理操作，按原身份清除凭据并报告失败，保留必要的重试信息。直接删除文件夹不能触发凭据清理。不得批量删除其他实例的凭据、安装版资料或整个系统临时目录。
- 关闭程序后使用 `me.paxton.yanamix.exe --portable-manage` 打开离线维护窗口。为副本换用新身份会保留资料，清除当前实例需输入 UUID 并确认同身份副本已分离。清除保留身份文件。普通手动测试 ZIP 使用 stable 标记，应解压到独立空目录。

## 播放缓存沿用现状

[桌面入口](../../app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt)已将 `java.io.tmpdir` 下的 `yanamix-player-cache` 传给播放器，Windows 上通常为 `%TEMP%\yanamix-player-cache`。便携版不将它重定向至便携盘，不增加视频缓存路径设置，不建设长期离线视频库。

[桌面配置](../../shared/data-playback-api/src/commonMain/kotlin/me/paxton/yanamix/data/player/PlayerCacheSettingsRepository.kt)默认用内存。用户选择临时文件后，按单次播放计量，原有档位为 1、2、4、8 GiB，默认档位 4 GiB。媒体关闭时由 mpv 管理临时文件回收。播放期间文件可能持续增长，达到所选档位或测得所在卷可用空间不超过 5 GiB 时，[既有保护](../../shared/video-player/video-player-api/src/commonMain/kotlin/me/paxton/yanamix/videoplayer/api/mpv/DiskCacheCutoff.kt)请求停止新增落盘。采样和后端执行存在延迟或失败可能，不能将阈值当作绝对容量保证。无需由应用扫描并删除其他播放会话的文件。
