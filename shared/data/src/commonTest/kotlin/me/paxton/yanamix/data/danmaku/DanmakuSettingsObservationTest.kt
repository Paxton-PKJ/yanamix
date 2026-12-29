package me.paxton.yanamix.data.danmaku

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.platform.api.storage.SettingsStore
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class DanmakuSettingsObservationTest {
    @Test
    fun slowInitialSnapshotCannotArriveAfterAndReplaceTheNewerObservedValue() = runTest {
        val store = SuspendedReadStore()
        val repository = RealDanmakuSettingsRepository(store)
        val old = DanmakuConfig(opacity = 0.2f)
        val updated = DanmakuConfig(opacity = 0.7f, bold = true)
        repository.setConfig(old)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.suspendNextRead(entered, release)
        val observed = mutableListOf<DanmakuConfig>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repository.observeConfig().toList(observed) }
        entered.await()
        runCurrent()

        repository.setConfig(updated)
        runCurrent()
        release.complete(Unit)
        runCurrent()

        assertEquals(updated, observed.last(), "初始旧快照返回后，观察最终值仍必须为已完成的最新写入")
        assertEquals(repository.getConfig(), observed.last())
    }

    @Test
    fun writesBeyondTheOldEventBufferStillConvergeAfterASlowRead() = runTest {
        val store = SuspendedReadStore()
        val repository = RealDanmakuSettingsRepository(store)
        val observed = mutableListOf<DanmakuConfig>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repository.observeConfig().toList(observed) }
        runCurrent()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.suspendNextRead(entered, release)
        repository.setConfig(DanmakuConfig(opacity = 0.3f))
        entered.await()
        repeat(129) { index -> repository.updateConfig { it.copy(globalOffsetMs = index.toLong() + 1) } }
        release.complete(Unit)
        runCurrent()

        assertEquals(DanmakuConfig(opacity = 0.3f, globalOffsetMs = 129L), observed.last())
        assertEquals(repository.getConfig(), observed.last())
    }

    private class SuspendedReadStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private var nextRead: Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>? = null
        fun suspendNextRead(entered: CompletableDeferred<Unit>, release: CompletableDeferred<Unit>) {
            nextRead = entered to release
        }
        override suspend fun readString(key: String): String? {
            val snapshot = strings[key]
            val suspension = nextRead
            nextRead = null
            if (suspension != null) {
                suspension.first.complete(Unit)
                suspension.second.await()
            }
            return snapshot
        }
        override suspend fun writeString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = null
        override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
    }
}
