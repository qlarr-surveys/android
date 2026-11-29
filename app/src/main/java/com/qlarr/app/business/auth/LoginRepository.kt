package com.qlarr.app.business.auth

import com.qlarr.app.api.auth.GoogleSignInInput
import com.qlarr.app.api.auth.LoginInput
import com.qlarr.app.api.auth.LoginResponse
import com.qlarr.app.api.auth.LoginService
import com.qlarr.app.business.getResult
import com.qlarr.app.business.survey.SessionManager
import com.qlarr.app.business.survey.SurveyRepository
import com.qlarr.app.db.QlarrDb

interface LoginRepository {
    /** [renewSession]: the user is still logged in and signs in again to start a new session. */
    suspend fun login(loginInput: LoginInput, renewSession: Boolean = false): Result<LoginResponse>
    suspend fun googleSignIn(googleSignInInput: GoogleSignInInput): Result<LoginResponse>
    suspend fun clearUser()
    suspend fun logout(): Result<Unit>
}

class LoginRepositoryImpl(
    private val service: LoginService,
    private val sessionManager: SessionManager,
    private val surveyRepository: SurveyRepository,
    private val qlarrDb: QlarrDb
) : LoginRepository {

    override suspend fun login(loginInput: LoginInput, renewSession: Boolean): Result<LoginResponse> {
        val result = service.login(loginInput).getResult()
        if (result.isSuccess) {
            val loginResponse = result.getOrThrow()
            val mustBeSameUser = renewSession || sessionManager.hasPreviousSession()
            if (mustBeSameUser && !sessionManager.sameUser(loginResponse)){
                return Result.failure(DifferentUserException())
            } else {
                sessionManager.saveSession(loginResponse, newSession = true)
            }
        }
        return result
    }

    override suspend fun googleSignIn(googleSignInInput: GoogleSignInInput): Result<LoginResponse> {
        val result = service.googleSignIn(googleSignInInput).getResult()
        if (result.isSuccess) {
            val loginResponse = result.getOrThrow()
            if (sessionManager.hasPreviousSession() && !sessionManager.sameUser(loginResponse)){
                return Result.failure(DifferentUserException())
            } else {
                sessionManager.saveSession(loginResponse, newSession = true)
            }
        }
        return result
    }

    override suspend fun clearUser() {
        qlarrDb.clearAllTables()
        sessionManager.clearPrefs()
        surveyRepository.clearSurveyFiles()
    }

    override suspend fun logout(): Result<Unit> {
        if (sessionManager.isGuest().not()) {
            try {
                service.logout()
            } catch (e: Exception) {
                // ToDo: Show some toast that logout failed on the server
            }
        }
        return Result.success(Unit)
    }
}

class DifferentUserException() : Exception()

class SessionExpiredException : Exception()
