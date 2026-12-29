package me.paxton.yanamix.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.domain.error.DomainError

/**
 * 分支 2 第 8 项：datasource → domain 错误映射。修复前 404 仍是 `ResponseFailure(404)`，依赖 `DomainError.NotFound`
 * 的弱键回退等分支收不到远端 404；403（`PermissionDenied`）与 401 同映射为 `Unauthorized`，同步器据此阻塞整台服务器。
 * 断言按类型简名比较，使修复前（尚无 `PermissionDenied` 领域变体）同一份源码也能编译并在断言处红。
 */
class DatasourceDomainMappingTest {
    @Test
    fun remoteNotFoundMapsToDomainNotFoundAndOtherStatusesKeepResponseFailure() {
        val notFound = DatasourceError.ResponseFailure("Emby returned HTTP 404 Not Found.", statusCode = 404).toDomainError()
        assertEquals("NotFound", notFound::class.simpleName)
        assertEquals("Emby returned HTTP 404 Not Found.", notFound.message)

        listOf(400, 500, 503, null).forEach { status ->
            val mapped = assertIs<DomainError.ResponseFailure>(DatasourceError.ResponseFailure("status $status", status).toDomainError())
            assertEquals(status, mapped.statusCode)
        }
    }

    @Test
    fun permissionDeniedIsNotAnAuthenticationFailure() {
        val mapped = DatasourceError.PermissionDenied("Emby denied access with HTTP 403.").toDomainError()
        assertEquals("PermissionDenied", mapped::class.simpleName)
        assertEquals("Emby denied access with HTTP 403.", mapped.message)

        assertIs<DomainError.Unauthorized>(DatasourceError.InvalidSession("expired").toDomainError())
        assertIs<DomainError.Unauthorized>(DatasourceError.AuthenticationFailed("bad password").toDomainError())
    }
}
