package com.hippo.ehviewer.ui.main

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.model.BaseGalleryInfo
import com.hippo.ehviewer.client.data.GalleryVersionNode
import com.hippo.ehviewer.client.data.GalleryVersionRef
import com.hippo.ehviewer.client.data.IncrementalDiscoveryIssue
import com.hippo.ehviewer.client.parser.Limits
import com.hippo.ehviewer.download.IncrementalPhase
import com.hippo.ehviewer.download.IncrementalPreview
import com.hippo.ehviewer.download.IncrementalSourcePreview
import com.hippo.ehviewer.download.IncrementalStatus
import com.hippo.ehviewer.download.canAttemptIncrementalDownload
import com.hippo.ehviewer.ui.GalleryVersionTimelineNode
import com.hippo.ehviewer.ui.IncrementalProgressDialog
import com.hippo.ehviewer.ui.VersionDownloadStatus
import com.hippo.ehviewer.ui.VersionFavoriteStatus
import com.hippo.ehviewer.ui.VersionStatusAction
import com.hippo.ehviewer.ui.rememberGalleryVersionColumnWidth
import com.hippo.ehviewer.ui.screen.SearchExpressionEditor
import com.materialkolor.hct.Hct
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "en-rUS-w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryDialogUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun quotaUsesExactThresholdsAndRequiresAKnownLimit() {
        assertNull(Limits(0, -1, 0).quotaLevel())
        assertNull(Limits(0, 0, 0).quotaLevel())
        assertEquals(ImageQuotaLevel.Available, Limits(75, 100, 0).quotaLevel())
        assertEquals(ImageQuotaLevel.NearLimit, Limits(76, 100, 0).quotaLevel())
        assertEquals(ImageQuotaLevel.NearLimit, Limits(99, 100, 0).quotaLevel())
        assertEquals(ImageQuotaLevel.Exhausted, Limits(100, 100, 0).quotaLevel())
        assertEquals(ImageQuotaLevel.Exhausted, Limits(101, 100, 0).quotaLevel())
        assertEquals(ImageQuotaLevel.NearLimit, Limits(Int.MAX_VALUE - 1, Int.MAX_VALUE, 0).quotaLevel())
    }

    @Test
    fun quotaTintsFollowTheThemeAndRetainTheirHueAndContrast() {
        val blue = Color(0xFF415E99)
        val purple = Color(0xFF7D408B)
        val light = Color(0xFFEDEBF3)
        val dark = Color(0xFF26232B)
        val hueRanges = mapOf(
            ImageQuotaLevel.Available to 130.0..160.0,
            ImageQuotaLevel.NearLimit to 76.0..108.0,
            ImageQuotaLevel.Exhausted to 10.0..40.0,
        )
        for ((level, hues) in hueRanges) {
            assertNotEquals(level.tint(blue, light), level.tint(purple, light))
            for (background in listOf(light, dark)) {
                val tint = level.tint(blue, background)
                assertTrue(Hct.fromInt(tint.toArgb()).hue in hues)
                val first = tint.luminance()
                val second = background.luminance()
                assertTrue((maxOf(first, second) + 0.05f) / (minOf(first, second) + 0.05f) >= 3f)
            }
        }
    }

    @Test
    fun quotaTipCanBeAcknowledgedOrTurnedOffFromItsIcon() {
        compose.setContent {
            MaterialTheme {
                var enabled by remember { mutableStateOf(true) }
                AlertDialog(
                    onDismissRequest = {},
                    confirmButton = {},
                    title = { ImageQuotaTitle(ImageQuotaLevel.NearLimit.takeIf { enabled }) { enabled = false } },
                    text = { Text("Quota figures") },
                )
            }
        }

        compose.onNodeWithText("Image Limits").assertExists()
        val icon = compose.onNodeWithContentDescription("Approaching the image limit")
        icon.performClick()
        compose.onNodeWithText("Image Limits Usage Tip").assertExists()
        compose.onNodeWithText("Got it").performClick()
        compose.onNodeWithText("Image Limits Usage Tip").assertDoesNotExist()
        icon.performClick()
        compose.onNodeWithText("Turn off tip").performClick()
        compose.onNodeWithText("Image Limits Usage Tip").assertDoesNotExist()
        icon.assertDoesNotExist()
        compose.onNodeWithText("Quota figures").assertExists()
    }

    @Test
    fun versionOffersIncrementalDownloadBeforeAnySourceHasBeenFound() {
        val ref = GalleryVersionRef(1234L, "abcdef1234")
        assertTrue(canAttemptIncrementalDownload(ref, null, DownloadInfo.STATE_NONE))
        assertTrue(canAttemptIncrementalDownload(ref, ref.token, DownloadInfo.STATE_FAILED))
        assertFalse(canAttemptIncrementalDownload(ref, "different", DownloadInfo.STATE_NONE))
        assertFalse(canAttemptIncrementalDownload(GalleryVersionRef(1234L, null), null, DownloadInfo.STATE_NONE))
        assertTrue(canAttemptIncrementalDownload(ref, ref.token, DownloadInfo.STATE_WAIT))
        assertTrue(canAttemptIncrementalDownload(ref, ref.token, DownloadInfo.STATE_DOWNLOAD))
        assertFalse(canAttemptIncrementalDownload(ref, ref.token, DownloadInfo.STATE_FINISH))
        var attempts = 0
        compose.setContent {
            MaterialTheme {
                GalleryVersionTimelineNode(
                    node = GalleryVersionNode(ref.copy(token = null), title = "Version"),
                    roles = emptyList(),
                    columnWidth = rememberGalleryVersionColumnWidth(null),
                    first = true,
                    last = true,
                    solidBefore = false,
                    solidAfter = false,
                    onNavigate = {},
                    onCopy = {},
                    statusAction = { VersionStatusAction(VersionDownloadStatus.Missing, VersionFavoriteStatus.Absent, { attempts++ }, {}) },
                )
            }
        }
        compose.onNodeWithContentDescription("Not in the download list · Not favorited").performClick()
        compose.runOnIdle { assertEquals(1, attempts) }
    }

    @Test
    fun incrementalPreviewShowsThreeStepsAndContinuesOnlyAfterPauseAuthorization() {
        val gallery = BaseGalleryInfo(1234L, "abcdef1234", title = "Target version")
        val source = IncrementalSourcePreview(GalleryVersionRef(1235L, "0123456789"), "Local version", DownloadInfo.STATE_DOWNLOAD)
        var authorization: Boolean? = null
        compose.setContent {
            MaterialTheme {
                var phase by remember { mutableStateOf(IncrementalPhase.Review) }
                IncrementalProgressDialog(
                    IncrementalStatus(gallery, phase = phase, preview = IncrementalPreview(listOf(source), 2, 3, 0, 8), reused = 1, planned = 3),
                    dismiss = {},
                    galleryTitle = "Target version",
                    cancel = {},
                    continueDownload = { pause ->
                        authorization = pause
                        phase = IncrementalPhase.Copying
                    },
                    normalDownload = {},
                )
            }
        }

        compose.onNodeWithText("Prepare").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithText("Preview").assertIsSelected().assertHasNoClickAction()
        compose.onNodeWithText("Execute").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithText("Continue").assertIsNotEnabled()
        compose.onNodeWithText("Download normally").assertIsEnabled()
        compose.onNodeWithText("8 pages total").assertExists()
        compose.onNodeWithText("Expected reuse").assertExists()
        compose.onNodeWithText("Expected download").assertExists()
        compose.onNodeWithText("Reuse sources (1)").assertExists()
        compose.onNodeWithText("Local version").assertExists()
        val heading = compose.onNodeWithText("Incremental download")
        val beforeScroll = heading.fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("Pause related downloads to reuse their saved pages").performScrollTo()
        assertEquals(beforeScroll, heading.fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithText("Pause related downloads to reuse their saved pages").performClick()
        compose.runOnIdle { assertNull(authorization) }
        compose.onNodeWithText("Continue").performClick()
        compose.onNodeWithText("Execute").assertIsSelected()
        compose.onNodeWithText("Reusing images 1/3").assertExists()
        compose.runOnIdle { assertEquals(true, authorization) }
    }

    @Test
    fun incrementalZeroPreviewKeepsOrdinaryDownloadAndStepperVisibleAtLargeFontSize() {
        val gallery = BaseGalleryInfo(1234L, "abcdef1234", title = "Target version")
        var ordinary = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.65f)) {
                MaterialTheme(darkColorScheme()) {
                    IncrementalProgressDialog(
                        IncrementalStatus(gallery, IncrementalPhase.Review, preview = IncrementalPreview(emptyList(), 1, 0, 0, 8)),
                        dismiss = {},
                        cancel = {},
                        galleryTitle = "Target version",
                        normalDownload = { ordinary++ },
                    )
                }
            }
        }

        compose.onNodeWithText("Prepare").assertIsDisplayed()
        compose.onNodeWithText("Preview").assertIsDisplayed()
        compose.onNodeWithText("Execute").assertIsDisplayed()
        compose.onNodeWithText("8 pages total").assertIsDisplayed()
        compose.onNodeWithText("No matching pages were found in the available sources.").assertExists()
        compose.onNodeWithText("Continue").assertIsNotEnabled()
        compose.onNodeWithText("Download normally").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, ordinary) }
    }

    @Test
    fun incrementalErrorsKeepRetryAndOrdinaryDownloadInTheDialog() {
        val gallery = BaseGalleryInfo(1234L, "abcdef1234", title = "Target version")
        var retries = 0
        compose.setContent {
            MaterialTheme {
                var phase by remember { mutableStateOf(IncrementalPhase.DiscoveryFailed) }
                IncrementalProgressDialog(
                    IncrementalStatus(gallery, phase = phase, discoveryIssue = IncrementalDiscoveryIssue.Gnd),
                    dismiss = {},
                    cancel = {},
                    galleryTitle = "Target version",
                    retry = {
                        retries++
                        phase = IncrementalPhase.AnalysisFailed
                    },
                    normalDownload = {},
                )
            }
        }
        compose.onNodeWithText("Prepare").assertIsSelected()
        compose.onNodeWithText("Couldn’t read the gallery version list.").assertExists()
        compose.onNodeWithText("Download normally").assertIsEnabled()
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithText("Preview").assertIsSelected()
        compose.onNodeWithText("Page information is incomplete. A reuse estimate is unavailable.").assertExists()
        compose.onNodeWithText("Download normally").assertIsEnabled()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test
    fun backgroundActionClosesProgressAndReopeningStillOffersCancellation() {
        val gallery = BaseGalleryInfo(1234L, "abcdef1234", title = "Preparing")
        var cancellations = 0
        compose.setContent {
            MaterialTheme {
                var shown by remember { mutableStateOf(true) }
                var phase by remember { mutableStateOf(IncrementalPhase.Copying) }
                TextButton(onClick = { shown = true }) { Text("Reopen progress") }
                if (shown) {
                    IncrementalProgressDialog(
                        IncrementalStatus(gallery, phase = phase, reused = 2, planned = 5),
                        dismiss = { shown = false },
                        galleryTitle = "Preparing",
                        cancel = {
                            cancellations++
                            phase = IncrementalPhase.Cancelled
                        },
                        normalDownload = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Run in background").performClick()
        compose.onNodeWithText("Run in background").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, cancellations) }
        compose.onNodeWithText("Reopen progress").performClick()
        compose.onNodeWithText("Reusing images 2/5").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Preparation cancelled. 2 copied images were kept.").assertExists()
        compose.runOnIdle { assertEquals(1, cancellations) }
    }

    @Test
    fun timelineTimestampStaysOnOneLineOnANarrowPhone() {
        val posted = "2028-08-28 08:58"
        val node = GalleryVersionNode(GalleryVersionRef(12345678L, null), posted = posted, pages = 128, sizeText = "128.8 MB")
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(320.dp)) {
                    GalleryVersionTimelineNode(
                        node = node,
                        roles = emptyList(),
                        columnWidth = rememberGalleryVersionColumnWidth(posted),
                        first = true,
                        last = true,
                        solidBefore = false,
                        solidAfter = false,
                        onNavigate = {},
                        onCopy = {},
                    )
                }
            }
        }
        val result = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(posted, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(result) }
        assertEquals(1, result.single().lineCount)
    }

    @Test
    fun sharedVersionCardShowsItsIncrementalActionOnlyWhenAvailable() {
        val availability = mutableStateOf(false)
        var opens = 0
        compose.setContent {
            MaterialTheme(colorScheme = if (availability.value) darkColorScheme() else lightColorScheme()) {
                Box(Modifier.width(320.dp)) {
                    GalleryVersionTimelineNode(
                        node = GalleryVersionNode(GalleryVersionRef(12345678L, null), title = "Fixture version", pages = 12),
                        roles = emptyList(),
                        columnWidth = rememberGalleryVersionColumnWidth(null),
                        first = true,
                        last = true,
                        solidBefore = false,
                        solidAfter = false,
                        onNavigate = {},
                        onCopy = {},
                        statusAction = if (availability.value) ({ VersionStatusAction(VersionDownloadStatus.Missing, VersionFavoriteStatus.Absent, { opens++ }, {}) }) else null,
                    )
                }
            }
        }
        val action = compose.onNodeWithContentDescription("Not in the download list · Not favorited")
        action.assertDoesNotExist()
        compose.runOnIdle { availability.value = true }
        action.assertExists()
        action.performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(0, opens) }
        action.performClick()
        assertEquals(1, opens)
    }

    @Test
    fun saveProgressIsAnIconToggleBeforeCopyAndPaste() {
        compose.setContent {
            val context = LocalContext.current
            var saveProgress by remember { mutableStateOf(false) }
            MaterialTheme {
                with(context) {
                    SearchExpressionEditor(
                        raw = "scenery",
                        onChange = {},
                        expression = "scenery",
                        isError = false,
                        saveProgress = saveProgress,
                        onSaveProgressChange = { saveProgress = it },
                    )
                }
            }
        }

        val progress = compose.onNodeWithContentDescription("Save progress").assertIsOff()
        val copy = compose.onNodeWithContentDescription("Copy search expression")
        val paste = compose.onNodeWithContentDescription("Paste search expression")
        assertTrue(progress.fetchSemanticsNode().boundsInRoot.left < copy.fetchSemanticsNode().boundsInRoot.left)
        assertTrue(copy.fetchSemanticsNode().boundsInRoot.left < paste.fetchSemanticsNode().boundsInRoot.left)
        progress.performClick().assertIsOn()
    }

    @Test
    fun longTagKeepsItsFullTextInAScrollablePreview() {
        val value = "parody:" + "blue archive ".repeat(24).trim()
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(240.dp)) { TagActionLabel("Search", value) }
            }
        }

        compose.onNodeWithText("Search").assertExists()
        compose.onNodeWithText(value).assertExists()
        val key = SemanticsProperties.HorizontalScrollAxisRange
        val scrollable = compose.onNode(SemanticsMatcher.keyIsDefined(key), useUnmergedTree = true)
        assertTrue(scrollable.fetchSemanticsNode().config[key].maxValue() > 0f)
    }
}
