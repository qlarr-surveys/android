package com.qlarr.app.ui.common.error

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsErrorReportTest {
    @Test
    fun parsesV8FrameWithFunctionName() {
        val frame =
            parseTopJsFrame(
                """
                TypeError: Cannot read properties of undefined (reading 'code')
                    at onNext (http://mywebsite.com/assets/index-Bkl7wl81.js:1:48213)
                    at http://mywebsite.com/assets/index-Bkl7wl81.js:1:9120
                """.trimIndent(),
            )
        assertEquals(JsFrame("onNext", "index-Bkl7wl81.js", 1), frame)
    }

    @Test
    fun parsesV8FrameWithoutFunctionName() {
        val frame =
            parseTopJsFrame(
                "Error: boom\n    at http://mywebsite.com/assets/index-Bkl7wl81.js:42:9120",
            )
        assertEquals(JsFrame("<anonymous>", "index-Bkl7wl81.js", 42), frame)
    }

    @Test
    fun parsesWebkitFrame() {
        val frame = parseTopJsFrame("onNext@http://mywebsite.com/assets/index.js:7:19")
        assertEquals(JsFrame("onNext", "index.js", 7), frame)
    }

    @Test
    fun stripsQueryStringFromFileName() {
        val frame = parseTopJsFrame("    at boot (http://mywebsite.com/a/main.js?v=3:12:4)")
        assertEquals("main.js", frame?.file)
    }

    @Test
    fun returnsNullWhenNoFrameIsPresent() {
        assertNull(parseTopJsFrame(null))
        assertNull(parseTopJsFrame(""))
        assertNull(parseTopJsFrame("TypeError: something went wrong"))
    }

    @Test
    fun usesKindToPickExceptionType() {
        assertTrue(jsThrowable(KIND_JS_ERROR, "a", null, null) is JsError)
        assertTrue(jsThrowable(KIND_UNHANDLED_REJECTION, "a", null, null) is JsUnhandledRejection)
        assertTrue(jsThrowable(KIND_REACT_RENDER_ERROR, "a", null, null) is JsRenderError)
        assertTrue(jsThrowable(null, "a", null, null) is JsError)
        assertTrue(jsThrowable("something-new", "a", null, null) is JsError)
    }

    @Test
    fun fallsBackToPlaceholderMessage() {
        assertEquals("Unknown JavaScript error", jsThrowable(null, null, null, null).message)
        assertEquals("Unknown JavaScript error", jsThrowable(null, "   ", null, null).message)
    }

    @Test
    fun replaysTopJsFrameAsStackTrace() {
        val throwable =
            jsThrowable(
                kind = KIND_JS_ERROR,
                message = "boom",
                stack = "Error: boom\n    at onNext (http://mywebsite.com/a/index.js:1:48213)",
                componentStack = null,
            )
        val top = throwable.stackTrace.single()
        assertEquals("js", top.className)
        assertEquals("onNext", top.methodName)
        assertEquals("index.js", top.fileName)
        assertEquals(1, top.lineNumber)
    }

    @Test
    fun fallsBackToComponentStackWhenStackIsMissing() {
        val throwable =
            jsThrowable(
                kind = KIND_REACT_RENDER_ERROR,
                message = "render failed",
                stack = null,
                componentStack = "    at QuestionView (http://mywebsite.com/a/index.js:3:77)",
            )
        assertEquals("QuestionView", throwable.stackTrace.single().methodName)
    }

    // Crashlytics groups by exception type plus stack trace, so two errors thrown at different
    // JS locations have to produce different synthetic frames or they collapse into one issue.
    @Test
    fun differentJsLocationsProduceDifferentFrames() {
        val first =
            jsThrowable(
                KIND_JS_ERROR,
                "boom",
                "    at onNext (http://mywebsite.com/a/index.js:1:48213)",
                null,
            )
        val second =
            jsThrowable(
                KIND_JS_ERROR,
                "boom",
                "    at onPrev (http://mywebsite.com/a/index.js:9:112)",
                null,
            )
        assertNotEquals(first.stackTrace.single(), second.stackTrace.single())
    }

    @Test
    fun unparseableStackStillYieldsAStackTraceElement() {
        val throwable = jsThrowable(KIND_JS_ERROR, "boom", "not a stack at all", null)
        val top = throwable.stackTrace.single()
        assertEquals("<anonymous>", top.methodName)
        assertEquals(-1, top.lineNumber)
    }
}
