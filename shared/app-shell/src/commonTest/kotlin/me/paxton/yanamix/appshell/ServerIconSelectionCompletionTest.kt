package me.paxton.yanamix.appshell

import kotlin.test.Test
import kotlin.test.assertEquals

class ServerIconSelectionCompletionTest {
    @Test
    fun iconSelectionRefreshesServerManagementBeforeReturning() {
        val calls = mutableListOf<String>()

        handleServerIconSelectionDone(
            refreshServerManagement = { calls += "refresh" },
            goBack = {
                calls += "back"
                true
            },
        )

        assertEquals(listOf("refresh", "back"), calls)
    }
}
