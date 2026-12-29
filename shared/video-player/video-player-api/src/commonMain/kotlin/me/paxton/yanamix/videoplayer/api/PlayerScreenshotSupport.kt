package me.paxton.yanamix.videoplayer.api

/**
 * 视频帧截图的**可选**后端能力。
 *
 * 为什么不放进 [MediaPlayer]：截图不是每个后端都能提供的语义（Android 当前后端、经典 mpv 都没有），
 * 把它作为必实现方法会强迫这些后端写一个「永远失败」的桩，并让「不支持」与「支持但本次失败」在类型上
 * 无法区分。可选接口让调用方用 `player as? PlayerScreenshotSupport` 做能力门控
 * （与 [VideoEnhancementSupport] 同一口径）。
 *
 * 契约：
 * - 成功时返回**完整可解码的 PNG 字节**与像素尺寸；不返回「已保存到某路径」这类带平台副作用的结果，
 *   保存位置由调用方（平台保存器）决定。
 * - 失败是**动作级**失败：不得改变播放状态、不得发 [PlayerEvent.ErrorOccurred]、不得打断正在进行的播放。
 * - 调用方取消时按 [kotlinx.coroutines.CancellationException] 原样传播，不吞成失败。
 */
interface PlayerScreenshotSupport {
    /**
     * 捕获当前视频帧并编码为 PNG。无活动媒体、当前媒体无视频轨或实例已释放时返回
     * [PlayerResult.Failure]（局部错误，播放不受影响）。
     */
    suspend fun captureScreenshot(): PlayerResult<PlayerScreenshot>
}

/**
 * 一次截图的结果：PNG 编码字节与解码后的像素尺寸。
 *
 * [pngBytes] 是数组：按**内容**判断两张图是否相同时必须用 `contentEquals`（需要内容哈希时用
 * `contentHashCode`），不要在测试或业务里用 `==` 断言两张图内容相同。
 *
 * [width]/[height] 取自**实际解码出的图像**，不是媒体元数据里可能滞后的宽高（例如刚换源、SAR 回退或
 * 旋转尚未生效时的 `video-params/w,h`）；调用方不得据元数据反推或缩放本结果。
 */
data class PlayerScreenshot(
    val pngBytes: ByteArray,
    val width: Int,
    val height: Int,
)
