package com.qlarr.app.api

import com.qlarr.app.api.auth.LoginResponse
import com.qlarr.app.business.auth.RefreshTokenUseCase
import com.qlarr.app.business.survey.BackendEnvironment
import com.qlarr.app.business.survey.SessionManager
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.HttpException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AuthInterceptorTest {
    @Test
    fun `parallel 401s trigger a single refresh and the others reuse the refreshed token`() {
        val sessionManager = FakeSessionManager(activeToken = "AT1", refreshToken = "RT1")
        val refreshTokenUseCase = FakeRefreshTokenUseCase(sessionManager)
        val interceptor = AuthInterceptor(sessionManager, refreshTokenUseCase)

        val threadCount = 5
        val allRequestsSent = CountDownLatch(threadCount)
        val chains =
            List(threadCount) {
                FakeChain(onFirstProceed = {
                    allRequestsSent.countDown()
                    allRequestsSent.await(10, TimeUnit.SECONDS)
                })
            }

        val threads = chains.map { chain -> Thread { interceptor.intercept(chain).close() } }
        threads.forEach { it.start() }
        threads.forEach { it.join(30_000) }

        assertEquals(1, refreshTokenUseCase.invocations.get())
        chains.forEach { chain ->
            assertEquals(listOf("Bearer AT1", "Bearer AT2"), chain.sentTokens)
        }
        assertEquals("RT2", sessionManager.storedRefreshToken)
    }

    @Test
    fun `a request whose token was refreshed meanwhile retries without refreshing again`() {
        val sessionManager = FakeSessionManager(activeToken = "AT1", refreshToken = "RT1")
        val refreshTokenUseCase = FakeRefreshTokenUseCase(sessionManager)
        val interceptor = AuthInterceptor(sessionManager, refreshTokenUseCase)
        val chain =
            FakeChain(onFirstProceed = {
                sessionManager.storedActiveToken = "AT2"
                sessionManager.storedRefreshToken = "RT2"
            })

        interceptor.intercept(chain).close()

        assertEquals(0, refreshTokenUseCase.invocations.get())
        assertEquals(listOf("Bearer AT1", "Bearer AT2"), chain.sentTokens)
    }

    @Test
    fun `a failed refresh returns the original 401 without retrying`() {
        val sessionManager = FakeSessionManager(activeToken = "AT1", refreshToken = "RT1")
        val refreshTokenUseCase = FakeRefreshTokenUseCase(sessionManager, succeeds = false)
        val interceptor = AuthInterceptor(sessionManager, refreshTokenUseCase)
        val chain = FakeChain()

        val response = interceptor.intercept(chain)

        assertEquals(401, response.code)
        assertEquals(1, refreshTokenUseCase.invocations.get())
        assertEquals(listOf("Bearer AT1"), chain.sentTokens)
    }

    @Test
    fun `a refresh rejected with 403 returns the original 401`() {
        val sessionManager = FakeSessionManager(activeToken = "AT1", refreshToken = "RT1")
        val refreshTokenUseCase = FakeRefreshTokenUseCase(sessionManager, succeeds = false, failure = httpError(403))
        val interceptor = AuthInterceptor(sessionManager, refreshTokenUseCase)

        val response = interceptor.intercept(FakeChain())

        assertEquals(401, response.code)
    }

    @Test
    fun `after a rejected refresh later 401s do not try to refresh again`() {
        val sessionManager = FakeSessionManager(activeToken = "AT1", refreshToken = "RT1")
        val refreshTokenUseCase = FakeRefreshTokenUseCase(sessionManager, succeeds = false, failure = httpError(403))
        val interceptor = AuthInterceptor(sessionManager, refreshTokenUseCase)

        interceptor.intercept(FakeChain())
        val response = interceptor.intercept(FakeChain())

        assertEquals(401, response.code)
        assertEquals(1, refreshTokenUseCase.invocations.get())
    }

    @Test
    fun `a refresh failing with a non auth http error throws and keeps the tokens`() {
        listOf(400, 422, 429, 500, 503).forEach { code ->
            val sessionManager = FakeSessionManager(activeToken = "AT1", refreshToken = "RT1")
            val refreshTokenUseCase = FakeRefreshTokenUseCase(sessionManager, succeeds = false, failure = httpError(code))
            val interceptor = AuthInterceptor(sessionManager, refreshTokenUseCase)

            val error = assertThrows(RefreshFailedException::class.java) { interceptor.intercept(FakeChain()) }

            assertEquals(code, (error.cause as HttpException).code())
            assertEquals("AT1", sessionManager.storedActiveToken)
            assertEquals("RT1", sessionManager.storedRefreshToken)
        }
    }

    @Test
    fun `a refresh failing with a network error rethrows it and keeps the tokens`() {
        val sessionManager = FakeSessionManager(activeToken = "AT1", refreshToken = "RT1")
        val refreshTokenUseCase =
            FakeRefreshTokenUseCase(sessionManager, succeeds = false, failure = SocketTimeoutException())
        val interceptor = AuthInterceptor(sessionManager, refreshTokenUseCase)

        assertThrows(SocketTimeoutException::class.java) { interceptor.intercept(FakeChain()) }

        assertEquals("AT1", sessionManager.storedActiveToken)
        assertEquals("RT1", sessionManager.storedRefreshToken)
    }

    @Test
    fun `a 401 with no stored refresh token is returned as is`() {
        val sessionManager = FakeSessionManager(activeToken = "AT1", refreshToken = null)
        val refreshTokenUseCase = FakeRefreshTokenUseCase(sessionManager)
        val interceptor = AuthInterceptor(sessionManager, refreshTokenUseCase)
        val chain = FakeChain()

        val response = interceptor.intercept(chain)

        assertEquals(401, response.code)
        assertEquals(0, refreshTokenUseCase.invocations.get())
        assertEquals(listOf("Bearer AT1"), chain.sentTokens)
    }

    @Test
    fun `a successful response is returned without refreshing`() {
        val sessionManager = FakeSessionManager(activeToken = "AT1", refreshToken = "RT1")
        val refreshTokenUseCase = FakeRefreshTokenUseCase(sessionManager)
        val interceptor = AuthInterceptor(sessionManager, refreshTokenUseCase)
        val chain = FakeChain(firstResponseCode = 200)

        val response = interceptor.intercept(chain)

        assertEquals(200, response.code)
        assertEquals(0, refreshTokenUseCase.invocations.get())
        assertEquals(listOf("Bearer AT1"), chain.sentTokens)
    }
}

