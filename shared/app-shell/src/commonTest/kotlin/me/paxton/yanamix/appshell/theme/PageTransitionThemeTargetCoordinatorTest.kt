package me.paxton.yanamix.appshell.theme

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 协调器的目标提交语义。
 *
 * ADR-0033 v1.8 起 `targetFor` 多两个入参（`route` / `registrationEpoch`），用于识别「路由刚变、
 * 登记表尚未生效」的空档。为不让该空档干扰原有各例的被测语义，[SceneCoordinator] 在构造时即走出
 * 首次空档；末尾两例专测空档本身。
 */
class PageTransitionThemeTargetCoordinatorTest {

    @Test
    fun runningKeepsCommittedTargetUntilIdleThenCommitsLatest() {
        val coordinator = SceneCoordinator(initialTarget = "library-scene")

        assertEquals(
            expected = "library-scene",
            actual = coordinator.targetFor(latestTarget = "settings-global", transitionRunning = true),
        )
        assertEquals(
            expected = "settings-global",
            actual = coordinator.targetFor(latestTarget = "settings-global", transitionRunning = false),
        )
    }

    @Test
    fun returningToDynamicSceneKeepsGlobalTargetUntilTransitionIsIdle() {
        val coordinator = SceneCoordinator(initialTarget = "settings-global")

        assertEquals(
            expected = "settings-global",
            actual = coordinator.targetFor(latestTarget = "library-scene", transitionRunning = true),
        )
        assertEquals(
            expected = "library-scene",
            actual = coordinator.targetFor(latestTarget = "library-scene", transitionRunning = false),
        )
    }

    @Test
    fun rapidTabChangesCommitOnlyLatestTargetWhenTransitionBecomesIdle() {
        val coordinator = SceneCoordinator(initialTarget = "library-scene")

        val targetsWhileRunning = listOf(
            coordinator.targetFor(latestTarget = "search-global", transitionRunning = true),
            coordinator.targetFor(latestTarget = "settings-global", transitionRunning = true),
            coordinator.targetFor(latestTarget = "details-scene", transitionRunning = true),
        )

        assertEquals(
            expected = listOf("library-scene", "library-scene", "library-scene"),
            actual = targetsWhileRunning,
        )
        assertEquals(
            expected = "details-scene",
            actual = coordinator.targetFor(latestTarget = "details-scene", transitionRunning = false),
        )
    }

    @Test
    fun sameTabTargetChangesCommitImmediatelyWhileTransitionIsIdle() {
        val coordinator = SceneCoordinator(initialTarget = "library-scene-a")

        assertEquals(
            expected = "library-scene-b",
            actual = coordinator.targetFor(latestTarget = "library-scene-b", transitionRunning = false),
        )
        assertEquals(
            expected = "library-scene-c",
            actual = coordinator.targetFor(latestTarget = "library-scene-c", transitionRunning = false),
        )
    }

    /**
     * ADR-0033 v1.8 的核心：路由刚变、登记尚未应用时，`transitionRunning == false` 不代表 idle，
     * 而代表「还不知道」。此时提交新目标会让 480ms 全色板动画抢在滑动开始前起跑并贯穿整段滑动。
     */
    @Test
    fun aRouteChangeHoldsTheTargetUntilTheRegistryHasApplied() {
        val coordinator = SceneCoordinator(initialTarget = "library-scene")

        coordinator.navigateTo("libraryBrowse")
        assertEquals(
            expected = "library-scene",
            actual = coordinator.targetFor(latestTarget = "global", transitionRunning = false),
            message = "登记生效前不得把 running==false 当作 idle",
        )

        coordinator.applyRegistration()
        assertEquals(
            expected = "library-scene",
            actual = coordinator.targetFor(latestTarget = "global", transitionRunning = true),
            message = "登记生效后由 running 接管，滑动期继续冻结",
        )
        assertEquals(
            expected = "global",
            actual = coordinator.targetFor(latestTarget = "global", transitionRunning = false),
            message = "滑动结束后提交最新目标",
        )
    }

    /**
     * 空档判定不会永久冻结：即便某次路由变化压根没有过渡动画（`running` 始终为 false），
     * 新条目仍会组合并应用其 `Register`，`registrationEpoch` 照样自增，目标随即提交。
     */
    @Test
    fun aRouteChangeWithoutAnyTransitionStillCommitsOnceTheRegistryApplies() {
        val coordinator = SceneCoordinator(initialTarget = "library-scene")

        coordinator.navigateTo("settings")
        assertEquals(
            expected = "library-scene",
            actual = coordinator.targetFor(latestTarget = "global", transitionRunning = false),
        )

        coordinator.applyRegistration()
        assertEquals(
            expected = "global",
            actual = coordinator.targetFor(latestTarget = "global", transitionRunning = false),
        )
    }
}

/**
 * 测试夹具：把 `route` / `registrationEpoch` 两个入参收进来，使各例只表达被测的目标提交语义。
 *
 * 构造时先做一次调用并推进 epoch：协调器把「首次调用」也视为路由变化（此前无路由），生产上这一帧
 * 由 App 自身的 `pageTransitions.Register` 效应立即走出，非本测试关注点。
 */
private class SceneCoordinator(initialTarget: String) {
    private val coordinator = PageTransitionThemeTargetCoordinator(initialTarget)
    private var route: String = "route-a"
    private var epoch: Int = 0

    init {
        coordinator.targetFor(initialTarget, route, epoch, transitionRunning = false)
        applyRegistration()
    }

    /** 模拟登记表应用了一次登记/注销（生产中由条目的 `Register` 效应产生）。 */
    fun applyRegistration() {
        epoch++
    }

    fun navigateTo(next: String) {
        route = next
    }

    fun targetFor(latestTarget: String, transitionRunning: Boolean): String =
        coordinator.targetFor(latestTarget, route, epoch, transitionRunning)
}
