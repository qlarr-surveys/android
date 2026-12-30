package com.qlarr.app.ui.survey

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.qlarr.app.AppEvent
import com.qlarr.app.AppEvent.ResponseEnded
import com.qlarr.app.EventBus
import com.qlarr.app.business.survey.BackgroundSync
import com.qlarr.app.business.survey.SurveyRepository
import com.qlarr.app.ui.common.error.ErrorProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class SurveyViewModel(
    private val surveyId: String,
    private val eventBus: EventBus,
    private val surveyRepository: SurveyRepository,
    private val backgroundSync: BackgroundSync,
    errorProcessor: ErrorProcessor,
) : ViewModel(),
    ErrorProcessor by errorProcessor {
    private val _responseCompleted = MutableStateFlow<Boolean>(false)
    val responseCompleted = _responseCompleted.asStateFlow()

    private val _reload = MutableStateFlow(WebViewReload())
    val reload = _reload.asStateFlow()

    fun repeatSurvey() {
        _reload.update { WebViewReload(it.count + 1, null) }
    }

    fun reloadAfterRendererCrash(responseId: String?) {
        _reload.update { WebViewReload(it.count + 1, responseId) }
    }

    fun responseEnded(responseId: String) {
        _responseCompleted.update { true }
        viewModelScope.launch(Dispatchers.IO) {
            eventBus.emitEvent(
                ResponseEnded(
                    responseId,
                    surveyRepository.getOfflineSurvey(surveyId),
                ),
            )
            if (surveyRepository.shouldSync()) {
                backgroundSync.startSurveySync()
            }
        }
    }

    fun responseStarted(responseId: String) {
        _responseCompleted.update { false }
        viewModelScope.launch(Dispatchers.IO) {
            eventBus.emitEvent(
                AppEvent.ResponseStarted(
                    responseId,
                    surveyRepository.getOfflineSurvey(surveyId),
                ),
            )
        }
    }

    fun reportError(throwable: Throwable) {
        viewModelScope.launch(Dispatchers.IO) {
            processError(throwable)
        }
    }
}

data class WebViewReload(
    val count: Int = 0,
    val responseId: String? = null,
)
