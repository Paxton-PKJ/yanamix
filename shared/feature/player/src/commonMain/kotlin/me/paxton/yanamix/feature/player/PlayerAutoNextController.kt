package me.paxton.yanamix.feature.player

import me.paxton.yanamix.domain.id.MediaRef

/**
 * 「播放页自然播完自动续到同剧下一集」的**会话资格所有者**。与 [PlayerPageLockController] 同一分工范式：
 * route 只做透明转发，跨 await 的判定收敛在一个可独立复核的对象里；不入公共 API。
 *
 * **为什么不能直接在采集回调里判断下一集**：`PlayerEvent.PlaybackCompleted` 的最先处理是经当前会话 bridge
 * 上报服务器（`PlayerPlaybackEventBridge.onEvent`，一次可能挂起的网络调用）。等它返回时，用户可能已手动切集、
 * 已退出，或页面已进入下一场媒体生命周期。若那时再读「当前是不是还有 next」就晚了——会把**旧集**的下一集
 * 覆盖到用户当前的播放上。故本控制器以**会话身份 + 集身份 + 激活态 + 认领闩**四件事原子地决定「这次完成
 * 是否还该续播」。
 *
 * ## 会话生命周期：登记 → 激活 → （认领 | 失效）
 *
 * - [beginSession] 在 `prepare` 成功、新一集 bridge 建立时登记本场会话：`identity`（本集 bridge 实例，每次
 *   换集都**新建一个 bridge**，故身份天然代表「新一场会话」）、`ref`（本集媒体）、`next`（本集同剧下一集，
 *   无则 null）。登记后会话处于**待激活（pending）**：此时 [claimCompletion] 一律返回 null。
 * - [markPlaying] 在本场会话**真正进入播放**时（采集器见 `StateChanged→Playing`）激活**当前**待激活会话。
 *   只有激活后的会话才可能被 [claimCompletion] 放行。这利用了后端「每次 load 后按播放意图进入 Playing」的
 *   既有有序事件：换集时 `stop()` 发出的 `Stopped` 会先于新集的 `Playing` 到达采集器，此时新会话仍是
 *   pending，故该终态不得把它一并作废。
 * - [invalidateActiveSession] 作废**匹配且已激活**的会话：供「某会话自身的终态（stop / error / release）」
 *   使用。**pending 会话不因先于自身 `Playing` 的旧终态而丢失**——否则一次缓存命中的快速 prepare 会让换集的
 *   `stop` 归属到新 bridge，把新集的续播资格提前掐死。
 * - [invalidateSession] **无条件**按身份作废：供「本集 `load` 失败 / 完成上报失败」使用——这些是**本会话
 *   自身**的确定性失败，即使会话尚 pending 也要作废，且不得被随后的 `Playing` 重新激活。
 * - [invalidate] **无条件**清空：换集 / 退出 / 新建媒体生命周期开始时作废当前会话。
 * - [claimCompletion] 只在身份与当前会话一致、`currentRef` 与登记 ref 一致、会话**已激活**、且**尚未认领**
 *   时，返回 `next` 并**同步**闩住（`claimed=true`）——不能等 Compose 重组后才去重，否则同一集连发两次
 *   `PlaybackCompleted`（或上报迟到后重放）会连跳两集。
 *
 * [markPlaying] **不**重置已认领 / 已失效状态：已认领的会话被再次 `Playing` 不会复活闩，已作废（`session`
 * 为 null）的会话更不会被重新激活。
 *
 * **线程**：调用方（`PlayerRoute` 的事件采集协程与媒体生命周期协程）都在 Compose 组合上下文单线程执行，
 * 故「读会话 + 置闩」无需额外同步；本对象也不持有 player / Compose 引用。
 *
 * **诚实边界**：`PlayerEvent` 不带媒体/会话身份。一轮上报在途（采集器挂在 `onEvent`）期间发生的切集 / 停止，
 * 其迟到事件仍由采集器按**处理时**的当前 bridge 归属。本控制器以「会话代际 + 激活态 + 实时 ref + 认领闩」
 * 保护已验证路径，对**任意**缺身份的迟到事件**不**声称全隔离。
 */
