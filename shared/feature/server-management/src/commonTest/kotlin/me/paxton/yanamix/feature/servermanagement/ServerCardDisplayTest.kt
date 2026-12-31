package me.paxton.yanamix.feature.servermanagement

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerConnectionLine
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

class ServerCardDisplayTest {
    private val strings = ServerCardStatusStrings(
        aggregation = "聚合",
        pinned = "钉住",
        showUsername = "显示用户名",
        showLastPlayed = "显示上次观看时间",
        signedOut = "未登录",
        loginExpired = "登录失效",
        lastPlayedDays = { "${it}天前" },
        movies = "电影数量",
        series = "剧集数量",
        type = { type -> when (type) { ServerType.Emby -> "Emby"; ServerType.Jellyfin -> "Jellyfin"; else -> "未知" } },
        alternateLines = { "另有 ${it} 条备选线路" },
    )

    @Test
    fun summaryOnlyUsesCompactManagementStatuses() {
        val server = ServerProfile(
            id = ServerId("server-a"), name = "家庭服", type = ServerType.Emby,
            baseUrl = "https://example.test", loggedIn = true, pinnedToSidebar = true,
            participatesInAggregation = true,
            alternateLines = listOf(ServerConnectionLine("备用", "https://backup.test")),
        )

        val summary = serverCardSummary(server, strings)

        assertEquals("聚合 · 钉住 · 另有 1 条备选线路", summary)
        assertFalse("当前" in summary)
        assertFalse("登录" in summary)
        assertFalse("类型" in summary)
        assertFalse(server.baseUrl in summary)
    }

    @Test
    fun labelsExcludeInactiveStatusesInsteadOfInventingText() {
        val server = ServerProfile(
            id = ServerId("server-b"), name = "备用服", type = ServerType.Emby,
            baseUrl = "https://example.test", loggedIn = false,
        )

        assertTrue(serverCardLabels(server, strings).isEmpty())
        assertEquals("", serverCardSummary(server, strings))
    }

    @Test
    fun embyAndJellyfinSubtitlesAppendVersionWhileOtherTypesDoNot() {
        val emby = ServerProfile(ServerId("emby"), "Emby", "https://e", ServerType.Emby, serverVersion = "4.8.11.0")
        val jellyfin = ServerProfile(ServerId("jellyfin"), "Jellyfin", "https://j", ServerType.Jellyfin, serverVersion = "10.10.7")
        val webDav = ServerProfile(ServerId("webdav"), "WebDAV", "https://w", ServerType.WebDav, serverVersion = "1.2.3")

        assertEquals("Emby · 4.8.11.0", serverTypeSubtitle(emby, strings))
        assertEquals("Jellyfin · 10.10.7", serverTypeSubtitle(jellyfin, strings))
        assertEquals("未知", serverTypeSubtitle(webDav, strings))
        assertEquals("Emby", serverTypeSubtitle(emby.copy(serverVersion = "  "), strings))
    }

    @Test
    fun cardTagItemsPlaceSystemTagsBeforeUsersWithoutChangingTheirKinds() {
        val server = ServerProfile(
            id = ServerId("server-tags"),
            name = "Tags",
            baseUrl = "https://tags",
            customTags = listOf("家庭", "4K"),
            pinnedToSidebar = true,
            participatesInAggregation = true,
        )

        assertEquals(
            listOf(
                ServerCardTagItem.System("聚合"),
                ServerCardTagItem.System("钉住"),
                ServerCardTagItem.User("家庭"),
                ServerCardTagItem.User("4K"),
            ),
            serverCardTagItems(server, strings),
        )
        assertEquals(listOf("家庭", "4K"), server.customTags)
    }

    @Test
    fun localizedTypeMappingHasNoTypePrefix() = runTest {
        val localized = resolveServerCardStatusStrings()

        ServerType.entries.forEach { type ->
            assertFalse(localized.type(type).startsWith("类型"))
            assertFalse(localized.type(type).startsWith("Type"))
        }
    }

