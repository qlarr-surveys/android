package com.qlarr.app.ui.survey

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.qlarr.app.api.survey.PublishInfo
import com.qlarr.app.api.survey.SurveyNavigationData
import com.qlarr.app.business.survey.SurveyData
import com.qlarr.app.db.ResponseDao
import com.qlarr.app.db.model.Response
import com.qlarr.app.db.survey.PublishInfoEntity
import com.qlarr.app.db.survey.SurveyDao
import com.qlarr.app.db.survey.SurveyDataEntity
import com.qlarr.app.ui.common.FileUtils
import com.qlarr.surveyengine.model.exposed.NavigationIndex
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.time.LocalDateTime
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SurveyActivityCaptureTest {
    @get:Rule
    val cameraPermission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val surveyId = "survey-activity-capture-${UUID.randomUUID()}"
    private val responseId = UUID.randomUUID().toString()
    private val responseDao: ResponseDao by lazy { GlobalContext.get().get() }
    private val surveyDao: SurveyDao by lazy { GlobalContext.get().get() }

    @Before
    fun setUp() {
        Intents.init()
        FileUtils.getValidationJsonFile(context, surveyId).writeText("{}")
        runBlocking {
            surveyDao.insert(
                SurveyDataEntity(
                    id = surveyId,
                    cachedDesign = true,
                    cachedAllFiles = true,
                    creationDate = LocalDateTime.now(),
                    lastModified = LocalDateTime.now(),
                    startDate = null,
                    endDate = null,
                    quota = 0,
                    userQuota = 0,
                    publishInfoEntity = PublishInfoEntity(version = 1),
                    newVersionAvailable = false,
                    totalResponsesCount = 0,
                    syncedResponseCount = 0,
                    saveTimings = false,
                    backgroundAudio = false,
                    recordGps = false,
                    navigationData = SurveyNavigationData(),
                ),
            )
            responseDao.insert(
                Response(
                    id = responseId,
                    navigationIndex = NavigationIndex.Group("G1"),
                    isSynced = false,
                    lang = "en",
                    surveyId = surveyId,
                    startDate = LocalDateTime.now(),
                    submitDate = null,
                    values = mapOf("Q0.value" to "typed earlier"),
                    version = 1,
                    events = emptyList(),
                ),
            )
        }
    }

    @After
    fun tearDown() {
        Intents.release()
        runBlocking {
            responseDao.deleteById(responseId)
            surveyDao.deleteById(surveyId)
        }
        responseFile("any").parentFile?.deleteRecursively()
        FileUtils.getResourceFile(context, "any", surveyId).parentFile?.deleteRecursively()
    }

    private val survey =
        SurveyData(
            id = surveyId,
            cachedDesign = true,
            cachedAllFiles = true,
            creationDate = LocalDateTime.now(),
            lastModified = LocalDateTime.now(),
            startDate = null,
            endDate = null,
            name = "capture test",
            status = "active",
            usage = "web",
            surveyQuota = 0,
            userQuota = 0,
            publishInfo = PublishInfo(version = 1),
            newVersionAvailable = false,
            localResponsesCount = 1,
            localCompleteResponsesCount = 0,
            localUnsyncedResponsesCount = 0,
            syncedResponseCount = 0,
            totalResponseCount = 0,
            saveTimings = false,
            backgroundAudio = false,
            recordGps = false,
            description = "",
            imageUrl = "",
            surveyNavigationData = SurveyNavigationData(),
        )

    private fun launchSurvey(): ActivityScenario<SurveyActivity> =
        ActivityScenario.launch(SurveyActivity.createIntent(context, survey, responseId))

    private fun responseFile(name: String): File = FileUtils.getResponseFile(context, name, surveyId, responseId)

    private fun uriOf(file: File): Uri = FileProvider.getUriForFile(context, FileUtils.FILE_PROVIDER_AUTHORITY, file)

    private fun savedFile(key: String): Map<*, *>? =
        runBlocking { responseDao.get(responseId).values["$key.value"] as? Map<*, *> }

    private fun awaitSavedFile(key: String): Map<*, *>? {
        repeat(100) {
            savedFile(key)?.let { return it }
            Thread.sleep(100)
        }
        return savedFile(key)
    }

    private fun stubCamera(action: String, data: Intent?) {
        Intents
            .intending(hasAction(action))
            .respondWith(Instrumentation.ActivityResult(Activity.RESULT_OK, data))
    }

    @Test
    fun photoFromTheCameraLandsOnTheResponse() {
        stubCamera(MediaStore.ACTION_IMAGE_CAPTURE, null)
        launchSurvey().use { scenario ->
            val photo = responseFile("camera-photo").apply { writeBytes(ByteArray(2048)) }
            scenario.onActivity { it.takePhoto(uriOf(photo), "Q1", null) }
            val saved = awaitSavedFile("Q1")
            assertEquals("camera-photo", saved?.get("stored_filename"))
            assertEquals("captured-image.jpg", saved?.get("filename"))
            assertEquals(2048, saved?.get("size"))
        }
    }

    @Test
    fun videoFromTheCameraLandsOnTheResponse() {
        val clip =
            FileUtils
                .getResourceFile(context, "clip.mp4", surveyId)
                .apply { writeBytes(ByteArray(3 * 1024)) }
        stubCamera(MediaStore.ACTION_VIDEO_CAPTURE, Intent().setData(uriOf(clip)))
        launchSurvey().use { scenario ->
            scenario.onActivity { it.takeVideo("Q1", null) }
            val saved = awaitSavedFile("Q1")
            assertEquals("captured-video.mp4", saved?.get("filename"))
            assertEquals(3 * 1024, saved?.get("size"))
        }
    }

    @Test
    fun oversizedVideoFromTheCameraIsNotAttached() {
        val clip =
            FileUtils
                .getResourceFile(context, "big.mp4", surveyId)
                .apply { writeBytes(ByteArray(30 * 1024)) }
        stubCamera(MediaStore.ACTION_VIDEO_CAPTURE, Intent().setData(uriOf(clip)))
        launchSurvey().use { scenario ->
            scenario.onActivity { it.takeVideo("Q1", 10) }
            Thread.sleep(2000)
            assertNull(savedFile("Q1"))
            assertEquals("typed earlier", runBlocking { responseDao.get(responseId).values["Q0.value"] })
        }
    }

    @Test
    fun photoThatCannotBeCompressedStaysOnTheResponse() {
        stubCamera(MediaStore.ACTION_IMAGE_CAPTURE, null)
        launchSurvey().use { scenario ->
            val photo = responseFile("undecodable-photo").apply { writeBytes(ByteArray(30 * 1024)) }
            scenario.onActivity { it.takePhoto(uriOf(photo), "Q1", 10) }
            val saved = awaitSavedFile("Q1")
            assertEquals("undecodable-photo", saved?.get("stored_filename"))
            assertEquals(30 * 1024, saved?.get("size"))
        }
    }

    @Test
    fun photoStaysOnTheResponseAcrossARecreation() {
        stubCamera(MediaStore.ACTION_IMAGE_CAPTURE, null)
        launchSurvey().use { scenario ->
            val photo = responseFile("recreated-photo").apply { writeBytes(ByteArray(4096)) }
            scenario.onActivity { it.takePhoto(uriOf(photo), "Q1", null) }
            scenario.recreate()
            val saved = awaitSavedFile("Q1")
            assertEquals("recreated-photo", saved?.get("stored_filename"))
            assertEquals(4096, saved?.get("size"))
        }
    }
}
