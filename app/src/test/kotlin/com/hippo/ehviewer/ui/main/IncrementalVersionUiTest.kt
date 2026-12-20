// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.ui.main

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.model.BaseGalleryInfo
import com.hippo.ehviewer.client.data.GalleryVersionNode
import com.hippo.ehviewer.client.data.GalleryVersionRef
import com.hippo.ehviewer.client.data.GalleryVersionRole
import com.hippo.ehviewer.download.IncrementalPhase
import com.hippo.ehviewer.download.IncrementalPreview
import com.hippo.ehviewer.download.IncrementalSourcePreview
import com.hippo.ehviewer.download.IncrementalStatus
import com.hippo.ehviewer.ui.GalleryVersionTimelineNode
import com.hippo.ehviewer.ui.IncrementalProgressDialog
import com.hippo.ehviewer.ui.VersionCleanupChoice
import com.hippo.ehviewer.ui.VersionCleanupDialog
import com.hippo.ehviewer.ui.VersionDownloadStatus
import com.hippo.ehviewer.ui.VersionFavoriteStatus
import com.hippo.ehviewer.ui.VersionStatusAction
import com.hippo.ehviewer.ui.rememberGalleryVersionColumnWidth
import com.hippo.ehviewer.ui.screen.GalleryDetailPrimaryActions
import com.hippo.ehviewer.ui.screen.GalleryDownloadButton
import com.hippo.ehviewer.ui.screen.rememberGalleryIncrementalMode
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "en-rUS-w360dp-h740dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IncrementalVersionUiTest {
    @get:Rule val compose = createComposeRule()

    private val target = BaseGalleryInfo(100L, "abcdef1234", title = "Sample gallery · revised edition", pages = 346)
    private val ref = GalleryVersionRef(target.gid, target.token)

    @Test
    fun rendersNarrowLightTheme() = renderDialogs(dark = false)

    @Test
    fun rendersNarrowDarkTheme() = renderDialogs(dark = true)

    private fun renderDialogs(dark: Boolean) {
        val theme = if (dark) "dark" else "light"
        val sources = List(12) { i ->
            IncrementalSourcePreview(GalleryVersionRef(101L + i, target.token), "Local gallery version ${i + 1}", DownloadInfo.STATE_NONE)
        }
        var screen by mutableIntStateOf(0)
        compose.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                if (screen == 0) {
                    IncrementalProgressDialog(
                        IncrementalStatus(target, phase = IncrementalPhase.Review, preview = IncrementalPreview(sources, existing = 26, planned = 224, plannedWithoutPausing = 224, total = 346)),
                        dismiss = {},
                        cancel = {},
                        galleryTitle = target.title.orEmpty(),
                        normalDownload = {},
                    )
                } else {
                    VersionCleanupDialog(target.title.orEmpty(), hasDownload = true, hasFavorite = true, dismiss = {}, confirm = {})
                }
            }
        }

        val header = compose.onNodeWithText("Incremental download")
        val footer = compose.onNodeWithText("Continue")
        val headerBounds = header.fetchSemanticsNode().boundsInRoot
        val footerBounds = footer.fetchSemanticsNode().boundsInRoot
        val step = compose.onNodeWithText("Preview")
        assertTrue(step.fetchSemanticsNode().boundsInRoot.bottom <= compose.onNodeWithText(target.title.orEmpty()).fetchSemanticsNode().boundsInRoot.top)
        val dialog = compose.onNode(isDialog())
        capture("$theme-preview", dialog)
        compose.onNodeWithText("Local gallery version 12").performScrollTo().assertIsDisplayed()
        step.assertIsNotDisplayed()
        compose.onNodeWithText(target.title.orEmpty()).assertIsNotDisplayed()
        assertEquals(headerBounds, header.fetchSemanticsNode().boundsInRoot)
        assertEquals(footerBounds, footer.fetchSemanticsNode().boundsInRoot)
        capture("$theme-preview-scrolled", dialog)

        compose.runOnIdle { screen = 1 }
        capture("$theme-cleanup", dialog)
    }

    @Test
    fun statusAndCapsuleLight() = renderStatusAndCapsule(dark = false)

    @Test
    fun statusAndCapsuleDark() = renderStatusAndCapsule(dark = true)

    private fun assertCentered(label: String) {
        val capsule = compose.onNodeWithTag("capsule", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val text = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(label, capsule.center.x, text.center.x, 0.5f)
        // Both fixtures use mdpi. The 28 dp circle is centered in the trailing 48 dp touch area.
        assertTrue(text.right <= capsule.right - 38f)
        println("$label: capsuleCenter=${capsule.center.x}, textCenter=${text.center.x}")
    }

    private fun renderStatusAndCapsule(dark: Boolean) {
        val theme = if (dark) "dark" else "light"
        var screen by mutableIntStateOf(1)
        var opens = 0
        var reads = 0
        compose.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                when (screen) {
                    1 -> ActionFixture(ref, expanded = false, onIncremental = { opens++ }, onRead = { reads++ })
                    2 -> Surface(Modifier.fillMaxWidth().testTag("icons")) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            VersionDownloadStatus.entries.forEachIndexed { index, download ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(download.name, Modifier.weight(1.2f), style = MaterialTheme.typography.bodySmall)
                                    for (favorite in VersionFavoriteStatus.entries) {
                                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                            VersionStatusAction(download, favorite, if (index < 2) ({ opens++ }) else null, {})
                                            Text(favorite.name, style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> Box(Modifier.testTag("version")) {
                        VersionCard(download = VersionDownloadStatus.Incomplete, onOpen = {}, onClean = {}, onNavigate = {})
                    }
                }
            }
        }

        val toggle = compose.onNodeWithContentDescription("Switch to incremental download")
        val main = compose.onNodeWithText("Download")
        val read = compose.onNodeWithText("Read")
        val mainBounds = main.fetchSemanticsNode().boundsInRoot
        val toggleBounds = toggle.fetchSemanticsNode().boundsInRoot
        assertTrue(mainBounds.right <= toggleBounds.left)
        assertTrue(toggleBounds.right <= read.fetchSemanticsNode().boundsInRoot.left)
        assertCentered("Download")
        capture("$theme-detail-ordinary", compose.onNodeWithTag("actions"))
        toggle.performTouchInput { click() }
        compose.runOnIdle { assertEquals(0, opens) }
        assertCentered("Incremental download")
        capture("$theme-detail-incremental", compose.onNodeWithTag("actions"))
        compose.onNodeWithText("Incremental download").performTouchInput { click() }
        read.performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, opens)
            assertEquals(1, reads)
            screen = 2
        }

        capture("$theme-six-statuses", compose.onNodeWithTag("icons"))
        compose.runOnIdle { screen = 3 }
        compose.onNodeWithText("First").assertIsDisplayed()
        compose.onNodeWithText("Viewing").assertExists()
        compose.onNodeWithText("Latest").assertIsDisplayed()
        compose.onNodeWithText("Expunged: False").assertIsDisplayed()
        val status = compose.onNodeWithContentDescription("Download incomplete · Favorited")
        assertEquals(32f, status.fetchSemanticsNode().boundsInRoot.width, 0f)
        capture("$theme-version-card", compose.onNodeWithTag("version"))
    }

    @Config(qualifiers = "en-rUS-w800dp-h640dp-mdpi")
    @Test
    fun wideDetailKeepsSeparateActionsAndResetsMode() {
        var selected by mutableStateOf(ref)
        var state by mutableIntStateOf(DownloadInfo.STATE_NONE)
        var opened = 0
        var resumed = 0
        var removed = 0
        compose.setContent {
            MaterialTheme {
                ActionFixture(selected, true, state, { opened++ }, {}, { resumed++ }, { removed++ })
            }
        }
        assertCentered("Idle")
        compose.onNodeWithContentDescription("Switch to incremental download").performClick()
        assertCentered("Incremental download")
        compose.onNodeWithText("Incremental download").performClick()
        compose.runOnIdle {
            assertEquals(1, opened)
            assertEquals(0, resumed)
            selected = ref.copy(gid = 200)
        }
        val toggle = compose.onNodeWithContentDescription("Switch to incremental download")
        compose.onNodeWithText("Idle").performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(1, removed) }
        toggle.performClick()
        compose.runOnIdle { state = DownloadInfo.STATE_FINISH }
        compose.onNodeWithText("Downloaded").assertIsDisplayed()
        compose.onNodeWithContentDescription("Switch to normal download").assertDoesNotExist()
        compose.runOnIdle { state = DownloadInfo.STATE_INVALID }
        toggle.assertIsDisplayed()
        compose.onNodeWithText("Download").assertIsDisplayed()
    }

    @Test
    fun cleanupResetsFileDeletionWithParent() {
        var result: VersionCleanupChoice? = null
        var dark by mutableStateOf(false)
        compose.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                VersionCleanupDialog(target.title.orEmpty(), hasDownload = true, hasFavorite = true, dismiss = {}, confirm = { result = it })
            }
        }
        val remove = compose.onNodeWithText("Remove download item")
        val files = compose.onNodeWithText("Delete image files")
        val confirm = compose.onNodeWithText("OK")
        confirm.assertIsNotEnabled()
        files.assertIsNotEnabled()
        capture("light-cleanup-default", compose.onNode(isDialog()))
        remove.performClick()
        files.assertIsEnabled().performClick()
        remove.performClick()
        confirm.assertIsNotEnabled()
        files.assertIsNotEnabled()
        compose.runOnIdle { dark = true }
        remove.performClick()
        capture("dark-cleanup-parent", compose.onNode(isDialog()))
        confirm.performClick()
        compose.runOnIdle { assertEquals(VersionCleanupChoice(true, false, false), result) }
    }

    @Test
    fun versionIconNeverNavigatesAndCleanupKeepsIndependentChoices() {
        var download by mutableStateOf(VersionDownloadStatus.Incomplete)
        var showCleanup by mutableStateOf(false)
        var opened = 0
        var navigated = 0
        var selection: VersionCleanupChoice? = null
        compose.setContent {
            MaterialTheme {
                VersionCard(download, { opened++ }, { showCleanup = true }, { navigated++ })
                if (showCleanup) {
                    VersionCleanupDialog(
                        target.title.orEmpty(),
                        hasDownload = true,
                        hasFavorite = true,
                        dismiss = { showCleanup = false },
                        confirm = {
                            selection = it
                            showCleanup = false
                        },
                    )
                }
            }
        }

        compose.onNodeWithContentDescription("Download incomplete · Favorited").performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, opened)
            download = VersionDownloadStatus.Complete
        }
        val finished = compose.onNodeWithContentDescription("Downloaded · Favorited")
        finished.assertHasClickAction().performTouchInput { click() }
        compose.runOnIdle {
            assertEquals("This version is already downloaded. Long press to clean up.", ShadowToast.getTextOfLatestToast())
            assertEquals(1, opened)
            assertEquals(0, navigated)
        }
        compose.onNode(isDialog()).assertDoesNotExist()
        finished.performTouchInput { longClick() }
        val remove = compose.onNodeWithText("Remove download item")
        val files = compose.onNodeWithText("Delete image files")
        val favorite = compose.onNodeWithText("Remove from favorites")
        val confirm = compose.onNodeWithText("OK")
        confirm.assertIsNotEnabled()
        files.assertIsNotEnabled()
        remove.performClick()
        confirm.assertIsEnabled()
        files.assertIsEnabled().performClick()
        remove.performClick()
        files.assertIsNotEnabled()
        confirm.assertIsNotEnabled()
        favorite.performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(null, selection) }
        finished.performTouchInput { longClick() }
        confirm.assertIsNotEnabled()
        favorite.performClick()
        confirm.performClick()
        compose.runOnIdle {
            assertEquals(VersionCleanupChoice(false, false, true), selection)
            assertEquals(1, opened)
            assertEquals(0, navigated)
        }
    }

    @Composable
    private fun ActionFixture(
        selected: GalleryVersionRef,
        expanded: Boolean,
        state: Int = DownloadInfo.STATE_INVALID,
        onIncremental: () -> Unit,
        onRead: () -> Unit,
        onResume: () -> Unit = {},
        onRemove: () -> Unit = {},
    ) {
        val canSwitch = state != DownloadInfo.STATE_FINISH
        var incremental by rememberGalleryIncrementalMode(selected, canSwitch)
        Surface(Modifier.fillMaxWidth().testTag("actions")) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(target.title.orEmpty(), style = MaterialTheme.typography.titleLarge)
                GalleryDetailPrimaryActions(
                    expanded = expanded,
                    readText = "Read",
                    onRead = onRead,
                    download = { placement ->
                        GalleryDownloadButton(
                            state, true, onResume, onResume, {}, onRead, onRemove,
                            modifier = placement.testTag("capsule"),
                            incremental = incremental,
                            onOpenIncremental = onIncremental.takeIf { canSwitch },
                            onToggleMode = ({ incremental = !incremental }).takeIf { canSwitch },
                        )
                    },
                )
            }
        }
    }

    @Composable
    private fun VersionCard(download: VersionDownloadStatus, onOpen: () -> Unit, onClean: () -> Unit, onNavigate: () -> Unit) {
        GalleryVersionTimelineNode(
            node = GalleryVersionNode(ref, title = target.title.orEmpty(), posted = "2026-12-11 13:50", pages = target.pages, sizeText = "127 MB", expunged = false),
            roles = listOf(GalleryVersionRole.FIRST, GalleryVersionRole.VIEWED, GalleryVersionRole.LATEST),
            columnWidth = rememberGalleryVersionColumnWidth(null),
            first = true,
            last = true,
            solidBefore = false,
            solidAfter = false,
            onNavigate = { onNavigate() },
            onCopy = {},
            navigateOnCardClick = true,
            statusAction = { VersionStatusAction(download, VersionFavoriteStatus.Present, onOpen.takeUnless { download == VersionDownloadStatus.Complete }, onClean) },
        )
    }

    private fun capture(name: String, node: SemanticsNodeInteraction) {
        val file = File("build/reports/incremental-visuals/$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(node.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
