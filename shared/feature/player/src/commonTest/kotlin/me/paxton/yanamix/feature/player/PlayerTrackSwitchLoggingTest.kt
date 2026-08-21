package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.ui.PlayerTrackKind
import me.paxton.yanamix.videoplayer.ui.PlayerTrackSwitch

class PlayerTrackSwitchLoggingTest {
    @Test
    fun successfulAudioSwitchRecordsLabelAndDatasourceId() {
        val message = playerTrackSwitchLogMessage(
            switch(PlayerTrackKind.Audio, trackId = "2", trackLabel = "日语 AAC 2.0"),
        )

        assertEquals("切换音频轨: 日语 AAC 2.0 (id=2)", message)
    }

    @Test
    fun successIsInfoAndFailureIsWarningBecausePlaybackContinuesOnTheOldTrack() {
        assertEquals(
            LogLevel.Info,
            playerTrackSwitchLogLevel(switch(PlayerTrackKind.Audio, "2", "日语")),
        )
        assertEquals(
            LogLevel.Warning,
            playerTrackSwitchLogLevel(
                switch(PlayerTrackKind.Audio, "2", "日语", PlayerError.InvalidState("boom")),
            ),
        )
    }

    @Test
    fun failureCarriesTheEngineReasonThatRunCommandOtherwiseSwallows() {
        // 这条把被修的缺陷本身钉成断言：runCommand 原先只把 PlayerError 塞进 commandError 给 UI 显示，
        // 引擎拒绝选轨（ADR-0028 的 id 空间问题即属此类）在应用日志里一个字都不留。
        val message = playerTrackSwitchLogMessage(
            switch(
                PlayerTrackKind.Audio,
                trackId = "abc",
                trackLabel = "日语",
                error = PlayerError.BackendFailure("Audio track abc is not available in the current source."),
            ),
        )

        assertEquals(
            "切换音频轨失败: 日语 (id=abc) — Audio track abc is not available in the current source.",
            message,
        )
    }

    @Test
    fun subtitleOffIsWordedAsTurningSubtitlesOffNotAsSwitchingToATrack() {
        val message = playerTrackSwitchLogMessage(
            switch(PlayerTrackKind.Subtitle, trackId = null, trackLabel = null),
        )

        assertEquals("关闭字幕", message)
        assertTrue("切换字幕轨" !in message)
    }

    @Test
    fun subtitleOffFailureStillReportsTheReasonWithoutInventingATarget() {
        val message = playerTrackSwitchLogMessage(
            switch(
                PlayerTrackKind.Subtitle,
                trackId = null,
                trackLabel = null,
                error = PlayerError.BackendFailure("mpv rejected subtitle selection."),
            ),
        )

        assertEquals("关闭字幕失败 — mpv rejected subtitle selection.", message)
    }

    @Test
    fun eachTrackKindIsDistinguishableInTheMessage() {
        // 三类选轨共用一个插槽，若动作词不区分，日志里就分不出用户改的是哪一路。
        val messages = listOf(
            PlayerTrackKind.Video to "1",
            PlayerTrackKind.Audio to "2",
            PlayerTrackKind.Subtitle to "3",
        ).map { (kind, id) -> playerTrackSwitchLogMessage(switch(kind, id, "轨 $id")) }

        assertEquals(messages.size, messages.distinct().size)
        assertTrue(messages.any { "视频轨" in it })
        assertTrue(messages.any { "音频轨" in it })
        assertTrue(messages.any { "字幕轨" in it })
    }

    private fun switch(
        kind: PlayerTrackKind,
        trackId: String?,
        trackLabel: String?,
        error: PlayerError? = null,
    ) = PlayerTrackSwitch(kind = kind, trackId = trackId, trackLabel = trackLabel, error = error)
}
