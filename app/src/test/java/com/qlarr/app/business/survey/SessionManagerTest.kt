package com.qlarr.app.business.survey

import com.qlarr.app.api.auth.LoginResponse
import com.qlarr.app.business.settings.SharedPrefsManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class SessionManagerTest {
    private val sharedPrefsManager = FakeSharedPrefsManager()
    private val sessionManager = SessionManagerImpl(sharedPrefsManager)

    @Test
    fun `a rotating refresh replaces both stored tokens`() {
        sharedPrefsManager.activeToken = "AT1"
        sharedPrefsManager.refreshToken = "RT1"

        sessionManager.saveSession(loginResponse(activeToken = "AT2", refreshToken = "RT2"))

        assertEquals("AT2", sharedPrefsManager.activeToken)
        assertEquals("RT2", sharedPrefsManager.refreshToken)
    }

    @Test
    fun `a grace refresh updates the active token and keeps the stored refresh token`() {
        sharedPrefsManager.activeToken = "AT1"
        sharedPrefsManager.refreshToken = "RT2"

        sessionManager.saveSession(loginResponse(activeToken = "AT3", refreshToken = null))

        assertEquals("AT3", sharedPrefsManager.activeToken)
        assertEquals("RT2", sharedPrefsManager.refreshToken)
    }

    @Test
    fun `a grace refresh on a session with no stored refresh token leaves it unset`() {
        sharedPrefsManager.activeToken = "AT1"
        sharedPrefsManager.refreshToken = null

        sessionManager.saveSession(loginResponse(activeToken = "AT3", refreshToken = null))

        assertEquals("AT3", sharedPrefsManager.activeToken)
        assertEquals(null, sharedPrefsManager.refreshToken)
    }

    @Test
    fun `the refresh expiry from the server is stored`() {
        sessionManager.saveSession(
            loginResponse(activeToken = "AT1", refreshToken = "RT1", refreshExpiresAt = "2027-11-29T10:15:00.000Z"),
        )

        assertEquals(Instant.parse("2027-11-29T10:15:00Z").toEpochMilli(), sessionManager.getRefreshExpiresAtMillis())
    }

    @Test
    fun `a login without a server expiry assumes one year from now`() {
        val before = System.currentTimeMillis()

        sessionManager.saveSession(loginResponse(activeToken = "AT1", refreshToken = "RT1"), newSession = true)

        val expiresAt = sessionManager.getRefreshExpiresAtMillis()!!
        val oneYear = 365L * 24 * 60 * 60 * 1000
        assertTrue(expiresAt in before + oneYear..System.currentTimeMillis() + oneYear)
    }

    @Test
    fun `a refresh without a server expiry keeps the stored one`() {
        sharedPrefsManager.refreshExpiresAtMillis = 1234L

        sessionManager.saveSession(loginResponse(activeToken = "AT2", refreshToken = "RT2"))

        assertEquals(1234L, sessionManager.getRefreshExpiresAtMillis())
    }

    @Test
    fun `no stored expiry is reported as unknown`() {
        assertNull(sessionManager.getRefreshExpiresAtMillis())
    }

    @Test
    fun `the user email is stored with the session`() {
        sessionManager.saveSession(loginResponse(activeToken = "AT1", refreshToken = "RT1"), newSession = true)

        assertEquals("ada@example.com", sessionManager.getUserEmail())
    }

    @Test
    fun `a session past its local expiry can still refresh`() {
        sharedPrefsManager.refreshToken = "RT1"
        sharedPrefsManager.refreshExpiresAtMillis = System.currentTimeMillis() - 1

        assertTrue(sessionManager.canRefresh())
    }

    @Test
    fun `a rejected refresh blocks refreshing until the next sign-in`() {
        sharedPrefsManager.refreshToken = "RT1"

        sessionManager.markRefreshRejected()
        assertFalse(sessionManager.canRefresh())

        sessionManager.saveSession(loginResponse(activeToken = "AT2", refreshToken = "RT2"), newSession = true)
        assertTrue(sessionManager.canRefresh())
    }

    private fun loginResponse(
        activeToken: String,
        refreshToken: String?,
        refreshExpiresAt: String? = null,
    ) = LoginResponse(
        id = "u1",
        firstName = "Ada",
        lastName = "Lovelace",
        activeToken = activeToken,
        refreshToken = refreshToken,
        email = "ada@example.com",
        roles = listOf("SURVEYOR"),
        refreshExpiresAt = refreshExpiresAt,
    )
}

internal class FakeSharedPrefsManager : SharedPrefsManager {
    override var isGuest: Boolean = false
    override var env: BackendEnvironment? = null
    override var lastSuccessfulEnv: BackendEnvironment? = null
    override var activeToken: String? = null
    override var refreshToken: String? = null
    override var userId: String? = null
    override var lastUserName: String? = null
    override var lastUserEmail: String? = null
    override var refreshExpiresAtMillis: Long = -1L
    override var expiryWarningDismissedDay: Long = -1L
    override var refreshRejected: Boolean = false
    override var surveyLastFetchTimeMillis: Long = 0L

    override val isActiveTokenAvailable: Boolean
        get() = !activeToken.isNullOrEmpty() && !refreshToken.isNullOrEmpty()

    override fun logout() {
        activeToken = ""
        refreshToken = ""
        lastUserEmail = null
        refreshExpiresAtMillis = -1
        expiryWarningDismissedDay = -1
        refreshRejected = false
    }

    override fun clear() {
        activeToken = null
        refreshToken = null
        userId = null
        lastUserName = null
    }
}
