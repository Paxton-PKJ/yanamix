package me.paxton.yanamix.feature.servermanagement

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType

class ServerManagementDragReorderTest {
    @Test
    fun listDragMovesToNextSlotAfterCrossingSlotMidpoint() {
        val first = server("server-a")
        val second = server("server-b")
        val third = server("server-c")
        val servers = listOf(first, second, third)
        val bounds = mapOf(
            first.id to Rect(0f, 0f, 100f, 100f),
            second.id to Rect(0f, 108f, 100f, 208f),
            third.id to Rect(0f, 216f, 100f, 316f),
        )

        val targetIndex = reorderTargetIndexForDrag(
            displayMode = ServerDisplayMode.List,
            servers = servers,
            draggedId = first.id,
            itemBounds = bounds,
            draggedCenter = Offset(50f, 105f),
        )

        assertEquals(1, targetIndex)
    }

    private fun server(id: String): ServerProfile = ServerProfile(
        id = ServerId(id),
        name = id,
        baseUrl = "https://$id.example.test",
        type = ServerType.Emby,
    )
}
