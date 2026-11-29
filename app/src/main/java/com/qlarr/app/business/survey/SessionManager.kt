package com.qlarr.app.business.survey

import com.qlarr.app.api.auth.LoginResponse
import com.qlarr.app.business.guest.GuestSurveyRepository
import com.qlarr.app.business.settings.SharedPrefsManager
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.time.Instant

interface SessionManager {
    fun getActiveToken(): String?

    fun getRefreshToken(): String?

    fun getUserIdOrThrow(): String

    /** [newSession] is true for a login, false for a token refresh. */
    fun saveSession(loginResponse: LoginResponse, newSession: Boolean = false)
    fun sameUser(loginResponse: LoginResponse): Boolean

    fun saveUserAsGuest()

    fun saveEnv(environment: BackendEnvironment)

    fun isGuest(): Boolean

    fun env(): BackendEnvironment?
    fun clearPrefs()
    fun hasPreviousSession(): Boolean
    fun getPreviousUserName(): String?
    fun getLastSuccessfulEnv(): BackendEnvironment?
    fun getUserEmail(): String?

    /** When the refresh token hits its hard cap, or null if unknown. */
    fun getRefreshExpiresAtMillis(): Long?

    /** False once the session can't be refreshed (expired or rejected): only a sign-in helps. */
    fun canRefresh(): Boolean

    fun markRefreshRejected()
}

class SessionManagerImpl(
    private val sharedPrefsManager: SharedPrefsManager,
) : SessionManager {
    override fun getActiveToken(): String? = sharedPrefsManager.activeToken

    override fun getRefreshToken(): String? = sharedPrefsManager.refreshToken

    override fun getUserIdOrThrow(): String =
        sharedPrefsManager.userId
            ?: throw IllegalStateException("User id is null")

    override fun saveSession(loginResponse: LoginResponse, newSession: Boolean) {
        sharedPrefsManager.userId = loginResponse.id
        sharedPrefsManager.lastSuccessfulEnv = sharedPrefsManager.env
        sharedPrefsManager.lastUserName = "${loginResponse.firstName} ${loginResponse.lastName}"
        sharedPrefsManager.lastUserEmail = loginResponse.email
        sharedPrefsManager.activeToken = loginResponse.activeToken
        loginResponse.refreshToken?.let { sharedPrefsManager.refreshToken = it }
        // Older servers don't send the expiry: assume the default hard cap from login time
        val expiresAt =
            loginResponse.refreshExpiresAt?.toEpochMillisOrNull()
                ?: if (newSession) System.currentTimeMillis() + DEFAULT_REFRESH_LIFETIME_MILLIS else null
        expiresAt?.let { sharedPrefsManager.refreshExpiresAtMillis = it }
        sharedPrefsManager.refreshRejected = false
    }

    override fun sameUser(loginResponse: LoginResponse): Boolean {
        return sharedPrefsManager.userId == loginResponse.id
    }

    override fun saveUserAsGuest() {
        sharedPrefsManager.isGuest = true
        sharedPrefsManager.env = BackendEnvironment.Guest
        sharedPrefsManager.lastSuccessfulEnv = BackendEnvironment.Guest
    }

    override fun saveEnv(environment: BackendEnvironment) {
        sharedPrefsManager.isGuest = false
        sharedPrefsManager.env = environment
    }

    override fun isGuest(): Boolean = sharedPrefsManager.isGuest

    override fun env(): BackendEnvironment? = sharedPrefsManager.env
    override fun clearPrefs() {
        sharedPrefsManager.clear()
    }

    override fun hasPreviousSession(): Boolean {
        val hasEnv = sharedPrefsManager.lastSuccessfulEnv != null
        val hasUserId = !sharedPrefsManager.userId.isNullOrEmpty()
        val hasNoTokens = sharedPrefsManager.activeToken.isNullOrEmpty()
        return (hasEnv || hasUserId) && hasNoTokens
    }

    override fun getPreviousUserName(): String? = sharedPrefsManager.lastUserName

    override fun getLastSuccessfulEnv(): BackendEnvironment? = sharedPrefsManager.lastSuccessfulEnv

    override fun getUserEmail(): String? = sharedPrefsManager.lastUserEmail

    override fun getRefreshExpiresAtMillis(): Long? = sharedPrefsManager.refreshExpiresAtMillis.takeIf { it > 0 }

    override fun canRefresh(): Boolean {
        if (sharedPrefsManager.refreshToken.isNullOrEmpty() || sharedPrefsManager.refreshRejected) return false
        val expiresAt = getRefreshExpiresAtMillis() ?: return true
        return expiresAt > System.currentTimeMillis()
    }

    override fun markRefreshRejected() {
        sharedPrefsManager.refreshRejected = true
    }

    private fun String.toEpochMillisOrNull(): Long? = runCatching { Instant.parse(this).toEpochMilli() }.getOrNull()

    private companion object {
        const val DEFAULT_REFRESH_LIFETIME_MILLIS = 365L * 24 * 60 * 60 * 1000
    }
}

sealed class BackendEnvironment(
    open val baseUrl: String,
) {
    data object Guest :
        BackendEnvironment(baseUrl = "file:///android_asset/${GuestSurveyRepository.BASE_PATH}")

    data class Private(
        override val baseUrl: String,
    ) : BackendEnvironment(baseUrl = baseUrl)

    fun toSharedPrefsString(): String =
        when (this) {
            is Guest -> "GUEST"
            is Private -> baseUrl
        }

    companion object {
        fun fromSharedPrefsString(value: String?): BackendEnvironment? =
            when {
                value.isNullOrEmpty() -> null
                value == "GUEST" -> Guest
                isValidUrl(value) -> Private(value)
                else -> null
            }
    }
}

fun isValidUrl(url: String): Boolean =
    try {
        url.toHttpUrl()
        true
    } catch (_: IllegalArgumentException) {
        false
    }
