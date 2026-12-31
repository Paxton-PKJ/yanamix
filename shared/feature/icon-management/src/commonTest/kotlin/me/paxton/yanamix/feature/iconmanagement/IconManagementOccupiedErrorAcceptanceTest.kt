package me.paxton.yanamix.feature.iconmanagement

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.icon.IconPack
import me.paxton.yanamix.domain.icon.IconPackDeletePreview
import me.paxton.yanamix.domain.icon.IconPackIcon
import me.paxton.yanamix.domain.icon.IconPackId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.IconPackRepository
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

/**
 * Acceptance test verifying [IconManagementStateHolder.deleteSelectedPack] formats
 * [DomainErrorCode.IconPackOccupiedByServers] for 0/1/2 counts through the real state holder
 * entry point without leaking raw diagnostic text.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class IconManagementOccupiedErrorAcceptanceTest {

    @Test
    fun deleteOccupiedPackFormatsZeroOneTwoServerCountsThroughStateHolder() = runTest {
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppLanguageSettings.lockedDisplayLanguage)

        val pack = IconPack(
            id = IconPackId("pack-1"),
            sourceUrl = "https://example.com/pack.json",
            name = "Test Pack",
            description = null,
            icons = emptyList(),
        )

        for (count in listOf(0, 1, 2)) {
            val repo = OccupiedDeleteIconPackRepository(pack = pack, occupiedServerCount = count)
            val holder = IconManagementStateHolder(
                iconPackRepository = repo,
                mode = IconManagementMode.ManageOnly,
                scope = this,
            )
            advanceUntilIdle()

            holder.deleteSelectedPack(confirmClearServerIcons = false)
            advanceUntilIdle()

            val state = assertIs<IconManagementUiState.Content>(holder.state.value)
            val message = state.message.orEmpty()
            assertEquals("该图标包正在被 $count 个服务器使用。", message)
            assertFalse(message.contains("RAW_DIAGNOSTIC"))
        }
    }

    private class OccupiedDeleteIconPackRepository(
        private val pack: IconPack,
        private val occupiedServerCount: Int,
    ) : IconPackRepository {
        override suspend fun iconPacks(): DomainResult<List<IconPack>> = DomainResult.Success(listOf(pack))

        override suspend fun importOrUpdate(sourceUrl: String): DomainResult<IconPack> =
            DomainResult.Failure(DomainError.Unsupported("not used"))

        override suspend fun update(packId: IconPackId): DomainResult<IconPack> =
            DomainResult.Failure(DomainError.Unsupported("not used"))

        override suspend fun updateAll(): DomainResult<List<IconPack>> =
            DomainResult.Failure(DomainError.Unsupported("not used"))

        override suspend fun reorder(orderedIds: List<IconPackId>): DomainResult<List<IconPack>> =
            DomainResult.Success(listOf(pack))

        override suspend fun cacheIcons(
            packId: IconPackId,
            iconUrls: List<String>,
        ): DomainResult<IconPack> = DomainResult.Success(pack)

        override suspend fun deletePreview(packId: IconPackId): DomainResult<IconPackDeletePreview> =
            DomainResult.Success(IconPackDeletePreview(pack = pack, affectedServers = occupiedServerCount))

        override suspend fun delete(
            packId: IconPackId,
            clearServerIcons: Boolean,
        ): DomainResult<Unit> = DomainResult.Failure(
            DomainError.Validation(
                message = "RAW_DIAGNOSTIC %s %1\$s ($occupiedServerCount)",
                code = DomainErrorCode.IconPackOccupiedByServers(occupiedServerCount),
            ),
        )

        override suspend fun setServerIcon(
            serverId: ServerId,
            icon: IconPackIcon,
        ): DomainResult<Unit> = DomainResult.Failure(DomainError.Unsupported("not used"))
    }
}
