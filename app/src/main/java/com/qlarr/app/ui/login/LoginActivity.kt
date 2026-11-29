package com.qlarr.app.ui.login

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.qlarr.app.ui.common.error.ErrorDisplayManager
import com.qlarr.app.ui.common.theme.QlarrTheme
import com.qlarr.app.ui.main.SurveyListActivity
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.getViewModel
import org.koin.core.parameter.parametersOf

class LoginActivity : AppCompatActivity() {

    private val renewSession by lazy { intent.getBooleanExtra(EXTRA_RENEW_SESSION, false) }
    private val viewModel: LoginViewModel by lazy { getViewModel { parametersOf(renewSession) } }
    private val errorDisplayManager: ErrorDisplayManager by inject { parametersOf(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        lifecycleScope.launch {
            viewModel.errors.collect(errorDisplayManager::displayError)
        }

        setContent {
            QlarrTheme {
                LoginScreen(
                    viewModel = viewModel,
                    onLoggedIn = {
                        // A renewal returns to the survey list that is already open
                        if (!renewSession) {
                            startActivity(SurveyListActivity.createIntent(this@LoginActivity))
                        }
                        finish()
                    },
                    onExit = { finish() },
                )
            }
        }
    }

    companion object {
        private const val EXTRA_RENEW_SESSION = "renew_session"

        fun createIntent(
            context: Context,
            renewSession: Boolean = false,
        ): Intent =
            Intent(context, LoginActivity::class.java)
                .putExtra(EXTRA_RENEW_SESSION, renewSession)
    }
}
