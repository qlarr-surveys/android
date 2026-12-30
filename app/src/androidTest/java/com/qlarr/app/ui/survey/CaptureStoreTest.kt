package com.qlarr.app.ui.survey

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qlarr.app.db.QlarrDb
import com.qlarr.app.db.model.Response
import com.qlarr.app.ui.common.FileUtils
import com.qlarr.surveyengine.model.exposed.NavigationIndex
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDateTime
import java.util.UUID
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class CaptureStoreTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val surveyId = "capture-store-test-${UUID.randomUUID()}"
    private val responseId = UUID.randomUUID().toString()
    private val tooLarge = mutableListOf<Triple<Int, Int, Boolean>>()
    private var discarded = 0
    private lateinit var db: QlarrDb
    private lateinit var store: CaptureStore

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, QlarrDb::class.java).build()
        db.openHelper.writableDatabase.execSQL("PRAGMA foreign_keys = OFF")
        store =
            CaptureStore(
                context,
                surveyId,
                db.responseDao(),
                onTooLarge = { actual, max, compression ->
                    tooLarge +=
                        Triple(
                            actual,
                            max,
                            compression,
                        )
                },
                onDiscarded = { discarded++ },
            )
        insertResponse(mapOf("Q0.value" to "typed earlier"))
    }

    @After
    fun tearDown() {
        db.close()
        FileUtils.deleteSurveyDirectory(context, surveyId)
    }

    private fun insertResponse(values: Map<String, Any>) =
        runBlocking {
            db.responseDao().insert(
                Response(
                    id = responseId,
                    navigationIndex = NavigationIndex.Group("G1"),
                    isSynced = false,
                    lang = "en",
                    surveyId = surveyId,
                    startDate = LocalDateTime.now(),
                    submitDate = null,
                    values = values,
                    version = 1,
                    events = emptyList(),
                ),
            )
        }

    private fun savedValues() = runBlocking { db.responseDao().get(responseId).values }

    private fun savedFile(key: String) = savedValues()["$key.value"] as? Map<*, *>

    private fun responseFile(name: String) = FileUtils.getResponseFile(context, name, surveyId, responseId)

    private fun uriOf(file: File): Uri = FileProvider.getUriForFile(context, FileUtils.FILE_PROVIDER_AUTHORITY, file)

    private fun sourceFile(
        name: String,
        sizeKb: Int,
    ): Uri =
        uriOf(
            FileUtils
                .getResourceFile(context, name, surveyId)
                .apply { writeBytes(ByteArray(sizeKb * 1024)) },
        )

    private fun assertNothingAttached(key: String) {
        assertEquals(mapOf("Q0.value" to "typed earlier"), savedValues())
        assertNull(savedFile(key))
    }

    @Test
    fun barcodeIsSavedNextToEarlierAnswers() {
        runBlocking { store.saveBarcode(responseId, PendingOperation("Q1"), "4006381333931") }
        assertEquals(
            mapOf("Q0.value" to "typed earlier", "Q1.value" to "4006381333931"),
            savedValues(),
        )
    }

    @Test
    fun photoIsAttachedToItsQuestion() {
        val photo = responseFile("photo-1").apply { writeBytes(ByteArray(2048)) }
        runBlocking {
            store.savePhoto(
                responseId,
                PendingOperation("Q1", captureUri = uriOf(photo)),
            )
        }
        assertEquals("photo-1", savedFile("Q1")?.get("stored_filename"))
        assertEquals(2048, savedFile("Q1")?.get("size"))
        assertEquals("typed earlier", savedValues()["Q0.value"])
    }

    @Test
    fun oversizedPhotoIsSavedWithItsCompressedSize() {
        val photo = responseFile("photo-2")
        val bitmap = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888)
        val random = Random(1)
        bitmap.setPixels(
            IntArray(600 * 600) { random.nextInt() or (0xFF shl 24) },
            0,
            600,
            0,
            0,
            600,
            600,
        )
        photo.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it) }
        val original = photo.length()
        val maxKb = (original / 1024 / 2).toInt()
        runBlocking {
            store.savePhoto(
                responseId,
                PendingOperation("Q1", maxKb, captureUri = uriOf(photo)),
            )
        }
        assertTrue(photo.length() < original)
        assertEquals(photo.length().toInt(), savedFile("Q1")?.get("size"))
        assertEquals(listOf(Triple((original / 1024).toInt(), maxKb, true)), tooLarge)
    }

    @Test
    fun emptyPhotoIsDiscarded() {
        val photo = responseFile("photo-3").apply { createNewFile() }
        runBlocking {
            store.savePhoto(
                responseId,
                PendingOperation("Q1", captureUri = uriOf(photo)),
            )
        }
        assertNothingAttached("Q1")
        assertEquals(1, discarded)
    }

    @Test
    fun videoIsCopiedAndAttached() {
        val uri = sourceFile("clip.mp4", sizeKb = 3)
        runBlocking { store.saveVideo(responseId, PendingOperation("Q1"), uri) }
        val stored = savedFile("Q1")?.get("stored_filename").toString()
        assertEquals(3L * 1024, responseFile(stored).length())
        assertEquals("captured-video.mp4", savedFile("Q1")?.get("filename"))
    }

    @Test
    fun oversizedVideoIsRejected() {
        val uri = sourceFile("clip.mp4", sizeKb = 30)
        runBlocking { store.saveVideo(responseId, PendingOperation("Q1", maxSizeKb = 10), uri) }
        assertNothingAttached("Q1")
        assertEquals(listOf(Triple(30, 10, false)), tooLarge)
    }

    @Test
    fun documentKeepsItsNameAndReplacesThePreviousFile() {
        val previous = responseFile("previous").apply { writeBytes(ByteArray(10)) }
        insertResponse(
            mapOf(
                "Q1.value" to
                    mapOf(
                        "stored_filename" to "previous",
                        "filename" to "old.pdf",
                    ),
            ),
        )
        val uri = sourceFile("report.pdf", sizeKb = 4)
        val operation = PendingOperation("Q1", acceptedTypes = "image/png,application/pdf")
        runBlocking { store.saveDocument(responseId, operation, uri) }
        assertEquals("report.pdf", savedFile("Q1")?.get("filename"))
        assertFalse(previous.exists())
    }

    @Test
    fun documentOfAnUnacceptedTypeIsDiscarded() {
        val uri = sourceFile("report.pdf", sizeKb = 4)
        runBlocking {
            store.saveDocument(
                responseId,
                PendingOperation("Q1", acceptedTypes = "image/png"),
                uri,
            )
        }
        assertNothingAttached("Q1")
        assertEquals(1, discarded)
    }

    @Test
    fun unreadableDocumentIsDiscarded() {
        val uri = uriOf(File(context.filesDir, "$surveyId/missing.pdf"))
        runBlocking { store.saveDocument(responseId, PendingOperation("Q1"), uri) }
        assertNothingAttached("Q1")
        assertEquals(1, discarded)
    }

    @Test
    fun newPhotoReplacesThePreviousCapture() {
        val previous = responseFile("photo-old").apply { writeBytes(ByteArray(10)) }
        insertResponse(
            mapOf(
                "Q1.value" to
                    mapOf(
                        "stored_filename" to "photo-old",
                        "filename" to "captured-image.jpg",
                    ),
            ),
        )
        val photo = responseFile("photo-new").apply { writeBytes(ByteArray(2048)) }
        runBlocking {
            store.savePhoto(
                responseId,
                PendingOperation("Q1", captureUri = uriOf(photo)),
            )
        }
        assertEquals("photo-new", savedFile("Q1")?.get("stored_filename"))
        assertEquals(2048, savedFile("Q1")?.get("size"))
        assertFalse(previous.exists())
    }

    @Test
    fun emptyVideoIsDiscarded() {
        val uri = sourceFile("empty.mp4", sizeKb = 0)
        runBlocking { store.saveVideo(responseId, PendingOperation("Q1"), uri) }
        assertNothingAttached("Q1")
        assertEquals(1, discarded)
    }

    @Test
    fun oversizedVideoWithNoDeclaredSizeIsRejectedAfterTheCopy() {
        val responses = responseFile("probe").parentFile!!
        val source =
            FileUtils
                .getResourceFile(context, "no-declared-size.mp4", surveyId)
                .apply { writeBytes(ByteArray(30 * 1024)) }
        runBlocking {
            store.saveVideo(
                responseId,
                PendingOperation("Q1", maxSizeKb = 10),
                Uri.fromFile(source),
            )
        }
        assertNothingAttached("Q1")
        assertEquals(listOf(Triple(30, 10, false)), tooLarge)
        assertEquals(emptyList<String>(), responses.list()!!.toList())
    }
}
