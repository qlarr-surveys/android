package com.qlarr.app.api.survey

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.jackson.JacksonConverterFactory

/** The local file is deleted right after this call returns, so a refused upload must throw. */
class UploadSurveyFileTest {
    @Test
    fun `an accepted upload returns`() {
        upload(200)
    }

    @Test
    fun `a refused upload throws`() {
        listOf(400, 401, 403, 413, 500, 503).forEach { code ->
            val error = assertThrows(HttpException::class.java) { upload(code) }
            assertEquals(code, error.code())
        }
    }

    private fun upload(responseCode: Int) =
        runBlocking {
            serviceAnswering(responseCode).uploadSurveyFile(
                "survey",
                "response",
                "stored-name",
                MultipartBody.Part.createFormData("file", "photo.jpg", "bytes".toRequestBody()),
            )
            Unit
        }

    private fun serviceAnswering(responseCode: Int): SurveyService {
        val client =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    Response
                        .Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(responseCode)
                        .message("")
                        .body("""{"size":5}""".toResponseBody("application/json".toMediaType()))
                        .build()
                }.build()
        return Retrofit
            .Builder()
            .baseUrl("http://localhost/")
            .addConverterFactory(JacksonConverterFactory.create(objectMapper))
            .client(client)
            .build()
            .create(SurveyService::class.java)
    }
}
