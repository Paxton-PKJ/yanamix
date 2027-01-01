package me.paxton.yanamix.platform.desktop

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.storage.SecureStorageKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class WindowsPortableCredentialsTest {
    private val prefix = "Yanamix/portable/nightly/91df3727-3822-4dcf-a76b-fc52823c8945/"

    @Test fun readWriteAndDeleteUseIdenticalNamespaceAndInstalledNamesStayCompatible() = runTest {
        for (namespace in listOf("Yanamix/", prefix)) {
            val api = RecordingApi()
            val store = WindowsCredentialManagerStorage(namespace) { api }
            val key = SecureStorageKey("token.fixture")
            assertNull(store.read(key))
            store.write(key, "fixture")
            store.remove(key)
            assertEquals(List(3) { namespace + key.value }, api.targets)
        }
    }

    @Test fun cleanupEnumeratesExactPrefixAndChecksEveryReturnedTargetBeforeDeletion() {
        val api = RecordingApi(listOf(prefix + "token.one", prefix + "token.two"))
        removeWindowsPortableCredentials(prefix, api)
        assertEquals(prefix + "*", api.filter)
        assertEquals(listOf(prefix + "token.one", prefix + "token.two"), api.targets)
        assertEquals(1, api.freed)
        val escaped = RecordingApi(listOf(prefix + "token.one", "Yanamix/token.installed"))
        assertFailsWith<IllegalArgumentException> { removeWindowsPortableCredentials(prefix, escaped) }
        assertEquals(emptyList(), escaped.targets)
        assertEquals(1, escaped.freed)
    }

    private class RecordingApi(names: List<String> = emptyList()) : Advapi32 {
        val targets = mutableListOf<String>()
        var filter: String? = null
        var freed = 0
        private val records = names.map { name -> CREDENTIAL().apply {
            Type = 1
            TargetName = WString(name)
            write()
        } }
        private val pointers = if (records.isNotEmpty()) Memory(records.size.toLong() * Native.POINTER_SIZE).apply {
            records.forEachIndexed { index, credential -> setPointer(index.toLong() * Native.POINTER_SIZE, credential.pointer) }
        } else null

        override fun CredReadW(targetName: WString, type: Int, flags: Int, credential: PointerByReference): Boolean {
            targets += targetName.toString()
            Native.setLastError(1168)
            return false
        }
        override fun CredWriteW(credential: CREDENTIAL, flags: Int): Boolean {
            targets += credential.TargetName.toString()
            return true
        }
        override fun CredDeleteW(targetName: WString, type: Int, flags: Int): Boolean {
            targets += targetName.toString()
            return true
        }
        override fun CredEnumerateW(filter: WString, flags: Int, count: IntByReference, credentials: PointerByReference): Boolean {
            this.filter = filter.toString()
            count.value = records.size
            credentials.value = pointers
            return true
        }
        override fun CredFree(buffer: Pointer) { freed++ }
    }
}
