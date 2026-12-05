package com.qlarr.app.ui.common.error

import com.fasterxml.jackson.annotation.JsonIgnoreProperties

class JsError(
    message: String,
) : RuntimeException(message)

class JsUnhandledRejection(
    message: String,
) : RuntimeException(message)

class JsRenderError(
    message: String,
) : RuntimeException(message)

class WebViewRendererGone(
    message: String,
) : RuntimeException(message)

@JsonIgnoreProperties(ignoreUnknown = true)
data class JsErrorPayload(
    val v: Int = 1,
    val kind: String? = null,
    val message: String? = null,
    val stack: String? = null,
    val componentStack: String? = null,
)

data class JsFrame(
    val function: String,
    val file: String,
    val line: Int,
)

const val KIND_JS_ERROR = "js_error"
const val KIND_UNHANDLED_REJECTION = "unhandled_rejection"
const val KIND_REACT_RENDER_ERROR = "react_render_error"

private const val JS_PSEUDO_CLASS = "js"
private const val ANONYMOUS = "<anonymous>"
private const val UNKNOWN_MESSAGE = "Unknown JavaScript error"

private val V8_FRAME = Regex("""^\s*at\s+(?:(.+?)\s+\()?(.+?):(\d+):(\d+)\)?\s*$""")
private val WEBKIT_FRAME = Regex("""^\s*(.*?)@(.+?):(\d+):(\d+)\s*$""")

fun parseTopJsFrame(stack: String?): JsFrame? {
    if (stack.isNullOrBlank()) return null
    stack.lineSequence().forEach { line ->
        val match = V8_FRAME.matchEntire(line) ?: WEBKIT_FRAME.matchEntire(line)
        if (match != null) {
            return JsFrame(
                function = match.groupValues[1].ifBlank { ANONYMOUS },
                file = match.groupValues[2].substringBefore('?').substringAfterLast('/'),
                line = match.groupValues[3].toIntOrNull() ?: -1,
            )
        }
    }
    return null
}

// Crashlytics groups non-fatals by exception type plus stack trace, so a throwable created
// in Kotlin would collapse every JS error into one issue. The top JS frame is replayed as a
// synthetic element to keep one issue per failing JS location.
fun jsThrowable(
    kind: String?,
    message: String?,
    stack: String?,
    componentStack: String?,
): Throwable {
    val text = message?.takeIf { it.isNotBlank() } ?: UNKNOWN_MESSAGE
    val throwable =
        when (kind) {
            KIND_UNHANDLED_REJECTION -> JsUnhandledRejection(text)
            KIND_REACT_RENDER_ERROR -> JsRenderError(text)
            else -> JsError(text)
        }
    val frame = parseTopJsFrame(stack) ?: parseTopJsFrame(componentStack)
    throwable.stackTrace =
        arrayOf(
            StackTraceElement(
                JS_PSEUDO_CLASS,
                frame?.function ?: ANONYMOUS,
                frame?.file,
                frame?.line ?: -1,
            ),
        )
    return throwable
}
