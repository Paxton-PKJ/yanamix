package me.paxton.yanamix

import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PortableStartupTest {
    @Test fun onlyExplicitPortableMaintenanceCanChangeAnIdentity() {
        assertFalse(portableMaintenanceRequested(emptyArray()))
        assertFalse(portableMaintenanceRequested(arrayOf("ordinary-file")))
        assertTrue(portableMaintenanceRequested(arrayOf("--portable-manage")))
        assertFailsWith<IllegalArgumentException> {
            portableMaintenanceRequested(arrayOf("--portable-manage", "--clear"))
        }
        val id = java.util.UUID.randomUUID()
        assertFalse(matchesCleanupIdentity(null, id))
        assertFalse(matchesCleanupIdentity("yes", id))
        assertFalse(matchesCleanupIdentity(java.util.UUID.randomUUID().toString(), id))
        assertTrue(matchesCleanupIdentity(id.toString(), id))
    }

    @Test fun maintenanceShowsTheActualTargetAndSharedCopyWarning() {
        val id = java.util.UUID.randomUUID()
        val messages = portableMaintenanceText(AppDisplayLanguage.SimplifiedChinese, "fixture/data", id)
        assertTrue(messages.prompt.contains("fixture/data"))
        assertTrue(messages.confirmClear.contains("其他副本"))
        assertTrue(messages.confirmClear.contains(id.toString()))
        assertEquals(3, messages.options.size)
    }

    @Test fun startupFailureExplainsStorageAndLockWithoutSuggestingIdentityDeletion() {
        val chinese = portableStartupFailureMessage(AppDisplayLanguage.SimplifiedChinese, "fixture/data")
        val english = portableStartupFailureMessage(AppDisplayLanguage.English, "fixture/data")
        assertTrue(chinese.contains("请勿删除身份文件"))
        assertTrue(chinese.contains("已有程序"))
        assertTrue(chinese.contains("fixture/data"))
        assertTrue(english.contains("do not delete the identity file"))
        assertTrue(english.contains("another process"))
    }
}
