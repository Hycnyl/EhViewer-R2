// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.ui.main

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.search.TagIdentity
import com.hippo.ehviewer.ui.search.TagCatalogItem
import com.hippo.ehviewer.ui.theme.CustomMotionScheme
import com.hippo.ehviewer.ui.tools.DialogState
import com.hippo.ehviewer.ui.tools.awaitSelectDate
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "en-rUS-w360dp-h740dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun dateModesSettleBeforeKeyboardFocus() {
        val dialogs = DialogState()
        val initial = 1735689600000L
        var result: Long? = null
        compose.setContent {
            MaterialTheme(motionScheme = CustomMotionScheme) {
                Box {
                    with(dialogs) {
                        LaunchedEffect(Unit) { result = awaitSelectDate(R.string.go_to, initial) }
                        Place()
                    }
                }
            }
        }
        val dialog = compose.onNode(isDialog())
        val heading = compose.onNodeWithText("Go to")
        val ok = compose.onNodeWithText("OK", ignoreCase = true)
        val top = heading.fetchSemanticsNode().boundsInRoot.top
        fun height(): Int {
            assertEquals(top, heading.fetchSemanticsNode().boundsInRoot.top, 0f)
            return (ok.fetchSemanticsNode().boundsInRoot.bottom - top).toInt()
        }
        fun switch(mode: String): List<Int> {
            val sizes = mutableListOf(height())
            compose.onNodeWithContentDescription(mode, substring = true, ignoreCase = true).performClick()
            repeat(40) {
                compose.mainClock.advanceTimeByFrame()
                sizes.add(height())
            }
            println("LAYOUT $mode heights=$sizes")
            return sizes
        }

        capture("calendar", dialog)
        compose.mainClock.autoAdvance = false
        val shrinking = switch("text input")
        capture("text", dialog)
        val expanding = switch("calendar input")
        compose.mainClock.autoAdvance = true
        ok.performClick()
        compose.runOnIdle { assertEquals(initial, result) }

        assertTrue(shrinking.first() > shrinking.last())
        assertEquals(shrinking.first(), expanding.last())
        assertTrue(shrinking.zipWithNext().all { (a, b) -> a >= b })
        assertTrue(expanding.zipWithNext().all { (a, b) -> a <= b })
        for (sizes in listOf(shrinking, expanding)) {
            assertTrue(sizes.distinct().size > 3)
            assertTrue(sizes.drop(17).all { it == sizes.last() })
        }
    }

    @Test
    fun tapsDismissOnlyOutsideTheVisibleDateSurface() {
        val dialogs = DialogState()
        compose.setContent {
            MaterialTheme(motionScheme = CustomMotionScheme) {
                Box {
                    with(dialogs) {
                        LaunchedEffect(Unit) { awaitSelectDate(R.string.go_to) }
                        Place()
                    }
                }
            }
        }
        compose.onNodeWithText("Go to").performTouchInput { click() }
        compose.onNodeWithContentDescription("text input", substring = true, ignoreCase = true).performTouchInput { click() }
        compose.onNodeWithContentDescription("calendar input", substring = true, ignoreCase = true).assertIsDisplayed()
        val dialog = compose.onNode(isDialog())
        dialog.performTouchInput { click(Offset(center.x, height - 8f)) }
        dialog.assertDoesNotExist()
    }

    @Test
    fun longFavoriteAndSearchChipsStaySeparated() {
        val name = "isekai de cheat nouryoku wo te ni shita ore wa genjitsu sekai wo mo musou suru"
        val first = requireNotNull(TagIdentity.from("parody", name))
        val second = requireNotNull(TagIdentity.from("parody", "$name 2"))
        val title = "在异世界获得超强能力的我,在现实世界照样无敌"
        var chosen: TagIdentity? = null
        var starred = false
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme(), motionScheme = CustomMotionScheme) {
                Surface(Modifier.width(304.dp).testTag("tags")) {
                    Column {
                        TagCatalogItem(first, true, false, title, { chosen = it }) {}
                        TagCatalogItem(second, false, true, "$title 2", { chosen = it }) { starred = true }
                    }
                }
            }
        }
        val above = compose.onNodeWithText(first.qualifiedName).assertIsDisplayed()
        val below = compose.onNodeWithText(second.qualifiedName).assertIsDisplayed()
        val gap = below.fetchSemanticsNode().boundsInRoot.top - above.fetchSemanticsNode().boundsInRoot.bottom
        println("LAYOUT tag gap=$gap")
        capture("long-tags", compose.onNodeWithTag("tags"))
        above.performClick()
        assertEquals(first, chosen)
        compose.onNodeWithContentDescription("Favorite tag", ignoreCase = true).performClick()
        assertTrue(starred)
        assertTrue(gap >= 4f)
    }

    private fun capture(name: String, node: SemanticsNodeInteraction) {
        val file = File("build/reports/gallery-layout/$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(node.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
