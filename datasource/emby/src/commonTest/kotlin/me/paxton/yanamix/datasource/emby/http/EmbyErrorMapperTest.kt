package me.paxton.yanamix.datasource.emby.http

import io.ktor.http.HttpStatusCode
import io.ktor.http.HttpMethod
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import me.paxton.yanamix.datasource.api.DatasourceError

class EmbyErrorMapperTest {
    @Test
    fun unauthorizedDefaultsToInvalidSession() {
        val error = EmbyErrorMapper.fromStatus(HttpStatusCode.Unauthorized, request())

        assertIs<DatasourceError.InvalidSession>(error)
    }

    @Test
    fun forbiddenMapsToPermissionDenied() {
        val error = EmbyErrorMapper.fromStatus(HttpStatusCode.Forbidden, request())

        assertIs<DatasourceError.PermissionDenied>(error)
    }

    @Test
    fun serverErrorsKeepStatusCode() {
        val error = EmbyErrorMapper.fromStatus(HttpStatusCode.InternalServerError, request())

        val responseFailure = assertIs<DatasourceError.ResponseFailure>(error)
        assertEquals(500, responseFailure.statusCode)
    }

    private fun request(): EmbyRequest = EmbyRequest(
        method = HttpMethod.Get,
        endpoint = EmbyEndpoint.publicSystemInfo,
    )
}