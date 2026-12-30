package com.qlarr.app.ui.main

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.qlarr.app.ui.common.error.ErrorDisplayManager
import com.qlarr.app.ui.login.LoginActivity
import com.qlarr.app.ui.main.ui.main.SurveyListScreen
import com.qlarr.app.ui.main.ui.main.SurveyListViewModel
import com.qlarr.app.ui.main.ui.main.SurveyListViewModel.UiEvents
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.getViewModel
import org.koin.core.parameter.parametersOf

class SurveyListActivity : AppCompatActivity() {
    private val errorDisplayManager: ErrorDisplayManager by inject { parametersOf(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val viewModel = getViewModel<SurveyListViewModel>()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.errors.collect { error -> errorDisplayManager.displayError(error) }
            }
        }

        setContent {
            LaunchedEffect(Unit) {
                viewModel.uiEvents.collect { event ->
                    when (event) {
                        UiEvents.GoToLogin -> {
                            startActivity(LoginActivity.createIntent(this@SurveyListActivity))
                            finish()
                        }

                        UiEvents.RenewSession -> {
                            startActivity(
                                LoginActivity.createIntent(this@SurveyListActivity, renewSession = true),
                            )
                        }
                    }
                }
            }

            SurveyListScreen(viewModel = viewModel)
        }
    }

    companion object Companion {
        fun createIntent(context: Context): Intent = Intent(context, SurveyListActivity::class.java)
    }
}
