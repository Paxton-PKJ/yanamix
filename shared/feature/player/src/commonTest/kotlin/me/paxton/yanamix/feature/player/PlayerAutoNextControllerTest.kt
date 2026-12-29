package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId

/**
 * [PlayerAutoNextController] 的会话状态机语义（登记 → 激活 → 认领/失效）**补充**单测；route 接线行为由
 * `PlayerRouteAutoNextTest` 从生产入口守住，不以本文件替代。
 *
 * 会话四态：**pending**（已登记、未播）/ **activated**（已播、可认领）/ **claimed**（已认领过）/ **invalidated**
 * （已作废，`session==null`）。
 */
class PlayerAutoNextControllerTest {
    private val refA = MediaRef(ServerId("srv"), MediaId("ep1"))
    private val refB = MediaRef(ServerId("srv"), MediaId("ep2"))
    private val refC = MediaRef(ServerId("srv"), MediaId("ep3"))
    private val identityA = Any()
    private val identityB = Any()

    // ------------------------------------------------------------ 认领（激活门 + 去重）

    @Test
    fun claimReturnsNextOncePerSession() {
        val controller = PlayerAutoNextController()
        controller.beginSession(identityA, refA, refB)
        controller.markPlaying(identityA)

        assertEquals(refB, controller.claimCompletion(identityA, refA))
        assertNull(controller.claimCompletion(identityA, refA), "同一会话第二次认领必须返回 null（不连跳）")
    }

    @Test
    fun pendingSessionIsNotClaimableUntilPlaying() {
        val controller = PlayerAutoNextController()
        controller.beginSession(identityA, refA, refB)

        // 已登记但尚未观测到本会话自身的 Playing：一律不放行。
        assertNull(controller.claimCompletion(identityA, refA), "pending 会话不得放行")

        controller.markPlaying(identityA)
        assertEquals(refB, controller.claimCompletion(identityA, refA), "激活后方可放行")
    }

    @Test
    fun claimWithMismatchedIdentityReturnsNull() {
        val controller = PlayerAutoNextController()
        controller.beginSession(identityA, refA, refB)
        controller.markPlaying(identityA)

        assertNull(controller.claimCompletion(identityB, refA), "非当前会话的完成不得放行")
    }

    @Test
    fun claimWithMismatchedRefReturnsNull() {
        val controller = PlayerAutoNextController()
        controller.beginSession(identityA, refA, refB)
        controller.markPlaying(identityA)

        assertNull(controller.claimCompletion(identityA, refB), "当前 ref 与登记 ref 不一致（已切集）不得放行")
    }

    @Test
    fun noNextEpisodeYieldsNull() {
        val controller = PlayerAutoNextController()
        controller.beginSession(identityA, refA, next = null)
        controller.markPlaying(identityA)

        assertNull(controller.claimCompletion(identityA, refA), "电影/最后一集（无 next）不得放行")
    }

    @Test
    fun beginSessionResetsTheClaimLatch() {
        val controller = PlayerAutoNextController()
        controller.beginSession(identityA, refA, refB)
        controller.markPlaying(identityA)
        assertEquals(refB, controller.claimCompletion(identityA, refA))

        // 新一场会话（新身份）：认领闩复位，可再次放行。
        controller.beginSession(identityB, refB, refC)
        controller.markPlaying(identityB)
        assertEquals(refC, controller.claimCompletion(identityB, refB))
    }

    @Test
    fun latePlayingDoesNotResetTheClaimedLatch() {
        val controller = PlayerAutoNextController()
        controller.beginSession(identityA, refA, refB)
        controller.markPlaying(identityA)
        assertEquals(refB, controller.claimCompletion(identityA, refA))

        // 已认领会话再次收到（迟到的）Playing：markPlaying 不得复位认领闩，否则同一集连发完成会连跳。
        controller.markPlaying(identityA)
        assertNull(controller.claimCompletion(identityA, refA), "已认领会话重复 Playing 后仍不得再放行")
    }

    // ------------------------------------------------------------ 无条件作废

