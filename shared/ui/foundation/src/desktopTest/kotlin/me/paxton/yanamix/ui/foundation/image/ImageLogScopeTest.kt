package me.paxton.yanamix.ui.foundation.image

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

class ImageLogScopeTest {
    @Test
    fun kindKeepsImageTypeAndDropsQuery() {
        // 日志归组键与节点标题只取图片类型片段，且不得含 query——URL 带 Tag / MaxWidth，token 也可能在 query 里。
        assertEquals(
            "Images/Primary",
            imageLogKindOf(
                "https://emby.example.test/Items/movie-1/Images/Primary?Tag=abc&MaxWidth=280&MaxHeight=420",
            ),
        )
    }

    @Test
    fun kindKeepsChapterIndex() {
        // 章节图按序号寻址，序号是区分不同章节图的关键，须保留。
        assertEquals(
            "Images/Chapter/3",
            imageLogKindOf("https://emby.example.test/Items/ep-1/Images/Chapter/3?Tag=xyz"),
        )
    }

    @Test
    fun kindFallsBackToLastSegmentForNonEmbyImageUrls() {
        // 本地图标包 / 非 Emby 图源没有 Images 段，回退末段路径而不是整条 URL。
        assertEquals("logo.png", imageLogKindOf("file:///icons/pack-1/logo.png"))
    }

    @Test
    fun sameKindOnSamePageGroupsToOneKeyWhileDifferentKindsSeparate() {
        // 归组语义：同页同类型的多张图共用同一分组内容（→ 同一操作节点），不同类型彼此分开。
        val posterA = imageLogKindOf("https://emby.example.test/Items/1/Images/Primary?Tag=a")
        val posterB = imageLogKindOf("https://emby.example.test/Items/2/Images/Primary?Tag=b")
        val backdrop = imageLogKindOf("https://emby.example.test/Items/1/Images/Backdrop?Tag=c")

        assertEquals(posterA, posterB)
        assertEquals("Images/Backdrop", backdrop)
    }

    @Test
    fun pageLabelMapsRouteIdentifierToLocalizedName() = runTest {
        // 页面标识存的是路由类简单名（内部标识），展示前须映射为本地化页面名——日志查看器的图片节点
        // 用它取代「图片」域名（标题已是「加载图片」，域名纯属重复）。
        assertEquals("媒体库", resolveLogPageLabel("Library", AppDisplayLanguage.SimplifiedChinese))
        assertEquals("媒体详情", resolveLogPageLabel("Details", AppDisplayLanguage.SimplifiedChinese))
        assertEquals("未知页面", resolveLogPageLabel(ImageLogScope.UnknownPage, AppDisplayLanguage.SimplifiedChinese))
    }

    @Test
    fun pageLabelReturnsUnmappedIdentifierAsIs() = runTest {
        // 未映射的标识按原样返回，不吞成「未知页面」：新增路由若忘记补映射，露出内部名能被一眼发现，
        // 吞掉则会静默混作一团。
        assertEquals("SomeFutureRoute", resolveLogPageLabel("SomeFutureRoute", AppDisplayLanguage.SimplifiedChinese))
    }

    @Test
    fun nonPageOriginsAreLocalized() = runTest {
        // 非页面发起方（LogEntry.pageScope 的保留取值）：后台同步 / 启动期会话恢复不属于任何页面，
        // 此前只能留空、标签退回业务域（「收藏」「媒体库」），与「从收藏页发起」的显示完全一样——
        // 用户无从区分「我刚点的」与「它自己在跑」。故这两个取值必须有各自的文案。
        assertEquals("同步", resolveLogPageLabel("Sync", AppDisplayLanguage.SimplifiedChinese))
        assertEquals("会话恢复", resolveLogPageLabel("SessionRestore", AppDisplayLanguage.SimplifiedChinese))
    }

    @Test
    fun retiredBackendSettingsLogScopeKeepsTheCurrentPlayerSettingsLabel() = runTest {
        assertEquals("播放器设置", resolveLogPageLabel("PlayerSettings", AppDisplayLanguage.SimplifiedChinese))
        assertEquals(
            resolveLogPageLabel("PlayerSettings", AppDisplayLanguage.SimplifiedChinese),
            resolveLogPageLabel("PlayerBackendSettings", AppDisplayLanguage.SimplifiedChinese),
        )
    }

