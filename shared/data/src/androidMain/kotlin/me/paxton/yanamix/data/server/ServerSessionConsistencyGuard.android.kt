package me.paxton.yanamix.data.server

import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import me.paxton.yanamix.platform.api.storage.SettingsStore

private object AndroidServerSessionConsistencyRegistry {
    private val lock = Any()
    private val queue = ReferenceQueue<SettingsStore>()
    private val guards = HashMap<IdentityWeakKey, ServerSessionConsistencyGuard>()

    fun get(settingsStore: SettingsStore): ServerSessionConsistencyGuard = synchronized(lock) {
        expungeStaleEntries()
        val lookupKey = IdentityWeakKey(settingsStore, queue = null)
        guards[lookupKey]?.let { return it }
        val created = ServerSessionConsistencyGuard()
        guards[IdentityWeakKey(settingsStore, queue = queue)] = created
        created
    }

    private fun expungeStaleEntries() {
        while (true) {
            val ref = queue.poll() ?: return
            guards.remove(ref)
        }
    }

    private class IdentityWeakKey(
        referent: SettingsStore,
        queue: ReferenceQueue<SettingsStore>?,
    ) : WeakReference<SettingsStore>(referent, queue) {
        private val identityHash = System.identityHashCode(referent)

        override fun hashCode(): Int = identityHash

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is IdentityWeakKey) return false
            val self = get()
            val that = other.get()
            return self != null && self === that
        }
    }
}

internal actual fun serverSessionConsistencyGuardFor(settingsStore: SettingsStore): ServerSessionConsistencyGuard =
    AndroidServerSessionConsistencyRegistry.get(settingsStore)
