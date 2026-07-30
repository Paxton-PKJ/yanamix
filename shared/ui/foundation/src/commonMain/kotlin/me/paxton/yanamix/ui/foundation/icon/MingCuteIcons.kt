package me.paxton.yanamix.ui.foundation.icon

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/**
 * Project-local vectors sourced from MingCute Icons.
 *
 * Source revision:
 * https://github.com/mingcute-design/mingcute-icons/tree/490ddfc916056b847d1b3b011de1a8efb7670adf
 * License: Apache-2.0
 * https://github.com/mingcute-design/mingcute-icons/blob/490ddfc916056b847d1b3b011de1a8efb7670adf/LICENSE
 */
object MingCuteIcons {
    /**
     * MingCute `danmaku_line`.
     *
     * Source revision:
     * https://github.com/mingcute-design/mingcute-icons/blob/490ddfc916056b847d1b3b011de1a8efb7670adf/svg/media/danmaku_line.svg
     */
    val DanmakuLine: ImageVector by lazy {
        mingCuteIcon(name = "MingCuteDanmakuLine", pathData = DanmakuLinePathData)
    }

    /**
     * MingCute `danmaku_fill`.
     *
     * Source revision:
     * https://github.com/mingcute-design/mingcute-icons/blob/490ddfc916056b847d1b3b011de1a8efb7670adf/svg/media/danmaku_fill.svg
     */
    val DanmakuFill: ImageVector by lazy {
        mingCuteIcon(
            name = "MingCuteDanmakuFill",
            pathData = DanmakuFillPathData,
            pathFillType = PathFillType.EvenOdd,
        )
    }

    /**
     * MingCute `danmaku_off_fill`.
     *
     * Source revision:
     * https://github.com/mingcute-design/mingcute-icons/blob/490ddfc916056b847d1b3b011de1a8efb7670adf/svg/media/danmaku_off_fill.svg
     */
    val DanmakuOffFill: ImageVector by lazy {
        mingCuteIcon(
            name = "MingCuteDanmakuOffFill",
            pathData = DanmakuOffFillPathData,
            pathFillType = PathFillType.EvenOdd,
        )
    }

    /**
     * MingCute `danmaku_on_fill`.
     *
     * Source revision:
     * https://github.com/mingcute-design/mingcute-icons/blob/490ddfc916056b847d1b3b011de1a8efb7670adf/svg/media/danmaku_on_fill.svg
     */
    val DanmakuOnFill: ImageVector by lazy {
        mingCuteIcon(
            name = "MingCuteDanmakuOnFill",
            pathData = DanmakuOnFillPathData,
            pathFillType = PathFillType.EvenOdd,
        )
    }

    /**
     * MingCute `file_line`.
     *
     * Source revision:
     * https://github.com/mingcute-design/mingcute-icons/blob/490ddfc916056b847d1b3b011de1a8efb7670adf/svg/file/file_line.svg
     */
    val FileLine: ImageVector by lazy {
        mingCuteIcon(name = "MingCuteFileLine", pathData = FileLinePathData)
    }

    /**
     * MingCute `information_line`.
     *
     * Source revision:
     * https://github.com/mingcute-design/mingcute-icons/blob/490ddfc916056b847d1b3b011de1a8efb7670adf/svg/system/information_line.svg
     */
    val InformationLine: ImageVector by lazy {
        mingCuteIcon(name = "MingCuteInformationLine", pathData = InformationLinePathData)
    }

    /**
     * MingCute `bug_line`.
     *
     * Source revision:
     * https://github.com/mingcute-design/mingcute-icons/blob/490ddfc916056b847d1b3b011de1a8efb7670adf/svg/development/bug_line.svg
     */
    val BugLine: ImageVector by lazy {
        mingCuteIcon(name = "MingCuteBugLine", pathData = BugLinePathData)
    }
}

private fun mingCuteIcon(
    name: String,
    pathData: String,
    pathFillType: PathFillType = PathFillType.NonZero,
): ImageVector = ImageVector.Builder(
    name = name,
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    addPath(
        pathData = PathParser().parsePathString(pathData).toNodes(),
        pathFillType = pathFillType,
        fill = SolidColor(Color.Black),
    )
}.build()

private val DanmakuLinePathData = """
    M9 12a1 1 0 0 1 .117 1.993L9 14H4v1a1 1 0 0 0 .883.993L5 16h1.5a1.5 1.5 0 0 1 1.493 1.356L8 17.5v.5l2.133-1.6a2 2 0 0 1 1.016-.391l.184-.009H18a1 1 0 0 0 .993-.883L19 15v-3h2v3a3 3 0 0 1-2.824 2.995L18 18h-6.667L8 20.5c-.791.593-1.906.075-1.994-.879L6 19.5V18H5a3 3 0 0 1-2.995-2.824L2 15v-2a1 1 0 0 1 .883-.993L3 12z
    m6 0a1 1 0 0 1 .117 1.993L15 14h-2a1 1 0 0 1-.117-1.993L13 12z
    M7 8a1 1 0 0 1 .117 1.993L7 10H5a1 1 0 0 1-.117-1.993L5 8z
    m12 0 .117.007a1 1 0 0 1 0 1.986L19 10h-8a1 1 0 0 1-.117-1.993L11 8z
    m-1-5a3 3 0 0 1 2.995 2.824L21 6v2h-2V6a1 1 0 0 0-.883-.993L18 5H5a1 1 0 0 0-.993.883L4 6v2H2V6a3 3 0 0 1 2.824-2.995L5 3z
""".trimIndent()