    @Test
    fun lastPlayedTextOnlyUsesWholeDaysAndHidesUnavailableValues() = runTest {
        val now = kotlin.time.Instant.parse("2026-07-12T12:00:00Z")
        val englishStrings = resolveServerCardStatusStrings(AppDisplayLanguage.English)
        val zhStrings = resolveServerCardStatusStrings(AppDisplayLanguage.SimplifiedChinese)

        assertEquals(
            "3天前",
            serverCardLastPlayedText(
                ServerCardFieldState.Ready(kotlin.time.Instant.parse("2026-07-09T11:59:59Z")),
                now,
                zhStrings,
            ),
        )
        assertEquals(
            "0天前",
            serverCardLastPlayedText(
                ServerCardFieldState.Ready(kotlin.time.Instant.parse("2026-07-12T11:00:00Z")),
                now,
                zhStrings,
            ),
        )
        // 未来时间（服务端/客户端时钟偏差）按 0 天显示（ADR-0042 v1.4）。
        assertEquals(
            "0天前",
            serverCardLastPlayedText(
                ServerCardFieldState.Ready(kotlin.time.Instant.parse("2026-07-13T12:00:00Z")),
                now,
                zhStrings,
            ),
        )
        // 跨午夜未满一天（昨天 23:55 到今天 00:05）：仍按整天数显示 0天前 / 0d ago，不误标为「今天」。
        val afterMidnight = kotlin.time.Instant.parse("2026-07-12T00:05:00Z")
        val beforeMidnight = kotlin.time.Instant.parse("2026-07-11T23:55:00Z")
        assertEquals(
            "0天前",
            serverCardLastPlayedText(
                ServerCardFieldState.Ready(beforeMidnight),
                afterMidnight,
                zhStrings,
            ),
        )
        assertEquals(
            "0d ago",
            serverCardLastPlayedText(
                ServerCardFieldState.Ready(beforeMidnight),
                afterMidnight,
                englishStrings,
            ),
        )
        // 恰满一天（整 24 小时）：显示 1天前 / 1d ago。
        assertEquals(
            "1天前",
            serverCardLastPlayedText(
                ServerCardFieldState.Ready(kotlin.time.Instant.parse("2026-07-11T12:00:00Z")),
                now,
                zhStrings,
            ),
        )
        assertEquals(
            "1d ago",
            serverCardLastPlayedText(
                ServerCardFieldState.Ready(kotlin.time.Instant.parse("2026-07-11T12:00:00Z")),
                now,
                englishStrings,
            ),
        )
        assertEquals(
            "0d ago",
            serverCardLastPlayedText(
                ServerCardFieldState.Ready(kotlin.time.Instant.parse("2026-07-12T11:00:00Z")),
                now,
                englishStrings,
            ),
        )
        assertEquals(
            "0d ago",
            serverCardLastPlayedText(
                ServerCardFieldState.Ready(kotlin.time.Instant.parse("2026-07-13T12:00:00Z")),
                now,
                englishStrings,
            ),
        )
        assertEquals(
            "3d ago",
            serverCardLastPlayedText(
                ServerCardFieldState.Ready(kotlin.time.Instant.parse("2026-07-09T11:59:59Z")),
                now,
                englishStrings,
            ),
        )
        assertEquals(null, serverCardLastPlayedText(ServerCardFieldState.Ready(null), now, strings))
        assertEquals(null, serverCardLastPlayedText(ServerCardFieldState.Loading, now, strings))
    }

    @Test
    fun collectionCountsFormatLargeNumbersWithLocaleGrouping() {
        val counts = ServerCardFieldState.Ready(
            ServerCardCollectionCounts(movieCount = 1234, seriesCount = 56789),
        )
        assertEquals("1,234", serverCardMovieCountText(counts, AppDisplayLanguage.English))
        assertEquals("56,789", serverCardSeriesCountText(counts, AppDisplayLanguage.English))
        assertEquals("1.234", serverCardMovieCountText(counts, AppDisplayLanguage.German))
        assertEquals("56.789", serverCardSeriesCountText(counts, AppDisplayLanguage.German))
    }

