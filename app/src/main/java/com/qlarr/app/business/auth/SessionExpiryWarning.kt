package com.qlarr.app.business.auth

import com.qlarr.app.business.settings.SharedPrefsManager
import com.qlarr.app.business.survey.SessionManager
import java.time.Instant
import java.time.ZoneId

interface SessionExpiryWarning {
    /** The session expiry to warn about, or null when no warning should be shown. */
    fun expiryToWarnAbout(): Long?

    fun dismissForToday()
}

class SessionExpiryWarningImpl(
    private val sessionManager: SessionManager,
    private val sharedPrefsManager: SharedPrefsManager,
    private val now: () -> Long = System::currentTimeMillis,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) : SessionExpiryWarning {
    override fun expiryToWarnAbout(): Long? {
        if (sessionManager.isGuest()) return null
        val expiresAt = sessionManager.getRefreshExpiresAtMillis() ?: return null
        val currentTime = now()
        if (expiresAt <= currentTime || expiresAt - currentTime > WARNING_WINDOW_MILLIS) return null
        if (sharedPrefsManager.expiryWarningDismissedDay == epochDay(currentTime)) return null
        return expiresAt
    }

    override fun dismissForToday() {
        sharedPrefsManager.expiryWarningDismissedDay = epochDay(now())
    }

    private fun epochDay(millis: Long): Long =
        Instant
            .ofEpochMilli(millis)
            .atZone(zoneId)
            .toLocalDate()
            .toEpochDay()

    companion object {
        const val WARNING_WINDOW_MILLIS = 14L * 24 * 60 * 60 * 1000
    }
}
