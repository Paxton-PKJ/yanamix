package me.paxton.yanamix.ui.foundation.image

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first

/**
 * 图源交接门控：把「换成新图源」推迟到新图源真正就绪、且页面过渡动画已结束之后。
 *
 * 用于 `Crossfade` 这类**按时间推进**的换图过渡。这类过渡的目标一变就立刻开始淡出旧图，而新层此刻
 * 往往还没有像素——[AsyncMediaImage] 加载期间画的是不透明占位（`surfaceVariant`）——于是过渡中段整片
 * 退化成纯色，等图真到了才「跳」成新图。用户观感就是「先变实色背景，再换成新页面的背景」。
 *
 * 本函数返回的图源只在 [warm] 完成、且 [deferAdvance] 为 false 后才推进：届时新图已在内存缓存里，
 * 过渡两端都能立刻出像素，是真正的图对图过渡；且这段过渡不会与页面过渡动画同时跑。
 *
 * 语义：
 * - [url] 为 null 或与当前已交接图源相同时立即生效，不发起 [warm]。
 * - [warm] **不受 [deferAdvance] 门控**：它只是后台取图 + 解码，不占主线程、也不上 GPU（位图上传发生在
 *   首次真正绘制，即换图之后），提前热好能让过渡一结束就立刻换图。
 * - [warm] 结束即算就绪，**不区分成功与失败**：目标确实取不到图时，继续停在上一张图更误导，
 *   让它照常走到「无图」结局与不做本门控时一致。
 * - 交接在途时 [url] 再变化会取消在途 [warm]、并放弃等待，只落最后一次意图（不会经过中间那张）。
 *
 * [warm] 必须以正常返回表示「已尽力」（取不到图也正常返回），不得抛出非取消类异常——
 * 抛出会让本门控停在上一张图上。[ImagePreloadExecutor] 正是这样的契约。
 *
 * @param deferAdvance 页面过渡动画进行中：已就绪也先不换图，等过渡结束再换（换图与页面动画同时跑会掉帧）。
 */
@Composable
internal fun rememberSettledImageSource(
    url: String?,
    deferAdvance: Boolean,
    warm: suspend (String) -> Unit,
): String? {
    var settled by remember { mutableStateOf(url) }
    // warm 每次重组都是新 lambda（闭包捕获 executor），而本 effect 只按 url 重启；
    // 用 rememberUpdatedState 保证在途交接读到的是最新一份，而不是首次组合时那份。
    val currentWarm by rememberUpdatedState(warm)
    // 同理：过渡状态用 State 读，避免把它做成 effect 的 key——那会在过渡起止各重启一次交接、重复预热。
    val deferState = rememberUpdatedState(deferAdvance)
    LaunchedEffect(url) {
        if (url == null || url == settled) {
            settled = url
            return@LaunchedEffect
        }
        currentWarm(url)
        // 等页面过渡动画结束。snapshotFlow 会先发当前值，故过渡本就不在跑时这里立即通过。
        snapshotFlow { deferState.value }.first { !it }
        settled = url
    }
    return settled
}