    @Test
    fun gridMetadataPlacesLastPlayedAfterUsernameWithSeparator() {
        val now = kotlin.time.Instant.parse("2026-07-12T12:00:00Z")
        val server = ServerProfile(
            id = ServerId("metadata"),
            name = "Metadata",
            baseUrl = "https://metadata",
            loggedIn = true,
        )
        val details = ServerCardDetails(
            username = ServerCardFieldState.Ready("noxtap"),
            lastPlayedDate = ServerCardFieldState.Ready(
                kotlin.time.Instant.parse("2026-07-09T11:59:59Z"),
            ),
        )

        assertEquals(
            ServerGridCardMetadataPresentation(showSessionDot = true, text = "noxtap | 3天前"),
            serverGridCardMetadataPresentation(server, details, true, true, now, strings),
        )
        assertEquals(
            ServerGridCardMetadataPresentation(showSessionDot = true, text = "noxtap"),
            serverGridCardMetadataPresentation(server, details, true, false, now, strings),
        )
        assertEquals(
            ServerGridCardMetadataPresentation(showSessionDot = false, text = "3天前"),
            serverGridCardMetadataPresentation(server, details, false, true, now, strings),
        )
        assertEquals(
            ServerGridCardMetadataPresentation(showSessionDot = true, text = "未登录", sessionBlocked = true),
            serverGridCardMetadataPresentation(server.copy(loggedIn = false), details, true, true, now, strings),
        )
    }

    @Test
    fun gridMetadataShowsLoginExpiredForBlockedServer() {
        val server = ServerProfile(
            id = ServerId("blocked"),
            name = "Blocked",
            baseUrl = "https://blocked",
            loggedIn = true,
        )
        val details = ServerCardDetails(username = ServerCardFieldState.Ready("noxtap"))

        assertEquals(
            ServerGridCardMetadataPresentation(showSessionDot = true, text = "登录失效", sessionBlocked = true),
            serverGridCardMetadataPresentation(server, details, true, false, kotlin.time.Instant.parse("2026-07-12T12:00:00Z"), strings, blocked = true),
        )
    }

    @Test
    fun gridMetadataShowsAuthenticatedUsernameWithoutBlockedMarker() {
        val server = ServerProfile(
            id = ServerId("authenticated"),
            name = "Authenticated",
            baseUrl = "https://authenticated",
            loggedIn = true,
        )
        val details = ServerCardDetails(username = ServerCardFieldState.Ready("noxtap"))

        assertEquals(
            ServerGridCardMetadataPresentation(showSessionDot = true, text = "noxtap"),
            serverGridCardMetadataPresentation(
                server = server,
                details = details,
                usernameVisible = true,
                lastPlayedVisible = false,
                now = kotlin.time.Instant.parse("2026-07-12T12:00:00Z"),
                strings = strings,
                blocked = false,
            ),
        )
    }

    @Test
    fun tagSubmissionTrimsEdgesPreservesInternalSpacesAndAppendsWithoutTruncation() {
        val existing = (1..40).map { "标签 $it" }

        val result = resolveTagSubmission("  家庭  影院  ", existing)

        assertEquals(TagSubmission.Added(existing + "家庭  影院"), result)
    }

    @Test
    fun tagSubmissionRejectsBlankAndReportsExactDuplicateIndex() {
        val existing = listOf("家庭", "4K", "儿童")

        assertEquals(TagSubmission.Empty, resolveTagSubmission("   ", existing))
        assertEquals(TagSubmission.Duplicate(1), resolveTagSubmission("  4K  ", existing))
    }

    @Test
    fun tagEditorFlowKeepsSystemsFirstUsersInOrderAndInputLast() {
        val systemTags = listOf("聚合", "钉住")
        val userTags = listOf("家庭", "4K")

        assertEquals(
            listOf(
                ServerTagEditorFlowItem.System("聚合"),
                ServerTagEditorFlowItem.System("钉住"),
                ServerTagEditorFlowItem.User("家庭"),
                ServerTagEditorFlowItem.User("4K"),
                ServerTagEditorFlowItem.Input,
            ),
            serverTagEditorFlowItems(systemTags, userTags),
        )

        val added = resolveTagSubmission("儿童", userTags) as TagSubmission.Added
        assertEquals(
            listOf(
                ServerTagEditorFlowItem.System("聚合"),
                ServerTagEditorFlowItem.System("钉住"),
                ServerTagEditorFlowItem.User("家庭"),
                ServerTagEditorFlowItem.User("4K"),
                ServerTagEditorFlowItem.User("儿童"),
                ServerTagEditorFlowItem.Input,
            ),
            serverTagEditorFlowItems(systemTags, added.tags),
        )
    }

    @Test
    fun moveTagPreservesEveryTagAndUsesRequestedTwoDimensionalTargetIndex() {
        val tags = listOf("家庭", "4K", "儿童", "备用")

        assertEquals(listOf("家庭", "儿童", "备用", "4K"), moveTag(tags, fromIndex = 1, toIndex = 3))
        assertEquals(listOf("备用", "家庭", "4K", "儿童"), moveTag(tags, fromIndex = 3, toIndex = 0))
        assertEquals(tags, moveTag(tags, fromIndex = 2, toIndex = 2))
    }

