package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertTrue

class ServerUserTagsPreviewDesktopTest {
    @Test
    fun addingTagsDoesNotAccessOverflowCountsDuringComposition() {
        val tags = mutableStateOf(listOf("已有标签"))
        val scene = ImageComposeScene(width = 240, height = 176) {
            MaterialTheme {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(240.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(listOf("server"), key = { it }) {
                        ServerCardTagsPreview(
                            items = tags.value.map(ServerCardTagItem::User),
                            onOverflowClick = {},
                            compactLayout = true,
                        )
                    }
                }
            }
        }
        try {
            scene.render()
            tags.value = (1..12).map { index -> "服务器标签 $index" }
            scene.render()
            tags.value = listOf("保留标签")
            scene.render()
        } finally {
            scene.close()
        }
    }

    @Test
    fun gridCompactLayoutAlignsUserAndSystemChipCenters() {
        val scene = ImageComposeScene(width = 240, height = 80) {
            MaterialTheme(
                colorScheme = lightColorScheme(
                    outlineVariant = Color.Red,
                    onSurfaceVariant = Color.Transparent,
                    secondaryContainer = Color.Blue,
                    onSecondaryContainer = Color.Transparent,
                ),
            ) {
                Box(Modifier.fillMaxSize().background(Color.White)) {
                    ServerCardTagsPreview(
                        items = listOf(
                            ServerCardTagItem.User("用户"),
                            ServerCardTagItem.System("系统"),
                        ),
                        onOverflowClick = {},
                        compactLayout = true,
                    )
                }
            }
        }
        try {
            val pixels = scene.render().toComposeImageBitmap().toPixelMap()
            val userBounds = pixels.verticalBounds { color ->
                color.red > 0.9f && color.green < 0.2f && color.blue < 0.2f
            }
            val systemBounds = pixels.verticalBounds { color ->
                color.blue > 0.8f && color.red < 0.3f && color.green < 0.3f
            }

            assertTrue(
                kotlin.math.abs(userBounds.center - systemBounds.center) <= 1f,
                "Grid 用户标签与系统标签中心线应一致，实际 user=$userBounds system=$systemBounds",
            )
        } finally {
            scene.close()
        }
    }

    private fun PixelMap.verticalBounds(matches: (Color) -> Boolean): IntRange {
        var top = height
        var bottom = -1
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (matches(this[x, y])) {
                    top = minOf(top, y)
                    bottom = maxOf(bottom, y)
                }
            }
        }
        assertTrue(bottom >= top, "未找到预期的测试颜色像素")
        return top..bottom
    }

    private val IntRange.center: Float
        get() = (first + last) / 2f
}

