package com.qlarr.app.ui.common.error

import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException

class ServerErrorMessageTest {
    @Test
    fun `returns what the server answered`() {
        val body = """{"message":"File too large: 11 MB.","error":"FileTooBigException"}"""

        assertEquals(body, httpError(413, body).serverErrorMessage())
    }

    @Test
    fun `is still readable after checking for an already synced response`() {
        val body = """{"message":"Invalid response","error":"InvalidResponse"}"""
        val error = httpError(400, body)

        assertFalse(error.isAlreadySynced())

        assertEquals(body, error.serverErrorMessage())
    }

    @Test
    fun `an already synced response is still recognised`() {
        assertTrue(httpError(400, """{"error":"ResponseAlreadySyncedException"}""").isAlreadySynced())
    }

    @Test
    fun `is null when there is no server answer`() {
        assertNull(httpError(500, "").serverErrorMessage())
        assertNull(IOException("no connection").serverErrorMessage())
    }

    private fun httpError(
        code: Int,
        body: String,
    ) = HttpException(Response.error<Unit>(code, body.toResponseBody()))
}
