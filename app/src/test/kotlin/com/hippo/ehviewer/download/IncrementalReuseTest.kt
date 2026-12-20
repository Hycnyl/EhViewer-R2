// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.download

import com.hippo.ehviewer.client.data.GalleryVersionLink
import com.hippo.ehviewer.client.data.GalleryVersionNode
import com.hippo.ehviewer.client.data.GalleryVersionRef
import com.hippo.ehviewer.client.data.relatedVersionRefs
import com.hippo.ehviewer.spider.IncrementalPage
import com.hippo.ehviewer.spider.IncrementalStorage
import com.hippo.ehviewer.spider.IndexedDownloadPages
import com.hippo.ehviewer.spider.RescuePageName
import com.hippo.ehviewer.spider.SpiderInfo
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncrementalReuseTest {
    private fun ref(gid: Long) = GalleryVersionRef(gid, gid.toString(16).padStart(10, '0'))

    private fun node(gid: Long, previous: Long?, verified: Boolean = true) = GalleryVersionNode(
        ref(gid),
        parent = previous?.let { GalleryVersionLink.to(ref(it)) } ?: GalleryVersionLink.None,
        parentVerified = verified,
    )

    @Test
    fun verifiedParentPathsAllowBothDirectionsAndSkipUnverifiedBranches() {
        val chain = listOf(node(1, null), node(3, 1), node(5, 3), node(7, 5), node(9, 7, verified = false)).associateBy { it.ref.gid }
        assertEquals(listOf(ref(1), ref(3), ref(5)), relatedVersionRefs(chain, ref(7)))
        assertEquals(listOf(ref(3), ref(5), ref(7)), relatedVersionRefs(chain, ref(1)))
        assertTrue(relatedVersionRefs(chain, ref(9)).isEmpty())
        assertTrue(relatedVersionRefs(chain + (1L to node(1, 7)), ref(5)).isEmpty())
    }

    @Test
    fun fingerprintIndexKeepsCandidatesInStorageOrderAndRespectsAuthoritativeBounds() {
        val token = "0123456789"
        val book1 = IncrementalBook(
            SpiderInfo(10, ref(10).token!!, 600, mutableMapOf(0 to token, 649 to token)),
            IndexedDownloadPages(
                10,
                listOf(
                    IncrementalPage(RescuePageName(0, "png"), IncrementalStorage.Archive, archiveName = "00000001.png"),
                    IncrementalPage(RescuePageName(649, "png"), IncrementalStorage.Loose),
                ),
                null,
            ),
        )
        val book2 = IncrementalBook(
            SpiderInfo(11, ref(11).token!!, 2, mutableMapOf(1 to token)),
            IndexedDownloadPages(11, listOf(IncrementalPage(RescuePageName(1, "webp"), IncrementalStorage.Loose)), null),
        )
        val candidates = indexReuseCandidates(listOf(book1, book2), setOf(token)) { gid, index -> gid == 10L && index == 0 }.getValue(token)
        assertEquals(listOf(11L, 10L, 10L), candidates.map { it.gid })
        assertEquals(listOf(IncrementalStorage.Loose, IncrementalStorage.Archive, IncrementalStorage.Cache), candidates.map { it.image.storage })
        assertEquals(listOf(1, 0, 0), candidates.map { it.image.page.index })
    }

    @Test
    fun requiresFreshReviewForLostReuseOrExtraNetworkWorkAtTheThreshold() {
        val estimate = IncrementalEstimate(total = 100, existing = 10, reuse = 50)
        assertFalse(estimate.needsReview(IncrementalEstimate(total = 100, existing = 10, reuse = 43)))
        assertTrue(estimate.needsReview(IncrementalEstimate(total = 100, existing = 10, reuse = 42)))
        assertTrue(estimate.needsReview(IncrementalEstimate(total = 100, existing = 20, reuse = 0)))
        assertFalse(estimate.needsReview(IncrementalEstimate(total = 100, existing = 20, reuse = 40)))
        assertFalse(estimate.needsReview(IncrementalEstimate(total = 100, existing = 100, reuse = 0)))
        val offlinePlan = IncrementalEstimate(total = 10, existing = 0, reuse = 10)
        assertFalse(offlinePlan.needsReview(IncrementalEstimate(total = 10, existing = 0, reuse = 8)))
        assertTrue(offlinePlan.needsReview(IncrementalEstimate(total = 10, existing = 0, reuse = 7)))
    }

    @Test
    fun reservationsSkipActiveSourcesAndLeaveOtherQueuesAvailable() = runBlocking {
        val gate = GalleryWorkGate()
        val reader = Job()
        gate.observe(2L, reader)
        try {
            gate.withAvailableExports(listOf(3L, 2L, 1L), isIdle = { it != 3L }) { available ->
                assertEquals(setOf(1L), available)
                assertFalse(gate.withDownload(1L) { error("Exclusive work is held") })
                assertTrue(gate.withDownload(4L) {})
            }
            assertTrue(gate.withDownload(1L) {})
        } finally {
            reader.complete()
        }
    }
}
