package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import org.junit.Rule
import org.junit.Test

class ServerLocaleLayoutDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val zhHansStrings = ServerCardStatusStrings(
        aggregation = "聚合",
        pinned = "钉住",
        showUsername = "显示用户名",
        showLastPlayed = "显示上次观看时间",
        signedOut = "未登录",
        loginExpired = "登录失效",
        lastPlayedDays = { days -> "${days}天前" },
        movies = "电影数量",
        series = "剧集数量",
        type = { type ->
            when (type) {
                ServerType.Emby -> "Emby"
                ServerType.Jellyfin -> "Jellyfin"
                ServerType.WebDav -> "WebDAV"
                ServerType.Local -> "本地媒体"
                ServerType.Unknown -> "未知"
            }
        },
        alternateLines = { "另有 ${it} 条备选线路" },
    )

    private val englishStrings = ServerCardStatusStrings(
        aggregation = "Aggregate",
        pinned = "Pinned",
        showUsername = "Show username",
        showLastPlayed = "Show last watched",
        signedOut = "Signed out",
        loginExpired = "Login expired",
        lastPlayedDays = { days -> "$days days ago" },
        movies = "Movie count",
        series = "Series count",
        type = { "Emby" },
        alternateLines = { "$it alternate lines" },
    )

    @Test
    fun serverListCardColumnsPreservesZhHans140dpBaselineAnd212dpTagsAt360dp() {
        val shortServer = ServerProfile(
            id = ServerId("zh-1"),
            name = "家庭服",
            baseUrl = "https://home.example.test",
            type = ServerType.Emby,
            serverVersion = "4.8.11.0",
            loggedIn = true,
            participatesInAggregation = true,
            pinnedToSidebar = true,
            customTags = listOf("家庭", "4K"),
        )
        val longServer = ServerProfile(
            id = ServerId("zh-2"),
            name = "备用超长名称影音媒体服务器节点",
            baseUrl = "https://backup.example.test",
            type = ServerType.Jellyfin,
            serverVersion = "10.10.7",
            loggedIn = true,
            participatesInAggregation = true,
            customTags = listOf("儿童", "动漫"),
        )
        val shortDetails = ServerCardDetails(
            username = ServerCardFieldState.Ready("小王"),
            lastPlayedDate = ServerCardFieldState.Ready(Clock.System.now() - 3.days),
            collectionCounts = ServerCardFieldState.Ready(ServerCardCollectionCounts(movieCount = 12, seriesCount = 5)),
        )
        val longDetails = ServerCardDetails(
            username = ServerCardFieldState.Ready("long_username_2026"),
            lastPlayedDate = ServerCardFieldState.Ready(Clock.System.now() - 120.days),
            collectionCounts = ServerCardFieldState.Ready(ServerCardCollectionCounts(movieCount = 19491, seriesCount = 820)),
        )

        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Surface(modifier = Modifier.width(360.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        RealServerListCardColumnsSample(
                            tagPrefix = "card0",
                            server = shortServer,
                            details = shortDetails,
                            blocked = false,
                            strings = zhHansStrings,
                        )
                        RealServerListCardColumnsSample(
                            tagPrefix = "card1",
                            server = longServer,
                            details = longDetails,
                            blocked = false,
                            strings = zhHansStrings,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val info0 = composeRule.onNodeWithTag("card0-info").getUnclippedBoundsInRoot()
        val info1 = composeRule.onNodeWithTag("card1-info").getUnclippedBoundsInRoot()
        val counts0 = composeRule.onNodeWithTag("card0-counts").getUnclippedBoundsInRoot()
        val counts1 = composeRule.onNodeWithTag("card1-counts").getUnclippedBoundsInRoot()
        val tags0 = composeRule.onNodeWithTag("card0-tags").getUnclippedBoundsInRoot()
        val tags1 = composeRule.onNodeWithTag("card1-tags").getUnclippedBoundsInRoot()

        // 360dp 内容宽下：140dp 信息列 + 4dp 列间距 + 4dp 右侧留白 => 标签列保持 212dp 基线
        assertEquals(140.dp, info0.right - info0.left)
        assertEquals(140.dp, info1.right - info1.left)
        assertEquals(212.dp, tags0.right - tags0.left)
        assertEquals(212.dp, tags1.right - tags1.left)
        assertEquals(4.dp, tags0.left - info0.right)
        assertEquals(tags0.left, tags1.left, "同一列表各卡片标签起点必须一致")
        assertEquals(140.dp, counts0.right - counts0.left)
        assertEquals(140.dp, counts1.right - counts1.left)
        assertTrue(counts0.top >= info0.bottom, "数量行不得与信息区重叠: info=$info0 counts=$counts0")
        assertTrue(counts1.top >= info1.bottom, "数量行不得与信息区重叠: info=$info1 counts=$counts1")

        val movieIcons = composeRule.onAllNodesWithContentDescription(zhHansStrings.movies)
        val seriesIcons = composeRule.onAllNodesWithContentDescription(zhHansStrings.series)
        assertEquals(movieIcons[0].getUnclippedBoundsInRoot().left, movieIcons[1].getUnclippedBoundsInRoot().left)
        assertEquals(seriesIcons[0].getUnclippedBoundsInRoot().left, seriesIcons[1].getUnclippedBoundsInRoot().left)
        assertEquals(
            ServerListCollectionCountColumnWidth,
            seriesIcons[0].getUnclippedBoundsInRoot().left - movieIcons[0].getUnclippedBoundsInRoot().left,
        )
        maybeSaveScreenshot("server-list-card-columns-zh-hans-360dp.png")
    }

    @Test
    fun serverListCardColumnsBoundsLongUsernameAndAuthHintsWithoutShiftingTags() {
        val activeServer = ServerProfile(
            id = ServerId("auth-1"),
            name = "Ultra Long International Home Emby Server",
            baseUrl = "https://emby.example.test",
            type = ServerType.Emby,
            serverVersion = "4.8.11.0",
            loggedIn = true,
            participatesInAggregation = true,
            customTags = listOf("4K", "HDR"),
        )
        val expiredServer = activeServer.copy(id = ServerId("auth-2"), name = "Expired Server")
        val signedOutServer = activeServer.copy(id = ServerId("auth-3"), name = "Signed Out Server", loggedIn = false)
        val details = ServerCardDetails(
            username = ServerCardFieldState.Ready("extremely.long.username.account.2026"),
            lastPlayedDate = ServerCardFieldState.Ready(Clock.System.now() - 125.days),
            collectionCounts = ServerCardFieldState.Ready(ServerCardCollectionCounts(movieCount = 680, seriesCount = 1603)),
        )

        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Surface(modifier = Modifier.width(360.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        RealServerListCardColumnsSample(
                            tagPrefix = "active",
                            server = activeServer,
                            details = details,
                            blocked = false,
                            strings = englishStrings,
                        )
                        RealServerListCardColumnsSample(
                            tagPrefix = "expired",
                            server = expiredServer,
                            details = details,
                            blocked = true,
                            strings = englishStrings,
                        )
                        RealServerListCardColumnsSample(
                            tagPrefix = "signedout",
                            server = signedOutServer,
                            details = details,
                            blocked = false,
                            strings = englishStrings,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val prefixes = listOf("active", "expired", "signedout")
        val tagLefts = prefixes.map { prefix ->
            val info = composeRule.onNodeWithTag("$prefix-info").getUnclippedBoundsInRoot()
            val counts = composeRule.onNodeWithTag("$prefix-counts").getUnclippedBoundsInRoot()
            val tags = composeRule.onNodeWithTag("$prefix-tags").getUnclippedBoundsInRoot()
            assertEquals(140.dp, info.right - info.left, "$prefix 信息列宽应保持 140dp 基线")
            assertEquals(212.dp, tags.right - tags.left, "$prefix 标签列宽在 360dp 下应保持 212dp")
            assertEquals(4.dp, tags.left - info.right, "$prefix 信息列与标签列间距应保持 4dp")
            assertTrue(counts.right <= info.right, "$prefix 数量列不得越过信息列右边界: counts=$counts info=$info")
            assertTrue(counts.top >= info.bottom, "$prefix 数量列不得与信息区纵向重叠: counts=$counts info=$info")
            tags.left
        }
        assertEquals(tagLefts[0], tagLefts[1])
        assertEquals(tagLefts[1], tagLefts[2])

        val expiredAuthBounds = composeRule.onNodeWithText("Login expired | 125 days ago")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val expiredInfoBounds = composeRule.onNodeWithTag("expired-info").getUnclippedBoundsInRoot()
        assertTrue(
            expiredAuthBounds.right <= expiredInfoBounds.right,
            "认证失效提示不得越过信息列边界: auth=$expiredAuthBounds info=$expiredInfoBounds",
        )
        val signedOutAuthBounds = composeRule.onNodeWithText("Signed out")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val signedOutInfoBounds = composeRule.onNodeWithTag("signedout-info").getUnclippedBoundsInRoot()
        assertTrue(
            signedOutAuthBounds.right <= signedOutInfoBounds.right,
            "未登录提示不得越过信息列边界: auth=$signedOutAuthBounds info=$signedOutInfoBounds",
        )
    }

    @Test
    fun serverListCardColumnsHandlesLargeFontScaleWithoutOverlappingCountsOrTags() {
        val server = ServerProfile(
            id = ServerId("large-font"),
            name = "家庭超清影音服务器",
            baseUrl = "https://large.example.test",
            type = ServerType.Emby,
            serverVersion = "4.8.11.0",
            loggedIn = true,
            participatesInAggregation = true,
            pinnedToSidebar = true,
            customTags = listOf("家庭", "4K"),
        )
        val details = ServerCardDetails(
            username = ServerCardFieldState.Ready("very_long_username_account"),
            lastPlayedDate = ServerCardFieldState.Ready(Clock.System.now() - 12.days),
            collectionCounts = ServerCardFieldState.Ready(ServerCardCollectionCounts(movieCount = 19491, seriesCount = 820)),
        )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = 1.8f),
            ) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Surface(modifier = Modifier.width(360.dp)) {
                        RealServerListCardColumnsSample(
                            tagPrefix = "large",
                            server = server,
                            details = details,
                            blocked = false,
                            strings = zhHansStrings,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val info = composeRule.onNodeWithTag("large-info").getUnclippedBoundsInRoot()
        val counts = composeRule.onNodeWithTag("large-counts").getUnclippedBoundsInRoot()
        val tags = composeRule.onNodeWithTag("large-tags").getUnclippedBoundsInRoot()
        val movieText = composeRule.onNodeWithText(serverCardMovieCountText(details.collectionCounts))
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val seriesIcon = composeRule.onNodeWithContentDescription(zhHansStrings.series).getUnclippedBoundsInRoot()
        val seriesText = composeRule.onNodeWithText(serverCardSeriesCountText(details.collectionCounts))
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        assertEquals(140.dp, info.right - info.left)
        assertEquals(212.dp, tags.right - tags.left)
        assertEquals(4.dp, tags.left - info.right)
        assertTrue(
            counts.top >= info.bottom,
            "1.8x 大字号下数量行必须位于信息区下方而非重叠: info=$info counts=$counts",
        )
        assertTrue(
            movieText.right <= seriesIcon.left,
            "大字号下电影数量文本不得侵入剧集数量列: movieText=$movieText seriesIcon=$seriesIcon",
        )
        assertTrue(
            seriesText.right <= info.right,
            "大字号下剧集数量文本不得越过信息列边界侵入标签区: seriesText=$seriesText info=$info",
        )
        assertTrue(
            counts.right <= tags.left,
            "大字号下数量列不得与标签列重叠: counts=$counts tags=$tags",
        )
        maybeSaveScreenshot("server-list-card-columns-large-font.png")
    }

    @Test
    fun serverListCardColumnsMirrorsInformationCountsAndTagsInRtl() {
        val rtlStrings = ServerCardStatusStrings(
            aggregation = "تجميع",
            pinned = "مثبت",
            showUsername = "إظهار اسم المستخدم",
            showLastPlayed = "آخر مشاهدة",
            signedOut = "غير مسجل",
            loginExpired = "انتهت الجلسة",
            lastPlayedDays = { days -> "منذ $days يوم" },
            movies = "عدد الأفلام",
            series = "عدد المسلسلات",
            type = { "Emby" },
            alternateLines = { "$it خطوط بديلة" },
        )
        val server = ServerProfile(
            id = ServerId("rtl-1"),
            name = "خادم الوسائط المنزلي الطويل",
            baseUrl = "https://rtl.example.test",
            type = ServerType.Emby,
            serverVersion = "4.8.11.0",
            loggedIn = true,
            participatesInAggregation = true,
            pinnedToSidebar = true,
            customTags = listOf("عائلي", "4K"),
        )
        val details = ServerCardDetails(
            username = ServerCardFieldState.Ready("user_arabic_long_name"),
            lastPlayedDate = ServerCardFieldState.Ready(Clock.System.now() - 5.days),
            collectionCounts = ServerCardFieldState.Ready(ServerCardCollectionCounts(movieCount = 420, seriesCount = 88)),
        )

        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(colorScheme = DarkColorScheme) {
                    Surface(modifier = Modifier.width(360.dp).testTag("rtl-root")) {
                        RealServerListCardColumnsSample(
                            tagPrefix = "rtl",
                            server = server,
                            details = details,
                            blocked = false,
                            strings = rtlStrings,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val root = composeRule.onNodeWithTag("rtl-root").getUnclippedBoundsInRoot()
        val info = composeRule.onNodeWithTag("rtl-info").getUnclippedBoundsInRoot()
        val counts = composeRule.onNodeWithTag("rtl-counts").getUnclippedBoundsInRoot()
        val tags = composeRule.onNodeWithTag("rtl-tags").getUnclippedBoundsInRoot()
        val movieIcon = composeRule.onNodeWithContentDescription(rtlStrings.movies).getUnclippedBoundsInRoot()
        val seriesIcon = composeRule.onNodeWithContentDescription(rtlStrings.series).getUnclippedBoundsInRoot()

        assertEquals(140.dp, info.right - info.left)
        assertEquals(root.right, info.right, "RTL 下信息列应贴靠容器右侧")
        assertEquals(root.right, counts.right, "RTL 下数量列应贴靠容器右侧")
        assertEquals(212.dp, tags.right - tags.left)
        assertEquals(4.dp, info.left - tags.right, "RTL 下标签列应位于信息列左侧且间距 4dp")
        assertEquals(root.left + 4.dp, tags.left, "RTL 下标签列左侧应保留 4dp 尾间距")
        assertEquals(
            ServerListCollectionCountColumnWidth,
            movieIcon.right - seriesIcon.right,
            "RTL 下电影与剧集数量列应保持 70dp 镜像列宽",
        )
        assertTrue(counts.top >= info.bottom, "RTL 下数量列不得与信息区重叠: info=$info counts=$counts")
        maybeSaveScreenshot("server-list-card-columns-rtl.png")
    }

    @Composable
    private fun RealServerListCardColumnsSample(
        tagPrefix: String,
        server: ServerProfile,
        details: ServerCardDetails,
        blocked: Boolean,
        strings: ServerCardStatusStrings,
    ) {
        ServerListCardColumns(
            modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp),
            information = {
                Column(modifier = Modifier.testTag("$tagPrefix-info")) {
                    ServerCardIdentity(
                        server = server,
                        strings = strings,
                    )
                    Spacer(Modifier.height(4.dp))
                    ServerGridCardMetadataRow(
                        server = server,
                        details = details,
                        blocked = blocked,
                        usernameVisible = true,
                        lastPlayedVisible = true,
                        strings = strings,
                        modifier = Modifier,
                    )
                }
            },
            counts = {
                Box(modifier = Modifier.testTag("$tagPrefix-counts")) {
                    ServerCollectionCountsRow(
                        state = details.collectionCounts,
                        strings = strings,
                        layout = ServerCollectionCountsLayout.EqualColumns,
                    )
                }
            },
            tags = {
                Box(modifier = Modifier.fillMaxSize().testTag("$tagPrefix-tags")) {
                    ServerCardTagsPreview(
                        items = serverCardTagItems(server, strings),
                        onOverflowClick = {},
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(vertical = 4.dp)
                            .clipToBounds(),
                        compactLayout = true,
                        maxLines = Int.MAX_VALUE,
                    )
                }
            },
        )
    }

    @Test
    fun serverCardMetadataRowDisplaysAuthStateAndLastPlayedWithoutOverlap() {
        val loggedInServer = ServerProfile(
            id = ServerId("srv-1"),
            name = "Home Emby",
            baseUrl = "https://emby.example.test",
            type = ServerType.Emby,
            loggedIn = true,
        )
        val details = ServerCardDetails(
            username = ServerCardFieldState.Ready("long.username.account"),
            lastPlayedDate = ServerCardFieldState.Ready(Clock.System.now() - 125.days),
        )

        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Surface(modifier = Modifier.width(ServerListInformationColumnWidth + 32.dp).padding(16.dp)) {
                    Column(
                        modifier = Modifier.width(ServerListInformationColumnWidth),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(Modifier.testTag("metadata-active")) {
                            ServerCardMetadataRow(
                                server = loggedInServer,
                                details = details,
                                blocked = false,
                                usernameVisible = true,
                                lastPlayedVisible = true,
                                strings = englishStrings,
                            )
                        }
                        Box(Modifier.testTag("metadata-expired")) {
                            ServerCardMetadataRow(
                                server = loggedInServer,
                                details = details,
                                blocked = true,
                                usernameVisible = true,
                                lastPlayedVisible = true,
                                strings = englishStrings,
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val activeRowBounds = composeRule.onNodeWithTag("metadata-active").getUnclippedBoundsInRoot()
        val lastPlayedBounds = composeRule.onAllNodesWithText("125 days ago")[0]
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue(
            lastPlayedBounds.right <= activeRowBounds.right,
            "lastPlayed must stay within 140dp information column bounds: $lastPlayedBounds vs $activeRowBounds",
        )
        composeRule.onNodeWithText("Login expired").assertIsDisplayed()
        maybeSaveScreenshot("server-card-metadata-row.png")
    }

    @Test
    fun loginDialogPortFieldGrowsBeyond104dpOnDesktop() {
        composeRule.setContent {
            MaterialTheme(colorScheme = DarkColorScheme) {
                Box(Modifier.width(720.dp)) {
                    ServerLoginDialog(
                        title = "Add Server",
                        initialServerUrl = "https://example.test:8096",
                        initialServerName = "Home",
                        operation = ServerManagementOperation.Idle,
                        message = null,
                        confirmText = "Sign in",
                        onDismiss = {},
                        onDialogMessageCleared = {},
                        onTestConnection = {},
                        onLogin = { _, _, _, _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val portBounds = composeRule.onNodeWithText("端口").getUnclippedBoundsInRoot()
        val addressBounds = composeRule.onNodeWithText("服务器地址").getUnclippedBoundsInRoot()
        assertTrue(
            portBounds.left > addressBounds.right,
            "Port field must not overlap address field: address=$addressBounds port=$portBounds",
        )
        maybeSaveScreenshot("server-login-dialog-port.png", dialogTitle = "Add Server")
    }

    private fun maybeSaveScreenshot(fileName: String, dialogTitle: String? = null) {
        val dir = System.getenv("YANAMIX_SCREENSHOT_DIR") ?: return
        val targetNode = if (dialogTitle != null) {
            composeRule.onNode(isRoot() and hasAnyDescendant(hasText(dialogTitle)))
        } else {
            composeRule.onRoot()
        }
        val image = targetNode.captureToImage().toAwtImage()
        val output = File(dir, fileName)
        output.parentFile?.mkdirs()
        assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
    }
}