    @Test
    fun logPageLabelsArePairwiseDistinct() = runTest {
        // 护栏：两个 key 映射到同一文案，日志里就会出现两个同名标签且无从区分（本仓实例：拟名
        // "Startup" 会与既有 "Splash" → 「启动」撞车，故新取值改叫 "SessionRestore"）。
        // logPageLabel 是 when 表达式、无法反射枚举，故 key 列表手工维护——新增页面/来源时加一行，
        // 这是有意的代价。失败消息点名撞车的文案与各自的 key，否则只知道「有重复」而不知是哪一个。
        val keys = listOf(
            "Library",
            "LibraryBrowse",
            "MediaList",
            "Details",
            "PersonDetails",
            "Search",
            "Favorites",
            "AggregateHistory",
            "ServerManagement",
            "IconManagement",
            "Player",
            "Settings",
            "AppearanceSettings",
            "AggregationSettings",
            "PlayerInteractionSettings",
            "PlayerSettings",
            "DanmakuSettings",
            "LogViewer",
            "About",
            "OpenSourceLicenses",
            "Diagnostics",
            "Splash",
            "Sync",
            "SessionRestore",
            ImageLogScope.UnknownPage,
        )

        val duplicates = keys
            .groupBy { resolveLogPageLabel(it, AppDisplayLanguage.SimplifiedChinese) }
            .filterValues { it.size > 1 }

        assertTrue(duplicates.isEmpty(), "以下文案被多个页面/来源共用，用户无法区分：$duplicates")
    }

    @Test
    fun serverNameKeyIsDistinctFromPageAndKindKeys() {
        // 三个 extras 键必须互不相同：Coil 的 Extras.Key 按实例身份取值，若服务器名误用了页面或类型
        // 那个 Key 实例，写入会互相覆盖——归组维度会静默塌成两维，而编译与运行都不报错。
        val keys = setOf(ImageLogScope.PageKey, ImageLogScope.KindKey, ImageLogScope.ServerNameKey)

        assertEquals(3, keys.size)
    }

    /**
     * 本地图标的类型**不能**由 URL 派生。
     *
     * 图标包落盘文件名是 `stableHash(remoteUrl)` 的十六进制（无扩展名、无图标名），而
     * [imageLogKindOf] 对本地文件回退「取末段路径」，于是每张图标各得一个互不相同的内容哈希当类型——
     * 实机表现是 8 个服务器图标裂成 8 棵各含 1 条的日志树，标签还是一串无意义字符。
     */
    @Test
    fun localIconFileNamesYieldPerFileMeaninglessKinds() {
        val a = imageLogKindOf("file:///C:/cache/icon-pack-9f2/gen-1/773a40051c2639c2")
        val b = imageLogKindOf("file:///C:/cache/icon-pack-9f2/gen-1/fae0b48d5fcf233b")

        assertEquals("773a40051c2639c2", a)
        assertNotEquals(a, b, "URL 派生的类型逐文件不同，正是它把一批图标裂成一图一树")
    }

    @Test
    fun stableIconKindKeysGroupTheWholeBatchTogether() {
        // 调用点给出稳定 key 后，同一批图标共用一个类型 → 同一棵日志树。
        assertEquals(ImageLogScope.KindServerIcon, ImageLogScope.KindServerIcon)
        assertNotEquals(
            ImageLogScope.KindServerIcon,
            ImageLogScope.KindIconPack,
            "服务器图标与图标包浏览是两类用途，不应合成一棵树",
        )
    }

    @Test
    fun iconKindKeysAreLocalizedForDisplay() = runTest {
        // 数据层只存稳定 key，文案在展示侧解析（AGENTS 全局 i18n 前提）。
        assertEquals("服务器图标", resolveImageLogKindLabel(ImageLogScope.KindServerIcon, AppDisplayLanguage.SimplifiedChinese))
        assertEquals("图标包", resolveImageLogKindLabel(ImageLogScope.KindIconPack, AppDisplayLanguage.SimplifiedChinese))
    }

    @Test
    fun embyKindsAndUnknownKeysPassThroughUnchanged() = runTest {
        // Emby 类型本身可读，不需要映射；未知 key 按原样返回而非吞成「未知类型」——新增类型忘记补映射时
        // 露出内部 key 能被一眼发现（与 logPageLabel 同一取舍）。
        assertEquals("Images/Primary", resolveImageLogKindLabel("Images/Primary", AppDisplayLanguage.SimplifiedChinese))
        assertEquals("icon.future", resolveImageLogKindLabel("icon.future", AppDisplayLanguage.SimplifiedChinese))
    }
}