private val DanmakuFillPathData = """
    M5 3a3 3 0 0 0-3 3v9a3 3 0 0 0 3 3h1v1.5c0 1.03 1.176 1.618 2 1l3.333-2.5H18a3 3 0 0 0 3-3V6a3 3 0 0 0-3-3z
    M2 13a1 1 0 0 0 1 1h6a1 1 0 1 0 0-2H3a1 1 0 0 0-1 1
    m3-6a1 1 0 0 0 0 2h2a1 1 0 0 0 0-2z
    m6 0a1 1 0 1 0 0 2h8a1 1 0 1 0 0-2z
    m2 5a1 1 0 1 0 0 2h2a1 1 0 1 0 0-2z
""".trimIndent()

private val DanmakuOffFillPathData = """
    M17.5 12a4.5 4.5 0 1 1 0 9 4.5 4.5 0 0 1 0-9
    m.5-9a3 3 0 0 1 3 3v4.437a7 7 0 0 0-10.232 7.988L8 20.5c-.824.618-2 .03-2-1V18H5a3 3 0 0 1-3-3V6a3 3 0 0 1 3-3z
    m-2.828 12.586a2.5 2.5 0 0 0 3.241 3.241z
    M17.5 14c-.322 0-.63.061-.914.172l3.242 3.242A2.5 2.5 0 0 0 17.5 14
    M9 12H3a1 1 0 1 0 0 2h6a1 1 0 1 0 0-2
    M7 7H5a1 1 0 0 0-.117 1.993L5 9h2a1 1 0 0 0 .117-1.993z
    m12 0h-8a1 1 0 0 0-.117 1.993L11 9h8a1 1 0 0 0 .117-1.993z
""".trimIndent()

private val DanmakuOnFillPathData = """
    M18 3a3 3 0 0 1 2.995 2.824L21 6v3.762a3.498 3.498 0 0 0-3.026.795l-.167.156-2.121 2.121a3.5 3.5 0 0 0-5.088 4.803l.141.15.377.376L8 20.5c-.791.593-1.906.075-1.994-.879L6 19.5V18H5a3 3 0 0 1-2.995-2.824L2 15V6a3 3 0 0 1 2.824-2.995L5 3z
    m1.575 9.48a1 1 0 0 1 1.497 1.32l-.083.095-4.596 4.596a1 1 0 0 1-1.32.083l-.094-.083-2.472-2.472a1 1 0 0 1 1.32-1.497l.094.083 1.765 1.765z
    M9 12H3a1 1 0 0 0-.117 1.993L3 14h6a1 1 0 0 0 .117-1.993z
    M7 7H5a1 1 0 0 0 0 2h2a1 1 0 0 0 0-2
    m12 0h-8a1 1 0 1 0 0 2h8a1 1 0 1 0 0-2
""".trimIndent()

private val FileLinePathData = """
    M14.414 2a2 2 0 0 1 1.414.586l3.586 3.586A2 2 0 0 1 20 7.586V20a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2zM18 8h-4V4H6v16h12z
""".trimIndent()

private val InformationLinePathData = """
    M12 2c5.523 0 10 4.477 10 10s-4.477 10-10 10S2 17.523 2 12 6.477 2 12 2m0 2a8 8 0 1 0 0 16 8 8 0 0 0 0-16m0 7a1 1 0 0 1 1 1v4a1 1 0 1 1-2 0v-4a1 1 0 0 1 1-1m0-4a1 1 0 1 1 0 2 1 1 0 0 1 0-2
""".trimIndent()

private val BugLinePathData = """
    M17.562 5.354A7 7 0 0 1 19 10h2v2h-2.07a7.002 7.002 0 0 1-13.86 0H3v-2h2a7 7 0 0 1 1.438-4.646L5 4.415V1h2v2h2.535C10.17 2.385 11.049 2 12 2s1.83.385 2.465.999H17V1h2v3.415z
    M7 10.001a5 5 0 0 0 10 0zm0 0h10m-1-2.001a5 5 0 0 0-8 0zm-4 8v4h2v-3.1a7 7 0 0 0 2 .1v3h2v-3.17a7 7 0 0 0 2-.34V20h2v-4.339a7.002 7.002 0 0 0 2-1.238V20h2v-7.171a7 7 0 0 0-1-1.828z
""".trimIndent()