private class FakeSessionManager(
    activeToken: String?,
    refreshToken: String?,
) : SessionManager {
    @Volatile
    var storedActiveToken: String? = activeToken

    @Volatile
    var storedRefreshToken: String? = refreshToken

    override fun getActiveToken(): String? = storedActiveToken

    override fun getRefreshToken(): String? = storedRefreshToken

    override fun getUserIdOrThrow(): String = "u1"

    override fun saveSession(
        loginResponse: LoginResponse,
        newSession: Boolean,
    ) {
        storedActiveToken = loginResponse.activeToken
        loginResponse.refreshToken?.let { storedRefreshToken = it }
    }

    override fun sameUser(loginResponse: LoginResponse): Boolean = true

    override fun saveUserAsGuest() = Unit

    override fun saveEnv(environment: BackendEnvironment) = Unit

    override fun isGuest(): Boolean = false

    override fun env(): BackendEnvironment? = null

    override fun clearPrefs() {
        storedActiveToken = null
        storedRefreshToken = null
    }

    override fun hasPreviousSession(): Boolean = false

    override fun getPreviousUserName(): String? = null

    override fun getLastSuccessfulEnv(): BackendEnvironment? = null

    override fun getUserEmail(): String? = null

    override fun getRefreshExpiresAtMillis(): Long? = null

    @Volatile
    var refreshRejected = false

    override fun canRefresh(): Boolean = !storedRefreshToken.isNullOrEmpty() && !refreshRejected

    override fun markRefreshRejected() {
        refreshRejected = true
    }
}

private class FakeRefreshTokenUseCase(
    private val sessionManager: FakeSessionManager,
    private val succeeds: Boolean = true,
    private val failure: Throwable = httpError(401),
) : RefreshTokenUseCase {
    val invocations = AtomicInteger(0)

    override suspend fun invoke(
        refreshToken: String,
        activeToken: String,
    ): Result<String> {
        invocations.incrementAndGet()
        if (!succeeds) {
            return Result.failure(failure)
        }
        Thread.sleep(50)
        sessionManager.saveSession(
            LoginResponse(
                id = "u1",
                firstName = "Ada",
                lastName = "Lovelace",
                activeToken = "AT2",
                refreshToken = "RT2",
                email = "ada@example.com",
                roles = listOf("SURVEYOR"),
            ),
        )
        return Result.success("AT2")
    }
}

private fun httpError(code: Int): HttpException =
    HttpException(
        retrofit2.Response.error<Any>(code, "{}".toResponseBody("application/json".toMediaType())),
    )

private class FakeChain(
    private val firstResponseCode: Int = 401,
    private val onFirstProceed: () -> Unit = {},
) : Interceptor.Chain {
    private val request =
        Request
            .Builder()
            .url("https://example.test/survey/offline")
            .build()

    private var proceedCount = 0
    val sentTokens = mutableListOf<String?>()

    override fun request(): Request = request

    override fun proceed(request: Request): Response {
        proceedCount++
        sentTokens.add(request.header("Authorization"))
        if (proceedCount == 1) {
            onFirstProceed()
            return responseWith(request, firstResponseCode)
        }
        return responseWith(request, 200)
    }

    private fun responseWith(
        request: Request,
        code: Int,
    ): Response =
        Response
            .Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "Unauthorized")
            .body("{}".toResponseBody("application/json".toMediaType()))
            .build()

    override fun connection(): Connection? = null

    override fun call(): Call = throw UnsupportedOperationException()

    override fun withConnectTimeout(
        timeout: Int,
        unit: TimeUnit,
    ): Interceptor.Chain = this

    override fun withReadTimeout(
        timeout: Int,
        unit: TimeUnit,
    ): Interceptor.Chain = this

    override fun withWriteTimeout(
        timeout: Int,
        unit: TimeUnit,
    ): Interceptor.Chain = this

    override fun connectTimeoutMillis(): Int = 0

    override fun readTimeoutMillis(): Int = 0

    override fun writeTimeoutMillis(): Int = 0
}
