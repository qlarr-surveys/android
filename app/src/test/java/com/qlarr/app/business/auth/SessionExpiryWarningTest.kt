package com.qlarr.app.business.auth

import com.qlarr.app.business.survey.FakeSharedPrefsManager
import com.qlarr.app.business.survey.SessionManagerImpl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneOffset

class SessionExpiryWarningTest {
    private val sharedPrefsManager = FakeSharedPrefsManager()
    private var now = DAY * 1000 + HOUR * 10
    private val warning =
        SessionExpiryWarningImpl(
            sessionManager = SessionManagerImpl(sharedPrefsManager),
            sharedPrefsManager = sharedPrefsManager,
            now = { now },
            zoneId = ZoneOffset.UTC,
        )

    @Test
    fun `warns when the session expires within 14 days`() {
        sharedPrefsManager.refreshExpiresAtMillis = now + 14 * DAY

        assertEquals(now + 14 * DAY, warning.expiryToWarnAbout())
    }

    @Test
    fun `does not warn when more than 14 days are left`() {
        sharedPrefsManager.refreshExpiresAtMillis = now + 14 * DAY + 1

        assertNull(warning.expiryToWarnAbout())
    }

    @Test
    fun `does not warn when the session has already expired`() {
        sharedPrefsManager.refreshExpiresAtMillis = now

        assertNull(warning.expiryToWarnAbout())
    }

    @Test
    fun `does not warn when the expiry is unknown`() {
        assertNull(warning.expiryToWarnAbout())
    }

    @Test
    fun `does not warn guests`() {
        sharedPrefsManager.isGuest = true
        sharedPrefsManager.refreshExpiresAtMillis = now + DAY

        assertNull(warning.expiryToWarnAbout())
    }

    @Test
    fun `a dismissed warning stays hidden for the rest of the day and comes back the next day`() {
        sharedPrefsManager.refreshExpiresAtMillis = now + 5 * DAY

        warning.dismissForToday()
        now += HOUR * 13
        assertNull(warning.expiryToWarnAbout())

        now += HOUR
        assertEquals(sharedPrefsManager.refreshExpiresAtMillis, warning.expiryToWarnAbout())
    }

    @Test
    fun `a renewed session hides the warning`() {
        sharedPrefsManager.refreshExpiresAtMillis = now + DAY

        sharedPrefsManager.refreshExpiresAtMillis = now + 365 * DAY

        assertNull(warning.expiryToWarnAbout())
    }

    private companion object {
        const val HOUR = 60L * 60 * 1000
        const val DAY = 24 * HOUR
    }
}
