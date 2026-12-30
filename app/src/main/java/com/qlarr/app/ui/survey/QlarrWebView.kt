package com.qlarr.app.ui.survey

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.AttributeSet
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.convertValue
import com.fasterxml.jackson.module.kotlin.readValue
import com.qlarr.app.BuildConfig
import com.qlarr.app.api.survey.ResponseEvent
import com.qlarr.app.api.survey.objectMapper
import com.qlarr.app.business.survey.SurveyData
import com.qlarr.app.ui.common.FileUtils
import com.qlarr.app.ui.common.error.JsErrorPayload
import com.qlarr.app.ui.common.error.jsThrowable
import com.qlarr.app.ui.common.error.parseTopJsFrame
import com.qlarr.surveyengine.model.exposed.NavigationDirection
import com.qlarr.surveyengine.model.exposed.NavigationIndex
import com.qlarr.surveyengine.scriptengine.commonScript
import id.zelory.compressor.Compressor
import id.zelory.compressor.constraint.destination
import id.zelory.compressor.constraint.size
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.text.Collator
import java.util.UUID

@SuppressLint("SetJavaScriptEnabled")
class QlarrWebView
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : WebView(context, attrs) {
    val surveyActivity: SurveyActivity? get() = context as? SurveyActivity

    private var saverUri: Uri? = null
    private var operationKey: String? = null
    private var maxSizeKb: Int? = null
    private var acceptedTypes: String? = null

    private val reportedWebViewErrors = HashSet<String>()

    private inline fun <T> withErrorReporting(
        method: String,
        block: () -> T,
    ): T =
        try {
            block()
        } catch (e: Throwable) {
            reportWebViewError(
                throwable = e,
                keys = mapOf(KEY_BRIDGE_METHOD to method),
                dedupeKey = "$method|${e::class.java.name}|${e.stackTrace.firstOrNull()}",
            )
            throw e
        }

    private fun reportWebViewError(
        throwable: Throwable,
        keys: Map<String, String>,
        dedupeKey: String,
    ) {
        if (!reportedWebViewErrors.add(dedupeKey)) {
            return
        }
        surveyActivity?.reportSilently(throwable, keys)
    }

    override fun destroy() {
        if (::emNavProcessor.isInitialized) emNavProcessor.destroy()
        super.destroy()
    }

    fun resetFileUploadVariables() {
        saverUri = null
        maxSizeKb = null
        operationKey = null
        acceptedTypes = null
    }

        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
            val connection = super.onCreateInputConnection(outAttrs) ?: return null
            outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_ENTER_ACTION
            return connection
    }

    private lateinit var emNavProcessor: EMNavProcessor
    private lateinit var survey: SurveyData
    private var responseId: String? = null

    private val qlarrWebViewClient =
        object : WebViewClient() {
            @RequiresApi(Build.VERSION_CODES.O)
            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?,
            ): Boolean {
                val activity = surveyActivity ?: return false
                if (!activity.isCurrentWebView(this@QlarrWebView)) {
                    view?.destroy()
                    return true
                }
                return activity.onRendererGone(detail?.didCrash() == true)
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?,
            ): WebResourceResponse? {
                val url = request?.url.toString()
                Log.v(TAG, url)
                return if (url.endsWith("/survey/${survey.id}/run/runtime.js")) {
                    getRuntimeJs()
                } else if (url.contains("/survey/${survey.id}/resource/")) {
                    val filename = url.substringAfterLast("/")
                    wrapResource(FileUtils.getResourceFile(context, filename, survey.id))
                } else if (url.contains("/survey/${survey.id}/response/$responseId/attach")) {
                    val fileUUId = url.substringAfterLast("/")
                    wrapResource(
                        FileUtils.getResponseFile(
                            context,
                            fileUUId,
                            survey.id,
                            responseId!!,
                        ),
                    )
                } else if (url.startsWith(CUSTOM_DOMAIN) && !url.endsWith("favicon.ico")) {
                    val extension = url.substringAfterLast(".")
                    if (extension == "css" || extension == "js") {
                        val data =
                            context.assets
                                .open(url.replace(CUSTOM_DOMAIN, "$REACT_APP_BUILD_FOLDER/"))
                                .bufferedReader()
                                .use {
                                    it.readText()
                                }
                        return WebResourceResponse(
                            if (url.endsWith("js")) "text/javascript" else "text/css",
                            "utf-8",
                            data.byteInputStream(),
                        )
                    } else {
                        return try {
                            val data =
                                context.assets.open(
                                    url.replace(
                                        CUSTOM_DOMAIN,
                                        "$REACT_APP_BUILD_FOLDER/",
                                    ),
                                )
                            WebResourceResponse(
                                getMimeTypeFromExtension(extension),
                                "utf-8",
                                data,
                            )
                        } catch (_: FileNotFoundException) {
                            null
                        }
                    }
                } else {
                    null
                }
            }
        }

    fun getMimeTypeFromExtension(extension: String): String? {
        val mimeTypeMap = MimeTypeMap.getSingleton()
        return mimeTypeMap.getMimeTypeFromExtension(extension.lowercase())
    }

    private fun navigate(
        mapper: ObjectMapper,
        navigateRequest: NavigateRequest,
    ) {
        emNavProcessor.navigate(
            navigateRequest,
            object : NavigationListener {
                override fun onSuccess(apiNavigationOutput: ApiNavigationOutput) {
                    val responseId = apiNavigationOutput.responseId.toString()
                    if (apiNavigationOutput.navigationIndex is NavigationIndex.End) {
                        surveyActivity?.onResponseEnded(responseId)
                    } else if (navigateRequest.navigationDirection == NavigationDirection.Resume) {
                        surveyActivity?.onResponseStarted(responseId)
                    }
                    val string = mapper.writeValueAsString(apiNavigationOutput)

                    loadUrlOnUiThread("javascript:navigateOffline($string)")
                }

                override fun onError(error: Throwable) {
                    surveyActivity?.reportError(error)
                }
            },
        )
    }

    private val androidJavascriptInterface =
        object {
            @Suppress("unused")
            @JavascriptInterface
            fun navigate(body: String) {
                withErrorReporting("navigate") {
                    val mapper = objectMapper.registerModule(JavaTimeModule())
                    val navigateRequest: NavigateRequest = mapper.readValue(body)
                    navigate(mapper, navigateRequest)
                }
            }


            @JavascriptInterface
            fun autoSaveValues(valuesToSave: String) {
                withErrorReporting("autoSaveValues") {
                    val responseId =
                        responseId ?: run {
                            surveyActivity?.quit()
                            return
                        }
                    val mapper = objectMapper.registerModule(JavaTimeModule())
                    val node = mapper.readTree(valuesToSave)
                    val values: Map<String, Any?> =
                        mapper.convertValue(if (node.has("values")) node.get("values") else node)
                    val events: List<ResponseEvent.Value> =
                        node.get("events")?.let { mapper.convertValue(it) } ?: emptyList()
                    emNavProcessor.navigate(
                        NavigateRequest(
                            navigationDirection = NavigationDirection.Resume,
                            values = values,
                            events = events,
                            responseId = UUID.fromString(responseId)
                        ),
                        object : NavigationListener {
                            override fun onSuccess(apiNavigationOutput: ApiNavigationOutput) {
                                surveyActivity?.quit()
                            }

                            override fun onError(error: Throwable) {
                                surveyActivity?.reportErrorWithAutoSave(error)
                            }
                        },
                    )
                }
            }

            @Suppress("unused")
            @JavascriptInterface
            fun searchAutoComplete(uuid: String, query: String) {
                withErrorReporting("searchAutoComplete") {
                    val file = FileUtils.getResourceFile(context, uuid, survey.id)
                    val list: List<String> = objectMapper.readValue(file)
                    val filteredList = list
                        .filter { it.contains(query, true) }
                        .sorted()
                        .take(10)
                    loadUrlOnUiThread(
                        "javascript:searchAutoComplete(${
                            objectMapper.writeValueAsString(
                                filteredList
                            )
                        })"
                    )
                }
            }

            @Suppress("unused")
            @JavascriptInterface
            fun searchHierarchicalAutoComplete(
                filename: String,
                level: Int,
                prefix: String,
                query: String,
                lang: String,
                defaultLang: String,
            ) {
                withErrorReporting("searchHierarchicalAutoComplete") {
                    val rows = readHierarchicalRows(filename)
                    val searchLang = hierarchicalSearchLang(rows, lang, defaultLang)
                    val prefixValues: List<String> = objectMapper.readValue(prefix)
                    val collator = Collator.getInstance()
                    val result = rows
                        .mapNotNull { pathOf(it, searchLang) }
                        .filter { path -> prefixValues.indices.all { path.getOrNull(it) == prefixValues[it] } }
                        .mapNotNull { it.getOrNull(level) }
                        .filter { it.isNotBlank() && it.contains(query, true) }
                        .distinct()
                        .sortedWith(collator)
                        .take(10)
                    loadUrlOnUiThread(
                        "javascript:searchHierarchicalAutoComplete(${
                            objectMapper.writeValueAsString(
                                result
                            )
                        })",
                    )
                }
            }

                @Suppress("unused")
                @JavascriptInterface
                fun listHierarchicalAutoCompleteLevel(
                    requestId: Int,
                    filename: String,
                    level: Int,
                    prefix: String,
                    lang: String,
                    defaultLang: String,
                ) {
                    withErrorReporting("listHierarchicalAutoCompleteLevel") {
                        val rows = readHierarchicalRows(filename)
                        val searchLang = hierarchicalSearchLang(rows, lang, defaultLang)
                        val prefixValues: List<String> = objectMapper.readValue(prefix)
                        val collator = Collator.getInstance()
                        val result =
                            rows
                                .mapNotNull { pathOf(it, searchLang) }
                                .filter { path -> prefixValues.indices.all { path.getOrNull(it) == prefixValues[it] } }
                                .mapNotNull { it.getOrNull(level) }
                                .filter { it.isNotBlank() }
                                .distinct()
                                .sortedWith(collator)
                        loadUrlOnUiThread(
                            "javascript:listHierarchicalAutoCompleteLevel($requestId, ${
                                objectMapper.writeValueAsString(
                                    result,
                                )
                            })"
                        )
                    }
                }

            @Suppress("unused")
            @JavascriptInterface
            fun hierarchicalAutoCompleteRow(
                filename: String,
                path: String,
                lang: String,
                defaultLang: String,
            ) {
                withErrorReporting("hierarchicalAutoCompleteRow") {
                    val rows = readHierarchicalRows(filename)
                    val searchLang = hierarchicalSearchLang(rows, lang, defaultLang)
                    val pathValues: List<String> = objectMapper.readValue(path)
                    val row = rows.firstOrNull { pathOf(it, searchLang) == pathValues }
                    loadUrlOnUiThread(
                        "javascript:hierarchicalAutoCompleteRow(${
                            objectMapper.writeValueAsString(
                                row
                            )
                        })"
                    )
                }
            }

            @JavascriptInterface
            fun start() {
                withErrorReporting("start") {
                    val mapper = objectMapper.registerModule(JavaTimeModule())
                    if (responseId == null) {
                        emNavProcessor.start(
                            object : NavigationListener {
                                override fun onSuccess(apiNavigationOutput: ApiNavigationOutput) {
                                    val string = mapper.writeValueAsString(apiNavigationOutput)
                                    loadUrlOnUiThread("javascript:navigateOffline($string)")
                                    val responseId = apiNavigationOutput.responseId.toString()
                                    this@QlarrWebView.responseId = responseId
                                    surveyActivity?.onResponseStarted(responseId)
                                }

                                override fun onError(error: Throwable) {
                                    surveyActivity?.reportError(error)
                                }
                            },
                        )
                    } else {
                        navigate(
                            mapper,
                            NavigateRequest(
                                responseId = UUID.fromString(responseId),
                                navigationDirection = NavigationDirection.Resume,
                            ),
                        )
                    }
                }
            }

            @JavascriptInterface
            fun capturePhoto(
                key: String,
                maxSizeInKb: Int,
            ) {
                withErrorReporting("capturePhoto") {
                    maxSizeKb = if (maxSizeInKb > 0) maxSizeInKb else null
                    operationKey = key
                    val uuid = UUID.randomUUID().toString()
                    val file = FileUtils.getResponseFile(context, uuid, survey.id, responseId!!)
                    saverUri =
                        FileProvider.getUriForFile(context, FileUtils.FILE_PROVIDER_AUTHORITY, file)
                    surveyActivity?.takePhoto(saverUri!!)
                }
            }

            @JavascriptInterface
            fun scanBarcode(key: String) {
                withErrorReporting("scanBarcode") {
                    operationKey = key
                    surveyActivity?.scanBarcode()
                }
            }

            @JavascriptInterface
            fun previewFileUpload(
                fileName: String,
                nameWithExt: String,
            ) {
                withErrorReporting("previewFileUpload") {
                    (context as Activity).runOnUiThread {
                        val intent = Intent(Intent.ACTION_VIEW)
                        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        val file =
                            FileUtils.getResponseFile(context, fileName, survey.id, responseId!!)
                        val uri =
                            FileProvider.getUriForFile(
                                context,
                                FileUtils.FILE_PROVIDER_AUTHORITY,
                                file,
                            )
                        intent.setDataAndType(uri, "*/*")
                        context.startActivity(intent)
                    }
                }
            }

            @JavascriptInterface
            fun captureVideo(
                key: String,
                maxSizeInKb: Int,
            ) {
                withErrorReporting("captureVideo") {
                    maxSizeKb = if (maxSizeInKb > 0) maxSizeInKb else null
                    operationKey = key
                    surveyActivity?.takeVideo()
                }
            }

            @JavascriptInterface
            fun selectFile(
                key: String,
                accepted: String,
                maxSizeInKb: Int,
            ) {
                withErrorReporting("selectFile") {
                    operationKey = key
                    surveyActivity?.pickFromGallery(accepted)
                    maxSizeKb = if (maxSizeInKb > 0) maxSizeInKb else null
                    acceptedTypes = accepted.ifEmpty { null }
                }
            }

            @JavascriptInterface
            fun uploadFile(
                key: String,
                fileName: String,
            ) {
                withErrorReporting("uploadFile") {
                    val uri = saverUri ?: return
                    val uuid = UUID.randomUUID().toString()
                    CoroutineScope(Dispatchers.IO).launch {
                        val dest = FileUtils.getResponseFile(context, uuid, survey.id, responseId!!)
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            dest.outputStream().use { input.copyTo(it) }
                        }
                        val uploadFile =
                            emNavProcessor.saveFileResponse(
                                fileName = fileName,
                                storedFilename = uuid,
                                fileSize = dest.length(),
                                key = key,
                            )
                        val string = objectMapper.writeValueAsString(uploadFile)
                        resetFileUploadVariables()
                        loadUrlOnUiThread("javascript:onFileUploaded($string)")
                    }
                }
            }

            @JavascriptInterface
            fun uploadDataUrl(
                key: String,
                dataUrl: String,
                fileName: String,
            ) {
                withErrorReporting("uploadDataUrl") {
                    val uploadFile = emNavProcessor.uploadDataUrl(key, dataUrl, fileName)
                    val string = objectMapper.writeValueAsString(uploadFile)
                    loadUrlOnUiThread("javascript:onDataUrlUploaded($string)")
                }
            }

            @JavascriptInterface
            fun reportError(payload: String) {
                try {
                    val parsed: JsErrorPayload = objectMapper.readValue(payload)
                    reportWebViewError(
                        throwable =
                            jsThrowable(
                                kind = parsed.kind,
                                message = parsed.message,
                                stack = parsed.stack,
                                componentStack = parsed.componentStack,
                            ),
                        keys = mapOf(KEY_JS_ERROR_KIND to (parsed.kind ?: "unknown")),
                        dedupeKey = "${parsed.kind}|${parsed.message}|${parseTopJsFrame(parsed.stack) ?: parseTopJsFrame(parsed.componentStack)}",
                    )
                } catch (_: Throwable) {
                    // never let reporting a failure become a failure of its own
                }
            }

            @JavascriptInterface
            fun getParam(key: String): String {
                return withErrorReporting("getParam") {
                    if (key == "surveyId") {
                        return survey.id
                    }
                    return ""
                }
            }

        }

    init {
        addJavascriptInterface(androidJavascriptInterface, JAVASCRIPT_INTERFACE_NAME)
        settings.javaScriptEnabled = true
        settings.blockNetworkLoads = true
        if (BuildConfig.DEBUG) {
            setWebContentsDebuggingEnabled(true)
        }
        setInitialScale(1)
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.setSupportZoom(false)
        clearCache(true)

        webViewClient = qlarrWebViewClient
    }

    // Hierarchical autocomplete rows: each maps a language to its path, one value per level,
    // e.g. { "en": ["Germany", "Bavaria"], "de": ["Deutschland", "Bayern"] }
    private fun readHierarchicalRows(filename: String): List<Map<String, Any?>> =
        objectMapper.readValue(FileUtils.getResourceFile(context, filename, survey.id))

    private fun pathOf(row: Map<String, Any?>, lang: String): List<String?>? =
        (row[lang] as? List<*>)?.map { it as? String }

    // Search in `lang` if any row has it, otherwise in `defaultLang`
    private fun hierarchicalSearchLang(
        rows: List<Map<String, Any?>>,
        lang: String,
        defaultLang: String,
    ): String = if (rows.any { it[lang] is List<*> }) lang else defaultLang

    private fun getRuntimeJs(): WebResourceResponse {
        val script = FileUtils.getValidationJson(context, survey.id)?.script
        return WebResourceResponse(
            "text/javascript",
            "utf-8",
            200,
            "OK",
            mutableMapOf(
                "Access-Control-Allow-Origin" to "*",
                "Access-Control-Allow-Methods" to "GET,POST,PUT,DELETE",
                "Access-Control-Allow-Credentials" to "true",
                "Access-Control-Allow-Headers" to "access-control-allow-origin",
            ),
            (script + "\n" + commonScript().script).byteInputStream(),
        )
    }

    private fun wrapResource(file: File): WebResourceResponse? {
        val inputStream =
            try {
                FileInputStream(file)
            } catch (e: FileNotFoundException) {
                return null
            }
        return WebResourceResponse(
            "",
            "utf-8",
            200,
            "OK",
            mutableMapOf("Access-Control-Allow-Origin" to "*"),
            inputStream,
        )
    }

    fun loadSurvey(
        surveyData: SurveyData,
        responseId: String?,
    ) {
        survey = surveyData
        val data =
            context.assets.open("$REACT_APP_BUILD_FOLDER/index.html").bufferedReader().use {
                it.readText()
            }
        this.responseId = responseId
        if (::emNavProcessor.isInitialized) emNavProcessor.destroy()
        emNavProcessor =
            EMNavProcessor(context, survey, onRendererGone = { surveyActivity != null }) {
                loadDataWithBaseURL(CUSTOM_DOMAIN, data, null, null, null)
                }
        }

        fun onCameraResult() {
            val uri = saverUri ?: return
            val uuid = uri.toString().substringAfterLast("/").substringBefore(".")
            val file = FileUtils.getResponseFile(context, uuid, survey.id, responseId!!)
        val size = file.length()
            val shouldCompress = isSizeViolated(size, true)
            val key = operationKey!!
            CoroutineScope(Dispatchers.IO).launch {
                val result =
                    emNavProcessor.saveFileResponse(
                        fileName = "captured-image.jpg",
                        storedFilename = uuid,
                        fileSize = size,
                        key = key,
                    )
                val finalSize =
                    if (shouldCompress) {
                        compress(file, maxSizeKb!! * 1024L)
                    } else {
                        result.size
                    }
                loadUrlOnUiThread(
                    "javascript:onPhotoCaptured$key(${
                        objectMapper.writeValueAsString(
                            result.copy(size = finalSize),
                        )
                    })",
                )
                resetFileUploadVariables()
        }
    }

    private fun compress(
        file: File,
        size: Long,
    ): Long {
        runBlocking {
            Compressor.compress(context, file) {
                size(size) // 2 MB
                destination(file)
            }
        }
        return file.length()
    }

    fun onBarcodeScanned(contents: String) {
        loadUrlOnUiThread("javascript:onBarcodeScanned$operationKey(\"$contents\")")
        }

        private fun loadUrlOnUiThread(url: String) {
            (context as Activity).runOnUiThread {
                loadUrl(url)
            }
        }

        fun onVideoResult(contentUri: Uri?) {
            val uri = contentUri ?: return
            val querySize = queryContentSize(uri)
            if (querySize != null && isSizeViolated(querySize)) {
                resetFileUploadVariables()
                return
            }
            val key = operationKey!!
            val uuid = UUID.randomUUID().toString()
            val maxKb = maxSizeKb
            CoroutineScope(Dispatchers.IO).launch {
                val dest = FileUtils.getResponseFile(context, uuid, survey.id, responseId!!)
                context.contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { input.copyTo(it) }
                }
                val actualSize = dest.length()
                if (maxKb != null && actualSize / 1024 > maxKb) {
                    dest.delete()
                    (context as Activity).runOnUiThread {
                        surveyActivity?.showMaxSizeValidation(
                            (actualSize / 1024).toInt(),
                            maxKb,
                            false,
                        )
                    }
                    resetFileUploadVariables()
                    return@launch
                }
                val result =
                    emNavProcessor.saveFileResponse(
                        fileName = "captured-video.mp4",
                        storedFilename = uuid,
                        fileSize = actualSize,
                        key = key,
                    )
                loadUrlOnUiThread(
                    "javascript:onVideoCaptured$key(${
                        objectMapper.writeValueAsString(
                            result,
                        )
                    })",
                )
                resetFileUploadVariables()
            }
        }

        private fun queryContentSize(uri: Uri): Long? =
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (idx == -1 || cursor.isNull(idx)) null else cursor.getLong(idx)
        }

    private fun isSizeViolated(
        size: Long,
        compressionPossible: Boolean = false,
    ): Boolean {
        val sizeInKb = size / 1024
        val sizeViolated =
            maxSizeKb?.let {
                sizeInKb > it
            } ?: false
        if (sizeViolated) {
            surveyActivity?.showMaxSizeValidation(
                sizeInKb.toInt(),
                maxSizeKb!!,
                compressionPossible,
            )
        }
        return sizeViolated
    }

    @SuppressLint("Range")
    fun onFileSelected(uri: Uri) {
        try {
            val cursor = context.contentResolver.query(uri, null, null, null, null)

            if (cursor != null && cursor.moveToFirst()) {
                val displayName =
                    cursor.getString(
                        cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME),
                    )
                val size = cursor.getLong(cursor.getColumnIndex(OpenableColumns.SIZE))
                if (isSizeViolated(size)) {
                    resetFileUploadVariables()
                    return
                }
                val fileType = context.contentResolver.getType(uri)
                saverUri = uri
                cursor.close()
                loadUrlOnUiThread("javascript:onFileSelected$operationKey(\"$displayName\", $size, \"$fileType\")")
            }
        } catch (e: Exception) {
            resetFileUploadVariables()
        }
    }

    fun saveProgressBeforeQuit() {
        loadUrlOnUiThread("javascript:autoSaveValues()")
    }

    companion object {
        private const val TAG = "QlarrWebView"
        private const val KEY_BRIDGE_METHOD = "js_bridge_method"
        private const val KEY_JS_ERROR_KIND = "js_error_kind"
        private const val JAVASCRIPT_INTERFACE_NAME = "Android"
        private const val CUSTOM_DOMAIN = "http://mywebsite.com/"
        private const val REACT_APP_BUILD_FOLDER = "react-app"
    }
}

data class NavigateRequest(
    val responseId: UUID?,
    val lang: String? = null,
    val navigationDirection: NavigationDirection? = null,
    val values: Map<String, Any?> = mapOf(),
    val events: List<ResponseEvent.Value> = listOf(),
)