    @Test
    fun invalidateRevokesTheSession() {
        val controller = PlayerAutoNextController()
        controller.beginSession(identityA, refA, refB)
        controller.markPlaying(identityA)

        controller.invalidate()

        assertNull(controller.claimCompletion(identityA, refA), "作废后任何完成都不放行")
    }

    @Test
    fun invalidateSessionWithMatchingIdentityRevokesTheSession() {
        val controller = PlayerAutoNextController()
        controller.beginSession(identityA, refA, refB)

        // load 失败 / 完成上报失败：即便会话仍 pending 也**无条件**按身份作废。
        controller.invalidateSession(identityA)

        assertNull(controller.claimCompletion(identityA, refA), "匹配身份的无条件作废应清空本会话（含 pending）")
    }

    @Test
    fun invalidateSessionWithMismatchedIdentityKeepsTheCurrentSession() {
        val controller = PlayerAutoNextController()
        controller.beginSession(identityA, refA, refB)
        controller.markPlaying(identityA)

        // 一个**旧**会话身份（identityB）的迟到失败不得清空当前会话（identityA）——否则新集无法续播。
        controller.invalidateSession(identityB)

        assertEquals(refB, controller.claimCompletion(identityA, refA), "非当前身份的作废不得误伤当前会话")
    }

    @Test
    fun invalidatedSessionIsNotRevivedByLatePlayingAndNewSessionIsUnaffected() {
        val controller = PlayerAutoNextController()
        controller.beginSession(identityA, refA, refB)
        controller.markPlaying(identityA)
        // 上报失败：无条件按身份作废本会话。
        controller.invalidateSession(identityA)

        // 迟到的 Playing 不得复活已作废会话。
        controller.markPlaying(identityA)
        assertNull(controller.claimCompletion(identityA, refA), "已作废会话不得被迟到 Playing 复活")

        // 此后新建的会话不受影响（正是按身份作废而非无条件清空的收益）。
        controller.beginSession(identityB, refB, refC)
        controller.markPlaying(identityB)
        assertEquals(refC, controller.claimCompletion(identityB, refB), "新建会话应可正常认领")
    }

    // ------------------------------------------------------------ 按「已激活」作废（终态门）

    @Test
    fun pendingSessionSurvivesAnEarlyTerminalAndActivatesOnItsOwnPlaying() {
        val controller = PlayerAutoNextController()
        controller.beginSession(identityA, refA, refB)

        // 换集 stop() 的 Stopped 因 prepare 命中缓存而归属于刚建立、尚未播放的新会话：不得把它作废。
        controller.invalidateActiveSession(identityA)
        assertNull(controller.claimCompletion(identityA, refA), "旧终态后 pending 仍是 pending（不可认领）")

        // 新集自己的 Playing 到达：激活后方可认领——这正是「快速 prepare 不掐死新集续播」的修复点。
        controller.markPlaying(identityA)
        assertEquals(refB, controller.claimCompletion(identityA, refA), "pending 会话应在其自身 Playing 后激活并放行")
    }

    @Test
    fun activeSessionInvalidatedByItsTerminalCannotBeRevivedByLatePlaying() {
        val controller = PlayerAutoNextController()
        controller.beginSession(identityA, refA, refB)
        controller.markPlaying(identityA)

        // 已激活会话收到自身终态（stop/error/released）：如实作废。
        controller.invalidateActiveSession(identityA)

        // 此后迟到的 Playing 不得复活它。
        controller.markPlaying(identityA)
        assertNull(controller.claimCompletion(identityA, refA), "已作废会话不得被迟到 Playing 复活")
    }

    @Test
    fun invalidateActiveSessionWithMismatchedIdentityKeepsCurrentSession() {
        val controller = PlayerAutoNextController()
        controller.beginSession(identityA, refA, refB)
        controller.markPlaying(identityA)

        controller.invalidateActiveSession(identityB)

        assertEquals(refB, controller.claimCompletion(identityA, refA), "非当前身份的活动作废不得误伤当前会话")
    }
}