    @Test
    fun tagDragOutsideFlowStillTargetsNearestUserTag() {
        val tags = listOf("家庭", "4K", "儿童")
        val bounds = mapOf(
            "家庭" to Rect(0f, 0f, 60f, 32f),
            "4K" to Rect(66f, 0f, 108f, 32f),
            "儿童" to Rect(0f, 38f, 60f, 70f),
        )

        assertEquals(0, tagReorderTargetIndex(tags, bounds, Offset(-120f, -80f)))
        assertEquals(2, tagReorderTargetIndex(tags, bounds, Offset(30f, 460f)))
    }

    @Test
    fun frozenDragSlotsDoNotReverseTheReorderOnTheNextPointerFrame() {
        val slots = listOf(
            Rect(0f, 0f, 60f, 32f),
            Rect(66f, 0f, 108f, 32f),
            Rect(114f, 0f, 174f, 32f),
        )
        val dragCenter = slots[1].center

        val firstFrame = moveTagToFrozenSlot(listOf("家庭", "4K", "儿童"), "家庭", slots, dragCenter)
        val nextFrame = moveTagToFrozenSlot(firstFrame, "家庭", slots, dragCenter)

        assertEquals(listOf("4K", "家庭", "儿童"), firstFrame)
        assertEquals(firstFrame, nextFrame)
    }

    @Test
    fun remainingTagCountIsAccurateAndNeverNegative() {
        assertEquals(4, remainingTagCount(totalItemCount = 7, shownItemCount = 3))
        assertEquals(0, remainingTagCount(totalItemCount = 3, shownItemCount = 3))
        assertEquals(0, remainingTagCount(totalItemCount = 2, shownItemCount = 3))
    }

    @Test
    fun listInformationColumnKeepsItsPreferredWidthUntilTheLayoutBecomesNarrow() {
        assertEquals(
            140,
            serverListInformationColumnWidth(
                containerWidth = 600,
                preferredWidth = 140,
            ),
        )
        assertEquals(
            117,
            serverListInformationColumnWidth(
                containerWidth = 180,
                preferredWidth = 140,
            ),
        )
    }

    @Test
    fun listInformationColumnUsesTheExistingCompactWidthBaseline() {
        assertEquals(140.dp, ServerListInformationColumnWidth)
    }

    @Test
    fun listCollectionCountsArePlacedAtTheBottomOfTheInformationColumn() {
        assertEquals(
            60,
            serverListBottomAlignedY(
                containerHeight = 72,
                contentHeight = 16,
                visualBottomOffset = 4,
            ),
        )
    }

    @Test
    fun listTagColumnOnlyCompressesAfterTheTrailingSpaceReachesItsReserve() {
        assertEquals(
            280,
            serverListTagColumnWidth(
                containerWidth = 600,
                informationWidth = 140,
                columnSpacing = 4,
                endSpacing = 4,
                preferredWidth = 280,
            ),
        )
        assertEquals(
            280,
            serverListTagColumnWidth(
                containerWidth = 428,
                informationWidth = 140,
                columnSpacing = 4,
                endSpacing = 4,
                preferredWidth = 280,
            ),
        )
        assertEquals(
            279,
            serverListTagColumnWidth(
                containerWidth = 427,
                informationWidth = 140,
                columnSpacing = 4,
                endSpacing = 4,
                preferredWidth = 280,
            ),
        )
    }

    @Test
    fun nonReadyAndUnknownCountsUseDashWhileReadyZeroUsesZero() {
        val failure = ServerCardFieldState.Failure(
            DomainResult.Failure(DomainError.ExternalFailure("failed")),
        )
        val unknown = ServerCardFieldState.Ready(ServerCardCollectionCounts(null, null))
        val zero = ServerCardFieldState.Ready(ServerCardCollectionCounts(0, 0))

        listOf(
            ServerCardFieldState.NotRequested,
            ServerCardFieldState.Loading,
            failure,
            unknown,
        ).forEach { state ->
            assertEquals("—", serverCardMovieCountText(state))
            assertEquals("—", serverCardSeriesCountText(state))
        }
        assertEquals("0", serverCardMovieCountText(zero))
        assertEquals("0", serverCardSeriesCountText(zero))
    }
}