internal class PlayerAutoNextController {
    private var session: Session? = null

    /** 一场会话：身份、集、下一集，以及「是否已真正播放」与「是否已认领」两个闩。 */
    private class Session(
        val identity: Any,
        val ref: MediaRef,
        val next: MediaRef?,
    ) {
        /** 本会话是否已观测到自身的 `StateChanged→Playing`（激活）。pending 会话永不被放行。 */
        var activated: Boolean = false

        /** 本会话是否已认领过一次自动续播（防同一集重复完成连跳）。 */
        var claimed: Boolean = false
    }

    /**
     * 登记一场新会话（`prepare` 成功后调用），处于**待激活**状态。**每次换集都会构造一个新的 bridge 实例**，
     * 身份即「新一场会话」的天然标识；新身份与任何旧身份互不影响（这正是「每个新 bridge 一份新资格」）。
     */
    fun beginSession(identity: Any, ref: MediaRef, next: MediaRef?) {
        session = Session(identity = identity, ref = ref, next = next)
    }

    /**
     * 激活**当前待激活**会话：仅当 [identity] 仍是当前会话身份（同一实例）时置激活。用于采集器观测到本会话
     * 的 `StateChanged→Playing`——即「本场媒体真正开始播放」。**不**重置已认领 / 已失效状态（已认领会话即使
     * 再收到 `Playing` 也不会复位认领闩；已作废会话 [session] 为 null，此处自然无操作）。
     */
    fun markPlaying(identity: Any) {
        val current = session ?: return
        if (current.identity !== identity) return
        current.activated = true
    }

    /** 无条件作废当前会话：换集、退出、新建媒体生命周期开始都调它。 */
    fun invalidate() {
        session = null
    }

    /**
     * **无条件**按身份作废会话：仅当 [identity] 仍是当前会话身份（同一实例，`===`）时清空，否则不动。
     *
     * 供「本会话自身的**确定性**失败」使用——本集 `load` 失败、完成上报返回 `Failure`：这些是当前会话自己
     * 的失败，即便它此刻仍是 pending 也必须作废，且不得被随后的 `Playing` 重新激活（[session] 已为 null）。
     * 按身份（而非无条件 [invalidate]）是为了不误伤此**之后**才新建的会话。
     */
    fun invalidateSession(identity: Any) {
        if (session?.identity === identity) session = null
    }

    /**
     * 作废**匹配且已激活**的会话：仅当 [identity] 仍是当前会话身份**且该会话已激活**时清空，否则不动。
     *
     * 供「某会话自身的终态（stop / error / release）」使用。**关键**：一个尚未激活的 pending 新会话，不得因
     * 「先于其自身 `Playing` 到达的终态」而丢失——换集时 `stop()` 的 `Stopped` 若因 prepare 命中缓存而被采集器
     * 归属到新 bridge，该新会话仍是 pending，此调用是 no-op，其续播资格得以保留；随后新集自己的 `Playing`
     * 才会经 [markPlaying] 把它激活。反之，一个**已激活**会话收到自己的 stop/error，则如实作废（此后迟到的
     * `PlaybackCompleted` 不得再重启续播）。
     */
    fun invalidateActiveSession(identity: Any) {
        val current = session ?: return
        if (current.identity === identity && current.activated) session = null
    }

    /**
     * 尝试就本场会话认领一次自动续播。返回**非空**表示应导航到该 ref（且本场已闩住，后续调用恒返回 null）；
     * 返回 **null** 表示不续播——未登记会话、身份不是当前会话、`currentRef` 不是登记的本集、会话尚未激活
     * （pending）、已认领过、或无下一集（电影 / 最后一集 / 缺上下文）。
     *
     * @param identity 触发本次完成的会话身份（当前 bridge 实例）。
     * @param currentRef route 此刻的实时媒体 ref；与登记 ref 不一致即说明已切集，放弃。
     */
    fun claimCompletion(identity: Any, currentRef: MediaRef): MediaRef? {
        val current = session ?: return null
        if (current.identity !== identity) return null
        if (current.ref != currentRef) return null
        if (current.claimed) return null
        if (!current.activated) return null
        val next = current.next ?: return null
        current.claimed = true
        return next
    }
}
