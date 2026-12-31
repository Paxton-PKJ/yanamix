package me.paxton.yanamix.datasource.emby.http

import io.ktor.http.HttpStatusCode
import io.ktor.http.HttpMethod
import io.ktor.utils.io.errors.IOException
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

    @Test
    fun clientErrorsKeepStatusCodeForPermanentClassification() {
        val badRequest = assertIs<DatasourceError.ResponseFailure>(EmbyErrorMapper.fromStatus(HttpStatusCode.BadRequest, request()))
        val notFound = assertIs<DatasourceError.ResponseFailure>(EmbyErrorMapper.fromStatus(HttpStatusCode.NotFound, request()))

        assertEquals(400, badRequest.statusCode)
        assertEquals(404, notFound.statusCode)
        assertEquals(EmbyErrorMapper.Classification.Permanent, EmbyErrorMapper.classify(400))
        assertEquals(EmbyErrorMapper.Classification.Permanent, EmbyErrorMapper.classify(404))
        assertEquals(EmbyErrorMapper.Classification.Transient, EmbyErrorMapper.classify(503))
        assertEquals(EmbyErrorMapper.Classification.Unknown, EmbyErrorMapper.classify(418))
    }

    @Test
    fun networkFailurePreservesCauseForTransientClassification() {
        val error = EmbyErrorMapper.fromNetworkFailure(IOException("offline"))

        assertEquals("offline", error.cause)
    }

    @Test
    fun authenticationStrategiesRemainDistinct() {
        val authenticationRequest = request().copy(unauthorizedStrategy = EmbyUnauthorizedStrategy.AuthenticationFailed)

        assertIs<DatasourceError.AuthenticationFailed>(EmbyErrorMapper.fromStatus(HttpStatusCode.Unauthorized, authenticationRequest))
        assertIs<DatasourceError.PermissionDenied>(EmbyErrorMapper.fromStatus(HttpStatusCode.Forbidden, request()))
        assertEquals(EmbyErrorMapper.Classification.Authentication, EmbyErrorMapper.classify(401))
        assertEquals(EmbyErrorMapper.Classification.Authentication, EmbyErrorMapper.classify(403))
    }

    @Test
    fun requestTimeoutAndTooManyRequestsClassifyAsTransient() {
        val timeout = assertIs<DatasourceError.ResponseFailure>(
            EmbyErrorMapper.fromStatus(HttpStatusCode.RequestTimeout, request()),
        )
        val tooManyRequests = assertIs<DatasourceError.ResponseFailure>(
            EmbyErrorMapper.fromStatus(HttpStatusCode.TooManyRequests, request()),
        )

        assertEquals(408, timeout.statusCode)
        assertEquals(429, tooManyRequests.statusCode)
        assertEquals(EmbyErrorMapper.Classification.Transient, EmbyErrorMapper.classify(408))
        assertEquals(EmbyErrorMapper.Classification.Transient, EmbyErrorMapper.classify(429))
        assertEquals(EmbyErrorMapper.Classification.Transient, EmbyErrorMapper.classify(500))
        assertEquals(EmbyErrorMapper.Classification.Transient, EmbyErrorMapper.classify(503))
        assertEquals(EmbyErrorMapper.Classification.Permanent, EmbyErrorMapper.classify(400))
        assertEquals(EmbyErrorMapper.Classification.Permanent, EmbyErrorMapper.classify(404))
        assertEquals(EmbyErrorMapper.Classification.Authentication, EmbyErrorMapper.classify(401))
        assertEquals(EmbyErrorMapper.Classification.Authentication, EmbyErrorMapper.classify(403))
        assertEquals(EmbyErrorMapper.Classification.Unknown, EmbyErrorMapper.classify(418))
    }

    private fun request(): EmbyRequest = EmbyRequest(
        method = HttpMethod.Get,
        endpoint = EmbyEndpoint.publicSystemInfo,
    )
}
