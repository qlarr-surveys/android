package com.qlarr.app.ui.common.error

import android.content.Context
import android.content.Intent
import androidx.appcompat.app.AlertDialog
import com.qlarr.app.R
import com.qlarr.app.business.auth.LogoutUseCase
import com.qlarr.app.ui.login.LoginActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

interface ErrorDisplayManager {
    fun displayError(processedError: ProcessedError)
}

class ErrorDisplayManagerImpl(
    private val context: Context,
    private val logoutUseCase: LogoutUseCase
) : ErrorDisplayManager {
    private var dialog: AlertDialog? = null

    override fun displayError(processedError: ProcessedError) {
        dialog?.let {
            if (it.isShowing) {
                it.dismiss()
            }
        }
        val isAuthError = processedError is ProcessedError.AuthError
        dialog = AlertDialog.Builder(context).apply {
            setTitle(processedError.titleRes)
            setMessage(processedError.messageRes)
            setPositiveButton(android.R.string.ok) { dialog, _ ->
                dialog.dismiss()
                if (isAuthError) {
                    CoroutineScope(Dispatchers.IO).launch {
                        logoutUseCase()
                        // Drop every screen of the expired session, not just the current one
                        context.startActivity(
                            LoginActivity.createIntent(context)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                        )
                    }
                }
            }
            if (isAuthError) {
                setNegativeButton(R.string.session_expiry_later) { dialog, _ -> dialog.dismiss() }
            }
            setCancelable(!isAuthError)
        }.show()
    }
}