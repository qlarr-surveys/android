package com.qlarr.app.ui.common.error

import android.util.Log
import com.qlarr.app.R
import com.qlarr.app.api.RefreshFailedException
import com.qlarr.app.business.auth.DifferentUserException
import com.qlarr.app.business.auth.SessionExpiredException
import com.qlarr.app.ui.common.ConnectivityChecker
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import retrofit2.HttpException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

interface ErrorProcessor {
    suspend fun processError(throwable: Throwable)
    suspend fun processLoginError(throwable: Throwable)
    suspend fun roleNotSupported()

    fun reportErrorWithoutShowing(
        throwable: Throwable,
        keys: Map<String, String> = emptyMap(),
    )

    fun logReportingBreadcrumb(message: String)

    val errors: SharedFlow<ProcessedError>
}

class ErrorProcessorImpl(private val connectivityChecker: ConnectivityChecker) : ErrorProcessor {

    private val _errors = MutableSharedFlow<ProcessedError>()
    override val errors = _errors.asSharedFlow()

    override suspend fun processError(throwable: Throwable) {
        throwable.printStackTrace()
        val error = (throwable as? RefreshFailedException)?.cause ?: throwable
        val processedError =
            when {
                error is SessionExpiredException -> ProcessedError.AuthError

                error is HttpException -> {
                    processHttpException(error)
                }

                error.isConnectivityError() -> {
                if (connectivityChecker.networkAvailable) {
                    ProcessedError.Timeout
                } else {
                    ProcessedError.NetworkError
                }
            }

            else -> {
                ProcessedError.GeneralError
            }
        }
        _errors.emit(processedError)
    }

    override suspend fun processLoginError(throwable: Throwable) {
        return if (throwable is DifferentUserException) {
            throwable.printStackTrace()
            _errors.emit(ProcessedError.DifferentUserError)
        } else if (throwable is HttpException && throwable.code() in listOf(401, 404)) {
            throwable.printStackTrace()
            val errorResponse = throwable.response()?.errorBody()?.string()
            if (!errorResponse.isNullOrEmpty() && errorResponse.contains("SignupNotAllowed")) {
                _errors.emit(ProcessedError.GoogleSignUpNotAllowed)
            } else {
                _errors.emit(ProcessedError.LoginError)
            }
        } else {
            processError(throwable)
        }
    }

    override suspend fun roleNotSupported() {
        _errors.emit(ProcessedError.NoOfflineRole)
    }

    override fun reportErrorWithoutShowing(
        throwable: Throwable,
        keys: Map<String, String>,
    ) {
        Log.e(TAG, keys.toString(), throwable)
    }

    override fun logReportingBreadcrumb(message: String) {
        Log.i(TAG, message)
    }

    private fun processHttpException(throwable: HttpException): ProcessedError {
        return when (throwable.code()) {
            401 -> ProcessedError.AuthError
            404 -> ProcessedError.NotFound
            else -> ProcessedError.GeneralError
        }
    }

    companion object {
        private const val TAG = "ErrorProcessor"
    }
}

fun Throwable.isConnectivityError(): Boolean =
    when (this) {
        is UnknownHostException,
        is SocketTimeoutException,
        is ConnectException,
        is InterruptedIOException,
        is NoRouteToHostException,
        is SSLException,
        -> true

        else -> false
    }

fun Throwable?.serverErrorMessage(): String? {
    val body = (this as? HttpException)?.response()?.errorBody() ?: return null
    return runCatching { body.source().peek().readUtf8() }.getOrNull()?.ifBlank { null }
}

fun Throwable?.isAlreadySynced(): Boolean {
    val http = this as? HttpException ?: return false
    if (http.code() != 400) return false
    return http.serverErrorMessage()?.contains("ResponseAlreadySyncedException") == true
}

sealed class ProcessedError(val titleRes: Int, val messageRes: Int) {
    object AuthError : ProcessedError(R.string.error_auth_title, R.string.error_auth_description)
    object NotFound : ProcessedError(R.string.error_general_title, R.string.not_found_description)
    object GeneralError :
        ProcessedError(R.string.error_general_title, R.string.error_general_description)

    object NetworkError :
        ProcessedError(R.string.error_network_title, R.string.error_network_description)

    object Timeout :
        ProcessedError(R.string.error_timeout_title, R.string.error_timeout_description)

    object LoginError : ProcessedError(R.string.error_login_title, R.string.error_login_description)
    object GoogleSignUpNotAllowed : ProcessedError(
        R.string.error_signup_not_allowed_title,
        R.string.error_signup_not_allowed_description
    )

    object NoOfflineRole : ProcessedError(
        R.string.error_role_not_supported_title,
        R.string.error_role_not_supported_description
    )

    object DifferentUserError : ProcessedError(
        R.string.error_different_user_title,
        R.string.error_different_user_description
    )
}