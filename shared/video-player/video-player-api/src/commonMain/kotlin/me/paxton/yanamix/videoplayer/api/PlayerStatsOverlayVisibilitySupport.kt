package me.paxton.yanamix.videoplayer.api

/**
 * 可选能力：临时抑制 native 统计 OSD 的**呈现**，而不改变用户对统计层的开关请求。
 *
 * 为什么是可选接口而不是 [MediaPlayer] 的必实现方法：这是「全页锁定」这一类页面会话状态叠加在 native
 * 呈现层上的一条需求，只有把统计画在 native OSD 里的后端（当前为 Windows MediaMP）才有该语义。经典 mpv /
 * Android 后端把统计交给各自平台，放进必实现集合只会得到必然失败的桩（与 [PlayerScreenshotSupport] 同一口径）。
 *
 * 实现者必须满足：
 * - 与统计层开关（`toggleStatsOverlay`）**共用同一串行化边界**，二者不得交错；
 * - `suppressed = true` 只清 native 正文，**保留**用户原先请求的可见性；
 * - `suppressed = false` 恢复到用户原先请求的可见性（而不是强制打开或强制关闭）；
 * - **只改统计正文**：不写统计字号（`osd-font-size` 是用户设置，抑制切换不得改动），不改变 native 字幕设置。
 *
 * 失败以 [PlayerResult.Failure] 局部返回，**不得**借助任何会把公共播放状态切到 [PlayerState.Error] 的路径
 * （统计呈现失败不是播放失败）。
 */
interface PlayerStatsOverlayVisibilitySupport {
    /**
     * @param suppressed true＝抑制统计 OSD 正文（用于全页锁定）；false＝恢复用户原先请求的可见性。
     */
    suspend fun setStatsOverlaySuppressed(suppressed: Boolean): PlayerResult<Unit>
}
